# C11Suite 驾驶动效演示台

纯本地、免构建的浏览器演示台。直接双击 [index.html](index.html) 即可打开（推荐桌面版 Edge），不需要启动服务或联网。

- **内容**：四款 C11Suite Theme Studio 主题（简约车速、全量信息、全量·留空、简约·留空）、8 个章节 / 41.5 秒时间线；油门蓝弧、功率橙弧、速度透视射线、绿色回收雨、充电蓄能池与右→左充电雨。图形与节奏依据本仓库 `DashboardFx.java`、`VehicleVisuals.java` 与四款主题原稿，为 Canvas 2D 近似演示，并非 Android 位图移植。
- **交互**：默认自动播放；可切主题、日/夜、四款总览、模拟地图、播放/暂停、0.5×/1×、循环、拖动时间轴和点击章节。右栏实时显示本帧实际绘制的通道及阈值读数。
- **手动接管**：右栏可用滑杆、挡位、转向灯、告警与复选框直接编辑模拟状态；改动即暂停并定格在该静态帧，播放、选章节、拖动时间轴或重置可回到剧本。
- **导出**：单帧 PNG（2048×768）、四款总览 PNG（2048×768，同帧 2×2 满幅四等分）、当前章节 WebM（约 30 fps、实时光栅并保存当前主题；不切章）。均为本机浏览器生成文件；不支持 MediaRecorder 的浏览器会禁用 WebM 并提示，PNG 仍可用。
- **边界**：所有车辆数值、锁、门、告警均为虚构内存状态。不连接车辆、底座、ADB 或任何网络地址，不控制车辆，不加载 APK，不触碰正式签名、DVR、Media。原生的 `BlurMaskFilter`/`PorterDuff` 在 Canvas 中使用渐变/模糊/混合近似；方向盘正负与左右手性、色调与实车未做逐像素验收。

## 地址参数（便于复现场景）

| 参数 | 取值与作用 |
| --- | --- |
| `scene` / `t` | 章节 id（`park launch left right accel cruise regen charge`）与该秒数；`t` 为整条时间线绝对秒数 |
| `theme` | `default` / `full` / `full_clear` / `minimal_clear` |
| `day` | `1` 使用日间调色板 |
| `view` | `grid` 四款同帧总览 |
| `map` | `0` 隐藏模拟地图（留空主题中央为纯色衬底） |
| `paused` / `playing` | `paused=1` 打开即暂停；`playing=1` 强制播放（忽略减少动态偏好） |
| `rate` | `0.5` 或 `1` |
| `loop` | `0` 关循环并在 41.5 s 停住；`1` 开循环 |
| `preset` | 打开即进入手动定格预设：`park city highway accel regen low charge warn` |
| `freeze` | `1` 把闪烁/呼吸按亮相位定格（自动时间线也可用） |
| `bare` | `1` 隐藏所有页面外壳，仅显示 2048×768 画布；配合 2048×768 视口可整幅截屏 |

示例（在 [index.html](index.html) 地址后追加）：`?paused=1&scene=regen&t=32.5`、`?paused=1&scene=charge&t=38.1&day=1&theme=full_clear`、`?paused=1&scene=accel&t=21.2&view=grid`。

## 离线测试

需要 Node.js（仓库内已有版本要求同项目）：

```powershell
node demo/tests/run-tests.js
```

测试覆盖模拟器的归一化、手动/时间线复位、八预设、章节连续性、并行状态隔离、各通道阈值与绘制统计（Canvas mock）。浏览器实测证据（Edge 159、日期、场景矩阵/交互/布局报告、PNG 与 WebM 导出件）另存库外归档，不随 demo 提交。

## 文件

- `index.html` / `style.css` / `fonts.css`：页面与本地字体（Barlow Condensed、Noto Sans SC，均附 OFL 许可）。
- `core.js`：四款主题文档内嵌与静态 Canvas 绘制、模拟地图。
- `fx.js`：五条动效通道（弧/射线/回收雨/充电蓄能池）的 Canvas 渲染与纯参数 `analyze`。
- `sim.js`：虚构车辆状态、8 章时间线、手动归一化与预设。
- `app.js`：播放时钟、交互同步、URL 参数、PNG/WebM 导出。
- `tests/run-tests.js`：Node 离线自测。

## 已知限制

- 导出的 WebM 是浏览器 `MediaRecorder` 直接生成的流式文件，在所测 Edge 159 中能从头播放到结束（2048×768，实际约 5.8 s），但容器未写总时长，`video.duration` 报告 `Infinity`，无法按秒任意拖动定位；如需剪辑转码，请用常规转码工具重新封装。
- 实时录制的画面节奏取决于渲染性能与前台状态；后台标签页或明显低于 30 fps 的机器可能出现帧间隔变大，导出内容仍为该章节从起点到终点的模拟时间线。
- 四款主题的仪表底图、字体排版、色彩取自 Theme Studio 静态渲染的近似，非原 Android View 树复刻；不保证与车机实显逐像素一致。
