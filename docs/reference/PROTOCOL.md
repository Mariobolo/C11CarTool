# C11Suite 接口协议规范

> 版本 v1.1 · 2026-12-16（v1.0 初版 2026-12-11）
> **本文定义所有接口的格式、鉴权、错误码。加/改 API 必读。**
> 2026-12-16 更新：补全实际路由（state/wheel/record/vehicle/someip/grant/adb-tn）、修正 `/api/exec` 标题、补 16 日实测与熔断/自启状态。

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

## 二、鉴权（2026-12-18：敏感接口统一每日 token；只读接口暂开放）

### 2.1 敏感/写入/执行接口强制当前每日 token；只读查询暂开放

> 用户原话："我不太想用 token 来限制第三方的权限使用，
>  毕竟几个人都是有经验的技术人员，其他人不会编程的也不会乱用"

> **2026-12-18 安全收口（代码已实现，待下次上机验证发布）**：
> - **强制当前每日 token**（`?t=<token>` 或 `X-C11-Token`；ActiveLink POST 用 JSON `token`；缺失/错误 → HTTP 401）：
>   `/api/exec`、`/api/someip`、`/api/adb-tn`、`/api/grant`、`/api/df-probe`、`/api/df-run`、`/api/leap-bridge`、`/api/logserver`；
>   以及带写入/动作参数的 `/api/wheel`（mode/target/key/action/clear/test）、`/api/state?light=...`、`/api/vehicle?set=...|op=...`、`/api/record` 的 dir/high/low/clean/canrecord/mark/del/force 写操作、`/api/fuse?reset=...`；`/api/link/*`（含 `/api/link/feed`）继续强制 token。
> - **只读查询暂保持开放**：`/api/info`（token 引导入口，返回今日 token）、无 `light` 的 `/api/state`（含 `source=settings|live`）、`/api/vehicle?get=...`、纯读 `/api/record`、纯读 `/api/wheel`、`/api/update`、纯读 `/api/fuse`。白名单/调用方身份校验仍为后续计划。
> - 客户端：`shared/C11Privilege/BaseClient.java`（以及 C11Dvr `DvrBase`、C11Media `MediaBase/Shell`、C11CarTool `BaseClient` 同步版）会从 `/api/info` 自动读取并缓存当前每日 token（5 分钟，401 自动刷新重试一次）；旧硬编码 `c11debug` 已移除/不再被服务端接受。

**规则**：
- ✅ 敏感/写入/执行接口缺少或传入错误 token → HTTP 401 `{success:false,code:401,error:"invalid token..."}`，写审计日志；
- ✅ 只读接口 token 仍可选/记录审计；`/api/info` 开放以便调用方获取今日 token（因此 token 目前只是统一入口凭证，不是强隔离；后续白名单/调用方校验再加强）；
- ✅ 审计日志记录每次调用的接口/耗时/结果/token 情况；
- ⚠️ 历史 `c11debug` 兼容 token 不再被严格校验通过；旧客户端请使用更新后的 BaseClient 或自行从 `/api/info` 取 `auth.token`。

### 2.2 当前边界说明（历史开放模式 + 2026-12-18 token 收口）

1. 能装第三方 APK 到车机的人，技术能力本身足够
2. 不会编程的人不会装我们的 App
3. 车机不是生产环境，最坏重启恢复
4. 审计日志留痕，出问题可追溯
5. 真正风险是 DF 页缓存写 —— 已有熔断 + 需人工确认

> **仍待完成**：白名单/申请方身份校验（当前只靠每日 token，且 `/api/info` 开放可读）、SOME/IP 发布允许列表/风险分级、`/api/exec` 调用方限制、`/api/grant`/ADB 通道修复与高影响授权确认。不要把 8092 暴露到外部网络。
>
> **ACL v0（同批离线实现，下版生效）**：所有 `/api/*` 调用按 `(client, capability)` 自动记录到可配置允许列表（默认 observe：全放行仅记录；enforce：只执行显式 deny，未知/未列出仍默认允许）；管理接口 `/api/acl/status|list|set|remove|mode|clear` 需当前每日 token；详见 [ACL.md](ACL.md)。Root 管理器式首次使用弹窗（允许/拒绝一次 + 不显眼的始终允许/始终拒绝、必须人工点击）留待正式版。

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
| `op` | `open` | 启动（system_sdk_service code 5）|
| | `close` | 停止（code 6）|
| | `cycle` | 先 close 再 open |

**响应**：
```json
{
  "success": true,
  "op": "open",
  "before": "0",
  "openOk": true,
  "after": "1",
  "svc": "running",
  "ps": "root 1115 1 68188 ... leap_logcat"
}
```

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
**⚠️ 注意**：约 20 秒/次（命令泵流程：close→hook→open→trigger→syncLog），**不能当实时短接口用**；
调用方需按 20–30s 超时设计，失败可重试一次。曾出现一次失败（"pump: 无输出"），**通但不稳**。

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

> **2026-12-18 离线修复（dev，待上机验证；详见 [GRANT.md](GRANT.md)）**：
> - `handleGrant` 改为调用纯 Java `grant.GrantManager` + `GrantChannel` 适配器；**只使用真实已连接的 ADB**（优先 `/api/adb-tn` 的 Tananaev 会话，其次旧 `AdbClient`）。未连接返回 `success:false, code:1104, channel:"none", okCount:0`，**不再经 `Sh.run(..., true)` 回退到应用自身 shell**，也不再固定回报 `"channel":"adb-forced"`。
> - 每项执行后**回读校验**，`ok = verified`：`nl` 查 `settings get secure enabled_notification_listeners` 含目标组件；`overlay` 查 `appops get pkg SYSTEM_ALERT_WINDOW` 为 `allow`；`secure` 查 `dumpsys package pkg` 中 `WRITE_SECURE_SETTINGS: granted=true`。`exit/out/err` 仅作诊断；Tananaev `shell:` 无真实退出码，不再以 `exit==0` 判成功。
> - 顶层 `channel` 为实际通道（`adb-tn`/`adb`/`none`）；新增 `allVerified`；`nl` 仍带 `comp` + `readback`，`overlay` 增 `mode`/`readback`，`secure` 增 `granted`（`true/false/null` 未证实）。`what` 未知项返回 `code:1103`（不再静默忽略）；`pkg` 拒绝首尾点/连续点。
> - **前提**：`/api/grant` 不自行开 `wifiadb`、不自动连接/不弹授权框；需先 `/api/adb-tn?op=connect&t=...` 成功或旧客户端已连接。“wifiadb→自动 connect→grant”的静默闭环仍待上机与后续实现；离线单测 156 项通过、dev 构建通过，未在车机写入任何授权。

### 3.14 `/api/adb-tn` — 内置 ADB 通道（实验）

```
GET /api/adb-tn?op=connect|disconnect|exec&...
```
非主力通道；2026-12-16 `/api/info` 显示 `adb available=false`。

> **2026-12-18 纠正**：`adb-tn` 是标准 ADB 协议客户端通道；连接 `127.0.0.1:5555` 后以 shell uid=2000 执行命令（`pm grant/appops set/settings/am/input` 等）。静默开启与开机自启接入见 BACKLOG T-11；`/api/grant` 已改为优先消费本通道并回读校验（§3.13、[GRANT.md](GRANT.md)；离线完成，上机待验）。不要再把 pump 直接执行的 Binder 限制误称“无 ADB 权限”。副屏 `Presentation`/固定副屏应用为系统原生能力，`am start --display` 走 ADB shell 可用。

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
| `GET /api/link/stream` | SSE 持久流（`data: {json}` 帧；hello/event/telemetry/invoke/lease_expiring/lease_expired；10s `: ping`） | 强制 token（`t` query/头） |
| `POST /api/link/unregister` | 主动注销会话并关流 | 强制 token |
| `POST /api/link/reply` | 可选 invoke 回执（v1 校验会话并 ack） | 强制 token |
| `GET /api/link/status` | 活跃会话/租约剩余/订阅数/队列溢出/限额等可观测信息 | 强制 token |

默认租约与限额：TTL **60s**；建议 **15s** 用同一 register 续租；到期前剩余 **10s** 推 `lease_expiring`；到期未续推 `lease_expired` 后关闭并清理；SSE 断线 **5s** 重连宽限；仅内存注册表、不持久化死注册；同 appId 新注册替换旧会话；最多 32 活跃客户端/每客户端 32 订阅/16 callback/rateHz 1–**50**（事件驱动出口，接入发初始快照）/队列 128 条（旧 telemetry 帧被最新覆盖）。

消息类型：`event`（edge，如 `signal.turn`、`signal.fault.*`、`signal.gear`）、`telemetry`（continuous，`telemetry.vehicle` 按订阅 rateHz 合并出口）、`invoke`（callbacks 反向调用）、`hello`/`lease_expiring`/`lease_expired`。首批语义归一化实现见 `VehicleSignalNormalizer`（已覆盖转向/双闪、故障灯、档位原始枚举、车速/电池电压电流/回收模式/方向盘角等；P/R/N/D 映射、`motorVoltage/regenPower/powerKw` 待确认来源，不编造）。

状态：规范、核心、归一化层、最小客户端、`leap_link` 回环事件输入桥及 `LinkDaemonManager` 自动启停均已实现并上机验证（2026-12-18，含首次注册自动拉起真实遥测）；WHEEL+CAN 媒体键实车抓取、`/api/state` 常驻缓存化待后续。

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

**约定**：业务失败用 HTTP 200 + `success:false`；协议错误用 HTTP 4xx。

---

## 六、调用示例

```bash
# 1. 检查底座
curl "http://127.0.0.1:8092/api/info?t=c11debug"

# 2. 启动 root 环境
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=open"

# 3. 触发 syncLog
curl "http://127.0.0.1:8092/api/leap-bridge?t=c11debug&sync=system_log_service"

# 4. 查熔断
curl "http://127.0.0.1:8092/api/fuse?t=c11debug"

# 5. DF（危险，停车操作）
curl "http://127.0.0.1:8092/api/df-run?t=c11debug&dry=1"   # 先 dry
curl "http://127.0.0.1:8092/api/df-run?t=c11debug"          # 再实跑
```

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
