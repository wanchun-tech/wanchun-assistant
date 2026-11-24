# 万椿设备调试助手 · Android App

> **0.6.0 起换到 NSH 实现**：界面和状态在 TSX（`nshApp/embed/`），Kotlin 只留一个薄宿主
> （`nshApp/androidHost/`）注册原生能力。包名仍是 `com.piliang.batch`，可覆盖安装旧版，
> 手机里的表格与配网记录继续可用。旧的 Compose 版保留在 `androidApp/` 作参考，
> 构建与验收说明见 [nshApp/README.md](nshApp/README.md)，本文下面的操作说明两版通用。

在本仓库 [Releases](https://github.com/wanchun-tech/wanchun-assistant/releases) 页面下载最新的 `wanchun-assistant-v*.apk`（GitHub 会把中文附件名存为 ASCII，可自行重命名），支持 Android 8.0 及以上。传到手机安装；也可用 USB 调试连接电脑，把 APK 放到项目根目录后双击「安装万椿设备调试助手.cmd」。

App 底部两个页签：**批量入库**（本文档）和 **批量配网**（希卡立 X1 / L4P 蓝牙写 WiFi，见下文）。

电脑端的使用方法见项目根目录的 [README.md](../README.md)，完整操作手册见 [使用说明.md](../使用说明.md)。

1. 把电脑做好的 `.xlsx` 传到手机。例如通过 USB 复制到「下载」，或从微信接收后保存到本地。
2. 打开「批量入库」，点「导入」，在系统文件选择器中选表。选表支持「房间号」「设备编码」（或「设备编号」），以及可选的「床位号」。一个文件有多页时，使用第一张找到可登记位置的工作表。
3. 可重复导入多份表，通过「当前表格」切换。确认房间和床位后用摄像头扫码，也可拍照识别或手动输入。点「确认填入」后进度保存到手机，重新打开应用可继续。
4. 点「分享」：应用先在缓存里生成填好的 `.xlsx`，随即调起系统分享面板，可直接发到微信、邮件、文件管理器等；也可以点「导出」自己选保存位置。文件传回电脑后可直接继续用。

## 在手机上创建表格

首页点「创建表格」，填写表名、房间数和编号规则。前缀填 `3A`、起始序号填 `1`、补零位数填 `2`，会得到 `3A01`。按床位登记时再填每房床数和床号规则，例如后缀填「床」，生成 `01床`。床号在每间房重新编号。

房号和床号分别控制是否跳过含数字 4 的流水号，跳号后仍生成填写的实际数量，固定前缀和后缀保持原样。「按房间」生成两列，「按床位」生成三列。确认前查看编号预览和登记位置总数，每张表最多 10,000 个位置。创建后自动切换到新表，可直接登记和导出。

应用保存导入文件的本地副本。分享与导出生成的是同一份文件（`<表名>-已填写.xlsx`），分享用的缓存副本保留 7 天后自动清理。导出只填写本次登记的设备编码单元格，并保留它们原有的单元格样式。设备编码写为文本，保留前导零。房间、床位、合并定义及其他工作表随文件保留。导出会重新序列化被编辑的工作表 XML 并重新打包 XLSX，因此文件字节会变化。复杂表格特性需要按实际模板验证。导出文件如果要继续在另一台手机使用，可以作为新表导入。

电脑端继续用原来的 Flask 页面扫码、维护电脑台账。离线 App 通过传送 `.xlsx` 文件与电脑交换进度。

## 批量配网

「批量配网」页给整间 / 整层的希卡立 X1（生命体征）、L4P（跌倒）批量写 WiFi，走 ESP-Blufi 蓝牙配网。

1. 填 WiFi（必须 2.4G，密码至少 8 位），填一次保存在本机。名称可手动输入，也可点右侧「搜索」从周边 WiFi 列表点选（需「附近的设备 / WiFi」权限，系统定位服务要开启）。
2. 清单：点「内置清单」按 楼层 → 房间 点选（岱岳颐养服务中心 2/3/3A/5 楼，共 266 台，可按生命体征 / 跌倒过滤），或粘贴编码（一行一台，也支持「房间号 + 编码」两列）。
3. 点「扫描设备」：未配网设备会自动广播，列表显示「3A01 · 1床 · 生命体征 X1」+ 编码 + 信号；可按类型 / 楼层 / 房间筛选，点某一条可单独配网。
4. 点「开始批量配网」：按清单逐台连接 → DH 安全协商 → 下发 WiFi → 等设备联网 → 断开；并发 1–5，失败默认重试一次。
5. 结果绿=成功 / 红=失败（附原因）/ 橙=未扫到；「复制结果」输出编码、位置、状态、说明四列。

「记录」页保存每台的配网结果（时间 / 位置 / 编码 / 结果 / 说明 / WiFi），最多 1000 条。

协议实现位于 `shared/src/androidMain/kotlin/com/piliang/batch/prov/`（`BlufiProtocol.kt` 编解码 + `BlufiSession.kt` GATT 会话），Compose 版与 NSH 宿主共用这一份，与原万椿配网 App 逐字节一致，`BlufiProtocolTest` 用厂家参考帧校验。移植前的 Dart 源码与参考帧/清单生成脚本存档在 `tools/legacy-flutter/`。

## 构建

需要 JDK 17、Android SDK 35 和 nsh 0.6.1。

**发布路径（NSH 版）**：先把 nsh v0.6.1 发行包里的 `nsh.aar` 放到
`nshApp/androidHost/app/libs/`，再：

```powershell
powershell -ExecutionPolicy Bypass -File nshApp/tools/build.ps1
# 或分两步：
cd nshApp/embed; nsh check .; nsh build . --release --out ../androidHost/app/src/main/assets/nsh
cd ../androidHost; .\gradlew.bat assembleDebug
```

构建产物：`nshApp/androidHost/app/build/outputs/apk/debug/app-x86_64-debug.apk`（按 ABI 分包）。

**旧的 Compose 版**（参考用，仍可构建）：`local.properties` 里写 `sdk.dir=你的 SDK 路径`
（参考 `local.properties.example`）。

```powershell
.\gradlew.bat :shared:jvmTest :androidApp:testDebugUnitTest :androidApp:assembleDebug
```

构建产物位于 `androidApp/build/outputs/apk/debug/androidApp-debug.apk`。
