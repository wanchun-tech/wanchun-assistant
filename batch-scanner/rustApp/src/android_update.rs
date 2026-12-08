use nsh_core::prelude::*;
use serde::Deserialize;

use crate::{jni_bridge, ui};

#[derive(Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
enum UpdateResult {
    Unconfigured,
    Current,
    Available {
        version: String,
        notes: String,
        browser: bool,
    },
    Opened {
        message: String,
    },
}

#[derive(Clone, Copy)]
enum UpdateAction {
    OpenReleasePage,
    InstallPreview,
}

pub(crate) fn update_bar() -> impl IntoElement {
    static STARTUP_CHECK: std::sync::Once = std::sync::Once::new();
    let busy = signal(false);
    let action = signal(None::<UpdateAction>);
    let notes = signal(String::new());
    let notice = signal(String::new());
    let run = move |open: bool| {
        if busy.get() {
            return;
        }
        busy.set(true);
        if !open {
            action.set(None);
            notes.set(String::new());
        }
        let progress = if !open {
            "正在检查更新…"
        } else if matches!(action.get(), Some(UpdateAction::OpenReleasePage)) {
            "正在打开飞书发行页…"
        } else {
            "正在下载预览更新…"
        };
        notice.set(progress.to_owned());
        spawn(async move {
            let result = jni_bridge::app_update(open).await.and_then(|json| {
                serde_json::from_str::<UpdateResult>(&json)
                    .map_err(|_| "安卓更新状态无效".to_owned())
            });
            match result {
                Ok(UpdateResult::Unconfigured) => notice.set("未配置正式更新入口".to_owned()),
                Ok(UpdateResult::Current) => notice.set("已是当前通道的最新版本".to_owned()),
                Ok(UpdateResult::Available {
                    version,
                    notes: release_notes,
                    browser,
                }) => {
                    notice.set(format!("发现新版本 {version}"));
                    notes.set(release_notes);
                    action.set(Some(if browser {
                        UpdateAction::OpenReleasePage
                    } else {
                        UpdateAction::InstallPreview
                    }));
                }
                Ok(UpdateResult::Opened { message }) => notice.set(message),
                Err(error) => {
                    let operation = if open { "更新操作" } else { "检查更新" };
                    notice.set(format!("{operation}失败：{error}"));
                }
            }
            busy.set(false);
        });
    };
    STARTUP_CHECK.call_once(|| run(false));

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
                        .child(ui::secondary_button("检查更新", move || run(false))),
                )
                .child(when(
                    move || matches!(action.get(), Some(UpdateAction::OpenReleasePage)),
                    move || {
                        view()
                            .flex_1()
                            .child(ui::primary_button("打开飞书发行页", move || {
                                run(true)
                            }))
                    },
                ))
                .child(when(
                    move || matches!(action.get(), Some(UpdateAction::InstallPreview)),
                    move || {
                        view()
                            .flex_1()
                            .child(ui::primary_button("更新预览版", move || run(true)))
                    },
                )),
        )
}
