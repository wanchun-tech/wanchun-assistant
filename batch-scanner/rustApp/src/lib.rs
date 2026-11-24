//! 万椿设备调试助手（纯 Rust / NSH）：两个页签的骨架。
//!
//! 阶段一：页面框架与导航；XLSX、BLUFI、相机、BLE 逐步接入。

pub mod blufi;
pub mod numbering;
pub mod table;
mod ui;

use nsh_core::prelude::*;
use ui::{card, card_title, hint, page, primary_button, tab_button};

#[native_module("app/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

#[component]
pub fn App() -> impl IntoElement {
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
        "万椿设备调试助手 · Rust 版",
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
    page(
        "批量配网",
        "希卡立 X1 / L4P 蓝牙配网",
        view()
            .flex_col()
            .gap_3()
            .child(
                card(view()
                    .gap_2()
                    .child(card_title("本阶段进度"))
                    .child(hint("BLE 权限需要在打包阶段声明，正在解决。"))
                    .child(hint("下一步：BLUFI 协议 Rust 实现与参考帧测试。"))),
            )
            .child(primary_button("返回批量入库", move || tab.set(0))),
    )
}
