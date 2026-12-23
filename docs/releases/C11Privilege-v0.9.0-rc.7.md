# C11Privilege v0.9.0-rc.7 · 发布候选（H5 调试台直接打开显示“正在开发中”）

<!-- c11-release {"schema":1,"module":"privilege","versionName":"0.9.0-rc.7","versionCode":14,"rc":7} -->

> RC / prerelease，老 debug 签名。为配合 CarTool 0.8 示例程序收口：H5 调试台仅作内部调试保留；直接打开 `/debug` 只显示“正在开发中”占位页。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11Privilege-v0.9.0-rc.7.apk` | 2,722,108 B | `c2446749097e202b5392a05401f258620e9110875f8a42be44b91a60b6495eaf` |
| `SHA256SUMS.txt` | 95 B | `dae5b7fd6eca47d7ed9f08a6e876b722f5e4ff2ee58c92b0fac19e10430566bc` |
- v14 / `0.9.0-rc.7`；tag `c11privilege-v0.9.0-rc.7`；已内置到助手 v4.9（哈希一致）；更新页二维码/URL 指 v4.9。

## 本版改动
- `PrivilegeWebServer`：`/debug` 路由提前到 token 校验之前：
  - 直接打开 `/debug` → **200 占位页“正在开发中”**（深色卡片 + 说明，不暴露调试 UI/token/exec/API 表单）；
  - 仅 `/debug?embed=c11cartool&t=<当日token>`（`embed=c11cartool` 且 `AuthToken.valid`）→ 返回原 H5 调试台，仅供内部调试；不新增协议、不直连 c11d。
- CarTool 不再包含 H5/调试入口、更新/安装、手机助手二维码、录像、ACL/运维页面。
- 继承 rc.6：启动自动预热 c11d、Bootstrap 真实进度、修复按钮 action 关联、等待式修复/自动补齐权限、SelfCheck LED；rc.5 raw 透传；rc.4 缓存优先安装等全部保留。
- 实测：clean 构建成功；占位/embed/keyword 字符串在 dex 中核对；15 组离线 JVM 测试继承通过。未实车验证（车锁/哨兵 ON）。
