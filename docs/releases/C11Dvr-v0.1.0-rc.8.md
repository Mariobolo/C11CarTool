# C11Dvr v0.1.0-rc.8（离线构建，未装车）

- 大小：901530 B
- SHA-256：ca931cabcfd4f1d8f2a3b7aca0fc6f532d5b90ad90f148a66bf4a8cd860dcb1b
- S1 SentrySession 接入 RecordService（默认关闭 autoSentry=false，不改现有手动录像）：
  - 新增内部 ACTION_SENTRY_START/STOP（exported=false；只改 SharedPreferences c11_dvr_sentry/autoSentry，不直接启动/停止手动录像）；
  - RecordService 每 1s 轮询：Settings.Global strCarVehicleLock/gear_level/camera_acc_sts + DvrBase.liveSpeedKmh()（/api/state?source=live）；未知输入 fail-closed；
  - ACTIVE → 启动录制（仅当未在录制）；离开 ACTIVE（解锁/ACC ON/非驻车/关闭/FAULT）→ 停止由哨兵启动的录制；手动录像不被哨兵误停；
  - DvrBase.liveSpeedKmh() 只读，不可用返回 NaN（不当 0）；
  - onDestroy 停哨兵轮询线程并关闭 SentrySession；启动失败 failStartAndStop 清 sentryDriven；
  - 低功耗待机/移动检测/预缓冲仍为 S2 后续；S1 先只做状态机接线与安全启停（ARMED 不录像，ACTIVE 需由 onMotion 触发，当前尚未接 MotionDetector）。
- 版本 ersionCode 9 / ersionName 0.1.0-rc.8；离线构建成功；未实车验证/未装车。
