# C11Privilege v0.8.0 — 权限底座（测试版）

> 2026-12-14 · 适配 2023 款零跑 C11（msmnile_gvmq / Android 9）

---

## ✅ 已实测可用的功能

### 1. 氛围灯控制（100% 成功，可肉眼验证）

```bash
# 红色
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'
# → {"success":true,"ok":true,"status":118}

# 绿色
curl '.../api/state?light=0,255,0'

# 关闭
curl '.../api/state?light=0,0,0'
```

**服务端确认：** `adb shell "logcat -d | grep 'write_msg ret'"` → `write_msg ret 0`

**接口：** `leap_light_service` / `com.leapmotor.light.ILeapLight` / code=1 setRgb(int len=16, int[16])

---

### 2. 车辆信号（22 项，零权限）

```bash
curl 'http://127.0.0.1:8092/api/state?source=settings'

# 单项
curl '.../api/state?source=settings&what=gear_level'
```

**实测可读：**

| 键 | 含义 | 实测值 |
|---|---|---|
| `gear_level` | 档位 | 2 |
| `redlight_state` | 红绿灯 | 1 |
| `redlight_remaining_second` | 倒计时 | 61 |
| `camera_overspeed` | 超速 | 0 |
| `C11CarFault` | 整车故障 | 0 |
| `C11AdasCarFault` | ADAS 故障 | 0 |
| `C11NapTireFault` | 胎压 | 0 |
| `Car_batteryChangeStatus` | 换电 | 0 |
| `strCarSlowChargeLockSts` | 慢充锁 | 1 |
| `strCarSeat1216/1217/1505/1517` | 座椅 | 0 |
| `C11_MUSIC` / `C11_NAVI` / `C11_BT` / `C11_CALL` / `C11_ALARM` | 娱乐/系统 | — |
| `C11_VOLUME_CONTROL` / `C11_MIC_STATE` / `C11_SPEECH` / `C11_AutoSREENMODE` | — | — |

**原理：** 零跑的 system_app 应用会把 SOME/IP 数据写进 `Settings.Global`，所有 App 都能读。

---

### 3. SOME/IP 发送（★ vsomeip 层已打通，但车机端未验证生效）

```bash
curl '.../api/someip?native=1&event=1004&service=36931&instance=36932&group=17424'
# → {"success":true,"notified":true}
```

**已确认 vsomeip 层完全正常：**
```
logcat:
  Initializing vsomeip application "car_main_pub"
  Client [9004] is connecting to [0] at /mnt/vsomeip/vsomeip-0
  Listening at /mnt/vsomeip/vsomeip-9004
  Client [115] is connecting to [9004]
  Application/Client 9004 (car_main_pub) is registered   ← ★ 注册成功
  notify returned                                        ← ★ notify 执行
```

**⚠ 但仪表盘遮罩无反应。已试过的组合：**

| service | instance | group | event | 结果 |
|---|---|---|---|---|
| 32785 | 32786 | 32768 | 1004/1005/1090 | success=true，仪表无反应 |
| 4194 | 20578 | 17664 | 1004/1005 | success=true，仪表无反应 |
| 36931 | 36932 | 17424/1/36864 | 1004/1005 | success=true，仪表无反应 |

**⚠ 请求车友协助验证：** 请在自己的车上试这几组参数，看仪表盘是否有反应。如果你们那边有效，说明是这台车的 QNX 配置不同。

---

## ❌ 已知未打通

1. **1004/1005 撤仪表盘遮罩** — SOME/IP 发送成功但无效果
2. **SOME/IP 订阅收数据** — `leapfinal` 能 init/subscribe 成功，但 1 秒后进程被清理，来不及收数据
3. **常驻进程** — 命令泵单次约 30-60 秒
4. **转向灯（9106/9107）** — 不在 Settings.Global 里

---

## 重要事实澄清（避免误导）

### ★ 关于「车友版发 1004/1005」的成功

**实测结论：那个 APK 的 `SENT OK` 是假的。**

零跑库自己打印：
```
SomeipPub: ### State is not registered, this notify is failed !!!!
CASTNATIVE: SENT OK event=1004 value=1     ← App 无条件打印，不看结果
avc: denied { search } scontext=u:r:untrusted_app:s0
local_client_endpoint::connect: Permission denied / 13
```

**那个 APK 运行在 `untrusted_app` 域，连不上 vsomeip，根本没发出去。**

### 车友真正的「仪表接管」路径

反编译他的 APK 得到的完整流程：
```
1. adb.shell("am start --display 2 -n com.leapmotor.meditation/.ui.scene.SceneListActivity")
   → 把冥想 App 启动到副屏
2. adb.shell("input keyevent KEYCODE_TAB ...")  → 选中场景
3. 冥想 App 播放 → 它自己发 SOME/IP 1005 → 遮罩撤掉
4. adb.shell("am force-stop com.leapmotor.meditation")  → 杀掉
5. adb.shell("am broadcast -a com.leapmotor.message.speech --es messageType MIC_FOCUS ...")
```

**这条路在本车实测也失败了：**
```
MED App init fail java.lang.NoSuchFieldException: INSTANCE
MED cause kotlin.UninitializedPropertyAccessException: lateinit property _context has not been initialized
```
（反射调 `SceneManager.beginPlay` 失败，这个固件版本的冥想 App 结构不同）

**按键模拟也失败：** `input keyevent` 发到主屏（display 0），跑到酷狗音乐去了。

---

## 关键技术资产（给后续开发者）

### SOME/IP 调用（已完全打通）

```c
void *h = dlopen("/system/lib64/libsomeip.leapmotor.so", RTLD_NOW | RTLD_GLOBAL);

// 符号偏移
init      = +0x7074   // leap_someip_pub::init(someip_info)
add_group = +0x7d80   // add_group(uint16)
add_event = +0x7e58   // add_event(uint16)
start     = +0x74b4   // start()
notify    = +0x8028   // notify(uint16 evt, const uint8* data, uint32 len)

base = (uintptr_t)init - 0x7074;
obj  = base + 0x20028;        // ★ 不是 0x20000

struct someip_info {          // 40 字节
    uint16_t serviceId;       // +0x00
    uint16_t instanceId;      // +0x02
    uint32_t pad;             // +0x04
    std::string appName;      // +0x08 (24 字节)
    uint8_t  reliability;     // +0x20
    uint8_t  pad2[7];         // +0x21
};
```

### 权限分界线（实测）

| 域 | uid | 能连 vsomeip |
|---|---|---|
| `u:r:system_app:s0` | 1000 | ✅ |
| `u:r:platform_app:s0` | 10082 | ✅ |
| `u:r:leapmotor:s0` | 0 | ✅（DF hook 拿到）|
| `u:r:untrusted_app:s0` | 10xxx | ❌ avc denied |

### CAN 服务（真实活跃）

```
serviceId 36931 (0x9043)
instanceId 36932 (0x9044)
eventId 11166 = 车速（double，实时更新）
```

---

## 快速验证

```bash
# 1. 底座
curl 'http://127.0.0.1:8092/api/info'
# → token: c115C3D90B6EC1D（当日）

# 2. 车辆信号
curl 'http://127.0.0.1:8092/api/state?source=settings'

# 3. 氛围灯（肉眼看）
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'

# 4. SOME/IP 发送
curl 'http://127.0.0.1:8092/api/someip?native=1&event=1004&service=36931&instance=36932&group=17424'

# 5. 确认 vsomeip 注册
adb shell "logcat -d | grep 'is registered'"
```

---

## 安全说明

- **DF hook 只写页缓存**（`libleaplogcat.so` 偏移 49316），重启即恢复，不改物理文件
- **不会开机自启执行 DF**
- **token 不拦截**，只标记调用来源
- **`/dev` 是 tmpfs**，重启清空，底座自动重新部署
