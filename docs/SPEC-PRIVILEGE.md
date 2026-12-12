# C11Privilege 权限底座规范

> 版本 v1.0 · 2026-12-11
> **本文定义权限底座的能力来源、通道模型、安全边界。改权限相关代码必读。**

---

## 一、核心原则

### ★ 原则 1：能力自足（当前未完全满足）

**底座必须自己就是权限来源，不能对外部条件形成依赖。**

❌ 错误设计：
```
底座执行命令 → Sh.run() → 优先走 ADB shell
                        → 没 ADB 就降级到 App 身份（几乎什么都干不了）
```
→ 形成循环依赖：底座要权限 → 要 ADB → 要用户授权 → 用户嫌烦

✅ 正确设计：
```
底座执行命令 → 通道1 leapmotor 域 Binder（uid=0 代劳）
            → 通道3 BridgeServer EXEC
            → 通道4 ADB（仅兜底）
```

**现状**：通道1/2 已通，通道3 待打通，`Sh.run()` 仍优先 ADB。
**待修**：见 `BACKLOG.md` P0-1。

### 原则 2：能力分级明确

不同通道提供的能力等级不同，调用方必须知道自己在用哪条。

### 原则 3：绝不越红线

无论哪个通道，都不得：
- 写 `/system` `/vendor` `/persist` `/dev/block` `/boot`
- 改 init 脚本
- 在自启中执行 DF 页缓存写（允许应用层功能自启）
- 主动重启/关机/恢复出厂

---

## 二、四通道模型

### 通道 1：leapmotor 域 Binder

**已打通** ✅

| 项 | 内容 |
|---|---|
| **原理** | `untrusted_app` 通过 Binder 调用 `leapmotor` 域（uid=0）的服务 |
| **权限依据** | sepolicy 三条规则（见第六节） |
| **已知服务** | `system_log_service` / `leap_carinfo_service` / `leap_light_service` |
| **能力** | 触发 syncLog、读车辆静态信息、设置氛围灯 RGB |
| **限制** | 只能调用这些服务【已暴露】的事务，不能执行任意命令 |

**能力边界**：受限于厂商暴露的接口，不是万能执行器。

### 通道 2：system_sdk_service

**已打通** ✅

| 项 | 内容 |
|---|---|
| **原理** | Binder 调用 `system_sdk_service`（leapmotor 域）的 17 个事务 |
| **关键能力** | code 5/6 = 启停 `leap_logcat`（uid=0 root 进程）|
| **用途** | 启动一个 root 环境，为通道 3 做准备 |

### 通道 3：页缓存写 → shellcode → BridgeServer ❌ 已废弃

**结论（2026-12-12）**：BridgeServer 方案被 sepolicy 堵死，不再尝试。

```
/system/bin/app_process64 → u:object_r:zygote_exec:s0
sepolicy 只给 leapmotor 对 system_file 的 execute_no_trans
⇒ leapmotor 无权限执行 app_process → bridge.dex 无法加载
```

**但页缓存写本身已完全打通**（见 4.4 节），并衍生出更强的通道 5。

| 项 | 内容 |
|---|---|
| **原理** | DF 页缓存写改 `libleaplogcat.so!saveBuffer` → 注入 shellcode → 执行 `app_process` 加载 `bridge.dex` → 注册 `leapmotor_service` → 通过 Binder 提供 EXEC 任意命令 |
| **已完成** | IpSec SPI/socket/transform、页缓存写 3 处 patch、hook armed |
| **卡点** | `/dev/c11binder` 锁残留（已改无锁版，待上机验证）|
| **打通后能力** | ★ 任意 shell 命令执行（leapmotor 域 uid=0）|

**这是底座真正需要的执行通道。**

### 通道 4：ADB shell

**可选，仅兜底** ⚠️

| 项 | 内容 |
|---|---|
| **原理** | 自实现 ADB 客户端连 127.0.0.1:5555 |
| **能力** | uid=2000，可执行 `pm grant` / `settings put` / `dumpsys` 等 |
| **问题** | 需要用户点授权；历史上"记住授权"一直有问题（四个根因）|
| **定位** | ❌ 不是主力通道<br>✅ 调试用、PC 工具用 |

**规范**：通道 4 不可作为底座的核心依赖。若通道 1/3 可用，优先用它们。

---

## 三、能力分级表

| 操作 | 通道1 Binder | 通道2 sdk | 通道3 BridgeServer | 通道4 ADB |
|---|---|---|---|---|
| 读车辆信息 | ✅ 部分 | ❌ | ✅ 任意 | ✅ |
| 设氛围灯 | ✅ | ❌ | ✅ | ✅ |
| 启停 leap_logcat | ❌ | ✅ | ✅ | ✅ |
| 执行任意 shell | ❌ | ❌ | ✅ uid=0 | ✅ uid=2000 |
| `pm grant` | ❌ | ❌ | ✅ | ✅ |
| `settings put` | ❌ | ❌ | ✅ | ❌(无权限) |
| 读 `/sdcard` | ❌ | ❌ | ✅ | ✅ |
| 读 `/data/misc/adb` | ❌ | ❌ | ⚠️ 看域权限 | ❌ |
| 改 SELinux | ❌ | ❌ | ❌ 无权限 | ❌ |

**★ 结论**：通道 3 打通后，通道 4 的存在价值大幅降低。

---

## 四、SELinux 权限边界（实测数据）

### 4.1 leapmotor 域能做什么

来源：`/vendor/etc/selinux/plat_pub_versioned.cil` 实测

| 能力 | sepolicy 规则 | 说明 |
|---|---|---|
| uid=0 | — | root 进程 |
| 执行系统程序 | `allow leapmotor system_file (file (execute_no_trans entrypoint))` | 可 exec /system/bin/* |
| 读写 /sdcard | `allow leapmotor media_rw_data_file (file (read write create ...))` | 全权限 |
| 设属性 | `allow leapmotor system_prop / exported_system_prop (property_service (set))` | 部分属性 |
| 写 /dev | `allow leapmotor device (dir (... create unlink ...))` | 可创建设备节点 |
| 网络 | udp/tcp socket 权限 | 可通信 |
| capability | `dac_override` / `setuid` / `net_admin` / `sys_module` / `sys_time` | 强能力 |
| 注册 Binder | `allow leapmotor leapmotor_service (service_manager (add))` | 可注册服务 |

### 4.2 leapmotor 域不能做什么

| 不能做 | 原因 |
|---|---|
| 改 `/data/misc/adb/adb_keys` | ❌ 无 `adb_keys_file` 权限 |
| 改 SELinux 状态 | ❌ 无 `security` 权限（不能 `setenforce 0`）|
| 写块设备/分区 | ❌ 无 `block_device` 权限 |
| mount 文件系统 | ❌ 无 `filesystem` 权限 |
| 读其他 App 私有数据 | ❌ 无 `app_data_file` 权限 |
| ptrace 其他进程 | ❌ 无 `process` 权限 |

### 4.3 ★ 结论：leapmotor 域 = 受限 root

**是 root（uid=0），但不是完整 root。**

对车机工具够用：
- ✅ 读写 sdcard、执行系统程序、设属性、注册 Binder 服务

做不到的（也符合项目红线）：
- ❌ 关 SELinux、改系统分区、清 adb_keys

**要完整 root 需要**：加载内核模块（`insmod`），但 C11 缺 4.14 KO，且 `MODULE_SIG_FORCE` 会拒绝。

### 4.4 ★ 程序执行权限的精确边界（2026-12-12 实测）

**关键**：不同 /system/bin 程序的 SELinux 标签不同，leapmotor 只能执行部分：

| 程序 | SELinux 标签 | leapmotor 可执行？ | sepolicy 依据 |
|---|---|---|---|
| `toybox` | `toolbox_exec` | ✅ **可以** | `allow leapmotor toolbox_exec (file (execute execute_no_trans))` |
| `sh` | `shell_exec` | ✅ 可以 | `allow leapmotor shell_exec (file (execute_no_trans open))` |
| `app_process64` | `zygote_exec` | ❌ **不可以** | 只给 system_file，无 zygote_exec |
| 普通 /system/bin/* | `system_file` | ✅ 可以 | `allow leapmotor system_file (execute_no_trans entrypoint)` |

**推论**：
- `bridge.dex + app_process` 方案 ❌ 不可行（zygote_exec）
- `sh -c` 方案 ✅ 可行（之前失败是重定向到 /data/local/tmp 无写权限）
- `toybox <子命令>` ✅ 已验证（178 个子命令可用）

### 4.5 ★★★ 秒级 root 能力（通道 5，已打通）

**触发链**（2026-12-12 完全验证）：
```
App (untrusted_app)
  → Binder transact(3) → system_log_service
  → LogCtrlService::syncLog() @ vaddr 0xf0a4
  → 【hook @ fileoff 0xc0a4】→ shellcode @ fileoff 0x14400
  → clone(SIGCHLD) → execve("/system/bin/toybox", [子命令...])
  → 命令在 leapmotor 域（uid=0）执行
```

**实测能力**：
| 能力 | 证据 |
|---|---|
| 秒级触发（< 1 秒）| wifiadb 1→7 |
| 写任意 exported_system_prop | `device_msg=SHELLCODE_RAN` |
| toybox 178 个子命令 | `cp /sdcard/bridge.dex /sdcard/c11dex` 成功 |
| 读/写 /sdcard | ✅ |
| 写 /data/local/tmp | ❌ 无权限（shell_data_file）|

**关键配置参数**（务必记住）：
```
hook 目标:   libleaplogcat.so fileoff 0xc0a4 (syncLog 入口)
首指令:      a9be4ff4 (stp x20,x19,[sp,#-0x20]!)
shellcode:   fileoff 0x14400 (.eh_frame 区，在 R E 段内)
段范围:      LOAD#1 fileoff 0x0~0x15304
dfx TLS:     二进制补丁 PT_TLS p_align 8→64
```

**执行流程（约 10 秒）**：
```bash
/api/df-run                                  # 打 hook
/api/logserver?op=close                       # 停旧进程
/api/logserver?op=open                        # ★ 新进程才加载 hook 后的库
/api/leap-bridge?sync=system_log_service      # 触发（<1秒）
```

---

## 五、熔断机制规范（强制）

**★ 任何开机自启行为必须实现本机制，否则禁止上线。**

### 5.1 五层防御

| 层 | 机制 | 拦截什么 |
|---|---|---|
| 1 | 快速重启检测（间隔 <10min 计数，2 次熔断）| 连续崩溃重启 |
| 2 | BOOTING/READY 标记（上次 BOOTING 未完成 → 熔断）| 执行中途崩溃 |
| 3 | 一次性执行（`boot_executed` 标记）| 重复执行 |
| 4 | 成功即停（`ever_succeeded`）| 成功后重跑 |
| 5 | 硬熔断（`fused=true`，只能手动 reset）| 兜底 |

### 5.2 强制要求

1. **`commit()` 返回值必须校验**：写失败 → 放弃执行
   > 历史教训：旧代码忽略返回值，标记没落盘却继续执行，正是循环的根源
2. **用 device-protected storage**：`LOCKED_BOOT_COMPLETED` 时 `/data` 未解锁
3. **不执行高风险操作**：开机任务只做低风险操作（如 openLogServer），DF 必须人工确认

### 5.3 禁止事项

```
❌ 禁止重启系统
❌ 禁止关机
❌ 禁止恢复出厂设置（df.c11 的 BootLoopGuard 有此动作，绝不移植）
❌ 禁止在异常时重试
```

---

## 六、sepolicy 三条关键规则（权限桥依据）

从 `/vendor/etc/selinux/plat_pub_versioned.cil` 实测：

```
(allow leapmotor_28_0     leapmotor_service_28_0 (service_manager (add)))
(allow untrusted_app_28_0 leapmotor_service_28_0 (service_manager (find)))
(allow untrusted_app_28_0 leapmotor_28_0        (binder (call transfer)))
```

**这三条是零跑自己设计的"第三方 App 调用厂商服务"通道。** 是我们的权限桥基础。

配套：
```
(allow leapmotor_28_0 system_file_28_0 (file (execute_no_trans entrypoint)))
(allow leapmotor_28_0 media_rw_data_file_28_0 (file (read write create getattr open)))
```

---

## 七、已知服务接口（实测确认）

| 服务名 | 描述符 | 可用事务 |
|---|---|---|
| `system_log_service` | `com.leapmotor.logCtrl.ILogCtrlSDK` | 3 = syncLog() 无参 |
| `leap_carinfo_service` | `com.leapmotor.carinfo.ILeapCarinfo` | 1 / 2（静态数据）|
| `leap_light_service` | `com.leapmotor.light.ILeapLight` | 1 = setRgb(16, int[16]) |

**接口详细协议见 `PROTOCOL.md`。**

---

## 八、DF 页缓存写规范

### 8.1 必要条件（缺一不可）

1. **IpSec SPI**：`IpSecManager.allocateSecurityParameterIndex(127.0.0.1)`
2. **UDP 封装 socket**：`openUdpEncapsulationSocket()`（无参，系统分配）
3. **senderPort**：独立探测（`new DatagramSocket().getLocalPort()` 后 close）
4. **★ `setIpv4Encapsulation(sock, senderPort)`**：不能漏
5. **transform 保持活跃**：不能提前 close
6. **dfx 从 App 私有目录执行**（`app_data_file` 标签），不能用 `/data/local/tmp`（`shell_data_file` 不可执行）

### 8.2 已踩过的坑（不要重犯）

| 坑 | 现象 | 解决 |
|---|---|---|
| 端口冲突 | `bind port 4500 failed` | IpSec 用系统分配端口，dfx 用独立 senderPort |
| 漏 setIpv4Encapsulation | transform 建立但 ESP 无法解密 | 必须调用 |
| dfx 在 /data/local/tmp | `Permission denied` | 复制到 App 私有目录 |
| 混合链接 liblog | `exit=139` SIGSEGV | 纯静态编译，不加 `-llog` |
| shellcode 锁残留 | `/dev/c11binder` 存在 → 直接 return | 已改无锁版 |
| **hook 目标错误** | hook `saveBuffer` 无效果 | `saveBuffer` 由 logcat 线程调用，**与 syncLog 无关**。正确目标是 `syncLog @ 0xc0a4` |
| **shellcode 落点段外** | `0x15304` 跳过去无效 | 该地址是段末尾（FileSiz），改到 `0x14400`（段内）|
| **dfx TLS 对齐** | `TLS segment underaligned: 8, needs 64` | 二进制补丁 ELF PT_TLS `p_align` 8→64（编译参数无效）|
| **页缓存对已映射进程无效** | 打 hook 后触发无效果 | 必须 close→open 重启 leap_logcat |
| **验证值选错** | `setprop 1` 而当前就是 1，看不出变化 | 用新值（如 `7`）验证 |
| **app_process 不可执行** | bridge.dex 方案失败 | `zygote_exec` 标签，sepolicy 禁止（见 4.4）|

### 8.3 安全性质

**纯页缓存写**：
- ✅ 不写磁盘，重启即恢复
- ✅ 符合"不改系统分区"红线
- ⚠️ 但仍需停车操作（极小 panic 风险）

---

## 九、变更历史

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-12-11 | v1.0 | 初版：四通道模型、能力分级、SELinux 边界、熔断规范、DF 规范 |
| 2026-12-12 | v1.1 | 通道3废弃（app_process/zygote_exec 限制）；新增 4.4 程序执行权限边界、4.5 秒级 root 能力；补充 9 个踩坑记录 |
