# C11CarTool v0.8.0-rc.8（已推送 prerelease · 待实车验证）· 四款新仪表主题 + 主题预览台

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.8.0-rc.8","versionCode":75,"rc":8,"pending":true} -->

> 配套底座 rc.12（按轮位 TPMS）。在 rc.7（1004/1005 token 修复 + display2 顶层 overlay）基础上新增四主题与预览台；**车机 ADB 离线，overlay/主题实车视觉尚未复测，已按预览确认推送 prerelease，实车视觉待车机上线复测**。

## 资产
- `C11CarTool-v0.8.0-rc.8.apk`：**3,094,907 B** / SHA-256 `ca1314b2a3e625ef85dcaa0ed4d712919a1b23ad0ab8c71c291957e2d97d1a86`；`SHA256SUMS.txt` 93 B / `f2151a5e35450a5f1e5b1e5d3ba6f88f22aa5cebf4aab4ea4048f79860cc6b27`（stage：`RC_20261223\C11CarTool_v0.8.0-rc.8\`）
- 预览台：`docs/previews/dashboard_theme_studio.html`（离线 HTML，双击即可；右侧一键模拟驾驶/手动滑杆/预设/模拟飞屏地图背景开关；支持单款大图和四款总览）
- 预览图：`theme_studio_default.png`、`theme_studio_minimal_clear.png`、`theme_studio_full.png`、`theme_studio_full_clear.png`、`theme_studio_all.png`

## 四个内置主题（ThemeStore 支持多内置主题）
| ID | 名称 | 设计 |
|---|---|---|
| `default` | **简约车速**（新默认） | 深色石墨蓝黑；中央 360px 大车速，左侧大挡位+READY，右侧能量卡（电量/续航/功率/电压电流）；冰蓝 + 安全橙 |
| `minimal_clear` | **简约车速-留空背景** | 移除中央车速；左右羽化窄栏仅保留时间/日期、电量%、SoC 条、续航、车外温度、挡位/READY、转向/双闪、车锁、告警；中间 >70% 透明给飞屏地图 |
| `full` | **全量信息** | 左：大车速/挡位/READY；中上：电量+SoC 条/续航/功率；中下：四轮胎压/胎温（左前/右前/左后/右后）；右：车外/车内温度、总里程、油门踏板、电压、电流、锁车、刹车灯、PTC 温度、AEB/LKA 原始模式、告警数；顶：时间/日期/转向/双闪/车外温度/故障告警 |
| `full_clear` | **全量信息-留空背景** | 全部信息压缩到左右羽化窄栏；中央 >70% 透明；车速缩小（108px）移到左侧顶部；其余（挡位/电量/续航/功率/电压/电流/温度/里程/油门/PTC/刹车灯/AEB/LKA/告警/四轮 summary）放两侧 |

## 数据与占位
- `DashboardData` 新增映射：四轮 `tireFl/Fr/Rl/RrKpaText/BarText/TempText/Summary`（来自 rc.12 按轮位字段）、车内外温度、总里程、油门踏板、PTC、刹车灯、AEB/LKA 原始模式、锁车；`gearText` 已确认 raw 2=N、3=D，P/R 尚未标定 → 显示 `--` 占位。
- 续航 `rangeText` 继续来自 301（本车未广播 → `--`）；AEB/LKA 仅原始模式值，不代表激活；前轴 pos0/1 左右待单侧对照。
- 未标定/未收到项全部 `--` 占位，后期标定即可自动显示。

## overlay/透明
- 留空主题：`DashboardOverlay` 透明清屏 + `FLAG_NOT_TOUCHABLE`（中部触摸穿透），仍为 `TYPE_APPLICATION_OVERLAY (2038)` **顶层窗口**，不会被下层地图覆盖；普通主题黑底。
- 需 `SYSTEM_ALERT_WINDOW`；安装后 `adb shell appops set com.c11.cartool SYSTEM_ALERT_WINDOW allow`。
- 预览台模拟地图仅用于看透明/羽化效果，非实车飞屏；实车需车机上线后验证地图图层关系。
