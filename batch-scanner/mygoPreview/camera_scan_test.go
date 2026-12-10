package main

import (
	"testing"

	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
)

func TestCameraResultEditor(t *testing.T) {
	feedback := 0
	candidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: func() { feedback++ }}
	const raw = `{"deviceId":"SCAN-01"}`
	var confirmed [][2]string
	view := ui.NewTester(func() {
		safe := ui.Current().SafeArea()
		ui.Column().Style(s.Height(s.Fill)).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(safe.Get().Bottom) }, func() {
				sectionCard("扫码登记", func() {
					cardTitle("第 2 行 · 第 1/2 项\n房间 101 · 床位 A")
					cameraResultEditor(candidate, func() bool { return false }, func() {}, func(value, raw string) {
						confirmed = append(confirmed, [2]string{value, raw})
					})
				})
			})
		})
	}, 360, 600)
	click := func(label string) {
		t.Helper()
		if err := view.Click(label); err != nil {
			t.Fatal(err)
		}
	}
	if candidate.accept("  ") || feedback != 0 {
		t.Fatal("a blank recognition requested feedback")
	}
	if !candidate.accept(raw) || candidate.accept(raw) || feedback != 1 {
		t.Fatal("first recognition was ignored")
	}
	view.Frame()
	field, ok := view.AccessByRole(ui.RoleTextField, "设备编码")
	if !ok || field.Value != "SCAN-01" || field.Focused || field.ReadOnly || len(confirmed) != 0 {
		t.Fatalf("unexpected initial result field: %+v, confirmations: %v", field, confirmed)
	}

	click("设备编码")
	view.Key(ui.Cmd, ui.KeyA)
	view.Key(0, ui.KeyBackspace)
	if candidate.accept("LATE-02") {
		t.Fatal("a late recognition replaced the cleared draft")
	}
	view.Frame()
	field, ok = view.AccessByRole(ui.RoleTextField, "设备编码")
	if !ok || field.Value != "" || !field.Focused {
		t.Fatalf("cleared result lost its field or focus: %+v", field)
	}
	button, ok := view.AccessByRole(ui.RoleButton, "确认填入")
	if !ok || !button.Disabled {
		t.Fatalf("empty result can be confirmed: %+v", button)
	}
	view.Type("   ")
	button, _ = view.AccessByRole(ui.RoleButton, "确认填入")
	if !button.Disabled {
		t.Fatal("whitespace-only result can be confirmed")
	}
	view.Type("EDIT-03  ")
	view.Key(0, ui.KeyEnter)
	if len(confirmed) != 0 {
		t.Fatal("editing confirmed the result without a button press")
	}

	view.SetInsets(24, 0, 340, 0)
	view.Frame()
	view.Scroll(ui.Point{X: 180, Y: 175}, 0, 150)
	view.Frame()
	click("确认填入")
	if len(confirmed) != 1 || confirmed[0] != [2]string{"EDIT-03", "EDIT-03"} || feedback != 1 {
		t.Fatalf("edited confirmation = %v, feedback count = %d", confirmed, feedback)
	}

	view.SetInsets(24, 0, 0, 0)
	view.Frame()
	click("重新识别")
	if candidate.present() || !candidate.accept(raw) {
		t.Fatal("retry did not reopen recognition")
	}
	view.Frame()
	click("确认填入")
	if len(confirmed) != 2 || confirmed[1] != [2]string{"SCAN-01", raw} || feedback != 2 {
		t.Fatalf("retried confirmation = %v, feedback count = %d", confirmed, feedback)
	}
}

func TestCameraPreviewLayout(t *testing.T) {
	feedback := 0
	candidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: func() { feedback++ }}
	confirmed := false
	view := ui.NewTester(func() {
		ui.Column().Style(s.Height(s.Fill)).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(0) }, func() {
				sectionCard("扫码登记", func() {
					cardTitle("第 2 行 · 第 1/2 项\n房间 101 · 床位 A")
					cameraResultEditor(candidate, func() bool { return false }, func() {}, func(string, string) { confirmed = true })
					cameraPreview(nil).Label("相机预览").Hidden(candidate.present)
				})
			})
		})
	}, 300, 650)
	checkSquare := func(width, want float32) {
		t.Helper()
		preview, ok := view.Find("相机预览")
		if !ok || preview.W != want || preview.H != want || preview.X != (width-want)/2 {
			t.Fatalf("preview at width %v: %+v, want centered %v × %v", width, preview, want, want)
		}
	}
	checkSquare(300, 236)
	view.Resize(760, 480)
	checkSquare(760, 360)

	view.Resize(760, 140)
	view.Scroll(ui.Point{X: 380, Y: 100}, 0, 300)
	if !candidate.accept("PHOTO-01") {
		t.Fatal("recognition was ignored after rotating")
	}
	view.Frame()
	view.Scroll(ui.Point{X: 380, Y: 100}, 0, 150)
	if err := view.Click("确认填入"); err != nil || !confirmed || feedback != 1 {
		t.Fatalf("confirmation after scrolling: %v, confirmed = %v, feedback count = %d", err, confirmed, feedback)
	}
}
