//! 相机帧「摆正」的数学：旋转角、取样映射、行跨距，以及旋转之后还能解出二维码。
//!
//! 这些都是纯函数（不碰 Camera2），所以能在桌面 `cargo test` 里跑；
//! 设备上只是把同一份函数套到 Y 平面上。

use image::{GrayImage, Luma};
use nsh_app_app::camera::{gray_to_rgba, upright_luma, upright_rotation};

/// 3×2 的测试图：`1 2 3 / 4 5 6`。
fn sample() -> Vec<u8> {
    vec![1, 2, 3, 4, 5, 6]
}

#[test]
fn rotation_is_sensor_minus_display() {
    // 竖屏 + 90° 安装的后摄（绝大多数手机）：顺时针转 90°。
    assert_eq!(upright_rotation(90, 0), 90);
    // 手机横过来，屏幕自己转了 90°，画面就不用再转了。
    assert_eq!(upright_rotation(90, 90), 0);
    // 反装传感器、反向横屏都对。
    assert_eq!(upright_rotation(270, 0), 270);
    assert_eq!(upright_rotation(90, 180), 270);
    assert_eq!(upright_rotation(0, 90), 270);
    // 负数/超界按 360 取模，不 panic。
    assert_eq!(upright_rotation(-90, 0), 270);
    assert_eq!(upright_rotation(450, 0), 90);
}

#[test]
fn luma_is_rotated_clockwise() {
    let pixels = sample();

    // 不转：3×2 原样。
    let (w, h, out) = upright_luma(&pixels, 3, 3, 2, 0);
    assert_eq!((w, h), (3, 2));
    assert_eq!(out, vec![1, 2, 3, 4, 5, 6]);

    // 顺时针 90°：宽高互换，左上角变成原图的左下角。
    let (w, h, out) = upright_luma(&pixels, 3, 3, 2, 90);
    assert_eq!((w, h), (2, 3));
    assert_eq!(out, vec![4, 1, 5, 2, 6, 3]);

    // 180°：中心对称。
    let (w, h, out) = upright_luma(&pixels, 3, 3, 2, 180);
    assert_eq!((w, h), (3, 2));
    assert_eq!(out, vec![6, 5, 4, 3, 2, 1]);

    // 顺时针 270°（= 逆时针 90°）。
    let (w, h, out) = upright_luma(&pixels, 3, 3, 2, 270);
    assert_eq!((w, h), (2, 3));
    assert_eq!(out, vec![3, 6, 2, 5, 1, 4]);
}

#[test]
fn row_stride_is_honoured() {
    // 每行补 2 个字节的对齐填充（真实设备上 Y 平面的行跨距常见这样的补齐）。
    let padded = vec![
        1, 2, 3, 9, 9, //
        4, 5, 6, 9, 9,
    ];
    let (w, h, out) = upright_luma(&padded, 5, 3, 2, 0);
    assert_eq!((w, h), (3, 2));
    assert_eq!(out, vec![1, 2, 3, 4, 5, 6]);

    let (_, _, out) = upright_luma(&padded, 5, 3, 2, 90);
    assert_eq!(out, vec![4, 1, 5, 2, 6, 3]);
}

#[test]
fn rgba_keeps_luma_in_all_three_channels() {
    let rgba = gray_to_rgba(&[0, 17, 255]);
    assert_eq!(rgba.len(), 12);
    assert_eq!(rgba, vec![0, 0, 0, 255, 17, 17, 17, 255, 255, 255, 255, 255]);
}

fn make_qr(text: &str) -> GrayImage {
    qrcode::QrCode::new(text.as_bytes())
        .expect("encode")
        .render::<Luma<u8>>()
        .quiet_zone(true)
        .module_dimensions(4, 4)
        .build()
}

fn decode(image: &GrayImage) -> Vec<String> {
    let mut prepared = rqrr::PreparedImage::prepare(image.clone());
    prepared
        .detect_grids()
        .iter()
        .filter_map(|grid| grid.decode().ok())
        .map(|(_, text)| text)
        .collect()
}

#[test]
fn a_sensor_frame_that_is_rotated_90_decodes_once_upright() {
    const PAYLOAD: &str = "X1_S01B06N772";
    let qr = make_qr(PAYLOAD);

    // 正向（竖屏）画布，二维码刻意不摆在中间：贴着左上角放，验的是坐标映射不是运气。
    let (up_w, up_h) = (480u32, 640u32);
    let mut upright = GrayImage::from_pixel(up_w, up_h, Luma([235]));
    image::imageops::overlay(&mut upright, &qr, 24, 36);
    assert_eq!(decode(&upright), vec![PAYLOAD.to_string()], "upright");

    // 传感器给的是横过来的帧：把正向画布逆时针转回 90°，再走一次摆正流程。
    let sensor = image::imageops::rotate270(&upright);
    assert_eq!((sensor.width(), sensor.height()), (up_h, up_w));

    let (out_w, out_h, luma) = upright_luma(sensor.as_raw(), sensor.width() as usize, up_h, up_w, 90);
    assert_eq!((out_w, out_h), (up_w, up_h));
    assert_eq!(luma, upright.as_raw().as_slice(), "摆正后应逐像素回到正向画布");

    let back = GrayImage::from_raw(out_w, out_h, luma).expect("gray");
    assert_eq!(decode(&back), vec![PAYLOAD.to_string()], "after upright");
}
