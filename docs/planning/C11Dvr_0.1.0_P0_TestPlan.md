# C11Dvr 0.1.0 P0 实机测试清单（rc.5 基线）

> 目标：验证 P0 稳定化/安全修复后可以发更新中心 0.1.0。全程**驻车/台架**、有人在场；不驾驶中操作；不改 SELinux；不写系统分区。  
> 前置：车机在线（本地热点或远程 ADB）、C11Privilege 正常（`/api/info` 可读）、DVR rc.5 已安装（`versionName=0.1.0-rc.5`）、外置 U 盘/SD 可写、记录当前版本/哈希。
> 证据只收必要日志：`adb logcat -s DvrSvc C11DVR AndroidRuntime`；不要整段 dump 无关 logcat。

## 用例与验收

| ID | 场景 | 步骤 | 通过标准 |
|---|---|---|---|
| T0 | 安装/启动 | 安装 rc.5 → 打开 C11 行车记录 → 授予存储/悬浮等所需权限 → 检查前台通知 | 正常启动；通知显示录制；无崩溃/ANR；`dumpsys activity services com.c11.dvr` 有 RecordService |
| T1 | 单路冷启动 5min | 外置存储就绪，单路录制 5 分钟，停止 | 至少 1 个可播 MP4；正常 finalize；无 `.tmp` 残留（除正在写段）；CPU/内存无持续增长；无 FATAL |
| T2 | 多路 4 路 5min | 选择四路/多路录制 5 分钟 | 各路文件可播；CPU/发热在可接受范围；无 watchdog 误触发（帧间隔<8s）；停止后全部 finalize |
| T3 | 强杀/断电保护 | 录制 15s 后 `am force-stop com.c11.dvr`（或 `kill -9`；断电用台架开关）；重启 DVR/重新扫盘 | 旧成品仍可播；残留 `.tmp` 被隔离 `.broken` 或清理；不出现冒充成品坏文件；服务状态不卡死 |
| T4 | 外置存储缺失 | 拔掉 U 盘/SD（或选不可用卷）后启动录制（含开机自启路径） | 拒绝录制并提示；**不向内部共享存储写任何录像**（检查 `/storage/emulated/0` 无新视频）；前台通知撤掉、服务停止；autoBoot 最多等待 60s 后放弃 |
| T5 | 存储满/配额 | 用 `quotaLimitMb` 或填盘触发清理/配额水位 | janitor 删旧片段但不删正在写段；录制继续或安全停止；无崩溃；水位/配额日志正确 |
| T6 | 相机被占用 | 先让环视/其他相机 App 占流，再启动 DVR；或在录制中抢占 | 启动失败走 `failStartAndStop`（通知撤、服务停、无僵尸）；或运行中 onError 自动停止并 finalize；不崩 |
| T7 | 无帧看门狗 | 模拟相机无帧（如权限/流被占/停流）保持 >10s | 约 8–12s 内日志出现 `M2 看门狗`，自动停止并 finalize；通知消失；不残留假“录制中” |
| T8 | 前后台/息屏 | 录制中切桌面/息屏/回 DVR | 前台服务继续录；通知在；无被系统杀；回界面状态一致 |
| T9 | 服务暴露面 | `adb shell am start-foreground-service -n com.c11.dvr/.rec.RecordService`（外部 uid shell 直接启动）；`am broadcast -a com.test.X -n com.c11.dvr/.BootReceiver` | 外部直接启动被拒（exported=false）；非 BOOT_COMPLETED 广播被 BootReceiver 忽略并记日志；应用内正常启动不受影响 |
| T10 | 更新中心/回滚 | 通过更新中心安装/升级/回滚 0.1.0 | 安装成功、版本正确；回滚旧版可用；不丢录像目录配置 |

## 日志/取证命令（示例）
```powershell
$adb='C:\Users\Mario\AppData\Local\Android\Sdk\platform-tools\adb.exe'
& $adb -s <adb> logcat -c
# 测试期间另开窗口只收 DVR 关键 tag
& $adb -s <adb> logcat -s DvrSvc C11DVR AndroidRuntime
& $adb -s <adb> shell "dumpsys activity services com.c11.dvr | head -60"
& $adb -s <adb> shell "ls -la /storage/udisk* /mnt/media_rw/* 2>/dev/null | head -40"
```
- 文件可播性：把成品 MP4 拉回 PC，用 ffprobe/播放器验证时长、分辨率、可拖动；断电测试记录“最后可播文件 + 残留 tmp/broken 处理结果”。
- 不把完整 logcat/视频上传公共渠道；车架号/位置等敏感信息脱敏。

## 阻塞项（全部通过才发 0.1.0）
- T4 红线不通过（写内部存储）→ 阻塞；
- T1/T3/T6/T7 任一出现崩溃、僵尸通知、不可播坏文件 → 阻塞；
- T9 外部可直接拉起服务/广播触发 → 阻塞；
- 其余问题记录到 issue/backlog，可带已知限制发布但必须在 release note 明示。

## 当前基线
- 代码：C11Dvr `0.1.0-rc.5 / vc6`（离线构建 735,950 B / `359694f2…`）；rc.1–rc.5 改动见各 release note。
- 未做：M2 自动重启/断流恢复（当前只安全收尾）；SentrySession 自动布防；SAF 完整落地；BEV 标定；60min 烤机（T2 可先 5min，再扩 60min）。
