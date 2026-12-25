# SentrySession S2：ARMED 低功耗待机 + MotionDetector 着手方案

> 目标：SentrySession 处于 ARMED（驻车+锁车+ACC OFF+用户开启）时，不启动全速录像，只用低帧率/低分辨率画面做移动检测；检测到移动→`onMotion()`→ACTIVE 启动正式录制；事件结束冷却回 ARMED。需相机/台架实测功耗与阈值。

## 1. 现状（S0/S1 已完成）
- `SentrySession` 状态机 + 30 项纯 Java 自测通过；
- `RecordService` 已接入 SentrySession（autoSentry 默认 false；只读 Settings.Global+`DvrBase.liveSpeedKmh`，fail-closed；ACTIVE 启动录制/离开停止）；
- 内部 `ACTION_SENTRY_MOTION` 可注入 score=1.0 测试 ACTIVE 链路；
- **缺口**：ARMED 时不取帧，没有任何真实移动检测；MotionDetector 目前只在正常录制时由 RecordingController 调用（isAbnormal/isAbnormalGrid），其异常只喂 RecordingStateMachine，不喂 SentrySession。

## 2. 可选待机检测实现（按优先级验证）
### A. 低帧率/低分辨率待机取流（首选，改动最小）
- 利用现有 `QCarCamJni`/`RecordingController` 启动单路（如 CAM_LEFT/正前）低帧率（2–5fps）、低分辨率/不编码，仅取帧做 luma 分析；
- 每帧调用 `MotionDetector.isAbnormal(...)` 或 `hasMotion(...)`（现有阈值 motionThreshold=8/anomalyThreshold=45，需台架标定）；
- 检测到异常 → `sentry.onMotion(now, 1.0)` → ACTIVE → 停止待机取流，启动正式录制；事件冷却后回 ARMED 再恢复待机；
- 关键问题：低帧率取流是否仍能拿到 lumaGrid（QCarCamJni onFrameDirect 有 lumaGrid；普通 onFrame byte[] 也可算）；相机是否允许与正式录制切换；功耗实测。
### B. H264ByteRingBuffer 环形缓冲（现有准备件）
- 若相机不允许低帧率单独取流，可保持低码率编码到内存环形缓冲（`H264ByteRingBuffer`），解码/取关键帧做移动检测，事件触发时把预缓冲拼进正式录制；
- 复杂度更高，需 MediaCodec 解码/预缓冲拼接；建议 A 验证功耗不达标再做。
### C. 传感器/硬件中断
- 车机震动传感器/加速度计（若系统暴露）做极低功耗唤醒，再由 MotionDetector 确认；需查硬件节点/权限，风险未知。

## 3. 离线可先做的部分（不需车）
1. 在 `RecordingController`/`RecordService` 增加待机取流开关与接口设计（`ACTION_SENTRY_STANDBY_ON/OFF` 或由 SentrySession ARMED 驱动）；先不默认启用（autoSentry 默认 false）；
2. 写 `MotionDetector` 阈值自测（已有 13 项）；增加“待机帧→onMotion”单测/模拟：用合成帧序列驱动一个 `StandbyDetector` 类（纯 Java，接收 byte[]/lumaGrid → 调用 MotionDetector → 输出 score/触发）；
3. 待机取流真正接线需 QCarCamJni 能力确认（帧率/分辨率参数、与录制切换、相机占用）——需实车/台架；
4. 阈值/功耗测试矩阵：不同光照/夜晚/雨/行人/车辆经过的误报/漏报、待机电流/CPU/发热、唤醒延迟。

## 4. 推荐着手顺序
- 先写纯 Java `StandbyDetector` + 合成帧自测（离线可做）；
- 上车后先验证 QCarCam 低帧率取流是否可行/功耗（用现有 RecordService 临时参数或小工具）；
- 可行→接 ARMED 待机→ACTIVE；不可行→评估 H264ByteRingBuffer/传感器；
- 任何情况下保持 fail-closed（检测不可用→不自动录像/或退回手动，不假触发）。
