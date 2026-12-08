//! 万椿设备调试助手（纯 Rust / NSH）：两个页签。
//!
//! 批量入库（离线表格 + 扫码登记）与批量配网（BLUFI），平台能力走自建 JNI。

pub mod alog;
#[cfg(target_os = "android")]
mod android_update;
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

#[cfg(target_os = "android")]
use android_update::update_bar;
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
