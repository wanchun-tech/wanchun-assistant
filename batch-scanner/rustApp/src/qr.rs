//! 二维码解码自检：不经过相机，生成一张带 PNG 的二维码再解回来。

use image::{GrayImage, Luma};

pub fn self_test() -> String {
    const PAYLOAD: &str = "X1_S01B06N772";

    // 1) 生成二维码并编码成 PNG（模拟"从文件/相册拿到的图片"）
    let code = match qrcode::QrCode::new(PAYLOAD.as_bytes()) {
        Ok(code) => code,
        Err(error) => return format!("生成二维码失败：{error}"),
    };
    let gray: GrayImage = code
        .render::<Luma<u8>>()
        .quiet_zone(true)
        .module_dimensions(8, 8)
        .build();

    let mut png = Vec::new();
    {
        let image = image::DynamicImage::ImageLuma8(gray.clone());
        if let Err(error) = image.write_to(
            &mut std::io::Cursor::new(&mut png),
            image::ImageFormat::Png,
        ) {
            return format!("编码 PNG 失败：{error}");
        }
    }

    // 2) 从 PNG 字节读回来（走真实的解码入口）
    let decoded_image = match image::load_from_memory(&png) {
        Ok(image) => image,
        Err(error) => return format!("读取 PNG 失败：{error}"),
    };
    let luma = decoded_image.to_luma8();

    // 3) rqrr 识别
    let mut prepared = rqrr::PreparedImage::prepare(luma);
    let grids = prepared.detect_grids();
    let found = grids
        .iter()
        .filter_map(|grid| grid.decode().ok())
        .map(|(_, text)| text)
        .next();

    match found {
        Some(text) if text == PAYLOAD => {
            format!("二维码图片解码 ok：{text}（PNG {} 字节）", png.len())
        }
        Some(text) => format!("解出了别的内容：{text}"),
        None => "PNG 读到了，但没有识别到二维码".to_owned(),
    }
}
