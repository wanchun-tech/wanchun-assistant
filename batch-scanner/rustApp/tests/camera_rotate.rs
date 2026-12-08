//! 相机帧「摆正」的数学：旋转角、取样映射、行跨距，以及旋转之后还能解出二维码。
//!
//! 这些都是纯函数（不碰 Camera2），所以能在桌面 `cargo test` 里跑；
//! 设备上只是把同一份函数套到 Y 平面上。

use image::{GrayImage, Luma};
use nsh_app_app::camera::{
    BT601_LIMITED, BT709_LIMITED, YuvFrame, color_matrix_for, fit_box, fit_rect, gray_to_rgba,
    guide_rect_in_frame, guide_side, preview_point_to_frame, upright_luma, upright_rotation,
    yuv_to_upright,
};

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

/// BT.601 limited range 的正向换算（ITU-R BT.601 / JFIF 那套系数），
/// 用来给「YUV → RGB」的反向换算做对照。
fn bt601_limited_from_rgb(r: u8, g: u8, b: u8) -> (u8, u8, u8) {
    let (r, g, b) = (f32::from(r), f32::from(g), f32::from(b));
    let y = 16.0 + (65.481 * r + 128.553 * g + 24.966 * b) / 255.0;
    let cb = 128.0 + (-37.797 * r - 74.203 * g + 112.0 * b) / 255.0;
    let cr = 128.0 + (112.0 * r - 93.786 * g - 18.214 * b) / 255.0;
    (y.round() as u8, cb.round() as u8, cr.round() as u8)
}

fn pixel(rgba: &[u8], width: usize, x: usize, y: usize) -> (u8, u8, u8) {
    let at = (y * width + x) * 4;
    (rgba[at], rgba[at + 1], rgba[at + 2])
}

#[test]
fn yuv_rgb_and_gray_share_one_mapping() {
    // 4×2 的 Y 平面，行跨距 8（模拟尾部对齐补齐）；U/V 填中性色度。
    let y = vec![
        10u8, 20, 30, 40, 50, 60, 0, 0, //
        70, 80, 90, 100, 110, 120, 0, 0,
    ];
    let u = vec![128u8; 8];
    let v = vec![128u8; 8];
    let frame = YuvFrame {
        y: &y,
        y_row_stride: 8,
        u: &u,
        u_row_stride: 4,
        u_pixel_stride: 1,
        v: &v,
        v_row_stride: 4,
        v_pixel_stride: 1,
        width: 4,
        height: 2,
    };
    let mut rgba = Vec::new();
    let mut gray = Vec::new();
    let (out_w, out_h) = yuv_to_upright(&frame, 90, BT601_LIMITED, &mut rgba, &mut gray);

    // 预览用的灰度必须和 rqrr 路径的 `upright_luma` 逐像素相同（同一坐标系）。
    let (luma_w, luma_h, luma) = upright_luma(&y, 8, 4, 2, 90);
    assert_eq!((out_w, out_h), (luma_w, luma_h));
    assert_eq!(gray, luma);
    assert_eq!(rgba.len(), (out_w * out_h * 4) as usize);
    // 中性色度下 R=G=B（灰度），亮度取的是 R 通道。
    for index in 0..luma.len() {
        let at = index * 4;
        assert_eq!(rgba[at], rgba[at + 1]);
        assert_eq!(rgba[at + 1], rgba[at + 2]);
    }
}

#[test]
fn yuv_420_888_becomes_color_for_planar_and_interleaved() {
    // 4×2：左 2×2 一块红、右 2×2 一块蓝（每块内色度一致，才能用 4:2:0 还原）。
    let red = bt601_limited_from_rgb(255, 0, 0);
    let blue = bt601_limited_from_rgb(0, 0, 255);
    let y = vec![
        red.0, red.0, blue.0, blue.0, //
        red.0, red.0, blue.0, blue.0,
    ];

    // I420：U、V 各自一个平面，pixel_stride = 1。
    let u_planar = vec![red.1, blue.1];
    let v_planar = vec![red.2, blue.2];
    let planar = YuvFrame {
        y: &y,
        y_row_stride: 4,
        u: &u_planar,
        u_row_stride: 2,
        u_pixel_stride: 1,
        v: &v_planar,
        v_row_stride: 2,
        v_pixel_stride: 1,
        width: 4,
        height: 2,
    };

    // NV12 式交错：U/V 在同一块缓冲里，U 在前，pixel_stride = 2。
    // 这里不靠猜顺序：U 平面从 0 开始、V 平面从 1 开始，各自按 pixel_stride 取。
    let interleaved = vec![red.1, red.2, blue.1, blue.2];
    let nv12 = YuvFrame {
        y: &y,
        y_row_stride: 4,
        u: &interleaved[..],
        u_row_stride: 4,
        u_pixel_stride: 2,
        v: &interleaved[1..],
        v_row_stride: 4,
        v_pixel_stride: 2,
        width: 4,
        height: 2,
    };

    let mut planar_rgba = Vec::new();
    let mut planar_gray = Vec::new();
    let mut nv12_rgba = Vec::new();
    let mut nv12_gray = Vec::new();
    let planar_size = yuv_to_upright(&planar, 0, BT601_LIMITED, &mut planar_rgba, &mut planar_gray);
    let nv12_size = yuv_to_upright(&nv12, 0, BT601_LIMITED, &mut nv12_rgba, &mut nv12_gray);
    assert_eq!(planar_size, (4, 2));
    assert_eq!(nv12_size, (4, 2));
    // 两种排布必须得到同一张图。
    assert_eq!(planar_rgba, nv12_rgba);
    assert_eq!(planar_gray, nv12_gray);

    let (r, g, b) = pixel(&planar_rgba, 4, 0, 0);
    assert!(
        (i32::from(r) - 255).abs() <= 6 && g <= 6 && b <= 6,
        "红块应还原成红色，得到 {r},{g},{b}"
    );
    let (r, g, b) = pixel(&planar_rgba, 4, 3, 1);
    assert!(
        r <= 6 && g <= 6 && (i32::from(b) - 255).abs() <= 6,
        "蓝块应还原成蓝色，得到 {r},{g},{b}"
    );
    // 色域/range 的选择：SD 预览 640×480 用 BT.601，1280×720 用 BT.709，都是 limited range。
    assert_eq!(color_matrix_for(640, 480), BT601_LIMITED);
    assert_eq!(color_matrix_for(1280, 720), BT709_LIMITED);
    assert_eq!(color_matrix_for(480, 640), BT601_LIMITED);
}

#[test]
fn preview_box_fits_the_available_area() {
    // 竖屏 3:4，可用 360×600 → 宽度是瓶颈。
    assert_eq!(fit_box(360.0, 600.0, 480, 640), (360.0, 480.0));
    // 横屏 4:3，可用 800×300 → 高度是瓶颈，不会越界。
    assert_eq!(fit_box(800.0, 300.0, 640, 480), (400.0, 300.0));
    // 窄高小屏 240×300 放竖屏帧 → 225×300。
    assert_eq!(fit_box(240.0, 300.0, 480, 640), (225.0, 300.0));
    // 量不到尺寸、或还没有帧时不画（0×0），不会出现负数。
    assert_eq!(fit_box(0.0, 300.0, 480, 640), (0.0, 0.0));
    assert_eq!(fit_box(360.0, 600.0, 0, 0), (0.0, 0.0));
    // 任何情况下都保持帧的宽高比（横竖切换只换数字，不换算法）。
    let (w, h) = fit_box(800.0, 300.0, 640, 480);
    assert!((w / h - 640.0 / 480.0).abs() < 0.001);
}

#[test]
fn guide_and_points_map_back_to_frame_pixels() {
    // 盒子与帧同比例（360×480 对 480×640）：框内归一化坐标 × 帧尺寸。
    let (fx, fy) = preview_point_to_frame(180.0, 240.0, 360.0, 480.0, 480, 640);
    assert!((fx - 240.0).abs() < 0.001, "{fx}");
    assert!((fy - 320.0).abs() < 0.001, "{fy}");

    // 盒子比帧「宽」一个像素时，Contain 左右各留 0.5，映射先扣留白。
    let (left, top, rect_w, rect_h) = fit_rect(361.0, 480.0, 480, 640);
    assert!((left - 0.5).abs() < 0.001 && top == 0.0);
    assert!((rect_w - 360.0).abs() < 0.001 && (rect_h - 480.0).abs() < 0.001);
    let (fx, _) = preview_point_to_frame(0.5, 0.0, 361.0, 480.0, 480, 640);
    assert!(fx.abs() < 0.001, "留白里的点夹到帧左边界：{fx}");

    // 引导框：正方形、在盒子里，折算回帧像素也在帧内。
    for (box_w, box_h) in [(360.0_f32, 480.0_f32), (400.0, 300.0), (225.0, 300.0)] {
        let side = guide_side(box_w, box_h);
        assert!(side > 0.0 && side <= box_w && side <= box_h, "{box_w}x{box_h}: {side}");
    }
    let (x, y, w, h) = guide_rect_in_frame(400.0, 300.0, 640, 480);
    assert!((w - h).abs() < 0.001);
    assert!(x >= -0.001 && y >= -0.001);
    assert!(x + w <= 640.0 + 0.001 && y + h <= 480.0 + 0.001);
    // 横屏 4:3 盒 400×300 里框边长 186，按 640/400 折回帧是 297.6。
    assert!((w - 297.6).abs() < 0.01, "{w}");
}
