# 固定车控 API（`/api/car/*`）

> 状态（2026-12-18）：**离线实现 + 纯 JVM 自测通过（3201 项断言）+ 车机受控验证完成**，随 `v0.1.5-exp.6` 发布。车机实测覆盖 token 鉴权、目录、方法/参数/受限/无权限错误码与 4 条幂等写入回读；**仍 `legacy-source` 未标定**，`verified` 不代表执行器物理动作。
> **2026-12-22 更新**：`handleControl` 已内置**公平锁串行队列 + 250ms 同签名防抖**（重复成功请求返回 `"debounced":true` 缓存，不二次写 Settings/回读）；该锁同时被通用写通道（someip 发布/native、state?light、vehicle set/op、leap-bridge sync/tx、wheel 动作）共享。离线测试 `tests/offline/tests/CarControlQueueTest.java`（12 项）覆盖串行/防抖；详见 [SIGNALS_AND_CAR_CONTROL_USAGE.md](SIGNALS_AND_CAR_CONTROL_USAGE.md) §7。
> 相关：[PROTOCOL.md](PROTOCOL.md) §3.17、[C11Privilege.md](../C11Privilege.md)、[BASE_CAPABILITY_TABLE.md](BASE_CAPABILITY_TABLE.md)、[C11CarTool.md](../C11CarTool.md)、[GRANT.md](GRANT.md)。

## 1. 定位与边界

- 这是 **C11Privilege 底座的通用固定车控原语层**：只登记 6 条固定命令，只允许读写固定 `Settings.Global` 单键，带风险分级、权限检查、严格回读和结构化审计。它不是 C11CarTool 的专属示例或 UI。
- 源码虽位于底座工程的历史 Java 包 `com.c11.cartool`（`applicationId` 为 `com.c11.privilege`，系遗留包名），新增代码在独立子包 `com.c11.cartool.car`；与独立 Git 仓库 `apps/C11CarTool/` 无关，本轮未改后者。
- **已做**：目录/控制两个只读 HTTP 入口（控制入口是受控写原语，两个入口都只接受 `GET`）、6 条命令白名单、严格参数校验、单键单次写入、最多 3 次严格回读、状态与错误码、审计。
- **未做**：参考客户端页面/按钮、任何专属业务示例、自动空调/风量/循环/模式连锁、重试写入、多通道回退、任意 settings key、原始广播、SOME-IP 写、shell/ADB、root/DF。参考客户端 `0.4.0-ref1` 仍未接入本接口，保持只读。
- 现行方向见 [C11CarTool.md](../C11CarTool.md)：旧多功能 CarTool 已归档，新参考客户端只调底座，固定车控由底座按白名单/风险分级提供。根 `MEMORY.md`、主题 07 顶部旧四应用综述与旧迁移草案仅为历史，以公开 `docs/` 最新版为准。
- **标定口径**：键名、取值范围与编码均来自旧 CarTool 源码/历史记录，标记 `calibration:"legacy-source"`；**尚未实车标定值域与执行器语义**（2026-12-18 已上机做受控写入/回读实测）。运行时 `verified:true` 只表示写入后回读到的字符串与期望值**严格相等**，不证明执行器物理动作、车厢实际温度/风量或整车语义已标定。

### 1.1 已登记命令（固定顺序，共 6 条）

`risk:"comfort"` 的 4 条 `enabled:true`，可按契约尝试写入；`risk:"restricted"` 的 2 条 `enabled:false`，**仅登记、永远不执行读写/权限检查**，调用返回 `code:1203`。

| id | 标题 | risk / enabled | 参数（全部 required） | 编码与说明 |
|---|---|---|---|---|
| `ac.power` | 空调开关 | `comfort` / `true` | `state=on\|off`（enum，仅小写） | `on→strCarAirSwitch="1"`，`off→"0"`；只写开关本身，不附带改风量/温度/循环/模式 |
| `ac.fan` | 空调风量 | `comfort` / `true` | `speed`（integer 1–7 档） | `strCarAirWind=speed` 的规范十进制串；越界拒绝不裁剪；不自动开空调。旧 `DirectVehicleControl.setFan` 曾接受 0，本接口**不开放 0** |
| `ac.temperature` | 空调温度（主驾/副驾分区） | `comfort` / `true` | `zone=driver\|passenger`（enum）；`celsius`（integer **16–32 °C**） | `driver→strCar1409`、`passenger→strCar1410`；写入 `celsius×2`，期望串 32–64；只写目标分区、不自动开空调、不接受小数 |
| `ac.circulation` | 空调循环（仅已标定项） | `comfort` / `true` | `mode=out\|in`（enum） | `strCarAirInner`：`out→"0"` 外循环、`in→"1"` 内循环；旧 `auto` raw=2 未标定，不开放（`auto` 返回 1202） |
| `ac.defrost` | 前后除霜 | `restricted` / **`false`** | `position=front\|rear`；`state=on\|off`（仅契约登记） | 仅登记键 `strCarFrontDefrost`、`strCarRearDefrost`；disabledReason：涉及视野/行车安全，骨架阶段仅登记不开放。目录 encoding 仅描述“若未来放开”的编码，**当前不写入** |
| `mirror.heat` | 后视镜加热 | `restricted` / **`false`** | `state=on\|off`（仅契约登记） | 仅登记键 `strCarMirrorHeart`（历史拼写如此）；disabledReason：涉及视野/热管理，骨架阶段仅登记不开放。**当前不写入** |

未列出的空调模式/风量/车窗/车锁等不在本接口目录内；`cmd` 只能取上表 6 个 id。

## 2. HTTP 入口与鉴权

| 方法与路径 | 作用 | 是否写设置 |
|---|---|---|
| `GET /api/car/catalog` | 返回固定命令目录、风险与契约元数据 | 否 |
| `GET /api/car/control?…&cmd=<id>&…` | 按目录契约执行一条固定命令（受限项只返回 1203） | 仅已开放舒适项且权限/校验通过时，单键写一次 |

- **两个入口都强制当前每日 token**（连只读目录也不例外）：服务端取原始 query 中以 `t=` 开头的段，否则取 `X-C11-Token` 头，再由既有 `AuthToken.valid` 校验当前每日 token（大小写不敏感、忽略首尾空白）。缺失/错误 → **HTTP 401** `{"success":false,"code":401,"error":"invalid token: pass current daily token as ?t=<token> (see /api/info)"}`，不进入核心、不写设置。鉴权取值不做 URL 解码。
- 父层 **ACL 判定先于 token**：显式 deny 返回 **HTTP 403**（`code:403`，不进核心）；不在核心的 12xx 业务码内。`/api/acl/*` 本身的规则见 [ACL.md](ACL.md)。
- 有效 token 之后的未知 `/api/car`、`/api/car/...` 子路径 → **HTTP 404** `{"success":false,"error":"not found"}`，不进入核心、不写设置；未知路径在缺失/错 token 时仍先 401（不泄露路由）。
- 核心仅接受 `GET`（大小写敏感）；其它方法在业务码中返回 **1208** `只支持 GET`。父层 token 校验仍先发生；HTTP 状态仍为 200。`/api/info` 的 `endpoints` 含 `"car":"固定车控目录/控制(仅GET,需token; 6条固定Settings单键,4开2受限)"`；`endpoints` 的 `car` 是说明入口，不展开子路径。
- token 由 `/api/info` 作为引导入口提供，是共享入口凭证而非强隔离/强调用方身份；不要把 8092 暴露到外网。
- **token 不进入车控核心**：服务端只把原始 query 交给核心，核心按普通参数校验并丢弃 `t` 的值，不写入响应、事件或新结构化审计。父层每个成功进入车控核心的调用另记一条简版摘要日志（接口名/耗时/是否带 token 的布尔标记/OK 或 FAIL，不打印 token 值）；既有通用鉴权日志行为未改。**不要把 token 写入公开日志**。

## 3. 请求语法（严格、原始 query）

核心收到的是 `?` 之后的原始字符串，**不做 URL 解码**；`rawQuery` 为 `null`/空串视为无参数。长度上限 **512 字符**（超过 →1200 `query 过长`）。

- 非空时按 `&` 分割，**不允许空段**（`a=1&&b=2`、末尾 `&` 都 →1200 `query 含空段`）；每段必须恰有一个 `=` 且 key、value 都非空（缺 `=`、`k=`、`=v`、`k=v=w` →1200 `query 项必须为 k=v 且值非空`）。
- 重复 key（含重复的 `t`/`client`/`cmd`）→1200 `query 参数重复：<key>`；不做 URL 解码、不特判 `?`、不做 `+`→空格。
- **参数名**（`checkKey`）：1–32 字符；首字符必须 `a–z`，其余 `a–z`、`0–9`、`_`；否则 1200。大写、`-`、`.`、`%`、空白、Unicode 均非法。
- **参数值**（先过通用词法，再看业务类型）：

| key | 词法规则 | 违规码/信息 |
|---|---|---|
| `t` | 1–128 字符，每字符仅十六进制 `[0-9a-fA-F]`（核心不校验是否为当日 token，由父层先校验） | 1200 `token 格式非法` |
| `client` | 1–64 字符，仅 `[A-Za-z0-9_.:@-]` | 1200 `client 过长` / `client 含非法字符` |
| `cmd` | 1–48 字符；首字符 `a–z`，其余 `a–z`、`0–9`、`.` | 1200 `cmd 过长` / `cmd 格式非法` |
| 其它 key（含未知 key、业务参数） | 1–32 字符，仅小写字母和数字 `[a-z0-9]` | 1200 `参数值过长` / `参数值含非法字符` |

故业务参数**所有小写字母都是词法合法的**，`speed=1e1`、`speed=0x7`、`celsius=16x` 通过词法后由整数解析返回 **1202**，不是 1200；`ON`、`Speaker`、`3.0`、`-1`、`+7`、`%31`、空白、Unicode 才是 1200。不要把请求值做 URL 编码或加引号。

> `t` 的父层校验为 `AuthToken.valid`（trim + 忽略大小写）。核心若收到 `t`，仍按上表严格校验：1–128 位十六进制，不去空白。因此请求中请原样传当前 token（推荐 `X-C11-Token` 头或精确 `t=<token>`）；带空白、非十六进制字符或百分号编码的 query `t` 即使父层能 trim 接受，也会被核心判 1200。实际每日 token 形如 `c11`+12 位大写十六进制。

## 4. `/api/car/catalog` 目录

只读、仅 `GET`，无需任何业务参数；query 只允许 `t`/`client`（可省，带其它 key →1200 `catalog 不接受业务参数：仅允许 t/client`）。仍需 token。

成功响应（HTTP 200，即本接口返回的**目录根**，不含 `verified`/`api`/审计字段）：

```json
{
  "success": true,
  "code": 0,
  "channel": "settings-global",
  "calibration": "legacy-source",
  "calibrationNote": "键名、取值范围与编码来自旧 CarTool 源码及历史记录，仍标记 legacy-source 未标定；2026-12-18 已在车机完成受控写入与回读实测（只写当前值）。verified 仅表示写入后回读与期望值严格一致，不证明执行器物理动作或整车语义已标定。",
  "riskLevels": {
    "comfort": "低风险座舱舒适项：enabled=true，可写单个固定 settings key 并回读验证",
    "restricted": "安全/视野/热管理相关：仅登记 enabled=false，调用返回 code 1203 且不读写"
  },
  "total": 6,
  "enabledCount": 4,
  "commands": ["…6 条，固定顺序见 §1.1…"]
}
```

每条命令的 JSON 字段（按序）：`id`、`title`、`risk`、`enabled`（布尔）、`calibration`（`legacy-source`）、`disabledReason`（仅受限项有）、`settingsKeys`（字符串数组）、`encoding`（人读编码说明）、`params`（数组）。每个参数：`name`、`type`（`"enum"` 或 `"integer"`）、`required:true`，enum 带 `values`，integer 带 `min`、`max`、`unit`；可选 `note`（例如 `ac.fan` 的“本接口不开放 0”、`ac.power` 的“只接受小写枚举”）。`riskLevels` 的键是 `comfort`/`restricted`。

- 成功时核心审计另记一条**基础事件形状**（`success:true`、`code:0`、`api:"/api/car/catalog"`、`method`、`client`、`channel`、`calibration`、`verified:false` 等，`command/title/risk` 为 `null`），**不等于目录响应**，不含 `commands`。每条请求一条审计。
- 非 GET →1208；query/参数词法错误 →1200；返回的是控制事件形状的失败 JSON（含 `api`、`error`、`verified:false` 等），与审计快照同形。

## 5. `/api/car/control` 控制事件

请求由 `t`（或头）、可选 `client`、`cmd` 与该命令声明的参数组成，例如 `GET /api/car/control?t=<token>&cmd=ac.power&state=on`。**返回永远是事件 JSON**（HTTP 200；鉴权/ACL/未知路由的 HTTP 错误除外），并每次调用记录一条同内容快照审计。

### 5.1 校验顺序与业务码

1. 非 `GET` → **1208** `只支持 GET`（不解析 query，不读不写）。
2. 严格解析 query → 词法非法 **1200**；`cmd` 缺失 → **1200** `缺少 cmd 参数`。
3. 未登记 `cmd` → **1201** `未知命令：仅允许固定目录内已登记的命令`（如 `ac.set`、合法语法但未登记）。
4. **已登记但 `enabled:false` → 1203** `命令未开放：<disabledReason>`。在业务参数缺失/未知/枚举/范围校验**之前**返回；不做 `canWrite`、不读不写，`params:{}`、`title/risk` 已填入、`targetKey/expected` 为 `null`。纯词法错误（含非法 `t`/`client`/非法字符/重复 key）仍先 1200。
5. 已开放命令的参数校验：先检查所有请求 key 是否已声明（未声明 →1202 `包含该命令未声明的参数：<k>`）；再按目录参数顺序检查缺失（→1202 `缺少必需参数：<name>`）、enum 精确小写匹配（→1202 `参数 X 不在允许值内`）、integer 解析与闭区间范围（越界 →1202 `参数 X 超出范围 [min,max]（不裁剪）`）。
6. 校验失败不写入、不查权限；`params` 仅保留此前已通过校验的项（可能部分填充；未声明 key 先报错时为空 `{}`）。`targetKey/expected` 仍 `null`。
7. 编码目标键/期望值，填入完整 `params`（integer 为 JSON 整数，enum 为字符串）、`targetKey`、`expected`；再查权限/写/回读。
8. 其它未预期内部异常 → **1299** `内部错误，未证实成功`、`verified:false`；**不回滚、不重试**，用 `writeAttempted`/`writeOk` 区分是否曾尝试/底层报告写入成功，不能当作已证实成功。

**整数严格解析**（在通用词法之后）：值必须非空；长度 >1 时不得以 `0` 开头（`07`、`00` →1202 `整数不接受前导零`）；每个字符必须是 `0–9`（`1e1`、`0x7`、`16x` →1202 `参数值必须为十进制整数`）；超出 Java `int` →1202 `整数超出可处理范围`；最后检查范围，如 `ac.fan&speed=0`/`8`、`celsius=15`/`33` →1202，`speed=000000…` 很长先可能被词法 32 字符上限/前导零拒。一律**拒绝不裁剪**，不会把 8 当 7、把 33 当 32。

| code | 含义 | 关键状态 |
|---|---|---|
| 0 | 成功且严格回读一致 | `success:true, verified:true, writeAttempted:true, writeOk:true, error` 移除 |
| 1200 | query/token/client/cmd 词法或结构非法 | 不查权限、不写 |
| 1201 | 未登记命令 | 不查权限、不写 |
| 1202 | 业务参数缺失/未声明/enum/整数/范围非法 | 不查权限、不写；`params` 可为部分已校验项 |
| 1203 | 命令被登记为受限未开放 | 不是权限错误；不查权限、不读不写 |
| 1204 | 权限不足 | 两种：未授予时不尝试写（`writeAttempted:false`）；或 `write` 抛 `SecurityException`（已尝试，`writeAttempted:true, writeOk:false, writeError:"SecurityException"`） |
| 1205 | 写入失败 | `write` 返回 `false`，或抛非 `SecurityException` 异常；`writeOk:false`、未证实、不读不写只一次 |
| 1206 | 写入返回成功但最多 3 次回读均未严格证实 | `writeAttempted/writeOk:true, verified:false` |
| 1207 | 回读或其等待被中断 | 已恢复线程中断标志；`verified:false` |
| 1208 | 方法不是 `GET` | 不解析、不读写 |
| 1299 | 未预期内部错误 | 未证实；见上 |

### 5.2 权限、写入与回读

- `canWrite()` 仅检查自身是否已授予 `WRITE_SECURE_SETTINGS`；返回 false 或抛异常都按无权限 →1204 `权限不足：未授予 WRITE_SECURE_SETTINGS，未尝试写入`，`writeAttempted:false`、不读不写不睡。Manifest 声明权限不等于已授予。
- 校验通过后调用底层**一次** `write(targetKey, expected)`，`writeAttempted:true`。
  - 抛 `SecurityException` →1204 `权限被拒绝：写入抛出 SecurityException，未证实成功`；`writeOk:false, writeError:"SecurityException"`；不读不睡不重试。
  - 抛其它异常 →1205 `写入异常：未证实成功，不回退其他通道`；`writeOk:false, writeError:<异常简单类名>`（空名记 `Exception`）；不读不睡不重试。
  - 返回 `false` →1205 `写入返回失败：未回读、未证实成功，不回退其他通道`；`writeOk:false`，**不产生 `writeError`**；不读不睡。
  - 仅 `true` 进入回读；`writeOk:true`。
- **不回退**：只有 `CarSettingsChannel` 的 `Settings.Global.getString/putString`，没有 sh/ADB/广播/SOME-IP 备用通道，不自动开空调/改风量/改循环/改模式，不重试写入。

**回读契约**（最多 3 次，严格字符串相等 `expected.equals(readback)`）：

| 第几次 | 读前等待（完成才计 `waitedMs`） |
|---|---|
| 1 | 0 ms（立即读） |
| 2 | 250 ms |
| 3 | 500 ms |

- 次数只由“读”递增；`readbackAttempts` 为实际已尝试读次数，`waitedMs` 为已完成等待的标称时长之和（不计读本身耗时/睡眠误差）。三轮完整 = 3 次、750 ms，依次在 0/250/500 ms；中间成功即止（第 1 次成功 `attempts:1, waitedMs:0`；第 2 次成功 `attempts:2, waitedMs:250`；第 3 次成功 `attempts:3, waitedMs:750`）。
- 成功：`success:true, code:0, verified:true, readback:<实际值>, readbackAttempts:N, waitedMs:M`，无 `error`、无 `readbackError`。
- 不等不是异常：`"01"`、`" 1"`、`"1 "`、`"true"`、`"1.0"`、`"+1"`、`"1\n"`、`""`、含 `NUL` 的串等都与 `"1"` 严格不等；`read()` 返回 `null` 也不等于任何成功。绝不 trim、大小写折叠、数值容差或裁剪期望值。
- 每轮读抛非中断异常：记录最后异常简单类名为 `readbackError`，继续下一轮。三轮耗尽 → **1206** `回读未证实：写入后最多 3 次回读均未与期望值严格相等`；`writeAttempted:true, writeOk:true, verified:false`；`readback` 为最后一轮正常读到的原始值（最后一轮抛异常/从未正常读到则 `null`）；`readbackAttempts` 含抛异常的读（满三轮仍为 3），`waitedMs` 仍为已完成等待（满轮 750）。只有最后一轮以异常结束时才有 `readbackError`（其简单类名）；最后一轮正常但不匹配、`null` 或只有较早轮异常 → 无 `readbackError`。不重写、不追加第 4 次。
- **中断（1207）**：恢复 `Thread.interrupted` 标志后立即结束，不再读、不重试、不写；`verified:false`、`writeAttempted/writeOk:true`。
  - 读本身抛 `InterruptedException`：本次读已计数，`readback:null`、`readbackAttempts` 含该次、`readbackError:"InterruptedException"`、`waitedMs` 仅含此前已完成等待；`error:"回读被中断：未证实成功，已恢复中断标志"`。
  - `sleep(250/500)` 抛 `InterruptedException`：该次等待未完成、不计时、之后不读取；保留此前 `readback`/轮数/已完成等待，若上一轮留下读取异常则保留其 `readbackError`；`error:"回读等待被中断：未证实成功，已恢复中断标志"`。
- 其它非预期运行时异常（如等待器抛出非中断异常）由外层转 **1299** `内部错误，未证实成功`、`verified:false`；`writeAttempted/writeOk` 等既有字段保留，**不得**据其推断物理结果，也没有回滚。

### 5.3 事件 JSON 字段

基础字段（按序）：`success`、`code`、`api`（`/api/car/control`）、`method`（原始方法；null→`""`）、`client`（审计标签，见下）、`command`、`title`、`risk`、`params`、`channel:"settings-global"`、`calibration:"legacy-source"`、`writeAttempted`、`writeOk`、`expected`、`readback`、`verified`、`readbackAttempts`、`waitedMs`。失败追加 `error`（末尾）；另按条件出现 `targetKey`、`writeError`、`readbackError`。`targetKey` 在通过参数校验、准备查权限前写入（位于 `expected` 之后、`readback` 之前）；`writeError` 随 `writeOk:false` 写入；`readbackError` 随该轮读取结果。**没有 `token`/`t`/原始 query 字段**。

成功示例（离线 mock 形状，不是上机实测）：

```json
{
  "success": true, "code": 0, "api": "/api/car/control", "method": "GET",
  "client": "demo.client", "command": "ac.power", "title": "空调开关", "risk": "comfort",
  "params": {"state": "on"}, "channel": "settings-global", "calibration": "legacy-source",
  "writeAttempted": true, "writeOk": true, "expected": "1",
  "readback": "1", "verified": true, "readbackAttempts": 1, "waitedMs": 0,
  "targetKey": "strCarAirSwitch"
}
```

失败示例（权限未授予）：其余基础字段同上表，`success:false, code:1204, writeAttempted:false, writeOk:false, expected:"1", targetKey:"strCarAirSwitch", readback:null, verified:false, readbackAttempts:0, waitedMs:0, error:"权限不足：未授予 WRITE_SECURE_SETTINGS，未尝试写入"`。`verified:true` 仅允许 `success:true,code:0`；`writeOk:true` 本身不意味着回读成功（1206 时仍为 true）。成功时移除 `error`/`readbackError`。

`client` 是核心审计标签，不是强身份：`null`/空 →`"unknown"`；仅保留 `[A-Za-z0-9_.:@-]`（其它字符逐个换成 `_`，不 trim），最长 64 字符。传入的合法 `client` 校验见 §3；服务端从既有 `clientId()` 取值后同样净化。ACL 的 `(client, capability)` 是父层独立机制。

## 6. 审计与 Android 适配

- 核心入口在每次实际到达的调用后写**恰好一条**结构化审计 `AuditSink.record(Collections.unmodifiableMap(LinkedHashMap(event)))`；覆盖校验失败、未开放、权限不足、写入失败、回读未证实/被中断和成功。快照与响应 JSON 解耦：之后修改返回的事件不会改动审计；sink 为 `null` 或抛异常（含 `Error`）不影响业务结果/响应。父层 HTTP 401/403/404 不进入核心，无此结构化事件。
- 服务端适配 `CarSettingsChannel.auditSink()` 调 `Logger.info("Audit", MiniJson.stringify(event))`；另外每条进入核心的请求还有父层通用简版摘要审计（接口名/耗时/token 是否存在标记/OK 或 FAIL）。**新的核心事件与响应绝不含 token/t/原始 query**；不要把新保证扩写成“所有历史日志从未打印 token 前缀”（旧通用鉴权/初始化日志未在本轮改动）。
- [`CarSettingsChannel.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/CarSettingsChannel.java)：实现 `SettingsGate`，`canWrite` 查 `checkCallingOrSelfPermission(WRITE_SECURE_SETTINGS)`；`read` 为 `Settings.Global.getString(resolver,key)`（缺失返回 `null`）；`write` 为 `Settings.Global.putString(resolver,key,value)` 并透传 boolean 或异常。只接 Android `Settings.Global`，无其它通道。
- [`CarCommands.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/car/CarCommands.java)：不可变命令/参数契约与 JSON 形状；[`CarControlManager.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/car/CarControlManager.java)：纯 Java 核心（无 Android import、无共享可变状态，仅依赖 `link.MiniJson` 与 `java.util`）。
- 路由：[`PrivilegeWebServer.java`](../../apps/C11Privilege/app/src/main/java/com/c11/cartool/PrivilegeWebServer.java) 的 `handleCar` 只把原始 query、方法、client 交给核心；`CarSettingsChannel` 构造持底座 `appCtx`。Manifest 原有 `WRITE_SECURE_SETTINGS` 声明未改；发布时间随 `0.1.5-exp.6` 把 Gradle 的 `versionName` 升至 `0.1.5`、`versionCode` 升至 `6`（`AppInfo` 同步）。

## 7. 验证记录（离线 + 上机）

- **纯 JVM 自测**：临时自测程序 `%TEMP%\c11d1\CarControlManagerTest.java`（不入库）在 JDK 17 上编译运行通过：`javac exit=0`、`CarControlManagerTest PASS checks=3201`、`java exit=0`（2026-12-18）。注入 fake `SettingsGate`/记录型 `Sleeper`/审计收集器，覆盖 6 条目录与编码、词法/整数边界、未知与受限命令、权限与写入各分支、严格回读及例外恢复、瞬时读异常、sleep/read 中断与标志恢复、事件/审计无 token、不可变审计与 sink 异常隔离。**这是 fake gate 的纯 JVM 检查，不是 Android 设备集成测试。**
- **离线 Android 构建（历史中间包，不作发布）**：版本号尚未升到 exp.6 时的 `gradle -p apps/C11Privilege assembleDebug --offline` 成功（`BUILD SUCCESSFUL`）；当时产出的 dev APK 为 **2,708,066 B**，SHA-256 `82DEA0E716E4E2378491FB834AB9D23EC4686129E0FF59309108A128CCDD13F6`，只用于上机验证受控车控核心。正式发布包重新构建后为 `C11Privilege-v0.1.5-exp.6.apk`（`versionName 0.1.5` / `versionCode 6`，2,559,190 B，SHA-256 `FBD4ED90E85602022F1C023AAC5547FBE7DB46F54EA9FDE11C2B2DCC99BA0EF4`，随 GitHub/Gitee pre-release 提供；APK 本身不入库）。
- **车机上机实测（2026-12-18，远程 ADB + 同签名 `adb install -r` 覆盖，旧包已备份可回滚）**：
  - 鉴权：`/api/car/catalog`、`/api/car/control` 无 token / 错误 token 均 HTTP 401；`X-C11-Token` 携带当前每日 token 后 200。
  - 目录：`total:6, enabledCount:4`，4 条 comfort `enabled:true`、2 条 restricted `enabled:false` 且含 `disabledReason`。
  - 错误边界（均 `writeAttempted:false`）：`POST /api/car/catalog` → 1208；缺 `cmd` → 1200；未知 `cmd=nope` → 1201；`ac.fan&speed=0` → 1202；`ac.defrost`/`mirror.heat` → 1203。
  - 权限边界：未授予 `WRITE_SECURE_SETTINGS` 时 `ac.power&state=off` → 1204 `writeAttempted:false`，未读写、未睡眠。
  - 写入路径：临时 `pm grant com.c11.privilege android.permission.WRITE_SECURE_SETTINGS` 后，四条幂等写入（`ac.power off`、`ac.temperature driver/passenger 26℃`、`ac.circulation out`）均 `success:true, code:0, writeAttempted:true, writeOk:true, verified:true, readbackAttempts:1, waitedMs:0`，`readback` 与 `expected` 严格相等；PC 端独立 `settings get` 复核一致。
  - 复原：`pm revoke` 撤销该权限后同一请求立即回到 1204；`strCarAirSwitch/strCarAirWind/strCar1409/strCar1410/strCarAirInner/strCarFrontDefrost/strCarRearDefrost/strCarMirrorHeart` 全部等于测试前值（0/0/52/52/0/0/0/0），进程无崩溃日志。
- **未做（不得外推）**：未做值域/物理语义标定（温度、风量、循环是否真实作用于执行器未验证）；未验证非幂等变更值；未开放受限项；未在行车中测试；未触发更新中心安装流程；CarTool `0.4.0-ref1` 未接入。

## 8. 变更历史

| 日期 | 说明 |
|---|---|
| 2026-12-18 | 初版文档；固定车控骨架（6 条登记/4 条 comfort 开放/2 条 restricted 仅登记；`Settings.Global` 单键单次写 + 0/250/500ms 严格回读；双端点均强制 token）；纯 JVM 自测 3201 项通过；未上机、未发布 |
| 2026-12-18 | 车机受控验证完成并随 `v0.1.5-exp.6` 发布：token 401、目录 6 条、1208/1200/1201/1202/1203/1204 边界、临时授权后 4 条幂等写入 `verified:true` 并独立复核、撤销权限复原；仍 `legacy-source` 未标定 |
