# CarAdb 车机助手 v4.5（手机端推荐下载）

> 这是给车友**手机端**使用的 CarAdb 车机助手成品客户端，用来连接车机 WiFi ADB、安装/管理应用、触发快捷功能；与四套件配套使用。  
> 本页二维码/按钮对应的下载直连是 GitHub Release 资产，不是仓库源码；APK 为预编译成品。

## 下载

- **Release 页面**：https://github.com/Mariobolo/C11CarTool/releases/tag/car-adb-assistant-v4.5
- **APK 直连**：https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.5/car-adb-assistant.apk
- 文件：`car-adb-assistant.apk`，21,670,447 B，SHA-256 `68C109381C9012D607D2BDD0031CBC7A37D4BB6005C5236F3FA83F5BBAD32296`
- 包信息：`com.car.adb`，versionName `4.5`，versionCode `8`

![CarAdb 车机助手 v4.5 下载二维码](assets/phone_assistant_qr.png)

## 主要功能（v4.5）

- 扫描车机并显示可点击设备列表（扫码/连接进度、本机 IP 显示）
- 应用列表搜索（包名/应用名）、Launcher Activity 入口枚举与直接启动
- 双模式安装：先试 `pm install -r --install-reason 64`（部分车机不支持），自动回退 `shellinstall.dex` 会话安装（`setInstallReason(0x40)`，绕过零跑白名单 -116）
- U盘应用白名单可视化编辑（`key_usb_list_installed`，行驶/自动全屏/副屏开关）、添加应用、备份白名单/Dock 日志
- 内置 `C11Privilege.apk`（底座）与 `shellinstall.dex`、arm64 adb bundle 等资源
- 辅助：仪表全屏让位、快捷功能触发、提权页指引等

## 使用前提与说明

- 车机需开启 WiFi ADB（零跑车机需工程密码/已开启 ADB；底座提供 `/api/boot-adb` 辅助时按实际状态为准）。
- 仅用于个人授权车辆研究；侧载第三方应用可能影响质保/OTA 后策略变化，风险自担。
- 安装 `C11Privilege`/`C11CarTool` 若遇 `-116`，助手会回退 `shellinstall.dex`（installReason=0x40）；本仓库底座更新页左上角也已放推荐下载二维码，与本文直连一致。
- 二维码图：`docs/assets/phone_assistant_qr.png`（540×540，编码上述 APK 直连）；底座 App 内同步一份 `apps/C11Privilege/app/src/main/assets/phone_assistant_qr.png`，`UpdateActivity` 更新页左上角展示。
