# C11Privilege v0.9.0-rc.5 · 发布候选（全量 SOME/IP raw 透传 raw.someip.<evt>）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.5","versionCode":12,"rc":5} -->

> RC / prerelease，老 debug 签名。修复车友反馈“订阅 351 事件只有约 50 个进 signal.* / telemetry.vehicle，其余无 raw 透传客户端拿不到”。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.5.apk` | 2,709,760 B | `3b116397d27cc00ad0fa885e278460be50bc28ead7c0811b7dd548a8699ec68c` |
| `SHA256SUMS.txt` | 95 B | `f7d71c0e76331e185bb412de4a5bdc7e33c6937b08aabf6eaf5055d02f724a2b` |

- `com.c11.privilege` / `0.9.0-rc.5` / **versionCode 12**；tag `c11privilege-v0.9.0-rc.5`。
- 本 APK 已内置到 **CarAdb 助手 v4.7（v10）**（内置哈希一致）。

## 新增：raw 透传（不影响原语义通道）
- `ActiveLinkManager.publishRawSignal()` / `snapshotRaw()` / `rawEventCount()`；`CAPABILITIES` 增加 `raw_passthrough`；`/api/link/status` counters 增加 `rawEvents`。
- `VehicleSignalNormalizer.ingest()`：**每个** `[MSG] evt len data`（351 CAN + WHEEL 12 键；已映射/未映射全部）在语义分支之前发布 `raw.someip.<evt>`：
  - `value` = payload 原始小写 hex（完整）；帧增加 `"raw":true`；`extra = {evt,len,data,bus,service,instance,group[,u32][,i32][,double]}`；
  - CAN 默认 `36931/36932/17424`；WHEEL 事件 `4353/20737/18176`；`u32/i32/double` 为小端解码提示（不是业务语义）。
- 订阅：客户端 edge 订阅 `raw.*` / `raw.someip.*` / 精确 `raw.someip.<evt>`；`ActiveLinkClient.subscribeRaw()` 便利方法（shared 与 CarTool 副本均加）。
- 隔离：raw 只投递匹配 edge 的会话；不写 `latestSignals`/telemetry/语义 replayBuffer；不触发 callbacks；语义客户端不受影响；raw 最新值在 `/api/state?source=raw`（上限 1024 topics）。
- 离线测试：`RawPassthroughTest` 21 项（未映射 9901、已映射 1110 双发、WHEEL 4105 元数据、42.5 double、语义隔离/快照/计数）；`run.ps1` 15 组全过。

## 继承 rc.4
SelfCheck 主页权限 LED/一键修复、InstallEngine 缓存优先+系统兜底、`/api/install?op=preflight`、rc.3 native SOME/IP c11d 触发、c11d bootstrap/恢复/互斥保护等不变；更新页二维码/URL 指向助手 v4.7。

## 验证/限制
- clean 构建成功；APK 2,709,760 B；离线 15 组全过；未实车验证（车锁/哨兵 ON）。raw 频率高，客户端只订阅需要的 `raw.*`/精确 topic；慢客户端可能 overflow（仅丢自己的旧消息）。
