# C11CarTool 走底座改造方案（v1.0）

> 日期：2026-12-16 · 依据：C11Privilege 底座现状（报告 329/330/332/333/335/336/337）
> 目标：让 C11CarTool 的读/写/控制能力全部经 **C11Privilege HTTP 8092**，去掉对 ADB / 本地 Sh 的依赖。
> **读者：执行改造的低效模型。照本文逐条做即可，不需要重新调研。**

---

## 0. 背景与边界（先读）

- C11Suite 四应用：C11CarTool（com.c11.cartool）、C11Privilege（com.c11.privilege，底座）、C11Dvr、C11Media。
- **红线**：权限代码只在底座；功能应用只调 HTTP；不改系统分区；SELinux Enforcing；不做开机自启的 DF。
- **底座当前真能力（2026-12-16 实测）**：

| 接口 | 实际可用性 | 耗时 |
|---|---|---|
| `GET /api/info` | ✅ | ms |
| `GET /api/state?source=settings` | ✅ 22 项（含 gear_level/redlight/C11_MUSIC 等） | ms |
| `GET /api/vehicle?get=vin\|model\|location\|address` | ✅ | ms |
| `GET /api/state?what=turn\|speed\|gear\|steering` | ⚠️ 走 SOME/IP 采样，修好 c11sub TLS 后**待上机验证**（此前 40s 返回空） | 4s 采样 + 2s 缓存 |
| `GET /api/state?light=r,g,b` | ✅ 氛围灯 | ms |
| `GET /api/wheel`（状态/映射） | ✅ 配置可用；**handle() 只有 ?test= 手动触发，无真实事件源** | ms |
| `GET /api/record` | ✅ 录像水位/清理/标记 | ms |
| `GET /api/someip?...` 发送 | ✅ 整次 ~30s，触发本身 <1s | ~30s |
| `GET /api/exec?cmd=...` | ⚠️ 通但不稳（实测 20s 成功×2，曾失败）；**不要当实时短接口** | ~20s |
| `GET /api/fuse` | ✅ 返回熔断状态；`fused=true` 时**开机不自启**，需手动 `am start -n com.c11.privilege/com.c11.cartool.MainActivity` 拉起 | ms |
| `GET /api/grant` | ❌ 当前走 adb-forced 失败（adb available=false） | — |

- **底座不提供**：主动推送/事件订阅（无 SSE/WebSocket/webhook/长轮询）；方控真实按键事件流。

---

## 1. 现状盘点（改造前必须知道的事实）

### 1.1 已经走底座的部分（保留）
- `HomeActivity`：`BaseClient.available()`、`vehicle("vin"/"model"/"location")`、`turn()`。
- `TurnSignal360Service`：`BaseClient.turn()`。

### 1.2 仍然"自己动手"的部分（要改）
| 文件 | 现状 | 问题 |
|---|---|---|
| `dashboard/DashboardRepository.java` | `Sh.run("settings list global")` + `Sh.run("logcat -b all -d ...")` + `UdsClient` + `SignalMerger` | 依赖 ADB / shell；5s 轮询 |
| `vehicle/VehicleController.java` | `DirectVehicleControl`（Settings 直写）/ `Sh.run("am start-foreground-service ...")` / `am broadcast` / `settings put global` | 依赖 WRITE_SECURE_SETTINGS / ADB / shell |
| `HomeActivity` 入口 | "车控面板开发中"、"方控配置请用 C11Media" | 占位 |
| `DiagnosticMode` / `WorkbenchTest` / `VehicleControl` | 大量 `Sh.run` | 诊断类，可留本地但不要依赖 ADB |
| `assist/QCarCamEngine`、`rec/*` | 录像一套（归 C11Dvr） | 不在本次改造范围 |

> 注意：`Sh.java` 本身不调用 8092（`Select-String Sh.java 8092` 无结果）——它是独立的 shell 封装（ADB/local）。
> `BaseClient` 是唯一 HTTP 入口（`com.c11.cartool.base.BaseClient`），改造一律走它。

---

## 2. 改造目标（可验收）

1. **读（仪表盘）**：不再需要 `Sh.run("settings list global")` / `logcat`。改用 `GET /api/state?source=settings`（22 项）+ 可选 `GET /api/state?what=turn|speed|gear|steering`（SOME/IP，待上机验证）。
2. **写（车控）**：不在 CarTool 内直接 `settings put` / 发广播；改为调底座（`/api/someip` 发布 / `/api/exec` 兜底 / `/api/vehicle?set=` 可写项）。
3. **诊断**：诊断页显示底座状态（`/api/info`、`/api/fuse`、`/api/state?source=someip`），不因 ADB 缺失而不可用。
4. **降级**：底座不可用（8092 无响应）时 UI 表现明确（显示"底座未运行，请先启动"），不崩、不卡主线程；**不要把 http 调用放主线程**。
5. **不得**：把权限代码写进 CarTool；不引入 shizuku；不写系统分区；不依赖 ADB。

---

## 3. 接口使用规范（给执行模型的硬约束）

### 3.1 调用方式（BaseClient）
- 现有方法直接复用：`BaseClient.info() / available() / vehicle() / vehicleSet() / state(what,force) / turn() / wheel() / wheelMode() / wheelKey() / wheelTest() / record() / record*() / exec() / grant() / publish() / sample()` 等。
- **缺的方法自行加（只加在 BaseClient）**，例如：
  ```java
  /** 读 Settings.Global 22 项（底座 /api/state?source=settings） */
  public static String stateSettings() { return get("/api/state?source=settings", T_INFO); }
  /** 读 Settings 单个 key */
  public static String stateSettings(String key) { return get("/api/state?source=settings&what=" + enc(key), T_INFO); }
  /** 读 someip 缓存 */
  public static String stateSomeip() { return get("/api/state?source=someip", T_INFO); }
  /** fuse */
  public static String fuse() { return get("/api/fuse", T_INFO); }
  ```
- `BaseClient.get(path, timeoutMs)` 是 private 的 HTTP 实现（`HttpURLConnection`，失败返回 null，不抛异常）——新方法都走它。
- 返回是 String（JSON）。解析用 `BaseClient.jsonStr/jsonBool/jsonNum` 或 `org.json.JSONObject`（CarTool 已有 org.json）。
- **超时**：`T_INFO=5000`、`T_QUICK=1500`、`T_EXEC=120000`。`/api/exec` 必须用 `T_EXEC`（≥60s），**绝不能用 T_QUICK/T_INFO**。

### 3.2 耗时分级（决定 UI 怎么等）
| 调用 | 耗时 | UI 处理 |
|---|---|---|
| `/api/info`、`/api/state?source=settings`、`/api/vehicle?get=` | ms | 后台线程调，直接刷新 |
| `/api/state?what=turn/speed/gear/steering` | 4s 采样+2s 缓存 | 后台线程 + 轮询（间隔≥2s）；**轮询频率不要高于 2s**（底座也有缓存） |
| `/api/someip` 发送 | ~30s | 后台线程；必须显示"发送中"，且加防重入 |
| `/api/exec` | ~20s（不稳，可能失败） | 后台线程；失败重试 1 次；**禁止高频调用**；禁止在主线程 |
| `/api/state?light=` | ms | 可直接后台调 |

**通用规则**：所有 HTTP 一律不在主线程（用 `Sh.submitAsync` 线程池或 `new Thread`）；UI 更新回主线程（runOnUiThread / Handler）。

### 3.3 底座不可用时的判定与恢复
- 判定：`BaseClient.available()` 返回 false（= `/api/info` 超时或 success!=true）。
- **已知**：底座可能因熔断 `fused=true` 而开机不自启 → 8092 未监听。
- CarTool 侧只做**提示**：显示"权限底座未运行：请打开 C11Privilege 或手动启动"，**不要**由 CarTool 去 `am start` 拉起（跨应用边界，也不要在 CarTool 里做权限/启动动作）。
- 不要因底座不可用而卡死 UI：每个页面显示自己的底座状态。

---

## 4. 改造清单（按优先级，逐项可验收）

### P0 · DashboardRepository 改走 `/api/state?source=settings`
**文件**：`apps/C11CarTool/app/src/main/java/com/c11/cartool/dashboard/DashboardRepository.java`

- 现状：`collectOnce()` 里 `Sh.run("settings list global", 10000)` + `Sh.run("logcat -b all -d ...", 15000)`。
- 改法（最小侵入）：
  1. 在 `BaseClient` 增加 `stateSettings()`（见 §3.1）。
  2. `collectOnce()` 开头：`String sj = BaseClient.stateSettings();` 成功后把 `values` 的 22 项解析进 `DashboardSnapshot`（`gear_level`→gear、`redlight_state`、`C11_MUSIC`、`C11_SPEECH` 等），失败再走旧路径/留空。
  3. 解析 JSON 用 `org.json.JSONObject`：`new JSONObject(sj).getJSONObject("values")`。
  4. **保留** logcat/UDS 作为兜底（可选）：若 `BaseClient.available()` 为 true，优先用底座；否则才用旧的 `Sh.run`。不要删除旧代码，用 `if/else` 分支。
- 验收：`/api/state?source=settings` 能返回 22 项；CarTool 仪表盘在 **ADB 未连接** 时也能显示 gear/music 等。
- 注意：**字段语义**（如 gear_level 0/1/2/3 → P/R/N/D）用底座文档已有映射（`SettingsVehicleSource.gearText`），不要臆测。

### P0 · VehicleController 写通道收敛到底座
**文件**：`apps/C11CarTool/app/src/main/java/com/c11/cartool/vehicle/VehicleController.java`

现状三个写通道（都依赖本地权限/ADB）：
- `sendRightware(type,state)` → `am start-foreground-service ...`（ADB）
- `sendLegacy(action,type,state)` → `am broadcast ...`（ADB）
- `putGlobal(key,value)` → `DirectVehicleControl.setVerified`（WRITE_SECURE_SETTINGS）或 `Sh.run("settings put global ...")`

改法：
1. **新增底座写方法**（`BaseClient` 加）：`someipSend(...)`（`/api/someip?native=1&app=...&event=...&service=...&instance=...&group=...&value=...`）或复用 `BaseClient.publish(...)`。
2. **先确认底座能写什么**：
   - `/api/vehicle?set=location|address` —— 已存在可写（实测有回显）。
   - `/api/someip` 通用发送 —— 已验证可发（1004/1005；任意事件）。
   - `/api/exec` —— 兜底，~20s，不稳。
   - `settings put global` —— 底座**目前没有**专门的"写 setting"接口（`/api/state` 只有读）。**需要底座新增一个 `/api/settings?set=key&value=` 吗？→ 列为「底座待补」**，见 §6。
3. 由于底座目前没有"写 Settings"接口，**第一步只做"能走底座的走底座"**：
   - `sendRightware` / `sendLegacy`：改成调 `/api/exec`（`am ...` 命令）或 `/api/someip`（如果该动作本质是 SOME/IP 发布）；**必须加超时 60s+、后台线程、失败降级**。
   - `putGlobal`：若 `DirectVehicleControl.canWrite()` 为 true（当前 CarTool 有 WRITE_SECURE_SETTINGS），可保留本地直写（更快、不依赖底座）；否则走 `/api/exec?cmd=settings put global ...`（20s 慢）。
   - **不要**在改完后让控制按钮在主线程等待 20s；要异步 + 显示"执行中"。
- 验收：车控操作在 **ADB 未连接** 时可执行（通过底座 8092）；失败提示明确；不阻塞 UI。

### P1 · 车控面板（HomeActivity 占位）补实
**文件**：`apps/C11CarTool/app/src/main/java/com/c11/cartool/ui/HomeActivity.java`

- 现状：`车控` 入口 `toast("车控面板开发中")`；`方控` 入口 `toast("方控配置请用 C11Media")`。
- 改法：车控面板用 `BaseClient` 调 `/api/state?source=settings` / `/api/vehicle` / `/api/state?light=` 等已可用接口；没有对应底座接口的按钮**不要硬做**（列到 §6 底座待补）。
- 方控：保持指向 C11Media（底座 `/api/wheel` 没有真实事件源，不能在这里做接管）。

### P1 · 诊断页
**文件**：`DiagnosticMode.java` / `DashboardActivity` 等

- 增加显示：`BaseClient.available()`、`BaseClient.info()`（含 token/channels）、`BaseClient.fuse()`（熔断状态）。
- 读 `/api/state?source=someip` 的 `sub.running/received`（当前 0）以便观察 c11sub 修复是否生效。
- 旧的 `Sh.run` 诊断可保留但标注"需 ADB"。

### P2 · 清理/降级（可选）
- `AmapFixActivity`、`WorkbenchTest`、`VehicleControl` 等大量 `Sh.run` 的页面：加"该功能依赖 ADB"提示或隐藏；本次不强制改造。
- `DirectVehicleControl` 保留（本地写 Settings，快）——它是"车控写"的合法本地通道，不违反"权限代码只在底座"（写 Settings 不需要提权，只是需 WRITE_SECURE_SETTINGS 授权）。

---

## 5. 逐步执行顺序（建议）

1. 读 `docs/PROTOCOL.md` 的 `/api/state`、`/api/vehicle`、`/api/exec`、`/api/someip` 章节 + `docs/CAPABILITY_PROFILE_v1.2.0.md` 顶部 12-16 实测表。
2. 在 `BaseClient.java` 加 4 个方法：`stateSettings()`、`stateSettings(key)`、`stateSomeip()`、`fuse()`（照 §3.1）。
3. 改 `DashboardRepository.collectOnce()`：优先 `BaseClient.stateSettings()` 解析 22 项；旧 `Sh.run` 作兜底分支。
4. 改 `VehicleController`：三个写方法加底座路径分支（先把 `/api/exec` 兜底接上，保持原逻辑 fallback）。
5. 改 `HomeActivity` 车控入口：调用可用接口；占位文字去掉。
6. 改诊断页：显示 `/api/info`、`/api/fuse`、`source=someip`。
7. 编译：`apps/C11CarTool` 用 gradle 离线构建（见 §7）。**编译通过后**先本地自测：装到车机后，先把 8092 拉起（`am start -n com.c11.privilege/com.c11.cartool.MainActivity`），再打开 CarTool 看仪表盘。
8. 上机验证（见 §8）。

---

## 6. 底座待补（CarTool 改造才能闭环的缺口，交给底座侧）

| 缺口 | 说明 | 优先级 |
|---|---|---|
| **写 Settings.Global 接口** | 底座 `/api/state` 只读；建议加 `GET /api/settings?set=<key>&value=<v>`（走 local/Sh 或 DirectVehicleControl），或 CarTool 用 `/api/exec` 兜底 | P1 |
| **主动事件推送** | 无 SSE/WebSocket/事件订阅；CarTool 要"状态变化"只能自己轮询 `/api/state`（2s 缓存） | P2（未来） |
| `/api/wheel` 真实事件源 | 目前 handle() 只被 `?test=` 调；无真实事件源回调 | P2 |
| `/api/exec` 稳定性 | 20s/次且曾失败；频繁调用会卡 | P2 |
| `/api/grant` | 当前 adb-forced 失败 | P3 |
| 熔断自启 | `fused=true` 时开机不自启；需手动 am start 或复位 fuse | 操作注意 |

---

## 7. 构建命令（已验证可用）

```powershell
$env:JAVA_HOME="<本地JDK17路径>"
$env:ANDROID_HOME="<本地 Android SDK 路径>"
$env:NO_NATIVE="1"
$gradle="<本地 gradle.bat 路径>"
& $gradle -p "<C11Suite>\apps\C11CarTool" assembleDebug --offline -q
# 产物：apps\C11CarTool\app\build\outputs\apk\debug\app-debug.apk
```
- 注意：目录整理后路径含中文 → 若 `build.gradle` 报 "non-ASCII"，在 `apps/C11CarTool/gradle.properties` 加 `android.overridePathCheck=true`（C11Dvr/C11Privilege 已加）。
- C11CarTool 是**嵌套独立 git 仓库**（`apps/C11CarTool/.git`，父 C11Suite 忽略它），改动在它自己的 repo 里 commit，不会进父仓库。

---

## 8. 上机验证步骤（给执行者）

1. 车在线后：`adb connect <车机地址>`（一次即可，不要循环）。
2. 拉起底座：`adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity` → `curl /api/info` 应 success。
3. 安装：`adb install -r apps\C11CarTool\app\build\outputs\apk\debug\app-debug.apk`。**安装/推送大文件时设备易掉线，失败就停，不要连续重试**。
4. 打开 CarTool → 看仪表盘是否显示 settings 数据（尤其 ADB 未连接时也能显示 = 验收点）。
5. 点车控按钮 → 观察是否经底座执行（logcat 看 `/api/exec` 或 `/api/someip` 调用；底座侧审计日志 `/sdcard/Download/C11 车控/`）。
6. 记录：哪些走底座成功、哪些失败（失败写进报告）。

---

## 9. 验收标准汇总

- [ ] `DashboardRepository` 不再必须 `Sh.run("settings list global")`（有底座优先分支）。
- [ ] 底座 8092 在线、ADB 未连接时，CarTool 仪表盘仍可显示 settings 数据。
- [ ] `VehicleController` 至少一个写操作可经底座完成（`/api/exec` 或 `/api/someip`）。
- [ ] 所有新 HTTP 调用不在主线程；`/api/exec`/`/api/someip` 用 ≥60s 超时并防重入。
- [ ] 底座不可用时 UI 有明确提示，不崩不卡。
- [ ] 未在 CarTool 引入权限代码；未改系统分区；SELinux Enforcing。

---

## 10. 已知陷阱（避免踩坑）

1. `/api/exec` ~20s 且不稳 → **不能用于 UI 高频操作**，只作兜底；失败重试 1 次。
2. `/api/state?what=turn|speed|...` 依赖 c11sub 修复后（TLS 对齐已修、**待上机**）才可能有值；没验证前 UI 要能显示"--"。
3. `fused=true` 时底座**开机不自启** → 先 `am start` 拉起；不要以为 8092 一定在。
4. `BaseClient.available()` 只判 `/api/info` success → 不要用它判断"所有接口都可用"（如 `/api/grant` 实际失败）。
5. `DashboardRepository` 旧代码用 `Sh.run("settings list global")` 解析全量 settings；改底座后只有 22 项 —— **别把 22 项之外的字段硬塞会变 "--"**，要优雅降级。
6. 改完必须 `--offline` 编译通过再上机；不要直接改 APK 二进制。
7. 别动 C11Dvr/C11Privilege 的代码（各自独立工作）。
