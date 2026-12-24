# CarAdb 车机助手 v5.3（去手工输入化重构）· 内置底座 0.9.0-rc.12

> 手机端成品客户端 `com.car.adb`，versionName 5.3 / versionCode 16。v5.3 在交互上做实质重构，并同步内置最新底座 rc.12（按轮位 TPMS + c11d 防自毁 + 行驶只读遥测）。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,928,495 B**，SHA-256 `498f7b6ed6ac043d778b329b7c4d251433fbef26b35df79a5dac5b95217f5ee9`
- `SHA256SUMS.txt` 88 B，SHA-256 `8b19932c8278f27aead3496cef1741d3f443983b73be79ff234086a4dbcf2871`
- 内置底座：**C11Privilege 0.9.0-rc.12 / v19**，2,737,280 B / SHA-256 `7bbad7cb308f48e277ede27c4d3b7126d68265d81fe1aeda4eb76d682f348f0c`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v5.3`；签名同旧版，可覆盖升级；底座更新页/二维码指向本版。

## v5.3 交互重构
1. **白名单多选器**：从车机自装应用列表直接勾选，全选/取消全选/反选/搜索，一键加入白名单，自动填包名与应用名；取消手输包名弹窗。
2. **包名全局共享选择器**：权限页 / 应用操作 / 屏幕启动页统一复用「从自装应用选择」，一次加载全 App 共享，点选即回填。
3. **导航免坐标**：只填目的地即可（`geo:0,0?q=名称` 由地图自己搜）；常用地点收藏一键导航，经纬度降为可选。
4. versionCode 16；关于页 v5.3。

## 内置底座 rc.12 更新
- c11d 防自毁：探活串行化/失败不缓存；c11d 最近 90s 可用过时拒绝回退 pump；`/api/exec`/native 自动 bootstrap 刚就绪 90s 宽限；SelfCheck 失联提示；诊断 lastReadyAt/lastOkAt/lastLostAt。
- 11 个行驶识别只读遥测 + 8 个按轮位 TPMS 字段（`tirePressurePos0..3KpaRaw` / `tireTempPos0..3CRaw`）；手机胎压核对：pos2=左后 214、pos3=右后 225、pos0/pos1=前轴 222（前轴左右待单侧对照）。
- 只读数据，不参与控制；`Raw` 字段保留未完全标定语义。
