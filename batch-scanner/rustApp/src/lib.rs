//! 万椿设备调试助手（纯 Rust / NSH）：两个页签的骨架。
//!
//! 阶段一：页面框架与导航；XLSX、BLUFI、相机、BLE 逐步接入。

pub mod alog;
pub mod ble_selftest;
pub mod camera;
pub mod blufi;
pub mod jni_bridge;
pub mod qr;
pub mod numbering;
pub mod store;
pub mod table;
mod ui;

use nsh_core::prelude::*;
use ui::{card, card_title, hint, page, primary_button, tab_button};

#[native_module("app/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

static STARTUP_PROBE: std::sync::Once = std::sync::Once::new();
static PREVIEW_PUMP: std::sync::Once = std::sync::Once::new();

/// 相机帧在后台线程取，UI 用 200ms 定时器拉最新帧（NSH 的信号只能主线程写）。
fn ensure_preview_pump(frame_tick: Signal<u32>, camera_info: Signal<String>) {
    PREVIEW_PUMP.call_once(move || {
        set_interval(std::time::Duration::from_millis(200), move || {
            if let Some((width, height, pixels, frames, code)) = camera::take_latest() {
                camera::set_last_frame(width, height, pixels);
                camera_info.set(if code.is_empty() {
                    format!("实时取景中：累计 {frames} 帧")
                } else {
                    format!("实时取景中：累计 {frames} 帧 · 识别到 {code}")
                });
                frame_tick.update(|value| *value += 1);
            }
        });
    });
}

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
                when(move || tab.get() == 0, move || inventory_page(tab))
                    .otherwise(move || provision_page(tab)),
            ),
        )
        .child(
            view()
                .w_full()
                .flex_row()
                .gap_3()
                .px_4()
                .pt_2()
                .pb_2()
                .child(tab_button("批量入库", tab, 0))
                .child(tab_button("批量配网", tab, 1)),
        )
}

fn inventory_page(tab: Signal<u32>) -> impl IntoElement {
    page(
        "批量入库",
        "万椿设备调试助手 · Rust 版 · 0.7.0-preview / M1",
        view()
            .flex_col()
            .gap_3()
            .child(
                card(view()
                    .gap_2()
                    .child(card_title("离线模式"))
                    .child(hint(
                        "表格与扫码进度保存在手机内，不依赖电脑。需要时分享或导出填好的 Excel。",
                    ))),
            )
            .child(
                card(view()
                    .gap_2()
                    .child(card_title("本阶段进度"))
                    .child(hint("已验证：Rust 骨架、二维码解码库、XLSX 读写的可行性。"))
                    .child(hint("下一步：表格存储、导入导出、扫码页。"))),
            )
            .child(primary_button("导入 Excel（下一步）", move || {
                let _ = tab.get();
            })),
    )
}

fn provision_page(tab: Signal<u32>) -> impl IntoElement {
    let jni_result = signal(String::new());
    let frame_version = signal(0_u32);
    let camera_info = signal(String::new());
    ensure_preview_pump(frame_version, camera_info);

    page(
        "批量配网",
        "希卡立 X1 / L4P 蓝牙配网 · 0.7.0-preview / M1",
        view()
            .flex_col()
            .gap_3()
            .child(
                card(view()
                    .gap_2()
                    .child(card_title("平台能力自检"))
                    .child(hint(
                        "点下面的按钮：自己取 JavaVM、拿 Application/Activity，并申请蓝牙权限。",
                    ))
                    .child(
                        text(move || {
                            let value = jni_result.get();
                            if value.is_empty() {
                                "尚未运行".to_owned()
                            } else {
                                value
                            }
                        })
                        .text_size(px(12.0))
                        .text_color(move || nsh_base::theme().muted_foreground),
                    )),
            )
            .child(primary_button("测试 JNI 通道", move || {
                let probe = jni_bridge::probe();
                jni_result.set(probe.message);
            }))
            .child(primary_button("BLE 自检（扫描 3 秒）", move || {
                let text = ble_selftest::run();
                jni_result.set(text);
            }))
            .child(primary_button("相机取帧 + 扫码", move || {
                // NSH 的信号只能主线程更新（后台线程 set 不会重绘），
                // 所以这里同步取一帧：实测开流到出帧 < 1s。
                jni_result.set("相机：取帧中…".to_owned());
                let text = match camera::grab() {
                    Ok(result) => {
                        if result.code.is_empty() {
                            result.note
                        } else {
                            format!("{}：{}", result.note, result.code)
                        }
                    }
                    Err(error) => format!("相机失败：{error}"),
                };
                jni_result.set(text);
                frame_version.update(|value| *value += 1);
            }))
            .child(when(
                move || frame_version.get() > 0,
                move || match camera::last_frame() {
                    Some((width, height, pixels)) => view()
                        .w_full()
                        .h(px(320.0))
                        .rounded(px(14.0))
                        .overflow_hidden()
                        .bg(move || nsh_base::theme().muted)
                        .child(
                            nsh_core::element::image(nsh_core::element::ImageSrc::rgba(
                                width, height, pixels,
                            ))
                            .w_full()
                            .h_full(),
                        )
                        .into_element(),
                    None => view().into_element(),
                },
            ))
            .child(primary_button("打开实时取景", move || {
                match camera::start_preview() {
                    Ok(()) => camera_info.set("预览启动中…".to_owned()),
                    Err(error) => camera_info.set(format!("预览失败：{error}")),
                }
            }))
            .child(primary_button("关闭取景", move || {
                camera::stop_preview();
                camera_info.set("已停止预览".to_owned());
            }))
            .child(
                text(move || camera_info.get())
                    .text_size(px(12.0))
                    .text_color(move || nsh_base::theme().muted_foreground),
            )
            .child(primary_button("二维码图片解码自检", move || {
                jni_result.set(qr::self_test());
            }))
            .child(primary_button("申请蓝牙/相机权限", move || {
                let requested = jni_bridge::request_permissions(&[
                    "android.permission.BLUETOOTH_SCAN",
                    "android.permission.BLUETOOTH_CONNECT",
                    "android.permission.CAMERA",
                ]);
                let after = jni_bridge::probe();
                jni_result.set(format!(
                    "requestPermissions={requested}；{}",
                    after.message
                ));
            }))
            .child(primary_button("返回批量入库", move || tab.set(0))),
    )
}
