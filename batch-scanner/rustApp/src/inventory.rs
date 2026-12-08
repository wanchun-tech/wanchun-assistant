//! 批量入库页：导入表格、选表、手输编码、确认填入、撤销、持久化。

use crate::numbering::TableDraft;
use crate::store::Store;
use crate::table::Table;
use crate::ui::{card, card_fill, card_title, hint, input_surface, page as ui_page, primary_button, secondary_button};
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
                // 「正在显示的一帧」和「刚解码完的新一帧」分开存：NSH 换图片源时，
                // Java 侧会先把 ImageView 清空再异步解码，中间会黑一下（就是频闪）。
                // 把上一帧当 placeholder（它在缓存里，同步就能画），清空之后立刻又画回来。
                let preview = signal(ImageSrc::from(""));
                let shown = signal(ImageSrc::from(""));
                // 摆正后的帧尺寸（竖屏 480×640、横屏 640×480），决定预览盒的宽高比。
                let frame_size = signal((0u32, 0u32));
                // 预览舞台的可用尺寸（布局量出来）和预览盒的实际尺寸（算出来）。
                let avail = signal((0.0_f32, 0.0_f32));
                let box_size = signal((0.0_f32, 0.0_f32));
                // 可用尺寸或帧比例一变就重算：两者都用同一个等比缩放，横竖切换不换算法。
                let fit = move || {
                    let (avail_w, avail_h) = avail.get();
                    let (frame_w, frame_h) = frame_size.get();
                    box_size.set(camera::fit_box(avail_w, avail_h, frame_w, frame_h));
                };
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
                            // 无结果的帧只换图，不清空：没扫到码时框和画面都留在原地。
                            shown.set(preview.get());
                            preview.set(ImageSrc::rgba(width, height, pixels));
                            if width > 0 && height > 0 && frame_size.get() != (width, height) {
                                // 帧比例变了（首帧、横竖切换）：重算预览盒。
                                frame_size.set((width, height));
                                fit();
                            }
                        }
                    }
                });
                // 高度链（自上而下，每层只吃上一层的剩余高度，谁都不靠内容撑高）：
                //   `ui::page` 的内容槽（`flex_1`：整页减去标题区后的剩余高度，高度确定）
                //     → 卡片（`card_fill` 自带 `flex_1`：吃掉内容槽的剩余高度）
                //       → 这个 body（`flex_1`：吃掉卡片去掉 `p_4` 内边距后的剩余高度）
                //         → 舞台（`flex_1 + min_h(0)`：再吃 body 去掉提示和按钮后的剩余高度）
                // body 这层原来只有 `gap_2()`：高度自动、由内容撑高；舞台又是 `flex_1`
                // （basis 0），于是「父高度看内容、内容高度看父」互相等 0：舞台量到 0 高，
                // `on_layout` 把 0 写进 `avail`，`fit_box` 返回 0×0，预览盒和引导框都不显示。
                // 所以 body 必须 `flex_1`：卡片有了确定高度，body 才拿得到确定高度，
                // 舞台的 `flex_1` 才有可分的剩余空间。
                //
                // 其它子元素不参与压缩：框架默认就是 `flex_shrink: 0` / `min_height: 0`
                // （见 nsh_core `Style::default`，跟 CSS 不同），所以提示文字只占自己的行高，
                // 「关闭扫码」容器额外写一遍 `flex_shrink_0` 表明意图。高度受限时只会让舞台变矮
                // （画面跟着等比缩小），它们不会被挤成 0 高；即使卡片矮到装不下，按钮也只是
                // 溢出卡片下沿，不会消失。
                card_fill(
                    view()
                        .flex_1()
                        .gap_2()
                        .child(hint("将二维码放进彩色框内，自动识别"))
                        .child(
                            // 舞台：吃掉 body 剩下的高度。预览盒按它的实测尺寸等比缩小，
                            // 横屏/窄高小屏只会让画面变小，不会把下面的「关闭扫码」顶出屏幕。
                            // 舞台自己也 `min_h(0)`：高度只由 body 的 flex 分配决定，不被盒子的内容撑大
                            // （否则「量尺寸 → 改盒尺寸 → 再量」会互相推着长）。
                            view()
                                .w_full()
                                .flex_1()
                                .min_h(px(0.0))
                                .items_center()
                                .justify_center()
                                .on_layout(move |bounds: &Bounds<Points>| {
                                    let size = (bounds.size.width.0, bounds.size.height.0);
                                    if avail.get() != size {
                                        avail.set(size);
                                        fit();
                                    }
                                })
                                .child(
                                    view()
                                        .w(move || px(box_size.get().0))
                                        .h(move || px(box_size.get().1))
                                        .items_center()
                                        .justify_center()
                                        .rounded(px(18.0))
                                        .overflow_hidden()
                                        .bg(rgba(0x0C12_0FFF))
                                        .child(
                                            image(move || preview.get())
                                                .absolute()
                                                .inset_0()
                                                // 盒子已按帧比例缩放（Fit），Contain 下画面正好铺满、
                                                // 不裁切也不留边：框里的点就是帧里的点
                                                // （映射口径见 camera::preview_point_to_frame）。
                                                .object_fit(ResizeMode::Contain)
                                                // 默认的淡入会让每帧都从透明淡上来，取景看着在闪，关掉。
                                                .fade_duration(0.0)
                                                .placeholder(move || shown.get()),
                                        )
                                        // 引导框也跟着盒子算边长（盒高的 62%，盒宽 90% 兜底），
                                        // 不写死像素，所以横竖屏、小屏都在画面内且居中。
                                        .child(scan_guide(move || {
                                            let (box_w, box_h) = box_size.get();
                                            px(camera::guide_side(box_w, box_h))
                                        })),
                                ),
                        )
                        // 关闭按钮不参与压缩：舞台再矮也不会把它挤没。
                        .child(
                            view()
                                .w_full()
                                .flex_shrink_0()
                                .child(secondary_button("关闭扫码", move || scanning.set(false))),
                        ),
                )
            },
        )
        .otherwise(move || scroll().flex_1().child(body())),
    )
}

/// 取景引导框：亮绿描边 + 四角加粗角标。
///
/// 项目原本没有扫码框的配色定义（老 TSX 版是 78% 白描边）。这里选 `#3DDC97`：它是品牌绿家族
/// 的高亮版（浅色主题 brand `#1F6249`、深色 `#80C9A7`、取景文字 `#A5CBB8`），绿色通道最亮，
/// 在白墙/灯光这种亮画面和黑底设备这种暗画面上都保持高对比，不会融进灰暗的取景画面。
///
/// `side` 是边长（正方形），由调用方按预览盒的实测尺寸算（`camera::guide_side`）：
/// 竖屏时约是盒宽的 82%、横屏时约是盒宽的 47%，两种方向都在画面内且居中。
fn scan_guide(side: impl IntoReactive<Length>) -> impl IntoElement {
    let edge = AdaptiveColor::from(rgba(0x3DDC_97FF));
    view()
        .size(side)
        .rounded(px(18.0))
        .border(px(3.0))
        .border_color(edge)
        .child(guide_corner(edge, true, true))
        .child(guide_corner(edge, true, false))
        .child(guide_corner(edge, false, true))
        .child(guide_corner(edge, false, false))
}

/// 四个角标：只画相邻两条边，6dp 粗，比描边更醒目。
fn guide_corner(edge: AdaptiveColor, top: bool, left: bool) -> impl IntoElement {
    let corner = view().absolute().w(px(30.0)).h(px(30.0)).border_color(edge);
    let corner = if top {
        corner.top(px(0.0)).border_t(px(6.0))
    } else {
        corner.bottom(px(0.0)).border_b(px(6.0))
    };
    if left {
        corner.left(px(0.0)).border_l(px(6.0))
    } else {
        corner.right(px(0.0)).border_r(px(6.0))
    }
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
