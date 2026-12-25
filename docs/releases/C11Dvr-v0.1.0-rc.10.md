# C11Dvr v0.1.0-rc.10（离线构建，未装车）

- 大小：750602 B
- SHA-256：eab8d1002de5f87a05ed41ff25c29e8bb1cab82fd14935bb71a7a12632edd807
- SAF 直写外置存储（针对 ROM 不暴露 /storage/<uuid> 的 SSD/U盘）：
  - 新增 SafTarget（DocumentsContract 创建/改名/删除/大小/可写探测）；
  - SafeMp4Writer 新增 SAF 模式：创建 
ame.mp4.tmp Document → MediaMuxer(FileDescriptor) 直写 → rename .mp4；失败/中断隔离 .broken 或删除，不写内部缓存；
  - MediaCodecFrameSink 新增 (Context, Uri) 构造：open/rotate 使用 SAF writer + FileDescriptor muxer；File 模式保持原逻辑；
  - RecordService.startRecording：优先读 RecordingStore 的 SAF dirUri，SafTarget.canWrite 通过则走 SAF 模式（跳过 StorageLocator/File 历史/孤儿清扫/janitor），否则走原外置卷自动探测；
  - RecordingActivity：新增「选择外置目录（SAF）」按钮（复用已有 pickDirectory/onActivityResult/RecordingStore.saveDir）；refreshAll 显示 SAF 目录并允许录制（不再强制 StorageLocator）。
- 已知未完成：SAF 模式下列表/回放/配额清理/自动清理仍走 File 版（SAF 目录内文件暂不自动清理/回看，需后续适配）；未实车验证；仅离线构建。
- 版本 ersionCode 11 / ersionName 0.1.0-rc.10。
