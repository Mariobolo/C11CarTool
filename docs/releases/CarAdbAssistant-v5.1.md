# CarAdb 车机助手 v5.1（v14）· 内置底座 rc.9（c11d 诊断 hotfix）

> 手机端成品客户端 `com.car.adb`，versionName 5.1 / versionCode 14；内置最新底座 rc.9（pump 阶段诊断 + echo 自检 + ping 具体错误），保留此前全部修复。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,924,399 B**，SHA-256 `d2c8fb93da0ad9ad94468ad165b8541b3725fb43f93b33096d1850c9c20d0409`
- 内置底座：**C11Privilege 0.9.0-rc.9 / v16**，2,733,640 B / SHA-256 `69c7c95ba9eb0fab056477788e2fed16ef965fb7ba30be755e23df8e01e931c1`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v5.1`；签名同旧版 `de4b2208…`，可覆盖升级；更新页/二维码同步 v5.1。

## 更新要点
- 内置底座 rc.9：针对车友 rc.8 日志（pump 每轮31s、无输出/无 marker、no_pong）新增：PumpChannel 每阶段返回记录（df-run/close/open/trigger/outLen/marker）、失败后 echo 自检区分 pump 是否真正执行、ping 具体错误（unauthorized/refused/timeout）、诊断文本与单行显示扩展。
- 保留 rc.8 60s 预算/6轮/12s探活/诊断复制、氛围灯返回透明化、H5 占位、自动权限补齐、raw 透传、SelfCheck、FileProvider 等全部修复。
- 版本/关于页 v5.1 (versionCode 14)；未实车验证（车锁/哨兵 ON）。
