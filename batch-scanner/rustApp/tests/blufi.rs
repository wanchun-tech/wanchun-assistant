//! BluFi 参考帧逐字节比对（与 Android 版 BlufiProtocolTest 同一份 JSON）。

use num_bigint::BigUint;
use serde_json::Value;
use nsh_app_app::blufi::*;

fn reference() -> Value {
    let text = std::fs::read_to_string("tests/fixtures/blufi_ref_frames.json").expect("fixture");
    serde_json::from_str(&text).expect("json")
}

fn field<'a>(value: &'a Value, name: &str) -> &'a str {
    value[name].as_str().expect(name)
}

fn frame(name: &str) -> String {
    let data = reference();
    let frames = data["frames"].as_array().expect("frames");
    frames
        .iter()
        .find(|entry| entry["name"].as_str() == Some(name))
        .and_then(|entry| entry["hex"].as_str())
        .unwrap_or_else(|| panic!("frame {name}"))
        .to_string()
}

#[test]
fn dh_matches_reference() {
    let data = reference();
    let private = BigUint::parse_bytes(field(&data, "privHex").as_bytes(), 16).expect("priv");
    let pair = DhKeyPair::from_private(private);
    assert_eq!(to_hex(&pair.public_key), field(&data, "pubHex"));

    let device_public = hex_to_bytes(field(&data, "devPubHex"));
    assert_eq!(normalize_device_pub(&device_public).len(), 128);
    let key = pair.derive_md5_key(&device_public);
    assert_eq!(to_hex(&key), field(&data, "md5KeyHex"));
}

#[test]
fn frames_match_reference_byte_for_byte() {
    let data = reference();
    let private = BigUint::parse_bytes(field(&data, "privHex").as_bytes(), 16).expect("priv");
    let pair = DhKeyPair::from_private(private);
    let key = pair.derive_md5_key(&hex_to_bytes(field(&data, "devPubHex")));

    let mut codec = BlufiCodec::new();
    assert_eq!(
        to_hex(&codec.build_neg_total_len(NEGOTIATION_TOTAL_LEN).bytes),
        frame("negTotalLen")
    );

    let payload = negotiation_payload(&pair);
    assert_eq!(payload.len(), 264);
    let frames = codec.build_neg_payload(&payload);
    assert_eq!(frames.len(), 22, "协商载荷分片数");
    for (index, built) in frames.iter().enumerate() {
        let name = format!("neg{}", index + 1);
        assert_eq!(to_hex(&built.bytes), frame(&name), "{name}");
    }

    let opmode = codec.build_encrypted_control_frame(SUBTYPE_WIFI_MODE, &[0x01], &key);
    assert_eq!(to_hex(&opmode[0].bytes), frame("opmode"));

    let ssid = field(&data, "ssid").as_bytes().to_vec();
    let ssid_frames = codec.build_encrypted_data_frame(SUBTYPE_SET_SSID, &ssid, &key);
    assert_eq!(to_hex(&ssid_frames[0].bytes), frame("ssid24"));

    let pwd = field(&data, "pwd").as_bytes().to_vec();
    let pwd_frames = codec.build_encrypted_data_frame(SUBTYPE_SET_PWD, &pwd, &key);
    assert_eq!(to_hex(&pwd_frames[0].bytes), frame("pwd25"));

    assert_eq!(to_hex(&codec.build_end().bytes), frame("end"));
}

#[test]
fn parses_device_frame_back() {
    // 用参考的协商应答（明文）验证解析：设备回的是自己的公钥。
    let device_public = hex_to_bytes(&frame("neg1"));
    let parsed = parse_frame(&device_public, None).expect("parse");
    assert_eq!(parsed.sub_type, SUBTYPE_NEG);
    assert_eq!(parsed.payload.len(), 14);
    assert!(!parsed.encrypted);
}
