# C11Dvr v0.1.0-rc.13（离线构建，未装车）

- 大小：759942 B
- SHA-256：d623bcfc3c8d012ce12514e6fe01441b7e7db024c46f5435abc115130c6dc97f
- SAF 配额/水位清理：
  - SafTarget.availableBytes 查询 SAF tree 所在卷可用字节（roots 查询）；
  - SafTarget.trimToQuota：以“可用空间 + 本应用片段占用”近似卷总容量，按 quotaPercent（50–90，默认80）计算本应用上限；超限从最旧 .mp4 开始删（不碰 .mp4.tmp/.broken/正在写段/当前段保护）；无法获知容量时保守不删；
  - RecordService SAF 模式：启动时清理孤儿+配额；每段完成后清孤儿+trimToQuota（保护刚完成段 name）。
- 版本 ersionCode 14 / ersionName 0.1.0-rc.13；离线构建成功；未实车验证/未装车。
