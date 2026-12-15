# 万椿设备调试助手

当前版本 0.7.14（构建号 714）

[下载正式版 APK / Download signed APK](https://github.com/wanchun-tech/wanchun-assistant/releases/latest/download/wanchun-assistant-mygo-arm64-v8a.apk) · Android 8+ · ARM64

正式版包名为 `com.piliang.batch`。从 v0.9.3 起使用新的正式签名。使用旧签名的用户需先卸载旧版，再安装新版。卸载会删除本机台账、项目、设置和配网记录。如需保留，请先导出项目包。项目包包含现场资料，请勿公开上传。

1. 在「现场」点击机构名称切换或新建机构，再到「台账」导入 Excel 或按楼层、房间、床位生成表格。编号可保留、跳过或替换数字 4。
2. 集中扫描二维码或条形码，多码时选择目标再确认。完成后在「配网」选择区域，核对网络后分批处理。
3. X1 和 L4P 支持蓝牙配网。其他型号可登记。设备位置来自当前项目，绑定和在线核验在原业务平台完成。

The production app uses `com.piliang.batch`. Version 0.9.3 introduces a new signing certificate. Uninstall older builds signed with the former certificate before installing this version. Uninstalling removes local projects, tables, settings and provisioning history. Export a project package first if needed. Keep site data private.

1. Select a site and import Excel or generate floor, room and bed labels. Keep, skip or replace the digit 4.
2. Scan QR or linear barcodes, choose among multiple results and confirm. Provision by area after checking the network.
3. X1 and L4P support Bluetooth provisioning. Other models support registration. Locations come from the active project. Bind and verify online status on the existing platform.

[验收流程与本地构建 / Acceptance and local build](docs/acceptance.md) · [发布流程 / Release workflow](batch-scanner/mygoPreview/README.md)

<details><summary>历史版本 0.7.14 文档 / Archived release notes</summary>

# 万椿设备调试助手

养老机构设备现场调试用的手机工具，一个 App 里两个模块：

- **批量入库** — 扫码按房间 / 床位顺序把设备编码填进 Excel，可分享或导出。
- **批量配网** — 给一整间 / 一整层的希卡立 X1（生命体征）、L4P（跌倒）批量写 WiFi，走 ESP-Blufi 蓝牙配网。

<p align="center">
  <img src="docs/images/android-offline.png" alt="批量入库" width="190">
  <img src="docs/images/android-provision.png" alt="批量配网" width="190">
</p>

## 批量入库

### 手机 App（离线）
1. 把 `.xlsx` 传到手机，打开 App →「入库」页 →「导入」选表；可导入多份并切换。
2. 确认房间和床位后用摄像头扫码（或拍照 / 手动输入），「确认填入」保存到手机，重新打开可继续。
3. 「分享」直接调起系统分享面板（微信、邮件、文件管理器），或「导出」选择保存位置。

也能在 App 内「创建表格」：填表名、房间数、编号规则（前缀 `3A`、起始 `1`、补零 `2` 位 → `3A01`），按床位登记时再填床号规则（如后缀「床」）；房号、床号可分别跳过含数字 4 的流水号。

## 批量配网

只针对希卡立 **X1（生命体征）** 和 **L4P（跌倒）** 两款设备：它们用 ESP-Blufi 蓝牙配网，小程序一次只能配一台，这里做成了队列。

1. 填写 WiFi（**必须 2.4G 频段**，密码至少 8 位），填一次就保存在本机。名称可以手动输入，也可以点输入框右侧「搜索」从扫到的列表里点选（要允许「附近的设备 / WiFi」权限，系统定位服务需开启，否则安卓不返回列表）。
2. 准备设备清单：点「内置清单」按楼层 / 房间点选（内置岱岳颐养服务中心 2/3/3A/5 楼共 266 台），或直接粘贴设备编码，一行一台（也支持「房间号 + 编码」两列）。
3. 扫描（约 20 秒）：未配网的设备会自动广播，列表按楼层 → 房间 → 床位 → 型号排序，可按「生命体征 / 跌倒」和楼层、房间筛选。
4. 「开始批量配网」：按清单逐台 连接 → 安全协商 → 下发 WiFi → 等设备联网 → 断开。并发可调 1–5（一间房最多 5 台希卡立设备），失败默认重试一次。点列表里的某一台可以单独配。
5. 结果绿=成功、红=失败（附原因）、橙=蓝牙没扫到（多半没通电或不在配网模式）；「复制结果」输出 编码 / 位置 / 状态 / 说明 四列，可直接贴回表格。

「配网」页的「历史记录」保存每台的配网结果（时间 / 位置 / 编码 / 结果 / 说明 / WiFi），最多 1000 条，可复制或清空。

跑的时候注意：
- 保持 App 在前台、屏幕常亮，Android 在息屏 / 后台会限制蓝牙。
- 手机与设备保持在 3 米内，中间别隔承重墙。
- 某台一直扫不到，长按它的配网键 3 秒让它重新进入配网模式。

配网协议（帧格式、CRC、DH 协商、AES-OFB）与原万椿配网 App 逐字节一致，仓库内用厂家参考帧做了单元测试（`batch-scanner/mygoPreview/tools/regression/`）。换手机或换固件后建议先拿一台现场验证。

## 安装

App 安装包在本仓库 [Releases](https://github.com/wanchun-tech/wanchun-assistant/releases) 下载（附件名 `wanchun-assistant-mygo-arm64-v8a.apk`），支持 Android 8.0 及以上。传到手机安装；后续版本直接覆盖升级。

历史版本 0.7.14（构建号 714），MyGo 版：底部三个页签「入库」「配网」「设置」，「检查更新」在「设置」页，0.7.9 起界面改为澎湃OS 4 风格，
包名 `com.piliang.batch` 与数据格式不变，可直接覆盖升级旧版。应用内更新走 GitHub Releases 和内置加速源。

正式版使用 [MyGo GitHub Actions 发布流程](batch-scanner/mygoPreview/README.md#构建和测试)。
蓝牙配网和相机扫码还没有真机验证，建议先拿 1–2 台设备试。

## 目录结构

```
├─ batch-scanner/            Android App（MyGo）
│  ├─ mygoPreview/          正式版：MyGo 安卓应用（Go 源码、Kotlin 插件、工具与文档）
│  ├─ gradlew / gradlew.bat / gradle/   只供 MyGo 回归工程使用的 Gradle 包装器
│  └─ settings.gradle.kts   Gradle 根工程设置
└─ docs/images/             README 截图
```

根目录的台账 `.xlsx`、`.apk`、`.jar`、日志都是本机运行产物，已列入 `.gitignore`。

## 开发与测试

```powershell
# MyGo Go 源码测试（在 batch-scanner/mygoPreview 下）
go test -mod=readonly ./...

# Android 插件的 JVM 回归（厂家参考帧与配网队列）
.\batch-scanner\gradlew.bat -p batch-scanner/mygoPreview/tools/regression test

# 打包 arm64-v8a
powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/mygoPreview/tools/package.ps1 -Abi arm64-v8a
```

Android 部分需要 JDK 21、Android SDK 平台 36、Build Tools 36.0.0、完整的 Android NDK 和 Go 1.27.3。单元测试覆盖 XLSX 导入导出、表格编号、文件名、BluFi 帧（对比厂家参考帧）、清单解析与位置反查。

MyGo 版的锁定工具链、构建及验收步骤见 [Android MyGo 正式版](batch-scanner/mygoPreview/README.md)。

</details>
