// BluFi 参考实现（直接照搬万椿小程序 mini/pages/add-device/utils/blufi.js 的算法），
// 用固定的 DH 私钥与固定的设备公钥，输出各帧十六进制，供 Dart 端逐字节比对。
const crypto = require('crypto');
// AES-128-OFB 与 MD5 直接用 Node 内置实现（与厂家 demo 的 aes-js / blueimp-md5 同算法）

const FRAME_CTRL_POSITION_ENCRYPTED = 0;
const FRAME_CTRL_POSITION_CHECKSUM = 1;
const FRAME_CTRL_POSITION_DATA_DIRECTION = 2;
const FRAME_CTRL_POSITION_REQUIRE_ACK = 3;
const FRAME_CTRL_POSITION_FRAG = 4;
const DIRECTION_OUTPUT = 0;
const AES_BASE_IV = [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0];
const NEG_SET_SEC_TOTAL_LEN = 0x00;
const NEG_SET_SEC_ALL_DATA = 0x01;
const PACKAGE_VALUE = 0x01;
const SUBTYPE_NEG = 0x00;
const SUBTYPE_WIFI_MODEl = 0x02;
const SUBTYPE_END = 0x03;
const PACKAGE_CONTROL_VALUE = 0x00;
const SUBTYPE_SET_SSID = 0x02;
const SUBTYPE_SET_PWD = 0x03;

const DH_P = "cf5cf5c38419a724957ff5dd323b9c45c3cdd261eb740f69aa94b8bb1a5c96409153bd76b24222d03274e4725a5406092e9e82e9135c643cae98132b0d95f7d65347c68afc1e677da90e51bbab5f5cf429c291b4ba39c6b2dc5e8c7231e46aa7728e87664532cdf547be20c9a3fa8342be6e34371a27c06f7dc0edddd2f86373";
const DH_G = "02";

let sequenceControl = 0;

const CRC_TB = [0x0000,0x1021,0x2042,0x3063,0x4084,0x50a5,0x60c6,0x70e7,0x8108,0x9129,0xa14a,0xb16b,0xc18c,0xd1ad,0xe1ce,0xf1ef,0x1231,0x0210,0x3273,0x2252,0x52b5,0x4294,0x72f7,0x62d6,0x9339,0x8318,0xb37b,0xa35a,0xd3bd,0xc39c,0xf3ff,0xe3de,0x2462,0x3443,0x0420,0x1401,0x64e6,0x74c7,0x44a4,0x5485,0xa56a,0xb54b,0x8528,0x9509,0xe5ee,0xf5cf,0xc5ac,0xd58d,0x3653,0x2672,0x1611,0x0630,0x76d7,0x66f6,0x5695,0x46b4,0xb75b,0xa77a,0x9719,0x8738,0xf7df,0xe7fe,0xd79d,0xc7bc,0x48c4,0x58e5,0x6886,0x78a7,0x0840,0x1861,0x2802,0x3823,0xc9cc,0xd9ed,0xe98e,0xf9af,0x8948,0x9969,0xa90a,0xb92b,0x5af5,0x4ad4,0x7ab7,0x6a96,0x1a71,0x0a50,0x3a33,0x2a12,0xdbfd,0xcbdc,0xfbbf,0xeb9e,0x9b79,0x8b58,0xbb3b,0xab1a,0x6ca6,0x7c87,0x4ce4,0x5cc5,0x2c22,0x3c03,0x0c60,0x1c41,0xedae,0xfd8f,0xcdec,0xddcd,0xad2a,0xbd0b,0x8d68,0x9d49,0x7e97,0x6eb6,0x5ed5,0x4ef4,0x3e13,0x2e32,0x1e51,0x0e70,0xff9f,0xefbe,0xdfdd,0xcffc,0xbf1b,0xaf3a,0x9f59,0x8f78,0x9188,0x81a9,0xb1ca,0xa1eb,0xd10c,0xc12d,0xf14e,0xe16f,0x1080,0x00a1,0x30c2,0x20e3,0x5004,0x4025,0x7046,0x6067,0x83b9,0x9398,0xa3fb,0xb3da,0xc33d,0xd31c,0xe37f,0xf35e,0x02b1,0x1290,0x22f3,0x32d2,0x4235,0x5214,0x6277,0x7256,0xb5ea,0xa5cb,0x95a8,0x8589,0xf56e,0xe54f,0xd52c,0xc50d,0x34e2,0x24c3,0x14a0,0x0481,0x7466,0x6447,0x5424,0x4405,0xa7db,0xb7fa,0x8799,0x97b8,0xe75f,0xf77e,0xc71d,0xd73c,0x26d3,0x36f2,0x0691,0x16b0,0x6657,0x7676,0x4615,0x5634,0xd94c,0xc96d,0xf90e,0xe92f,0x99c8,0x89e9,0xb98a,0xa9ab,0x5844,0x4865,0x7806,0x6827,0x18c0,0x08e1,0x3882,0x28a3,0xcb7d,0xdb5c,0xeb3f,0xfb1e,0x8bf9,0x9bd8,0xabbb,0xbb9a,0x4a75,0x5a54,0x6a37,0x7a16,0x0af1,0x1ad0,0x2ab3,0x3a92,0xfd2e,0xed0f,0xdd6c,0xcd4d,0xbdaa,0xad8b,0x9de8,0x8dc9,0x7c26,0x6c07,0x5c64,0x4c45,0x3ca2,0x2c83,0x1ce0,0x0cc1,0xef1f,0xff3e,0xcf5d,0xdf7c,0xaf9b,0xbfba,0x8fd9,0x9ff8,0x6e17,0x7e36,0x4e55,0x5e74,0x2e93,0x3eb2,0x0ed1,0x1ef0];

function caluCRC(crc, pByte) {
  crc = (~crc) & 0xffff;
  for (let i in pByte) crc = CRC_TB[((crc & 0xffff) >> 8) ^ (pByte[i] & 0xff)] ^ ((crc & 0xffff) << 8);
  return (~crc) & 0xffff;
}
function assemblyChecksum(list, len, sequence) {
  let checkData = [sequence, len].concat(list);
  let crc = caluCRC(0, checkData);
  list.push(crc & 0xff);
  list.push((crc >> 8) & 0xff);
  return list;
}
function isSubcontractor(data, checksum, sequence) {
  let len = 0, lenData = [], laveData = [], flag = false;
  const total = data.length;
  if (total > 16) {
    lenData = data.slice(0, 12);
    laveData = data.slice(12);
    // 与原实现完全一致：先插高字节、再插低字节 → 最终顺序是 [低, 高]
    lenData.splice(0, 0, (total >> 8) & 0xff);
    lenData.splice(0, 0, total & 0xff);
    len = lenData.length;
    flag = true;
  } else {
    lenData = data.slice();
    len = lenData.length;
  }
  if (checksum) lenData = assemblyChecksum(lenData, len, sequence);
  return { len, lenData, laveData, flag };
}
function getFrameCTRLValue(encrypted, checksum, direction, requireAck, frag) {
  let f = 0;
  if (encrypted) f |= 1 << FRAME_CTRL_POSITION_ENCRYPTED;
  if (checksum) f |= 1 << FRAME_CTRL_POSITION_CHECKSUM;
  if (direction == 1) f |= 1 << FRAME_CTRL_POSITION_DATA_DIRECTION;
  if (requireAck) f |= 1 << FRAME_CTRL_POSITION_REQUIRE_ACK;
  if (frag) f |= 1 << FRAME_CTRL_POSITION_FRAG;
  return f;
}
function writeData(type, subType, frameCtl, seq, len, data) {
  let value = [(subType << 2) | type, frameCtl, seq, len];
  if (data && data.length) value = value.concat(data);
  return value;
}
function generateAESIV(sequence) {
  let r = [];
  for (let i = 0; i < 16; i++) r[i] = i == 0 ? sequence : AES_BASE_IV[i];
  return r;
}
function blueAesEncrypt(mdKey, iv, bytes) {
  const c = crypto.createCipheriv('aes-128-ofb', Buffer.from(mdKey), Buffer.from(iv));
  return Array.from(Buffer.concat([c.update(Buffer.from(bytes)), c.final()]));
}
function encrypt(md5Key, sequence, data, checksum) {
  const iv = generateAESIV(sequence);
  let sumArr = [], list = [];
  if (checksum) {
    const len = data.length - 2;
    list = data.slice(0, len);
    sumArr = data.slice(len);
  } else list = data;
  return blueAesEncrypt(md5Key, iv, new Uint8Array(list)).concat(sumArr);
}
function hexByInt(str) {
  let arr = [];
  if (str.length % 2) str = '0' + str;
  for (let i = 0; i < str.length; i += 2) arr.push(parseInt(str.substring(i, i + 2), 16));
  return arr;
}
function getCharCodeat(str) {
  let bytes = [], c;
  for (let i = 0; i < str.length; i++) {
    c = str.charCodeAt(i);
    if (c >= 0x010000) bytes.push(((c >> 18) & 7) | 0xf0, ((c >> 12) & 0x3f) | 0x80, ((c >> 6) & 0x3f) | 0x80, (c & 0x3f) | 0x80);
    else if (c >= 0x0800) bytes.push(((c >> 12) & 0xf) | 0xe0, ((c >> 6) & 0x3f) | 0x80, (c & 0x3f) | 0x80);
    else if (c >= 0x80) bytes.push(((c >> 6) & 0x1f) | 0xc0, (c & 0x3f) | 0x80);
    else bytes.push(c & 0xff);
  }
  return bytes;
}
const hex = (arr) => arr.map((b) => ('00' + (b & 0xff).toString(16)).slice(-2)).join('');

// ---------- 固定 DH 私钥（与 Dart 测试相同） ----------
const PRIV_HEX = '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef';
const dh = crypto.createDiffieHellman(DH_P, 'hex', DH_G, 'hex');
dh.generateKeys();
dh.setPrivateKey(Buffer.from(PRIV_HEX, 'hex'));
dh.generateKeys();
const kBytes = Array.from(dh.getPublicKey());
const pBytes = hexByInt(DH_P);
const gBytes = hexByInt(DH_G);

// 固定的「设备公钥」（真实设备回的是它自己算出来的 128 字节）
const DEV_PUB = Buffer.from(
  '9f1c0a53c2e17b48d0659a3f7c81e24d0b5a96f31c8e7d204f6b19a83c5e07d2' +
  '41b8e6c09d35a7f2e8c41b6d097a5f3e2c80b7d164a9f38e5c02b7d4a69f1c83' +
  'e52b0d9f7a3c16e840b5d2f8c97a1e6034d5b8f2a7c90e14d6b3f85a02c7e91' +
  'd4f60b8a3e52c71d90f6b4a8e20c5d73f1a96b0e48c2d5f7a13b90e6c48d2f5a', 'hex');
const shared = dh.computeSecret(DEV_PUB);
const md5Key = Array.from(crypto.createHash('md5').update(shared).digest());

const out = { privHex: PRIV_HEX, pubHex: hex(kBytes), devPubHex: DEV_PUB.toString('hex'), md5KeyHex: hex(md5Key), frames: [] };

// 1) 协商长度帧
const pgkLength = pBytes.length + gBytes.length + kBytes.length + 6;
let data = [NEG_SET_SEC_TOTAL_LEN, (pgkLength >> 8) & 0xff, pgkLength & 0xff];
out.frames.push({ name: 'negTotalLen', hex: hex(writeData(PACKAGE_VALUE, SUBTYPE_NEG, 0, sequenceControl, data.length, data)) });

// 2) 协商分片
let payload = [NEG_SET_SEC_ALL_DATA,
  (pBytes.length >> 8) & 0xff, pBytes.length & 0xff, ...pBytes,
  (gBytes.length >> 8) & 0xff, gBytes.length & 0xff, ...gBytes,
  (kBytes.length >> 8) & 0xff, kBytes.length & 0xff, ...kBytes];
out.payloadLen = payload.length;
let rest = payload;
while (rest.length) {
  sequenceControl++;
  const obj = isSubcontractor(rest, true, sequenceControl);
  rest = obj.laveData;
  const frameControl = getFrameCTRLValue(false, true, DIRECTION_OUTPUT, false, obj.flag);
  out.frames.push({ name: 'neg' + sequenceControl, hex: hex(writeData(PACKAGE_VALUE, SUBTYPE_NEG, frameControl, sequenceControl, obj.len, obj.lenData)) });
}

// 3) 加密控制帧（opmode=1）
sequenceControl++;
{
  const obj = isSubcontractor([1], true, sequenceControl);
  const frameControl = getFrameCTRLValue(true, true, DIRECTION_OUTPUT, false, obj.flag);
  const enc = encrypt(md5Key, sequenceControl, obj.lenData, true);
  out.frames.push({ name: 'opmode', hex: hex(writeData(PACKAGE_CONTROL_VALUE, SUBTYPE_WIFI_MODEl, frameControl, sequenceControl, obj.len, enc)) });
}
// 4) SSID / 密码
const SSID = 'WANCHUN-2.4G';
const PWD = 'wanchun@2026';
for (const [name, sub, text] of [['ssid', SUBTYPE_SET_SSID, SSID], ['pwd', SUBTYPE_SET_PWD, PWD]]) {
  let r = getCharCodeat(text);
  while (true) {
    sequenceControl++;
    const obj = isSubcontractor(r, true, sequenceControl);
    r = obj.laveData;
    const frameControl = getFrameCTRLValue(true, true, DIRECTION_OUTPUT, false, obj.flag);
    const enc = encrypt(md5Key, sequenceControl, obj.lenData, true);
    out.frames.push({ name: name + sequenceControl, hex: hex(writeData(PACKAGE_VALUE, sub, frameControl, sequenceControl, obj.len, enc)) });
    if (!obj.flag) break;
  }
}
// 5) 结束帧
sequenceControl++;
out.frames.push({ name: 'end', hex: hex(writeData(PACKAGE_CONTROL_VALUE, SUBTYPE_END, getFrameCTRLValue(true, false, DIRECTION_OUTPUT, false, false), sequenceControl, 0, null)) });

out.ssid = SSID;
out.pwd = PWD;
console.log(JSON.stringify(out, null, 1));
