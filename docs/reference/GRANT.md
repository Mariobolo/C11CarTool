# `/api/grant` 能力授权（ADB shell 执行 + 回读校验）

> 状态（2026-12-18）：**离线实现 + 纯 JVM 单测通过（原 156 项 + 新增完整性 11 项），随 `v0.1.5-exp.6` 发布；`/api/grant` 的真实 ADB 通道与回读链路本身尚未在车机上执行过授权**（车机本轮仅用 PC 侧 ADB 做了车控权限测试，见 CAR_CONTROL.md）。
> **修复待发布**：已发布的 `exp.6` 未识别 Tananaev 超时/读流中断导致的截断回读，shell 返回 null 或抛异常时也未标记不完整。源码已修复并通过离线回归（`GrantManagerTest` 156 项 + 新增 `GrantFixTest` 11 项），**尚未发布、未上车**；本页正文按修复后语义描述。
> 相关：接口总表 [PROTOCOL.md](PROTOCOL.md) §3.13/§3.14、底座状态 [C11Privilege.md](../C11Privilege.md)、能力表 [BASE_CAPABILITY_TABLE.md](BASE_CAPABILITY_TABLE.md)。

## 1. 这个接口做什么

给目标应用申请三类需要 shell(uid=2000) 才能授予的权限：

```
GET /api/grant?pkg=<包名>&what=nl,overlay,secure&t=<当前每日 token>
```

| what | 目标 | 执行命令 | 回读校验（判 `ok` 的唯一依据） |
|---|---|---|---|
| `nl` | 通知监听（NotificationListenerService） | 先 `dumpsys package <pkg>` 从 `Service Resolver Table` 找声明了 `BIND_NOTIFICATION_LISTENER_SERVICE` 的组件 → `cmd notification allow_listener <pkg>/<pkg.Class>` | `settings get secure enabled_notification_listeners` 的冒号列表中包含该组件（规范化后精确比较） |
| `overlay` | 悬浮窗（SYSTEM_ALERT_WINDOW） | `appops set <pkg> SYSTEM_ALERT_WINDOW allow` | `appops get <pkg> SYSTEM_ALERT_WINDOW` 当前模式为 `allow` |
| `secure` | WRITE_SECURE_SETTINGS | `pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS` | `dumpsys package <pkg>` 中出现 `android.permission.WRITE_SECURE_SETTINGS: granted=true` |

- `what` 省略/空白 = 全部三项；逗号分隔、去空白、去重；**未知项返回 code 1103**（旧实现静默忽略）。
- 包名沿用 `[A-Za-z0-9_.]+`，并拒绝首尾点、连续点（防命令注入）；组件名来自设备 `dumpsys`，还要通过 `pkg/pkg.Class` 同命名空间与字符白名单校验才会拼进命令。
- 管理接口鉴权沿用 token 收口：`/api/grant` 为敏感接口，缺少/错误当前每日 token 返回 401（旧 token 不再接受）。本接口不扩大权限范围，只把原有三项申请修成可验证。

## 2. 旧实现的问题（为什么重写）

1. **假的“强制 ADB”**：旧 `handleGrant` 调 `Sh.run(cmd, 15000, true)`，但 `Sh.runDirect` 在旧 `adbClient` 未连接时会**静默回退到应用自身 uid 的本地 shell**，最终响应却固定写 `"channel":"adb-forced"`。本地 shell 根本做不了 `pm grant/appops set`，也无法证明授权成功。
2. **退出码冒充成功**：旧实现只看 `exit==0`。tananaev ADB 的 `shell:` 流协议不返回退出码（封装里恒为 0）；即使命令被拒或没生效，也可能报 `ok:true`。
3. **连上 `adb-tn` 也用不上**：`/api/grant` 只碰旧 `adbClient`；通过 `/api/adb-tn?op=connect` 连好的 Tananaev 通道与授权端点完全脱节。
4. 组件查找逻辑脆弱（按任意含 `pkg/` 行 + 任意含 NotificationListenerService 字样的行推断），且不校验组件字符。

## 3. 新实现

- 纯 Java 核心：[`GrantManager.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/grant/GrantManager.java)（无 Android 依赖，可在 JVM 离线单测）。
- Android 适配：[`GrantChannel.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/GrantChannel.java) —— 只把**真实已连接**的 ADB 客户端适配成 Shell：优先 Tananaev 通道（`/api/adb-tn` 的 `sClient`），其次旧 `AdbClient`（若心跳已连上）；都没有则返回 `null`。
- `PrivilegeWebServer.handleGrant` 只做参数取值、调用核心、写审计摘要日志；日志经 `LogRedactor.fields` 只记录白名单字段（`success/code/okCount/total/allVerified/channel`）、`errorChars` 与每项 `what/ok/verified/readbackComplete/exit/errChars`，不落整段 grant JSON（含回读原文与错误文本）。

### 3.1 `ok` 的新语义

**`ok = verified`**：写入命令执行后回读，确认目标状态确实达成才为 `true`。

- `exit`（写入命令退出码）、`out`/`err` 仍如实返回，仅作诊断；
- 写入命令退出码非 0 / 报错文本，但回读已是目标状态 → `ok:true`（以最终状态为准，`exit` 仍显示异常供排查）；
- 写入命令 `exit:0` 但回读未达目标 → `ok:false`（防止假成功）；
- 某一步发生异常不崩溃：该项 `ok:false, exit:-1, err:"shell 异常: ..."`，其他项继续；
- **回读必须完整**：`Shell.Outcome.complete=false`（Tananaev 超时/读流异常/输出流未正常结束、shell 返回 `null`、抛异常）时，即使已收到的部分或全部输出看起来像目标状态，也判 `ok:false, verified:false`；`err` 追加“回读不完整，未证实授权生效”，响应带 `readbackComplete:false`。Tananaev 读流异常时保留已读到的部分输出并返回 `exit:-1, timeout:false`，不再把异常当作空输出或成功。
- `nl` 查找组件前的 `dumpsys package` 同样要求 `exit==0 && complete`；`overlay`/`secure` 的回读结果仅在完整时才参与判定，`mode`/`granted` 原始解析值仍如实返回供诊断。

### 3.2 响应字段

兼容旧字段：`success`、`pkg`、`okCount`、`total`、`results[].what/ok/exit/out/err`（`nl` 仍带 `comp`）。新增：

| 字段 | 含义 |
|---|---|
| 顶层 `channel` | 实际执行命令的通道：`adb-tn`（Tananaev）或 `adb`（旧客户端）；都没连上为 `none`；适配器异常时 `unknown` |
| 顶层 `allVerified` | `okCount == total && total > 0` |
| 顶层 `verified`（每项） | 该能力回读是否通过；与该项 `ok` 相同 |
| `readbackComplete`（每项） | 回读命令输出流是否正常完整结束；只有 `true` 才可能 `verified:true`。`false` 时 `err` 附“回读不完整，未证实授权生效” |
| `nl.readback` | `settings get secure enabled_notification_listeners` 原始输出 |
| `overlay.mode` | 回读到的 appops 模式（`allow`/`deny`/`ignore`/`foreground`…；读不到为 `null`） |
| `overlay.readback` | `appops get <pkg> SYSTEM_ALERT_WINDOW` 原始输出 |
| `secure.granted` | `true` 已授予；`false` dumpsys 明确 granted=false；`null` 未能证实（例如权限只在 requested 列表） |

成功示例（离线 mock 形状）：

```json
{
  "success": true,
  "pkg": "com.c11.media",
  "okCount": 3,
  "total": 3,
  "allVerified": true,
  "results": [
    {"what":"nl","comp":"com.c11.media/com.c11.media.NLService","ok":true,"verified":true,"exit":0,"out":"","err":"",
     "readback":"com.xiaopao.launcher/...:com.c11.media/com.c11.media.NLService:...","readbackComplete":true,"channel":"adb-tn"},
    {"what":"overlay","ok":true,"verified":true,"mode":"allow","exit":0,"out":"","err":"",
     "readback":"SYSTEM_ALERT_WINDOW: allow; time=+5d...","readbackComplete":true,"channel":"adb-tn"},
    {"what":"secure","ok":true,"verified":true,"granted":true,"exit":0,"out":"","err":"","readbackComplete":true,"channel":"adb-tn"}
  ],
  "channel": "adb-tn"
}
```

### 3.3 错误码

| code | 含义 | 响应要点 |
|---|---|---|
| 1101 | 缺少 pkg | `success:false`，不执行任何命令 |
| 1102 | pkg 非法 | 同上 |
| 1103 | what 含未知项 / 无有效项 | `error` 指明未知 token |
| 1104 | **ADB 未连接** | `success:false, channel:"none", okCount:0, total:<请求项数>`；不执行授权、不回退应用自身 shell |
| 1199 | 未预期异常 | `success:false` |
| 401 | token 缺失/错误（由 WebServer 统一返回） | 不进入 `handleGrant` |

### 3.4 通道前提（本接口不替你连接）

`/api/grant` 只消费**已经连上**的 ADB 会话，不自行 `wifiadb setprop`、不自动重连、不弹授权框。要让它可用，需要先满足其一：

1. `GET /api/adb-tn?op=connect&t=<token>` 成功（响应 `status.connected:true`），且主 `adbd` 已在 5555 监听；或
2. 旧 `AdbClient` 已由现有流程连上（`Sh.adbClient.isConnected()`）。

因此“**静默 ADB 授权链路**”（pump `setprop persist.sys.leap.wifiadb 1` → 底座自动 ADB connect → grant）**尚未端到端打通/验证**：`wifiadb=1` 只是打开 adbd；底座进程的 ADB 公钥还需被 adb_keys 接受（可能需要车机端授权一次），且底座开机自动连接/缓存仍待实现与上机。在此之前，能稳定复用的是“手动（或用已有流程）连上 ADB 后，grant 走真实 ADB 并回读校验”。

另外，`/api/adb-tn` 的 `execOnce` 是目前唯一的 `adb-tn` 命令入口，它把 `shell:` 输出直接拼成字符串、不返回结构结果；本次只修 `/api/grant` 的通道选择与验证，未改 `/api/adb-tn` 的对外形态，也未修 Tananaev 通道自身的退出码限制。

> **2026-12-21 第四批（源码 `fbb634f`，未发布、未上机）**：
> - **N-02 根因修复**：`AdbClientTananaev.connect()` 第三参由 `throwOnUnauthorised=true` 改为 `false`。旧值令首个 `AUTH_TOKEN` 到达即抛异常、公钥从未发给 adbd，故授权框永不出现（实测日志：`send_auth_request` 只出现一次后即 `认证失败`）。改后走「先签名 → 未登记则发 `RSA_PUBLIC` → 系统弹框」路径。权限授予类调用（`/api/grant`、`what=…`）因此才有机会在真实 ADB 上完成；是否真能弹框/授权成功仍须上机验证。
> - **状态可观测**：`AdbConnection` 新增 `isAuthRequested()`/`isAuthorisationFailed()`/`getFailureReason()`，`AdbClientTananaev` 新增 `getLastFailure()`/`isLastAuthRequested()`；`/api/adb-tn` 的 `op=exec` 支持 `timeout`（1000–15000ms，默认 15000）。
> - **N-13 处置：无障碍死代码已删除（2026-12-21，源码 `c6a0ced`）**：`C11Privilege` 与 `C11Dvr` 均无任何 `AccessibilityService` 实现，`grantAssistAccess()` 只会 `pm enable` 一个不存在的组件、**必失败**；`awaitA11yReady()` 因 `enabled_accessibility_services` 永不含本包而每次冷启动白等 30s；`PermissionCenter.autoGrant()` 是返回 0 的桩。已整体删除：两个 App 的 `grantAssistAccess()`、`GrantAccess`/合并回读、`awaitA11yReady()` 与 30s 等待常量、两处 `PermissionCenter` 桩（−304 行）。删除后 `Sh.autoConnectLocal` 不再等待、冷启动立即发起连接。**/api/grant 的 `nl/overlay/secure` 授权路径不受影响**（`C11Privilege` 与 `C11Dvr` 的 APK 均已重新 `clean assembleDebug`，未发布、未上车）。
> - 第四批原「N-12 a11y 合并回读」改动随之废弃：该代码已不存在，不再作为修复内容引用。

## 4. 离线验证（本次实际做了什么）

- 纯 JVM 单测 `GrantManagerTest`（`%TEMP%\c11d1\GrantManagerTest.java`，156 项断言全部通过）覆盖：
  - 真实车机 `dumpsys package com.c11.media` 输出格式（只读采集）下的组件提取：`com.c11.media/.NLService → com.c11.media/com.c11.media.NLService`；忽略其它包；无监听服务的包（如 `com.c11.dvr`）返回未找到且**不执行** `allow_listener`；兼容“权限名在 Action 下一行才出现”的变体；
  - 组件规范化/注入拒绝（`;`、空格、跨包类名、多斜杠等全部拒绝）；
  - `enabled_notification_listeners` 冒号列表精确匹配（`pkg/.Class` 形式、`NLService2` 前缀陷阱、其它包同名类、`null`/空）；
  - `appops get` 模式解析：`allow`/`deny`/`ignore`/`foreground`/缺行；
  - `WRITE_SECURE_SETTINGS` 解析：只有 requested 裸行（车机当前真实状态）→ `null`、`granted=true` → `TRUE`、`granted=false` → `FALSE`、相似权限名前缀不误匹配；
  - 参数校验与错误码、`what` 默认/去重/顺序/未知项拒绝，且校验失败不执行任何命令；
  - 无 ADB 通道时 `success:false, code:1104, channel:"none", okCount:0`，错误信息明确“不回退应用自身 shell”；
  - 三项全流程命令序列与字段；单项/子集选择；`adb-tn` 通道标识透传；
  - 回读优先于退出码：三项各自“exit 0 但未生效”都判失败；`exit 1` 但目标状态已达成判成功且保留 `exit/err`；
  - Shell 抛异常不崩溃、输出含引号/换行/反斜杠的 JSON 往返。
- 新增 `GrantFixTest`（11 项）覆盖：`complete=false` 时 `nl/overlay/secure` 即使输出呈目标状态也 `ok:false/verified:false`、`readbackComplete:false` 且 `err` 含不完整提示；shell 返回 `null`、抛异常、返回不完整 `Outcome`；Tananaev 适配 `timeout`/`exit=-1` 映射为不完整；四参 `Outcome` 默认 `complete=true` 保旧测。
- 本轮离线编译（JDK 17 / Gradle 7.6.4，`assembleDebug --offline`）成功，产物 2,776,326 B，SHA-256 `0512E90AEDE936B3516CECF13CEBB41098EDE8176E6CA2E0D91C38DC85131BE7`；该 APK 是**未发布新产物**（同一工作树另含 pump 互斥、`/api/logserver` 回读 `verified`、版本号运行时化改动，详见 `docs/C11Privilege.md`）。已发布的 `exp.6` 为 2,559,190 B，SHA-256 `fbd4ed90e85602022f1c023aac5547fbe7db46f54ea9fde11c2b2dcc99ba0ef4`，**不含**本轮完整性修复。
- 对车机仅做**只读**采集：`dumpsys package com.c11.media`、`dumpsys package com.c11.privilege`、`getprop persist.sys.leap.wifiadb`、`settings get secure enabled_notification_listeners`、`appops get com.c11.media SYSTEM_ALERT_WINDOW` 等，用于确认解析格式与现状；**没有**调用新 `/api/grant`、没有改任何权限/设置/应用。

## 5. 仍待上机验证（车门/上电相关的测试继续延后）

1. 安装含本修复的后续构建（已发布的 `v0.1.5-exp.6` 未含完整性修复，源码修复待发布）。
2. 实测 `/api/adb-tn?op=connect&t=...`：是否一次成功、是否触发车机授权弹窗、`AdbTananaevChannel.available()` 是否稳定；记录指纹与 `adb_keys` 现状。
3. 若连接成功，调用 `/api/grant?pkg=com.c11.media&what=nl,overlay,secure&t=...`，看 `channel:"adb-tn"`、`okCount:3`、三项 `verified:true`；再用 PC `adb shell` 独立复核 `settings get secure enabled_notification_listeners`、`appops get`、`dumpsys package`（不依赖底座自己的回读）。
4. 验证幂等（重复调用仍 `verified:true`）、单项失败不影响其他项、`pm grant` 在 targetSdk 28 上对 `WRITE_SECURE_SETTINGS` 的实际效果（若系统不支持/拒绝，应如实 `ok:false`）。
5. 再决定是否把 `wifiadb` 开启、连接、开机/保活串成自动链路并解除 `/api/grant` 的手动连接前提；在此之前对外口径仍是“已修正确性与真实通道，未完成静默自授权闭环”。
6. 注意消费者：`C11Media` 启动时会自动调用 `grantAll`（本机 HTTP 读超时 15s），`C11Dvr` 的 `DvrBase` 也有 grant 调用；上线前需一起回归，避免 ADB 未连接时客户端误判或超时。

## 6. 变更历史

| 日期 | 说明 |
|---|---|
| 2026-12-18 | 初版文档；`/api/grant` 离线重写为真实 ADB 通道 + 回读校验，新增 `GrantManager`/`GrantChannel`，单测 156 项通过；已随 `v0.1.5-exp.6` 发布 |
| 2026-12-18 | 离线完整性修复（**未发布、未上车**）：`Outcome.complete`、截断/读流异常/超时/shell null 或异常均不判 `verified:true`，响应增逐项 `readbackComplete`；`handleGrant` 审计改白名单摘要并经日志脱敏；新增 `GrantFixTest` 11 项通过 |
| 2026-12-21 | 第四批（源码 `fbb634f`，**未发布、未上机**）：Tananaev `connect` 改 `throwOnUnauthorised=false` 修 N-02 授权框不弹根因；`/api/adb-tn` `exec` 支持 `timeout`；**当日同批补丁 `c6a0ced`：N-13 删除无实现的无障碍死代码（`grantAssistAccess`/`GrantAccess`/`awaitA11yReady`/`PermissionCenter`，底座+Dvr），N-14 补丁的 pump 预算修复（`PumpBudget` 30~60s）与 pump 失败不再降级重跑（`ChannelFallback`）** |
