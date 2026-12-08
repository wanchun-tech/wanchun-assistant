//! 基础控件：页面框架、卡片、按钮、提示文字。配色取自 NSH 主题（跟随系统深浅色）。

use nsh_base::theme;
use nsh_core::prelude::*;

pub fn page(title: &'static str, subtitle: &'static str, body: impl IntoElement) -> impl IntoElement {
    view()
        .flex_1()
        .flex_col()
        .bg(move || theme().background)
        .text_color(move || theme().foreground)
        .child(header(title, subtitle))
        .child(view().flex_1().px_4().child(body))
}

fn header(title: &'static str, subtitle: &'static str) -> impl IntoElement {
    view()
        .w_full()
        .px_4()
        .pt_4()
        .pb_4()
        .gap_1()
        .child(text(title).text_size(px(26.0)).font_weight(FontWeight::BOLD))
        .child(
            text(subtitle)
                .text_size(px(13.0))
                .text_color(move || theme().muted_foreground),
        )
}

pub fn card(body: impl IntoElement) -> impl IntoElement {
    card_shell(body)
}

/// 占满可用高度、外观同 [`card`]：里面放会按可用高度收缩的内容（相机预览）。
///
/// 扫码页要保证「关闭」在横屏/小屏上不被顶出屏幕，所以卡片得是 `flex_1`，
/// 里面的预览才能只拿到「剩余的高度」。
///
/// 注意：卡片高只是链路的第一节。要把高度真的传到预览舞台，传给这里的 body
/// 自己也得是 `flex_1`（必要时再加 `min_h(0)`），否则 body 高度仍是 auto、由内容撑高，
/// 里面的 `flex_1` 子元素（basis 0）只会得到 0 高。完整链路见 `inventory.rs` 扫码页的调用处。
pub fn card_fill(body: impl IntoElement) -> impl IntoElement {
    card_shell(body).flex_1()
}

fn card_shell(body: impl IntoElement) -> View {
    view()
        .w_full()
        .p_4()
        .gap_2()
        .rounded(px(22.0))
        .border_1()
        .border_color(move || theme().border)
        .bg(move || theme().card)
        .child(body)
}

pub fn card_title(title: &'static str) -> impl IntoElement {
    text(title).text_size(px(17.0)).font_weight(FontWeight::BOLD)
}

pub fn hint(body: &'static str) -> impl IntoElement {
    text(body)
        .text_size(px(13.0))
        .text_color(move || theme().muted_foreground)
}

pub fn input_surface(field: impl IntoElement) -> impl IntoElement {
    view()
        .w_full()
        .p_2()
        .rounded(px(14.0))
        .bg(move || theme().muted)
        .child(field)
}

pub fn primary_button(label: &'static str, on_press: impl Fn() + 'static) -> impl IntoElement {
    view()
        .h(px(48.0))
        .w_full()
        .items_center()
        .justify_center()
        .rounded(px(16.0))
        .bg(move || theme().primary)
        .active(|style| style.opacity(0.75))
        .on_press(on_press)
        .child(
            text(label)
                .text_size(px(15.0))
                .font_weight(FontWeight::BOLD)
                .text_color(move || theme().primary_foreground),
        )
}

pub fn secondary_button(label: &'static str, on_press: impl Fn() + 'static) -> impl IntoElement {
    view()
        .w_full()
        .h(px(44.0))
        .items_center()
        .justify_center()
        .rounded(px(16.0))
        .bg(move || theme().muted)
        .active(|style| style.opacity(0.75))
        .on_press(on_press)
        .child(
            text(label)
                .text_size(px(14.0))
                .font_weight(FontWeight::BOLD)
                .text_color(move || theme().foreground),
        )
}

pub fn tab_button(label: &'static str, tab: Signal<u32>, index: u32) -> impl IntoElement {
    view()
        .flex_1()
        .h(px(48.0))
        .items_center()
        .justify_center()
        .rounded(px(24.0))
        .bg(move || {
            if tab.get() == index {
                theme().muted
            } else {
                theme().card
            }
        })
        .active(|style| style.opacity(0.75))
        .on_press(move || tab.set(index))
        .child(
            text(label)
                .text_size(px(14.0))
                .font_weight(FontWeight::BOLD)
                .text_color(move || {
                    if tab.get() == index {
                        theme().primary
                    } else {
                        theme().muted_foreground
                    }
                }),
        )
}
