# 开机快速 ADB（第一版，2026-12-19，随 v0.1.6-exp.8 实验版发布）

> 状态：exp.8 发布版虚拟时钟 JVM 单测 52/0；**main 追加未发布 F1 修复（`finish()` 不再重采样 `isAdbdListening`，B12 回归）后 55/0**（该修复未进 exp.8 发布包、未上车）；离线构建通过；**已做部分实车验证（2026-12-19，测试车）**：手动 `force=1` 快速路径全通（DF→close/open logcat→syncLog→root `uid=0/leapmotor`→adbd 可连，8.803s）；真实重启后 `BootAdbReceiver` 实收 `BOOT_COMPLETED`、拉起前台服务、worker 落盘 `already_enabled`。**开机从 wifiadb=0 自动置 1 的冷启动、setprop 0→1 跃迁尚未隔离验证**；`exp.7` 及更早不含本功能。实车测试先安装的是未升版本的 code6 测试构建，发布包 0.1.6/code7 为版本元数据递增后的构建、未再装车复测（详见 §4.1/§4.2）。
> 目标：车友反馈「底座开机 ADB 没生效」的修复第一版——利用底座内已有的 DF 快速提权原语（`assets/dfx` / `DfExecutor`）与厂商 `system_sdk_service`，开机后**就绪即执行**，把 `persist.sys.leap.wifiadb` 置 1 让 adbd 5555 起来；不再用旧一次性 `BootOnceReceiver` 的 90 秒延时，也不走通用慢 `PumpChannel` 的 1.8s+9s 固定 sleep。不触碰车锁、哨兵、车控或 `Settings.Global`。

## 1. 为什么之前没生效（代码事实）

- 旧 `BootOnceReceiver`（v0.5.1 一次性试验，受 `SafetyFuse` 熔断）收到开机广播后延时 90s，只 `startService(PrivilegeService)` + `SystemSdkBridge.openLogServer()`（打开 `leap_logcat`），然后**只读取** `getprop persist.sys.leap.wifiadb` 记日志。它没有调用 `DfExecutor.execute`，没有写 `wifiadb=1`，没有 `syncLog` 触发；`openLogServer` 只是打开日志服务，不等于开启 wifiadb。
- Manifest 里它注册的是 `BOOT_COMPLETED` + `LOCKED_BOOT_COMPLETED`，且 `SafetyFuse` 在 `boot_executed`/`ever_succeeded` 后不再执行；不是每次开机的自启机制。
- 底座包含的 `assets/dfx`（2,238,808 B，SHA-256 `7f8bd4d642557f05435f0591f21a772e35a4450823ec7c40638cf682af3b6967`）是已验证的 DF 页缓存 helper；其字符串含 `. /sdcard/.c/run` 与 `/dev/c11lk`，**不含硬编码 wifiadb**——当前是通用 run-file 变体：root 载荷执行 `. /sdcard/.c/run`，开启 ADB 的命令必须由脚本显式提供 `setprop persist.sys.leap.wifiadb 1`。`DfExecutor`、`SystemSdkBridge`、`LeapmotorBridge.callSyncLog` 都在底座里；缺的是把它们串起来的开机流程。
- 旧 CarTool 的 `BootReceiver + BootAutomationService`（`_archive/C11CarTool_baseline_v0.3.55`）依赖 CarTool 的无障碍 `C11AssistService` 自动点系统 Demo 的 "turn on adb wifi"，`adbAuto` 默认 false；这部分没有迁进底座，且不是当前 `dfx` 的静默 `setprop` 路线。

## 2. 为什么之前说 15–25 秒 / 互斥冷却（纠正）

- 15–25 秒**不是冷却，也不是 DF 提权的固有速度**，而是通用 `PumpChannel.execLocked` 的现实现耗时：`/api/df-run`（DfExecutor/native）+ `logserver close` + `sleep(1800ms)` + `open` + `sleep(9000ms)` + `syncLog` 触发 + 轮询输出（最长 20s，有输出即提前结束）。两个固定 sleep 是通用命令泵为保证输出可靠加的保守等待。
- `LinkDaemonManager.RETRY_COOLDOWN_MS=20s` 只限制「自动启动失败后的重复尝试」；`startSync` 本身立即调用 `Sh.run`（即 pump）。`leap_link` 的 CAN 只读订阅并不与 ADB 抢总线；真正的共享点是 `/sdcard/.c/run` 与 DF 注入，而 `PumpChannel` 的 `tryLock` 只允许一个执行、另一个立即返回忙。把 ADB 排在 leap_link 启动/冷却之后**没有必要**，也不是正确设计。
- 本版做法：开机快速 ADB **直接走快速原语**（`DfExecutor` + `SystemSdkBridge` + `callSyncLog`），不用慢 pump；只与 pump 共用同一把 `ExecChannels.PumpChannel.sharedLock()`（`tryLock`），在 DF 注入/触发期间防止 `/sdcard/.c/run` 被同时启动的 `leap_link` pump 等覆盖：boot 先拿到就执行；期间任何 pump 仍立即返回忙，不排队、不增加延时。

## 3. 实现（工作树新增/修改）

| 文件 | 作用 |
|---|---|
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/BootAdbManager.java`（新增，纯 Java） | 可单测的编排器：有界轮次 + 就绪轮询 `Device` 接口；无固定 90s/9s 延时 |
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/BootAdbRuntime.java`（新增） | Android 接线：配置开关、结果持久化、`DeviceImpl`（写脚本/读属性/DF 注入/开关 logcat/syncLog/TCP 5555 检查） |
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/BootAdbReceiver.java`（新增） | 每次 `BOOT_COMPLETED` 以 `startForegroundService` 拉起 `PrivilegeService`（带 `ACTION_BOOT_ADB`），仅解锁后的开机广播，不含 `LOCKED_BOOT_COMPLETED`；不再受旧 `SafetyFuse` 一次性标记约束 |
| `apps/C11Privilege/app/src/main/AndroidManifest.xml` | 注册 `BootAdbReceiver` 替代旧 `BootOnceReceiver`（旧类保留仅历史参考，不再注册/执行） |
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/PrivilegeService.java` | `onStartCommand` 收到 `ACTION_BOOT_ADB` 时启动唯一后台线程执行 `BootAdbRuntime.runBlocking`；仍在前台服务中运行底座 HTTP |
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/ExecChannels.java` | 暴露包内 `PumpChannel.sharedLock()` 供开机快速 ADB 与通用 pump 共用互斥；不改 pump 慢路径行为 |
| `apps/C11Privilege/app/src/main/java/com/c11/cartool/PrivilegeWebServer.java` | 新增 `GET /api/boot-adb?t=<token>&op=status|enable|disable|run`（强制当前每日 token），`/api/info` 增加 `endpoints.boot-adb` |

### 3.1 编排流程（`BootAdbManager.run`）

1. 读配置：`enabled=false` → 立即返回 disabled，零动作。默认 `DEFAULT_ENABLED=true`（实验版默认开机启用；可持久关闭）。
2. 若 `persist.sys.leap.wifiadb` 已为 `1` → 不重复注入，只轮询 `127.0.0.1:5555` 是否可连（最多 `adbdWaitMs`），确认 adbd 已监听即返回 `already_enabled`。
3. 轮询 `/sdcard/.c` 可写并写脚本（最多 `storageWaitMs=5s`，通常立即通过）：`/sdcard/.c/c_bootadb.sh` 内容 `{ id ; setprop persist.sys.leap.wifiadb 1 ; } > /sdcard/.c/bootadb.out 2>&1`（`id` 输出用于确认 root/域身份）；`/sdcard/.c/run` 内容 `. /sdcard/.c/c_bootadb.sh`。每轮注入前重写一次，防被其它写者覆盖。
4. 有界轮次（默认 `maxInjectRounds=2`）：
   - `DfExecutor.execute(ctx, true)` → native dfx 注入页缓存；判定用 `BootAdbManager.dfxOutputIndicatesSuccess(dfxOut)`：`transformOk && nativePath != null && error == null` 且 **`exit=0` 或 `exit=2`（排除 `patch: ERROR`/`failed to patch`/`TLS segment underaligned`）**；实车内置 `dfx_pump2` 成功就是 `exit=2` 且 stdout 为空，源码重编版则打印 `savebuf: hook @`/`patched`/`hook armed`。注意当前实现对 exit=0/2 较宽，未区分未知版本/usage 的 exit=2（预审 F7 待收紧）。**注意：当前 C11 no-KO 路径 `exp.c` 装载 hook 成功后返回码是 2，不是 0**（主程序 `rc=2`；旧通用 pump 从不检查该退出码）；失败仅短暂 `retryGapMs=200ms` 后重试，不打开/触发。
   - 若 `init.svc.leap_logcat == running`：`SystemSdkBridge.closeLogServer()`，轮询 `init.svc.leap_logcat` 直到非 running（最多 `stopWaitMs=2s`）；本来没跑则跳过。
   - `SystemSdkBridge.openLogServer()`，轮询 `LeapmotorBridge.serviceExists("system_log_service")` 直到 binder 出现（最多 `serviceReadyWaitMs=9s`；不是固定睡 9 秒）。
   - 每轮最多触发 `triggersPerRound=2` 次 `LeapmotorBridge.callSyncLog("system_log_service")`；每次触发后轮询 `persist.sys.leap.wifiadb == 1`（最多 `triggerWaitMs=7s`，命中立即进入下一步）。
   - 属性为 1 后轮询 `Socket.connect(127.0.0.1:5555)` 确认 adbd 可连（最多 `adbdWaitMs=5s`）；成功返回 `status=enabled, wifiadb=1, adbdState=running, listening=true`。
5. 全部失败返回 `status=failed`，记录 `rounds/injections/triggers/elapsedMs/message` 并退出；**不重启、不关机、不循环触发、不写车锁/哨兵/车控**。

> 以上等待都是「最多等多久」的**就绪上限**，不是固定延时；任何一步就绪就立刻继续。虚拟时钟单测里冷启动就绪样本合计约 2.9s（storage 200 + inject 700 + logcat ready 900 + trigger 800 + adbd 300ms），而非 90s 或 15–25s。**真实车机的 DF 注入/logcat 启动耗时尚未实测，不能把 2.9s 当作实机承诺。**

### 3.2 接口

```
GET /api/boot-adb?t=<当前每日token>&op=status     # 开关、是否运行、最近一次结果/耗时/轮次
GET /api/boot-adb?t=<...>&op=enable|disable       # 持久切换下次开机是否自动启用（默认 enabled=true）
GET /api/boot-adb?t=<...>&op=run                  # 立即同步执行一次快速流程（返回同 run 结果 JSON）
```

- `/api/info` 的 `endpoints` 增加 `boot-adb`；`/api/boot-adb` 已纳入 `tokenRequired`，无/错 token → 401。
- `status` 返回：`{success:true, enabled, defaultEnabled:true, running, runs, lastFinishAt, last:{success,enabled,alreadyOn,status,wifiadb,adbdState,listening,rounds,injections,triggers,elapsedMs,message}}`。最后一次结果持久化在设备保护 SharedPreferences（`c11_boot_adb`），进程重启后仍可查。

## 4. 离线验证（本机 JDK 17 / 虚拟时钟；无 Android 真机/车机）

- `BootAdbManagerTest`（`%TEMP%\c11_linkopt\tests\BootAdbManagerTest.java`；exp.8 发布版 52 项；main 追加 B12 `finish()` 结果一致性回归后 **55 项断言、0 失败**）：
  - B1 冷启动 happy path：storage 200ms、注入 700ms、logcat 就绪 900ms、触发到 wifiadb 800ms、adbd 300ms → `status=enabled`、`wifiadb=1`、`listening=true`、1 次注入/1 次触发、虚拟 `elapsedMs=2900`，远低于 90s/20s；
  - B2 旧 logcat 在跑：先 close 并轮询停止（200ms）再 open（400ms）→ 无固定 sleep；`elapsedMs=1500`；
  - B3 已为 `wifiadb=1`：零注入/零触发/零 open，只确认 adbd 200ms；
  - B4 第一次 syncLog 未产生 wifiadb：同轮第二次触发成功（2 triggers / 1 inject / 1 open）；
  - B5 永不成功：2 轮 × 2 触发共 4 次触发、2 次注入后有限退出（1700ms），不无限循环；
  - B6 DF 注入失败：2 次注入尝试后退出，不 open/不触发；B7 disabled 零动作；B8 存储未就绪：等到配置上限才退出（默认 `storageWaitMs=5000`，虚拟时钟测试用 500ms 验证轮询行为）；B9 wifiadb=1 但 adbd 始终不可连 → 如实失败；B10 dfx 输出解析（与当前实现一致）：`exit=0` 或 `exit=2` 且无 fatal 标记即成功，含**裸 `exit=2` + stdout 为空**（内置 dfx_pump2 实车形态）与带 `C11 no-KO: hook armed`/`patched` 标记形态；`exit=1`/`exit=3`/`exit=134`/`exit=-1`、含 `patch: ERROR`/`failed to patch`/`TLS segment underaligned` 均失败。预审 F7：未知版本/usage 的 exit=2 仍可能误判成功，计划收紧。
- 离线构建：Gradle 7.6.4 `--offline --no-daemon -p apps\C11Privilege assembleDebug` → `BUILD SUCCESSFUL in 34s`（4 executed、25 up-to-date），日志 `%TEMP%\c11_linkopt\logs\assemble_bootadb_force2.log`。
- 合并后 APK 检查（`aapt2 dump xmltree`）：Manifest 仅注册 `com.c11.cartool.BootAdbReceiver` + `BOOT_COMPLETED`，无 `BootOnceReceiver`/`LOCKED_BOOT_COMPLETED`；dex 内含 `BootAdbReceiver`、`BootAdbRuntime`、`BootAdbManager` 及字符串 `setprop persist.sys.leap.wifiadb 1`。
- **exp.8 发布前 code6 测试构建（仅用于实车测试，不是发布资产；后已被 exp.8 code7 覆盖为发布）**：**2,795,162 B**，mtime `2026-12-19 19:03:33`，SHA-256 `7b67e2854453c7d2f73d7579ea496c3b3e43fbb06b525924c6b66b8267676173`；`apksigner verify` v2 通过，证书仍 `967db0db…ca8b`。exp.8 正式发布包为 **2,595,914 B**、SHA-256 `8b901f487f4284d1c5712d85cd1fea30dca1723aa075c55a37dde48f2a97ebe5`（versionCode 7/0.1.6；发布包/Release 已双平台发布，未再装车复测）；exp.7 包（2,776,326 B `0512e90a…1be7`）保留未动。

### 4.1 2026-12-19 实车只读核对（哨兵/路边状态，仅只读；未安装/未注入/未重启/未写属性）

- **安装包**：`dumpsys package com.c11.privilege`：versionCode 6 / versionName 0.1.5 / lastUpdateTime `2026-12-18 18:35:50`；只读拉取已安装 `base.apk` 得 2,559,190 B、SHA-256 `fbd4ed90…0ef4`，**与 exp.6 发布包逐字节相同**；不是 exp.7，也不是本次新构建。
- **为什么开机 ADB 没生效（直接证据）**：`/sdcard/Download/C11 车控/20261219_C11 车控_log` 显示 11:47、16:58、17:19、18:09、18:37、18:41 六次开机均为 `[C11Boot] 收到广播: BOOT_COMPLETED` 紧接 `跳过执行: already_succeeded`。设备保护存储 `c11_fuse.xml`：`ever_succeeded=true`、`boot_executed=true`、`bootmark=READY`、`executed_at=trigger_at=2026-12-17 19:06:05`、`last_boot_at=2026-12-19 18:41:19`、`fast_reboots=1`、无 fused。旧一次性 `BootOnceReceiver` 成功后永不执行；本次启动的 pid 3762 只是广播拉起进程，`dumpsys activity services com.c11.privilege` 为 `(nothing)`、8092 无监听（`tcp:8092 Connection refused`）。当时 `wifiadb=1`/`adbd running` 是开机后已有状态（可能由用户/既有人工操作开启），不证明自动路径生效。
- **提权素材核对**：`/data/user/0/com.c11.privilege/files/dfx` 2,238,808 B、SHA-256 `7f8bd4d6…b6967`，与 `assets/dfx` 参考二进制一致。当前车机 `/system/lib64/libleaplogcat.so` 只读拉取为 134,824 B、MD5 `9434248f9ab7c5717a562f6bab7b986d`、SHA-256 `3d8e1526a59a382b449de079e033574d47171cbf36c98526d1a694319d02787d`；与早期样本（MD5 `ba1c5115…`、SHA-256 `390cf923…`）**整库哈希不同（2020 字节/69 段差异）**，但：
  - `syncLog` 符号 vaddr `0xf0a4`（.text vaddr/fileoff 差 0x3000）对应 fileoff **`0xc0a4`**；
  - 该处字节 `f4 4f be a9` = `0xa9be4ff4`，与 `exp.c` 的 `SAVEBUF_HOOK_OFF=0xc0a4` / `SAVEBUF_FIRST=0xa9be4ff4` 一致；
  - `.eh_frame` fileoff 范围 `0x143c0–0x15020`，仍覆盖预定 shellcode 落点 `0x14400`。
  说明**不能只比整库哈希判兼容**；本车当前库的关键 hook 入口与落点布局与源码硬编码吻合，但实际 DF 注入/触发/uid0 验证必须在安全窗口进行，本次未执行。
- **环境/权限只读值**：Android 9（PQ1A.190105.004 / `eng..20260519.084014`，fingerprint `qti/msmnile_gvmq/…:user/test-keys`）、内核 `4.14.156-perf`（2026-05-19）；`ro.debuggable=0`、`ro.secure=1`、`getenforce=Enforcing`；隐私/系统属性中 `WRITE_EXTERNAL_STORAGE`、`READ_EXTERNAL_STORAGE`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`、`INTERNET` 已授予，应用 flags `DEBUGGABLE`（可 `run-as` 读取自身文件用于只读核对，不影响产品权限模型）。
- **只读边界**：全程仅 `getprop/settings get/dumpsys/logcat -d/ls/cat/run-as 读/哈希/拉取`；未安装、未重启、未 DF 注入、未 setprop/settings put/广播/am、未调用 `/api/exec`、`/api/df-run`、`/api/grant`、`/api/car/control`；结束时只读 `strCarVehicleLock=1`（与开始时一致，未动锁/后备箱/哨兵/车控）。证据存本机 `%TEMP%\c11_car_ro\`。

### 4.2 2026-12-19 19:00–19:08 实车上机测试（用户授权：除不动车锁/车门锁/后备箱锁外可测试；已执行并结束）

> 测试包：exp.8 发布前的 code6 测试构建（不是发布资产） **2,795,162 B**、mtime `2026-12-19 19:03:33`、SHA-256 `7b67e2854453c7d2f73d7579ea496c3b3e43fbb06b525924c6b66b8267676173`（仍 versionCode 6/0.1.5，同 debug 签名；`adb install -r` 覆盖 exp.6，原数据保留，旧 exp.6 APK 留在本机可回滚）。2026-12-19 19:04 实测后**测试包仍安装在车机上**，底座前台服务在运行；未发布、未提交。

**与内置 `dfx_pump2` 有关的实测纠偏（重要）**：
- 首次 `force=1` 失败：日志 `DF inject ... transformOk=true native=true err=null out=exit=2 out= err=`，即实车内置 `assets/dfx`（`dfx_pump2`，`7f8bd4d6…`）成功装载 hook 时 **exit=2 且 stdout 为空**（前一日 12-18 多轮 pump 日志同样 `dfx exit=2、out 空`，但之后 pump 命令成功）。旧通用 pump 从不检查该退出码。最初仅接受带 `hook armed/patched` 文本的 exit=2 会误判失败；已按实车行为修正 `dfxOutputIndicatesSuccess()`：**exit=0 或 exit=2（无 fatal 标记）均成功**，当前维护源码重编版打印标记的 exit=2 同样接受。`BootAdbManagerTest` 补 B10/B11 后 **52 项断言、0 失败**。
- 修正后重编（34s）覆盖安装并启动 `MainActivity`（PrivilegeService 前台、8092 监听）。

**手动快速路径 `GET /api/boot-adb?op=run&force=1`（wifiadb 已为 1，强制不走 alreadyOn 短路；不把属性改成 0，保留远程 ADB 生命线）**：
- 客户端 HTTP 转发连接在约 12s 时被重置（本地 `adb forward` 消失，未收到响应体），但车机侧日志与随后重新查询的 `/api/boot-adb?op=status` 确认成功：
  - `last = {"success":true,"enabled":true,"alreadyOn":false,"forced":true,"status":"enabled","wifiadb":"1","adbdState":"running","listening":true,"rounds":1,"injections":1,"triggers":1,"elapsedMs":8803,"message":"enabled via DF fast path; adbd listening"}`；
  - 车机 19:04 日志：`round 1: DF inject=true` → `stop leap_logcat=true` → `leap_logcat ready (7790ms since round start)` → `syncLog -> transact ok=true replySize=4` → `result success=true ... elapsed=8803ms`；`leap_logcat` PID 由 528 变为 6532；
  - `/sdcard/.c/bootadb.out` 写入 **`uid=0(root) gid=0(root) groups=0(root) context=u:r:leapmotor:s0`**：证明 DF→close/open→syncLog→shellcode→root shell 执行 `. /sdcard/.c/run` 全链路在实车成功（真实端到端 **8.803s**：DF 注入约 1.55s、重启 logcat 到就绪约 6.1s、触发/收尾约 1.1s；不是 15–25s 通用 pump，也没有 90s/9s 固定等待）。
  - 因 wifiadb 测试前已为 1，`setprop` 的目标值与现状相同；**尚未隔离验证 `wifiadb 0→1` 的属性跃迁**（见下）。

**开机路径接线 + 真实重启**：
- 先以 `run-as com.c11.privilege am start-foreground-service --user 0 -n …PrivilegeService -a com.c11.privilege.action.BOOT_ADB` 模拟动作：日志 `[PrivilegeSvc] 收到开机快速 ADB 动作` → `[C11BootAdb] result success=true status=already_enabled wifiadb=1 adbd=running listening=true … elapsed=5ms`，状态 `runs=2`。
- 之后执行一次 `adb reboot`（Android 客户机；只读核对锁状态前后不变）：约 51s 后远程 ADB 重新在线，`sys.boot_completed=1`；车机软件日志记录 `19:06:45.019 [C11BootAdbRx] 收到 BOOT_COMPLETED，拉起前台底座并排队开机快速 ADB` → `19:06:45.042 [PrivilegeSvc] 收到开机快速 ADB 动作，启动后台工作线程` → `19:06:45.074 [C11BootAdb] result success=true status=already_enabled … elapsed=4ms` → `19:06:45.137 [PrivWeb] 权限底座 HTTP 已启动，端口 8092`；`dumpsys activity services` 显示 `PrivilegeService` 为前台且 intent 带 `ACTION_BOOT_ADB`；`wifiadb=1`、`adbd running`、`leap_logcat running`。
- **但注意**：本次重启后 `persist.sys.leap.wifiadb` 在 BOOT_COMPLETED 时已经是 1（用户说明其侧另有自动脚本负责开 ADB；因此该次重启后 ADB 可用来自用户侧脚本，不能归因于 BootAdb），所以开机 worker 走的是 `already_enabled` 短路，**开机自动从 0→1 的完整冷启动路径尚未在实车隔离验证**；本次已证实的是：① 手动 force 路径 DF→root→触发完全成功；② 新 `BootAdbReceiver` 在真实开机广播下确实收到、拉起了前台底座、执行了 worker 并记录了结果；③ 重启后底座服务运行、lock/gear/acc 只读值未变。待后续安全窗口用可控方式（如先清零属性并预先准备恢复手段）单独验证自动 0→1。

**状态/清理**：测试前后只读 `strCarVehicleLock=1`、`gear_level=2`、`camera_acc_sts=0` 一致，未发送任何锁/车门/后备箱/哨兵/车控/`Settings.Global` 写/广播/`/api/grant`/`/api/car/control`；测试结束移除端口转发并 `adb disconnect`；测试包与旧 exp.6 备份（`%TEMP%\c11_car_ro\installed_base.apk`）并存，回滚可由负责人决定。ACL 只读基线（observe，仅 observed 记录）与模块版本（dvr/media dev、CarTool 未装）另见工作记忆。

## 5. 未验证 / 风险 / 边界（必读）

1. **已部分上机验证，但仍有明确缺口**：2026-12-19 实车已证实——① `op=run&force=1` 在 wifiadb 已为 1 时完整跑通 DF 注入、close/open `leap_logcat`、syncLog 触发、root 脚本执行（`uid=0/leapmotor`）与 adbd 可连，端到端 8.803s；② 真实重启后 `BootAdbReceiver` 收到 `BOOT_COMPLETED`、拉起前台 `PrivilegeService(ACTION_BOOT_ADB)`、worker 实际执行并落盘 `already_enabled`；③ 新构建底座 HTTP/前端服务正常。**尚未隔离验证**：wifiadb 为 0 时的自动 0→1 冷启动（本次重启后属性仍为 1，worker 走了短路）、`setprop` 由 0 到 1 的属性跃迁、多次冷启动/失败重试路径、车锁/哨兵关闭等其他工况；若实机失败先看 `/api/boot-adb?op=status` 的 `last`、`/sdcard/.c/bootadb.out` 与 `C11CarTool` 日志再调参。
2. **默认开启的安全影响**：`DEFAULT_ENABLED=true` 是为解车友「默认装了就开机 ADB」的阻塞；它会每次开机把 `persist.sys.leap.wifiadb` 置 1 并开启 adbd 5555 监听。若设备在不可信网络或车友不希望暴露 ADB，请先 `op=disable`；是否需要改成默认关闭由项目负责人决定（一行常量 + 文档）。
3. **权限边界/红线**：只写 `/sdcard/.c/c_bootadb.sh`、`/sdcard/.c/run` 和一次 `setprop persist.sys.leap.wifiadb 1`；不写系统分区、不改 SELinux、不动车锁/哨兵/车控/Settings.Global、不重启/关机、不恢复出厂。DF 页缓存写本身是既有实验能力（重启即清），风险与 exp.7 的 pump 相同或更低（无通用任意命令）。
4. **并发**：只防底座进程内与 pump 共用 `EXEC_LOCK`；其它 App 直接写 `/sdcard/.c/run` 仍可能干扰（历史 C11Media 曾覆盖），本版只通过每轮重写 run 缓解，未解决跨进程争用。`leap_link` 自动启动若在 boot 几秒内被注册触发，其 pump 会立即报忙；属预期，不等待、不排队。
5. **未做自动连接**：本版只负责开启 wifiadb/adbd；底座内置 ADB 客户端（`/api/adb-tn?op=connect`）自动连接、`adb_keys` 授权记忆、`/api/grant` 静默闭环仍是后续单独功能；旧 `Sh.autoConnectLocal` 曾带无障碍等待（每次冷启动白等 30s），该等待已随 2026-12-21 N-13 删除，boot 路径仍不应调用 `autoConnectLocal`。远程 PC `adb connect <车机IP>:5555` 仍需此前已授权的密钥可用性由实机确认。
6. **旧 BootOnceReceiver 类保留但未注册**：旧 `c11_fuse` 标记对本次新路径无影响；旧类代码不再执行，后续可清理。**测试包目前仍在车上运行**（2026-12-19 19:04 安装，versionCode 6 同 debug 签名，覆盖 exp.6；未发布、未提交）；旧 exp.6 发布包留作回滚，是否保留测试包/何时回滚由负责人决定。后续任何发布须递增 versionCode 并另行授权，当前工作树仍未 commit/push/tag/Release。

## 6. 证据位置

- 源码：`apps/C11Privilege/app/src/main/java/com/c11/cartool/BootAdbManager.java`、`BootAdbRuntime.java`、`BootAdbReceiver.java`、`PrivilegeService.java`、`ExecChannels.java`、`PrivilegeWebServer.java`、`AndroidManifest.xml`。
- 测试与日志：`%TEMP%\c11_linkopt\tests\BootAdbManagerTest.java`、`%TEMP%\c11_linkopt\logs\final_BootAdbManagerTest.txt`、`assemble_bootadb_force2.log`、`audit_*.txt`（分发增强回归）。
- APK：exp.8 发布资产 `C11Privilege-v0.1.6-exp.8.apk` 2,595,914 B、`8b901f48…ebe5`（在 KB 发布包目录/双平台 Release；车上仍为 code6 测试构建）；**当前 main 未发布 dev APK**（含 F1 `finish()` 修复 + 文档同步，versionCode 仍 7，未发布未上车）：`apps\C11Privilege\app\build\outputs\apk\debug\app-debug.apk` 2,821,490 B、mtime 2026-12-19 20:43:09、SHA-256 `27ca76b444623b3b72334f8813a3a1aac8f09ce21827eee89845b27870f88386`；不要把 dev APK 当 exp.8 发布资产。

### 2026-12-22 车友反馈“老版本开机 ADB 没打开 / 最新版无反馈”核对
- **老版本**：`BootOnceReceiver`（v0.5.1 一次性试验）90s 延迟 + SafetyFuse 熔断，只 `startService` + `openLogServer` 并读 `persist.sys.leap.wifiadb`，不会写属性/触发 syncLog；且 exp.8 起才换成 `BootAdbReceiver` + `BootAdbManager` 快速路径。
- **exp.8**：第一版 BootAdb，但**不含**后来的 F1 修复（`finish()` 不再重采样 `isAdbdListening`）。
- **当前 main / 0.9.0-rc.3 起**：`DEFAULT_ENABLED=true`（`c11_boot_adb.enabled` 默认 true）；`BOOT_COMPLETED` → `BootAdbReceiver` → `startForegroundService(PrivilegeService, ACTION_BOOT_ADB)` → 唯一工作线程 `BootAdbRuntime.runBlocking` → `BootAdbManager`（有界轮次、就绪轮询、DF→open→syncLog→等 wifiadb=1→TCP 5555 可连）；手动 `?op=run` 遇 c11d 运行会 1631 保护（开机路径直接调用运行时，不经过该 HTTP guard）；55/0 离线测试通过。
- **未验收**：G1 冷启动（真机重启后自动开启）尚未在同一现场窗口复测；请让车友确认安装版本为 **0.9.0-rc.3 / v10**，开机后调 `GET /api/boot-adb?op=status` 看 `enabled=true`、`status=enabled/already_enabled`、`wifiadb=1`、`adbdState` 及 `last` 结果；若为 `disabled` 则先 `?op=enable`；若为 `failed` 把 last JSON/日志发回继续定位。不要仅因“最新版暂无反馈”判定没问题。