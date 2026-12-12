package main

import (
	"testing"

	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
)

func testCameraPosition() *ui.Signal[*scanPosition] {
	w := &workbook{slots: []slot{{row: 2, room: "101", bed: "A"}, {row: 3, room: "102", bed: "B"}}}
	return ui.NewSignal(&scanPosition{table: w, index: 0})
}

func TestCameraResultEditor(t *testing.T) {
	feedback := 0
	position := testCameraPosition()
	var candidate *cameraScanDraft
	const raw = `{"deviceId":"SCAN-01"}`
	var confirmed [][2]string
	view := ui.NewTester(func() {
		candidate = newCameraScanDraft(position, func() { feedback++ })
		safe := ui.Current().SafeArea()
		ui.Column().Style(s.Height(s.Fill)).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(safe.Get().Bottom) }, func() {
				sectionCard("扫码登记", func() {
					cardTitle(position.Get().label())
					cameraResultEditor(candidate, position, func() bool { return false }, func() {}, func(_ *scanPosition, value, raw string) {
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
	position := testCameraPosition()
	var candidate *cameraScanDraft
	confirmed := false
	view := ui.NewTester(func() {
		candidate = newCameraScanDraft(position, func() { feedback++ })
		ui.Column().Style(s.Height(s.Fill)).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(0) }, func() {
				sectionCard("扫码登记", func() {
					cardTitle(position.Get().label())
					cameraResultEditor(candidate, position, func() bool { return false }, func() {}, func(*scanPosition, string, string) { confirmed = true })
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

func TestContinuousCameraRegistration(t *testing.T) {
	position := testCameraPosition()
	first := position.Get()
	busy := ui.NewSignal(false)
	var draft *cameraScanDraft
	var confirmed *scanPosition
	var registered, savedRaw string
	feedback := 0
	view := ui.NewTester(func() {
		ui.Show(func() bool { return position.Get() != nil }, func() {
			draft = newCameraScanDraft(position, func() { feedback++ })
			ui.Column().Children(func() {
				cardTitle(func() string { return position.Get().label() })
				cameraResultEditor(draft, position, busy.Get, func() {}, func(target *scanPosition, code, raw string) {
					confirmed, registered, savedRaw = target, code, raw
					busy.Set(true)
				})
			})
		})
	}, 360, 600)
	const firstRaw = `{"deviceId":"000021"}`
	originalDraft := draft
	queued := draft.generation
	if !draft.acceptLive(firstRaw, queued) {
		t.Fatal("first sticker was ignored")
	}
	draft.code.Set("000022")
	view.Frame()
	if err := view.Click("确认填入"); err != nil || confirmed != first || registered != "000022" || savedRaw != registered {
		t.Fatalf("first confirmation: %v, target %v, code %q, raw %q", err, confirmed, registered, savedRaw)
	}
	if !draft.present() || position.Get() != first {
		t.Fatal("the draft or target changed before the save finished")
	}
	// Failed saves leave the same draft editable for a retry.
	busy.Set(false)
	field, ok := view.AccessByRole(ui.RoleTextField, "设备编码")
	if !ok || field.Value != registered || field.Disabled {
		t.Fatalf("the draft was lost on save failure: %+v", field)
	}
	if err := view.Click("确认填入"); err != nil || !busy.Get() {
		t.Fatalf("failed save cannot be retried: %v", err)
	}

	nextTable := &workbook{slots: []slot{{row: 2, room: "101", bed: "A", code: registered}, first.table.slots[1]}}
	second := &scanPosition{table: nextTable, index: 1}
	position.Set(second)
	busy.Set(false)
	view.Frame()
	if draft != originalDraft || draft.present() || draft.code.Get() != "" {
		t.Fatal("advancing replaced the scanner or kept its old result")
	}
	if _, ok := view.Find("第 3 行 · 第 2/2 项\n房间 102 · 床位 B"); !ok {
		t.Fatal("the next room and bed are missing")
	}
	if draft.acceptLive("QUEUED", queued) || draft.acceptLive(" "+firstRaw, draft.generation) || feedback != 1 {
		t.Fatal("a queued result or the previous sticker was recognized for the new position")
	}
	if !draft.acceptLive("000023", draft.generation) || feedback != 2 {
		t.Fatal("the next sticker was ignored")
	}
	view.Frame()
	if err := view.Click("确认填入"); err != nil || confirmed != second || registered != "000023" {
		t.Fatalf("second confirmation: %v, target %v, code %q", err, confirmed, registered)
	}
}

func TestRegistrationEditorBlocksDuplicate(t *testing.T) {
	w := &workbook{slots: []slot{{row: 4, room: "302", bed: "02", code: "000042"}, {row: 5, room: "302", bed: "03"}}}
	candidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: func() {}}
	var confirmed [2]string
	view := ui.NewTester(func() {
		ui.Column().Children(func() {
			registrationEditor(candidate, func() *workbook { return w }, func() bool { return false }, nil, func(value, raw string) {
				confirmed = [2]string{value, raw}
			})
		})
	}, 360, 600)
	const warning = "该编码已在第 4 行 · 房间 302 · 床位 02"
	checkDuplicate := func() {
		t.Helper()
		if _, ok := view.Find(warning); !ok {
			t.Fatal("duplicate warning is missing its registered location")
		}
		button, ok := view.AccessByRole(ui.RoleButton, "确认填入")
		if !ok || !button.Disabled || confirmed != [2]string{} {
			t.Fatalf("the duplicate can be confirmed: %+v, %v", button, confirmed)
		}
	}
	candidate.code.Set(" 000042 ")
	checkDuplicate()
	candidate.show(`{"deviceId":"000042"}`)
	checkDuplicate()
	candidate.code.Set("000043")
	if _, ok := view.Find(warning); ok {
		t.Fatal("the duplicate warning remained after correcting the code")
	}
	if err := view.Click("确认填入"); err != nil || confirmed != [2]string{"000043", "000043"} {
		t.Fatalf("corrected confirmation: %v, %v", err, confirmed)
	}
}
