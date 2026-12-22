# C11 ActiveLink v1 —— 底座主动接口标准

> 状态（2026-12-18）：**v1 规范 + 核心实现；随 `v0.1.5-exp.6` 发布（最早随 exp.4，续租/回环事件/feed 自动启停等于 exp.5 前上机验证）**。真实 vsomeip daemon→底座事件接入、WHEEL/CAN 实车按键抓取、开机自启/防杀上机验证仍待进行。
> 目标：车友 App 只需「启动注册一次 + 一个消息处理函数」，即可接收底座推送的实时事件/持续遥测，也能被底座反向调用已注册 handler；不用直接碰 SOME/IP、CAN 原始帧或轮询 `/api/state`。
>
> **2026-12-19 多应用分发增强（已随 `v0.1.6-exp.8` 发布；离线测试通过，实车多客户端压测待进行；协议仍 `c11-link/1`，对旧客户端向后兼容）**：订阅计划预编译；离散事件一次序列化、多订阅者共享同帧；遥测同字段集复用数据模板；`maxClients` 默认 64、每会话队列 256；新增离散事件短窗重放（`lastSeq` / `Last-Event-ID`，128 条）、`epoch` 进程标识、`hello.signals` 当前离散量快照、慢客户端 `overflow` 通知与 `replay_gap` 缺口语义、SSE `id:` 行；`ActiveLinkClient` 自动续传并在底座重启后重置游标。详见 §2、§4.4、§6、§8.1。**exp.7 及更早安装包不含本次增强。**

## 1. 角色与传输

```
车端 CAN/WHEEL ──vsomeip 回调(非轮询)──▶ native daemon ──事件流(规划: local socket)──▶ C11Privilege
                                                                                         │
                                  ┌───────────────── ActiveLink v1 ─────────────────────┘
                                  ▼
                    POST /api/link/register  (注册/续租/更新订阅)
                    GET  /api/link/stream    (SSE 持久流，一对多推送)
                    POST /api/link/unregister / reply (主动退出/回执)
                    GET  /api/link/status    (查询活跃会话/限额/丢弃计数)
```

- 传输：车机本机回环 HTTP（默认 `127.0.0.1:8092`，若底座启动端口递增以 `/api/info` 的 `port` 为准）。
- 所有 `/api/link/*` 接口强制校验**当前每日 token**（`AuthToken.current()`）；POST 放在 JSON `"token"`，GET/SSE 放在 `?t=<token>` 或 `X-C11-Token` 头。token 获取见 `GET /api/info`（开放引导入口返回今日 token；后期白名单授权制另行加上）。2026-12-18 起（已随 exp.6 发布）敏感/写入/执行接口也统一强制当前 token，只读查询暂开放，见 [PROTOCOL.md](PROTOCOL.md) §2.1。
- 注册表**只在内存**，不写盘；底座重启/被杀后自动清空，客户端重连时自动重注册。

## 2. 默认参数与限额

| 参数 | 默认值 | 说明 |
|---|---:|---|
| 租约 TTL (`leaseTtlMs`) | **60,000 ms** | 到期未续租即注销并关闭 SSE |
| 建议续租间隔 (`renewAfterMs`) | **15,000 ms** | 客户端每 15s 调一次同一个 `register` 接口（SDK 自动做） |
| 即将超时通知 (`warnBeforeMs`) | **10,000 ms** | 剩余 10s 时服务端经 SSE 推 `lease_expiring` |
| SSE 断线重连宽限 | **5,000 ms** | 断线后 5s 内用同一 clientId+sessionToken 重连续租可恢复；过期或到期先到则清理 |
| 最大活跃客户端 (`maxClients`) | **64** | 超出返回 429；同一 appId 新注册会替换旧会话。2026-12-19 由 32 提升到 64（已随 exp.8 发布；未上机压测，仅离线并发冒烟；可用构造参数覆盖） |
| 每客户端订阅数上限 | **32** | 超出注册返回 400 |
| 每客户端 callbacks 上限 | **16** | 同上 |
| 持续遥测 `rateHz` | 默认 **10 Hz**，范围 1–**50** | 超过 50 截断到 50；**事件驱动出口**（每个遥测样本到达即按订阅 rateHz 合并；不是定时轮询/重采样）；接入时先给一帧当前快照；限速窗口内最后一个样本由调度兜底补发；实际频率受源事件频率上限约束 |
| 每客户端队列容量 | **256 条** | 2026-12-19 由 128 提升到 256（已随 exp.8 发布）。慢客户端队列满时丢最旧消息（保留最新），计入 `dropped`/`droppedTotal`；下一次 `poll` 先返回一条 `overflow` 控制帧告知曾丢帧，不影响其他客户端。未读旧 telemetry 帧被最新帧覆盖属正常合并，不计入 `dropped` |
| 离散事件重放窗口 (`eventReplayCapacity`) | **128 条** | 2026-12-19 新增。只保存 `event`（不含 `telemetry`/`invoke`/租约帧）；`lastSeq` 续传时按当前订阅重放，窗口不足先发 `replay_gap`。上限内部钳制 ≤ `QUEUE_CAPACITY-8`，保证重放不会把新连接的队列自身撑爆 |

实现中可通过构造参数覆盖 TTL/提醒/宽限/上限用于测试；生产默认值如上。`ActiveLinkManager(long ttlMs, long warnBeforeMs, long renewAfterMs, long disconnectGraceMs, int maxClients, long tickMs)` 为向后兼容构造器（重放窗口默认 128）；另有 7 参构造器可指定重放窗口。

## 3. 注册 / 续租 / 更新订阅（统一接口）

### `POST /api/link/register`

首次注册不带 `clientId`；续租或更新带 `clientId` + `sessionToken`。

```json
{
  "protocol": "c11-link/1",
  "token": "<当前每日 token>",
  "appId": "com.example.cam",
  "package": "com.example.cam",
  "name": "360 影像联动",
  "version": "1.0.0",
  "subscriptions": [
    {"topic": "signal.turn", "mode": "edge", "debounceMs": 80},
    {"topic": "signal.fault.*", "mode": "edge"},
    {"topic": "telemetry.vehicle", "mode": "continuous", "rateHz": 10,
     "fields": ["speed", "gear", "motorVoltage", "regenPower", "powerKw"]}
  ],
  "callbacks": [
    {"method": "openCamera", "when": "signal.turn"},
    {"method": "showFault", "when": "signal.fault.*"}
  ]
}
```

- `protocol` 建议固定传 `"c11-link/1"`（当前仅接受本协议对象；实际解析以字段为准）。
- `appId` 必填，匹配 `[A-Za-z0-9_.-]{1,128}`；`package` 省略时默认等于 appId；`name/version` 可选。
- `subscriptions`/`callbacks` 可选（省略或空数组=只保活/只接收默认 ∅）；更新时**只更新请求里出现的字段**；传空数组可清空。
- 通配：精确 topic、`*`、`prefix.*`、`prefix*`；`debounceMs` 字段保留在协议示例中（v1 服务端目前按实际事件推送，去抖由信号归一化层/客户端处理；后续版本可启用服务端去抖）。
- `mode`: `edge`（默认）只收 `event`；`continuous` 只收 `telemetry`（`telemetry.vehicle`）。
- `fields` 仅对 continuous 生效：留空=全部遥测字段；否则只发请求的字段。

**首次注册成功响应（HTTP 200）：**

```json
{
  "success": true,
  "protocol": "c11-link/1",
  "epoch": "9f3a1c7e52b04d18",
  "capabilities": ["signals_snapshot", "event_replay", "overflow_notice"],
  "eventReplayCapacity": 128,
  "clientId": "a1b2c3d4e5f60708",
  "sessionToken": "64位十六进制随机串",
  "leaseTtlMs": 60000,
  "warnBeforeMs": 10000,
  "renewAfterMs": 15000,
  "expiresAt": 1797562800000,
  "serverTime": 1797562740000,
  "streamUrl": "/api/link/stream?t=<token>&clientId=<clientId>&sessionToken=<sessionToken>"
}
```

`epoch` 为本底座进程实例标识（每次进程启动重新生成，16 位十六进制）；`capabilities`/`eventReplayCapacity` 为 2026-12-19 新增的附加能力通告，旧客户端可忽略。续租/更新响应同样携带这些字段。

**续租/更新**：同一个 `POST /api/link/register`，带 `token`、`appId`、`clientId`、`sessionToken`（及要更新的 subscriptions/callbacks）；成功后 `expiresAt` 重置为 `now + leaseTtlMs`，`warnedExpiring` 清零；**不中断现有 SSE 连接**。若 `clientId` 过期/不存在/`sessionToken` 不匹配：返回 `{"success":false,"code":404,"error":"session expired or invalid; register without clientId"}` → 客户端清空 clientId/sessionToken 重新首次注册。

更新订阅时发送计划立即重建（旧匹配规则不再生效，新规则从下一帧起生效）；断线后续传按**当前**订阅重放历史事件。

**错误码**（HTTP 状态 + JSON `code`）：400 参数/JSON/订阅无效；401 token 无效；404 会话失效；429 活跃客户端已满；500 内部错误。网络失败/5xx 客户端指数退避重试（建议 1.5s→3s→6s，最大 30s）。

## 4. 事件流：`GET /api/link/stream`

注册成功后用返回的 `streamUrl`（GET，`Accept: text/event-stream`）建立**一条持久 SSE 连接**；不要轮询 `/api/state`。

可选续传游标（2026-12-19 新增；不传即旧行为）：
- `GET /api/link/stream?...&lastSeq=<n>`：客户端已处理的最大 `seq`（`n≥0`；负数/非法值忽略）；
- 或标准 SSE 请求头 `Last-Event-ID: <n>`；合法 `lastSeq` 优先；`lastSeq` 缺失/非法/负数时回退到 `Last-Event-ID`。

SSE 帧格式：
```
id: 12\n
data: {"type":"hello",...}\n\n
id: 13\n
data: {"type":"event",...}\n\n
: ping\n\n
```
（**预审修复后：仅可重放的 `event` 帧输出标准 SSE `id: <event.seq>`**；`hello`/`telemetry`/`invoke`/租约/`overflow`/`replay_gap` 等不输出 `id:`，避免浏览器 `Last-Event-ID` 被非重放帧推进导致事件游标越过丢失事件。旧客户端只解析 `data:` 行，不受 `id:` 行影响。每 10s 无消息时发 SSE 注释心跳 `: ping`；`Connection: close` 流式应答，客户端逐行读即可，无需 SSE 库。）

### 4.1 服务端→客户端消息类型

| type | 触发 | 字段 |
|---|---|---|
| `hello` | 流接入成功首帧 | v1 原字段 `protocol, clientId, serverTime, leaseTtlMs, warnBeforeMs, renewAfterMs, expiresAt, seq`；2026-12-19 追加 `epoch, capabilities, eventReplayCapacity, latestSeq`，以及当已有离散事件时的 `signals` 对象（各主题最新值快照，仅值不含年龄；迟到/重连客户端无需另查 `/api/state` 即可对齐当前离散状态） |
| `event` | 离散信号变化（edge 订阅匹配） | `type, seq, ts, topic, value, [extra]`。同一次发布的所有匹配订阅者共享同一 `seq` 与同一帧；重放的 `event` 保持原 `seq/ts` 不变 |
| `telemetry` | 持续量按会话连续订阅最高 `rateHz` 合并发送（事件驱动；接入先发当前快照；仅遥测更新时发，限速末尾兜底；旧未读遥测帧被最新帧覆盖） | `type, seq, ts, topic:"telemetry.vehicle", data:{...}` |
| `invoke` | 信号匹配注册的 callback | `type, seq, id:"inv-<seq>", ts, method, params:{topic,value,ts,[extra]}` |
| `lease_expiring` | 距到期只剩 `warnBeforeMs`（默认 10s），仅发一次 | `type, seq, ts, remainingMs, expiresAt, renewUrl:"/api/link/register"` |
| `lease_expired` | TTL 到期仍无续租，随后服务端关闭 SSE、注销会话 | `type, seq, ts` |
| `overflow` | **2026-12-19 新增**：本会话队列曾满、服务端丢了最旧消息；下一次 `poll` 优先返回，随后继续返回队列里保留的消息 | `type, ts, pending`（自上次提示以来又丢了几条）, `droppedTotal`（本会话累计丢弃）；**无 `seq`**，不推进续传游标 |
| `replay_gap` | **2026-12-19 新增**：带 `lastSeq` 接入，但该游标之后已有事件被重放窗口淘汰，无法保证事件完整 | `type, ts, requestedAfterSeq, evictedThroughSeq, earliestReplaySeq, latestEventSeq, capacity, note`；**无 `seq`**。随后仍会重放缓冲内仍保留且匹配的事件；客户端应重新拉取 `/api/state?source=live`（或自己的全量快照）对齐状态 |

示例：
```json
{"type":"event","seq":12,"ts":1797562740123,"topic":"signal.turn","value":"left"}
{"type":"telemetry","seq":45,"ts":1797562740150,"topic":"telemetry.vehicle","data":{"speed":42,"gear":"D","motorVoltage":12.3}}
{"type":"invoke","seq":13,"id":"inv-13","ts":1797562740124,"method":"openCamera","params":{"topic":"signal.turn","value":"left","ts":1797562740124}}
{"type":"lease_expiring","seq":78,"ts":1797562798000,"remainingMs":10000,"expiresAt":1797562800000,"renewUrl":"/api/link/register"}
{"type":"overflow","ts":1797562749999,"pending":3,"droppedTotal":3}
{"type":"replay_gap","ts":1797562750000,"requestedAfterSeq":100,"evictedThroughSeq":150,"earliestReplaySeq":151,"latestEventSeq":180,"capacity":128,"note":"some events after requestedAfterSeq were evicted; resync signals via /api/state?source=live"}
```

### 4.2 规范主题（首批目标；底座统一语义映射，应用不接触 SOME/IP/CAN 原始帧）

- `signal.turn`：值 `left|right|hazard|off`（`VehicleSignalNormalizer` 已按 9106/9107/9108 实现：左/右任一开关 → left/right；双闪开关或左右同时为真 → hazard；全关 → off；仅在变化时发事件）。`signal.hazard` 单独按 9108 双闪开关发 `on|off`；实车最终确认组合语义。
- `signal.gear`：当前归一化层输出**原始枚举字符串**（如 `"2"`，额外带 `extra.raw`）；P/R/N/D 映射需实车/资料确认后冻结，未确认前不猜映射。遥测 `gear` 暂同样为原始字符串。
- `signal.fault.<name>`：故障灯/告警（如 `signal.fault.esp`、`signal.fault.avh`、`signal.fault.braking`；从 351 表已收到的事件 11108/11112/1166/1130 等归一）。
- `signal.hazard`（可用 9108 或组合推导；与 `signal.turn` 的 `hazard` 关系在归一化层固定，避免重复触发）。
- **WHEEL/CAN 媒体键原始事件（2026-12-18 已接入 native 订阅，语义/去重待实车按键标定）**：
  - `signal.wheel.key`：WHEEL 4353/20737/18176 的 12 个按键原始事件；`value` 为按键名：`volume_wheel/music/speech/custom/auto_parking/mute/low_speed_warning/unlock/rear_mirror/mute_lite/screen_off/view_360`；`extra={source:"wheel",evt:4105..4131,raw:"..."}`。每次收到原始事件即发布（尚未区分按下/抬起/长按；`raw` 当前按 4B 小端或 hex 文本输出，需按键标定）。
  - `signal.media.key`：CAN 媒体键 45102/45103/45108 → `value=prev|next|pause`；`extra={source:"can_media",evt,raw}`；同样为原始事件、尚未做去重/按下语义标定。
  - **尚未完成**：WHEEL/CAN 媒体键统一 canonical 动作与短窗口去重（待实车按键抓取后定主备）；`/api/wheel` 现有映射/`?test=` 尚未消费这些真实事件；不要把上述主题当作已完成标定的最终方控动作。
- `telemetry.vehicle`：持续量快照。**已实现字段**：`speed`（km/h，11166）、`cruiseSpeed`（10105）、`energyRecoveryMode`（10109）、`gear`（1110 原始枚举字符串）、`locked`（9144）、`batteryVoltage`（3130，V）、`batteryCurrent`（3131，A）、`steeringAngle`（6106）、`motorCurrentURaw`/`motorCurrentWRaw`（38129/38130 原始值）；**2026-12-18 新增**：
  - `batteryPowerKw`：由 `3130 × 3131 / 1000` 物理派生的电池功率（kW，保留 2 位小数），仅在电压/电流任一更新时重算；**不做符号方向猜测**（原始带符号乘积：负电流时为负值；充放电/回收方向待实车唤醒标定）。不是电机功率。
  - 电池/充电原始量（351 表已有事件，原始枚举/数值，单位/有效范围待实车标定）：`remainingRangeRaw`（301）、`chargerStatusRaw`（3102）、`batteryPreheatStateRaw`（3146）、`chargerAcInputRaw`（3154）、`chargerDcInputRaw`（3155）、`remainChargeTimeRaw`（3158）、`batterySoeRaw`（3162）、`remainingEnergyRaw`（3163）、`dcdcWorkStatusRaw`（5100）、`chargingGunLockRaw`（9135）、`obcWorkStatusRaw`（18100）、`obcCcConnectRaw`（18116）。**均为原始值/未换算**（如 SoE 可能为 %、续航可能为 km、剩余能量/时间换算与 0xFFFFFF 无效值待确认），UI/应用不要直接当标定物理量显示。
  - **未实现/不输出**：`motorVoltage`、`motorPowerKw`、`regenPower`、`chargingPowerKw`（来源未确认，等待唤醒实测/351 扩充/UDS 只读补缺；不猜测相电流系数）。
  - 仅发**已解码且可用**字段，缺失字段不出现（客户端按 null/缺省处理），不编造；高频字段实际更新率受源事件频率约束（BMS 可能低于 50Hz）。
- 其他主题由底座信号注册表扩展后写入本文件；未在表的主题可先按原始已验证事件映射后加入。

### 4.3 续租 / 断开语义

- 客户端正常在线时每 15s 用同一 `register` 带 clientId/sessionToken 续租 → 重置 60s 租约，**连接保持**。
- 收到 `lease_expiring`：立即触发一次续租（SDK 自动；也可手动）。
- 到期未续租：收到 `lease_expired` 后流关闭；服务端移除会话、订阅、回调与队列；不保留死注册。
- 网络断开（SSE EOF/IOException）：服务端 `detach`，给 5s 重连宽限；客户端应在 1s 内用同一 clientId/sessionToken 重连 `streamUrl`（若仍有效）并续租；超过宽限/租约先到则清理；客户端收到 404/过期错误自动重新首次注册。
- 显式退出：`POST /api/link/unregister`，body `{"token","clientId","sessionToken"}`，服务端立即注销并关流。

### 4.4 短窗重放、游标与 overflow（2026-12-19 新增，旧客户端不传 `lastSeq` 时完全不变）

- **游标语义**：`lastSeq` 是客户端已**成功处理**的最大数据帧 `seq`（由客户端记录，不是 session 状态，服务端不持久化）。服务端对每次接入在 `hello` 之后按顺序重放 `seq > lastSeq` 且匹配**当前订阅**的离散 `event`；它们保持发布时的原 `seq/ts/value/extra`，与实时帧逐字节一致（同一次发布共享同一帧）。
- **只重放 `event`**：`telemetry` 始终只给最新快照/新样本（状态量合并语义）；`invoke` 不重放（避免断线重连后重复触发应用动作，`invoke` 为至多一次）。因此需要可靠触发的业务应同时依据 `event` 的 `seq` 或重连后拉取状态自行去重/补偿。
- **至少一次**：网络抖动可能使同一 `event` 重放两次（客户端未记录游标前已收到），应用可按 `seq` 幂等去重；`seq` 在**同一底座进程 epoch 内**单调递增。
- **跨会话**：重放缓冲是底座进程级的，不绑定旧 session。即便旧会话已过期/被清理，新注册后用同一 `lastSeq` 接入仍可拿到缓冲内错过的匹配事件（游标由客户端保留）。
- **缺口判定**：缓冲默认保留最近 128 条 `event`（不含 telemetry/invoke/租约帧）。若游标之后已有事件被淘汰（`evictedThroughSeq > lastSeq`），服务端先发 `replay_gap`，再重放缓冲内仍可用的匹配事件。客户端收到 `replay_gap` 应重新拉取状态快照（如 `GET /api/state?source=live`）对齐，再继续消费后续事件。
- **进程重启**：`epoch` 在 register/hello/status 中返回。`epoch` 变化说明底座进程重启、`seq` 重新计数、旧会话与缓冲均失效；客户端必须重置游标并按需重新拉取快照。`hello.latestSeq` 是本次 `hello` 分配 `seq` 之前的全局最大已分配 `seq`（可能包含 invoke/telemetry 帧，仅作诊断参考，不是事件游标）。
- **不传游标**：`attachStream(clientId, sessionToken)` 旧签名 / HTTP 不带 `lastSeq` 与 `Last-Event-ID` 时，仅 `hello` +（有连续订阅且已有遥测时）一帧当前遥测快照，不重放历史事件，与 exp.7 行为一致。
- **慢消费者**：每会话队列 256 条；满时丢弃最旧数据帧并累计 `dropped`，下一次 `poll` 先送出 `overflow` 控制帧（`pending`/`droppedTotal`），不占队列、不带 `seq`。遥测同字段的最新帧会覆盖旧未读遥测帧（设计内合并，不计入 `dropped`）。**已知缺口（预审 High-3，部分缓解）**：客户端现已只让成功处理的 `event` 推进游标（telemetry/invoke/lease 不推进），但队列满时若**事件帧**本身被淘汰，后续 `event` 仍可能把游标推过丢失事件；`overflow` 尚无 `droppedThroughSeq` 区间，需后续协议扩展。正常情况下客户端收到 `overflow` 或重连后可带自己的 `lastSeq` 重放窗口内的 `event`；`replay_gap`/窗口不足时按上条重同步。
- **示例**（`ActiveLinkClient` 已自动实现；自研客户端可照做）：
  1. register（或 hello）记下 `epoch`；首连/epoch 变化时 `lastSeq=-1`，不带游标；
  2. 每收到并处理成功一帧带 `seq` 的数据/租约消息，`lastSeq=max(lastSeq, seq)`；`hello`/`overflow`/`replay_gap` 不推进游标；
  3. SSE 断开后用同一 `streamUrl` 追加 `&lastSeq=<lastSeq>`（或把该值放进 `Last-Event-ID` 请求头；浏览器 `EventSource` 会由 `id:` 行自动完成）重连；
  4. 收到 `replay_gap` 或 `overflow` 后拉一次 `/api/state?source=live` 或自行全量同步；`overflow` 只表示本端太慢丢过帧，不代表其它订阅者受影响。

## 5. 反向调用与回执

- `callbacks` 里的 `when` 匹配信号时，服务端在对应会话 SSE 发 `invoke`；App 在消息处理函数里按 `method` 分发；**只投给当前活跃会话**；断开/注销后不再投递。
- 可选回执：`POST /api/link/reply`，body `{"token","clientId","sessionToken","id":"inv-13","ok":true,"result":{...}}`；v1 服务端校验会话后返回 `{"success":true,"type":"reply_ack","id":"inv-13"}` 并记录；不阻塞其它事件。
- 反向调用只负责把事件/调用投递给 App；App 若要执行系统级动作（如切副屏/启动 Activity），可在自己进程内做应用标准 API，或后续通过底座白名单 ADB 转发（另行设计）。

## 6. 查询与可观测

`GET /api/link/status?t=<token>` 返回：

```json
{
  "success": true, "protocol": "c11-link/1", "serverTime": 1797562740000,
  "epoch": "9f3a1c7e52b04d18", "capabilities": ["signals_snapshot","event_replay","overflow_notice"], "latestSeq": 45,
  "clients": 1,
  "limits": {"maxClients":64,"maxSubscriptionsPerClient":32,"maxCallbacksPerClient":16,"maxRateHz":50,"queueCapacity":256,"eventReplayCapacity":128},
  "replay": {"capacity":128,"buffered":3,"earliestSeq":12,"latestEventSeq":45,"evictedThroughSeq":0},
  "lease": {"leaseTtlMs":60000,"warnBeforeMs":10000,"renewAfterMs":15000,"disconnectGraceMs":5000},
  "telemetryUpdatedAt": 1797562740000,
  "counters": {"register":2,"events":3,"invokes":1,"evictions":0,"dropped":0,"replayedEvents":0,"replayGaps":0,"overflowNotices":0},
  "sessions": [{"clientId":"...","appId":"...","package":"...","name":"...","version":"...","streamAttached":true,"remainingMs":54000,"expiresAt":...,"warnedExpiring":false,"dropped":0,"queueDepth":0,"overflowNoticeDue":0,"subscriptions":3,"callbacks":2}]
}
```
管理员可据此确认无僵尸注册、TTL/丢弃情况；注册/续租/注销/过期/替换均写底座审计日志（`Audit`/`PrivWeb` tag）。
2026-12-19 新增可观测字段（均为附加字段，旧字段名/含义保留）：`epoch/capabilities/latestSeq`；`limits.eventReplayCapacity`；`replay.{capacity,buffered,earliestSeq,latestEventSeq,evictedThroughSeq}`；`counters.{replayedEvents,replayGaps,overflowNotices}`；每会话 `queueDepth`（当前队列深度）与 `overflowNoticeDue`（尚未交付的溢出提示计数）。`dropped` 仍为全局/单会话累计丢弃消息数（不含被最新帧覆盖的旧未读 telemetry 帧）。

### 6.1 事件源管理：`/api/link/feed`（已上机验证，2026-12-18）
```
GET  /api/link/feed?t=<token>&op=status            # 查看 leap_link 事件源状态
GET  /api/link/feed?t=<token>&op=start[&wait=1]    # 后台启动；wait=1 则同步等待 pump 完成（约20s）
GET  /api/link/feed?t=<token>&op=stop              # 同步停止（约20s），清理 /dev/leap_link 与 pid
POST /api/link/feed  {"token":"...","op":"start|stop|status"}
```
- 首次成功 `POST /api/link/register` 会自动调用后台启动（不阻塞注册响应；受 20s 重试冷却与 pump/fuse 限制）；新版本应用注册后，后台会部署并拉起 `assets/someip/leap_link`（**CAN 36931/36932/17424 + WHEEL 4353/20737/18176 12 键** 只读订阅 → `127.0.0.1:<linkFeedPort>`），真实遥测/按键原始事件即可流入 ActiveLink；**不需要再手动 pump 启动**。
- 状态响应：`{success:true,running:boolean,connected:boolean,starting:boolean,pid,feedPort,activeConnections,connections,lines,lastStartAttemptAt,lastStartedAt,lastError}`。`connected=true` 表示 native daemon 已连上底座事件桥；`running=true` 表示最近一次启动拿到 pid。
- 实现：`com.c11.cartool.link.LinkDaemonManager`；资产：`assets/someip/leap_link`（65,048 B，含 CAN+WHEEL 订阅）、`assets/someip/events351.txt`。**已上机验证**（2026-12-18 12:35–13:10）：自动/手动启停、真实 CAN 遥测、`/api/state` 快路径均通过；WHEEL 订阅在 13:09 手动验证：日志输出 `WHEEL subscribe done svc=4353 inst=20737 grp=18176 events=12`，94 条消息窗口内无 41xx 按键事件（未按物理键），待实车按键抓取标定语义/去重。`/sdcard` FUSE 删除权限问题已通过 PID=`/dev/leap_link.pid`、日志 `/dev/null` 修复。

## 7. 最小客户端接入（车友开发只改几行）

- 示例源码：[shared/C11Privilege/ActiveLinkClient.java](../../shared/C11Privilege/ActiveLinkClient.java)（纯 Java、无 Android/第三方依赖，可直接复制到工程；包名 `com.c11.linkclient`）。
- 自动完成：首次注册、每 15s 续租、收到 `lease_expiring` 立即续租、SSE 断线重连、404/401 重新注册、注销。
- exp.8 起客户端自动完成：仅记录**成功处理的 `event` 帧 seq** 作为重放游标（telemetry/invoke/lease 不推进；`overflow` 丢失事件仍为已知缺口）；断线/重连时在流地址追加 `lastSeq=<n>` 续传错过的离散事件；从 register/hello 记录 `epoch`，发现底座重启（`epoch` 变化）自动清空旧游标并重新注册；`handler.onMessage` 抛异常时不推进该帧游标（下次重连可重放该事件）。`hello.signals`、`overflow`、`replay_gap` 原样交给 `MessageHandler`，由应用决定是否重同步状态。旧版客户端仍可连接新底座（不续传、不识别的新类型会作为普通 JSON 交给 handler，建议处理或忽略未知 `type`）。
- 车友 App 只需：

```java
ActiveLinkClient link = new ActiveLinkClient(
        "http://127.0.0.1:8092", "<当前token>",
        "com.example.cam", "360 影像联动", "1.0.0",
        msg -> {
            // msg 是 JSON 文本；例如收到 invoke 时按 method 分发
            if (msg.contains("\"type\":\"invoke\"") && msg.contains("\"method\":\"openCamera\"")) {
                openCamera();
            }
        });
link.subscribeEdge("signal.turn");                 // 只要转向事件
link.subscribeEdge("signal.fault.*");              // 故障灯事件
link.subscribeContinuous("telemetry.vehicle", 10,  // 车速/档位/电压等 10Hz
        "speed", "gear", "motorVoltage", "regenPower");
link.callback("openCamera", "signal.turn");        // 允许底座反向调用
link.start();
```
- 不想用示例类也可直接按本规范实现：一次 POST 注册 + 读 SSE 行 + 每 15s POST 续租即可。
- 多应用接入建议：每个应用只保持一条 SSE 连接；不要各自去 pump 或直连 SOME/IP；连续量按需声明 `fields` 与较低的 `rateHz`（如 UI 1–10Hz），只有真正需要高频的才订阅 50Hz；收到 `overflow`/`replay_gap` 时拉一次 `/api/state?source=live` 对齐；慢客户端只会丢自己的旧消息，不影响其它应用。

## 8. 实现与离线验证状态（2026-12-18）

已落地文件：
- 服务端核心：[ActiveLinkManager.java](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/link/ActiveLinkManager.java)（纯 Java，可离线单测）
- 极简 JSON：[MiniJson.java](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/link/MiniJson.java)
- 语义归一化层：[VehicleSignalNormalizer.java](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/link/VehicleSignalNormalizer.java)（首批已实现：turn/hazard、gear 原始枚举、fault.* 故障灯/告警边沿、telemetry 的 speed/cruiseSpeed/energyRecoveryMode/batteryVoltage/batteryCurrent/steeringAngle/motorCurrentURaw/motorCurrentWRaw；motorVoltage/regenPower/powerKw 因来源未确认暂不输出、不编造）
- HTTP/SSE 接入：[PrivilegeWebServer.java](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/PrivilegeWebServer.java)（`/api/link/register|stream|unregister|reply|status|feed`；强制 token（仅新 link 路由；全接口 token 收口待后续安全收尾））
- 最小客户端：[shared/C11Privilege/ActiveLinkClient.java](../../shared/C11Privilege/ActiveLinkClient.java)
- 事件源管理（已上机验证）：[LinkDaemonManager.java](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/link/LinkDaemonManager.java)；`/api/link/feed`；资产 `someip/leap_link` + `someip/events351.txt`；首次成功注册自动后台拉起 daemon；状态可查 `running/connected/pid/lines/lastError`；PID 放 `/dev/leap_link.pid`（避开 `/sdcard` FUSE 删除权限问题）。
- 离线单测（本机 JDK17，临时测试程序）：
  - `ActiveLinkManager`：注册/hello/turn 事件/故障通配/invoke/字段过滤遥测/租约缩短版（1.5s）的 `lease_expiring`→续租→再次过期→`lease_expired`→清理/替换旧会话关闭/断线宽限清理/限额与非法输入全部通过；
  - `VehicleSignalNormalizer`：9106/9107/9108 转向/双闪组合与边沿去重、故障灯 on/off/同值不重发、档位原始值、double 物理量（车速/电压/电流/转角）与能量回收模式解码、缺失量不编造全部通过；
- `ActiveLinkClient`：对本地 mock HTTP/SSE 服务验证注册、SSE 收 hello/invoke、自动续租全部通过；
- **高频遥测（2026-12-18 修复）**：旧实现由 200ms 调度 tick 驱动遥测，实际出口被限制在约 5Hz（即使订阅 10–20Hz）。现改为 `updateTelemetry()` 事件驱动 + 接入即发初始快照 + 到期兜底补发，`MAX_RATE_HZ` 提到 **50**；离线 `HighRateTest`（50Hz 订阅、约 100–200Hz 源更新）实测有效约 **43.9–44.1Hz**，字段过滤/初始快照/最新值合并通过；租约/清理仍由 50ms 轻量调度负责。真实车速/电机功率/动能回收/充电等能否达到该频率取决于源 SOME/IP/CAN 事件频率与数据源（待 ECU 唤醒实测）。
  - `gradle --offline assembleDebug` 通过（debug APK 2,609,284 B，SHA-256 `A3A9D296…49E7D8`，仅离线构建，**尚未安装上机**）。

- `leap_link` 已纳入 assets 与 `LinkDaemonManager` 标准启停（`/api/link/feed` + 首次注册自动后台启动），并已完成上机验证；当前仍是单 CAN 服务；仍需增加 WHEEL 多服务订阅/白名单、loopback 握手鉴权，并实车抓取按键。

待上机/后续：
- 真实 vsomeip daemon→底座本地事件通道（目标 event-driven，非高频文件轮询）与 turn/gear/speed/故障灯实际来源映射；
- WHEEL+CAN 媒体键实车抓取 + 规范动作去重（下次非远程上机）；
- `debounceMs`/服务端边沿去抖归一化层（当前 manager 仅按 publish 事件匹配订阅；由信号层保证只在变化时发布）；
- 全 HTTP 接口统一 token/白名单（T-07）、开机静默 ADB/防杀（T-11/T-12）。

### 8.1 2026-12-19 多应用分发增强（已随 v0.1.6-exp.8 发布；离线验证通过，实车多应用压测/长稳未做）

代码改动仅 4 个已跟踪文件（另更新本契约、PROTOCOL/README/C11Privilege 等文档；本机临时测试源不入库）：`ActiveLinkManager.java`（分发内核）、`PrivilegeWebServer.java`（SSE 游标解析/`id:` 行）、`VehicleState.java`（`/api/state` 回退采样单飞合并）、`shared/C11Privilege/ActiveLinkClient.java`（自动续传/epoch 重置）。`c11-link/1` 协议向后兼容；`build.gradle` 版本未改，仍 `0.1.5(6)`；未改 `assets/dfx`、未改 CarTool 独立仓。

- **扇出热路径**：订阅在注册/更新时编译成 `SessionPlan`（edge 模式列表、遥测最高 rateHz、有序字段列表）；离散事件一次分配 seq、一次序列化，多订阅者共享同一不可变 JSON 帧（重放也用同一帧）；遥测同一次 `updateTelemetry` 内按相同字段列表复用 data JSON 模板；`randomHex` 改查表避开 Formatter 开销。
- **续传/恢复**：`EVENT_REPLAY_CAPACITY=128` 环形缓冲；`attachStream(..., Long lastSeq)` 重载（旧 2 参签名保留并委托 null）；`epoch`（16 位十六进制随机）与 `latestSeq`；`hello.signals` 快照；`replay_gap`；慢客户端 `overflow` 控制帧（不计入 droppedTotal 对控制帧的误计）。
- **默认限额**：`DEFAULT_MAX_CLIENTS=64`、`QUEUE_CAPACITY=256`、`EVENT_REPLAY_CAPACITY=128`；原有 6 参构造器保持签名兼容。
- **HTTP 接入**：`/api/link/stream` 支持 `lastSeq` 查询参数与 `Last-Event-ID` 头（非法 lastSeq 回退 header）；预审修复后 `writeSse` **仅对 `event` 帧**输出标准 `id: <seq>` 行。
- **旧应用兼容**：不传游标的旧客户端只多收到 hello 中附加字段与 `id:` 行；`/api/link/status` 仅增字段，旧字段名全部保留；旧 `ActiveLinkClient` 不识别的新帧类型作为普通 JSON 交给应用（建议应用忽略未知 `type`）。
- **离线验证（本机 JDK 17，纯 JVM；测试源在 `%TEMP%\c11_linkopt\tests\`，未入仓；均无 Android/车机参与）**：
  - 既有回归：`ActiveLinkManagerTest`（租约/续租/替换/过期/宽限/通配/invoke/字段过滤/非法输入）通过；`HighRateTest` 通过（50Hz 订阅实测约 42.3Hz > 旧 5Hz 上限）；`NormalizerTest` 通过；`ClientMockTest`（旧客户端路径）通过。
  - 新增 `LinkFanoutV2Test`：81 项断言全部通过（共享事件帧、订阅计划热更新、hello 旧字段+快照、同游标/跨会话重放、不重放 invoke/telemetry、`replay_gap` 窗口与边界、`overflow` 提示与丢弃计数、遥测字段顺序/模板/限额常量）。
  - 新增 `ActiveLinkClientResumeTest`：12 项断言全部通过（同 epoch 重连带 `lastSeq=7`；模拟底座重启后旧会话 404 → 重新注册 → 新 epoch 流不带旧游标）。
  - 新增 `LinkStressTest`：64 订阅者 + 2 并发发布线程 + status 查询线程，最终运行 2726ms、发布 2201 事件/741 次遥测更新，读者收到 49101 个 event 帧、388 个 telemetry 帧、74 次 overflow 通知，每会话 seq 严格递增、0 解析错误、无死锁；过载时 dropped=35442 与 overflow 提示按设计工作（说明：这是 JVM 冒烟，不是 Android 长稳/容量验收）。
  - 新增 `VehicleStateCoalesceTest`（Android 极简桩 + 真实 `VehicleState` 源码，本机 JVM）：11 项断言全部通过——8 个并发冷缓存 `read(false)` 只调用一次 `VSomeipSampler.sampleCan` 且共享同一快照；缓存命中 0ms 不再采样；4 个并发 `read(true)` 合并为一次采样；其后的顺序 `read(true)` 才重新采样；daemon 活跃时 live 快照 0 次采样且字段正确。
  - 微基准 `FanoutBench`（同一源码分别编译到 exp.7 基线 `git HEAD` 与工作树；64 客户端×5 轮，取中位数；仅 JVM 相对对照，不代表车机）：最终源码运行——事件扇出 2000 条 593.70ms→106.46ms（约 5.6×）；同字段遥测 120 次更新活跃耗时 145.38ms→38.90ms（约 3.7×）；4 种字段混合遥测 111.02ms→51.00ms（约 2.2×）。同机首版增强另一组五轮为 117.69/31.59/32.22ms（约 5.0×/4.6×/3.5×），JVM 抖动明显，结论只宜表述为热路径约 2–6 倍相对改善。
  - `gradle --offline --no-daemon assembleDebug` 成功（`BUILD SUCCESSFUL in 1m 42s`）；工作树未发布 APK **2,777,110 B**、SHA-256 `22bf6b68eec1144dad9b0ecf53ee1bdd621d43ce1c47d57976e680375cf962df`（v2 debug 同证书 `967db0db…ca8b`；未上机、未发布；详见本机实施记录）。
- **未验证/边界**：未装车、未连接车机；Android ART 下的性能/内存/线程数未测；128 条窗口在高事件率下能覆盖的离线时长取决于事件频率（例如 WHEEL/CAN 原始按键高频可能不足 5s 断线宽限，客户端须依赖 `replay_gap` 重同步）；`overflow` 为至多通知（仅 `poll` 时返回）；`invoke` 不重放；`replay_gap` 后不自动推送全量快照；`/api/state` 单飞只覆盖同一进程，仅以简化 Android 桩 JVM 验证，未在车机验证实际 20s pump 采样并发与调用方 HTTP 超时。

## 9. 上机实测记录（2026-12-18 11:20–11:45，哨兵休眠状态）

> 车机远程连接可用后，安装离线构建的新 APK（2,610,492 B，SHA-256 `1B7E1FA6D2AAF1565272F6E917C0DE27DBD0194F48CFF138196F06986C8509A0`，`pid=5224`，port=8092，`linkFeedPort=18093`）。测试全程未发送任何车辆控制命令，未改动哨兵/锁车状态。

### 9.1 HTTP/SSE/租约实测（全部通过）
- 无 token / 错误 token → HTTP 401；`/api/link/status` 错 token → 401。
- 注册 `com.c11.activlink.test`（3 个订阅 + 1 callback）成功，返回 TTL 60000ms / renewAfter 15000ms / clientId / sessionToken / streamUrl。
- SSE：HTTP 200 `text/event-stream`；首帧 `hello`；每 10s `: ping`；连接稳定保持。
- 续租：T+16.3s 用**同一个 register 接口**带 clientId+sessionToken 续租 → success，TTL 重置到约 60s，SSE 不断开。
- 到期：续租后剩余约 10s 收到 `lease_expiring`（remainingMs≈9829 @ T+66.6s）；继续不续租 → T+76.4s 收到 `lease_expired`，SSE 关闭；`/status` clients=0，会话已清理。
- `unregister` 正常，`/status` clients 回到 0；`counters` 显示 register=2；无 dropped/evictions。

### 9.2 native daemon → loopback → 归一化 → ActiveLink 实时链路
- 新增 `ActiveLinkFeedServer`（底座内，监听 `127.0.0.1:18093`，`/api/info` 返回 `linkFeedPort`）与 native `leap_link`（基于已验证的 `leap_final.cpp` 增加 loopback TCP 推送；内部路径 `_someip_build/leap_link.cpp`、`leap_link` 59,976 B SHA-256 `14EF65DB0966AAF254732C1F0BB57EF629E469D60B02451216902D158B754398`）。
- `leap_link` 用 pump 以 `setsid` 启动（PID 5435 root，leapmotor 域，订阅 CAN 36931/36932/17424 的 351 事件列表），启动日志显示 `link connected 127.0.0.1:18093`；pump 退出后 daemon 存活。
- **真实 CAN 遥测**：哨兵休眠期间 daemon 收到 872 条 `[MSG]` / **60 个唯一事件**（主要是 3130 电池电压、3131 电流、38129/38130 电机相电流原始值、22100/22107/22109 等周期量；ECU 休眠，唤醒时才有的转向/档位/车速/故障灯等大部分未发）。订阅者通过 SSE 9s 收到 46 帧真实 `telemetry`（约 5Hz），最后一条示例：`{"gear":"2","batteryVoltage":345.5,"batteryCurrent":0.4,"motorCurrentURaw":0,"motorCurrentWRaw":0}`（gear 来自此前测试注入；电池电压/电流等为真实 CAN 解码）。
- **实时事件/反向调用**：哨兵休眠时没有真实的离散变化事件可触发；为验证完整链路，通过 adb shell `toybox nc` 向 feed 注入合成原始事件行：`9106=01000000`（左转）→ SSE 收到 `event signal.turn=left` + `invoke onTurn`；`11108=01000000` → `signal.fault.esp=on`；复位后收到 `turn=off`、`fault.esp=off`。真实按键/信号变化的实车验证留待唤醒/非远程上机。
- 测试结束后已通过 pump 停止 `leap_link` 并清理 `/dev/leap_link`、`/dev/leaplibs`、sdcard 临时文件；底座新 APK 保持运行，DVR/哨兵未动。

### 9.3 上机新发现/待办
- 哨兵休眠时 SOME/IP 事件显著减少（约 60 个唯一事件/872 条，主要是电池与周期量），**自动哨兵状态机不能只依赖 CAN 转向/档位/落锁事件**；Settings.Global 的 `strCarVehicleLock=1`、`camera_acc_sts=0`、`gear_level=2` 可作为低功耗辅助输入（`strCarSentinelMode` 实测仍为 0，不能当实时状态位）。详见工作记录/上机纪要。
- 当前 `leap_link` 还是测试期手动 pump 启动（单 CAN 服务）；下一步把它纳入底座启停流程、增加 WHEEL 多服务订阅/白名单、loopback 握手鉴权，并实车抓取按键。

### 9.4 标准启停/自动启动上机实测（2026-12-18 12:35–12:47）

- 开发构建（含 LinkDaemonManager + assets someip/leap_link、events351.txt）：修复后 APK 2,655,938 B，SHA-256 A492F951A11EC52ACA1CBDF8821BCC0BBBA3FD6C785D166F6A7C674834F163E7；安装后 pid7427，/api/info linkFeedPort=18093、endpoints 含 linkFeed；错误 token → 401。车机 strCarVehicleLock=1、camera_acc_sts=0、gear_level=2、strCarSentinelMode=0 未变，未发送任何控制命令。
- **首次注册自动后台启动**：POST /api/link/register 返回 0.37s 成功（不阻塞）；/api/link/feed?op=status 期间 starting=true；约 21s 后 unning=true, connected=true, pid=7824, activeConnections=1, lines=302, lastError=""。随后打开 SSE 4s 收到 21 帧真实遥测：最后 {"batteryVoltage":345.5,"batteryCurrent":0.4,"motorCurrentURaw":0,"motorCurrentWRaw":0}（哨兵休眠下无转向/档位/车速/故障灯真实离散事件，未编造）。
- **显式生命周期**：/api/link/feed?op=start&wait=1 约 20.1s → running=true/connected=true/pid=7530；op=stop 约 20.1s → running=false/connected=false/pid0，设备 ps 无 leap_link；再次 start&wait=1 约 20.0s → pid=7667、connected=true、lines 持续增长；再次 stop 约 20.1s → 进程与 /dev/leap_link、/dev/leap_link.pid 已清理。测试结束最终 unning=false, connected=false, pid0，/sdcard/.c/someip/leap_link* 临时文件已清理；底座 pid7427 保持运行。
- **实测修复的 Bug**：首版 LinkDaemonManager 把 pid/日志放在 /sdcard/.c/someip/，第二次启动时 pump/root 删除 app/shell 归属的 pid/日志遇到 FUSE Permission denied，导致 daemon 已连接但 unning=false/pid=0。已改为 PID=/dev/leap_link.pid、daemon 日志 /dev/null（/dev tmpfs root 可写可删），stop 增加 killall leap_link 兜底；修复后重启/停止复测通过。
- 备注（历史开发期记录）：当时上机安装的是开发构建（versionName 仍为 0.1.3/code4，未发布）；自动启停随后已随 `v0.1.4-exp.5` 发布并上机验证。
### 9.5 /api/state 常驻快照快路径上机验证（2026-12-18 12:55–13:05）

- 开发构建（含 ActiveLinkManager 快照、VehicleSignalNormalizer 9144 落锁等、VehicleState.liveSnapshot）：APK 2,659,858 B，SHA-256 FF950E1BAFB917DFF2BEDFBEB8BD25E18F82FE8AD1E673F49FF62FBFC1BEB00B；安装后 pid8812。
- **真实休眠数据（核心字段不全）**：daemon 启动约 20.1s → running/connected/pid8677，真实遥测只有 atteryVoltage/ batteryCurrent/motorCurrent raw。/api/state 稳定约 **0.33–0.40s** 返回：{"success":true,"turn":"unknown","speed":-1,"gear":"2","locked":true,"steeringAngle":null,"steeringTorque":null,...}（gear/locked 由 Settings.Global gear_level/strCarVehicleLock 兜底；turn/speed/steering 缺失如实 unknown/-1/null，不编造）；调用 /api/state 后 eed status 仍 unning=true,connected=true,pid8677,lines174，daemon 未被干扰。
- **完整核心字段（通过向 feed 注入合成原始事件验证快路径）**：注入 9106=1/9107=0/9108=0、1110=2、11166=0.0、6106=-2.8、9144=1 后，/api/state?source=live 显示 signals {signal.turn:left, signal.gear:2, signal.locked:on,...}、	elemetry {batteryVoltage,batteryCurrent,motorCurrentURaw,motorCurrentWRaw,gear,speed:0.0,steeringAngle:-2.8,locked:true}，字段年龄 1.0–2.8s；/api/state 约 **0.37s** 返回 {turn:"left",speed:0,gear:"2",locked:true,steeringAngle:-2.8,steeringTorque:null}；单字段 ?what= 均 0.38–0.55s；调用后 eed status 仍 unning/connected/pid8910/lines153。验证后停止 daemon 并 force-stop/start 底座（pid9063）清空内存中的合成数据；哨兵/锁车状态未变，未发车控。
- **实测修复的冲突**：首版在 daemon 已连接时若实时字段不全，会回退 pump 启动 someip_sub 并争用同一 car_main_sub 槽位，导致 leap_link 断开。已改为：LinkDaemonManager.isActive()（connected 或 starting）为真时**绝不回退 pump**，返回部分快照+Settings兜底；仅 daemon 未运行时才走原 pump 采样。修复后复测通过。
- 新增只读诊断 GET /api/state?source=live（signals/telemetry/fieldAgeMs/daemonActive）；（记录于开发期 0.1.3/code4）；实时快照快路径随后已随 `v0.1.4-exp.5` 发布并上机验证。

### 9.6 WHEEL 多服务订阅接入与上机验证（2026-12-18 13:05–13:12）

- native leap_link 扩展为同一 car_main_sub vsomeip application 同时只读订阅：
  - CAN 36931/36932/17424（events351.txt 的 351 个事件）；
  - **WHEEL 4353/20737/18176 的 12 个方向盘按键事件**：4105/4112/4114/4115/4116/4118/4119/4120/4128/4129/4130/4131；仍然只 register_message_handler/subscribe，不发送任何 WHEEL/SOME/IP 控制。
- 资产更新：ssets/someip/leap_link 65,048 B，SHA-256 7C5D0B564BE16875D2B8139F5B14549DD35BB092B8E2D3E2C003F6DCD9A15D87；开发 APK（含 WHEEL 资产）2,659,858 B，SHA-256 B0670C773E9CE9546B31717FDEAD64A6C7AD26DDA8F2B07DDD02321F3E960912；安装后底座 pid9268。
- 上机手动 pump 启动（日志 /sdcard/.c/someip/leap_link_wheel.log，测试后已拉回本地并清理）：
  - link connected 127.0.0.1:18093、CAN 初始化/注册完成；
  - **WHEEL subscribe done svc=4353 inst=20737 grp=18176 events=12**（订阅流程正常、无崩溃）；
  - 日志窗口共 94 条 [MSG]（主要是 CAN 周期量如 22100/22109/22107/9112/9113 等），**无 41xx 按键事件**（期间没有按物理方向盘键），符合预期；日志已存档 补充资料/证据_20261218_WHEEL订阅leap_link.log。
- 归一化层新增（离线单测通过）：WHEEL 12 键 → signal.wheel.key（value=volume_wheel/music/speech/custom/auto_parking/mute/low_speed_warning/unlock/rear_mirror/mute_lite/screen_off/view_360；extra={source:"wheel",evt,raw}）；CAN 媒体键 45102/45103/45108 → signal.media.key（prev/next/pause；extra={source:"can_media",evt,raw}）；每次原始事件即发布，未区分按下/抬起，未做去重。
- **待完成/边界**：/api/wheel 的模式/映射动作尚未消费这些真实事件（当前仍为状态/映射/?test=）；WHEEL 与 CAN 媒体键统一 canonical 动作与短窗口去重需实车按键抓取后标定（下次非远程/有人按键时）；未按任何按键，未做车控；测试 daemon 已停止并清理 /dev/leap_link_wheel_test*、sdcard 临时文件；底座 dev pid9268 保留；哨兵/锁车状态未变（lock1/acc0/gear2/strCarSentinelMode=0）。

---

## 9. 全量 SOME/IP 原始透传 raw.someip.&lt;evt&gt;（2026-12-22，v0.9.0-rc.5+）

> 背景：车友反馈“订阅了 351 个事件，但只有约 50 个进入 signal.* / telemetry.vehicle，其余没有 raw 透传，客户端拿不到”。根因：`leap_link` 已订阅 351 CAN 事件（+WHEEL 12 键）并推入 `ActiveLinkFeedServer`，但 `VehicleSignalNormalizer.ingest()` 只把已定义语义分支调用 `publishSignal/updateTelemetry`，`default: break` 直接丢弃。

### 9.1 行为
- 每个 `[MSG] evt=<evt> len=<n> data=<hex>`（含已映射与未映射的全部 351 CAN + WHEEL 事件）在语义映射**之前**发布 raw 事件：
  - `topic = "raw.someip." + <evt十进制>`（例如 `raw.someip.9901`、`raw.someip.1110`、`raw.someip.4105`）
  - `value = payload 原始字节小写 hex`（如 `"01000000"`；完整保留，不截断）
  - `raw = true`（帧字段，便于客户端区分）
  - `extra`：
    - `evt`（int）、`len`（payload 字节数）、`data`（=value hex）
    - `bus`：WHEEL 12 键事件（4105/4112/4114/4115/4116/4118/4119/4120/4128/4129/4130/4131）→ `"WHEEL"`，其余 CAN → `"CAN"`
    - `service/instance/group`：CAN 默认 `36931/36932/17424`（`leap_link` CAN 订阅）；WHEEL `4353/20737/18176`
    - 解码提示（不是业务语义）：len≥4 时 `u32`（小端无符号）、len==4 时 `i32`（小端有符号）；len≥8 时 `double`（小端 float64，NaN/Inf 省略）
- **订阅**：客户端用 edge 订阅 `raw.*`（全部）或 `raw.someip.*`（全部 SOME/IP）或精确 `raw.someip.1110`；`ActiveLinkClient` 新增 `subscribeRaw()`（等价 `subscribeEdge("raw.*")`）。无需改旧客户端；semantic 订阅（`signal.*`, `telemetry.vehicle`）只收原来语义帧。
- **隔离**：
  - raw 帧只按 edge 订阅匹配投递给客户端；**不触发 callbacks**、不写入 `signal.*` 快照/`latestSignals`、不更新 `telemetry.vehicle` 字段；
  - raw **不进入语义 replayBuffer**（重连不重放 raw；需要对齐最新值时读 `/api/state?source=raw`）；
  - `raw` 使用同一个全局 `seq` 递增序列但独立计数器；`/api/link/status` 的 `counters.rawEvents` 计数；`capabilities` 增加 `raw_passthrough`；
  - raw 最新值另存 `latestRaw`（上限 1024 个 topic）供 `/api/state?source=raw` 快照：`{success:true,source:"raw-snapshot",ts,count,updatedAt,raw:{"raw.someip.9901":"01000000",...}}`。
- 帧示例：
```json
{"type":"event","seq":123,"ts":1790000000000,"topic":"raw.someip.9901","value":"01000000","raw":true,
 "extra":{"evt":9901,"len":4,"data":"01000000","bus":"CAN","service":36931,"instance":36932,"group":17424,"u32":1,"i32":1}}
```
- 客户端注意：351 原始事件频率可能远高于语义 `signal.*`，`raw.*` 订阅会增加队列/带宽；慢客户端仅丢自己的旧消息并收到 `overflow`（不会影响其他客户端）。只想要部分事件可订阅精确 `raw.someip.<evt>` 或前缀；需要业务含义请查 `CAN_SIGNALS_CN.json`/`SOMEIP_SIGNALS_351` 自行翻译（底座不猜未标定语义）。
- 验证：`RawPassthroughTest` 21 项（离线 JVM）覆盖未映射 9901、已映射 1110 双发、WHEEL 4105 元数据、double 提示、semantic 隔离/快照/计数；`run.ps1` 共 15 组全过。