# C11CarTool v0.8.0-rc.12（透视修复已实车确认；含自测底色开关；未发布）
- 在 rc.9/rc.10 基础上：rc.11 增加自测亮黄底窗口（Settings.Global c11_test_bg=1 时同层先加，仅调试）；rc.12 在留空主题 OverlayView.onDraw 开头显式 canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)。
- **实车验证（2026-12-25 早）**：在 display2 先加亮黄 C11CarTool-TestBG（APPLICATION_OVERLAY/TRANSLUCENT）再叠留空主题；设置 c11_test_bg=1 后用户确认**中央出现黄色** → TRANSLUCENT + 显式 CLEAR 生效，透视成功。原因：硬件 Canvas 默认清屏为不透明黑，透明像素透不出来。
- 资产：**3099287 B / $h**；stage RC_20261223\C11CarTool_v0.8.0-rc.12。
- ⚠️ 结束上机时车机 ADB 掉线，未能自动恢复：c11_test_bg=1 仍留在车机 Settings.Global；overlay/1005 是否仍在取决于车机是否已重启（重启会清零 1004/1005，但设置持久）。**下次连上车机第一件事**：db shell settings put global c11_test_bg 0；若 1005 仍开则点 CarTool【恢复原仪表】或等待重启。原车百度仍为修改版（stock 备份在 _SHARE_百度飞屏_20261224\_car_backup），需要时恢复。
