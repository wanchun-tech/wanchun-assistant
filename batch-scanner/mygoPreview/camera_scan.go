package main

import (
	"context"
	"errors"
	"fmt"
	"runtime"
	"strings"
	"time"

	"github.com/egoist/mygo"
	"github.com/egoist/mygo/plugins/camera"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/scanner"
)

func cameraScanDialog(window func() *mygo.Window, open, busy *ui.Signal[bool], status *ui.Signal[string], apply func(string)) {
	ui.DialogBase(open, func(_, panel ui.Element) {
		view := ui.Current()
		preview := ui.NewSignal[*camera.Camera](nil)
		ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
		closed, finished := false, false
		var cam *camera.Camera
		active := func() bool { return !closed && !finished && open.Get() }
		ui.OnCleanup(func() {
			closed = true
			cancel()
			if cam != nil {
				cam.Destroy()
			}
			busy.Set(false)
			if !finished {
				status.Set("已取消扫码")
			}
		})
		fail := func(err error) {
			finished = true
			if errors.Is(err, errors.ErrUnsupported) {
				status.Set("当前设备不支持实时扫码，可从图片识别")
			} else {
				status.Set(fmt.Sprintf("无法打开相机：%v", err))
			}
			open.Set(false)
		}

		panel.Style(s.Width(s.Fill), s.Height(s.Fill), s.Background(s.Palette.Background), s.Padding(16), s.Gap(12))
		pageTitle("扫描二维码")
		ui.Show(func() bool { return preview.Get() == nil }, func() { caption("正在准备相机…") })
		ui.Show(func() bool { return preview.Get() != nil }, func() {
			ui.WebView(preview.Get()).Style(s.Width(s.Fill), s.Grow(1), s.MinHeight(0))
			caption("将二维码对准相机。若没有画面，可关闭后重试，或从图片识别。")
		})
		action("关闭相机").OnClick(func() { open.Set(false) })

		go func() {
			err := errors.ErrUnsupported
			if runtime.GOOS == "android" {
				err = scanner.RequestCameraAccess(ctx)
			}
			view.Post(func() {
				if !active() {
					return
				}
				if err != nil {
					fail(err)
					return
				}
				c, err := camera.New(window(), camera.Options{OnCode: func(code camera.Code) {
					raw := strings.TrimSpace(code.Text)
					if raw == "" {
						return
					}
					view.Post(func() {
						if active() {
							finished = true
							apply(raw)
							open.Set(false)
						}
					})
				}})
				if !active() {
					if c != nil {
						c.Destroy()
					}
					return
				}
				if err != nil {
					fail(err)
					return
				}
				cam = c
				preview.Set(c)
			})
		}()
	})
}
