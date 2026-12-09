package main

import (
	"testing"

	"github.com/egoist/mygo/ui"
)

func TestCreateFormFieldNames(t *testing.T) {
	tester := ui.NewTester(func() {
		ui.Column().Children(func() {
			createTableForm(func(string, func() (*workbook, error)) {}, ui.NewSignal(false))
		})
	}, 480, 1600)
	for _, label := range []string{
		"表名", "房间数", "每房床数",
		"房号前缀", "房号起始序号", "房号补零位数", "房号后缀",
		"床号前缀", "床号起始序号", "床号补零位数", "床号后缀",
	} {
		if _, ok := tester.AccessByRole(ui.RoleTextField, label); !ok {
			t.Errorf("text field %q is missing its accessibility name", label)
		}
	}
}
