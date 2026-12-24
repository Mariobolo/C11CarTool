# C11CarTool v0.8.0-rc.7 · 1004/1005 发送修复 + display2 顶层 overlay + TPMS 按轮位 42 项

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.8.0-rc.7","versionCode":74,"rc":7} -->

> 1004/1005 发送失败根因已定位并实车验证修复；display2 顶层显示改用与车友旧「仪表接管」相同的 SYSTEM_ALERT_WINDOW overlay（车机 ADB 掉线，overlay 实车视觉待复测）；能源页扩为 42 项遥测。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.8.0-rc.7.apk` | 3,083,248 B | `bc9376a537fb86796699040960a37af8a48274799cc89716496329e86c2f3fae` |
| `SHA256SUMS.txt` | 93 B | `8a77c3da9d2e5d0f546451fdb0e6a7c4416c095c4c599d60bcd22043e859f9e8` |
- v74 / `0.8.0-rc.7`；tag `c11cartool-v0.8.0-rc.7`。

## 修复：1004/1005 发送失败（实车验证）
- 根因：`BaseClient.get()` 用 `!p.contains("t=")` 判断是否已带 token，而 `event=1004` 的 `event=` 末尾正好含 `t=` → 永不追加 `&t=<每日token>` → `/api/someip` 返回 401 → `BaseClient` 返回 null → 界面显示发送失败/无响应；底座 native 实际未执行。
- 修复：参数边界正则 `(?:[?&])t=` 判断，仅当 URL 已有 `t` 参数才不追加。
- 实车验证：
  - 底座直接调用（带当日 token）：1004=1、1004=0、1005=1、1005=0、1004+1005=1、同时恢复=0 全部 `success:true / notified:true`，约 1.0–1.1s；pubinit 日志 init/add_group/add_event/start/notify 全通过。
  - CarTool rc.6 UI 点 1004=1：`已选择 1004 · value=1 已启动 · 1167ms · success:true`（c11d audit exit0）；`投屏仪表盘` 成功在 **displayId=2** 启动 DashboardActivity（+327ms，有 surface）。

## 新增（rc.7）：display 2 顶层 overlay（解决“仪表盘在最下边”）
- 现象：普通 Activity 在 display2 上被 `com.rightware.kanzi.c11carcontrol202008` 图层压在底层；1004 让位了但 dashboard 看不见。
- 对照车友旧工具：CastTest《仪表接管》用 `createDisplayContext(display2).getSystemService(WindowManager).addView` + `TYPE_APPLICATION_OVERLAY (2038)`；星仪 `Presentation` 未在 C11 实车验证。
- 新增 `DashboardOverlay`：display2 上全屏 `TYPE_APPLICATION_OVERLAY` 窗口，`NOT_FOCUSABLE|NOT_TOUCH_MODAL|LAYOUT_IN_SCREEN|FULLSCREEN|KEEP_SCREEN_ON`、RGBA_8888、MATCH_PARENT；复用 ThemeRenderer/DashboardData/.cpdash.json 主题；400ms 刷新 + 动画 invalidate；停止时 `removeViewImmediate` + 1004=0/1005=0。
- `AndroidManifest` 新增 `SYSTEM_ALERT_WINDOW`；无权限时回退旧 Activity 并抛明确提示；`DashboardController.isShowing/currentThemeName/stop` 已适配 overlay。
- 车机 ADB 在实车验证前掉线（10.175.144.14:5555 不可达），**overlay 视觉与停止/恢复待车机上线后实测**；安装后需授予悬浮窗：
  `adb shell appops set com.c11.cartool SYSTEM_ALERT_WINDOW allow`（或系统设置允许“显示在其他应用上层”）。
- 顺手修 `DashHandoff` 成功详情：native 返回 `mode=native`，此前显示“通道=?”；现在回退读取 `mode`。

## 遥测展示：42 项
- 在 rc.4 的 34 项基础上新增 8 个按轮位 TPMS 字段：`tirePressurePos0..3KpaRaw`、`tireTempPos0..3CRaw`。
- 标签：前轴轮位0/1（压力/胎温）、左后（轮位2）、右后（轮位3）——依据 2026-12-24 手机胎压核对（左后 214、右后 225、前轴 222；详见 docs/reference/DRIVE_SIGNAL_CALIBRATION_20261224.md）。
- 实车 HTTP live 验证：pos0=222/7°C、pos2=214/9°C、pos3=225/8°C；前轴 0/1 左右仍待单侧对照确认。

## 已知边界
- overlay display2 实车视觉、隐藏/恢复尚未验证（待车机 ADB 上线）。
- 1004/1005 组合模式、主导航/原仪表视觉最终确认待复测。
