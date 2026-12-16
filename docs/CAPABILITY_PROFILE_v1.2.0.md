# C11Privilege 能力档案（v1.2.0）

> 2026-12-15 · 2026-12-16 实测更新 · 2023 款零跑 C11（msmnile_gvmq / Android 9 / API 28 / SELinux Enforcing）
> 本文档回答：**「现在这套权限到底能做到什么、做不到什么、怎么用」**
> 实现原理另见 `IMPLEMENTATION_PRINCIPLES.md`

---

## ★ 2026-12-16 实测状态更新（最新，以此为准）

| 项 | 2026-12-16 实测结果 |
|---|---|
| `/api/exec?cmd=id` | ✅ **成功**：`uid=0(root) … context=u:r:leapmotor:s0`，channel=pump，**约 20 秒/次**（实测 19961ms / 20040ms 两次连续成功；曾出现一次失败，**通但不稳**） |
| `/api/state?source=settings` | ✅ 22 项可读（gear_level=3、C11_MUSIC=21 等） |
| `/api/vehicle?get=vin` | ✅ ok |
| `/api/wheel` | ✅ 12 键 + 3 模式（但 handle() 只有 `?test=` 手动触发，**无真实事件源**） |
| `/api/state`（无 source，turn/speed/gear/steering） | ❌ 40s 返回空值。根因：`/dev/c11sub` 的 **TLS 段对齐 8，ARM64 bionic 要求 ≥64**，一执行就被拒。**已修**：assets 换成 `p_align=0x40` 的 c11sub_c_fix（APK 09:40 版），**待上机验证** |
| `/api/state?source=someip` | count=0，SdSubscriber running=true 但 received=0（未收到事件） |
| `/api/grant` | ❌ 走 adb-forced 通道失败（adb available=false）；与当前无 ADB 授权一致 |
| 开机自启 | ⚠️ **熔断 `fused=true`**（reason=abnormal_reboot，12-14 10:04 留下）→ BootOnceReceiver 被拦截，底座**开机不自启**。手动 `am start -n com.c11.privilege/com.c11.cartool.MainActivity` 可拉起（8092 恢复） |
| 主动接口（推送/订阅） | ❌ 仍缺失：无 webhook/SSE/WebSocket/长轮询/事件订阅端点（见 BACKLOG 主动接口章节） |

> 注：2026-12-15 的 /api/exec "一成一败"不稳定 → 12-16 连续两次成功；仍建议调用方按 20-30s 超时设计、失败重试一次。

---

## 0. 一句话总结

**一个装在普通 Android App 里的底座（`com.c11.privilege`，无 root 安装权限、启动后是
`u:r:untrusted_app:s0`），借助一条只写页缓存的 DF 通道临时获得 `u:r:leapmotor:s0` + uid 0
的执行上下文，从而拿到 vsomeip 总线权限、系统 SDK Binder、氛围灯 Binder 等能力。**

| 类别 | 能力 |
|---|---|
| ✅ 可用 | 发 SOME/IP（1004/1005 让位/撤遮罩、任意事件）、氛围灯、车辆信号 22 项、日程 token、命令执行、部分车机系统 SDK |
| ⚠️ 可用但有前提 | 整次调用 ~30 秒（含重建进程）；DF 触发本身 **< 1 秒**；需要保持底座前台存活；**熔断 fused=true 时开机不自启（需手动 am start）** |
| ❌ 不可用 | 关背光（CAN 21400）、常驻进程、转向灯等 Settings.Global 之外的信号（**SOME/IP 订阅收数据：c11sub TLS 对齐已修、待上机验证**）|

---

## 1. 底座基本信息

| 项 | 值 |
|---|---|
| 包名 | `com.c11.privilege` |
| 组件 | `PrivilegeService`（前台服务）+ `PrivilegeWebServer` |
| 端口 | `http://127.0.0.1:8092` |
| 鉴权 | 无拦截，仅审计。当日 token 见 `/api/info` |
| 运行域 | `u:r:untrusted_app:s0`（普通应用域） |
| 存放位置 | 未改系统分区；`/dev` 是 tmpfs，重启清空，底座自动重新部署 |
| APK 资产 | `assets/dfx`（2.2MB，页缓存写载荷）、`assets/pubinit`（48KB，SOME/IP 发布器）、`assets/bridge.dex` 等 |

---

## 2. 能力清单（按实用度）

### 2.1 ★ 仪表让位 / 撤遮罩（SOME/IP，唯一被实测验证的「控制仪表」路径）

**1005 = 撤遮罩（副屏出现全屏画面）**；**1004 = 让位（仪表 UI 停重绘，画面冻帧）**。
实测：2026-12-14 18:46 发 1005=1 后副屏全屏画面出现。

```bash
# 通用接口调用（必须 app=meditation_pub，且先停对应系统应用）
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'
# 恢复
curl '...&event=1005&...&value=0&prestop=com.leapmotor.meditation'
# 1004 让位 / 恢复
curl '...&event=1004&...&value=1&prestop=com.leapmotor.meditation'
```

| 参数 | 值 |
|---|---|
| appName | `meditation_pub` |
| service / instance / group | 36935 / 36936 / 37168 |
| event | 1005（撤遮罩）/ 1004（让位）|
| value | `"1"` / `"0"` |

**关键点（实测得出的坑）：**

- **必须用 `meditation_pub` 身份 offer** —— 接收方 `lp_habGw`（HAB 网关）只订阅这个 appName offer 的 0x9047/0x9048。
  用 `car_main_pub` 之类的 appName，vsomeip 是注册成功了，但 **没有订阅者** → 无效果。
- **必须 `prestop=com.leapmotor.meditation`** —— 系统场景应用在跑时会占着 `meditation_pub` 的 vsomeip 注册。
- 返回 `notified:true` = 走完了 init → add_group → add_event → start → notify。
- 成功日志（logcat）：`REGISTER EVENT(...): [9047.9048.03ed:is_provider=1]` → `OFFER(...): [9047.9048:0.0] (true)` →
  `SUBSCRIBE ACK(...): [9047.9048.9130.ffff]`。

> ❌ 做不到的：**关背光（21400）**。它是 QNX 侧 CAN2 帧（`switch` 进程处理），
> 且 Android 侧 offer 36931 会被 vsomeip 拒绝（被 `lp_habGw` 占着，见 §4）。
> 所以「让位」可以做，「真正让 Android 画面可见」需要 CAN 通道，目前未打通。

### 2.2 氛围灯（100% 成功，肉眼可见）

```bash
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'   # 红
curl '.../api/state?light=0,255,0'                     # 绿
curl '.../api/state?light=0,0,0'                       # 关
# → {"success":true,"ok":true,"status":118}
```
服务端日志确认：`leap_light_api: write_msg ret 0`

接口：`leap_light_service` / `com.leapmotor.light.ILeapLight` / `code=1 setRgb(int len=16, int[16])`
（4 个灯区 × RGBA）。**不需要提权**：`untrusted_app` 的本应用直接 Binder 调用即可。

### 2.3 车辆信号（22 项，零权限）

```bash
curl 'http://127.0.0.1:8092/api/state?source=settings'
curl 'http://127.0.0.1:8092/api/state?source=settings&what=gear_level'
```

**可读（实测 count=22）：** 档位 `gear_level`、红绿灯 `redlight_state`/`redlight_remaining_second`、
超速 `camera_overspeed`、故障 `C11CarFault`/`C11AdasCarFault`/`C11NapTireFault`、
换电 `Car_batteryChangeStatus`、慢充锁 `strCarSlowChargeLockSts`、座椅 4 项、
音乐/导航/蓝牙/电话/告警/音量/麦克风/语音/屏幕模式（`C11_MUSIC`/`C11_NAVI`/`C11_BT`/`C11_CALL`/
`C11_ALARM`/`C11_VOLUME_CONTROL`/`C11_MIC_STATE`/`C11_SPEECH`/`C11_AutoSREENMODE`）。

**原理：** 零跑的 system_app 会把 SOME/IP 收到的数据写进 `Settings.Global`，所有 App 都能读。

### 2.4 车机系统 SDK（SystemSdkBridge，Binder 直调）

`system_sdk_service` / `com.leapmotor.systemsdk.ISystemSDK`；`/api/vehicle?get=` `set=`：

| tx | 作用 | 状态 |
|---|---|---|
| 1 | `getVinCode()` 读 VIN | 可 |
| 11 | `getCarModel()` 车型 | 可 |
| 13/15 | `getLocation()` / `getAddress()` 读位置地址 | 可 |
| 12/14 | `setLocation()` / `setAddress()` 写位置/地址 | 可（实测有回显）|
| 2/3/4 | KTV 播放 开/关/是否在播 | 接口在，未重点验证 |
| 5/6/7 | 日志服务 开/关/是否启用 | 用来触发 DF（见原理文档）|
| 10/16 | 音频配置 / 硬件音频配置 | 可读 |
| 8/9 | 车辆状态回调 注册/注销 | 接口在 |
| 17 | VMOS 白名单 | 可读 |

### 2.5 命令执行（leapmotor 域）

```bash
curl 'http://127.0.0.1:8092/api/exec?cmd=<urlencoded shell cmd>'
# → {"success":true,"exit":0,"out":"...","durationMs":19807,"channel":"pump"}
```
在 **leapmotor 域 uid 0** 里执行 shell 命令。单次约 15-30 秒：**DF 触发到 shellcode 执行 < 1 秒**（syncLog hook），
其余时间是命令泵的 close→open→trigger 进程重建流程（约 30 秒，见 `IMPLEMENTATION_PRINCIPLES.md` §1.5）。
用于：读 `/vendor`、`/data` 等普通 App 读不到的文件；复制二进制到 `/dev`（tmpfs，可执行）；
调用 `/system/bin/*` 等。

### 2.6 其它辅助 API

| 端点 | 说明 |
|---|---|
| `/api/info` | 底座状态 + 当日 token + 通道 |
| `/api/state`（无 source）| `VehicleState`：turn/speed/gear/steering（走 SomeIpSampler；**2026-12-15 未再验证**）|
| `/api/wheel` | 方向盘按键映射（set_key / set_mode / test）|
| `/api/record` | 录像水位/裁剪/清理（配合 C11Dvr）|
| `/api/fuse` | 安全熔断 status/reset |
| `/api/adb-tn` | 内置 ADB 通道（connect/disconnect/exec）|
| `/api/logserver?op=open\|close` | 启停 leapmotor 域宿主进程（DF 触发前置）|
| `/api/df-run` / `/api/df-probe` | 打 DF 页缓存 hook / 探测状态 |
| `/api/leap-bridge?sync=system_log_service` | 触发 leapmotor 域 shellcode 执行 |
| `/api/grant` | 授权相关 |

### 2.7 当日 Token（确定性）

```
seed = "c11suite|" + yyyyMMdd
h    = FNV-1a 64(seed)
h2   = sha256(seed)[0:8] 小端
token = "c11" + hex(h ^ h2)[2:14]

20261214 → c115C3D90B6EC1D
20261215 → c110AD695173CF6
```

---

## 3. 能力边界（**实测**做不到的）

| 做不到 | 原因 |
|---|---|
| **关背光（CAN 21400）** | QNX 侧 CAN2 帧，Android 无 can 接口/socketcan 库；36931 的 offer 被 lp_habGw 占着 |
| **SOME/IP 订阅收数据** | 历史：`leapfinal` 能 init/subscribe，但进程约 1 秒被清掉。**2026-12-16：c11sub TLS 对齐已修（APK 09:40），待上机验证 `/api/state?what=`** |
| **常驻进程** | 命令泵单次 ~30 秒；setsid / 双 fork / ppid=1 / execve 替换曾全试过，1 秒被清 |
| **转向灯 9106/9107 等** | 不在 Settings.Global 里；要 SOME/IP 订阅才能拿到（c11sub 对齐已修，待上机）|
| **改系统分区 / 关 SELinux** | 红线，不做 |
| **开机自启执行 DF** | 不做（且当前熔断 fused=true，开机不自启） |
| **主动推送/事件订阅接口** | 未实现（无 SSE/WebSocket/webhook/长轮询；`/api/wheel` 无真实事件源）|

### 已验证的「看起来能行、实际不行」

- 用 `car_main_pub` 等别的 appName offer 36935/36936 → 注册成功但**无订阅者**
- 用视频应用身份 `iqiyi_pub`（app id 0x9022）发 9031/9031 的 1004 → offer 成功，**无订阅者**（相关 App 本车未装）
- 用 `hab_icu_pub` 发 36931/36932 的 21400 → **vsomeip 拒绝 offer**（被 lp_habGw 占用，`was rejected as application: 010a is still alive`）
- 第三方 APK 的 `SENT OK` 是假成功（`State is not registered,this notify is failed`），它跑在 untrusted_app 域连不上 vsomeip

---

## 4. 用途建议（给上层应用）

| 想做 | 用什么 |
|---|---|
| 全屏/悬浮 UI | 直接 App 层做；仪表让位用 1004/1005 |
| 氛围灯 | `/api/state?light=` |
| 车辆状态卡片 | `/api/state?source=settings`（22 项）|
| 读 VIN/位置 | `/api/vehicle?get=vin` / `location` |
| 下拉/方控音量 | `/api/wheel` |
| 录像 | C11Dvr + `/api/record` |
| 让位 | `/api/someip?native=1&app=meditation_pub&event=1004&...` |
| 撤遮罩 | `/api/someip?...event=1005&...` |

---

## 5. 安全约束与红线

- DF hook 只写**页缓存**（`libleaplogcat.so` 偏移 49316），**不改物理文件**，重启即恢复
- SELinux 保持 **Enforcing**
- 不改 `/system`、`/vendor`；不改 init.rc / sepolicy
- 不做开机自启执行 DF（除非多次确认）
- `/dev` 是 tmpfs，不持久；二进制需从 `/sdcard/.c/` cp 过去并 chmod 755
- 整次 SOME/IP 发送约 30 秒（close→hook→open→trigger 全流程）；**DF 触发本身 < 1 秒**

---

## 6. 快速上手

```bash
curl 'http://127.0.0.1:8092/api/info'                     # 1. 看底座在不在 + token
curl 'http://127.0.0.1:8092/api/state?source=settings'    # 2. 读车辆信号
curl 'http://127.0.0.1:8092/api/state?light=255,0,0'      # 3. 氛围灯
curl 'http://127.0.0.1:8092/api/someip?native=1&app=meditation_pub&event=1005&service=36935&instance=36936&group=37168&value=1&prestop=com.leapmotor.meditation'   # 4. 撤遮罩
```

---

## 7. 相关文档

- `IMPLEMENTATION_PRINCIPLES.md` —— 实现原理（权限从哪来、DF 怎么工作、SOME/IP 为什么能发）
- `MASK_1004_1005_SEMANTICS.md` —— 1004/1005/21400 的反汇编级语义与实测记录
- `SPEC-PRIVILEGE.md` —— 权限底座规范与通道模型
- `SOMEIP_SIGNALS.md` / `SOMEIP_DATA_FORMAT.md` —— 已知信号表与数据格式
- `ARCHITECTURE.md` —— 四应用职责边界
