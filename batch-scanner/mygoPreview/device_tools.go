package main

import (
	"context"
	"fmt"
	"github.com/egoist/mygo"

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

type location struct{ floor, room, bed, kind, building string }

var codeSeparators = strings.NewReplacer("-", "_", " ", "_")

func normalizedCode(code string) string {
	return codeSeparators.Replace(strings.ToUpper(strings.TrimSpace(code)))
}

func catalog(builtInCatalog string) map[string]location {
	items := make(map[string]location)
	for line := range strings.SplitSeq(strings.TrimSpace(builtInCatalog), "\n") {
		parts := strings.Split(strings.TrimSuffix(line, "\r"), "\t")
		code := parts[3]
		kind, _, _ := strings.Cut(code, "_")
		items[code] = location{parts[0], parts[1], parts[2], kind, ""}
	}
	return items
}
func (l location) status(r string) string {
	if l.kind == "仅登记" || l.kind == "位置冲突" {
		return l.kind
	}
	if r == "" {
		return "待配网"
	}
	return r
}
func (spot location) label(code string) string {
	if spot.kind == "" {
		return code
	}
	label := spot.building + spot.floor + " " + spot.room
	if spot.bed != "" {
		label += " · " + strings.TrimSuffix(spot.bed, "床") + "床"
	}
	kind := spot.kind
	if kind == "L4P" {
		kind = "跌倒 L4P"
	}
	if spot.kind == "X1" {
		kind = "生命体征 X1"
	}
	return label + " · " + kind
}

func (spot location) matches(kind, floor, room, building string) bool {
	return (building == "" || spot.building == building) && (kind == "" || spot.kind == kind) &&
		(floor == "" || spot.floor == floor) &&
		(room == "" || spot.room == room)
}

func deviceTools(codes func() []string, visible func() bool, f *field, scanNearby *func(), floor *ui.Signal[string]) {
	building := ui.NewSignal("")

	view := ui.Current()
	found := ui.NewSignalFunc([]devices.Device(nil), nil)
	selected := ui.NewSignal("")
	retry := ui.NewSignal(true)
	concurrency := ui.NewSignal("5")
	list := ui.NewSignal(f.site.Queue)
	filter := ui.NewSignal("")
	kind := ui.NewSignal("全部类型")

	room := ui.NewSignal("")
	spots := ui.NewMemoFunc(func() map[string]location {
		v := f.spots()
		for _, line := range strings.Split(list.Get(), "\n") {
			p := strings.Fields(line)
			if len(p) == 2 {
				k := normalizedCode(p[1])
				if _, ok := v[k]; !ok {
					v[k] = location{room: p[0], kind: model(k)}
				}
			}
		}
		return v
	}, nil)
	locationLabel := func(k string) string { return spots.Get()[normalizedCode(k)].label(k) }
	matches := func(code string) bool {
		k, f := kind.Get(), floor.Get()
		if k == "全部类型" {
			k = ""
		}
		if f == "全部楼层" {
			f = ""
		}
		l := spots.Get()[normalizedCode(code)]
		if l.kind == "" {
			l.kind = model(code)
		}
		return l.matches(k, f, strings.TrimSpace(room.Get()), building.Get())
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
	history := f.records
	showHistory := ui.NewSignal(false)
	busy := f.radio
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
			data, err := devices.ReadProvisionData(ctx, f.site.ID)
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
			reports, err := devices.Provision(context.Background(), devices.ProvisionRequest{Site: f.site.ID,
				ID: id, Addresses: addresses, RetryOnce: retryOnce, Concurrency: parallel, Labels: labels, Batch: batch,
			})
			data, readErr := devices.ReadProvisionData(context.Background(), f.site.ID)
			return func() {
				if readErr == nil {
					history.Set(data.History)
				}
				if err != nil {
					status.Set("任务未完成，已保留结果。请重新扫描后继续。" + err.Error())
					return
				}
				lines := make([]string, 0, len(reports))
				for _, report := range reports {
					result := "失败"
					if strings.Contains(report.Message, "待复查") || strings.Contains(report.Message, "超时") {
						result = "待复查"
					}
					if report.OK {
						result = "成功"
					}
					lines = append(lines, fmt.Sprintf("%s · %s · %s（%d 次）",
						names[report.Address], result, report.Message, report.Attempts))
				}
				status.Set(batchSummary(reports, skipped))
				progress.Set(strings.Join(lines, "\n"))
			}, readErr
		})
	}

	onlyFailed := ui.NewSignal(false)
	pageTitle("批量配网")
	ui.Row().Style(s.Background(func() s.Color { return layerTint(view, true) }), s.Padding(14), s.Radius(18), s.Gap(12), s.Align(s.Center), s.Width(s.Fill)).Children(func() {
		ui.Icon(networkIcon).Style(s.Width(28), s.Height(28), s.TextColor(s.Palette.Accent))
		ui.Column().Style(s.Grow(1), s.Basis(0), s.Gap(4)).Children(func() {
			cardTitle("附近设备")
			caption(func() string {
				scope := floor.Get()
				if scope == "" {
					scope = "全部楼层"
				}
				return fmt.Sprintf("%s · 附近 %d 台 · 清单 %d 台", scope, len(visibleDevices.Get()), len(filteredCodes()))
			})
		})
	})
	sectionCard("扫描与状态", func() {
		caption("安卓扫描需要使用期间的精确定位权限。应用只扫描附近蓝牙设备，不读取或上传位置。")
		*scanNearby = scan
		ui.Show(busy, func() { action("暂停 / 停止当前操作").OnClick(cancel) })
		ui.Text(status)
		ui.Show(func() bool { return progress.Get() != "" }, func() { caption(progress) })
		ui.For(visibleDevices, func(device devices.Device) string { return device.Address }, func(device devices.Device) {
			actionRow(fmt.Sprintf("%s · %s · %d dBm", device.Name+" · "+locationLabel(device.Name), device.Address, device.RSSI)).
				Style(s.Background(func() s.Color {
					if selected.Get() == device.Address {
						return layerTint(view, true)
					}
					return layerTint(view, false)
				})).Disabled(busy).OnClick(func() { selected.Set(device.Address) })
		})
	})
	sectionCard("单台与批量配网", func() {
		ui.Switch(onlyFailed, "只重试明确失败设备")
		caption("已成功与待复查设备默认跳过。恢复任务请重新扫描并核对网络。")
		ui.Text(func() string {
			if selected.Get() == "" {
				return "尚未选择单台设备"
			}
			return "已选择 " + selected.Get()
		})
		action("单台配网 / 确认重配").Disabled(func() bool { return busy.Get() || selected.Get() == "" }).
			OnClick(func() {
				for _, it := range found.Get() {
					if it.Address == selected.Get() && model(it.Name) != "仅登记" {
						provision([]string{selected.Get()}, 0, 1, false, false)
						return
					}
				}
				status.Set("型号未适配")
			})
		caption(func() string {
			r := f.results()
			skip, review, other := 0, 0, 0
			var targets []string
			for _, c := range filteredCodes() {
				k := normalizedCode(c)
				switch {
				case model(k) == "仅登记" || spots.Get()[k].kind == "位置冲突":
					other++
				case r[k] == "成功":
					skip++
				case r[k] == "待复查":
					review++
				case onlyFailed.Get() && r[k] != "失败":
					continue
				default:
					targets = append(targets, c)
				}
			}
			a, n := matchBatch(targets, found.Get())
			return fmt.Sprintf("可下发 %d · 未匹配 %d · 跳过成功 %d · 待复查 %d · 冲突或未适配 %d", len(a), n, skip, review, other)
		})
		action("按清单批量配网").Disabled(func() bool { return busy.Get() || len(found.Get()) == 0 }).
			OnClick(func() {
				parallel, err := strconv.Atoi(strings.TrimSpace(concurrency.Get()))
				if err != nil || parallel < 1 || parallel > 5 {
					status.Set("并发数须为 1 到 5")
					return
				}
				f.site.Queue = strings.Join(filteredCodes(), "\n")
				f.persist()
				r := f.results()
				targets := slices.DeleteFunc(filteredCodes(), func(c string) bool {
					k := normalizedCode(c)
					return model(k) == "仅登记" || spots.Get()[k].kind == "位置冲突" || r[k] == "成功" || r[k] == "待复查" || onlyFailed.Get() && r[k] != "失败"
				})
				addresses, skipped := matchBatch(targets, found.Get())
				provision(addresses, skipped, parallel, retry.Get(), true)
			})
	})
	sectionCard("清单与筛选", func() {
		actionPair(func() ui.Element {
			return action("载入本项目全部表格").Disabled(busy).OnClick(func() { list.Set(strings.Join(f.codes(), "\n")) })
		}, func() ui.Element {
			return action("载入当前表格的登记编码").Disabled(busy).OnClick(func() { list.Set(strings.Join(codes(), "\n")) })
		})
		ui.For(f.tables, func(t savedTable) string { return t.ID }, func(t savedTable) {
			quietAction("追加 · " + t.Name).Disabled(busy).OnClick(func() {
				for _, v := range f.tables.Get() {
					if v.ID == t.ID {
						var rows []string
						for _, r := range v.Slots {
							if r.Code != "" {
								rows = append(rows, r.Code)
							}
						}
						list.Set(list.Get() + "\n" + strings.Join(rows, "\n"))
					}
				}
			})
		})
		action("保存筛选范围 / 稍后继续").Disabled(busy).OnClick(func() {
			f.site.Queue = strings.Join(filteredCodes(), "\n")
			f.persist()
			status.Set("范围已保存，下次进入自动恢复")
		})
		quietAction("清空清单并结束任务").Disabled(busy).OnClick(func() { list.Set(""); f.site.Queue = ""; f.persist() })
		ui.Watch(func() *savedTable {
			v := f.tables.Get()
			if len(v) > 0 {
				return &v[0]
			}
			return nil
		}, func(next, prev *savedTable) {
			if prev != nil {
				list.Set("")
				f.site.Queue = ""
				f.persist()
				selected.Set("")
				found.Set(nil)
			}
		})
		listCaption := caption("粘贴设备编码清单")
		ui.TextArea(list).ReadOnly(busy).Lines(3, 6).LabelledBy(listCaption)
		labeledInput("筛选编码", filter).Disabled(busy)
		ui.Select(kind, []string{"全部类型", "X1", "L4P"})
		labeledInput("楼栋", building).Disabled(busy)
		labeledInput("楼层 · 留空不限", floor).Disabled(busy)
		ui.For(func() []string {
			var floors []string
			for _, l := range spots.Get() {
				if l.floor != "" && !slices.Contains(floors, l.floor) {
					floors = append(floors, l.floor)
				}
			}
			slices.Sort(floors)
			return floors
		}, func(s string) string { return s }, func(s string) { quietAction("筛选 " + s).Disabled(busy).OnClick(func() { floor.Set(s) }) })
		labeledInput("筛选房间", room).Disabled(busy)
		caption(func() string {
			return fmt.Sprintf("清单 %d 台，筛选后 %d 台", len(parseCodes(list.Get(), "")), len(filteredCodes()))
		})
	})
	sectionCard("并发与重试设置", func() {
		labeledInput("并发数（1–5）", concurrency).Disabled(busy)
		ui.Switch(retry, "批量配网失败时重试一次").Disabled(busy)
		action("WiFi 管理与保存设置").Disabled(busy).OnClick(func() {
			parallel, err := strconv.Atoi(strings.TrimSpace(concurrency.Get()))
			if err != nil || parallel < 1 || parallel > 5 {
				status.Set("并发数须为 1 到 5")
				return
			}
			retryOnce := retry.Get()
			run("请确认 Wi-Fi 设置", func(id string) (func(), error) {
				err := devices.SaveSettings(context.Background(), devices.ProvisionRequest{Site: f.site.ID,
					ID: id, Concurrency: parallel, RetryOnce: retryOnce,
				})
				return func() { status.Set("已保存配网设置") }, err
			})
		})
	})
	sectionCard("历史记录", func() {
		action("复制结果 · 制表符分隔").OnClick(func() {
			var lines []string
			for _, r := range history.Get() {
				result := "失败"
				if r.OK {
					result = "成功"
				} else if needsReview(r.Message) {
					result = "待复查"
				}
				lines = append(lines, strings.Join([]string{r.Code, r.Label, result, r.Message, r.SSID}, "\t"))
			}
			mygo.Clipboard.WriteText(strings.Join(lines, "\n"))
			status.Set("已复制，可粘贴到表格")
		})
		action("导出配网结果 XLSX").Disabled(busy).OnClick(func() {
			rows := [][]string{{"设备编码", "房间号", "结果", "说明", "WiFi", "时间"}}
			for _, r := range history.Get() {
				st := "失败"
				if r.OK {
					st = "成功"
				} else if strings.Contains(r.Message, "待复查") || strings.Contains(r.Message, "超时") {
					st = "待复查"
				}
				rows = append(rows, []string{r.Code, r.Label, st, r.Message, r.SSID, time.UnixMilli(r.Time).Format("2006-01-02 15:04")})
			}
			if len(rows) == 1 {
				status.Set("暂无配网记录")
				return
			}
			run("正在导出", func(string) (func(), error) {
				w, e := makeRows("配网记录", nil, nil, rows)
				if e != nil {
					return nil, e
				}
				_, e = saveWorkbook(w, false, false)
				return func() { status.Set("已导出") }, e
			})
		})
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
					if needsReview(record.Message) {
						result = "待复查"
					}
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
				ui.Text("清空本项目配网记录？成功标记也将删除，请避免重复下发。")
				dangerAction("确认清空").Disabled(busy).OnClick(func() {
					run("正在清空配网记录", func(string) (func(), error) {
						ctx, done := context.WithTimeout(context.Background(), 10*time.Second)
						defer done()
						err := devices.ClearHistory(ctx, f.site.ID)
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
		if !loaded {
			loaded = true
			ui.Untrack(func() struct{} {
				readData(true)
				return struct{}{}
			})
		}
	})
}

func needsReview(m string) bool {
	return strings.Contains(m, "待复查") || strings.Contains(m, "超时") || strings.Contains(m, "断开")
}
func batchSummary(results []devices.Result, skipped int) string {
	var succeeded, review int
	for _, result := range results {
		if result.OK {
			succeeded++
		} else if needsReview(result.Message) {
			review++
		}
	}
	if review > 0 {
		return fmt.Sprintf("成功 %d 台，失败 %d 台，待复查 %d 台，未匹配 %d 台", succeeded, len(results)-succeeded-review, review, skipped)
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
