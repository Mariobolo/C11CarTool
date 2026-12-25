# C11Dvr v0.1.0-rc.6（离线构建，未装车）

- 大小：737130 B
- SHA-256：8c9fbcccd0baddf5ddcad2a141f7dde320874405df61699cde65b576832821fb
- M2 有界自动恢复：看门狗无帧/录制中 onError 触发收尾时置 estartPending=true；doStopWork() 在 finalize 完成后，如未销毁且 utoRestartCount < 3，延迟 2s 自动 startRecording()（最多 3 次）；超过上限或已销毁则停服务。
  - 用户 ACTION_STOP / 新显式 START / 开机启动 / 启动失败 / onDestroy 均清 estartPending 与计数；ACC 停止不重启；
  - 启动失败（failStartAndStop）不进入自动重启循环；
  - 自动重启期间保持前台服务，不 stopSelf；日志 M2 自动重启录制 attempt N/3。
- 版本 ersionCode 7 / ersionName 0.1.0-rc.6；离线构建成功。
- 未实机验证：自动重启/看门狗真机触发待测；未装车。
