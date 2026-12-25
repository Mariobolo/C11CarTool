# DVR 外置 SSD 检测失败与 SAF 改造设计（2026-12-25 上机实测）

## 1. 实测根因
- 车机 SSD/U盘已挂载：`/dev/block/vold/public:8,1 on /mnt/media_rw/Udisk type vfat (rw,... uid=1023,gid=1023,fmask=0007,dmask=0007)`；`sm list-volumes`：`public:8,1 mounted 874A-1413`。
- 但 `/storage` 只有 `emulated`、`self`；**没有 `/storage/Udisk`、`/storage/udisk`、`/storage/874A-1413`**。
- `/mnt/runtime`、`/mnt/media_rw` 对 shell/app 不可见（Permission denied）。
- `StorageLocator.probe()` 只探：`getExternalFilesDirs()` 非 emulated 目录、`StorageManager.getStorageVolumes()` 的 `/storage/<uuid>`、`/storage` 下挂载点 → 全部落空 → 界面“外置存储不可用，录制已禁用”。
- DVR `RecordingActivity` 目前只有“重新检测外置存储”，**没有 SAF 选择按钮**；`SafCopyHelper` 只是复制辅助类，未接 UI/录制落盘链路。README 的“SAF 放开用户选择”仍未实现。

## 2. 方案对比
### A. 正式：SAF 目录选择 + 写入适配（推荐，工作量大）
- UI：`RecordingActivity` 增加「选择外置目录（SAF）」按钮 → `Intent.ACTION_OPEN_DOCUMENT_TREE`（`FLAG_GRANT_READ_URI_PERMISSION|WRITE|PERSISTABLE`）；`takePersistableUriPermission`；保存 tree URI 到 `RecordingStore`；显示当前 SAF 目录与可用空间（DocumentFile）。
- 落盘抽象：目前 `MediaCodecFrameSink`/`SafeMp4Writer` 全是 `java.io.File`（FileOutputStream、rename、listFiles、delete、length）。需引入 `OutputTarget` 接口（createTmp/append/write/finalize/abort/list/delete/length），提供：
  - `FileTarget`（现有外置卷路径）；
  - `SafTarget`：`DocumentsContract.createDocument` 创建 `name.mp4.tmp`，`ContentResolver.openOutputStream` 写，`DocumentsContract.renameDocument` 改名 `.mp4`；`abort` 删除或改名 `.broken`；查询 DocumentFile 大小/列表。
- `MediaCodecFrameSink`（含切段/close/abort/rotate）与 `SafeMp4Writer`、`RecordingController`、`StorageJanitor`、`PlaybackActivity` 逐步改为 target 抽象；`RecordingStore` 记录 SAF tree URI。
- 安全：用户显式选 SAF 才启用；不自动降级写内部；无 SAF/卷缺失 → 拒绝录制；清理只操作本应用创建的文档。
- 预计：2–4 天（需实机反复验证切段/断电/播放）。

### B. 仅测试：DFX root 临时暴露（今天可做 P0 烟测，非正式）
- 用 c11d/DFX root 创建 `/storage/emulated/0/Android/data/com.c11.dvr/files/recordings` 的 bind mount 到 `/mnt/media_rw/Udisk/C11Dvr`，或把 `/mnt/media_rw/Udisk` bind 到 app 可访问目录；
- 风险：SELinux/sdcardfs 权限、U盘拔插后 mount 残留、写入路径语义变内部；**仅临时、测完卸载**；不写入正式发布。
- 不推荐作为车友方案。

### C. 更换会被系统暴露为 `/storage/<uuid>` 的 U盘/SD（现场最快）
- 某些 U盘/文件系统（exFAT/NTFS 支持）在车机 ROM 上会被 vold 正常挂到 `/storage/<uuid>`；当前 vfat 卷未被暴露；可换盘/换文件系统测试。
- 车机若有 USB 存储设置/授权弹窗，也需检查。

## 3. 当前决定
- 正式方案做 A（SAF）；在完成前 DVR 维持“未检测到外置存储 → 拒绝录制”（红线：不写内部）。
- 今天 P0 烟测：已验证 T4 无存储拒绝、T9 exported/BootReceiver 安全；T1/T2/T3/T6/T7 需 B 临时暴露或 C 换盘后再做。

## 4. 验证点（A 完成后）
- 用户选 SAF 目录 → 录制 5min → SAF 内出现 `.mp4` 可播；切段/停止/强杀后 `.tmp` 隔离/清理正确；存储满/移除时失败不崩、不写内部；回放/导出可读取 SAF 文件。

## 5. 实施进展（rc.10）
- 已实现 SAF 直写核心（SafTarget/SafeMp4Writer SAF/MediaCodecFrameSink FileDescriptor muxer/RecordService SAF 分支/RecordingActivity SAF 按钮）。
- 未实车验证；SAF 目录的列表/回放/配额清理/自动清理仍待适配（当前只保证录制落盘）。

## 6. rc.12 适配进展
- SafTarget 增加列目录/删除/孤儿清理；PlaybackActivity 支持 SAF 列表/播放/删除；RecordService SAF 启动+分段后清理过期孤儿。
- 仍未做：SAF 配额/水位自动清理（需总容量/删除策略）、重要片段标记、SAF 与底座 /api/record 统一；未实车验证。

## 7. rc.13 配额清理
- 已加 SafTarget.availableBytes/trimToQuota 与 RecordService SAF 启动/分段清理；仅离线构建，未实车验证；SAF 重要片段标记仍未适配。
