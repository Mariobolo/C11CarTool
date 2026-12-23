# C11Privilege v0.9.0-rc.9 · 发布候选（c11d 诊断 hotfix：pump 阶段返回 + echo 自检 + ping 具体错误）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.9","versionCode":16,"rc":9} -->

> 针对车友 rc.8 诊断：每轮 pump 约 31s、exit=-1、exit_code_unknown、无输出/无 marker、探活 no_pong。需进一步区分“pump 触发没执行脚本”与“c11d 已响应但非 pong/未监听”。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.9.apk` | 2,733,640 B | `69c7c95ba9eb0fab056477788e2fed16ef965fb7ba30be755e23df8e01e931c1` |
| `SHA256SUMS.txt` | 95 B | `013ca00d524980cdb6f3ea026bfa5783eb4f11f6ca5b256a65b61bd3fc45198d` |
- v16 / `0.9.0-rc.9`；tag `c11privilege-v0.9.0-rc.9`；已内置助手 v5.1（哈希一致）。

## 从车友 rc.8 日志得到的结论
- 每轮 `pump duration≈31.0s`：pump 流程实际走到 trigger 后 20s 轮询超时（不是 60s 预算截断），`exit=-1 / exit_code_unknown / out 空 / 无 marker`。
- `lastOutput` 实际是 pump 自己的错误文本；命令本身没有任何输出/退出标记。
- `tokenFile exists len=48` 正常（c11d g_token[512]，genToken 就是 48 字符）；`c11d.bin 24832 B` 与 asset 一致；`pumpBusy=false` 仅代表本进程内无并发 pump，不排除外部 App 占用/覆盖 `/sdcard/.c/run`。
- 可能分支：A) pump 的 trigger 未执行脚本（DF/hook/logserver/运行脚本被覆盖或外部占用）；B) c11d 已 exec 但挂住/未监听/监听但 token 不符（需要 ping 具体 error）；C) c11d exec 环境失败（stderr 没进入 outFile）。

## rc.9 新增诊断（不改业务路径）
1. **PumpChannel 阶段诊断** `lastStage()`：记录每次 pump 的 `df-run / logserver close / open / trigger` 返回、`outFile id、outLen、marker=none|exit`；`C11dBootstrap` 每轮日志追加 `stage=[...]`，`diagnosticText` 输出 `lastPumpStage`。
2. **失败后 pump echo 自检（仅失败路径）**：第一轮失败后自动执行一次 `Sh.run("echo C11_PUMP_PROBE_OK", 60000L)`：
   - 若 echo 都没有正常 marker/输出 → 立即 `failed`：`pump 通道自检失败：echo 未返回（DF/trigger 冲突或外部占用）`，不再空跑后续轮次；`lastPumpProbe` 含通道/exit/fail/耗时/输出/stage；
   - 若 echo 成功但 c11d 命令仍无输出 → 集中在 c11d 启动/exec/token/端口问题，继续后续轮次并保留现场。
3. **ping 具体错误** `lastPingDetail`：探活失败后调用 `C11dClient.ping()` 记录 `error=unauthorized`（c11d 在跑但 token/旧实例不符）、`ConnectException: Connection refused`（45110 无监听）、`SocketTimeoutException`（监听但卡死）等，不再只有 `no_pong`。
4. 诊断文本新增 `lastPingDetail / lastPumpStage / lastPumpProbe`；主页单行与【复制诊断】同步。
5. 继承 rc.8：60s pump 预算、6 轮、每轮探活 12s、真实 exit>0 失败提前停、主页预热诊断+复制、氛围灯 accepted/effectConfirmed/note、rc.7 H5 占位等全部保留。

## 车友下一步
1. 安装 rc.9（或助手 v5.1）后再复现一次；失败后点底座主页【复制诊断】发出新日志（重点看 `lastPingDetail / lastPumpProbe / lastPumpStage`）。
2. 判读：echo 自检失败 → pump/DF/logserver/trigger 冲突，看 stage 中哪一步返回异常、是否有其它程序占用；echo 成功 + ping `unauthorized` → 旧 c11d 实例/ token 不一致；`refused` → c11d 未监听（exec 失败/未触发）；`timeout` → 监听卡死。**未实车验证**，结论以新车友日志为准。
