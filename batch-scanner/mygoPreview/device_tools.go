package main

import (
	"context"
	_ "embed"
	"fmt"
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

func deviceTools(codes func() []string, leave func()) {
	view := ui.Current()
	found := ui.NewSignalFunc([]devices.Device(nil), nil)
	selected := ui.NewSignal("")
	retry := ui.NewSignal(true)
	concurrency := ui.NewSignal("5")
	list := ui.NewSignal("")
	filter := ui.NewSignal("")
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

	provision := func(addresses []string, skipped, parallel int, retryOnce bool) {
		if len(addresses) == 0 {
			status.Set("没有可配网的设备，请先扫描并核对清单")
			return
		}
		names := make(map[string]string, len(addresses))
		for _, item := range found.Get() {
			names[item.Address] = item.Name
		}
		run("等待配网确认或设备响应", func(id string) (func(), error) {
			reports, err := devices.Provision(context.Background(), devices.ProvisionRequest{
				ID: id, Addresses: addresses, RetryOnce: retryOnce, Concurrency: parallel,
			})
			return func() {
				lines := make([]string, 0, len(reports)+1)
				var succeeded int
				for _, report := range reports {
					result := "失败"
					if report.OK {
						succeeded++
						result = "成功"
					}
					lines = append(lines, fmt.Sprintf("%s · %s · %s（%d 次）",
						names[report.Address], result, report.Message, report.Attempts))
				}
				summary := fmt.Sprintf("成功 %d 台，失败 %d 台，未匹配 %d 台", succeeded, len(reports)-succeeded, skipped)
				status.Set(strings.Join(append([]string{summary}, lines...), "\n"))
			}, err
		})
	}

	ui.Column().Style(s.Width(s.Fill), s.Gap(12)).Children(func() {
		ui.Button("返回入库").OnClick(leave)
		ui.Text("设备发现与 Wi-Fi 配网").Style(s.FontSize(24), s.FontWeight(s.Bold))
		ui.Text("安卓扫描需要使用期间的精确定位权限。应用只扫描附近蓝牙设备，不读取或上传位置。")
		ui.Button("扫描附近设备").Disabled(busy).OnClick(scan)
		ui.Button("取消当前操作").Disabled(func() bool { return !busy.Get() }).OnClick(cancel)
		ui.Text(status)
		ui.For(found, func(device devices.Device) string { return device.Address }, func(device devices.Device) {
			ui.Button(fmt.Sprintf("%s · %s · %d dBm", device.Name, device.Address, device.RSSI)).
				Disabled(busy).OnClick(func() { selected.Set(device.Address) })
		})
		ui.Text(func() string {
			if selected.Get() == "" {
				return "尚未选择单台设备"
			}
			return "已选择 " + selected.Get()
		})
		ui.Button("给所选设备配网").Disabled(func() bool { return busy.Get() || selected.Get() == "" }).
			OnClick(func() { provision([]string{selected.Get()}, 0, 1, false) })
		ui.Button("载入内置清单（266 台）").Disabled(busy).OnClick(func() { list.Set(builtInCatalog) })
		ui.Button("载入当前表格的登记编码").Disabled(busy).OnClick(func() { list.Set(strings.Join(codes(), "\n")) })
		ui.Button("清空清单").Disabled(busy).OnClick(func() { list.Set("") })
		ui.Text("粘贴设备编码清单")
		ui.TextArea(list).ReadOnly(busy).Lines(3, 6)
		ui.TextInput(filter).Label("筛选编码").Disabled(busy)
		ui.Text(func() string {
			return fmt.Sprintf("清单 %d 台，筛选后 %d 台", len(parseCodes(list.Get(), "")), len(parseCodes(list.Get(), filter.Get())))
		})
		ui.TextInput(concurrency).Label("并发数（1–5）").Disabled(busy)
		ui.Checkbox(retry, "批量配网失败时重试一次").Disabled(busy)
		ui.Button("按清单批量配网").Disabled(func() bool { return busy.Get() || len(found.Get()) == 0 }).
			OnClick(func() {
				parallel, err := strconv.Atoi(strings.TrimSpace(concurrency.Get()))
				if err != nil || parallel < 1 || parallel > 5 {
					status.Set("并发数须为 1 到 5")
					return
				}
				addresses, skipped := matchBatch(parseCodes(list.Get(), filter.Get()), found.Get())
				provision(addresses, skipped, parallel, retry.Get())
			})
		ui.Button("查看配网历史").Disabled(busy).OnClick(func() { readData(false) })
		ui.Show(showHistory, func() {
			ui.Text(func() string {
				var report strings.Builder
				for _, record := range history.Get() {
					result := "失败"
					if record.OK {
						result = "成功"
					}
					fmt.Fprintf(&report, "%s · %s · %s · %s\n", time.UnixMilli(record.Time).Format("2006-01-02 15:04"), record.Code, result, record.Message)
				}
				return report.String()
			})
			ui.Button("收起配网历史").OnClick(func() { showHistory.Set(false) })
		})
	})
	readData(true)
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
		key := strings.ToUpper(strings.TrimSpace(device.Name))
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
		code := strings.ToUpper(strings.TrimSpace(raw))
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
