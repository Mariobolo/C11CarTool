# C11Suite 任务清单

> 版本 v1.0 · 2026-12-11
> **这是唯一的任务来源。每次会话前先看这里，结束后更新状态。**

状态：🔴 阻塞 / 🟡 待做 / 🔵 进行中 / ✅ 完成

---

## P0 — 阻塞性（不做就没法继续）

### P0-1 权限底座去 ADB 依赖 ✅

**问题**：`C11Privilege` 的 `Sh.run()` 默认走 ADB shell，形成循环依赖：
```
底座要权限 → 要 ADB → 要用户点授权 → 用户嫌烦
```

**违反**：`ARCHITECTURE.md` 原则 4「能力自足」

**目标**：底座主力通道用 leapmotor 域（通道1/2/3），ADB 仅兜底

**方案**：
1. 引入 `ExecChannel` 抽象层，按优先级选择通道
2. 优先级：BridgeServer(通道3) → leapmotor Binder(通道1) → ADB(通道4) → 本地(兜底)
3. 返回值加 `channel` 字段，让调用方知道用的哪条

**依赖**：P0-3（通道3需先打通）

**验收**：断网/未授权 ADB 时，底座的核心 API 仍可用

---

### P0-2 实现 `/api/exec` 通用命令执行 ✅

**问题**：底座现在没有通用命令执行接口，C11Media 拿不到它需要的 6 条命令能力

**目标**：在 `PROTOCOL.md` 定义的格式实现 `/api/exec`

**要求**：
- 不做命令白名单（用户决定对第三方开放完整权限）
- 记录审计日志（谁调了什么、耗时、结果）
- 危险命令标记 `dangerous: true`
- 返回 `channel` 字段

**依赖**：P0-1（通道选择逻辑）

---

### P0-3 打通通道3（BridgeServer / leapmotor_service）❌ 已判定不可行

**结论（2026-12-12 sepolicy 实测）**：此方案被 SELinux 硬限制堵死，**不再尝试**。

```
/system/bin/app_process64 → u:object_r:zygote_exec:s0
sepolicy 只给 leapmotor 对 system_file 的 execute_no_trans
⇒ leapmotor 无权限执行 app_process
⇒ bridge.dex 方案不可行
```

**已完成的部分**（有独立价值，保留）：
- ✅ IpSec SPI/socket/transform（含 `setIpv4Encapsulation`）
- ✅ dfx 页缓存写全套（TLS 修正、无锁、段内落点、hook 目标修正）
- ✅ **秒级触发 + shellcode 执行**（见 P0-5）

**废弃**：EXEC Binder 通道、BridgeServer 服务注册。

---

### P0-4 上机验证无锁版 shellcode ✅

2026-12-12 已验证通过。详见报告 83-290。

---

### P0-6 完整 root（★ 核心：找一个合适的 syscall）🔴

**目标**：从受限 root（leapmotor 域 uid=0）升级为内核级完整 root。

**★★★ 第三方关键提示（2026-12-12）**：
> "从始至终，都是差一个合适的 syscall"

**准确含义**（报告 96）：
```
DF 页缓存写 → 任意页缓存写原语
→ 缺一个 syscall，把【页缓存可控数据】放到【内核栈关键位置】
→ 才能改写 cred / selinux_enforcing → 完整 root

第三方原话（报告 171）："pselect6 等栈覆盖 syscall 在零跑内核失效"
⇒ GhostLock 的 pselect6 路线卡住，需要找替代 syscall
```

**已排除**：
- ❌ insmod：`CONFIG_MODULE_SIG_FORCE=y`（kernel_la_ikconfig.txt）
- ❌ QEMU 验证：`-M virt` 平台不对，无 QNX/高通环境，验证无意义
- ❌ 重新扫内核找原语：报告 02 教训（凭空扫 rt_sigreturn 方向错了）

**已有资产（全部验证可靠）**：
- ✅ kernel.elf（真实车机内核 4.14.156-perf，28MB）
- ✅ target.h 偏移 51/51 匹配 kernel.elf（报告 04）
- ✅ 完整 GhostLock PoC + preload_c11_clean.so（C11 适配）
- ✅ 开源 4.14 参照：ghostlock-aresin（ghostlock_ref/，24 文件）
- ✅ DF 秒级通道可作执行平台（P0-5）

**真正待做（离线分析）**：
1. 查 INDEX + 第三方资料，列出【已验证失败】的 syscall 清单
2. 反汇编 kernel.elf，找能把文件页数据拷到内核栈的 syscall
3. 候选：recvmsg/sendmsg、rt_sigreturn、keyctl、sendmmsg...
   （★ 必须先查历史，不能凭空扫——报告202教训）
4. 判断标准：用户态数据来自文件映射页 + 栈上深度合适 + 4.14.156 未禁用
5. 找到后再上机验证一次

**详见**：报告 96, 295, 294, 203, 171

---

### P0-5 ★ 秒级 root 能力（已打通，待增强）🔵

**现状（2026-12-12 实测）**：

```
触发 syncLog → shellcode 执行：< 1 秒（原 15 分钟，提升 900 倍）
shellcode 在 leapmotor 域（uid=0）执行
```

**已验证能力**：
| 能力 | 证据 |
|---|---|
| 写任意 exported_system_prop | `device_msg=SHELLCODE_RAN` |
| 执行 toybox 178 个子命令 | `cp /sdcard/bridge.dex /sdcard/c11dex` 成功 |
| 读 /sdcard | ✅ |
| 写 /sdcard | ✅ |

**sepolicy 判定（离线分析）**：
| 方向 | 可行性 | 原因 |
|---|---|---|
| `runcon` 切域 | ❌ | leapmotor 无 `dyntransition` |
| `chcon` 改标签 | ❌ | 只对 device relabel，sdcardfs 不行 |
| `mount` | ❌ | 无 filesystem 权限 |
| **`sh -c`** | ✅ **可执行** | `shell_exec` 有 `execute_no_trans` |

**★ 下次上机第一优先（离线已备好）**：
```
测试 sh -c 执行任意命令：
  用 dfx_sh_sdcard.bin（已备份在 _private/dfx_backup/）
  脚本：id > /sdcard/c11whoami.txt; setprop persist.sys.vendor.device_msg SH_OK
  验证：/sdcard/c11whoami.txt 出现且含 uid=0
```
之前 `sh -c` 失败的根因是**重定向到 /data/local/tmp 无写权限**，不是 sh 不可执行。

**执行流程（约 10 秒）**：
```bash
curl ".../api/df-run"                        # 打 hook
curl ".../api/logserver?op=close"            # 停旧进程
curl ".../api/logserver?op=open"             # ★ 新进程才加载 hook 后的库
curl ".../api/leap-bridge?sync=system_log_service"   # 触发（<1秒）
```

**成功标志**：`leapmotor_service` 出现

**失败排查**：
- `exit=139` → dfx 二进制不对（应为 2,238,896 B）
- `bind failed` → 端口冲突
- 无输出 → 检查 shellcode 变体

---

## P1 — 核心功能

### P1-1 C11Media 重建 ✅

**来源**：`C11方控增强-v1.8.apk`（`com.c11.wheelbridge`）反编译产物

**实测规模**：55 个 smali，约 270KB
- `NLService` 48KB（通知监听）
- `BridgeService` 26KB（方控桥接）
- `PlayerStarter` 28KB（播放器启动）
- `MediaOverlay` 13KB（悬浮显示）
- `Prefs` 27KB、`AdbClient` 26KB、`MainActivity` 18KB、`AudioInfo` 12KB

**关键发现**：Shizuku 只出现在 `Shell`(8处) 和 `MainActivity`(6处)

**分阶段**：

| 阶段 | 内容 | 工作量 |
|---|---|---|
| 1 | 搬迁 5 个零依赖类（NLService/BridgeService/PlayerStarter/MediaOverlay/Prefs），改包名 | 0.5 天 |
| 2 | 重写 `Shell.run()` → 走 `/api/exec` | 0.5 天 |
| 3 | 重写 `MainActivity`（删 Shizuku UI）| 0.5 天 |
| 4 | 用我们的 `AdbClient` 替换它的（我们修了 4 个根因）| 0.5 天 |
| 5 | 删 40 个 Shizuku 类 | 0.2 天 |

**依赖**：P0-2（需要 `/api/exec`）

---

### P1-2 C11Dvr 基础对接 ✅（取帧待上机）

**现状**：28 个 Java 类已复制，包名还是 `com.c11.cartool`

**待做**：
1. 改包名 → `com.c11.dvr`
2. 对接 C11Privilege（取帧需要 HAB 权限）
3. 补 jniLibs（3 个相机 so）
4. **第三人称视角**（需 lp_around 权限，依赖通道3）
5. 上机验证

**依赖**：P0-3（第三人称需权限桥）

---

### P1-3 ADB 客户端（可选通道，已修 4 根因）🟡

**现状**：修了四个根因，最后一个（SHA1 ASN.1 头）待上机验证

**四个根因**：
| # | 根因 | 状态 |
|---|---|---|
| 1 | `ClassCastException`（私钥强转）| ✅ |
| 2 | 认证状态机单步 | ✅ |
| 3 | 公钥 payload 格式 | ✅ |
| 4 | 签名缺 SHA1 ASN.1 头 | ✅ 待验证 |

**定位**：不是底座主力通道（见 P0-1），仅作调试/PC 工具用

**若仍未解决**：对比 `DevOculus-Meta-Quest/AdbLib-Google-PlatformTools`

---

### P1-4 修复 C11Media NLService.scanSessions() ✅

> 2026-12-12 现场已从 smali 还原并验证通过（报告 299）：媒体元数据/播放器识别正常。本条关闭。

**发现（2026-12-12 上机，报告 98）**：
```
C11WHEEL: update fail: java.lang.UnsupportedOperationException:
Method not decompiled: com.c11.media.NLService.scanSessions(Context):Scan
```

**原因**：jadx 反编译失败，Java 里是抛异常占位；原 smali 有完整实现：
`_private/fangkong_ref/decomp/smali/com/c11/wheelbridge/NLService.smali` L693。

**待做**：从 smali 手工还原 `scanSessions()`，返回 `Scan` 对象（hasPlaying/playingPkg/hasAny/anyPkg）。

**已验证的其他部分**：
- ✅ C11Media 装/启动成功
- ✅ Shell 对接底座成功（`exec[priv]` 日志证明）
- ✅ 通知监听绑定成功（用 `cmd notification allow_listener`）

---

### P1-5 C11Dvr native so 路径 🟡

**发现（2026-12-12 上机）**：
```
run-as com.c11.dvr ls lib/arm64/ → No such file
日志只有 CamTest: dumpFrameCount 0，未触发 QCarCamJni probe
```

**原因**：shellinstall 安装 APK 时不解压 `lib/arm64-v8a/`（已知限制）。

**待做**：把 3 个相机 so 放 assets 运行时释放，或单独 push 到私有目录。

---

## P2 — 重要

### P2-1 鉴权（开放模式，已按用户决策实现）✅

**当前**：`?t=c11debug` 硬编码

**用户决定**：对第三方开放完整权限，重点不是拦截而是审计

**方案候选**：
- A. Unix Domain Socket + `SO_PEERCRED`
- B. HTTP + 审计日志
- C. 强 token（每次启动随机）

**依赖**：P0-1

---

### P2-2 HAB App 内直连（Dvr 取帧优化）🟡

**现状**：`run-as` + 外部进程 `xp_capture`（4路25FPS 已验证）

**目标**：App 内 JNI 直接调 `libais_client.so`

**卡点**：linker namespace
```
dlopen 外部 .so → "not accessible for namespace classloader-namespace"
```

**已做修复**（待验证）：
- `qcarcam_init_cfg_t cfg = {.v=0x40001, .mm_id=0x406}`（实测 v=0x40001 才成功）
- `dlopen` 用裸库名（走 classloader-namespace）
- 三个 so 放 jniLibs

**验证**：调 `/api/qccam-probe` 看 `initializeRet` 是否变 0

**★ 性能说明**：HAB 零拷贝（`habmm_export/import + mmap`），性能几乎无影响。当前开销在"进程间"，不在 HAB 本身。

---

## P3 — 优化 / 长期

### P3-1 主 App 重构 🟡

**用户要求**：重构新程序，复用原代码，架构清晰

**现状**：C11CarTool 是复制粘贴原工程，不是重构

**目标**：按模块拆分
```
ui/        仪表盘、页面
control/   车控
diagnose/  诊断
car3d/     3D 车模
```

**优先级**：后期进行（用户明确）

---

### P3-2 文档体系 ✅

- [x] `docs/README.md`
- [x] `docs/ARCHITECTURE.md`
- [x] `docs/SPEC-PRIVILEGE.md`
- [x] `docs/PROTOCOL.md`
- [x] `docs/WORKFLOW.md`
- [x] `docs/BACKLOG.md`
- [ ] `docs/PROPOSALS/README.md`
- [ ] 各应用 README 对齐规范

---

## 已完成（近期）

| 日期 | 内容 |
|---|---|
| 2026-12-11 | 四应用独立部署 |
| 2026-12-11 | 权限桥三服务打通 |
| 2026-12-11 | IpSec SPI/socket/transform 全通 |
| 2026-12-11 | 页缓存写成功 + hook armed |
| 2026-12-11 | 熔断机制（5 层防御，7 场景验证）|
| 2026-12-11 | dfx 纯静态编译（修 SIGSEGV）|
| 2026-12-11 | 无锁版 shellcode |
| 2026-12-11 | ADB 第四根因（SHA1 ASN.1 头）|
| 2026-12-11 | 规范体系建立（docs/）|

---

## 主动接口（推送/订阅）—— 当前缺失，待排期

> 2026-12-15 盘点（报告 329/330）：底座目前**只有被动接口**（调用→执行→短返回）。
> 没有任何 webhook / SSE / WebSocket / 长轮询 / `/api/events` 事件订阅端点；
> `SystemSdkBridge` 虽有 `TX_REG_CARSTATUS_CB(8)` 常量但 `/api/vehicle` 未暴露回调；
> `/api/wheel` 的 `handle()` 目前只有 `?test=` 手动触发，无真实事件源订阅回调。
> 规划见 `BASE_CAPABILITIES.md` §6（v0.3.0 按键事件推送 / v0.4.0 多应用并发订阅），尚未实现。
>
> **前置条件**：先证实 SOME/IP 事件能稳定收到（`SdSubscriber` / 离线编好的 `c11sub` 待上机验证），
> 再做底座推送。这是「主动接口」能否落地的关键卡点。

---

## 任务统计（2026-12-15 校正）

| 优先级 | 总数 | 完成 | 进行中 | 阻塞 | 待做 |
|---|---|---|---|---|---|
| P0 | 6 | 3 | 1 | 1 | 1 |
| P1 | 5 | 1 | 0 | 0 | 4 |
| P2 | 3 | 1 | 0 | 0 | 2 |
| P3 | 2 | 1 | 0 | 0 | 1 |

> P0 明细：P0-1 ✅ / P0-2 ✅ / P0-3 ❌废弃 / P0-4 ✅ / P0-5 🔵 / P0-6 🔴阻塞。
> P1 明细：P1-1 ✅ / P1-2~P1-5 🟡（P1-4 本次已关闭，仍列统计内）。
> 主动接口（推送/订阅）为新识别缺口，待正式排期，暂不计入上表。

---

## 变更历史

| 日期 | 变更 |
|---|---|
| 2026-12-11 | 初版：P0-P3 共 11 个任务 |
| 2026-12-15 | 校正任务统计（原"P0 完成 0"与实际不符）；P1-4 关闭；新增"主动接口缺失"章节 |

---

## 2026-12-17 新增待办（底座收口与仪表/飞屏工具）

> 源起：exp.3 发布完成、vsomeip 动态订阅打通、常驻 daemon 已做可行性验证；车友分享 7 个仪表/飞屏文件已归档（内部知识库 `归档_分享包\_SHARE_仪表与飞屏_20261217`，含 `MANIFEST.md`）。

| 编号 | 优先级 | 状态 | 任务 | 验收/备注 |
|---|---|---|---|---|
| T-01 | P0 | ✅ | 发布 **C11Privilege v0.1.2-exp.3**（更新中心+动态 SOME/IP+预编译资产/构建文档），GitHub/Gitee 双平台 | 已发布 tag `c11privilege-v0.1.2-exp.3`，APK 2,421,770 B / SHA256 `6d34caa7…0b03`；车机 update 检测 UPDATE_AVAILABLE→安装后 UP_TO_DATE |
| T-02 | P0 | 🟡 | vsomeip 订阅常驻化接入底座：daemon 启动/停止/自检/日志轮转/缓存快照；`/api/state` 不再每次 20s pump 冷启动 | leap_f10 setsid 已实测后台存活（804 MSG/277 unique/45s）；需封装进 `VSomeipSampler` 并保留采样兜底 |
| T-03 | P0 | 🟡 | `/api/wheel` 接入真实 WHEEL 事件源（服务 4353/20737/18176，12 键）并限频/防抖，替换仅 `?test=` 模拟 | 复用常驻 vsomeip 客户端；按键动作 pass/forward/custom 需实车确认 |
| T-04 | P0 | 🟡 | 星仪 C11 仪表盘数据桥：在 `127.0.0.1:35711` 提供只读 TCP `C11/1` JSON 快照（5~10Hz，≤8192B/行，1.5s 失效） | 仅只读；需把底座动态值转成 P/R/N/D/物理量/布尔等；导航/媒体/胎压等缺失字段先留空或后续补；严禁把原始 CAN 帧直接送入 |
| T-05 | P1 | 🟡 | 车友仪表盘资料：**仅本地归档与研究**（星仪源码/README、全屏仪表、仪表接管）；不发布到 GitHub/Gitee。未来研究成熟、实车验证后再决定处理 | 资料已入内部知识库 `_SHARE_仪表与飞屏_20261217`；本地曾用 SDK34 重编出星仪测试 APK（SHA `2d182a49…`，CN=Xingyi Local Test，与原 README `a429…` 非同包），仅留作本地研究；`仪表接管` v1.0 与 README v1.3-native 差异待确认；此前误发布的 Release/tag 已撤回，后续不再上传 |
| T-06 | P1 | 🟡 | 车友导航飞屏三款地图（高德飞镜/BYD Map/百度小迪飞屏）：**仅本地归档与研究**，不上传、不发布；以后研究好再评估 | 三款 APK 已完整归档并校验（见 `_SHARE_仪表与飞屏_20261217` / MANIFEST）；此前误上传的 GitHub/Gitee Release 与 tag 已撤回（Gitee/ GitHub 大文件不再传）；第三方修改版版权/权限/风险已标注，不集成进底座、不再对外分发 |
| T-07 | P1 | 🟡 | 底座安全与接口：**所有 HTTP 接口统一强制 token**（当前开放模式待收紧），后期白名单制；`/api/exec` 调用方校验/白名单/审计；`/api/someip` 发布/控车必须允许列表 + 风险分级，禁止任意 event/value；`/api/settings?set=` 或由 CarTool 本地直写 | 保护底座高权限入口；控车测试必须人工在场、逐项确认；白名单/风险分级后期逐步落实；**纠正**：Settings.Global 写已有 CarTool/DirectVehicleControl 路径（WRITE_SECURE_SETTINGS 由静默 ADB pm grant），不是不能写，底座只是尚未端口化 |
| T-08 | P1 | 🟡 | 351 条信号剩余 74 条按服务分组（ICU/WHEEL/REMOTE 等）接入与解码扩展；4,529 CAN opcode 中文名覆盖 | 实测 277/351 收到、payload 长度 100% 匹配；double 已是物理量不可套 raw×系数 |
| T-09 | P2 | 🟡 | C11CarTool 走底座 P0 迁移；DVR M2 断流恢复/60min 烤机 + SAF 路线（先确认外置卷识别：硬件/OTG/exFAT/挂载方式）；C11Media 依赖底座接口 | **DVR 决策（修正）**：不自动降级写内部存储；外置卷能识别则优先外置+SAF；**若系统确实识别不到存储，SAF 仍放开给用户选择目录（含内部/外置），选择后查询可用空间，空间太小则警示用户**（由用户决定，不搞完全禁止）；仍保留小空间/系统设计缺陷/配额清理风险提示 |
| T-10 | P0 | 🟡 | **C11 ActiveLink 主动接口标准（事件推送 + 规则联动 + 反向调用）**：常驻 vsomeip daemon → 底座语义事件 → 应用 `POST /api/link/register`（带 token、appId、subscriptions、callbacks）→ 持久 SSE/TCP 一对多流（event/telemetry/invoke/心跳/seq 续传）；规则触发动作/调用车友注册 handler | **注册管理**：不是永久注册表；仅内存易失登记 + 租约 TTL（如 30~60s，心跳续租，超时/断开即注销并释放队列）；每 appId 限一会话/总量上限/订阅数与 rateHz 上限；未接 token/未列入白名单或超限拒绝；无持久死记录、重启后清空由 SDK 重注册；`/api/link/status` 可观测。先只读事件+通知，控车写入需白名单/风险分级；WHEEL+CAN 媒体键统一事件总线去重 |
| T-11 | P1 | 🟡 | **静默 ADB / 自授权通道恢复**：按用户确认纳入底座开机启动序列（SafetyFuse 一次性/延迟/失败不重试下 pump `setprop persist.sys.leap.wifiadb 1`）→ 标准 ADB 客户端连接 `127.0.0.1:5555`（shell uid=2000，复用持久 key，一次授权长期记住）→ 修复 `/api/grant`/`AdbTananaevChannel`；支持 `pm grant`/`appops`/`settings`/`am`/`input` 等 ADB 权限内命令；底座新增 `/api/settings` 写（利用 WRITE_SECURE_SETTINGS 等） | 纠正：静默 ADB 已验证（属性 exported_system_prop；08:57 复查 wifiadb=1、adbd shell 运行）；pump 直接执行 pm/appops 失败≠ADB 通道不可用；重启后 init 会重置 wifiadb=0，由开机启动流程重新启用；高风险命令需 token/确认/白名单；ADB 客户端为标准协议（AdbClient/AdbClientTananaev） |
| T-12 | P1 | 🟡 | **底座防杀/自启/存活**：WebServer/事件总线迁入前台 Service（持续通知、START_STICKY、stopWithTask=false）；BootReceiver 开机拉起（受 SafetyFuse 约束）；引导加入电池优化白名单；AlarmManager/JobScheduler/原生 daemon 心跳监控；底座被杀后由 daemon 通过静默 ADB 尝试 `am start-foreground-service` 拉起 | 用户手动清理器测试会杀 App；原生 vsomeip daemon（setsid/PPID=1）可继续采集；普通 App 无法对抗系统 force-stop，需三层防护并实机验证 |
| T-13 | P1 | 🟡 | **统一信号注册表/数据覆盖与 UDS 补缺**：建立 canonical signal registry（source/quality/stale/verified 状态），明确 351 表收到的 277 条与未收到的 74 条、Settings 22 项兜底、UDS 网关（192.168.1.1:30086）补缺范围；行动：实车抓 WHEEL+CAN 媒体键对比决定去重/主备；核查电机电压/动能回收功率等持续量来源 | 当前接口数据**不保证完整**：不编造缺失值，返回 null/unavailable+原因；SOME/IP 优先，Settings 缓存/兜底，UDS/Binder 仅补缺；写入按实测最短可用路径（SOME 优先的既有结论） |

### ActiveLink 注册/租约默认值（2026-12-18 定稿）
- **租约 TTL 默认 60s**；客户端 **每 15s 重新 POST 同一个 /api/link/register** 即续租（带 clientId+sessionToken；不带则新建）；响应返回最新 expiresAt/leaseTtlMs/nextRenewMs，TTL 重置为 60s；同一个接口兼顾新注册/续租/更新 subscriptions+callbacks。
- 剩余 **10s** 时服务端经当前 SSE 发 lease_expiring 通知（带 remainingMs、renewUrl）；若到 TTL 仍未续租：发 lease_expired 并关闭流、注销、释放队列与回调（不保留死注册）。
- SSE 断线给 **5s 重连宽限**（同 clientId+sessionToken 可在宽限内重连续租恢复）；超过宽限或 TTL 先到即清理；主动退出可 POST /api/link/unregister。
- 仅内存登记；总客户端默认上限 32、每 appId 1 个活跃会话、每客户端订阅数上限 32、连续流 ateHz 默认 5~10Hz、上限 20Hz；超限拒绝并审计；/api/link/status 可查 TTL/队列/丢弃数。
- 实车抓 WHEEL+CAN 媒体键动作：下次非远程上机再做；先按统一事件总线 + 底座去重方案实现。
### ActiveLink v1 离线进度（2026-12-18）
- ✅ 规范 docs/ACTIVELINK_V1.md + 最小客户端 docs/examples/ActiveLinkClient.java。
- ✅ 服务端核心 com.c11.cartool.link.ActiveLinkManager（租约/续租/宽限/限额/事件+通配+invoke/遥测过滤/状态）+ MiniJson + HTTP/SSE 路由 /api/link/*（强制当前 token）；离线单测 + mock 客户端测试通过，debug APK 构建通过（未安装）。
- ✅ 语义归一化 VehicleSignalNormalizer：turn/hazard/fault.*/gear 原始值/遥测解码首批已实现，待真实 daemon 桥接与实车确认（P/R/N/D、双闪组合）。
- 🟡 待上机/后续：native daemon→底座 loopback 事件传输、常驻 vsomeip 接 WHEEL、开机静默 ADB/防杀、全接口 token/白名单收口。
### ActiveLink 上机实测进度（2026-12-18 11:45）
- ✅ 新 APK 已装车并验证：token 401/注册/SSE hello/ping/15s 续租(重置60s)/lease_expiring(剩余10s)/lease_expired+清理/unregister/status；设备实测记录见 docs/ACTIVELINK_V1.md §9。
- ✅ 新增 ActiveLinkFeedServer（127.0.0.1:18093，/api/info 返回 linkFeedPort）+ native leap_link（内部 _someip_build/leap_link.cpp，pump setsid 常驻，订阅 CAN 36931/36932/17424 351 事件并回环推送）：哨兵休眠下 872 MSG/60 unique（电池电压/电流/电机相电流/周期量），ActiveLink 9s 收到 46 帧真实遥测；合成原始事件注入验证 event(signal.turn left/off、signal.fault.esp on/off)+invoke onTurn 实时推送均通过；测试后已停 daemon 并清理 /dev 与 sdcard 临时文件。
- 🟡 待办：leap_link 纳入底座启停流程/开机受控自启；WHEEL 多服务订阅与真实按键抓取（唤醒/非远程上机）；loopback 握手鉴权；哨兵休眠期真实离散事件/自动哨兵状态机与原生哨兵触发需后续受控验证。