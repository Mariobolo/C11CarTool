# 如何使用 C11Privilege 接口完成信息获取与动作执行（2026-12-21）

> 定位：**底座只做权限 + 底层通用通道**；信号/车控功能由 App 自己按字典与实车语义组装，底座不逐车型/逐功能写死适配。
> 鉴权：敏感/写入/执行/车控接口均强制当前每日 token（`?t=<token>` 或 `X-C11-Token` 头）；token 从 `GET /api/info` 的 `auth.token` 获取。请求必须走本机回环地址（Host/Origin 校验），不要把 8092 暴露到外网，不要把 token 写入公开日志。
> 当前状态：通用底层通道已于 2026-12-21 按负责人决定恢复（`/api/someip`、`/api/leap-bridge`、`/api/state?light`、`/api/vehicle set/op`、`/api/wheel` 通用动作）；**固定车控与通用写通道已内置串行队列 + 250ms 同签名防抖**（2026-12-22）：同一时刻只有一个写入执行，成功后 250ms 内重复请求返回 `"debounced":true` 缓存；只读/采样不占写锁。仍请勿高频并发写。

---

## 1. 一分钟上手

```bash
# 1) 取当前 token 与通道可用性
curl 'http://127.0.0.1:8092/api/info'

# 2) 只读：当前动态快照 / Settings 22 项 / live 诊断
curl 'http://127.0.0.1:8092/api/state'
curl 'http://127.0.0.1:8092/api/state?source=settings'
curl 'http://127.0.0.1:8092/api/state?source=live'

# 3) 通用底层 SOME/IP：先自描述（不带参数）再采样/发布
curl 'http://127.0.0.1:8092/api/someip?t=<token>'
curl 'http://127.0.0.1:8092/api/someip?t=<token>&s_svc=36931&s_inst=36932&s_group=17424&s_event=1110&seconds=8'
curl 'http://127.0.0.1:8092/api/someip?t=<token>&service=36913&event=1005&value=1'

# 4) 只读订阅（ActiveLink）：注册 → SSE → 续租 → 注销
#   见 docs/reference/ACTIVELINK_V1.md
```

---

## 2. 信息获取（读）

### 2.1 快照与状态
| 接口 | 用途 | 说明 |
|---|---|---|
| `GET /api/info` | 能力发现 | pid、端口、today token、channels 可用性、endpoints 清单 |
| `GET /api/state` | 核心动态量 | `turn/speed/gear/locked/steeringAngle`（+ `steeringTorque` 暂无来源返回 null，`raw` 仅已订阅值）；优先 `leap_link` 实时快照，休眠/缺字段不编造 |
| `GET /api/state?source=settings` | Settings 22 项 | 无权限依赖，可作快速/兜底读取 |
| `GET /api/state?source=live` | 诊断快照 | `daemonActive/signals/telemetry/fieldAgeMs`，不触发采样 |
| `GET /api/state?source=someip` | 旧 SD 缓存 | 只读缓存；通用实时订阅优先用 `/api/someip` 或 ActiveLink |
| `GET /api/vehicle?get=...` | 静态/配置读取 | `vin/model/location/address/audio/hwaudio/vmoslist/logenable/ktvplaying` 共 9 项 |
| `GET /api/wheel` | 方控状态/映射 | 模式、12 键映射；真实按键语义待标定 |
| `GET /api/record` | 录像状态（只读） | 用量/片段查询；写动作需 token |

### 2.2 通用 SOME/IP 订阅/采样（所有底层信号）
`/api/someip` 是通用底层总线入口，不带参数会返回自描述与已知服务/事件列表、字典位置（`docs/CAN_SIGNALS.json`、`docs/reference/SOMEIP_SERVICES.json`、`SOMEIP_SIGNALS_351.*`）。

- **预估采样**：`?collect=8`（核心 CAN）、`?wheel=10`（方向盘键）、`?raw=1&collect=8`（原始文本）、`?face=... / ?nap=...` 等预置；不保证覆盖全部 351 条。
- **通用自定义采样**：`?s_svc=<service>&s_inst=<instance>&s_group=<group>&s_event=<event>&seconds=<n>`；可抓任意单个事件。
- **常驻订阅（累积、非快照）**：
  - `?daemon=start&preset=media|wheel|nap|face|remote|icu|gps|voice|can`
  - `?daemon=start&preset=custom&args=-s 36931 -i 36932 -g 17424 -e 1110`
  - `?daemon=status` / `?daemon=stop`
  - `?daemon=snapshot&lines=500`（每事件最后值）/ `?daemon=tail&lines=30`（原始尾部）
  - `?engine=1`（强制 app_process）/ `?engine=2`（强制原生）
- **已知服务 ID（节选，详见自描述/字典）**：CAN `36931/36932/17424`、WHEEL `4353/20737/18176`、FACE `4354/20738/18178`、NAP `4357/32768/36864`、CHARGE `4145/20529/17664`、CARCTRL `28673/28674/28928`、ICU `4161/20545/17920`、REMOTE `4209/20593/16497`、AG35 `4195/20579/16481`。
- **要点**：351 条是字典/释义，不等于任意时刻都能收到；ECU 休眠时周期量不发。未在字典确认的 service/event 不要猜；用 `SOMEIP_SIGNALS_351.*` 与实车抓取标定。

### 2.3 ActiveLink 实时订阅（一对多推送）
面向多 App 的低延迟只读数据面：
1. `POST /api/link/register`（JSON：`token/appId/subscriptions`；先不带 clientId）→ 返回 `clientId/sessionToken/leaseTtlMs=60000/renewAfterMs=15000/streamUrl`；
2. `GET streamUrl`（SSE）→ `hello`、`event`（`signal.*`）、`telemetry`（`telemetry.vehicle`）、`invoke`、`lease_expiring`；
3. 每 15s 用同一 `POST /api/link/register` 带 `clientId/sessionToken` 续租（不中断流）；
4. `POST /api/link/unregister` 退出；断线 5s 内带 `lastSeq` 重连可续传。
- 订阅 topic：`signal.<name>`（精确/`prefix.*`/`*`）、`telemetry.vehicle`（`mode:continuous`, `rateHz`, `fields`）。
- 多客户端一对多扇出已验证（2 客户端同时收 hello+telemetry、无 drop/overflow）；当前实时可供的 topic 受总线事件与归一化覆盖限制，完整清单见 `ACTIVELINK_V1.md` / `VehicleSignalNormalizer.java`。

---

## 3. 动作执行（写/控制）

> 通用通道具备真实车辆影响；只在驻车/授权车辆上由可信 App 调用，**勿在行车中执行写操作**。所有写请求需 token；底座会记 ACL/审计。多 App 并发写由底座统一公平锁串行（与 `/api/car/control` 共用同一把锁），同签名成功后 250ms 内重复调用命中防抖缓存。

### 3.1 通用 SOME/IP 发布
- **原生发布（需 pump，约 20s）**：
  `/api/someip?t=<token>&native=1&service=<svc>&event=<evt>&instance=<inst>&group=<grp>&app=<appName>&value=<val>[&prestop=com.pkg]`
  使用 `leap_someip_pub` 注册并 notify；返回含 `notified/registered/log`。`prestop` 可先 force-stop 占用 appName 的包（通用预处理）。
  - **延迟说明（2026-12-22 车友反馈 1004/1005 约 15s）**：native=1 通过底座特权 `Sh.run` 执行 `pubinit`：无 c11d 时走 pump（DF 注入 + logserver 重启 + sync，约 15–25s 后才真正 notify，动作本身 <1s）；有 c11d 优先走 c11d（毫秒级）。`0.9.0-rc.3` 起 native 发布在 c11d 不在时也会后台触发 `C11dBootstrap`，首次仍 pump，后续自动加速；若车友用的是普通发布 `?service=&event=&value=`（无 native=1），则走直发 UDP（`SomeIpPublisher`），正常应 <1s，若也 15s 请提供完整 URL/版本排查。
- **普通发布**：
  `/api/someip?t=<token>&service=<svc>&event=<evt>&value=<val>[&count=1..50][&targets=ip:port,...]`
  返回 `success/sentCount`；`value` 支持普通字符串或 `hex:0A0B`。
- **发什么由调用方决定**；底座不内置业务语义。先在非行车/台架确认 service/event/value 编码与影响。

### 3.2 氛围灯（Binder）
`GET /api/state?t=<token>&light=r,g,b[,a]`（0–255；a 省略=0），经 `leap_light_service` 写入；`0,0,0` 关闭。

### 3.3 车辆 SDK 配置/系统操作（`/api/vehicle`）
- 写：`?t=<token>&set=location&value=<...>`、`?set=address&value=<...>`
- 操作：`?op=logopen|logclose|ktvopen|ktvclose`
- 读：`?get=...`（9 项）。底层走 `system_sdk_service`；可用性以返回为准。

### 3.4 跨域 Binder（`/api/leap-bridge`）
- 触发日志存盘：`?t=<token>&sync=<serviceName>`（pump 内部用 `system_log_service`）。
- 通用 transact：`?t=<token>&svc=<name>&desc=<descriptor>&code=<int>[&args=i1,i2,...]`（args 逗号分隔整数）。
- 不带参数返回相关服务列表。**任意 Binder 调用风险高，仅在明确目标与编码后使用。**

### 3.5 方控动作映射（`/api/wheel`）
- 模式：`?t=<token>&mode=pass|forward|custom[&target=pkg]`
- 映射：`?t=<token>&key=<eventId>&action=<action>`，支持：
  - `launch:<package>`（唤起 App）
  - `media:<key>`（play/pause/playpause/next/prev/stop）
  - `publish:<service>,<event>,<value>`（SOME/IP，约 3 次）
  - `exec:<command>`（底座通用命令通道，约 20s）
- 模拟：`?test=<evt>`；清空：`?clear=1`。真实 WHEEL/CAN 按键语义/去重待标定。

### 3.6 固定车控原语（`/api/car/*`）
- `GET /api/car/catalog?t=<token>`：6 条固定 Settings.Global 目录。
- `GET /api/car/control?t=<token>&cmd=...`：4 条 comfort 可写（`ac.power`、`ac.fan`、`ac.temperature`、`ac.circulation`），2 条 restricted 仅登记返回 1203（`ac.defrost`、`mirror.heat`）。
- 仍 `legacy-source` 未物理标定；`verified` 仅回读一致。
- 通用车控由调用方用 3.1–3.5 的底层通道组合实现；固定原语是受控便捷层，不是能力上限。

### 3.7 通用命令执行（`/api/exec`，pump）
`GET /api/exec?t=<token>&cmd=<命令>[&timeout=ms][&adb=1]`：
- 默认 pump（DF + leapmotor uid=0），约 15–25s/次；进程内串行，第二条立即 `channel_busy` 不降级；`ok/success/exit` 严格反映结果，超时/失败带 `incomplete/channelFailed/failReason`。
- 适合车友/用户程序的低频任意命令（部署、调试、shell/toybox、读写 `/sdcard` 等）；命令文本写入 `/sdcard/.c/c_<id>.sh`，输出 `out_<id>.txt`。
- **不是实时车控总线**：高频/并行控制请等待常驻特权执行服务（规划）；pump 自身仍串行、忙即拒绝。

### 3.8 授权/ADB 辅助
`/api/grant?t=<token>&pkg=&what=nl,overlay,secure`（需已连真实 ADB，优先 adb-tn）与 `/api/adb-tn?t=<token>&op=status|connect|disconnect|exec=...`；用于给上层 App 授权/调试，不用于全车控。

---

## 4. 全车信号 / 全车控怎么用底座（不逐功能适配）

1. **信息面**：用 `/api/someip`（采样/常驻/daemon snapshot/tail）或 ActiveLink 订阅底层事件 → 用 `SOMEIP_SIGNALS_351.json`、`CAN_SIGNALS.json` 把原始 service/event → 信号 ID → 中文/业务含义；App 自己维护语义与 UI。
2. **动作面**：用 `/api/someip` 发布（普通/原生）、`/api/state?light`、`/api/vehicle set/op`、`/api/leap-bridge`、`/api/wheel` 动作或固定 `/api/car/control` 组装具体功能；底座不写死“某功能 = 哪几个请求”。
3. **文档即协议**：新功能只需新增 App 侧映射（用哪条总线、什么 service/event、什么 value），无需改底座；底座只在需要新底层通道时扩展。

## 5. 风险与注意事项
- 通用底层写通道可真实改变车辆状态；**仅在驻车/授权车辆、可信 App 下使用**；行车中只读。
- 351 字典/已知服务不是“全部可写/随时可读”的保证；ECU 休眠周期量可能不发；未确认的 service/event/value 不要盲试。
- 固定车控与通用写通道已内置统一串行队列 + 250ms 同签名防抖；但跨不同执行器的高频自动化仍应限频，且 `/api/someip` native/pump 路径单次约 20s，不适合实时控制。
- token 是共享入口凭证，不是强身份隔离；不要把 token/日志/车辆敏感数据外泄。
- 运行底座必须带 `assets/dfx`（闭源二进制不属 MITNC 授权）；缺失时 pump/原生发布/exec 不可用。

## 6. 相关文档
- [PROTOCOL.md](PROTOCOL.md)（端点完整协议与返回码）
- [ACTIVELINK_V1.md](ACTIVELINK_V1.md)（注册/SSE/续约/重放）
- [SOMEIP_SIGNALS.md](SOMEIP_SIGNALS.md)、`SOMEIP_SIGNALS_351.json/.csv`、`CAN_SIGNALS.json`、`SOMEIP_SERVICES.json`
- [CAR_CONTROL.md](CAR_CONTROL.md)（6 条固定车控契约）
- [GRANT.md](GRANT.md)、[ACL.md](ACL.md)
- `shared/capabilities/c11_capabilities.json`（能力清单单一来源）

---

## 7. 2026-12-22 更新（实车标定/排队防抖）

- **固定车控 `/api/car/control` 已内置串行队列 + 防抖**：同一时刻只执行一个控制写入（公平锁排队）；同一命令+参数（忽略 token/client、参数顺序）成功后 250ms 内重复调用直接返回缓存结果，并带 `"debounced":true`，不再次写 Settings/回读。并发不同命令依次排队，不再竞争同一执行器。实现见 `CarControlManager`，离线测试 `CarControlQueueTest`（12 项）。
- **`signal.wheel.key` 实车标定后的值名修正**（raw/evt 字段仍保留，兼容旧 raw 解析）：
  - `evt=4112`：`raw=31` → `prev`（上一首）、`raw=32` → `next`（下一首）、`raw=30` 释放沿用最近按键名（原 `music` 为错名）；
  - `evt=4118` → `wheel_press`（音量滚轮按下=暂停/播放；原 `mute` 为错名）；
  - `evt=4120` → `low_speed_warning`（低速警示音/行人警示音；原 `unlock` 为错名）。
  - 其它：`volume_wheel(4105)` raw31=上转/32=下转/30=释放；`speech(4114)` raw31=短按/33=双击；`custom(4115)` raw31=单击(车锁)/33=双击(除霜)；`view_360(4131)` raw31→30。
  - 实车确认不存在的物理键：独立音乐/独立解锁/自动泊车4116/后视镜4128/静音精简4129/息屏4130。详见 [方控按键标定_20261222.md](../../../00_知识库/补充资料/方控按键标定_20261222.md)（知识库文档，不在 git docs 内）。
- **原始 `/api/someip` 参数解析修复**：`param()` 改为键必须位于 `?`/`&` 后，`s_event=` 不再被 `event=` 误匹配；自描述分支纳入 `daemon/s_svc/s_event`。巡航四键（前车距±/巡航速度±）在 60s SWB 29100–29113 原始采样中 `count=0`（当时未开巡航/未行驶），待后续安全行驶开启巡航时再测。
- **通用写通道也已统一串行/防抖（2026-12-22）**：`/api/someip` 发布/native、`/api/state?light`、`/api/vehicle set/op`、`/api/leap-bridge` sync/tx、`/api/wheel` 动作与 `/api/car/control` 共用同一把公平串行锁；同签名成功后 250ms 内重复调用返回 `"debounced":true` 缓存；只读/自描述/采样不占写锁。实现：`PrivilegeWebServer.genericWrite()` + `CarControlManager.writeLock()`。
---

## 8. c11d 常驻执行通道接入（2026-12-22 P2 预接入，未部署验证）
- 新增纯 Java 客户端 `C11dClient`（`ping/status/exec`，token、超时、输出截断/错误映射）与离线假 server 测试 `C11dClientTest`（9 项通过；离线 JVM 共 14 组）。
- 新增 `C11dChannel implements ExecChannel`：探活 `/sdcard/.c/c11d.token` + `ping 127.0.0.1:45110`（缓存 1.5s）；可用时优先毫秒级执行，不可用/通道异常（io/unauthorized/queue_full/缺 token）自动回退到 pump；命令本身 exit!=0 或超时不降级（避免重复执行）。
- `ExecChannels.ORDER` 调整为：`c11d → pump → bridge → adb → local`；c11d 未拉起时 `available=false`，行为与原 pump 路径一致；`/api/info` 的 channels 将多出 `c11d:false`。
- c11d 二进制/部署/首次拉起/P1 实车验证尚未完成（见知识库设计草案 §6）；本轮仅离线代码+假 server 协议测试。
---

## 9. 同源 H5 调试台与 CarTool 入口（2026-12-22）
- 底座 `GET http://127.0.0.1:8092/debug`（仅回环；免 token，页面自动从 `/api/info` 取当前每日 token）→ `assets/debug.html` 自包含 H5 调试台：
  - 显示底座 pid/连接状态/channels（含 c11d 可用性）；
  - 只读快捷按钮：state live/settings、vehicle、car/catalog、wheel、ActiveLink status、feed status、ACL status；
  - **API 调试控制台**：输入任意 GET 路径发送，自动附加 `t=`（已有 t= 不重复）；响应格式化展示；
  - **通用命令执行**：通过底座 `/api/exec` 执行（c11d 可用时优先、否则 pump），显示完整 JSON 返回；页面提示驻车/安全环境使用。
- C11CarTool 新增“**打开 H5 调试台（WebView · 底座 /debug）**”按钮 → `DebugWebActivity` 加载 `http://127.0.0.1:8092/debug`；仍只有 INTERNET/ACCESS_NETWORK_STATE 权限，不含 root/DF/ADB/本地车控代码；测试脚本仍留在 PC/CI，不塞进 CarTool Java。
- 注意：`/debug` 页面含调用 `/api/exec` 的输入框，属于调试入口；仅在可信本机环境使用，不要把 8092 暴露到外网；生产演示可隐藏/限制 exec 卡片。
- 构建：C11Privilege APK 2,628,209 B / `B46E2FB20053F97A1F3E4DE5DEF65788E68770C4F648312BF8B9D2F2B053D13D`；C11CarTool APK 63,487 B / `721EED70B4DDB209DD246FE4CD9604DA84C7BC877DEBE71636D6AF8ADDBBB77F`（均未装车）。
### 2026-12-22 实车验证记录
- 底座新 APK 已远程装车：pid 5097，`/api/info` channels=`c11d:False, pump:True, bridge:False, adb:False, local:True`；`GET /debug` 返回 **HTTP 200 / Content-Type text/html / 7,586 字符**，含标题与“API 调试控制台”。
- CarTool 新 APK（47,143 B / `29E232A1…`，含 DebugWebActivity/URL）在车机上安装失败：`Failure [-116: Instant app package has to be legal]`。已排查：Manifest/badging 正常、v2 签名有效、无旧包残留；改 applicationId（com.c11.cartool2）、补 v1+v2（apksigner）、纯 v1（jarsigner）、给 launcher 补 label、`pm install -r -t/-d/-g` 均仍 -116；车机无 cartool 配置/残留 → 判断为该车机 OEM PackageManager 对新包 sideload 的限制（base 可装是因为已有包升级）。需要车机侧允许安装未知来源/白名单或换安装方式；临时推送的 `/data/local/tmp/cartool_*.apk` 已清理。
### 2026-12-22 10:50 实车安装/WebView 验证成功
- 车机安装新包报 -116 时，正确方式不是 `pm install --install-reason 64`（Android 9 pm 不认该选项），而是项目已有 `02_核心研究\c11_root_forensics\tools\c11_install_bypass\shellinstall.dex`：把 shellinstall.dex + APK 推到 `/data/local/tmp`，执行 `CLASSPATH=/data/local/tmp/shellinstall.dex app_process /system ShellInstall /data/local/tmp/c11_payload.apk com.c11.cartool`（SessionParams.setInstallReason(0x40) + REPLACE_EXISTING）→ `session=... committed RESULT:OK`。`install_bypass.ps1` 会因把 adb push 的 stderr 进度误判“failed/error”而中止，可手动执行上述流程（或后续修脚本判断）。
- CarTool 安装成功：`com.c11.cartool` v62/0.4.0-ref1，pid 6415；启动 MainActivity，uiautomator 定位“打开 H5 调试台”按钮并点击 → WebView 加载 `http://127.0.0.1:8092/debug`，页面显示标题 `C11Privilege · 调试台`、`在线`、`pid 5097`、`channels c11d:false,pump:true,bridge:false,adb:false,local:true`、token、`API 调试控制台`、`/api/exec` 卡片 → H5 同源 JS fetch `/api/info` 在 WebView 内工作正常。
- 临时 `/data/local/tmp/ui_*.xml`、`c11_payload.apk`、`shellinstall.dex`、`cartool.apk` 已清理；车上保留已安装的 com.c11.cartool。
### 2026-12-22 11:00 c11d P1/P2 实车验证通过（原型）
- c11d 原型已部署/运行（pid7415 `u:r:leapmotor:s0 root`），`leap_logcat` pid7365 仍 running；底座 `/api/info` channels=`c11d:True,pump:True,...`。
- 协议测试 10/10：错 token 拒绝、ping、status、exec id（`uid=0 context=u:r:leapmotor:s0`）、echo、exit7、timeout→124（实测1169ms）、maxOutput=256 截断、并行2×sleep1 1.37s；`/api/exec` 自动走 c11d：id/echo 约 0.45s（channel=c11d），exit7 0.48s。详见设计草案 §8。
- 部署关键：pump 读不到 `/data/local/tmp`，须放 `/sdcard/.c/` 再 pump cp 到 `/dev/c11d`；token 文件 `/sdcard/.c/c11d.token`。未验证/注意：`/api/logserver` close/open/BootAdb 尚未做 c11d 互斥保护，可能杀 c11d；本原型当前保留运行，重启后需重新部署（底座会自动回退 pump）。
### 2026-12-22 11:10 c11d 互斥保护实装并实车验证
- c11d 可用时：`/api/logserver` 的 close/open/cycle 返回 code 1630 被阻止；`/api/boot-adb?op=run` 返回 code 1631 被阻止；`status/enable/disable` 不受影响；防止 pump/logserver 重启杀 c11d。`C11dChannel` 通道失败时会失效探活缓存，允许回退 pump。
- 新底座 APK 2,628,649 B / `9CE0CDA1226B37FDF3ECC59025F6CDB82FBE3F52DA9F28BB50A06B52C851CE02` 已装车（pid 8005）；升级后 c11d 仍存活（pid 7415 `u:r:leapmotor:s0 root`，leap_logcat pid7365 running）；`/api/exec id` 仍返回 channel=c11d。
### 2026-12-22 11:47 c11d 自动部署/拉起恢复实测通过
- 底座 assets 内置 `c11d`（24,832 B / sha256 `6533C14C…`）；新增 `C11dBootstrap`：c11d 不可用时后台解压 `/sdcard/.c/c11d.bin`、生成/读取 token、一次 pump 部署 `/dev/c11d` 并 exec、轮询探活（有界重试）；`/api/exec` 在 c11d 不可用时触发异步 bootstrap（当前请求仍走 pump）。
- 新底座 APK 2,646,557 B / `B737AF3C9CEFCB828578CC908749F9D997429ECEA6D4F353E712EBED53FDE533` 已装车（pid10122）。
- 实测：kill c11d(7415) → init 重启 leap_logcat(10227)，channels 自动回退 c11d:False,pump:True；`/api/exec echo` 走 pump 20.0s 成功并触发 bootstrap；约 20s 后 `c11d:True`；再 `/api/exec id` 0.4s channel=c11d。恢复后 c11d 新 pid10661、leap_logcat 新 pid10625；`/api/logserver?op=close` 仍 1630 阻止。重启/丢失场景自动恢复闭环打通。

### 6.1 未映射事件 raw 透传（2026-12-22）
- 除语义 `signal.*`/`telemetry.vehicle`（约 50 项已知映射）外，**351 个 CAN 事件 + WHEEL 12 键全部通过 ActiveLink `raw.someip.<evt>` 透传**（订阅 `raw.*` / `raw.someip.*` / 精确 topic；`value`=payload hex，`extra` 带 evt/len/data/bus/service/instance/group/u32/i32/double 解码提示）；详见 `ACTIVELINK_V1.md` §9。
- `/api/state?source=raw` 可拉取全部 raw 最新值快照；raw 不进语义快照/重放/callback。