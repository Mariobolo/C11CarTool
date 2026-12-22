# C11CarTool v0.6.0-rc.3 · 发布候选（全接口可视化演示 + 一键安装用例）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.6.0-rc.3","versionCode":66,"rc":3} -->

> RC / prerelease，老 debug 签名；只调用底座 HTTP/ActiveLink，不含 root/DF/ADB/本地车控代码。本版在 0.6.0-rc.2 全接口可视化工作台基础上，新增底座 `/api/install` 一键安装演示卡片。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.6.0-rc.3.apk` | 117,410 B | `e19f40e303597062ecc4db79d50f153b2d082bf6937a6ec53eac1a20c0d68ec7` |
| `SHA256SUMS.txt` | 93 B | `99bf221174d9f23b5e12c9e8c51aa7187a705087d287305eb14056cd54a3f848` |

- `com.c11.cartool`，versionName `0.6.0-rc.3`，**versionCode 66**；tag `c11cartool-v0.6.0-rc.3`，资产前缀 `C11CarTool-`。

## 新增（相对 0.6.0-rc.2）
- “更新 / 调试”页新增 **一键安装 /api/install** 卡片：
  - path 输入（默认 `/sdcard/Download/app.apk`；接受 `.apk/.apk.1/.apk.1.1`）；
  - mode 输入（`auto|upgrade|first|pm|adb|shell|system`，默认 auto）；
  - 一键安装（异步 queued，返回 jobId；后台 Toast 每 3s + 通知栏 1002 进度；系统确认兜底）；
  - 安装状态 `op=status`、可用模式 `op=modes`；
  - 说明：更新中心已接入同引擎；底座 `InstallActivity` 关联 `.apk/.apk.1/.apk.1.1`；Privacy/权限不变（仍仅 INTERNET + ACCESS_NETWORK_STATE）。
- 版本常量/关于/接口覆盖索引同步 v66 与 `/api/install`。

## 0.6.0 全接口可视化能力（延续）
- 8 页 Navigation Rail + 卡片仪表盘 + 底部常驻请求/响应控制台（Material 3 / shadcn-ui+Tailwind / Grafana / Postman 风格，零第三方依赖）：总览、车辆状态、动作/车控、通用通道（SOME/IP/leap-bridge/exec）、ActiveLink、录像 DVR、系统/诊断（grant/adb-tn/boot-adb/logserver/fuse/df/acl）、更新/调试（update/H5 `/debug`/手机助手 QR/安装）。
- 写/执行/运维操作带确认框；所有请求显示路径/耗时/格式化 JSON。

## 验证与限制
- 已 clean 构建（13s）；badging v66/0.6.0-rc.3；debug cert `967db0db…`；APK 含 `/api/install` 等字符串。
- **未实车安装/点检**：车已锁/哨兵 ON；需解锁后安装（shellinstall.dex 或手机助手）验证 8 页布局/按钮/确认框/ActiveLink/二维码/安装卡片。
- `/api/link/reply` 仅协议说明未做触发；`/api/update` 仅检查；动作类为演示/研究用途风险自担。
