//! 批量入库页：导入表格、选表、手输编码、确认填入、撤销、持久化。

use crate::numbering::TableDraft;
use crate::store::Store;
use crate::table::Table;
use crate::ui::{card, card_title, hint, input_surface, page as ui_page, primary_button, secondary_button};
use crate::{camera, jni_bridge};
use nsh_base::theme;
use nsh_core::element::{ImageSrc, image, input};
use nsh_core::prelude::*;

fn store() -> Option<Store> {
    jni_bridge::files_dir().map(|dir| Store::new(format!("{dir}/offline_tables")))
}

pub fn render(_tab: Signal<u32>) -> impl IntoElement {
    let tables = signal(Vec::<Table>::new());
    let current_id = signal(String::new());
    let manual = signal(String::new());
    let choosing_table = signal(false);
    let pending_delete = signal(None::<(String, String)>);
    let creating = signal(false);
    let scanning = signal(false);
    let status = signal(String::new());

    // 挂载时读一次索引（几 KB，主线程足够快）
    if let Some(store) = store() {
        let list = store.load();
        if let Some(first) = list.first() {
            current_id.set(first.id.clone());
        }
        tables.set(list);
    }

    let current_table = move || {
        let id = current_id.get();
        tables.get().into_iter().find(|table| table.id == id)
    };

    let do_import = move || {
        spawn(async move {
            let request = nsh_core::picker::FilePickRequest::new(false, 1)
                .filter(nsh_core::file_dialog::FileFilter::new("Excel", ["xlsx"]));
            let files = pick_files(request).await;
            let Some(file) = files.first() else {
                status.set("已取消导入".to_owned());
                return;
            };
            let Some(store) = store() else {
                status.set("拿不到数据目录".to_owned());
                return;
            };
            let bytes = file.data.bytes().to_vec();
            crate::alog::info(
                "wanchun-import",
                &format!(
                    "picker 回调：name={} mime={} bytes={}",
                    file.name,
                    file.mime,
                    bytes.len()
                ),
            );
            match store.import(&file.name, &bytes, now_millis()) {
                Ok(table) => {
                    let mut list = tables.get();
                    list.push(table.clone());
                    if let Err(error) = store.save(&list) {
                        status.set(format!("保存失败：{error}"));
                        return;
                    }
                    tables.set(list);
                    current_id.set(table.id.clone());
                    status.set(format!(
                        "已导入 {}，共 {} 个位置",
                        table.name,
                        table.slots.len()
                    ));
                }
                Err(error) => status.set(format!("导入失败：{error}")),
            }
        });
    };

    let export = move |save_to_file: bool| {
        let export = || -> Result<_, String> {
            let table = current_table().ok_or("先创建或导入表格")?;
            let store = store().ok_or("拿不到数据目录")?;
            let cache = jni_bridge::cache_dir().ok_or("拿不到缓存目录")?;
            let dir = std::path::Path::new(&cache).join("xlsx").join(format!(
                "{}-{}",
                table.id,
                now_millis()
            ));
            let name = std::path::Path::new(&table.name)
                .file_name()
                .ok_or("表格文件名无效")?;
            std::fs::create_dir_all(&dir).map_err(|error| format!("创建导出目录失败：{error}"))?;
            let path = dir.join(name);
            store.export_to(&table, &path)?;
            Ok(path)
        };
        match export() {
            Ok(path) => {
                if save_to_file {
                    spawn(async move {
                        match jni_bridge::save_xlsx(path).await {
                            Ok(true) => status.set("已导出文件".to_owned()),
                            Ok(false) => {}
                            Err(error) => status.set(format!("导出失败：{error}")),
                        }
                    });
                } else {
                    status.set(String::new());
                    spawn(async move {
                        if let Err(error) = jni_bridge::share_xlsx(path).await {
                            status.set(format!("打开分享失败：{error}"));
                        }
                    });
                }
            }
            Err(error) => status.set(format!("导出失败：{error}")),
        }
    };

    let open_scan = move || match jni_bridge::camera_permission_granted() {
        Some(true) => scanning.set(true),
        Some(false) if jni_bridge::request_permissions(&["android.permission.CAMERA"]) => {
            status.set("允许相机权限后，再点一次扫码".to_owned());
        }
        _ => status.set("无法使用相机".to_owned()),
    };

    let confirm = move || {
        let Some(store) = store() else {
            status.set("拿不到数据目录".to_owned());
            return;
        };
        let mut list = tables.get();
        let id = current_id.get();
        let Some(index) = list.iter().position(|table| table.id == id) else {
            return;
        };
        let code = manual.get().trim().to_owned();
        if code.is_empty() {
            status.set("先扫码或输入设备编码".to_owned());
            return;
        }
        if list[index].slots.iter().any(|slot| slot.device_id == code) {
            status.set("该设备已经在当前表中".to_owned());
            return;
        }
        let Some(slot) = list[index].next_slot().cloned() else {
            status.set("所有位置已填满".to_owned());
            return;
        };
        list[index].assign(slot.row, &code, &code, now_millis());
        if let Err(error) = store.save(&list) {
            status.set(format!("保存失败：{error}"));
            return;
        }
        status.set(format!("已填入 {}", slot.label()));
        manual.set(String::new());
        tables.set(list);
    };

    let undo = move || {
        let Some(store) = store() else { return };
        let mut list = tables.get();
        let id = current_id.get();
        let Some(index) = list.iter().position(|table| table.id == id) else {
            return;
        };
        match list[index].undo_last() {
            Some(label) => {
                if let Err(error) = store.save(&list) {
                    status.set(format!("保存失败：{error}"));
                    return;
                }
                status.set(format!("已撤销 {label} 的登记"));
                tables.set(list);
            }
            None => status.set("没有可撤销的登记".to_owned()),
        }
    };

    // 调试入口：不经过 picker，直接用内置示例验证「解析 + 落盘 + 刷新」。
    let import_bundled = move || {
        let Some(store) = store() else {
            status.set("拿不到数据目录".to_owned());
            return;
        };
        let bytes = include_bytes!("../tests/fixtures/demo.xlsx").to_vec();
        match store.import("demo.xlsx", &bytes, now_millis()) {
            Ok(table) => {
                let mut list = tables.get();
                list.push(table.clone());
                if let Err(error) = store.save(&list) {
                    status.set(format!("保存失败：{error}"));
                    return;
                }
                crate::alog::info(
                    "wanchun-import",
                    &format!(
                        "内置示例导入：table={} slots={} dir={}",
                        table.name,
                        table.slots.len(),
                        store.root().display()
                    ),
                );
                tables.set(list);
                current_id.set(table.id);
                status.set(format!(
                    "已导入 {}（{} 个位置），已存到 {}",
                    table.name,
                    table.slots.len(),
                    store.root().display()
                ));
            }
            Err(error) => status.set(format!("导入失败：{error}")),
        }
    };

    let body = move || {
        view()
            .flex_col()
            .gap_4()
            .pb_4()
            .child(card(
                view()
                    .gap_2()
                    .child(card_title("离线模式"))
                    .child(hint(
                        "表格与扫码进度保存在手机内。导入 .xlsx 后按位置逐台登记，可分享导出。",
                    ))
                    .child(
                        text(move || format!("共 {} 张表", tables.get().len()))
                            .text_size(px(12.0))
                            .text_color(move || theme().muted_foreground),
                    ),
            ))
            .child(card(
                view()
                    .gap_2()
                    .child(card_title("当前表格"))
                    .child(
                        text(move || {
                            current_table()
                                .map(|table| {
                                    format!(
                                        "{} · {}/{}",
                                        table.name,
                                        table.filled(),
                                        table.slots.len()
                                    )
                                })
                                .unwrap_or_else(|| "还没有导入表格".to_owned())
                        })
                        .text_size(px(14.0)),
                    )
                    .child(when(
                        move || tables.get().len() > 1,
                        move || {
                            view()
                                .gap_2()
                                .child(secondary_button("选择表格", move || {
                                    choosing_table.set(!choosing_table.get());
                                }))
                                .child(when(
                                    move || choosing_table.get(),
                                    move || {
                                        view().gap_2().children(tables.get().into_iter().map(|table| {
                                            let label = format!(
                                                "{} · {}/{}", table.name, table.filled(), table.slots.len()
                                            );
                                            view()
                                                .p_3()
                                                .rounded(px(14.0))
                                                .bg(move || theme().muted)
                                                .on_press(move || {
                                                    if current_id.get() != table.id {
                                                        current_id.set(table.id.clone());
                                                        manual.set(String::new());
                                                        status.set(String::new());
                                                    }
                                                    choosing_table.set(false);
                                                })
                                                .child(text(label))
                                        }))
                                    },
                                ))
                        },
                    ))
                    .child(
                        text(move || {
                            current_table()
                                .and_then(|table| table.next_slot().map(|slot| slot.label()))
                                .map(|label| format!("下一位置：{label}"))
                                .unwrap_or_else(|| "所有位置已填满".to_owned())
                        })
                        .text_size(px(12.0))
                        .text_color(move || theme().muted_foreground),
                    ),
            ))
            .child(secondary_button("创建表格", move || {
                status.set(String::new());
                creating.set(true);
            }))
            .child(when(
                move || creating.get(),
                move || {
                    let draft = signal(TableDraft::default());
                    let create = move || {
                        let Some(store) = store() else {
                            status.set("拿不到数据目录".to_owned());
                            return;
                        };
                        let table = match store.create(&draft.get(), now_millis()) {
                            Ok(table) => table,
                            Err(error) => {
                                status.set(format!("建表失败：{error}"));
                                return;
                            }
                        };
                        let mut list = tables.get();
                        let id = table.id.clone();
                        let message =
                            format!("已创建 {}，共 {} 个位置", table.name, table.slots.len());
                        list.push(table);
                        if let Err(error) = store.save(&list) {
                            let _ = store.delete(&id);
                            status.set(format!("保存失败：{error}"));
                            return;
                        }
                        current_id.set(id);
                        status.set(message);
                        tables.set(list);
                        creating.set(false);
                    };
                    card(
                        view()
                            .gap_2()
                            .child(draft_field(draft, "表名", |d| &mut d.name))
                            .child(draft_field(draft, "房间数", |d| &mut d.room_count))
                            .child(numbering_fields(draft, false))
                            .child(secondary_button("切换房间／床位登记", move || {
                                draft.update(|d| d.has_beds = !d.has_beds);
                            }))
                            .child(
                                when(
                                    move || draft.get().has_beds,
                                    move || {
                                        view()
                                            .gap_2()
                                            .child(draft_field(draft, "每房床数", |d| {
                                                &mut d.bed_count
                                            }))
                                            .child(numbering_fields(draft, true))
                                    },
                                )
                                .otherwise(|| hint("按房间登记")),
                            )
                            .child(primary_button("保存表格", create))
                            .child(text(move || status.get()).text_size(px(12.0)))
                            .child(secondary_button("取消建表", move || {
                                status.set(String::new());
                                creating.set(false);
                            })),
                    )
                },
            ))
            .child(primary_button("导入 Excel", do_import))
            .child(secondary_button("导入内置示例（调试）", import_bundled))
            .child(when(
                move || current_table().is_some(),
                move || {
                    view()
                        .gap_2()
                        .child(secondary_button("分享 Excel", move || export(false)))
                        .child(secondary_button("导出到文件", move || export(true)))
                        .child(primary_button("扫码", open_scan))
                        .child(secondary_button("从图片识别二维码", move || {
                            spawn(async move {
                                let request = nsh_core::picker::FilePickRequest::new(false, 1)
                                    .filter(nsh_core::file_dialog::FileFilter::new(
                                        "图片", ["png", "jpg", "jpeg", "webp"],
                                    ));
                                let files = pick_files(request).await;
                                let Some(file) = files.first() else {
                                    return;
                                };
                                match crate::qr::decode_photo(&file.data.bytes()) {
                                    Ok(code) => {
                                        manual.set(crate::qr::extract_device_id(&code));
                                        status.set("已识别，请核对编码后确认".to_owned());
                                    }
                                    Err(error) => status.set(error),
                                }
                            });
                        }))
                        .child(secondary_button("从手机删除表格", move || {
                            pending_delete.set(current_table().map(|table| (table.id, table.name)));
                        }))
                },
            ))
            .child(when(
                move || pending_delete.get().is_some(),
                move || {
                    card(
                        view()
                            .gap_2()
                            .child(card_title("删除手机上的表格？"))
                            .child(text(move || {
                                pending_delete.get().map_or_else(String::new, |(_, name)| {
                                    format!("将删除手机内的 {name} 及登记进度。")
                                })
                            }))
                            .child(secondary_button("取消", move || pending_delete.set(None)))
                            .child(primary_button("确认删除", move || {
                                let Some((id, name)) = pending_delete.get() else {
                                    return;
                                };
                                let Some(store) = store() else {
                                    status.set("拿不到数据目录".to_owned());
                                    return;
                                };
                                let mut list = tables.get();
                                list.retain(|table| table.id != id);
                                if let Err(error) = store.save(&list) {
                                    status.set(format!("删除失败：{error}"));
                                    return;
                                }
                                if current_id.get() == id {
                                    current_id.set(
                                        list.first().map(|table| table.id.clone()).unwrap_or_default(),
                                    );
                                    manual.set(String::new());
                                }
                                tables.set(list);
                                choosing_table.set(false);
                                pending_delete.set(None);
                                status.set(match store.delete(&id) {
                                    Ok(()) => format!("已删除 {name}"),
                                    Err(error) => format!("已移除 {name} 的登记记录，{error}"),
                                });
                            })),
                    )
                },
            ))
            .child(card(
                view()
                    .w_full()
                    .gap_2()
                    .child(input_surface(
                        nsh_core::element::input()
                            .value(move || manual.get())
                            .placeholder("扫码后自动填入，也可手输设备编码")
                            .on_change(move |text: &str| manual.set(text.to_owned())),
                    ))
                    .child(primary_button("确认填入", confirm))
                    .child(secondary_button("撤销上一条", undo)),
            ))
            .child(when(
                move || !creating.get(),
                move || {
                    text(move || status.get())
                        .text_size(px(12.0))
                        .text_color(move || theme().muted_foreground)
                },
            ))
    };
    ui_page(
        "批量入库",
        "万椿设备调试助手 · Rust 版 · 0.7.0-preview / M2",
        when(
            move || scanning.get(),
            move || {
                camera::stop_preview();
                let started = camera::start_preview();
                cleanup(camera::stop_preview);
                on_back_press(move || {
                    scanning.set(false);
                    true
                });
                let preview = signal(ImageSrc::from(""));
                let frame_number = std::cell::Cell::new(0);
                set_interval(std::time::Duration::from_millis(150), move || {
                    if !camera::is_streaming() {
                        status.set(match &started {
                            Ok(()) => "相机启动失败".to_owned(),
                            Err(error) => format!("相机启动失败：{error}"),
                        });
                        scanning.set(false);
                    } else if let Some((width, height, pixels, frames, code)) =
                        camera::take_latest()
                    {
                        let device_id = crate::qr::extract_device_id(&code);
                        if !device_id.is_empty() {
                            manual.set(device_id);
                            status.set("已识别，请核对编码后确认".to_owned());
                            scanning.set(false);
                        } else if frames != frame_number.replace(frames) {
                            preview.set(ImageSrc::rgba(width, height, pixels));
                        }
                    }
                });
                card(view()
                    .gap_2()
                    .child(hint("将二维码对准相机"))
                    .child(image(move || preview.get()).w_full().h(px(200.0)))
                    .child(secondary_button("关闭扫码", move || scanning.set(false))))
            },
        )
        .otherwise(move || scroll().flex_1().child(body())),
    )
}

fn draft_field(
    draft: Signal<TableDraft>,
    label: &'static str,
    field: impl Fn(&mut TableDraft) -> &mut String + Copy + 'static,
) -> impl IntoElement {
    view().gap_1().child(hint(label)).child(input_surface(
        input()
            .value(move || field(&mut draft.get()).clone())
            .on_change(move |text: &str| draft.update(|d| *field(d) = text.to_owned())),
    ))
}

fn numbering_fields(draft: Signal<TableDraft>, beds: bool) -> impl IntoElement {
    let rule: fn(&mut TableDraft) -> &mut crate::numbering::NumberingRule = if beds {
        |d| &mut d.bed_rule
    } else {
        |d| &mut d.room_rule
    };
    view()
        .gap_2()
        .child(card_title(if beds {
            "床号规则"
        } else {
            "房号规则"
        }))
        .child(draft_field(draft, "前缀", move |d| &mut rule(d).prefix))
        .child(draft_field(draft, "起始序号", move |d| {
            &mut rule(d).start
        }))
        .child(draft_field(draft, "补零位数", move |d| {
            &mut rule(d).width
        }))
        .child(draft_field(draft, "后缀", move |d| &mut rule(d).suffix))
        .child(
            text(move || {
                if rule(&mut draft.get()).skip_four {
                    "已跳过含 4 的序号"
                } else {
                    "保留含 4 的序号"
                }
            })
            .on_press(move || {
                draft.update(|d| {
                    let rule = rule(d);
                    rule.skip_four = !rule.skip_four;
                })
            }),
        )
}

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}
