# 上机实验计划：SOME/IP 权限攻坚（阶段 1）

> 日期：2026-12-14
> 状态：离线准备，等待上机
> 目标：拿到一个**常驻的** `u:r:leapmotor:s0` uid=0 进程，用它做 vsomeip 订阅

---

## 一、已确认的事实（今天实测，勿重复验证）

### 1.1 权限分界线

| 域 | uid | 能连 vsomeip | 证据 |
|---|---|---|---|
| `u:r:system_app:s0` | 1000 | ✅ | `c11carcontrol` 持续收 `eventId 3131` |
| `u:r:platform_app:s0` | 10082 | ✅ | 高德发 `sendNapTurnStatus` |
| **`u:r:untrusted_app:s0`** | 10xxx | ❌ | `avc denied search` + `Permission denied / 13` |
| `u:r:leapmotor:s0` | 0 | ✅ **可连** | 实测 `connect OK` 到 `vsomeip-0/-9007/-9025` |

**结论：普通 App 无解，必须用 `leapmotor` 域。**

### 1.2 车友 APK 也没成功（重要）

`SomeIpNativeSend` 的 `SENT OK` 是**假的**，零跑库自己打印了失败：

```
SomeipPub: ### State is not registered,this notify is failed !!!!
CASTNATIVE: SENT OK event=1004 value=1        ← App 无条件打印
avc: denied { search } scontext=u:r:untrusted_app:s0
local_client_endpoint::connect: Permission denied / 13
max_allowed_reconnects_reached
```

**车友 APK 运行域实测：`u:r:untrusted_app:s0:c117,c256,c512,c768`，uid=10117。**

### 1.3 进程存活的全部尝试（全部失败）

| 方法 | 结果 |
|---|---|
| 直接执行 `sh -c` 脚本 | 1-2 秒被杀 |
| `&` 后台 | 无效 |
| `setsid` 命令包装 | 无效 |
| 程序内 `setsid()` | 成功建立新会话（`sid=getpid()`），但仍被杀 |
| 双重 fork（`ppid=1`） | 成功被 init 收养，但仍被杀 |
| shellcode 内 `setsid` + 双重 fork | 无效 |
| **execve 替换 `leap_logcat`（主程序路线）** | **跑 1 秒后被 init 清理** |

**关键观察：**
```
h2 测试结果：
  MAIN START pid=20526 ppid=20482
  MAIN forked child=20528, main exiting now
  CHILD START pid=20528 ppid=1 pgid=20528 sid=20528    ← ppid=1，独立会话
  child t=1 ppid=1                                      ← 只活到 t=1
```

**说明：即使 `ppid=1` + 独立会话，1 秒后仍死。**

### 1.4 `leap_logcat` 的真实行为

```
用 code 5 启动 → pid=15712, svc=running
15 秒不触发   → pid=15712 还活着     ← 常驻！
触发 syncLog  → 执行 shellcode → 然后退出
```

**⇒ `leap_logcat` 平时常驻，只在执行 shellcode 后退出。**

### 1.5 已破解的技术资产

| 项 | 值 |
|---|---|
| **magic cookie** | `67 37 6d 07`（4 字节，从 `libvsomeip3-sys.so` 的 `0x22d34c` 读出） |
| **全局单例对象** | `libsomeip.leapmotor.so` + `0x20170` |
| **`someip_sub_info` 布局** | 56 字节（`svc`@0, `inst`@2, `method`@4, `groupIds`@8, `eventIds`@0x20） |
| **vsomeip vtable** | `init`=vt[5], `start`=vt[6], `stop`=vt[7], `request_service`=vt[14], `request_event`=vt[16], `subscribe`=vt[18], `register_message_handler`=vt[27] |
| **vsomeip 基址算法** | 从 dlsym 拿任一函数地址，减 so 内偏移得基址 |

### 1.6 `someip.json` 只声明两个服务

```json
service=32785 (0x8011)  instance=32786 (0x8012)   ← "高德"
service=4194  (0x1062)  instance=20578 (0x5062)
```

**其余 serviceId（36899/36913/4161 等）都不在配置里。**

### 1.7 SD 报文格式（从车友 APK 逆向，字节级准确）

**FindService（36 字节）：**
```
FFFF 8100 0000001C 00000001 01010000 C0
00000000 00000000 FFFFFFFF FF000003 FFFFFFFF
```

**SubscribeEventgroup（52 字节）：**
```
FFFF 8100 0000002C FF900000 01010000 C0 00000010
06 0000 10 ‹svc 2B› ‹inst 2B› 01 000003 ‹grp 2B› 0000
0000000C
0009 04 00 ‹IP 4B› ‹port 2B› 11 000000
```

**SD 组播：`224.224.244.245:30490`，接收端口 `30555`**

### 1.8 App 层 SD 订阅（已在底座实现，待验证）

```
SdSubscriber.java  — 纯 UDP 组播，untrusted_app 有 UDP 权限
已集成到 PrivilegeService（常驻）
/api/state?source=someip 可查
```

**上机实测：订阅包正确发出（`localIp=192.168.1.3`，Endpoint=`C0A80103 775B`），但 QNX 无响应。**

---

## 二、下一阶段要攻的问题

### 核心矛盾

```
leap_logcat 执行 shellcode → 退出
  → 触发 init 清理，连带杀掉我们的进程
  → 不管我们怎么 fork / setsid / 换主程序
```

### 待验证的三个假说

**假说 A：init 的 `onrestart` 机制**

`leap_logcat` 是 `init` 管理的 service。执行 shellcode 后它退出，
`init` 检测到 service 退出 → 执行 `onrestart` 段 → 可能包含 `killall` 或进程组清理。

**验证方法：**
```bash
# 看 init 的 onrestart 配置
cat /vendor/etc/init/hw/init.*.rc | grep -A5 "leap_logcat"
```

**假说 B：`persist.sys.leap.logcat` 属性变化触发清理**

触发 `syncLog` 后，`system_sdk_service` 可能把 `persist.sys.leap.logcat` 设回 `0`，
`init` 收到属性变化 → `stop` service → 杀进程组。

**验证方法：**
```bash
# 触发前后各查一次属性
getprop persist.sys.leap.logcat
```

**假说 C：`leap_logcat` 的退出路径里有显式 kill**

`leap_logcat` 执行完 shellcode 后，可能主动 `kill(-pgid, SIGKILL)`。

**验证方法：** 反汇编 `leap_logcat`（134KB 或类似），找 kill 调用。

---

## 三、上机实验清单（按优先级）

### 实验 1：确认假说 B（最快，5 分钟）

```bash
# 1. 启动
curl -s "http://127.0.0.1:8092/api/logserver?op=open"
sleep 8
getprop persist.sys.leap.logcat          # 应为 1
pidof leap_logcat

# 2. 触发
curl -s "http://127.0.0.1:8092/api/leap-bridge?sync=system_log_service"
sleep 3

# 3. 立刻查
getprop persist.sys.leap.logcat          # 如果变 0 → 假说 B 成立
getprop init.svc.leap_logcat
pidof leap_logcat
```

### 实验 2：确认假说 A（需要读 rc 文件）

```bash
# 用 leapmotor 域读（shell 域读不到）
cat /vendor/etc/init/hw/init.*.rc 2>/dev/null | grep -B2 -A10 leap_logcat
find /vendor/etc/init /system/etc/init -name "*.rc" -exec grep -l leap_logcat {} \;
```

### 实验 3：如果 A/B 都不成立 → 攻假说 C

```bash
# 把 leap_logcat 拉下来反汇编
# 找 kill / tgkill / exit_group 调用
adb pull /system/bin/leap_logcat
llvm-objdump -d leap_logcat | grep -B3 -A3 "kill\|tgkill"
```

### 实验 4：绕开 leap_logcat —— 找别的常驻宿主

**系统里所有 `leapmotor` 域常驻进程：**
```
pid=1723  lp_carconfig         ppid=1
pid=409   leap_light_service   ppid=1
pid=410   leap_carinfo_service ppid=1
pid=411   leap_screen_service  ppid=1
pid=413   leap_audiodevmonitor ppid=1
pid=450   lp_around            ppid=1
pid=451   lp_mesh              ppid=1
pid=452   someip_route         ppid=1   ← ★ 它本来就管 SOME/IP！
pid=532   leap_systemsdk_service ppid=1
pid=533   leap_input           ppid=1
pid=550   lp_persistfiles      ppid=1
pid=582   lp_habGw             ppid=1
pid=583   lp_shutdown          ppid=1
```

**`someip_route` 是最理想的宿主**：它本来就连着 QNX，不需要我们再建连接。

**怎么注入？**
```
someip_route 加载了 /mnt/vsomeip 的 socket，但读不到它的 maps
需要：
  1. 找它加载的可 hook so（/vendor/bin/someip_route 是独立程序）
  2. 或者 hook 它依赖的 libvsomeip3-vnd.so
```

### 实验 5：SD 订阅调参（如果权限路线全堵）

**已知订阅包发出去了但 QNX 不响应。可能原因：**
1. `FF900000` 这个 RequestID 不对（车友代码里的值，但可能不是必需的）
2. TTL=3 太短
3. `NumOpt1 = 0x10` 的位定义错了
4. QNX 要求先收 `OfferService` 才接受订阅

**调参清单：**
```
- 试 RequestID = 00000001（标准值）
- 试 TTL = 0xFFFFFF（永不过期）
- 试 Entry Type = 0x00（FindService）先看有没有 Offer 回来
- 试不同 group ID
```

---

## 四、离线已完成的工作

| 项 | 状态 |
|---|---|
| Token 改当日哈希 | ✅ Java/Python 双验证一致 |
| `/api/state?source=settings` | ✅ 22 个信号可读 |
| `SdSubscriber.java` | ✅ 已实现并集成 |
| `SdCache.java` | ✅ 已实现 |
| **dfx 版本校验修复** | ✅ 关键修复（之前更新 APK 不生效） |
| 主程序路线 shellcode | ✅ 已改（去掉 clone，直接 execve） |
| handler 守护进程 | ✅ 已编译 |

---

## 五、关键经验（避免重复踩坑）

1. **`dfx` 有版本缓存问题** —— 改 shellcode 后必须让 APK 重新解压（已修）
2. **`/dev` 是 tmpfs** —— 重启清空，每次上机要重新部署二进制
3. **`/sdcard` 不能执行** —— 必须 `cp` 到 `/dev` 再 `chmod`
4. **shellcode 执行成功的标志** —— 写文件到 `/sdcard` 能成功
5. **`setsid` 成功 ≠ 能活** —— 已验证 `sid=getpid()` 仍被杀
6. **`ppid=1` 也不够** —— 已验证仍被杀
7. **`leap_logcat` 平时常驻** —— 只在执行 shellcode 后退出
8. **车友 APK 的 `SENT OK` 不可信** —— 无条件打印
