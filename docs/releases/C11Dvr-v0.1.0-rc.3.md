# C11Dvr v0.1.0-rc.3（离线构建，未装车）

- 大小：734362 B
- SHA-256：1c11f895fe1f87b99afad0eff79f16722001eebf45a8263212f870e5895bbcb2
- P0 修复：RecordService.startRecording() 启动失败收尾：
  - controller.start()/startMulti() 抛异常或返回失败时，统一走新增 ailStartAndStop()：置 running/sRunning=false、清 pendingAutoBoot/自动重试、移除 powerPoll、stopJanitor、调用 controller.stop() 释放取流/编码线程、撤前台通知并 stopSelf；避免“启动失败但服务仍在前台/状态卡死/异常崩服务”。
  - 版本 ersionCode 4 / ersionName 0.1.0-rc.3。
- 构建：gradle assembleDebug --offline（NO_NATIVE=1）成功。
- 待完成 P0：外置/SAF 无存储不降级写内部验证、冷启动 5min+强杀 MP4 可播、相机占用/前后台矩阵；通过后发更新中心 0.1.0。
- 未装车。
