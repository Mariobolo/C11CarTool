# CarAdb 车机助手 v4.6（手机端推荐下载 / 内置最新底座 rc.4）

> 给车友**手机端**使用的 CarAdb 车机助手成品客户端（`com.car.adb`，v4.6 / versionCode 9），用来连接车机 WiFi ADB、安装/管理应用、白名单/Dock 快捷功能，并内置最新修复版 C11Privilege 底座。
> 本页链接对应 GitHub Release 资产（Gitee 同步镜像）；APK 为预编译成品。

## 下载
- **GitHub Release v4.6**：https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.6
- **GitHub APK 直连**：https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.6/car-adb-assistant.apk
- **Gitee Release v4.6**：https://gitee.com/MarioBolo/C11CarTool/releases/tag/car-adb-assistant-v4.6
- 文件：`car-adb-assistant.apk`，**21,912,111 B**，SHA-256 `432e26abbad2c6913882bfd75ef9315b09c82dfb8021618bcc847cfb8b121871`
- 内置底座：**C11Privilege 0.9.0-rc.4 / versionCode 11**（2,707,164 B / `e0aaea7c025fbeb7e27d3be2aa5239a4322b531742fa82018e74d8125a3eb60d`）
- 历史：v4.5（21,670,447 B / `68C10938…`）保留在 `car-adb-assistant-v4.5`。

![CarAdb 车机助手 v4.6 下载二维码](assets/phone_assistant_qr.png)

## v4.6 更新要点
- **内置底座升级为 rc.4**：底座主页新增**权限与安装自检 LED + 一键修复**（存储权限/真实写探针、通知/防杀渠道、安装进度通知、未知来源、c11d 特权通道、车控写权限）；`InstallEngine` 改缓存优先+权限降级，修复新装 `C11安装失败:/sdcard/.c/install_5.apk (Permission denied)`。
- **修复分享 bug**：旧 `Uri.fromFile`（Android 7+ 会崩）→ 新增只读 `C11FileProvider`（`content://com.car.adb.provider/C11Privilege.apk` + 临时授权）。
- **非 root 可直接安装/更新内置底座**（系统安装器 + 未知来源引导）；有 root 仍 `su pm install -r -g`，失败回退系统安装器。
- **安装回退更稳**：`pm install -r --install-reason 64` 任何失败（Unknown option/-116/权限）都自动回退 `shellinstall.dex(0x40)`，不再仅限 Unknown option。
- 提权页显示内置底座版本；README/关于页升级 v4.6。

## 首次使用提示（很重要）
1. 手机安装 CarAdb 助手（v4.6）；非 root 点“唤醒/安装 C11Privilege”时，如系统提示需允许安装未知来源，按引导开启后重试。
2. 车机上打开 **C11Privilege 0.9.0-rc.4** → 主页顶部「权限与安装自检」：
   - 首次全新安装存储权限通常是**红灯**（Android 9 运行时权限未授予）；
   - 点该项“修复”或“一键修复”→ 系统弹“允许访问存储”→ 允许后探针通过变绿；
   - 其他黄灯：通知/未知来源/c11d/车控写权限按需修复；全部关键项绿后再进更新中心下载更新。
3. 如果拒绝存储权限：更新/安装会自动回退“私有缓存 + 系统安装器”（需允许未知来源）；不再直接报 `/sdcard/.c/install_N.apk (Permission denied)`。
4. 车机/手机均仍遵循：仅本人授权车辆、驻车研究，风险自担；OTA/厂商策略可能变化。

## 主要功能
- 扫描/连接车机 WiFi ADB（官方 adb runtime，按 ABI 解压）、设备列表、应用搜索、Launcher 入口枚举与启动
- 双模式安装（pm reason64 → shellinstall.dex 0x40 回退）
- U盘应用白名单可视化（`key_usb_list_installed` 行驶/自动全屏/副屏开关）、添加应用、备份白名单/Dock 日志
- 内置 C11Privilege 底座（最新 rc.4）与 shellinstall.dex、arm64/其他 ABI adb bundle
- 权限页、仪表全屏让位（经底座 SOME/IP）、快捷工具等
