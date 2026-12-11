# C11Dvr 行车记录 / 哨兵

## 状态
✅ 基础骨架：rec/ 16类 + avm/ 4类 源码已就位（20 个 Java 文件）
待接口对接后编译（依赖 JNI + 授权底座）。

## 源码内容
**rec/**（16类）：取帧/编码/落盘/断电保护全套
- `QCarCamJni` / `RecordService` / `RecordConfig`
- `MediaCodecFrameSink`（H265优先）/ `SafeMp4Writer`
- `H264ByteRingBuffer` / `MotionDetector` / `PowerStateWatcher`
- `RecordingController` / `RecordingStateMachine` / `RecordingQuotaManager` 等

**avm/**（4类）：BEV 算法
- `BevStitcher` / `FisheyeModel` / `Homography` / `BevActivity`

## 用户新增需求
**行车第三人称视角**：用 BEV/环视做车外第三人称显示。
需 lp_around 权限（leapmotor 域）——依赖权限桥打通。

## 后期任务
1. 对接 C11Privilege 授权底座（取帧需要 HAB 权限）
2. 改包名 com.c11.cartool → com.c11.dvr
3. 补 JNI 库（jniLibs arm64-v8a 三个 so）
4. 实现第三人称视角
5. 上机验证

## 当前状态
基础阶段：源码保留原样（package 仍是 com.c11.cartool），编译待完善阶段处理。
