package main

import (
	"image/color"
	"math"
	"testing"

	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
)

func TestFloatingBottomTabs(t *testing.T) {
	const height = 600
	const bottomInset = 26
	selected := ui.NewSignal(0)
	view := ui.NewTester(func() {
		safe := ui.Current().SafeArea()
		ui.Column().Style(s.Width(s.Fill), s.Height(s.Fill), s.Background(s.RGB(0, 0, 0))).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(safe.Get().Bottom) }, func() {
				ui.Box().Style(s.Height(1000), s.NoShrink(true))
				ui.Text("最后一项")
			})
			bottomTabs(selected, safe)
		})
	}, 360, height)
	view.SetInsets(24, 4, bottomInset, 4)

	tabs := []string{"项目", "入库", "配网", "设置"}
	for _, width := range []float32{240, 320, 430} {
		view.Resize(width, height)
		view.Frame()
		var first ui.Rect
		for i, label := range tabs {
			box, ok := view.Find(label)
			if !ok || box.W < 48 || box.H < 48 {
				t.Fatalf("%g DIPs: tab %q has invalid touch bounds %+v", width, label, box)
			}
			if i == 0 {
				first = box
			}
			if math.Abs(float64(box.W-first.W)) > 1 || box.Y != first.Y {
				t.Fatalf("%g DIPs: tab %q is misaligned: %+v vs %+v", width, label, box, first)
			}
			if err := view.Click(label); err != nil || selected.Get() != i {
				t.Fatalf("%g DIPs: cannot select %q: %v", width, label, err)
			}
		}
	}

	view.Resize(240, height)
	view.Frame()
	left := 4 + tabBarInset
	bottom := height - bottomInset - tabBarGap
	top := bottom - tabBarHeight
	img := view.Image()
	for _, sample := range [][2]int{{left + 1, top + 1}, {left - 1, top + 32}, {120, bottom + 2}} {
		if pixel := img.RGBAAt(sample[0], sample[1]); pixel != (color.RGBA{A: 255}) {
			t.Errorf("paint outside capsule at %v: %v", sample, pixel)
		}
	}
	if pixel := img.RGBAAt(120, top+2); pixel.R < 100 {
		t.Errorf("missing glass tint inside capsule: %v", pixel)
	}
	settings, _ := view.Find("设置")
	if pixel := img.RGBAAt(int(settings.Center().X), int(settings.Y)+3); pixel.B <= pixel.R {
		t.Errorf("missing active capsule around settings: %v", pixel)
	}

	view.Scroll(ui.Point{X: 120, Y: 150}, 0, 3000)
	view.Frame()
	last, ok := view.Find("最后一项")
	if !ok || last.Y < 24 || last.Y+last.H > float32(top-16) {
		t.Errorf("last item should clear the bar after scrolling: %+v", last)
	}

	view.SetInsets(24, 4, 280, 4)
	view.Frame()
	if _, ok := view.Find("入库"); ok {
		t.Fatal("tabs remained visible with the keyboard up")
	}
	view.SetInsets(24, 4, bottomInset, 4)
	view.Frame()
	if _, ok := view.Find("设置"); !ok || selected.Get() != len(tabs)-1 {
		t.Fatal("tabs did not restore the current selection after the keyboard closed")
	}
}
