# SentrySession S1 接入设计（2026-12-25 离线稿）

> 目标：把已通过 30 项自测的 `SentrySession`（纯状态机，默认关闭）接入 C11Dvr `RecordService`；不依赖原车 GuardService/MMI；所有未知输入 fail-closed。

## 1. 输入适配（InputAdapter）
- 数据源优先级（只读、可靠才用）：
  1. `Settings.Global`：`strCarVehicleLock`（locked）、`gear_level`（gear）、`camera_acc_sts`（acc）；哨兵休眠时仍可读；
  2. 车速：需可靠源（base ActiveLink telemetry `speed` 或经 `/api/state?source=live`；DVR 现有 `DvrBase`/BaseClient 可访问底座）；不可用则 `speedKnown=false`（fail-closed，不布防）；
  3. 不得用 `strCarSentinelMode`/`carctrl_scene_mode` 作为实时状态（已实测不可靠）；原车 GuardService 通道未解出前不依赖。
- 采样周期：1–2s（与现有 powerPoll 类似）；每次采样调用 `SentrySession.updateInputs(now, ...)` + `tick(now)`；输入变化立即（不等下一 tick）驱动状态机。
- 档位：仅 `gear_level == 2 (N)` 视为可布防（P 无可靠 raw 时不伪造）；若将来有可靠 P 源再加入。
- 车速阈值 `<=0.5 km/h`；locked 必须明确 true；acc 必须明确 false；任一未知 → fail-closed。

## 2. RecordService 接线（S1 最小）
- 新增内部 action：`ACTION_SENTRY_START`/`ACTION_SENTRY_STOP`（仅应用内部/`exported=false`；不开放给外部/广播）；
- 用户设置新增 `autoSentry`（默认 **false**）；`SentrySession.setUserEnabled(autoSentry)`；
- 服务内新增 `SentrySession` 实例 + 周期输入采样 runnable；状态变化日志 `SentrySession state=... reason=...`；
- 状态→动作（最小版本，先只做安全闭环，低功耗/预缓冲后续）：
  - `OFF/IDLE`：不录制；释放相机/编码器；
  - `ARMED`：不启动全速录制（低功耗待机）；待机检测（MotionDetector/低帧率）后续 S2 接入；S1 可先仅进入待机不录像，记录状态；
  - `ACTIVE`：调用 `startRecording()`（或内部等价），保存事件片段并标记重要（`/api/record?mark=` 或 RecordingStore 标记）；
  - `ACTIVE→ARMED`（冷却）：停止录制并 finalize 当前事件片段；
  - `OFF/IDLE`（解锁/ACC ON/非驻车/用户关闭）：立即停止录制并 finalize；
  - `FAULT`：停止录制；不自动重启；通知用户（存储不可用原因）；恢复需重新满足输入+3s 防抖。
- 与现有 `autoBoot`/`RecordService` 的关系：
  - BootReceiver 只在 `autoSentry` 开启且循环重启保护通过时启动 sentry 服务；不改变现有手动录像行为；
  - 手动 `ACTION_START` 录像优先级高于哨兵：若用户手动开始录像，SentrySession 暂停/不自动停手动录像；手动停止后再按 autoSentry 恢复监测（S1 先明确互斥标志）；
  - 看门狗/onError 自动重启逻辑（rc.5/rc.6）继续作用于 ACTIVE 录制；若重启耗尽进入停止，SentrySession 进 FAULT 或回 IDLE（需在接线时定义：建议回 IDLE 并等下一次输入/冷却，避免死循环）。
- 默认行为不变：未开启 autoSentry 时 SentrySession 为 OFF，不产生任何自动录像；现有手动录像路径不变。

## 3. 事件与低功耗（S2 后续）
- ARMED 待机检测：MotionDetector（画面差分）或 H264ByteRingBuffer 环形缓冲；需台架标定阈值/帧率/功耗；
- 事件预缓冲 5–10s + 后 30–60s；重要片段标记/回看 UI；
- 待机期间屏幕熄灭、降低取流/编码；事件结束冷却 15–30s 释放编码器。

## 4. 实机验证点（驻车/台架，有人在场）
1. autoSentry 默认关：不产生自动录像；
2. 开启 autoSentry → 锁车 → 3s 后 ARMED（日志/UI）；解锁 → 立即撤防；
3. 模拟移动触发（MotionDetector 注入/阈值测试）→ ACTIVE 录制 → 冷却回 ARMED；事件文件可播、已标记；
4. 存储不可用 → FAULT，不写内部存储；恢复 → 需重新防抖；
5. 手动录像与哨兵互斥/优先级正确；BootReceiver 不自启未开启的哨兵；
6. 与原车哨兵解耦：不写 `strCarSentinelMode`/`carctrl_scene_mode`/MMI。

## 5. 当前状态
- S0：`SentrySession.java` 纯状态机 + `SentrySessionSelfTest.java` **30/30 通过**（2026-12-25）。
- S1：本设计稿，尚未改 RecordService（避免未实车验证前改变默认录像行为）；下一步按本稿实现并编译，保持 autoSentry 默认 false。
