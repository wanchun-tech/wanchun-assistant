# 批量入库 · 设备扫码登记

给养老机构做设备台账时，「扫一台、填一格」是最枯燥的一步。这个小工具把二维码扫进来，自动按房间 / 床位顺序填进 Excel 的「设备编码」列：**手机负责扫，电脑负责写表**。没有电脑时，也能用安卓离线版在手机上独立完成扫码、保存和导出。

<p align="center">
  <img src="docs/images/web-desktop.png" alt="电脑端扫码登记页面" width="720">
</p>
<p align="center">
  <img src="docs/images/android-offline.png" alt="安卓离线版首页" width="220">
</p>

- **电脑网页版**：手机浏览器拍照 / 实时扫码 → 电脑端 Flask 页面识别 → 写入同目录 Excel，保留原表格式，只动设备编码单元格。
- **安卓离线版**：把 `.xlsx` 传到手机，App 内选表、扫码、离线保存进度，结束时点「分享」直接发到微信 / 邮件，或「导出」存到指定位置。

## 电脑网页版

### 快速开始

1. 安装 Python 3.10 或以上。
2. 安装依赖：

   ```powershell
   python -m pip install -r requirements.txt
   ```

3. 把要做台账的 Excel 放在本项目根目录（程序读取脚本所在目录下的所有 `.xlsx`，可在页面上切换）。表里要有「房间号」「设备编码」（或「设备编号」「设备ID」）两列；如果还有「床位号」，就按床位逐行填写，否则按房间逐行填写。
4. 双击 `启动扫码.cmd`，或命令行运行 `python app.py`。
5. 按窗口打印的「电脑打开」链接打开页面；手机与电脑连同一个 Wi-Fi，扫描页面里的入口二维码即可用手机扫码。

首次运行会自动生成访问密钥 `data/access-key.txt`，入口链接与二维码都带着它，**只发给登记人员**。

### 可选配置

复制 `config.example.json` 为 `config.json` 后修改：

| 键 | 说明 |
| --- | --- |
| `excel_file` | 启动时默认选中的表格文件名 |
| `port` | 监听端口，默认 `8877`，缺省回落 `8765` |
| `lan_ip` | 手机访问用的电脑局域网 IP，留空则自动探测 |

完整链接也会写进 `data/打开页面.txt`。

### 写入策略

- 每张表首次填写前，原文件会备份到 `data/backups/`，之后只改设备编码单元格。
- 扫码记录先落盘到 `data/records.sqlite3`（含表格、房间、床位），再排队同步进 Excel；Excel / WPS 占用时每 5 秒重试，页面显示「待同步」。
- 设备 ID 在所有表格间统一查重，同一条记录只登记一次；保留前导零、区分大小写。
- 检测到原表行顺序变化或设备编码冲突会暂停写入，避免覆盖手工内容。
- 「下载设备汇总表」把目录内所有设备表合并成一张表（机构 / 设备类型 / 楼层从文件名解析），只读生成，不改原表。

USB 连接时可用 `adb reverse` 把电脑端口映射到手机 `127.0.0.1`，这样手机页面能直接调摄像头实时扫码；普通局域网 HTTP 页面受浏览器限制，只能拍照上传。无线调试的配置与重连脚本见 `无线扫码.cmd`、`配置无线连接.cmd`、`无线重连.cmd`。

## 安卓离线版

安装包在 [Releases](../../releases) 里下载最新的 `piliang-offline-v*.apk`（GitHub 会把中文附件名改成 ASCII，这个就是「批量入库-离线版」安装包，可自行重命名）。支持 Android 8.0 及以上。

1. 把电脑做好的 `.xlsx` 传到手机（USB 复制、微信保存均可）。
2. 打开 App →「导入」→ 选择表格；可导入多份，在「当前表格」里切换。
3. 用摄像头扫码（或拍照 / 手动输入），核对房间与床位后「确认填入」，进度自动保存。
4. 点「分享」直接调起系统分享面板（微信、邮件、文件管理器等），或点「导出」选择保存位置，再把文件传回电脑继续用。

还可以在 App 内「创建表格」：填表名、房间数、编号规则（如前缀 `3A`、起始 `1`、补零 `2` 位 → `3A01`），需要时再填床号规则，创建后直接开始登记。房号、床号可分别跳过含数字 4 的流水号。

界面细节、编号规则、导出格式等见 [batch-scanner/README.md](batch-scanner/README.md)。

## 目录结构

```
├─ app.py                 Flask 服务：页面、扫码识别、记录落盘、Excel 同步
├─ bed_layout.py          解析表格结构，规划房间 / 床位登记位置
├─ summary.py             汇总目录内各设备表，生成设备汇总表
├─ templates/index.html   手机端页面（扫码、核对、最近登记、入口二维码）
├─ test_app.py            服务端测试（临时目录，不动真实台账）
├─ test_camera.cjs        页面扫码交互测试（模拟摄像头）
├─ requirements.txt       Python 依赖
├─ config.example.json    配置样例，复制为 config.json 使用
├─ 使用说明.md             面向登记人员的操作手册
├─ 启动扫码.cmd 等        Windows 一键启动 / 无线调试脚本
├─ batch-scanner/         安卓离线版（Kotlin Multiplatform + Compose）
└─ docs/images/           README 截图
```

`data/`（记录库、备份、访问密钥）、根目录的台账 `.xlsx`、`.apk`、`.jar` 和日志都是本机运行产物，已列入 `.gitignore`，不会提交。

## 开发与测试

```powershell
python -m pytest -q test_app.py      # 服务端
node test_camera.cjs                 # 页面扫码交互
cd batch-scanner
.\gradlew.bat :shared:jvmTest :androidApp:testDebugUnitTest :androidApp:assembleDebug
```

APK 产物在 `batch-scanner/androidApp/build/outputs/apk/debug/androidApp-debug.apk`。构建需要 JDK 17 与 Android SDK（`batch-scanner/local.properties` 里的 `sdk.dir`）。

## 注意

- 仅用于可信局域网，不要把端口映射到公网；入口链接带访问密钥，等同登录凭证。
- 写表期间请关闭 Excel / WPS 中的原表；改表格行顺序或手工改已分配的设备编码会触发冲突保护。
- 汇总表靠文件名识别机构、设备类型和楼层（例如 `某某服务中心盛通水浸-3A楼.xlsx`），命名不规范时这些列为空，但不影响扫码登记。
- 二维码若包含网址或 JSON，会尝试提取 `id`、`deviceId`、`sn`，保存前请核对。
