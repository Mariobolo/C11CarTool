# C11Suite 接口协议规范

> 版本 v1.6 · 2026-12-19（v1.0 初版 2026-12-11）
> **本文定义所有接口的格式、鉴权、错误码。加/改 API 必读。**
> 2026-12-18 更新：v1.4 增补固定车控 `/api/car/catalog|control`（§3.17；已上机受控验证，随 exp.6 发布）；v1.3 为 `/api/grant` 离线重写（[GRANT.md](GRANT.md)）；v1.2 补全路由、token 收口与 ActiveLink v1；v1.1 补 12-16 实测与熔断/自启状态。
> 2026-12-19（已随 v0.1.6-exp.8 发布）：§3.16 ActiveLink 多应用分发增强（共享事件帧、遥测模板、`lastSeq` 短窗重放、`hello.signals`、`overflow`/`replay_gap`、默认 64 会话/256 队列）；§3.8 `/api/state` 回退采样单飞合并；详见 [ACTIVELINK_V1.md](ACTIVELINK_V1.md) §4.4/§8.1。exp.7 及更早不含本次增强。
> 2026-12-19（已随 v0.1.6-exp.8 发布；部分实车验证）：§3.18 `/api/boot-adb` 开机快速 ADB 第一版（复用内置 dfx/DF 快速原语与厂商 `system_sdk_service`，就绪轮询、不走慢 pump 的 1.8s+9s 固定 sleep、不沿用 90s 一次性延时；默认启用、`op=disable` 持久关；详见 [BOOT_ADB.md](BOOT_ADB.md)）。手动 `force=1` 实车成功 8.803s；真实重启 receiver/worker 实跑；**开机自动 wifiadb 0→1 冷启动未隔离验证**（测试车重启后 ADB 来自车主侧自动脚本）。

---

## 一、通用约定

### 1.1 传输

| 项 | 值 |
|---|---|
| 协议 | HTTP/1.1 |
| 编码 | UTF-8 |
| 响应格式 | JSON |
| 连接 | `Connection: close`（短连接，实测 4.4ms 足够）|

### 1.2 端口分配（固定，不得随意改）

| 应用 | 端口 | 说明 |
|---|---|---|
| C11Privilege | **8092** | 权限底座 |
| C11CarTool | 8080 | 主工具 Web 中控 |
| C11Dvr | 8090 | 行车记录 |
| C11Media | 8091 | 媒体方控 |

**端口冲突处理**：启动时若端口被占用，依次 +1 探测（最多 8 次），并在 `/api/info` 返回实际端口。

### 1.3 响应结构

**成功**：
```json
{"success": true, ...业务字段...}
```

**失败**：
```json
{"success": false, "error": "错误描述", "code": 错误码}
```

**★ 强制**：所有响应必须含 `success` 字段。

---

## 二、鉴权（2026-12-18：敏感接口统一每日 token；只读接口暂开放，车控例外）

### 2.1 敏感/写入/执行接口强制当前每日 token；只读查询暂开放，`/api/car/*` 全强制

> 用户原话："我不太想用 token 来限制第三方的权限使用，
>  毕竟几个人都是有经验的技术人员，其他人不会编程的也不会乱用"

> **2026-12-18 安全收口（已随 exp.6 发布并上机验证）**：
> - **强制当前每日 token**（`?t=<token>` 或 `X-C11-Token`；ActiveLink POST 用 JSON `token`；缺失/错误 → HTTP 401）：
>   `/api/exec`、`/api/someip`、`/api/adb-tn`、`/api/grant`、`/api/df-probe`、`/api/df-run`、`/api/leap-bridge`、`/api/logserver`、**整个 `/api/car` 前缀（连只读 `/api/car/catalog` 也强制，见 §3.17）**；
>   以及带写入/动作参数的 `/api/wheel`（mode/target/key/action/clear/test）、`/api/state?light=...`、`/api/vehicle?set=...|op=...`、`/api/record` 的 dir/high/low/clean/canrecord/mark/del/force 写操作、`/api/fuse?reset=...`；`/api/link/*`（含 `/api/link/feed`）继续强制 token。
> - **只读查询暂保持开放（不含 `/api/car/*`）**：`/api/info`（token 引导入口，返回今日 token）、无 `light` 的 `/api/state`（含 `source=settings|live`）、`/api/vehicle?get=...`、纯读 `/api/record`、纯读 `/api/wheel`、`/api/update`、纯读 `/api/fuse`。`/api/car/*` 单独全强制：服务端只认原始 query 中以 `t=` 开头的段或 `X-C11-Token` 头（不做 URL 解码），由 `AuthToken.valid` 校验当前每日 token；未知 car 子路无/错 token 也先 401。核心再要求原始 query 中 `t` 为 1–128 位十六进制；token 值不进入车控响应、事件或新结构化审计。其余白名单/调用方身份校验仍为后续计划。
> - 客户端：`shared/C11Privilege/BaseClient.java`（以及 C11Dvr `DvrBase`、C11Media `MediaBase/Shell`、C11CarTool `BaseClient` 同步版）会从 `/api/info` 自动读取并缓存当前每日 token（5 分钟，401 自动刷新重试一次）；旧硬编码 `c11debug` 已移除/不再被服务端接受。

**规则**：
- ✅ 敏感/写入/执行接口缺少或传入错误 token → HTTP 401 `{success:false,code:401,error:"invalid token..."}`，写审计日志；
- ✅ 只读接口 token 仍可选/记录审计；`/api/info` 开放以便调用方获取今日 token（因此 token 目前只是统一入口凭证，不是强隔离；后续白名单/调用方校验再加强）；
- ✅ 审计日志记录每次调用的接口/耗时/结果/token 情况；
- ⚠️ 历史硬编码 `c11debug` 不是有效 token（`AuthToken.valid()` 只接受当前每日 token，debug 版同样不接受）；旧客户端请使用更新后的 BaseClient 或自行从 `/api/info` 取 `auth.token`。`/api/info` 本身开放并返回当日 token（供本机客户端引导），因此 token 不是对同机 App 的强隔离；白名单/调用方身份校验是后续工作。

### 2.2 当前边界说明（历史开放模式 + 2026-12-18 token 收口）

1. 能装第三方 APK 到车机的人，技术能力本身足够
2. 不会编程的人不会装我们的 App
3. 车机不是生产环境，最坏重启恢复
4. 审计日志留痕，出问题可追溯
5. 真正风险是 DF 页缓存写 —— 已有熔断 + 需人工确认

> **仍待完成**：白名单/申请方身份校验（当前只靠每日 token，且 `/api/info` 开放可读）、SOME/IP 发布允许列表/风险分级、`/api/exec` 调用方限制、`/api/grant`/ADB 通道修复与高影响授权确认。不要把 8092 暴露到外部网络。
>
> **ACL v0（已随 exp.6 发布；离线单测通过，管理接口上机待逐项验证）**：所有 `/api/*` 调用按 `(client, capability)` 自动记录到可配置允许列表（默认 observe：全放行仅记录；enforce：只执行显式 deny，未知/未列出仍默认允许）；管理接口 `/api/acl/status|list|set|remove|mode|clear` 需当前每日 token；详见 [ACL.md](ACL.md)。Root 管理器式首次使用弹窗（允许/拒绝一次 + 不显眼的始终允许/始终拒绝、必须人工点击）留待正式版。

### 2.3 唯一硬红线

**不在【开机自启】中执行 DF 页缓存写。** 其他都不限制。

### 2.4 危险操作标记

`/api/exec` 对危险命令（reboot / rm -rf / mkfs / setenforce 0 等）返回：
```json
{"dangerous": true, ...}
```
并在日志中记警告。**只标记，不拦截。**

---

## 三、C11Privilege API（端口 8092）

### 3.1 `/api/info` — 状态查询

```
GET /api/info?t=<token>
```

**响应**：
```json
{
  "success": true,
  "app": "C11Privilege",
  "pid": 7139,
  "port": 8092
}
```

### 3.2 `/api/logserver` — 启停 leap_logcat

```
GET /api/logserver?t=<token>&op=open|close|cycle
```

| 参数 | 值 | 说明 |
|---|---|---|
| `op` | `open` | 请求启动（system_sdk_service code 5）；回读要求 `persist.sys.leap.logcat=1` 且 `init.svc.leap_logcat=running` |
| | `close` | 请求停止（code 6）；回读要求 `persist.sys.leap.logcat=0` |
| | `cycle` | 先 close 再 open（默认） |

**响应**：
```json
{
  "success": true,
  "op": "open",
  "before": "0",
  "openOk": true,
  "after": "1",
  "svc": "running",
  "ps": "root 1115 1 68188 ... leap_logcat",
  "verified": true
}
```

**判据（未发布修复）**：`closeOk`/`openOk` 只是 Binder transact 被接受（底层 `SystemSdkBridge` 的布尔恒为 `true`），**不代表已生效**。响应新增 `verified`，仅当 transact 全部接受且回读符合上表时为 `true`；否则 `verified:false` 并附带 `verifiedWhy`（如 `init.svc.leap_logcat=stopped（期望 running）`）。是否真正重建进程仍需结合 `ps` 与 pump 结果判断。

**能力**：拉起 uid=0（`u:r:leapmotor:s0`）的 root 进程。

### 3.3 `/api/leap-bridge` — 跨域 Binder 调用

```
GET /api/leap-bridge?t=<token>[&sync=<svc>][&svc=&desc=&code=&args=]
```

| 参数 | 说明 |
|---|---|
| `sync` | 触发 syncLog（busybox light 方式）|
| `svc` | 服务名 |
| `desc` | 接口描述符 |
| `code` | 事务码 |
| `args` | 逗号分隔的 int 数组 |

**响应**：
```json
{
  "success": true,
  "sync": "transact ok=true replySize=4",
  "services": ["system_log_service", "leap_carinfo_service", "leap_light_service"]
}
```

### 3.4 `/api/df-probe` — DF 前提验证

```
GET /api/df-probe?t=<token>
```

**响应**：
```json
{
  "success": true,
  "spiOk": true,
  "spiValue": 1487996757,
  "socketOk": true,
  "socketPort": 4500,
  "transformOk": true,
  "detail": "selinux= | mgr=OK | SPI=... | UdpSock=4500 | Transform=OK"
}
```

### 3.5 `/api/df-run` — DF 页缓存写

```
GET /api/df-run?t=<token>[&dry=1]
```

| 参数 | 说明 |
|---|---|
| `dry=1` | 只建 IpSec 环境，不执行 native |

**响应**：
```json
{
  "success": true,
  "spiOk": true,
  "spi": 282837760,
  "socketOk": true,
  "encapPort": 46127,
  "senderPort": 40424,
  "transformOk": true,
  "nativePath": "/data/user/0/com.c11.privilege/files/dfx",
  "out": "patched 1792 bytes to /system/bin/crash_dump64+0x0 ..."
}
```

**★ 高风险接口**：会改页缓存。必须停车操作，需人工确认。

### 3.6 `/api/fuse` — 熔断状态

```
GET /api/fuse?t=<token>[&reset=1]
```

**响应**：
```json
{
  "success": true,
  "status": "fused=false reason=- bootmark=READY fast_reboots=0 executed=false succeeded=false",
  "canRun": true
}
```

### 3.7 `/api/exec` — 通用命令执行 ✅

```
GET /api/exec?t=<token>&cmd=<urlencoded>&timeout=10000[&adb=1]
```

**响应（2026-12-16 实测）**：
```json
{"success":true,"dangerous":false,"exit":0,
 "out":"uid=0(root) gid=0(root) groups=0(root) context=u:r:leapmotor:s0 ",
 "err":"","durationMs":19961,"timeout":false,"channel":"pump","ok":true}
```

**★ 状态**：✅ 已实现，**2026-12-16 实测成功**（连续两次：19961ms / 20040ms，exit=0，uid=0 leapmotor，channel=pump）。
**⚠️ 注意**：约 15–25 秒/次（命令泵流程：df-run → close/open → syncLog；触发后最多轮询 20 秒），**不能当实时短接口用**；
调用方需按 30s 以上超时设计，失败可重试一次。曾出现一次失败（"pump: 无输出"），**通但不稳**。

**响应字段（2026-12-21 第四批，源码已提交 `fbb634f`，未发布、未上机）**：
```json
{"success":true,"dangerous":false,"exit":0,"out":"…","err":"","durationMs":…,"timeout":false,
 "channel":"local","ok":true,"incomplete":false,"channelFailed":false,"failReason":null}
```
- `ok` 仅在 `exit==0 && !timeout && !incomplete && !channelFailed` 时为 `true`；否则顶层 `success:false`。
- `incomplete`：结果不完整（如 pump 未收到退出标记），即使 `exit` 恰为 0 也不可当作命令已执行。
- `channelFailed`：通道层失败（如 pump 忙、通道内部错误），不是命令本身的退出码；**仅非 pump 通道的此类失败才允许降级到下一通道重试**（见 `ChannelFallback`）。pump 的忙/预算耗尽/内部异常一律直接返回给调用方，由调用方按 `failReason` 决定是否重试。
- `failReason`：机器可读原因枚举，成功为 `null`：`timeout` / `channel_busy` / `output_incomplete` / `channel_unavailable` / `exec_error` / `exit_code_unknown`。
- `timeout` 查询参数：毫秒，缺省 15000；`<=0` 或 `>300000` 回退 **30000**（`handleExec` 现状）。`local` 通道 `timeout<=0` 不超时。
- `channel` 取值含 `pump` / `local` / `adb`；N-01 修复后 pump 注入脚本以子 shell 隔离 `exit N`（`( cmd ) > out 2>&1; rc=$?; echo MARK$rc >> out`），命令内提前 `exit` 不再吞掉退出标记；尚未在车机复验。
- **pump 预算（2026-12-21 补丁，源码已提交，未发布、未上机）**：`PumpBudget.budgetMs(timeout)` 把正 `timeout` 夹到 **[30000, 60000]ms**，`timeout<=0` 取 60000ms 上限。故默认 `/api/exec`（15000ms）实际预算为 **30 秒**，`timeout=120000` 实际截为 60 秒。第四批初版 `fbb634f` 写成 `timeout<=0 ? 60000 : timeout`，30s 下限 `PUMP_MIN_BUDGET_MS` 仅声明未参与计算，默认只给 15s（短于一次正常泵的 15–25s，易落入 `incomplete`/`channelFailed`）；该偏差已由 `PumpBudget` + `PumpBudgetTest`（29 项）修复覆盖。**同时修掉降级重跑：预算耗尽/异常/忙的 pump 结果不再降级到下一通道，直接返回 `timeout=true, incomplete=true, channelFailed=true, failReason=timeout|channel_busy|exec_error`，避免命令可能仍在后台执行时落到应用 uid 的 local 通道重跑。**第四批前旧实现为「触发后固定给 20 秒读结果、不受调用方 timeout 约束」。

**并发（未发布修复）**：`PumpChannel` 进程内互斥；已有 pump 正在执行时，其它线程的调用**立即**返回
`exit:1`、`err:"pump: 忙（另一条 pump 正在执行）"`、`ok:false`、`channel:"pump"`、`channelFailed:true`、`failReason:"channel_busy"`，**不再并发覆盖 `/sdcard/.c/run`，也不再降级到其他通道重试**（`ChannelFallback`：pump 失败直接返回）。
同一线程内的自调用（pump 内部经 HTTP 调 `/api/df-run` 等）可重入。该锁只覆盖本进程，**不解决** `leap_link` 常驻与 pump 的底层冲突（待上机验证）。

**★ 设计要点**：
- 返回 `channel` 字段（pump / local / adb / bridge），让调用方知道用的是哪条通道
- 不做命令白名单（第三方需要完整权限）
- 但记录审计日志
- 危险命令（reboot/格式化/rm -rf）标记 `dangerous: true` 并记警告

### 3.8 `/api/state` — 车辆动态状态 / 氛围灯 / Settings 22 项

```
GET /api/state[?what=turn|speed|gear|steering|lock][&refresh=1]   # 无 source：vsomeip 本地订阅 CAN（2026-12-17 打通）
GET /api/state?source=settings[&what=<key>]                # Settings.Global 22 项（零权限，实测可用）
GET /api/state?source=someip[&what=<evt>]                  # 读 SdCache（旧 SOME/IP-SD 订阅缓存，已非动态状态来源）
GET /api/state?source=live[&what=...]                      # 只读调试：leap_link 常驻事件流的内存快照/字段年龄（不采样、不 pump）
GET /api/state?light=r,g,b[,a]                             # 氛围灯
```
- **2026-12-17 实测**：无 `source` 的动态状态改走 `VSomeipSampler`（pump 运行 `/dev/vsomeip_sub` → 通过 `/mnt/vsomeip/vsomeip-0` 订阅 vsomeip CAN 36931/36932/group 17424）。实测返回 `turn=off speed=0 gear="2" locked=true steeringAngle=-2.8 steeringTorque=null`（`what=lock` 可单独取 `locked`）。
  - 信号：9106/9107 转向开关、1110 档位、11166 车速（double 已是 km/h）、6106 方向盘角（double 已是°）、9144 落锁 bool；6108/14134 不在 351 表且实收不到，`steeringTorque` 暂为 null。
  - 性能：首次约 40s（含部署+pump），后续约 21s；缓存 15s，`refresh=1` 强制重采。依赖空闲 vsomeip 槽位 `car_main_sub(0x9003)`。
- **2026-12-18 常驻快照快路径（已上机验证）**：`/api/state` 优先读 `leap_link → ActiveLinkFeedServer → VehicleSignalNormalizer → ActiveLinkManager` 的实时快照：
  - 当 `turn / gear / speed / steeringAngle / locked` 全部存在且各自更新时间在 10s 内 → 直接返回实时值（实测单次约 **0.33–0.55s**，不再走 pump）。
  - 当常驻 daemon 已连接/正在启动但字段不全（例如哨兵休眠时 ECU 不发转向/档位/车速/转向角/落锁）：返回**部分快照**，`gear/locked` 用 Settings.Global（`gear_level`/`strCarVehicleLock`）兜底；缺失字段保持 `turn=unknown`、`speed=-1`、`steeringAngle=null`（不编造），且**不回退 pump**，避免与 daemon 争用 `car_main_sub` 槽位。
  - daemon 未运行/未启动时：回退原 vsomeip pump 采样（旧行为，约 20s/次，缓存 15s）。
  - **2026-12-19 工作树（未发布/未上机）**：回退采样加单飞合并——多应用并发请求 `/api/state` 需要回退 pump 时，仅一个线程真正采样，其余等待并共享结果；等待期间若已有请求（含 `refresh=1`）在本请求开始后完成采样，则直接复用该结果，不再各自起泵撞上 pump 互斥。常驻 daemon 活跃时的 live 快照快路径不变；未在车机验证并发耗时。
  - `GET /api/state?source=live` 只读诊断：返回当前 `signals/telemetry/fieldAgeMs/daemonActive`，不触发采样。
- `source=settings` 返回 `{"success":true,"source":"Settings.Global","count":22,"values":{...}}`（gear_level / redlight_state / C11_MUSIC 等）。
- `source=someip` 是旧纯 Java SD 缓存，当前不是动态状态实时来源；`SdCache` 旧路径未通。

### 3.9 `/api/wheel` — 方控按键（12 键 / 三种模式）

```
GET /api/wheel[?mode=pass|forward|custom][&target=<pkg>]
GET /api/wheel?key=<evt>&action=<action>     # 注册映射
GET /api/wheel?test=<evt>                    # 模拟触发（调试）
GET /api/wheel?clear=1
```
**⚠️ 注意**：`handle()` 目前只有 `?test=` 手动触发会调；**无真实事件源订阅回调**（方控真实链路见 `docs` 主题 04）。

### 3.10 `/api/vehicle` — 车辆静态信息（SystemSdkBridge）

```
GET /api/vehicle?get=vin|model|location|address
GET /api/vehicle?set=location|address&val=<value>
```
（2026-12-16 实测 `get=vin` ok）

### 3.11 `/api/record` — 录像生命周期（水位/清理/标记，配合 C11Dvr）

```
GET /api/record [&dir=][&high=][&low=][&canrecord=1][&clean=1][&mark=<clip>&keep=1|0][&del=<clip>&force=1][&clips=50]
```

### 3.12 `/api/someip` — SOME/IP 发布/采样/常驻

```
GET /api/someip?native=1&app=<appName>&event=<evt>&service=<svc>&instance=<inst>&group=<grp>&value=<v>[&prestop=<pkg>]
GET /api/someip?what=<采样模式>&seconds=<n>
```
- 通用发送（含 1004/1005 让位/撤遮罩）：整次 ~30s，触发本身 <1s。
- 2026-12-16：`/api/someip` 发送未在本轮上机验证（12-15 已验证）。

### 3.13 `/api/grant` — 能力授权（ADB shell 执行 + 回读校验）

```
GET /api/grant?pkg=<pkg>&what=nl,overlay,secure&t=<当前每日 token>
```

**2026-12-16 实测（旧实现）**：走 `adb-forced` 通道失败（`okCount:0/3`，adb 通道 available=false）——与当前无 ADB 授权一致。

> **2026-12-18 能力纠正**：静默 ADB 能力本身已验证（pump 可 `setprop persist.sys.leap.wifiadb 1` 打开 adbd 5555；当前车机 `wifiadb=1`、`adbd` shell 运行）。上述失败是当时底座 ADB 通道尚未就绪/连接成功，不是“无权限/不可实现”；底座需把“开属性→ADB connect→`pm grant/appops`”流程串稳（BACKLOG T-11）。

> **2026-12-18 离线修复（已随 exp.6 发布，`/api/grant` 上机实测待做；详见 [GRANT.md](GRANT.md)）**：
> - `handleGrant` 改为调用纯 Java `grant.GrantManager` + `GrantChannel` 适配器；**只使用真实已连接的 ADB**（优先 `/api/adb-tn` 的 Tananaev 会话，其次旧 `AdbClient`）。未连接返回 `success:false, code:1104, channel:"none", okCount:0`，**不再经 `Sh.run(..., true)` 回退到应用自身 shell**，也不再固定回报 `"channel":"adb-forced"`。
> - 每项执行后**回读校验**，`ok = verified`：`nl` 查 `settings get secure enabled_notification_listeners` 含目标组件；`overlay` 查 `appops get pkg SYSTEM_ALERT_WINDOW` 为 `allow`；`secure` 查 `dumpsys package pkg` 中 `WRITE_SECURE_SETTINGS: granted=true`。`exit/out/err` 仅作诊断；Tananaev `shell:` 无真实退出码，不再以 `exit==0` 判成功。
> - **2026-12-18 离线完整性修复（未发布，exp.6 不含）**：回读仅在输出流完整结束时才可判 `verified:true`；Tananaev 超时/读流异常、shell 返回 null 或抛异常均视为回读不完整（`ok:false, verified:false`）。每项新增 `readbackComplete`；`err` 附“回读不完整，未证实授权生效”。`handleGrant` 审计日志仅落白名单摘要并脱敏；回归 `GrantFixTest` 11 项通过（原 156 项保持通过）。
> - 顶层 `channel` 为实际通道（`adb-tn`/`adb`/`none`）；新增 `allVerified`；`nl` 仍带 `comp` + `readback`，`overlay` 增 `mode`/`readback`，`secure` 增 `granted`（`true/false/null` 未证实）。`what` 未知项返回 `code:1103`（不再静默忽略）；`pkg` 拒绝首尾点/连续点。
> - **前提**：`/api/grant` 不自行开 `wifiadb`、不自动连接/不弹授权框；需先 `/api/adb-tn?op=connect&t=...` 成功或旧客户端已连接。“wifiadb→自动 connect→grant”的静默闭环仍待完善与上机验证；离线单测 156 项通过并已随 exp.6 发布；`/api/grant` 未在车机执行过授权（本轮车机验证的 `pm grant/revoke` 是 PC 侧 ADB 命令，见 [CAR_CONTROL.md](CAR_CONTROL.md)）。

### 3.14 `/api/adb-tn` — 内置 ADB 通道（实验）

```
GET /api/adb-tn?op=connect|disconnect|exec&...   # 2026-12-21 起 exec 支持 &timeout=<ms>（1000–15000，默认 15000）
```
非主力通道；2026-12-16 `/api/info` 显示 `adb available=false`。

> **2026-12-21 第四批（源码已提交 `fbb634f`，未发布、未上机）**：`op=exec` 新增 `timeout` 参数（`parseTimeout`，夹到 1000–15000ms，非法值回退 15000），不再硬编码 15000。连接侧根因修复：`AdbClientTananaev.connect()` 第三参改 `throwOnUnauthorised=false`，使未授权时能先发签名与公钥、由系统弹授权框（旧 `true` 令首个 `AUTH_TOKEN` 到达即抛异常、公钥从未发出）；`AdbConnection` 新增 `isAuthRequested()`/`getFailureReason()`，`AdbClientTananaev` 新增 `getLastFailure()`/`isLastAuthRequested()`。修复后的连接与弹框行为待车机复验。

> **2026-12-18 纠正**：`adb-tn` 是标准 ADB 协议客户端通道；连接 `127.0.0.1:5555` 后以 shell uid=2000 执行命令（`pm grant/appops set/settings/am/input` 等）。静默开启与开机自启接入见 BACKLOG T-11；`/api/grant` 已改为优先消费本通道并回读校验（§3.13、[GRANT.md](GRANT.md)；离线单测 156 项通过并随 exp.6 发布，`/api/grant` 尚未在车机上实测授权）。不要再把 pump 直接执行的 Binder 限制误称“无 ADB 权限”。副屏 `Presentation`/固定副屏应用为系统原生能力，`am start --display` 走 ADB shell 可用。

### 3.15 熔断与自启状态（重要，2026-12-16 实测）

- `GET /api/fuse` → 2026-12-16 实测：`{"success":true,"status":"fused=true reason=abnormal_reboot bootmark=BOOTING fast_reboots=1 executed=true succeeded=false","canRun":false,"reason":"fused(abnormal_reboot)"}`
- **熔断 fused=true 时 BootOnceReceiver 被拦截 → 底座开机不自启**。
- 手动拉起：`am start -n com.c11.privilege/com.c11.cartool.MainActivity` → 8092 恢复。
- `fused` 为 12-14 10:04 留下；reset 需 `/api/fuse?reset=1`（本轮未做）。

### 3.16 `/api/link/*` — C11 ActiveLink v1 主动接口（2026-12-18 新增）

> 完整规范、消息格式、限额/租约语义、主题清单、最小 Java 客户端见 **[ACTIVELINK_V1.md](ACTIVELINK_V1.md)** 与 [shared/C11Privilege/ActiveLinkClient.java](../../shared/C11Privilege/ActiveLinkClient.java)。

用途：底座主动向车友 App 推送实时事件/持续遥测，并可反向调用 App 注册的 handler；应用只需“注册一次 + 一个消息处理函数”，不再高频轮询 `/api/state`。

| 方法/路径 | 作用 | 鉴权 |
|---|---|---|
| `POST /api/link/register` | 新注册/续租/更新订阅（统一接口；带 `clientId+sessionToken` 即续租/更新） | 强制当前每日 token（JSON `token` 或 `?t=`/头） |
| `GET /api/link/stream` | SSE 持久流（`data: {json}` 帧；hello/event/telemetry/invoke/lease_expiring/lease_expired；2026-12-19 工作树追加可选 `lastSeq`/`Last-Event-ID` 续传、`id:` 行、`overflow`/`replay_gap` 控制帧；10s `: ping`） | 强制 token（`t` query/头） |
| `POST /api/link/unregister` | 主动注销会话并关流 | 强制 token |
| `POST /api/link/reply` | 可选 invoke 回执（v1 校验会话并 ack） | 强制 token |
| `GET /api/link/status` | 活跃会话/租约剩余/订阅数/队列溢出/限额等可观测信息 | 强制 token |

默认租约与限额：TTL **60s**；建议 **15s** 用同一 register 续租；到期前剩余 **10s** 推 `lease_expiring`；到期未续推 `lease_expired` 后关闭并清理；SSE 断线 **5s** 重连宽限；仅内存注册表、不持久化死注册；同 appId 新注册替换旧会话；每客户端 32 订阅/16 callback/rateHz 1–**50**（事件驱动出口，接入发初始快照）。**2026-12-19 工作树（未发布/未上机）**：最多 **64** 活跃客户端、每会话队列 **256** 条、离散事件重放窗口 **128** 条；旧 telemetry 帧被最新未读帧覆盖属设计内合并不计丢帧；队列满丢最旧并在下一次 `poll` 先返回 `overflow` 控制帧（`pending`/`droppedTotal`）。已发布 exp.7 仍为 32 / 128 / 无重放。

消息类型：`event`（edge，如 `signal.turn`、`signal.fault.*`、`signal.gear`）、`telemetry`（continuous，`telemetry.vehicle` 按订阅 rateHz 合并出口）、`invoke`（callbacks 反向调用）、`hello`/`lease_expiring`/`lease_expired`；工作树另有 `overflow`、`replay_gap`，`hello`/register 追加 `epoch`/`capabilities`/`eventReplayCapacity`/`latestSeq`/`signals` 快照，`event` 一次发布多订阅者共享同 `seq`/同帧。续传语义、缺口与重同步规则见 [ACTIVELINK_V1.md](ACTIVELINK_V1.md) §4.4。首批语义归一化实现见 `VehicleSignalNormalizer`（已覆盖转向/双闪、故障灯、档位原始枚举、车速/电池电压电流/回收模式/方向盘角等；P/R/N/D 映射、`motorVoltage/regenPower/powerKw` 待确认来源，不编造）。

状态：规范、核心、归一化层、最小客户端、`leap_link` 回环事件输入桥及 `LinkDaemonManager` 自动启停均已实现并上机验证（2026-12-18，含首次注册自动拉起真实遥测）；WHEEL+CAN 媒体键实车抓取待后续。2026-12-19 工作树的多应用分发增强与 `/api/state` 单飞**仅离线 JVM 验证与离线构建，未提交/未发布/未上机**。

### 3.17 `/api/car/*` — 固定车控目录与受控 Settings 写入（2026-12-18 上机受控验证，随 exp.6 发布）

> 完整规范、六命令参数/编码/禁用原因、事件字段、权限/回读中断/异常矩阵与示例见 **[CAR_CONTROL.md](CAR_CONTROL.md)**。本节仅摘要。
> **状态**：底座通用固定受控原语层**已上机受控验证，随 `v0.1.5-exp.6` 发布**。2026-12-18 纯 JVM 自测通过（`checks=3201`，fake gate）；车机实测 token 鉴权（无/错 401）、目录 6 条（4 开 2 受限）、1208/1200/1201/1202/1203/1204 边界、临时授权后 4 条幂等写入 `verified:true` 并独立复核、撤销权限复原。**仍 `legacy-source` 未标定**，`verified` 不代表执行器物理动作。独立参考客户端 CarTool `0.4.0-ref1` **未接入，仍只读**。

**边界**：底座登记 6 条固定命令、仅限固定 `Settings.Global` 单键一次写入，无旧 CarTool 的广播/SOME-IP/shell/ADB/回退多通道，无自动连锁（开关空调不改风量/温度/循环/模式）。包名仍是历史 `com.c11.cartool`（applicationId `com.c11.privilege`）；新核心在 `car/` 子包，未触碰独立仓库 `apps/C11CarTool/`。它是底座原语，**不是** CarTool 专属页面或业务示例。键名、取值范围与编码来自旧源码/历史记录，`calibration:"legacy-source"`，尚未实车标定。

| 方法与路径 | 作用 | 鉴权 |
|---|---|---|
| `GET /api/car/catalog` | 只读返回固定命令目录、风险级别与参数契约 | 强制当前每日 token（catalog 也不例外） |
| `GET /api/car/control?…&cmd=<id>&…` | 按目录契约执行一条；受限项一律 1203 不写 | 强制当前每日 token |

- 仅 `GET`（大小写敏感）；其它方法在核心返回业务失败 `1208`。读取目录也需 token；`/api/info` 的 `endpoints.car` 有说明。
- 服务端对 `/api/car` 与 `/api/car/*` 先鉴权：只认原始 query 中 `t=` 段或 `X-C11-Token` 头，当前每日 token 缺失/错误 → HTTP 401（`code:401`）。父层 ACL 的显式 deny 更早判定 HTTP 403；有效 token 后未知 car 子路径 → HTTP 404；均不入核心。`X-C11-Token` 头属于父层鉴权；核心对 query 中原始 `t` 只做严格十六进制词法校验并丢弃值，**token 不进响应/事件/新结构化审计**；父层另有简版摘要日志。
- 响应：`catalog` 成功是目录根；其核心审计是独立的基础事件（含 `verified:false`，不含 `commands`）。`control` 始终返回事件 JSON。业务失败为 HTTP 200 + `success:false` + `code`/`error`，与 HTTP 401/403/404 分层。

**目录（固定顺序，共 6 条；`enabledCount=4`）**

| `cmd` | `title` / `risk` / `enabled` | 参数（全部必需） | 写入目标与期望值 |
|---|---|---|---|
| `ac.power` | 空调开关 / `comfort` / `true` | `state=on\|off` | `strCarAirSwitch`：`on→"1"`，`off→"0"` |
| `ac.fan` | 空调风量 / `comfort` / `true` | `speed` 整数 1–7 | `strCarAirWind`：`speed` 的规范十进制串；不自动开空调、不开放旧实现的 0 |
| `ac.temperature` | 空调温度（主驾/副驾分区） / `comfort` / `true` | `zone=driver\|passenger`、`celsius` 整数 16–32 °C | `driver→strCar1409`、`passenger→strCar1410`；期望 `celsius×2`（32–64）；只写目标分区，不自动开空调，不接受小数 |
| `ac.circulation` | 空调循环（仅已标定项） / `comfort` / `true` | `mode=out\|in` | `strCarAirInner`：`out→"0"`（外循环），`in→"1"`（内循环）；`auto`（raw=2）未标定不开放 |
| `ac.defrost` | 前后除霜 / `restricted` / **`false`** | 契约登记 `position=front\|rear`、`state=on\|off` | 仅登记 `strCarFrontDefrost`/`strCarRearDefrost`；涉及视野/行车安全，**仅登记不开放，当前不写** |
| `mirror.heat` | 后视镜加热 / `restricted` / **`false`** | 契约登记 `state=on\|off` | 仅登记 `strCarMirrorHeart`；涉及视野/热管理，**仅登记不开放，当前不写** |

**control 校验与执行顺序摘要**
1. 非 `GET` →1208，不解析不写。严格 query 词法 →1200；无 `cmd` →1200。
2. `cmd` 未登记 →1201。已登记但 `enabled:false` →**1203**（先于业务参数校验、权限、读写；纯词法错误仍先 1200）。
3. 已开放命令：未声明 key →1202；缺必需参数、enum 非允许值、整数非规范十进制/溢出/越界均 →1202，**拒绝不裁剪**；`verified` 仅写入后回读与期望字符串严格一致，不证明物理动作。
4. 权限：`canWrite()` false 或异常 →1204 且 `writeAttempted:false`、不读写；开始写后异常/底层返回 `false` →1204（`SecurityException`）或 1205，均 `writeOk:false`，不回读、不重试、不回退其它通道。
5. 仅 `write()` 返回 true（`writeOk:true`）才回读最多三轮，延迟 **0/250/500 ms**；成功仅严格 `expected.equals(readback)`（`"01"`、`" 1"`、`"1\n"`、`"true"`、`null` 均不算），`verified:true`；三轮耗尽 →**1206**，`writeOk:true, verified:false`；暂停或读取被中断 →**1207** 且恢复中断标志、`verified:false`。读异常记录最后轮 `readbackError`（异常简单类名）；绝不重写/追加第四轮。未预期异常 →**1299** `内部错误，未证实成功`。
6. 每次到达核心的调用一条结构化审计（不可变快照），失败也记；审计 sink 异常不改变响应。

**业务码**（新增于既有表之后，均 `success:false`/HTTP 200，除成功的 0；与 HTTP 401/403/404 区分）：`1200` query/token/client/cmd 词法非法、`1201` 未登记命令、`1202` 参数非法、`1203` 受限命令未开放、`1204` 权限不足或被拒、`1205` 写入失败、`1206` 回读三轮未证实、`1207` 回读/等待被中断、`1208` 方法不是 GET、`1299` 未预期内部错误。

**验证**：纯 JVM 自测（`%TEMP%\c11d1\CarControlManagerTest.java`，不入库）覆盖目录/词法/边界/权限/异常/中断/审计等 3201 项断言通过。**车机上机实测（2026-12-18，随 exp.6）**：无/错 token → HTTP 401；合法 token → 目录 `total:6, enabledCount:4`；`POST` →1208、缺 `cmd` →1200、未知命令 →1201、`speed=0` →1202、受限 →1203（均 `writeAttempted:false`）；未授予 `WRITE_SECURE_SETTINGS` →1204 `writeAttempted:false`；临时授权后 4 条幂等写入 `verified:true`（`readbackAttempts:1, waitedMs:0`），独立 `settings get` 复核一致，随后撤销权限、键值复原。**未做**：值域/执行器物理语义标定、非幂等变值、受限项放开、行车中测试。

---

## 四、Binder 接口

### 4.1 leapmotor 域服务（跨域调用）

| 服务名 | 描述符 | 事务码 | 参数 | 返回 |
|---|---|---|---|---|
| `system_log_service` | `com.leapmotor.logCtrl.ILogCtrlSDK` | 1 | int | 日志时限 |
| | | 2 | int | 日志级别 |
| | | **3** | 无 | **syncLog()** |
| `leap_carinfo_service` | `com.leapmotor.carinfo.ILeapCarinfo` | 1 | 无 | 32B 静态数据 |
| | | 2 | 无 | 8B |
| `leap_light_service` | `com.leapmotor.light.ILeapLight` | 1 | 16 ints | RGB（返回 112=成功）|

**★ 注意**：`leap_light_service` 只有 code 1，需要 17 个 int（第一个是长度 16）。
**★ 注意**：用户的车（低配）无氛围灯，此接口为第三方保留。

### 4.2 BridgeServer（页缓存写后注册）

| 项 | 值 |
|---|---|
| 服务名 | `leapmotor_service` |
| 实现 | `df.c11.BridgeServer`（`bridge.dex`）|
| 事务码 | 1=EXEC / 2=PING / 3=GETUID |
| 前提 | 通道 3 打通 |

---

## 五、错误码

| code | 含义 | HTTP |
|---|---|---|
| 0 | 成功 | 200 |
| 401 | Token 无效 | 401 |
| 404 | 接口不存在 | 404 |
| 1001 | 服务不存在 | 200/`success:false` |
| 1002 | 事务码无效 | 200/`success:false` |
| 1003 | Binder 调用失败 | 200/`success:false` |
| 1004 | 权限不足 | 200/`success:false` |
| 2001 | DF 前提不满足 | 200/`success:false` |
| 2002 | DF 执行失败 | 200/`success:false` |
| 3001 | 熔断已触发 | 200/`success:false` |
| 3002 | 命令执行超时 | 200/`success:false` |
| 1200 | `/api/car/*` 固定车控：query/token/client/cmd 词法或结构非法 | 200/`success:false` |
| 1201 | `/api/car/control`：未登记命令 | 200/`success:false` |
| 1202 | `/api/car/control`：参数缺失/未声明/enum/整数/范围非法（不裁剪） | 200/`success:false` |
| 1203 | `/api/car/control`：受限命令未开放（`enabled:false`；不读写） | 200/`success:false` |
| 1204 | `/api/car/control`：权限不足或写入抛 `SecurityException`（见 `writeAttempted`） | 200/`success:false` |
| 1205 | `/api/car/control`：写入返回 false 或抛其它异常 | 200/`success:false` |
| 1206 | `/api/car/control`：写入报告成功但三轮回读未严格一致 | 200/`success:false` |
| 1207 | `/api/car/control`：回读或等待被中断，已恢复中断标志、未证实 | 200/`success:false` |
| 1208 | `/api/car/*`：方法不是 `GET` | 200/`success:false` |
| 1299 | `/api/car/*`：未预期内部错误，未证实成功 | 200/`success:false` |

**约定**：业务失败用 HTTP 200 + `success:false`；协议错误用 HTTP 4xx。

> `1200–1208`、`1299` 为 2026-12-18 `/api/car/*` 固定车控的业务码（`code` 在 JSON 内，不改变 HTTP 状态；HTTP 401/403/404 仍由父层返回），已随 exp.6 发布。车机实测覆盖 1200/1201/1202/1203/1204/1208 及四条幂等写入成功路径；1205/1206/1207/1299 等故障分支目前仅纯 JVM fake gate 单测覆盖，未上机触发。详见 §3.17 与 [CAR_CONTROL.md](CAR_CONTROL.md)。

---

## 六、调用示例

```bash
# 1. 检查底座
curl "http://127.0.0.1:8092/api/info"          # 开放接口；返回 auth.token（本机客户端引导用）

# 2. 启动 root 环境
curl "http://127.0.0.1:8092/api/logserver?t=<当前每日token>&op=open"

# 3. 触发 syncLog
curl "http://127.0.0.1:8092/api/leap-bridge?t=<当前每日token>&sync=system_log_service"

# 4. 查熔断
curl "http://127.0.0.1:8092/api/fuse"          # 只读开放；reset 需 token

# 5. DF（危险，停车操作）
curl "http://127.0.0.1:8092/api/df-run?t=<当前每日token>&dry=1"   # 先 dry
curl "http://127.0.0.1:8092/api/df-run?t=<当前每日token>"          # 再实跑
```

### 6.1 固定车控（2026-12-18 已上机受控验证；仅格式示意，勿在行车中执行）

```bash
# 先取当前每日 token（仅放 shell 变量，不写入公开文件/日志）
TOKEN='<当前每日token>'
BASE=http://127.0.0.1:8092

# catalog 只读（仍然需要 token；返回目录根）
curl "$BASE/api/car/catalog?t=$TOKEN"

# control 请求格式示意；写入前须已授予 WRITE_SECURE_SETTINGS，否则返回 1204 且不写入
curl "$BASE/api/car/control?cmd=ac.power&state=on" -H "X-C11-Token: $TOKEN"
curl "$BASE/api/car/control?t=$TOKEN&cmd=ac.temperature&zone=driver&celsius=22"
```

返回形态与完整事件字段见 [CAR_CONTROL.md](CAR_CONTROL.md) §4–§5（目录响应 ≠ 审计基础事件；业务失败是事件 JSON）。

### 3.18 `/api/boot-adb` — 开机快速 ADB 第一版（2026-12-19 工作树，离线验证、未上机、未发布）

> 完整说明、快速路径时序、默认开关与安全边界见 **[BOOT_ADB.md](BOOT_ADB.md)**。本节摘要。

用途：解决车友反馈「底座开机 ADB 没生效」。底座已含 DF 快速提权原语（`assets/dfx` / `DfExecutor` / `SystemSdkBridge` / `LeapmotorBridge.callSyncLog`），但旧 `BootOnceReceiver` 是一次性熔断试验：延时 90s 只 `openLogServer`（开 `leap_logcat` ≠ `wifiadb=1`），从未调用 `DfExecutor`；现已替换为每次开机触发的 `BootAdbReceiver` → 前台 `PrivilegeService` → `BootAdbRuntime`/`BootAdbManager`。流程不再走慢 pump，而是：写 `/sdcard/.c/c_bootadb.sh`（`setprop persist.sys.leap.wifiadb 1`）与 `run` 指针 → `DfExecutor.execute` → 如旧 logcat 在跑则 close 并轮询停止 → open 并轮询 `system_log_service` binder → 触发 `syncLog` → 轮询 `persist.sys.leap.wifiadb == 1` → 轮询 `127.0.0.1:5555` 可连；每步就绪即前进，无固定 90s/9s sleep；有界 2 轮注入×2 次触发/轮，失败退出不重启不关机。与通用 pump 共用 `PumpChannel.sharedLock()`（`tryLock`，仅防 `/sdcard/.c/run` 被同时写，不是冷却）。

| 方法与路径 | 作用 | 鉴权 |
|---|---|---|
| `GET /api/boot-adb?t=<token>&op=status` | 开关、是否运行、最近一次结果/耗时/轮次（持久化） | 强制当前每日 token |
| `GET /api/boot-adb?t=<token>&op=enable\|disable` | 持久切换下次开机是否自动启用（默认 `enabled=true`，实验版） | 强制当前每日 token |
| `GET /api/boot-adb?t=<token>&op=run` | 立即同步执行一次快速流程并返回结果 JSON | 强制当前每日 token |

安全边界：仅写应用自己的 `/sdcard/.c` 脚本并让既有 root 载荷执行 `setprop persist.sys.leap.wifiadb 1`；不碰车锁/哨兵/车控/`Settings.Global`、不写系统分区、不改 SELinux、不重启/关机。**默认开启会开启 adbd 5555 监听**，不需要时请 `op=disable`；未上机验证前不要外宣可用。

---

## 七、性能基准（实测）

| 场景 | 延迟 |
|---|---|
| 同进程 HTTP 往返 | **4.4 ms** |
| adb shell + curl（调试方式）| ~176 ms（其中 adb 开销 111ms）|

**结论**：4.4ms 对车机 HMI 完全够用（人眼阈值 ~100ms），无需优化。

---

## 八、变更历史

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-12-11 | v1.0 | 初版：通用约定、鉴权、六个 API、Binder 接口、错误码 |
| 2026-12-16 | v1.1 | 补全实际路由（state/wheel/record/vehicle/someip/grant/adb-tn）；修正 `/api/exec` "待实现"标题→✅实测成功；补 12-16 实测（exec 20s、settings 22项、fused 熔断、c11sub 对齐已修待验）；补 §3.15 熔断与自启状态 |
| 2026-12-18 | v1.2 | 新增 §3.16 ActiveLink v1 主动接口（`/api/link/register|stream|unregister|reply|status`，强制当前 token、租约/SSE/遥测/invoke）并链接 ACTIVELINK_V1.md；补充 §2.1 token 范围与 §3.13/3.14 静默 ADB/`adb-tn` 能力纠正（详见 BACKLOG T-07/T-10/T-11） |
| 2026-12-18 | v1.3 | §3.13 `/api/grant` 离线重写为“真实已连接 ADB + 回读校验”（新增 [GRANT.md](GRANT.md)：code 1104 不回退本地 shell、三项 verified 口径、channel 如实回报；单测 156 项通过，上机/发布待验）；§3.14 同步说明 |
| 2026-12-18 | v1.4 | §3.17 新增 `/api/car/catalog\|control` 固定车控（6 条：4 条舒适项按契约单键写入、2 条受限仅登记 1203；仅 `Settings.Global`、0/250/500ms 严格回读、结构化审计、业务码 1200–1208/1299；新增 [CAR_CONTROL.md](CAR_CONTROL.md)）；§2.1 明确 `/api/car/*` 全强制 token；纯 JVM 自测 3201 项通过；车机实测鉴权/目录/错误码/无权限 1204/临时授权后 4 条幂等写入回读一致并复原；随 `v0.1.5-exp.6` 发布；仍 `legacy-source` 未标定，CarTool 仍只读未接入 |
| 2026-12-18 | v1.4（源码加固，未发新版） | §3.13 补 `/api/grant` 回读完整性：逐项 `readbackComplete`，仅完整回读才可 `verified:true`（超时/读流异常/shell null 或异常均不判成功）；`handleGrant` 审计改白名单摘要并脱敏。ACL 与日志脱敏见 [ACL.md](ACL.md)、[GRANT.md](GRANT.md) 与 `docs/C11Privilege.md` §3.2。**上述修复未发布，`exp.6` 不含** |
| 2026-12-19 | v1.5（随 v0.1.6-exp.8 发布） | §3.16 ActiveLink 多应用分发：订阅计划预编译、事件共享帧、遥测模板缓存、`lastSeq`/`Last-Event-ID` 128 条事件短窗重放、`epoch`/`hello.signals`/`overflow`/`replay_gap`、SSE `id:`、默认 64 会话/256 队列；§3.8 `/api/state` 回退采样单飞合并。旧 `c11-link/1` 客户端不传游标时行为不变；exp.7 及更早不含本次增强 |
| 2026-12-19 | v1.6（随 v0.1.6-exp.8 发布；部分实车验证） | 新增 §3.18 `/api/boot-adb`（status/enable/disable/run[&force=1]，强制 token；`force=1` 为诊断模式）；`BootAdbReceiver` 每次 `BOOT_COMPLETED` 拉起前台底座并执行 `BootAdbManager` 快速路径，取代一次性 `BootOnceReceiver`；实测内置 dfx 成功为 exit=2 且 stdout 空；手动 force 路径实车成功 8.803s；真实重启 receiver/worker 实跑但 0→1 自动冷启未隔离验证；`BootAdbManagerTest` exp.8 发布版 52/0，main 追加未发布 `finish()` 修复后 55/0；详见 [BOOT_ADB.md](BOOT_ADB.md)。exp.7 及更早不含此功能 |
| 2026-12-21 | 第四批（源码已提交 `fbb634f`，**未发布、未上机**） | §3.7 `/api/exec` 响应新增 `incomplete`/`channelFailed`/`failReason`，`ok` 严格化；§3.14 `/api/adb-tn` `exec` 新增 `timeout`（1000–15000ms）；授权侧 `throwOnUnauthorised=false` 等修复见 [GRANT.md](GRANT.md) 与 `C11Privilege.md`；CI run `50716818885` 通过；离线 JVM 10 组全过 |
| 2026-12-21 | 第四批补丁（源码已提交，**未发布、未上机**） | pump 预算下限未生效修复：新增纯 Java `PumpBudget`（`MIN_MS=30000`、`MAX_MS=60000`、`budgetMs()`），`PumpChannel.execLocked` 改用它；默认 `/api/exec` 15000ms 实际预算 30s，`>60000` 截到 60s；离线 JVM 新增 `PumpBudgetTest` 29/0、共 12 组全过；dev APK 2,609,068 B / `979ECCFC…6BA0E9`。**同批 `c6a0ced`**：N-13 删除无实现的无障碍死代码（底座+Dvr，−304 行）；新增 `ChannelFallback`，pump 的忙/预算耗尽/异常不再降级到下一通道重跑（避免重复执行或权限降级）；Dvr APK 732,802 B / `B4DCD1F6…707` |

---

## 2026-12-20 负责人审计整改：接口变更摘要（**2026-12-21 已按负责人决定恢复通用写通道**）

> **2026-12-21 恢复说明**：为支持“全车信号/全车控、底座只对接底层不逐功能适配”，负责人决定恢复以下通用写入口；实现上仍强制 token + ACL + 审计、保留 Host/Origin 回环校验。恢复范围：`/api/someip` 全部路由（native/publish/collect/wheel/daemon/deploy）、`/api/state?light=`、`/api/vehicle?set=&op=`、`/api/leap-bridge` 任意 `sync/svc/desc/code/args`、`/api/wheel` 通用动作（`launch:`、`media:`、`publish:`、`exec:`）。使用方式见 [SIGNALS_AND_CAR_CONTROL_USAGE.md](SIGNALS_AND_CAR_CONTROL_USAGE.md)；以下 2026-12-20 原文仅作历史记录。
- **已下线/收敛（A-07/N-04）**：`/api/someip`（含 `native=1`、publish、collect、daemon custom args 等）整体下线（返回 code 1610）；`/api/state?light=` 线下（code 1120）；`/api/vehicle?set=&op=` 下线（code 1507，`get` 保留）；`/api/leap-bridge` 仅保留内部固定 `sync=system_log_service`，任意 `svc/desc/code/args` 返回 code 1520；`/api/wheel` 保留 Media 所需 mode/forward/target 与白名单动作（`launch:包名`、`media:标准键`、`exec:input keyevent 3|4|223|224`），任意 shell/`publish` 动作拒绝 code 1713/1712。
- **安全加固（非鉴权改造）**：HTTP 仅绑定 `127.0.0.1`；Host 仅允许回环主机名，Origin/Referer 存在时仅允许回环来源（N-05）；`/api/exec`、`/api/logserver`、`/api/df-run`、`/api/fuse`、`/api/leap-bridge`、`/api/df-probe` 等 handler 失败/异常返回 `success:false` 并记录日志（N-06/N-07）；DVR `grantAssistAccess` 的读取/覆盖写问题曾随第四批处理，**后于 2026-12-21 N-13 整段删除**（组件不存在，无任何实现）。
- **搁置（负责人决定）**：高熵 token/本机客户端鉴权改造、`/api/exec` 仅管理员/默认禁用——保持现开放低门槛模型；A-02 作为已知接受风险记录。
- **BootAdb**：负责人接收开机 DF 快速路径，红线文档已修订（仍保留默认开关/`op=disable`/有界重试/不碰车锁哨兵车控等）。**DVR 直连取帧**：负责人认可，`ARCHITECTURE.md` 口径已修订。仓库公开为本意。

---

## 2026-12-21 第四批整改：接口变更摘要（源码 `fbb634f`，未发布、未上机）

- **`/api/exec`**：新增 `incomplete`、`channelFailed`、`failReason` 三字段；`ok` 改为 `exit==0 && !timeout && !incomplete && !channelFailed`。`channelFailed` 仅表示通道层失败（pump 忙等），调用方仅对此类做降级重试；`incomplete`（未收到退出标记）与命令本身非零退出均不得当成功。
- **`/api/adb-tn`**：`op=exec` 支持 `timeout`（1000–15000ms，默认 15000）；`connect` 改 `throwOnUnauthorised=false`，未授权时先发公钥、等系统弹框。
- **内部行为（不改对外字段）**：`Sh.Result` 增 `incomplete/channelFailed/failReason/ok()/shouldFallback()`；`Sh` 心跳/连接/`detectUid`/授权全部移出 `adbLock`；`ExecChannels` 本地通道 `timeout<=0` 不超时、pump 注入脚本子 shell 隔离 `exit`；`AdbClient` `parseExitProbe` 缺标记返回 `-1`、`readFully` 遇 `n<0` 抛 `EOFException`；`VehicleState` 以 `publishSeq` 取代毫秒时间戳防同毫秒误复用。
- **验收**：离线 JVM 10 组全过（`run.ps1` 退出码 0），GitHub Actions `offline-jvm-tests` success；车机侧 N-01/N-02 等复验待逐项点名后执行。

---

## 2026-12-21 第四批补丁：pump 预算与降级修复（源码 `025ad73`、`c6a0ced`，未发布、未上机）

### A. pump 预算下限未生效（`025ad73`）

- **问题**：第四批 `fbb634f` 在 `ExecChannels.PumpChannel` 声明了 `PUMP_MIN_BUDGET_MS=30000` / `PUMP_MAX_BUDGET_MS=60000`，但 `execLocked` 实际写成 `final long budget = timeout <= 0 ? PUMP_MAX_BUDGET_MS : timeout;`——正的 `timeout` 既未抬到 30s 下限、也未截到 60s 上限。默认 `/api/exec` 的 `timeout=15000` 只给 pump 15 秒，短于一次正常泵的 15–25 秒。**这是相对第四批前旧行为（触发后固定给 20s 读结果）的回归。**
- **修复**：新增纯 Java `PumpBudget`（`apps/C11Privilege/.../PumpBudget.java`）：`budgetMs(timeout)` 对正值夹到 `[30000, 60000]`，`timeout<=0` 取 `60000`；`ExecChannels.execLocked` 改为 `final long budget = PumpBudget.budgetMs(timeout);`，删除未使用的两个旧常量；`deadlineAll` 与触发后 20s 读窗仍取 `min(triggerDone+20000, deadlineAll)`，不改其他逻辑。
- **效果**：`/api/exec` 不带 `timeout`（15000ms）→ 实际预算 30s；`timeout=45000` → 45s；`timeout=120000` → 60s。只改 pump 通道预算，不动 `/api/adb-tn`、`local` 通道、`BootAdb`/`runDirect`。
- **测试**：新增 `tests/offline/tests/PumpBudgetTest.java`（29 项：默认 15s→30s、下限/上限边界、`<=0`/负值取 60s、区间不变式），接入 `run.ps1`。

### B. pump 失败不再降级重跑（`c6a0ced`）

- **问题**：预算耗尽/异常/忙的 pump 结果带 `channelFailed=true`，`Sh.run` 的通用降级会尝试下一通道，最终可能落到应用 uid 的 local 通道重跑——超时或异常时命令可能仍在后台执行，会**重复执行**或**权限降级**。
- **修复**：新增纯 Java `ChannelFallback`（`apps/C11Privilege/.../ChannelFallback.java`）：`shouldFallback(channel, channelFailed)` 对 `channelFailed` 且通道非 `pump` 返回 `true`，pump 一律返回 `false`。`Sh.Result.shouldFallback()` 改为调用它，`Sh.run` 注释同步。非 pump 通道（bridge/adb/local）的原有降级语义不变。
- **效果**：pump 的忙、预算耗尽、内部异常均直接返回 `channel:"pump"` + `channelFailed:true` + 对应 `failReason`，调用方自行决定是否重试；不再可能落到 local 重跑。
- **测试**：新增 `tests/offline/tests/ChannelFallbackTest.java`（9 项），接入 `run.ps1`。

### C. N-13：无障碍死代码删除（`c6a0ced`）

- **背景**：`C11Privilege` 与 `C11Dvr` 都没有 `AccessibilityService` 实现，`grantAssistAccess()` 只能 `pm enable` 一个不存在的组件、必失败；`awaitA11yReady()` 因 `enabled_accessibility_services` 永不含本包而每次冷启动白等 30s；`PermissionCenter.autoGrant()` 是返回 0 的桩。旧 CarTool 的 `C11AssistService` 职责（自动点系统 Demo「turn on adb wifi」、自动确认 ADB 授权弹窗）早已被 `dfx` 静默 `setprop` 路线取代，未迁入底座。
- **处置**：删除底座与 Dvr 的 `grantAssistAccess()`、`GrantAccess` 合并回读、`awaitA11yReady()` 与 30s 等待常量、两处 `PermissionCenter` 桩，合计 **−304 行**。删除后 `autoConnectLocal` 不再等待、冷启动立即发起连接；`/api/grant` 的 `nl/overlay/secure` 路径不受影响。
- **构建**：底座与 Dvr 均重新 `clean assembleDebug`；`dexdump` 核对两包已无 `C11AssistService`/`PermissionCenter`/`GrantAccess`/`enabled_accessibility_services` 符号，`Sh$Result.shouldFallback` 字节码调用 `ChannelFallback.shouldFallback`，pump 预算调用保持 `PumpBudget.budgetMs`。
- **测试**：离线 JVM **12 组全过**（新增 `ChannelFallbackTest` 9/0；`PumpBudgetTest` 29/0）。
- **构建与验证**：`025ad73` 后底座 dev APK 2,613,130 B / `1AD16388…ECC22`；`c6a0ced` 后底座 **2,609,068 B**，SHA-256 `979ECCFC6FCDCBAEC19ECAB9DB75956A0A5C7E2BB44F771AFD10BAB69B6BA0E9`，Dvr **732,802 B**，SHA-256 `B4DCD1F671E7D18FAE3FDC2C84875A879EBEE638EDA11E8A32CFF46B88E70307`（v7/0.1.6，未发布、未上机）。**未发布、未 bump、未动 exp.8 tag/资产；未装车，车机上仍是补丁前构建。**
---

## 2026-12-22 更新摘要（源码 `6fd5a37` / `84d9523` / `bc7037f`，未发布、未上机全量回归）
- **`/api/car/control`**：公平锁串行队列 + 250ms 同签名防抖（去 t/client、参数排序；成功响应缓存，重复调用返回 `{"debounced":true,...}`，不再写 Settings/回读；失败不缓存）。
- **通用写通道统一门禁**：`/api/someip` native/publish、`/api/state?light`、`/api/vehicle set/op`、`/api/leap-bridge` sync/tx、`/api/wheel` 动作与 `/api/car/control` 共用同一把公平串行锁；成功后 250ms 内同签名重复调用返回 `debounced:true` 缓存；只读/自描述/采样不占锁。
- **`/api/someip` 参数解析修复**：`param()` 仅匹配 `?`/`&` 后的完整键名，`s_event=` 不再被 `event=` 误命中；自描述分支纳入 `daemon`/`s_svc`/`s_event`。
- **`signal.wheel.key` 实车标定改名**：`evt=4112 raw31→prev / raw32→next`（raw30 释放沿用最近名；原 `music` 错名）；`evt=4118→wheel_press`（音量滚轮按下=暂停/播放；原 `mute` 错名）；`evt=4120→low_speed_warning`（低速/行人警示音；原 `unlock` 错名）；raw/evt 保留。其它 volume_wheel/speech/custom/view_360 不变。
- **离线测试**：新增 `CarControlQueueTest`（12 项，串行/防抖/不二写）；`tests/offline/run.ps1` 13 组全过；CI `offline-jvm-tests` 绿（run `50944182324`）。
- **未完成**：常驻特权执行服务（替代一次性 pump）尚未实现；巡航四键在未开巡航/不行驶下原始采样 count=0；全量 351 实时覆盖仍待补。