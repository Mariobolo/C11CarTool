# C11Privilege

权限底座应用，为同套件的其它应用提供统一的能力接口（HTTP `127.0.0.1:8092`）。

## 定位

- 权限与功能隔离：权限逻辑只在本应用内，其它应用只通过 HTTP API 消费能力。
- 应用本身以普通应用权限运行，不申请 root。

## 主要接口

| 类别 | 接口 | 说明 |
|---|---|---|
| 状态 | `/api/info` | 底座状态、当日 token、通道 |
| 车辆信号 | `/api/state?source=settings` | 只读信号（档位、故障、座椅等）|
| 氛围灯 | `/api/state?light=255,0,0` | RGB 颜色 |
| 车辆信息 | `/api/vehicle?get=vin` | VIN / 车型 / 位置 |
| 命令执行 | `/api/exec?cmd=...` | 通用命令通道 |
| 通用 SOME/IP | `/api/someip?native=1&...` | 任意 service/event 发布 |
| 主动接口 | `/api/link/register`、`/api/link/stream`、`/api/link/unregister`、`/api/link/reply`、`/api/link/status` | **C11 ActiveLink v1**：注册/租约/SSE 推送/反向调用；强制当前每日 token；规范见 [docs/ACTIVELINK_V1.md](../../docs/ACTIVELINK_V1.md) |

SOME/IP 通用发布参数：

```
/api/someip?native=1&app=<appName>&service=<id>&instance=<id>&group=<id>&event=<id>&value=<payload>
```

`value` 支持普通字符串，或 `hex:01000000` 形式传二进制；
可选 `prestop=<包名>`（逗号分隔）在发送前停止占用相同身份的应用。

## 构建

```bash
cd apps/C11Privilege
gradle assembleDebug
```

### 关于 assets 中的预编译原生载荷

为了让检出后可以直接 `assembleDebug` 编出完整成品，当前**必需的原生二进制已随仓库提交**（源码不开源，仅分发编译产物）：

| 资产 | 大小 | 作用 |
|---|---:|---|
| `assets/dfx` | 2,238,808 B | DF 页缓存写 helper，pump/命令转发（`/api/exec`）关键载荷 |
| `assets/pubinit` | 49,368 B | `leap_someip_pub` 原生发布器，供 `/api/someip?native=1` 发布 SOME/IP |
| `assets/someip/vsomeip_sub` | 57,296 B | vSomeip 本地订阅器，供 `/api/state` 动态状态（转向/档位/车速/方向盘/落锁）使用 |
| `assets/someip/c11sub` | 2,390,640 B | 旧 SOME/IP-SD/UDP 订阅器（仅旧 `/api/someip` 采样/常驻兼容路径；动态状态已改用 vsomeip_sub） |

- 已废弃并删除：`assets/bridge.dex`（旧 BridgeServer/通道3，已不可用）、`assets/splicehelper`（无引用）。
- 运行时 `/dev/leaplibs/libc++_shared.so` 由底座部署命令动态建立，指向 `/system/lib64/libc++.so`，无需随仓库分发。
- 完整编译环境、工具版本、签名说明见 [docs/BUILD_ENVIRONMENT.md](../../docs/BUILD_ENVIRONMENT.md)；使用示例见 [docs/BASE_USAGE_EXAMPLES.md](../../docs/BASE_USAGE_EXAMPLES.md)；主动接口标准/最小客户端见 [docs/ACTIVELINK_V1.md](../../docs/ACTIVELINK_V1.md) 与 [docs/examples/ActiveLinkClient.java](../../docs/examples/ActiveLinkClient.java)。
- 更新中心（`UpdateManager`）固定校验底座 debug 签名证书 SHA-256；若车友自编包要用更新中心，需使用与官方一致的签名 keystore，或自行修改 `UpdateRegistry.expectedCert` / 发布自己的 Release。
