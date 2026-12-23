# CarAdb 车机助手 v4.8（v11）· 内置底座 rc.6（启动自动预热/权限自补齐）

> 手机端成品客户端 `com.car.adb`，versionName 4.8 / versionCode 11；本次同步内置最新底座 rc.6（启动自动预热 c11d + 自动补权限 + 等待式修复进度），保留 v4.6/v4.7 全部修复。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,916,207 B**，SHA-256 `0fb343e5daf0f90fc23d03077b6fd6a57b8947a6ecf118b8c9052afd2e440f6b`
- 内置底座：**C11Privilege 0.9.0-rc.6 / v13**，2,720,272 B / SHA-256 `afe60d9e88eac418f5a09a8996886ac520da64451681dc16998f9d078059d8b8`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v4.8`；签名同旧版 `de4b2208…`，可覆盖升级。

## 更新要点
- 内置底座 rc.6：底座启动即自动预热 c11d（无需用户点修复）；`C11dBootstrap` 真实状态机/进度；修复按钮 action 关联修复；等待预热完成后自动 `pm grant`/appops/mkdir 补齐权限；主页 LED 实时进度、不再误报失败。
- 保留 rc.5 raw 透传、rc.4 SelfCheck/缓存优先安装、v4.6 FileProvider/非 root 安装/回退 shellinstall 等全部修复；版本/关于页 v4.8 (versionCode 11)；更新页二维码/URL 已同步 v4.8。
- 验证：构建成功、embedded base 哈希一致、无输入文案/结构核对；**未实机/实车验证**（车锁/哨兵 ON）。
