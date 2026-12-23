# C11Privilege v0.9.0-rc.6 · 发布候选（启动自动预热 c11d + 权限自动补齐 + 等待式修复进度）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.6","versionCode":13,"rc":6} -->

> RC / prerelease，老 debug 签名。修复车友反馈：启动时特权通道总是黄、常驻没自动启动、点修复报失败几秒后才绿；修复按钮未关联状态/无进度。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.6.apk` | 2,720,272 B | `afe60d9e88eac418f5a09a8996886ac520da64451681dc16998f9d078059d8b8` |
| `SHA256SUMS.txt` | 95 B | `262f75aa4efc5d7171437fb5bf8ad82823bbfe1af2863bbd8de3ff827fcbb29e` |
- v13 / `0.9.0-rc.6`；tag `c11privilege-v0.9.0-rc.6`；已内置到助手 v4.8（哈希一致）；更新页二维码/URL 指 v4.8。

## 本版修复
### 1. 底座启动自动预热 c11d（无需用户点修复）
- `PrivilegeService` 初始化完成（HTTP 就绪）后：若存储已授权且 `/sdcard/.c` 可写、c11d 不可用 → 自动 `C11dBootstrap.requestAsync(app)`。
- 新装存储未授权时等主页首次系统授权弹窗；授权后自动开始预热。c11d 就绪后 `C11dBootstrap.onReady()` **自动调用 `SelfCheck.repairPrivileged`**：`pm grant READ/WRITE_EXTERNAL_STORAGE`、`WRITE_SECURE_SETTINGS`、`appops REQUEST_INSTALL_PACKAGES allow`、`mkdir/chmod /sdcard/.c` —— 用户不再手动补齐权限。
- 主页 `onResume` 自动 `autoHealOnce` + 每 1.2s 轮询刷新：自动衔接“存储授权 → c11d 预热 → 权限修复”，每步一次有界，不无限刷。

### 2. `C11dBootstrap` 真实状态机（不再点了立马失败）
- 新增 `statusJson()`：`{running,ready,phase,message,attempt,maxAttempts:12,lastError,elapsedMs}`；
  - phase：`queued → extract → token → wait_lock → pump_start → probe → heal_permissions → ready`；失败 `failed`；存储未授权 `storage_needed`。
- 主页特权行显示：**自动预热中：第 N/12 次 · 阶段 · 已用 Xs（完成自动变绿，无需点击）**（黄色进度，不是错误）；`failed` 才显示上次失败原因 + 可点修复重试；`storage_needed` 提示先授权存储。
- **关键 bug 修复**：`SelfCheck` 特权项 `fixAction="c11d"`，旧 `onFixItem` 只匹配 `"privileged"` → 点修复根本不启动预热；现同时匹配 `"c11d"/"privileged"`。
- `runPrivilegedRepair` 改为等待式：c11d 未就绪先 `requestAsync` 并每 0.8s 轮询状态（最多 75s/轮×2 轮），显示“预热第 N 次 · 阶段 · 耗时”；就绪后才调用 `repairPrivileged`；失败才提示可重试，不再预热中途报“未完成”。
- 修复中 `checkSummary` 持续显示进度（阶段/次数/秒数），完成后自动刷新 LED；修复成功/失败都会提示；主页轮询期间避免并发自检（inFlight）。

### 3. 继承
rc.5 raw 透传（`raw.someip.<evt>`/`/api/state?source=raw`/`subscribeRaw`）、rc.4 SelfCheck LED + 缓存优先安装/权限降级 `/api/install?op=preflight`、rc.3 native SOME/IP 自动 c11d、rc.2 安装引擎等不变。

## 验证与限制
- clean 构建成功；APK 2,720,272 B；15 组离线测试继承通过（本轮 Android 生命周期/异步流程未 JVM 单测）。**未实车验证**（车锁/哨兵 ON）：启动自动预热耗时/进度显示、自动授权、修复按钮轮询/重试、存储首次弹窗后自动衔接需解锁复测。
