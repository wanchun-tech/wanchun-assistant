# 万椿设备调试助手 · NSH 版

旧版是 Kotlin + Compose（`../androidApp/`，保留作参考）。这一版把**界面和状态全部搬到 TSX**，
Kotlin 只剩一个薄宿主：加载 `assets/nsh/bundle.nshc`，注册相机组件和若干个 host 方法。
不使用 WebView。

包名仍然是 `com.piliang.batch`，可直接覆盖安装旧版；`versionName` / `versionCode` 的唯一来源是
`embed/nsh.json`（当前 0.6.0 / 7），Gradle 直接读，不手抄。

## 目录

    embed/                TSX 应用（页面、状态、交互）
      App.tsx             两个页签的壳 + 启动初始化
      src/bridge.ts       host.call / host.on 的薄封装（只传 JSON 文本）
      src/model.ts        类型 + 编号规则 / 清单解析 / 导出文件名（与 Kotlin 同口径）
      src/ui.tsx          配色（浅/深）、卡片、按钮、输入框、弹窗
      src/table-page.tsx  批量入库
      src/provision-page.tsx  批量配网 + 内置清单 + 配网记录
    androidHost/          极薄 Android 壳（Kotlin + Gradle）
      app/libs/nsh.aar    NSH 嵌入运行时（从 nsh 发行包取，不入库）
      app/src/main/assets/nsh/  `nsh build` 生成的 bundle（不入库）
    tools/build.ps1       一条命令完成 nsh check + build + gradle

## 架构

    MainActivity (android.app.Activity)
      └─ com.longbridge.nsh.NshView
           ├─ 加载 assets/nsh/bundle.nshc（embed/App.tsx）
           ├─ registerComponent("wanchun.qr")    实时取景框（CameraX + ML Kit）
           └─ handle(name) { … }                 原生能力，见下表

- 页面、列表、弹窗、表单、扫码状态、配网队列全部在 TSX；宿主不持有 UI 状态。
- 协议与文件逻辑留在 Kotlin，并从 `../shared/` 直接编译进宿主（同一份源码，不复制）：
  `BlufiProtocol.kt`（逐字节比对厂家参考帧）、`BlufiSession.kt`、`BleScanner.kt`、
  `WifiScanner.kt`、`DeviceCatalog.kt`、`XlsxWorkbook.kt`、`OfflineTableStore.kt`、
  `TableNumbering.kt`、`ExportNaming.kt`。
- 升级安装后旧版数据继续可用：表格目录 `files/offline_tables/`、配网记录与 WiFi 设置
  的 SharedPreferences 名字都没变。

## host 方法（nsh.json 的 capabilities.host）

| 方法 | 说明 |
| --- | --- |
| `app.info` | 版本号（给“关于”用） |
| `device.extract` | 从二维码原文提取设备编码（复用 shared 的 DeviceIdExtractor） |
| `tables.load` / `tables.save` | 读取 / 保存表格索引（含每个登记位的编码） |
| `tables.import` | 系统文件选择器选 xlsx → 复制进私有目录 → 解析成登记位 |
| `tables.create` | 按编号规则生成 xlsx（房间 / 床位两种） |
| `tables.delete` | 删除手机上的表格与源文件 |
| `tables.export` | 系统“另存为”，只写本次登记的单元格 |
| `tables.share` | 导出到缓存 + 系统分享面板 |
| `camera.photo` | 调系统相机拍一张，ML Kit 本地识别二维码 |
| `perm.request` | 运行时权限（ble / wifi / camera），结果回传 |
| `ble.status` / `ble.scan.start` / `ble.scan.stop` | 蓝牙状态与 BLE 扫描（事件 `ble.scan`、`ble.scan.end`） |
| `ble.provision` | 单台 BluFi 配网（事件 `ble.progress`、`ble.result`），失败可重试一次 |
| `wifi.scan` | 周边 WiFi 名称（需定位或「附近的 WiFi 设备」） |
| `catalog.get` | 内置清单 266 台：楼层 / 房间 / 床位 / 编码 / 排序键 |
| `prov.prefs.get` / `prov.prefs.set` | WiFi 名称、密码、并发、失败重试 |
| `prov.history.load` / `prov.history.add` / `prov.history.clear` | 配网记录（最多 1000 条） |

另外宿主会推 `theme` 事件（系统深浅色切换），TSX 据此换配色。

## 构建与安装

需要 JDK 17、Android SDK 35、nsh 0.6.1。

    # 0. 放好 NSH 运行时（一次即可）
    #    从 nsh v0.6.1 的 nsh-embed-android.zip 取 nsh.aar，放到：
    #    batch-scanner/nshApp/androidHost/app/libs/nsh.aar

    # 1. 类型检查 + TSX bundle
    cd batch-scanner/nshApp/embed
    nsh check .
    nsh build . --release --out ../androidHost/app/src/main/assets/nsh

    # 2. 打 APK
    cd ../androidHost
    .\gradlew.bat assembleDebug        # 或 assembleRelease
    adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk

也可以一条命令：`powershell -ExecutionPolicy Bypass -File nshApp/tools/build.ps1`。

调试包按 ABI 分包（arm64-v8a / armeabi-v7a / x86_64），模拟器装 `app-x86_64-debug.apk`。

发布包（`assembleRelease`，默认按 ABI 分包；对外只发 arm64-v8a 一个）：

    .\gradlew.bat assembleRelease
    # arm64-v8a 28.9 MB · armeabi-v7a 26.2 MB · x86_64 29.7 MB

- `packaging.jniLibs.useLegacyPackaging = true`：让未 strip 的 `libnsh.so`（72 MB）压缩进 APK，
  否则光这一个文件就是 72 MB。安装时解压，运行不受影响。
- 只需要 `bundle.nshc` / `app.json` / `capabilities.json`；`nsh build` 还会生成 `bundle.js` 和
  sourcemap，`tools/build.ps1` 会在打包前删掉，单个 APK 省 0.3 MB。
- 需要同时兼容 32 位或 x86 设备时，用 `assembleRelease -Puniversal=true` 出一个 79 MB 的单包。
- 没有配 release 签名时用 debug key 签名，与本仓库历史版本一致（`CN=Android Debug`，
  SHA-256 `7b94…5d6c`），所以能覆盖安装 0.5.1。

启动入口保留旧类名：宿主的 Activity 是 `com.piliang.batch.host.MainActivity`，另有一个
`com.piliang.batch.MainActivity` 别名供 `am start -n com.piliang.batch/.MainActivity` 和旧脚本使用。

旧的 Compose 版仍可构建（`.\gradlew.bat :androidApp:assembleDebug`），但发布路径是这一版。

## 测试

    cd batch-scanner
    .\gradlew.bat :shared:jvmTest :androidApp:testDebugUnitTest   # 协议参考帧、XLSX、编号规则
    cd nshApp/embed && nsh test .                                 # 编号 / 清单解析 / 建表校验

## 已验证 / 未验证

模拟器（Android 15，x86_64，无蓝牙硬件、无真实相机）上验证过：

- `nsh check`、`nsh test`、`nsh build`、`gradlew assembleDebug` 全部通过；APK 安装启动正常。
- 批量入库：创建表格（demo.xlsx，2 床位 × 6 房间 = 12 个位置）→ 手输编码 → 确认填入
  → 重启后进度仍在 → 分享（系统面板收到 `demo-已填写.xlsx`）→ 导出到 Downloads
  → 再把导出的文件导入回来，编码与“下一录入位置”都正确。
- 导出文件里只写了 C2 这个登记位，编码写成文本（inlineStr），其它单元格保留。
- 批量配网：内置清单读到 266 台（2楼 40 / 3楼 61 / 3A楼 84 / 5楼 81），整层载入 40 条编码、
  并发选择与“失败重试一次”开关可用，蓝牙权限弹窗与扫描流程能跑完（模拟器无 BLE 硬件，
  结果为空列表）。
- 深色 / 浅色两套配色，系统切换主题时界面跟着变。

未在真机验证（需要用户配合）：

- BLE 扫描到真实希卡立设备、单台配网、并发批量配网、失败重试与“未扫到”状态。
- 摄像头实时取景框与拍照识别的真实识别率（模拟器只有虚拟摄像头）。
- WiFi 列表点选（需要真机 WiFi + 定位服务）。
- 导出的 xlsx 在用户真实模板（合并单元格、多工作表、复杂样式）上的表现。

## 与旧版的功能对照

| 功能 | 状态 |
| --- | --- |
| 导入 xlsx / 多表切换 / 删除 | 一致（宿主复用原解析与存储） |
| 在手机上创建表格（房间 / 床位、跳 4、预览） | 一致（校验与预览按旧规则在 TSX 复刻） |
| 摄像头扫码填编码、手输、撤销上一条 | 一致（取景框改为 NSH 原生组件） |
| 拍照识别 | 一致（系统相机 + ML Kit） |
| 进度持久化、分享、导出 | 一致（分享仍是缓存 + FileProvider；导出走系统“另存为”） |
| WiFi 填写 / 点选 / 保存 | 一致 |
| 内置清单 266 台点选（楼层 / 房间 / 类型） | 一致（数据由宿主下发） |
| BLE 扫描、筛选、单台配网 | 已实现，未真机验证 |
| 并发 1–5 批量配网、失败重试、结果复制、日志 | 已实现，未真机验证 |
| 配网记录（最多 1000 条、筛选、复制、清空） | 一致 |
| 系统深色模式 | 一致（且切换即时生效） |
| 启动器图标 / 应用名 | 一致 |

## 已知差异与限制

- 桌面端没有 `TabBar` 等系统控件，`nsh dev` 下界面不完整；验收以 Android 为准。
- 弹窗统一用 `nsh/base` 的 `Dialog` 自己做居中卡片，观感接近 Material 3，但不是系统 AlertDialog。
- 取景框组件是原生 View，无法在桌面宿主预览。
- debug APK 约 88 MB（nsh.aar 带三套 ABI）；release 开了 R8 与资源压缩，可按需再裁 ABI。
