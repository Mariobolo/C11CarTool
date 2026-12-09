# C11CarTool v0.3.38 — QCarCam JNI 框架

本版本建立 **QCarCam JNI 直调框架**，把摄像头访问从「外部工具批处理」升级为「原生接口调用」，
并串通「帧回调 → 运动检测 → 状态机 → 配额决策」的完整链路。

> ⚠ 本版本为**框架层**：核心参数（input 表、buffer 数量、帧格式）需实机标定，
> 代码中已用 `⚠ TODO-CALIBRATE` 明确标注。

---

## 🔧 QCarCam JNI

### 为什么改用 JNI
原方案（`QCarCamEngine`）通过 ProcessBuilder 调 `cam_probe` / `xp_capture` 跑批处理：
- ❌ 无法拿实时帧流（只能录完再读文件）
- ❌ 无法在录制中做运动检测/异常判定
- ❌ 每次启动进程开销大

JNI 直调 `libais_client.so`：
- ✅ 回调式帧流，可实时处理
- ✅ 零拷贝（共享内存），CPU 占用低
- ✅ 支持动态启停

### 接口设计 `QCarCamJni`

```
initialize(libDir)   初始化（dlopen 加载 libais_client.so）
queryInputs()        查询 input 表        ⚠ 返回值语义待标定
open(inputId)        打开摄像头           ⚠ 编号待标定
setBuffers(count)    设置帧缓冲           ⚠ 数量待标定（建议 4~8）
start()              开始采集 → 帧回调
stop()               停止采集
close() / uninitialize()
```

**安全设计**：
- 全部通过 `dlopen/dlsym` 动态加载，**无编译期依赖**
  → 车机没有该库也能正常安装（运行时降级到外部工具方案）
- 所有 native 调用包 try/catch，`isAvailable()` 返回加载状态
- 符号缺失不致命，运行时判断

### 原生实现 `qccamjni.c`
- 采集线程独立（`pthread`），通过 `dispatchFrame` 回调 Java
- 帧缓冲 malloc + 循环读取，退出时释放
- 错误通过 `dispatchError` 上报
- JNI_OnLoad 缓存 JavaVM，避免线程 Attach 问题

### ⚠ 待实机标定项
| 项 | 状态 |
|---|---|
| AIS 结构体字段布局 | ⚠ 待标定 |
| input 表返回格式与语义 | ⚠ 待标定（当前返回空数组） |
| 帧格式（UYVY/NV12）与 stride | ⚠ 按 UYVY 1920×1080 假设 |
| buffer 数量 | ⚠ 待标定 |
| 拉模式 vs 回调模式 | ⚠ 若缺 `get_frame` 需改回调注册 |

---

## 🎬 录制链路打通

新增 `RecordingController`，把各层串起来：

```
QCarCam 帧回调
    ↓
MotionDetector（帧差法，纯 Java）
    ↓ 异常判定
RecordingStateMachine（切详细录制/恢复常规）
    ↓ 超时切段
RecordingQuotaManager（配额决策，删最早/保护停止）
    ↓
FrameSink（写文件，待接入 MediaCodec）
```

### MotionDetector（新增，13 项自测通过）
帧差法检测：
- 16×16 亮度网格降采样（UYVY 取 Y 分量）
- 平均差 ≥ 8 → 有运动
- 平均差 ≥ 45 或单格突变 ≥ 90 → 异常（切详细录制）

自测覆盖：
```
✓ 首帧不异常      ✓ 相同帧不异常    ✓ 轻微变化不异常
✓ 剧烈突变是异常  ✓ 局部亮块是异常  ✓ 中度变化有运动
✓ 静止无运动      ✓ reset后首帧正常 ✓ 空数据安全
✓ 零宽安全        ✓ 帧大小正确      ✓ 阈值可调
✓ 高阈值不误报
```

---

## 📋 工程配置

- 新增 `app/src/main/cpp/qccamjni.c`（JNI 实现）
- 新增 `app/src/main/cpp/CMakeLists.txt`
- `build.gradle`：配置 `externalNativeBuild`、`ndkVersion 23.2.8568313`、`abiFilters arm64-v8a`
- 新增 `rec/QCarCamJni.java`、`rec/MotionDetector.java`、`rec/RecordingController.java`

**构建验证**：`libqccamjni.so`（11704 字节）已打包进 APK

---

## 📦 安装

```bash
adb install -r C11CarTool_v0.3.38_debug.apk
```

**版本信息**：versionCode 44 / versionName 0.3.38
**APK 大小**：4.9 MB

---

## ⚠ 说明

- **本版本为框架层**，QCarCam 实际取帧需实机标定参数
- 录制写入 MP4（MediaCodec/MediaMuxer）待接入
- 运动检测逻辑已 PC 端 13 项自测通过
- 若 JNI 加载失败，自动降级到原有外部工具方案
