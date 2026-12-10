package main

import (
	"context"
	"fmt"
	"slices"
	"strings"
	"time"

	"github.com/egoist/mygo"
	"github.com/egoist/mygo/plugins/camera"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/scanner"
)

type scanPosition struct {
	table *workbook
	index int
}

func (p *scanPosition) matches(table *workbook) bool {
	return p != nil && p.table == table && p.index >= 0 && p.index == nextSlot(table)
}

func (p *scanPosition) label() string {
	slot := p.table.slots[p.index]
	label := fmt.Sprintf("第 %d 行 · 第 %d/%d 项\n房间 %s", slot.row, p.index+1, len(p.table.slots), slot.room)
	if slot.bed != "" {
		label += " · 床位 " + slot.bed
	}
	if slot.device != "" {
		label += "\n设备 " + slot.device
	}
	return label
}

func cameraScanPanel(window func() *mygo.Window, position *scanPosition, active func() bool,
	busy *ui.Signal[bool], status *ui.Signal[string], closePanel func(), confirm func(string, string),
) {
	view := ui.Current()
	preview := ui.NewSignal[*camera.Camera](nil)
	capturing := ui.NewSignal(false)
	candidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: mygo.Haptics.Light}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	var cam *camera.Camera
	var photoTimeout *time.Timer
	closed := false
	var scanGeneration uint64
	ui.OnCleanup(func() {
		closed = true
		cancel()
		if photoTimeout != nil {
			photoTimeout.Stop()
		}
		if cam != nil {
			cam.Destroy()
		}
	})
	canAccept := func() bool {
		return !closed && active() && !busy.Get() && !capturing.Get() && !candidate.present()
	}
	accept := func(raw string) {
		if !canAccept() || !candidate.accept(raw) {
			return
		}
		if slices.ContainsFunc(position.table.slots, func(s slot) bool { return s.code == candidate.code.Get() }) {
			status.Set("该设备编码已在当前表格中，请核对或修改后确认")
			return
		}
		status.Set("请核对位置与编码后确认")
	}
	capture := func() {
		if cam == nil || !canAccept() {
			return
		}
		c := cam
		scanGeneration++
		capturing.Set(true)
		status.Set("正在拍照识码…")
		finished := false
		timeout := time.AfterFunc(25*time.Second, func() {
			view.Post(func() {
				if finished || closed || !active() {
					return
				}
				finished = true
				closePanel()
				status.Set("拍照识码超时，已关闭相机。可重新扫码或从图片识别。")
			})
		})
		photoTimeout = timeout
		go func() {
			// Wait for the SDK reply even after closing the panel so the returned
			// JPEG can still be removed. Camera destruction unbinds ImageCapture.
			path, err := c.TakePhoto(context.Background())
			var raw string
			if err == nil {
				raw, err = scanner.ReadCameraPhoto(context.Background(), path)
			}
			view.Post(func() {
				if finished {
					return
				}
				finished = true
				timeout.Stop()
				if closed || !active() {
					return
				}
				capturing.Set(false)
				if !canAccept() {
					return
				}
				if err != nil {
					status.Set(fmt.Sprintf("拍照识码失败：%v。请靠近后重试，或关闭相机后从图片识别。", err))
					return
				}
				accept(raw)
			})
		}()
	}

	cardTitle(position.label())
	cameraResultEditor(candidate, func() bool { return closed || !active() || busy.Get() }, func() {
		scanGeneration++
		status.Set("请移开旧码后重新对准，也可拍照识码")
	}, confirm)
	ui.Show(func() bool { return preview.Get() != nil }, func() {
		cameraPreview(preview.Get()).Hidden(candidate.present)
	})
	actionPair(func() ui.Element {
		return quietAction("关闭相机").OnClick(closePanel)
	}, func() ui.Element {
		return action("拍照识码").Disabled(func() bool {
			return preview.Get() == nil || !canAccept()
		}).OnClick(capture)
	})

	go func() {
		err := scanner.RequestCameraAccess(ctx)
		view.Post(func() {
			if closed || !active() {
				return
			}
			if err != nil {
				closePanel()
				status.Set(fmt.Sprintf("无法打开相机：%v。可从图片识别。", err))
				return
			}
			c, err := camera.New(window(), camera.Options{OnCode: func(code camera.Code) {
				if !canAccept() {
					return
				}
				generation := scanGeneration
				view.Post(func() {
					if generation == scanGeneration {
						accept(code.Text)
					}
				})
			}})
			if err != nil {
				closePanel()
				status.Set(fmt.Sprintf("无法打开相机：%v。可从图片识别。", err))
				return
			}
			cam = c
			preview.Set(c)
			status.Set("请对准单个二维码。实时未读出时，可点拍照识码。")
		})
	}()
}

func cameraPreview(cameraView ui.NativeWebView) ui.Element {
	// CameraX PreviewView fills this square with an aspect-preserving center crop.
	return ui.WebView(cameraView).Style(s.Width(s.Fill), s.MaxWidth(360), s.AspectRatio(1), s.AlignSelf(s.Center))
}

type scanCandidate struct {
	raw, code *ui.Signal[string]
	feedback  func()
}

func (c scanCandidate) present() bool { return c.raw.Get() != "" }

func (c scanCandidate) accept(raw string) bool {
	return !c.present() && c.show(raw)
}

// show publishes a decoded result before requesting feedback. A new explicit
// image selection can replace a draft, while the camera accepts one per round.
func (c scanCandidate) show(raw string) bool {
	raw = strings.TrimSpace(raw)
	value := deviceCode(raw)
	if value == "" {
		return false
	}
	c.code.Set(value)
	c.raw.Set(raw)
	c.feedback()
	return true
}

func cameraResultEditor(candidate scanCandidate, unavailable func() bool, retry func(), confirm func(string, string)) {
	ui.Show(candidate.present, func() {
		deviceCodeInput(candidate.code, unavailable)
		actionPair(func() ui.Element {
			return quietAction("重新识别").Disabled(unavailable).OnClick(func() {
				if unavailable() || !candidate.present() {
					return
				}
				retry()
				candidate.raw.Set("")
			})
		}, func() ui.Element {
			return primaryAction("确认填入").Disabled(func() bool {
				return unavailable() || strings.TrimSpace(candidate.code.Get()) == ""
			}).OnClick(func() {
				value := strings.TrimSpace(candidate.code.Get())
				if !unavailable() && candidate.present() && value != "" {
					confirm(value, registrationRaw(value, candidate.raw.Get()))
				}
			})
		})
	})
}
