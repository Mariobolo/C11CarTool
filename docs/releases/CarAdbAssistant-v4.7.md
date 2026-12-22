# CarAdb 车机助手 v4.7（v10）· 内置底座 rc.5（全量 SOME/IP raw 透传）

> 手机端成品客户端 `com.car.adb`，versionName 4.7 / versionCode 10；本次仅同步内置最新修复底座 rc.5（raw 透传），其余 v4.6 修复保留。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,912,111 B**，SHA-256 `03d0a83a65fc9d21712cd75dd9e5f1c17875e34838be8242248044dcc90f75e5`
- 内置底座：**C11Privilege 0.9.0-rc.5 / v12**，2,709,760 B / SHA-256 `3b116397d27cc00ad0fa885e278460be50bc28ead7c0811b7dd548a8699ec68c`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag：`car-adb-assistant-v4.7`（GitHub/Gitee）；签名同 v4.5/v4.6 `de4b2208…`，可覆盖升级。

## 更新内容
- 内置底座升级 rc.5：`raw.someip.<evt>` 全量 SOME/IP 原始事件透传（351 CAN + WHEEL 12 键；`raw.*` / `raw.someip.*` 订阅；`/api/state?source=raw` 快照；不污染语义通道）；同时保留 rc.4 的 SelfCheck 主页权限 LED/一键修复、InstallEngine 缓存优先/系统兜底等。
- 助手其余同 v4.6：C11FileProvider 修复分享 file:// bug、非 root 系统安装/root 失败回退、安装无条件回退 shellinstall、提权页显示内置底座版本。
- 版本/关于页 v4.7 (versionCode 10)。

## 验证
- 已构建（aapt2/javac/d8/apksign）；embedded base 哈希 rc.5 一致；离线 15 组（含 RawPassthroughTest 21 项）通过。未实机/实车验证（车锁/哨兵 ON）。
