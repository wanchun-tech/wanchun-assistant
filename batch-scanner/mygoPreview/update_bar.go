package main

import (
	"context"
	"fmt"
	"time"

	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/update"
)

func rateLimitedNotice(message string) string {
	if message != "" {
		return message
	}
	return "GitHub 请求受限，请稍后重试"
}

func updateBar(view *ui.Context) func() {
	available := ui.NewSignal(update.Result{})
	notice := ui.NewSignal("")
	busy := ui.NewSignal(false)
	progress := ui.NewSignal(-1)
	source := ui.NewSignal("")
	cancelling := ui.NewSignal(false)
	reportFeedback := ui.NewSignal(false)

	run := func(install, automatic bool) {
		if busy.Get() {
			reportFeedback.Set(true)
			notice.Set("正在检查更新…")
			return
		}
		busy.Set(true)
		reportFeedback.Set(!automatic)
		if install {
			notice.Set("正在准备下载…")
		} else {
			available.Set(update.Result{})
			if !automatic {
				notice.Set("正在检查更新…")
			}
		}
		go func() {
			// 接口通道、发行页逐个源尝试和清单附件按测速顺序尝试各有自己的时限，
			// 直连超时时整体可能接近一分钟，留足时间再判定失败。
			timeout := 90 * time.Second
			if install {
				timeout = 11 * time.Minute
			}
			ctx, cancel := context.WithTimeout(context.Background(), timeout)
			defer cancel()
			if install {
				pollCtx, stopPolling := context.WithCancel(ctx)
				stopped := make(chan struct{})
				go func() {
					defer close(stopped)
					ticker := time.NewTicker(400 * time.Millisecond)
					defer ticker.Stop()
					for {
						select {
						case <-pollCtx.Done():
							return
						case <-ticker.C:
							current, err := update.Progress(pollCtx, false)
							if err == nil {
								view.Post(func() {
									progress.Set(current.Percent)
									source.Set(current.Source)
								})
							}
						}
					}
				}()
				result, err := update.Run(ctx, true)
				stopPolling()
				<-stopped
				view.Post(func() {
					progress.Set(-1)
					source.Set("")
					cancelling.Set(false)
					busy.Set(false)
					if err != nil {
						notice.Set(fmt.Sprintf("安装更新失败：%v", err))
					} else if result.Status == "rate_limited" {
						notice.Set(rateLimitedNotice(result.Message))
					} else {
						notice.Set(result.Message)
					}
				})
				return
			}

			result, err := update.Run(ctx, false)
			view.Post(func() {
				busy.Set(false)
				if result.Status == "available" {
					available.Set(result)
					notice.Set("发现新版本 " + result.Version)
					return
				}
				if !reportFeedback.Get() {
					return
				}
				switch {
				case err != nil:
					notice.Set(fmt.Sprintf("检查更新失败：%v", err))
				case result.Status == "no_release":
					notice.Set("暂无正式更新发行")
				case result.Status == "current":
					notice.Set("已是当前通道的最新版本")
				case result.Status == "unsupported":
					notice.Set("应用内更新适用于正式 ARM64 版")
				case result.Status == "rate_limited":
					notice.Set(rateLimitedNotice(result.Message))
				default:
					notice.Set("安卓更新状态无效")
				}
			})
		}()
	}

	run(false, true)
	return func() {
		quietAction("检查更新").Disabled(func() bool { return busy.Get() && reportFeedback.Get() }).
			OnClick(func() { run(false, false) })
		ui.Show(func() bool { return notice.Get() != "" }, func() {
			caption(func() string {
				if cancelling.Get() {
					return "正在取消下载…"
				}
				if percent := progress.Get(); percent >= 0 {
					if host := source.Get(); host != "" {
						return fmt.Sprintf("正在下载并校验更新 %d%%（%s）", percent, host)
					}
					return fmt.Sprintf("正在下载并校验更新 %d%%", percent)
				}
				return notice.Get()
			})
		})
		ui.Show(func() bool { return available.Get().Version != "" }, func() {
			ui.Show(func() bool { return available.Get().Notes != "" }, func() {
				caption(func() string { return available.Get().Notes })
			})
			action("下载并安装").Disabled(busy).OnClick(func() { run(true, false) })
		})
		ui.Show(func() bool { return progress.Get() >= 0 }, func() {
			action("取消下载").Disabled(cancelling).OnClick(func() {
				cancelling.Set(true)
				go func() {
					ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
					defer cancel()
					current, err := update.Progress(ctx, true)
					if err != nil || current.Percent < 0 {
						view.Post(func() { cancelling.Set(false) })
					}
				}()
			})
		})
	}
}
