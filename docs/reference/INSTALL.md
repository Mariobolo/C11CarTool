# C11 一键安装 / 安装引擎（v0.9.0-rc.2+）

> 底座内统一安装引擎 `com.c11.cartool.install.InstallEngine`：更新中心、HTTP `/api/install`、`.apk/.apk.1/.apk.1.1` 文件关联三处共用同一套安装链、校验与进度通知。

## 1. 设计目标
- **更新/升级**：下载校验后优先后台静默覆盖（`pm install -r …`），失败自动回退 `shellinstall.dex`，再失败唤起系统安装器确认。
- **首次安装**：`pm install -r --install-reason 64`（零跑白名单 reason；不支持的 ROM 会报 Unknown option）→ 自动回退 `shellinstall.dex`（`SessionParams.setInstallReason(0x40)` + REPLACE_EXISTING）→ 最后系统安装器确认兜底。
- **后台静默 + 可视进度**：安装跑在底座进程后台线程；每 3 秒 Toast 心跳 + 通知栏进度通知（ID 1002，`c11_install` 通道）；结束自动取消。
- **防杀**：底座 `PrivilegeService` 已使用 `startForeground(1001, ongoing notification)`（`IMPORTANCE_MIN` 静默常驻），切后台/导航不会回收服务与进程。安装期间另有 1002 进度通知。
- **来源兼容**：接受 `.apk`、`.apk.1`、`.apk.1.1`（浏览器重复下载常见后缀）与 `content://`；统一复制为 `/sdcard/.c/install_<id>.apk` 后安装（规范扩展名、特权子进程可读）。
- **安全校验**：解析 APK 包名/versionCode/签名；已安装时签名必须一致，否则拒绝；不写系统分区、不绕过签名；安装文件大小上限 256MB；安装锁串行（同一时刻一个任务）。

## 2. 安装模式（`mode=`）
| mode | 链 |
|---|---|
| `auto`（默认） | 检测包已安装 → `upgrade`；未安装 → `first` |
| `upgrade` | `pm install -r --install-reason 64` → `pm install -r` → `shellinstall.dex`(特权) → `shellinstall.dex`(本地 app_process) → 系统安装器确认 |
| `first` | `pm install -r --install-reason 64` → `shellinstall.dex`(特权→本地) → 系统安装器确认 |
| `pm` / `adb` | 仅 pm 链：`pm install -r --install-reason 64` → `pm install -r` |
| `shell` | 仅 `shellinstall.dex`（特权 → 本地） |
| `system` | 直接 PackageInstaller 会话提交系统确认界面 |

- 每步执行后都回读已安装 versionCode 核验；升级/首次以回读为准；同版本重装需命令报告成功且回读一致，避免旧版本误判。
- `pm` / `shellinstall` 通过底座现有特权通道 `Sh.run`（c11d 优先 / pump 回退）；`shellinstall.dex` 资产 `assets/shellinstall.dex`（4,908 B，SHA-256 `a9c733901b61f8baf5be1b959055cb544c3d93c3b16eeb8d8e6d7a20120cf7a7`）运行时释放到 `/sdcard/.c/shellinstall.dex`。
- 本地回退：`/system/bin/app_process /system ShellInstall <apk> <pkg>`（CLASSPATH=dex，app uid）。
- 系统兜底：`PackageInstaller` 会话 + `UpdateInstallReceiver`；状态 `STATUS_PENDING_USER_ACTION` 打开系统确认；`STATUS_SUCCESS` 等 Toast 提示。
- 所有安装方式失败时返回 `success:false` 且 `attempts[]` 含每步 `mode/command/ok/output` 截断；不会无限重试（每次安装最多链上约 5 步，各步 120s 超时，3s Toast 心跳）。

## 3. HTTP 接口（强制 `t=<token>`，HTTPS 不提供；仅回环 127.0.0.1:8092）
### 启动安装（异步入队）
```
GET /api/install?t=<token>&op=start&path=/sdcard/Download/app.apk&mode=auto
GET /api/install?t=<token>&op=start&path=/sdcard/Download/app.apk.1&mode=first
GET /api/install?t=<token>&op=start&uri=content://...&mode=auto
```
- 成功入队：`{"success":true,"queued":true,"job":{"jobId":"1","state":"running","phase":"queued","mode":"auto",...}}`
- 已有任务：`{"success":false,"status":"BUSY",...}`；非法 mode：`INVALID_MODE`。
- 安装文件必须在 `/sdcard` 系路径且后缀 `.apk`/`.apk.1`/`.apk.1.1`（HTTP path 模式）；`content://` 由 ContentResolver 读取（文件关联场景）。
- 注意：入队即返回，安装完成看 `op=status` 或等待 Toast/通知；系统兜底会弹系统确认。

### 查询状态
```
GET /api/install?t=<token>&op=status
→ {"success":true,"job":{...},"last":{success,status,message,modeUsed,packageName,versionCode,attempts,...},"modes":[...],"foregroundServiceNotificationId":1001,"installNotificationId":1002}
GET /api/install?t=<token>&op=modes
```
- `last.status`：`INSTALLED`（静默成功，`modeUsed` 标明通道）/`SYSTEM_PROMPTED`（已提交系统确认）/`FAILED`/`BUSY`。
- 权限/安全：与 `/api/exec` 同属敏感接口，强制 token + 回环 + ACL 记录 + 审计。

## 4. 文件关联（`.apk` / `.apk.1` / `.apk.1.1`）
- Manifest 导出 `com.c11.cartool.install.InstallActivity`：`ACTION_VIEW` + `CATEGORY_DEFAULT/BROWSABLE`，覆盖：
  - `content://` / `file://` 的 `application/vnd.android.package-archive`；
  - `content://` `*/*` pathPattern `.*\.apk\.1`、`.*\.apk\.1\.1`；
  - `file://` `*/*` pathPattern `.*\.apk`、`.*\.apk\.1`、`.*\.apk\.1\.1`。
- 用户从文件管理器/浏览器/下载完成通知选择“用 C11（C11Privilege）打开”→ `InstallActivity` 会：
  1. `Sh.setContext` + `startService(PrivilegeService)`（确保前台保活）；
  2. `InstallEngine.startAsync(appCtx, uri, mode="auto")`（可用 `--es mode` 覆盖）；
  3. Toast“安装已启动”后立即 finish；后台执行，3 秒心跳 Toast + 通知栏 1002 上报进度。
- 文件关联不绕过 APK 校验；如系统安装器被 OEM 限制，根据 Toast 失败原因处理。

## 5. 更新中心（UpdateActivity / UpdateManager）
- 下载（GitHub/Gitee 允许域名 + 大小/进度）→ 校验 SHA-256/包名/versionCode/签名（旧版保留）→ 不再只提交系统安装器，而是调用 `InstallEngine.installBlocking(..., mode="auto")`。
- 结果：静默成功 `INSTALLED` → 按钮“安装完成”；系统兜底 `SYSTEM_PROMPTED` → 按钮“等待系统安装确认…”；失败显示 message + 可重试。
- 已移除“必须先允许安装未知来源”的前置阻塞：静默/ADB 路径不需要；仅当回退系统安装器时由系统本身要求权限。
- 实车首次安装/升级仍建议使用 CarAdb 手机助手 v4.5（双模式）或本引擎（待车解锁验证）。

## 6. 验证状态/已知限制
- **已构建/静态核对（2026-12-22）**：底座 `0.9.0-rc.2`(v9) / CarTool `0.6.0-rc.3`(v66) clean 构建成功；APK 内含 `shellinstall.dex` 4,908 B、`InstallEngine`/`ShellInstall`/`/api/install` 字符串；Manifest 导出的 InstallActivity 与 pathPattern 已在 aapt xmltree 核对。
- **未实车验证（车已锁/哨兵 ON）**：`pm install --install-reason 64` 在该车 ROM 上已知报 Unknown option（会走后续回退）；`shellinstall.dex` 经 c11d 特权执行 / 本地 app_process 的成功率、`/api/install` 实际安装、文件关联 chooser 弹出、进度通知/Toast 与系统兜底需解锁后逐项实测。
- 已知边界：系统兜底需用户点确认（非静默）；`shellinstall.dex` 依赖 ROM 的 SessionParams.setInstallReason 隐藏方法（旧工具 README 已知该车有）；root/leapmotor 域执行 `app_process` 如被 SELinux 拒会继续本地/系统回退；安装期间若 c11d 被其它路径杀掉由 pump 回退（可能更慢）。
- 安全：不实现静默绕过签名/包名校验；仅安装经过基本校验的 `.apk/.apk.1/.apk.1.1`；HTTP 需 token + 回环；文件关联 Activity 导出的输入仍会过校验与安装锁。

## 2026-12-22 rc.4：权限与安装自检 / 缓存优先
- 主页「权限与安装自检」LED 卡片 + 修复（见 `docs/reference/INSTALL.md` §7）。
- `InstallEngine` 先复制 App 私有缓存（`cache/install/install_<id>.apk`）；`/sdcard/.c/install_<id>.apk` 仅作特权 pm/shellinstall 可选暂存；暂存/存储权限失败自动回退系统安装器（内部缓存），不再裸抛 EACCES。
- 新接口 `GET /api/install?op=preflight`；`op=status` 附 `selfCheck`；错误码提示 `PERMISSION_STORAGE_READ` / `PERMISSION_INSTALL_UNKNOWN`。
- 更新中心未授权存储时运行时申请，授权后自动继续。