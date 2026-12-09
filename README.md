# 万椿设备调试助手

养老机构设备现场调试用的手机工具，一个 App 里两个模块：

- **批量入库** — 扫码按房间 / 床位顺序把设备编码填进 Excel，可分享或导出。
- **批量配网** — 给一整间 / 一整层的希卡立 X1（生命体征）、L4P（跌倒）批量写 WiFi，走 ESP-Blufi 蓝牙配网。

另有电脑网页版（Flask）：手机扫码、电脑写表，适合台账还在电脑上的场景。

<p align="center">
  <img src="docs/images/web-desktop.png" alt="电脑端扫码登记页面" width="700">
</p>
<p align="center">
  <img src="docs/images/android-offline.png" alt="批量入库" width="190">
  <img src="docs/images/android-provision.png" alt="批量配网" width="190">
</p>

## 批量入库

### 手机 App（离线）
1. 把 `.xlsx` 传到手机，打开 App →「批量入库」→「导入」选表；可导入多份并切换。
2. 确认房间和床位后用摄像头扫码（或拍照 / 手动输入），「确认填入」保存到手机，重新打开可继续。
3. 「分享」直接调起系统分享面板（微信、邮件、文件管理器），或「导出」选择保存位置。

也能在 App 内「创建表格」：填表名、房间数、编号规则（前缀 `3A`、起始 `1`、补零 `2` 位 → `3A01`），按床位登记时再填床号规则（如后缀「床」）；房号、床号可分别跳过含数字 4 的流水号。

### 电脑网页版
1. 安装 Python 3.10+：`python -m pip install -r requirements.txt`
2. 把台账 `.xlsx` 放在项目根目录（同目录的表格都会出现在「当前登记表」下拉框）。表里要有「房间号」「设备编码」（或「设备编号」「设备ID」），可选「床位号」。
3. 双击 `启动扫码.cmd`（或 `python app.py`），按窗口提示打开电脑链接；手机连同一个 Wi-Fi，扫页面里的入口二维码。
4. 首次运行自动生成访问密钥 `data/access-key.txt`，入口链接和二维码都带着它，只发给登记人员。

可选配置：复制 `config.example.json` 为 `config.json`，可设默认表格、端口（默认 8877）、局域网 IP。

写入策略：
- 每张表首次填写前备份到 `data/backups/`，之后只改设备编码单元格，保留原表格式。
- 记录先落盘到 `data/records.sqlite3`，再排队同步；Excel/WPS 占用时每 5 秒重试，页面显示「待同步」。
- 设备 ID 全表统一查重；检测到原表行顺序变化或编码冲突会暂停写入。
- 「下载设备汇总表」把目录内所有设备表按文件名解析机构 / 设备类型 / 楼层后合并，只读生成。

USB 连接可用 `adb reverse` 把电脑端口映射到手机 `127.0.0.1`，这样手机页面能直接调用摄像头实时扫码；普通局域网 HTTP 页面只能拍照上传。无线调试脚本见 `无线扫码.cmd`、`配置无线连接.cmd`、`无线重连.cmd`。

## 批量配网

只针对希卡立 **X1（生命体征）** 和 **L4P（跌倒）** 两款设备：它们用 ESP-Blufi 蓝牙配网，小程序一次只能配一台，这里做成了队列。

1. 填写 WiFi（**必须 2.4G 频段**，密码至少 8 位），填一次就保存在本机。名称可以手动输入，也可以点输入框右侧「搜索」从扫到的列表里点选（要允许「附近的设备 / WiFi」权限，系统定位服务需开启，否则安卓不返回列表）。
2. 准备设备清单：点「内置清单」按楼层 / 房间点选（内置岱岳颐养服务中心 2/3/3A/5 楼共 266 台），或直接粘贴设备编码，一行一台（也支持「房间号 + 编码」两列）。
3. 扫描（约 20 秒）：未配网的设备会自动广播，列表按楼层 → 房间 → 床位 → 型号排序，可按「生命体征 / 跌倒」和楼层、房间筛选。
4. 「开始批量配网」：按清单逐台 连接 → 安全协商 → 下发 WiFi → 等设备联网 → 断开。并发可调 1–5（一间房最多 5 台希卡立设备），失败默认重试一次。点列表里的某一台可以单独配。
5. 结果绿=成功、红=失败（附原因）、橙=蓝牙没扫到（多半没通电或不在配网模式）；「复制结果」输出 编码 / 位置 / 状态 / 说明 四列，可直接贴回表格。

「记录」页保存每台的配网结果（时间 / 位置 / 编码 / 结果 / 说明 / WiFi），最多 1000 条，可复制或清空。

跑的时候注意：
- 保持 App 在前台、屏幕常亮，Android 在息屏 / 后台会限制蓝牙。
- 手机与设备保持在 3 米内，中间别隔承重墙。
- 某台一直扫不到，长按它的配网键 3 秒让它重新进入配网模式。

配网协议（帧格式、CRC、DH 协商、AES-OFB）与原万椿配网 App 逐字节一致，仓库内用厂家参考帧做了单元测试；移植前的 Dart 参考实现和生成脚本存档在 `batch-scanner/tools/legacy-flutter/`。换手机或换固件后建议先拿一台现场验证。

## 安装

App 安装包在本仓库 [Releases](../../releases) 下载（`wanchun-assistant-v*.apk`，GitHub 会把中文附件名存成 ASCII），支持 Android 8.0 及以上。传到手机安装；或用 USB 调试连接电脑，把 APK 放到项目根目录后双击 `安装万椿设备调试助手.cmd`。

当前版本 0.6.0（versionCode 7）：界面与状态全部迁到 Native Shell（TSX 原生渲染，不用 WebView），
包名与数据格式不变，可直接覆盖升级 0.5.1。

## 目录结构

```
├─ app.py                    Flask 服务：页面、扫码识别、记录落盘、Excel 同步
├─ bed_layout.py             解析表格结构，规划房间 / 床位登记位置
├─ summary.py                汇总各设备表，生成设备汇总表
├─ templates/index.html      手机端网页（扫码、核对、最近登记、入口二维码）
├─ test_app.py / test_camera.cjs   服务端与页面交互测试
├─ 使用说明.md                面向登记人员的电脑网页版操作手册
├─ 启动扫码.cmd 等            Windows 一键启动 / 无线调试脚本
├─ batch-scanner/            Android App
│  ├─ nshApp/               发布版：Native Shell（embed/ 是 TSX 界面，androidHost/ 是薄 Kotlin 宿主）
│  ├─ androidApp/           0.5.1 的 Compose 实现，保留仅供参考
│  ├─ shared/               协议、XLSX、离线表存储、设备清单等共用 Kotlin 代码
│  └─ tools/legacy-flutter/  移植前的 Dart 参考实现与参考帧/清单生成脚本
└─ docs/images/             README 截图
```

`data/`（记录库、备份、访问密钥）、根目录的台账 `.xlsx`、`.apk`、`.jar`、日志都是本机运行产物，已列入 `.gitignore`。

## 开发与测试

```powershell
python -m pytest -q test_app.py      # 电脑网页版
node test_camera.cjs                 # 页面扫码交互

# Android App（MyGo 并装预览）
powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/mygoPreview/tools/package.ps1 -Abi arm64-v8a

# Android App（NSH 版，发布用）
#   首次：从 nsh v0.6.1 发行包的 nsh-embed-android.zip 取 nsh.aar，
#   放到 batch-scanner/nshApp/androidHost/app/libs/
powershell -ExecutionPolicy Bypass -File batch-scanner/nshApp/tools/build.ps1
# 等价的两步：
#   cd batch-scanner/nshApp/embed; nsh check .; nsh build . --release --out ../androidHost/app/src/main/assets/nsh
#   cd ../androidHost; .\gradlew.bat assembleDebug   # 发布单包：assembleRelease -Puniversal=true

# 旧 Compose 版（参考）与共用 Kotlin 测试
cd batch-scanner
.\gradlew.bat :shared:jvmTest :androidApp:testDebugUnitTest
```

Android 部分需要 JDK 17、Android SDK 35 和 nsh 0.6.1（`batch-scanner/local.properties` 里的 `sdk.dir`）。单元测试覆盖 XLSX 导入导出、表格编号、文件名、BluFi 帧（对比厂家参考帧）、清单解析与位置反查。

MyGo 并装候选的锁定工具链、构建及验收步骤见 [Android MyGo 预览](batch-scanner/mygoPreview/README.md)。

## 注意

- 电脑网页版仅用于可信局域网，不要把端口映射到公网；入口链接带访问密钥，等同登录凭证。
- 写表期间请关闭 Excel / WPS 中的原表；改行顺序或手工改已分配的编码会触发冲突保护。
- 汇总表靠文件名识别机构、设备类型和楼层（例如 `某某服务中心盛通水浸-3A楼.xlsx`），命名不规范时这些列为空，不影响登记。
- 无线 ADB 只应在可信网络使用，不建议把手机调试端口暴露到公网。
