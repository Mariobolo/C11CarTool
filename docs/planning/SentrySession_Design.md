# C11Dvr SentrySession 自动哨兵设计（2026-12-25 离线稿）

> 目标：停车后自动布防、低功耗待机、事件触发录像/回看；**不依赖原车哨兵接口**（原车 GuardService 调用链尚未解出），与 C11Dvr 现有 RecordService/录制内核解耦。默认关闭，用户显式开启；fail-closed。

## 1. 安全边界
- 只在**驻车**状态自动布防：`speed≈0` 且 `gear∈{P,N}`（或明确驻车标志）且 `locked=true`；任一不可靠/缺失 → 不布防（fail-closed）。
- 行驶/ACC ON/解锁/用户关闭 → 立即撤防并停录（安全优先）。
- 不自动写车控、不改车锁/哨兵、不写系统分区；仅调用 DVR 自身录制服务与相机；外置存储红线不降级写内部。
- 默认 OFF；用户显式打开自动哨兵才生效；界面/通知明确显示“哨兵待机/录制中”；可一键关闭。

## 2. 可靠输入（需实车确认后才启用对应项）
| 输入 | 来源 | 用途 | 备注 |
|---|---|---|---|
| locked | Settings.Global `strCarVehicleLock` 或 base telemetry `locked` | 布防前提 | 哨兵休眠时 Settings 仍可读；需确认锁车后稳定=1 |
| gear | Settings.Global `gear_level` / raw 1110 | 驻车判定 | 仅 N/P 允许；不可靠时禁止自动布防 |
| speed | telemetry speed | 驻车判定 | 缺失/负值 → fail-closed |
| acc | Settings.Global `camera_acc_sts` | 退出条件 | 未知时保守不自动布防或立即撤防 |
| 震动/移动 | MotionDetector / 画面差分 | 事件触发 | 阈值需台架标定；误报/漏报记录 |
| 用户开关 | RecordingSettings（新增 autoSentry） | 总开关 | 默认 false |

> 原车哨兵状态（`strCarSentinelMode`/`carctrl_scene_mode`/MMI）目前**不作为状态源**：文档实测 `strCarSentinelMode` 非实时状态；待 GuardService 调用链解出后再评估。

## 3. 状态机
```
OFF ──(用户开启 autoSentry)──▶ IDLE(监测中，未布防)
IDLE ──(locked=true && 驻车 && accOff && 无行驶)──▶ ARMED(哨兵待机，低功耗)
ARMED ──(解锁 / accOn / 速度>阈值 / 用户关闭)──▶ OFF/IDLE（撤防，停录）
ARMED ──(MotionDetector 触发 / 可选车门告警)──▶ ACTIVE(事件录像，前缓冲+后缓冲)
ACTIVE ──(事件结束/冷却超时)──▶ ARMED
ACTIVE ──(解锁/accOn/用户关闭)──▶ 停止并保存事件片段 → OFF/IDLE
ARMED/ACTIVE ──(存储不可用)──▶ FAULT（不降级写内部；通知用户；回 IDLE 需重新满足条件）
```
- 状态持久化（SharedPreferences/RecordingStore）仅存开关与最近状态；进程重启后重新按输入判定，不盲信旧 ACTIVE。
- 防抖：锁定/档位/速度需连续 N 秒（建议 3–5s）满足才布防；解锁/ACC ON 立即撤防。
- 冷却：事件结束后 15–30s 回到 ARMED；避免频繁起停编码器。

## 4. 与 RecordService 的接口（建议）
- `SentrySession` 纯状态机（无 Android 依赖优先，便于单测）：`onInputs(Inputs)`、`setUserEnabled`、`tick(now)`、`onMotion(score)`、`onStorageState(ok,reason)`；输出 `State` + `Command`（ARM/DISARM/START_EVENT/STOP_EVENT/STOP_ALL）。
- `RecordService` 新增 ACTION_SENTRY_START/STOP（仅应用内部）；SentrySession 驱动：
  - ARMED：不常驻编码/录制（低功耗）；仅 MotionDetector（画面小分辨率/低帧率或 H264ByteRingBuffer 环形缓冲）待机；
  - ACTIVE：启动录制，保留预缓冲（前 5–10s）+ 事件后 30–60s，标记重要片段（`/api/record?mark=`）。
- 现有 BootReceiver：仅在用户开启 autoSentry 且驻车判定通过后启动 SentrySession 服务；循环重启保护保留。
- 失败处理：相机被占用/存储不可用/看门狗 → 不循环重启；进入 FAULT 并通知，等待用户/条件恢复。

## 5. 低功耗策略（待台架标定）
- ARMED 待机：屏幕熄/不亮屏、不启全速编码；若相机允许低帧率取流做移动检测，则限制分辨率/帧率；否则用 H264ByteRingBuffer 小窗口或传感器（需硬件可用性确认）。
- 事件触发才拉起编码/落盘；事件结束冷却后释放编码器；夜间/低温/低电量策略可后续加。
- 指标：待机电流/CPU、唤醒延迟、事件漏报/误报、文件完整性。

## 6. 测试计划（离线单测 + 实机）
- 纯状态机单测：各种输入组合（locked/gear/speed/acc 未知/缺失）、防抖、冷却、FAULT、用户关闭；必须 fail-closed（未知=不布防）。
- 实机（驻车/台架，有人在场）：用户开启 autoSentry → 锁车 → 确认 ARMED；解锁 → 立即撤防；锁车后触发移动 → ACTIVE 录像/事件片段可播；存储拔出 → FAULT 不写内部；相机被占 → FAULT 不循环；重启后状态正确。
- 与原车哨兵解耦：不写 `strCarSentinelMode`/`carctrl_scene_mode`/MMI，不依赖其状态。

## 7. 里程碑
- S0（离线）：纯 Java SentrySession 状态机 + 单测/编译通过（不接入服务，默认关闭）。
- S1：RecordService 接入 ACTION_SENTRY + 布防/撤防 + 事件录像（实机驻车验证）。
- S2：低功耗待机/预缓冲/重要片段标记/回看 UI；阈值标定。
- S3：可选原车 GuardService 通道打通后再评估“借原车哨兵唤醒”，否则保持自研独立。
