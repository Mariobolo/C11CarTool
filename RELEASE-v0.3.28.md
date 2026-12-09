# C11CarTool v0.3.28 — 车机原生摄像头（QCarCam/AVM）机制接入

> 发布日期：2026-10-25 ｜ 提交：819329a（main） ｜ APK：release/apk/C11CarTool_v0.3.28_debug.apk（3.8MB）

## 本次内容

基于对车机原生摄像头通道的分析，把两套摄像头能力接入 C11CarTool：

1. **QCarCam 原生摄像头直采（高通 8155）**
   - 车机摄像头不走 Android Camera2，由高通 QCarCam 硬件抽象管理；
   - 引擎资源并入 `assets/qccam/`（cam_enum / cam_probe / xp_capture + libais_client.so 等 3 个库）；
   - 新增 `QCarCamEngine`：释放引擎 → 枚举 input 表 → 逐路开流标定视角 → 单路直采录制（UYVY 原始帧）；
   - 默认视角映射 0:Front 1:Right 2:Rear 3:Left（零跑 BSP 可能重映射，以上车标定为准）。

2. **系统 AVM 控制（lmos.framework.core.cam.AvmCtrlManager 反射）**
   - 新增 `AvmCtrlReflect`：getInstance + switchAngle / rotate3D / enableTrack / enableTs；
   - 可控制真实 360 全景视角切换、3D 旋转、轨迹线/透明底盘（参数值域待实车标定）。

3. **摄像头预览页（CamPreviewActivity）增强**
   - 新增「QCarCam 直采」区：枚举 input 表 / 逐路开流标定 / 录 cam0-3 各 5s；
   - 新增「AVM 控制」区：switchAngle 角0-3 / rotate3D / enableTrack / enableTs 测试按钮；
   - 引擎调用全部后台线程 + 超时保护，结果回显页面，不阻塞主线程。

## 上机验证清单（v0.3.28）

1. 摄像头预览页 →「枚举 input 表」→ 记录实际 input id 与 desc（确认 BSP 重映射结果）；
2. →「逐路开流标定」→ 确认 front/rear/left/right/cabin 对应 input id；
3. →「录 cam0-3 各 5s」→ 播放 UYVY 原始帧确认视角/分辨率/帧率；
4. AVM 控制区逐个试 switchAngle(a,0) 与 rotate3D → 看 360 画面是否切视角；
5. 若直采可用 → 下一版接入实时预览（管道读帧 + YUV 渲染）；
6. 若 AVM 反射可用 → 3D 车模页对接真实相机、转向灯 360 增强切 AVM 视角。

## 已知边界

- 直采输出为 UYVY 原始帧文件（filesDir/qccam/out_camN.uyvy），实时预览链路待下一版；
- AvmCtrlManager 参数值域未标定，需实车逐个试；
- 引擎工具为 NDK arm64（Android 28/30），仅 arm64 车机可用（C11 8155 满足）。
