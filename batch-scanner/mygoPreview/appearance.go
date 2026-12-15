package main

import (
	"github.com/egoist/mygo"
	"github.com/egoist/mygo/plugins/glass"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"
)

const (
	tabBarHeight = 64
	tabBarInset  = 8
	tabBarGap    = 10
	tabHeight    = 52
)

// keyboardInset is the bottom inset from which the keyboard is up and the
// tab bar hides.
const keyboardInset = 120

type tabBarGlass struct{ glass.Blur }

func (g tabBarGlass) PaintMaterial(p *ui.Painter, box ui.Rect, radii [4]float32) {
	g.Blur.PaintMaterial(p, box, radii)
	// Use the same rounded bounds for the white tint and the backdrop blur.
	if p.Theme().Dark {
		p.FillRadii(box, radii, s.RGBA(26, 39, 60, 0.92))
	} else {
		p.FillRadii(box, radii, s.RGBA(255, 255, 255, 0.82))
	}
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
	theme.Background = s.Hex("#F4F6FA")
	theme.Surface = surfaceTint
	theme.SurfaceHover = s.Hex("#EFEFF4")
	theme.SurfacePressed = s.Hex("#E9E9EE")
	theme.Border = s.Hex("#E9E9EE")
	theme.Text = s.Hex("#142343")
	theme.TextMuted = s.Hex("#64748B")
	theme.Accent = s.Hex("#2563EB")
	theme.AccentHover = s.Hex("#2978F2")
	theme.AccentPressed = s.Hex("#246BDB")
	theme.Focus = theme.Accent
	theme.Selection = accentTint
	theme.Success = s.Hex("#32C759")
	theme.Danger = s.Hex("#FF3B30")
	theme.FontSize = 16
	theme.Radius = 16
	dark := ui.DarkTheme()
	dark.Background = s.Hex("#101826")
	dark.Surface = s.Hex("#1E2B40")
	dark.Border = s.Hex("#30425C")
	dark.Accent = s.Hex("#548DFF")
	dark.FontSize = 16
	dark.Radius = 16
	ui.Current().SetThemes(theme, dark)

	fieldApp(window)
}
func panels(window func() *mygo.Window, f *field) {
	const (
		projects = iota
		inventory
		network
		settings
	)
	selected := ui.NewSignal(projects)
	var startCamera, scanNearby func()
	networkFloor := ui.NewSignal("")
	current := ui.NewSignal[*workbook](nil)
	safe := ui.Current().SafeArea()
	room := func() float32 { return tabPageBottom(safe.Get().Bottom) }
	ui.Column().Style(s.Width(s.Fill), s.Height(s.Fill)).Children(func() {
		ui.Row().Hidden(func() bool { return selected.Get() == projects }).Style(s.Padding(8, 16), s.Width(s.Fill)).Children(func() {
			cardTitle(func() string {
				f.rev.Get()
				n := f.site.Name
				if w := current.Get(); w != nil {
					n += " · " + w.name
				}
				return n
			})
		})
		tabPage(func() bool { return selected.Get() == projects }, room, func() {
			f.window = window
			f.visible = func() bool { return selected.Get() == projects }
			f.projectPage(func() { selected.Set(inventory); startCamera() }, func(v string) {
				if !f.radio.Get() {
					networkFloor.Set(v)
				}
				selected.Set(network)
			}, func() { selected.Set(settings) })
		})
		// Hidden keeps each panel's elements and lifecycle intact when switching.
		inventoryVisible := func() bool { return selected.Get() == inventory }
		tabPage(inventoryVisible, room, func() {
			inventoryView(window, current, inventoryVisible, f, &startCamera)
		})
		networkVisible := func() bool { return selected.Get() == network }
		tabPage(networkVisible, func() float32 { return room() + 76 }, func() {
			deviceTools(func() []string {
				var codes []string
				if w := current.Get(); w != nil {
					for _, slot := range w.slots {
						codes = append(codes, slot.code)
					}
				}
				return codes
			}, networkVisible, f, &scanNearby, networkFloor)
		})
		tabPage(func() bool { return selected.Get() == settings }, room, func() {
			settingsView()
		})
		networkDock(networkVisible, safe, f.radio, func() { scanNearby() })
		bottomTabs(selected, safe, func() { selected.Set(inventory); startCamera() })
	})
}

func tabPageBottom(inset float32) float32 {
	// MyGo keeps the end of the scrolling content above the system inset.
	if inset > keyboardInset {
		return 16
	}
	return 16 + tabBarHeight + tabBarGap
}

func tabPage(visible func() bool, bottom func() float32, content func()) {
	ui.ScrollView().Style(s.Grow(1), s.Width(s.Fill), s.MinHeight(0)).
		Role(ui.RoleTabPanel).Hidden(func() bool { return !visible() }).Children(func() {
		ui.Column().Style(s.Width(s.Fill), s.Padding(16), s.Gap(12), s.PaddingBottom(bottom)).Children(content)
	})
}

func bottomTabs(selected *ui.Signal[int], safe ui.Reader[ui.Insets], camera func()) {
	ctx := ui.Current()
	// Absolute offsets are relative to the app column inside MyGo's safe area.
	ui.Row().Role(ui.RoleTabList).Hidden(func() bool { return safe.Get().Bottom > keyboardInset }).
		Style(s.Position(s.Absolute), s.Left(tabBarInset), s.Right(tabBarInset), s.Bottom(tabBarGap),
			s.Height(tabBarHeight), s.Radius(tabBarHeight/2), s.Align(s.Center),
			s.Padding(0, 4), s.Gap(2), s.BorderWidth(1), s.BorderColor(s.RGBA(82, 98, 123, 0.23))).
		Material(tabBarGlass{glass.Blur{Radius: 20}}).Children(func() {
		for i, item := range []struct {
			label string
			icon  *ui.SVG
		}{{"项目", ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 20V4h8l2 3h8v13z"/></svg>`))}, {"入库", inventoryIcon}, {"配网", networkIcon}, {"设置", settingsIcon}} {
			if i == 2 {
				ui.Column().Role(ui.RoleButton).Label("扫码").OnClick(camera).Style(s.Width(48), s.Height(48), s.Radius(16), s.Background(s.Hex("#2563EB")), s.Align(s.Center), s.Justify(s.Center)).Children(func() {
					ui.Icon(ui.MustParseSVG([]byte(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M3 8V4h5m8 0h5v4m0 8v4h-5m-8 0H3v-4m0-4h18"/></svg>`))).Style(s.Width(26), s.Height(26), s.TextColor(s.Hex("#FFFFFF")))
				})
			}
			active := func() bool { return selected.Get() == i }
			color := func() s.Color {
				if active() {
					return s.Hex("#2563EB")
				}
				if ctx.Theme().Dark {
					return s.Hex("#C4D3E9")
				}
				return s.Hex("#71819A")
			}
			ui.Column().Role(ui.RoleTab).Label(item.label).Checked(active).OnClick(func() { selected.Set(i) }).
				Style(s.Grow(1), s.Basis(0), s.Height(tabHeight), s.Radius(tabHeight/2),
					s.Align(s.Center), s.Justify(s.Center), s.Gap(3), s.Background(func() s.Color {
						if active() {
							return s.Hex("#EAF2FF")
						}
						return s.Transparent
					})).
				Children(func() {
					ui.Icon(item.icon).Style(s.Width(21), s.Height(21), s.TextColor(color))
					ui.Text(item.label).Style(s.FontSize(13), s.FontWeight(s.Medium), s.NoWrap(true), s.TextColor(color))
				})
		}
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

func cardSurface() func() s.Color {
	ctx := ui.Current()
	return func() s.Color {
		if ctx.Theme().Dark {
			return s.Hex("#192539")
		}
		return s.Hex("#FFFFFF")
	}
}
func sectionCard(title string, content func()) ui.Element {
	return ui.Column().Style(s.Width(s.Fill), s.Padding(15), s.Gap(8), s.Radius(20),
		s.BorderWidth(1), s.BorderColor(s.Palette.Border), s.Background(cardSurface())).Children(func() {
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
		Style(s.MinHeight(52), s.Radius(16), s.BorderWidth(0), s.FontWeight(s.Semibold))
}

func action(label string) ui.Element {
	return labelled(ui.Button(""), label).
		Style(s.MinHeight(48), s.Radius(15), s.BorderWidth(0), s.TextColor(s.Palette.Text))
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
func networkDock(visible func() bool, safe ui.Reader[ui.Insets], busy *ui.Signal[bool], scan func()) {
	ui.Column().Hidden(func() bool { return !visible() || safe.Get().Bottom > keyboardInset }).Style(s.Position(s.Absolute), s.Left(14), s.Right(14), s.Bottom(tabBarGap+tabBarHeight+10), s.Padding(7), s.Radius(23), s.Background(cardSurface())).Children(func() {
		primaryAction("扫描附近设备").Style(s.Width(s.Fill)).Disabled(busy).OnClick(scan)
	})
}
