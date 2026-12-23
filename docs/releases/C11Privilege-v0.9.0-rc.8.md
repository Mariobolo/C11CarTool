# C11Privilege v0.9.0-rc.8 · 发布候选（c11d 自动预热修复：60s pump 预算 + 6 轮 + 完整失败诊断/复制）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.8","versionCode":15,"rc":8} -->

> RC / prerelease，老 debug 签名。车友反馈：开机自动预热 c11d 12 轮满仍停在黄色 pump；提示“15~25s 自动激活”不准确、失败后没有可反馈信息。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.8.apk` | 2,730,932 B | `0da8acdd6e92006a2bd2f61cedfb081a4bf424950bedd61e131aebbbecc06b5f` |
| `SHA256SUMS.txt` | 95 B | `cd8cedb4bfbee15989dafa8f782ae9829b2cb3dd9ce42fb1d23aa8185a64f3d5` |
- v15 / `0.9.0-rc.8`；tag `c11privilege-v0.9.0-rc.8`；已内置助手 v5.0（哈希一致）；二维码/URL 指 v5.0。

## 查到的逻辑问题与修复
1. **pump 预算只有 30s 太紧**：旧 `C11dBootstrap` 调 `Sh.run(cmd, 30000L)`，`PumpBudget` 把 30s 作为预算上限传给 pump；而 pump 内部含 `df-run` HTTP + `logserver close`（最多 15s 等待）+ 1.8s + `open`（最多 30s）+ 9s + `trigger`（最多 60s）+ 最多 20s 轮询。30s 预算可能在真正 trigger 前或刚触发时耗尽 → 命令未执行/探活太短 → 每轮看似跑完但 c11d 从未真正启动；旧文案“15~25s”误导，且 12 轮×30s 极长。
   - 现在 bootstrap 用 **60s pump 预算**（`Sh.run(cmd, 60000L)`），让 pump 有机会完整走完 close/open/trigger/轮询；
   - **最多 6 轮**（不再 12 轮空等）；每轮 pump 后额外 **探活 12s**（24×500ms），避免 c11d 稍慢启动被下一轮 pump 的 close/open 打断；
   - **明确命令失败提前停**：pump 返回真实 exit>0（cp/chmod/exec/SELinux 等）时不再机械重试，直接保留现场并 failed；
   - pump busy（被其它程序/BootAdb/日志工具占用）单独记录“未真正执行”，不会误判为 c11d 本身失败。
2. **旧实现丢弃了 pump 的 out/err**：只记 channel/exit/failReason，车友无法反馈。现在每轮记录：通道、exit、failReason、耗时、**pump 输出/错误尾部（480字）**、探活结果；`statusJson` 增加 lastChannel/lastExit/lastFailReason/lastDuration/lastOutput/lastProbe；内存保留最近 24 条尝试日志。
3. **主页诊断展示**：
   - 自检卡片新增 `预热诊断（phase）：<最近一轮 通道/exit/fail/dur/out>` 单行显示，修复中/失败时实时刷新；
   - 新增 **【复制诊断】** 按钮：复制完整文本（版本、bootstrap 状态、token 文件存在/长度（不泄露明文）、c11d.bin 大小、c11d ping、pumpBusy、dfx/c11d asset、最近轮详情、尝试日志、冲突提示）；
   - 失败文案改为准确显示“第 N/6 次、通道/exit/原因/输出尾部”，不再声称 15~25s 必定激活；排队文案说明“每轮 pump 最长 60s，正常约 15–30s”。
4. **冲突说明（诊断文本中附带）**：pump 锁只在底座进程内有效；BootAdb、日志工具、其它写 `/sdcard/.c/run` 或用 DF/logserver 的 App（如某些媒体/车迹/旧工具）可能占用或覆盖，诊断会体现为 pump busy、无输出/无退出标记、或输出异常。若日志含 `Permission denied/SELinux/cannot execute/Address already in use` 等，可直接复制反馈。
5. **氛围灯诊断透明度**：`LeapmotorBridge.setAmbientLight` RGB/a 夹取 0..255；返回增加 `accepted`、`effectConfirmed:false`、`note`（Binder transact 接受不等于肉眼生效，取决于车型硬件/车机氛围灯开关/亮度/主题模式；status 仅回读参考）；避免旧版仅凭 transact 成功显示 success 让人误判。

## 验证与限制
- clean 构建成功；APK 2,730,932 B；dex 含“复制诊断/预热诊断/pump 被占用/effectConfirmed”；15 组离线 JVM 全过；**未实车验证**（车锁/哨兵 ON）。
- 待实车确认：60s 预算下首轮 pump 是否成功拉起 c11d（正常车机预期 15–35s）；若失败，复制诊断可定位是 pump busy、未触发（无输出）、c11d 启动失败（stderr/SELinux/权限）还是旧进程 token 冲突；其它 App 冲突需结合车友现场日志进一步确认。
