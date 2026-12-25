# C11Suite —— 零跑 C11 车机应用套件

> 适用车型：2023 款零跑 C11（`msmnile_gvmq` / Android 9 / API 28）
> 当前状态：**开发/实验阶段**（底座已有实验版 Release；其余应用持续迭代中）

C11Suite 是一套解耦的车机应用套件：**一个权限/整车总线底座 + 三个功能应用**，各自独立部署、独立崩溃、独立演进。底座统一承担跨域权限、只读整车信号订阅、事件分发与部分车控通道，功能应用只通过本机 HTTP 调用它。

---

## 项目组成

| 应用 | 包名 | 定位 | 文档 | 示例代码 |
|---|---|---|---|---|
| **C11Privilege** | `com.c11.privilege` | 权限与整车总线接口底座（HTTP :8092）：动态状态、SOME/IP、方控、录像生命周期、ActiveLink 主动接口、更新中心、固定车控目录（2026-12-18 上机受控验证，v0.1.5-exp.6） | [docs/C11Privilege.md](docs/C11Privilege.md) | [shared/C11Privilege/](shared/C11Privilege/) |
| **C11CarTool** | `com.c11.cartool` | **C11Privilege 官方参考客户端 / 底座能力演示工作台**（0.4.0-ref1 重构版，仅调底座 API/ActiveLink；旧版已归档；**2026-12-20 已作为第四 App 并入本主仓 `apps/C11CarTool/`**，统一版本/构建/发布） | [docs/C11CarTool.md](docs/C11CarTool.md) | [shared/C11CarTool/](shared/C11CarTool/) |
| **C11Dvr** | `com.c11.dvr` | 多路行车记录 / 哨兵 / 环视（取帧、零拷贝编码、落盘与配额，开发中） | [docs/C11Dvr.md](docs/C11Dvr.md) | [shared/C11Dvr/](shared/C11Dvr/) |
| **C11Media** | `com.c11.media` | 方控 / 媒体 / 通知监听与悬浮信息（去 Shizuku 化，开发中） | [docs/C11Media.md](docs/C11Media.md) | [shared/C11Media/](shared/C11Media/) |

### 设计原则
1. **权限与功能隔离**：权限逻辑只在 `C11Privilege`，功能应用通过 HTTP 消费能力，不各自复制提权代码。
2. **单一职责**：每个应用只做自己的一件事。
3. **独立部署**：任一应用独立安装、独立运行、独立演进。
4. **事件优先、只读优先**：整车数据以只读订阅/事件推送为主；控车类写入必须白名单与风险分级，禁止任意 SOME/IP event/value。
5. **诚实数据**：未确认来源/未标定的能力不编造数据、不放“假按钮”；状态明确区分成功/失败/不可用。

---

## 目录结构

```text
C11Suite/
├── apps/                          # 四个主程序（大件）
│   ├── C11Privilege/              # 权限底座（Android Gradle 工程）
│   ├── C11CarTool/                # 官方参考客户端/工作台（已并入主仓，统一构建）
│   ├── C11Dvr/                    # 行车记录/哨兵/环视
│   └── C11Media/                  # 方控/媒体
├── docs/                          # 公开文档
│   ├── C11Privilege.md            # 立项与发展历程 + 如何使用
│   ├── C11CarTool.md
│   ├── C11Dvr.md
│   ├── C11Media.md
│   └── reference/                 # 深入参考：接口协议、ActiveLink 规范、固定车控、构建环境、SOME/IP 信号表
├── shared/                        # 各应用的示例代码（与 apps 同名分目录）
│   ├── C11Privilege/              # BaseClient.java、ActiveLinkClient.java
│   ├── C11CarTool/                # CarToolBaseExample.java
│   ├── C11Dvr/                    # DvrBaseExample.java
│   └── C11Media/                  # MediaWheelExample.java
├── tools/                         # 预留工具目录
├── README.md                      # 本文件：项目介绍、功能、构建与使用总览
└── CONTRIBUTING.md                # 参与贡献与隐私脱敏规范
```

> `_private/`、`_archive/` 为维护者本地内部资料/历史备份，已在 `.gitignore` 中排除，不属于公开仓库内容。  
> 四件套为 **C11Privilege（底座，中心）+ C11Dvr + C11Media + C11CarTool（只读参考客户端/附加开发）**；自 2026-12-20 起四个 App 均在主仓 `apps/` 下统一管理，CarTool 旧独立仓历史已归档到维护者私有 bundle，不再使用共享同名远端。  
> **开源边界（2026-12-20 负责人确认）**：本仓库公开是本意；仅用于个人/授权车辆研究，仍禁止把真实 token、私钥、个人数据和未脱敏实车日志提交到仓库。

---

## 主要功能

### C11Privilege（底座）
- 统一 HTTP API（`127.0.0.1:8092`）：`/api/info`、`/api/state`（Settings 22 项 / vsomeip 只读缓存/ActiveLink live；`?light=` 氛围灯动作）、`/api/vehicle`（get + set/op SDK 动作）、`/api/wheel`（mode/forward/custom + launch/media/publish/exec 通用动作）、`/api/someip`（通用 SOME/IP 发布/采样/常驻）、`/api/leap-bridge`（通用 Binder sync/transact）、`/api/record`、`/api/exec`、`/api/adb-tn`、`/api/grant`、`/api/update`、`/api/boot-adb`、`/api/link/*`。**2026-12-21 负责人决定恢复通用底层写通道**（此前 2026-12-20 为安全临时下线；现仍强制 token + ACL + 审计，Host/Origin 回环校验保留）；高熵鉴权改造与 `/api/exec` 管理员化仍搁置；
- **固定车控 API（2026-12-18 已上机受控验证，随 `v0.1.5-exp.6` 发布；CarTool `0.4.0-ref1` 尚未接入仍只读）**：`/api/car/catalog`（只读目录，仍需当前每日 token）与 `/api/car/control`（仅 GET）；6 条固定 `Settings.Global` 单键命令，4 条舒适项按契约尝试写入、2 条受限仅登记并返回 1203（不读写），严格回读验证与审计，无多通道/回退/自动连锁；`verified` 仅回读一致，不代表实际执行器生效。纯 JVM fake gate 自测 3201 项通过；车机实测覆盖 token 鉴权、目录、参数/方法/受限/无权限错误码与 4 条幂等写入回读；详见 [docs/reference/CAR_CONTROL.md](docs/reference/CAR_CONTROL.md)；
- **ActiveLink v1 主动接口**：`/api/link/register|stream|unregister|reply|status`，注册租约（60s TTL / 15s 续租 / 提前 10s 提醒 / 5s 断线宽限）、SSE 推送事件与持续遥测、反向调用注册回调；支持应用只加“注册 + 消息处理”即可接入。**2026-12-19 工作树（未提交/未发布/未上机，对旧客户端兼容）**：多应用一对多分发增强——事件一次序列化多订阅共享、遥测模板复用、默认 64 会话/256 队列、128 条离散事件短窗重放（`lastSeq`/`Last-Event-ID`、`epoch`、`hello.signals`、`overflow`/`replay_gap`）、客户端自动续传；详见 [docs/reference/ACTIVELINK_V1.md](docs/reference/ACTIVELINK_V1.md)；
- **开机快速 ADB 第一版（2026-12-19，随 `v0.1.6-exp.8` 实验版发布；部分实车验证）**：每次 `BOOT_COMPLETED` 由 `BootAdbReceiver` 拉起前台底座并执行 `BootAdbManager`——复用内置 `assets/dfx`/`DfExecutor` DF 快速提权、厂商 `system_sdk_service`、`syncLog` 触发，脚本 `setprop persist.sys.leap.wifiadb 1`；就绪轮询（不用旧 90s 一次性熔断、不走慢 pump 的 1.8s+9s 固定 sleep），有界重试，默认启用可用 `/api/boot-adb?op=disable` 关闭；实车手动 `force=1` 全链路成功（8.803s，root `uid=0/leapmotor`），真实重启后接收器/worker 实跑；**开机 0→1 冷启动尚未隔离验证**，默认开启会启用 adbd 5555，请评估安全风险；详见 [docs/reference/BOOT_ADB.md](docs/reference/BOOT_ADB.md)；
- 动态状态已打通 CAN SOME/IP（vsomeip 本地订阅）；当前仍在把常驻 daemon 与事件桥纳入标准启停/缓存流程；
- 更新中心：GitHub + Gitee 双源检查、下载校验、用户确认安装；
- 最新已发布实验版 Release：`c11privilege-v0.1.6-exp.8`（2026-12-19，versionCode 7：开机快速 ADB 第一版 + 多应用一对多分发增强 + 继承 exp.7 离线加固；部分实车验证，详见 [docs/C11Privilege.md](docs/C11Privilege.md) 与本机发布记录）。exp.7 为 P0 离线加固；exp.6 为固定车控受控原语 + ACL v0/token 收口 + `/api/grant` 真实 ADB 通道 + 遥测派生量；exp.5 为 leap_link 常驻自动启停 + `/api/state` 实时快照 + WHEEL 原始订阅。

### C11CarTool
- **0.4.0-ref1 重构版**：只调用底座 HTTP API/ActiveLink 的官方参考客户端/工作台——底座状态、动态状态/live 快照、Settings 22、ACL 列表、feed 状态、ActiveLink 实时事件/遥测监视；仅普通网络权限，无 root/DF/ADB/Shizuku/本地车控代码。旧版功能已基本废除并归档在本地备份标签，后续按底座固定控制 API 再逐步演示安全车控。详见 [docs/C11CarTool.md](docs/C11CarTool.md)。

### C11Dvr
- 多路取帧/编码/安全落盘、配额与水位清理、断电保护；D1 零拷贝优化已落地（历史上机记录四路 CPU 约 81–97% → 约 25–27%）；断流恢复/烤机/SAF 与哨兵状态机仍在开发中。详见 [docs/C11Dvr.md](docs/C11Dvr.md)。

### C11Media
- 方控接管、媒体通知监听/悬浮信息、播放器管理；已去 Shizuku 化，执行通道改走底座；真实 WHEEL/CAN 媒体键事件源待底座统一接入。详见 [docs/C11Media.md](docs/C11Media.md)。

> 第三方车友分享的仪表盘/修改版地图等仅作私下研究，不属于本项目代码/发布内容，不在仓库内集成或分发。

---

## 快速开始（克隆后如何编译）

### 环境要求
- **JDK 17**
- **Gradle 7.6.4**（AGP 7.4.2）
- **Android SDK Platform 28**（`compileSdk 28` / `minSdk 28` / `targetSdk 28`）
- **Android SDK Build-Tools 30.0.3**（可按本机环境调整，但需与 Gradle 配置兼容）
- 建议 Linux/macOS 或 Windows + Git Bash；原生模块编译需要匹配的 NDK/CMake（部分工程可用 `NO_NATIVE=1` 跳过本机原生构建，使用仓库内预编译资产/`jniLibs`）。

### 通用构建步骤
```bash
git clone <本仓库地址> C11Suite
cd C11Suite

# 1) 指定工具环境（按本机路径修改）
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
export PATH="$JAVA_HOME/bin:$PATH"

# 2) 如项目缺少 local.properties，可自行生成（Windows 路径用反斜杠或转义）
# sdk.dir=/path/to/Android/Sdk

# 3) 构建底座（已验证离线可构建；原生资产随仓库提交，无需本机编 NDK）
cd apps/C11Privilege
NO_NATIVE=1 gradle clean assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

> **构建提示（2026-12-21 实测）**：改动 Java 源码后若只跑增量 `assembleDebug`，Gradle 可能报告 `packageDebug` 已执行但产物仍是旧 APK（dex 中查不到新符号）。请使用 **`clean assembleDebug`** 取得真实新包，并以文件大小/SHA-256 与 dex 符号核对产物。

其它应用：
```bash
# C11Dvr（含原生相机依赖/预编译 jniLibs；开发中，按本机原生环境构建）
cd apps/C11Dvr
gradle assembleDebug --offline

# C11Media（当前开发版，纯 Java/资源为主）
cd apps/C11Media
gradle assembleDebug --offline

# C11CarTool（已并入主仓，统一构建）：
cd apps/C11CarTool
gradle assembleDebug --offline
```
- `local.properties`、`build/`、`*.apk` 等不入库；`gradlew` 如不可用可直接使用系统 `gradle` 或按各应用 `build.sh`。
- **C11Privilege 构建注意事项**：
  - 必需原生载荷已随仓库提交（`assets/dfx`、`assets/pubinit`、`assets/someip/vsomeip_sub`、`assets/someip/c11sub`），因此不需要本机重新编译它们；
  - 更新中心固定校验底座 **debug 签名证书**；如果要使用官方更新链路，请保持相同签名 keystore，或修改 `UpdateRegistry.expectedCert` 并发布自己的 Release；
  - 更完整的工具版本、资产清单、FAQ 见 [docs/reference/BUILD_ENVIRONMENT.md](docs/reference/BUILD_ENVIRONMENT.md)。
- **C11Dvr/C11Media/C11CarTool 当前处于开发迭代阶段**：如遇 Gradle 配置/原生库/签名相关差异，请以各应用目录内 `build.gradle`、`README.md` 及实际 Release 说明为准。

### 安装
```bash
adb install -r apps/C11Privilege/app/build/outputs/apk/debug/app-debug.apk
# 需要时手动启动底座 Activity
adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity
```
其余应用同样 `adb install -r <apk>`；安装后按各应用文档完成权限/辅助功能/通知监听等配置。

---

## 文档与示例代码

### 四篇应用文档（`docs/`）
- [C11Privilege.md](docs/C11Privilege.md)：底座立项/发展历程、能力边界、构建与调用、ActiveLink 接入；
- [C11CarTool.md](docs/C11CarTool.md)：重构版官方参考客户端/工作台的功能、构建、使用、底座接口与旧版归档历史；
- [C11Dvr.md](docs/C11Dvr.md)：多路录像/零拷贝/存储红线/哨兵现状与使用；
- [C11Media.md](docs/C11Media.md)：方控/媒体/去 Shizuku 化与当前接入状态。

### 深入参考（`docs/reference/`）
- [PROTOCOL.md](docs/reference/PROTOCOL.md) —— HTTP API 协议总表（`/api/*`、错误码、示例）
- [SIGNALS_AND_CAR_CONTROL_USAGE.md](docs/reference/SIGNALS_AND_CAR_CONTROL_USAGE.md) —— 351 条信号/翻译字典怎么查、当前实际可读路径、6 条固定车控使用与红线（2026-12-21）；接口能力清单单一事实来源为 [`shared/capabilities/c11_capabilities.json`](shared/capabilities/c11_capabilities.json)，底座前端 `MainActivity` 读取同一文件渲染
- [ACTIVELINK_V1.md](docs/reference/ACTIVELINK_V1.md) —— ActiveLink v1 主动接口规范（注册/租约/SSE/遥测/invoke）
- [BASE_CAPABILITY_TABLE.md](docs/reference/BASE_CAPABILITY_TABLE.md) —— 底座能力清单（车友分享版：全部只读信息/控制/实验接口与当前边界，2026-12-18）
- [ACL.md](docs/reference/ACL.md) —— 调用方能力观察与可配置允许列表（ACL v0：默认 observe 全放行仅记录；enforce 仅拦显式 deny；弹窗授权留正式版）
- [BUILD_ENVIRONMENT.md](docs/reference/BUILD_ENVIRONMENT.md) —— 编译环境、预编译资产清单、签名与构建 FAQ
- [SOMEIP_SIGNALS.md](docs/reference/SOMEIP_SIGNALS.md)、[SOMEIP_SIGNALS_351.csv](docs/reference/SOMEIP_SIGNALS_351.csv)、[SOMEIP_SIGNALS_351.json](docs/reference/SOMEIP_SIGNALS_351.json)、[SOMEIP_SERVICES.json](docs/reference/SOMEIP_SERVICES.json)、[SOMEIP_DATA_FORMAT.md](docs/reference/SOMEIP_DATA_FORMAT.md) —— SOME/IP 服务/信号与数据格式参考

### 示例代码（`shared/`，与 `apps/` 同名分目录）
- `shared/C11Privilege/BaseClient.java` —— 底座统一客户端（纯 Java，`com.c11.base`；其它示例也复用它）
- `shared/C11Privilege/ActiveLinkClient.java` —— ActiveLink v1 最小客户端（自动注册/续租/SSE 重连/回调）
- `shared/C11CarTool/CarToolBaseExample.java` —— CarTool 通过底座读取状态/车辆信息的只读示例
- `shared/C11Dvr/DvrBaseExample.java` —— DVR 录像生命周期接口只读示例
- `shared/C11Media/MediaWheelExample.java` —— Media 使用 `/api/wheel` 的示例（默认只读）

示例均为纯 Java 源文件，可直接随工程编译或用 JDK 17 独立编译；具体命令见各文件头部注释。文档中会明确指向对应 `shared/<应用>/` 文件。

---

## 参与贡献

欢迎提交 Bug 报告、改进建议或代码：
- 先读 [CONTRIBUTING.md](CONTRIBUTING.md)（贡献流程、代码规范、隐私脱敏要求）；
- 提 Issue 请附脱敏日志、设备信息、复现步骤；
- 提 PR 建议基于主分支、小步修改、一个 PR 做一件事；改接口/行为请同步更新对应 `docs/<应用>.md` 与示例。

### 隐私与脱敏（重要）
提交内容不要包含：真实姓名/邮箱/车牌/VIN/设备序列号/GPS 位置；账号、token、密钥、私有服务器/内网地址；未脱敏的原始车机日志或第三方应用私有数据。详见 [CONTRIBUTING.md](CONTRIBUTING.md)。

> **例外（2026-12-21 说明）**：SOME/IP 协议栈所必需的车内组播/DDS 常量（`192.168.1.x`、`224.224.244.245` 等，见 `apps/C11Privilege/.../someip/SdSubscriber.java`、`SomeIpPublisher.java` 与 `docs/reference/SOMEIP_SIGNALS.md`）属于**协议默认值、非凭据亦非私有服务器地址**，已随公开文档发布，不在此隐私禁令范围内；除此之外的内网 IP、私有域名、账号与凭据仍禁止提交。

---

## 许可与声明

- 许可（2026-12-21）：自有源码与文档采用 **MITNC License（MIT + 反 Claude/Anthropic AI 限制）**，见 [LICENSE](LICENSE)。这是带附加限制的修改版 MIT，**不是标准 MIT、非 OSI 认可的开源许可**（SPDX：`LicenseRef-MITNC`）。
- **闭源二进制不在 MITNC 授权范围内**（2026-12-21 决定：二进制源码保密，但二进制文件随公开仓库一并分发，保证车友同步代码后可一次性编译出成品；分发仅为构建便利，不构成开源授权或源码披露）：`assets/dfx`、`pubinit`、`assets/someip/c11sub|leap_link|vsomeip_sub`、`apps/C11Dvr/app/src/main/jniLibs/arm64-v8a/*.so`、历史构建产物/APK、GhostLock/UAR 二进制等保持闭源/各自权利人所有；详见 [NOTICE](NOTICE)。第三方组件适用其自身许可。
- 本项目为第三方技术研究与个人车机测试工具，与车辆厂商无隶属关系；**车控指令可能因车型、年款、固件版本不同而存在差异**，使用风险由使用者自行承担。
- 所有车辆相关测试请在驻车/台架/有人在场条件下进行；行车中请勿调试或依赖本工具替代原车仪表、告警与安全系统。
- 第三方车友分享的修改版地图、仪表工具等仅私下研究，不随本项目发布或分发。

---

## 手机助手（CarAdb 车机助手）

- 手机端配套成品 **CarAdb 车机助手 v4.5** 已发布到 GitHub Release：`car-adb-assistant-v4.5`（21,670,447 B，SHA-256 `68C109381C9012D607D2BDD0031CBC7A37D4BB6005C5236F3FA83F5BBAD32296`）
- 下载/二维码/说明：[docs/PHONE_ASSISTANT.md](docs/PHONE_ASSISTANT.md)
- 底座 App “更新中心”左上角已内置推荐卡片 + 二维码（与上述 Release 直连一致）。
## 2026-12-22 发布候选（发布通道）

- **C11Privilege v0.9.0-rc.1**（底座，v8，debug 老签名）：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.1>
  - 说明：[docs/releases/C11Privilege-v0.9.0-rc.1.md](docs/releases/C11Privilege-v0.9.0-rc.1.md)
- **C11CarTool v0.5.0-rc.1**（参考客户端/演示工作台，v64）：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.5.0-rc.1>
  - 说明：[docs/releases/C11CarTool-v0.5.0-rc.1.md](docs/releases/C11CarTool-v0.5.0-rc.1.md)
- **CarAdb 手机助手 v4.5**（手机端成品，已发布）：<https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.5>
  - 说明：[docs/PHONE_ASSISTANT.md](docs/PHONE_ASSISTANT.md)
- **DVR 0.1.0 仍为开发预览，不在本次发布范围。**

> RC 为发布候选（prerelease），仅用于驻车/已授权车辆研究；车控/提权/侧载风险自担。更新中心会自动识别上述 `c11privilege-v*` / `c11cartool-v*` tag 与资产。
### 2026-12-22 15:55 更新：C11CarTool v0.6.0-rc.2（全接口可视化演示）
- 最新 CarTool RC：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.6.0-rc.2>
- 说明：[docs/releases/C11CarTool-v0.6.0-rc.2.md](docs/releases/C11CarTool-v0.6.0-rc.2.md)
- 115,146 B / SHA-256 `0b3ee170dacf197c65a3330229f7752230cf6834f8471e16bec4ee82e3bfb318`；8 页导航 + 全接口用例 + 底部请求/响应控制台（Material 3 / shadcn-ui / Grafana / Postman 风格）。
### 2026-12-22 16:55 更新：一键安装引擎 + CarTool v0.6.0-rc.3
- 底座 v0.9.0-rc.2（v9）：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.2> — 说明 [docs/releases/C11Privilege-v0.9.0-rc.2.md](docs/releases/C11Privilege-v0.9.0-rc.2.md)、[docs/reference/INSTALL.md](docs/reference/INSTALL.md)
- CarTool v0.6.0-rc.3（v66）：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.6.0-rc.3> — 说明 [docs/releases/C11CarTool-v0.6.0-rc.3.md](docs/releases/C11CarTool-v0.6.0-rc.3.md)
- 更新中心下载校验后自动走 `InstallEngine`；`/api/install`、`.apk/.apk.1/.apk.1.1` 文件关联、双模式（`pm --install-reason 64`→`shellinstall.dex`）与系统安装器兜底、3 秒 Toast/进度通知与前台常驻防杀。
### 2026-12-22 17:10 Gitee 同步完成
- Gitee `MarioBolo/C11CarTool` main 已到 `57aa2a5`（与 GitHub 一致）；`gitee` remote 已加入本地 git。
- 新 tags 已推 Gitee：`c11privilege-v0.9.0-rc.1/rc.2`、`c11cartool-v0.5.0-rc.1`、`c11cartool-v0.6.0-rc.2/rc.3`、`car-adb-assistant-v4.5`。
- Gitee Releases 已补建并上传 APK + SHA256SUMS（全部 prerelease）：
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.2 （含一键安装引擎 v9）
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.6.0-rc.3 （全接口可视化 + /api/install 演示 v66）
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.1
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.6.0-rc.2
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.5.0-rc.1
  - https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.5
- 更新中心双源（GitHub/Gitee）均可见新 RC；Gitee 下载优先 + GitHub 兜底。凭据由本机 Git Credential Manager 提供（不写入仓库）。
### 2026-12-22 17:20 更新：C11Privilege v0.9.0-rc.3（v10，native 发布触发 c11d 加速 + 车友反馈说明）
- GitHub：<https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.3> ｜ Gitee：<https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.3>
- 说明：[docs/releases/C11Privilege-v0.9.0-rc.3.md](docs/releases/C11Privilege-v0.9.0-rc.3.md)、[docs/reference/BOOT_ADB.md](docs/reference/BOOT_ADB.md)、[docs/reference/SIGNALS_AND_CAR_CONTROL_USAGE.md](docs/reference/SIGNALS_AND_CAR_CONTROL_USAGE.md)
- 1004/1005 native=1 延迟 ≈ pump 15–25s（触发 <1s）；本版在 c11d 不可用时自动后台拉起 c11d；BootAdb 老版/exp.8 差异与 G1 冷启动待复测已记录。
### 2026-12-22 17:45 发布：底座 v0.9.0-rc.4（权限自检+修复/缓存优先安装）+ CarAdb 助手 v4.6（内置 rc.4）
- C11Privilege v0.9.0-rc.4（v11）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.4> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.4> — [说明](docs/releases/C11Privilege-v0.9.0-rc.4.md)
- CarAdb 助手 v4.6（v9）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.6> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.6> — [说明](docs/releases/CarAdbAssistant-v4.6.md)
- 修复新装 `/sdcard/.c/install_5.apk (Permission denied)`：主页权限 LED + 一键修复（运行时存储授权/探针/特权自修）；安装缓存优先+系统兜底；助手内置最新底座并修 share FileUri bug/非root安装/安装回退。
### 2026-12-22 18:05 更新：底座 v0.9.0-rc.5（全量 SOME/IP raw 透传）+ CarAdb 助手 v4.7
- C11Privilege v0.9.0-rc.5（v12）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.5> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.5> — [说明](docs/releases/C11Privilege-v0.9.0-rc.5.md)
- CarAdb 助手 v4.7（v10，内置 rc.5）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.7> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.7> — [说明](docs/releases/CarAdbAssistant-v4.7.md)
- 全部 351 CAN + WHEEL 12 键通过 ActiveLink `raw.someip.<evt>` 透传（订阅 raw.* / raw.someip.*；`/api/state?source=raw` 快照）；语义 `signal.*`/telemetry 不变；15 组离线测试全过。
### 2026-12-23 08:15 更新：启动自动预热/权限修复 + CarTool 纯按钮可视化重做
- C11Privilege v0.9.0-rc.6（v13）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.6> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.6>
- C11CarTool v0.7.0-rc.1（v67，纯按钮/数值/图像、无输入框）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.7.0-rc.1> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.7.0-rc.1>
- CarAdb 助手 v4.8（v11，内置底座 rc.6）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.8> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.8>
- 底座启动自动预热常驻 c11d（真实进度/等待式修复/就绪后自动授权目录权限）；CarTool 删掉全部输入框，所有功能变成直观按钮+DriveView 仪表图+数值；详见 `docs/releases/C11Privilege-v0.9.0-rc.6.md` / `C11CarTool-v0.7.0-rc.1.md` / `CarAdbAssistant-v4.8.md`。
### 2026-12-23 15:30 更新：CarTool 0.8.0-rc.1（7 页示例程序 + 全屏仪表盘 + 默认主题/预览）+ 底座 rc.7 + 助手 v4.9
- C11Privilege v0.9.0-rc.7（v14）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.7> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.7> — [说明](docs/releases/C11Privilege-v0.9.0-rc.7.md)（H5 `/debug` 直接打开显示“正在开发中”）
- C11CarTool v0.8.0-rc.1（v68）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.1> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.1> — [说明](docs/releases/C11CarTool-v0.8.0-rc.1.md)
- CarAdb 助手 v4.9（v12，内置底座 rc.7）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.9> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.9>
- 默认主题离线预览：[HTML](docs/previews/default_theme_preview.html) · [PNG 截图](docs/previews/default_theme_preview.png)；开源字体 Noto Sans SC（OFL 子集）+ Barlow Condensed（OFL）；完整说明见 release notes。
### 2026-12-23 15:50 CarTool v0.8.0-rc.2（1004/1005 配置 1=启动、0=恢复）
- C11CarTool v0.8.0-rc.2（v69）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.2> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.2> — [说明](docs/releases/C11CarTool-v0.8.0-rc.2.md)
- 修正：1004=仪表盘渲染内容避让、1005=仪表盘内容腾出位置；启动 event=1，新增【恢复原仪表（1004=0 / 1005=0）】；停止/退出自动归零；切换方式先旧=0再新=1。
### 2026-12-23 17:10 修复：c11d 自动预热 60s 预算/6轮/诊断复制 + 氛围灯 16/24 色板与诊断
- C11Privilege v0.9.0-rc.8（v15）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.8> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.8> — [说明](docs/releases/C11Privilege-v0.9.0-rc.8.md)
- C11CarTool v0.8.0-rc.3（v70）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.3> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.3> — [说明](docs/releases/C11CarTool-v0.8.0-rc.3.md)
- CarAdb 助手 v5.0（v13，内置 rc.8）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v5.0> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v5.0>
### 2026-12-23 17:45 c11d 诊断 hotfix：底座 v0.9.0-rc.9 + 助手 v5.1
- C11Privilege v0.9.0-rc.9（v16）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.9> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.9> — [说明](docs/releases/C11Privilege-v0.9.0-rc.9.md)
- CarAdb 助手 v5.1（v14，内置 rc.9）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v5.1> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v5.1>
- rc.9 新增 pump 阶段返回（df-run/close/open/trigger/outLen/marker）、失败后 echo 自检、ping 具体错误（unauthorized/refused/timeout）；车友更新后再复制诊断即可判定冲突点。
### 2026-12-23 19:00 c11d 防自毁（rc.11）+ 行驶识别只读遥测 + CarTool rc.4 + 助手 v5.2
- C11Privilege v0.9.0-rc.11（v18）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.11> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.11> — [说明](docs/releases/C11Privilege-v0.9.0-rc.11.md)
- C11CarTool v0.8.0-rc.4（v71，能源页 34 项遥测）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.4> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.4> — [说明](docs/releases/C11CarTool-v0.8.0-rc.4.md)
- CarAdb 助手 v5.2（v15，内置 rc.11）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v5.2> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v5.2> — [说明](docs/releases/CarAdbAssistant-v5.2.md)
- 实车验证：连续 5 次 `/api/exec` 全走 c11d（31–43ms），c11d 进程不再被后续 pump 杀死；新增 11 个只读遥测字段（油门/总里程/车内外温度/TPMS 原始值/刹车灯/AEB-LKA 原始值）已在车机出现。
- 未完成：冷启动完整复测；1004/1005 让位→display2→0 恢复；氛围灯 16/24 色板实测（均需停车）。
- 数据信号标定分享：[DRIVE_SIGNAL_CALIBRATION_20261224.md](docs/reference/DRIVE_SIGNAL_CALIBRATION_20261224.md)（两轮实车只读采集：油门/总里程/车内外温度/TPMS/刹车灯/AEB-LKA 原始值 + 复现与对照方法）

### 2026-12-24 09:15 整套发布：base rc.12（TPMS 按轮位）+ CarTool rc.7（1004/1005 修复 + overlay）+ 助手 v5.3
- C11Privilege v0.9.0-rc.12（v19）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.12> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11privilege-v0.9.0-rc.12> — [说明](docs/releases/C11Privilege-v0.9.0-rc.12.md)
- C11CarTool v0.8.0-rc.7（v74）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.7> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/c11cartool-v0.8.0-rc.7> — [说明](docs/releases/C11CarTool-v0.8.0-rc.7.md)
- CarAdb 助手 v5.3（v16，去手工输入化重构，内置 rc.12）：GitHub <https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v5.3> ｜ Gitee <https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v5.3> — [说明](docs/releases/CarAdbAssistant-v5.3.md)
- 标定进展：两轮实车行驶采集 + 手机胎压核对，确认 TPMS pos2=左后(214)、pos3=右后(225)、pos0/1=前轴(222)；胎温原始值比手机高约 1°C；详见 [DRIVE_SIGNAL_CALIBRATION_20261224.md](docs/reference/DRIVE_SIGNAL_CALIBRATION_20261224.md)。
- 1004/1005 发送失败根因=CarTool BaseClient `!contains("t=")` 被 `event=1004` 误触发 → 不带 token → 401；已修复并实车验证（native 全部 success、CarTool UI 1004 成功、display2 Activity 启动）。display2 层级问题改 overlay（TYPE_APPLICATION_OVERLAY，SYSTEM_ALERT_WINDOW）；车机 ADB 掉线，overlay 视觉待复测。待办：冷启动复测、1004/1005 视觉、overlay 实车验证、氛围灯 16/24 实测、TPMS 前轴 0/1 左右单侧对照。

### 2026-12-24 10:00 CarTool rc.8（待验证/预览）：四款新仪表主题 + 离线预览台
- 默认主题改为 **简约车速**；新增 **简约车速-留空背景**、**全量信息**、**全量信息-留空背景**（`ThemeStore` 支持多内置主题；`.cpdash.json` 在 `apps/C11CarTool/app/src/main/assets/dashboards/`）。
- 留空版：左右羽化窄栏 + 中央 >70% 透明，为飞屏地图留空间；`DashboardOverlay` 对留空主题透明清屏 + `FLAG_NOT_TOUCHABLE`，仍保持顶层 `TYPE_APPLICATION_OVERLAY`。
- `DashboardData` 映射四轮 TPMS（左前/右前/左后/右后）、车内外温度、里程、油门、PTC、刹车灯、AEB/LKA 原始、锁车、告警；档位 raw2=N/raw3=D，P/R 与续航等未标定项 `--` 占位；`normalizer` 不变。
- **预览台**：`docs/previews/dashboard_theme_studio.html`（离线 HTML，右侧一键模拟驾驶/滑杆/8 预设/飞屏地图背景开关，可单款或四款总览）；预览图 `docs/previews/theme_studio_*.png`。
- CarTool rc.8 已构建并 stage：**3,094,975 B / `2a1f026382a7ace2cfd083270895c4902f3115f11681a378648aa0983cf14345`**；**未发布 Release、未装车验证**（车机 ADB 离线；overlay 顶层与主题视觉效果待实车确认）。说明见 `docs/releases/C11CarTool-v0.8.0-rc.8.md`。


### 2026-12-24 10:25 CarTool rc.8 预览修正并推送 prerelease
- 修复预览重叠：全量信息四轮卡胎压改单行 `222 kPa`、胎温下移；简约车速电压/电流标签缩短缩小；预览台右栏电压/电流保留 1 位小数，窄屏（≤1360px）右栏自适应。
- 预览台已加 PNG 保存+5秒 WebM 动态录制（提交 6a8fa19）。
- 最终 CarTool rc.8：**3,094,907 B / `ca1314b2a3e625ef85dcaa0ed4d712919a1b23ad0ab8c71c291957e2d97d1a86`**（SUMS `f2151a5e…`）；已推送 prerelease（GitHub/Gitee tag `c11cartool-v0.8.0-rc.8`）。车机 ADB 仍离线，overlay 顶层/四主题实车视觉待复测。
- 待标定清单与车友配合方式见 `docs/reference/DRIVE_SIGNAL_CALIBRATION_20261224.md`。


### 2026-12-24 18:45 CarTool rc.9：1004→1005自动、TRANSLUCENT透视修复、主题实时切换
- 实车反馈 rc.8：1004 让位被 Kanzi 原仪表遮挡；1005 可显示但留空不透视；主题列表不实时。
- rc.9：① 投屏自动 1004=0→1005=1 后启动，移除 1004 按钮；② overlay 窗口格式 RGBA_8888→**TRANSLUCENT**（透视关键），保留 clear 透明清屏+NOT_TOUCHABLE；③ 运行中点击主题列表立即重建 overlay 切换。
- 已装车（v76/0.8.0-rc.9）自动验证：自动 1005 成功 1986ms；窗口 mt=TRANSLUCENT fl=NOT_TOUCHABLE display2 1920×720；运行中切换窗口 handle/Surface 即时变化；恢复 1004=0/1005=0 成功、overlay 移除。**留空+真实飞屏地图透视仍待确认**（百度修改版未安装；车内充电中未做档位/TPMS）。
- 资产：C11CarTool-v0.8.0-rc.9.apk **3098695 B / $h**，SUMS $hs；stage RC_20261223\C11CarTool_v0.8.0-rc.9\。


### 2026-12-25 08:35 CarTool rc.10：档位 R/N/D 补全（离线构建，待停车安装）
- 实车逐档：gear raw **1=R、2=N、3=D**；raw1 在 N↔D 间/ D→1 出现，raw1110 比 telemetry.gear 约快 5 秒（19:14:53 滞后）；P 为独立驻车/自动驻车指示，不绑定 gear raw（无可靠 EPB/AVH 状态源，不伪造）。
- rc.10/v77：**3287463 B / $h**；stage RC_20261223\C11CarTool_v0.8.0-rc.10。车机仍 rc.9/v76；行驶中未安装。留空透视（rc.9 TRANSLUCENT）尚待停车用 screencap -d 2 实测；百度修改版飞屏走 display1 Presentation，修改需动态定位。

### 2026-12-25 离线/上机进展（未发 Release）
- C11CarTool 最新构建 **rc.24 / vc91**（3,125,039 B / `5cea2647…`，四主题故障/状态灯）；已装车 **rc.23**（默认主题灯层，1005 投屏）；1004 已实车证伪，默认 1005。
- C11Privilege 最新 **rc.14 / vc21**（2,738,364 B / `f329d62b…`，397 事件+自定义并集）；已装车。
- C11Dvr 最新 **0.1.0-rc.11 / vc12**（751,162 B / `1ad0e551…`，SentrySession S1 + SAF 直写 + fail-closed）；未发布/未实车验证；SAF 列表/回放/清理待适配。
- 车友人脸注册/SOME-IP 文档已归档：`docs/reference/人脸注册流程与SOME-IP参数-20261225.md`（33281/33282 正确身份 camera_face_pub 36883/36884/37121，100ms 严格脉冲）。

