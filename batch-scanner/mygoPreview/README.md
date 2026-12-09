# 万椿设备调试助手 MyGo 预览

Android 并装候选的包名为 `com.piliang.batch.mygo.preview`，最低 Android 8.0。业务对照为 `61e4fbc5c5348a257964c083ed7c389f3ba9e1cb` 的 Rust/NSH 0.7.4。旧版行为、测试样本及验收步骤见 [MyGo 回归基线](../../docs/mygo-regression-baseline.md)。

## 构建和测试

准备 Go 1.27.3、Temurin JDK 25、Android SDK 平台 36、Build Tools 36.0.0 和 Android NDK 27.1.12297006。将 Go 加入 PATH，设置 `JAVA_HOME`、`ANDROID_HOME` 及 `ANDROID_NDK_HOME`。入口固定 MyGo CLI 和 Go 模块为 `v1.0.0-beta.6`，上游标签提交是 `5762a626949accfbaa42a811c9313c00acd76139`。

从仓库根目录执行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/mygoPreview/tools/package.ps1 -Abi arm64-v8a
```

ABI 还可指定 `x86_64` 或 `armeabi-v7a`。APK 在 `batch-scanner/mygoPreview/build/<ABI>/android/wanchun-mygo-preview-0.1.0.apk`。用 SDK 的 `aapt2 dump badging`、`apksigner verify --print-certs`、`zipalign -c -P 16 4` 验证身份、签名和对齐。选定隔离设备后用 `adb -s <serial> install -r <apk>` 安装，从桌面打开「万椿设备调试助手 MyGo 预览」。准备使用 `adb shell run-as` 注入脱敏兼容样本时，构建加 `-Debug`。

从本目录执行：

```powershell
go test -mod=readonly ./...
go test -v workbook.go export.go qr.go create_workbook.go store.go store_test.go inventory_test.go
```

第二条命令可在缺少 MyGo 依赖时独立复测旧索引、前导零、导出重读、撤销、建表跳 4 和多表恢复。内置示例与基线的 `demo.xlsx` 相同。内置配网清单从 Rust 基线 `src/catalog.rs` 提取 266 个设备编码。

在仓库根目录用以下命令执行 Android 插件的 JVM 回归。构建直接引用打包使用的 Kotlin 协议、会话回包处理和队列源码。厂家参考帧及逐字节断言沿用旧 Android 工程，另外检查分片、Wi-Fi 状态、错误码、通知重试、并发上限、取消和结果顺序。

```powershell
.\batch-scanner\gradlew.bat -p batch-scanner/mygoPreview/tools/regression test
```

## 数据与 Android 验收

- 入库使用 `files/offline_tables/index.json` 与不可变的 `sources/<id>.xlsx`，先保存源文件，再原子替换索引。损坏的索引移到同目录的 index.json.broken，之后可重新导入和建表。再次损坏时给备份加时间戳，原始 XLSX 保留。文件读取或者备份失败会显示错误。并装时 Android 按包名隔离数据。如需验证旧数据，请将脱敏索引及对应源文件放进隔离测试安装的私有目录。
- 防止 32 MiB 以上的工作簿进入 Go 解析。Android 文件选择器可能在 Go 读取前复制文件。XLSX 内单个已解压部件上限 16 MiB。若插入编码会移动后续未标明单元格坐标的列，导出会提示用 Excel 另存工作簿后重试。支持通过 SAF 保存，分享走系统分享界面。可以逐次使用原生扫码页或从系统选择一张图片，结果需确认后写入。
- 配网支持内置和粘贴清单、按编码、类型、楼层和房间筛选，支持位置标签、单台和并发 1–5、逐台进度、失败重试、取消、单独保存设置，以及分页查看和清空历史。只为此次发现且地址明确的设备配网。Wi-Fi 输入及持久化都在 Android 私有存储，沿用旧 Rust 配网 JSON 并可读旧 Kotlin SharedPreferences。通过确认框读取当前 Wi-Fi。真机应复验各 Android 版本的精确定位和附近设备权限、相机、Wi-Fi 与 GATT。
- 正式包名、签名、覆盖升级、更新入口及安装脚本的正式切换待并装候选通过独立运行验收。正式切换时版本名至少为 0.7.4，按 MyGo 的 major×10000+minor×100+patch 规则核算 versionCode，并与设备上已安装的最高构建号比较。按 [基线的兼容和更新步骤](../../docs/mygo-regression-baseline.md) 核对。

[MyGo 固定版本](https://github.com/egoist/mygo/releases/tag/v1.0.0-beta.6) · [Android 构建说明](https://mygo.run/docs/mobile/building)
