package main

import (
	"github.com/egoist/mygo"
	"github.com/egoist/mygo/plugins/glass"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
)

// tabBarHeight is the height of the tab bar above the system navigation
// bar, which it continues behind.
const tabBarHeight = 64

// keyboardInset is the bottom inset from which the keyboard is up and the
// tab bar hides.
const keyboardInset = 120

// tabBarMaterial is the glass of the tab bar: what the pages scroll under
// it shows through it, blurred. Of the plugin's materials, Blur was the one
// that read as glass on Android: Glass frosts as much and bends what is
// near the bar's ends, which a bar along the window's edge has no use for,
// and ScrollEdge Hard lays the background over what shows through so
// little of the content is left to see.
func tabBarMaterial() ui.Material {
	return glass.Blur{Radius: 20}
}

// tabBarTint is the white veil over the blur, which keeps the labels
// readable over dark content.
func tabBarTint() s.Color {
	return s.RGBA(255, 255, 255, 0.35)
}

var (
	surfaceTint   = s.Hex("#F6F6F9")
	accentTint    = s.Hex("#EAF2FF")
	inventoryIcon = ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3.5" y="4.5" width="17" height="15" rx="3"/><path d="M3.5 9.5h17M9 9.5v10m0-5h11.5"/></svg>`))
	networkIcon   = ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><path d="M3.5 8.5a13.5 13.5 0 0 1 17 0M6.5 12a8.7 8.7 0 0 1 11 0m-8 3.5a4 4 0 0 1 5 0"/><circle cx="12" cy="19" r="1" fill="currentColor" stroke="none"/></svg>`))
	settingsIcon  = ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1 0 2.83 2 2 0 0 1-2.83 0l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-2 2 2 2 0 0 1-2-2v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83 0 2 2 0 0 1 0-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1-2-2 2 2 0 0 1 2-2h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 0-2.83 2 2 0 0 1 2.83 0l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 2-2 2 2 0 0 1 2 2v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 0 2 2 0 0 1 0 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 2 2 2 2 0 0 1-2 2h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>`))
)

func appView(window func() *mygo.Window) {
	theme := ui.LightTheme()
	theme.Background = s.Hex("#F1F1F4")
	theme.Surface = surfaceTint
	theme.SurfaceHover = s.Hex("#EFEFF4")
	theme.SurfacePressed = s.Hex("#E9E9EE")
	theme.Border = s.Hex("#E9E9EE")
	theme.Text = s.Hex("#191919")
	theme.TextMuted = s.Hex("#8A8A8E")
	theme.Accent = s.Hex("#3482FF")
	theme.AccentHover = s.Hex("#2978F2")
	theme.AccentPressed = s.Hex("#246BDB")
	theme.Focus = theme.Accent
	theme.Selection = accentTint
	theme.Success = s.Hex("#32C759")
	theme.Danger = s.Hex("#FF3B30")
	theme.FontSize = 16
	theme.Radius = 16
	ui.Current().SetTheme(theme)

	const (
		inventory = iota
		network
		settings
	)
	selected := ui.NewSignal(inventory)
	current := ui.NewSignal[*workbook](nil)
	safe := ui.Current().SafeArea()
	// The bar floats over the pages, which scroll under it: they end with
	// as much room as it covers, and none while the keyboard hides it.
	room := func() float32 {
		if safe.Get().Bottom > keyboardInset {
			return 16
		}
		return 16 + tabBarHeight + safe.Get().Bottom
	}
	ui.Column().Style(s.Width(s.Fill), s.Height(s.Fill)).Children(func() {
		// Hidden keeps each panel's elements and lifecycle intact when switching.
		inventoryVisible := func() bool { return selected.Get() == inventory }
		tabPage(inventoryVisible, room, func() {
			inventoryView(window, current, inventoryVisible)
		})
		networkVisible := func() bool { return selected.Get() == network }
		tabPage(networkVisible, room, func() {
			deviceTools(func() []string {
				var codes []string
				if w := current.Get(); w != nil {
					for _, slot := range w.slots {
						codes = append(codes, slot.code)
					}
				}
				return codes
			}, networkVisible)
		})
		tabPage(func() bool { return selected.Get() == settings }, room, func() {
			settingsView()
		})
		bottomTabs(selected, safe)
	})
}

func tabPage(visible func() bool, bottom func() float32, content func()) {
	ui.ScrollView().Style(s.Grow(1), s.Width(s.Fill), s.MinHeight(0)).
		Role(ui.RoleTabPanel).Hidden(func() bool { return !visible() }).Children(func() {
		ui.Column().Style(s.Width(s.Fill), s.Padding(16), s.Gap(16), s.PaddingBottom(bottom)).Children(content)
	})
}

func bottomTabs(selected *ui.Signal[int], safe ui.Reader[ui.Insets]) {
	// The bar floats over the pages, which scroll under it and show through
	// it blurred, and continues behind the system navigation bar: MyGo
	// already insets the layout.
	ui.Box().Role(ui.RoleTabList).Hidden(func() bool { return safe.Get().Bottom > keyboardInset }).
		Style(s.Position(s.Absolute), s.Left(0), s.Right(0), s.Bottom(0),
			s.Height(func() float32 { return tabBarHeight + safe.Get().Bottom }),
			s.BorderWidth(1, 0, 0, 0), s.BorderColor(s.Hex("#E9E9EE"))).
		Material(tabBarMaterial()).Children(func() {
		ui.Box().Style(s.Position(s.Absolute), s.Left(0), s.Right(0), s.Top(0), s.Bottom(0),
			s.Background(tabBarTint()))
		ui.Row().Style(s.Width(s.Fill), s.Height(tabBarHeight)).Children(func() {
			for i, item := range []struct {
				label string
				icon  *ui.SVG
			}{{"入库", inventoryIcon}, {"配网", networkIcon}, {"设置", settingsIcon}} {
				active := func() bool { return selected.Get() == i }
				color := func() s.Color {
					if active() {
						return s.Palette.Accent
					}
					return s.Palette.TextMuted
				}
				ui.Column().Role(ui.RoleTab).Label(item.label).Checked(active).OnClick(func() { selected.Set(i) }).
					Style(s.Grow(1), s.Basis(0), s.Height(tabBarHeight), s.Align(s.Center), s.Justify(s.Center), s.Gap(4)).
					Children(func() {
						ui.Row().Style(s.Width(56), s.Height(28), s.Radius(14), s.Align(s.Center), s.Justify(s.Center),
							s.Background(func() s.Color {
								if active() {
									return accentTint
								}
								return s.RGBA(255, 255, 255, 0)
							})).Children(func() {
							ui.Icon(item.icon).Style(s.Width(22), s.Height(22), s.TextColor(color))
						})
						ui.Text(item.label).Style(s.FontSize(13), s.FontWeight(s.Medium), s.TextColor(color))
					})
			}
		})
	})
}

func pageTitle(title string) {
	ui.Text(title).Style(s.FontSize(28), s.FontWeight(s.Semibold))
}

func cardTitle[V ui.StringValue](title V) ui.Element {
	return ui.Text(title).Style(s.FontSize(17), s.FontWeight(s.Medium))
}

func caption[V ui.StringValue](label V) ui.Element {
	return ui.Text(label).Style(s.FontSize(13), s.TextColor(s.Palette.TextMuted))
}

func sectionCard(title string, content func()) {
	ui.Column().Style(s.Width(s.Fill), s.Padding(16), s.Gap(8), s.Radius(20),
		s.Background(s.RGB(255, 255, 255))).Children(func() {
		if title != "" {
			ui.Text(title).Style(s.FontSize(20), s.FontWeight(s.Semibold))
		}
		content()
	})
}

// The buttons carry their own text, which wraps to two lines and ends in
// "…" there: a built-in button label stays on one line and runs out of a
// narrow button, as a long table name does.
func labelled(el ui.Element, label string) ui.Element {
	return el.Label(label).Children(func() {
		ui.Text(label).Style(s.MaxLines(2), s.BreakAll(true), s.TextAlign(s.Center))
	})
}

func primaryAction(label string) ui.Element {
	return labelled(ui.PrimaryButton(""), label).
		Style(s.MinHeight(52), s.Radius(26), s.BorderWidth(0), s.FontWeight(s.Semibold))
}

func action(label string) ui.Element {
	return labelled(ui.Button(""), label).
		Style(s.MinHeight(48), s.Radius(24), s.BorderWidth(0), s.TextColor(s.Palette.Text))
}

func actionRow(label string) ui.Element {
	return action(label).Style(s.MinHeight(56), s.Radius(16))
}

// actionPair puts two secondary actions side by side, so a group of them
// does not stack into a wall of identical bars.
func actionPair(left, right func() ui.Element) ui.Element {
	return ui.Row().Style(s.Width(s.Fill), s.Gap(8)).Children(func() {
		for _, item := range []func() ui.Element{left, right} {
			item().Style(s.Grow(1), s.Basis(0))
		}
	})
}

func dangerAction(label string) ui.Element {
	return action(label).Style(s.Background(s.Hex("#FFF1F0")), s.TextColor(s.Palette.Danger))
}

func quietAction(label string) ui.Element {
	return action(label).Style(s.Background(s.RGBA(255, 255, 255, 0)), s.FontSize(13), s.TextColor(s.Palette.TextMuted))
}
