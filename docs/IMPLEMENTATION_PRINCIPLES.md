# C11Privilege 实现原理（v1.2.0）

> 2026-12-15 · 2023 款零跑 C11（msmnile_gvmq / Android 9 / API 28）
> 本文回答：**「这套权限从哪来、为什么能控制仪表/氛围灯/SOME/IP」**
> 能力清单见 `CAPABILITY_PROFILE_v1.2.0.md`

---

## 0. 全景图

```
┌──────────────────────────────────────────────────────────────────┐
│  C11Privilege（com.c11.privilege，u:r:untrusted_app:s0，普通权限）│
│                                                                    │
│  HTTP :8092 ── PrivilegeWebServer                                 │
│      │                                                             │
│      ├─ /api/state?light= ──────────► leap_light_service (Binder)  │  ← 无需提权
│      ├─ /api/state?source=settings ─► Settings.Global (ContentResolver)
│      ├─ /api/vehicle?get= ──────────► system_sdk_service (Binder)
│      └─ /api/someip?native=1 ────┐                                  │
│                                  ▼                                  │
│                     DF 页缓存写（DfExecutor + libdfroot.so）         │
│                                  │  改 libleaplogcat.so 的页缓存     │
│                                  ▼                                  │
│         leap_logcat（u:r:leapmotor:s0, uid 0）加载 hook 后的库       │
│                                  │  → shellcode: sh -c ". /sdcard/.c/run"
│                                  ▼                                  │
│                    /sdcard/.c/run → sh 脚本（leapmotor 域执行）      │
│                                  │                                  │
│                                  ▼                                  │
│            /dev/pubinit（leapmotor 域 uid 0）                      │
│              dlopen libsomeip.leapmotor.so → vsomeip 注册            │
│                                  │                                  │
└──────────────────────────────────┼──────────────────────────────────┘
                                   ▼
                /mnt/vsomeip/vsomeip-0（unix socket）
                                   ▼
                vsomeip 路由（someip_route, 0x9000）
                                   ▼
                     UDP 192.168.1.3 → QNX 192.168.1.25:30509
                                   ▼
                  QNX: handleSwitchPpsMsg → 让位/撤遮罩
```

---

## 1. 权限从哪来 —— DF 页缓存写

### 1.1 问题

`com.c11.privilege` 是普通应用（`u:r:untrusted_app:s0`，selinux enforcing）。
它连不上 `/mnt/vsomeip/vsomeip-*`（avc denied），也读不到 `/vendor`、`/data` 等。

### 1.2 切入点：`leap_logcat`

系统里有个 init 服务：

```rc
service leap_logcat /system/bin/leap_logcat -b all
    user root
    group root
    seclabel u:r:leapmotor:s0
```

它是 **`u:r:leapmotor:s0` 且 uid=0**，每次 `logserver op=open` 就会由 init 拉起。
它加载 `/system/lib64/libleaplogcat.so`。

**关键：`libleaplogcat.so` 驻留在页缓存里，我们的 App 有权限写它（页缓存写，不是写磁盘）。**
改完页缓存后，新起的 `leap_logcat` 加载的就是改后的库。

### 1.3 DfExecutor：把页缓存写做出来

类 `DfExecutor`（`com.c11.cartool`，从 `SilentService.attempt()` 的 smali 逐行还原）：

1. `IpSecManager mgr = getSystemService("ipsec")`
2. `UdpEncapsulationSocket sock = mgr.openUdpEncapsulationSocket()`
3. `SecurityParameterIndex spi = mgr.allocateSecurityParameterIndex(127.0.0.1)`
4. `SecureRandom` 生成 32 字节 AES-256 key
5. `new DatagramSocket().getLocalPort()` 探测 senderPort
6. `IpSecTransform.Builder(ctx).setEncryption(new IpSecAlgorithm("cbc(aes)", aesKey))
     .setIpv4Encapsulation(sock, encapPort).buildTransportModeTransform(127.0.0.1, spi)`
   —— **`setIpv4Encapsulation` 不能少**
7. 调 native：`libdfroot.so --encap-port … --sender-port … --spi … --aes-key …`

native（`libdfroot.so`，APK 里的 `assets/dfx` 解压到应用文件目录）做实际的内核页缓存写：

- 通过 IPsec 的 UDP 封装端口把数据送进内核；
- 在 **`/system/lib64/libleaplogcat.so` 文件的页缓存**里改一段代码：
  偏移 **49316 (0xc0a4)** 处的原始 4 字节 `f4 4f be a9` 被改成 `ed 20 00 14`
  （一条 `b` 跳转，跳到我们注入的 shellcode）；
- **不写磁盘**：重启后页缓存丢失，系统恢复原样。

### 1.4 shellcode 做了什么

注入的 shellcode（`libcxx.S` 编译，位于 `libcxx_data`..`libcxx_end`）被 `leap_logcat` 加载后，
在某次调用时跳到它。它做的是：

```
execve("/system/bin/sh", ["/system/bin/sh", "-c", ". /sdcard/.c/run"], envp=NULL)
```

而 `/sdcard/.c/run` 写成：

```
. /sdcard/.c/c_<id>.sh
```

**因此：只要写 `/sdcard/.c/c_<id>.sh`，再让 `leap_logcat` 加载 hook 库并触发，
脚本就会在 `u:r:leapmotor:s0`、uid 0 下执行。**

### 1.5 触发时序（关键）

`leap_logcat` 只在**首次加载 hook 后的库**时走到 shellcode。如果进程已经在跑（老的、
未 hook 的库），再调 `syncLog` 不会重新走 shellcode 路径。

**实测 100% 成功的流程：**

```
/api/logserver?op=close          # 停掉当前 leap_logcat（旧进程）
   → 等 ~1.8s
/api/df-run                       # 写页缓存 hook（幂等）
   → 等 ~9s                       # 让 open 起的新进程真正加载库
/api/logserver?op=open            # 起新进程（加载 hook 后的库）
   → 等 ~9s
/api/leap-bridge?sync=system_log_service   # 触发 shellcode
```

> 早期版本「进程已运行就直接触发」→ 实测 `pump exit=1` 无输出。现在无条件重建进程。

### 1.6 为什么只活 ~1 秒

shellcode 执行后 `leap_logcat` 退出；init 认为服务挂了会重启它，并清理它的进程树。
试过 `setsid`、双 fork、`ppid=1`、`execve` 替换主程序 —— 全部 ~1 秒被清。
**所以命令泵每次只能跑一个短脚本（约 1.5-2 秒窗口），不能让进程常驻。**

### 1.7 底座的两个重要修复（否则整套不生效）

1. **dfx 版本缓存 bug**：`DfExecutor.resolveNativePath()` 原先只判断文件存在+可执行，
   更新 APK 后仍用旧 dfx。改为比较 assets 与磁盘长度，不一致就重新解压。
2. **`usesCleartextTraffic="true"`**：Android 9 默认禁明文 HTTP。pump 通道内部要
   调自己的 `http://127.0.0.1:8092/api/...`（`Sh.httpGetLocal`），不设这个属性时
   全部返回 null → 表现为「pump 命令失败」误报。**这是 1005 打通前的最后一个坑。**

---

## 2. SOME/IP 为什么能发

### 2.1 vsomeip 的访问控制

vsomeip 用 `/mnt/vsomeip/vsomeip-*` 这套 **unix socket**。
实测各域的访问结果：

| 域 | uid | 能连 |
|---|---|---|
| `u:r:system_app:s0` | 1000 | ✅ |
| `u:r:platform_app:s0` | 10082 | ✅ |
| **`u:r:leapmotor:s0`** | 0 | ✅ |
| `u:r:untrusted_app:s0` | 10xxx | ❌ avc denied |

**普通 App 连不上**（`local_client_endpoint::connect: Couldn't connect ... Permission denied / 13`）。
**leapmotor 域可以**（我们的 DF 通道正好拿到这个域）。

### 2.2 `libsomeip.leapmotor.so` 的关键结构（反汇编得出）

- `leap_someip_pub` 全局对象在 **so 基址 + 0x20028**（**不是 0x20000** —— 用错会卡死在 mutex）
- 导出符号（偏移）：
  - `init` +0x7074、`add_group` +0x7d80、`add_event` +0x7e58、`start` +0x74b4、`notify` +0x8028
- `someip_info`（40 字节）：
  ```
  +0x00 uint16 serviceId
  +0x02 uint16 instanceId
  +0x04 uint32 pad
  +0x08 std::string appName   (24 字节，libc++ SSO)
  +0x20 uint8  reliability
  +0x21 uint8[7] pad
  ```
- 调用链：`init(info)` → `add_group(grp)` → `add_event(evt)` → `start()` → `notify(evt, data, len)`

`pubinit`（`assets/pubinit`，48KB 静态编译）就是按这个布局手写的调用器：
它 `dlopen("/system/lib64/libsomeip.leapmotor.so")`，算好 `obj = base+0x20028`，
填 `someip_info`，调四个函数 + notify。

### 2.3 `leapmotor` 域里怎么跑 pubinit

`/sdcard` 不可执行 → 二进制要先 `cp` 到 `/dev/`（tmpfs）再 `chmod 755`。
libc++ 需要软链：`/dev/leaplibs/libc++_shared.so -> /system/lib64/libc++.so`，
运行时带 `LD_LIBRARY_PATH=/dev/leaplibs:/system/lib64:/vendor/lib64`。

`/api/someip?native=1&...` 就是干这些：

```
am force-stop <prestop 包名>          # 可选：释放被占的 appName
mkdir -p /dev/leaplibs; ln -sf ...libc++.so
cp /sdcard/.c/pubinit /dev/pubinit; chmod 755
LD_LIBRARY_PATH=... /dev/pubinit <app> <svc> <inst> <grp> <evt> <value>
```

（全部包在一次 `/api/exec` 的 `pump` 通道里，约 30 秒。）

### 2.4 谁能收到 —— 1005 的接收方

vsomeip 是发布/订阅。**注册成功 ≠ 有人收**。实测：

- `meditation_pub` offer 36935/36936 的 **1005** → `lp_habGw`（pid 584，`0x9044`）
  订阅 `0x9130`(37168) → `SUBSCRIBE ACK` → QNX 收到 → **实测副屏出现全屏画面**
- `car_main_pub` offer 32785 的 1004/1005 → **无订阅者**（虽然 `notified:true`）
- 视频应用身份 `iqiyi_pub` offer 9031 的 1004 → **无订阅者**（对应应用本车未装）
- `hab_icu_pub` offer 36931 → **vsomeip 直接拒绝**（被 `lp_habGw` 即 `0x010a` 占着）

**所以：能发 ≠ 有效。必须用对 appName + 对 service/event，并且有订阅者。**

### 2.5 1004/1005 的 QNX 侧语义

```
handleSwitchPpsMsg(svc, evt, data, len) @ 0x39940
  svc==0x9047 或 0x9031
  evt - 0x3ec ≤ 1  → 只接受 {1004, 1005}
  data[0]=='0'/'1' → [base+0xb00] = 1 → 让位（仪表 UI 停重绘）
                   → = 0 → 恢复
```

**1004 和 1005 是同一个机制的两个 event**：1005=撤遮罩，1004=让位。
详见 `MASK_1004_1005_SEMANTICS.md`。

---

## 3. 不需要提权的能力

| 能力 | 原理 |
|---|---|
| **氛围灯** | `leap_light_service` 的 Binder `com.leapmotor.light.ILeapLight` 允许 untrusted_app 调。`code=1 setRgb(int len=16, int[16])`，返回 `status`；服务端日志 `write_msg ret 0` |
| **车辆信号 22 项** | 零跑 system_app 把 SOME/IP 数据写进 `Settings.Global`；所有 App 可读（ContentResolver）|
| **VIN / 车型 / 位置** | `system_sdk_service` 的 Binder `ISystemSDK`（`TX_GET_VINCODE=1` 等），实测可调 |
| **当日 token** | 纯本地计算：FNV-1a64 xor sha256 前 8 字节小端 |

这些是 App 层（untrusted_app）直接调，不走 DF。**所以它们比 SOME/IP 稳定、快（毫秒级）**。

---

## 4. 之前失败的原因（踩坑记录）

| 现象 | 根因 |
|---|---|
| vsomeip 注册成功但仪表没反应 | 用了 `car_main_pub` 等 appName，**没有订阅者** |
| `notify` 卡死 | `leap_someip_pub` 对象地址用成 `0x20000`，实际 **0x20028** |
| 改了 shellcode 没效果 | dfx 版本缓存 bug（只看文件存在） |
| pump 命令总失败 exit=1 | ① 进程已运行没走 shellcode（→ 先 close）② **Android 9 禁明文 HTTP**（→ usesCleartextTraffic）|
| 发 21400 字符串 "1" 没效果 | 对端检查 `message.length == 4`（要 4 字节小端 int `01 00 00 00`）|
| 第三方 APK 的 `SENT OK` 但没用 | 跑在 untrusted_app 域连不上 vsomeip，`SENT OK` 是 App 无条件打印 |

---

## 5. 组件地图

| 组件 | 作用 |
|---|---|
| `PrivilegeWebServer` | HTTP 路由（`/api/someip` `/api/state` `/api/exec` `/api/vehicle` …）|
| `DfExecutor` + `libdfroot.so` + `assets/dfx` | 页缓存写、注入 shellcode |
| `ExecChannels.PumpChannel` | 命令泵：写脚本 → close/open/trigger 全流程 |
| `Sh` | 统一 run（按通道优先级）/ httpGetLocal / 读文件 |
| `LeapmotorBridge` | 氛围灯 `setAmbientLight` 等 Binder 调用 |
| `SystemSdkBridge` | `system_sdk_service` 的 TX 1-17 |
| `SettingsVehicleSource` | 读 `Settings.Global` 22 项 |
| `VehicleState` / `WheelService` / `RecordService` | 车辆状态采样 / 方控映射 / 录像水位 |
| `SdSubscriber` / `SdCache` | SOME/IP-SD 组播订阅（备用路线）|
| `pubinit`（asset）| SOME/IP 发送器 |
| `AuthToken` | 当日 token 计算 |

---

## 6. 相关文档

- `CAPABILITY_PROFILE_v1.2.0.md` —— 能力档案（做什么/不做什么）
- `MASK_1004_1005_SEMANTICS.md` —— 1004/1005/21400 反汇编级语义
- `SPEC-PRIVILEGE.md` —— 通道模型与权限规范
- `SOMEIP_SIGNALS.md` / `SOMEIP_DATA_FORMAT.md` —— 信号表、数据格式
- `ARCHITECTURE.md` —— 四应用边界
