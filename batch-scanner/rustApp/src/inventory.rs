//! 批量入库页：导入表格、选表、手输编码、确认填入、撤销、持久化。

use crate::jni_bridge;
use crate::store::Store;
use crate::table::Table;
use crate::ui::{card, card_title, hint, page as ui_page, primary_button};
use nsh_base::theme;
use nsh_core::prelude::*;

fn store() -> Option<Store> {
    jni_bridge::files_dir().map(|dir| Store::new(format!("{dir}/offline_tables")))
}

pub fn render(_tab: Signal<u32>) -> impl IntoElement {
    let tables = signal(Vec::<Table>::new());
    let current_id = signal(String::new());
    let manual = signal(String::new());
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
                    status.set(format!("已导入 {}，共 {} 个位置", table.name, table.slots.len()));
                }
                Err(error) => status.set(format!("导入失败：{error}")),
            }
        });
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

    ui_page(
        "批量入库",
        "万椿设备调试助手 · Rust 版 · 0.7.0-preview / M2",
        view()
            .flex_col()
            .gap_3()
            .child(
                card(view()
                    .gap_2()
                    .child(card_title("离线模式"))
                    .child(hint(
                        "表格与扫码进度保存在手机内。导入 .xlsx 后按位置逐台登记，可分享导出。",
                    ))
                    .child(
                        text(move || format!("共 {} 张表", tables.get().len()))
                            .text_size(px(12.0))
                            .text_color(move || theme().muted_foreground),
                    )),
            )
            .child(
                card(view()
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
                    .child(
                        text(move || {
                            current_table()
                                .and_then(|table| table.next_slot().map(|slot| slot.label()))
                                .map(|label| format!("下一位置：{label}"))
                                .unwrap_or_else(|| "所有位置已填满".to_owned())
                        })
                        .text_size(px(12.0))
                        .text_color(move || theme().muted_foreground),
                    )),
            )
            .child(primary_button("导入 Excel", do_import))
            .child(primary_button("导入内置示例（调试）", import_bundled))
            .child(
                view()
                    .w_full()
                    .gap_2()
                    .child(
                        nsh_core::element::input()
                            .value(move || manual.get())
                            .placeholder("扫码后自动填入，也可手输设备编码")
                            .on_change(move |text: &str| manual.set(text.to_owned())),
                    )
                    .child(primary_button("确认填入", confirm))
                    .child(primary_button("撤销上一条", undo)),
            )
            .child(
                text(move || status.get())
                    .text_size(px(12.0))
                    .text_color(move || theme().muted_foreground),
            )
,
    )
}

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}
