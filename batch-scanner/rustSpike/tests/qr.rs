//! 验证 Rust 侧二维码解码：生成一张二维码，再解出原文。

use image::{GrayImage, Luma};

fn make_qr(text: &str) -> GrayImage {
    qrcode::QrCode::new(text.as_bytes())
        .expect("encode")
        .render::<Luma<u8>>()
        .quiet_zone(true)
        .module_dimensions(8, 8)
        .build()
}

fn decode(image: GrayImage) -> Vec<String> {
    let mut prepared = rqrr::PreparedImage::prepare(image);
    prepared
        .detect_grids()
        .iter()
        .filter_map(|grid| grid.decode().ok())
        .map(|(_, text)| text)
        .collect()
}

#[test]
fn decodes_qr_roundtrip() {
    let payload = "X1_S01B06N772";
    let image = make_qr(payload);

    let found = decode(image.clone());
    assert_eq!(found, vec![payload.to_string()], "full size");

    let small = image::imageops::resize(
        &image,
        image.width() / 2,
        image.height() / 2,
        image::imageops::FilterType::Nearest,
    );
    assert_eq!(decode(small), vec![payload.to_string()], "half size");
}
