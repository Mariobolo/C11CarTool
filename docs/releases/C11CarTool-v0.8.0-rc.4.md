# C11CarTool v0.8.0-rc.4 · 发布候选（能源页展示 34 项实车只读遥测）

<!-- c11-release {"schema":1,"module":"cartool","versionName":"0.8.0-rc.4","versionCode":71,"rc":4} -->

> 配套底座 rc.11：在能源·充电页展示行驶识别新增的 11 个只读字段；7 页示例框架/主题/仪表盘能力与 rc.3 一致。

## 资产与校验
| 资产 | 大小 | SHA-256 |
|---|---:|---|
| `C11CarTool-v0.8.0-rc.4.apk` | 3,077,004 B | `c514f16dc20aedc49df840a7e6fbaef7c2bec8420d1e33dbbe9baf5d747853c0` |
| `SHA256SUMS.txt` | 93 B | `f3ccfe6800d3c842a96b14738c28c2e9a06a4a52065b57e6120a861561bec17a` |
- v71 / `0.8.0-rc.4`；tag `c11cartool-v0.8.0-rc.4`。

## 变更
- `ENERGY_FIELDS` 由 23 项扩为 **34 项**：新增油门踏板位置（原始）、总里程、车外温度、车内温度、胎压轮位（轮播原始 0..3）、单轮胎压（原始，量级kPa）、单轮胎温（原始，量级°C）、PTC 出口温度（原始）、刹车灯控制（原始 0/1）、AEB 模式（原始）、LKA 模式（原始）。
- 页面/信号中心说明文案同步 34 项；全部只读，Raw 后缀保留未完全标定语义，不参与任何控制。
- 保留 rc.3 的全部 7 页、实时面板、默认主题、1004/1005 按钮与 display2 投屏逻辑（未改动）。

## 实车验证
- 车机安装 rc.4 后能源页实际显示“34 项全部展示”；滚到底部 11 行新字段均渲染。
- 实测值：throttlePositionRaw 0→1.572→…→0 实时变化；tirePositionRaw 0..3 轮播；tirePressureKpaRaw 220/228；tireTempCRaw 11/12；ptcOutletTempRaw 30；brakeLampCtrlRaw 0/1；adasAebModeRaw 6（短暂 5）。
- 慢变事件重启后尚未重新广播时显示 `—`，事件到达即填充；遥测帧中已包含新字段，右栏事件流可见。
- 未完成：1004/1005 让位→display2 投屏→0 恢复实车视觉验证；氛围灯 16/24 色板实测。
