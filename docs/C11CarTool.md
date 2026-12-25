# C11CarTool —— C11Privilege 官方参考客户端 / 底座能力工作台
> 包名：`com.c11.cartool`　｜　当前重构版：`0.4.0-ref1`（`versionCode=62`，开发/参考实现）　｜　源码：`apps/C11CarTool/`（**2026-12-20 已并入 C11Suite 主仓统一版本/构建/发布**；旧独立仓历史归档于维护者私有 bundle）
>
> **方向定案（2026-12-18）**：旧版 C11CarTool 的实现基本废除并已从工作树移除；旧代码/旧文档保存在本地 Git 标签 `backup-before-base-rewrite-20261218`（以及历史提交/发布标签）仅作参考。新 C11CarTool 按规划**完全重构为只调用 C11Privilege 的官方参考客户端/工作台**：不再内嵌 root/DF/ADB/Shizuku/本地车控逻辑，作为车友接入底座的“活示例”。

## 1. 为什么重构为参考客户端

- 底座已经统一提供：动态状态（实时快照/部分快照兜底）、Settings 22、SOME/IP、方控映射、录像生命周期、更新中心、ActiveLink 主动推送、ACL 观察列表等；
- 旧 CarTool 自己维护一套 `DirectVehicleControl`/ADB/多通道车控/辅助权限代码，与底座重复、维护成本高、安全边界不清；
- 第一方 UI 只通过公开的底座 API/ActiveLink 工作，可以验证底座接口是否足够好用，同时给车友一个可照着改的参考实现；
- 旧版本功能（约 65 个仪表瓦片、空调/车窗/车锁/后备箱/后备厢/灯光/哨兵、扫码测控、方控、媒体卡、手势、DVR/环视、辅助授权等）不再属于新版；需要固定车控的，后续由底座按白名单/风险分级提供 API 后，再由参考客户端接入。

## 2. 重构版功能（`0.4.0-ref1`）

| 功能 | 使用底座接口 | 说明 |
|---|---|---|
| 底座连接/状态 | `/api/info` | 显示 online、pid/port/linkFeedPort、今日 token 是否获取（不显示明文）、endpoints 检测 |
| 动态状态 | `/api/state` | 完整字段新鲜时实时快路径；休眠/缺字段时部分快照+Settings 兜底；daemon 未运行回退底座采样 |
| 实时快照诊断 | `/api/state?source=live` | 展示内存快照（不触发 pump） |
| Settings 22 项 | `/api/state?source=settings` | 零权限只读 |
| ACL 列表/事件源状态 | `/api/acl/list`、`/api/link/feed?op=status` | 只读观察 ACL 与 leap_link 状态；管理写操作不放在本页 |
| ActiveLink 实时监视 | `/api/link/register|stream|unregister` | 自动注册/续租/重连；订阅 `signal.*` 边沿事件与 `telemetry.vehicle`（2Hz）；注册 `onTurn` 回调演示反向调用；界面实时显示 hello/event/telemetry/invoke/lease |

- 仅普通权限：`INTERNET`、`ACCESS_NETWORK_STATE`；**无 root/DF/ADB/Shizuku/悬浮窗/无障碍/存储/通知监听权限**；
- 只读演示、无危险按钮；ActiveLink 只订阅/展示，不发送车控；
- **底座车控现状（2026-12-18）**：底座 C11Privilege 已有 `/api/car/catalog`、`/api/car/control`（6 条固定 Settings.Global 单键原语：4 条舒适项按契约尝试，2 条受限仅登记返回 1203；已随 `v0.1.5-exp.6` 发布并上机受控验证，仍 `legacy-source` 未标定，详见 [reference/CAR_CONTROL.md](reference/CAR_CONTROL.md)）。**本参考客户端 `0.4.0-ref1` 尚未接入 `/api/car/*`，仍只读、未实现车控页面或演示**。
- 客户端组件：
  - `com.c11.base.BaseClient`（与 `shared/C11Privilege/BaseClient.java` 同步）：自动获取并缓存今日 token（5 分钟），401 自动刷新重试；带 `X-C11-Client: com.c11.cartool` 供 ACL 观察；
  - `com.c11.linkclient.ActiveLinkClient`：自动注册/续租/SSE 重连/事件处理。**2026-12-19 注**：`shared/C11Privilege/ActiveLinkClient.java` 工作树版本已增加 `lastSeq` 自动续传与 `epoch` 重启重置；CarTool 独立仓内副本仍是旧版（未同步，旧客户端对新底座向后兼容，只是不自动续传）。CarTool 独立仓本轮未改动。

## 3. 如何使用

### 3.1 前置
1. 车机安装并启动 **C11Privilege**（`com.c11.privilege`，端口 8092）；建议使用包含 ACL v0 / `/api/state` 快路径的新版底座（`v0.1.5-exp.6` 已发布；`exp.5` 也可运行，但 ACL/feed 等接口可能显示未支持）；
2. 底座已部署 `leap_link`（首次 ActiveLink 注册会自动后台启动，约 20s；也可由底座 `/api/link/feed?op=start` 手动启停）。

### 3.2 安装与界面操作
```bash
adb install -r apps/C11CarTool/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.c11.cartool/.MainActivity
```
- **刷新全部（只读）**：后台读取底座状态、动态状态/live 快照、Settings 22、ACL 列表/feed 状态；全部在后台线程执行，不阻塞 UI；
- **开始 ActiveLink 监视**：获取今日 token → 建立 ActiveLinkClient → 注册 + 打开 SSE；首次会触发 `leap_link` 后台启动；界面按时间显示事件/遥测/invoke；
- **停止监视**：注销并断开 SSE；退出页面自动停止；
- 数据为空/底座未运行时，界面显示明确错误/提示，不编造数据。

### 3.3 构建（已验证离线可编）
环境：JDK 17、Gradle 7.6.4（AGP 7.4.2）、Android SDK Platform 28、Build-Tools 30.0.3。
```bash
cd apps/C11CarTool
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
gradle assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk（45,299 B，SHA-256 C7A2DC3B…82847942）
```
- 已添加 `android.overridePathCheck=true` 解决中文路径构建问题；工程刻意不引入任何第三方依赖/原生库/旧 assets；
- 旧版 APK/发布资产不在本次重构范围；新 APK 尚未上机验证 UI/真实底座交互。

## 4. 源码结构

```text
apps/C11CarTool/
├── app/build.gradle                      # 精简 Android Gradle（无第三方依赖）
├── app/src/main/AndroidManifest.xml      # 仅 INTERNET/ACCESS_NETWORK_STATE；参考客户端
├── app/src/main/java/com/c11/cartool/MainActivity.java
├── app/src/main/java/com/c11/base/BaseClient.java       # 同步自 shared
├── app/src/main/java/com/c11/linkclient/ActiveLinkClient.java # 同步自 shared
├── app/src/main/res/values/strings.xml
└── README.md
```
旧版代码（约 80 个 Java 类、JNI/cpp、jniLibs、assets、旧 docs/工具脚本等）已从工作树移除；备份标签 `backup-before-base-rewrite-20261218`（commit `f912109`）包含完整旧工作区快照，历史版本标签 `v0.3.28`/`v0.3.29` 等仍在。

## 5. 历史沿革（旧版，已归档/仅参考）

> 以下为旧版 C11CarTool 的公开历史记录（2026-09 至 2026-12-18 重构前），实现已不再随新版提供，仅供了解演进背景。

| 阶段/版本 | 主要内容 |
|---|---|
| 早期 v0.3.x | 网格化纵向流式桌面（v0.3.9 TileView 小模块）、自适应换行、毛玻璃主题 |
| v0.3.10 ~ v0.3.11 | logcat/settings 真机核对、档位多渠道；修复命令/回读阻塞与滑块卡死；WebServer 鉴权/上限/超时加固；ADB 授权固化 |
| v0.3.16 | 辅助页 `feature-assist`：自动 ADB/Shizuku、多屏自启、限速解锁、转向灯 360（2s 防抖）、TTS、语音启停 |
| v0.3.17 | 修正信号映射：`1108=油门踏板位置`、`11166=车速`；新增转向灯等信号 |
| v0.3.18 ~ v0.3.19 | 音乐卡/方控对接；手势层、悬浮返回球等 UI 能力 |
| v0.3.20 ~ v0.3.22 | 视觉常量统一/触摸目标整改；ADB 授权自动确认（无障碍识别弹窗，默认关） |
| v0.3.23 ~ v0.3.24 | SOME/IP 实测闭环，修复主线程网络 I/O 导致 UI 显示 `--` |
| v0.3.55 | 权限桥/logserver 触发与 leapmotor Binder 桥；独立包名 `com.c11.cartool` |
| 2026-12 | 开始“新 UI + 抛弃 3D + 走底座”重构；旧代码未完全迁移；最终于 2026-12-18 定案改为纯底座参考客户端并重写 |

旧版完整版本记录/报告见备份标签内 `README.md`/`FIXES-*.md`/`ISSUES-*.md` 等。

> **历史说明**：v0.3.20~v0.3.22 的「ADB 授权自动确认（无障碍识别弹窗）」属于**旧 CarTool 的能力**，依赖 `C11AssistService` 自动点击系统弹窗；该服务从未迁入当前底座，且 2026-12-21 N-13 已将仓库内两处无障碍自授权死代码删除（当前底座/Dvr 均无 `AccessibilityService` 实现）。当前自动连接不做无障碍等待，首连授权仍需用户在车机点一次「一律允许」。

## 6. 后续规划

1. 上机验证新版 UI 与真实底座交互（ACL/feed/ActiveLink 监视/状态刷新）；
2. 按底座固定控制 API 的进度，增加“安全只读+受控写入演示”（每个动作带风险提示/回读校验，不在 UI 里写权限代码）；
3. 更新中心模块发布（`c11cartool-v*`）与 release notes；
4. 旧版/旧标签仅作为历史归档，不再合入新代码。

## 7. 相关文档与示例
- [C11Privilege.md](C11Privilege.md) —— 底座能力/安全/ActiveLink
- [reference/ACL.md](reference/ACL.md) —— 调用方观察/允许列表
- [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md) —— 实时接口规范
- [shared/C11CarTool/CarToolBaseExample.java](../shared/C11CarTool/CarToolBaseExample.java) —— 最小只读底座调用示例

## 2026-12-22 更新：H5 调试台入口
- 新增 `DebugWebActivity`（WebView）与首页按钮“打开 H5 调试台（WebView · 底座 /debug）”，加载底座同源托管页面 `http://127.0.0.1:8092/debug`；CarTool 仍只调底座 HTTP API/ActiveLink，不直连 c11d、不含 root/DF/ADB/本地车控实现。
- 调试台页面由底座 `assets/debug.html` 提供：状态/channels、只读快捷查看、任意 GET API 调试控制台、通过 `/api/exec` 的通用命令执行（显示 channel 等）；测试脚本（c11d_test.py、tests/offline）保留在 PC/CI，不塞进 CarTool Java。
- 新 APK 63,487 B / SHA-256 `721EED70B4DDB209DD246FE4CD9604DA84C7BC877DEBE71636D6AF8ADDBBB77F`（未上机）。
### 2026-12-22 实车安装排查
- 新 APK（含 DebugWebActivity；补 launcher label 后 47,143 B / SHA-256 `29E232A1ADDC71970563CA05F76E73FC5353E7DA2101B71F885FD5E0279BCD0F`）在车机安装失败 `-116 Instant app package has to be legal`；已试改包名/v1+v2 签名/jarsigner v1/补 label/pm 安装参数，全部失败；车机无旧包残留，判断为 OEM 对新包 sideload 策略限制，待车机侧允许安装/白名单/其他安装方式后再实测 WebView 入口。
### 2026-12-22 10:50 安装成功 + WebView 实测
- `pm install --install-reason 64` 在 Android 9 报 Unknown option；正确用 `tools/c11_install_bypass/shellinstall.dex`（app_process ShellInstall，setInstallReason(0x40)）安装：`RESULT:OK`，com.c11.cartool v62/0.4.0-ref1 已装（pid 6415）。
- MainActivity 点击“打开 H5 调试台”按钮 → DebugWebActivity WebView 成功加载 `http://127.0.0.1:8092/debug`；uiautomator 读到在线状态、底座 pid 5097、channels、token、API 调试控制台、/api/exec 卡片，H5 同源请求正常。
## 2026-12-22 12:00 原生工作台扩展（0.4.1-ref2 / versionCode 63）
- `BaseClient` 新增 `vehicleInfo()`（`/api/vehicle` 自描述）、`carCatalog()`（`/api/car/catalog` 固定车控目录）、`wheelInfo()`（`/api/wheel` 方向盘状态）。
- `MainActivity.refreshAll()` 新增原生卡片“车辆能力 / 固定车控目录 / 方向盘状态（只读）”，随刷新一起调用三个只读接口并展示（截断保护）。
- 新 APK **48,183 B / SHA-256 `07D701043DC145F9873D791E040689B50E57DBBF104A12352DE352EDFA6522B2`**（versionCode 63 / 0.4.1-ref2），已用 `shellinstall.dex(installReason=0x40)` 安装成功；实车日志确认 `/api/vehicle`、`/api/car/catalog`(10ms)、`/api/wheel` 均 OK，卡片标题/内容渲染。保留既有只读工作台、ActiveLink 监视、H5 `/debug` WebView 入口。
## 2026-12-22 15:55 全接口可视化演示重构（0.6.0-rc.2 / versionCode 65）
- 重写 `MainActivity` + 新增 `UiKit`：左侧 8 页 Navigation Rail + 卡片仪表盘 + 底部常驻请求/响应控制台（GET 路径/耗时/JSON pretty/copy/clear）；设计参考 Material 3 / shadcn-ui+Tailwind / Grafana / Postman（零第三方依赖）。
- 8 页覆盖：总览、车辆状态（只读）、动作/车控（固定 6 原语 + light + vehicle set/op + wheel）、通用通道（someip native/普通/采样/daemon + leap-bridge + exec）、ActiveLink（register/stream/unregister + 自定义订阅）、录像 DVR（record 全生命周期）、系统/诊断（grant/adb-tn/boot-adb/logserver/fuse/df/acl 管理）、更新/调试（update、H5 /debug、手机助手二维码、覆盖索引）。
- 写/运维操作均 AlertDialog 二次确认；所有 API 响应在底部控制台展示并自动 pretty。
- APK **115,146 B / SHA-256 `0b3ee170dacf197c65a3330229f7752230cf6834f8471e16bec4ee82e3bfb318`**；badging v65/0.6.0-rc.2；含 QR 资产与关键路径。**未在锁车后实车安装验证**（车已锁/哨兵 ON）；车解锁后请先点检各页/确认框/ActiveLink/二维码。
- 发布：GitHub prerelease `c11cartool-v0.6.0-rc.2`；说明 `docs/releases/C11CarTool-v0.6.0-rc.2.md`。
## 2026-12-22 16:55 0.6.0-rc.3（v66）：新增 /api/install 一键安装演示
- 更新/调试页新增安装卡片（path/mode 输入、异步安装、op=status/modes）；底座的安装引擎/文件关联/进度 Toast/通知栏防杀说明；其余 8 页全接口可视化能力不变。
- APK 117,410 B / SHA-256 `e19f40e303597062ecc4db79d50f153b2d082bf6937a6ec53eac1a20c0d68ec7`；详见 `docs/releases/C11CarTool-v0.6.0-rc.3.md`。**仍待车解锁后实车安装点检**。
## 2026-12-23 08:15 重做：纯按钮/数值/图像可视化操作台（0.7.0-rc.1 / v67）
- 按用户要求删除全部输入框/参数表单/调试控制台输入；界面只保留数值、图像、按钮、最近操作结果只读展示。
- 新增 `DriveView` Canvas 车辆仪表图（车体/轮/转向箭头/锁/车速/原始档位/电压条/方向盘/通道 chip），由 /api/info + live + ActiveLink 遥测刷新。
- 8 页全部预设按钮：总览（刷新仪表/完整状态/Settings/H5/手机助手）；车辆状态（state/vehicle 9 get/catalog/wheel/record/acl/link/fuse/boot-adb）；车控（空调/风量1–7/主副驾22/24/26/28/循环/受限/氛围灯4色/演示位置地址/4 SDK开关/方控3模式4映射模拟清除）；通用通道（someip 原生1004/1005、UDP 1004/1005、采样4、daemon 预设、leap-bridge列表/sync、exec 5预设）；ActiveLink（语义+raw/仅语义/仅raw/停止 + 事件显示）；录像（状态/清理/目录水位 + 动态片段【标重要/取消/删除】按钮）；系统（grant×3/adb-tn/boot-adb/logserver/fuse/df/acl 全按钮确认）；安装/更新（update/preflight/status/modes/打开底座/更新中心/H5/助手v4.8二维码与下载）。
- APK **110,842 B / SHA-256 `47bc409763f60a1b7bf91f1fc95fe09fb7b051062e76bcb3871af8f6fea0e16f`**；badging v67/0.7.0-rc.1；dex 核对 `EditText=False`、`DriveView=True`、`subscribeRaw=True`；说明 `docs/releases/C11CarTool-v0.7.0-rc.1.md`。**未实车验证/点检**。
## 2026-12-23 15:30 重做：对接底座的 7 页示例程序 + 全屏仪表盘（0.8.0-rc.1 / v68）
- 定位收口为示例/示范客户端：7 页 总览/车辆信息/能源·充电/车控/信号中心/实时事件/全屏仪表盘；移除录像（专门套件）、系统·权限运维、更新/安装/手机助手、H5 可见入口、任意 exec/调试表单；无 EditText（dex 核对 False）。
- 新增 `CarStateStore` + `ActiveLinkMonitor`（单 SSE：signal.* / telemetry.vehicle / 全量 raw.* / onTurn 回调 / 操作结果）；右侧可折叠实时面板（实时数值 + 事件流筛选/暂停/清空，折叠状态持久化）。
- 信号中心：内嵌 `signals_catalog.json`（351 CAN + 12 WHEEL 中文名/信号名/描述）；全量 363 行 raw 参考表（hex/u32/i32/double/时间/计数/等待上报，筛选 全部/CAN/WHEEL/已收到）。
- 车控全部按钮/Spinner/+/− 步进：风量 1–7、主副驾 16–32℃、氛围灯预设+R/G/B 0–255、方控 12 键 + 3 动作下拉；写操作确认；受限项显式保留。
- 全屏仪表盘页：第一步 仪表盘让位1004 / 仪表盘清空1005（二选一原生 SOME/IP）；第二步 投屏仪表盘 + 下方已保存主题（默认上次使用，否则内置“默认主题”）；导入 `.cpdash.json`（ACTION_OPEN_DOCUMENT、≤3MB、v1.16 校验）、主屏预览、移除、选择持久化、停止投屏并恢复原仪表。
- 原生副屏：`DisplayManager.getDisplay(2)` + `ActivityOptions.setLaunchDisplayId(2)` 启动同 App `DashboardActivity`；不使用 ADB/am start/exec。
- 字体：Noto Sans SC 子集（GB2312+ASCII，3.73MB，可变字重，OFL）+ Barlow Condensed Medium/SemiBold（OFL）打包 `assets/fonts`；原生引擎 condensed/digital 已接入 Barlow；许可文本同目录。
- 默认主题：`assets/dashboards/default.cpdash.json`，显示名仅“**默认主题**”（无品牌名）；v1.16 / driving / 41 顶层 48 递归层 / 3 个 params；离线预览 `docs/previews/default_theme_preview.html` + PNG 截图（模拟数据）。套件 preview v1.16 校验通过。
- 自研原生主题引擎 `com.c11.cartool.dashboard`（Expr/ThemeModel/ThemeRenderer/SvgPathParser）：v1.16 表达式/函数/颜色 token/params/图层/微件/动画覆盖；ThemeModel.parse 默认主题 + 5 个套件示例全部通过；近似项：fillGradientY 未做双轴合成、blur/glow/椭圆渐变/图片 hueRotate 近似、主题级 exit 不自动播、spring/lerp 指数缓动；未真机像素级验证。
- APK **3,059,896 B / SHA-256 `bd599675f4240b2352d64ae6137d749bddc2369c82c7364edcfc2260c973a9d3`**；15 组离线测试全过；**未实车验证**（车锁/哨兵 ON）：7 页界面、363 raw 实时、1004/1005 恢复、display 2 投屏、主题实机渲染。
## 2026-12-23 15:50 全屏仪表盘 1004/1005 恢复逻辑补全（0.8.0-rc.2 / v69）
- 车友确认：1004=仪表盘渲染内容避让、1005=仪表盘内容腾出位置；两者设置对应配置为 **1 启动、0 恢复**。
- 新增 `DashHandoff`：启动只发所选 event=1004|1005 **value=1**；新增按钮【恢复原仪表（1004=0 / 1005=0）】依次发 1004=0、1005=0 并逐项显示结果/耗时；【停止投屏并恢复原仪表】停止 Activity 后自动归零；仪表盘长按/返回退出（非 CarTool 接管时）由 `DashboardActivity.onDestroy` 自动发 0（一次）；主屏预览不触碰配置。
- 切换方式（1004↔1005）：先恢复旧方式 =0，成功后才启动新方式 =1；失败中止并提示。启动未成功不绑定投屏；恢复成功后需重新启动才能再投。
- `DashboardController.suppressAutoRestore` 防重复/提前显示成功；`restoreOnceAsync` 一次恢复。
- APK **3,069,412 B / SHA-256 `7b2e5ea86e221108fa8260f7d63ced5abf864a7480cb9658ee0067c3a7cd1258`**；dex 含 DashHandoff/恢复文案/无 EditText；clean 构建成功。**未实车验证**（车锁/哨兵 ON）：1004=1/1005=1 实际视觉、0 恢复、切换 0→1、退出长按归零需实车确认。
## 2026-12-23 17:10 氛围灯 16/24 色板 + 亮度 + 诊断提示；受限/校准说明（0.8.0-rc.3 / v70）
- 氛围灯卡片：新增 16色/24色常用色板下拉（RGB 近似，原厂色名/顺序待校准）、亮度 a 下拉(0/64/128/192/255)、关闭氛围灯按钮；返回加 [氛围灯诊断]（accepted≠肉眼生效；记录 status/ok/accepted/effectConfirmed + 车型/开关/亮度/主题模式）。
- 受限 3 项说明：前除霜/后除霜/后视镜加热由底座 CarCommands 标 restricted(enabled=false)，仅登记不写入，调用返回 1203；保留按钮演示保护逻辑。
- 信号中心说明：351 CAN + 12 WHEEL 全量只读展示供车友协助标定（不发送/无风险）；仅已验证动作做成按钮。
- APK **3,076,080 B / SHA-256 `729c34826a4b07d22c0a7e8440bf4d6c69a1c773a8c4c2ca4469ea4fb9c5c90c`**；dex 含 16色色板/24色色板/effectConfirmed/受限 3 项，无 EditText；未实车验证。

## 2026-12-25 rc.15–rc.24 摘要（离线/上机）
- rc.15：UI 放大第一版；rc.16：总览 DriveView 高度 252→300dp 修复自绘仪表裁切/摘要重叠。
- rc.17：Android 原生 `DashboardFx`（油门蓝白弧、80%橙红功率弧、速度线、回收雨滴、充电蓄水池+右→左雨滴）；rc.18：白天混合/配色修复（SRC_OVER + 深色）；rc.19：VSync 自调度/快照复用/减少粒子/动画加速；rc.20：转向闪烁 550→380ms。
- rc.21：让位模式切换（默认1005；1004 实验模式只发 native 1004=1/停止 1004=0）；远程验证 1004=1 注册+订阅 ACK 成功。
- rc.22：纯仪表模式（不发1004/1005，仅投 overlay）；实车证明无 1005 不可见。
- rc.23：默认主题故障灯（!圆灯+呼吸+文字）与状态灯（充电中/能量回收/刹车灯）；已装车投 1005。
- rc.24：灯层同步 full/full_clear/minimal_clear（离线构建未装车，3,125,039 B / `5cea2647…`）。
- 1004 实车视觉失败（单发/0→1 均无效），保留 1005；1004 模式仅调试。AEB/LKA 无可靠源不做假灯。

