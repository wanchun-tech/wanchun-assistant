//! 配网会话的帧重组与结果判断（与设备交互的部分在真机上跑，这里覆盖解析）。

use nsh_app_app::blufi::{self, BlufiCodec, DhKeyPair};
use nsh_app_app::blufi_session::{apply, Message};
use std::collections::HashMap;

const KEY: [u8; 16] = [7; 16];

#[test]
fn negotiation_reply_is_reassembled_from_fragments() {
    let dh = DhKeyPair::generate();
    let reply = blufi::negotiation_payload(&dh);
    let mut codec = BlufiCodec::new();
    let frames = codec.build_neg_payload(&reply);
    assert!(frames.len() > 1, "协商载荷必须是分片帧");

    let mut reassembly = HashMap::new();
    let mut messages = Vec::new();
    for frame in &frames {
        if let Some(message) = apply(&frame.bytes, None, &mut reassembly) {
            messages.push(message);
        }
    }

    assert_eq!(messages.len(), 1);
    match &messages[0] {
        Message::Negotiated(payload) => assert_eq!(payload, &reply),
        other => panic!("期望协商应答，得到 {other:?}"),
    }
    assert!(reassembly.values().all(|buffer| buffer.is_empty()));
}

#[test]
fn wifi_status_three_bytes_means_failed() {
    let mut codec = BlufiCodec::new();
    let frames = codec.build_encrypted_data_frame(
        blufi::SUBTYPE_WIFI_STATUS,
        &[0x01, 0x01, 0x00],
        &KEY,
    );
    let mut reassembly = HashMap::new();
    assert_eq!(
        apply(&frames[0].bytes, Some(&KEY), &mut reassembly),
        Some(Message::WifiFailed)
    );

    let mut codec = BlufiCodec::new();
    let frames = codec.build_encrypted_data_frame(blufi::SUBTYPE_WIFI_STATUS, &[0x01], &KEY);
    assert_eq!(
        apply(&frames[0].bytes, Some(&KEY), &mut reassembly),
        Some(Message::WifiOk)
    );
}

#[test]
fn encrypted_frame_is_dropped_without_key() {
    let mut codec = BlufiCodec::new();
    let frames = codec.build_encrypted_data_frame(blufi::SUBTYPE_WIFI_STATUS, &[0x01], &KEY);
    let mut reassembly = HashMap::new();
    assert_eq!(apply(&frames[0].bytes, None, &mut reassembly), None);
}

#[test]
fn error_report_carries_device_code() {
    let mut codec = BlufiCodec::new();
    let frames =
        codec.build_encrypted_control_frame(blufi::SUBTYPE_ERROR_REPORT, &[0x02, 0x00], &KEY);
    let mut reassembly = HashMap::new();
    assert_eq!(
        apply(&frames[0].bytes, Some(&KEY), &mut reassembly),
        Some(Message::DeviceError(0x02, 2))
    );
}
