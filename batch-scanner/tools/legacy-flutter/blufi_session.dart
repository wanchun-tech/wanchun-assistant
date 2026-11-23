/// 单台设备的 BluFi 配网会话。
///
/// 流程与小程序一致：连接 → 找配网服务/特征 → 订阅通知 → DH 协商 → 下发
/// opmode → 下发 SSID → 下发密码 → 结束帧 → 等设备回报 WiFi 连接状态。
library;

import 'dart:async';

import 'package:flutter_blue_plus/flutter_blue_plus.dart';

import 'blufi_protocol.dart';

/// 配网结果
class ProvisionOutcome {
  const ProvisionOutcome.ok(this.message) : success = true;
  const ProvisionOutcome.fail(this.message) : success = false;

  final bool success;
  final String message;

  @override
  String toString() => '${success ? "成功" : "失败"}：$message';
}

class BlufiSession {
  BlufiSession({
    required this.device,
    required this.deviceName,
    required this.ssid,
    required this.password,
    this.onLog,
  });

  final BluetoothDevice device;
  final String deviceName;
  final String ssid;
  final String password;
  final void Function(String message)? onLog;

  // 连接用 30 秒：现场信号弱（-95 dBm 上下）时 20 秒经常不够。
  // 注意千万不要让 connect 顺手请求 MTU 512（flutter_blue_plus 的默认值）——
  // 希卡立固件在弱信号下收到 MTU 请求会直接断链，表现就是
  // 「requestMtu | Device is disconnected」，然后重试一次也连不上。
  // BluFi 每帧只有十几字节，用默认 MTU 23 完全够。
  static const Duration _connectTimeout = Duration(seconds: 30);
  static const Duration _negotiateTimeout = Duration(seconds: 15);
  static const Duration _wifiTimeout = Duration(seconds: 50);

  final BlufiCodec _codec = BlufiCodec();
  final DhKeyPair _dh = DhKeyPair.generate();

  BluetoothCharacteristic? _writeChar;
  BluetoothCharacteristic? _notifyChar;
  StreamSubscription<List<int>>? _notifySub;

  List<int>? _md5Key;
  final Completer<List<int>> _negCompleter = Completer<List<int>>();
  final Completer<ProvisionOutcome> _wifiCompleter = Completer<ProvisionOutcome>();

  /// 按帧类型分开攒：设备的通知里有多个子类型的帧，
  /// 混在一起拼会把别的帧（正好 20 字节一包）拼进公钥，
  /// 结果「设备公钥 148 字节」这种怪长度，密钥全错 → 设备回 checksum error。
  final Map<int, List<int>> _reassembly = {};

  void _log(String m) => onLog?.call(m);

  /// 执行一次完整配网
  Future<ProvisionOutcome> run() async {
    try {
      _log('连接中…');
      // 上一条连接如果还没彻底断干净，GATT 队列会留一笔没做完的操作，
      // 后面订阅通知就会一直报 ERROR_GATT_WRITE_REQUEST_BUSY，先断一次再说。
      if (device.isConnected) {
        try {
          await device.disconnect();
        } catch (_) {}
        await Future<void>.delayed(const Duration(milliseconds: 600));
      }
      await device.connect(timeout: _connectTimeout, mtu: null);
      _log('已连接，发现服务…');
      final services = await device.discoverServices();

      if (!_pickCharacteristics(services)) {
        return const ProvisionOutcome.fail('没找到配网服务/特征（FF01/FF02），确认设备处于配网模式');
      }
      _log('订阅通知…');
      // discoverServices 刚返回时 Android 那边 GATT 队列可能还没空出来，
      // setNotifyValue（写 CCCD）就会返回 201 ERROR_GATT_WRITE_REQUEST_BUSY。
      // 这是瞬时的，等一会儿重试几次就能过。
      await _setNotifyWithRetry();
      _notifySub = _notifyChar!.onValueReceived.listen(_onRawValue);

      // 1. 协商长度帧
      final total = 128 + 1 + 128 + 6; // p(128) + g(1) + k(128) + 3 个长度字段(6)
      await _write(_codec.buildNegTotalLen(total).bytes);
      await Future<void>.delayed(const Duration(milliseconds: 40));

      // 2. 协商载荷（分片）
      final payload = <int>[
        0x01,
        0x00, 0x80, ...bytesFromHex(kDhPHex),
        0x00, 0x01, kDhG,
        0x00, 0x80, ..._dh.publicKeyBytes,
      ];
      final negFrames = _codec.buildNegPayload(payload);
      _log('安全协商（${negFrames.length} 片）…');
      for (final f in negFrames) {
        await _write(f.bytes);
        await Future<void>.delayed(const Duration(milliseconds: 30));
      }

      // 3. 等设备回协商应答
      final devicePub = await _negCompleter.future.timeout(
        _negotiateTimeout,
        onTimeout: () => throw TimeoutException('设备未回安全协商应答'),
      );
      _md5Key = _dh.deriveMd5Key(devicePub);
      _log('安全协商完成（设备公钥 ${_hex(devicePub.sublist(0, 4))}…'
          '密钥 ${_hex(_md5Key!.sublist(0, 4))}…）');

      // 4. 下发 opmode（STA 模式）
      for (final f in _codec.buildEncryptedControlFrame(kSubtypeWifiMode, [0x01], _md5Key!)) {
        await _write(f.bytes);
        await Future<void>.delayed(const Duration(milliseconds: 20));
      }
      // 5. SSID
      for (final f in _codec.buildEncryptedDataFrame(kSubtypeSetSsid, _utf8(ssid), _md5Key!)) {
        await _write(f.bytes);
        await Future<void>.delayed(const Duration(milliseconds: 20));
      }
      // 6. 密码
      for (final f in _codec.buildEncryptedDataFrame(kSubtypeSetPwd, _utf8(password), _md5Key!)) {
        await _write(f.bytes);
        await Future<void>.delayed(const Duration(milliseconds: 20));
      }
      // 7. 结束帧
      await _write(_codec.buildEnd().bytes);
      _log('已下发 WiFi 信息，等待设备联网…');

      return await _wifiCompleter.future.timeout(
        _wifiTimeout,
        onTimeout: () => const ProvisionOutcome.fail('设备未回报联网结果（超时）'),
      );
    } on TimeoutException catch (e) {
      return ProvisionOutcome.fail(e.message ?? '超时');
    } catch (e) {
      return ProvisionOutcome.fail(_friendlyError(e));
    } finally {
      await _cleanup();
    }
  }

  /// 把蓝牙库的英文异常翻成现场能照着做的中文提示
  String _friendlyError(Object e) {
    if (e is FlutterBluePlusException) {
      final d = (e.description ?? '').toLowerCase();
      if (d.contains('timed out') || d.contains('timeout')) {
        return '连接超时：设备不在附近或信号太弱（也可能被别的手机连着）。靠近到 1 米内再试';
      }
      if (d.contains('disconnected')) {
        return '连接中途断开：信号太弱，或设备刚被别的手机连上。靠近后重试';
      }
      if (e.code == 133) {
        return '蓝牙链路卡住（GATT 133）：关掉手机蓝牙再打开，然后重试';
      }
      if (e.function == 'discoverServices') {
        return '连上了但读不到配网服务：确认设备在配网模式（长按配网键 3 秒）';
      }
      return '蓝牙错误（${e.function} ×${e.code}）：${e.description ?? ''}';
    }
    return '$e';
  }

  /// 订阅通知：GATT 忙（writeDescriptor 201 / 写特征 201）时等一会儿重来。
  /// 这类错误是瞬时的，现场最常见的诱因是刚连上就急着写。
  Future<void> _setNotifyWithRetry() async {
    const attempts = 4;
    for (var i = 1; i <= attempts; i++) {
      try {
        await _notifyChar!.setNotifyValue(true);
        return;
      } catch (e) {
        if (i == attempts || !_isGattBusy(e)) rethrow;
        _log('蓝牙通道还占着（第 $i 次），等一下重来…');
        await Future<void>.delayed(Duration(milliseconds: 250 * i));
      }
    }
  }

  /// Android 的 GATT 队列忙：201 ERROR_GATT_WRITE_REQUEST_BUSY / 133 之类的瞬时错误
  bool _isGattBusy(Object e) {
    final s = '$e';
    return s.contains('ERROR_GATT') ||
        s.contains('GATT_WRITE_REQUEST_BUSY') ||
        s.contains('returned 201') ||
        s.contains('writeDescriptor');
  }

  /// 官方 0x12「报告异常」里 data[0] 的含义（ESP-Blufi）
  String _errorName(int code) => switch (code) {
        0x00 => '序号错位 sequence error',
        0x01 => '数据校验不过 checksum error（多半是会话密钥算错了）',
        0x02 => '解密失败 decrypt error',
        0x03 => '加密失败 encrypt error',
        0x04 => '初始化加密失败 init security error',
        0x05 => 'DH 内存分配失败',
        0x06 => 'DH 参数错',
        0x07 => '读参数失败',
        0x08 => '生成公钥失败',
        0x09 => '数据格式不对 data format error',
        0x0a => 'MD5 计算失败',
        0x0b => 'WiFi 扫描失败',
        _ => '未知错误码',
      };

  Future<void> _cleanup() async {
    try {
      await _notifySub?.cancel();
    } catch (_) {}
    // 这里故意不再写一次 setNotifyValue(false)：那是一笔额外的 CCCD 描述符写，
    // 紧接着就断开的话，Android 那边这笔操作可能永远不回执，
    // 下一次连接写 CCCD 就会被判 ERROR_GATT_WRITE_REQUEST_BUSY。
    // 直接断开，系统会自己清掉订阅。
    try {
      await Future<void>.delayed(const Duration(milliseconds: 120));
      await device.disconnect();
    } catch (_) {}
  }

  Future<void> _write(List<int> bytes) async {
    // 写入同样可能撞上 GATT 忙，重试一次再放弃
    try {
      await _writeChar!.write(bytes, withoutResponse: false);
    } catch (e) {
      if (!_isGattBusy(e)) rethrow;
      await Future<void>.delayed(const Duration(milliseconds: 300));
      await _writeChar!.write(bytes, withoutResponse: false);
    }
  }

  bool _pickCharacteristics(List<BluetoothService> services) {
    for (final s in services) {
      BluetoothCharacteristic? w;
      BluetoothCharacteristic? n;
      for (final c in s.characteristics) {
        final u = c.uuid.str128.toUpperCase();
        if (u.contains('FF01')) w = c;
        if (u.contains('FF02')) n = c;
      }
      if (w != null && n != null) {
        _writeChar = w;
        _notifyChar = n;
        _log('配网服务 ${s.uuid.str128}');
        return true;
      }
    }
    return false;
  }

  void _onRawValue(List<int> raw) {
    final frame = parseFrame(raw, _md5Key);
    if (frame == null) return;
    final buffer = _reassembly.putIfAbsent(frame.subType, () => <int>[]);
    if (frame.fragmented) {
      // 设备的分片帧每片载荷前 2 字节都是内容长度，逐片都要剥
      // （厂家 blufi.js 的 isEncrypt 里对 frag 帧统一 slice(6)：4 字节帧头 + 2 字节长度）。
      // 只剥首片会攒出「设备公钥 148 字节」这种长度，取到的公钥错位、会话密钥全错，
      // 设备一解密就回 checksum error。
      buffer.addAll(frame.payload.length > 2 ? frame.payload.sublist(2) : const <int>[]);
      return;
    }
    if (buffer.isEmpty) {
      _dispatch(frame.type, frame.subType, frame.payload);
      return;
    }
    buffer.addAll(frame.payload);
    final data = List<int>.from(buffer);
    buffer.clear();
    _dispatch(frame.type, frame.subType, data);
  }

  /// 设备公钥一律按 128 字节（1024 位）处理：
  /// 带 2 字节总长度前缀的就取后 128，不够 128 的左边补零。
  List<int> _normalizeDevicePub(List<int> raw) {
    if (raw.length == 128) return raw;
    if (raw.length > 128) return raw.sublist(raw.length - 128);
    return [...List<int>.filled(128 - raw.length, 0), ...raw];
  }

  String _hex(List<int> bytes) =>
      bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();

  void _dispatch(int type, int subType, List<int> payload) {
    switch (subType) {
      case kSubtypeNeg:
        final key = _normalizeDevicePub(payload);
        final head = _hex(payload.take(4).toList());
        final tail = _hex(payload.skip(payload.length > 4 ? payload.length - 4 : 0).toList());
        _log('协商应答 ${payload.length} 字节（$head…$tail）→ 取 ${key.length} 字节');
        if (payload.length != 128 && payload.length != 130) {
          _log('⚠ 协商应答长度异常，正常应为 128（或带 2 字节长度前缀的 130）');
        }
        if (!_negCompleter.isCompleted) _negCompleter.complete(key);
        break;
      case kSubtypeWifiStatus:
        if (payload.length == 3) {
          if (!_wifiCompleter.isCompleted) {
            _wifiCompleter.complete(const ProvisionOutcome.fail('设备连不上这个 WiFi（密码或频段不对）'));
          }
        } else {
          if (!_wifiCompleter.isCompleted) {
            _wifiCompleter.complete(const ProvisionOutcome.ok('已联网'));
          }
        }
        break;
      case kSubtypeErrorReport:
        final code = payload.isEmpty ? -1 : payload[0];
        if (!_wifiCompleter.isCompleted) {
          _wifiCompleter.complete(ProvisionOutcome.fail(
            '设备报告异常：${_errorName(code)}（码 $code，${payload.length} 字节）',
          ));
        }
        break;
      default:
        break;
    }
  }
}

List<int> _utf8(String s) => _encodeUtf8(s);

List<int> _encodeUtf8(String s) {
  // 只用标准库，避免额外依赖
  final out = <int>[];
  for (final rune in s.runes) {
    if (rune < 0x80) {
      out.add(rune);
    } else if (rune < 0x800) {
      out..add(0xC0 | (rune >> 6))..add(0x80 | (rune & 0x3F));
    } else if (rune < 0x10000) {
      out
        ..add(0xE0 | (rune >> 12))
        ..add(0x80 | ((rune >> 6) & 0x3F))
        ..add(0x80 | (rune & 0x3F));
    } else {
      out
        ..add(0xF0 | (rune >> 18))
        ..add(0x80 | ((rune >> 12) & 0x3F))
        ..add(0x80 | ((rune >> 6) & 0x3F))
        ..add(0x80 | (rune & 0x3F));
    }
  }
  return out;
}

List<int> bytesFromHex(String hex) {
  final out = <int>[];
  for (var i = 0; i + 1 < hex.length; i += 2) {
    out.add(int.parse(hex.substring(i, i + 2), radix: 16));
  }
  return out;
}
