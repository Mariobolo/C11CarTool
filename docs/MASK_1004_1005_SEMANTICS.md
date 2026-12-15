# 1004 / 1005 让位与遮罩 — 完整语义（2026-12-15 上机验证）

## 一句话

**1004 和 1005 是同一套「让位」机制的两个入口**：QNX 侧 `handleSwitchPpsMsg()` 只看
`event_id - 0x3ec` 是否 ≤ 1（即 **1004 或 1005**），收到就把全局标志 `[base+0xb00] = 1`，
`checkLcdShow()` 于是直接 return，跳过 `switchBackground()` 与 `LpXml::startAnBackupKanzi()`
—— Kanzi 停止重绘、仪表冻在最后一帧。**这才是「撤遮罩」**。

**Android 层要真正露出画面，还需要第二通道：CAN BCM opcode 21400（0x5398）
`OPCODE_CAN2_BCM_SCREENNOTDISPLAY` → `setBcmScreenNotDisplay()` → 关背光。**
两条通道相互独立。

---

## 一、QNX 侧（反汇编证据）

### 1.1 入口

```
handleSwitchPpsMsg(int svc, int evt, char* data, int len) @ 0x39940

0x39a3c:  mov  w1, #0x9031          ; 36913
0x39a40:  cmp  w20, w1              ; service_id == 0x9031 ?
0x39a44:  b.ne 0x39dac              ; 不是则比其它服务
0x39a4c:  sub  w19, w19, #0x3ec     ; evt = event_id - 1004
0x39a50:  adrp x2, 0xa2000 ; "MMI_IQIYI_SERVICE_ID"
0x39a60:  cmp  w19, #0x1            ; 只接受 event ∈ {1004, 1005}
0x39a64:  b.hi 0x3a09c              ; 其余丢弃
0x39a68:  ldrb w19, [x21]           ; data[0] = '0' / '1'
0x39a78:  sub  w19, w19, #0x30      ; ASCII → 数值
0x39a88:  cmp  w19, #0x1
0x39a9c:  b.ne 0x39e78
0x39aa4:  str  w19, [x0, #0xb00]    ; ★ [base+0xb00] = 1  ← 让位标志
...
0x39e78:  str  wzr, [x0, #0xb00]    ; ★ [base+0xb00] = 0  ← 恢复标志
```

另有 `0x9047`（36935，冥想）分支同样处理 1004/1005。

### 1.2 消费方

```
checkLcdShow() @ 0x2e52c（192 字节）

0x2e53c:  add  x19, x19, #0xd48
0x2e540:  ldr  w0, [x19, #0xb00]    ; 读让位标志
0x2e544:  cbnz w0, 0x2e5e0          ; ★ != 0 → 直接 ret，跳过全部重绘
0x2e548:  bl   checkPicPoint
0x2e54c:  cbnz w0, 0x2e5e0
0x2e568:  ldr  w20, [x19, #0xb08]   ; 状态机 0/1/2/3
0x2e59c:  bl   0x17588 switchBackground()      ; 状态 1→2：切背景
0x2e5b8:  bl   0x6ad74 LpXml::startAnBackupKanzi()  ; 状态 2→3：启动 Kanzi 备用界面
```

---

## 二、两条独立通道

### 2.1 通道一：SOME/IP 让位（1004 / 1005）

| 发送方身份 | service / instance | event | 谁订阅 |
|---|---|---|---|
| `meditation_pub` | 36935 / 36936（0x9047 / 0x9048） | **1005** | `lp_habGw` (pid 584, 0x9044)，group 37168 (0x9130) |
| `meditation_pub` | 36935 / 36936 | **1004** | 同上 |
| `iqiyi_pub` | 36913 / 36913（0x9031 / 0x9031） | **1004** | 需爱奇艺 App 在（本车未装，实测无订阅者） |

**上机日志（2026-12-15 08:40，event=1004）：**
```
REGISTER EVENT(0124): [9047.9048.03ec:is_provider=1]      ← 0x03EC = 1004
OFFER(0124): [9047.9048:0.0] (true)
ON_AVAILABLE(9044): [9047.9048:0.0]                        ← lp_habGw 收到 offer
SUBSCRIBE(9044): [9047.9048.9130:ffff:0]
SUBSCRIBE ACK(0124): [9047.9048.9130.ffff]                 ← 订阅成功
```

**上机日志（2026-12-14 18:46，event=1005，已验证撤遮罩）：**
```
REGISTER EVENT(012b): [9047.9048.03ed:is_provider=1]      ← 0x03ED = 1005
OFFER(012b): [9047.9048:0.0] (true)
SUBSCRIBE ACK(012b): [9047.9048.9130.ffff]
→ 副屏出现全屏画面
```

### 2.2 通道二：CAN BCM 21400 关背光（独立于 SOME/IP）

CSV（`C11_CAN_OPCODE_中文对照表.csv`）：
```
OPCODE_CAN2_BCM_SCREENNOTDISPLAY,21400,0x5398,CAN2通道·屏幕不显示,libsocketcan.so;switch
OPCODE_BCM_ScreenNotDisplay1,9174,0x23D6,车身控制器·屏幕不显示1
```

QNX 反汇编：
```
App_Can2Data_Bcm_Handle @ 0x1bd6c
  0x1bd98:  ldrh w1, [x0, #0x2]        ; opcode
  0x1bd9c:  mov  w2, #0x5398           ; 21400 = OPCODE_CAN2_BCM_SCREENNOTDISPLAY
  0x1bda0:  cmp  w1, w2
  0x1bda4:  b.eq 0x1bdc8
  0x1bdc8:  ldr  w1, [x0, #0xc]        ; value
  0x1bdcc:  str  w1, [x0, #0x3c4]      ; m_Can2ScreenNotDisplay = value
  0x1bdcc:  ldr  w0, [x0, #0x3c8]      ; m_Can1ScreenNotDisplay
  0x1bdcc:  orr  w0, w1, w0            ; CAN1 | CAN2
  0x1bdcc:  cset w0, ne
  0x1bde8:  b    setBcmScreenNotDisplay()
```

```
setBcmScreenNotDisplay(int v) @ 0x1bc04    ; v ∈ {0,1}
    v == 1 → setBackLight(DisplayId=0, 0, 0)   ★ 关背光
             + setfaceRecognize(2)
             + 清空大量仪表状态字段
    v == 0 → 恢复背光
```

**Android 媒体 App 的接收示例**（`com.leapmotor.mediac11.service.CtrlService`）：
```java
if (serviceId == 36931 && instanceId == 36932 && eventId == 21400) {
    if (message.length == 4) {
        if (ConvertUtils.bytesToInt(message) == 1) {  // 大端 int
            isScreenOff = true; setScreenOff(true);   // "Recive the screen off"
        } else { isScreenOff = false; ... }
    }
}
```
`ConvertUtils.bytesToInt`：
```java
return (bytes[0] & 255) | ((bytes[1] & 255) << 8)
     | ((bytes[2] & 255) << 16) | ((bytes[3] & 255) << 24);
```
→ **小端 int**（`bytes[0]` 是最低字节）。所以 **1 要发 `01 00 00 00`**。

**21400 在 `lp_habGw` 的发布表里存在**（表 0x6008，621 个 uint16，含 21400/21401）。
它在 36931/36932（0x9043/0x9044）的 eventgroup 17424（0x4410）内。

---

## 三、通过底座 API 怎么发

底座已有通用 `native` 模式（任意 app/service/instance/group/event/value）。

```bash
# ★ 先停掉冥想 App（它长期占着 meditation_pub 的 vsomeip 注册）。
#   用通用参数 prestop=<包名>，不需要专用接口。

# 1005 = 撤遮罩（已验证，副屏出现全屏画面）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'

# 恢复（1005=0）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=0&prestop=com.leapmotor.meditation'

# 1004 = 让位（Kanzi 停重绘；同样必须用 meditation_pub 身份）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1004&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'
# → 日志：REGISTER EVENT … [9047.9048.03ec:is_provider=1] → SUBSCRIBE ACK

# 21400 关背光（payload 必须是 4 字节 int，小端 → 1 = 01 00 00 00）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=hab_icu_pub&event=21400&service=36931&instance=36932&group=17424&value=hex:01000000'

# 21400 开背光
curl '.../api/someip?native=1&app=hab_icu_pub&event=21400&service=36931&instance=36932&group=17424&value=hex:00000000'
```

> **`pubinit` 已支持 `hex:` 前缀传二进制 payload**（value 以 `hex:` 开头时按十六进制解码）。
> 之前用字符串 `"1"` 发 21400 无效：对端检查 `message.length == 4`。

---

## 四、上机记录与待确认

- 2026-12-15 08:40：`meditation_pub` 发 1004 → subscription ack 正常。
- 2026-12-15 08:40：用 `hab_icu_pub` 发 21400 `hex:01000000` → 未观察到
  `mScreenState` 变化（Android 侧日志 `CtrlService` 未打印）。
  **可能原因：订阅方（媒体 App）当时不在 36931 的订阅列表里，或者 QNX 通道
  需要另外的 CAN 报文格式（opcode 不是 SOME/IP event，而是 CAN 帧）。**
  之后已发 `21400 hex:00000000` 与 `1004=0` 恢复到安全状态。
- 2026-12-15 08:41：确认屏幕 `mScreenState=ON`，brightness=48，状态已恢复。

---

## 五、关键对象速查

| 对象 | 值 |
|---|---|
| `lp_habGw`（HAB 网关） | pid 584（重启后 pid 会变），uid 1000，u:r:leapmotor:s0，来自 /vendor/bin/lp_habGw（69KB） |
| `hab_icu_sub` | lp_habGw 的 sub 身份 appName |
| `meditation_pub` | 冥想 App 的 pub 身份（app id 自动分配） |
| `iqiyi_pub` | 0x9022；`iqiyi_sub` 0x9036 |
| `hab_icu_pub` | 0x9043；`hab_icu_sub` 0x9044 |
| `someip.json` | /vendor/etc/vsomeip/someip.json（2 个 services: 0x8011/0x8012、0x1062/0x5062） |
| 让位标志 | QNX `[base+0x0b00]`，由 handleSwitchPpsMsg 写 |
| 屏幕不显示 | CAN BCM 21400 (0x5398) → setBackLight / setfaceRecognize / 清仪表状态 |

---

## 六、只用通用接口（无专用快捷入口）

底座只保留一个通用发送接口 `native`：

```
/api/someip?native=1&app=<appName>&service=<id>&instance=<id>&group=<id>&event=<id>&value=<payload>[&prestop=<pkg1,pkg2>]
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `native` | ✅ | 固定 1 |
| `event` / `service` | ✅ | eventId / serviceId |
| `instance` | — | 默认 32786 |
| `group` | — | 默认 32768 |
| `app` | — | appName（默认 car_main_pub）|
| `value` | — | payload。普通字符串，或 `hex:01000000` 传二进制 |
| `prestop` | — | 发送前先 force-stop 的包名（逗号分隔）。用于释放被占的 appName |

本次已移除 `meditation=` / `meditation4=` 两个专用快捷入口。

### 关于 21400 的最终结论（已上机验证失败）

用 `hab_icu_pub` 发 36931/36932/17424 的 21400 → vsomeip **拒绝了 offer**：

```
OFFER(9043): [9043.9044:0.0] is now pending. Waiting for pong from application: 010a
OFFER(9043): [9043.9044:0.0] was rejected as application: 010a is still alive
```

`0x010a` 是 `lp_habGw` 的真实 app id —— **36931 的发布权已被 lp_habGw 占着**。
Android 侧无法用 SOME/IP 抢这个服务的 offer。

**结论：21400 是 QNX 侧 CAN2 帧（`switch` 进程 `App_Can2Data_Bcm_Handle` 处理），
不是 Android 能通过 SOME/IP 发的信号。** 它由 CAN BCM 总线送进 ICU。
`libsocketcan.so` 只存在于 QNX 侧（Android 上没有 can 接口、没有 socketcan 库）。
`CtrlService` 里对 21400 的订阅是【ICU → Android 的通知方向】（收到后关媒体播放），
不是 Android → ICU。

**因此「让位 + 关背光」两条通道里，Android 能做的只有 SOME/IP 让位（1004/1005）。
关背光 21400 需要 CAN 帧通道，目前未打通。**

### 本次操作记录

- 2026-12-15 08:44：`hab_icu_pub` 发 21400 `hex:01000000`（小端 int 1）→ 屏幕无变化
- 2026-12-15 08:48：`hab_icu_pub` offer 36931 → vsomeip 拒绝（被 0x010a 占用）
- 2026-12-15 08:50：用 native 发 1004=1 → success
- 2026-12-15 08:51：用 native 发 1004=0 → success，屏幕 `mScreenState=ON`（已恢复）
