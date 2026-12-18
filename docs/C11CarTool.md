# C11CarTool —— C11 车控、仪表与诊断工具

> 包名：`com.c11.cartool`　｜　定位：面向零跑 C11（2023 款 / Android 9 / API 28）的第三方车机控制工具　｜　源码位置：`apps/C11CarTool/`（独立 Git 仓库）

C11CarTool 是套件里最早、用户功能最完整的应用：以网格化仪表盘展示车辆信息，提供多通道车控、手机扫码测控、一键诊断与日志导出，也是 C11Suite 权限底座与其它应用能力的“需求来源”和早期验证场。

> **方向调整（2026-12-18，已确认）**：旧版 C11CarTool 的实现基本废除/仅作历史参考，不再继续在旧代码上扩展本地权限通道；新方向是**按规划完全重构为 C11Privilege 的官方参考客户端 + 底座能力演示/调试工作台**——只通过底座 HTTP API / ActiveLink 实现，权限与车辆总线能力统一由底座提供。本文档下面的旧功能/版本记录保留作为历史沿革参考；新版本的功能、里程碑与使用方式在重构落地后另行更新。

---

## 1. 立项背景与目标

- **背景**：C11 车机原生界面信息密度有限，车友希望在一块屏上看全车状态、直接操作常用车控、在电脑前用手机网页调试车辆；而车机多通道（Settings.Global、SOME/IP、广播、Binder）能力分散，需要一款统一前端工具。
- **目标**：
  1. 网格化、可自适应宽度的桌面，把车辆信息与车控做成统一小模块；
  2. 能读的读、能控的控、没有可靠通道的不放假按钮（三态显示：加载中/已获取/失败）；
  3. 手机扫码 Web 中控 + 一键诊断，降低车友反馈/调试门槛；
  4. 逐步把权限与底层通道收归 C11Privilege 底座，CarTool 专注 UI 与业务编排。

## 2. 发展历程

C11CarTool 采用独立 Git 仓库管理（位于 `apps/C11CarTool/`，父仓库 `.gitignore` 不收录，避免两套仓库混提交）；以下里程碑来自其 README 与提交记录：

| 阶段/版本 | 主要内容 |
|---|---|
| 早期 v0.3.x | 从基础车况/车控页面迭代到网格化桌面（v0.3.9 TileView 小模块体系、自适应换行） |
| v0.3.10 ~ v0.3.11 | logcat/settings 真机核对、档位多渠道、毛玻璃主题；修复命令/回读阻塞与滑块卡死；WebServer 鉴权/上限/超时加固；ADB 授权固化 |
| v0.3.16 | 辅助页 `feature-assist`：自动 ADB/Shizuku、多屏自启、限速解锁、转向灯 360（2s 防抖）、TTS、语音启停 |
| v0.3.17 | 修正信号映射：`1108=油门踏板位置`、`11166=车速`；新增转向灯等信号 |
| v0.3.18 ~ v0.3.19 | 音乐卡/方控对接（MediaHub、媒体卡、MediaButtonReceiver）；手势层、悬浮返回球等 UI 能力 |
| v0.3.20 ~ v0.3.22 | 视觉常量统一/触摸目标整改；ADB 授权自动确认（无障碍识别弹窗，默认关） |
| v0.3.23 ~ v0.3.24 | SOME/IP 实测闭环（1108/11166/3130/3131/1110 等），修复主线程网络 I/O 导致 UI 显示 `--` |
| v0.3.55 | 权限桥/logserver 触发与 leapmotor Binder 桥；独立包名 `com.c11.cartool` |
| 2026-12 至今 | **架构收口重构进行中**：新 UI、抛弃 3D 车模、车控/动态状态逐步改为走 C11Privilege 底座（`feat: 车控全面重构 - 新UI + 抛弃3D车模 + 走底座`）；部分能力仍保留本地 `DirectVehicleControl`/ADB/Shizuku 通道作为过渡 |

## 3. 功能特性

- **网格化桌面**：纵向滚动、小模块拼接，全屏/1/2/1/3 宽自适应；数值/步进/开关/动作四类统一小模块。
- **车辆信息**：电量、续航、电压、电流、功率、车速、档位、车外温度、胎压胎温、车门/舱盖、PM2.5、四路音量等。
- **车辆控制**：空调（温度/风量/AC/最大制冷/循环/除霜/模式）、车窗（四档/自定义开度）、童锁、后备箱、灯光、车门锁、哨兵开关等（按已标定通道提供，部分标注待真机确认）。
- **手机扫码测控**：App 启动后提供 Web 服务，同一 WiFi 下手机扫码即可看车况、操作车控、查看/复制日志。
- **一键诊断/日志导出**：采集 ADB/权限/端口/各通道自测与环境信息，便于反馈排障。
- **全车信号清单 / 全部车控页**：搜索、分组折叠、多通道并列标注；读不到明确失败，不编造数据。
- **辅助能力**（按需开启）：转向灯 360 弹窗、多屏自启、手势/悬浮球、音乐卡/方控转发、沉浸式夜间主题等。

### 3.1 数据与车控通道（当前认识）
- **Settings.Global / ADB shell**：空调座舱、童锁、车窗锁、哨兵等键可读写；`DirectVehicleControl` 在持有 `WRITE_SECURE_SETTINGS` 时本地直写，延迟约 5~20ms（权限来源为静默 ADB 自授权，详见 C11Privilege 文档）。
- **只读车辆数据**：Settings 22 项、logcat、SOME/IP（vsomeip）动态状态；优先底座统一接口。
- **广播**：`com.leapmotor.speech.tocarcontrol`/`toairconditioner` 等用于部分场景（如场景模式）；须逐项回读验证。
- **SOME/IP 发布**：用于部分车控（如驾驶模式、座椅加热通风等），走允许列表/风险分级，不开放任意 event/value。
- **未找到可靠通道的功能**（如某些座椅连续位置、第三方 App 容器化）：不提供假按钮，仅只读或标注不支持。

### 3.2 与底座的关系 / 当前迁移状态
- 目标架构：**CarTool 只做 UI/业务，权限与车辆总线统一走 C11Privilege**；`shared/C11Privilege/BaseClient.java` 是统一 HTTP 客户端示例。
- 现状：迁移仍在进行中；代码中同时存在旧的本地权限/DF/ADB/DirectVehicleControl 实现与新底座调用，旧 README/迁移方案中的待办包括：车控写改走底座固定接口、去除重复权限实现、统一 token/白名单。
- 安全边界：CarTool 是**辅助控制工具**，不是车辆安全系统；任何车控/驾驶相关操作必须驻车并自行承担风险，禁止在行车中调试或依赖其替代原车仪表/告警。

## 4. 如何使用

### 4.1 安装与运行
1. 在该独立仓库的 Releases 下载对应 `C11CarTool_v*_debug.apk`（或自行构建）；
2. 车机允许“未知来源”后安装；
3. 打开 App，按界面提示完成 ADB/权限引导（辅助功能/通知监听等按需开启）；
4. 主页即为仪表盘；点击 **扫码测控** 弹窗显示地址/二维码，手机连同一 WiFi 扫码打开 Web 中控；
5. **一键诊断** → 导出日志/报告用于反馈。

### 4.2 构建
工程为 Android Gradle（AGP 7.4.2），环境同套件：JDK 17、Gradle 7.6.4、Android SDK Platform 28、Build-Tools 30.0.3。
```bash
cd apps/C11CarTool
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
gradle assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk
```
- Windows 下可按仓库内 `build.sh`/`gradlew` 或直接 Gradle 构建；若本机 NDK/CMake 不完整可设置 `NO_NATIVE=1`（CarTool 的部分原生能力依赖预编译 jniLibs/本地环境；请以 `apps/C11CarTool/README.md` 与 `app/build.gradle` 为准）。
- 该目录为独立 Git 仓库，构建前请确认工作区状态；本套件根仓库不包含其版本历史。

### 4.3 通过底座读取数据（供新代码/示例参考）
新代码优先调用 `C11Privilege` 的 HTTP 接口（端口 8092），不要继续复制底层权限代码：
- 动态状态：`GET /api/state`（转向/车速/档位/方向盘/落锁）；Settings 22 项：`GET /api/state?source=settings`；
- 车辆静态信息：`GET /api/vehicle?get=vin`；
- 录像生命周期：`/api/record`；方控：`/api/wheel`；更新：`/api/update`；
- 主动事件推送：ActiveLink `/api/link/*`（见 [C11Privilege](C11Privilege.md) 与 [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md)）。

## 5. 示例代码
- [`shared/C11CarTool/CarToolBaseExample.java`](../shared/C11CarTool/CarToolBaseExample.java)：只读调用底座（健康检查、动态状态、VIN、方控状态）的最小 Java 示例；编译时与 `shared/C11Privilege/BaseClient.java` 一起编译。
- 通用底座客户端：[`shared/C11Privilege/BaseClient.java`](../shared/C11Privilege/BaseClient.java)
- 应用详细 README 与完整版本记录：`apps/C11CarTool/README.md`（独立仓库内）

## 6. 相关文档
- [C11Privilege.md](C11Privilege.md) —— 底座能力、ADB/Settings/动态状态、ActiveLink
- [reference/PROTOCOL.md](reference/PROTOCOL.md) —— HTTP 接口规范
- [CONTRIBUTING.md](../CONTRIBUTING.md) —— 贡献与反馈规范

> 免责声明：车控指令可能因车型、年款、系统版本不同而存在差异；本软件免费开源，因使用产生的一切后果由使用者自行承担。请勿在公共道路行车中调试或依赖本工具替代原车安全系统。
