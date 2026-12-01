//! 单台 BluFi 配网：把 `blufi.rs` 的帧接到 blec 的 GATT 连接上。
//!
//! 帧重组（设备分片）与结果判断放在与平台无关的部分，可以离线单测；
//! Android 部分只负责连接、订阅、写特征与超时。

use crate::blufi;
use crate::provision::Outcome;
use std::collections::HashMap;

pub const SUBTYPE_NEG: u8 = 0x00;
pub const SUBTYPE_WIFI_STATUS: u8 = 0x0f;
pub const SUBTYPE_ERROR_REPORT: u8 = 0x12;

#[derive(Clone, Debug, PartialEq)]
pub enum Message {
    /// 设备回的安全协商应答（原始载荷）。
    Negotiated(Vec<u8>),
    WifiOk,
    WifiFailed,
    DeviceError(u8, usize),
}

/// 解析一帧设备上报；分片按子类型攒起来，凑齐后返回一条消息。
pub fn apply(
    raw: &[u8],
    key: Option<&[u8]>,
    reassembly: &mut HashMap<u8, Vec<u8>>,
) -> Option<Message> {
    let frame = blufi::parse_frame(raw, key)?;
    let buffer = reassembly.entry(frame.sub_type).or_default();
    if frame.fragmented {
        // 设备的分片帧每片载荷前 2 字节是总长度，逐片剥掉。
        if frame.payload.len() > 2 {
            buffer.extend_from_slice(&frame.payload[2..]);
        }
        return None;
    }
    let payload = if buffer.is_empty() {
        frame.payload
    } else {
        buffer.extend_from_slice(&frame.payload);
        std::mem::take(buffer)
    };
    match frame.sub_type {
        SUBTYPE_NEG => Some(Message::Negotiated(payload)),
        SUBTYPE_WIFI_STATUS => Some(if payload.len() == 3 {
            Message::WifiFailed
        } else {
            Message::WifiOk
        }),
        SUBTYPE_ERROR_REPORT => {
            Some(Message::DeviceError(payload.first().copied().unwrap_or(0xff), payload.len()))
        }
        _ => None,
    }
}

pub fn error_name(code: u8) -> &'static str {
    match code {
        0x00 => "序号错位",
        0x01 => "数据校验不过（会话密钥可能算错了）",
        0x02 => "解密失败",
        0x03 => "加密失败",
        0x04 => "初始化加密失败",
        0x05 => "DH 内存分配失败",
        0x06 => "DH 参数错",
        0x07 => "读参数失败",
        0x08 => "生成公钥失败",
        0x09 => "数据格式不对",
        0x0a => "MD5 计算失败",
        0x0b => "WiFi 扫描失败",
        _ => "未知错误码",
    }
}

pub fn friendly(error: &str) -> String {
    if error.contains("133") {
        return "蓝牙链路卡住（GATT 133）：关掉手机蓝牙再打开，然后重试".to_owned();
    }
    if error.contains("disconnect") || error.contains("断开") {
        return "连接中途断开：信号太弱，或设备刚被别的手机连上。靠近后重试".to_owned();
    }
    if error.is_empty() {
        return "蓝牙异常，请靠近设备后重试".to_owned();
    }
    error.to_owned()
}

/// 协商请求的总长度（与小程序、Kotlin 版一致）。
pub const NEG_TOTAL_LEN: u16 = blufi::NEGOTIATION_TOTAL_LEN;

#[cfg(not(target_os = "android"))]
pub fn provision(_address: &str, _ssid: &str, _password: &str) -> Outcome {
    Outcome::fail("非 Android 环境，无法连接蓝牙配网")
}

#[cfg(target_os = "android")]
pub use android::provision;

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use crate::blufi::{BlufiCodec, DhKeyPair};
    use std::sync::{Arc, Mutex};
    use std::time::Duration;

    const CONNECT_TIMEOUT: Duration = Duration::from_secs(30);
    const NEGOTIATE_TIMEOUT: Duration = Duration::from_secs(15);
    const WIFI_TIMEOUT: Duration = Duration::from_secs(50);
    const POLL: Duration = Duration::from_millis(50);

    #[derive(Default)]
    struct Events {
        key: Option<[u8; 16]>,
        reassembly: HashMap<u8, Vec<u8>>,
        negotiated: Option<Vec<u8>>,
        outcome: Option<Outcome>,
    }

    pub fn provision(address: &str, ssid: &str, password: &str) -> Outcome {
        let runtime = match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(error) => return Outcome::fail(&format!("创建 tokio runtime 失败：{error}")),
        };
        runtime.block_on(session(address, ssid, password))
    }

    async fn session(address: &str, ssid: &str, password: &str) -> Outcome {
        if let Err(error) = crate::ble_selftest::init_backend() {
            return Outcome::fail(&error);
        }
        let handler = match blec::init().await {
            Ok(handler) => handler,
            Err(error) => return Outcome::fail(&friendly(&error.to_string())),
        };

        let connection = match tokio::time::timeout(
            CONNECT_TIMEOUT,
            handler.connect(address, blec::OnDisconnectHandler::None, false),
        )
        .await
        {
            Ok(Ok(connection)) => connection,
            Ok(Err(error)) => return Outcome::fail(&friendly(&error.to_string())),
            Err(_) => {
                return Outcome::fail(
                    "连接超时：设备不在附近或信号太弱（也可能被别的手机连着）。靠近到 1 米内再试",
                );
            }
        };

        let outcome = run(&connection, ssid, password).await;
        tokio::time::sleep(Duration::from_millis(120)).await;
        let _ = connection.disconnect().await;
        outcome
    }

    async fn run(
        connection: &blec::Connection,
        ssid: &str,
        password: &str,
    ) -> Outcome {
        let services = match connection.services().await {
            Ok(services) => services,
            Err(error) => return Outcome::fail(&format!("读不到蓝牙服务：{error}")),
        };

        let mut picked = None;
        for service in &services {
            let mut write = None;
            let mut notify = None;
            for characteristic in &service.characteristics {
                let uuid = characteristic.uuid.to_string().to_uppercase();
                if uuid.contains("FF01") {
                    write = Some(characteristic.uuid);
                }
                if uuid.contains("FF02") {
                    notify = Some(characteristic.uuid);
                }
            }
            if let (Some(write), Some(notify)) = (write, notify) {
                picked = Some((service.uuid, write, notify));
                break;
            }
        }
        let Some((service, write, notify)) = picked else {
            return Outcome::fail("没找到配网服务/特征（FF01/FF02），确认设备处于配网模式");
        };

        let events = Arc::new(Mutex::new(Events::default()));
        let sink = events.clone();
        let subscribed = connection
            .subscribe(
                notify,
                Some(service),
                blec::SubscriptionHandler::Sync(Box::new(move |data| {
                    let mut state = sink.lock().expect("events");
                    let key: Option<[u8; 16]> = state.key;
                    if let Some(message) = apply(&data, key.as_ref().map(|value| &value[..]), &mut state.reassembly) {
                        match message {
                            Message::Negotiated(payload) => state.negotiated = Some(payload),
                            Message::WifiOk => state.outcome = Some(Outcome::ok("已联网")),
                            Message::WifiFailed => state.outcome = Some(Outcome::fail(
                                "设备连不上这个 WiFi（密码或频段不对）",
                            )),
                            Message::DeviceError(code, size) => state.outcome = Some(Outcome::fail(
                                &format!("设备报告异常：{}（码 {code}，{size} 字节）", error_name(code)),
                            )),
                        }
                    }
                })),
            )
            .await;
        if let Err(error) = subscribed {
            return Outcome::fail(&format!(
                "连上了但订阅通知失败：{error}。关掉手机蓝牙再打开，然后重试"
            ));
        }

        let mut codec = BlufiCodec::new();
        let dh = DhKeyPair::generate();

        // 1. 协商长度帧 + 2. 协商载荷分片
        if let Err(error) = write_frame(connection, service, write, &codec.build_neg_total_len(NEG_TOTAL_LEN).bytes).await {
            return Outcome::fail(&error);
        }
        tokio::time::sleep(Duration::from_millis(40)).await;
        for frame in codec.build_neg_payload(&blufi::negotiation_payload(&dh)) {
            if let Err(error) = write_frame(connection, service, write, &frame.bytes).await {
                return Outcome::fail(&error);
            }
            tokio::time::sleep(Duration::from_millis(30)).await;
        }

        // 3. 等设备回协商应答
        let negotiated = match wait_for(&events, NEGOTIATE_TIMEOUT, |state| state.negotiated.clone()).await {
            Some(value) => value,
            None => return Outcome::fail("设备未回安全协商应答"),
        };
        let key = dh.derive_md5_key(&blufi::normalize_device_pub(&negotiated));
        events.lock().expect("events").key = Some(key);

        // 4. opmode（STA） 5. SSID 6. 密码 7. 结束帧
        let frames = {
            let mut all = codec.build_encrypted_control_frame(blufi::SUBTYPE_WIFI_MODE, &[0x01], &key);
            all.extend(codec.build_encrypted_data_frame(blufi::SUBTYPE_SET_SSID, ssid.as_bytes(), &key));
            all.extend(codec.build_encrypted_data_frame(blufi::SUBTYPE_SET_PWD, password.as_bytes(), &key));
            all.push(codec.build_end());
            all
        };
        for frame in frames {
            if let Err(error) = write_frame(connection, service, write, &frame.bytes).await {
                return Outcome::fail(&error);
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }

        // 8. 等设备回报联网结果
        match wait_for(&events, WIFI_TIMEOUT, |state| state.outcome.clone()).await {
            Some(outcome) => outcome,
            None => Outcome::fail("设备未回报联网结果（超时）"),
        }
    }

    async fn write_frame(
        connection: &blec::Connection,
        service: uuid::Uuid,
        characteristic: uuid::Uuid,
        bytes: &[u8],
    ) -> Result<(), String> {
        connection
            .send_data(
                characteristic,
                Some(service),
                bytes,
                blec::models::WriteType::WithResponse,
            )
            .await
            .map_err(|error| friendly(&format!("蓝牙写入失败：{error}，请靠近设备后重试")))
    }

    async fn wait_for<T>(
        events: &Arc<Mutex<Events>>,
        timeout: Duration,
        read: impl Fn(&Events) -> Option<T>,
    ) -> Option<T> {
        let deadline = tokio::time::Instant::now() + timeout;
        loop {
            if let Some(value) = read(&events.lock().expect("events")) {
                return Some(value);
            }
            if tokio::time::Instant::now() >= deadline {
                return None;
            }
            tokio::time::sleep(POLL).await;
        }
    }
}
