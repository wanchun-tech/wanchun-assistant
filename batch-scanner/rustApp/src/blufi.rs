//! BluFi（ESP-Blufi）协议：帧构造、CRC16、AES-OFB、DH 协商。
//!
//! 与 Android 版（`shared/androidMain/.../BlufiProtocol.kt`）逐字节一致，
//! 参考帧由厂家 demo 生成，`tests/blufi.rs` 逐帧比对。

use aes::cipher::{generic_array::GenericArray, BlockEncrypt, KeyInit};
use aes::Aes128;
use md5::{Digest, Md5};
use num_bigint::BigUint;
use rand::RngCore;
use std::sync::LazyLock;

pub const PACKAGE_VALUE: u8 = 0x01;
pub const PACKAGE_CONTROL: u8 = 0x00;

pub const SUBTYPE_NEG: u8 = 0x00;
pub const SUBTYPE_WIFI_MODE: u8 = 0x02;
pub const SUBTYPE_END: u8 = 0x03;
pub const SUBTYPE_SET_SSID: u8 = 0x02;
pub const SUBTYPE_SET_PWD: u8 = 0x03;
pub const SUBTYPE_WIFI_STATUS: u8 = 0x0f;
pub const SUBTYPE_ERROR_REPORT: u8 = 0x12;

pub const CTRL_ENCRYPTED: u8 = 1;
pub const CTRL_CHECKSUM: u8 = 1 << 1;
pub const CTRL_FRAG: u8 = 1 << 4;

pub const FRAGMENT_SIZE: usize = 12;

pub const DH_G: u32 = 2;
pub const DH_P_HEX: &str = concat!(
    "cf5cf5c38419a724957ff5dd323b9c45c3cdd261eb740f69aa94b8bb1a5c9640",
    "9153bd76b24222d03274e4725a5406092e9e82e9135c643cae98132b0d95f7d6",
    "5347c68afc1e677da90e51bbab5f5cf429c291b4ba39c6b2dc5e8c7231e46aa77",
    "28e87664532cdf547be20c9a3fa8342be6e34371a27c06f7dc0edddd2f86373",
);

pub static DH_P: LazyLock<BigUint> =
    LazyLock::new(|| BigUint::parse_bytes(DH_P_HEX.as_bytes(), 16).expect("DH p"));

// ---------- CRC16-CCITT ----------

static CRC_TABLE: LazyLock<[u16; 256]> = LazyLock::new(|| {
    let mut table = [0u16; 256];
    for (index, slot) in table.iter_mut().enumerate() {
        let mut crc = (index as u16) << 8;
        for _ in 0..8 {
            crc = if crc & 0x8000 != 0 {
                (crc << 1) ^ 0x1021
            } else {
                crc << 1
            };
        }
        *slot = crc;
    }
    table
});

/// 与 Kotlin 侧同一张表、同一个 initial 语义。
pub fn crc16(initial: u16, bytes: &[u8]) -> u16 {
    let mut crc = !initial;
    for byte in bytes {
        crc = CRC_TABLE[(((crc >> 8) ^ (*byte as u16)) & 0xff) as usize] ^ (crc << 8);
    }
    !crc
}

// ---------- 加密与 DH ----------

/// AES-OFB：IV 首字节是帧序号，与小程序/参考实现一致。
pub fn aes_ofb(key: &[u8], sequence: u8, data: &[u8]) -> Vec<u8> {
    if data.is_empty() {
        return Vec::new();
    }
    let cipher = Aes128::new(GenericArray::from_slice(&key[..16]));
    let mut feedback = [0u8; 16];
    feedback[0] = sequence;
    let mut out = Vec::with_capacity(data.len());
    for chunk in data.chunks(16) {
        let mut block = GenericArray::clone_from_slice(&feedback);
        cipher.encrypt_block(&mut block);
        feedback.copy_from_slice(&block);
        for (index, byte) in chunk.iter().enumerate() {
            out.push(byte ^ block[index]);
        }
    }
    out
}

pub fn md5(key: &[u8]) -> [u8; 16] {
    let mut hasher = Md5::new();
    hasher.update(key);
    hasher.finalize().into()
}

pub fn biguint_to_bytes(value: &BigUint, length: usize) -> Vec<u8> {
    let raw = value.to_bytes_be();
    let mut out = vec![0u8; length];
    let start = length.saturating_sub(raw.len());
    out[start..].copy_from_slice(&raw[raw.len().saturating_sub(length)..]);
    out
}

/// DH 客户端密钥对（1024 位，与小程序同一组 p/g）。
pub struct DhKeyPair {
    pub private_key: BigUint,
    pub public_key: Vec<u8>,
}

impl DhKeyPair {
    pub fn generate() -> Self {
        let mut raw = [0u8; 128];
        rand::thread_rng().fill_bytes(&mut raw);
        let p = &*DH_P;
        let two = BigUint::from(2u32);
        let mut private = BigUint::from_bytes_be(&raw) % (p - &two);
        if private < two {
            private = two.clone();
        }
        Self::from_private(private)
    }

    pub fn from_private(private_key: BigUint) -> Self {
        let public = BigUint::from(DH_G).modpow(&private_key, &DH_P);
        Self {
            private_key,
            public_key: biguint_to_bytes(&public, 128),
        }
    }

    /// 设备公钥 → 共享密钥 → MD5 会话密钥。
    pub fn derive_md5_key(&self, device_public_key: &[u8]) -> [u8; 16] {
        let device = BigUint::from_bytes_be(&normalize_device_pub(device_public_key));
        let secret = device.modpow(&self.private_key, &DH_P);
        md5(&biguint_to_bytes(&secret, 128))
    }
}

/// 设备公钥一律按 128 字节处理：长的取后 128，短的左边补零。
pub fn normalize_device_pub(raw: &[u8]) -> Vec<u8> {
    if raw.len() == 128 {
        return raw.to_vec();
    }
    if raw.len() > 128 {
        return raw[raw.len() - 128..].to_vec();
    }
    let mut out = vec![0u8; 128 - raw.len()];
    out.extend_from_slice(raw);
    out
}

// ---------- 帧 ----------

#[derive(Clone, Debug)]
pub struct Frame {
    pub bytes: Vec<u8>,
    pub seq: u8,
    pub encrypted: bool,
}

#[derive(Clone, Debug)]
pub struct ParsedFrame {
    pub package_type: u8,
    pub sub_type: u8,
    pub payload: Vec<u8>,
    pub fragmented: bool,
    pub encrypted: bool,
}

#[derive(Default)]
pub struct BlufiCodec {
    sequence: u8,
}

impl BlufiCodec {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn seq(&self) -> u8 {
        self.sequence
    }

    fn type_byte(package_type: u8, sub_type: u8) -> u8 {
        (sub_type << 2) | package_type
    }

    fn frame(package_type: u8, sub_type: u8, control: u8, seq: u8, data: &[u8]) -> Vec<u8> {
        let mut bytes = vec![
            Self::type_byte(package_type, sub_type),
            control,
            seq,
            data.len() as u8,
        ];
        bytes.extend_from_slice(data);
        bytes
    }

    /// 协商长度帧（seq 不递增）。
    pub fn build_neg_total_len(&self, total_length: u16) -> Frame {
        let data = [
            SUBTYPE_NEG,
            (total_length >> 8) as u8,
            (total_length & 0xff) as u8,
        ];
        Frame {
            bytes: Self::frame(PACKAGE_VALUE, SUBTYPE_NEG, 0, self.sequence, &data),
            seq: self.sequence,
            encrypted: false,
        }
    }

    /// 协商数据帧（分片，明文 + CRC）。
    pub fn build_neg_payload(&mut self, payload: &[u8]) -> Vec<Frame> {
        let mut frames = Vec::new();
        let mut rest = payload;
        while !rest.is_empty() {
            self.sequence = self.sequence.wrapping_add(1);
            let is_frag = rest.len() > 16;
            let body: Vec<u8> = if is_frag {
                let total = rest.len() as u16;
                let mut body = vec![(total & 0xff) as u8, (total >> 8) as u8];
                body.extend_from_slice(&rest[..FRAGMENT_SIZE]);
                rest = &rest[FRAGMENT_SIZE..];
                body
            } else {
                let body = rest.to_vec();
                rest = &[];
                body
            };
            let length = body.len() as u8;
            let crc = crc16(0, &[&[self.sequence, length][..], &body].concat());
            let control = CTRL_CHECKSUM | if is_frag { CTRL_FRAG } else { 0 };
            let mut bytes =
                Self::frame(PACKAGE_VALUE, SUBTYPE_NEG, control, self.sequence, &body);
            bytes.push((crc & 0xff) as u8);
            bytes.push((crc >> 8) as u8);
            frames.push(Frame {
                bytes,
                seq: self.sequence,
                encrypted: false,
            });
        }
        frames
    }

    pub fn build_encrypted_data_frame(
        &mut self,
        sub_type: u8,
        payload: &[u8],
        key: &[u8],
    ) -> Vec<Frame> {
        self.build_encrypted(PACKAGE_VALUE, sub_type, payload, key)
    }

    pub fn build_encrypted_control_frame(
        &mut self,
        sub_type: u8,
        payload: &[u8],
        key: &[u8],
    ) -> Vec<Frame> {
        self.build_encrypted(PACKAGE_CONTROL, sub_type, payload, key)
    }

    /// 结束帧（控制帧，无载荷，带加密位，不带校验）。
    pub fn build_end(&mut self) -> Frame {
        self.sequence = self.sequence.wrapping_add(1);
        Frame {
            bytes: vec![
                Self::type_byte(PACKAGE_CONTROL, SUBTYPE_END),
                CTRL_ENCRYPTED,
                self.sequence,
                0,
            ],
            seq: self.sequence,
            encrypted: true,
        }
    }

    fn build_encrypted(
        &mut self,
        package_type: u8,
        sub_type: u8,
        payload: &[u8],
        key: &[u8],
    ) -> Vec<Frame> {
        let mut frames = Vec::new();
        let mut rest = payload;
        loop {
            self.sequence = self.sequence.wrapping_add(1);
            let is_frag = rest.len() > 16;
            let body: Vec<u8> = if is_frag {
                let total = rest.len() as u16;
                let mut body = vec![(total & 0xff) as u8, (total >> 8) as u8];
                body.extend_from_slice(&rest[..FRAGMENT_SIZE]);
                rest = &rest[FRAGMENT_SIZE..];
                body
            } else {
                let body = rest.to_vec();
                rest = &[];
                body
            };
            let length = body.len() as u8;
            let crc = crc16(0, &[&[self.sequence, length][..], &body].concat());
            let encrypted = aes_ofb(key, self.sequence, &body);
            let control =
                CTRL_ENCRYPTED | CTRL_CHECKSUM | if is_frag { CTRL_FRAG } else { 0 };
            let mut bytes =
                Self::frame(package_type, sub_type, control, self.sequence, &encrypted);
            bytes.push((crc & 0xff) as u8);
            bytes.push((crc >> 8) as u8);
            frames.push(Frame {
                bytes,
                seq: self.sequence,
                encrypted: true,
            });
            if rest.is_empty() {
                break;
            }
        }
        frames
    }
}

/// 解析设备上报的一帧（不解密就只拿密文）。
pub fn parse_frame(raw: &[u8], key: Option<&[u8]>) -> Option<ParsedFrame> {
    if raw.len() < 4 {
        return None;
    }
    let type_byte = raw[0];
    let control = raw[1];
    let seq = raw[2];
    let length = raw[3] as usize;
    if raw.len() < 4 + length {
        return None;
    }
    let encrypted = control & CTRL_ENCRYPTED != 0;
    let fragmented = control & CTRL_FRAG != 0;
    let mut payload = raw[4..4 + length].to_vec();
    if encrypted {
        payload = aes_ofb(key?, seq, &payload);
    }
    Some(ParsedFrame {
        package_type: type_byte & 0x03,
        sub_type: type_byte >> 2,
        payload,
        fragmented,
        encrypted,
    })
}

pub fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

pub fn hex_to_bytes(hex: &str) -> Vec<u8> {
    (0..hex.len() / 2)
        .map(|index| u8::from_str_radix(&hex[index * 2..index * 2 + 2], 16).expect("hex"))
        .collect()
}

/// 协商载荷：版本 + p + g + 客户端公钥，长度固定 264 字节。
pub fn negotiation_payload(key_pair: &DhKeyPair) -> Vec<u8> {
    let p = hex_to_bytes(DH_P_HEX);
    let mut payload = vec![0x01, 0x00, 0x80];
    payload.extend_from_slice(&p);
    payload.extend_from_slice(&[0x00, 0x01, DH_G as u8]);
    payload.extend_from_slice(&[0x00, 0x80]);
    payload.extend_from_slice(&key_pair.public_key);
    payload
}

/// 协商总长度帧里的数字：与 Kotlin 实现一致，这里写 263，实际载荷 264。
pub const NEGOTIATION_TOTAL_LEN: u16 = 128 + 1 + 128 + 6;
