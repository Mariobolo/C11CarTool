# C11Privilege —— 权限与整车总线接口底座

> 包名：`com.c11.privilege`　｜　HTTP：`127.0.0.1:8092`　｜　最新已发布实验版：`0.1.6-exp.8`（2026-12-19，versionCode **7**；开机快速 ADB 第一版 + 多应用一对多分发增强 + 继承 exp.7 离线加固；**部分实车验证**；详见 `00_知识库\补充资料\发布_C11Privilege_v0.1.6-exp.8_20261219.md`）
>
> **exp.8 更新（协议 `c11-link/1` 向后兼容；exp.7 及更早不含）**：① **开机快速 ADB 第一版**——`BootAdbReceiver` 每次 `BOOT_COMPLETED` 拉起前台底座并执行 `BootAdbManager`：复用内置 `assets/dfx`/`DfExecutor` 的 DF 快速提权 + 厂商 `system_sdk_service` 开关 logcat + `syncLog` 触发，运行脚本 `setprop persist.sys.leap.wifiadb 1`；就绪轮询、无 90s/9s 固定 sleep、不走通用慢 pump；有界 2 轮×2 触发、失败只记录；默认启用，可用 `/api/boot-adb?op=disable` 持久关闭；详见 [reference/BOOT_ADB.md](reference/BOOT_ADB.md)。② 多应用一对多分发优化——订阅计划预编译、离散事件一次序列化多订阅者共享同帧、遥测同字段集复用模板、默认 64 会话/256 队列、128 条离散事件短窗重放（`lastSeq`/`Last-Event-ID`、`epoch`、`hello.signals`、`overflow`/`replay_gap`）、`ActiveLinkClient` 自动续传；`/api/state` 回退 pump 采样单飞合并；详见 [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md) §4.4/§8.1。③ 继承 exp.7：ACL 有界/原子写盘、ADB 流完整性、`/api/grant` 回读完整性、日志脱敏、版本运行时化、pump 进程内互斥。
>
> **验证边界（务必阅读）**：2026-12-19 在测试车（Android 9/4.14.156，SELinux Enforcing）上：`BootAdbManager` 手动 `force=1` 全链路实测成功（DF 注入→close/open `leap_logcat`→`syncLog`→root 脚本输出 `uid=0(root) … context=u:r:leapmotor:s0`→adbd 可连，端到端 8.803s）；真实 `adb reboot` 后 `BootAdbReceiver` 收到 `BOOT_COMPLETED` 并拉起前台 `PrivilegeService(ACTION_BOOT_ADB)`、worker 执行落盘 `already_enabled`。**开机从 wifiadb=0 自动置 1 的冷启动尚未隔离验证**（本次重启后属性已为1）；默认开启会在每次开机启用 adbd 5555 监听，请评估风险并用 `/api/boot-adb?op=disable` 关闭。本次实车只对未升版本的测试构建（0.1.5/code6）做了安装与注入验证；exp.8 的 0.1.6/code7 包为版本元数据递增后的发布构建，未再装车复测。车控写入、Grant 实机、CarTool UI、防杀/UAR 等仍未验证；日志脱敏仅覆盖经 `Logger`/`LogRedactor` 的路径（详见 §3.2）。

C11Privilege 是 C11Suite 的**唯一权限入口与整车数据/事件底座**：把跨域能力、只读车辆总线订阅、受限命令通道和更新中心收在一个应用里，其余应用只通过本机 HTTP 消费能力，避免每个功能 App 各自复制一套提权代码。

---

## 1. 立项背景与目标

- **背景**：C11CarTool 等应用早期各自直接调用车机权限通道，权限代码重复、难以维护，也不利于独立演进；套件需要一个稳定的“能力底座”。
- **目标**：
  1. 权限与功能物理隔离：跨域能力只存在于底座，功能应用通过 HTTP 调用；
  2. 可独立部署、独立崩溃、独立演进；
  3. 以**只读订阅整车总线 + 固定语义接口**为主，逐步减少对慢速命令泵的依赖；
  4. 统一鉴权、审计、更新与版本发布方式；
  5. 所有车辆控制能力必须受白名单/风险分级约束，禁止任意 SOME/IP event/value 写入。

## 2. 发展历程

| 时间 | 里程碑 | 说明 |
|---|---|---|
| 2026-12-11 | 立项与架构规范 | 确立“一个底座 + 三个功能应用”、HTTP 8092、单入口、能力自足等原则 |
| 2026-12-17 | `v0.1.0-exp.1` 实验版 | 底座初版：命令泵/DF 通道、Binder 能力、Settings 只读、通用命令、token、审计 |
| 2026-12-17 | `v0.1.1-exp.2` 更新中心 v1 | `/api/update`：GitHub+Gitee 双源检查、下载校验、用户确认安装 |
| 2026-12-17 | `v0.1.2-exp.3` | **动态状态**：vsomeip 本地订阅打通（CAN 36931/36932/17424）；预编译原生资产入库、构建环境与可复现构建文档补齐 |
| 2026-12-18 | **ActiveLink v1 主动接口** | 规范/服务端/语义归一化/最小客户端离线实现；设备上完成 SSE 推送、租约续租/过期、真实遥测验证；新增回环事件输入桥（18093） |
| 2026-12-18 | `v0.1.3-exp.4` | 发布实验版：打包 ActiveLink v1 主动接口预览（注册/租约/SSE 推送/反向调用/回环事件输入桥/语义归一化）+ docs/shared 目录规范化；真实事件源常驻化/WHEEL 自动接入仍为后续 |
| 2026-12-18 | `v0.1.4-exp.5` | `leap_link`（CAN+WHEEL）资产化、自动启停与 `/api/link/feed`；`/api/state` 实时快照快路径（完整字段约 0.3–0.5s；休眠部分快照+Settings 兜底；daemon 活跃不回退 pump）；WHEEL 12 键 + CAN 媒体键原始事件 `signal.wheel.key`/`signal.media.key`（真实按键语义/去重待标定）；`source=live` 诊断 |
| 2026-12-18 | **固定车控 API 骨架（上机受控验证）** | 新增底座通用受控原语：`/api/car/catalog`、`/api/car/control`（仅 GET，需当前每日 token）；6 条固定 Settings.Global 单键命令（4 条 comfort 开放、2 条 restricted 仅登记返回 1203）、严格参数/权限/0/250/500ms 回读/审计。纯 JVM 自测 3201 项通过；车机实测：无/错 token 401、目录 6 条（4 开 2 受限）、非 GET 1208、缺参/越界 1202、受限 1203 不写、无权限 1204 不写、4 条幂等写入 `verified:true` 并独立 `settings get` 复核一致。**仍 `legacy-source` 未标定，`verified` 不代表执行器物理动作**；CarTool `0.4.0-ref1` 仍只读未接入。见 [reference/CAR_CONTROL.md](reference/CAR_CONTROL.md) |

> 发布页：GitHub/Gitee 仓库 `Mariobolo/C11CarTool`（Gitee 为 `MarioBolo/C11CarTool`）的 Releases，tag 形如 `c11privilege-v0.1.5-exp.6`。各模块 Release 前缀：`c11privilege-v`、`c11dvr-v`、`c11cartool-v`、`c11media-v`。

## 3. 功能与当前状态

### 3.1 已实现 / 已验证
| 能力 | 接口/实现 | 状态 |
|---|---|---|
| 底座状态/今日 token | `GET /api/info` | 已有 |
| Settings.Global 22 项只读 | `GET /api/state?source=settings` | 已有，零权限 |
| 动态车辆状态（转向/车速/档位/方向盘/落锁） | `GET /api/state`（vsomeip 只读订阅） | 已有；**2026-12-18 起优先走常驻 leap_link 实时快照（完整字段且新鲜时约 0.3–0.5s）**；daemon 活跃但字段不全时返回部分快照+Settings 兜底（缺失 unknown/-1/null，不抢槽位）；daemon 未运行时回退原 pump 采样（首约20–40s/后续约20s）。`source=live` 为只读调试快照 |
| 氛围灯 RGB | `GET /api/state?light=R,G,B` | 已有（厂商 Binder） |
| 车辆静态信息（VIN/车型/位置等） | `GET /api/vehicle?get=...` | 已有（SystemSdkBridge） |
| SOME/IP 发布/采样/常驻 | `/api/someip` | 已有；发布需白名单/风险分级 |
| 方控映射 | `/api/wheel`（12 键/模式/映射/`?test=`） | 接口已有；真实 WHEEL 事件源待接入 |
| 录像生命周期 | `/api/record` | 已有（水位/清理/标记/目录） |
| 通用命令 | `/api/exec` | 已有；pump 较慢（15–25 秒/次），仅作低频/兜底；进程内串行，并发调用立即返回 `pump: 忙`。**2026-12-21 第四批（源码 `fbb634f`，未发布未上机）**：响应新增 `incomplete`/`channelFailed`/`failReason`，`ok` 改为 `exit==0 && !timeout && !incomplete && !channelFailed` |
| 内置 ADB 客户端 | `/api/adb-tn` | 标准 ADB 协议客户端已有（Tananaev）；连接需 adbd 监听且公钥获授权；开机自启/自动连接流程仍待完善。**2026-12-21 第四批**：`op=exec` 支持 `timeout`（1000–15000ms）；`connect` 改 `throwOnUnauthorised=false` 修「未授权即抛异常、公钥不发、授权框不弹」根因（待上机复验） |
| 能力授权 | `/api/grant` | **2026-12-18 修复已随 exp.6 发布（离线单测 156 项通过；尚未在车机实测 `/api/grant` 授权）**：只走真实已连接的 ADB（优先 `/api/adb-tn`，其次旧客户端），未连接返回 `code:1104`、绝不回退应用自身 shell；`nl/overlay/secure` 执行后分别回读 `settings`/`appops get`/`dumpsys package`，`ok=verified`，不再以退出码判成功；详见 [reference/GRANT.md](reference/GRANT.md)。**2026-12-21 第四批**：`grantAssistAccess` 等无障碍死代码已删除（N-13，`c6a0ced`，见 [reference/GRANT.md](reference/GRANT.md)）；pump 预算修复与失败不再降级重跑（`025ad73`/`c6a0ced`） |
| 固定车控 API（**2026-12-18 上机受控验证，随 exp.6 发布**） | `GET /api/car/catalog`、`GET /api/car/control`；核心 `com.c11.cartool.car`，Android 适配 `CarSettingsChannel` | **已上机，仍非实车标定**：6 条固定命令，4 条 `comfort`（`ac.power`、`ac.fan`、`ac.temperature`、`ac.circulation`）`enabled=true` 可按契约尝试写入，**仅表示目录开放、非已标定**；2 条 `restricted`（`ac.defrost`、`mirror.heat`）仅登记不开放，调用一律 1203 不读写。仅写单个固定 `Settings.Global` 键一次、无多通道/回退/自动连锁；回读严格字符串一致才 `verified`，不代表执行器物理动作；全请求审计、结构化业务码。离线单测 3201 项；车机实测鉴权/目录/错误码/无权限 1204/4 条幂等写入回读一致，权限已撤销恢复原状；详见 [reference/CAR_CONTROL.md](reference/CAR_CONTROL.md) |
| 更新中心 | `/api/update` | 已有 |
| **ActiveLink v1** | `/api/link/register\|stream\|unregister\|reply\|status`、`/api/link/feed`（事件源启停/状态） | 已实现并上机验证（含 feed 自动启停/手动 start/stop，2026-12-18）；强制当前每日 token |
| **开机快速 ADB（第一版，随 v0.1.6-exp.8 已发布；部分实车验证）** | `/api/boot-adb?op=status\|enable\|disable\|run[&force=1]`；`BootAdbReceiver`（`BOOT_COMPLETED`）→ `BootAdbManager` 快速路径 | exp.8 发布版 JVM 52/0；**main 追加未发布 `finish()` 修复后 55/0**（未进 exp.8、未上车）；实车手动 `force=1` 全链路成功 8.803s（root uid0/leapmotor）；真实重启 receiver/worker 实跑，但 **wifiadb 0→1 自动冷启动未隔离验证**（测试车重启后 ADB 来自车主侧自动脚本）；默认启用可 `disable`（仅停 BootAdb 自身，外部脚本不受控）；只写 `/sdcard/.c` 脚本 + `setprop persist.sys.leap.wifiadb 1`，不碰车锁/哨兵/车控；详见 [reference/BOOT_ADB.md](reference/BOOT_ADB.md) |
| 事件输入桥 | loopback `127.0.0.1:18093`（`ActiveLinkFeedServer`） | 已实现并上机验证；`leap_link` + 351 事件表已纳入 assets 与 `LinkDaemonManager` 标准启停（已上机验证） |

### 3.2 当前边界与待办（如实说明）
- 底座对命令泵（pump）的依赖仍重：冷启动约 20s（首次部署更久），异常重启后 DF 熔断需人工恢复。**方案**：常驻 vsomeip 订阅 + 事件/快照缓存，pump 只保留为启动、部署与恢复通道；当前已打通 daemon 与 loopback 事件桥，正在把启停纳入底座标准流程。**已知缺陷（已离线修复，未发布）**：并发 pump 会互相覆盖全局 `/sdcard/.c/run` 导致「pump: 无输出」，现已在进程内串行化；但 `leap_link` 常驻与 pump 的冲突（疑似 vsomeip 槽位争用或 logcat 重启依赖）**尚未定论**，需驻车逐项验证。
- **数据还不完整**：351 条 SOME/IP 释义表实测收到 277/351，74 条待补；哨兵休眠时 ECU 休眠，仅约 60 个唯一事件（电池电压/电流、电机相电流、周期量等）。`motorVoltage/regenPower/powerKw` 等缺失量**不编造**，接口返回缺省/`unavailable`，后续由 351 补全、UDS 网关（`192.168.1.1:30086`，补缺）或其它来源补全。
- **ActiveLink v1** 已定义事件/遥测/反向调用与租约管理（TTL 60s、15s 续租、提前 10s `lease_expiring`、5s 断线宽限；已发布 exp.7 为最多 32 客户端/队列 128，**工作树增强后为 64 客户端/队列 256/事件重放窗口 128**，协议与旧客户端兼容，详见 [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md)）；首批语义事件见下。真实按键/离散事件完整上机验证待车机唤醒或非远程上机。事件源 `leap_link` 已资产化：首次成功注册自动后台启动（或 `/api/link/feed?op=start`），**已上机验证自动启停/真实遥测**（约 20s 后台启动；哨兵休眠下仅真实电池/电流/电机相电流遥测，无 fake 数据）。**多应用接入原则**：各应用只消费底座一对多分发（SSE + 快照），不各自起泵或直连总线；pump 仅作低频命令通道，并发时后到者立即报忙。
- **安全（2026-12-18 已随 exp.6 发布）**：敏感/写入/执行接口统一强制当前每日 token（`/api/exec`、`/api/someip`、`/api/adb-tn`、`/api/grant`、`/api/df-*`、`/api/leap-bridge`、`/api/logserver`、`/api/link/*`，以及带写入/动作参数的 `/api/wheel`、`/api/state?light`、`/api/vehicle?set|op`、`/api/record` 写操作、`/api/fuse?reset`）；只读接口与 `/api/info`（token 引导入口）暂保持开放；`/api/car/*` 全前缀强制，缺失/错误 token 已在车机实测 401。客户端 `BaseClient`/`DvrBase`/`MediaBase`/`Shell`/CarTool `BaseClient` 已改为自动从 `/api/info` 取并缓存每日 token（401 自动刷新重试）。白名单/调用方身份校验、SOME/IP 发布允许列表/风险分级仍为后续。
- **ACL v0（已随 exp.6 发布；离线实现+单测通过，管理接口上机待逐项验证）**：所有 `/api/*` 调用按调用方（`X-C11-Client`/`?client=`/ActiveLink appId，无法识别为 unknown）与接口自动登记到 `acl.json`；默认 `observe` 全放行仅记录，`enforce` 只执行显式 deny，未知仍默认允许（不做默认拒绝）；管理接口 `/api/acl/status|list|set|remove|mode|clear` 需 token，最多 512 条自动淘汰最旧 observed；详见 [reference/ACL.md](reference/ACL.md)。后续正式版再做 Root 管理器式首次使用弹窗（人工点击、允许/拒绝一次 + 不显眼始终允许/始终拒绝）与白名单默认拒绝。
- **待发布源码加固（离线回归通过，未上车）**：① ACL 硬上限 512，淘汰只限最旧 `observed`；全固定满表返回 `code:409`；写盘为同目录临时文件 `fsync` 后原子替换，失败保留旧文件与 `dirty`，载入先完整解析、失败保留内存态；管理写响应新增 `saved`，异常状态见 `loadWarning`/`saveWarning`。② `/api/grant` 每项新增 `readbackComplete`，仅完整回读才可 `verified:true`；Tananaev 超时/读流异常、shell null/异常不再误判。③ 日志脱敏见下条。回归：`AclManagerTest` 17、`AclFixTest` 20、`GrantManagerTest` 156、`GrantFixTest` 11、`RedactorTest` 49、`VersionPumpTest` 46 项全部通过（实测合计 299、0 失败；ACL 旧记 25/21 系口径误记，已纠正）；`assembleDebug --offline` 成功（未发布产物 2,776,326 B，SHA-256 `0512E90AEDE936B3516CECF13CEBB41098EDE8176E6CA2E0D91C38DC85131BE7`）。已发布 `exp.6` APK 2,559,190 B，SHA-256 `fbd4ed90e85602022f1c023aac5547fbe7db46f54ea9fde11c2b2dcc99ba0ef4`，不含以上修复。
- **第四批通道完整性与授权回读修复（2026-12-21 已提交 `fbb634f` 并推送 GitHub、CI 绿；未发布、未上机）**：① **N-02** `AdbClientTananaev.connect()` 第三参 `throwOnUnauthorised` true→false：旧值令首个 `AUTH_TOKEN` 到达即抛异常，公钥从未发出、授权框永不出现；`AdbConnection`/`AdbClientTananaev` 新增授权请求/失败原因查询。② **N-01/N-14** pump 注入脚本改为子 shell 隔离 `( cmd ) > out 2>&1; rc=$?; echo MARK$rc >> out`，命令内提前 `exit N` 不再吞掉退出标记；`Sh.Result` 新增 `incomplete`/`channelFailed`/`failReason`（枚举 `timeout`/`channel_busy`/`output_incomplete`/`channel_unavailable`/`exec_error`/`exit_code_unknown`）与 `ok()`/`shouldFallback()`；`/api/exec` 响应显式暴露三字段，`ok` 严格化；`ExecChannels` pump 预算经 `PumpBudget.budgetMs(timeout)` 夹到 **[30s, 60s]**（`<=0` 取 60s；**初版下限未生效的偏差已由 `025ad73` 修复**）、`local` 通道 `timeout<=0` 不超时；`tryLock` 失败归 `FAIL_CHANNEL_BUSY`。③ **N-10/N-12** 心跳/连接/`detectUid`/授权全部移出 `adbLock`。④ `/api/adb-tn` `exec` 支持 `timeout`（1000–15000ms）。⑤ `VehicleState` 新增 `publishSeq` 取代毫秒时间戳判定，消除同毫秒误复用。⑥ **N-13**：无障碍无实现、已删除死代码（`grantAssistAccess`/`GrantAccess`/`awaitA11yReady`/`PermissionCenter` 桩，底座+Dvr，−304 行）；⑦ **降级重跑**：新增 `ChannelFallback`，pump 的忙/预算耗尽/异常不再降级到下一通道重跑（`Sh.Result.shouldFallback()` 改为按通道判定）。回归：离线 JVM **12 组全过**（`tests/offline/run.ps1` 退出码 0；`BootAdbManagerTest` 55/0、`LinkFanoutV2Test` 81/0、`VehicleStateCoalesceTest` 11/0、`AuditRegressionTest` 12/0、`PumpBudgetTest` 29/0、`ChannelFallbackTest` 9/0 等）。`clean assembleDebug` 得 dev APK **2,609,068 B**，SHA-256 `979ECCFC6FCDCBAEC19ECAB9DB75956A0A5C7E2BB44F771AFD10BAB69B6BA0E9`（versionCode 7 / versionName 0.1.6；此前 `025ad73` 构建为 2,613,130 B / `1AD16388…ECC22`）。**增量 `assembleDebug` 可能不替换旧 APK，必须 `clean`**。CI 本轮修复提交（`c6a0ced`）已通过；`exp.8` tag 与资产未动。
- **命令泵互斥与回读判据（2026-12-18 离线修复，未发布，未上车验证）**：`PumpChannel.exec` 进程内非阻塞互斥（`EXEC_LOCK`，可重入）；同一进程已有 pump 在执行时，其它线程立即返回 `exit:1`、`err:"pump: 忙（另一条 pump 正在执行）"`、`channel:"pump"`，避免并发覆盖 `/sdcard/.c/run`。该锁**只覆盖本进程**，不约束其它 App，也未证明或解决 `leap_link` 常驻与 pump 的底层冲突（`/api/logserver` 响应新增 `verified`/`verifiedWhy`，以 `getprop` 回读为准；`closeOk/openOk` 仅代表 transact 被接受）。`VersionPumpTest` 46 项覆盖版本解析、回读判据、锁互斥/可重入。**待驻车验证**：leap_link 运行中/停止后的 pump 可用性、并发 `/api/exec` 报忙、`init.svc.leap_logcat` 与 pump 结果对照。
- **主界面与日志版本号运行时化（2026-12-18 离线修复，未发布）**：`AppInfo.runtimeVersion(ctx)` / `runtimeVersionCode(ctx)` 读取 `PackageManager` 实测版本；主界面标题（`MainActivity`）、导出日志头（`Logger`）、崩溃头（`CrashHandler`）不再写死 `v0.1.2`/常量，读取失败或为空才回退构建期基线 `AppInfo.VERSION`/`VERSION_CODE`。`AppInfo.VERSION`/`TITLE`/`FEATURE_LIST` 常量仍保留为兜底/遗留；`build.gradle` 版本未升。
- **日志脱敏（2026-12-18 离线修复，未发布，exp.6 不含）**：新增 `com.c11.cartool.LogRedactor`（仅依赖 `MiniJson`），`Logger` 入口统一脱敏后分发 logcat/UI/LogStore；`Logger.cmd`、`PrivilegeWebServer`（危险命令/执行审计、`handleGrant` 白名单摘要）、`AuthToken`/授予结果摘要、`Sh`、`ExecChannels`、`DfExecutor`、SOME/IP 采样与 daemon 等日志改走脱敏。规则：`Authorization` 连方案名一起遮；`token/secret/password/api-key/signature/credential` 等键值及 `--token` 类长选项取值遮为 `***`；URL 查询参数 `t/token/...` 遮蔽；独立 `Bearer`/`Basic`、`X-C11-Token`/`Cookie` 等遮蔽；`c11`+12 位十六进制替换为 `c11[redacted 15 chars]`；≥24 位的 `[A-Za-z0-9=+/_.-]` 连续串**保留前 4 与后 4 字符**、中间标注 `[redacted N chars]`（仅降可复用性，非不可逆）。`text` 输入上限 8192 字符、输出 ≤512 字符（含 `…[truncated]`）；`message` 逐行处理。`RedactorTest` 49 项通过。**边界**：规则为启发式，不保证识别任意敏感业务文本；`CrashHandler` 直接 `android.util.Log` 异常消息与路径；`LogStore` 仍是下载目录下明文落盘（700MB 上限、30s logcat 抓取）；`/api/df-run` 响应中的 `aesKeyHex` 属协议字段未改。
- **固定车控 API 已上机受控验证（2026-12-18，随 exp.6 发布）**：`/api/car/catalog`、`/api/car/control` 仅是底座通用受限原语（6 条：4 条舒适条目可尝试写入、2 条受限仅登记返回 1203），**并非 CarTool 页面/专属业务演示已迁移，也不表示整车完整车控已固定化**。键名、范围与编码来自旧 CarTool 源码/历史记录（`legacy-source`），尚未实车标定；`verified:true` 只说明回读字符串与期望值严格相等，不证明空调/除霜等执行器物理生效或安全可用。只允许固定白名单单键写入，不自动开空调/改风量/改循环，不接受任意键，不回退 shell/ADB/广播/SOME-IP。车机实测：catalog/control 需当前 token（缺失/错误 401）；6 条目录 4 开 2 受限；非 GET 1208、缺参/越界 1202、受限 1203 且不写；未授予 `WRITE_SECURE_SETTINGS` 时 1204 且 `writeAttempted:false`；为验证临时授予该权限后 4 条幂等写入均 `verified:true`，独立 `settings get` 复核一致，随后撤销权限、全部键恢复原值。独立参考客户端 `0.4.0-ref1` 尚未接入仍只读（详见 [reference/CAR_CONTROL.md](reference/CAR_CONTROL.md)）。
- 全功能 root **不是当前路线**；现有受限提权 + 静默 ADB 通道覆盖基本需求。DVR 存储红线：不自动降级写内部存储；外置卷优先，SAF 放开给用户选择并做空间不足警示。

### 3.3 ActiveLink 首批语义主题
- `signal.turn`：`left | right | hazard | off`（9106/9107/9108 推导）；`signal.hazard`：`on | off`（9108）。
- `signal.gear`：当前输出原始枚举字符串（如 `"2"`，待实车确认 P/R/N/D 映射后冻结）。
- `signal.fault.<name>`：故障灯/告警边沿，如 `esp/abs/ebd/avh/esci/braking/vehicle/eps` 等。
- `signal.wheel.key`：WHEEL 4353/20737/18176 的 12 键原始事件（value=`volume_wheel/music/speech/custom/auto_parking/mute/low_speed_warning/unlock/rear_mirror/mute_lite/screen_off/view_360`；extra 带 evt/source/raw）；`signal.media.key`：CAN 媒体键 45102/45103/45108 → `prev/next/pause`；**均为原始事件，按下/抬起语义与统一去重待实车按键标定，`/api/wheel` 映射尚未消费真实事件**。
- `telemetry.vehicle`：`speed`、`cruiseSpeed`、`energyRecoveryMode`、`batteryVoltage`、`batteryCurrent`、`steeringAngle`、`motorCurrentURaw`、`motorCurrentWRaw` 等已解码字段；新增派生 `batteryPowerKw`（3130×3131/1000，带符号原始乘积，方向待标定）与原始电池/充电量 `remainingRangeRaw/chargerStatusRaw/batteryPreheatStateRaw/chargerAcInputRaw/chargerDcInputRaw/remainChargeTimeRaw/batterySoeRaw/remainingEnergyRaw/dcdcWorkStatusRaw/chargingGunLockRaw/obcWorkStatusRaw/obcCcConnectRaw`（原始值未换算）；电机电压/电机功率/regenPower/chargingPower 未确认来源，不输出。

## 4. 如何使用

### 4.1 构建（推荐 Linux/macOS；Windows 同样可编）
环境：**JDK 17、Gradle 7.6.4、Android SDK Platform 28、Build-Tools 30.0.3**。

```bash
cd apps/C11Privilege
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
export NO_NATIVE=1          # 使用仓库已提交的原生资产，不触发本机 NDK/CMake 构建
gradle clean assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

> **构建提示（2026-12-21 实测）**：改动 Java 源码后若只跑增量 `assembleDebug`，Gradle 可能报告 `packageDebug` 已执行但产物仍是旧 APK（dex 中查不到新符号）。请使用 **`clean assembleDebug`** 取得真实新包，并以文件大小/SHA-256 与 dex 符号核对产物。

- 仓库已提交必需的原生二进制（`assets/dfx`、`assets/pubinit`、`assets/someip/vsomeip_sub`、`assets/someip/c11sub`、`assets/someip/leap_link` 与 `events351.txt`），克隆后无需单独编译原生载荷。
- `local.properties`（SDK 路径）与构建产物不入库，克隆后自行生成/编译。
- 更新中心固定校验底座 debug 签名证书；自编包若要用官方更新链路，需使用同一签名 keystore，或自行修改 `UpdateRegistry.expectedCert` 并发布自己的 Release。
- 更详细的工具版本、签名、FAQ 见 [reference/BUILD_ENVIRONMENT.md](reference/BUILD_ENVIRONMENT.md)。

### 4.2 安装与启动
```bash
adb install -r apps/C11Privilege/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity
# 验证
curl -s http://127.0.0.1:8092/api/info
```
底座首次完成 pump/原生部署可能需要数十秒；若返回熔断相关提示，按返回的 `fuse` 状态处理（`/api/fuse?reset=1` 仅调试/恢复时使用）。

### 4.3 常用调用示例
```bash
BASE=http://127.0.0.1:8092
curl -s "$BASE/api/state?source=settings"      # Settings 22 项（零权限）
curl -s "$BASE/api/state"                      # 动态状态（首次可能较慢）
curl -s "$BASE/api/state?light=255,0,0"        # 氛围灯（仅示例；会改变车灯）
curl -s "$BASE/api/vehicle?get=vin"            # 车辆静态信息
curl -s "$BASE/api/wheel"                      # 方控状态
curl -s "$BASE/api/update"                     # 更新检查
```
完整接口（HTTP/Binder/错误码/性能）见 [reference/PROTOCOL.md](reference/PROTOCOL.md)；ActiveLink 主动接口规范见 [reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md)。

### 4.4 示例代码（都在 `shared/C11Privilege/`）
| 文件 | 用途 |
|---|---|
| [`shared/C11Privilege/BaseClient.java`](../shared/C11Privilege/BaseClient.java) | 底座统一客户端示例（纯 Java，`com.c11.base`）：健康检查、车辆信息、动态状态、方控、录像、SOME/IP 等静态调用封装；其它应用示例也复用此类 |
| [`shared/C11Privilege/ActiveLinkClient.java`](../shared/C11Privilege/ActiveLinkClient.java) | ActiveLink v1 最小客户端（`com.c11.linkclient`）：自动注册、每 15s 续租、`lease_expiring` 立即续租、SSE 断线重连、消息/反向调用回调；工作树版本另自动 `lastSeq` 续传与 `epoch` 重置（旧底座兼容） |

ActiveLink 车友接入只需：构造客户端 → `subscribeEdge/subscribeContinuous/callback` → `start()`；例如：
```java
ActiveLinkClient link = new ActiveLinkClient(
    "http://127.0.0.1:8092", token, "com.example.cam", "360 影像联动", "1.0.0",
    msg -> { /* 处理 event/telemetry/invoke；如 invoke 的 method=openCamera */ });
link.subscribeEdge("signal.turn");
link.subscribeContinuous("telemetry.vehicle", 10, "speed", "gear", "batteryVoltage");
link.callback("openCamera", "signal.turn");
link.start();
```
注意：ActiveLink 强制当前每日 token（`/api/info` 的 `auth.token`；POST JSON `token`，GET/SSE 用 `?t=` 或 `X-C11-Token`）；不要把 token 写入公开日志。

## 5. 相关文档与目录
- 车友分享版能力清单：[reference/BASE_CAPABILITY_TABLE.md](reference/BASE_CAPABILITY_TABLE.md)
- 接口参考：[reference/PROTOCOL.md](reference/PROTOCOL.md)、[reference/ACTIVELINK_V1.md](reference/ACTIVELINK_V1.md)、[reference/CAR_CONTROL.md](reference/CAR_CONTROL.md)（固定车控受控原语）、[reference/BUILD_ENVIRONMENT.md](reference/BUILD_ENVIRONMENT.md)
- 数据参考：[reference/SOMEIP_SIGNALS.md](reference/SOMEIP_SIGNALS.md)、[reference/SOMEIP_SIGNALS_351.csv](reference/SOMEIP_SIGNALS_351.csv)、[reference/SOMEIP_SIGNALS_351.json](reference/SOMEIP_SIGNALS_351.json)、[reference/SOMEIP_DATA_FORMAT.md](reference/SOMEIP_DATA_FORMAT.md)
- 应用源码：`apps/C11Privilege/`（`app/src/main/java/com/c11/cartool/`，均为底座历史包名，非独立 `apps/C11CarTool/`；ActiveLink 在 `.../cartool/link/`；车控核心在 `.../cartool/car/`：`CarCommands.java`、`CarControlManager.java`，Android 适配 `.../cartool/CarSettingsChannel.java`）
- 示例代码：`shared/C11Privilege/`

> 安全与合规：本项目仅用于技术研究与个人车机测试；车辆控制/发布类接口必须在驻车/台架/有人在场条件下逐项验证；不得把车友第三方地图/仪表工具当作本项目内容分发。

## 2026-12-22 16:55 一键安装引擎（0.9.0-rc.2 / v9）
- 新增 `InstallEngine` / `InstallActivity` / `/api/install`；更新中心下载校验后接入同引擎；支持 `.apk/.apk.1/.apk.1.1`、文件关联、模式 auto/upgrade/first/pm/adb/shell/system、双模式 + 系统确认兜底、签名/版本回读核验、3 秒 Toast 心跳 + 通知栏 1002 进度；底座前台常驻通知 1001 防杀保留。
- 详见 `docs/reference/INSTALL.md`、`docs/releases/C11Privilege-v0.9.0-rc.2.md`。
## 2026-12-22 17:20 车友反馈：native SOME/IP 1004/1005 延迟修复（0.9.0-rc.3 / v10）
- `handleSomeIp` native 分支在 c11d 不可用时后台触发 `C11dBootstrap.requestAsync`：首次仍 pump(~15s)，后续自动 c11d 加速；普通发布 UDP 不经过 pump。
- 文档补充：`docs/reference/SIGNALS_AND_CAR_CONTROL_USAGE.md` §3.1 延迟说明、`docs/reference/BOOT_ADB.md` 老版本/exp.8/当前版本差异与 G1 未复测说明。
- APK 2,685,852 B / SHA-256 `f476e520d9bd921cf93161f9083961cdd85e2964fbd5bb2a09bf20cf41b96e1a`；release 说明 `docs/releases/C11Privilege-v0.9.0-rc.3.md`。
## 2026-12-22 17:45 权限自检 + 缓存优先安装（0.9.0-rc.4 / v11）+ 助手 v4.6
- 新增 `SelfCheck`：主页「权限与安装自检 · 逐步指示灯」（存储权限+/sdcard/.c 真实探针、前台/防杀通知、安装进度通知、未知来源、c11d 特权通道、WRITE_SECURE_SETTINGS），支持单项修复/一键修复（系统运行时申请 + c11d 特权自修）。
- `InstallEngine`：来源先复制私有缓存 → 可选外部暂存 `/sdcard/.c`（失败不抛 EACCES，自动降级系统安装器）；读取权限错误/未知来源错误给出中文可读原因；`/api/install?op=preflight` 返回自检快照，`op=status` 附 selfCheck；`UpdateActivity` 未授权存储先申请，授权后自动继续安装。
- 更新页推荐卡片/二维码改指助手 v4.6；CarAdb 助手 v4.6 已内置本底座 rc.4（核对哈希一致）。
- APK **2,707,164 B / SHA-256 `e0aaea7c025fbeb7e27d3be2aa5239a4322b531742fa82018e74d8125a3eb60d`**；说明 `docs/releases/C11Privilege-v0.9.0-rc.4.md`。**未实车验证**（车锁/哨兵 ON）。
## 2026-12-22 18:05 全量 SOME/IP raw 透传（0.9.0-rc.5 / v12）+ 助手 v4.7
- 车友反馈：351 事件只有约 50 个进入 `signal.*/telemetry.vehicle`，其余丢弃无 raw。已新增 `ActiveLinkManager.publishRawSignal` 旁路：`VehicleSignalNormalizer.ingest` 对每个 `[MSG]`（351 CAN + WHEEL 12 键，含已映射/未映射）发布 `raw.someip.<evt>`（value=payload hex，extra={evt,len,data,bus,service,instance,group,u32/i32/double}）；只投递 `raw.*`/`raw.someip.*` 订阅者，不污染语义快照/遥测/replay/callback；`/api/state?source=raw` 最新值快照；`/api/link/status` counters.rawEvents；`ActiveLinkClient.subscribeRaw()`。
- 离线测试新增 `RawPassthroughTest` 21 项；`run.ps1` 共 **15 组全过**。
- 底座 APK **2,709,760 B / SHA-256 `3b116397d27cc00ad0fa885e278460be50bc28ead7c0811b7dd548a8699ec68c`**（v12/0.9.0-rc.5）；内置进助手 **v4.7（v10）** APK 21,912,111 B / `03d0a83a65fc9d21712cd75dd9e5f1c17875e34838be8242248044dcc90f75e5`（embedded base 哈希一致）。
- 更新页二维码/URL 指 v4.7；说明 `docs/releases/C11Privilege-v0.9.0-rc.5.md`、`docs/releases/CarAdbAssistant-v4.7.md`、`ACTIVELINK_V1.md` §9、`SIGNALS...USAGE.md` §6.1。**未实车验证**（车锁/哨兵 ON）。
## 2026-12-23 08:15 修复：启动自动预热 c11d + 修复按钮/等待式进度/权限自动补齐（0.9.0-rc.6 / v13）
- `C11dBootstrap` 新状态机 `statusJson()`（queued/extract/token/wait_lock/pump_start/probe/heal_permissions/ready/failed/storage_needed + attempt/elapsed/message/lastError）；c11d 就绪后自动 `SelfCheck.repairPrivileged` 授予存储/secure/unknown/mkdir。
- `PrivilegeService` 启动（HTTP 就绪+存储已授权）自动 `C11dBootstrap.requestAsync`；新装存储未授权等主页弹窗，授权后自动衔接。
- 修复 `SelfCheck` 特权项 `fixAction="c11d"` 但 `onFixItem` 只认 `"privileged"` 的 bug；`runPrivilegedRepair` 等待式每 0.8s 刷新进度（预热第 N/12 次·阶段·秒数），就绪后才调用 `repairPrivileged`，不再中途误报“未完成”；主页 `onResume` 自动自检/自动衔接、每 1.2s 轮询刷新、修复中持续显示阶段/耗时；完成后自动刷新 LED/提示。
- 构建：底座 rc.6 **2,720,272 B / SHA-256 `afe60d9e88eac418f5a09a8996886ac520da64451681dc16998f9d078059d8b8`**；助手 v4.8（v11）21,916,207 B / `0fb343e5…` 内置 rc.6 哈希一致；更新页二维码/URL 指 v4.8。**未实车验证**。
## 2026-12-23 15:30 H5 调试台占位（0.9.0-rc.7 / v14）
- `/debug` 直接打开返回“正在开发中”占位页（路由提前到 token 校验之前）；仅 `/debug?embed=c11cartool` 且当日 token 有效才返回原调试台。CarTool 已移除 H5/调试入口。
- APK **2,722,108 B / SHA-256 `c2446749097e202b5392a05401f258620e9110875f8a42be44b91a60b6495eaf`**；已内置助手 v4.9（21,920,303 B / `eb030eb7…`，哈希一致）；更新页/二维码指 v4.9。**未实车验证**。
## 2026-12-23 17:10 c11d 自动预热修复 + 诊断（0.9.0-rc.8 / v15）+ 助手 v5.0
- 根因：bootstrap 旧 `Sh.run(cmd, 30000L)` 让 pump 预算仅 30s，而 pump 内部含 df-run + logserver close(1.8s)/open(9s) + trigger + 最长 20s 轮询，30s 常未触发/刚触发即耗尽；旧代码丢弃 out/err，且 12 轮空等无反馈。
- 修复：60s pump 预算、最多 6 轮、每轮后额外探活 12s、明确 exit>0 命令失败提前停、pump busy 单独标注；记录每轮 channel/exit/failReason/耗时/输出尾部/探活。
- 主页自检新增“预热诊断”单行 + 【复制诊断】按钮（完整状态/token长度/c11d.bin大小/pumpBusy/最近轮详情/尝试日志/冲突提示，不含 token 明文）。
- `LeapmotorBridge.setAmbientLight`：RGB/a 夹取 0..255；返回 accepted/effectConfirmed:false/note（transact 接受≠肉眼生效；status 仅参考）。
- APK **2,730,932 B / SHA-256 `0da8acdd6e92006a2bd2f61cedfb081a4bf424950bedd61e131aebbbecc06b5f`**；助手 v5.0 **21,924,399 B / `9da83935…`**（v13，内置 rc.8 哈希一致）；15组离线测试过；**未实车验证**。
## 2026-12-23 17:45 c11d 诊断 hotfix（0.9.0-rc.9 / v16）+ 助手 v5.1
- 车友 rc.8 日志：每轮 pump 31s、exit=-1、exit_code_unknown、out 空无 marker、no_pong；token len48 正常，c11d.bin=asset。
- rc.9：`PumpChannel.lastStage()` 记录 df-run/close/open/trigger/outLen/marker；bootstrap 每轮日志与诊断追加 lastPumpStage；失败后 pump echo `C11_PUMP_PROBE_OK` 自检（echo 都失败→立即判 pump/DF/logserver 冲突）；`lastPingDetail` 记录 ping 具体错误（unauthorized/Connection refused/SocketTimeoutException 等）；lastPumpProbe；诊断文本/主页单行同步。
- base **2,733,640 B / 69c7c95ba9eb0fab056477788e2fed16ef965fb7ba30be755e23df8e01e931c1**（SUMS 013ca00d…）；助手 v5.1 **21,924,399 B / d2c8fb93da0ad9ad94468ad165b8541b3725fb43f93b33096d1850c9c20d0409**（v14，内置 rc.9 哈希一致）。未实车验证。
## 2026-12-23 19:00 实车修复：c11d 防自毁（rc.11 / v18）+ 11 个只读遥测字段
- **c11d 自毁链修复**：实车发现 c11d 由 pump exec 顶替 leap_logcat；后续任何 pump 的 logserver close/open 重启日志进程都会杀掉 c11d；一次探活瞬时 false 还会让 /api/exec 自动 bootstrap+pump 自毁。rc.11：C11dChannel.available 串行化/失败不缓存；Sh.run 90s 内拒回退 pump；/api/exec/native bootstrap 刚就绪 90s 宽限；SelfCheck 提示曾就绪后失联；诊断 lastReadyAt/lastOkAt/lastLostAt。
- 实车：安装 rc.11 启动 attempt=1 already_available；连续 5 次 /api/exec 全走 c11d 31–43ms，c11d pid11653/leap_logcat pid11564 不变；/api/info c11d=True。
- **行驶识别只读遥测**（5 分钟实车采集，1181 帧，122/363 raw、19 动态；见 03_逆向分析/fullpack_mine_20261223/drive_capture/）：新增 `throttlePositionRaw(1108)`、`tirePositionRaw(22100)`、`tirePressureKpaRaw(22107)`、`tireTempCRaw(22109)`、`outsideTempC(28110)`、`insideTempC(28158)`、`ptcOutletTempRaw(33110)`、`odometerKm(10103)`、`brakeLampCtrlRaw(9121)`、`adasAebModeRaw(14128)`、`adasLkaModeRaw(14130)`；全部只读，Raw 保留未完全标定语义。
- **CarTool rc.4**：能源页扩为 34 项显示新增字段；实车显示并随 raw 刷新（慢变字段事件到达才填充）。
- 发布：base **2,736,928 B / 54c13b922b7929f9754bdbb728a005fa1d5cffd6509330b0dd0f86b39b936bd5**；CarTool **3,077,004 B / c514f16dc20aedc49df840a7e6fbaef7c2bec8420d1e33dbbe9baf5d747853c0**；助手 v5.2 **21,924,399 B / 0f577b413f7bb22d66668e51ba96eb2373d414c12a873355a965782435c7e658**（v15，内置最终 rc.11）。15 组离线测试全过。未完成：冷启动复测、1004/1005/display2、氛围灯实测。
## 2026-12-24 09:15 发布：base rc.12（TPMS 按轮位）+ CarTool rc.7（1004/1005 修复 + overlay）+ 助手 v5.3
- **TPMS 手机核对与映射**：手机读数 左前222/6°C、左后214/8°C、右前222/6°C、右后225/7°C；有序 SSE 实测 pos2=214→左后、pos3=222→225→右后、pos0/222 与 pos1 温度6/压力事件稀疏=前轴；**pos0/1=前轴（常规 0=左前、1=右前，前轴左右待单侧对照）**；原始胎温比手机高约 1°C。
- base rc.12/v19：新增 `tirePressurePos0..3KpaRaw`/`tireTempPos0..3CRaw`（按 22100→22107/22109 归位）；保留 c11d 防自毁修复与 11 个行驶识别只读字段。构建 2,737,280 B / `7bbad7cb308f48e277ede27c4d3b7126d68265d81fe1aeda4eb76d682f348f0c`。
- **CarTool 1004/1005 发送失败根因**：`BaseClient.get` 的 `!p.contains("t=")` 被 `event=1004` 中的 `t=` 误判 → 不追加 &t= → `/api/someip` 401 → 返回 null → 显示失败；底座 native 实际未执行。修复为参数边界 `(?:[?&])t=`；rc.5/v72 已装车。**实车验证**：直接 native 1004/1005 单发/组合/恢复全部 success（约1s，pubinit notify 全过）；CarTool rc.6 UI 点 1004 成功（1167ms, success:true, audit exit0）；投屏启动 display2 DashboardActivity 成功，但普通 Activity 被 Kanzi 图层压底。
- **CarTool rc.7/v74**：新增 `DashboardOverlay`（display2 上 `TYPE_APPLICATION_OVERLAY`、createDisplayContext，加 `SYSTEM_ALERT_WINDOW`）按车友 CastTest 思路盖到顶层；停止 removeView + 1004/1005=0；能源页 42 项（+8 TPMS 按轮位）；修 native 详情 `通道=?` → 读 mode。构建 3,083,248 B / `bc9376a537fb86796699040960a37af8a48274799cc89716496329e86c2f3fae`。**车机 ADB 08:37 后掉线，overlay 实车视觉/恢复待复测**（安装后需 `appops set com.c11.cartool SYSTEM_ALERT_WINDOW allow`）。
- 助手 v5.3/v16（他人完成交互重构）：白名单多选器/全局包选择器/导航免坐标；本次将内置底座更新为最终 rc.12 并重编：**21,928,495 B / `498f7b6ed6ac043d778b329b7c4d251433fbef26b35df79a5dac5b95217f5ee9`**（内置 rc.12 哈希一致）；更新页/QR 指向 v5.3。
- 待办：冷启动完整复测；1004/1005 实际视觉与组合模式确认；overlay 实车验证；氛围灯 16/24 实测；TPMS 前轴左右单侧对照。