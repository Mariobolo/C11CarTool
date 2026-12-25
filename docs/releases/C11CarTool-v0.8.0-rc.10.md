# C11CarTool v0.8.0-rc.10（档位映射补全；待停车安装）

在 rc.9（TRANSLUCENT 透明窗口/自动1005/实时切换主题）基础上：
- **档位映射补全**：DashboardData.gearText 实车逐档标定（2026-12-24 晚 gear_probe 记录）：**gear raw 1=R、2=N、3=D**；raw 1 在 N↔D 之间及 D→1 出现（用户确认 R）；telemetry.gear 在 19:14:53 有约 5 秒滞后（raw1110 已 D=3 而 telemetry 仍 1），最终 19:14:54 一致，因此以 raw 1110 更实时。
- **P 不绑定 gear raw**：用户补充 N 与 P 可同时亮、D/R 静止不踩油门 P 仍在、踩油门 P 才消失 → P 为独立驻车/自动驻车指示；信号表暂未找到可靠 EPB/AVH 状态源（仅有 11112 AVH 故障灯、14202 APS 泊车状态），暂不伪造 P。
- **资产**：C11CarTool-v0.8.0-rc.10.apk **3287463 B** / SHA-256 $h；SUMS $hs；stage RC_20261223\C11CarTool_v0.8.0-rc.10\。
- 状态：离线构建完成；**行驶中未安装到车**，等停车后安装并继续 rc.9 的留空透视自测（screencap -d 2）/主题实时切换/百度飞屏动态定位。CarTool 车机当前仍 rc.9/v76。
