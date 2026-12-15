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
			bottomTabs(selected, safe, func() {})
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
			if !ok || box.W < min(48, (width-90)/4) || box.H < 48 {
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

func TestNetworkDockAndScan(t *testing.T) {
	selected := ui.NewSignal(2)
	busy := ui.NewSignal(false)
	scans, cameras := 0, 0
	v := ui.NewTester(func() {
		safe := ui.Current().SafeArea()
		ui.Column().Style(s.Width(s.Fill), s.Height(s.Fill)).Children(func() {
			tabPage(func() bool { return true }, func() float32 { return tabPageBottom(safe.Get().Bottom) + 76 }, func() { ui.Box().Style(s.Height(1600)); ui.Text("末项") })
			networkDock(func() bool { return selected.Get() == 2 }, safe, busy, func() { scans++ })
			bottomTabs(selected, safe, func() { cameras++ })
		})
	}, 390, 844)
	v.SetInsets(20, 0, 24, 0)
	for _, w := range []float32{320, 390, 430} {
		v.Resize(w, 844)
		for _, dy := range []float32{-3000, 3000} {
			v.Frame()
			v.Scroll(ui.Point{X: 120, Y: 160}, 0, dy)
			v.Frame()
			b, ok := v.Find("扫描附近设备")
			if !ok || math.Abs(float64(844-24-tabBarGap-tabBarHeight-b.Y-b.H-7-10)) > 1 {
				t.Fatalf("width %v, dock %+v", w, b)
			}
			if dy > 0 {
				last, ok := v.Find("末项")
				if !ok || last.Y+last.H > b.Y-7 {
					t.Fatalf("obscured %+v", last)
				}
			}
		}
	}
	v.Click("扫描附近设备")
	v.Click("扫码")
	if scans != 1 || cameras != 1 {
		t.Fatal(scans, cameras)
	}
	selected.Set(1)
	v.Frame()
	if _, ok := v.Find("扫描附近设备"); ok {
		t.Fatal("dock visible outside network tab")
	}
}
