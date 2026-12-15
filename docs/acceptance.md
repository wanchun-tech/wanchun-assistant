# 万椿设备调试助手 0.9.1 · 本地验收

独立安装的「万椿助手·验收」使用 com.piliang.batch.acceptance，不读取正式版沙盒，不自动更新。正式版旧数据在同包同签名升级时归入默认项目，验收版需自行导入。不要卸载旧版。

新版建表支持“按楼层批量建表”。楼层、房号、床号可独立保留 4、跳过含 4 的序号、替换为 3A 或填入其他字符。只替换流水号，04 变为 03A，14 变为 13A。关闭补零可得到 3A。实际数量不变，手动清单优先。默认把楼层序号加入房号前，例如 3A01。

实时、照片和相册均可识别二维码和条形码。多个不同内容的码会暂停自动填入，按位置和类型点选后再确认。手电、中心对焦和 1–4 倍变焦受镜头能力限制。验收时请检查单码、混合多码、重复扫描和关闭相机后手电是否熄灭。

1. 项目 → 切换 / 新建 / 导入项目。创建机构，或导入 Daiyue.wanchun 为独立副本，核对 266 台。按机构存储 WiFi，密码本地可见，导出包不含网络密码。项目包含台账和位置信息，请仅交给相关人员。
2. 入库 → 导入 Excel。可指定工作表名称和表头行。按楼栋、楼层、房间、床位、编码、型号填写列字母，缺项填 -。无床位或只有编码时打开相应选项。预览将新表与当前项目比对，可关闭预览或另存，原表不自动删除。可用同一路径只读比对平台表。
3. 建表时可预览生成并编辑每行房间、床号和型号。先在普通模式核对扫码，再试连续模式，检查重复码和撤销。语音依赖手机语音引擎。完成后检查当前表格。
4. 配网 → 载入当前表或项目，选择楼层和房间，保存范围。先使用少量已授权的 X1、L4P 验证正确密码、错误密码、热点关闭、断电、成功后继续广播。恢复时重新扫描并核对网络。成功与待复查设备默认跳过，单台重配前务必核对。未发现不能证明离线。未知型号仅登记。
5. 现场人员在业务平台绑定及查在线状态，再按需标记核对结果。单台维护中保留更换和复测历史。最后导出表格和项目包，导入副本验证恢复。

Windows 本地复现需要 PowerShell 7、Go 1.27.3、JDK 21、Android SDK 36、NDK r29。设置 JAVA_HOME、ANDROID_HOME、ANDROID_NDK_HOME 和 PATH 后运行 batch-scanner/mygoPreview/tools/acceptance.ps1。Android JVM 回归命令为 batch-scanner/gradlew.bat -p batch-scanner/mygoPreview/tools/regression test。

# Wanchun 0.9.1 · Local acceptance

The separate acceptance app uses com.piliang.batch.acceptance, cannot read production storage and disables automatic updates. Existing production data stays in the default project on a same-ID, same-signer upgrade. Import separately for acceptance. Keep the old installation.

Multi-floor creation supports independent rules for floors, rooms and beds. Keep 4, skip numbers containing 4, replace each 4 with 3A or choose a custom token. Only sequence digits change. For example, 04 becomes 03A and 14 becomes 13A. Use zero padding width 0 for 3A. Counts stay constant. Manual lists take precedence. Floor numbers prefix rooms by default, e.g. 3A01.

Live capture, photos and gallery input support QR and linear barcodes. Multiple distinct codes pause automatic registration for selection and confirmation. Torch, focus and 1–4× zoom depend on hardware. Check single and mixed labels, duplicates and torch shutdown.

1. In Projects, create a site or import Daiyue.wanchun as a separate copy. Verify 266 units. Passwords are visible locally and omitted from packages. Share site data only with authorized personnel.
2. In Intake, select an Excel file. Optionally specify worksheet, header row and column letters in building, floor, room, bed, code and model order. Use - for missing fields. Enable mixed or code-only rows as needed. Compare a workbook or platform export with the site, then dismiss or save separately. No automatic row removal.
3. Preview generated rows and edit rooms, beds and models. Test normal and continuous scanning, duplicate detection, undo and table checks. Speech requires a local speech engine.
4. Load a sheet or site in Provisioning, filter by floor and room and save scope. Test a few authorized X1 and L4P units with correct and wrong credentials, hotspot loss, power interruption and persistent advertising after success. Rescan and verify the network on resume. Successful and uncertain units are skipped by default. Confirm individual repeats carefully. Missing BLE does not imply offline. Unknown models support registration only.
5. Bind and verify online status on the business platform. Optionally mark checks in the app. Review replacement and retest history. Export the sheet and project package and restore as a copy.

For Windows builds use PowerShell 7, Go 1.27.3, JDK 21, Android SDK 36 and NDK r29. Set JAVA_HOME, ANDROID_HOME, ANDROID_NDK_HOME and PATH. Run batch-scanner/mygoPreview/tools/acceptance.ps1 and batch-scanner/gradlew.bat -p batch-scanner/mygoPreview/tools/regression test.
