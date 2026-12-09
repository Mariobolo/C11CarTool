# C11CarTool v0.3.31 — 权限自检与静默授权

本版本聚焦**权限获取的最小打扰化**：启动自动静默自检，能静默拿到的一律静默拿，只在确实拿不到时才提示用户。

---

## 🔑 权限自检与静默授权

### 核心思路
```
ADB 已连接 → 直接 pm grant / appops set 静默授予（零打扰）
     ↓ 不可用
无障碍服务 → 自动确认 ADB 授权弹窗
     ↓ 不可用
系统设置页 → 仅在必要时引导，且一次只跳转一项
```

### 新增 `PermissionCenter`
统一管理六项权限的检测与授予：

| 权限 | 级别 | 获取方式 |
|---|---|---|
| **ADB 连接** | 必须 | 车机 Demo 入口（无障碍可自动点击）|
| **安全设置写入**<br>`WRITE_SECURE_SETTINGS` | 必须 | ADB `pm grant` 静默授予 |
| 悬浮窗 | 可选 | ADB `appops set` 静默授予 |
| 无障碍服务 | 可选 | ADB 写入 secure settings 静默启用 |
| 定位 | 可选 | 系统授权 |
| UDS 诊断网关 | 可选 | **无需授权**（纯 TCP 通道）|

### 静默授予的触发时机
ADB 连接成功后自动执行（后台线程，不阻塞）：
```
pm grant com.c11.cartool android.permission.WRITE_SECURE_SETTINGS
pm grant com.c11.cartool android.permission.READ_LOGS
appops set com.c11.cartool android:system_alert_window allow
settings put secure enabled_accessibility_services <追加本服务>
settings put secure accessibility_enabled 1
```

> 无障碍服务采用**追加**而非覆盖，不会清掉用户已启用的其他无障碍应用。

### 新增权限自检页
主界面 Dock 新增 **「🔑 权限」** 入口。

打开即自动执行「检测 → 静默授权 → 复检」，用户无需任何操作。页面显示：
- 顶部：一句话摘要（`✅ 权限完备` / `⚠ 缺 N 项必需权限`）
- 中部：每项权限的状态（已获得 / 缺失（必须）/ 缺失（可选））
- 已静默授予的项会提示「已静默授予 N 项，无需手动操作」
- 仅对**确实无法静默获取**的项显示「开启」按钮

### 技术细节
- `WRITE_SECURE_SETTINGS` 无法通过 `checkSelfPermission` 检测（系统权限不在应用清单校验范围）
  → 采用**无害写入试探**：写回当前值，不改变任何状态
- ADB 未连接时 `autoGrant()` 直接返回，不做任何打扰
- 所有授予操作在后台线程执行，不阻塞 UI

---

## 📋 其他改动

- `C11AssistService` 新增 `SERVICE_NAME` 公开常量（供自检与静默启用使用）
- `Sh.java` ADB 连接成功分支新增静默权限授予调用
- 新增 `assist/PermissionCenter.java`（约 330 行）
- 新增 `assist/PermissionsActivity.java`（约 240 行，权限自检页）
- Manifest 注册 `PermissionsActivity`
- Dock 从 13 项扩为 14 项（新增「🔑 权限」）

---

## 📦 安装

```bash
adb install -r C11CarTool_v0.3.31_debug.apk
```

**版本信息**：versionCode 37 / versionName 0.3.31

---

## ⚠ 说明

- 权限授予仅在 ADB 已连接时自动进行；ADB 未连接时不会打扰用户
- 所有授予操作可逆，卸载应用即清除
- 无障碍服务为**追加**方式，不影响用户已有的其他无障碍应用
- **待实车验证**：本次提交时车机不在线，静默授权效果需上车确认
