# MyGo 迁移回归基线

> 文中 rustApp、nshApp、androidApp 的路径已在 2026-12-10 的清理中删除，本文按原样留作记录。
> 文中提到的 app.py、test_app.py、test_camera.cjs 和启动/无线脚本已在 2026-12-10 的清理中删除，本文按原样留作记录。

采集日期 2026-12-09。源码基线为 `61e4fbc5c5348a257964c083ed7c389f3ba9e1cb`，采集分支为 `kettu/wanchunassistant-mygo-app`。按已批准的 MyGo beta.6 迁移方案，使用 Rust/NSH 0.7.4 双页作为功能对照，使用旧 TSX/Kotlin 源码作为数据兼容参考。

## 版本与环境

| 对象 | 标识 |
| --- | --- |
| 源码正常预览入口 | `batch-scanner/rustApp/tools/package.ps1`，`com.piliang.batch.preview`，0.7.4，构建 13 |
| 本机留存的 0.7.4 正式 APK | `releases/v0.7.4/wanchun-assistant-rust-arm64-v8a.apk`（主工作区），`com.piliang.batch`，构建 13，ARM64，targetSdk 35。发行附件的构建提交未核验。 |
| TSX/Kotlin 源码 | `batch-scanner/nshApp`，`com.piliang.batch`，0.6.0，构建 7，minSdk 26，targetSdk 35 |
| 本机现有模拟器 | `emulator-5556`，Android 15（API 35），ABI 列表 `x86_64,arm64-v8a,x86`，原有正式包 0.7.2（构建 11，ARM64）。 |
| 工具链 | Windows，Cargo/rustc 1.100.0，NSH 0.7.2（`0c29b5e`），Temurin JDK 21.0.11，Android Build Tools 36.0.0；本机安装 NDK 28.2.13676358、29.0.13846066。Python 3.13.13、Node 24.15.0。 |

0.7.4 正式 APK 的 SHA-256 为 `1972f82cd59cbbbd01ceda71a4bdcf26b08cadcd19e91aeebc3df073cb24d93e`，与同目录 `.apk.json` 一致。用 Build Tools 36.0.0 运行 `aapt2 dump badging <APK>`、`apksigner verify --print-certs <APK>` 和 `zipalign -c -P 16 4 <APK>` 核验身份、签名与对齐，后两项均退出 0。证书 SHA-256 为 `7b946b6579869e69bbfb814748c7a400acfae8a0f480f44d8ad5de81e8085d6c`。

## 自动化与构建

| 目录 | 命令 | 迁移前结果 |
| --- | --- | --- |
| `batch-scanner/rustApp` | `cargo test --locked` | 退出 101。Windows 的 `nsh-app-app` 二进制测试链接时报告 `nsh_base` 和 `imara_diff` 缺少 rlib。 |
| `batch-scanner/rustApp` | `cargo test --locked -j 1` | 退出 0，8 组共 37 项通过：BluFi 3、会话 4、配网模型 10、配网存储 4、QR 1、表格存储 6、表格模型 5、XLSX 导出 4。此命令为本机复测入口。 |
| `batch-scanner/rustApp` | `nsh check` | 通过，报告 11 条警告。 |
| `batch-scanner/rustApp` | `nsh test` | Windows 宿主编译超过 20 分钟，停在 `nsh-platform-windows` 阶段时中止，以释放构建锁并串行复测 Rust 测试。未取得 TSX 运行结果。基线提交中的 `App.test.tsx` 仍引用旧计数器的 `Count: 0`、`Tap`，而该提交的 App 根组件已是业务双页。 |
| `batch-scanner/rustApp` | `cargo test --locked --test blufi --test blufi_session --test provision --test provision_store --test qr --test store --test table --test xlsx_export` | 退出 101。Windows 报页面文件过小（OS 错误 1455），并报告依赖 rlib 不可用。 |
| 仓库根目录 | `$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME` 后执行 `powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/rustApp/tools/package.ps1 -Abi <ABI>` | `arm64-v8a`、`x86_64`、`armeabi-v7a` 均退出 1。apktool 2.11.1 下载连接被重置，未进入 Android 编译。 |
| 仓库根目录 | `python -m pytest -q test_app.py` | 21 项通过。 |
| 仓库根目录 | `node test_camera.cjs` | 通过。覆盖切表保留画面、取消旧识别、轮询保留选表弹窗和忽略过期切表响应。 |
| `batch-scanner/nshApp/embed` | `nsh check .` 和 `nsh test .` | NSH 0.7.2 下通过。5 个用例覆盖编号、跳 4、清单解析、建表预览及导出文件名。 |
| 仓库根目录 | `powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/nshApp/tools/build.ps1` | 干净工作树中退出 1，缺少本地依赖 `androidHost/app/libs/nsh.aar`。脚本要求 NSH 0.6.1 的 AAR。 |

Rust 现有集成测试在 `batch-scanner/rustApp/tests`。其中 `table`、`store`、`xlsx_export`、`qr` 对应工作簿、旧 Kotlin 索引、导出结构和 QR 解码，`blufi`、`blufi_session`、`provision`、`provision_store` 对应参考帧、模拟会话、队列、清单和历史。相机回调、系统权限、GATT、安装器及同包覆盖需要 Android 运行验证。

## Android 运行记录

使用 Kettu 启动 `emulator-5556` 已装的 0.7.2 正式包，确认其 Activity 在前台并渲染了「批量入库」、空表状态、导入、建表及批量配网入口。0.7.2 的页面副标题写着 `0.7.0-preview / M2`，包版本以 `adb shell dumpsys package com.piliang.batch` 为准。

使用独立数据目录启动 `WanchunBaseline`（`emulator-5560`，Android 15/API 35，x86_64 模拟器支持 ARM64），确认初始无万椿应用后，安装上文校验过的 0.7.4 正式 APK。`dumpsys package` 确认构建 13、ARM64，`dumpsys activity activities` 确认 `com.longbridge.nsh.AppActivity` 在前台。首屏显示 0 张表。点击「导入内置示例（调试）」后，显示 1 张表、`demo.xlsx · 2/4`、下一位置「02 房间 · 01床」，与旧测试的预期一致，并显示分享、导出和扫码入口。切到「批量配网」显示 Wi-Fi、并发 1–5 和配网清单，点击载入内置清单后文本框填入设备编码。

返回「批量入库」及终止进程后重新启动，均仍显示 `demo.xlsx · 2/4` 和同一下一位置。0.7.4 实测使用 ARM64 包在 x86_64 模拟器上的兼容运行。x86_64 原生包启动、ARM64 真机、相机实扫、BLE/Wi-Fi 实机配网、手工登记与 SAF 导出完整往返、真实数据覆盖升级和更新安装仍待运行验证。

## 可重复的 Android 对照步骤

在隔离测试设备或模拟器，用相同输入分别记录旧版与迁移版。每次记录提交、包名、版本、ABI、Android 版本、APK SHA-256 和每项结果。以下表格中的预期来自旧版界面和源码，实测结果另列。

| 场景 | 操作与对照 |
| --- | --- |
| 并装与首启 | 从仓库根目录设置 `$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME`，运行 `powershell -NoProfile -ExecutionPolicy Bypass -File batch-scanner/rustApp/tools/package.ps1 -Abi x86_64`。ARM64 使用 `-Abi arm64-v8a`，构建兼容对照使用 `-Abi armeabi-v7a`。用上节命令核验最终 APK，再安装到对应 ABI 设备。冷启动检查「批量入库」，切到「批量配网」后再返回。 |
| 导入与登记 | 复制 `batch-scanner/rustApp/tests/fixtures/demo.xlsx` 到设备 Downloads，经「导入 Excel」打开；用 `batch-scanner/androidApp/src/test/resources/sample_blank.xlsx` 做第二份。退回文件选择器并取消一次，确认已有进度保留。选择第一份，手输 `X1_S01B06N772` 确认登记，再到另一空位重复输入同一编码并记录提示。撤销后退出进程，重启切表，核对两个表的登记状态及位置顺序。 |
| 建表、导出与分享 | 新建两房两床，房号从 03 开始、宽度 2、启用跳 4，确认预览为 03、05 和 4 个位置。用系统保存及分享入口导出，再重导入。对照登记值、前导零、原有值、样式、合并、sharedStrings、其他工作表和文件名。 |
| 相机与权限 | 在测试设备扫描上述编码的 QR，重复将同码留在取景框、同时放入第二码，并在活跃扫描时切页。检查确认前后登记次数、返回时的取景状态和旧回调。另跑一次拒绝相机权限并验证手输仍能登记。 |
| 配网 | 导入内置清单（界面标注 266 台），清空后粘贴 `X1_S01B06N772` 及一条由房号和 `L4P_S02B03N466` 组成的两列记录。对照数量、过滤、当前 Wi-Fi 和权限提示，验证蓝牙关闭、拒绝权限、离页时的扫描状态。用隔离 2.4 GHz Wi-Fi，以及获准测试的 X1 和 L4P，分别执行单台及批量，核对并发 1–5、错误密码、超时、重试、取消、逐台状态和重启后的历史。协议对照使用 `tests/fixtures/blufi_ref_frames.json`。 |
| 持久化与覆盖 | 使用脱敏旧数据记录 Rust 的 `files/offline_tables/index.json`、同目录下的 `sources/`、`files/provision/settings.json` 和 `files/provision/history.json`，以及 Kotlin 旧版 `provision_settings`、`provision_history` SharedPreferences。比较升级前后表格、登记进度和历史，重复启动并模拟导入中断。真实同包覆盖使用获准的独立设备、匹配签名、递增 versionCode 和升级前快照。 |
| 更新 | 用本地测试附件分别对照正式与预览通道、正确包和错误包，覆盖摘要、包名、签名、ABI、版本号和安装失败提示。以最终签名 APK 和同名 `.apk.json` 进行对照。 |

`demo.xlsx` SHA-256 为 `64e8a91c26d1c6ae3c0a20061b6ba9b7893a25897d73a6f9f775080ee7630df6`，`sample_blank.xlsx` SHA-256 为 `ca8b7329a6bd6d7c0c1241db4d7656a18053e6d8af98729bc898112254f30e1a`。`tests/table.rs` 给出的示例对照是 4 个位置，前两个旧值为 `X1_OLD0001`、`X1_OLD0002`，首个空位为「02 房间 · 01床」。
