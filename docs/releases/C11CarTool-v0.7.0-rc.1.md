# C11CarTool v0.7.0-rc.1 · 发布候选（纯按钮/数值/图像可视化操作台；无输入框）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.7.0-rc.1","versionCode":67,"rc":1} -->

> RC / prerelease，老 debug 签名。按用户要求彻底重做：**界面只有数值、图像、按钮**，删除全部 EditText/参数表单/调试输入；所有功能变成用户可直接点击的预设按钮（写入/运维弹确认）；结果只读展示。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.7.0-rc.1.apk` | 110,842 B | `47bc409763f60a1b7bf91f1fc95fe09fb7b051062e76bcb3871af8f6fea0e16f` |
| `SHA256SUMS.txt` | 93 B | `77df8f43d02f6e9dacdd16de16bfa12739fbafe3ff427ff4914e772caa3b7cf5` |
- v67 / `0.7.0-rc.1`；tag `c11cartool-v0.7.0-rc.1`；权限仍仅 INTERNET + ACCESS_NETWORK_STATE；dex 核对 `EditText=False`、`DriveView=True`、`subscribeRaw=True`。

## 新界面（零输入控件）
- 顶部：在线状态/pid/token（掩码）/复制 token/刷新 按钮。
- 左侧 8 页导航 + 右侧数值图像 + 底部「最近操作结果」只读展示（操作名+耗时+格式化 JSON，无请求路径输入）。
- **新增 `DriveView` 实时车辆仪表图**（Canvas 绘制）：车体/车窗/轮/转向箭头（左/右/双闪高亮）、锁车挂锁图标、车速大数字、档位原始值、电池电压+条、方向盘转角+中点指示、底座/c11d/pump 状态 chip；由 `/api/info` + `/api/state?source=live` 与 ActiveLink 遥测实时刷新。
- 8 页全部按钮预设：
  1. **总览**：刷新仪表/完整状态/Settings、H5 调试台 WebView、手机助手下载、快捷入口、功能一览、说明。
  2. **车辆状态**：live/完整状态/Settings/turn/speed/gear/steering；vehicle 自描述+9 get；car catalog；wheel；record/acl/link/feed/fuse/boot-adb 状态按钮。
  3. **车控（确认）**：空调 ON/OFF；风量 1–7 档；主/副驾 22/24/26/28℃；内外循环；受限除霜/后视镜；氛围灯 暖白/冰蓝/极光紫/关闭；写演示位置/地址；logopen/logclose/ktvopen/ktvclose；方向盘 3 模式、4 映射预设、模拟 4115、清空、读取。
  4. **通用通道**：SOME/IP 原生 1005/1005=0/1004（meditation_pub 预设）+ 普通 UDP 1005/1004（各确认）；采集核心 CAN/方向盘/原始文本/人脸；daemon start media/wheel、stop、status、snapshot100、tail30；leap-bridge 服务列表/sync；exec 预设 id/uname/getprop/ls/echo。
  5. **ActiveLink**：按钮“开始：语义+raw / 仅语义遥测 / 仅 raw 原始透传 / 停止”；events 显示区；遥测同步刷新 DriveView；raw 透传说明。
  6. **录像**：读取用量+片段、能否继续、手动清理（确认）、默认目录/水位预设（确认）；从 `/api/record` 读取片段后动态生成行按钮【标重要/取消重要/删除（不可恢复确认）】（最多 8 条）。
  7. **系统**：授权 secure/overlay/nl；ADB-TN 状态/连接/断开/exec id；BootAdb 状态/enable/disable/run；logserver close/open；Fuse 状态/reset；df-probe/df-run；ACL status/list、示例 allow/deny/remove、mode observe/enforce、clear observed——全部按钮+确认。
  8. **安装/更新**：更新检查、安装自检 preflight、安装状态、可用模式；打开底座 App/更新中心；H5 调试台；手机助手 v4.8 二维码/下载按钮；关于。
- 无任何文本框/输入框/参数表单；原 H5 `/debug` 仍作为可选高级调试入口（独立 WebView），不占主界面。

## 验证/限制
- clean 构建成功；badging v67/0.7.0-rc.1；dex 无 EditText；15 组离线测试继承通过（raw 等）。
- **未实车安装/点检**（车锁/哨兵 ON）：8 页布局、DriveView 刷新、按钮预设/确认、ActiveLink 语义+raw、动态录像片段按钮、WebView 需解锁后确认。
- 车控/运维按钮仅驻车/授权车辆研究；部分预设值（演示位置/地址、固定温度档、映射示例）为演示用。
