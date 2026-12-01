//! 二维码解码自检：不经过相机，生成一张带 PNG 的二维码再解回来。

use image::{GrayImage, Luma};

pub(crate) fn extract_device_id(raw: &str) -> String {
    const KEYS: [&str; 6] = ["deviceId", "device_id", "deviceid", "id", "sn", "SN"];
    let raw = raw.trim();
    if let Ok(serde_json::Value::Object(fields)) = serde_json::from_str(raw) {
        for key in KEYS {
            let value = match fields.get(key) {
                Some(serde_json::Value::String(value)) => value.trim().to_owned(),
                Some(serde_json::Value::Number(value)) => value.to_string(),
                Some(serde_json::Value::Bool(value)) => value.to_string(),
                _ => continue,
            };
            if !value.is_empty() {
                return value;
            }
        }
    }

    if let Some((_, query)) = raw.split_once('?') {
        for (key, value) in query.split('&').filter_map(|pair| pair.split_once('=')) {
            if !KEYS.contains(&key) {
                continue;
            }
            let mut decoded = Vec::with_capacity(value.len());
            let mut bytes = value.as_bytes();
            while let Some((&byte, rest)) = bytes.split_first() {
                if let [b'%', high, low, tail @ ..] = bytes
                    && let (Some(high), Some(low)) =
                        (char::from(*high).to_digit(16), char::from(*low).to_digit(16))
                {
                    decoded.push((high * 16 + low) as u8);
                    bytes = tail;
                } else {
                    decoded.push(if byte == b'+' { b' ' } else { byte });
                    bytes = rest;
                }
            }
            let value = String::from_utf8_lossy(&decoded);
            if !value.trim().is_empty() {
                return value.trim().to_owned();
            }
        }
    }
    raw.to_owned()
}

pub(crate) fn decode_photo(bytes: &[u8]) -> Result<String, String> {
    let image = image::load_from_memory(bytes).map_err(|error| format!("读取图片失败：{error}"))?;
    let mut prepared = rqrr::PreparedImage::prepare(image.into_luma8());
    let mut codes = prepared
        .detect_grids()
        .into_iter()
        .filter_map(|grid| grid.decode().ok().map(|(_, text)| text))
        .filter(|code| !code.trim().is_empty());
    let code = codes.next().ok_or("图片中未识别到二维码")?;
    if codes.any(|other| other != code) {
        return Err("图片中有多个二维码，请选择只含一个二维码的图片".to_owned());
    }
    Ok(code)
}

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
        let image = image::DynamicImage::ImageLuma8(gray);
        if let Err(error) = image.write_to(
            &mut std::io::Cursor::new(&mut png),
            image::ImageFormat::Png,
        ) {
            return format!("编码 PNG 失败：{error}");
        }
    }

    match decode_photo(&png) {
        Ok(text) if text == PAYLOAD => {
            format!("二维码图片解码 ok：{text}（PNG {} 字节）", png.len())
        }
        Ok(text) => format!("解出了别的内容：{text}"),
        Err(error) => error,
    }
}
