# 万椿设备调试助手 MyGo Android

正式包使用 `com.piliang.batch`，最低 Android 8.0。业务对照为 `61e4fbc5c5348a257964c083ed7c389f3ba9e1cb` 的 Rust/NSH 0.7.4。旧版行为、测试样本及验收步骤见 [MyGo 回归基线](../../docs/mygo-regression-baseline.md)。

自 v0.9.3 起，正式版采用新的签名证书。旧签名版本无法覆盖升级。先按需导出资料，再卸载重装。证书 SHA-256 由打包脚本与 Android 更新器共同校验。

Starting with v0.9.3, production builds use a new certificate. Builds signed with the previous key require a clean installation. Export any data you need before uninstalling. The packaging script and Android updater both verify the certificate SHA-256.

## 构建和测试

### 下载测试 APK

在 GitHub 仓库打开 **Actions → MyGo Android 发布 → Run workflow**，选择 `main`，同时勾选 `dry_run` 和 `test_signing`。也可从仓库根目录使用已登录的 `gh` 触发。

```powershell
gh workflow run mygo-release.yml --ref main -f dry_run=true -f test_signing=true
```

触发需要仓库写入权限。登录 GitHub 且对仓库有读取权限的同事，可在运行成功后进入该次运行的 **Artifacts**，下载 `mygo-test-<版本>-<运行尝试次数>`，有效期为 7 天。压缩包内只有文件名带 `test` 的 ARM64 APK。临时签名每次构建均重新生成，测试 APK 无法覆盖同包名的正式 APK，请在独立测试设备或模拟器安装。这次构建跳过发布任务，测试更新 JSON 仅在 runner 内核验。

### 正式发布

正式发布统一通过 GitHub 托管的 [MyGo Android 发布](../../.github/workflows/mygo-release.yml) 工作流。正式模式下 `dry_run` 和 `test_signing` 均保持默认值 `false`。

```powershell
gh workflow run mygo-release.yml --ref main
```

默认递增补丁和 Android 构建号。可用 `-f version=0.8.0` 指定更高版本，或用 `-f "notes=中文发行说明"` 补充说明。补丁达到 99 后指定下一版本。仅传 `-f dry_run=true` 时，工作流使用正式证书，只在 runner 内构建和核验。

GitHub 的 `mygo-release` 环境仅开放给 `main` 分支，正式签名读取仓库内的 `signing/mygo-release.p12`，使用环境 Secret `MYGO_SIGNING_PASSWORD` 解锁，并核对 `signing/mygo-release.der`。其他主机可直接触发同一工作流，无需本机密钥。工作流检查正式证书指纹、APK 与 ELF 的 16 KiB 对齐、更新 JSON 和附件摘要，再将版本提交与 tag 原子推送，最后从草稿发布为 Latest 并复核。发布任务中断时，从原运行选择重新运行失败的任务，以复用已核验的附件和草稿。

Any authorized host can dispatch the release workflow on main. It unlocks the repository PKCS#12 file using the MYGO_SIGNING_PASSWORD environment secret and checks the certificate against signing/mygo-release.der. No local signing setup is needed.

发版成功后，在本地主工作区执行 `git pull --ff-only origin main` 和 `git fetch origin --tags` 同步版本提交与标签。本地打包仅用于开发和设备验证。

准备 Go 1.27.3、JDK 21、Android SDK 平台 36、Build Tools 36.0.0 和完整的 Android NDK。本机使用 NDK 29.0.13846066。将 Go 加入 PATH，设置 `JAVA_HOME`、`ANDROID_HOME` 及 `ANDROID_NDK_HOME`。入口固定 MyGo CLI 和 Go 模块为 `v1.0.0-beta.6`，上游标签提交是 `5762a626949accfbaa42a811c9313c00acd76139`。

从仓库根目录执行：

```powershell
pwsh -NoProfile -File batch-scanner/mygoPreview/tools/package.ps1 -Abi arm64-v8a
```

正式发行 ABI 为 `arm64-v8a`。脚本直接编译本目录的更新桥源码 `internal/update/android/AndroidUpdate.java`，使用配置的正式签名，并校验包名、版本、ABI、证书与 16 KiB 对齐。通过后将 APK 和同名 `.apk.json` 写入 `releases/v<版本>/`。选定隔离设备后用 `adb -s <serial> install -r <apk>` 安装，从桌面打开「万椿设备调试助手」。ABI 可指定 `x86_64` 或 `armeabi-v7a` 做兼容验证。使用 `adb shell run-as` 注入脱敏样本需要加 `-Debug`，其 APK 留在构建目录。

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
- Android 文件导入在读取提供方数据时执行 32 MiB 上限，XLSX 内单个已解压部件上限 16 MiB。若插入编码会移动后续未标明单元格坐标的列，导出会提示用 Excel 另存工作簿后重试。支持 SAF 保存和 Android 10 起的「保存到下载」，均从写入位置重读并校验字节。可以重新打开应用保存的下载文件，分享走系统分享界面。可以逐次使用原生扫码页或从系统选择一张图片，结果需确认后写入。
- 配网支持内置和粘贴清单、按编码、类型、楼层和房间筛选，支持位置标签、单台和并发 1–5、逐台进度、失败重试、取消、单独保存设置，以及分页查看和清空历史。只为此次发现且地址明确的设备配网。Wi-Fi 输入及持久化都在 Android 私有存储，沿用旧 Rust 配网 JSON 并可读旧 Kotlin SharedPreferences。通过确认框读取当前 Wi-Fi。真机应复验各 Android 版本的精确定位和附近设备权限、相机、Wi-Fi 与 GATT。
- 底部三个页签「入库」「配网」「设置」，切换页签不丢各页的状态。「设置」页只有「应用更新」卡片（「检查更新」按钮）和当前版本、构建号，版本号读自 `mygo.json`。
- 正式 ARM64 版启动时自动检查 GitHub Releases 渠道，也可在「设置」页手动检查。更新桥复用 [GitHub 清单与安装校验](docs/安卓更新接入方案.md)：清单优先走 GitHub API，被限流或不可用时改用发行页跳转；发行页和 `.apk.json` 也依次尝试内置的直连与公益加速源，下载时对各源测速并从最快的源开始，失败的源自动换下一个。旧的 Gitee 渠道不再读取。旧的 Rust 版不再支持应用内更新，检查时直接提示不支持。覆盖升级时按 [基线的兼容步骤](../../docs/mygo-regression-baseline.md) 核对旧表、登记进度及配网历史。

[MyGo 固定版本](https://github.com/egoist/mygo/releases/tag/v1.0.0-beta.6) · [Android 构建说明](https://mygo.run/docs/mobile/building)
