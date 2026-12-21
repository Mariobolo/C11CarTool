# 信号 / 翻译 / 车控 使用总览（2026-12-21）

> 本文回答三个问题：**351 条信号与翻译怎么查、现在从哪个接口读、车控到底能做什么**。
> 单一能力清单：前端 `C11Privilege` 的 `MainActivity` 与本文共用
> [`shared/capabilities/c11_capabilities.json`](../../shared/capabilities/c11_capabilities.json)
> （APK 内打包为 `assets/c11_capabilities.json`）。接口增删/下线必须先改该 JSON，再同步本文与相关 reference。
>
> 状态：依据 2026-12-21 仓库源码与现行文档整理；未发布、未 bump。相关：
> [CAR_CONTROL.md](CAR_CONTROL.md)、[SOMEIP_SIGNALS.md](SOMEIP_SIGNALS.md)、[PROTOCOL.md](PROTOCOL.md)、
> [ACTIVELINK_V1.md](ACTIVELINK_V1.md)、[BASE_CAPABILITY_TABLE.md](BASE_CAPABILITY_TABLE.md)、[SOMEIP_DATA_FORMAT.md](SOMEIP_DATA_FORMAT.md)。

---

## 1. 一页能力边界（先看这个）

| 想做 | 现在能不能 | 走哪里 |
|---|---|---|
| 读车辆动态状态（转向、车速、档位、落锁、转向角等） | ✅ 只读 | `GET /api/state`（优先 ActiveLink 实时快照，缺字段不编造）；`?source=live` 只读诊断 |
| 读 Settings.Global 22 项 | ✅ 开放只读 | `GET /api/state?source=settings` |
| 读车辆静态信息（VIN/车型/位置/音频等） | ✅ 只读 | `GET /api/vehicle?get=…`（仅 get；`set/op` 已下线） |
| 查 351 条 SOME/IP 信号的名字、中文含义、单位/换算元数据 | ✅ 有字典 | `SOMEIP_SIGNALS_351.json` / `.csv`、`SOMEIP_SIGNALS.md` |
| 通过底座读全部 351 条原始 SOME/IP 信号/任意订阅发布 | ❌ 不开放 | 旧 `/api/someip` 已于 2026-12-20 下线（`code 1610`），不要调用 |
| 给上层 App 推送实时事件/遥测 | ✅ 只读推送 | ActiveLink v1：`/api/link/*`（强制 token，见 ACTIVELINK_V1.md） |
| 空调/座舱舒适项控制 | ⚠️ 仅 6 条固定命令中的 4 条 `comfort` | `GET /api/car/control`（强制 token，见 §3）；其余一律不开放 |
| 车锁、车门、后备箱、车窗、哨兵、任意 SOME/IP 发布、广播、壳/ADB 回退 | ❌ 全部禁止 | 不在能力清单，不实现、不尝试 |

> 结论：**信号字典 ≠ 可写能力**。351 条是释义/翻译/协议参考；当前底座对上层真正开放的读取面是 `/api/state`、ActiveLink 和 `/api/vehicle`，写入面只有 `/api/car/control` 的固定 6 条。

---

## 2. 351 条信号字典怎么用

### 2.1 文件与结构

- `docs/reference/SOMEIP_SIGNALS_351.json`：完整字典。根对象字段：
  `count`（351）、`source`（车友 SOMEIP 信号释义表来源说明）、`signals[]`（每条一条信号）。
- `docs/reference/SOMEIP_SIGNALS_351.csv`：同一数据的表格版，便于 Excel 查看。
- `docs/reference/SOMEIP_SIGNALS.md`：服务全表（CAN/WHEEL/FACE/NAP/CHARGE/CARCTRL/ICU/REMOTE/AG35/VOICE/MEDIA_PUB）、方向盘 12 键、媒体键、MQTT、仪表、FACE、订阅/发布历史说明。
- `docs/reference/SOMEIP_DATA_FORMAT.md` / `SOMEIP_SERVICES.json`：数据格式与服务定义。

每条信号（`signals[]` 元素）的字段：

| 字段 | 含义 | 用法 |
|---|---|---|
| `event` | 事件编号（十进制） | 与 `hex` 互查 |
| `hex` | 十六进制事件号，如 `0x00C9` | 抓包/协议对照 |
| `name` | 原厂符号名，如 `IVI_HVACFLTempSet` | 代码/日志里搜名字 |
| `cn` | 中文翻译，如 `车机：左空调温度设定` | 人读释义 |
| `ecu` | 所属 ECU/模块 | 判断归属 |
| `payload` / `valueType` | 负载类型与字节长度，如 `double(8B)` | 解析格式 |
| `range` | 值域（字典有则填，空=未给） | 越界判断前先看是否为空 |
| `scale` / `offset` | 线性换算系数/偏置（空=未给） | 仅当两字段有值时才做 `raw*scale+offset` |
| `convert` | 特殊换算说明（空=未给） | 不要自行脑补 |
| `category` | 分类 | 归类浏览 |
| `sample` | 车友采样示例值 | 仅示例，不是标定真值 |

示例（字典第一条）：`event=201`、`hex=0x00C9`、`name=IVI_HVACFLTempSet`、`cn=车机：左空调温度设定`、`ecu=车机`、`payload=double(8B)`、`valueType=double(8B)`、`range/scale/offset/convert` 为空、`category=其它`、`sample=16777215.0000`。

**重要口径**：
1. `range/scale/offset/convert` 大量为空——表示原始资料未给换算，**不要编造单位/换算公式**；需要精确标定值时按具体信号单独确认。
2. `sample` 可能是原始占位/异常值（如示例中的 `16777215`），只能当样例，不能当默认值或真值。
3. 字典是 SOME/IP/CAN 协议层信号释义，**不是底座当前已开放读取的字段清单**；能否读到见 §2.2。

### 2.2 当前实际可读路径（与字典对齐）

- **`GET /api/state`（推荐）**：优先读 `leap_link → ActiveLinkFeedServer → VehicleSignalNormalizer → ActiveLinkManager` 快照，返回实车已验证的动态字段：`turn`、`speed`、`gear`、`locked`、`steeringAngle` 等；字段缺失时保持 `turn=unknown`、`speed=-1`、`steeringAngle=null` 等**不编造**值。实时值约 0.33–0.55s 返回；daemon 不可用时的回退采样可能需 pump（15–25s，单飞合并）。
- **`GET /api/state?source=live`**：只读诊断，返回 `signals`/`telemetry`/`fieldAgeMs`/`daemonActive`，不触发采样。
- **`GET /api/state?source=settings`**：返回 22 项 `Settings.Global` 值（`gear_level`、`strCarVehicleLock`、`C11_MUSIC` 等），不是 SOME/IP 信号。
- **ActiveLink v1（`/api/link/*`）**：上层 App 注册后经 SSE 接收 `event` / `telemetry` 等推送；主题/字段/限额见 [ACTIVELINK_V1.md](ACTIVELINK_V1.md) 与 `/api/info`。只读推送，不含任意车控写。
- **`/api/someip` 旧接口已下线（code 1610）**：不能再通过它做通用 SOME/IP 发布/采样/常驻；`/api/state?source=someip` 只是旧纯 Java SD 缓存诊断，不是当前实时来源，不建议依赖。
- **`/api/vehicle`**：静态车辆信息（VIN、车型、位置等），与 CAN/SOME/IP 信号字典不是同一类数据。

> 简单说：**351 条字典用来「查名字、查含义、查协议编号」；当前实际读数走 `/api/state` 与 ActiveLink。** 若要把某条字典信号接入底座并开放，属于新增能力评审，不在本文承诺范围。

---

## 3. 固定车控（`/api/car/*`）怎么用

> 完整契约（参数词法、编码、业务码、审计字段、回读矩阵）以 [CAR_CONTROL.md](CAR_CONTROL.md) 为准；这里给使用总览。

### 3.1 边界（务必先读）

- 只登记 **6 条固定命令**，只允许读/写固定 `Settings.Global` 单键；**不是** CarTool 旧广播/SOME-IP/shell/ADB/多通道方案，也没有自动连锁（开空调不会改风量/温度/循环/模式）。
- 两个入口都只接受 **GET**，且**都强制当前每日 token**（catalog 也不例外）。token 取 `/api/info` 的 `auth.token`，推荐放 `X-C11-Token` 头或原始 query `t=<token>`；核心不做 URL 解码、不允许重复 key/空段/大写/百分号编码。
- 标定：`calibration:"legacy-source"`，键名/取值/编码来自旧源码与历史记录，**未实车标定物理语义**；`verified:true` 仅表示写入后回读字符串与期望值严格相等，**不代表空调真的动作或温度/风量已标定**。
- 仅驻车静态验证使用；**行车中禁止**；测试阶段不把车控写入用于任何自动/循环动作。

### 3.2 六条固定命令

| id | 名称 | risk / enabled | 参数（必填） | Settings.Global 单键 / 说明 |
|---|---|---|---|---|
| `ac.power` | 空调开关 | comfort / ✅ 可用 | `state=on\|off`（仅小写） | `strCarAirSwitch`：on→`"1"`，off→`"0"`；不改其它项 |
| `ac.fan` | 空调风量 | comfort / ✅ 可用 | `speed` 整数 **1–7** | `strCarAirWind=speed`；越界拒绝不裁剪；**不开放 0**；不自动开空调 |
| `ac.temperature` | 空调温度（主/副驾分区） | comfort / ✅ 可用 | `zone=driver\|passenger`；`celsius` 整数 **16–32** | 主驾→`strCar1409`、副驾→`strCar1410`；写 `celsius×2`（期望 32–64）；不接受小数；不自动开空调 |
| `ac.circulation` | 空调循环 | comfort / ✅ 可用 | `mode=out\|in` | `out→strCarAirInner="0"` 外循环、`in→"1"` 内循环；`auto`(raw=2) 未标定，已拒（1202） |
| `ac.defrost` | 前后除霜 | restricted / ⛔ 仅登记 | `position=front\|rear`、`state=on\|off` | 仅登记 `strCarFrontDefrost`/`strCarRearDefrost`；调用返回 **1203**，永不读写 |
| `mirror.heat` | 后视镜加热 | restricted / ⛔ 仅登记 | `state=on\|off` | 仅登记 `strCarMirrorHeart`（历史拼写）；调用返回 **1203**，永不读写 |

> 未列出的空调模式/车窗/车锁/座椅等均不在目录，`cmd` 只接受上表 6 个 id。字典里的 351 条 CAN/SOME/IP 信号**不会**映射成车控命令。

### 3.3 调用示例

```bash
# 读目录（只读，也需 token）
curl 'http://127.0.0.1:8092/api/car/catalog?t=<当前每日token>'

# 4 条 comfort 示例（仅驻车、逐条人工确认）
curl 'http://127.0.0.1:8092/api/car/control?t=<token>&cmd=ac.power&state=on'
curl 'http://127.0.0.1:8092/api/car/control?t=<token>&cmd=ac.fan&speed=3'
curl 'http://127.0.0.1:8092/api/car/control?t=<token>&cmd=ac.temperature&zone=driver&celsius=24'
curl 'http://127.0.0.1:8092/api/car/control?t=<token>&cmd=ac.circulation&mode=in'
```

- 业务码：`1200` query/参数词法错；`1201` 未登记命令；`1202` 参数类型/取值错；`1203` 受限命令不执行；`1208` 非 GET。完整列表与字段（`success/code/verified/readback/...`）见 CAR_CONTROL.md。
- 父层 ACL 先于 token：显式 deny 返回 HTTP 403；缺/错 token 返回 HTTP 401；都不进入核心、不写设置。

---

## 4. 红线（文档级强制要求）

1. **纯内存、不落盘**：不改系统分区，不改 `verity`，不改 SELinux（不写 `selinux_enforcing=0`，不落盘策略），不加载 ko，不碰 QNX。
2. **车控只限固定 6 条 Settings.Global 单键**（4 开 2 限），无任意 Settings、无广播、无 SOME/IP 写、无 shell/ADB 回退、无自动连锁；其余车锁/车门/后备箱/哨兵/车控指令一律不碰。
3. **测试阶段不做开机自启自动 DF / panic 循环**；实验能力失败即停，不重试写入、不降级到更强权限。
4. **不写 `Settings.Global` 以外的任意系统设置**；本文件所述 6 条固定车控是唯一登记的受控特例，调用者必须遵守 CAR_CONTROL 契约与人工确认。
5. token/ADB keys/证书/VIN/序列号/实车内网地址/自定义路径/实车日志截图属敏感信息，禁止提交到公开仓库或写入公开日志。
6. 仅用于个人/授权车辆研究；驻车、熄火、有人在场时再做写/实验类测试。

---

## 5. 前端与文档一致性

- `apps/C11Privilege/app/src/main/java/com/c11/cartool/MainActivity.java`（2026-12-21 重写）不再手写旧接口列表；它读取打包进 APK 的 `assets/c11_capabilities.json` 动态渲染：服务/鉴权、快速开始、各能力分组（含 access 级别与示例）、通道、已下线清单、红线、相关文档。
- 该 asset 来自 `apps/C11Privilege/app/build.gradle` 的 `sourceSets.main.assets.srcDirs += ['../../../shared/capabilities']`，文件源头是 `shared/capabilities/c11_capabilities.json`——**同一份 JSON 同时驱动前端与本文/其它文档的能力口径**。
- 变更流程：接口新增/下线/语义变化 → 先改 `shared/capabilities/c11_capabilities.json` → 同步 `PROTOCOL.md`/`CAR_CONTROL.md`/本文件 → 重新 `clean assembleDebug`（增量构建不出真包）→ 核对 APK 内 `assets/c11_capabilities.json`。
- 旧版前端仍把已下线的 `/api/someip` 通用发送/采样、`/api/vehicle?set/op`、`/api/state?light` 列为可用，且未列 `/api/car/*`、`/api/boot-adb`、`/api/link/*`、`/api/acl/*`——这些都是历史口径，以本清单与现行 `PROTOCOL.md` 为准。
