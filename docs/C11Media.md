# C11Media —— 方控、媒体与通知监听

> 包名：`com.c11.media`　｜　当前开发版：`1.0.0`（`app/build.gradle`，开发中）　｜　源码：`apps/C11Media/`

C11Media 是套件里负责方向盘按键接管、媒体播放/信息展示与通知监听的应用。它由早期“C11 方控增强”去 Shizuku 化后逐步迁移而来，目标是把方控/媒体能力做成独立 App，并通过 C11Privilege 底座获取执行通道与车辆状态/事件。

---

## 1. 立项背景与目标

- **背景**：原版方控增强（`C11方控增强-v1.8.apk` / `com.c11.wheelbridge`）依赖 Shizuku 等第三方授权框架；同时车机原厂媒体控制链路复杂（方向盘物理键→WHEEL/CAN 媒体事件→车控/媒体广播→各播放器），车友希望由自己的工具统一接管部分按键并提供悬浮歌词/媒体信息。
- **目标**：
  1. 去 Shizuku 化：执行通道统一改走自研 C11Privilege 底座；
  2. 独立包名 `com.c11.media`，独立部署，不与其他应用冲突；
  3. 支持方控按键接管/映射（媒体播放暂停、切歌、启动播放器等）、媒体通知监听与悬浮歌词/信息；
  4. 后续对接底座真实 WHEEL/媒体事件与 ActiveLink 主动推送。

## 2. 发展历程

| 时间/阶段 | 里程碑 | 说明 |
|---|---|---|
| 2026-12-11 起 | 骨架与迁移 | 新建独立 Gradle 工程、独立包名 `com.c11.media`；从旧 APK 检出核心类（`NLService`、`MediaOverlay`、`BridgeService`、`PlayerStarter`、`PlayerList`、`AudioInfo` 等） |
| 去 Shizuku 化 | 自研 `Shell` 通道 | 删除 Shizuku 依赖与权限；`Shell.java` 改为通过 C11Privilege HTTP（`/api/exec`）执行命令，底座不可用时退化为本地 shell；执行命令覆盖原版所需 `pm list packages -U`、`pm grant`、`input keyevent 85/87/88` 等 |
| 当前（2026-12-18） | 功能代码就位、真实事件源待接 | 现有 17 个 Java 类与资源（含 `WheelBinding`、`WheelControlActivity`、`BootGuard`/`BootReceiver`、悬浮窗/通知监听服务、播放器列表等）；**真实 WHEEL 4353/20737/18176 与 CAN 媒体键 45102/45103/45108 的事件源尚未在底座统一接入/去重**；无独立 Release，仍属开发/上机验证阶段 |

## 3. 功能与当前状态

### 3.1 已具备代码/模块
- **方控接管**：`BridgeService`、`WheelBinding`、`WheelControlActivity`、`MainActivity`；媒体键映射与动作（播放/暂停/切歌/启动播放器等），并保留原版接口/兼容命名。
- **通知监听与媒体信息**：`NLService`（NotificationListenerService）读取当前媒体 TITLE/封面/播放器；`MediaOverlay`（悬浮窗）展示媒体/歌词信息。
- **播放器管理**：`PlayerList`、`PlayerStarter`、`AudioInfo`、`Prefs` 等。
- **底座执行通道**：`Shell.java` 走底座 HTTP `/api/exec`（原 Shizuku 替换为自研通道）。**注意**：底座端仅接受当前每日 token（来自 `/api/info` 的 `auth.token` 或 `C11Privilege/files/priv.token`），历史 `c11debug` 常量已不被接受；旧客户端若仍硬编码 `c11debug` 需改用 `BaseClient` 每日 token 读取/刷新逻辑（见 `docs/reference/PROTOCOL.md` §2.1）。
- **厂商回调封装**：`systemsdk/` 下 `ISystemSDK`、`ICarStatusCallback`、`OnCarStatusCallback` 等接口封装。
- **辅助**：`BootGuard`/`BootReceiver`、UI/资源文件等。

### 3.2 当前重要边界/待办
- **真实事件源**：底座目前 `/api/wheel` 支持 12 键映射与 `?test=` 调试，但真实 WHEEL（服务 4353/20737/18176）与 CAN 媒体键（45102/45103/45108）订阅、上机按键抓取、统一 canonical 动作与去重仍在后续阶段（按计划先在底座事件总线统一，C11Media 消费统一动作/事件，不自行重复监听）。
- **事件/控制通道**：旧研究中系统媒体广播 `car.hmi.music.BROADCAST`、`METER.CTRL`、`onWheelMusicCallback` 等存在场景限制/未完全启用；不要假设任一路径全场景有效，待实车按键对比后定主备。ActiveLink v1 已提供通用主动推送框架，可为后续方控/媒体事件标准化提供通道。
- **权限/授权**：通知监听、悬浮窗、`WRITE_SECURE_SETTINGS` 等需要在车机上完成用户授权或通过底座静默 ADB 通道自授权；当前先手动/开发配置为主。
- **发布状态**：当前开发版 `1.0.0`，尚无独立正式 Release；上机前需完整验证按键/播放器/通知监听兼容性。

## 4. 如何使用

### 4.1 构建
环境同套件：JDK 17、Gradle 7.6.4、Android SDK Platform 28、Build-Tools 30.0.3。
```bash
cd apps/C11Media
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
gradle assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

### 4.2 安装与配置（开发阶段）
1. 安装 APK（`adb install -r ...`），并确保 C11Privilege 底座运行（8092）；
2. 在系统设置中按提示开启通知监听（`NLService`）、悬浮窗（若使用 `MediaOverlay`）等所需权限；
3. 打开 `MainActivity`/方控控制界面选择播放器、配置按键；
4. 车辆方控功能请在驻车环境测试；驾驶过程中切勿操作界面或依赖第三方接管替代原车按键/安全提示；
5. 方控状态/映射/调试可通过底座 `/api/wheel` 查看/配置（见 `reference/PROTOCOL.md` 与 `shared/C11Media/MediaWheelExample.java`）。

### 4.3 与底座的关系
- 当前 `Shell.java` 通过 `http://127.0.0.1:8092/api/exec` 转发，不再依赖 Shizuku；
- 后续方控真实事件由底座统一订阅并归一化，C11Media 应消费底座事件/ActiveLink 或统一方控动作，而不是各自订阅 SOME/IP；
- 控制/发布类动作必须经过底座白名单/风险分级；不得开放任意 event/value。

## 5. 示例代码
- [`shared/C11Media/MediaWheelExample.java`](../shared/C11Media/MediaWheelExample.java)：通过底座 `/api/wheel` 查看方控状态与配置映射的最小 Java 示例（默认只读；配置类调用在注释中按需启用；依赖 `shared/C11Privilege/BaseClient.java`）。
- 通用底座客户端：[`shared/C11Privilege/BaseClient.java`](../shared/C11Privilege/BaseClient.java)
- ActiveLink 主动接口客户端（后续事件订阅可用）：[`shared/C11Privilege/ActiveLinkClient.java`](../shared/C11Privilege/ActiveLinkClient.java)

## 6. 相关文档
- [C11Privilege.md](C11Privilege.md) —— 底座执行通道、方控接口、ActiveLink 主动接口
- [reference/PROTOCOL.md](reference/PROTOCOL.md) —— `/api/wheel`、`/api/exec` 等接口
- [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md) —— 后续方控/媒体事件推送标准

> 风险提示：方控接管、媒体键映射、通知监听/悬浮窗涉及系统权限与第三方应用兼容性，不同车机/固件/播放器可能表现不同；测试请驻车进行，使用风险自担。
