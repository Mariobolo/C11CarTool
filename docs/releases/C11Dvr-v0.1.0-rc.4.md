# C11Dvr v0.1.0-rc.4（离线构建，未装车）

- 大小：734986 B
- SHA-256：37e50fcca4c7a0ad613bc52cc6903c9bf5cd5b2862d17de5080af1ba37b0f62d
- P0 修复：录制中底层错误不再只记日志——RecordService 的 onError 回调在 unning && !stopping 时主线程触发 stopRecording(false)，主动停止并 finalize 已写片段，避免“通知显示录制中但无帧”的僵尸服务；自动重启/断流恢复留给 M2 看门狗后续实现。
- 版本 ersionCode 5 / ersionName 0.1.0-rc.4。
- 构建：gradle assembleDebug --offline（NO_NATIVE=1）成功。
- 未装车。
