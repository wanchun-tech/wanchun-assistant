package main

import (
	"fmt"

	s "github.com/egoist/mygo/style"

	"github.com/egoist/mygo/ui"
)

func labeledInput(label string, value *ui.Signal[string]) ui.Element {
	labelText := caption(label)
	return ui.TextInput(value).LabelledBy(labelText).Style(s.MinHeight(48))
}

func createTableForm(add func(string, func() (*workbook, error)), busy *ui.Signal[bool]) {
	name := ui.NewSignal("")
	rooms := ui.NewSignal("")
	beds := ui.NewSignal("2")
	hasBeds := ui.NewSignal(true)
	preview := ui.NewSignal("")
	labeledInput("表名", name).Disabled(busy)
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
	action("预览编号").Disabled(busy).OnClick(func() {
		roomLabels, bedLabels, err := labels()
		if err != nil {
			preview.Set(err.Error())
			return
		}
		preview.Set(fmt.Sprintf("%s 至 %s · %d 个位置", roomLabels[0], roomLabels[len(roomLabels)-1], len(roomLabels)*max(1, len(bedLabels))))
	})
	caption(preview)
	primaryAction("创建 XLSX").Disabled(busy).OnClick(func() {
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
	width := ui.NewSignal("2")
	suffix := ui.NewSignal(ending)
	skip := ui.NewSignal(false)
	labeledInput(label+"前缀", prefix).Disabled(busy)
	labeledInput(label+"起始序号", start).Disabled(busy)
	labeledInput(label+"补零位数", width).Disabled(busy)
	labeledInput(label+"后缀", suffix).Disabled(busy)
	ui.Switch(skip, label+"跳过含 4 的序号").Disabled(busy)
	return func() numberingRule {
		return numberingRule{prefix.Get(), start.Get(), width.Get(), suffix.Get(), skip.Get()}
	}
}
