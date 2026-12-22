# C11Privilege v0.9.0-rc.2 · 发布候选（底座一键安装引擎 + 双模式/文件关联/进度通知）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.2","versionCode":9,"rc":2} -->

> **发布候选（RC / prerelease）**，老 debug 签名不变；仅驻车/授权车辆研究使用。DVR/信号全量仍未完成；本版在 0.9.0-rc.1 基础上新增底座统一安装引擎。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.2.apk` | 2,685,836 B | `7ac7102e1db516811b3cab3278e811c99a6f6fe2526d4b0a39f694de22b18b76` |
| `SHA256SUMS.txt` | 95 B | `283677e62a03f9050e58e2b40756ffd9472a05febd6af34dd51cad987ad76371` |

- `com.c11.privilege`，versionName `0.9.0-rc.2`，**versionCode 9**；tag `c11privilege-v0.9.0-rc.2`，资产前缀 `C11Privilege-`。

## 相对 0.9.0-rc.1 新增：底座统一安装引擎
- 新增 `com.c11.cartool.install.InstallEngine`：
  - 来源 `.apk` / `.apk.1` / `.apk.1.1` / `content://`，统一复制为 `/sdcard/.c/install_<id>.apk`；解析 APK 包名/versionCode/签名；已安装签名不一致拒绝；256MB 上限；安装锁串行；每步回读核验。
  - 模式：`auto`（已装→upgrade，未装→first）/`upgrade`/`first`/`pm`/`adb`/`shell`/`system`。
  - 链：`pm install -r --install-reason 64` → `pm install -r`（升级/普通 Android）→ `shellinstall.dex`（特权 `Sh.run`，失败回退本地 `app_process`）→ `PackageInstaller` 系统确认兜底；每步 120s 超时；所有尝试记入 `attempts[]`。
  - 后台线程 + **每 3 秒 Toast 心跳** + 通知栏安装进度通知（`c11_install` / ID 1002，结束自动取消）；底座已有 `PrivilegeService` 前台常驻通知（ID 1001 / `IMPORTANCE_MIN` / ongoing）防杀。
  - 内置 `assets/shellinstall.dex`（4,908 B，SHA-256 `a9c733901b61f8baf5be1b959055cb544c3d93c3b16eeb8d8e6d7a20120cf7a7`）。
- 新 HTTP 接口（强制 token，回环）：`GET /api/install?op=status|modes|start&path=...|uri=...&mode=...`；异步入队返回 jobId，状态查询含 last/attempts；详见 `docs/reference/INSTALL.md`。
- 文件关联：新增导出 `InstallActivity`，注册 `.apk` / `.apk.1` / `.apk.1.1` 的 VIEW `content://|file://` intent-filter；打开即启动底座服务并走同一 `InstallEngine`（后台安装 + 进度 Toast/通知）。
- 更新中心接入：`UpdateManager.downloadAndInstall` 下载/校验后改用 `InstallEngine.installBlocking(auto)`；`UpdateActivity` 移除“必须先允许未知来源”的前置阻塞，按 `INSTALLED`/`SYSTEM_PROMPTED`/失败显示状态。

## 继承自 0.9.0-rc.1（主功能不变）
通用底层写通道统一公平锁 + 250ms 防抖；方控归一化改名；c11d 常驻执行/自动 bootstrap/恢复闭环/互斥保护（1630/1631）；`/debug` H5 调试台；更新页手机助手二维码；14 组离线 JVM 测试全过。

## 验证与限制
- 已构建/静态核对：v9 APK badging 正确；含 `assets/shellinstall.dex`、`InstallEngine`/`ShellInstall`/`/api/install`；Manifest 导出 `InstallActivity` 与 pathPattern 已在 aapt xmltree 核对；debug cert `967db0db…`。
- **未实车验证**：车已锁/哨兵 ON；`/api/install` 实际安装、`pm --install-reason`（本 ROM 已知 Unknown option 回退）、`shellinstall.dex` 经 c11d/本地执行成功率、文件关联 chooser、进度通知与系统兜底均需解锁后实测。
- 限制：非静默兜底需用户确认；`shellinstall.dex` 依赖 ROM 隐藏方法；`/api/install` 从 HTTP 只接受 `/sdcard` 路径后缀 `.apk/.apk.1/.apk.1.1` 或 `content://`；不绕过签名校验；DVR/全量 351 信号不在本版。
