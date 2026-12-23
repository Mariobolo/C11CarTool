# CarAdb 车机助手 v5.0（v13）· 内置底座 rc.8（c11d 自动预热修复 + 诊断复制）

> 手机端成品客户端 `com.car.adb`，versionName 5.0 / versionCode 13；同步内置最新底座 rc.8，保留 v4.6–v4.9 全部修复。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,924,399 B**，SHA-256 `9da83935a572add9de0e7a46d864d330d2efa5008e6170e7cdc89b5564469adf`
- 内置底座：**C11Privilege 0.9.0-rc.8 / v15**，2,730,932 B / SHA-256 `0da8acdd6e92006a2bd2f61cedfb081a4bf424950bedd61e131aebbbecc06b5f`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v5.0`；签名同旧版 `de4b2208…`，可覆盖升级；更新页/二维码同步 v5.0。

## 更新要点
- 内置底座 rc.8：c11d bootstrap 60s pump 预算、6 轮上限、每轮额外探活 12s、真实命令失败提前停；主页显示预热诊断 + 【复制诊断】按钮（通道/exit/原因/耗时/pump 输出尾部/探活/pumpBusy/token长度/c11d.bin 大小等）；氛围灯返回透明化（accepted/effectConfirmed/note）。
- 保留 rc.7 H5 `/debug` 直接打开“正在开发中”、rc.6 自动预热/权限补齐、rc.5 raw 透传、rc.4 SelfCheck/缓存优先安装、助手 v4.6 FileProvider/非 root 安装/回退 shellinstall 等全部修复。
- 版本/关于页 v5.0 (versionCode 13)。
- 验证：构建成功、embedded base 哈希一致；未实机/实车验证（车锁/哨兵 ON）。
