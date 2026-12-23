# C11CarTool v0.8.0-rc.1 · 发布候选（对接底座的 7 页示例/示范程序 + 全屏仪表盘）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.8.0-rc.1","versionCode":68,"rc":1} -->

> RC / prerelease，老 debug 签名；定位为**对接 C11Privilege 底座的示例程序**，给车友照抄接入。只保留数值/图像/按钮/下拉/+/−，无输入框；不承担录像、系统运维、更新安装、手机助手。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.8.0-rc.1.apk` | 3,059,896 B | `bd599675f4240b2352d64ae6137d749bddc2369c82c7364edcfc2260c973a9d3` |
| `SHA256SUMS.txt` | 93 B | `0eed64fdcd43ef4703fb27b2ac86ab6b952e82e65ccdba2f5fad6ff636ecfb03` |
- v68 / `0.8.0-rc.1`；权限仅 INTERNET + ACCESS_NETWORK_STATE；debug 证书 `967db0db…`；dex 核对 `EditText=False`、`Spinner=True`、`setLaunchDisplayId=True`、`subscribeRaw=True`；无旧 phone_assistant/DebugWebActivity 资产/类。

## 7 页结构
1. **总览**：DriveView 实时车辆图 + 数值行 + 快速入口 + 本程序演示范围说明。
2. **车辆信息**：`/api/vehicle` 9 个 get 单项读取 + 一键刷新全部（同时读 `settings`/`catalog`/`wheel`），数值回填到页面行/文本框。
3. **能源·充电**：ActiveLink `telemetry.vehicle` 23 项全量；带单位物理量显示单位，Raw 字段保留原始名/原值不猜测。
4. **车控**：空调 ON/OFF、外/内循环、风量 1–7 下拉、主/副驾 16–32℃ 下拉、3 个受限项；氛围灯预设色下拉 + R/G/B 0–255 加减步进；SDK 4 ops + 演示位置/地址；方控 3 模式、12 键下拉 + 3 动作下拉绑定、模拟、清除、读取。写操作均有确认。
5. **信号中心**：语义 `signal.*` 表 + 遥测表 + **全量 raw 参考表**：351 CAN + 12 WHEEL（共 363）字典（事件号/中文名/信号名/hex/u32/i32/double/更新时间/计数；未收到显示等待上报）；筛选 全部/CAN/WHEEL/已收到。
6. **实时事件**：ActiveLink 单一 SSE 连接（语义+遥测+全量 raw+onTurn 回调）；可切换 语义+raw / 仅语义遥测 / 仅 raw / 停止；展示所有被动帧 + 本程序操作结果。
7. **全屏仪表盘**：
   - 第一步：两个按钮 **“仪表盘让位1004” / “仪表盘清空1005”**（用户自选其一，原生 SOME/IP，需 c11d/pump；显示通道/结果/耗时，失败可重试）；
   - 第二步：**“投屏仪表盘”** 按钮，下方直接列已保存主题；默认上次使用，无记录选内置 **“默认主题”**；支持导入 `.cpdash.json`（系统文件选择器按钮，≤3MB、校验 v1.16/schema/id）、选择、移除、主屏预览；选择持久化；
   - **原生副屏投屏**：`DisplayManager.getDisplay(2)` + `ActivityOptions.setLaunchDisplayId(2)` 启动同 App `DashboardActivity`；不使用 ADB/am start/exec；CarTool 页【停止投屏并恢复原仪表】；仪表屏可长按退出；无 display 2/未让位/主题不可用均有明确提示；
   - 1004/1005 的实际恢复语义需实车确认。

## 右侧可折叠实时面板（全局）
- 展开约 344dp：实时数值（车速/原始档位/转向灯/双闪与故障灯/锁车/方向盘/电池电压电流功率/SoE与续航/充电原始/底座通道/ActiveLink）+ 事件流（筛选 全部/语义/遥测/raw/回调/操作/系统、暂停滚动、清空）。
- 折叠为 42dp 竖条按钮；折叠状态持久化。灯/方向盘角度等关键数值既在总览 DriveView，也在此面板实时显示。

## 默认主题 + 主题引擎
- **默认主题**：`assets/dashboards/default.cpdash.json`，meta.id=`default`，显示名仅 **“默认主题”**（无品牌名）；v1.16、driving、41 顶层/48 递归层；全黑底、Barlow 大数字车速、蓝弧线、右侧能量卡（电量/续航/功率/电压/电流）、转向/双闪/故障提示、巡航/国标车灯静默位；3 个 params（color/showPower/panelAlpha）。
- **开源字体**：`assets/fonts/` 打包 Noto Sans SC 子集（GB2312+ASCII，3.73MB，可变字重，OFL）与 Barlow Condensed Medium/SemiBold（OFL）；许可文本同目录。原生引擎 `condensed/digital` 已接入 Barlow（`ThemeRenderer.setCondensedTypeface`），中文由系统 Noto 回退。
- **离线预览**：`docs/previews/default_theme_preview.html`（双击浏览器打开；可切换 驻车/行驶 60/120/充电、双闪、故障、巡航、近光、强调色蓝/橙/绿、面板透明度）+ `default_theme_preview.png` 截图；预览为模拟数据（D 挡/READY/78% 等）；真车仅显示底座真实可读值，未标定档位显示 `--`。
- **原生渲染引擎**（`com.c11.cartool.dashboard`：Expr/ThemeModel/ThemeRenderer/SvgPathParser，自研 Canvas）：
  - 解析校验 v1.16；表达式/函数/颜色 token/params；覆盖规范前列图层与微件；5 个套件示例 + 默认主题 `ThemeModel.parse` 全部通过（0 warnings）；离线自测：Expr 70/70、ThemeModel 449/449、假 Canvas 调用级 Renderer 356/356。
  - 近似项：fillGradientY 双轴合成未做（退化为 fillGradient/纯色）；blur/glow 用 BlurMaskFilter/阴影近似；椭圆径向渐变 clip 近似；image tint 与 hueRotate 同时仅 tint；主题级 exit 过渡不自动播；spring/lerp 指数缓动；sparkline 仅重绘采样；未做像素级实机对比。

## 真实数据边界
- 只映射已确认：speed、soc(0–100 时才显示)、range(0–2000)、power、batteryVoltage/Current、left/right/hazard、faultCount、time/date；`gearText="--"`、`isReady=false`、巡航/车灯/胎压/门/温/导航/媒体无确认来源 → 空/隐藏/占位；绝不编造。
- 其余底座可读信息在车辆/能源/信号中心/实时事件页完整展示。

## 验证与限制
- clean 构建成功；dex 无 EditText；15 组离线 JVM 全过；主题解析/预览/离线自测见上。
- **未实车/实机验证**（车锁/哨兵 ON）：7 页布局与点击、右侧面板/全量 raw 363 实时更新、1004/1005 行为与恢复、原生 display 2 投屏（ActivityOptions 在真车的权限/显示效果）、主题真实渲染与长稳、H5 占位/embed 需解锁后点检。
