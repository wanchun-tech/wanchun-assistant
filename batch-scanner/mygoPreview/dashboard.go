package main

import (
	"fmt"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
	"slices"
	"strings"
	"time"
)

type floorStats struct {
	Name                               string
	Total, Registered, Online, Checked int
}

func summarize(tables []savedTable, results map[string]string, checks map[string]check) []floorStats {
	groups := map[string]floorStats{}
	all := floorStats{}
	for _, table := range tables {
		for _, slot := range table.Slots {
			n := groups[slot.Floor]
			n.Name = slot.Floor
			k := normalizedCode(slot.Code)
			for _, v := range []*floorStats{&n, &all} {
				v.Total++
				if k != "" {
					v.Registered++
					if results[k] == "成功" {
						v.Online++
						if checks[k].State == "已核对" {
							v.Checked++
						}
					}
				}
			}
			groups[n.Name] = n
		}
	}
	out := []floorStats{all}
	for _, v := range groups {
		out = append(out, v)
	}
	slices.SortFunc(out[1:], func(a, b floorStats) int { return -strings.Compare(a.Name, b.Name) })
	return out
}
func (f *field) dashboard(floor *ui.Signal[string], open func(string, bool), scan, network func(), filter func(string)) {
	ctx := ui.Current()
	stats := ui.NewMemoFunc(func() []floorStats { f.rev.Get(); return summarize(f.tables.Get(), f.results(), f.site.Checks) }, nil)
	current := func() floorStats {
		for _, v := range stats.Get() {
			if v.Name == floor.Get() {
				return v
			}
		}
		return stats.Get()[0]
	}
	ui.Row().Style(s.Wrap(true), s.Gap(6), s.Width(s.Fill)).Children(func() {
		pill := func(name, label string) {
			action(label).Style(s.MinHeight(36), s.Padding(6, 12), s.Radius(18), s.Background(func() s.Color {
				if floor.Get() == name {
					return s.Hex("#2563EB")
				}
				return s.Hex("#FFFFFF")
			}), s.TextColor(func() s.Color {
				if floor.Get() == name {
					return s.Hex("#FFFFFF")
				}
				return s.Hex("#516482")
			})).OnClick(func() { open(name, false) })
		}
		pill("", "全部楼层")
		ui.For(func() []floorStats { return stats.Get()[1:] }, func(v floorStats) string { return v.Name }, func(v floorStats) {
			if v.Name != "" {
				pill(v.Name, v.Name)
			}
		})
	})
	sectionCard("", func() {
		ui.Row().Style(s.Width(s.Fill), s.Gap(6)).Children(func() {
			for i, label := range []string{"已登记", "配网成功", "平台核对"} {
				ui.Column().Style(s.Grow(1), s.Basis(0), s.Gap(5)).Children(func() {
					ui.Text(func() string {
						v := current()
						n := []int{v.Total, v.Registered, v.Online, v.Checked}
						return fmt.Sprintf("%d/%d", n[i+1], n[i])
					}).Style(s.FontSize(19), s.FontWeight(s.Semibold), s.TextColor(s.Hex([]string{"#2563EB", "#058979", "#684AC4"}[i])))
					caption(label)
				})
			}
		})
		cardTitle("空间剖面")
		ui.Show(func() bool { return len(stats.Get()) == 1 }, func() { caption("在入库页新建或导入表格后，这里会显示各楼层进度。") })
		ui.For(func() []floorStats { return stats.Get()[1:] }, func(v floorStats) floorStats { return v }, func(v floorStats) {
			name := v.Name
			if name == "" {
				name = "未分楼层"
			}
			ui.Column().Role(ui.RoleButton).Label(name+"房间进度").OnClick(func() { open(v.Name, true) }).Style(s.Width(s.Fill), s.Padding(6, 10), s.Radius(13), s.Gap(4), s.Background(func() s.Color {
				return layerTint(ctx, floor.Get() == v.Name && v.Name != "")
			})).Children(func() {
				ui.Row().Style(s.Width(s.Fill), s.Align(s.Center)).Children(func() {
					cardTitle(name).Style(s.Grow(1))
					caption(fmt.Sprintf("入库 %d/%d · 配网 %d", v.Registered, v.Total, v.Online))
				})
				ui.Row().Style(s.Width(s.Fill), s.Height(6), s.Radius(3), s.Background(s.Hex("#E1E8F4"))).Children(func() {
					for i, n := range []int{v.Checked, v.Online - v.Checked, v.Registered - v.Online} {
						if n > 0 {
							ui.Box().Style(s.Width(s.Percent(100*float32(n)/float32(v.Total))), s.Height(6), s.Background(s.Hex([]string{"#684AC4", "#0AB39B", "#4083FA"}[i])))
						}
					}
				})
			})
		})
	})
	cardTitle("高频作业")
	tile := func(label, bg, fg string, tap func()) func() ui.Element {
		return func() ui.Element {
			path := map[string]string{"异常处理": "M12 3L2 21h20L12 3M12 9v5m0 3v1", "扫码入库": "M3 8V4h5m8 0h5v4m0 8v4h-5m-8 0H3v-4m0-4h18", "平台核对": "M3 4h18v13H3zM8 21h8m-4-4v4M8 10l3 3 5-6"}[label]
			icon := networkIcon
			if path != "" {
				icon = ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="` + path + `"/></svg>`))
			}
			return ui.Row().Role(ui.RoleButton).Label(label).Style(s.MinHeight(68), s.Radius(18), s.Background(s.Hex(bg)), s.Align(s.Center), s.Justify(s.Center), s.Gap(8)).OnClick(tap).Children(func() {
				ui.Icon(icon).Style(s.Width(22), s.Height(22), s.TextColor(s.Hex(fg)))
				ui.Text(label).Style(s.FontSize(15), s.FontWeight(s.Semibold), s.TextColor(s.Hex(fg)))
			})
		}
	}
	actionPair(tile("异常处理", "#FFF0EB", "#BB4521", func() { filter("异常处理") }), tile("扫码入库", "#E5EFFF", "#225DD5", scan))
	actionPair(tile("批量配网", "#DCF7F3", "#087867", network), tile("平台核对", "#EEEAFE", "#6749BB", func() { filter("待核对") }))
	ui.Show(func() bool { return len(f.records.Get()) > 0 }, func() {
		sectionCard("最新动态", func() {
			caption(func() string {
				records := f.records.Get()
				if len(records) == 0 {
					return ""
				}
				r := records[0]
				return fmt.Sprintf("%s  ·  %s  ·  %s", time.UnixMilli(r.Time).Format("01-02 15:04"), r.Code, f.results()[normalizedCode(r.Code)])
			})
		})
	})
}

func layerTint(ctx *ui.Context, active bool) s.Color {
	if ctx.Theme().Dark {
		if active {
			return s.Hex("#26446B")
		}
		return s.Hex("#213249")
	}
	if active {
		return accentTint
	}
	return surfaceTint
}
