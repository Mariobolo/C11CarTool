# C11Dvr v0.1.0-rc.1（离线构建，未装车）

- 大小：734318 B
- SHA-256：8ebf0e3c9b9becab108bd71b8086bd5985713a0e1ad2ce6a274aad9164f66c69
- P0 安全加固：
  - AndroidManifest：RecordService ndroid:exported="true" → **alse**（仅应用内部显式启动，禁止任意应用带 extras 拉起录制/哨兵；原注释“支持 adb am 带 camera/multiCam extras 启动”不再适用于发布构建，调试需 debuggable 构建或临时改回）；
  - BootReceiver.onReceive：仅接受 ndroid.intent.action.BOOT_COMPLETED / QUICKBOOT_POWERON，其它 action 直接忽略并记日志，防止显式广播触发自启；
  - 版本 ersionCode 2 / ersionName 0.1.0-rc.1。
- 构建：gradle assembleDebug --offline（NO_NATIVE=1）成功。
- 待完成 P0：RecordService.onStartCommand 参数/调用方审计、录制主链异常清理、外置/SAF 无存储不降级写内部、冷启动 5min+强杀 MP4 可播；通过后再发更新中心 0.1.0。
- 未装车。
