# C11CarTool v0.8.0-rc.9（已装车实测修复中 · 透视待地图叠加确认）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.8.0-rc.9","versionCode":76,"rc":9,"pending":true} -->

基于车友/车主实车反馈（rc.8）修复；已安装到车机（v76 / 0.8.0-rc.9）。

## 修复内容
- **1004 实测不可用**：1004 让位时 Kanzi 原仪表层仍压住我们的 overlay；rc.9 投屏自动先发 **1004=0 → 1005=1** 再启动并移除 1004 按钮（1005 实测可显示我们的 overlay）。
- **留空主题不透视**：DashboardOverlay 窗口格式由 RGBA_8888 改为 **PixelFormat.TRANSLUCENT**（RGBA_8888 会让 Surface 被当成不透明黑底）；保留透明清屏 + FLAG_NOT_TOUCHABLE；dumpsys 验证：mt=TRANSLUCENT、NOT_TOUCHABLE、1920x720、display 2、mBaseLayer=121000。
- **主题列表实时切换**：运行中点击主题列表立即重建 overlay 切换（含普通↔留空格式切换），无需再点投屏；实测运行中切换 全量信息 / 简约车速-留空背景 时窗口 handle 与 Surface 即时变化。
- 停止/恢复：1004=0、1005=0 成功；overlay 窗口移除，原仪表恢复。

## 实测记录（2026-12-24 晚，车辆充电驻车）
- rc.8：四款主题均可投到 display 2（桌面状态/窗口验证）；Stop/Restore 通过；用户实测 1004 遮挡、1005 可显示但留空不透视、列表不实时。
- rc.9 已安装并自动验证：自动清空 1005 成功（1986ms，先确保 1004=0）；overlay mt=TRANSLUCENT；运行中切换主题窗口即时重建；恢复 1004=0/1005=0 成功、overlay 移除。
- 待确认：运行中的飞屏地图（百度修改版尚未安装；原车百度 22.0.1 已备份）在 1005+rc.9 留空主题下是否能从中央透明区透出；以及地图/仪表最终层级。充电中未做档位/TPMS 物理标定。

## 资产
- C11CarTool-v0.8.0-rc.9.apk：**3098695 B** / SHA-256 $h；SUMS $hs
- stage：RC_20261223\C11CarTool_v0.8.0-rc.9\
