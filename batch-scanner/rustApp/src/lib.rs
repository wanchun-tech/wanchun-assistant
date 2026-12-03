//! 万椿设备调试助手（纯 Rust / NSH）：两个页签。
//!
//! 批量入库（离线表格 + 扫码登记）与批量配网（BLUFI），平台能力走自建 JNI。

pub mod alog;
pub mod ble_selftest;
pub mod blufi;
pub mod blufi_session;
pub mod camera;
pub mod catalog;
pub mod inventory;
pub mod jni_bridge;
pub mod numbering;
pub mod provision;
pub mod provision_page;
pub mod provision_runtime;
pub mod provision_store;
pub mod qr;
pub mod store;
pub mod table;
mod ui;

use nsh_core::prelude::*;
use ui::tab_button;

#[native_module("app/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

static STARTUP_PROBE: std::sync::Once = std::sync::Once::new();

#[component]
pub fn App() -> impl IntoElement {
    STARTUP_PROBE.call_once(|| {
        std::thread::spawn(|| ble_selftest::startup_probe());
    });
    let tab = signal(0_u32);

    view()
        .flex_1()
        .flex_col()
        .p_safe_area()
        .bg(move || nsh_base::theme().background)
        .child(
            view().flex_1().child(
                when(move || tab.get() == 0, move || inventory::render(tab))
                    .otherwise(move || provision_page::render(tab)),
            ),
        )
        .child(update_bar())
        .child(
            view().w_full().px_4().pt_2().pb_2()
                .child(
                    view()
                        .w_full()
                        .flex_row()
                        .gap_1()
                        .p_1()
                        .rounded(px(28.0))
                        .border_1()
                        .border_color(move || nsh_base::theme().border)
                        .bg(move || nsh_base::theme().card)
                        .child(tab_button("批量入库", tab, 0))
                        .child(tab_button("批量配网", tab, 1)),
                ),
        )
}

#[cfg(not(target_os = "android"))]
fn update_bar() -> impl IntoElement {
    view()
}

#[cfg(target_os = "android")]
fn update_bar() -> impl IntoElement {
    static STARTUP_CHECK: std::sync::Once = std::sync::Once::new();
    let busy = signal(false);
    let version = signal(String::new());
    let notice = signal(String::new());
    let run = move |install, manual| {
        if busy.get() {
            return;
        }
        busy.set(true);
        if manual {
            let message = if install {
                "正在下载更新…"
            } else {
                "正在检查更新…"
            };
            notice.set(message.to_owned());
        }
        spawn(async move {
            if !install {
                version.set(String::new());
            }
            match jni_bridge::app_update(install).await {
                Ok(message) if install => notice.set(message),
                Ok(found) => {
                    if !found.is_empty() {
                        notice.set(format!("发现新版本 {found}"));
                    } else if manual {
                        notice.set("已是当前通道的最新版本".to_owned());
                    }
                    version.set(found);
                }
                Err(error) if manual => {
                    let action = if install { "更新" } else { "检查更新" };
                    notice.set(format!("{action}失败：{error}"));
                }
                Err(_) => {}
            }
            busy.set(false);
        });
    };
    STARTUP_CHECK.call_once(|| run(false, false));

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
        .child(
            view()
                .flex_row()
                .gap_2()
                .child(
                    view()
                        .flex_1()
                        .child(ui::secondary_button("检查更新", move || run(false, true))),
                )
                .child(when(
                    move || !version.get().is_empty(),
                    move || {
                        view()
                            .flex_1()
                            .child(ui::primary_button("更新", move || run(true, true)))
                    },
                )),
        )
}
