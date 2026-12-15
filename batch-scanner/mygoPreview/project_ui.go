package main

import (
	"context"
	"fmt"
	"github.com/egoist/mygo"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"
)

func feedback(s *site, label string) {
	if !s.Sound && !s.Voice {
		return
	}
	args := map[string]any{"speech": label, "voice": s.Voice, "sound": s.Sound}
	go mygo.Native("wanchun_preview_devices").Call(context.Background(), "feedback", args, nil)
}
func (f *field) option(title string, p *bool) {
	v := ui.NewSignal(*p)
	ui.Switch(v, title)
	ui.Watch(v.Get, func(x, _ bool) { *p = x; f.persist() })
}
func (f *field) scanSettings() {
	open := ui.NewSignal(false)
	quietAction("扫码偏好").OnClick(func() { open.Set(!open.Get()) })
	ui.Show(open, func() {
		f.option("连续扫码 · 自动登记", &f.site.Continuous)
		f.option("成功提示音", &f.site.Sound)
		f.option("语音播报下一位置", &f.site.Voice)
		f.option("关闭扫码振动", &f.site.MuteVibration)
	})
}
func (f *field) projectPage(scan func(), network func(string), settings func()) {
	var devices, rooms ui.Element
	manage := ui.NewSignal(false)
	floor := ui.NewSignal("")
	ui.Row().Style(s.Width(s.Fill), s.Align(s.Center), s.Gap(8)).Children(func() {
		ui.Column().Role(ui.RoleButton).Label("切换 / 新建 / 导入项目").Disabled(f.locked).OnClick(func() { manage.Set(!manage.Get()) }).Style(s.Grow(1), s.Basis(0), s.Gap(4)).Children(func() {
			ui.Text(func() string { f.rev.Get(); return f.site.Name + " ⌄" }).Style(s.FontSize(21), s.FontWeight(s.Semibold), s.MaxLines(2))
			caption(func() string {
				f.rev.Get()
				for _, v := range summarize(f.tables.Get(), f.results(), f.site.Checks) {
					if v.Name == floor.Get() {
						name := v.Name
						if name == "" {
							name = "整栋"
						}
						return fmt.Sprintf("%s %d 台 · 整体完工 %d%%", name, v.Total, 100*v.Checked/max(1, v.Total))
					}
				}
				return "空间工作台"
			})
		})
		icon := func(label string, svg *ui.SVG, tap func()) {
			ui.Column().Role(ui.RoleButton).Label(label).OnClick(tap).Style(s.Width(42), s.Height(42), s.Align(s.Center), s.Justify(s.Center), s.Radius(16), s.Background(cardSurface())).Children(func() { ui.Icon(svg).Style(s.Width(21), s.Height(21), s.TextColor(s.Palette.Text)) })
		}
		icon("搜索", ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="10" cy="10" r="7"/><path d="M15 15l6 6"/></svg>`)), func() { devices.ScrollIntoView(ui.ScrollIntoViewOptions{Align: s.Start}) })
		icon("打开设置", settingsIcon, settings)
	})
	ui.Show(manage, func() {
		sectionCard("机构管理", func() {
			name := ui.NewSignal("")
			labeledInput("机构名称", name)
			action("新建并切换").Disabled(f.locked).OnClick(func() {
				n := strings.TrimSpace(name.Get())
				if n != "" {
					s := site{ID: uid(), Name: n}
					f.change(book{s.ID, append(slices.Clone(f.db.Sites), s)})
				}
			})
			action("重命名当前项目").Disabled(f.locked).OnClick(func() {
				if n := strings.TrimSpace(name.Get()); n != "" {
					f.site.Name = n
					f.persist()
				}
			})
			for i, s := range f.db.Sites {
				if s.ID == f.site.ID {
					continue
				}
				b := func() book { return book{f.db.Active, slices.Clone(f.db.Sites)} }
				if !s.Archived {
					actionRow("切换 · " + s.Name).Disabled(f.locked).OnClick(func() { x := b(); x.Active = s.ID; f.change(x) })
				}
				title := "归档 · "
				if s.Archived {
					title = "恢复 · "
				}
				quietAction(title + s.Name).Disabled(f.locked).OnClick(func() { x := b(); x.Sites[i].Archived = !s.Archived; f.change(x) })
				if s.Archived && s.ID != "legacy" {
					confirm := ui.NewSignal(false)
					dangerAction("删除归档项目 " + s.Name).OnClick(func() { confirm.Set(true) })
					ui.Show(confirm, func() {
						dangerAction("确认永久删除 " + s.Name).Disabled(f.locked).OnClick(func() {
							x := b()
							x.Sites = slices.Delete(x.Sites, i, i+1)
							if e := saveBook(f.root, &x); e != nil {
								f.status.Set(e.Error())
								return
							}
							os.RemoveAll(siteRoot(f.root, s.ID))
							f.refresh()
						})
					})
				}
			}
			action("导出项目包 · 不含密码").Disabled(f.locked).OnClick(func() { f.transfer(false) })
			action("导入项目包为独立副本").Disabled(f.locked).OnClick(func() { f.transfer(true) })
			cross := ui.NewSignal("")
			labeledInput("跨项目搜索编码", cross)
			caption(func() string {
				if cross.Get() == "" {
					return ""
				}
				var lines []string
				for _, s := range f.db.Sites {
					st := tableStore(filepath.Join(siteRoot(f.root, s.ID), "offline_tables"))
					v, e := os.ReadFile(filepath.Join(string(st), "index.json"))
					if e != nil {
						continue
					}
					t, _ := parseIndex(v)
					for _, b := range t {
						for _, r := range b.Slots {
							if strings.Contains(normalizedCode(r.Code), normalizedCode(cross.Get())) {
								lines = append(lines, s.Name+" "+r.Room+" "+r.Code)
							}
						}
					}
				}
				return strings.Join(lines, "\n")
			})
			caption(f.status)
		})
	})

	ui.Show(func() bool { return f.status.Get() != "" }, func() { caption(f.status) })
	query := ui.NewSignal("")
	room := ui.NewSignal("")
	note := ui.NewSignal("")
	state := ui.NewSignal("全部状态")
	code := ui.NewSignal("")
	newCode := ui.NewSignal("")
	keys := func() []string {
		r := f.results()
		var list []string
		for k, l := range f.spots() {
			if floor.Get() != "" && floor.Get() != l.floor || room.Get() != "" && room.Get() != l.room || !strings.Contains(k+" "+strings.ToUpper(l.label(k)), strings.ToUpper(strings.TrimSpace(query.Get()))) {
				continue
			}
			if state.Get() == "异常处理" {
				st := l.status(r[k])
				if st != "失败" && st != "待复查" && st != "位置冲突" && f.site.Checks[k].State != "有差异" && f.site.Issues[k].State != "待处理" && f.site.Issues[k].State != "待复测" {
					continue
				}
			} else if state.Get() != "全部状态" && state.Get() != l.status(r[k]) && !(state.Get() == "待核对" && f.site.Checks[k].State == "") && state.Get() != f.site.Checks[k].State && state.Get() != f.site.Issues[k].State {
				continue
			}
			list = append(list, k)
		}
		slices.Sort(list)
		return list
	}
	expand := ui.NewSignal(false)
	f.dashboard(floor, func(v string, show bool) {
		floor.Set(v)
		room.Set("")
		expand.Set(show)
		if show {
			rooms.ScrollIntoView(ui.ScrollIntoViewOptions{Align: s.Start})
		}
	}, scan, func() { network(floor.Get()) }, func(v string) {
		room.Set("")
		query.Set("")
		state.Set(v)
		expand.Set(false)
		devices.ScrollIntoView(ui.ScrollIntoViewOptions{Align: s.Start})
	})
	details := ui.NewSignal(false)
	quietAction("施工明细与重复检查").OnClick(func() { details.Set(!details.Get()) })
	ui.Show(details, func() {
		sectionCard("施工进度", func() {
			caption(func() string {
				f.rev.Get()
				r := f.results()
				counts := map[string]int{}
				areas := map[string][3]int{}
				var empty, filled int
				for _, t := range f.tables.Get() {
					for _, s := range t.Slots {
						if s.Code == "" {
							empty++
						} else {
							filled++
						}
					}
				}
				for k, l := range f.spots() {
					st := l.status(r[k])
					counts[st]++
					a := strings.TrimSpace(l.building + " " + l.floor)
					if a == "" {
						a = "未分楼层"
					}
					n := areas[a]
					n[0]++
					if st == "成功" {
						n[1]++
					}
					if f.site.Checks[k].State == "已核对" {
						n[2]++
					}
					areas[a] = n
				}
				var lines []string
				for a, n := range areas {
					line := fmt.Sprintf("%s · 登记 %d  配网成功 %d", a, n[0], n[1])
					if !f.site.HideChecks {
						line += fmt.Sprintf("  核对 %d", n[2])
					}
					lines = append(lines, line)
				}
				slices.Sort(lines)
				return fmt.Sprintf("%d 张表 · 已填 %d 行 · 空缺 %d · 重复 %d\n成功 %d · 失败 %d · 待复查 %d · 待配网 %d\n仅登记 %d · 位置冲突 %d\n", len(f.tables.Get()), filled, empty, filled-len(f.spots()), counts["成功"], counts["失败"], counts["待复查"], counts["待配网"], counts["仅登记"], counts["位置冲突"]) + strings.Join(lines, "\n")
			})
		})
	})
	rooms = action("按楼层查看房间进度").OnClick(func() { expand.Set(!expand.Get()) })
	ui.Show(expand, func() {
		type area struct {
			B, F, R             string
			Total, Filled, Done int
		}
		group := func(rooms bool) []area {
			counts := map[area]area{}
			results := f.results()
			for _, t := range f.tables.Get() {
				for _, v := range t.Slots {
					k := area{B: v.Building, F: v.Floor}
					if rooms {
						if v.Floor != floor.Get() {
							continue
						}
						k.R = v.Room
					}
					n, ok := counts[k]
					if !ok {
						n = k
					}
					n.Total++
					if v.Code != "" {
						n.Filled++
						if results[normalizedCode(v.Code)] == "成功" {
							n.Done++
						}
					}
					counts[k] = n
				}
			}
			var out []area
			for _, n := range counts {
				out = append(out, n)
			}
			slices.SortFunc(out, func(a, b area) int { return strings.Compare(a.B+a.F+a.R, b.B+b.F+b.R) })
			return out
		}
		ui.Row().Style(s.Wrap(true), s.Gap(6), s.Width(s.Fill)).Children(func() {
			ui.For(func() []area { return group(false) }, func(v area) area { return v }, func(v area) {
				action(fmt.Sprintf("%s %s · %d/%d", v.B, v.F, v.Filled, v.Total)).Style(s.Radius(16), s.MinHeight(36)).OnClick(func() { floor.Set(v.F); room.Set("") })
			})
		})
		cardTitle("房间进度")
		ui.Row().Style(s.Wrap(true), s.Gap(8), s.Width(s.Fill)).Children(func() {
			ui.For(func() []area { return group(true) }, func(v area) area { return v }, func(v area) {
				bg, fg := "#E9EFF8", "#475A75"
				if v.Done == v.Total {
					bg, fg = "#DAF6F0", "#087867"
				} else if v.Filled > 0 {
					bg, fg = "#E1EDFF", "#245FC8"
				}
				action(fmt.Sprintf("%s %s 房\n%d/%d 配网", v.B, v.R, v.Done, v.Total)).Style(s.Width(s.Percent(47)), s.MinHeight(68), s.Background(s.Hex(bg)), s.TextColor(s.Hex(fg))).OnClick(func() {
					room.Set(v.R)
					devices.ScrollIntoView(ui.ScrollIntoViewOptions{Align: s.Start})
					expand.Set(false)
					state.Set("全部状态")
					query.Set("")
				})
			})
		})
	})
	devices = sectionCard("设备与平台核对", func() {
		labeledInput("搜索编码、位置或型号", query)
		f.scanButton("扫码查询", query)
		labeledInput("楼层 · 留空不限", floor)
		labeledInput("房间 · 留空不限", room)
		ui.Select(state, []string{"全部状态", "异常处理", "成功", "待配网", "待核对", "失败", "待复查", "仅登记", "位置冲突", "已核对", "有差异", "待处理", "待复测", "已解决"})
		caption(func() string { return fmt.Sprintf("匹配 %d 台 · 点选设备维护", len(keys())) })
		limit := ui.NewSignal(12)
		ui.For(func() []string {
			spots := f.spots()
			r := f.results()
			ks := keys()
			var out []string
			for _, k := range ks[:min(len(ks), limit.Get())] {
				l := spots[k]
				line := k + "  " + l.label(k) + " · " + l.status(r[k])
				if !f.site.HideChecks {
					c := f.site.Checks[k]
					if c.State == "" {
						c.State = "待核对"
					}
					line += " " + c.State
				}
				line += " " + f.site.Issues[k].State
				out = append(out, line)
			}
			return out
		}, func(v string) string { return v }, func(v string) { actionRow(v).OnClick(func() { code.Set(strings.Fields(v)[0]) }) })
		ui.Show(func() bool { return len(keys()) > limit.Get() }, func() { action("显示更多").OnClick(func() { limit.Set(limit.Get() + 20) }) })
		f.option("隐藏平台人工标记", &f.site.HideChecks)
		ui.Show(func() bool { f.rev.Get(); return !f.site.HideChecks }, func() {
			confirm := ui.NewSignal("")
			action("标记筛选范围已核对").OnClick(func() { confirm.Set(strings.Join(keys(), " ")) })
			ui.Show(func() bool { return confirm.Get() != "" && confirm.Get() == strings.Join(keys(), " ") }, func() {
				primaryAction("确认全部核对").OnClick(func() { f.mark(keys(), "已核对", "", false); confirm.Set("") })
			})
		})
	})
	sectionCard("单台维护", func() {
		labeledInput("完整编码", code)
		key := func() string { return normalizedCode(code.Get()) }
		ui.Show(func() bool { _, ok := f.spots()[key()]; return ok }, func() {
			caption(func() string {
				f.rev.Get()
				var lines []string
				for _, e := range f.site.Log {
					if strings.Contains(e, key()) {
						lines = append(lines, e)
					}
				}
				for _, r := range f.records.Get() {
					if normalizedCode(r.Code) == key() {
						lines = append(lines, time.UnixMilli(r.Time).Format("01-02 15:04")+" "+r.Message)
					}
				}
				return strings.Join(lines, "\n")
			})
			labeledInput("故障备注或更换原因", note)
			ui.Show(func() bool { f.rev.Get(); return !f.site.HideChecks }, func() {
				for _, m := range []string{"已核对", "有差异", "待核对"} {
					action(m).OnClick(func() { f.mark([]string{key()}, m, note.Get(), false) })
				}
			})
			for _, m := range []string{"待处理", "待复测", "已解决"} {
				action(m).OnClick(func() { f.mark([]string{key()}, m, note.Get(), true) })
			}
			labeledInput("更换为新编码", newCode)
			f.scanButton("扫码填写新编码", newCode)
			dangerAction("确认更换并保留旧记录").Disabled(f.locked).OnClick(func() {
				if e := f.replace(key(), normalizedCode(newCode.Get()), note.Get()); e != nil {
					f.status.Set(e.Error())
					return
				}
				code.Set(normalizedCode(newCode.Get()))
				newCode.Set("")
			})
		})
		caption(f.status)
	})

}
func (f *field) replace(old, next, note string) error {
	if next == "" || strings.ContainsAny(next, "\t\n,，;；") {
		return fmt.Errorf("请填写有效编码")
	}
	if _, ok := f.spots()[next]; ok {
		return fmt.Errorf("新编码已登记")
	}
	t := f.tables.Get()
	idx := -1
	for i, b := range t {
		for j, r := range b.Slots {
			if normalizedCode(r.Code) == old {
				if idx >= 0 {
					return fmt.Errorf("多行重复，请先核对")
				}
				idx = i
				t = updateSlot(t, i, j, next, next, 0)
			}
		}
	}
	if idx < 0 {
		return fmt.Errorf("未找到旧编码")
	}
	if e := f.store.save(t); e != nil {
		return e
	}
	f.tables.Set(t)
	if f.site.Reset == nil {
		f.site.Reset = map[string]int64{}
	}
	f.site.Reset[next] = time.Now().UnixMilli()
	delete(f.site.Checks, next)
	delete(f.site.Issues, next)
	f.site.Queue = ""
	delete(f.site.Checks, old)
	f.mark([]string{old}, "已更换", next+" "+note, true)
	f.reopen(idx)
	return nil
}
func (f *field) importPanel(add func(string, func() (*workbook, error))) {
	sectionCard("导入与核对", func() {
		opts := ui.NewSignal(false)
		ui.Switch(opts, "手动指定工作表与列")
		sheet := ui.NewSignal("")
		header := ui.NewSignal("")
		cols := ui.NewSignal("")
		mixed := ui.NewSignal(false)
		quietAction("恢复本项目上次映射").OnClick(func() {
			m := f.site.Mapping
			opts.Set(true)
			sheet.Set(m.Sheet)
			header.Set(strconv.Itoa(m.Header))
			mixed.Set(m.Mixed)
			var parts []string
			for _, v := range []int{m.Building, m.Floor, m.Room, m.Bed, m.Code, m.Model} {
				if v < 0 {
					parts = append(parts, "-")
				} else if v == 0 {
					parts = nil
					break
				} else {
					parts = append(parts, columnName(v))
				}
			}
			cols.Set(strings.Join(parts, " "))
		})
		ui.Show(opts, func() {
			labeledInput("工作表名称 · 空为自动", sheet)
			labeledInput("表头行号", header)
			labeledInput("楼栋 楼层 房间 床位 编码 型号", cols)
			caption("按顺序输入列字母，如 - A B C D E，缺列填 -")
			ui.Switch(mixed, "允许无床位或纯编码清单")
		})
		msg := ui.NewSignal("")
		preview := ui.NewSignal[*workbook](nil)
		view := ui.Current()
		for i, title := range []string{"导入 Excel", "读取下载目录的导出表"} {
			action(title).Disabled(f.locked).OnClick(func() {
				m := mapping{}
				if opts.Get() {
					m.Sheet = strings.TrimSpace(sheet.Get())
					m.Mixed = mixed.Get()
					m.Header, _ = strconv.Atoi(header.Get())
					fields := strings.Fields(strings.ToUpper(cols.Get()))
					if len(fields) != 0 && len(fields) != 6 {
						msg.Set("请指定六列")
						return
					}
					dst := []*int{&m.Building, &m.Floor, &m.Room, &m.Bed, &m.Code, &m.Model}
					seen := map[int]bool{}
					for j, a := range fields {
						if a == "-" && j != 4 {
							*dst[j] = -1
							continue
						}
						n := 0
						for _, c := range a {
							if c < 'A' || c > 'Z' || n > 16384 {
								msg.Set("无效列")
								return
							}
							n = n*26 + int(c-'A'+1)
						}
						if seen[n] || n > 16384 {
							msg.Set("列重复或超出范围")
							return
						}
						seen[n] = true
						*dst[j] = n
					}
				}
				f.busy.Set(true)
				preview.Set(nil)
				go func() {
					w, e := pickMapped(i == 1, m)
					view.Post(func() {
						f.busy.Set(false)
						if e != nil {
							msg.Set(e.Error())
							return
						}
						if w == nil {
							msg.Set("已取消")
							return
						}
						preview.Set(w)
						msg.Set(f.diff(w))
					})
				}()
			})
		}
		caption(msg)
		quietAction("仅比对 · 关闭预览").OnClick(func() { msg.Set(""); preview.Set(nil) })
		ui.Show(func() bool { return preview.Get() != nil }, func() {
			primaryAction("确认另存为新表 · 不覆盖原表").Disabled(f.locked).OnClick(func() {
				w := preview.Get()
				f.site.Mapping = w.mapping
				f.persist()
				add("保存表格", func() (*workbook, error) { return w, nil })
				preview.Set(nil)
				msg.Set("")
			})
		})
	})
}
func (f *field) diff(w *workbook) string {
	old := f.spots()
	seen := map[string]bool{}
	var lines []string
	added, moved, repeat, empty := 0, 0, 0, 0
	for i, s := range w.slots {
		k := normalizedCode(s.code)
		if i < 5 {
			lines = append(lines, fmt.Sprintf("%d · %s %s %s %s %s", s.row, s.building, s.floor, s.room, s.bed, k))
		}
		if k == "" {
			empty++
			continue
		}
		if seen[k] {
			repeat++
			lines = append(lines, "表内重复 "+k)
		}
		seen[k] = true
		if l, ok := old[k]; !ok {
			added++
			lines = append(lines, "新增 "+k)
		} else if l.room != s.room || l.bed != s.bed || l.floor != s.floor || l.building != s.building {
			moved++
			lines = append(lines, "位置差异 "+k)
		}
	}
	missing := 0
	for k := range old {
		if !seen[k] {
			missing++
			if missing <= len(old) {
				lines = append(lines, "表中缺少 "+k)
			}
		}
	}
	return fmt.Sprintf("%s · %s · %d 行\n对比本项目：新增 %d，移位 %d，重复 %d，空缺 %d，缺少 %d\n", w.name, w.sheet, len(w.slots), added, moved, repeat, empty, missing) + strings.Join(lines, "\n")
}

func (f *field) scanButton(title string, target *ui.Signal[string]) {
	if f.window == nil {
		return
	}
	active := func() bool { return f.visible() && f.scanTarget.Get() == title }
	action(title).Disabled(f.locked).OnClick(func() { f.scanTarget.Set(title) })
	ui.Watch(f.visible, func(v, _ bool) {
		if !v {
			f.scanTarget.Set("")
		}
	})
	ui.Show(active, func() {
		pos := ui.NewSignal(&scanPosition{table: &workbook{slots: []slot{{row: 1}}}})
		closePanel := func() { f.scanTarget.Set("") }
		pref := *f.site
		pref.Continuous = true
		cameraScanPanel(f.window, pos, active, f.busy, f.status, closePanel, func(_ *scanPosition, v, raw string) { target.Set(v); closePanel() }, &pref)
	})
}
