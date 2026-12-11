# C11Privilege 使用说明

> 零跑 C11 车机 · 权限底座
> 版本 v0.5.0 · 更新 2026-12-11

---

## 一、这是什么

**C11Privilege 是独立的权限底座应用**（包名 `com.c11.privilege`），
为 C11CarTool / C11Dvr / C11Media 等应用提供跨域能力。

它通过 HTTP 端口 **8092** 暴露接口，功能应用调用它，而不是各自内嵌权限代码。

---

## 二、快速开始

### 1. 启动

点开应用图标即可，服务自动启动在 **8092** 端口。

检查是否运行：
```bash
adb shell netstat -tln | grep 8092
# 应看到 :::8092 LISTEN
```

### 2. 所有接口都需要 token

debug 版固定 token：`c11debug`

```bash
# 测试连通
adb shell "curl -s 'http://127.0.0.1:8092/api/info?t=c11debug'"
# → {"success":true,"app":"C11Privilege","pid":xxx,"port":8092}
```

---

## 三、四个接口

### `/api/info` — 状态查询

```bash
curl "http://127.0.0.1:8092/api/info?t=c11debug"
```

### `/api/logserver` — 启停 leap_logcat（uid=0 root 进程）

```bash
# 启动（code 5）
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=open"

# 停止（code 6）
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=close"

# 循环重启（DF 触发用）
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=cycle"
```

**用途**：启动一个 `u:r:leapmotor:s0` 域的 root 进程。

### `/api/leap-bridge` — 跨域 Binder 调用

```bash
# 列出可用的 leapmotor 域服务
curl "http://127.0.0.1:8092/api/leap-bridge?t=c11debug"

# 触发 syncLog（code=3）
curl "http://127.0.0.1:8092/api/leap-bridge?t=c11debug&sync=system_log_service"

# 通用调用
curl "http://127.0.0.1:8092/api/leap-bridge?t=c11debug&svc=服务名&desc=描述符&code=事务码&args=1,2,3"
```

**已知服务**：
| 服务名 | 描述符 | 可用事务 |
|---|---|---|
| `system_log_service` | `com.leapmotor.logCtrl.ILogCtrlSDK` | 3 = syncLog() 无参 |
| `leap_carinfo_service` | `com.leapmotor.carinfo.ILeapCarinfo` | 1 / 2（返回静态数据）|
| `leap_light_service` | `com.leapmotor.light.ILeapLight` | 1 = setRgb(16, int[16]) |

### `/api/df-run` — DF 页缓存写

```bash
# 完整执行（建 IpSec + 打 hook）
curl "http://127.0.0.1:8092/api/df-run?t=c11debug"

# 只建环境不执行
curl "http://127.0.0.1:8092/api/df-run?t=c11debug&dry=1"
```

---

## 四、当前能力状态

| 能力 | 状态 |
|---|---|
| 跨域 Binder 调用（App → leapmotor 域） | ✅ 完全可用 |
| 启动 uid=0 leapmotor 域进程 | ✅ 完全可用 |
| IpSecService 全部接口 | ✅ 可调用 |
| SPI / UDP socket / ESP transform | ✅ 全部成功 |
| **页缓存写（crash_dump64 + libleaplogcat.so）** | ✅ **成功** |
| **hook armed** | ✅ **成功** |
| shellcode 执行 → 注册 leapmotor_service | ⏳ 被 `/dev/c11binder` 锁拦住 |

### ⏳ 最后一步待解决

`/dev/c11binder` 和 `/dev/c11lk` 是 shellcode 的互斥锁，已经存在（之前测试残留）。
`/dev` 是 tmpfs，**重启车机即清空**。

**重启后执行**：
```bash
# 1. 启动 leap_logcat
curl ".../api/logserver?t=c11debug&op=open"
# 2. 打 hook
curl ".../api/df-run?t=c11debug"
# 3. 触发
curl ".../api/leap-bridge?t=c11debug&sync=system_log_service"
# 4. 验证
adb shell "service list | grep leapmotor_service"
```

---

## 五、安全约束

- ★ **不自启**：`START_NOT_STICKY`，被系统杀掉后不自动重启
- ★ **不写系统分区**：页缓存写是纯内存操作，重启即恢复
- ★ **不改 SELinux**：全程 Enforcing
- ★ **不写 init.rc**

---

## 六、故障排查

**接口无响应**
```bash
adb shell netstat -tln | grep 8092          # 端口在监听吗
adb shell ps -A | grep privilege            # 进程在吗
adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity
```

**token 错误** → 返回 401，检查 URL 里有没有 `t=c11debug`

**leap-bridge 说服务不存在** → 先 `/api/logserver?op=open`（服务随进程注册）

**df-run 返回 exit=139** → 用的 dfx 不对，Assets 里应该是 2,238,896 字节的原版

---

## 七、技术细节（给开发）

### 目录结构
```
/data/user/0/com.c11.privilege/files/
  ├── dfx              ← 从 assets 解压（native 可执行）
  └── (运行时生成)

/sdcard/bridge.dex     ← BridgeServer 的 dex（leapmotor 域可读）
```

### 关键路径
- `assets/dfx` — DF 页缓存写工具（原版 md5 `0d7304b5`）
- `assets/bridge.dex` — Binder 服务端（4152 字节）
- `assets/splicehelper` — splice 辅助（1792 字节）

### SELinux 权限依据
```
(allow leapmotor     leapmotor_service (service_manager (add)))     ← 服务端注册
(allow untrusted_app leapmotor_service (service_manager (find)))    ← 客户端发现
(allow untrusted_app leapmotor        (binder (call transfer)))     ← 客户端调用
(allow leapmotor     media_rw_data_file (file (read write ...)))    ← 读写 /sdcard
```
