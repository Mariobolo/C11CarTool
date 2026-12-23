# CarAdb 车机助手 v5.2（v15）· 内置底座 rc.11（c11d 防自毁 + 只读遥测）

> 手机端成品客户端 `com.car.adb`，versionName 5.2 / versionCode 15；内置底座 **C11Privilege 0.9.0-rc.11 / v18**，并更新页/二维码指 v5.2。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,924,399 B**，SHA-256 `0f577b413f7bb22d66668e51ba96eb2373d414c12a873355a965782435c7e658`
- `SHA256SUMS.txt` 88 B，SHA-256 `d15905a348a8db92c59c63b52890ffe4ada673a0aef262ff4cc6b6b88856cb66`
- 内置底座：**C11Privilege 0.9.0-rc.11 / v18**，2,736,928 B / SHA-256 `54c13b922b7929f9754bdbb728a005fa1d5cffd6509330b0dd0f86b39b936bd5`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v5.2`；签名同旧版，可覆盖升级。

## 更新要点
- 内置底座 rc.11：c11d 探活不缓存失败/串行化；90s 内拒回退 pump；`/api/exec`/native 自动 bootstrap 90s 宽限；SelfCheck/诊断显示 c11d 失联线索。
- 新增 11 个行驶识别只读遥测字段（油门踏板原始值、总里程 km、车内外温度 °C、TPMS 轮位/胎压/胎温原始值、PTC 出口温度、刹车灯控制、AEB/LKA 模式原始值）。
- 保留此前全部修复（pump 阶段/echo 自检/ping 详情、60s 预算、FileProvider、更新中心、H5 占位等）。
- 版本/关于页 v5.2 (versionCode 15)。
