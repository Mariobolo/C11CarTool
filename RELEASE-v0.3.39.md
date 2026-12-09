# C11CarTool v0.3.39 — 行车记录控制页

本版本完成行车记录的**用户界面层**：SAF 目录选择、录制控制、配额调节、开机自动录制开关。

> 至此行车记录除「QCarCam 实际取帧」与「MP4 编码写入」外，其余全部就绪。

---

## 🎬 录制控制页

主界面 Dock 新增 **「🎬 录制」** 入口。

### 保存目录（强制）
- 点击「选择保存目录」→ 调起系统文件选择器（SAF）
- 选择后**持久化权限**（重启仍可用）
- **未选择目录时「开始」按钮禁用**，状态显示红色提示
- 目录失效时提示「目录已失效，请重新选择」

### 录制控制
- **开始 / 暂停 / 停止** 三个按钮
- 暂停后可点开始恢复
- 状态实时显示（录制中/已暂停/已停止/错误），带颜色区分

### 存储配额
- 滑块调节 **50%~90%**
- 显示「占用上限: N%（默认 80%，最高 90%）」
- 调整即持久化

### 开机行为
- 「开机自动录制：开/关」按钮
- 默认关闭

---

## 🔧 新增组件

### `RecordingSettings`（配置模型，18 项 PC 自测通过）
纯逻辑类，无 Android 依赖：
```
✓ 默认无目录/不能录    ✓ 默认配额80      ✓ 默认不自动录
✓ 设置后有目录/能录    ✓ 记住已选过      ✓ 目录名正确
✓ 清除后无目录/不能录  ✓ 仍记住选过      ✓ 配额下限50
✓ 配额上限90           ✓ 合法值保留      ✓ 自动录已开
✓ 空URI不算选          ✓ 空URI不记选过   ✓ 摘要含未选择
```

**核心约束**：`canRecord()` 在未选目录时返回 false —— 从逻辑层保证"未选目录禁止录制"。

### `RecordingStore`（持久化）
- SharedPreferences 保存目录 URI / 名称 / 配额 / 开机自动
- `takePersistableUriPermission` 持久化 SAF 权限
- `releasePersistableUriPermission` 清除授权
- `everSelected()` 区分"从未选"与"选过但失效"

### `RecordingActivity`（UI）
- 完整控制界面（玻璃卡片风格，与主界面一致）
- SAF 目录选择 `ACTION_OPEN_DOCUMENT_TREE`
- 状态回调驱动 UI 更新
- 退出时自动停止录制

---

## 📋 待实机接入（仅剩两项）

| 项 | 说明 |
|---|---|
| QCarCam 实际取帧 | 参数标定（`TODO-CALIBRATE` 已标注） |
| MP4 编码写入 | 实现 `RecordingController.FrameSink` 接口（MediaCodec + MediaMuxer） |

> `RecordingActivity` 中 `controller.start(libDir, 0, 4)` 的 inputId/buffer 数
> 为占位值，已在代码注释标注 `⚠ 待标定`。

---

## 📦 安装

```bash
adb install -r C11CarTool_v0.3.39_debug.apk
```

**版本信息**：versionCode 45 / versionName 0.3.39

---

## ⚠ 说明

- 录制 UI 与配置逻辑已完整实现，PC 端 18 项自测通过
- 点击「开始」会尝试启动 QCarCam，但因参数未标定可能失败并提示
- 目录选择、配额调节、开机开关均可正常使用
