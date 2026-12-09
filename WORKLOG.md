# 工作记录 · 2026-10-20（v0.3.27）

> 实车诊断轮：六项反馈全部定位根因并修复。本次为「实车验证 → 按反馈收口」的第 1 批代码改动。

## 实车诊断结论（ADB 直发实测）
- **TTS 通道实测通**：`am startservice -a com.iflytek.autofly.TtsService … --es operation PLAY --es text …`
  完整链路（TtsService startSpeak → TtsPlayer onTTSPlayBegin → requestAudioFocus），用户实车听到播报。
- **车窗通道实测通**：`am broadcast -a com.iflytek.autofly.handMessage …` → HandPlatformMessageReceiver 收到
  → SpeechSomeIP 1101=4 → **21181=10→40**（副驾车窗执行并被 C11CarSomeIp 回报）→ sendToSpeech 播报。
  → **App 内失败根因 = 语音服务瞬时忙（busy）+ 高频并发（滑块连拖/连点）**，非命令错误。
- **ADB 弹窗根因**：`adb root` 被拒（production build），`/data/misc/adb/adb_keys` 无 root 写不进
  → 每次连接都当新密钥弹授权；唯一可行缓解=无障碍自动点“始终允许”。
  **但 `adb_auth_auto` 默认 false（用户不知道/没开）** → 弹窗没人点。
- **多屏启动失败根因**：选的是普通 launcher activity，`am start -n … --display N` 被拒
  （Error type 3 / SecurityException，activity 不存在或未导出）；原车高德副屏/仪表入口
  （SecondActivity=`.ui.second.activity.SecondActivity`、ThirdActivity→`.ui.dashboard.DashboardActivity`）
  需 action/组件上下文。实车 display 2 已有第三方桌面在跑（副屏输出可行）。
- **数据缺口**：Kanzi 未订阅车身/档位/限速域 → event 1110/xml gear 常缺；settings 现成键
  `gear_level=2` 可直接读（P/R/N/D 值域待标定）。

## 修复清单（六项）
1. **车窗“正忙/不支持”** → VehicleController 新增统一语音串行队列（单线程）+ 同键 800ms 去抖
   + 失败 600ms 后重试 1 次 + `lastVoiceError()` 诊断（车窗/空调/TTS 等语音家族命令全走队列）
2. **ADB 弹窗** → `adb_auth_auto` 默认改 true；无障碍弹窗按钮中英文双匹配
   （始终允许 / Always allow / 允许 / Allow），未开启无障碍时辅助页状态行明确提示
3. **TTS 失败提示** → 失败时 Toast 显示 `lastVoiceError()` 具体原因（不再笼统“见日志”）
4. **多屏启动失败** → `startOnce` 解析 am start 输出给明确原因（type 3/无权限/未找到/无法解析）
   + 失败 Toast 常驻展示真实错误
5. **数据缺档位** → DashboardRepository 接入 settings `gear_level`（raw 展示+待标定），
   信号清单新增“档位(settings)”行；Kanzi 未订阅域留待 SOME/IP 订阅（下一轮）
6. **转向灯 360** →（沿用 v0.3.26 多通道：XML 转向灯 + SomeIP 38697-38702 + MacroDroid 兜底，
   实车未触发则下一轮抓 eventId 标定）

## 构建与交付
- 本机重建 gradle wrapper（7.6.4，便携 JDK17 编译）；`assembleDebug` BUILD SUCCESSFUL
- versionCode 32→33 / 0.3.26→0.3.27；APK：`app/build/outputs/apk/debug/app-debug.apk`
- commit 已推送 main（Mariobolo/C11CarTool，SSH over 443）

## 待实车验证（上机清单）
1. 无障碍开启后，重连 ADB 弹窗应被自动点“始终允许”（看 C11Assist 日志“授权自动确认 成功”）
2. 主界面四窗滑块连续拖动：不再“正忙/不支持”，偶尔失败 600ms 自动重试
3. TTS 输入框播报失败时：Toast 显示具体原因（ADB 未连/命令失败/服务忙）
4. 多屏启动失败时：Toast 给出真实原因（活动不存在/无权限等）
5. 档位：settings gear_level 值域标定（P/R/N/D 与数值对应，下次挂挡时记录）
6. 数据仍缺的（电量/里程/车门）：Kanzi 未订阅域，等 SOME/IP 订阅（libsomeip 桥）轮次

---

# 工作记录 · 2026-09-27 ~ 09-28

> 两日集中开发记录：代码审查 → 三批修复 → 日志体系。各批细节与撤回指引见
> `FIXES-20260927.md`、`FIXES-20260928.md`；代码内统一标记 `[FIX]` / `[FIX-20260927]` / `[FIX-20260928]`，
> 全局检索 `grep -rn "\[FIX" app/src/main/java` 可列出全部改动点。

## 提交
| 提交 | 内容 |
|---|---|
| 58e7688 | v0.3.10 毛玻璃主题 + 仪表/波形/滑块 + 语音释放 + 播放器/方控（原基线） |
| 340e993 | 审查修复（P0×2/P1×11/P2×10）+ 日志体系 LogStore + 可靠性专项（时好时坏 5 根因）+ 强项令清理 |
| bce5b51 | 上机反馈 11 件功能问题（空调模式/空调界面/阅读灯/折叠/警示音/座椅/循环自动/壁纸/开关合并/全屏/门盖记忆） |

## 亮点改动
- **日志体系**：`/sdcard/Download/C11 车控/` 双日志始终落盘（`yyyyMMdd_logcat` + `yyyyMMdd_软件名_log`，
  同名续写、断点恢复、700MB 超限删最老）；崩溃/报告/导出全部同目录
- **可靠性**：putGlobal 回读重试、读取补读、DashboardRepository 去 interrupt 化、
  WorkbenchTest 线程本地判定（并发不串味）、setTests 全量状态还原
- **安全**：MainActivity exported=false、弹框生命周期守卫、无障碍点击防呆、LogExport 前缀白名单
- **体验**：开关合并 + 🟢/🔴/⚪ 状态点、全屏、门盖状态记忆、自动壁纸、空调模式中文标注

## 待实车确认（详见 FIXES-20260928.md）
1. 空调模式"3"的语义（口述"制冷"与 1 重复，疑除湿/强冷）
2. 语音实体名（座椅/后视镜/行人警示/阅读灯）逐个点试，无效报名字换候选
3. 内外循环"自动"=2 是否真实生效

## 后续建议
死代码处置决策（desktop/CarControlFragment/media/）、MainActivity 生命周期治理、
WebServer 鉴权与请求体上限、VehicleParams 结构化（String[][]→ParamDef）。

---

# 工作记录 · 2026-10-16（v0.3.17）

## 背景
参考公开的零跑 CAN 诊断程序信号表（signals.json，2534 信号全集），
内含零跑官方 SOMEIP 信号全集 `signals.json`（2534 个 eventId→信号名映射），
已解析存档至 `D:\Stu\Android\analysis\can_probe_reference\`。

## 信号表修正（用户 signals.json 权威对照）
- **1108 = VCU_THROTTLEPOSITION（油门踏板位置）** ← 旧映射"车速"错误
- **11166 = ESCI_VEHICLESPEED（车速）** ← 旧映射"制动踏板开度"错误
  （实车抓取 11166≈35-36 正是车速 km/h，与信号表吻合）
- 新增转向灯：38697-38699=BBCM_LEFT_STEERLAMP1-3、38700-38702=BBCM_RIGHT_STEERLAMP1-3
- 新增限速：1145=VCU_SPEEDLIMITEDSTS、1148=VCU_SPEEDLIMITEDVALUE
- 新增双闪：9108=BCM_HAZARDSWTSTS

## 代码改动
- `LogcatVehicleSource.java`：修正 1108/11166 定义 + 新增 9 个信号定义
- `DashboardRepository.java`：车速改取 `event(11166)`（ESCI 权威），XML speed 兜底；
  1108（油门）不再兜底车速
- `app/build.gradle`：versionCode 22→23，versionName 0.3.16→0.3.17

## 待上机验证
1. 打转向灯时 38697/38700 是否置 1（360 触发链路可用）
2. 限速值 1148 单位与语义（km/h？）
3. 11166 车速显示正确（不再显示油门值）
4. 9106/9107（旧"左转灯/右转灯"猜测映射）与权威 38697/38700 并存，实测择一

## v0.3.28 — 车机原生摄像头（QCarCam/AVM）机制接入（2026-10-25）
- 车机摄像头通道：QCarCam 原生直采（libais_client.so qcarcam_* + cam_enum/cam_probe/xp_capture）+ AvmCtrlManager 反射控制
- 引擎资源并入 assets/qccam/{bin,lib}（6 文件）
- 新增 QCarCamEngine（释放/枚举/标定/单路录制，ProcessBuilder+LD_LIBRARY_PATH+超时）
- 新增 AvmCtrlReflect（getInstance + switchAngle/rotate3D/enableTrack/enableTs）
- CamPreviewActivity 增加 QCarCam 直采区 + AVM 控制区
- 分析文档：docs/20261025-车机原生摄像头机制分析.md
- versionCode 34 / 0.3.28

## v0.3.29 — 全面去标识 + 路线图建立（2026-12-08）
- **去标识整改**（公开发布要求）：清理全部第三方人名/项目名/包名引用，共涉及
  源码 5 文件、文档 6 文件，最终 `grep` 复检 **0 命中**
  - 摄像头相关：统一改为「车机原生摄像头通道 / AVM 原生通道」
  - 信号来源：统一改为「实车日志实测 / 全车信号名清单」
  - 「用户」替代所有作为读者义的旧称
  - 保留 `strCarVoiceCustom` 等车机系统真实键名（改名会导致功能失效）
- **新增 `docs/ROADMAP.md`**：系统化记录规划中/未完成工作（11 项任务，分 P0-P4）
  - P0：UDS 诊断通道接入（含完整协议规格与 15 项可读参数）、SOH 瓦片去占位
  - P1：数据源抽象融合、权限自检一键授权、静默 ADB 一键安装
  - P2：二维码文件上传（配置/壁纸/安装包，含异化后缀识别）
  - P3：3D 模型替换（受阻待资料）、QCarCam JNI、完整行车记录与哨兵
  - P4：车控功能补全、未打通通道记录
- README 增加 ROADMAP 入口
- versionCode 35 / 0.3.29
- APK: C11CarTool_v0.3.29_debug.apk (3939KB, md5 8678FC5801B965BD12061FB017FC4FE5)

## v0.3.30 — UDS 诊断通道接入（电池深度参数）（2026-12-08）
- **新增 vehicle/UdsClient.java**（约 380 行）：纯 TCP 只读诊断通道
  - 协议：24 字节请求帧（[0]=01 [1]=FE [2]=01 [3]=80 [4]=10
    [8..11]=le32(canId) [12]=8 [13]=PCI [14..]=UDS数据 [余]=0xBB）
  - 响应：头 8 字节 [4..7]=le32(len)；payload[0..3]=le32(canId+8)
    [4]=dlen [5..]=CAN 数据
  - ★ 每条请求独立建连（同连接连续请求会响应错位，已实测验证）
  - ★ 请求间隔 ≥500ms（网关共享资源）
  - ★ 只读白名单：0x22 / 0x10 / 0x3E
    写类服务代码层拒绝：0x11/0x14/0x27/0x2E/0x31/0x34/0x36/0x37/0x28/0x85
- **SOH 去占位**：DashboardActivity 的「电池健康」由「待标定·UDS/DoIP」
  改为真实 SOH 值，副行标注 UDS·实时 / UDS·缓存
- **新增「🔋 电池深度（UDS）」分组**（9 个瓦片）：
  单体压差 / 最低单体 / 最高单体 / 平均单体 /
  最低温度 / 最高温度 / 单体温差 / AC 12V / DC 12V
- **DashboardSnapshot 新增 12 字段**：
  udsOk / udsTs / cellMinV / cellMaxV / cellAvgV / cellDeltaV /
  cellMinT / cellMaxT / cellAvgT / cellDeltaT / ac12v / dc12v
- **DashboardRepository 新增 collectUds() + applyUdsCache()**：
  - UDS 采集周期 30s（整轮约 5~6s，不拖慢 5s 主循环）
  - ★ ADB 断开分支也会执行 UDS 采集（双通道独立）
  - 失败降级：读不到显示 --，成功后缓存避免 UI 闪回
- 已读通参数（实验室实测值）：SOH 92.9% / SOC 60.7% / 总压 341.365V /
  单体 3.280~3.291V（压差 11mV）/ 温度 10~14℃ / 电流 19.18A / 12V 11V
- ★ 待实车验证：提交时车机不在线，实际读数需上车确认
- versionCode 36 / 0.3.30

## v0.3.31 — 权限自检与静默授权（2026-12-08）
- **新增 assist/PermissionCenter.java**（约 330 行）：统一权限检测与静默授予
  - 六项权限：ADB连接(必须) / WRITE_SECURE_SETTINGS(必须) / 悬浮窗 /
    无障碍服务 / 定位 / UDS诊断网关(无需授权)
  - 静默授予路径（ADB 连接后自动执行，后台线程）：
    pm grant WRITE_SECURE_SETTINGS、pm grant READ_LOGS、
    appops set system_alert_window allow、
    追加写入 enabled_accessibility_services + accessibility_enabled=1
  - ★ 无障碍服务采用【追加】而非覆盖，不清除用户已启用的其他无障碍应用
  - ★ WRITE_SECURE_SETTINGS 无法 checkSelfPermission 检测（系统权限不在
    应用清单校验范围）→ 采用无害写入试探（写回当前值，不改变状态）
  - ADB 未连接时 autoGrant() 直接返回，不做任何打扰
- **新增 assist/PermissionsActivity.java**（约 240 行）：权限自检页
  - 打开即自动「检测 → 静默授权 → 复检」，用户无需操作
  - 顶部摘要：✅ 权限完备 / ⚠ 缺 N 项必需权限
  - 每项显示状态（已获得/缺失必须/缺失可选）
  - 仅对无法静默获取的项显示「开启」按钮（最小打扰）
- **C11AssistService 新增 SERVICE_NAME 公开常量**（供自检与静默启用）
- **Sh.java** ADB 连接成功分支新增静默权限授予调用
- **Manifest** 注册 PermissionsActivity
- **Dock 13 → 14 项**：新增「🔑 权限」入口
- ★ 待实车验证：提交时车机不在线，静默授权效果需上车确认
- versionCode 37 / 0.3.31

## v0.3.32 — ADB 断线自动恢复修复（2026-12-08）
- **问题**：原实现断线重连连续失败 3 次后执行 `adbClient = null` 永久放弃，
  车机 ADB 恢复后也不会自动重连，只能等用户手动操作
- **修复**（Sh.java 心跳保活线程）：
  - 新增 `DEEP_BACKOFF_CYCLES=3` + `deepBackoffCounter`
  - 3 次快速重试失败后【不置 adbClient=null】，转入深度退避
  - 每 3 个心跳周期(60s)重试一次，车机 ADB 恢复后自动重连
  - 重连成功后重置 deepBackoffCounter，回到正常节奏
- 保留 3 次快速重试 + 60s 慢速重试组合：避免高频风暴，同时保证最终恢复
- ★ 待实车验证：提交时车机不在线，自动恢复效果需上车确认
- versionCode 38 / 0.3.32

## v0.3.33 — 增强能力一键安装（2026-12-08）
- **新增 assist/EnhanceInstaller.java**（约 300 行）：一键完成增强能力安装
  - 流程：检测条件 → 释放内置APK → 静默安装 → 触发首次启动
    → 等待初始化(30~40s) → 自检 → 静默授权
  - 安装路径自动选择：
    已就绪→直接完成 / root→pm install / shell→pm install /
    都不可用→打开系统安装器(手动兜底)
- **内置 assets/boost/c11_boost.apk**（928KB，md5 546FB8DB…）
  - ★ 30 秒自研版（可公开）；秒级版仅自用，不进入公开产物
  - ★ APK 敏感词复检 0 命中
- **权限自检页新增**：增强能力状态摘要 + 「⚡ 一键启用增强能力」按钮
- 修正历史 HEAD 与远程 SHA 不一致问题（用 API 推送导致），
  已通过 fetch + reset --soft 对齐
- ★ 待实车验证：提交时车机不在线
- versionCode 39 / 0.3.33

## v0.3.34 — 多源信号融合（2026-12-08）
- **新增 vehicle/SignalReading.java**：带来源标注的读数
  （key / value / source / priority / ts）
- **新增 vehicle/SignalMerger.java**：多源融合器（纯 Java，可在 PC 跑 main 自测）
  - 优先级：UDS(30) > logcat(20) > settings(10)
  - 同级比时效；超过 STALE_MS(3min) 视为过期
  - ★ 过期高优先级让位给新鲜低优先级（修正逻辑）
  - 缓存降级：本轮无有效读数时用上次值并标注
  - PC 端 9 项断言自测全部通过
- **DashboardSnapshot 新增 3 字段**：socSource / voltageSource / currentSource
- **DashboardRepository**：
  - collectOnce 每轮 merger.newRound()
  - parseLogcat 提交 logcat 读数（优先级 20）
  - applyUdsCache 提交 UDS 读数（优先级 30，时间戳=lastUdsAt）
  - applyMerged 在 deliver 前应用融合结果 + 来源标注
  - ADB 断开分支也 applyMerged（只有 UDS 或缓存时）
- **DashboardActivity**：SOC/电压/电流瓦片显示来源标注
- 目的：消除"旧数据覆盖新数据/低精度覆盖高精度"问题
- ★ 逻辑已 PC 端自测，实车数据流行为待上车确认
- versionCode 40 / 0.3.34

## v0.3.35 — 二维码页面文件上传（2026-12-08）
- **新增 util/UploadFileUtil.java**：异化后缀识别（.apk/.apk.1/.apk.1.1/.apk.bak
  /.apk (1)）+ ZIP 魔数校验 + 类型白名单 + 路径清洗
  PC 自测 18 项通过
- **新增 util/MultipartParser.java**：multipart 提取，正确切掉尾部 boundary
  PC 自测 6 项通过
- **新增 util/FileUploadHandler.java**：二进制上传处理，保存到
  filesDir/uploads/<type>/，上限 200MB
- **新增 util/PendingInstallManager.java**：待安装确认（解析包名/版本，
  自动判断新装/更新），PC 自测 4 项通过
- **WebServer 关键修复**：
  - 原 BufferedReader 会预读缓冲，破坏二进制上传的字节位置
  - 改为逐字节 readLineRaw 读请求行/header，body 位置精确
  - 新增 3 个 API：/api/upload、/api/pending-install、/api/install-confirm
  - 上传分流放在通用 64KB 限制之前（上传允许 200MB）
  - isProtectedApi 扩展三个新接口
  - 新增 setContext() 注入 Context
- **WebPages**：上传弹窗（配置/壁纸/安装包三标签）+ 待安装确认弹窗 + JS
- **DashboardActivity**：webServer.setContext(this)
- 关键逻辑均 PC 端自测（18+6+4=28 项），实车 Web 交互待确认
- versionCode 41 / 0.3.35

## v0.3.36 — 车控功能补全（2026-12-08）
- **新增副屏导航栏控制**：车控页「其它」分组新增
  「隐藏副屏导航栏」「显示副屏导航栏」按钮
  - action: com.leapmotor.iqiyi.action.nav.visibility
  - extra: visibility 8=隐藏 / 0=显示，普通应用可发
- **VehicleController 新增 setNavVisibility(boolean hide)**
- **场景模式转正**：小憩/露营/哨兵去掉「⚠」实验标记（通道已实车验证）
- 编译通过；副屏导航栏实车效果待确认
- versionCode 42 / 0.3.36

## v0.3.37 — 行车记录核心逻辑（2026-12-08）
- **新增 rec/RecordingQuotaManager.java**：存储配额管理
  - 配额比例默认80%/最高90%（可调50~90）
  - 自动删最早视频，保护性停止：
    ① 待删视频只剩2个 ② 删后剩2个空间仍不足
  - 不直接删文件，只返回决策（便于测试审计）
  - PC 自测 15 项通过
- **新增 rec/RecordingConfig.java**：录制参数规划
  - 3分钟/片段，8Mbps(≈180MB)/2Mbps停放，30/5fps
  - 关键帧1秒，命名 YYYYMMDD_HHMMSS_序号.mp4
  - 停放≥1h降帧，≥3h改事件触发
  - PC 自测 12 项通过
- **新增 rec/RecordingStateMachine.java**：录制状态机
  - ★ 强制目录选择（未选目录 start() 拒绝）
  - 目录失效立即停止；开始/暂停/恢复/停止
  - 开机自动录制开关；空间不足停止后不可再录
  - ★ 异常闪烁≥1s → DETAILED详细录制
    画面稳定≥10s → 恢复NORMAL；短暂异常不触发
  - PC 自测 24 项通过
- 三层逻辑共 49 项断言全绿
- 帧源(QCarCam)/编码(MediaCodec)/SAF UI 待实机接入
- versionCode 43 / 0.3.37

## v0.3.38 — QCarCam JNI 框架（2026-12-08）
- **新增 app/src/main/cpp/qccamjni.c**：JNI 原生实现
  - 全部 dlopen/dlsym 动态加载 libais_client.so（无编译期依赖）
  - 独立采集线程 pthread，帧通过 dispatchFrame 回调 Java
  - 符号缺失不致命，运行时降级；JNI_OnLoad 缓存 JavaVM
  - ⚠ TODO-CALIBRATE 标注所有待标定项（结构体布局/input表/帧格式/buffer数）
- **新增 app/src/main/cpp/CMakeLists.txt**：CMake 构建配置
- **新增 rec/QCarCamJni.java**：JNI 接口层
  - initialize/queryInputs/open/setBuffers/start/stop/close/uninitialize
  - isAvailable() 加载状态 + safeStart/safeStop 安全封装
  - FrameCallback/ErrorCallback 回调接口
- **新增 rec/MotionDetector.java**：帧差法运动/异常检测（独立类，无 Android 依赖）
  - 16×16 亮度网格降采样；平均差≥8有运动，≥45或单格≥90判异常
  - PC 自测 13 项通过
- **新增 rec/RecordingController.java**：录制链路控制器
  - 串通 帧回调→运动检测→状态机→配额决策→FrameSink
  - FrameSink 接口（待接入 MediaCodec）
- **build.gradle**：externalNativeBuild + ndkVersion 23.2.8568313 + abiFilters arm64-v8a
- 构建验证：libqccamjni.so（11704B）已打包进 APK
- QCarCam 实际取帧需实机标定；MP4 写入待接入
- versionCode 44 / 0.3.38

## v0.3.39 — 行车记录控制页（2026-12-08）
- **新增 rec/RecordingSettings.java**：配置模型（纯逻辑，PC自测18项通过）
  - 目录URI/名称、配额(50~90)、开机自动、everSelected
  - ★ canRecord() 未选目录返回false，逻辑层保证"未选目录禁止录制"
- **新增 rec/RecordingStore.java**：SharedPreferences 持久化
  - takePersistableUriPermission 持久化SAF权限
  - releasePersistableUriPermission 清除
  - everSelected() 区分"从未选"与"选过但失效"
- **新增 rec/RecordingActivity.java**：录制控制页
  - SAF 目录选择（ACTION_OPEN_DOCUMENT_TREE）
  - 开始/暂停/停止 + 状态显示（带颜色）
  - 配额滑块 50~90%、开机自动录制开关
  - 退出自动停止录制
- **Manifest** 注册 RecordingActivity
- **Dock 14→15 项**：新增「🎬 录制」入口
- 待实机：QCarCam取帧参数标定、MP4编码写入(FrameSink实现)
- versionCode 45 / 0.3.39

## v0.3.40 — 环视 BEV 拼接引擎（2026-12-08）
- **新增 avm/Homography.java**：3×3 单应矩阵（纯Java，无OpenCV）
  - DLT+高斯消元从4点对求解、invert求逆、map单点变换
  - PC 自测 11 项通过
- **新增 avm/FisheyeModel.java**：鱼眼去畸变（Kannala-Brandt 等距模型）
  - project正向投影 / unproject牛顿迭代反解 / buildUndistortLut预生成LUT
  - 反向映射避免空洞，支持大角度(190°鱼眼)
  - PC 自测 12 项通过
- **新增 avm/BevStitcher.java**：四路BEV拼接
  - 四路分区（前/后/左/右）+ 单应变换 + 中间车身叠加
  - 车身圆角矩形，支持不透明/半透明，尺寸按真实车体(半长2.4m/半宽1.0m)
  - calibrate()标定接口 + setRegion()分区可调
  - PC 自测 15 项通过
- ★ 可视化验证：四路不同颜色合成，程序化确认
  前蓝/后红/左绿/右黄各就各位，车身尺寸精确匹配(214~264 / 182~298)
- 技术路线：鱼眼去畸变 → 单应透视变换 → 分区拼接 → 车身叠加
- ⚠ 待实车标定：鱼眼内参(fx/fy/cx/cy)、畸变系数(k1~k4)、安装位姿、分区边界
- 性能：全LUT+整数运算，640×640单帧预计5~15ms
- 尚未接入UI与实时帧源
- versionCode 46 / 0.3.40
