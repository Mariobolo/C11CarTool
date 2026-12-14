# C11Privilege v0.8.0 — 权限底座

> 更新：2026-12-14
> 适用：2023 款零跑 C11（msmnile_gvmq / Android 9 / API 28）

---

## 一、本版新增能力

### ★ 1. SOME/IP 真实发送（重大突破）

**这是本项目第一次真正打通 SOME/IP 发送。**

```bash
# 发 1004
curl 'http://127.0.0.1:8092/api/someip?native=1&event=1004&service=32785&instance=32786&group=32768'
# → {"success":true,"notified":true}

# 发 1005
curl '.../api/someip?native=1&event=1005&service=32785&instance=32786&group=32768'

# 发 1090
curl '.../api/someip?native=1&event=1090&service=32785&instance=32786&group=32768'
```

**参数：**

| 参数 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `native` | ✅ | — | 固定 1，启用原生发送 |
| `event` | ✅ | — | eventId |
| `service` | ✅ | — | serviceId |
| `instance` | — | 32786 | instanceId |
| `group` | — | 32768 | eventgroupId |
| `app` | — | car_main_pub | appName（决定 clientId）|
| `value` | — | 1 | payload |

**原理（上机实测验证）：**
```
untrusted_app 域 → 连不上 vsomeip（avc denied）
↓
通过 DF hook 进入 u:r:leapmotor:s0（uid=0）
↓
dlopen /system/lib64/libsomeip.leapmotor.so
↓
按正确布局构造 someip_info（40 字节）
↓
init → add_group → add_event → start → notify
↓
vsomeip 日志：someip is registered  ★
```

**关键技术细节（避免重复踩坑）：**
- `leap_someip_pub` 全局对象在 `so基址 + 0x20028`（**不是 0x20000**）
- `someip_info` 布局：`serviceId@0`(u16), `instanceId@2`(u16), `appName@8`(std::string 24B), `reliability@0x20`(u8)，总 40 字节
- 必须用 `car_main_pub` 之类的已注册 appName（决定 clientId）

### 2. 氛围灯控制（100% 可用）

```bash
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'    # 红色
curl 'http://127.0.0.1:8092/api/state?light=0,255,0'    # 绿色
curl 'http://127.0.0.1:8092/api/state?light=0,0,0'      # 关闭
```

**返回：** `{"success":true,"ok":true,"status":115}`
**服务端确认：** logcat 里 `leap_light_api: write_msg ret 0`

**接口：** `leap_light_service` / `com.leapmotor.light.ILeapLight` / code=1 `setRgb(int len=16, int[16])`

### 3. 车辆信号读取（22 项，零权限）

```bash
curl 'http://127.0.0.1:8092/api/state?source=settings'
curl '.../api/state?source=settings&what=gear_level'
```

**可读：** 档位、红绿灯状态/倒计时、超速、整车/ADAS/胎压故障、换电状态、慢充锁、座椅×4、音乐、导航、蓝牙、电话、告警、音量、麦克风、语音、屏幕模式

**原理：** 零跑的 `system_app` 应用会把 SOME/IP 收到的数据写进 `Settings.Global`，而所有 App 都能读。

### 4. 当日确定性 Token

```
seed  = "c11suite|" + yyyyMMdd
h     = FNV-1a 64(seed)
h2    = sha256(seed)[0:8] 小端
token = "c11" + hex(h ^ h2)[2:14]

20261214 → c115C3D90B6EC1D
```

**Python 自算：**
```python
import hashlib
def c11_token(day):
    seed = f"c11suite|{day}".encode()
    h = 0xcbf29ce484222325
    for x in seed:
        h = ((h ^ x) * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    h2 = int.from_bytes(hashlib.sha256(seed).digest()[:8], 'little')
    return "c11" + f"{h ^ h2:016X}"[2:14]
```

---

## 二、其他 API

```bash
/api/info                          # 状态 + token + 通道
/api/vehicle?get=vin               # VIN
/api/vehicle?get=model             # 车型
/api/vehicle?get=location          # 位置
/api/record                        # 录像水位
/api/fuse                          # 熔断
/api/wheel                         # 方控 12 键
/api/exec?cmd=...                  # 命令执行（leapmotor 域，约 30-60 秒/次）
/api/logserver?op=open|close       # 启动/停止 leapmotor 域宿主
/api/df-run                        # 打 DF hook（幂等）
```

---

## 三、重要限制与真相

### 3.1 权限分界线（实测）

| 域 | uid | 能连 vsomeip |
|---|---|---|
| `u:r:system_app:s0` | 1000 | ✅ |
| `u:r:platform_app:s0` | 10082 | ✅ |
| **`u:r:leapmotor:s0`** | 0 | ✅（我们靠 DF hook 拿到）|
| `u:r:untrusted_app:s0` | 10xxx | ❌ avc denied |

### 3.2 ★ 关于「车友版 APK 发 1004/1005」

**实测结论：车友的 `SENT OK` 是假的。**

零跑库自己打印：
```
SomeipPub: ### State is not registered,this notify is failed !!!!
CASTNATIVE: SENT OK event=1004 value=1     ← App 无条件打印
avc: denied { search } scontext=u:r:untrusted_app:s0
```

车友的 APK 运行域是 `untrusted_app`，同样连不上 vsomeip。

**车友真正做成「仪表接管」用的不是 SOME/IP，而是：**
```
am start --display 2 -n com.leapmotor.meditation/.ui.scene.SceneListActivity
input keyevent ... （选场景）
→ 冥想 App 自己发 1005 → 遮罩撤掉
```

**这依赖冥想 App 能正常播放场景（需要内网资源）。**

### 3.3 进程存活限制

```
命令泵（leapmotor 域）单次执行约 1.5-2 秒后进程树被清理
setsid / 双重 fork / ppid=1 / execve 替换 leap_logcat 全部无效
```

**因此 API 里每个 native 发布都要走完整流程（close → hook → open → trigger），单次约 30-60 秒。**

### 3.4 已知未完成

- SOME/IP **订阅**（`leapfinal` 能 init/request_event/subscribe，但收不到数据）
- 常驻进程（长期运行）
- 转向灯（9106/9107）——不在 Settings.Global 里

---

## 四、快速验证

```bash
# 1. 底座在跑？
curl 'http://127.0.0.1:8092/api/info'

# 2. 车辆信号
curl 'http://127.0.0.1:8092/api/state?source=settings'

# 3. 氛围灯（肉眼看）
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'

# 4. SOME/IP 发送
curl 'http://127.0.0.1:8092/api/someip?native=1&event=1004&service=32785&instance=32786&group=32768'

# 5. 确认发送成功（看 logcat）
adb shell "logcat -d | grep 'someip is registered'"
```

---

## 五、注意事项

1. **DF hook 会写页缓存**（`libleaplogcat.so`），重启即恢复，不改物理文件
2. **不要开机自启执行 DF**
3. **`/dev` 是 tmpfs**，重启清空，底座会自动重新部署
4. **单次命令 30-60 秒**，别设太短的超时
5. **token 不拦截**，只用于标记调用来源
