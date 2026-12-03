//! 批量配网页：WiFi 设置、设备清单、扫描、单台/批量配网、进度与记录。
//!
//! 蓝牙动作都在后台线程跑（见 `provision_runtime`），页面用两个定时器把快照和
//! 相机帧搬进全局信号，再据此重绘。

use crate::camera;
use crate::jni_bridge;
use crate::provision::{parse_codes, Status, Task};
use crate::provision_runtime::{self as rt, Runtime};
use crate::provision_store::Settings;
use crate::ui::{card, card_title, hint, page, primary_button};
use nsh_base::theme;
use nsh_core::prelude::*;
use std::sync::{Arc, Once};

type Snap = Option<Arc<Runtime>>;

/// 后台状态快照：全进程一份，页面来回切换也不会断。
fn snap() -> Signal<Snap> {
    global::<Snap>()
}

/// 一个定时器把运行时状态搬进信号；NSH 的信号只能主线程写。
pub fn ensure_pump() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        set_interval(std::time::Duration::from_millis(300), || {
            let current = rt::snapshot();
            let latest = snap();
            let stale = latest
                .get()
                .as_ref()
                .is_none_or(|snapshot| snapshot.version != current.version);
            if stale {
                latest.set(Some(Arc::new(current)));
            }
        });
    });
}

/// 实时取景的帧计数（全局信号，页面切换不丢）。
fn frame_tick() -> Signal<u32> {
    global::<u32>()
}

fn camera_info() -> Signal<String> {
    global::<String>()
}

/// 后台取帧 + 200ms 主线程搬运；NSH 的信号只能主线程写。
fn ensure_preview_pump() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        set_interval(std::time::Duration::from_millis(200), || {
            if let Some((width, height, pixels, frames, code)) = camera::take_latest() {
                camera::set_last_frame(width, height, pixels);
                camera_info().set(if code.is_empty() {
                    format!("实时取景中：累计 {frames} 帧")
                } else {
                    format!("实时取景中：累计 {frames} 帧 · 识别到 {code}")
                });
                frame_tick().update(|value| *value += 1);
            }
        });
    });
}

fn view_of() -> Runtime {
    snap()
        .get()
        .as_ref()
        .map(|snapshot| snapshot.as_ref().clone())
        .unwrap_or_default()
}

fn pill(label: &'static str, on: bool, on_press: impl Fn() + 'static) -> impl IntoElement {
    view()
        .h(px(34.0))
        .px_3()
        .items_center()
        .justify_center()
        .rounded(px(9.0))
        .bg(move || if on { theme().primary } else { theme().muted })
        .active(|style| style.opacity(0.75))
        .on_press(on_press)
        .child(
            text(label)
                .text_size(px(13.0))
                .font_weight(FontWeight::BOLD)
                .text_color(move || {
                    if on {
                        theme().primary_foreground
                    } else {
                        theme().foreground
                    }
                }),
        )
}

fn quiet_button(label: &'static str, on_press: impl Fn() + 'static) -> impl IntoElement {
    view()
        .h(px(38.0))
        .w_full()
        .items_center()
        .justify_center()
        .rounded(px(9.0))
        .border_1()
        .border_color(move || theme().border)
        .active(|style| style.opacity(0.7))
        .on_press(on_press)
        .child(text(label).text_size(px(14.0)))
}

fn note(text_value: String) -> impl IntoElement {
    text(text_value)
        .text_size(px(12.0))
        .text_color(move || theme().muted_foreground)
}

fn wifi_card(
    ssid: Signal<String>,
    password: Signal<String>,
    concurrency: Signal<u32>,
    retry_once: Signal<bool>,
    save: impl Fn() + Copy + 'static,
) -> impl IntoElement {
    let wifi_notice = signal(String::new());
    card(view()
        .gap_2()
        .child(card_title("WiFi 设置"))
        .child(
            nsh_core::element::input()
                .value(move || ssid.get())
                .placeholder("WiFi 名称（必须是 2.4G）")
                .auto_correct(false)
                .on_change(move |typed: &str| ssid.set(typed.to_owned())),
        )
        .child(quiet_button("使用当前 Wi-Fi", move || {
            const FINE: &str = "android.permission.ACCESS_FINE_LOCATION";
            const COARSE: &str = "android.permission.ACCESS_COARSE_LOCATION";
            wifi_notice.set(match jni_bridge::permission_granted(FINE) {
                Some(true) => match jni_bridge::current_wifi_ssid() {
                    Some(name) => {
                        ssid.set(name);
                        String::new()
                    }
                    None => "读取不到当前 Wi-Fi。请确认手机已连接 Wi-Fi 并打开系统定位，或手动输入名称。".to_owned(),
                },
                Some(false) if jni_bridge::request_permissions(&[FINE, COARSE]) => {
                    "请允许精确定位后再点一次「使用当前 Wi-Fi」。若未弹窗，请在系统设置中授权，或手动输入名称。".to_owned()
                }
                _ => "无法读取当前 Wi-Fi，请在系统设置中允许精确定位，或手动输入名称。".to_owned(),
            });
        }))
        .child(when(move || !wifi_notice.get().is_empty(), move || note(wifi_notice.get())))
        .child(
            nsh_core::element::input()
                .value(move || password.get())
                .placeholder("WiFi 密码")
                .masked(true)
                .auto_correct(false)
                .on_change(move |typed: &str| password.set(typed.to_owned())),
        )
        .child(
            view()
                .flex_row()
                .gap_2()
                .items_center()
                .child(note("并发".to_owned()))
                .child(pill("1", concurrency.get() == 1, move || concurrency.set(1)))
                .child(pill("2", concurrency.get() == 2, move || concurrency.set(2)))
                .child(pill("3", concurrency.get() == 3, move || concurrency.set(3)))
                .child(pill("4", concurrency.get() == 4, move || concurrency.set(4)))
                .child(pill("5", concurrency.get() == 5, move || concurrency.set(5))),
        )
        .child(
            view()
                .flex_row()
                .gap_2()
                .items_center()
                .child(pill("失败重试一次", retry_once.get(), move || {
                    retry_once.update(|value| *value = !*value)
                }))
                .child(hint("设备多时并发 3–5 台；信号差就降到 1–2")),
        )
        .child(primary_button("保存设置", save)))
}

fn list_card(codes_text: Signal<String>, load_catalog: impl Fn() + Copy + 'static) -> impl IntoElement {
    card(view()
        .gap_2()
        .child(card_title("配网清单"))
        .child(hint("一行一台；「房间号 + 编码」两列也行。只有扫描到的设备会被配网。"))
        .child(
            nsh_core::element::input()
                .value(move || codes_text.get())
                .placeholder("X1_S01B06N772")
                .multiline(true)
                .auto_correct(false)
                .on_change(move |typed: &str| codes_text.set(typed.to_owned())),
        )
        .child(
            text(move || format!("清单 {} 台", parse_codes(&codes_text.get()).len()))
                .text_size(px(13.0)),
        )
        .child(quiet_button("载入内置清单（266 台）", load_catalog))
        .child(quiet_button("清空清单", move || codes_text.set(String::new()))))
}

/// 扫描到的设备：点一台就单独配它。
fn scan_list(settings: impl Fn() -> Settings + Copy + 'static) -> impl IntoElement {
    scroll().h(px(260.0)).child(
        view()
            .flex_col()
            .gap_2()
            .child(
                when(move || view_of().scanned.is_empty(), move || {
                    note("还没有扫描结果".to_owned())
                })
                .otherwise(move || {
                    view()
                        .flex_col()
                        .gap_2()
                        .children(view_of().scanned.into_iter().map(move |device| {
                            let address = device.address.clone();
                            let code = device.name.clone();
                            let rssi = device
                                .rssi
                                .map(|value| format!("{value} dBm"))
                                .unwrap_or_else(|| "—".to_owned());
                            view()
                                .flex_row()
                                .gap_2()
                                .items_center()
                                .justify_between()
                                .child(
                                    view()
                                        .flex_col()
                                        .gap_1()
                                        .child(text(device.label()).text_size(px(13.0)))
                                        .child(note(format!("{} · {}", device.name, rssi))),
                                )
                                .child(pill("配这 1 台", false, move || {
                                    let settings = settings();
                                    rt::provision_one(
                                        &address,
                                        &code,
                                        &settings.ssid,
                                        &settings.password,
                                    );
                                }))
                        }))
                        .into_element()
                }),
            ),
    )
}

fn task_list() -> impl IntoElement {
    scroll().h(px(220.0)).child(
        view()
            .flex_col()
            .gap_1()
            .child(
                when(move || view_of().tasks.is_empty(), move || {
                    note("批量开始后这里逐台显示状态".to_owned())
                })
                .otherwise(move || {
                    let tasks: Vec<Task> = view_of().tasks;
                    view()
                        .flex_col()
                        .gap_1()
                        .children(tasks.into_iter().take(40).map(|task| {
                            let color = match task.status {
                                Status::Success => theme().primary,
                                Status::Failed => theme().destructive,
                                _ => theme().muted_foreground,
                            };
                            let suffix = if task.message.is_empty() {
                                String::new()
                            } else {
                                format!(" · {}", task.message)
                            };
                            text(format!("{} · {}{}", task.label(), task.status_text(), suffix))
                                .text_size(px(12.0))
                                .text_color(move || color)
                        }))
                        .into_element()
                }),
            ),
    )
}

fn history_card(notice: Signal<String>) -> impl IntoElement {
    card(view()
        .gap_2()
        .child(card_title("配网记录"))
        .child(
            text(move || {
                let history = view_of().history;
                if history.is_empty() {
                    return "还没有记录".to_owned();
                }
                history
                    .iter()
                    .take(8)
                    .map(|record| {
                        format!(
                            "{} {} {} {}",
                            rt::format_time(record.t),
                            record.label,
                            if record.ok { "成功" } else { "失败" },
                            record.message
                        )
                    })
                    .collect::<Vec<_>>()
                    .join("\n")
            })
            .text_size(px(12.0))
            .text_color(move || theme().muted_foreground),
        )
        .child(quiet_button("清空记录", move || {
            match rt::clear_history() {
                Ok(()) => notice.set("记录已清空".to_owned()),
                Err(error) => notice.set(error),
            }
        })))
}

pub fn render(tab: Signal<u32>) -> impl IntoElement {
    ensure_pump();
    ensure_preview_pump();

    let saved = rt::settings();
    let ssid = signal(saved.ssid.clone());
    let password = signal(saved.password.clone());
    let concurrency = signal(saved.concurrency.clamp(1, 5) as u32);
    let retry_once = signal(saved.retry_once);
    let codes_text = signal(String::new());
    let notice = signal(String::new());

    let current = move || Settings {
        ssid: ssid.get(),
        password: password.get(),
        concurrency: concurrency.get() as usize,
        retry_once: retry_once.get(),
    };

    let save = move || match rt::save_settings(&current()) {
        Ok(()) => notice.set("已保存 WiFi 与并发设置".to_owned()),
        Err(error) => notice.set(error),
    };

    let start_scan = move || {
        notice.set("扫描已开始，约 10 秒".to_owned());
        rt::start_scan(10);
    };

    let start_batch = move || {
        let list = parse_codes(&codes_text.get());
        if list.is_empty() {
            notice.set("先在清单里填设备编码（可粘贴，一行一台）".to_owned());
            return;
        }
        let settings = current();
        if settings.ssid.trim().is_empty() {
            notice.set("先填 WiFi 名称".to_owned());
            return;
        }
        rt::start_batch(list, settings);
        notice.set("批量配网已开始".to_owned());
    };

    let load_catalog = move || {
        codes_text.set(crate::catalog::all_codes().join("\n"));
        notice.set("已载入内置清单（266 台）".to_owned());
    };

    let body = view()
        .flex_col()
        .gap_3()
        .pb_6()
        .child(wifi_card(ssid, password, concurrency, retry_once, save))
        .child(list_card(codes_text, load_catalog))
        .child(primary_button("扫描设备（10 秒）", start_scan))
        .child(
            card(view()
                .gap_2()
                .child(card_title("扫描结果"))
                .child(text(move || view_of().log).text_size(px(12.0)))
                .child(scan_list(current))),
        )
        .child(primary_button("开始批量配网", start_batch))
        .child(
            card(view()
                .gap_2()
                .child(card_title("进度"))
                .child(
                    text(move || {
                        let summary = view_of().summary;
                        if summary.is_empty() {
                            "尚未开始".to_owned()
                        } else {
                            summary
                        }
                    })
                    .text_size(px(13.0)),
                )
                .child(task_list())),
        )
        .child(history_card(notice))
        .child(note(notice.get()))
        .child(self_check(tab));

    page(
        "批量配网",
        "希卡立 X1 / L4P 蓝牙配网 · Rust 版 · 0.7.0-preview / M3",
        scroll().flex_1().child(body),
    )
}

/// 平台自检：JNI / BLE / 相机扫码。真机联调时在这里看平台能力是否就位。
fn self_check(tab: Signal<u32>) -> impl IntoElement {
    let jni_result = signal(String::new());

    card(view()
        .gap_2()
        .child(card_title("平台自检"))
        .child(hint("真机联调用：JNI 通道、BLE 后端、相机扫码、实时取景。"))
        .child(note(jni_result.get()))
        .child(quiet_button("测试 JNI 通道", move || {
            jni_result.set(crate::jni_bridge::probe().message);
        }))
        .child(quiet_button("BLE 自检（扫描 3 秒）", move || {
            jni_result.set(crate::ble_selftest::run());
        }))
        .child(quiet_button("相机取帧 + 扫码", move || {
            // NSH 信号只能主线程写：这里同步取一帧（实测 <1s）。
            match camera::grab() {
                Ok(result) => {
                    jni_result.set(if result.code.is_empty() {
                        result.note
                    } else {
                        format!("{}：{}", result.note, result.code)
                    });
                }
                Err(error) => jni_result.set(format!("相机失败：{error}")),
            }
            frame_tick().update(|value| *value += 1);
        }))
        .child(when(
            move || frame_tick().get() > 0,
            move || match camera::last_frame() {
                Some((width, height, pixels)) => view()
                    .w_full()
                    .h(px(260.0))
                    .rounded(px(14.0))
                    .overflow_hidden()
                    .bg(move || theme().muted)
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
        .child(
            view()
                .flex_row()
                .gap_2()
                .child(view().flex_1().child(quiet_button("开始取景", move || {
                    match camera::start_preview() {
                        Ok(()) => camera_info().set("预览启动中…".to_owned()),
                        Err(error) => camera_info().set(format!("预览失败：{error}")),
                    }
                })))
                .child(view().flex_1().child(quiet_button("停止取景", move || {
                    camera::stop_preview();
                    camera_info().set("已停止预览".to_owned());
                }))),
        )
        .child(note(camera_info().get()))
        .child(quiet_button("返回批量入库", move || tab.set(0))))
}
