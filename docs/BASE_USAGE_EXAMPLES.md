# C11Privilege 底座使用举例说明（公开版）

> 更新：2026-12-17。示例地址默认 `http://127.0.0.1:8092`，开放模式可直接请求（传 `t=<当日token>` 也可）。
> 文中标注 **【实测】** 的为本车机 2026-12-17 实测结果；**【待验证】** 的不要当作已保证能力。

---

## 0. 三套数据先分清

| 数据 | 规模 | 用途 | 位置 |
|---|---:|---|---|
| Settings.Global 车况键 | 22 项 | 零权限只读兜底（档位/红绿灯/故障/座椅/媒体状态等） | `/api/state?source=settings`；[SettingsVehicleSource.java](../apps/C11Privilege/app/src/main/java/com/c11/cartool/vehicle/SettingsVehicleSource.java) |
| SOME/IP 信号释义表 | 351 条事件 | event→英文名/中文/载荷类型(uint32 4B 或 double 8B)/值域/换算/分类/实测样本 | [SOMEIP_SIGNALS_351.csv](SOMEIP_SIGNALS_351.csv)、[SOMEIP_SIGNALS_351.json](SOMEIP_SIGNALS_351.json) |
| C11 CAN OPCODE 中文对照表 | 4,529 条 | CAN opcode→中文名称的完整字典（覆盖更广，不等于都能通过 SOME/IP 订阅到） | 内部知识库分享包；公开版待脱敏整理 |

---

## 1. 快速开始

```bash
# 看底座是否在线
curl -s 'http://127.0.0.1:8092/api/info'

# 零权限读 22 项车况信号
curl -s 'http://127.0.0.1:8092/api/state?source=settings'
curl -s 'http://127.0.0.1:8092/api/state?source=settings&what=gear_level'

# 氛围灯（Binder 直调）
curl -s 'http://127.0.0.1:8092/api/state?light=255,0,0'

# 通用命令（pump，慢，约 20s/次）
curl -s 'http://127.0.0.1:8092/api/exec?cmd=id'
```

---

## 2. `/api/state?source=settings` —— Settings.Global 22 项（零权限）

### 请求

```bash
curl -s 'http://127.0.0.1:8092/api/state?source=settings'
```

### 实际返回示例【实测 2026-12-17 15:18】

```json
{"success":true,"source":"Settings.Global","count":22,"values":{
  "gear_level":"2","camera_overspeed":"0","redlight_state":"1","redlight_remaining_second":"61",
  "C11CarFault":"0","C11AdasCarFault":"0","C11NapTireFault":"0","Car_batteryChangeStatus":"2",
  "strCarSlowChargeLockSts":"1","strCarSeat1216":"0","strCarSeat1217":"0","strCarSeat1505":"0","strCarSeat1517":"0",
  "C11_MUSIC":"12","C11_NAVI":"12","C11_BT":"13","C11_CALL":"38","C11_ALARM":"13",
  "C11_VOLUME_CONTROL":"0","C11_MIC_STATE":"seize","C11_SPEECH":"33","C11_AutoSREENMODE":"2"
}}
```

### 22 项完整键名

| key | 含义 | key | 含义 |
|---|---|---|---|
| `gear_level` | 档位 | `camera_overspeed` | 超速 |
| `redlight_state` | 红绿灯状态 | `redlight_remaining_second` | 红绿灯倒计时 |
| `C11CarFault` | 整车故障 | `C11AdasCarFault` | ADAS 故障 |
| `C11NapTireFault` | 胎压故障 | `Car_batteryChangeStatus` | 换电状态 |
| `strCarSlowChargeLockSts` | 慢充锁 | `strCarSeat1216` | 座椅 1216 |
| `strCarSeat1217` | 座椅 1217 | `strCarSeat1505` | 座椅 1505 |
| `strCarSeat1517` | 座椅 1517 | `C11_MUSIC` | 音乐状态 |
| `C11_NAVI` | 导航状态 | `C11_BT` | 蓝牙 |
| `C11_CALL` | 电话 | `C11_ALARM` | 告警 |
| `C11_VOLUME_CONTROL` | 音量 | `C11_MIC_STATE` | 麦克风 |
| `C11_SPEECH` | 语音 | `C11_AutoSREENMODE` | 屏幕模式 |

原理：system_app 会把 SOME/IP 收到的数据写入 Settings.Global，任何 App 可读。局限：转向灯 9106/9107、车速等动态量不在其中，需要走第 3 节的 SOME/IP 动态订阅。

---

## 3. `/api/state` —— 动态车辆状态（vsomeip 本地订阅，2026-12-17 新打通）

### 请求

```bash
curl -s 'http://127.0.0.1:8092/api/state'                # 全部
curl -s 'http://127.0.0.1:8092/api/state?what=turn'      # 转向灯
curl -s 'http://127.0.0.1:8092/api/state?what=speed'     # 车速
curl -s 'http://127.0.0.1:8092/api/state?what=gear'      # 档位
curl -s 'http://127.0.0.1:8092/api/state?what=steering'  # 方向盘角度
curl -s 'http://127.0.0.1:8092/api/state?what=lock'      # 落锁状态
curl -s 'http://127.0.0.1:8092/api/state?refresh=1'      # 忽略缓存强制重采
```

### 实际返回示例【实测 2026-12-17 15:17】

```json
{"success":true,"turn":"off","speed":0,"gear":"2","locked":true,
 "steeringAngle":-2.8,"steeringTorque":null,"ts":1797491875984,
 "raw":{"1110":"2","6106":"-2.8","9101":"1","9102":"1","9103":"0",
        "9106":"0","9107":"0","9144":"1","10105":"0","11166":"0","21400":"1"}}
```

### 字段与信号对应（已实测收到）

| 字段 | 事件 | 类型/解码 | 说明 |
|---|---|---|---|
| `turn` | 9106 / 9107 | uint32 小端 int32 0/1 | 左/右转向开关状态；都为 1→`hazard`，都 0→`off`，未知→`unknown` |
| `gear` | 1110 | uint32 枚举 0..3 | 档位位置枚举原值（现场值 `2`，P/R/N/D 映射待确认） |
| `speed` | 11166 | **double 小端，已是物理 km/h** | 实测 0；**不要再乘 0.05625** |
| `steeringAngle` | 6106 | **double 小端，已是物理角度°** | 实测 -2.8；**不要再套用表里的 raw×0.1−900** |
| `locked` | 9144 | uint32 bool，1=locked | `true`=已落锁，`false`=未落锁，`null`=未知 |
| `steeringTorque` | — | 无可靠事件 | 当前固定 `null`（旧文档的 6108 不在 351 表且实收不到） |
| `raw` | 9101/9102/9103/10105/21400 等 | 原值字符串 | 钥匙档位 ON1/ON2/ON3、定速车速、屏幕不显示等 |

### 性能与前提【实测】

- 一次采样：首次约 40s（含解压+部署原生客户端+3s 采样+pump），之后约 21s；结果缓存 15s，`?refresh=1` 强制重采。
- 原生客户端 `/dev/vsomeip_sub` 以 `car_main_sub (0x9003)` 槽位注册 vsomeip，**该槽位当前空闲**；若被系统占用会注册失败，可换其它未用槽位。
- 依赖 pump 运行（`/api/fuse?reset=1` 后可用）；不再依赖 c11sub 的 eth1 SOME/IP-SD 组播/UDP。

---

## 4. 351 条 SOME/IP 释义表的真实订阅/解码结果

- 2026-12-17 实测：对 CAN 服务 `36931/36932/group 17424` 一次性 `request_event` 351 条 + `subscribe(event=0xFFFF, major=0)`：
  - 收到报文 **413 条**，去重事件 **277/351**；
  - 收到的 277 条全部属于表内事件，**payload 长度与表定义 100% 匹配**（336 条 uint32(4B)、15 条 double(8B)）；
  - 74 条本次未收到：部分属于其它服务（如 301/12310 是 ICU 4161/20545/17920）、部分为变化才推送（媒体键 45102/45103/45108、部分告警/门盖/尾翼等），需按服务/分组继续接入或改变车辆状态再验证。
- 解码规则（实测）：
  - `uint32(4B)`：4 字节**小端 int32**；是否需要套用表里的系数/偏移要逐项确认（表里仅 16 条有换算，多为 DBC raw 换算）。
  - `double(8B)`：8 字节**小端 IEEE754**；**实测 6106=-2.8°、3130=343.2V、3131=20.1A 均为物理量，不可再套 raw×系数/偏移**（否则结果会错）。
  - 实测样本：`1110=2`、`9106=0`、`9107=0`、`9144=1`、`6106=-2.8`、`3130=343.2`、`3131=20.1`、`21400=1`，与表里样本方向一致。
- 数据文件：[SOMEIP_SIGNALS_351.csv](SOMEIP_SIGNALS_351.csv) / [SOMEIP_SIGNALS_351.json](SOMEIP_SIGNALS_351.json)。

---

## 5. SOME/IP 发布 / 车控写法

### 5.1 原生 publish（需要 pump，约 30s/次；参数可传字符串或 `hex:` 二进制）

```bash
# 通用发布
curl -s 'http://127.0.0.1:8092/api/someip?native=1&app=car_main_pub&service=36931&instance=36932&group=17424&event=45102&value=1'
curl -s 'http://127.0.0.1:8092/api/someip?native=1&app=hab_icu_pub&event=21400&service=36931&instance=36932&group=17424&value=hex:01000000'
```

- `prestop=<包名>` 可先 `am force-stop` 占用同一 appName 的应用；`app` 必须在 `/vendor/etc/vsomeip/someip.json` 已配置，且该槽位空闲。
- 让位/撤遮罩 1004/1005 的语义见 [MASK_1004_1005_SEMANTICS.md](MASK_1004_1005_SEMANTICS.md)。

### 5.2 `/api/wheel` —— 方控映射（目前仅 `?test=` 可手动触发；真实按键事件源待接入 vsomeip 订阅）

```bash
curl -s 'http://127.0.0.1:8092/api/wheel?mode=pass'
curl -s 'http://127.0.0.1:8092/api/wheel?key=4112&action=media:playpause'
curl -s 'http://127.0.0.1:8092/api/wheel?key=4115&action=publish:36931,45102,1'
curl -s 'http://127.0.0.1:8092/api/wheel?key=4131&action=launch:com.leapmotor.cameraaround'
curl -s 'http://127.0.0.1:8092/api/wheel?key=4130&action=exec:input%20keyevent%20223'
curl -s 'http://127.0.0.1:8092/api/wheel?test=4112'      # 仅模拟触发
```

WHEEL 服务 4353/20737/18176，12 键：4105 音量滚轮、4112 音乐、4114 语音、4115 自定义、4116 自动泊车、4118 静音、4119 低速提示音、4120 解锁、4128 后视镜、4129 静音精简、4130 息屏、4131 360 环视。是否能拦截原厂尚未验证。

### 5.3 其它已提供接口

```bash
curl -s 'http://127.0.0.1:8092/api/vehicle?get=vin'                   # VIN/车型/位置等（部分实测）
curl -s 'http://127.0.0.1:8092/api/vehicle?set=location&val=xxx'      # 可写项见 PROTOCOL
curl -s 'http://127.0.0.1:8092/api/record'                            # 录像水位/清理/标记
curl -s 'http://127.0.0.1:8092/api/fuse?reset=1'                      # 解除熔断（调试/恢复）
curl -s 'http://127.0.0.1:8092/api/update'                            # 更新中心双源检查
```

**写 Settings.Global（已有可走路径）**：CarTool 的 `DirectVehicleControl` 已实现用 `Settings.Global.putString/putInt(ContentResolver, …)` 直写 Settings.Global（需 `WRITE_SECURE_SETTINGS`，来源是静默 ADB 的 `pm grant`；本地 Binder 直写约 5–20ms，无需 adbd 常驻）。底座目前**尚未把 `/api/settings?set=` 端口暴露出来**（[CARTTOOL_BASE_MIGRATION_PLAN.md](CARTTOOL_BASE_MIGRATION_PLAN.md) 列为待补），但“不能写 Settings”是错误说法；正确路径是底座/应用先通过静默 ADB 授权或复用 CarTool 本地直写。常见空调/座椅/车窗/落锁等车控命令尚未在底座侧统一验证并整理成表，勿直接照搬未标注【实测】的写法。

---

## 6. 静默开启 ADB / 授权（已有验证路径，不是无权限）

- **属性通道**：`persist.sys.leap.wifiadb` 的 SELinux 类型是 `u:object_r:exported_system_prop:s0`，leapmotor 域 uid=0（pump/shellcode）可 `setprop persist.sys.leap.wifiadb 1`；系统 `init.rc` 在 boot 时会将其重置为 0（所以重启后需重新触发，不能自动执行 DF 的约束仍适用）。该属性置 1 后本机 adbd 会在 `127.0.0.1:5555` 监听（2026-12-18 08:57 复查：`wifiadb=1`，`adbd` 以 shell 运行）。历史研究（报告 138/139/`01_权限桥与DF注入.md`）已记录该路径与车友 carvoice 的实车验证。
- **ADB shell 通道**：底座已有 `AdbClientTananaev` / `/api/adb-tn`（`op=connect|disconnect|exec` 或 `?exec=<命令>`），连接 `127.0.0.1:5555` 后以 **shell uid=2000** 执行命令。该通道可以完成 `pm grant`、`appops set`、`am`/`input`、`settings` 等系统管理命令（`pm grant` 给自身/应用授予 `WRITE_SECURE_SETTINGS` 后，App 本地直写 Settings.Global 是已验证方案；Shizuku 本质也是通过 ADB 启动高权限进程再转发 Binder 调用，我们的底座转发只会更直接）。
- **注意**：`/api/exec` 直接走 pump（leapmotor uid=0）时，`pm/appops/settings/am/input` 仍受 Binder 限制；需要系统管理能力时应走“静默 ADB → ADB shell uid=2000”这条通道，而不是把 pump 命令失败误判为“无权限/不可实现”。
- 12-16 `/api/grant` 走 `adb-forced` 失败（0/3）是当时 ADB 通道未就绪/未连接成功，不是能力不存在；底座需把“pump 开 wifiadb → ADB connect → 授权/执行”串成可靠流程并处理失败重试/用户确认。
- 悬浮窗/副屏：系统原生支持副屏 `Presentation`（应用侧标准 API）以及 `am start --display <id>`/固定副屏应用（需走 ADB shell 或应用自身 API）；此前将其一概说成“无权限”不准确。涉及系统级授权/悬浮窗命令属于高风险操作，仍按后期方案（三方程序命令 + 底座白名单转发或其他方式）评估，不贸然开放。

---

## 7. ActiveLink v1 主动接口（注册 / SSE 推送 / 续租 / 反向调用）

> 2026-12-18 新增。完整规范见 [ACTIVELINK_V1.md](ACTIVELINK_V1.md)，最小 Java 客户端见 [examples/ActiveLinkClient.java](examples/ActiveLinkClient.java)。  
> 该组接口**强制校验当前每日 token**（POST JSON `"token"`；GET/SSE 用 `?t=<token>` 或 `X-C11-Token`）。核心/归一化/客户端已离线实现并通过单测/mock；真实 vsomeip daemon→底座事件流待上机联调。

### 7.1 获取今日 token 并注册
```bash
# 今日 token 从 /api/info 的 auth.token 读取（或按 AuthToken 算法自行计算）
TOKEN=$(curl -s http://127.0.0.1:8092/api/info | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

curl -s -X POST http://127.0.0.1:8092/api/link/register \
  -H 'Content-Type: application/json' \
  -d "{\"protocol\":\"c11-link/1\",\"token\":\"$TOKEN\",
       \"appId\":\"com.example.cam\",\"package\":\"com.example.cam\",\"name\":\"360 影像联动\",\"version\":\"1.0.0\",
       \"subscriptions\":[
         {\"topic\":\"signal.turn\",\"mode\":\"edge\"},
         {\"topic\":\"signal.fault.*\",\"mode\":\"edge\"},
         {\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10,\"fields\":[\"speed\",\"gear\",\"batteryVoltage\"]}
       ],
       \"callbacks\":[{\"method\":\"openCamera\",\"when\":\"signal.turn\"}]}"
```
成功响应字段：`clientId`、`sessionToken`、`leaseTtlMs:60000`、`warnBeforeMs:10000`、`renewAfterMs:15000`、`expiresAt`、`streamUrl`。保存 `clientId` 和 `sessionToken`（示例里记作 `CID`/`ST`）。

### 7.2 打开 SSE 持久流（服务端→App，一对多推送）
```bash
curl -N "http://127.0.0.1:8092/api/link/stream?t=$TOKEN&clientId=$CID&sessionToken=$ST"
```
- 首帧 `data: {"type":"hello",...}`；之后 `event` / `telemetry` / `invoke` / `lease_expiring` / `lease_expired`，10s 无消息会有 `: ping` 注释心跳；
- `event` 例：`{"type":"event","seq":2,"ts":...,"topic":"signal.turn","value":"left"}`；
- `telemetry` 例：`{"type":"telemetry","seq":...,"topic":"telemetry.vehicle","data":{"speed":42,"gear":"2","batteryVoltage":392.6}}`；
- `invoke` 例：`{"type":"invoke","id":"inv-3","method":"openCamera","params":{"topic":"signal.turn","value":"left",...}}`。

### 7.3 续租 / 更新订阅（同一个 register 接口）
```bash
curl -s -X POST http://127.0.0.1:8092/api/link/register \
  -H 'Content-Type: application/json' \
  -d "{\"token\":\"$TOKEN\",\"appId\":\"com.example.cam\",\"clientId\":\"$CID\",\"sessionToken\":\"$ST\",
       \"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"}]}"
```
- 带 `clientId+sessionToken` → 校验后更新订阅/回调并把租约重置为 **60s**，现有 SSE 不断开；
- 建议客户端每 **15s** 自动续租一次；剩余 **10s** 服务端会推 `lease_expiring`（收到可立即续租）；
- 到期未续 → 推 `lease_expired`、关闭 SSE、删除会话/队列；断线后 **5s** 内可用同 `clientId+sessionToken` 重连恢复；过期/404 则清空 clientId 重新首次注册；无持久化死注册。

### 7.4 状态 / 注销 / 回执
```bash
curl -s "http://127.0.0.1:8092/api/link/status?t=$TOKEN"      # 活跃会话、剩余租约、限额、dropped 计数
curl -s -X POST http://127.0.0.1:8092/api/link/unregister -H 'Content-Type: application/json' \
  -d "{\"token\":\"$TOKEN\",\"clientId\":\"$CID\",\"sessionToken\":\"$ST\"}"
curl -s -X POST http://127.0.0.1:8092/api/link/reply -H 'Content-Type: application/json' \
  -d "{\"token\":\"$TOKEN\",\"clientId\":\"$CID\",\"sessionToken\":\"$ST\",\"id\":\"inv-3\",\"ok\":true,\"result\":{\"opened\":true}}"
```

### 7.5 车友 Android/Java 最小接入
```java
ActiveLinkClient link = new ActiveLinkClient(
    "http://127.0.0.1:8092", TOKEN, "com.example.cam", "360 影像联动", "1.0.0",
    msg -> {
        // 处理事件/遥测/反向调用；如 msg 含 "type":"invoke" && "method":"openCamera" → 打开摄像头
    });
link.subscribeEdge("signal.turn");
link.subscribeEdge("signal.fault.*");
link.subscribeContinuous("telemetry.vehicle", 10, "speed", "gear", "batteryVoltage");
link.callback("openCamera", "signal.turn");
link.start();   // 自动注册/续租/重连/过期重注册
```
只需复制 [examples/ActiveLinkClient.java](examples/ActiveLinkClient.java)（纯 Java 无第三方依赖）并实现一个消息处理函数。

### 7.6 当前状态与边界
- 已实现并单测：注册/续租/TTL/宽限/限额、SSE 推送、invoke/reply、status、遥测字段过滤与限速；`VehicleSignalNormalizer` 已接 turn/hazard/fault.*/gear 原始值/部分遥测。
- **未完成/待上机**：真实 vsomeip daemon→底座事件输入（当前需要发布源调用 normalizer/manager；HTTP 无任意事件注入接口，避免滥发）；WHEEL+CAN 媒体键抓取与去重；P/R/N/D 档位映射、`motorVoltage/regenPower/powerKw` 等缺失量不编造；旧接口统一 token 收口仍为 T-07；全量规格见 `ACTIVELINK_V1.md`。

## 8. 相关文档
- [ACTIVELINK_V1.md](ACTIVELINK_V1.md) —— C11 ActiveLink v1 主动接口标准（注册/租约/SSE/遥测/invoke）

- [PROTOCOL.md](PROTOCOL.md) —— 全部 HTTP 协议
- [SOMEIP_SIGNALS.md](SOMEIP_SIGNALS.md) —— 服务表与 1004/1005、方向盘等代表事件
- [SOMEIP_SIGNALS_351.json](SOMEIP_SIGNALS_351.json) —— 351 条完整释义（机器可读）
- [CAPABILITY_PROFILE_v1.2.0.md](CAPABILITY_PROFILE_v1.2.0.md) —— 能做到/做不到/怎么用
