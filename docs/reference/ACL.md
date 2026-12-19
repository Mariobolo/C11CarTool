# C11Privilege 调用方能力观察与可配置允许列表（ACL v0）

> 状态（2026-12-18）：**离线实现 + 单元测试通过；随 `v0.1.5-exp.6` 发布。车控入口的 token 强制与业务边界已在车机上实测；ACL 管理接口与其余接口的 token/ACL 分层仍待逐项上机**。车机已不再运行 `v0.1.4-exp.5`。
> 本阶段目标：**先观察、不默认拒绝**，让所有调用过的调用方/能力自动进入列表，逐步做列表内管理；面向普通用户的 Root 管理器式弹窗授权（人工点击）放到正式版阶段。
> **修复待发布**：已发布的 `exp.6` 含下述加固前实现（满容量后仍可能无界增长、写盘为直接覆盖、载入失败会清空内存表）。源码已修复并通过离线回归（`AclManagerTest` 17 项 + 新增 `AclFixTest` 20 项；旧记 25/21 已按实测纠正），**尚未发布、未上车**；本页正文按修复后语义描述。

## 1. 设计原则

- **默认允许（default-allow）**：当前阶段未列出/未知调用方仍放行，不启用默认拒绝；避免实验版阶段打断车友程序。
- **全量观察**：所有 `/api/*` 调用按 `(client, capability)` 自动登记；首次出现自动进入列表（`state=observed`），累计 `calls/deniedCalls/firstAt/lastAt/lastTokenOk`。
- **可配置、分阶段生效**：
  - `mode=observe`（默认）：**只记录，不拦截**（即使条目被标记 deny 也仍放行）；
  - `mode=enforce`：仅对显式 `state=deny` 的条目返回 HTTP 403；未知/未列出与 `allow`/`observed` 条目依然**默认允许**（仍不是白名单默认拒绝）。
- **管理接口保护**：`/api/info` 与 `/api/acl/*` 永远不被 ACL 拒绝（避免锁死 token 引导/管理入口）；`/api/acl/*` 管理接口要求当前每日 token。
- **有界存储**：列表持久化在底座私有目录 `acl.json`；最多 512 条（`MAX_ENTRIES`）。超限时只淘汰 `lastAt` 最旧的 `observed` 条目，`allow`/`deny` 永不因容量被淘汰；若 512 条全部为固定条目，新 `observed` 不写入表中，`setEntry` 新增亦返回 `success:false, code:409, saved:false`，不改内存表。计数每 25 次调用或 5 秒批量落盘，条目/状态修改立即落盘。
- **落盘与载入**：写盘先写同目录 `acl.json.tmp`、`flush` 并 `fsync`，再原子替换（不支持原子移动时回退为替换）；失败时保留旧文件与 `dirty` 供后续重试，并记录 `saveWarning`。载入上限 4096 项 / 4 MiB，先完整解析到临时表再整体替换；超限优先淘汰最旧 `observed`（全固定则丢弃末尾项），记 `loadWarning`；解析失败保留当前内存态并记 `loadWarning`，不因单次读取失败清空已观察数据。
- **调用方标识**：优先 `X-C11-Client` 请求头（或 `?client=`）；ActiveLink register 从 JSON `appId` 取；没有标识的调用记为 `unknown`。客户端库已自动附带：`BaseClient` 默认 `c11-shared-client`（CarTool 副本为 `com.c11.cartool`）、DvrBase=`com.c11.dvr`、MediaBase/Shell=`com.c11.media`、ActiveLinkClient=注册的 appId。该标识是应用自报，不是强身份认证；未来弹窗/白名单需要更强的调用方身份/签名校验。

## 2. 数据结构

`acl.json`（底座私有目录）：
```json
{
  "version": 1,
  "mode": "observe",
  "entries": [
    {"client":"com.c11.dvr","capability":"/api/exec","state":"observed",
     "calls":12,"deniedCalls":0,"firstAt":1797573200000,"lastAt":1797573290000,"lastTokenOk":true}
  ]
}
```
- `state`：`observed`（首次出现/尚未决策）｜`allow`（管理员标记允许）｜`deny`（管理员标记拒绝；仅 enforce 模式生效）。
- `capability`：接口路径（不含 query，如 `/api/state`、`/api/exec`、`/api/link/register`）。

## 3. 管理接口（均需当前每日 token，`?t=<token>` 或 `X-C11-Token`）

| 接口 | 作用 |
|---|---|
| `GET /api/acl/status?t=<token>` | 当前模式、策略（default-allow）、总观察次数/被拒总数、`totalCalls/deniedTotal/observed/allowed/denied`、`maxEntries`、`dirty`；异常时另含 `loadWarning`/`saveWarning`；管理写操作另含 `saved` |
| `GET /api/acl/list?t=<token>` | 全部观察/允许/拒绝条目及计数、时间、`lastTokenOk`（按 client/capability 排序） |
| `GET/POST /api/acl/set?t=<token>` | 设置条目状态：query `client=&capability=&state=allow|deny|observed`，或 POST JSON `{"client":"...","capability":"...","state":"deny"}`。成功响应带 `saved`；表满且全为固定条目时新增返回 `code:409`、`maxEntries:512`、`saved:false` |
| `GET/POST /api/acl/remove?t=<token>` | 删除条目（query 或 POST JSON client/capability），响应带 `saved` |
| `GET/POST /api/acl/mode?t=<token>&value=observe|enforce` | 切换模式（POST `{"mode":"enforce"}`），响应带 `saved` |
| `GET /api/acl/clear?t=<token>&observed=1` | 清除全部 observed 条目（保留 allow/deny），响应带 `saved` |

> `saved:false` 表示内存变更已生效但写盘失败（旧文件仍保留，`saveWarning` 可在 `status` 查看），重启后可能丢失；请排查私有目录可写性/空间后再依赖持久化结果。

### 示例
```bash
TOKEN=$(curl -s http://127.0.0.1:8092/api/info | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

curl -s "http://127.0.0.1:8092/api/acl/status?t=$TOKEN"
curl -s "http://127.0.0.1:8092/api/acl/list?t=$TOKEN"

# 标记某调用方某接口为拒绝（observe 模式下仍只记录；切 enforce 后生效）
curl -s -X POST "http://127.0.0.1:8092/api/acl/set?t=$TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"client":"com.example.badapp","capability":"/api/exec","state":"deny"}'

# 开启显式拒绝执行（未知仍默认允许）
curl -s "http://127.0.0.1:8092/api/acl/mode?t=$TOKEN&value=enforce"

# 仅清理 observed（保留 allow/deny）
curl -s "http://127.0.0.1:8092/api/acl/clear?t=$TOKEN&observed=1"
```
被 ACL 拒绝时返回：
```json
{"success":false,"code":403,"error":"denied by ACL","client":"com.example.badapp","capability":"/api/exec"}
```

## 4. 与 token 收口的关系

- 敏感/写入/执行接口先过 ACL 记录/判定，再过 token 门：ACL 观察不替代 token；缺少/错误 token 的敏感接口返回 401，显式 deny（enforce）返回 403。
- `/api/info` 开放返回今日 token，因此当前 token + appId 自报均不是强隔离；ACL enforce 只是管理性拒绝列表，不是防恶意程序。后续正式版：调用方身份/签名校验 + 白名单默认拒绝 + 弹窗授权。

## 5. 后续规划：Root 管理器式授权（正式版再做）

用户确认的方向（记录备查，本阶段不实现 UI）：
1. **首次使用某接口/能力触发提示**：弹窗显示调用方、能力、风险说明；
2. **默认按钮**：允许一次 / 拒绝一次；
3. **不显眼按钮**：始终拒绝 / 始终允许（次要位置，不抢默认）；
4. **必须用户手动点击**：不允许程序自动点击、不允许无障碍/脚本自授权；超时默认拒绝；
5. 决策写入 ACL（可扩展 `allow_once`/`deny_once`/`always_allow`/`always_deny` 与调用方身份绑定）；
6. 之后可切换为白名单默认拒绝（未授权=拒绝），与当前 default-allow 阶段衔接；
7. 需要和车友程序共同约定调用方身份（包名/签名/专用 token）后再启用，避免误拦。

## 6. 实现位置与验证
- 纯 Java 核心：`apps/C11Privilege/app/src/main/java/com/c11/cartool/acl/AclManager.java`（无 Android 依赖，可离线单测）。
- 接入：`PrivilegeWebServer` 在 `handle()` 中对所有 `/api/*` 调用调用 `recordAndAllow()`；`/api/acl/*` 路由；`AuthToken.valid()` 用于敏感接口 token 门。
- 离线单测：`AclManagerTest`（17 项）覆盖默认 observe/default-allow、全量登记、observe 不拦截、enforce 仅拦显式 deny、未知/未列出默认允许、`/api/info` 与 `/api/acl` 豁免、显式 allow、文件持久化重载、列表 JSON；新增 `AclFixTest`（20 项）覆盖容量上限与全固定 409、只淘汰最旧 observed、载入超限/损坏保留内存态并告警、写失败保留旧文件与 `dirty`/`saveWarning`、原子替换无残留临时文件。
- 构建：离线 `assembleDebug` 成功（JDK 17 / Gradle 7.6.4）；`exp.6` 已发布构建**不含**上述离线加固。
- `C11Privilege`、`C11Dvr`、`C11Media` 原有离线构建通过，ACL v0 随 `v0.1.5-exp.6` 发布；修复后的新构建**待后续发布**，管理接口、401/403、客户端 `X-C11-Client` 上报与 ACL 持久化仍待上机逐项验证。
