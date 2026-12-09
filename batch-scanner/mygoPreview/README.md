# 万椿 Android 入库预览

基线为 `f0fe603627f4028c0c8b599781e62492499973bf`。独立 Go 模块位于本目录，Android 包名为 `com.piliang.batch.mygo.preview`，首阶段目标为 Android 8.0 及以上的 `arm64-v8a`。预览只保留当前会话中的一张工作簿。导入另一张表或结束进程前，请先导出要保留的进度。

## 版本锁定

- MyGo CLI 与 Go 模块一起固定为 `github.com/egoist/mygo v1.0.0-beta.6`，标签提交为 `5762a626949accfbaa42a811c9313c00acd76139`。`go.mod` 固定 Go 1.27.3 和模块版本，`go.sum` 收录模块校验记录和标签依赖校验值。[发布记录](https://github.com/egoist/mygo/releases/tag/v1.0.0-beta.6) · [固定标签依赖](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/go.mod)
- 评审工具链按标签 Windows Android CI 选择 Temurin JDK 25、SDK 平台 36、NDK `27.1.12297006`，并用 `ANDROID_NDK_HOME` 指定该 NDK。标签宿主固定 Gradle 9.1.0、Android Gradle 插件 8.13.2、Kotlin 2.2.21，编译与目标 SDK 均为 36。相机沿用标签插件的 CameraX 1.6.2 和 ZXing 3.5.4。[固定标签 CI](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/.github/workflows/ci.yml) · [宿主配置](https://github.com/egoist/mygo/tree/v1.0.0-beta.6/internal/mobile/android) · [相机依赖](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/plugins/camera/mygo-plugin.json)
- 质量审核工程师可在本目录用固定版本的 CLI 执行 `mygo build -platform android/arm64`。由唯一负责人在开始前说明，按现行重任务与收尾纪律执行。提交后的首次编译需确认 Go 模块图、Android 插件注册和 APK 包名。

## Android 接线

- MyGo Go 界面负责导入、工作表状态、扫码回填、确认填入和导出。标签的 `Dialog.Open` 在 Android 调用系统文档选择器并返回缓存副本。Go 读取后释放该副本。`Dialog.SaveCopy` 调用系统创建文档接口，目标返回内容 URI。Go 在打开保存对话框前重读应用缓存内的导出副本，并比对所有登记位置。系统保存结果由验收时再次通过文件选择器打开。[对话框 API](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/dialog.go) · [Android 宿主](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/internal/mobile/android/mygo/src/main/java/dev/mygo/HostImpl.kt)
- 固定标签的相机插件使用 CameraX 和 ZXing，Go 调用需要用 `ui.WebView` 挂载其插件视图。预览改用标签已有的 `MyGoPlugin`、`PluginHost` 和 `Native.Call` 接线，单独的 Kotlin Activity 负责相机权限、原生预览、真实解码与结果回传。Go 接收原始文本，再从中提取设备编码。取消、拒绝权限或启动失败不会填入单元格。[原生模块文档](https://mygo.run/zh/docs/native-modules) · [固定标签插件文档](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/docs-zh/mobile/plugins.md) · [相机示例](https://github.com/egoist/mygo/blob/v1.0.0-beta.6/examples/mobile/main.go)

## 与基线的对应关系

| 契约 | 基线证据 | 预览实现 |
| --- | --- | --- |
| 第一张有效工作表、前 20 行找表头、房号继承、旧编码和顺序 | [Rust 表格实现](../rustApp/src/table.rs)中的 `parse_workbook` 与 `build_table` | [workbook.go](workbook.go)按工作簿顺序解析关系、识别严格及常规 OOXML 命名空间、处理绝对与相对关系路径，按行号登记 |
| 保留样式、前缀、同名其他命名空间的属性、合并定义及其他工作表 | [Rust 导出案例](../rustApp/tests/xlsx_export.rs)与 [Rust 表格实现](../rustApp/src/table.rs)中的 `prefixed_workbook_scan_export_and_reimport` | [export.go](export.go)按字节区间只修改编码单元格，保留样式与命名空间，ZIP 其他部件按原压缩数据复制，保存前重读比对 |
| 设备编码提取、重复确认和前导零 | [Rust 二维码规则](../rustApp/src/qr.rs)与[登记页面](../rustApp/src/inventory.rs) | [qr.go](qr.go)保持 JSON 字段优先级、查询参数顺序和纯文本回退。登记检查重复并写为 `inlineStr`。JSON 数值保留 Go 读到的字面形式，含指数等数值可能与 Rust 序列化后的显示不同 |

等价性证据来自源码对照。预览针对现有登记位，省略建表、撤销、历史记录、多表持久化和分享。导入限制为 32 MiB，单个解析 XML 部件限制为 16 MiB，XML 嵌套限制为 128 层。MyGo 的 Android 文件选择器会在 Go 读取前复制文件，超大文件仍可能先占用缓存。遇到在隐式列之前插入会改变其他列位置的布局时，预览报错。复杂公式、数字格式、保护或签名工作簿，需要结合业务模板验收。Android 相机权限、应用生命周期与厂商文件提供程序仍待实机验收。

## 验收清单

1. 在非生产设备上安装预览包。复制仓库已有的 [demo.xlsx](../rustApp/tests/fixtures/demo.xlsx) 到设备下载目录。导入后应显示「设备登记」，已登记 2 / 4，下一位置为第 4 行的 `02` 房 `01床`。
2. 用另一块屏幕展示仅含文本 `000042` 的二维码。扫描后确认输入框显示六位编码，确认填入后应显示 3 / 4，定位到第 5 行。再次扫描并确认同一码应提示重复。分别核对取消、拒绝权限、找不到后置相机和同时展示多个二维码时的状态。
3. 导出为 `demo-已填写.xlsx`，用文件选择器重新导入实际保存的文件，确认已登记 3 / 4。用表格工具或检查工作表 XML，确认 `C4` 为文本 `000042`，`C2`、`C3` 和第 5 行保持原状。核对未确认的扫码结果不写入文件，取消导出后可再次保存。
4. 再使用仓库的 [带样式空表](../androidApp/src/test/resources/sample_blank.xlsx)，确认写入的 `C2` 保留 `s="2"`，下一床仍继承原房号，并比较样式、主题及其他 ZIP 部件。按照基线导出案例再覆盖共享字符串、合并、多工作表、严格命名空间、带前缀的 XML 和同名异命名空间属性。

## 设备发现、配网与通信

从入库页打开「设备发现与配网」，返回后保留当前工作簿。设备发现沿用正式 Rust 候选的 X1、X2、L4P 广播名过滤，排除 LTE 型号。按地址去重，扫描窗口 10 秒。Android 8–11 扫描前检查前台精确定位。Android 12 及以上还检查附近设备权限，请求定位时将精确与大致放在同一次系统请求，已有大致权限时也一样。拒绝附近设备、拒绝定位或仅允许大致定位时暂停扫描，并分别提示如何处理。应用不读取、存储或上传位置，不申请后台定位。取消或离开本页时结束该次操作，后到的权限或扫描回调不会更新已离开的页面。

配网沿用 BluFi Wi-Fi STA 模式，支持按扫描地址给单台设备配网，以及从当前工作簿的已登记编码匹配扫描设备再串行配网。批量失败可选重试一次。同名多地址视为未匹配，可手动选定地址。批量不自动配未扫描或未登记的设备。Wi-Fi 名称与密码在 Android 确认框输入，开放网络可留空；密码只在本次原生调用内使用，不经 Go 桥接、日志或持久化。取消时终止后续设备并清理连接，设备已收到的写入无法撤回。

通信沿用共享 Android 实现的 BluFi 编解码、GATT 写入与通知响应。会话使用现有 FF01/FF02、DH 协商、STA 与联网结果流程，覆盖连接、断开、写入失败、超时和取消。当前未接电脑批量 API 或新增设备命令。Go 合成用例覆盖批量匹配顺序、去重、缺失和同名歧义，编译及运行由授权后的验证阶段完成。

### 非生产设备人工验收

1. Android 8–11 分别拒绝、允许精确定位，并记录系统定位开关对扫描的影响。Android 12 及以上分别拒绝附近设备、拒绝定位、只允许大致、允许精确；只在允许所需权限后启动扫描。先授予大致再重试，确认同次请求仍包含两项，并能经系统设置改为精确。验证权限弹窗期间取消或离页不会启动扫描，并记录系统定位开关对扫描的影响。检查蓝牙关闭、无结果超时、同地址多次广播、LTE 广播和扫描中返回入库。
2. 在非生产的兼容测试设备上验证单台成功、错误密码失败、确认框取消。批量验证按已登记编码匹配、同名多地址阻止自动选择、失败重试一次和中途取消。检查密钥未进入日志或持久文件。
3. 使用测试设备覆盖连接失败、连接超时、中途断开、写入异常和联网结果超时。取消后观察扫描和 GATT 释放，新一轮操作可正常开始。按需核对 Android 26–32 与 33 及以上的通知与写入回调。

## Gitee 更新暂缓

现有正式清单、发布附件和安装器均绑定 `com.piliang.batch`，本预览包使用独立包名 `com.piliang.batch.mygo.preview`。当前缺少兼容预览 APK、获批清单入口及独立可信签名。预览没有接入下载或安装入口，也未增加安装权限。方案获批后再沿用现有 HTTPS 主机与重定向边界，并核对 APK 长度、摘要、ABI、包名、可信证书及递增构建号。

正式发行的检查与安装规则见[基线更新约定](../rustApp/安卓更新接入方案.md)。
