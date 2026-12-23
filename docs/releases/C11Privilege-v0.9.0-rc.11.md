# C11Privilege v0.9.0-rc.11 · 发布候选（c11d 防自毁 + 行驶识别只读遥测）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.11","versionCode":18,"rc":11} -->

> 实车验证：底座稳定，连续 5 次 `/api/exec` 全部走 c11d（31–43ms），c11d/leap_logcat 进程不再被后续 pump 杀掉；新增 11 个只读遥测字段已随实车 raw 事件出现。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.11.apk` | 2,736,928 B | `54c13b922b7929f9754bdbb728a005fa1d5cffd6509330b0dd0f86b39b936bd5` |
| `SHA256SUMS.txt` | 96 B | `4cd02184054960497ad948121734c22feb6d3117fef0f3ac6d3343bec60e1b00` |
- v18 / `0.9.0-rc.11`；tag `c11privilege-v0.9.0-rc.11`；内置助手更新页/QR 指 v5.2（最终包）。

## 修复：c11d 自毁链 / 可用性误判（实车复现并验证）
实车发现：c11d 由 pump 通过 exec 顶替 `leap_logcat` 拉起；任何后续 pump 的 `logserver close/open` 都会重启日志进程并终止 c11d。同时 c11d 刚启动时一次瞬时探活 false 会让 `/api/info` 持续误报、`/api/exec` 误触发 bootstrap+pump，进一步杀掉 c11d。
1. `C11dChannel.available()`：探活串行化、**不缓存失败**、记录 `lastOkAt/lastLostAt`（消除瞬时 false）。
2. `Sh.run`：c11d 最近 90s 可用过时，c11d 瞬时失败**拒绝回退 pump**（避免 pump logserver 重启杀掉 c11d）。
3. `/api/exec` 与 native SOME-IP 自动 bootstrap：**刚就绪 90s 内不再触发**。
4. SelfCheck 新增“c11d 曾于 HH:mm:ss 就绪后失联（可能被后续 pump 重启日志进程终止）”提示；诊断文本/状态增 `lastReadyAt/c11d.lastOkAt/c11d.lastLostAt`。
5. 保留 rc.9/rc.10 的 pump 阶段返回（df-run/close/open/trigger/outLen/marker）、失败后 echo 自检、ping 具体错误、60s 预算/6轮/12s探活。

### 实车验证
- 安装 rc.11 启动：`c11d=True`、bootstrap `ready=True`、`attempt=1`、`already_available`，自动权限修复。
- 连续 5 次 `/api/exec`（id/echo）：5/5 `channel=c11d`，服务端 31–43ms；c11d pid、leap_logcat pid 均不变；未再触发 pump/第二轮 bootstrap。
- 尚未做完整冷启动（重启车机）复测；待停车后验证。未验证前保留“预发布”。

## 新增：实车行驶识别的只读遥测字段（不涉及任何控制）
来源：2026-12-23 实车 5 分钟行驶采集（1181 帧，0–55 km/h；122/363 raw 事件，19 个动态）解码+相关性分析；详见 `03_逆向分析/fullpack_mine_20261223/drive_capture/`。
- `1108 throttlePositionRaw`（f64，油门踏板位置原始值；实测 0–33.41，与电流/功率/车速同步）
- `10103 odometerKm`（u32，总里程 km；实测 33044→33046，与行驶里程一致）
- `28110 outsideTempC`（f64，车外温度 °C；实测 4–5.5）
- `28158 insideTempC`（f64，车内温度 °C；实测 19.5–20.5）
- `22100 tirePositionRaw`（u32，胎压轮位 0..3 轮播）
- `22107 tirePressureKpaRaw`（u32，单轮胎压；实测 220/225/228，量级 kPa，轮位对应待确认）
- `22109 tireTempCRaw`（u32，单轮胎温；实测 10–12，量级 °C）
- `33110 ptcOutletTempRaw`（u32，PTC 出口温度候选）
- `9121 brakeLampCtrlRaw`（u32，刹车灯控制 0/1；待肉眼对照）
- `14128 adasAebModeRaw`（u32，AEB 模式 5/6；不等同 AEB 触发）
- `14130 adasLkaModeRaw`（u32，LKA 模式 0/1；不等同 LKA 激活）
> 全部只读；带 Raw 的保留未完全标定语义；`remainingRangeRaw` 未收到 301 事件时保持缺省（本车未广播 301）。

## 测试与已知边界
- 离线 JVM：15 组全过；`NormalizerTest` 新增 11 字段订阅与断言。
- 实车：CarTool rc.4 能源页已显示 34 项；油门/胎压/胎温/轮位/刹车灯/AEB/ PTC 等已随 raw 事件出现；慢变字段（里程/车内外温度/LKA）事件到达才填充，重启后可能短暂显示 `—`。
- 未完成：冷启动完整复测；1004/1005 让位→display2 投屏→0 恢复实车视觉验证；氛围灯 16/24 色板实测。
