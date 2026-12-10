package main

import (
	"context"
	_ "embed"
	"fmt"
	"slices"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/devices"
)

var operationSequence atomic.Uint64

//go:embed catalog.txt
var builtInCatalog string

type location struct{ floor, room, bed, kind string }

var codeSeparators = strings.NewReplacer("-", "_", " ", "_")

func normalizedCode(code string) string {
	return codeSeparators.Replace(strings.ToUpper(strings.TrimSpace(code)))
}

var locations = func() map[string]location {
	items := make(map[string]location)
	for line := range strings.SplitSeq(strings.TrimSpace(builtInCatalog), "\n") {
		parts := strings.Split(strings.TrimSuffix(line, "\r"), "\t")
		code := parts[3]
		kind, _, _ := strings.Cut(code, "_")
		items[code] = location{parts[0], parts[1], parts[2], kind}
	}
	return items
}()

func locationLabel(code string) string {
	spot, ok := locations[normalizedCode(code)]
	if !ok {
		return code
	}
	label := spot.floor + " " + spot.room
	if spot.bed != "" {
		label += " · " + spot.bed + "床"
	}
	kind := "跌倒 L4P"
	if spot.kind == "X1" {
		kind = "生命体征 X1"
	}
	return label + " · " + kind
}

func matchesLocation(code, kind, floor, room string) bool {
	spot := locations[normalizedCode(code)]
	return (kind == "" || spot.kind == kind) &&
		(floor == "" || spot.floor == floor) &&
		(room == "" || spot.room == room)
}

func deviceTools(codes func() []string, visible func() bool) {
	view := ui.Current()
	found := ui.NewSignalFunc([]devices.Device(nil), nil)
	selected := ui.NewSignal("")
	retry := ui.NewSignal(true)
	concurrency := ui.NewSignal("5")
	list := ui.NewSignal("")
	filter := ui.NewSignal("")
	kind := ui.NewSignal("全部类型")
	floor := ui.NewSignal("全部楼层")
	room := ui.NewSignal("")
	matches := func(code string) bool {
		k, f := kind.Get(), floor.Get()
		if k == "全部类型" {
			k = ""
		}
		if f == "全部楼层" {
			f = ""
		}
		return matchesLocation(code, k, f, strings.TrimSpace(room.Get()))
	}
	filteredCodes := func() []string {
		return slices.DeleteFunc(parseCodes(list.Get(), filter.Get()), func(code string) bool { return !matches(code) })
	}
	visibleDevices := ui.NewMemoFunc(func() []devices.Device {
		return slices.DeleteFunc(slices.Clone(found.Get()), func(item devices.Device) bool { return !matches(item.Name) })
	}, slices.Equal)
	progress := ui.NewSignal("")
	historyPage := ui.NewSignal(0)
	confirmClear := ui.NewSignal(false)
	history := ui.NewSignalFunc([]devices.Record(nil), nil)
	showHistory := ui.NewSignal(false)
	busy := ui.NewSignal(false)
	status := ui.NewSignal("请先扫描处于配网模式的附近设备")
	var activeID string
	var stopping, disposed bool

	cancel := func() {
		id := activeID
		if id == "" || stopping {
			return
		}
		stopping = true
		status.Set("正在取消")
		go func() {
			ctx, done := context.WithTimeout(context.Background(), 5*time.Second)
			defer done()
			if err := devices.Cancel(ctx, id); err != nil {
				view.Post(func() {
					if !disposed && activeID == id {
						stopping = false
						status.Set("取消请求失败，请重试")
					}
				})
			}
		}()
	}
	ui.OnCleanup(func() {
		cancel()
		disposed = true
	})

	run := func(pending string, operation func(string) (func(), error)) {
		if busy.Get() {
			return
		}
		id := fmt.Sprint(operationSequence.Add(1))
		activeID = id
		stopping = false
		busy.Set(true)
		status.Set(pending)
		progress.Set("")
		go func() {
			apply, err := operation(id)
			view.Post(func() {
				if disposed || activeID != id {
					return
				}
				activeID = ""
				busy.Set(false)
				if err != nil {
					if stopping {
						status.Set("已停止设备操作")
					} else {
						status.Set(err.Error())
					}
					return
				}
				apply()
			})
		}()
	}

	scan := func() {
		found.Set(nil)
		selected.Set("")
		run("正在扫描附近设备（约 10 秒）", func(id string) (func(), error) {
			items, err := devices.Scan(context.Background(), id)
			return func() {
				found.Set(items)
				if len(items) == 0 {
					status.Set("未发现设备，请确认设备处于配网模式")
					return
				}
				status.Set(fmt.Sprintf("发现 %d 台设备", len(items)))
			}, err
		})
	}

	readData := func(initial bool) {
		run("正在读取配网记录", func(string) (func(), error) {
			ctx, done := context.WithTimeout(context.Background(), 10*time.Second)
			defer done()
			data, err := devices.ReadProvisionData(ctx)
			return func() {
				history.Set(data.History)
				historyPage.Set(0)
				confirmClear.Set(false)
				if initial {
					concurrency.Set(strconv.Itoa(min(5, max(1, data.Concurrency))))
					retry.Set(data.RetryOnce)
					status.Set("请先扫描处于配网模式的附近设备")
					return
				}
				showHistory.Set(true)
				status.Set(fmt.Sprintf("共 %d 条配网历史", len(data.History)))
			}, err
		})
	}

	provision := func(addresses []string, skipped, parallel int, retryOnce, batch bool) {
		if len(addresses) == 0 {
			status.Set("没有可配网的设备，请先扫描并核对清单")
			return
		}
		names := make(map[string]string, len(addresses))
		labels := make(map[string]string, len(addresses))
		for _, item := range found.Get() {
			names[item.Address] = item.Name
			labels[item.Address] = locationLabel(item.Name)
		}
		run("等待配网确认或设备响应", func(id string) (func(), error) {
			progressContext, stopProgress := context.WithCancel(context.Background())
			defer stopProgress()
			go func() {
				ticker := time.NewTicker(300 * time.Millisecond)
				defer ticker.Stop()
				for {
					select {
					case <-progressContext.Done():
						return
					case <-ticker.C:
						ctx, done := context.WithTimeout(progressContext, time.Second)
						items, err := devices.ReadProgress(ctx, id)
						done()
						if err != nil || len(items) == 0 {
							continue
						}
						var lines []string
						for _, item := range items {
							lines = append(lines, fmt.Sprintf("%s · %s · %s", names[item.Address], labels[item.Address], item.Message))
						}
						view.Post(func() {
							if !disposed && activeID == id {
								progress.Set(strings.Join(lines, "\n"))
							}
						})
					}
				}
			}()
			reports, err := devices.Provision(context.Background(), devices.ProvisionRequest{
				ID: id, Addresses: addresses, RetryOnce: retryOnce, Concurrency: parallel, Labels: labels, Batch: batch,
			})
			return func() {
				lines := make([]string, 0, len(reports))
				for _, report := range reports {
					result := "失败"
					if report.OK {
						result = "成功"
					}
					lines = append(lines, fmt.Sprintf("%s · %s · %s（%d 次）",
						names[report.Address], result, report.Message, report.Attempts))
				}
				status.Set(batchSummary(reports, skipped))
				progress.Set(strings.Join(lines, "\n"))
			}, err
		})
	}

	pageTitle("配网")
	sectionCard("扫描与状态", func() {
		caption("安卓扫描需要使用期间的精确定位权限。应用只扫描附近蓝牙设备，不读取或上传位置。")
		primaryAction("扫描附近设备").Disabled(busy).OnClick(scan)
		action("取消当前操作").Disabled(func() bool { return !busy.Get() }).OnClick(cancel)
		ui.Text(status)
		ui.Show(func() bool { return progress.Get() != "" }, func() { caption(progress) })
		ui.For(visibleDevices, func(device devices.Device) string { return device.Address }, func(device devices.Device) {
			actionRow(fmt.Sprintf("%s · %s · %d dBm", device.Name+" · "+locationLabel(device.Name), device.Address, device.RSSI)).
				Style(s.Background(func() s.Color {
					if selected.Get() == device.Address {
						return accentTint
					}
					return surfaceTint
				})).Disabled(busy).OnClick(func() { selected.Set(device.Address) })
		})
	})
	sectionCard("单台与批量配网", func() {
		ui.Text(func() string {
			if selected.Get() == "" {
				return "尚未选择单台设备"
			}
			return "已选择 " + selected.Get()
		})
		action("给所选设备配网").Disabled(func() bool { return busy.Get() || selected.Get() == "" }).
			OnClick(func() { provision([]string{selected.Get()}, 0, 1, false, false) })
		action("按清单批量配网").Disabled(func() bool { return busy.Get() || len(found.Get()) == 0 }).
			OnClick(func() {
				parallel, err := strconv.Atoi(strings.TrimSpace(concurrency.Get()))
				if err != nil || parallel < 1 || parallel > 5 {
					status.Set("并发数须为 1 到 5")
					return
				}
				addresses, skipped := matchBatch(filteredCodes(), found.Get())
				provision(addresses, skipped, parallel, retry.Get(), true)
			})
	})
	sectionCard("清单与筛选", func() {
		actionPair(func() ui.Element {
			return action("载入内置清单（266 台）").Disabled(busy).OnClick(func() { list.Set(strings.Join(parseCodes(builtInCatalog, ""), "\n")) })
		}, func() ui.Element {
			return action("载入当前表格的登记编码").Disabled(busy).OnClick(func() { list.Set(strings.Join(codes(), "\n")) })
		})
		quietAction("清空清单").Disabled(busy).OnClick(func() { list.Set("") })
		listCaption := caption("粘贴设备编码清单")
		ui.TextArea(list).ReadOnly(busy).Lines(3, 6).LabelledBy(listCaption)
		labeledInput("筛选编码", filter).Disabled(busy)
		ui.Select(kind, []string{"全部类型", "X1", "L4P"})
		ui.Select(floor, []string{"全部楼层", "2楼", "3楼", "3A楼", "5楼"})
		labeledInput("筛选房间", room).Disabled(busy)
		caption(func() string {
			return fmt.Sprintf("清单 %d 台，筛选后 %d 台", len(parseCodes(list.Get(), "")), len(filteredCodes()))
		})
	})
	sectionCard("并发与重试设置", func() {
		labeledInput("并发数（1–5）", concurrency).Disabled(busy)
		ui.Switch(retry, "批量配网失败时重试一次").Disabled(busy)
		action("保存设置").Disabled(busy).OnClick(func() {
			parallel, err := strconv.Atoi(strings.TrimSpace(concurrency.Get()))
			if err != nil || parallel < 1 || parallel > 5 {
				status.Set("并发数须为 1 到 5")
				return
			}
			retryOnce := retry.Get()
			run("请确认 Wi-Fi 设置", func(id string) (func(), error) {
				err := devices.SaveSettings(context.Background(), devices.ProvisionRequest{
					ID: id, Concurrency: parallel, RetryOnce: retryOnce,
				})
				return func() { status.Set("已保存配网设置") }, err
			})
		})
	})
	sectionCard("历史记录", func() {
		action("查看配网历史").Disabled(busy).OnClick(func() { readData(false) })
		ui.Show(showHistory, func() {
			const pageSize = 20
			ui.Text(func() string {
				var report strings.Builder
				items := history.Get()
				start := min(historyPage.Get()*pageSize, len(items))
				if len(items) == 0 {
					return "暂无配网历史"
				}
				for _, record := range items[start:min(start+pageSize, len(items))] {
					result := "失败"
					if record.OK {
						result = "成功"
					}
					fmt.Fprintf(&report, "%s · %s · %s · %s · %s\n", time.UnixMilli(record.Time).Format("2006-01-02 15:04"), record.Code, record.Label, result, record.Message)
				}
				return report.String()
			})
			action("上一页").Disabled(func() bool { return historyPage.Get() == 0 }).OnClick(func() { historyPage.Set(historyPage.Get() - 1) })
			action("下一页").Disabled(func() bool { return (historyPage.Get()+1)*pageSize >= len(history.Get()) }).OnClick(func() { historyPage.Set(historyPage.Get() + 1) })
			dangerAction("清空配网记录").Disabled(busy).OnClick(func() { confirmClear.Set(true) })
			ui.Show(confirmClear, func() {
				ui.Text("清空全部配网记录？")
				dangerAction("确认清空").Disabled(busy).OnClick(func() {
					run("正在清空配网记录", func(string) (func(), error) {
						ctx, done := context.WithTimeout(context.Background(), 10*time.Second)
						defer done()
						err := devices.ClearHistory(ctx)
						return func() {
							history.Set(nil)
							historyPage.Set(0)
							confirmClear.Set(false)
							status.Set("已清空配网记录")
						}, err
					})
				})
				action("保留记录").OnClick(func() { confirmClear.Set(false) })
			})
			action("收起配网历史").OnClick(func() { showHistory.Set(false); confirmClear.Set(false) })
		})
	})

	loaded := false
	ui.Effect(func() {
		if visible() && !loaded {
			loaded = true
			ui.Untrack(func() struct{} {
				readData(true)
				return struct{}{}
			})
		}
	})
}

func batchSummary(results []devices.Result, skipped int) string {
	var succeeded int
	for _, result := range results {
		if result.OK {
			succeeded++
		}
	}
	return fmt.Sprintf("成功 %d 台，失败 %d 台，未匹配 %d 台", succeeded, len(results)-succeeded, skipped)
}

func parseCodes(text, filter string) []string {
	filter = strings.ToUpper(strings.TrimSpace(filter))
	seen := make(map[string]bool)
	var codes []string
	for _, entry := range strings.FieldsFunc(text, func(r rune) bool {
		return strings.ContainsRune("\r\n,，;；", r)
	}) {
		parts := strings.Fields(entry)
		if len(parts) == 0 {
			continue
		}
		code := parts[len(parts)-1]
		if !seen[code] && strings.Contains(strings.ToUpper(code), filter) {
			codes = append(codes, code)
			seen[code] = true
		}
	}
	return codes
}

// 同名广播对应多个地址时不猜测设备，由操作员按地址单独选定。
func matchBatch(codes []string, found []devices.Device) ([]string, int) {
	byName := make(map[string]string, len(found))
	for _, device := range found {
		key := normalizedCode(device.Name)
		if address, ok := byName[key]; !ok {
			byName[key] = device.Address
		} else if address != device.Address {
			byName[key] = ""
		}
	}
	seen := make(map[string]bool, len(codes))
	var addresses []string
	skipped := 0
	for _, raw := range codes {
		code := normalizedCode(raw)
		if code == "" || seen[code] {
			continue
		}
		seen[code] = true
		if address := byName[code]; address != "" {
			addresses = append(addresses, address)
		} else {
			skipped++
		}
	}
	return addresses, skipped
}
