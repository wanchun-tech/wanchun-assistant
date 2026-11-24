# 纯 Rust 迁移可行性（spike 记录）

分支 `rust/spike`，只做验证，不动 `nshApp/`（TSX 版，保留作 fallback）。

## 已验证

### 1. 骨架（可行）
- `nsh init --template rust`，`src/lib.rs` 换成两页签壳（约 60 行）。
- `nsh check`：2m55s（含首次 `cargo check`），首次 `nsh build` 7m49s。
- `nsh package --target android`：arm64+v7a 69,345,888 B；`--abi x86_64` 45,761,046 B。
  其中 `lib/x86_64/libnsh.so` 45.5 MB（不压缩，官方 16KB 对齐语义），`classes.dex` 仅 0.5 MB。
- 签名：debug key（与本仓库历史 APK 同一个 `7b94…5d6c`）；`nsh package --keystore` 可换。
- 启动 Activity 是 `com.longbridge.nsh.AppActivity`；包名可配。
- 模拟器（API 35 x86_64）冷启动 `am start -W`：1699 / 867 / 829 ms（TSX 宿主版为 2085 / 1293 / 1201 ms）。

### 2. 二维码解码（可行）
- 选型 `rqrr 0.11`：纯 Rust、无 C 依赖、维护活跃；`qrcode`（仅 dev）用来生成测试图。
- `cargo test --test qr`：原尺寸与缩到一半都能解出 `X1_S01B06N772`。

### 2b. 预览通道（可行）
- `nsh_core::element::ImageSrc::rgba(w, h, pixels)` 文档写明可用于“a camera, a thread drawing a preview”，
  每帧 RGBA 推进 UI 即可，不需要 SurfaceView。

### 2c. 相机权限（可行，靠 capability）
- `nsh.json` 里 `capabilities.webview.media: ["camera","microphone"]` 会让 `nsh package` 写出
  `<uses-permission android:name="android.permission.CAMERA"/>`（aapt2 dump 验证）。
- 运行时申请权限没有 Rust API，需要 JNI 调 `Activity.requestPermissions`。

### 5. 平台能力（静态确认，未实跑）
- Share：`nsh_core` 有 `ambient::share(ShareRequest)`。
- 文件选择：`ambient::pick_files(FilePickRequest)`（Android document picker，可限类型）。
- 剪贴板：`runtime/clipboard.rs`。
- 存储：`fs` 按 `capabilities.fs` 授权范围读写；等价的 KV（TS 的 Storage）未在 Rust API 中找到。

### 4. XLSX（可行）
- 读：`calamine 0.38` 直接读 App 导出的真实文件（表头/2 个已登记编码/空单元格都对）。
- 写：`zip 9` 按条目复制原包，只替换 `xl/worksheets/sheet1.xml` 里目标行；再读回验证
  新单元格写入、其余编码与表头不动、行数不变。测试：`cargo test --test xlsx`（2 个用例）。
- 代码量：测试含最小 patcher 约 110 行。真实导出还要处理样式、多表、sharedStrings、合并单元格，
  和现在 Kotlin 的 `XlsxWorkbook.export`（345 行）等价的工作量不小。

## 阻塞点

### A. BLE / WiFi 权限写不进 manifest（硬阻塞）
`nsh package` 生成的 manifest 只有 INTERNET、POST_NOTIFICATIONS（加 webview.media 才有 CAMERA/RECORD_AUDIO）。
没有 BLUETOOTH_SCAN / BLUETOOTH_CONNECT / NEARBY_WIFI_DEVICES 的声明方式：
`nsh.json` 的 `android` 只有 `targetSdk`、`usesCleartextTraffic` 两个字段（nsh 二进制里的结构体字符串可证）。
在 Android 12+ 上，缺声明 = 扫描直接没有结果/抛 SecurityException。出路只有：
1) 等 nsh 支持额外 permission；
2) 打包后用 apktool/aapt2 改 binary manifest 再重签（每次发版都要做，破坏 `nsh package` 的直接安装）；
3) 保留 Kotlin 宿主专门做 BLE（等于回到现在的混合架构）。

### B. 没有 JNI 句柄
`nsh_core`/`nsh-base` 里没有任何 `JavaVM`/`JNIEnv`/`jobject` 暴露，Android 宿主不在应用可依赖的 crate 里。
要调 Java（CameraX、BluetoothLeScanner、requestPermissions）只能用 `JNI_GetCreatedJavaVMs` 自己取 VM，
属于未验证的 hack；NDK C API（Camera2 NDK）则要自己写 build.rs 链接 `-lcamera2ndk -lmediandk -landroid`，
nsh package 不经过 Gradle，这一点也需实测。
