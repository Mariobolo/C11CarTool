# SOME/IP 信号字典（C11）

> 来源：车机系统应用反编译提取，共 **2534 个 CAN 信号**，44 个模块。
> 完整 JSON：[CAN_SIGNALS.json](CAN_SIGNALS.json)

---

## 服务配置（8 个）

> ★ 权威来源：MultiMedia `SomeIpSubManager`（原厂媒体总控，比零听更全）

| 服务 | serviceId | instanceId | groupId | 说明 |
|---|---|---|---|---|
| **CAN 总线** | 36931 | 36932 | 17424 | 车辆全部信号 + 媒体键 |
| **WHEEL 方向盘** | 4353 | 20737 | 18176 | 音量/音乐键/静音 |
| **VOICE 语音** | 36899 | 36900 | 36870 | 语音事件 |
| **MQTT 业务** | 4209 | 20593 | 16497 | 喜马拉雅/音乐同步 |
| **ICU 仪表** | 4161 | 20545 | 17920 | 仪表盘 |
| **FACE 人脸** | 4354 | 20738 | 18178 | DMS/摄像头 |
| **MEDIA_PUB** | 36865 | 36866 | 36867 | 媒体信息发布 |
| GPS | (挂在 CAN) | — | — | 定位数据 |

### ★★★ 方向盘媒体键（最常用）

| eventId | 含义 | 所属服务 |
|---|---|---|
| **45102** | **上一曲** | CAN (36931) |
| **45103** | **下一曲** | CAN (36931) |
| **45108** | **暂停** | CAN (36931) |
| **1110** | **档位** | CAN (36931) |
| **21400** | 屏幕不显示 | CAN (36931) |

### WHEEL 服务事件

| eventId | 含义 |
|---|---|
| **4105** | 音量滚轮 |
| **4112** | 音乐按键 |
| **4114** | 语音键（零听侧）|
| **4118** | 静音 |
| **4129** | 静音（精简版）|

### 其他服务事件

| 服务 | eventId | 含义 |
|---|---|---|
| VOICE | 91200 | 语音事件 |
| MQTT | 711 | 喜马拉雅 token |
| MQTT | 713 | App 音乐同步 |
| MQTT | 723 | 流量告警 |
| ICU | 301 | 仪表主事件 |
| ICU | 12310 | 电池低压 |
| MEDIA_PUB | 37889 / 37890 | 媒体信息 / 给App |
| MEDIA_PUB | 38145 | 专辑封面 |
| MEDIA_PUB | 38401 | 音量 |
| CAN | 501 | GPS 数据 |

---

## 模块清单（44 个，共 2534 信号）

| 模块 | 数量 | 说明 |
|---|---|---|
| BCM | 361 | 车身控制（门窗/灯/锁）|
| CAN2 | 225 | 第二路 CAN（BCM 镜像）|
| VCU | 216 | 整车控制器（档位/加速/充电）|
| BMS | 208 | 电池管理（电压/温度/SOC）|
| Adas | 192 | 辅助驾驶 |
| BBCM | 157 | 蓝牙/车身 |
| ADAS | 153 | 辅助驾驶（大写）|
| GW | 119 | 网关 |
| IVI | 106 | 车机交互 |
| ESCI | 105 | 座椅/电控 |
| SCU | 84 | 座椅控制 |
| RMCU | 77 | 后电机控制 |
| HVAC | 60 | 空调 |
| AdasMcu | 48 | ADAS MCU |
| LLED/RLED | 42+42 | 左/右灯 |
| MRS | 32 | 后视镜 |
| PTC | 32 | 加热器 |
| FCT | 31 | 前摄像头 |
| FMCU | 22 | 前电机控制 |
| APS | 20 | 自动泊车 |
| OBC | 19 | 车载充电 |
| EPS | 18 | 转向 |
| ICU | 16 | 仪表 |
| TPMS | 16 | 胎压 |
| ... | ... | 共 44 个模块 |

---

## 核心信号（车友常用）

### 车辆状态

| 信号名 | eventId | 说明 |
|---|---|---|
| `VCU_GEARLEVELPOSSTS` | 查 JSON | **档位** |
| `VCU_ACCMODE` | 1203 | 巡航模式 |
| `VCU_ACCSTATES` | 1208 | 巡航状态 |
| `CAN2_BCM_KEYPOSITION_ON2_MODE` | 查 JSON | 钥匙位置 |

### 门窗/车身

| 信号名 | eventId | 说明 |
|---|---|---|
| `BCM_DRIVERDOORSTS` | 查 JSON | 主驾门状态 |
| `BCM_PASSENGERDOORSTS` | 查 JSON | 副驾门状态 |
| `BCM_BACKDOORSTS` | 9127 | 后备箱 |
| `CAN2_BCM_FLWIN_POS` | 查 JSON | 左前窗位置 |
| `CAN2_BCM_FRWIN_POS` | 查 JSON | 右前窗位置 |
| `CAN2_BCM_RLWIN_POS` | 查 JSON | 左后窗位置 |
| `CAN2_BCM_RRWIN_POS` | 查 JSON | 右后窗位置 |
| `CAN2_BCM_LCHILDRENLOCKSTS` | 查 JSON | 左童锁 |
| `CAN2_BCM_RCHILDRENLOCKSTS` | 查 JSON | 右童锁 |

### 灯光

| 信号名 | eventId | 说明 |
|---|---|---|
| `CAN2_BCM_FLHEADLAMPSTS` | 查 JSON | 左前大灯 |
| `CAN2_BCM_FRHEADLAMPSTS` | 查 JSON | 右前大灯 |
| `BCM_LOWBEAMCTRL` | 查 JSON | 近光 |
| `BCM_REARFOGCTRL` | 查 JSON | 后雾灯 |
| `BCM_POSITIONLIGHTSCTRL` | 查 JSON | 位置灯 |

### 空调

| 信号名 | eventId | 说明 |
|---|---|---|
| `HVAC_ACWORKSTS` | 28103 | 空调工作状态 |
| `HVAC_MODESTS` | 查 JSON | 模式 |
| `HVAC_CYCLESTATUS` | 查 JSON | 循环状态 |
| `HVAC_INSIDETEMP` | 查 JSON | 车内温度 |
| `HVAC_OUTSIDETEMP` | 查 JSON | 车外温度 |
| `HVAC_FRONTDEFROSTSTS` | 查 JSON | 前除霜 |
| `HVAC_REARDEFROSTSTS` | 查 JSON | 后除霜 |
| `HVAC_FLFANGEARDISPLAY` | 查 JSON | 风量 |

### 座椅

| 信号名 | eventId | 说明 |
|---|---|---|
| `SCU_FLSEATHORPERCENT` | 查 JSON | 左前座椅水平 |
| `SCU_FLSEATBASEFRONTPERCENT` | 查 JSON | 左前座椅前部 |
| `SCU_FLSEATBASEBACKPERCENT` | 查 JSON | 左前座椅后部 |
| `SCU_FLHEATSTATUS` | 查 JSON | 左前加热 |
| `SCU_FLHEATVENTSTATUS` | 查 JSON | 左前通风 |
| `SCU_FRHEATSTATUS` | 查 JSON | 右前加热 |

### 方向盘

| 事件 | eventId | 说明 |
|---|---|---|
| 语音键 | 4114 | 语音唤醒 |
| 音量滚轮 | 4105 | 音量调节 |
| `RCP_VolumeAdjSW` | 查 JSON | 音量调节开关 |

---

## 座位记忆/后视镜

| 信号名 | 说明 |
|---|---|
| `CAN2_BCM_SRPOSITION_PER` | 座椅位置百分比 |
| `CAN2_BCM_SSMOVEMENT` | 座椅移动 |
| `CAN2_BCM_LMIRRHEATSTATUS` | 左后视镜加热 |
| `CAN2_BCM_MIRRHEATSW` | 后视镜加热开关 |
| `CAN2_BCM_STEERINGWHEELHEATINGSTS` | 方向盘加热 |

---

## 其他

| 信号名 | 说明 |
|---|---|
| `CAN2_BCM_SCREENNOTDISPLAY` | 屏幕不显示 |
| `CAN2_BCM_RestModeSts` | 休息模式 |
| `HVAC_SmartClearSts` | 智能除雾 |
| `HVAC_ECOMSTS` | ECO 模式 |
| `HVAC_ANIONWORKSTS` | 负离子 |
| `HVAC_PTCHEATINGREQ` | PTC 加热请求 |
| `IVI_HVACSynTemp` | 同步温度 |

---

## 如何查具体 eventId

```bash
# 查 JSON 文件
python -c "import json; d=json.load(open('CAN_SIGNALS.json')); print(d['modules']['BCM']['BCM_BACKDOORSTS'])"
```

或者直接看 `CAN_SIGNALS.json`，按模块名索引。

---

## 订阅/发布方式

### 订阅（读取）

```bash
# 底座 API（实验性）
curl -s '.../api/someip?collect=8'
```

### 发布（写入）

```bash
# 通用发布：service + event + value 全自定义
curl -s '.../api/someip?service=36931&event=<eventId>&value=1'
```

---

## 注意

1. **2534 个信号是完整字典**，但并非全部都在 CAN 总线上实时广播。
   实际订阅时建议先小批量测试，确认哪些信号有数据。

2. **信号值格式**：大部分是 ASCII 数字串（如 `"1"`、`"25"`），
   少数是二进制。可用 `raw=1` 参数看原始数据。

3. **写操作风险**：发布 SOME/IP 事件可控制车辆功能，
   ⚠️ 请勿在行驶中测试，避免影响行车安全。
