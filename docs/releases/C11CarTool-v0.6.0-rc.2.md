# C11CarTool v0.6.0-rc.2 · 发布候选（全接口可视化演示工作台）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.6.0-rc.2","versionCode":65,"rc":2} -->

> **发布候选（RC / prerelease）**，老 debug 签名（CN=Android Debug，证书 SHA-256 `967db0db…`）不变。C11CarTool 是四套件中的官方参考客户端 / 演示程序：**只调用 C11Privilege HTTP API / ActiveLink**，不含 root/DF/ADB/Shizuku/悬浮窗/无障碍/本地车控代码；权限仅 `INTERNET` + `ACCESS_NETWORK_STATE`。

## 资产与校验

| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.6.0-rc.2.apk` | 115,146 B | `0b3ee170dacf197c65a3330229f7752230cf6834f8471e16bec4ee82e3bfb318` |
| `SHA256SUMS.txt` | 93 B | `28295855ecc5eca46a13534a43ce0f1bdef3a627abd57e64b9841ce5fd512fc0` |

- 包名 `com.c11.cartool`；versionName `0.6.0-rc.2`；**versionCode 65**（上一版 0.5.0-rc.1 为 v64）。
- 更新中心识别：tag `c11cartool-v0.6.0-rc.2`，资产前缀 `C11CarTool-`；GitHub digest + `SHA256SUMS.txt`。
- 安装：零跑车机新包可能报 -116，请用 `shellinstall.dex(installReason=0x40)` 或 CarAdb 手机助手 v4.5；普通 Android 可直装。

## 本版：完整用例演示程序 + 可视化重构

### 界面设计（参考开源规范/项目；离线自绘、零第三方依赖）
- **Material 3**：Navigation Rail 左侧 8 页导航、Card 卡片层级、Badge/状态 pill、语义色。
- **shadcn/ui + Tailwind 深色配色**：slate/zinc 背景 + sky/emerald/amber/rose/violet 语义强调色、圆角边框、等宽输出。
- **Grafana / Home Assistant**：底座概览仪表盘、连接/通道状态、分组卡片。
- **Postman / Insomnia / Swagger UI**：底部常驻“请求与响应控制台”——显示 GET 路径、耗时、成功/失败状态、格式化 JSON、复制响应。

### 8 个页面与覆盖接口
1. **总览**：`/api/info` 实时概览（pid/port/linkFeedPort/token/channels）、快捷导航、全接口能力地图、安全边界；入口：H5 调试台、手机助手、`/api/update`。
2. **车辆状态（只读）**：`/api/state`（live / refresh / settings / what=turn|speed|gear|steering）；`/api/vehicle` 自描述 + 9 个 get（vin/model/location/address/audio/hwaudio/vmoslist/logenable/ktvplaying）；`/api/car/catalog`；`/api/wheel`；`/api/record`、`/api/acl/status|list`、`/api/link/status`、`/api/link/feed?op=status`、`/api/fuse`、`/api/boot-adb?op=status`。
3. **动作 / 车控（全部确认）**：`/api/car/control`（ac.power on/off、ac.fan 1–7、ac.temperature driver/passenger 16–32、ac.circulation out/in、ac.defrost front/rear 受限预期 1203、mirror.heat 受限预期 1203）；`/api/state?light=r,g,b,a`（含暖白/冰蓝/关闭预设）；`/api/vehicle?set=location|address&value=`、`?op=logopen|logclose|ktvopen|ktvclose`；`/api/wheel` mode/target/key/action/test/clear（launch/media/publish/exec 示例）。
4. **通用通道**：`/api/someip` native=1 发布、普通发布（service/event/value/count/targets）、自定义采样（s_svc/s_inst/s_group/s_event/seconds）、collect/wheel/raw/face 预设、daemon start/stop/status/snapshot/tail；`/api/leap-bridge` 服务列表、sync、svc/desc/code/args transact；`/api/exec` 命令执行 + 快捷命令（显示 channel/exit/timeout）。
5. **ActiveLink**：`/api/link/status`、`/api/link/feed?op=status`；原生 `ActiveLinkClient` 开始/停止监视：`register` + `stream(SSE)` + `unregister`、`signal.*` 边沿、`telemetry.vehicle` 持续遥测（可自定义 pattern/fields）、`onTurn` 回调示例；`reply` 说明。
6. **录像 DVR**：`/api/record` 用量+片段、`canrecord=1`、`clean=1`、`dir=`、`high=/low=`、`mark=&keep=0|1`、`del=&force=1`（清理/删除均强确认；C11Dvr 0.1.0 仍为开发预览，不在本次发布范围）。
7. **系统 / 诊断**：`/api/grant`；`/api/adb-tn` status/connect/disconnect/exec；`/api/boot-adb` status/enable/disable/run；`/api/logserver` close/open（c11d 运行时 1630 保护）；`/api/fuse` + reset；`/api/df-probe`、`/api/df-run`；`/api/acl/status|list|set|remove|mode|clear?observed=1`。全部运维/高危操作弹确认。
8. **更新 / 调试**：`/api/update`；打开 H5 `/debug` WebView 调试台；打开底座 App；CarAdb 手机助手 v4.5 二维码/Release 下载；完整接口覆盖索引与关于。

### 公共交互
- 顶部：底座在线状态（绿色/红色 pill）、pid/port、token 掩码、复制 token、刷新。
- 底部常驻控制台：每次点击按钮显示 `GET 路径`、耗时、返回 JSON（自动 pretty-print）、复制响应/清空；失败/无响应给出明确提示。
- 所有写/执行/运维操作先弹 AlertDialog 确认，并显示请求路径；错误响应（如 1203/1630/1631/1602/401）原样展示便于学习。

## 验证与边界
- **离线**：clean `assembleDebug` 成功（14s）；APK badging `com.c11.cartool` v65/0.6.0-rc.2；APK 含 QR 资产与全部关键路径字符串（`/api/car/control`、`/api/leap-bridge`、`/api/acl/set`、`UiKit`）；14 组离线 JVM 测试此前全过（UI 变更不影响）。
- **未实车安装验证**：车已锁、哨兵 ON；本 RC 构建完成后未进行远程安装/点击回归；上一版 v63 的底座/接口调用路径已验证。**首次装车请重点检查**：各页按钮/输入框渲染、AlertDialog 确认、`/api/exec`、ActiveLink 开始/停止、二维码图片、滚动手势。
- 已知限制：
  - `/api/link/reply` 需反向 invoke 事件触发，仅做协议说明未做可点触发；
  - `/api/update` 仅检查，不在此 App 内下载安装（用底座更新中心 / 手机助手）；
  - 底座接口若因权限/驻车状态返回失败（1203/1204/1602 等），控制台原样展示；
  - 本页面所有写操作为演示/研究用途，车控/提权风险自担。
