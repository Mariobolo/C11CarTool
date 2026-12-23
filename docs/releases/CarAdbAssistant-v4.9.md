# CarAdb 车机助手 v4.9（v12）· 内置底座 rc.7（H5 直接打开“正在开发中”）

> 手机端成品客户端 `com.car.adb`，versionName 4.9 / versionCode 12；同步内置最新底座 rc.7，其余沿用 v4.6–v4.8 全部修复。

## 资产与校验
- APK：`car-adb-assistant.apk`，**21,920,303 B**，SHA-256 `eb030eb77465d94d440ad1d02e3e92971dc2df3ebe113ed5a225fbc5548ff6f5`
- 内置底座：**C11Privilege 0.9.0-rc.7 / v14**，2,722,108 B / SHA-256 `c2446749097e202b5392a05401f258620e9110875f8a42be44b91a60b6495eaf`（APK 内 `assets/C11Privilege.apk` 核对一致）
- Release tag `car-adb-assistant-v4.9`；签名同旧版 `de4b2208…`，可覆盖升级；更新页/二维码同步 v4.9。

## 更新要点
- 内置底座 rc.7：H5 `/debug` 直接打开显示“正在开发中”占位页；仅内部 `embed=c11cartool` + 当日 token 才返回调试台；保留 rc.6 启动自动预热 c11d/等待式修复/自动补齐权限、rc.5 raw 透传、rc.4 SelfCheck/缓存优先安装等全部能力。
- 助手自身仍为 v4.6 起：C11FileProvider 分享/安装 content://、非 root 系统安装/root 失败回退、pm 失败无条件回退 shellinstall、提权页显示内置底座版本。
- 验证：构建成功、embedded base 哈希一致；未实机/实车验证（车锁/哨兵 ON）。
