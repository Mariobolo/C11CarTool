# C11Privilege v0.9.0-rc.12 · c11d 防自毁 + 行驶识别只读遥测 + 按轮位 TPMS

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.12","versionCode":19,"rc":12} -->

> 本版整合：c11d 自毁链修复（rc.10/rc.11 实车验证）、11 个行驶识别只读遥测（rc.11 实车验证）、**按轮位稳定的四轮胎压/胎温**（rc.12；2026-12-24 手机读数核对）。全部只读数据，不涉及任何车控写入。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.12.apk` | 2,737,280 B | `7bbad7cb308f48e277ede27c4d3b7126d68265d81fe1aeda4eb76d682f348f0c` |
| `SHA256SUMS.txt` | 96 B | `90acaa84c5528b814a6854e2643cfa3317c67ebc025a0ab27eceb9daec32dc8e` |
- v19 / `0.9.0-rc.12`；tag `c11privilege-v0.9.0-rc.12`；更新页/QR 已指向助手 v5.3。

## 修复：c11d 自毁链（实车验证）
- c11d 由 pump 通过 exec 顶替 `leap_logcat` 启动，后续任何 pump 的 `logserver close/open` 都会重启日志进程终止 c11d；瞬时探活 false 会让 `/api/exec` 误触发 bootstrap+pump 再次杀掉 c11d。
- `C11dChannel.available()`：探活串行化、**失败不缓存**、记录 `lastOkAt/lastLostAt`。
- `Sh.run`：c11d 最近 90s 可用过时，c11d 瞬时失败**拒绝回退 pump**。
- `/api/exec` 与 native SOME-IP 自动 bootstrap：刚就绪 90s 内不再触发。
- SelfCheck 提示 c11d 曾于 HH:mm:ss 就绪后失联；诊断追加 `lastReadyAt/c11d.lastOkAt/c11d.lastLostAt`。
- 实车：rc.11 安装后 `attempt=1 already_available`；连续 5 次 `/api/exec` 全部走 c11d（服务端 31–43ms），c11d/leap_logcat 进程保持不变。

## 新增：行驶识别只读遥测（11 个）
`throttlePositionRaw(1108,f64)`、`tirePositionRaw(22100,u32)`、`tirePressureKpaRaw(22107)`、`tireTempCRaw(22109)`、`outsideTempC(28110,f64)`、`insideTempC(28158,f64)`、`ptcOutletTempRaw(33110)`、`odometerKm(10103)`、`brakeLampCtrlRaw(9121)`、`adasAebModeRaw(14128)`、`adasLkaModeRaw(14130)`。
- 两轮实车采集（2026-12-23/24，合计约 12 分钟行驶，车速 0–83.1km/h）：油门 0–52.66、总里程 33044→33051、车外 1.0–5.5°C、车内 19.5–29.0°C、胎压 203–228kPa、胎温 0–12°C、刹车灯 0/1 等。
- 带 `Raw` 的保留未完全标定语义；`AEB/LKA mode` 不等于功能触发；仅只读。

## 新增（rc.12）：按轮位稳定的 TPMS 遥测
- `22100` 轮位游标把紧随的 `22107/22109` 归位，新增 `tirePressurePos0..3KpaRaw`、`tireTempPos0..3CRaw`（8 个字段）。
- 2026-12-24 手机胎压读数核对：左前 222kPa/6°C、左后 214/8、右前 222/6、右后 225/7。
  - 有序 SSE 实测：pos0=222/7°C、pos1 压力事件稀疏/6°C、pos2=214/9°C、pos3=222→225/8°C。
  - **pos2=左后、pos3=右后确认**；pos0/pos1=前轴（按常规 0=左前、1=右前；因手机两前轮读数相同，前轴左右仍待单侧对照确认）。
  - 原始胎温普遍比手机高约 1°C（手机取整/缓存或传感器量化）；压力一致。
- `NormalizerTest` 新增订阅/断言；15 组离线 JVM 测试全过。

## 已知边界
- 冷启动完整复测、1004/1005 让位在实车的最终视觉确认、CarTool rc.7 overlay 顶层投屏实车验证待车机在线后进行。
- `remainingRangeRaw` 仍依赖 301 事件；本车两轮采集均未收到 301，字段为空不是映射 bug。
