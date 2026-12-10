use nsh_core::prelude::*;
use serde::Deserialize;

use crate::{jni_bridge, ui};

#[derive(Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
enum UpdateResult {
    Unsupported,
    NoRelease,
    Current,
    RateLimited,
    Available { version: String, notes: String },
    Finished { message: String },
}

pub(crate) fn update_bar() -> impl IntoElement {
    static STARTUP_CHECK: std::sync::Once = std::sync::Once::new();
    let busy = signal(false);
    let available = signal(false);
    let progress = signal(None::<i32>);
    let cancelling = signal(false);
    let notes = signal(String::new());
    let notice = signal(String::new());
    let show_feedback = signal(false);
    let run = move |install: bool, automatic: bool| {
        if busy.get() {
            if !automatic && !show_feedback.get() {
                show_feedback.set(true);
                notice.set("正在检查更新…".to_owned());
            }
            return;
        }
        busy.set(true);
        show_feedback.set(!automatic);
        if !install {
            available.set(false);
            notes.set(String::new());
        }
        let activity = if install {
            "正在准备下载…"
        } else {
            "正在检查更新…"
        };
        if !automatic {
            notice.set(activity.to_owned());
        }
        spawn(async move {
            let timer = install.then(|| {
                nsh_core::element::set_interval(std::time::Duration::from_millis(200), move || {
                    let percent =
                        jni_bridge::update_download_progress(false).filter(|value| *value >= 0);
                    if percent != progress.get() {
                        progress.set(percent);
                        if !cancelling.get() {
                            notice.set(match percent {
                                Some(100) => "正在校验并准备安装…".to_owned(),
                                Some(value) => format!("正在下载更新 {value}%"),
                                None => "正在等待安卓安装结果…".to_owned(),
                            });
                        }
                    }
                })
            });
            let result = jni_bridge::app_update(install).await;
            if let Some(timer) = timer {
                timer.cancel();
            }
            let result = result.and_then(|json| {
                serde_json::from_str::<UpdateResult>(&json)
                    .map_err(|_| "安卓更新状态无效".to_owned())
            });
            match result {
                Ok(UpdateResult::Unsupported) if show_feedback.get() => {
                    notice.set("此更新入口适用于安卓 8 及以上的正式 arm64-v8a 版".to_owned());
                }
                Ok(UpdateResult::NoRelease) if show_feedback.get() => {
                    notice.set("暂无正式更新发行".to_owned());
                }
                Ok(UpdateResult::Current) if show_feedback.get() => {
                    notice.set("已是当前通道的最新版本".to_owned());
                }
                Ok(UpdateResult::RateLimited) if show_feedback.get() => {
                    notice.set("GitHub 请求受限，请稍后重试".to_owned());
                }
                Ok(UpdateResult::Available {
                    version,
                    notes: release_notes,
                }) => {
                    notice.set(format!("发现新版本 {version}"));
                    notes.set(release_notes);
                    available.set(true);
                }
                Ok(UpdateResult::Finished { message }) => notice.set(message),
                Err(error) if show_feedback.get() => {
                    let operation = if install {
                        "更新操作"
                    } else {
                        "检查更新"
                    };
                    notice.set(format!("{operation}失败：{error}"));
                }
                _ => {}
            }
            progress.set(None);
            cancelling.set(false);
            busy.set(false);
        });
    };
    STARTUP_CHECK.call_once(|| run(false, true));

    view()
        .px_4()
        .pt_2()
        .gap_2()
        .child(when(
            move || !notice.get().is_empty(),
            move || {
                text(move || notice.get())
                    .text_size(px(13.0))
                    .text_color(move || nsh_base::theme().muted_foreground)
            },
        ))
        .child(when(
            move || !notes.get().is_empty(),
            move || {
                scroll().w_full().h(px(80.0)).child(
                    text(move || notes.get())
                        .text_size(px(13.0))
                        .text_color(move || nsh_base::theme().muted_foreground),
                )
            },
        ))
        .child(
            view()
                .flex_row()
                .gap_2()
                .child(
                    view()
                        .flex_1()
                        .child(ui::secondary_button("检查更新", move || {
                            run(false, false)
                        })),
                )
                .child(when(
                    move || available.get() && !busy.get(),
                    move || {
                        view()
                            .flex_1()
                            .child(ui::primary_button("下载并安装", move || {
                                run(true, false)
                            }))
                    },
                ))
                .child(when(
                    move || progress.get().is_some() && !cancelling.get(),
                    move || {
                        view()
                            .flex_1()
                            .child(ui::secondary_button("取消下载", move || {
                                if jni_bridge::update_download_progress(true)
                                    .is_some_and(|value| value >= 0)
                                {
                                    cancelling.set(true);
                                    notice.set("正在取消下载…".to_owned());
                                }
                            }))
                    },
                )),
        )
}
