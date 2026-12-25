# C11Dvr v0.1.0-rc.12（离线构建，未装车）

- 大小：758102 B
- SHA-256：b4b51d93a42b9d3f92f848e762b22e0e5462b2e1841fafff3de07d21c29473f5
- SAF 列表/回放/清理适配：
  - SafTarget 新增 listChildren/listRecordings/findByName/deleteOrphans（只清超过 grace 的 .mp4.tmp/.mp4.broken，不碰正在写临时/成品）；
  - PlaybackActivity：若 RecordingStore 有 SAF dirUri → 列出 SAF 内 .mp4（名称/大小/时间），播放用 content:// URI + GRANT_READ_URI_PERMISSION；删除走 SAF；SAF 模式隐藏“重要”标记（底座配额/重要标记不适用）；
  - RecordService SAF 模式：启动时与每段完成后清理过期 SAF 孤儿；
  - 已知仍未做：SAF 模式自动配额/水位清理（总容量获取/删除策略待设计）、重要片段标记/底座 /api/record 不覆盖 SAF；仅离线构建，未实车验证。
- 版本 ersionCode 13 / ersionName 0.1.0-rc.12。
