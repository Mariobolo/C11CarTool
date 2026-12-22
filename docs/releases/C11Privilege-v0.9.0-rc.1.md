# C11Privilege v0.9.0-rc.1 · 发布候选（通用底层底座 + c11d 常驻执行 + 调试台/手机助手入口）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.1","versionCode":8,"rc":1} -->

> **发布候选（RC / prerelease）**：老签名（CN=Android Debug）不变；仅限本人或已获授权车辆、驻车/台架研究使用。车控/提权/侧载风险自担，不作为行车、安全告警或防盗监控替代。DVR 录像模块不在本次发布范围。

## 资产与校验

| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.1.apk` | 2,646,581 B | `2bfad1988ec9c21b30d1b78728175aa6afa3bab9aa5982b47cbdf161fcc4ad84` |
| `SHA256SUMS.txt`（本 Release 附 `SHA256SUMS-C11Privilege.txt`） | 95 B | `fdf1215176d92af9412ffe045fad615b751ea673001e9161fc33c7aadc91020e` |

- 包名 `com.c11.privilege`；versionName `0.9.0-rc.1`；**versionCode 8**（旧版 0.1.6 为 v7）。
- 更新中心识别：tag `c11privilege-v0.9.0-rc.1`，资产前缀 `C11Privilege-`；GitHub 提供 SHA-256 digest，另附 `SHA256SUMS.txt`。

## 本版主要内容（相对 v0.1.6-exp.8）

### 1. 通用底层接口方向不变、写通道门禁统一
- 通用底层写通道恢复（token + Host/Origin 回环校验 + ACL/审计）：`/api/someip`（native 发布/普通发布/collect/wheel/raw/deploy 采样/daemon）、`/api/leap-bridge`（任意 sync/svc/desc/code/args）、`/api/state?light=`、`/api/vehicle?set=|op=`、`/api/wheel`（launch/media/publish/exec 等动作）与 `/api/exec`。
- 固定车控 + 通用写通道共用**公平串行锁**；成功写后 **250ms 防抖**（重复同签名请求返回原响应并标记 `debounced`，不二次写/回读）；失败不缓存；审计保留。
- 修复 `param(path,key)` 键匹配误命中（`s_event=` 被 `event=` 误命中）。
- 方控归一化改名：`prev/next`、`wheel_press`、`low_speed_warning`、`custom`、`speech`、`view_360`（原始事件编号保留；旧 12 键中不存在实体不改数据）。

### 2. c11d 常驻特权执行服务（一次拉起、毫秒级、worker 并行）
- 新增 `C11dClient`（纯 Java 协议）、`C11dChannel`（`ExecChannel` 首位：c11d 可用优先，失败/不可用回退 pump；命令本身 exit!=0 或超时不降级）。
- 新增 `assets/c11d`（24,832 B）与 `C11dBootstrap`：c11d 不可用时后台解压 `/sdcard/.c/c11d.bin`、读取/生成 token、一次 pump 复制 `/dev/c11d` 并 exec 拉起、轮询探活（有界重试，不阻塞当前 `/api/exec` 请求；失败保持 pump）。
- 实车验证：协议冒烟 10/10（错 token 拒绝、ping/status、exec id `uid=0 context=u:r:leapmotor:s0`、exit7、timeout→124、截断、并行 2×sleep1=1.37s）；`/api/exec` 自动走 c11d 约 **0.45s**（原 pump ~20s）。
- 恢复实测：kill c11d → channels 自动回退 `c11d:false,pump:true` → 下一次 `/api/exec` 走 pump 20s 并后台 bootstrap → 约 20s 后 `c11d:true` → 再 `/api/exec id` 0.4s channel=c11d。
- 互斥保护：c11d 运行时 `/api/logserver?op=close/open/cycle` 返回 **code 1630** 被阻止；`/api/boot-adb?op=run` 返回 **code 1631** 被阻止，防止 pump/logserver 路径误杀 c11d；c11d 不可用时恢复原行为。

### 3. 同源 H5 调试台 + 更新页手机助手入口
- `GET /debug`（仅回环、免 token；页面自动取 `/api/info` 当日 token）→ `assets/debug.html`：在线状态/channels/pid、只读快捷查看、任意 GET API 调试控制台、`/api/exec` 命令执行卡片（显示 channel/exit/JSON）。
- 更新中心 `UpdateActivity` 顶部推荐卡片：**CarAdb 手机助手 v4.5** 二维码 + 说明 + Release 直连按钮；实车 uiautomator 验证卡片/二维码/按钮显示且不遮挡“检查更新/返回”。
- 手机助手独立发布：`car-adb-assistant-v4.5`（`com.car.adb` v4.5/vCode8，21,670,447 B，SHA-256 `68C109381C9012D607D2BDD0031CBC7A37D4BB6005C5236F3FA83F5BBAD32296`）。

## 验证与边界
- **离线**：14 组 JVM 测试全过（含 `CarControlQueueTest` 12 项、`C11dClientTest` 9 项、`ChannelFallbackTest`、`PumpBudgetTest` 等）。
- **实车（锁车前）**：0.1.6 同代码底座 pid10122（仅版本号 bump 前构建）已跑通 `/debug`、`/api/exec` c11d 优先、kill→pump→自动 bootstrap 恢复、logserver/BootAdb 保护、更新页二维码；本 RC APK 仅改版本号/构建，**未在锁车后重新上车**（车已锁、哨兵 ON，未做远程操作）。
- **已知边界/风险**：
  - 侧载新包在零跑车机可能报 -116（白名单）：需用 `shellinstall.dex`（installReason=0x40）或手机助手双模式安装；本底座升级/首次安装均需遵守；不要用无效的 `pm install --install-reason`。
  - c11d 为常驻原型：重启后 `/dev` 清空依赖 `/api/exec` 首次调用触发 bootstrap（首次 ~20s pump，随后 c11d）；若 c11d 被系统杀，自动回退 pump。
  - `/debug` 含 `/api/exec` 调试执行入口，仅可信本机环境使用；不要暴露 8092 到外网。
  - 全量 351 信号/全车车控尚未完全覆盖；巡航四键需安全行驶+开启车道巡航复采；G1 冷启动/G3 未授权弹框等现场项保留。
  - DVR 0.1.0/M2–M4/哨兵状态机未完成，**不在本 Release**。
