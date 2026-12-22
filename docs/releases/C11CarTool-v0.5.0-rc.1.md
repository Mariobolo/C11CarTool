# C11CarTool v0.5.0-rc.1 · 发布候选（底座官方参考客户端 / 演示工作台 + H5 调试台入口）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.5.0-rc.1","versionCode":64,"rc":1} -->

> **发布候选（RC / prerelease）**，老签名（CN=Android Debug）不变；C11CarTool 是四套件中的官方参考客户端/演示程序：只调用 C11Privilege HTTP API / ActiveLink，不包含 root/DF/ADB/Shizuku/本地车控/悬浮窗/无障碍代码。

## 资产与校验

| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.5.0-rc.1.apk` | 48,183 B | `b6712e21c800f63fd7bfb6f25c5e0dd450f9c4d011bebff220cf3bfeb108c3e8` |
| `SHA256SUMS.txt`（本 Release 附 `SHA256SUMS-C11CarTool.txt`） | 93 B | `19bd234c6f673e44ce462d97ecad8c81e1c0eeb54b417db688103afeb0a600eb` |

- 包名 `com.c11.cartool`；versionName `0.5.0-rc.1`；**versionCode 64**（上一实测版 0.4.1-ref2 为 v63）。
- 权限：仅 `INTERNET` + `ACCESS_NETWORK_STATE`；无危险/特权权限。
- 安装：零跑车机新包可能报 -116，请用 `shellinstall.dex`（installReason=0x40）或 CarAdb 手机助手 v4.5 安装；普通 Android 可直装 APK。

## 本版能力（演示如何调用底座）

### 原生只读工作台
- 底座状态/token 状态（`/api/info`）、在线 pid/端点；
- 动态状态 `/api/state?source=live` 与 `/api/state`；`Settings.Global 22 项`只读；
- ACL 调用方列表（`/api/acl/list`）+ ActiveLink feed 状态；
- **新增车辆能力只读卡片**：`/api/vehicle`（自描述/当前 get 值 9 项）、`/api/car/catalog`（固定 6 条车控原语目录）、`/api/wheel`（方向盘服务状态）；
- ActiveLink 监视（注册/start、事件/遥测/反向调用只读显示，`signal.*` + `telemetry.vehicle`）；
- 仅展示只读信号，不发送车辆控制。

### 内置 H5 调试台入口（WebView）
- “打开 H5 调试台（WebView · 底座 /debug）”按钮 → `DebugWebActivity` 加载底座同源 `http://127.0.0.1:8092/debug`；
- 页面内：在线状态/channels（含 `c11d:true`）、只读快捷查看、任意 GET API 调试控制台（自动取当日 token）、`/api/exec` 命令执行（显示 channel/exit/durationMs，c11d 可用时优先、否则 pump）；
- 该页面由底座托管更新，CarTool 不直连 c11d/不持特权；测试脚本保留在 PC/CI，不塞进 CarTool Java。

### 与手机助手/底座配套
- 底座更新页左上角推荐 CarAdb 手机助手 v4.5 二维码；手机助手独立 Release `car-adb-assistant-v4.5`（`com.car.adb` v4.5），用于手机端安装/白名单/Dock 快捷功能。
- 更新中心识别：tag `c11cartool-v0.5.0-rc.1`，资产前缀 `C11CarTool-`；GitHub digest + `SHA256SUMS.txt`。

## 验证与边界
- **离线**：14 组 JVM 测试全过；CarTool 与底座 clean 构建成功；签名 debug cert `967db0db…` 与 `UpdateRegistry.DEBUG_CERT_SHA256` 一致。
- **实车（锁车前，v63/0.4.1-ref2 同一代码）**：通过 `shellinstall.dex(0x40)` 安装成功；启动后 uiautomator 验证“打开 H5 调试台”按钮并点击 → WebView 加载 `/debug`，读到 `C11Privilege · 调试台`、在线/pid/channels/token/API 控制台/`/api/exec` 卡片；日志确认 `/api/vehicle`、`/api/car/catalog`、`/api/wheel` 调用 OK（1–10ms）。
- 本 RC 为同一代码的版本号 bump（v64）；**锁车后未重新远程安装**（车已锁，哨兵 ON）。RC 未改变任何功能/Layout。
- 已知边界：原生页面目前为只读演示（动作/车控写在底座固定/通用 HTTP 接口，需另行按风险接入与确认）；CarTool 启动时刷新全部会等待底座 `/api/state` 慢采样，界面有“刷新中”；调试台 `/debug` 含 exec 表单，仅可信本机环境。
