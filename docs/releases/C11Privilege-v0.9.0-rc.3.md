# C11Privilege v0.9.0-rc.3 · 发布候选（native SOME/IP 发布触发 c11d 加速 + 启动 ADB 核对说明）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.3","versionCode":10,"rc":3} -->

> **发布候选（RC / prerelease）**，老 debug 签名；在 0.9.0-rc.2 基础上仅追加 native 发布自动 bootstrap c11d 与文档，不改变已有接口/安装引擎。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.3.apk` | 2,685,852 B | `f476e520d9bd921cf93161f9083961cdd85e2964fbd5bb2a09bf20cf41b96e1a` |
| `SHA256SUMS.txt` | 95 B | `91bd6f4c38295c546e67206ad7a47edd05682da820b5225e2ba9649c5c3bbfa3` |

- `com.c11.privilege`，`0.9.0-rc.3`，**versionCode 10**；tag `c11privilege-v0.9.0-rc.3`。

## 车友反馈核对与修复
### 1) SOME/IP 发 1004/1005 约 15s 才触发
- 根因：`native=1`（pubinit / leap_someip_pub 注册）经底座 `Sh.run` 特权通道；旧版/无 c11d 常驻时走 **PumpChannel**：DF 注入 + logserver close/open + syncLog 的现实现约 **15–25s** 后才执行 pubinit，动作本身 <1s（`docs/reference/PROTOCOL.md` 亦有“整次 ~30s，触发 <1s”记录）。**不是定时器，也不是 1004/1005 信号逻辑慢**。
- 若使用**普通发布** `?service=...&event=1005&value=1`（无 `native=1`）走 `SomeIpPublisher` 直发 UDP，正常应 <1s；若也 15s 请提供完整 URL/版本。
- 本版修复：native 发布分支在 c11d 不可用时后台触发 `C11dBootstrap`（与 `/api/exec` 同一机制）；首次仍走 pump（约 15s），约 +20–30s 后 c11d 就绪，之后 native 发布由 c11d（毫秒级）执行；已运行 c11d 时直接 c11d。旧版需升级到 0.9.0-rc.2+ 才有 c11d 常驻与 bootstrap。

### 2) 开机 ADB（BootAdb）
- 老版本：旧 `BootOnceReceiver`（90s 延迟 + SafetyFuse 熔断，只 openLogServer/读属性，不写 wifiadb）不会真正开启；exp.8 才换 `BootAdbManager` 快速链，但 exp.8 不含 F1 修复。
- 最新版（0.9.0-rc.2/rc.3）：默认 `enabled=true`；`BOOT_COMPLETED` → BootAdbReceiver → 前台服务 → 有界快速链路（DF→logserver→syncLog→wifiadb=1→adbd 5555 检查）；离线 55/0；**G1 真机冷启动尚未复测**，不能因“暂无反馈”认定没问题。请车友升级到 rc.3/v10 后重启，读 `GET /api/boot-adb?op=status`：期望 `enabled=true,status=enabled|already_enabled,wifiadb=1,adbd listening`；`disabled` 先 `?op=enable`，`failed` 回传 last JSON/日志。

## 其他继承内容
0.9.0-rc.2 全部：InstallEngine 一键安装（双模式/文件关联/进度通知）、c11d 常驻与自动恢复/互斥保护、通用通道统一队列防抖、`/debug`、手机助手入口等；见 `docs/releases/C11Privilege-v0.9.0-rc.2.md`。

## 验证/限制
- clean 构建成功；badging v10/0.9.0-rc.3；debug cert 967db0db…；14 组离线测试继承通过（本轮仅文档/版本/native 触发变更）。
- **未实车验证**：车已锁/哨兵 ON；native 首走 pump→c11d 加速、BootAdb 冷启动需解锁/重启窗口实测。
