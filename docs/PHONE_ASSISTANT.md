# CarAdb 车机助手 v4.8（手机端推荐下载 / 内置底座 rc.6）

> 给车友**手机端**使用的 CarAdb 车机助手成品客户端（`com.car.adb`，v4.8 / versionCode 11），连接车机 WiFi ADB、安装/管理应用、白名单/Dock 快捷功能，并内置最新修复版 C11Privilege 底座。

## 下载
- **GitHub Release v4.7**：https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.8
- **GitHub APK 直连**：https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.8/car-adb-assistant.apk
- **Gitee Release v4.7**：https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.8
- 文件：`car-adb-assistant.apk`，**21,916,207 B**，SHA-256 `0fb343e5daf0f90fc23d03077b6fd6a57b8947a6ecf118b8c9052afd2e440f6b`
- 内置底座：**C11Privilege 0.9.0-rc.6 / versionCode 13**（2,720,272 B / `afe60d9e88eac418f5a09a8996886ac520da64451681dc16998f9d078059d8b8`）
- 历史：v4.5（`68C10938…`）、v4.6（`432e26ab…`）保留在各自 Release。

![CarAdb 车机助手 v4.7 下载二维码](assets/phone_assistant_qr.png)

## v4.8 更新要点
- **内置底座升级 rc.6（启动自动预热 c11d、真实进度/等待式修复、自动补齐权限、修复按钮关联）**：新增全量 SOME/IP 原始事件透传 `raw.someip.<evt>`（351 CAN + WHEEL 12 键；订阅 `raw.*`/`raw.someip.*`；`/api/state?source=raw` 快照；不污染 `signal.*`/telemetry/replay）；保留 rc.4 的权限自检 LED/一键修复、InstallEngine 缓存优先/系统兜底。
- 助手 v4.6 修复继续保留：修复 `shareApk` 的 `Uri.fromFile`（新增只读 `C11FileProvider`，分享/系统安装 `content://` + 临时授权）；非 root 可直接唤起安装内置底座、root 安装失败回退；pm reason64 任何失败都回退 `shellinstall.dex(0x40)`；提权页显示内置底座版本。
- 版本/关于页 v4.7 (versionCode 10)。

## 首次使用提示（重要）
1. 手机安装 CarAdb 助手 v4.7；非 root 点“唤醒/安装 C11Privilege”时如提示未知来源，按引导开启后重试。
2. 车机打开 C11Privilege rc.5 → 主页「权限与安装自检」：首次存储常为红灯（Android 9 运行时未授权）→ 点“修复/一键修复”→ 系统弹窗允许存储 → 变绿；其余通知/未知来源/c11d/车控写权限按需修复。
3. 若拒绝存储：更新安装自动回退“内部缓存 + 系统安装器”（需未知来源），不再直接报 `/sdcard/.c/install_N.apk (Permission denied)`。
4. 客户端 raw 订阅：`ActiveLinkClient.subscribeRaw()`（等价 `subscribeEdge("raw.*")`）；只需要的精确事件可 `subscribeEdge("raw.someip.1110")`；详见 `docs/reference/ACTIVELINK_V1.md` §9。

## 主要功能
- 扫描/连接车机 WiFi ADB（官方 adb runtime，按 ABI 解压）、设备列表、应用搜索、Launcher 入口枚举与启动
- 双模式安装（pm reason64 → shellinstall.dex 0x40 回退）
- U盘应用白名单可视化（`key_usb_list_installed` 行驶/自动全屏/副屏开关）、添加应用、备份白名单/Dock 日志
- 内置 C11Privilege 底座（最新 rc.5）、shellinstall.dex、多 ABI adb bundle
- 权限页、仪表全屏让位（经底座 SOME/IP）、快捷工具等

> 仅本人授权车辆、驻车研究；OTA/厂商策略可能变化，风险自担。
