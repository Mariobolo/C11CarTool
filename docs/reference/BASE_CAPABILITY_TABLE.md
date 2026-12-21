# C11Privilege 底座能力清单（车友分享版）

> **⚠️ 2026-12-21 状态说明（阅读本文前必看）**：本文是 **2026-12-18 的能力快照**，保留历史口径。2026-12-20 审计整改曾临时**下线/收敛**部分通用写入口；**2026-12-21 负责人决定已恢复通用底层写通道**：`/api/someip`（发布/采样/常驻/native）、`/api/state?light=`、`/api/vehicle?set=/op=`、`/api/leap-bridge` 任意 `svc/desc/code/args`、`/api/wheel` 通用动作（含 `publish:`/`exec:`）；均强制 token + ACL + 审计，Host/Origin 回环校验保留；`a11y` 无障碍自授权仍不存在（N-13 已删除）。通用通道使用方式以 [SIGNALS_AND_CAR_CONTROL_USAGE.md](SIGNALS_AND_CAR_CONTROL_USAGE.md) 与共享清单为准。
> **现行能力清单**以 [`shared/capabilities/c11_capabilities.json`](../../shared/capabilities/c11_capabilities.json) 为单一事实来源（底座前端 `MainActivity` 读取同一文件渲染）；信号/车控使用总览见 [SIGNALS_AND_CAR_CONTROL_USAGE.md](SIGNALS_AND_CAR_CONTROL_USAGE.md)，协议细节见 [PROTOCOL.md](PROTOCOL.md)。本文与现行清单冲突处，**以清单/PROTOCOL 为准**。

> 日期：2026-12-18　｜　版本口径：C11Privilege `v0.1.5-exp.6` 实验版（固定车控受控原语 + ACL v0/token 收口 + `/api/grant` 真实 ADB 通道 + 遥测派生量）
> 基础信息：`com.c11.privilege`，HTTP `http://127.0.0.1:8092`（仅本机回环）。  
> 鉴权现状（2026-12-18 已随 exp.6 发布并上机验证）：**敏感/写入/执行接口统一强制当前每日 token**（`/api/exec`、`/api/someip`、`/api/adb-tn`、`/api/grant`、`/api/df-*`、`/api/leap-bridge`、`/api/logserver`、`/api/link/*`、**整个 `/api/car/*` 前缀含只读 catalog（见 [CAR_CONTROL.md](CAR_CONTROL.md)）**、带写入/动作参数的 `/api/wheel`、`/api/state?light`、`/api/vehicle?set|op`、`/api/record` 写操作、`/api/fuse?reset`）；只读接口与 `/api/info`（token 引导入口）暂开放（`/api/car/*` 除外）；白名单/调用方校验后续。不要把 8092 暴露到外部网络。
> ACL v0（随 exp.6 发布）：所有 `/api/*` 调用按 `(client, capability)` 自动登记；默认 `observe` 全放行仅记录，`enforce` 仅拦显式 deny（未知仍默认允许）；管理接口 `/api/acl/*` 需 token；弹窗授权正式版再做；详见 [ACL.md](ACL.md)。

> 定位说明：底座是**权限 / 整车数据与事件接口层**，并逐步沉淀白名单/风险分级的受控原语。**不是全部车控的固定 API**：旧多功能 CarTool 车控代码已归档，新版参考客户端 `0.4.0-ref1` 只读、未接入车控。底座 2026-12-18 新增的 `/api/car/*` 为**受控原语并已上机验证**：仅 6 条低层 `Settings.Global` 固定条目（4 条舒适项按契约尝试写入、2 条受限仅登记返回 1203），仍 `legacy-source` 未标定，`verified` 不代表执行器物理生效；车窗/童锁/后备箱/车门锁/哨兵、任意 SOME/IP 写入等仍不属底座固定车控，详见 [CAR_CONTROL.md](CAR_CONTROL.md)。

---

## 一、信息读取类（只读，已实现）

| 类别 | 接口 | 能拿到什么 | 状态/说明 |
|---|---|---|---|
| 底座状态 | `GET /api/info` | app、pid、port、linkFeedPort、今日 token、通道可用性、endpoints 清单 | ✅ |
| Settings 22 项 | `GET /api/state?source=settings` | Settings.Global 的 22 个键（见下） | ✅ 零权限；系统 App 缓存值，可作兜底/快速读取 |
| 动态车辆状态 | `GET /api/state`（可 `?what=turn\|speed\|gear\|steering\|locked&refresh=1`） | 转向、车速、档位、方向盘角、落锁 | ✅ vsomeip 只读订阅；**优先常驻 leap_link 实时快照（完整字段新鲜时约 0.33–0.55s，已上机验证）**；daemon 活跃但休眠缺字段时返回部分快照+Settings兜底（turn unknown/speed -1/steering null；不回退 pump 避免抢槽位）；daemon 未运行时回退 pump（约20s/次） |
| 常驻快照调试 | `GET /api/state?source=live` | `signals/telemetry/fieldAgeMs/daemonActive` 内存快照（只读诊断，不采样/不 pump） | ✅ 2026-12-18 上机验证 |
| 车辆/系统信息 | `GET /api/vehicle?get=...` | `vin`、`model`、`location`、`address`、`audio`、`hwaudio`、`vmoslist`、`logenable`、`ktvplaying` | ✅ 走 `system_sdk_service`；部分已实测，具体方法可用性以返回为准；无参 `GET /api/vehicle` 可自描述 |
| 方控状态 | `GET /api/wheel` | 当前模式、12 键列表、映射表 | ✅ 状态/映射可读；真实 WHEEL/CAN 媒体键现由 `leap_link` 只读订阅并通过 ActiveLink 发 `signal.wheel.key`/`signal.media.key` 原始事件（2026-12-18 已订阅成功）；**`/api/wheel` 映射动作尚未消费真实事件；原始按键语义/去重待实车标定** |
| 录像生命周期（读） | `GET /api/record` | 录像用量、片段列表；`?clips=N` 等 | ✅ 配合 C11Dvr；只读查询安全 |
| 更新检查 | `GET /api/update` | GitHub/Gitee 最新 Release、四模块安装/最新版本对比 | ✅ 只检查；安装由用户确认 |
| ActiveLink 状态 | `GET /api/link/status?t=<token>` | 活跃会话、剩余租约、订阅/回调数、队列丢弃、限额/计数 | ✅ 需当前 token |
| ActiveLink 事件源状态 | `GET /api/link/feed?t=<token>&op=start\|stop\|status`（`start&wait=1` 同步） | 查看/启停 `leap_link` 事件源（CAN+WHEEL 只读订阅；running/connected/pid/lines/lastError） | ✅ 已上机验证（2026-12-18）：自动/手动 start/stop/重启均通过；当前订阅 CAN 36931/36932/17424 与 WHEEL 4353/20737/18176（12 键原始事件）；WHEEL 订阅成功、真实按键/语义待标定 |
| ACL 观察/允许列表 | `GET /api/acl/status\|list`、`POST /api/acl/set\|remove\|mode\|clear`（均需 token） | 查看所有调用过的 `(client, capability)` 及计数；配置 allow/deny/observed；切换 observe/enforce | ✅ 2026-12-18 随 exp.6 发布（默认 observe 全放行仅记录；enforce 仅拦显式 deny，未知默认允许）；弹窗授权正式版再做；详见 [ACL.md](ACL.md) |
| SOME/IP 采样/旧缓存 | `/api/someip?what=...` | 旧采样模式输出、旧 SD 缓存等 | ⚠️ 旧路径；动态状态已改用 vsomeip `/api/state` |
| 事件输入桥统计 | `/api/info` 的 `linkFeedPort` | 回环事件桥端口（默认 18093）；daemon 连接/事件数看日志 | 🔧 开发/调试用；不是车友读取入口 |

### `/api/state?source=settings` 的 22 项
`gear_level`、`camera_overspeed`、`redlight_state`、`redlight_remaining_second`、`C11CarFault`、`C11AdasCarFault`、`C11NapTireFault`、`Car_batteryChangeStatus`、`strCarSlowChargeLockSts`、`strCarSeat1216`、`strCarSeat1217`、`strCarSeat1505`、`strCarSeat1517`、`C11_MUSIC`、`C11_NAVI`、`C11_BT`、`C11_CALL`、`C11_ALARM`、`C11_VOLUME_CONTROL`、`C11_MIC_STATE`、`C11_SPEECH`、`C11_AutoSREENMODE`

（不同车辆/系统版本上的值含义需结合实测；`C11_MUSIC` 在旧研究中是音量而非当前播放器类型。）

### `/api/state` 动态字段
| 字段 | 对应信号/说明 |
|---|---|
| `turn` | `9106/9107` 转向开关 → off/left/right/hazard/unknown |
| `speed` | `11166` 车速 double（已是 km/h） |
| `gear` | `1110` 档位原始枚举（当前返回如 `"2"`；P/R/N/D 映射待实车确认，不猜） |
| `locked` | `9144` 落锁 bool |
| `steeringAngle` | `6106` 方向盘角 double（已是度） |
| `steeringTorque` | 暂无可靠来源，返回 `null`（不编造） |
| `raw` | 其它已订阅原始值（如 9101/9102/9103/10105/21400 等） |

---

## 二、控制 / 写入 / 执行类（底座已直接提供）

| 类别 | 接口 | 能做什么 | 状态/风险 |
|---|---|---|---|
| 氛围灯 | `GET /api/state?light=r,g,b[,a]` | RGB 颜色/亮度，经 `leap_light_service` Binder | ✅ 已实现/验证；属车灯控制 |
| 通用 SOME/IP 发布 | `GET /api/someip?native=1&app=&service=&instance=&group=&event=&value=[&prestop=]` | 任意 service/event/value 发布（含 1004/1005 让位/撤遮罩等历史验证） | ⚠️ **实验性/高影响**；整次约 30s（触发本身 <1s）；目前未设白名单，禁止随意使用；后续加允许列表 + 风险分级 |
| 方控接管/映射 | `GET /api/wheel?mode=pass\|forward\|custom[&target=pkg]`；`?key=<evt>&action=...`；`?clear=1`；`?test=<evt>` | 切换模式、绑定 12 键动作：`launch:`/`media:`/`publish:`/`exec:`；`?test=` 模拟触发 | ⚠️ 映射/模式/测试可调用；**真实按键事件源待接入**；`exec:` 等高风险，慎用 |
| 录像生命周期（写） | `/api/record?dir=`、`?high=&low=`、`?canrecord=1`、`?clean=1`、`?mark=<clip>&keep=`、`?del=<clip>&force=` | 设录像目录/水位、判断能否继续录、清理、标记重要、删除片段 | ✅ 存储管理（不是录像引擎）；删除/清理有破坏性 |
| 车辆 SDK 写入 | `/api/vehicle?set=location\|address&value=<值>` | 写位置/地址信息（system SDK） | ✅ 可用性以 SDK 返回为准；属信息配置，不是行驶控制 |
| 车辆 SDK 操作 | `/api/vehicle?op=logopen\|logclose\|ktvopen\|ktvclose` | 开/关日志服务、KTV 播放 | ✅ 系统操作；非驾驶控制 |
| 日志服务 | `/api/logserver?op=open\|close\|cycle` | 启停/重启 `leap_logcat`（root 日志服务） | ⚠️ 维护/调试通道 |
| 通用命令执行 | `/api/exec?cmd=...` | pump（leapmotor 域 uid=0）跑 toybox/shell、读写 `/sdcard`、部署/运行我们的原生程序、抓日志等；返回带 `channel`、`dangerous` 标记 | ⚠️ 约 20s/次；**不是全功能 ADB**：pump 直接执行 `pm/appops/settings put/am/input` 受 Binder 限制；高权限，必须受控使用 |
| 内置 ADB 客户端 | `/api/adb-tn?op=connect\|disconnect\|exec...` | 连接本机 adbd 5555（shell uid=2000）后可执行 ADB shell 权限内命令（`pm grant`/`appops set`/`am`/`input`/`settings` 等） | 🔧 标准 ADB 协议客户端已有；静默开启（`wifiadb` 属性）已验证；底座自动连接仍待完善；高影响 |
| 开机快速 ADB（第一版，工作树未发布未上机） | `GET /api/boot-adb?t=<token>&op=status\|enable\|disable\|run`；每次 `BOOT_COMPLETED` 触发 | 复用内置 `assets/dfx`/`DfExecutor` DF 快速提权 + 厂商 `system_sdk_service` 启停 `leap_logcat` + `syncLog` 触发，运行脚本 `setprop persist.sys.leap.wifiadb 1`，轮询属性与 5555 监听；就绪轮询无 90s/9s 固定等待、有界重试；默认启用可关闭 | 🔧 2026-12-19 工作树离线实现；`BootAdbManagerTest` 52/0、离线构建成功；**未上机**，见 [BOOT_ADB.md](BOOT_ADB.md)；只碰 `/sdcard/.c` 脚本与 wifiadb 属性，不碰车锁/哨兵/车控 |
| 自动授权 | `/api/grant?pkg=<pkg>&what=nl,overlay,secure`（需当前 token） | 通知监听/悬浮窗/WRITE_SECURE_SETTINGS：用已连接的 ADB shell 执行，并回读 settings/appops get/dumpsys package 校验 | 🔧 2026-12-18 随 exp.6 发布：未连 ADB 返回 code 1104、不回退本地 shell；`ok=verified`；单测 156 项通过；**静默自授权闭环与实车 grant 验证仍待**；详见 [GRANT.md](GRANT.md) |
| 固定车控目录 | `GET /api/car/catalog?t=<token>` + `GET /api/car/control?…&cmd=…`（两入口均需当前 token，仅 GET） | 只读目录返回 6 条固定命令；控制仅对 4 条 `comfort`（`ac.power`/`ac.fan`/`ac.temperature`/`ac.circulation`）按契约尝试写单个固定 `Settings.Global` 键一次，严格参数校验，0/250/500ms 最多三次回读。2 条 `restricted`（`ac.defrost`/`mirror.heat`）**仅登记** `enabled=false`，调用 1203 不读写；无多通道/回退/自动连锁 | ✅ 2026-12-18 上机受控验证，随 exp.6 发布（**仍未标定；不要当作车友可直接使用的车控**）：纯 JVM fake gate 自测 3201 项通过；车机实测 token 401、目录 6 条、1208/1200/1201/1202/1203/1204 边界、临时授权后 4 条幂等写入 `verified:true` 并独立 `settings get` 复核、撤销权限复原。`calibration:"legacy-source"`；`verified:true` 仅表示回读与期望字符串严格相等，**不证明执行器动作/温度风量/物理生效**；详见 [CAR_CONTROL.md](CAR_CONTROL.md) |
| 应用更新 | `GET /api/update` + App 内更新中心 | 检查更新；下载校验；用户确认后安装 | ✅ 非静默安装；官方更新链路要求底座 debug 签名证书匹配 |
| ActiveLink 主动接口 | `/api/link/register\|stream\|unregister\|reply\|status` + `/api/link/feed` | 应用注册后接收底座推送的 `event`/`telemetry`/`invoke`；底座可反向调用 App 注册的 handler；feed 管理 `leap_link` 事件源启停 | ✅ 接口/租约/自动启停均已上机验证（60s/15s/提前10s/5s宽限）；**本身不是直接车控**；强制当前 token |

---

## 三、实验 / 维护接口（不建议普通车友使用）

| 接口 | 作用 | 风险提示 |
|---|---|---|
| `/api/df-probe`、`/api/df-run` | DF 页缓存写/命令泵前提检测与执行（底座提权的底层） | 极高风险；仅维护者研究/恢复用，勿分享为普通操作 |
| `/api/leap-bridge` | 跨域 Binder 调用（`sync`、`svc`、`code`、`args`） | 实验接口；可能影响系统服务 |
| `/api/fuse` | 查看/重置安全熔断（`?reset=1`） | 恢复用途；异常重启熔断时需人工处理，不要自动循环执行 DF |
| `/api/wheel?test=...`、`?action=exec:`、`/api/exec` 的危险命令 | 调试/执行高权限动作 | 可能导致车机异常/被滥用，仅在受控环境使用 |

---

## 四、还没做 / 容易误解的地方（请一并说明）

1. **完整车控仍不是底座固定 API**：旧多功能 CarTool 的车控为 Settings.Global/广播/SOME/IP/Binder/ADB 多通道，已归档仅作历史；新版参考客户端只读。底座 **2026-12-18 已有受控原语并上机验证** `/api/car/catalog|control`：6 条固定目录，4 条舒适项（开关、风量、分区温度、循环已标定项）只写对应单键一次、不自动连锁、无回退，2 条受限（前后除霜、后视镜加热）仅登记不开放。车窗/童锁/后备箱/车门锁/哨兵等未纳入，不能把受控原语外推为“完整车控已迁移”。
2. **方控真实按键尚无标定/去重**：`leap_link` 已同时订阅 WHEEL 4353/20737/18176（12 键）与 CAN 媒体键 45102/45103/45108，并把原始事件归一化为 ActiveLink `signal.wheel.key` / `signal.media.key`；但 `/api/wheel` 的映射/动作尚未消费这些真实事件，按下/抬起语义、canonical 动作与短窗口去重仍需实车按键抓取（非远程上机）后完成。
3. **`/api/state` 已有常驻快照快路径**：优先使用 `leap_link` 的实时快照（完整字段新鲜时约 0.33–0.55s，2026-12-18 已在车机验证）；daemon 活跃但字段不全时返回部分快照并仅用 Settings 兜底 `gear/locked`，不回退 pump。仅 daemon 未运行时才回退原 pump 采样（约 20s/次，首次约 40s，缓存 15s）。`leap_link` 已随 `v0.1.4-exp.5` 发布并验证自动后台启动。
4. **数据不是全量**：SOME/IP 351 条表实测收到 277 条，74 条尚未补齐；哨兵休眠时 ECU 休眠，实测仅约 60 个唯一事件（电池电压/电流、后电机相电流原始值、周期量等），转向/档位/车速/故障灯等休眠时可能不发；`motorVoltage/regenPower/powerKw` 等未确认来源，不输出、不编造；后续由 351 补全/UDS 网关补缺。
5. **安全/鉴权（已随 exp.6 收口）**：敏感/写入/执行接口强制当前每日 token（只读与 `/api/info` 暂开放；`/api/car/*` **全前缀强制，catalog 也不例外**，核心新响应与结构化审计不记 token）；白名单、SOME/IP 发布允许列表/风险分级、`/api/exec` 调用方身份校验仍待后续。分享版请提醒车友：**仅在可信的本机环境使用，不要把 8092/ADB 暴露给不可信网络或 App**。
6. **DVR/自动哨兵未完成**：底座与 DVR 的哨兵状态机、自动锁车进哨兵、锁车自动录像尚未实现/未验证；DVR 存储红线：不自动降级写内部存储，外置卷优先，系统识别不到时 SAF 放开给用户选择，空间过小警示。`strCarSentinelMode` 实测不是实时状态位（开启哨兵时仍可能读到 0）。
7. **更新中心不是静默安装**：`/api/update` 只检查；安装需用户在 App 内确认，且自编包要匹配签名证书。
8. **固定车控只到受控原语**：`/api/car/*` 已上机受控验证并随 exp.6 发布，但**未做值域/执行器标定**，CarTool `0.4.0-ref1` 尚未接入仍只读；`enabled:true` 仅是可尝试写入的目录开放状态，`verified:true` 仅 Settings 严格回读一致，不等于执行器动作或安全标定；先驻车/台架/有人条件逐项验权限、回读、物理执行与故障语义，勿据自测/构建通过宣称车控可用。

**一句话版**：底座已经能提供**只读车辆动态/静态信息、Settings 22 项、录像生命周期、更新检查、ActiveLink 主动推送（事件/遥测/反向调用）**，并直接提供**氛围灯、方控映射、SOME/IP 发布、SDK 配置/操作、受限命令执行**等受控/实验接口；车控方面 2026-12-18 已发布**六条固定 Settings.Global 受控原语**（4 条舒适项按契约尝试、2 条受限仅登记 1203；已上机受控验证但未标定），不是完整车控已落地。真实方控事件语义、全量 signal 数据、统一鉴权/白名单等仍在推进中。所有测试请在驻车/台架/有人在场条件下进行，勿在行车中依赖本工具替代原车仪表与安全告警。
