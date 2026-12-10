# C11CarTool v0.3.43 发布说明

## 核心修复

### 1. ADB 授权记忆失效 —— 协议层根因修复
- **根因**：`AUTH_TYPE_RSA_PUBLIC` 认证包错误地发送了 base64 文本（`"QAAA..."`），
  而 ADB 协议要求 **524 字节二进制 RSAPublicKey 结构**。
  adbd 把文本当结构体解析（`words=0x41414151`）→ 授权记录损坏 →
  `Invalid base64 key` → "一律允许"永远无效。
- **修复**：分离 `adbPublicKeyRaw`（二进制，发 AUTH payload）与
  `adbPublicKeyLine`（base64+comment，adb_keys 格式）。
- **验证**：`/api/adb-debug` 显示 `authPayloadLen=524`、`payloadHeadIsBinary=true`、
  `formatOk=true`。

### 2. ADB 重复授权弹窗 —— 心跳风暴根治
- **根因**：心跳每 20s 检测，未授权状态下断线就重连 →
  `send_auth_request` → 每次弹授权框，永不停止。
- **修复**：未授权时暂停自动重连，只在"已授权但断线"时重连。
- **验证**：120 秒内 0 次弹窗，ADB 稳定 `uid=2000`。

### 3. ADB shell 真实退出码解析
- ADB `shell:` 协议本身不传退出码，旧实现恒返回 `exit=0`。
- 命令末尾追加 `echo __C11EXIT_<token>__$?` 探针，从输出尾部解析真实退出码。
- 8 项自测通过（成功/失败/多行/诱饵/127/无标记兜底等）。

### 4. 统一调试接口 `/api/selftest`
- 一条命令自检全部子系统：app-context / ADB / HAB / settings /
  system_sdk(VIN) / H265 编码器。
- 支持 `?only=adb|cam|car|sdk|codec` 单项测试。
- debuggable 版使用固定 token `c11debug`，无需再从 logcat 捞随机 token。
- 实测 6/6 全过。

### 5. QCarCam 取帧 JNI 修复
- `qcarcam_initialize` 改为传配置结构体（实测 `v=0x40001`），
  旧代码无参调用必失败。
- `load_lib` 改为优先裸库名 dlopen（绕开 Android 7+ linker namespace 限制）。
- 新增 `jniLibs/arm64-v8a/` 随 APK 安装相机库。

### 6. WebServer 其他
- 新增 `/api/qccam-probe` 取帧能力探测端点。
- 端口自适应：首选 8081 被占用时自动递增（实车实测切到 8080）。

## 上机验证摘要（2026-12-09/10）
- ADB：`authPayloadLen=524`，`payloadHeadIsBinary=true`，120s 无弹窗
- HAB：`hab=true`，JNI 可加载
- VIN：`LFZ63AL50PD104416`
- H265：`OMX.qcom.video.encoder.hevc`
- 取帧：4 路 1920x1300 UYVY 稳定 25FPS（外部工具验证）

## 兼容性
- Android 9 / API 28 / arm64-v8a
- 无需 root、无需改系统分区
