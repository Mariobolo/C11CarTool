# C11Privilege v1.2.0 — 权限底座（分享测试版）

> 2026-12-15 · 2023 款零跑 C11（msmnile_gvmq / Android 9 / API 28）

**本版只保留一个通用发送接口**（`/api/someip?native=1&...`），不再有任何专用快捷入口。

---

## 一、已验证可用的能力

### 1. 仪表「让位」：1004 / 1005（SOME/IP，已实测）

**一句话：1005 撤遮罩（副屏出现全屏画面），1004 让位（Kanzi 停重绘、画面冻帧）。**
两者是同一机制：QNX `handleSwitchPpsMsg` 只认 `event ∈ {1004, 1005}`，
置 `[base+0xb00]=1` → `checkLcdShow()` 直接 return → 跳过重绘。

**通用接口参数（必须用 `meditation_pub` 身份 + 先停冥想 App）：**

```bash
# 1005=1 → 撤遮罩（2026-12-14 实测：副屏出现全屏画面）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'

# 1005=0 → 恢复
curl '.../api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=0&prestop=com.leapmotor.meditation'

# 1004=1 → 让位（Kanzi 停重绘）
curl '.../api/someip?native=1&app=meditation_pub&event=1004&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'

# 1004=0 → 恢复重绘
curl '.../api/someip?native=1&app=meditation_pub&event=1004&service=36935&instance=36936&group=37168&value=0&prestop=com.leapmotor.meditation'
```

**返回：** `{"success":true,"mode":"native","app":"meditation_pub","service":36935,"instance":36936,"group":37168,"event":1005,"value":"1","registered":true,"notified":true,...}`

**为什么必须 `meditation_pub`：** vsomeip 里这个 `appName` 是冥想 App 的（自动分配 clientId），
`lp_habGw`（pid 584，HAB 网关）订阅 `0x9047/0x9048` 的 eventgroup `0x9130`(37168)。
换成别的 appName（`car_main_pub` 等）offer 同样的 service 没人订阅 —— 实测无效。

**prestop 参数：** 发送前 `am force-stop <包名>`（逗号分隔，可多个，通用预处理）。
冥想 App 在跑时会占着 `meditation_pub` 的 vsomeip 注册，先停掉才能 offer 成功。

**上机日志（1004，2026-12-15 08:40）：**
```
REGISTER EVENT(0124): [9047.9048.03ec:is_provider=1]
OFFER(0124): [9047.9048:0.0] (true)
ON_AVAILABLE(9044): [9047.9048:0.0]
SUBSCRIBE(9044): [9047.9048.9130:ffff:0]
SUBSCRIBE ACK(0124): [9047.9048.9130.ffff]
```

---

### 2. 氛围灯（100% 成功，肉眼可见）

```bash
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'   # 红
curl '.../api/state?light=0,255,0'                     # 绿
curl '.../api/state?light=0,0,0'                       # 关
# → {"success":true,"ok":true,"status":118}
```
服务端日志：`leap_light_api: write_msg ret 0`

### 3. 车辆信号（22 项，零权限）

```bash
curl 'http://127.0.0.1:8092/api/state?source=settings'
```
档位 / 红绿灯 / 故障 / 胎压 / 座椅 / 音乐 / 导航 / 蓝牙 / 电话 / 音量 / 麦克风等

### 4. 当日 Token

```
20261214 → c115C3D90B6EC1D
20261215 → c110AD695173CF6
```
算法：`seed="c11suite|"+yyyyMMdd`，`FNV-1a64(seed) xor sha256(seed)[0:8] 小端`，取 `c11` + 12 位 hex。

---

## 二、通用 SOME/IP 发送接口

```
GET /api/someip?native=1&app=<appName>&service=<id>&instance=<id>&group=<id>&event=<id>&value=<payload>[&prestop=<pkg1,pkg2>]
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `native` | ✅ | 固定 1 |
| `event` / `service` | ✅ | eventId / serviceId |
| `instance` | — | 默认 32786 |
| `group` | — | 默认 32768 |
| `app` | — | appName（默认 car_main_pub）|
| `value` | — | 普通字符串，或 `hex:01000000` 传二进制 |
| `prestop` | — | 发送前 force-stop 的包名（逗号分隔）|

**成功的判据：** 返回 `notified:true`（走到 `notify returned` 说明 init/addGroup/addEvent/start 全通过）。
vsomeip 注册成功可在 logcat 看到 `Application/Client <id> (<app>) is registered`。

---

## 三、已确认走不通的

### 1. CAN BCM 21400 关背光 —— 无法从 Android 用 SOME/IP 发

- `21400 = OPCODE_CAN2_BCM_SCREENNOTDISPLAY`，是 QNX 侧 CAN2 帧，由 `switch` 的
  `App_Can2Data_Bcm_Handle` 处理。`libsocketcan.so` 只在 QNX 侧。
- 用 `hab_icu_pub` offer 36931 会被 vsomeip 拒绝：`OFFER(9043): was rejected as application: 010a is still alive`
  （`0x010a` = `lp_habGw`，**36931 的发布权被它占着**）。
- Android 侧对 21400 的订阅（`com.leapmotor.multimedia` `CtrlService`）是 **ICU→Android 的反向通知**。

**所以：让位（1004/1005）能做，关背光（21400）做不了。**

### 2. iqiyi_pub（0x9031 / 36913）发 1004

注册/offer 都成功，但**没有订阅者**（爱奇艺 App 本车未装）→ 无效果。
`0x9031` 是发给爱奇艺投屏用的入口，不是通用路径。

### 3. 其他

- SOME/IP 订阅收数据：`leapfinal` 能 init/subscribe，但进程约 1 秒被清掉
- 常驻进程：命令泵单次约 30 秒
- 转向灯等：不在 Settings.Global 里

---

## 四、历史更正

- 早期文档把 1004/1005 并列写成「仪表盘遮罩」，**实测 1004=让位、1005=撤遮罩**，
  两者都过 `handleSwitchPpsMsg`（event-0x3ec ≤ 1），不是两套机制。
- 车友 APK 的 `SENT OK` 是假的（`State is not registered,this notify is failed`）。
- 车友的成功路径是 `am start --display 2` 起冥想 App + 按键选场景，让其自己发 1005。

---

## 五、快速验证

```bash
curl 'http://127.0.0.1:8092/api/info'                    # 底座 + token
curl 'http://127.0.0.1:8092/api/state?source=settings'   # 车辆信号
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'     # 氛围灯
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'   # 撤遮罩
```

## 六、安全说明

- DF hook 只写页缓存（`libleaplogcat.so` 偏移 49316），重启即恢复，不改系统分区，SELinux 保持 Enforcing
- 不会开机自启执行 DF
- `/dev` 是 tmpfs，重启清空，底座自动重新部署
- 每次 SOME/IP 发送约 30 秒（含 close→hook→open→trigger）
