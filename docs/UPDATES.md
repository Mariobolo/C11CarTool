# 应用更新

本页记录各应用当前可见版本及最近更新；仅列重要变化与验证范围，不替代真机审计报告。**当前所有构建均为开发/候选版本，不是正式稳定发布。**

## C11Privilege（底座）

**当前候选：`0.10.1 / versionCode 31`**（按负责人决定暂用 debug 证书作为公测预发布稳定候选；正式签名/发布身份在公测和审计后切换）

- **修复仪表 1005 投屏首步失败（底座根因）**：旧 `readTextFile` 只读 console 前 64KiB，而本次实车捕获 103260B，真实正向 `SomeipPub: someip is registered` 位于第 101121 字节，完全被截掉；同时同机 `com.lp.carvoice` 也会打印 `SomeipPub: someip is unregistered`，仅按 tag 会误归因。现改为有界完整读取并将截断显式判为 unverified；命令记录真实 helper PID，解析器仅采信该 PID 的正/负向证据。`PubinitGuardSelfTest 293/293`。
- **运行时治理生产接线**：native2 组合根现在接入应用私有目录持久脱敏审计（`nativepublish/audit.jsonl`，固定白名单 JSONL、并发安全、4MB 轮转、0600）、只读 route+c11d ping 健康探针与 `ProviderSelector` 门禁、作业终态审计以及 `EvidenceProjector`。无独立观测时后端自报最多保留 `PROVIDER_REPORTED`、`deliveredKnown=false`；观察者异常/空观测不升级；健康门禁不通过不调用后端。新增 `RuntimeGovernanceSelfTest 63/63`；真实独立对端/业务观察者尚未接入，仍是后续项。
- **统一离线回归**：全量现为 37 组全过（17 baseline + 13 native2 + 2 dvr + 5 cartool），native2 共 3197 项、CarTool 203 项；基线新增共享 API 表面与 localhost HTTP 行为 38 项；底座 clean 离线构建 APK **2,963,751 B**、SHA-256 `70258462c3dcbf9d9026a8a74e3f782339f1afcc5c28a345a1261b677799aaf3`，debug 证书 SHA-256 指纹不变。归档后由 0.10.0 保数据升级到测试车：PID17662、`/api/info success`、c11d 可用、route=1/SELinux=1、原厂进程存活、审计文件由底座创建。
- **真机验证**：底座0.10.0 + CarTool0.10.0 在停车场持续前台 31.32 分钟（6 个有效样本），PID 不变、无 crash/ANR、PSS 正常波动无持续增长，结束前 API/c11d 正常；随后底座升级0.10.1并复验 CarTool 仪表1005投屏→overlay→停止恢复物理链路通过。详细证据在本地归档。
- **注意：** 仍是 debug 签名公测候选；T2a 真实硬超时终止夹具、真实独立对端/业务证据、multi-hour/断电重启长稳、完整真机矩阵及正式签名仍在推进。

## C11CarTool

**当前候选：`0.10.8 / versionCode 107`**（按负责人决定暂用 debug 证书作为公测预发布稳定候选；正式签名在公测和审计后切换）

- **0.10.8（当前，已归档未装车；车上仍为0.10.6/vc105）—打包 C11 俯视车模与水平姿态球**：四个内置仪表（default/full/full_clear/minimal_clear）的旧 Canvas 车模替换为用户提供的透明底车图；原图1280×1824含透明留白，先按实际非透明像素包围盒裁边并留少量透明边，再缩放为441×960透明底，作为 `res/raw/che_tu_c11_topview.png` 内嵌并从 APK 资源加载（缺资源回退旧矢量车身）；原车锁、外接充电、回收、刹车灯、转向灯和车门提醒叠加保留。旧三辐方向盘改为 Canvas 矢量姿态球：`vehicle.steeringAngle` 在±540°内按比例映射到±26°横滚（沿用旧轮盘左转正/右转负的离线符号约定）；地平线中心高度随 `vehicle.socPercent` 的0–100%由低位升至高位，缺转角/电量各自回中；≤20%用琥珀色。`SteeringHorizonPolicySelfTest` 24/24并已接入统一离线入口（现 **38组全过**，CarTool 227项；仅测试接线，不改APK）。CarTool clean离线构建成功，APK **3,909,097B**，SHA-256 `9c6fed9516dc8504ae4f495882b4d1173ca57cf8c40885183af02ef150a81822`，debug证书指纹 `967db0db697dbe130e99fe29c01e5592b4f60a4efc712db716bd0927a9d3ca8b`不变；归档 `RC_20261228\\C11CarTool_v0.10.8`。**未安装、未做真机像素/目视验收：ADB当前无连接；姿态球读数、小卡片排版与实车倾角正负极需驻车确认。** 本次没有把SomeIP发布改成系统常驻白名单身份。

- **0.10.7（此前，已由0.10.8预览候选取代；仅归档）—v1.19 `text.minTextSize` 自适应字号**：按车友套件规范，在 `maxWidth>0` 且 `minTextSize>0` 时，文本超宽先在 `[minTextSize,size]` 区间二分寻找仍能容纳的最大字号（最小字号下限8、不大于size）；若 `minTextSize` 仍超宽再由原有 `ellipsize` 加省略号；未同时设置则保持原字号与原省略行为。新增纯 JVM `TextFitPolicy` 与 `TextFitPolicySelfTest 19/19`。统一离线 **37组全过**（native2 3197、DVR40、CarTool=20+110+19+23+31=203）。clean离线构建成功，APK **3,240,445B** SHA `629ab7820ce5cf52b74dd18cc7647457da9a1cac21f03057f0db578d623155ea`，debug证书不变，归档`RC_20261228\\C11CarTool_v0.10.7`。**边界：策略/Android构建已验证，未用带 `minTextSize` 的真机主题做像素预览；动态 `media.cover`、动态 `mirror` 参数、`flicker` 等v1.17/v1.18新特效仍未实现；ADB探测连接被拒，仅归档未装车。**
- **0.10.6（此前）—车友主题套件 v1.19 解析与资源规则兼容（首切片）**：按负责人新方向，`ThemeModel.ENGINE_VERSION`升至`1.19/code119`，保留数据/资源与自有图标、特有特效，主题内嵌资源按车友规范：单张源分辨率≤1920×720，单张解码预算1920×720×4≈5.27MB，渲染器对缓存内全部内嵌位图实施总解码显存≤16MB（超预算额外图片不缓存/回收），原始字节≤1MB、最多8张、webp/png/jpeg与原ID/路径/防深嵌套等安全边界保留。用Gradle本地org.json在纯JVM探针实测车友套件5个示例：**5/5解析成功、0警告**（含此前因需引擎1.18被拒的blue_flame_chevron）。`ThemeHardeningSelfTest`按v1.19规则更新为**110/110**，统一离线**36组全过**（native2 3197、DVR40、CarTool=20+110+23+31=184）。CarTool **0.10.6/vc105** clean离线构建成功，APK **3,238,461B** SHA `d28a8e1f64112fc908c378f83355f5dac720a43e046f3702f18087d8a6e32d16`，debug证书不变，归档并静默保数据升级成功（firstInstall保留、lastUpdate 2026-12-29 08:18:01，升级前后CarTool未运行，basePID3966未动、未启动前台/未写空调）。**边界：** 本轮完成的是解析/引擎版本/内嵌资源约束首切片与5示例模型级兼容；v1.19新增动态`media.cover`、`text.minTextSize`、动态mirror参数与独有特效的实际像素渲染仍需逐项适配与真机预览测试；`ThemeHardeningSelfTest`不再测试超1920×720采样，而是按v1.19拒绝超限源图。
- **0.10.5（此前）—空调 ON 风量保障修复**：底座`ac.power`只写`strCarAirSwitch`、不自动改风量，`ac.fan`独立写风量1–7且不自动开电源；负责人反馈风量0时仅开电源未实际出风/制冷。新增纯Java `AcPowerPolicy` 与 `AcPowerPolicySelfTest 23/23`：ON前先只读Settings当前风量；已是1–7档时只写电源并记住该档；为0时弹确认框说明将先写电源、回读证实后再写非零风量；目标优先上次成功记忆的非零档，首次保守默认1档；风量读取失败/越界时不写；只有电源与风量两步都回读证实才显示绿色，电源证实但风量未证实显示琥珀并停止，不盲重试；手动“应用风量”确认成功也会记住档位。统一离线现 **36组全过**（native2 3197、DVR40、CarTool188）。clean构建APK **3,237,825B** SHA `ae5aac907a22cc31d7738294ec09e5a6bda3fd24eb11d81c58430c49c4b8fe09`，debug证书不变；归档并保数据装车0.10.5/vc104（lastUpdate 2026-12-28 18:42:09，原PID3547，firstInstall保留）。**验证边界：** 仅完成离线策略、构建和安装；车上执行时风量为0的两步实车写入/Settings回读/负责人实际体感确认尚未完成。隔夜只读状态为车机重启后basePID3966、CarTool未运行、空调已由其他操作处于ON/风量5档；为不干扰既有空调设置，本轮未关闭/覆盖它，待0档受控且用户在场时再完成物理确认。OFF只写电源、不保证恢复风量0；记忆档保留供下次ON（可能改变原始0基线）。
- **0.10.4（此前，已装车实车复验）—共享 BaseClient本地HTTP行为回归**：共享 BaseClient 增加包内测试专用本机地址注入 `setBaseUrlForTest`，默认生效地址仍是公开回环 `http://127.0.0.1:8092`，不改变生产默认或公共API；CarTool版本按“同版本不异内容”升为0.10.4/vc103。`BaseClientApiSurfaceTest` 从18扩至 **38/38**，新增20项真实 localhost HTTP 桩行为：开放`/api/info`引导token后仅在真实查询参数边界追加`t=`、`event=1004`/`set=`尾部不误判、已有`t=`不重复、显式`X-C11-Client: com.c11.cartool`、401刷新token仅重试一次且新token成功、持续401两次后返回结构化401不循环、403不刷新不重试并返回结构化错误、非200时`getApi`返回null、`vehicleInfo/carCatalog/wheelInfo`、`carControl`固定路径/参数编码/token/客户端标识、端口关闭传输失败code0/body null/error非空/ok=false。统一离线仍 **35组全过**（native2 3197、DVR40、CarTool165；基线API+HTTP38项）。CarTool clean离线构建 **12s**，APK **3,226,489 B**、SHA-256 `8c31cf731f2444947ff3531ed5deb725cc31392dfd31e33b9fb738dc141f62b9`，debug证书不变；归档已就绪。**实车安装与复验：** 负责人随后明确指示不必再以驻车遥测为前置，继续执行（车锁/自动刹车禁区不变）。测试车由0.10.3/vc102保数据升级0.10.4/vc103：firstInstall保留、lastUpdate 2026-12-28 18:23:22、新PID28248、底座PID17662不变、route1/SELinux1、UI v0.10.4/底座在线/ActiveLink监视中。**共享客户端后的仪表复验通过：** 确认投屏后`status=ok/success=true`、2512ms，绿色UI，待恢复标记1005写入，界面“投屏中：全量信息·display2可用”，出现SYSTEM_ALERT_WINDOW窗口；停止确认后`1004=0✓/1005=0✓`、2614ms、标记清除、overlay移除、显示未投屏。**空调仅开关字段级回读通过（实际生效未确认）：** ON确认后绿色“已回读证实·153ms”，独立Settings `strCarAirSwitch0→1`；OFF确认后“已回读证实·112ms”，独立回读`1→0`，风量/循环/除霜恢复原基线。**重要更正：** 负责人随后实车反馈风量0时仅把电源打开并未感到出风/制冷；底座`ac.power`只写`strCarAirSwitch`，不自动改风量，`ac.fan`为独立命令。因此此前把该测试称为空调物理生效通过不准确；后续需修复ON流程（风量0时明确确认并应用非零风量/记住上次档位）并实车确认体感生效，OFF如何恢复或保留风量档位也需重新验收。**大像素主题真机渲染：** 12000×12000灰度PNG仅161,149B/主题224,770B，ThemeModel识别可用(5/5)，选中并主屏预览后PID28248存活、无OOM/ThemeRenderer异常/crash；PSS 38,778→44,853(约5s)→54,733→58,064kB，返回关闭预览后45,581kB，峰值远低于完整576MB ARGB，表现为受控采样而非整图分配。测试夹具已删除、themes目录为空、恢复原选中full、无待恢复标记。**边界：** 副屏/主屏像素截图设备返回0字节未取得，渲染结论依据UI/进程/PSS/无OOM日志与离线策略114项；SAF同名覆盖确认界面仍未真机点测。证据在本地归档`C11CarTool_v0.10.4_live_20261228`。
- **0.10.3（此前）—主题原子导入核心与重启重连收口**：把主题同名覆盖的磁盘保存算法从 Android 外壳抽成纯 Java `ThemeImportCore`：仅允许非保留安全 ID 派生文件名、3MB 上限、同名默认返回冲突且不写/不改旧文件、明确覆盖时先写同目录临时文件并 flush/sync 后原子替换、失败或竞争冲突清理临时文件。`ThemeStore.importUri` 改用该核心，继续负责 Android URI/模型校验、错误提示与元数据缓存刷新。`ThemeHardeningSelfTest` 从92扩至 **114/114**，新增22项真实临时目录集成测试：首次保存字节精确、同名不覆盖保留旧内容且无临时残留、确认覆盖替换、`overwrite=true` 新主题不误报替换、陈旧临时文件处理、非法/保留ID与空/超3MB在写入前拒绝、根路径非目录安全失败。统一离线仍 **35 组全过**（native2 3197、DVR40、CarTool 165）。CarTool clean离线构建 **15s**，APK **3,226,345 B**、SHA-256 `b3760c4144cbf6e91992e7d07a849fe8417b72634439df81f58f642fb02a5072`，debug证书不变；测试车由0.10.2/vc101保数据升级 **0.10.3/vc102**：firstInstall保留、lastUpdate 2026-12-28 17:50:55、初始PID21463、底座PID17662、route=1/SELinux=1、UI v0.10.3/底座在线/ActiveLink监视中语义+raw。**正常重启重连烟雾**：仅 `am force-stop com.c11.cartool`（此前无overlay/无待恢复/无AC写入），CarTool PID清空而底座PID17662不动；重新启动Status ok约1.3s，新PID21589，UI仍v0.10.3/底座在线/ActiveLink监视中语义+raw，`pending_handoff_evt`不存在、`last_theme_id=full_clear`保留、overlay窗口0、无崩溃/ANR。**边界：** SAF确认对话框尚未稳定自动化点测；磁盘层不覆盖/覆盖/原子替换/清理已由真实文件系统测试覆盖。扩展60分钟长稳计划因负责人已上车并切换热点按要求提前停止：新候选0.10.3取得10.2分钟（3个有效样本，17:52:20–18:02:32）PID不变、无crash/ANR、PSS正常波动；采样进程已完全停止，不再访问车机。**未完成60分钟窗口，不计为长稳通过**；此前0.10.0候选另有31.32分钟独立观察记录，两段不是同一次连续长稳。
- **0.10.2（此前）—共享客户端权威收敛**：删除 CarTool 私有 `BaseClient` 与 `ActiveLinkClient` 副本，`apps/C11CarTool/app/build.gradle` 的 main `java.srcDirs += ../../../shared/C11Privilege` 直接编译权威源；`MainActivity.onCreate` 显式 `BaseClient.setClientId("com.c11.cartool")` 保持 ACL 调用方标识。共享 `BaseClient` 回移 CarTool 所需的 `getApi/getApiResult/ApiResult/carControl/vehicleInfo/carCatalog/wheelInfo`，保留 token 边界助手、401 刷新重试与传输失败不重复发送策略，`HttpResult.error` 提供只读错误明细；共享 `ActiveLinkClient` 的 `lastSeq/epoch` 断线回放/服务重启游标进入 CarTool。新增纯 JVM `BaseClientApiSurfaceTest` 18 项、token 边界 14 项；统一离线 **35 组全过**（17 baseline+13 native2+2 dvr+3 cartool；native2 3197、DVR40、CarTool143）。CarTool clean 离线构建 **29s**，APK **3,224,593 B**、SHA-256 `ceb124e32c3ef6aec39cd365530bd5fa4b31499f32545eea6fd93942ec2278a4`，debug 证书不变；测试车由0.10.1/vc100保数据升级 **0.10.2/vc101**：firstInstall 2026-12-22 10:49:13保留、lastUpdate 2026-12-28 17:36:15、新PID20891、底座PID17662、route=1/SELinux=1；UI显示 `v0.10.2·底座示例程序`、`●底座在线`、`ActiveLink 监视中·语义+raw`；车辆信息页一键刷新只读信息成功（`●车辆信息已刷新·386ms`），无崩溃/ANR。首次安装尝试因无线ADB瞬时离线上报失败未执行，重连确认在线后重试成功。**边界：** 强制断线后的真实 `lastSeq` 重放/epoch切换未在设备人工复现，由共享客户端回归与实时监视烟雾覆盖；本轮未做新车控或仪表写入。
- **0.10.1（此前）—主题安全与缓存收口**：`ThemeIdPolicy` 严格 ID/文件名，`ThemeStore.find/load/delete` 拒绝路径穿越与内置/保留 ID；列表忽略非 `.cpdash.json`、非法名、保留名及 meta.id 与文件名不一致文件。同名导入默认抛冲突且不写文件，UI 显示“主题已存在，是否覆盖？”确认框，只有确认后才覆盖并以同目录临时文件替换移动；删除/导入主动失效缓存，元数据按文件大小/mtime 缓存并返回副本，修复删除当前主题后上次选择未回退的缺陷。`ThemeModel` 对超过4层嵌套 group 直接拒绝加载（渲染器另做深度防御）；`ThemeAssetPolicy` 严格校验 MIME/Base64 字符/长度/填充并核对解码≤1MB，`ThemeRenderer` 先 `inJustDecodeBounds` 再按2的幂 `inSampleSize` 解码，源边长≤16384、目标边长≤4096、单张≤2,000,000像素且实解码后再验像素上限，防压缩小图膨胀。新增 `ThemeHardeningSelfTest 92/92`，统一离线34组/CarTool143项；CarTool clean 构建 APK **3,223,049 B**、SHA-256 `8261e4f9a5bf6500c493a2c15e99fee114d89fee9f44c4d9f1e23608a9ed4997`，已由0.10.0/vc99保数据升级为0.10.1/vc100：PID18704、无崩溃、4个内置主题可用4/4、原选中`full_clear`保留。真机私有主题目录烟雾：合法自定义主题可列出/选中/经确认移除并即时刷新缓存；保留名与非法文件名被忽略；5层嵌套group主题显示不可用且拒绝原因正确；测试文件全部清理并恢复`full_clear`。**边界：** SAF选择器自动化受环境干扰，同名覆盖确认/覆盖写入路径仅完成编译与纯策略测试，未做设备选择器点测；图片解码上限为纯JVM测试+编译，未用恶意实际位图做设备渲染点测。
- **0.10.0（此前）**：保留完全体车控/车辆数据/主题交互与 rc.31 全部稳定性加固；已 clean 构建并在停车场测试车由 rc.31 原地升级（版本0.10.0）。**实车物理验收：空调写入/恢复已通过**——确认框后 UI 显示“已回读证实”，独立 Settings 回读 `strCarAirSwitch 0→1`，OFF 后 `1→0`，风量/循环/除霜均回原基线；未触碰车锁与自动刹车。**仪表1005投屏/停止恢复**：最初在底座0.10.0上因日志截断/归因缺陷返回 unverified（安全失败）；底座修复为0.10.1后实车复验通过——投屏返回 `status=ok/success=true`、绿色 UI、写入待恢复标记`1005`、overlay窗口出现并显示投屏中；停止确认后返回`1004=0 ✓ /1005=0 ✓`、显示未投屏、待恢复标记清除、overlay移除。未取得副屏像素截图，视觉像素级效果未作独立截图声明。
- **rc.31**：保留完整车控/车辆数据/主题交互，不按只读削减功能；写演示请求改结构化回执（已回读证实/已受理未证实/底座拒绝/结果未知）并使用 `getApiResult` 状态码；投屏/停止恢复加确认，持久化未恢复标记并在退出/下次启动对账，并发恢复不伪报成功；ActiveLink 启停代次隔离与同源流校验、raw 并发安全，共享 ActiveLinkClient 同步加固。统一离线 31 组全过（CarTool 51 项），测试车 UI 显示 rc.31 且 ActiveLink 正常“监视中 · 语义 + raw”、无即崩。**仍为 debug 稳定候选；真实写入/投屏恢复物理效果、其余主题/客户端收敛、正式签名待做。**
- **rc.30**：修复主题表达式 `format` 宽度可导致每帧巨额内存分配的问题并加防御边界；新增纯 JVM `ExprHardeningSelfTest` 20 项并接入统一离线入口（29 组通过）。已由 rc.29 同证书保数据升级；界面实际显示 rc.30、无即时崩溃、原有用户数据保留。**仍是稳定候选，写操作/仪表恢复等审计项未完成。**
- **rc.29**：补正 rc.28 归档后 QA 修正未升版的问题；版本统一由构建元数据生成并显示在界面/ActiveLink 中；由测试车 rc.23 保数据升级验证。
- **rc.28**：独立 QA 细节修复（Settings 面板生命周期与刹车灯动画），离线构建归档。
- **更早版本**：rc.23～rc.27 聚焦只读 Settings 展示、仪表灯层与视觉主题；更早重构版（0.4.x～0.6.x）建立官方参考客户端与仪表工作台基础。

## C11Dvr

**当前构建：`0.1.0-rc.15 / versionCode 16`**（离线 QA 构建，未装车）

- 最后一轮离线 QA 涉及 SAF 临时文件隔离与清理门控等；仅组件/离线级别验证，SAF 全链、真实录像可播、断电、断流与长稳未完成。
- **状态：暂停推进**。后续等待负责人整合车友提供的成型源码，再评估新版本、修复项与实机验证；在恢复前不再发布更新。

## C11Media

**当前开发版：`1.0.0 / versionCode 1`**（开发中，无正式 Release；暂停）

- 定位明确为替代车辆原厂方控的媒体控制软件：通过多级、多方案自动切换确保媒体控制（切歌、播放/暂停、唤醒/选择播放器等）。
- **状态：暂停推进**。后续按规范化的多级方案/自动切换/车机与播放器兼容目标重新设计、实现和验证；当前开发代码不作为稳定版发布。

## 获取与验证

- 构建产物/源码以项目发布目录与归档为准；debug/候选 APK 不应被当作正式版分发。
- 纯 JVM 回归命令：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tests\offline\run.ps1
```

- 真机操作请仅在授权车辆、驻车或台架环境进行；底座与 CarTool 的稳定版完成情况以项目维护者实际发布记录为准。
