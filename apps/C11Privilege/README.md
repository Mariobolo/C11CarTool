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

### 关于 assets 中的原生载荷

本公开仓库**不包含** `assets/dfx`、`assets/pubinit`、`assets/bridge.dex`、
`assets/splicehelper`、`assets/someip/` 等原生载荷文件。
这些文件由本地构建流程单独生成/放置；公开检出缺少它们时，相关能力不可用，
但源码与其余接口可正常构建和阅读。

> 详细的实现原理与内部文档不随公开仓库发布。
