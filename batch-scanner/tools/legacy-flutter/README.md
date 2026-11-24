# 移植前的参考实现（只留源码，供对照）

这里的文件来自原来的 Flutter 配网 App（`C:\code\wanchun-ble-prov`，2026-11 已删除），
保留的是协议/生成脚本原文，方便以后核对 BluFi 细节或重建内置清单：

- `blufi_protocol.dart` / `blufi_session.dart` — BluFi 帧编解码与 GATT 会话（已移植到
  `shared/src/androidMain/kotlin/com/piliang/batch/prov/BlufiProtocol.kt`、`BlufiSession.kt`）
- `ref_frames.js` — 按厂家 `blufi.js` 算法生成固定 DH 私钥下的参考帧，
  产物是 `androidApp/src/test/resources/blufi_ref_frames.json`，`BlufiProtocolTest` 用它逐字节校验
- `gen_device_lists.py` — 从 `C:\code\piliang` 的台账表生成内置设备清单，
  产物是 `shared/src/androidMain/kotlin/com/piliang/batch/prov/DeviceCatalog.kt`

跑参考帧：`node batch-scanner/tools/legacy-flutter/ref_frames.js`（会在当前目录写 ref_frames.json）。
这里不参与构建，只是存档。
