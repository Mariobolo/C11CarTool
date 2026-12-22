# CarAdb 车机助手 v4.6（v9）· 内置底座 rc.4 + 修复分享/安装问题

> 手机端成品客户端（`com.car.adb`，versionName 4.6 / versionCode 9），配套 C11Suite 四套件；本次更新内置最新修复底座并修若干已知问题。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,912,111 B**，SHA-256 `432e26abbad2c6913882bfd75ef9315b09c82dfb8021618bcc847cfb8b121871`
- Release tag：`car-adb-assistant-v4.6`（GitHub/Gitee 双平台）
- 签名：CN=CarAdb Assistant (debug.keystore, 与 v4.5 同签名 `de4b2208…`)；覆盖升级正常。

## 本版更新（相对 4.5 / v8）
1. **内置 C11Privilege 更新为最新 rc.4 / v11 APK**（2,707,164 B / SHA-256 `e0aaea7c025fbeb7e27d3be2aa5239a4322b531742fa82018e74d8125a3eb60d`）：含主页权限/安装自检 LED、一键修复存储/通知/未知来源/c11d、`InstallEngine` 缓存优先+系统兜底、c11d bootstrap/互斥保护、native SOME/IP c11d 加速等。
   - 提权页显示“内置底座版本: 0.9.0-rc.4 (versionCode 11)”。
2. **修复“保存/发送辅助软件”崩溃隐患**：旧 `PrivilegeHelper.shareApk` 注释写改 `content://` 但代码仍 `Uri.fromFile`（Android 7+ FileUriExposedException）；新增只读 `C11FileProvider`（authority `com.car.adb.provider`，exported=false + 临时读授权），分享与安装均走 `content://`。
3. **非 ROOT 可直接安装/更新内置底座**：提权页“唤醒/安装 C11Privilege”在无 root 时唤起系统安装器（`ACTION_VIEW` + MIME + 临时读授权）；若未允许安装未知来源则先跳转授权设置；有 root 仍 `su pm install -r -g`，失败自动回退系统安装器。
4. **双模式安装回退更稳**：`pm install -r --install-reason 64` 失败时不再只对 `Unknown option` 回退；任何失败（含 `-116` 白名单/权限错误）都自动回退 `shellinstall.dex(0x40)` 会话安装。
5. 版本/关于页更新为 v4.6 (versionCode 9)。

## 使用与权限提示（首次）
- 手机端：如用“非 root 安装内置底座”，首次需允许 CarAdb 助手“安装未知应用”（设置页跳转后开启），再点安装。
- 车机端：打开更新后的 C11Privilege 底座（0.9.0-rc.4）→ 主页顶部「权限与安装自检」：首次存储应为红灯（未授权）→ 点“修复”或“一键修复”→ 系统弹“允许访问存储”→ 允许后 LED 变绿，再更新/安装。
- 若拒绝存储：安装会尝试回退“内部缓存 + 系统安装器”（需允许未知来源），不再只报 `/sdcard/.c/install_N.apk (Permission denied)`。
- v4.5 -> v4.6 覆盖安装保留数据；内置底座需在提权页点一次“唤醒/安装 C11Privilege”完成更新（或从更新中心/Release 单独下载）。

## 验证
- 已构建：aapt2/javac/d8/apksign 成功；APK 内置 `assets/C11Privilege.apk` 核对为 rc.4 同哈希；dex 含 `C11FileProvider`/`embeddedPrivilegeInfo`/v4.6。
- **未实机/真车验证**：车/手机端实际安装、FileProvider 分享、非 root 系统安装、内置底座自检与修复需实机确认（车已锁/哨兵 ON）。
