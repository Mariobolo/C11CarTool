# 离线工作规划（2026-12-25 16:20 起）

> 车已锁车/哨兵；以下为离线优先队列。每项完成需更新本文件/MEMORY/相关 release note。

## 0. 工具与环境
- 现有：baksmali/smali、apktool、uber-apk-signer、aapt2、NDK llvm-objdump/llvm-nm、adb、Python。
- 可引入开源 AI 反编译辅助：jadx / Ghidra / radare2 / Frida / objection / deobfuscator；用于 native/加密 dex 动态分析，不改变“仅本车/授权研究”边界。
- 百度路线原则：**不沿 baiduprotect 加固原路硬拆**，从修改部分（`assets/mik_baidufly`、`libmikfl-lib.so`、MikToolbox 配置）或外围（display2 启动 + 透明 overlay / SurfaceFlinger 层迁移）入手。

## 1. 百度飞屏到 display2（背景层）
### 已确认
- 修改版 `.32` 明文 dex 中无 `mf9/nw8/MikFloat/gaodeDF/mik_baidufly`；Mik 业务为运行时加载/保护，直接改 dex 不可行。
- `gaodeDF.txt` 无屏号字段；`libmikfl-lib.so` 19KB 为 MikFloat JNI（mf9/App、nw8/a..c），非 Presentation 目标逻辑。
- `am start --display 2` 只移动百度主界面；PRESENTATION 仍固定 display1。
- 原 `.32` 修改版默认 display1；原车 22.0.1 备份在 `_car_backup`。

### A（先做，低成本）：`assets/mik_baidufly` `'1'→'2'` 重签 + 正确授权
- 归档已有重签包：`00_知识库\归档_分享包\_SHARE_百度飞屏_20261224\百度地图V22.2.1.32-车机-飞屏悬浮-默认屏幕2-20261225.apk`（asset=`'2'`）。
- 上次启动异常时未授存储权限（MikFloat 日志 gaodeDF Permission denied），不能据此否定 asset；必须**先授权再启动**重测。
- 脚本：`tools/baidu_d2_install.py --device <adb>`（ShellInstall 0x40 → pm enable → grant READ/WRITE_EXTERNAL_STORAGE → appops SYSTEM_ALERT_WINDOW → 启动 → 每 3s dump window 看 PRESENTATION display；`--restore-apk` 可回原 .32）。
- 验收：PRESENTATION `mDisplayId=2` → 成功；若仍 display1/崩溃 → 确认 asset 非屏号，转 B/C。

### B（不碰加固，实用 fallback）
- `am start --display 2 -n com.baidu.naviauto/.SlashActivity.DefaultActivity` 让百度主界面在 display2；
- 用 CarTool 留空主题透明 overlay（1004=1 或 1005）叠在上面，信息层在前、百度界面在后；
- 需实车看是否满足“直接看见导航信息”（背后是百度主界面完整 UI，不是纯飞屏）；可调 gaodeDF.txt 的 Mik 参数隐藏部分控件/透明度。

### C（不碰加固，工程量大）
- DFX/c11d root + SurfaceFlinger SurfaceControl.Transaction：把 display1 的 Baidu PRESENTATION 层 reparent 到 display2 并放到我们的 overlay 下方；需写 native helper 验证 Android 9 车厂 SF 兼容。

### D（后手）
- Frida/动态 hook `Presentation/DisplayManager` 目标屏；或恢复原车百度/采用 carpark(CarPlay) 导航源。

## 2. C11Dvr（apps/C11Dvr，0.1.0/vc1，开发中）
现状：已有 QCarCamJni/AIS 取帧、MediaCodecFrameSink(H265/HEVC)、H264ByteRingBuffer、MotionDetector、PowerStateWatcher、RecordService/Controller/StateMachine、SafeMp4Writer、StorageLocator/Policy/QuotaManager/Janitor、SafCopyHelper、PlaybackActivity、BEV(BevStitcher/FisheyeModel/Homography)、BootGuard/CrashHandler/LogStore。
### P0 稳定化+发布（当前）
- 审计录制主链（QCarCamJni→MediaCodecFrameSink→SafeMp4Writer）：异常清理/线程退出/编码失败重试/无 FD 泄漏；
- 生命周期/前台服务/权限/熄屏/低电/存储水位；SAF 选择与警示；
- 冷启动 5min、强杀后 MP4 可播、存储满/无外置不降级写内部（README 红线）；
- 发布 C11Dvr 0.1.0 到更新中心（清单/说明/回滚），不扩功能。
### P1 SentrySession
- 锁车/驻车判定触发（只读 gear/locked/speed）；低功耗；解锁/上电退出；事件前后缓冲/保存/回看/导出；本地默认不上传；隐私提示。
### P2 稳定性
- M2 断流/冻结看门狗（帧/编码超时→指数退避重启）；M3 60min 烤机（内存/FD/温度/掉帧/文件完整性）；相机被占用/前后台/存储满矩阵。
### P3 UI/增强
- M4 UI 状态/回看/导出；BEV 标定与四路鱼眼采集（需实车）；相机单流仲裁。

## 3. LP CAM 远程查看
现状：AIS 直读(0/1/2 路 720p/1080p 30fps H.264)→NV21→YuvEncoder→AVCC→WSS `/ws/device`(443, X-Device-Token)→FastAPI relay→浏览器 WebCodecs；按需 watch/stop、空闲 4s 停流、队列180/GOP丢弃；无 LICENSE；低配 direct=true 未实现；无哨兵/本地录像。
- P0 合规/安全：无 LICENSE，不直接并入发布包；独立可选/内部验证；令牌加密、TLS、一次性 ticket/HMAC、IP限速、CSP、日志脱敏；默认关闭远程。
- P1 设备端客户端+relay：AIS+YuvEncoder+AVCC、WSS 重连/心跳、watch/stop、浏览器播放；5–10min 稳定、断网重连、stop 后 4s 停流。
- P2 与 DVR/哨兵：按需远程、相机单流仲裁/共享解码、会话审计/隐私、超时关闭；低配 direct 兼容。
- P3 多客户端/2FA/审计/事件片段远程回看。

## 4. 标定/数据（base rc.14，397 事件）
- 阶段0：采集管线 `drive_capture5`（live/raw + 关键事件，精简日志）；自动出现矩阵。
- 阶段1：一次 20–30min 行驶，重点 1104/1100/1120/1121/1200/2104/2105/2134/2135/2120/2126/2122/2125/3132/3133/3153/5106-5109/33109/32110/18117/11310-11312。
- 阶段2：量纲/缩放/无效值/频率；电机机械功率≈扭矩×转速 vs batteryPowerKw 效率；回收“先升后降”曲线拟合；无新 ID 时明确估算模型。
- 阶段3：充电（DC=chargerStatusRaw1+dcInput1；AC 待测；3102=5 内部回收）、P/AVH（仅疑似派生不伪造）、AEB/LKA（14128/14130 抖动不作激活）、301 续航缺失、氛围灯16/24、刹车灯9121、PTC/PM2.5、TPMS 前轴单侧放/充5–10kPa、CarPark 动态数据。
- 交付：signals_catalog 更新、CALIBRATION 文档（证据/置信度/未解项）、DashboardData 映射/测试。

## 5. 其他待办
- CarTool：1004 模式实车肉眼确认（协议/窗口已远程验证）；若可见改默认 1004；行驶动效实车帧率/观感、静态主题离屏缓存/关闭动效开关；UI 第二版。
- 底座：events_custom 并集实车验证；/api/debug H5 占位；车控 restricted 三项策略；c11d 冷启动；白名单风险分级。
- 发布：rc.9–rc.21 未发 Release；Gitee 已推、GitHub 网络失败重试；助手内置底座 rc.12 待更新；更新中心清单/说明。
- 安全/隐私：哨兵录像、远程查看默认关闭/授权、日志脱敏；长期性能/发热/耗电（动效+录像并行）。

## 6. DVR P0 审计记录（2026-12-25）
- `AndroidManifest.xml`：`RecordService` 声明 `android:exported="true"` 且无 `android:permission` 保护（注释：为支持 adb am 带 camera/multiCam extras 启动）→ **任意应用可启动录制/哨兵服务并传参**，发布 0.1.0 前必须收紧：改 `exported=false` + 内部显式启动，或加 signature/custom permission；如必须保留 adb 调试入口，用 `android:permission` + 仅 shell/签名授权并做参数校验。
- `BootReceiver` exported=true（BOOT_COMPLETED 系统广播需要 exported，但需确认只处理 BOOT_COMPLETED/QUICKBOOT，不响应任意 action；可加 intent-filter 白名单/校验）。
- 权限面：INTERNET/FOREGROUND_SERVICE/WAKE_LOCK/READ+WRITE_EXTERNAL_STORAGE/RECEIVE_BOOT_COMPLETED；README 红线“不自动降级写内部存储”需在 P0 测试矩阵验证。
- 待做：审计 `RecordService.onStartCommand` 是否校验调用方/参数；`RecordingController/StateMachine` 异常清理；外置/SAF 无存储时行为；冷启动 5min + 强杀 MP4 可播；然后才发 0.1.0 更新中心。

## 7. DVR P0 进展与录制主链静态审计（2026-12-25 16:45）
- 已完成构建（离线，未装车）：rc.1（RecordService exported=false + BootReceiver 广播白名单）、rc.2（null intent + 调试 extras 范围校验）、rc.3（start 失败统一 failStartAndStop：释放 controller/撤通知/stopSelf）。
- 静态审计结论：
  - `RecordingController.stop()`：`QCarCamJni.safeStop()` 异常被捕获后仍 `finishAllChannels()`/`sm.stop()`；每路 `finishChannel()` 对 `sink.close()` 异常捕获、size<=0 记日志不产出成品；`channels.clear()` 清空。未发现需立即修的问题。
  - `MediaCodecFrameSink.close()`：EOS 入队 try/catch、drain 有 `CLOSE_DRAIN_BUDGET_MS` 预算、muxer.stop 异常处理、closed/ready/rotate 标志清理；`abort()` 路径已有隔离。静态看防护完整，仍需实机断电/强杀验证。
  - `SafeMp4Writer`：`abort()` 对 `.tmp` 按 MIN_VALID_BYTES 删除或 rename `.broken`；`sweepOrphans()` 仅清超过 grace 的孤儿；断电保护逻辑合理，需实测验证 moov/可播性。
- 剩余 P0（必须实机/下一步）：外置/SAF 无存储不降级写内部实测；冷启动 5min + 强杀/断电 MP4 可播；相机占用/前后台/存储满矩阵；`RecordService` 其余生命周期（onDestroy/onTaskRemoved）再核；通过后发更新中心 0.1.0。

## 8. 原车哨兵（Kanzi）线索（2026-12-25 17:45）
- 解包目录：`03_逆向分析\analysis\c11carcontrol202008_dex`（`c11c1*.dex`/`c11c2*.dex`、`assets_txt\C11hmi.xml`）。
- 命中：`com.leapmotor.scenemode.GuardService`、`RestService$GuardRunnable`、`CampingService`、`C11CarGuard`；方法名 `openGuardMode`、`changeSentinelMode`、`checkSentinelMode`、`getSentryMode`、`notifySentinelModeApp`、`showGuardModeDialog`、`onExitGuard`、`updateStatusGuard`。
- 候选键/状态：`MMI_GUARD_MODE`、`MMI_SENTINEL_MODE`、`MMI_SENTINEL_AVAILABLE`、`MMI_SENTINEL_MINGDI_SW`、`MMI_SCENE_GUARD_TIME`、`strCarSentinelMode`、`carctrl_scene_mode`、`use_guard_mode`、`window_guard`、`SENTINEL_CLOSED`、`SENTINEL_MODE`、`GUARD_MODE`、`DEFAULT_GUARD`、`FROM_SCENE`、`alarmModeStatusBySentinel`、`lockedStatusBySentinel`。
- `assets_txt\C11hmi.xml`：`<optionSentryMode type="int">1</optionSentryMode>`（UI/配置项，非命令）。
- CAN 表候选：`IVI_GuardModeReq 36174(0x8D4E)`、`CAN2_BCM_GUARDMODESTS 21177(0x52B9)`、`ADAS_SENTINEL* 14174/14240-14243`、`IVI_SentinelModeSts 17159`。
- 已有文档：`strCarSentinelMode` 实测不是实时状态位（开启哨兵时仍可能读到0）；原车哨兵开启接口/编码尚未验证，不能盲发。
- 工具问题：`baksmali` 在 `c11c2_v3.dex` 上 SyntheticAccessorResolver 重复 key/StackOverflow；`dexdump` 报 header/map 不兼容（dex 来自 vdex/odex）。需用更新 baksmali/jadx/Ghidra/vdexExtractor 反编 GuardService 确认 openGuardMode/changeSentinelMode 调用通道（MMI/Binder/Settings/CAN）。
- 下一步：反编 GuardService/RestService → 找 openGuardMode 发送路径与值；实车先只读观察原车开启/关闭时 MMI/CAN 状态；再在驻车、有人在场、经确认下做开启→锁车→自动进入哨兵闭环测试；同时自研 SentrySession 独立推进。

## 9. 2026-12-25 18:10-18:20 上机记录
- 1004 模式实车视觉确认：**失败**（rc.21 切 1004 模式 → native 1004=1 success、overlay 窗口已加，但仪表仍显示原车；已恢复 1004=0/1005=0、模式回 1005、overlay=0）。1004 不再作默认；carpark 全屏应依赖其 DFX/display2 Activity/overlay 组合。用户将向车友确认。
- DVR rc.9 上机：外置 SSD 已挂载 `/mnt/media_rw/Udisk`（vfat public:8,1/UUID 874A-1413），但 `/storage` 无 Udisk/874A-1413、`/mnt/runtime` 对 app 不可见 → StorageLocator 找不到；UI 无 SAF 按钮（未接 UI/落盘）。已写 `docs/planning/DVR_SAF_Storage_Fix.md`。P0 烟测通过：T4 无外置存储拒绝录制；T9 外部 `am start-foreground-service` 被拒（not exported from uid 10176）、外部广播被 BootReceiver 忽略。
- 行驶采集 `drive_capture5`（18:09 起，4Hz）：早期 1367 行/约 520s，speed 0–33.4 km/h，power -10.8–38.2 kW，regen(pw<-1) 16 帧、>15kW 13 帧；rawKeys 277；46 新候选均未出现；8 哨兵候选中仅 **21177 (CAN2_BCM_GUARDMODESTS)** 出现且全程 `00000000`（当时未开启原车哨兵）；其余 14174/14240-14243/17159/36174 未收到。
- 主题故障灯/图标：四主题无 icon/svg 层，仅 fault_group 文字“请检查车辆·N项”；转向箭头已按要求移除（边缘琥珀闪）。

## 10. drive_capture5 完整结果（18:09–18:49，40min）
- 6283 行、span 2399.8s；speed 0–55.9 km/h；power -37.5~55.3 kW；regen(pw<-1) 431 帧；>15kW 251 帧；档位 N=1258/R=19/D=5006。
- 46 个电机/回收新候选：**全部未出现（new=[]）**；rawKeys 最终 280。
- 8 个哨兵候选：仅 21177(CAN2_BCM_GUARDMODESTS) 全程 00000000；其余 14174/14240-14243/17159/36174 未收到。推测这些 ID 不经 CAN service 36931 或当前工况/未开启原车哨兵时不广播。
- 结论：新订阅未带来电机功率/回收新字段；电机功率仍只能基于电池功率+车速估算；21177 需在开启原车哨兵时再观察是否变化。
- rc.23：默认主题加故障灯（红/琥珀 ! 圆灯+呼吸+文字）与状态灯（充电中/能量回收/刹车灯，条件显示）；AEB/LKA 不做假灯。

## 11. 车友投喂：人脸注册流程与 SOME-IP 参数（2026-12-25，已归档 docs/reference/）
- 33281/33282 正确身份：appName=`camera_face_pub`，service=36883(0x9013)，instance=36884(0x9014)，group=37121(0x9101)，reliability=1；event=33281/33282，value 单字节 ASCII。
- 33281 开窗脉冲：`"1"` → sleep 100ms → `"0"`（RegisterManager.startFaceRegister）；33282 退出/隐藏：`"0"` → `"1"`（rmICUView）。
- 触发入口：Android 广播 `com.leapmotor.facereg`（facevideo FaceService 动态 receiver，无权限校验）；`am broadcast -a com.leapmotor.facereg` 可拉起注册页并触发同一函数（实测 12-22 21:15）。注册结果回调走 service 4354/instance 20738/group 18178/event 4098（不是 33281 服务）。
- 仪表窗口：FaceRegisterActivity.initICUView：display[2]、type=2003、x=49,y=-50,w=620,h=348,gravity=3,flags=40；WMS 实测 mFrame=[49,136][669,484]，lpRender8；addICUView/rmICUView 随 ScanWidget 可见性。
- 之前失败原因：我们 HTTP 发的是 legacy `/api/someip?service=33281&event=33282`（错身份+raw UDP）；且 33281 必须是严格 100ms 脉冲；pubinit 两条 notify 间隔 ~4.5s 的近似脉冲实测不开孔，点“重新采集”才开（棋盘格）。
- 下一步上车测试（需车在线/有人在车旁）：
  1. 最简单：`adb shell am broadcast -a com.leapmotor.facereg` 触发真实 facevideo 严格脉冲+窗口（会拉起人脸注册页，需退出/恢复；注意这是原车注册流程，仅测试用）；
  2. 或用底座 HTTP native 单次注册/发布 camera_face_pub 33281 `"1"→100ms→"0"` 需要同一进程严格脉冲，普通 `/api/someip?native=1` 单值两次调用间隔太长不行，需加 pulse 能力/专用 helper；
  3. 窗口开孔时看我们 CarTool overlay 是否只在开孔区域可见（纯仪表模式/1005 对比）；验证后退出/发 33282 `"0"→"1"` 关窗。
- 备注：文档只实证左侧 620×348 孔（[49,136,669,484]）；车友说左右各一窗，右侧来源/是否同脉冲待确认。
