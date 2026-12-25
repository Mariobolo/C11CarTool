# C11Dvr —— 多路行车记录、哨兵与环视

> 包名：`com.c11.dvr`　｜　当前开发版：`0.1.0`（`app/build.gradle`；尚处于上机调试阶段，未发布独立稳定版）　｜　源码：`apps/C11Dvr/`

C11Dvr 是从 C11CarTool 的录像/环视能力中拆出的独立应用，目标是在 C11 车机上提供低开销的多路行车录像、断电/断流保护、停车哨兵与环视（含第三人称视角原型）。它依赖车机相机 HAL（`lp_around`/HAB 相关库）和 C11Privilege 底座，是套件里性能优化和上机验证投入最多的模块之一。

---

## 1. 立项背景与目标

- **背景**：车机自带行车记录/哨兵能力有限，而 Android 侧通过 AIS/QCarCam 取帧可以做多路录像与自定义逻辑；早期 CarTool 内的录像实现（rec/avm 源码）与权限、车控、诊断耦合过重。
- **目标**：
  1. 拆成独立 `com.c11.dvr`，独立部署、崩溃隔离；
  2. 多路（最多 4 路）摄像头同时取帧/编码/落盘，降低 CPU/内存/发热；
  3. 稳定的分段录制、断电保护（临时段可播放）、配额/水位清理、重要片段保护；
  4. 后续支持断流恢复、停车哨兵与环视/第三人称视角。

## 2. 发展历程

| 时间/阶段 | 里程碑 | 说明 |
|---|---|---|
| 2026-12-11 起 | 骨架拆分 | `rec/`、`avm/` 等 20 余个源码类迁入独立工程；自定义包名 `com.c11.dvr`，补齐 arm64-v8a 预编译 jniLibs 与 JNI 源码 `cpp/qccamjni.c` |
| 开发中期 | 多路取证与编码链路 | `QCarCamJni`/`RecordService`/`MediaCodecFrameSink`/`SafeMp4Writer`/`RecordingController`/`RecordingQuotaManager`/`StoragePolicy` 等实现；分段录制、水位/配额与安全落盘 |
| 2026-12-16~17 | **D1 零拷贝优化落地** | native 直接从 ION 帧转 NV12 写编码器输入 buffer，减少 Java 堆分配与拷贝；项目上机记录显示四路录制 CPU 从约 81–97% 降到约 25–27%，长跑与过夜片段抽检可正常解码（历史实验数据，随版本/环境有差异） |
| 当前（2026-12-18） | 存储/恢复/哨兵收尾阶段 | 四路录制内核与 D1 已验证；**M2 断流/冻结恢复、60min 烤机、SAF 落地、哨兵状态机（SentrySession）等尚未完成**；当前车机可运行，但自动哨兵录像尚未可用 |

## 3. 功能与代码结构

### 3.1 已具备
- **取帧/编码/落盘**：AIS/QCarCam 取帧（1280×960 等，相机 HAL 由车机提供），MediaCodec H265 优先/HEVC 硬编，MP4 安全写入（临时文件→moov→原子改名，断电保护）。
- **多路录像与配额**：多路同时录制（已做过 4 路实车实验）、分段、重要片段标记、水位清理、配额/存储策略、录前空间判断。
- **低开销**：D1 优化后无 Java 每帧分配/大幅减少拷贝，CPU 与发热明显下降；`H264ByteRingBuffer`、`MotionDetector` 为事件回看/哨兵检测准备。
- **播放/辅助界面**：录像/回放 Activity、转向弹窗、权限/自启辅助（`BootGuard`/`BootReceiver` 等；原 `assist/PermissionCenter` 桩已于 2026-12-21 N-13 删除，无功能依赖）。
- **环视原型**：`avm/` 的 `BevStitcher`/`FisheyeModel`/`Homography`/`BevActivity`；第三人称视角仍属后续目标。

### 3.2 当前重要边界/待办
- **存储路线（已定红线）**：
  - 不自动降级写内部存储；车机内部空间少且属系统设计限制；
  - 优先确认外置卷识别（硬件/OTG/exFAT/挂载/Vold）；识别后走 SAF；
  - **若系统确实识别不到外置存储，SAF 仍放开让用户选择目录（内部/外置均可选）**；选完查询可用空间，空间过小要**明确警示用户**（说明空间少/系统设计缺陷/风险），由用户决定，不搞“完全禁止”。当前外部存储识别/SAF 落地尚未收尾。
- **M2/M3/M4**：断流/冻结/编码器错误自动恢复、60 分钟连续烤机、断流后同一 mp4 仍可播等仍在排期；M4 相关 UI/交互待整理。
- **哨兵自动化尚未实现**：`rec/` 中已有 `H264ByteRingBuffer`/`MotionDetector`/`PowerStateWatcher` 等准备件，但完整 **SentrySession 状态机** 与自动布防/低功耗录像未完成；且 `strCarSentinelMode` 实测不是实时状态位，哨兵休眠时 CAN 事件大量不发，需要自建判据（如 Settings `strCarVehicleLock`/`camera_acc_sts`/`gear_level` 等辅助）并在车机唤醒/有人在场条件做受控标定。
- **构建/发布**：当前为开发版、未发布独立稳定 Release；源码中保留预编译 arm64-v8a 相机依赖（`libais_client.so`、`libuhab.so`、`libqccamjni.so` 等）与 `cpp/qccamjni.c`；完整构建环境需匹配 NDK/原生依赖，详见 `apps/C11Dvr/app/build.gradle` 和根 README。

## 4. 如何使用

### 4.1 构建
环境同套件：JDK 17、Gradle 7.6.4、Android SDK Platform 28、Build-Tools 30.0.3；DVR 含 native 代码/预编译 so。
```bash
cd apps/C11Dvr
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
# 若本机 NDK/cmake 完整，可直接构建；否则可尝试 NO_NATIVE=1 使用已有预编译 jniLibs
gradle assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk
```
- 该工程处于开发阶段，不同机器上 native 构建配置可能需调整；以 `app/build.gradle` 与本地构建环境为准。

### 4.2 安装与现场使用（开发阶段）
1. 安装 APK（`adb install -r ...`），并确保 C11Privilege 可用（DVR 通过底座获取权限/录像生命周期接口）；
2. 按界面/设置完成存储目录（SAF）与录制参数；**内部存储空间小，如选择内部/小空间会收到空间警示，请自行评估**；
3. 录像/回放页面用于验证片段与重要标记；行车/停车场景测试请确保驻车并遵守安全要求；
4. 与底座录像生命周期接口交互示例见 `shared/C11Dvr/DvrBaseExample.java`（只读查询用量/可继续录、标记重要/水位/清理等接口说明见 `reference/PROTOCOL.md` 的 `/api/record`）。

### 4.3 与底座协作
- 权限/相机授权、录像生命周期（用量/清理/标记/目录/水位）由 C11Privilege 提供 HTTP 接口，DVR 负责取帧、编码、落盘、状态机；
- 推荐通过 `BaseClient`（`shared/C11Privilege/BaseClient.java`）调用 `/api/record`；未来哨兵状态机可复用底座动态状态/ActiveLink 事件（如落锁/钥匙档/档位/电压），但**只有确认可靠的数据源才用于自动布防**，无数据时 fail-closed。

## 5. 示例代码
- [`shared/C11Dvr/DvrBaseExample.java`](../shared/C11Dvr/DvrBaseExample.java)：DVR 与底座录像生命周期接口的最小只读示例（依赖 `shared/C11Privilege/BaseClient.java`）。
- 底座通用客户端：[`shared/C11Privilege/BaseClient.java`](../shared/C11Privilege/BaseClient.java)

## 6. 相关文档
- [C11Privilege.md](C11Privilege.md) —— 底座权限/录像生命周期/动态状态/ActiveLink
- [reference/PROTOCOL.md](reference/PROTOCOL.md) —— `/api/record`、`/api/state` 等接口
- [reference/BUILD_ENVIRONMENT.md](reference/BUILD_ENVIRONMENT.md) —— 通用构建环境

> 风险提示：DVR 涉及相机 HAL/编码器/存储/电源状态，测试请驻车/台架进行；不保证在所有车型/固件上可用；哨兵录像尚未实现，勿将其当作已交付的防盗/监控方案。

---

## 7. 2026-12-25 P0 稳定化进展（离线构建，未装车）
- 基线：`0.1.0-rc.5 / versionCode 6`（735,950 B / SHA-256 `359694f2172d5a639beba767a77327e397cd9c74f83b82cca66bda154e1189ff`）。
- 已完成：
  - rc.1：`RecordService exported=false`（禁止外部应用拉起录制/传 extras）；`BootReceiver` 仅接受 `BOOT_COMPLETED`/`QUICKBOOT_POWERON`；
  - rc.2：`onStartCommand` null intent 不再默认启动；调试 extras（segmentMs/quotaLimitMb/direct）范围校验；
  - rc.3：启动失败统一 `failStartAndStop()`（释放 controller、撤前台通知、stopSelf）；
  - rc.4：录制中 `onError` 主动停止并 finalize，避免假录制僵尸；
  - rc.5：M2 最小看门狗——启动/运行中超过 8s 无新帧 → 停止收尾（自动重启后续实现）。
- 静态审计：`RecordingController.stop` / `MediaCodecFrameSink.close` / `SafeMp4Writer.abort/sweepOrphans` 未发现必须立即修的崩溃级问题；仍需实机验证。
- 待做（P0 发布前）：按 `docs/planning/C11Dvr_0.1.0_P0_TestPlan.md` 做 T0–T10 实机测试（尤其 T4 不写内部存储、T3 强杀/断电可播、T6/T7 相机错误/看门狗、T9 服务暴露面）；通过后发更新中心 0.1.0。
- 仍未实现：M2 自动重启/断流恢复、SentrySession 自动哨兵、SAF 完整落地、BEV 标定、60min 烤机。

## 8. 2026-12-25 rc.8–rc.11 摘要（离线/未实车验证）
- rc.8：S1 SentrySession 接入 RecordService（内部 ACTION_SENTRY_START/STOP、默认 autoSentry=false、只读 Settings.Global+liveSpeedKmh、fail-closed、ACTIVE 启停录制）。
- rc.9：内部 SENTRY_MOTION 测试注入（仅 ARMED→ACTIVE 测试）；ARMED 低功耗待机+MotionDetector 仍未实现。
- rc.10：SAF 直写外置存储（SafTarget/SafeMp4Writer SAF/MediaCodecFrameSink FileDescriptor muxer/RecordService SAF 分支/RecordingActivity SAF 选择按钮）；SAF 列表/回放/配额清理仍走 File 版，未适配。
- rc.11：SAF 不可写 fail-closed 拒绝录制，不静默回退 File。
- 上机：DVR rc.9 无外置存储拒绝录制（T4）、RecordService exported=false/BootReceiver 白名单（T9）通过；SSD 挂 `/mnt/media_rw/Udisk` 但 ROM 未暴露 `/storage/<uuid>`，故 SAF 方案需实车验证；未发布 0.1.0。

