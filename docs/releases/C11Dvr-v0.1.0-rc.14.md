# C11Dvr v0.1.0-rc.14（离线构建，未装车）

- 大小：760918 B
- SHA-256：3b2a2f1d524b5698d85831d8c73814a0d388657504149a139b7eecd22616ac9e
- S2 离线组件：新增 StandbyDetector（MotionDetector 包装：feedFrame/feedGrid → 触发/score/lastMotionAt/reset）；纯 Java 自测 	ools/StandbyDetectorSelfTest.java 10/10 通过（基线不触发、变化帧/网格触发、复位后重新基线）；尚未接入 RecordService ARMED 待机取流（需 QCarCam 低帧率/台架验证）。
- 版本 ersionCode 15 / ersionName 0.1.0-rc.14；离线构建成功；未装车。
