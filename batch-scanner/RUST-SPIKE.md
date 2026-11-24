# 纯 Rust 迁移 · 可行性结论（RUST-SPIKE）

分支 `rust/spike`。本文件记录 0.6.0（TSX 版，保留作 fallback）之后改用 **纯 Rust / NSH**
的技术结论、实测数据与剩余工作量。代码在 `batch-scanner/rustApp/`。

## 结论速览

| 项 | 结论 | 依据 |
| --- | --- | --- |
| 应用形态 | **可行** | `nsh init --template rust` + `nsh.json` `"root"`，`nsh package --target android` 出独立 APK，无 NshView / 无 Kotlin 宿主 / 无 WebView |
| 二维码解码 | **可行** | `rqrr` 纯 Rust；`cargo test --test qr` 全尺寸与半尺寸都能解 |
| 相机取景 | **可行（待真机）** | NDK Camera2 + `AImageReader` 取帧 → RGBA → `ImageSrc::rgba` 推 UI；链接参数见下文 |
| BLE | **可行** | `blec` 0.20 + `embedded-dex`（Kotlin 后端以 dex 内嵌），模拟器自检跑通 |
| 运行时权限 | **可行** | 0.6.1 的 `nsh-core` 没有 `permissions` 模块；现用自建 JNI（`JNI_GetCreatedJavaVMs` + 反射 `ActivityThread.mActivities`）已验证 check/request |
| manifest 权限 | **必须后处理** | `nsh.json` 的 `android` 只有 `targetSdk`/`usesCleartextTraffic`；用 `tools/package.ps1` 补声明 |
| XLSX | **可行** | 自写解析（不引 XML 框架）+ `zip` 重打包，只改登记单元格 |
| BLUFI | **可行** | Rust 实现与厂家 27 个参考帧逐字节一致（`tests/blufi.rs`） |

## 关键数据（同一台 API 35 x86_64 模拟器）

| | APK | 安装占用 | 冷启动 `am start -W` |
| --- | --- | --- | --- |
| Rust 0.7.0 arm64 | 41,751,065 B（39.8 MiB） | ≈42MB（`extractNativeLibs=false`） | 装不上 x86_64 模拟器 |
| Rust 0.7.0 x86_64 | 46,645,782 B（含 blec dex） | 同上量级 | 2168 / 973 / 750 / 952 ms |
| TSX 0.6.0 已发 | 28,953,361 B（压缩、未 strip） | 88MB | 2085 / 1293 / 1201 ms |
| TSX 0.6.0 官方语义 | 58,317,897 B | 64MB | — |

- `nsh package` 自己会 strip：aar 里 `libnsh.so` 76.4MB → 产物 41.5MB（arm64）/45.6MB（x86_64），
  ELF 无 `.symtab/.strtab`，不需要额外 llvm-strip。
- 16KB：`zipalign -c -P 16` 通过，`LOAD` 段 align `0x4000`。
- 相机与 BLE 在模拟器上都没有真实硬件：BLE 扫描返回空列表（已验证不抛 `SecurityException`/`UnsatisfiedLinkError`），
  相机预览/识别需真机验证。

## 与 TSX 版的差异

Rust 版优势：冷启动约快 30–40%（0.75–1.0s vs 1.2–1.3s 热启动）；无 QuickJS；状态与渲染全原生；BLE 用 `blec` 少写一层胶水。
Rust 版劣势：CameraX/ML Kit 换成 NDK Camera2 + `rqrr`（识别鲁棒性待真机评估）；每次发版多一道
apktool 补权限 + 重签；无法复用 0.6.0 的 TSX UI 代码（约 2,300 行需重写）。

## 剩余工作量（单人，含自测）

| 工作 | 人日 |
| --- | --- |
| 表格存储（index.json 原子写、源文件目录，对齐 `files/offline_tables/`） | 1–2 |
| 批量入库页（导入/切表/建表/扫码/手输/确认/记录/分享导出） | 5–7 |
| 相机取帧 + 扫码（NDK Camera2 → RGBA → rqrr，含真机调优） | 3–5 |
| BLUFI 会话接到 `blec`（订阅、写、超时、重试） | 2–3 |
| 配网页（WiFi 点选、内置清单 266 台、扫描筛选、并发批量、结果、记录 1000 条） | 5–7 |
| 数据迁移与兼容（旧 `files/offline_tables`、SharedPreferences） | 1–2 |
| 打包脚本纳入发版流程 + 真机联调 | 2–3 |
| **合计** | **19–29 人日** |

（0.6.0 时代估的 30–45 人日里，BLE 平台层与权限那 5–7 天已被 `blec` + 现成脚本吃掉。）

## 打包方式（每次发版）

```powershell
powershell -ExecutionPolicy Bypass -File batch-scanner/rustApp/tools/package.ps1 -Abi arm64-v8a
```

脚本做：`nsh package` → apktool 解包 → 补 8 条权限 → 回包 → `zipalign -P 16` → `apksigner`
（debug keystore，SHA-256 `7b946b65…5d6c`）→ 校验证书/对齐/包名/ABI，任何一步不符直接失败。

需要补的权限与用途：

| 权限 | 用途 |
| --- | --- |
| `BLUETOOTH_SCAN`（neverForLocation）、`BLUETOOTH_CONNECT` | Android 12+ 扫描与 GATT |
| `BLUETOOTH`、`BLUETOOTH_ADMIN`（maxSdkVersion=30） | 更低版本 |
| `NEARBY_WIFI_DEVICES`（neverForLocation） | Android 13+ 读周边 WiFi |
| `ACCESS_FINE_LOCATION`（maxSdkVersion=32） | 更低版本扫描/WiFi |
| `ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE` | WiFi 状态与扫描 |
| `CAMERA` | 扫码（由 `capabilities.webview.media` 带入，无需补） |
