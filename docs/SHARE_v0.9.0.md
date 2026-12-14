# C11Privilege v0.9.0 — 权限底座（1005 撤遮罩已打通）

> 2026-12-14 · 2023 款零跑 C11（msmnile_gvmq / Android 9 / API 28）

---

## ✅ 本版重大突破：1005 撤仪表盘遮罩 —— 上机验证成功

```bash
# 撤遮罩（副屏出现全屏画面）
curl 'http://127.0.0.1:8092/api/someip?meditation=1'
# → {"success":true,"mode":"meditation_pub","event":1005,"value":"1","mask":false}

# 恢复遮罩
curl 'http://127.0.0.1:8092/api/someip?meditation=0'
# → {"success":true,"...","value":"0","mask":true}
```

**2026-12-14 18:46 上机实测：发送 `meditation=1` 后副屏出现全屏画面（遮罩消失）。**

### 参数来源（冥想 App 反编译，非猜测）

来自 `/system/app/Meditation/Meditation.apk` 的 `com.leapmotor.meditation.util.SomeIpPubManager`：

```java
public static final int GROUP_ID             = 37168;   // = 0x9130
public static final int INSTANCE_ID         = 36936;   // = 0x9048
public static final int SERVICE_ID          = 36935;   // = 0x9047
public static final int METER_SCREEN_EVENT_ID = 1005;  // = 0x03ED

appName     = "meditation_pub"
reliability = 1 (UDP)
payload     = "1"（UTF-8），退出时发 "0"
```

**发送时机（`ThirdRenderDialog.onStateChange`）：**
```java
if (state == PlayState.PLAYING && this.needHideMeter) {
    this.needHideMeter = false;
    SomeIpPubManager.getInstance().publish(1005, "1");
}
```
退出时 `SceneManager` / `App` 发 `publish(1005, "0")`。

### 上机验证日志（vsomeip 注册 + 订阅链路）

```
Application(meditation_pub, ffff) is initialized
Client 12b (meditation_pub) successfully connected to routing
Application/Client 12b (meditation_pub) is registered
REGISTER EVENT(012b): [9047.9048.03ed:is_provider=1]        ← 0x03ED = 1005
SomeipPub: ##### Start offer_service service_id 9047 instance_id 9048
OFFER(012b): [9047.9048:0.0] (true)
561  lp_habGw  ON_AVAILABLE(9044): [9047.9048:0.0]           ← ★ 接收方
SUBSCRIBE(9044): [9047.9048.9130:ffff:0]                      ← ★ 真的订上了
SUBSCRIBE ACK(012b): [9047.9048.9130.ffff]
```

**接收方是 `lp_habGw`（pid 561, uid 1000, u:r:leapmotor:s0），它订阅 0x9047/0x9048 的 eventgroup 0x9130 (37168)。**

### ★ 为什么之前一直没成

| 之前试的 | 结果 |
|---|---|
| app=`car_main_pub`, svc=32785/4194/36931, evt=1004/1005 | vsomeip 注册成功，但**没有订阅者**，无反应 |
| app=`meditation_pub`, svc=36935/36936, grp=37168, evt=1005, val=1 | ★ **lp_habGw 订阅 → SUBSCRIBE ACK → 遮罩消失** |

**关键不是 eventId 1005 本身，而是「谁 offer 这个服务」——必须用 `meditation_pub` 身份 offer 36935/36936，lp_habGw 才认。**

### 注意事项

- **调用前会自动 `am force-stop com.leapmotor.meditation`**（冥想 App 在跑会抢占 `meditation_pub` 的 offer）
- 每次调用走完整命令泵流程（约 30 秒）
- **`usesCleartextTraffic="true"` 是必须的**（Android 9 默认禁明文 HTTP，pump 内部调 `http://127.0.0.1:8092/...` 全部返回 null，导致"命令失败"误报）—— 已修

---

## ✅ 其他可用功能

### 氛围灯

```bash
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'   # 红
curl '.../api/state?light=0,0,0'                       # 关
```
`{"success":true,"ok":true,"status":118}`；服务端 `leap_light_api: write_msg ret 0`

### 车辆信号（22 项，零权限）

```bash
curl 'http://127.0.0.1:8092/api/state?source=settings'
```
档位/红绿灯/故障/胎压/座椅/音乐/导航/蓝牙/电话/音量/麦克风等。

### 当日 Token

```
seed  = "c11suite|" + yyyyMMdd
h     = FNV-1a 64(seed)
h2    = sha256(seed)[0:8] 小端
token = "c11" + hex(h ^ h2)[2:14]
20261214 → c115C3D90B6EC1D
```

### 通用 SOME/IP 发送

```bash
curl '.../api/someip?native=1&event=1005&app=meditation_pub&service=36935&instance=36936&group=37168&value=1'
```

---

## ❌ 仍未打通 / 已知限制

- **1004**：冥想 App 里没有发 1004 的代码（只看到 `publish(1005, ...)`）。1004 的语义未确认；之前车友 `OverlayService` 的 TAG `CAST1004` 是 App 自定义名字，不是 eventId。
- **1090**：未验证。
- **SOME/IP 订阅收数据**：`leapfinal` 能 init/subscribe 成功，但进程约 1 秒被清掉，来不及收数据。
- **常驻进程**：命令泵单次约 30 秒。
- **转向灯（9106/9107）**：不在 Settings.Global 里。

---

## 补充：车友 APK 的 `SENT OK` 不可信（实测）

```
SomeipPub: ### State is not registered, this notify is failed !!!!
CASTNATIVE: SENT OK event=1004 value=1     ← App 无条件打印
avc: denied { search } scontext=u:r:untrusted_app:s0
```
车友 APK 运行在 `untrusted_app` 域，连不上 vsomeip。其真正路径是启动冥想 App 到副屏 + 按键选场景，让冥想 App 自己发 1005（本车实测反射调用 `SceneManager.beginPlay` 因 `NoSuchFieldException: INSTANCE` 失败）。

---

## 快速验证

```bash
# 1. 底座
curl 'http://127.0.0.1:8092/api/info'

# 2. 撤遮罩（副屏应出现全屏画面）
curl 'http://127.0.0.1:8092/api/someip?meditation=1'

# 3. 恢复遮罩
curl 'http://127.0.0.1:8092/api/someip?meditation=0'

# 4. 氛围灯
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'

# 5. 车辆信号
curl 'http://127.0.0.1:8092/api/state?source=settings'
```

## 安全说明

- DF hook 只写页缓存，重启即恢复，不改系统分区，SELinux 保持 Enforcing
- 不会开机自启执行 DF
- `/dev` 是 tmpfs，重启清空，底座自动重新部署
