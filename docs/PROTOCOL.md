# C11Suite 接口协议规范

> 版本 v1.0 · 2026-12-11
> **本文定义所有接口的格式、鉴权、错误码。加/改 API 必读。**

---

## 一、通用约定

### 1.1 传输

| 项 | 值 |
|---|---|
| 协议 | HTTP/1.1 |
| 编码 | UTF-8 |
| 响应格式 | JSON |
| 连接 | `Connection: close`（短连接，实测 4.4ms 足够）|

### 1.2 端口分配（固定，不得随意改）

| 应用 | 端口 | 说明 |
|---|---|---|
| C11Privilege | **8092** | 权限底座 |
| C11CarTool | 8080 | 主工具 Web 中控 |
| C11Dvr | 8090 | 行车记录 |
| C11Media | 8091 | 媒体方控 |

**端口冲突处理**：启动时若端口被占用，依次 +1 探测（最多 8 次），并在 `/api/info` 返回实际端口。

### 1.3 响应结构

**成功**：
```json
{"success": true, ...业务字段...}
```

**失败**：
```json
{"success": false, "error": "错误描述", "code": 错误码}
```

**★ 强制**：所有响应必须含 `success` 字段。

---

## 二、鉴权

### 2.1 当前方案（v1.0）

**Token 参数**：`?t=<token>`

| 场景 | Token |
|---|---|
| Debug 版 | `c11debug`（固定）|
| Release 版 | 待定（见 BACKLOG P2）|

**规则**：
- 所有接口必须带 token，否则返回 `401`
- Token 校验在路由之前

### 2.2 已知问题

⚠️ **`c11debug` 硬编码在 APK 里，反编译即可得。**

**风险评估**：
- 当前仅自用，风险可接受
- 若要分发给车友，必须升级鉴权（见 BACKLOG P2）

### 2.3 演进方向（已讨论确认）

用户决定：**对车友开放完整权限**（车友是技术用户，信任应有）。

因此鉴权重点不是"拦截"，而是：
1. **审计**：记录谁调了什么
2. **文档**：明确说明能力边界与风险
3. **隔离**：危险操作（重启/格式化）单独标记

实现方式候选：
- A. Unix Domain Socket + `SO_PEERCRED`（能拿调用方 uid/pid）
- B. HTTP + 调用方 IP + 审计日志
- C. 强 token（每次启动随机，通过文件传给内部应用）

---

## 三、C11Privilege API（端口 8092）

### 3.1 `/api/info` — 状态查询

```
GET /api/info?t=<token>
```

**响应**：
```json
{
  "success": true,
  "app": "C11Privilege",
  "pid": 7139,
  "port": 8092
}
```

### 3.2 `/api/logserver` — 启停 leap_logcat

```
GET /api/logserver?t=<token>&op=open|close|cycle
```

| 参数 | 值 | 说明 |
|---|---|---|
| `op` | `open` | 启动（system_sdk_service code 5）|
| | `close` | 停止（code 6）|
| | `cycle` | 先 close 再 open |

**响应**：
```json
{
  "success": true,
  "op": "open",
  "before": "0",
  "openOk": true,
  "after": "1",
  "svc": "running",
  "ps": "root 1115 1 68188 ... leap_logcat"
}
```

**能力**：拉起 uid=0（`u:r:leapmotor:s0`）的 root 进程。

### 3.3 `/api/leap-bridge` — 跨域 Binder 调用

```
GET /api/leap-bridge?t=<token>[&sync=<svc>][&svc=&desc=&code=&args=]
```

| 参数 | 说明 |
|---|---|
| `sync` | 触发 syncLog（busybox light 方式）|
| `svc` | 服务名 |
| `desc` | 接口描述符 |
| `code` | 事务码 |
| `args` | 逗号分隔的 int 数组 |

**响应**：
```json
{
  "success": true,
  "sync": "transact ok=true replySize=4",
  "services": ["system_log_service", "leap_carinfo_service", "leap_light_service"]
}
```

### 3.4 `/api/df-probe` — DF 前提验证

```
GET /api/df-probe?t=<token>
```

**响应**：
```json
{
  "success": true,
  "spiOk": true,
  "spiValue": 1487996757,
  "socketOk": true,
  "socketPort": 4500,
  "transformOk": true,
  "detail": "selinux= | mgr=OK | SPI=... | UdpSock=4500 | Transform=OK"
}
```

### 3.5 `/api/df-run` — DF 页缓存写

```
GET /api/df-run?t=<token>[&dry=1]
```

| 参数 | 说明 |
|---|---|
| `dry=1` | 只建 IpSec 环境，不执行 native |

**响应**：
```json
{
  "success": true,
  "spiOk": true,
  "spi": 282837760,
  "socketOk": true,
  "encapPort": 46127,
  "senderPort": 40424,
  "transformOk": true,
  "nativePath": "/data/user/0/com.c11.privilege/files/dfx",
  "out": "patched 1792 bytes to /system/bin/crash_dump64+0x0 ..."
}
```

**★ 高风险接口**：会改页缓存。必须停车操作，需人工确认。

### 3.6 `/api/fuse` — 熔断状态

```
GET /api/fuse?t=<token>[&reset=1]
```

**响应**：
```json
{
  "success": true,
  "status": "fused=false reason=- bootmark=READY fast_reboots=0 executed=false succeeded=false",
  "canRun": true
}
```

### 3.7 `/api/exec` — 通用命令执行（待实现）

```
POST /api/exec?t=<token>
Content-Type: application/json

{"cmd": "pm list packages -U", "timeout": 10000}
```

**响应**：
```json
{
  "success": true,
  "exit": 0,
  "out": "...",
  "err": "",
  "durationMs": 245,
  "channel": "binder|adb|local"
}
```

**★ 状态**：尚未实现。见 `BACKLOG.md` P0-2。

**★ 设计要点**：
- 返回 `channel` 字段，让调用方知道用的是哪条通道
- 不做命令白名单（车友需要完整权限）
- 但记录审计日志
- 危险命令（reboot/格式化/rm -rf）标记 `dangerous: true` 并记警告

---

## 四、Binder 接口

### 4.1 leapmotor 域服务（跨域调用）

| 服务名 | 描述符 | 事务码 | 参数 | 返回 |
|---|---|---|---|---|
| `system_log_service` | `com.leapmotor.logCtrl.ILogCtrlSDK` | 1 | int | 日志时限 |
| | | 2 | int | 日志级别 |
| | | **3** | 无 | **syncLog()** |
| `leap_carinfo_service` | `com.leapmotor.carinfo.ILeapCarinfo` | 1 | 无 | 32B 静态数据 |
| | | 2 | 无 | 8B |
| `leap_light_service` | `com.leapmotor.light.ILeapLight` | 1 | 16 ints | RGB（返回 112=成功）|

**★ 注意**：`leap_light_service` 只有 code 1，需要 17 个 int（第一个是长度 16）。
**★ 注意**：用户的车（低配）无氛围灯，此接口为车友保留。

### 4.2 BridgeServer（页缓存写后注册）

| 项 | 值 |
|---|---|
| 服务名 | `leapmotor_service` |
| 实现 | `df.c11.BridgeServer`（`bridge.dex`）|
| 事务码 | 1=EXEC / 2=PING / 3=GETUID |
| 前提 | 通道 3 打通 |

---

## 五、错误码

| code | 含义 | HTTP |
|---|---|---|
| 0 | 成功 | 200 |
| 401 | Token 无效 | 401 |
| 404 | 接口不存在 | 404 |
| 1001 | 服务不存在 | 200/`success:false` |
| 1002 | 事务码无效 | 200/`success:false` |
| 1003 | Binder 调用失败 | 200/`success:false` |
| 1004 | 权限不足 | 200/`success:false` |
| 2001 | DF 前提不满足 | 200/`success:false` |
| 2002 | DF 执行失败 | 200/`success:false` |
| 3001 | 熔断已触发 | 200/`success:false` |
| 3002 | 命令执行超时 | 200/`success:false` |

**约定**：业务失败用 HTTP 200 + `success:false`；协议错误用 HTTP 4xx。

---

## 六、调用示例

```bash
# 1. 检查底座
curl "http://127.0.0.1:8092/api/info?t=c11debug"

# 2. 启动 root 环境
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=open"

# 3. 触发 syncLog
curl "http://127.0.0.1:8092/api/leap-bridge?t=c11debug&sync=system_log_service"

# 4. 查熔断
curl "http://127.0.0.1:8092/api/fuse?t=c11debug"

# 5. DF（危险，停车操作）
curl "http://127.0.0.1:8092/api/df-run?t=c11debug&dry=1"   # 先 dry
curl "http://127.0.0.1:8092/api/df-run?t=c11debug"          # 再实跑
```

---

## 七、性能基准（实测）

| 场景 | 延迟 |
|---|---|
| 同进程 HTTP 往返 | **4.4 ms** |
| adb shell + curl（调试方式）| ~176 ms（其中 adb 开销 111ms）|

**结论**：4.4ms 对车机 HMI 完全够用（人眼阈值 ~100ms），无需优化。

---

## 八、变更历史

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-12-11 | v1.0 | 初版：通用约定、鉴权、六个 API、Binder 接口、错误码 |
