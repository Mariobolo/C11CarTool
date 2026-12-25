# C11Dvr v0.1.0-rc.2（离线构建，未装车）

- 大小：733366 B
- SHA-256：3305dc3d00ed6cd7ee1f9f5dcd7beefdad2dd9ffea35a8b246251226777caab1
- P0 防御加固（在 rc.1 exported=false + BootReceiver 白名单基础上）：
  - RecordService.onStartCommand：null intent 不再默认启动录制（直接忽略，START_NOT_STICKY）；
  - 调试 extras 范围校验：segmentMs 仅 0 或 2000–600000ms；quotaLimitMb 0–262144MB；direct 仅 -1/0/1；camList 仍由 parseCamList 校验；越界记录日志并回退默认；
  - 版本 ersionCode 3 / ersionName 0.1.0-rc.2。
- 构建：gradle assembleDebug --offline（NO_NATIVE=1）成功。
- 待完成 P0：录制主链异常清理/重试、外置/SAF 无存储不降级写内部验证、冷启动 5min+强杀 MP4 可播、相机占用/前后台测试矩阵；通过后再发更新中心 0.1.0。
- 未装车。
