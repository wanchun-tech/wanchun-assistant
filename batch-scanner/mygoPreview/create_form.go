package main

import (
	"fmt"
	"strings"

	s "github.com/egoist/mygo/style"

	"github.com/egoist/mygo/ui"
)

func labeledInput(label string, value *ui.Signal[string]) ui.Element {
	labelText := caption(label)
	return ui.TextInput(value).LabelledBy(labelText).Style(s.MinHeight(48))
}

func createTableForm(add func(string, func() (*workbook, error)), busy *ui.Signal[bool]) {
	name := ui.NewSignal("")
	building, floor, model, custom := ui.NewSignal(""), ui.NewSignal(""), ui.NewSignal(""), ui.NewSignal("")
	rooms := ui.NewSignal("")
	beds := ui.NewSignal("2")
	hasBeds := ui.NewSignal(true)
	preview := ui.NewSignal("")
	labeledInput("表名", name).Disabled(busy)
	labeledInput("楼栋（可选）", building)
	multi := ui.NewSignal(false)
	ui.Switch(multi, "按楼层批量建表").Disabled(busy)
	ui.Show(func() bool { return !multi.Get() }, func() { labeledInput("单层名称（如 3A楼）", floor) })
	count := ui.NewSignal("1")
	join := ui.NewSignal(true)
	var floorRule func() numberingRule
	ui.Show(multi, func() {
		labeledInput("实际楼层数", count)
		floorRule = numberingFields("楼层", "楼", busy)
		ui.Switch(join, "房号自动带楼层编号（如 3A01）")
		caption("房间数按每层计算。手动清单也会逐层套用。")
	})
	labeledInput("设备型号（可选）", model)
	caption("可直接编辑每行：房号 床号 型号。无床位填 -，有内容时优先使用下表。")
	ui.TextArea(custom).Lines(2, 6)
	labeledInput("房间数", rooms).Disabled(busy)
	roomRule := numberingFields("房号", "", busy)
	ui.Switch(hasBeds, "包含床位").Disabled(busy)
	labeledInput("每房床数", beds).Disabled(func() bool { return busy.Get() || !hasBeds.Get() })
	bedRule := numberingFields("床号", "床", busy)

	labels := func() ([]string, []string, error) {
		roomCount, err := tableCount(rooms.Get())
		if err != nil {
			return nil, nil, fmt.Errorf("房间数：%w", err)
		}
		roomLabels, err := roomRule().labels(roomCount)
		if err != nil || !hasBeds.Get() {
			return roomLabels, nil, err
		}
		bedCount, err := tableCount(beds.Get())
		if err != nil {
			return nil, nil, fmt.Errorf("每房床数：%w", err)
		}
		if roomCount*bedCount > maxTableRows {
			return nil, nil, fmt.Errorf("最多 %d 个登记位置", maxTableRows)
		}
		bedLabels, err := bedRule().labels(bedCount)
		return roomLabels, bedLabels, err
	}
	floors := func() ([]string, []string, error) {
		if !multi.Get() {
			return []string{floor.Get()}, []string{""}, nil
		}
		n, e := tableCount(count.Get())
		if e != nil {
			return nil, nil, e
		}
		rule := floorRule()
		fl, e := rule.labels(n)
		if e != nil {
			return nil, nil, e
		}
		rule.prefix = ""
		rule.suffix = ""
		prefixes, e := rule.labels(n)
		if !join.Get() {
			clear(prefixes)
		}
		return fl, prefixes, e
	}
	action("生成可编辑房间清单").Disabled(busy).OnClick(func() {
		roomLabels, bedLabels, err := labels()
		if err != nil {
			preview.Set(err.Error())
			return
		}
		var lines []string
		for _, r := range roomLabels {
			if len(bedLabels) == 0 {
				lines = append(lines, r+" -")
			} else {
				for _, b := range bedLabels {
					lines = append(lines, r+" "+b)
				}
			}
		}
		manualText := strings.Join(lines, "\n")
		custom.Set(manualText)
		preview.Set(fmt.Sprintf("%s 至 %s · %d 个位置", roomLabels[0], roomLabels[len(roomLabels)-1], len(roomLabels)*max(1, len(bedLabels))))
	})
	caption(func() string {
		fl, prefix, e := floors()
		if e != nil {
			return e.Error()
		}
		rs, bs, e := labels()
		if strings.TrimSpace(custom.Get()) != "" {
			rs = nil
			bs = nil
			for _, line := range strings.Split(custom.Get(), "\n") {
				if p := strings.Fields(line); len(p) > 0 {
					rs = append(rs, p[0])
					if len(p) > 1 && p[1] != "-" {
						rs[len(rs)-1] += " / " + p[1]
					}
				}
			}
			e = nil
		}
		if e != nil || len(rs) == 0 {
			return "填写房间数或手动清单后预览"
		}
		var parts []string
		for i := range min(len(fl), 6) {
			parts = append(parts, fl[i]+" "+prefix[i]+rs[0])
		}
		return fmt.Sprintf("预览 · %d 个位置\n%s\n每层：%s\n床位：%s", len(fl)*len(rs)*max(1, len(bs)), strings.Join(parts, " · "), strings.Join(rs[:min(8, len(rs))], "、"), strings.Join(bs[:min(8, len(bs))], "、"))
	})
	caption(preview)
	primaryAction("创建 XLSX").Disabled(busy).OnClick(func() {
		titleText, bld, fl, kind, manual := name.Get(), building.Get(), floor.Get(), model.Get(), strings.TrimSpace(custom.Get())
		if multi.Get() || manual != "" || bld != "" || fl != "" || kind != "" {
			var rows = [][]string{{"楼栋", "楼层", "房间号", "床位号", "设备型号", "设备编码"}}
			if manual != "" {
				for _, line := range strings.Split(manual, "\n") {
					p := strings.Fields(line)
					if len(p) == 0 {
						continue
					}
					bed, typ := "", kind
					if len(p) > 1 && p[1] != "-" {
						bed = p[1]
					}
					if len(p) > 2 {
						typ = strings.Join(p[2:], " ")
					}
					rows = append(rows, []string{bld, fl, p[0], bed, typ, ""})
				}
			} else {
				rs, bs, e := labels()
				if e != nil {
					preview.Set(e.Error())
					return
				}
				if len(bs) == 0 {
					bs = []string{""}
				}
				for _, r := range rs {
					for _, b := range bs {
						rows = append(rows, []string{bld, fl, r, b, kind, ""})
					}
				}
			}
			if len(rows) < 2 || len(rows) > maxTableRows+1 {
				preview.Set("请核对登记位置数量")
				return
			}
			if multi.Get() {
				fls, prefix, e := floors()
				if e != nil {
					preview.Set(e.Error())
					return
				}
				if len(fls) > maxTableRows/(len(rows)-1) {
					preview.Set("总位置不能超过 10000")
					return
				}
				base := rows[1:]
				rows = [][]string{rows[0]}
				for i, l := range fls {
					for _, r := range base {
						rows = append(rows, []string{bld, l, prefix[i] + r[2], r[3], r[4], ""})
					}
				}
			}
			add("正在创建表格", func() (*workbook, error) {
				if _, e := makeWorkbook(titleText, []string{"1"}, nil); e != nil {
					return nil, e
				}
				return makeRows(strings.TrimSuffix(titleText, ".xlsx"), nil, nil, rows)
			})
			return
		}
		roomLabels, bedLabels, err := labels()
		if err != nil {
			preview.Set(err.Error())
			return
		}
		title := name.Get()
		add("正在创建表格", func() (*workbook, error) {
			return makeWorkbook(title, roomLabels, bedLabels)
		})
	})
}

func numberingFields(label, ending string, busy *ui.Signal[bool]) func() numberingRule {
	prefix := ui.NewSignal("")
	start := ui.NewSignal("1")
	w := "2"
	if label == "楼层" {
		w = "0"
	}
	width := ui.NewSignal(w)
	suffix := ui.NewSignal(ending)
	mode := ui.NewSignal("保留 4")
	custom := ui.NewSignal("3A")
	labeledInput(label+"前缀", prefix).Disabled(busy)
	labeledInput(label+"起始序号", start).Disabled(busy)
	labeledInput(label+"补零位数", width).Disabled(busy)
	labeledInput(label+"后缀", suffix).Disabled(busy)
	caption(label + "中的数字 4")
	ui.Select(mode, []string{"保留 4", "跳过含 4 的序号", "用 3A 替代 4", "自定义替代"})
	ui.Show(func() bool { return mode.Get() == "自定义替代" }, func() { labeledInput(label+"替代内容", custom) })
	caption(func() string {
		if mode.Get() == "保留 4" {
			return ""
		}
		if mode.Get() == "跳过含 4 的序号" {
			return "3、5、6… 保持实际数量"
		}
		v := "3A"
		if mode.Get() == "自定义替代" {
			v = custom.Get()
		}
		return "仅替换流水号：04 → 0" + v + "，14 → 1" + v
	})
	return func() numberingRule {
		v := ""
		switch mode.Get() {
		case "用 3A 替代 4":
			v = "3A"
		case "自定义替代":
			v = custom.Get()
			if v == "" {
				v = " "
			}
		}
		return numberingRule{prefix.Get(), start.Get(), width.Get(), suffix.Get(), mode.Get() == "跳过含 4 的序号", v}
	}
}
