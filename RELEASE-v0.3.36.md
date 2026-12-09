# C11CarTool v0.3.36 — 车控功能补全

本版本补齐车控能力，并将已验证的场景模式从「实验性」转为正式功能。

---

## 🎮 车控补全

### 新增：副屏导航栏控制
车控页「其它」分组新增两个按钮：
- **隐藏副屏导航栏**
- **显示副屏导航栏**

实现：
```
action: com.leapmotor.iqiyi.action.nav.visibility
extra:  visibility = 8（隐藏） / 0（显示）
```
普通应用即可发送，无需特殊权限。

> 用途：观影/导航时隐藏副屏导航栏，获得更干净的显示效果。

### 场景模式转正
以下按钮去掉「⚠」实验标记，转为正式功能：
- 小憩模式
- 露营模式
- 哨兵模式

这些通道（`com.leapmotor.speech.tocarcontrol`）已在实车验证过。

---

## 📋 其他改动

- `VehicleController` 新增 `setNavVisibility(boolean hide)` 方法
- `ControlListPage` 新增两个导航栏控制按钮
- `DashboardActivity` 场景模式标签更新

---

## 📦 安装

```bash
adb install -r C11CarTool_v0.3.36_debug.apk
```

**版本信息**：versionCode 42 / versionName 0.3.36

---

## ⚠ 说明

- 副屏导航栏控制为**新增通道**，实车效果待确认
- 场景模式通道已验证，但不同年款车型可能有差异
