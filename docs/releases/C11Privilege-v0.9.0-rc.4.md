# C11Privilege v0.9.0-rc.4 · 发布候选（权限与安装自检 LED + 一键修复 + 安装缓存优先/权限降级）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.4","versionCode":11,"rc":4} -->

> RC / prerelease，老 debug 签名。修复车友反馈 `C11安装失败:/sdcard/.c/install_5.apk (Permission denied)`：根因是新装未授予存储运行时权限，而旧版直接在 App 进程 Java 写 `/sdcard/.c`。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.4.apk` | 2,707,164 B | `e0aaea7c025fbeb7e27d3be2aa5239a4322b531742fa82018e74d8125a3eb60d` |
| `SHA256SUMS.txt` | 95 B | `44be4658717057bfdbba45fcb6efa014f55c69e2b69283b110e9428dde0a181d` |

- `com.c11.privilege` / `0.9.0-rc.4` / **versionCode 11**；tag `c11privilege-v0.9.0-rc.4`。
- **本 APK 已内置到 CarAdb 车机助手 v4.6（v9）**：内置大小/哈希一致。

## 本版修复/新增
### 1. 新 `SelfCheck` 权限/健康自检 + 底座主页 LED 卡片
- 主页顶部「权限与安装自检 · 逐步指示灯」：每项 LED（绿=正常 / 黄=降级可用 / 红=阻塞）+ 说明 + 单项「修复」+「一键修复」+「重新自检」：
  1. 存储权限与 `/sdcard/.c` 可写（READ/WRITE 授权 + **真实写入/删除探针**）
  2. 前台服务 / 防杀通知（通知总开关 + `c11_priv` 渠道 + 1001 常驻）
  3. 安装进度通知（`c11_install` 渠道 / 1002）
  4. 安装未知来源（`canRequestPackageInstalls`；静默可用时黄色，不阻断）
  5. 特权静默通道（c11d 可用=绿；否则黄，可点修复预热）
  6. 车控写权限（`WRITE_SECURE_SETTINGS`；独立高级项，不影响安装）
- 修复动作：
  - 存储：系统运行时申请（`requestPermissions`），授权后自动继续自检/修复；已有 c11d 时特权自修 `pm grant READ/WRITE_EXTERNAL_STORAGE`、`WRITE_SECURE_SETTINGS`、`appops set REQUEST_INSTALL_PACKAGES allow`、`mkdir -p /sdcard/.c; chmod 0771`；
  - 通知/安装通知：跳系统通知设置；
  - 未知来源：先尝试特权 appops，失败跳系统设置；
  - c11d：触发 `C11dBootstrap.requestAsync` 预热。
- 不隐瞒权限状态，不绕过系统首次授权弹窗（首次无特权通道时必须用户点允许）。

### 2. `InstallEngine` 缓存优先 + 权限降级
- 来源（`/sdcard/...` 或 `content://`）先复制到 **App 私有缓存** `cache/install/install_<id>.apk`（写不需外部存储权限）；
- `/sdcard/.c/install_<id>.apk` 改为**可选外部暂存**（只供特权 pm/shellinstall）：写入前 `SelfCheck.ensureStorageQuiet`（c11d 可用时快速自修+探针）；失败不抛裸 EACCES，自动降级到**内部缓存 + PackageInstaller 系统安装器**（需允许未知来源）；
- 读取 `/sdcard` 来源无 READ 权限 → 明确 `PERMISSION_STORAGE_READ` 提示“请到主页点修复存储权限”，不再是裸路径 EACCES；
- 系统安装器被未知来源拦截 → 明确 `PERMISSION_INSTALL_UNKNOWN` 提示；
- 更新中心：未授权存储时弹运行时申请，授权成功后自动继续下载安装；拒绝则继续尝试引擎降级。
- 新接口：`GET /api/install?op=preflight` 返回 SelfCheck 快照；`op=status` 附 `selfCheck` 字段；`op=modes/start` 不变。

### 3. 继承
rc.3 全部：c11d 自动 bootstrap/恢复/互斥保护、native SOME/IP c11d 触发、0.9.0-rc.2 的 InstallEngine 双模式/文件关联/进度通知、通用写通道队列防抖、`/debug`、手机助手入口。

## 验证/限制
- clean 构建成功（base **2,707,164 B**；`SelfCheck`、`/api/install?op=preflight`、cache-first、主页 LED 字符串核对）；14 组离线 JVM 测试继承通过（本轮新增 Android 权限/UI 未有 JVM 单测）。
- 更新页推荐卡片/二维码已同步指向 **CarAdb 助手 v4.6** 直连；本 APK 已内置进助手 v4.6（内置哈希与本 APK 一致）。
- **未实车验证**：车已锁/哨兵 ON。需解锁后实测：全新安装初始红灯→运行时授权→绿灯；`pm revoke WRITE_EXTERNAL_STORAGE` 后主页红灯/修复；拒绝存储时系统安装器兜底；`/api/install?op=preflight`；文件关联 `.apk.1` 首次打开。
- 关联：CarAdb 助手 v4.6（内置本底座）同步发布。
