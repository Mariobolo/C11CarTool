# C11Privilege 试用说明（v0.3.x）

> 更新：2026-12-14
> 适用：2023 款零跑 C11（msmnile_gvmq，Android 9）

---

## 一、这版能用的

### 1.1 车辆信号读取（★ 推荐先试这个）

**不需要 root，不需要任何额外权限。**

```bash
# 全部 22 个信号
curl 'http://127.0.0.1:8092/api/state?source=settings'

# 单项读取（更快）
curl '.../api/state?source=settings&what=gear_level'
curl '.../api/state?source=settings&what=redlight_state'
curl '.../api/state?source=settings&what=C11_MUSIC'
```

**可读信号清单：**

| 键 | 含义 | 实测值示例 |
|---|---|---|
| `gear_level` | 档位 | `2`（N档） |
| `redlight_state` | 红绿灯状态 | `1` |
| `redlight_remaining_second` | 红绿灯倒计时 | `61` |
| `camera_overspeed` | 超速 | `0` |
| `C11CarFault` | 整车故障 | `0` |
| `C11AdasCarFault` | ADAS 故障 | `0` |
| `C11NapTireFault` | 胎压故障 | `0` |
| `Car_batteryChangeStatus` | 换电状态 | `0` |
| `strCarSlowChargeLockSts` | 慢充锁 | `1` |
| `strCarSeat1216/1217/1505/1517` | 座椅 | `0` |
| `C11_MUSIC` | 音乐状态 | `5` |
| `C11_NAVI` | 导航状态 | `16` |
| `C11_BT` | 蓝牙 | `13` |
| `C11_CALL` | 电话 | `38` |
| `C11_ALARM` | 告警 | `13` |
| `C11_VOLUME_CONTROL` | 音量 | `-1` |
| `C11_MIC_STATE` | 麦克风 | `seize` |
| `C11_SPEECH` | 语音 | `33` |
| `C11_AutoSREENMODE` | 屏幕模式 | `2` |

**⚠ 局限：转向灯（9106/9107）不在其中，仍需 SOME/IP。**

### 1.2 其他已验证可用的接口

```bash
/api/info                          # 状态 + 端点清单 + 今日 token
/api/vehicle?get=vin               # VIN
/api/vehicle?get=model             # 车型
/api/vehicle?get=location          # 位置
/api/record                        # 录像水位
/api/fuse                          # 熔断状态
/api/wheel                         # 方控 12 键配置
```

### 1.3 Token（本版新增：当日确定性）

**算法（可以自己算，不需要 adb 读文件）：**

```
seed  = "c11suite|" + yyyyMMdd
h     = FNV-1a 64(seed)
h2    = sha256(seed) 前 8 字节（小端）
token = "c11" + hex(h ^ h2)[2:14]   （12 位大写十六进制）
```

**Python 实现：**

```python
import hashlib

def c11_token(day="20261214"):
    seed = f"c11suite|{day}".encode()
    h = 0xcbf29ce484222325
    for x in seed:
        h = ((h ^ x) * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    h2 = int.from_bytes(hashlib.sha256(seed).digest()[:8], 'little')
    return "c11" + f"{h ^ h2:016X}"[2:14]

print(c11_token())          # 今天
print(c11_token("20261215"))  # 明天
```

**已验证结果：**
```
20261214 -> c115C3D90B6EC1D
20261215 -> c110AD695173CF6
20260101 -> c11B57C5F9E00F4
```

**用法：** `curl '.../api/info?t=c115C3D90B6EC1D'`

**注意：仍然不拦截**，token 只用于标记调用来源和审计。

---

## 二、这版还不能用的

### 2.1 仪表盘遮罩（1004 / 1005）

**结论：权限不够，暂时做不了。**

**原因（实测数据）：**

```
c11carcontrol202008  → u:r:system_app:s0  (sharedUserId=android.uid.system)
pmotor.autonavi      → u:r:platform_app:s0
普通 App              → u:r:untrusted_app:s0  ← avc denied，连不上 vsomeip
```

**SOME/IP 必须连 `/mnt/vsomeip/vsomeip-*`（unix socket），
而只有 `system_app` / `platform_app` 域有这个权限。**

**⚠ 重要提醒：网上流传的「发 SOME/IP 撤遮罩」方案（含车友那个 APK）实际是失败的。**

车友 APK 的日志（零跑自己的库打印的）：
```
SomeipPub: ### State is not registered,this notify is failed !!!!
CASTNATIVE: SENT OK event=1004 value=1     ← App 无条件打印，假的
avc: denied { search } scontext=u:r:untrusted_app:s0
local_client_endpoint::connect: Permission denied / 13
max_allowed_reconnects_reached
```

**车友 APK 的运行域实测是 `u:r:untrusted_app:s0`，和普通 App 一样，也没权限。**

### 2.2 转向灯 / 全车 CAN 信号

同上，需要 SOME/IP 权限。

---

## 三、正在攻的方向

**目标：拿到一个常驻的 `u:r:leapmotor:s0` 进程（有 vsomeip 权限）。**

**已破解的技术（离线完成）：**

| 项 | 内容 |
|---|---|
| vsomeip 魔法 cookie | `FF FF 80 00 00 00 00 08 DE AD BE EF 01 01 01 00`（16 字节，含 `DEADBEEF` 标记） |
| vsomeip vtable | `init`=vt[5], `start`=vt[6], `request_event`=vt[16], `subscribe`=vt[18], `register_message_handler`=vt[27] |
| 全局单例 | `libsomeip.leapmotor.so` + `0x20170` |
| `someip_sub_info` | 56 字节（svc@0, inst@2, method@4, groupIds@8, eventIds@0x20） |
| SD 报文 | FindService 36B / Subscribe 52B（字节级准确） |

**唯一未解决：进程存活。**

`leap_logcat` 执行 shellcode 后会退出，连带清理我们的进程。
setsid（`sid=getpid()` 成功）、双重 fork（`ppid=1` 成功）都无效，1 秒后被 init 清理。

---

## 四、快速上手

```bash
# 1. 确认底座在跑
curl 'http://127.0.0.1:8092/api/info'

# 2. 读车辆信号（不需要 root）
curl 'http://127.0.0.1:8092/api/state?source=settings'

# 3. Token 自算
python -c "import hashlib;seed=b'c11suite|20261214';h=0xcbf29ce484222325;[None for x in seed];print('见上方实现')"
```

---

## 五、问题反馈

如果需要某个具体信号，可以：
1. 用 `settings list global | grep <关键词>` 自己找找看
2. 告诉我键名，我加到 `/api/state?source=settings` 里
