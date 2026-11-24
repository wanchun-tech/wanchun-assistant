//! 纯 Rust 骨架：两个页签的壳 + 后续实验的入口。

use nsh_base::theme;
use nsh_core::prelude::*;

#[native_module("app/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

#[component]
pub fn App() -> impl IntoElement {
    let tab = signal(0_u32);

    view()
        .flex_1()
        .bg(move || theme().background)
        .text_color(move || theme().foreground)
        .child(
            view()
                .flex_1()
                .p_safe_area()
                .pb(px(8.0))
                .flex_col()
                .child(
                    view()
                        .flex_1()
                        .items_center()
                        .justify_center()
                        .child(
                            text(move || {
                                if tab.get() == 0 {
                                    "批量入库（Rust 骨架）".to_owned()
                                } else {
                                    "批量配网（Rust 骨架）".to_owned()
                                }
                            })
                            .text_size(px(24.0)),
                        ),
                )
                .child(
                    view()
                        .flex_row()
                        .justify_center()
                        .gap_4()
                        .py_3()
                        .pb(px(28.0))
                        .child(tab_button("批量入库", tab, 0))
                        .child(tab_button("批量配网", tab, 1)),
                ),
        )
}

fn tab_button(label: &'static str, tab: Signal<u32>, index: u32) -> impl IntoElement {
    view()
        .px_5()
        .py_3()
        .rounded(px(10.0))
        .bg(move || {
            if tab.get() == index {
                theme().primary
            } else {
                theme().muted
            }
        })
        .on_press(move || tab.set(index))
        .child(
            text(label)
                .text_size(px(16.0))
                .text_color(move || {
                    if tab.get() == index {
                        theme().primary_foreground
                    } else {
                        theme().foreground
                    }
                }),
        )
}
