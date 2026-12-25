# C11Dvr v0.1.0-rc.5（离线构建，未装车）

- 大小：735950 B
- SHA-256：359694f2172d5a639beba767a77327e397cd9c74f83b82cca66bda154e1189ff
- M2 最小看门狗：RecordingController 记录 lastFrameElapsedMs（启动成功时置起点，onFrame/onFrameDirect 更新）；RecordService 每 2s 检查，运行中超过 8s 无新帧（含启动后一直无帧）→ 日志 + stopRecording(false) 停止并 finalize，避免假录制僵尸状态；启动/停止/销毁清理 watchdog 回调。
- 自动重启/断流恢复策略留后续（先安全收尾，不盲目重启）。
- 版本 ersionCode 6 / ersionName 0.1.0-rc.5；离线构建成功；未装车。
