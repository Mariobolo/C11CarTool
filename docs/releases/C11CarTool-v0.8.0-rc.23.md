# C11CarTool v0.8.0-rc.23（已装车测试）

- 大小：3122799 B
- SHA-256：60457fce6399c94bb3efa2e929656be6ef60d1a64c1dc3b2cb2a5a776701e341
- 默认主题 default.cpdash.json 新增故障/状态灯层（仅 default；full/clear 后续同步）：
  - 故障组 ault_group：可见条件改为 ehicle.faultCount > 0；红/琥珀“!”圆灯（ault_glow 随 uiPulseOn 呼吸）+ 文字“请检查车辆 · N 项”；
  - 新增 status_lamps 组（左下角 y≈700）：充电中（绿，extCharging）、能量回收（绿，extCharging==false && powerValue<-1）、刹车灯（红，brakeLampText=='开'）；
  - AEB/LKA 等无可靠源，不做假灯；转向仍为左右边缘琥珀闪烁。
- 同时包含 rc.22 的“纯仪表模式”（不发 1004/1005，仅测试用）；默认仍 1005 稳定 fallback；1004 模式实车视觉无效仅留调试。
- 已装车（rc.23 / vc90），1005 默认主题投屏成功（overlay=4）；灯为条件显示，驻车无故障/无充电回收刹车时不亮。
