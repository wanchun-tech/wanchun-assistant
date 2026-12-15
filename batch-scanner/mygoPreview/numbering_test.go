package main

import (
	"github.com/egoist/mygo/ui"
	"slices"
	"testing"
	"wanchun.local/mygo-preview/internal/scanner"
)

func TestFourOptions(t *testing.T) {
	for _, c := range []struct {
		rule numberingRule
		want []string
	}{
		{numberingRule{start: "3", width: "0", suffix: "楼", replaceFour: "3A"}, []string{"3楼", "3A楼", "5楼"}},
		{numberingRule{start: "3", width: "2", suffix: "床", replaceFour: "B"}, []string{"03床", "0B床", "05床"}},
		{numberingRule{start: "13", prefix: "4栋", width: "2", replaceFour: "3A"}, []string{"4栋13", "4栋13A", "4栋15"}},
		{numberingRule{start: "39", width: "0", skipFour: true}, []string{"39", "50", "51"}},
		{numberingRule{start: "44", width: "2", replaceFour: "A"}, []string{"AA", "A5", "A6"}},
	} {
		v, e := c.rule.labels(3)
		if e != nil || !slices.Equal(v, c.want) {
			t.Fatal(v, e)
		}
	}
	for _, r := range []string{"3", "4", " "} {
		if _, e := (numberingRule{start: "3", width: "0", replaceFour: r}).labels(3); e == nil {
			t.Fatal("accepted ambiguous replacement", r)
		}
	}
}
func TestMultiCodeChoice(t *testing.T) {
	items := ui.NewSignalFunc([]scanner.Choice{{Text: "000042", Kind: "Code 128", Position: "左上"}, {Text: "002", Kind: "二维码", Position: "右侧"}}, nil)
	chosen := ""
	v := ui.NewTester(func() { ui.Column().Children(func() { choicePanel(items, func(s string) { chosen = s }, func() {}) }) }, 390, 800)
	v.Frame()
	if chosen != "" {
		t.Fatal("auto selected")
	}
	if e := v.Click("左上 · Code 128 · 000042"); e != nil || chosen != "000042" || len(items.Get()) != 0 {
		t.Fatal(chosen, e)
	}
}
func TestMultiFloorForm(t *testing.T) {
	v := ui.NewTester(func() {
		ui.Column().Children(func() { createTableForm(func(string, func() (*workbook, error)) {}, ui.NewSignal(false)) })
	}, 430, 2600)
	v.Frame()
	if e := v.Click("按楼层批量建表"); e != nil {
		t.Fatal(e)
	}
	v.Frame()
	if _, ok := v.Find("楼层中的数字 4"); !ok {
		t.Fatal("no floor option")
	}
}
