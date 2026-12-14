# SOME/IP 访问路径分析（上机验证结论）

> 日期：2026-12-14
> 结论：**unix socket 路径被 sepolicy 阻断，必须走网络 UDP**

---

## 一、上机验证的关键发现

### 1. 我们的进程能拿到 leapmotor 域

```
✅ /system/bin/sh       → u:r:leapmotor:s0
✅ sh 启动的子 shell    → u:r:leapmotor:s0（继承）
✅ sh 启动的 id         → u:r:leapmotor:s0（继承）
✅ sh 启动的 sleep      → u:r:leapmotor:s0（继承）
✅ /dev/c11someip -h    → 正常执行（我们从 sdcard 复制到 /dev）
❌ sh 启动 app_process  → u:r:untrusted_app_25（域转换！）
```

**结论：同权执行是通的。只有 `app_process` 会降级。**

### 2. 可执行文件必须放 /dev

```
/sdcard  → 不能执行（sdcardfs 无 exec 权限）
/data/local/tmp → leapmotor 域看不到（Permission denied）
/vendor/bin    → leapmotor 域看不到（Permission denied）
/system/bin    → 只读
/dev           → ✅ tmpfs 可写可执行
```

**把二进制 `cp` 到 `/dev/xxx` + `chmod 755` 即可执行。**

### 3. ★ unix socket 被 sepolicy 阻断

```
avc: denied { getattr } for path=/mnt/vsomeip/vsomeip-9007
  scontext=u:r:leapmotor:s0
  tcontext=u:object_r:vendor_leapmotor_data_file:s0:c512,c768
  tclass=sock_file
```

**实际生效的策略（onsite 和 vendor_sepolicy.cil 两份一致）：**

```cil
(allow leapmotor vendor_leapmotor_data_file (sock_file (write)))   ← 只有 write
(allow leapmotor vendor_leapmotor_data_file (dir (search)))
(allow priv_app  vendor_leapmotor_data_file (sock_file (write)))   ← 特权应用也只有 write
```

**缺 `getattr` / `read` / `open`，所以连不上 unix socket。**

### 4. ★ delay 但网络 UDP 是通的

```cil
(allow leapmotor self (udp_socket
  (ioctl read write create getattr bind connect accept
   getopt setopt shutdown node_bind)))          ← 完整权限
(allow leapmotor self (tcp_socket (...)))        ← 也是完整的
```

**leapmotor 域有完整 UDP/TCP 权限。**

---

## 二、正确的 SOME/IP 访问方式

### 之前成功过的证据

我们发布 SOME/IP 事件（`sendToMedia` 等）用的是**纯 UDP 直发**：

```
目标: 192.168.1.25:30515 / 30509 / 30516
      192.168.1.3:30490 / 30509
      192.168.1.1:30515
```

**这个路径已验证可用**（历史项目 dds_location_bridge 实测过）。

### someip.json 的配置

```json
"unicast": "192.168.1.3",
"services": [
  {"service":"0x8011", "instance":"0x8012", "unreliable":"30515"},
  {"service":"0x1062", "instance":"0x5062", "unreliable":"30516"}
],
"service-discovery": {
  "multicast": "224.224.244.245",
  "port": "30490",
  "cyclic_offer_delay": "2000"
}
```

**这意味着：**

1. **发布**：直接 UDP 发到 `30515/30516/30490` —— ✅ 已验证可行
2. **订阅**：需要加入 SD 组播 `224.224.244.245:30490` 收 Offer，
   然后从事件端口收 NOTIFICATION

---

## 三、订阅需要做的事

### 当前阻碍

`libsomeip.leapmotor.so` 是 JNI 库，走的是 unix socket 路径（被阻断）。
`app_process` 会域转换（降级）。

### 可行方案

**方案 A：纯 UDP 自己实现订阅（推荐）**

```
1. bind UDP socket 到任意端口
2. 加入组播 224.224.244.245:30490
3. 发 FindService（SD 报文）
4. 收 OfferService（得知服务在哪个端口）
5. 发 SubscribeEventgroup
6. 收 NOTIFICATION 报文
```

**全部用 UDP，不碰 unix socket，权限完全够。**

工作量：约 500 行 C 代码（SOME/IP SD 协议 + 事件解析）。

**方案 B：用 vsomeip 的 C++ API 但强制走网络**

`libvsomeip3-sys.so` 支持配置成纯网络模式（不建 unix socket）。
但需要它的 C++ API 头文件（我们只有 .so）。

**方案 C：找 sepolicy 绕过**

不可行——改 sepolicy 需要改系统分区（红线）。

---

## 四、立即能做的离线工作

### P1：改成纯 UDP 订阅器（核心）

`c11someip` 现在的架构（JNI 调 libsomeip.leapmotor.so）走不通。
改成完全自己实现 SOME/IP 协议栈：

```c
// 1. SOME/IP 报文构造（已有）
build_notification()

// 2. SOME/IP SD 报文构造（需新增）
build_sd_find_service()
build_sd_subscribe()

// 3. UDP socket 管理
join_multicast("224.224.244.245", 30490)

// 4. 事件接收与解析（已有解析逻辑）
on_notification()
```

### P2：修 /api/exec 时序问题

当前：`isLeapLogcatRunning()` 检查失败 → 报错
实际：leap_logcat 触发后就退出了（一次性）

改成：不检查进程，直接执行并读结果。

### P3：去掉多余的 so（系统已有）

```
系统自带：
  /system/lib64/libsomeip.leapmotor.so
  /system/lib64/libvsomeip3-*.so
  /system/lib64/liblp-utils-system.so
```

APK 里的 3.7MB assets 可以删。

### P4：27 个 Sh. 调用点改 BaseClient

车控彻底合规。

---

## 五、优先级建议

| 优先级 | 任务 | 价值 | 状态 |
|---|---|---|---|
| **P0** | 纯 UDP SOME/IP 订阅器 | 打通订阅，转向灯可用 | 待做 |
| P1 | 修 /api/exec 时序 | 命令执行可用 | 待做 |
| P2 | 删多余 so | APK 减 3.7MB | 待做 |
| P3 | Sh 调用点迁移 | 架构合规 | 待做 |

**P0 是关键——它决定 SOME/IP 能不能用。**
