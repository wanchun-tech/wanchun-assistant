/// BluFi 协议编解码（希卡立 X1 / L4P 使用 ESP-Blufi 蓝牙配网）。
///
/// 口径与万椿小程序 `mini/pages/add-device/utils/blufi.js` 完全一致：
/// 帧头 4 字节 [type, frameCtrl, seq, len]，len 只算载荷（不含 2 字节 CRC）；
/// 加密为 AES-OFB，密钥 = MD5(DH 共享密钥)，IV = [seq, 0,0,...,0]。
library;

import 'dart:math';
import 'dart:typed_data';

import 'package:pointycastle/export.dart' as pc;

/// 数据帧
const int kPackageValue = 0x01;

/// 控制帧
const int kPackageControl = 0x00;

/// 协商子类型（数据帧）
const int kSubtypeNeg = 0x00;

/// 下发 WiFi 信息前的「设置 opmode」控制帧子类型
const int kSubtypeWifiMode = 0x02;

/// 结束配网控制帧子类型
const int kSubtypeEnd = 0x03;

/// STA SSID（数据帧）
const int kSubtypeSetSsid = 0x02;

/// STA 密码（数据帧）
const int kSubtypeSetPwd = 0x03;

/// WiFi 连接状态报告（数据帧）
const int kSubtypeWifiStatus = 0x0f;

/// 设备报告异常
const int kSubtypeErrorReport = 0x12;

/// 自定义数据（厂家回传身份文本）
const int kSubtypeCustomData = 0x13;

/// 帧控制位
const int kCtrlEncrypted = 1 << 0;
const int kCtrlChecksum = 1 << 1;
const int kCtrlDirectionInput = 1 << 2;
const int kCtrlRequireAck = 1 << 3;
const int kCtrlFrag = 1 << 4;

/// 单帧最大载荷（超过就分片），与小程序实现一致
const int kFragmentSize = 12;

/// DH 参数（与小程序 `DH_P` / `DH_G` 完全一致）
const String kDhPHex =
    'cf5cf5c38419a724957ff5dd323b9c45c3cdd261eb740f69aa94b8bb1a5c9640'
    '9153bd76b24222d03274e4725a5406092e9e82e9135c643cae98132b0d95f7d6'
    '5347c68afc1e677da90e51bbab5f5cf429c291b4ba39c6b2dc5e8c7231e46aa77'
    '28e87664532cdf547be20c9a3fa8342be6e34371a27c06f7dc0edddd2f86373';
const int kDhG = 2;

/// 一帧待发送的完整字节
class BlufiFrame {
  BlufiFrame(this.bytes, {required this.seq, required this.encrypted});

  final List<int> bytes;
  final int seq;
  final bool encrypted;

  String get hex => bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
}

/// CRC16-CCITT（表驱动，与小程序 `CRC_TB` 同一张表）
class Crc16 {
  static const List<int> _table = [
    0x0000, 0x1021, 0x2042, 0x3063, 0x4084, 0x50a5, 0x60c6, 0x70e7,
    0x8108, 0x9129, 0xa14a, 0xb16b, 0xc18c, 0xd1ad, 0xe1ce, 0xf1ef,
    0x1231, 0x0210, 0x3273, 0x2252, 0x52b5, 0x4294, 0x72f7, 0x62d6,
    0x9339, 0x8318, 0xb37b, 0xa35a, 0xd3bd, 0xc39c, 0xf3ff, 0xe3de,
    0x2462, 0x3443, 0x0420, 0x1401, 0x64e6, 0x74c7, 0x44a4, 0x5485,
    0xa56a, 0xb54b, 0x8528, 0x9509, 0xe5ee, 0xf5cf, 0xc5ac, 0xd58d,
    0x3653, 0x2672, 0x1611, 0x0630, 0x76d7, 0x66f6, 0x5695, 0x46b4,
    0xb75b, 0xa77a, 0x9719, 0x8738, 0xf7df, 0xe7fe, 0xd79d, 0xc7bc,
    0x48c4, 0x58e5, 0x6886, 0x78a7, 0x0840, 0x1861, 0x2802, 0x3823,
    0xc9cc, 0xd9ed, 0xe98e, 0xf9af, 0x8948, 0x9969, 0xa90a, 0xb92b,
    0x5af5, 0x4ad4, 0x7ab7, 0x6a96, 0x1a71, 0x0a50, 0x3a33, 0x2a12,
    0xdbfd, 0xcbdc, 0xfbbf, 0xeb9e, 0x9b79, 0x8b58, 0xbb3b, 0xab1a,
    0x6ca6, 0x7c87, 0x4ce4, 0x5cc5, 0x2c22, 0x3c03, 0x0c60, 0x1c41,
    0xedae, 0xfd8f, 0xcdec, 0xddcd, 0xad2a, 0xbd0b, 0x8d68, 0x9d49,
    0x7e97, 0x6eb6, 0x5ed5, 0x4ef4, 0x3e13, 0x2e32, 0x1e51, 0x0e70,
    0xff9f, 0xefbe, 0xdfdd, 0xcffc, 0xbf1b, 0xaf3a, 0x9f59, 0x8f78,
    0x9188, 0x81a9, 0xb1ca, 0xa1eb, 0xd10c, 0xc12d, 0xf14e, 0xe16f,
    0x1080, 0x00a1, 0x30c2, 0x20e3, 0x5004, 0x4025, 0x7046, 0x6067,
    0x83b9, 0x9398, 0xa3fb, 0xb3da, 0xc33d, 0xd31c, 0xe37f, 0xf35e,
    0x02b1, 0x1290, 0x22f3, 0x32d2, 0x4235, 0x5214, 0x6277, 0x7256,
    0xb5ea, 0xa5cb, 0x95a8, 0x8589, 0xf56e, 0xe54f, 0xd52c, 0xc50d,
    0x34e2, 0x24c3, 0x14a0, 0x0481, 0x7466, 0x6447, 0x5424, 0x4405,
    0xa7db, 0xb7fa, 0x8799, 0x97b8, 0xe75f, 0xf77e, 0xc71d, 0xd73c,
    0x26d3, 0x36f2, 0x0691, 0x16b0, 0x6657, 0x7676, 0x4615, 0x5634,
    0xd94c, 0xc96d, 0xf90e, 0xe92f, 0x99c8, 0x89e9, 0xb98a, 0xa9ab,
    0x5844, 0x4865, 0x7806, 0x6827, 0x18c0, 0x08e1, 0x3882, 0x28a3,
    0xcb7d, 0xdb5c, 0xeb3f, 0xfb1e, 0x8bf9, 0x9bd8, 0xabbb, 0xbb9a,
    0x4a75, 0x5a54, 0x6a37, 0x7a16, 0x0af1, 0x1ad0, 0x2ab3, 0x3a92,
    0xfd2e, 0xed0f, 0xdd6c, 0xcd4d, 0xbdaa, 0xad8b, 0x9de8, 0x8dc9,
    0x7c26, 0x6c07, 0x5c64, 0x4c45, 0x3ca2, 0x2c83, 0x1ce0, 0x0cc1,
    0xef1f, 0xff3e, 0xcf5d, 0xdf7c, 0xaf9b, 0xbfba, 0x8fd9, 0x9ff8,
    0x6e17, 0x7e36, 0x4e55, 0x5e74, 0x2e93, 0x3eb2, 0x0ed1, 0x1ef0,
  ];

  static int compute(int crc, List<int> bytes) {
    crc = (~crc) & 0xffff;
    for (final b in bytes) {
      crc = _table[((crc & 0xffff) >> 8) ^ (b & 0xff)] ^ ((crc & 0xffff) << 8);
      crc &= 0xffff;
    }
    return (~crc) & 0xffff;
  }
}

/// BluFi 帧构造
class BlufiCodec {
  BlufiCodec();

  int _seq = 0;

  int get seq => _seq;

  /// 协商长度帧（seq 不递增，与小程序一致：写的是当前 seq，通常是 0）
  BlufiFrame buildNegTotalLen(int totalLength) {
    final data = [kSubtypeNeg, (totalLength >> 8) & 0xff, totalLength & 0xff];
    return BlufiFrame(
      _frame(kPackageValue, kSubtypeNeg, 0, _seq, data),
      seq: _seq,
      encrypted: false,
    );
  }

  /// 协商数据帧（分片，明文 + CRC）
  List<BlufiFrame> buildNegPayload(List<int> payload) {
    final frames = <BlufiFrame>[];
    var rest = payload;
    while (rest.isNotEmpty) {
      _seq++;
      final isFrag = rest.length > 16;
      List<int> body;
      int len;
      if (isFrag) {
        final total = rest.length;
        // 与原实现一致：分片前缀是 [低字节, 高字节]
        body = [total & 0xff, (total >> 8) & 0xff, ...rest.take(kFragmentSize)];
        len = body.length;
        rest = rest.sublist(kFragmentSize);
      } else {
        body = rest;
        len = body.length;
        rest = const [];
      }
      final ctrl = kCtrlChecksum | (isFrag ? kCtrlFrag : 0);
      final crc = Crc16.compute(0, [_seq, len, ...body]);
      final bytes = [
        _typeByte(kPackageValue, kSubtypeNeg),
        ctrl,
        _seq,
        len,
        ...body,
        crc & 0xff,
        (crc >> 8) & 0xff,
      ];
      frames.add(BlufiFrame(bytes, seq: _seq, encrypted: false));
    }
    return frames;
  }

  /// 加密数据帧（可自动分片）
  List<BlufiFrame> buildEncryptedDataFrame(int subType, List<int> payload, List<int> md5Key) =>
      _buildEncrypted(kPackageValue, subType, payload, md5Key);

  /// 加密控制帧
  List<BlufiFrame> buildEncryptedControlFrame(int subType, List<int> payload, List<int> md5Key) =>
      _buildEncrypted(kPackageControl, subType, payload, md5Key);

  /// 结束帧（控制帧，无载荷、带加密位、不带校验）
  BlufiFrame buildEnd() {
    _seq++;
    return BlufiFrame(
      [_typeByte(kPackageControl, kSubtypeEnd), kCtrlEncrypted, _seq, 0],
      seq: _seq,
      encrypted: true,
    );
  }

  List<BlufiFrame> _buildEncrypted(int pkgType, int subType, List<int> payload, List<int> md5Key) {
    final frames = <BlufiFrame>[];
    var rest = payload;
    do {
      _seq++;
      final isFrag = rest.length > 16;
      List<int> body;
      int len;
      if (isFrag) {
        final total = rest.length;
        // 与原实现一致：分片前缀是 [低字节, 高字节]
        body = [total & 0xff, (total >> 8) & 0xff, ...rest.take(kFragmentSize)];
        len = body.length;
        rest = rest.sublist(kFragmentSize);
      } else {
        body = rest;
        len = body.length;
        rest = const [];
      }
      final crc = Crc16.compute(0, [_seq, len, ...body]);
      final enc = aesOfb(md5Key, _seq, body);
      final ctrl = kCtrlEncrypted | kCtrlChecksum | (isFrag ? kCtrlFrag : 0);
      frames.add(BlufiFrame(
        [
          _typeByte(pkgType, subType),
          ctrl,
          _seq,
          len,
          ...enc,
          crc & 0xff,
          (crc >> 8) & 0xff,
        ],
        seq: _seq,
        encrypted: true,
      ));
    } while (rest.isNotEmpty);
    return frames;
  }

  static int _typeByte(int pkgType, int subType) => (subType << 2) | pkgType;

  static List<int> _frame(int pkgType, int subType, int ctrl, int seq, List<int> data) =>
      [_typeByte(pkgType, subType), ctrl, seq, data.length, ...data];
}

/// AES-OFB（加解密同一操作）。按块生成密钥流，支持任意长度输入。
List<int> aesOfb(List<int> key, int sequence, List<int> data) {
  final engine = pc.AESEngine()..init(true, pc.KeyParameter(Uint8List.fromList(key)));
  var counter = Uint8List(16)..[0] = sequence & 0xff;
  final out = Uint8List(data.length);
  var offset = 0;
  while (offset < data.length) {
    final keystream = Uint8List(16);
    engine.processBlock(counter, 0, keystream, 0);
    counter = keystream;
    final n = data.length - offset < 16 ? data.length - offset : 16;
    for (var i = 0; i < n; i++) {
      out[offset + i] = (data[offset + i] ^ keystream[i]) & 0xff;
    }
    offset += n;
  }
  return out;
}

/// DH 客户端密钥对（1024 位，与小程序同一组 p/g）
class DhKeyPair {
  DhKeyPair(this.privateKey, this.publicKeyBytes);

  final BigInt privateKey;
  final List<int> publicKeyBytes;

  static DhKeyPair generate() {
    final p = BigInt.parse(kDhPHex, radix: 16);
    final g = BigInt.from(kDhG);
    final priv = _randomPrivate(p);
    final pub = g.modPow(priv, p);
    return DhKeyPair(priv, bigIntToBytes(pub, 128));
  }

  /// 由设备公钥算共享密钥 → MD5 得 BluFi 会话密钥
  List<int> deriveMd5Key(List<int> devicePublicKey) {
    final p = BigInt.parse(kDhPHex, radix: 16);
    final other = bytesToBigInt(devicePublicKey);
    final secret = other.modPow(privateKey, p);
    final secretBytes = bigIntToBytes(secret, 128);
    return md5Bytes(secretBytes);
  }

  static BigInt _randomPrivate(BigInt p) {
    final rnd = Random.secure();
    final bytes = List<int>.generate(128, (_) => rnd.nextInt(256));
    var v = bytesToBigInt(bytes) % (p - BigInt.two);
    if (v < BigInt.two) v = BigInt.two;
    return v;
  }
}

BigInt bytesToBigInt(List<int> bytes) {
  var v = BigInt.zero;
  for (final b in bytes) {
    v = (v << 8) | BigInt.from(b & 0xff);
  }
  return v;
}

List<int> bigIntToBytes(BigInt value, int length) {
  final out = List<int>.filled(length, 0);
  var v = value;
  for (var i = length - 1; i >= 0; i--) {
    out[i] = (v & BigInt.from(0xff)).toInt();
    v = v >> 8;
  }
  return out;
}

List<int> md5Bytes(List<int> data) {
  final d = pc.Digest('MD5')..update(Uint8List.fromList(data), 0, data.length);
  final out = Uint8List(d.digestSize);
  d.doFinal(out, 0);
  return out;
}

/// 接收到的 BluFi 帧
class ParsedFrame {
  ParsedFrame({
    required this.type,
    required this.subType,
    required this.payload,
    required this.fragmented,
    required this.encrypted,
  });

  final int type;
  final int subType;
  final List<int> payload;
  final bool fragmented;
  final bool encrypted;
}

/// 解析设备上报的一帧（不做重组）
ParsedFrame? parseFrame(List<int> raw, List<int>? md5Key) {
  if (raw.length < 4) return null;
  final typeByte = raw[0];
  final ctrl = raw[1];
  final seq = raw[2];
  final len = raw[3];
  if (raw.length < 4 + len) return null;
  final type = typeByte & 0x03;
  final subType = typeByte >> 2;
  final encrypted = (ctrl & kCtrlEncrypted) != 0;
  final frag = (ctrl & kCtrlFrag) != 0;
  var body = raw.sublist(4, 4 + len);
  if (encrypted) {
    if (md5Key == null) return null;
    body = aesOfb(md5Key, seq, body);
  }
  return ParsedFrame(
    type: type,
    subType: subType,
    payload: body,
    fragmented: frag,
    encrypted: encrypted,
  );
}
