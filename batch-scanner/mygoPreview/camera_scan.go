package main

import (
	"context"
	"fmt"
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
	if p == nil {
		return ""
	}
	slot := p.table.slots[p.index]
	label := fmt.Sprintf("第 %d 行 · 第 %d/%d 项\n%s", slot.row, p.index+1, len(p.table.slots), slot.locationLabel())
	if slot.device != "" {
		label += "\n设备 " + slot.device
	}
	return label
}

func (s slot) locationLabel() string {
	label := "房间 " + s.room
	if s.bed != "" {
		label += " · 床位 " + s.bed
	}
	return label
}

func cameraScanPanel(window func() *mygo.Window, position ui.Reader[*scanPosition], active func() bool,
	busy *ui.Signal[bool], status *ui.Signal[string], closePanel func(), confirm func(*scanPosition, string, string),
) {
	view := ui.Current()
	preview := ui.NewSignal[*camera.Camera](nil)
	capturing := ui.NewSignal(false)
	draft := newCameraScanDraft(position, mygo.Haptics.Light)
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	var cam *camera.Camera
	var photoTimeout *time.Timer
	closed := false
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
		return !closed && active() && !busy.Get() && !capturing.Get() && !draft.present()
	}
	capture := func() {
		if cam == nil || !canAccept() {
			return
		}
		c := cam
		draft.generation++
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
				if draft.accept(raw) {
					status.Set("请核对位置与编码后确认")
				}
			})
		}()
	}

	cameraResultEditor(draft, position, func() bool { return closed || !active() || busy.Get() }, func() {
		status.Set("请移开旧码后重新对准，也可拍照识码")
	}, confirm)
	ui.Show(func() bool { return preview.Get() != nil }, func() {
		cameraPreview(preview.Get()).Hidden(draft.present)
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
				generation := draft.generation
				view.Post(func() {
					if canAccept() && draft.acceptLive(code.Text, generation) {
						status.Set("请核对位置与编码后确认")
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

func (c scanCandidate) clear() {
	c.raw.Set("")
	c.code.Set("")
}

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

type cameraScanDraft struct {
	scanCandidate
	previousRaw string
	generation  uint64
}

func newCameraScanDraft(position ui.Reader[*scanPosition], feedback func()) *cameraScanDraft {
	candidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: feedback}
	draft := &cameraScanDraft{scanCandidate: candidate}
	ui.Watch(position.Get, func(next, previous *scanPosition) {
		if next != nil && previous != nil {
			// The previous sticker may still be in view after saving an edited code.
			draft.previousRaw = draft.raw.Get()
			draft.reset()
		}
	})
	return draft
}

func (d *cameraScanDraft) reset() {
	d.generation++
	d.clear()
}

func (d *cameraScanDraft) acceptLive(raw string, generation uint64) bool {
	return generation == d.generation && strings.TrimSpace(raw) != d.previousRaw && d.accept(raw)
}

func cameraResultEditor(draft *cameraScanDraft, position ui.Reader[*scanPosition], unavailable func() bool,
	onRetry func(), confirm func(*scanPosition, string, string),
) {
	ui.Show(draft.present, func() {
		target := position.Get()
		blocked := func() bool { return unavailable() || target != position.Get() || !draft.present() }
		registrationEditor(draft.scanCandidate, func() *workbook { return target.table }, blocked, func() {
			draft.reset()
			onRetry()
		}, func(value, raw string) { confirm(target, value, raw) })
	})
}
