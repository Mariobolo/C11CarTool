# C11Dvr v0.1.0-rc.9（离线构建，未装车）

- 大小：745734 B
- SHA-256：a1f4f24d462b6c2fc4b39d75504509214c228ff9d8b27032f36777e1905d88ba
- S2 部分：新增内部 ACTION_SENTRY_MOTION（com.c11.dvr.rec.SENTRY_MOTION，exported=false）向 SentrySession.onMotion 注入 score=1.0，用于端到端验证 ARMED→ACTIVE→录像→冷却→ARMED；仅 autoSentry 开启且 ARMED 时生效。
- 尚未实现：ARMED 低功耗待机取流 + MotionDetector 自动检测（需相机/台架实测）；当前自动触发仍不可用，SENTRY_MOTION 仅测试注入。
- 版本 ersionCode 10 / ersionName 0.1.0-rc.9；离线构建成功；未装车。
