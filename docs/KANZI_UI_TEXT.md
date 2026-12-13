# Kanzi UI 文案映射（301 条）

> 来源：`c11carcontrol.apk` 的 `assets/d_carcontrol.kzb`（Kanzi 二进制资源）
> 完整 JSON：[KANZI_UI_TEXT.json](KANZI_UI_TEXT.json)

---

## 一、★ 方向盘自定义按键（4 种可绑定功能）

`WHEEL` 服务的 `4115 CUSTOMBUTTON` 事件，配合这 4 个属性名，可推断自定义键支持：

| 属性名 | 中文 | 说明 |
|---|---|---|
| `topCustomWindow` | **四门车窗升降** | 自定义键功能 1 |
| `topCustomRearMirror` | **后视镜折叠/展开** | 自定义键功能 2 |
| `topCustomSeat` | **副驾座椅前后调节** | 自定义键功能 3 |
| `topCustomLight` | **灯语** | 自定义键功能 4 |

推测：方向盘自定义键会循环切换这 4 个功能。

---

## 二、车窗/门锁

| 属性名 | 中文 |
|---|---|
| `winClose` | 关窗 |
| `winRain` | 雨天自动关天窗 |
| `winWLock` | 锁车时车窗 |
| `inhibitWindows` | 车窗禁用 |
| `sunRoof` | 天窗 |
| `lockCar` | 上锁 |
| `autoLock` | 自动锁 |
| `dontLock` | 不锁 |
| `swLock` | 整车解锁/上锁 |
| `lockingFeedback` | 锁车反馈 |
| `Child lock left` | 童锁-左 |
| `Child lock right` | 童锁-右 |
| `liftGate` | 后备箱 |
| `liftgateHeight` | 后备箱开启高度 |
| `chargeunlock` | 解锁慢充插头 |
| `plugUnlock` | 解锁插头 |

---

## 三、座椅

| 属性名 | 中文 |
|---|---|
| `seatMassage` | 座椅按摩 |
| `driverMassage` | 主驾按摩 |
| `coDriMassage` | 副驾按摩 |
| `seatHeater` | 座椅加热 |
| `heatNvent` | 加热通风 |
| `heatAuto` | 自动加热 |
| `ventAuto` | 自动通风 |
| `seatTitle` | 座椅 |

---

## 四、灯光

| 属性名 | 中文 |
|---|---|
| `headLamp` | 大灯 |
| `headLampHeightSetting` | 大灯高度调节 |
| `followMeHomeDelay` | 伴我回家延时 |
| `readLight` | 阅读灯 |
| `frontReadingLamp` | 前排阅读灯 |
| `lightAdjust` | 氛围灯调节 |
| `lightCol` | 氛围灯颜色 |
| `lightFaceT` | 灯语 |
| `flashing` | 闪烁 |
| `flashingAndWhistle` | 闪烁+鸣笛 |

### 氛围灯模式
```
bolang   = 波浪      diexing = 蝶形     danpai = 单排
maichong = 脉冲      maobu   = 猫步     lingpao = 领跑
```

---

## 五、后视镜/雨刮

| 属性名 | 中文 |
|---|---|
| `rearviewMirror` | 后视镜 |
| `rearMirrorSet` | 后视镜设置 |
| `swRearMirror` | 后视镜调节 |
| `rearMirrorAuto` | 倒车自动下翻 |
| `keyAutoFold` | 钥匙锁车自动折叠 |
| `lockTips` | 钥匙上锁时自动折叠,解锁时自动展开 |
| `frontWiperMaint` | 前雨刮维护 |
| `rearWiperMaint` | 后雨刮维护 |

---

## 六、驾驶模式

| 属性名 | 中文 |
|---|---|
| `comfort` | 舒适 |
| `comfortTips` | 加速平稳，制动能量回收弱，转向模式舒适 |
| `extreme` | 极致 |
| `extremeTips01` | 加速澎湃，制动能量回收强，转向模式运动 |
| `customDriving` | 自定义驾驶模式 |
| `drivingMode` | 驾驶模式 |
| `eRecovery` | 能量回收 |
| `energyMode` | 能源模式 |
| `eleFirst` | 纯电优先 |
| `fuelFirst` | 燃油优先 |
| `hevMode` | 油电混合 |
| `creepingMode` | 蠕行模式 |
| `experienceMode` | 体验模式 |
| `experienceModeTips` | 此模式开启，可静态体验车辆，但无法行驶 |
| `courtesyMode` | 迎宾模式 |

### 强度档位
```
jiaoruo = 较弱    biaozhun = 标准    jiqing = 激情    jizhi = 极致
```

---

## 七、充电

| 属性名 | 中文 |
|---|---|
| `charge` | 车辆充电 |
| `chargestart` | 开始充电 |
| `chargePause` | 暂停充电 |
| `chargedone` | 充电完毕 |
| `chargingv2` | 正在充电中… |
| `connected` | 已连接（快充）|
| `connectslow` | 已连接（慢充）|
| `discharge` | 对外放电 |
| `dischargeto` | 对外放电至： |
| `discharging` | 正在放电中… |
| `discunable` | 电量低于20% 不能对外放电 |
| `discunable_hev` | 续航低于50km无法对外放电 |
| `chargeComplete` | Charging complete |

---

## 八、★ ADAS 功能（含大量说明文案）

| 属性名 | 中文 |
|---|---|
| `NAP` | **辅助导航驾驶(NAP Beta)** |
| `NAPmode` | 变道模式 |
| `NAPconfirm` | 变道确认 |
| `NAPslow` | 轻柔 |
| `NAPmid` | 适中 |
| `NAPhigh` | 极速 |
| `ACC` | 自适应巡航（ACC） |
| `ADAStips` | 自适应巡航（ACC）是一项舒适性的辅助驾驶功能... |
| `AEB` | 自动紧急制动 |
| `AEBtips` | 紧急制动辅助系统通过监测前方目标的距离和相对速度... |
| `LKA` | 车道居中辅助 |
| `LKAtips` | 系统通过前视双目摄像头识别车道分界线... |
| `ALC` | 自动变道 |
| `ALCtips` | 在车道居中辅助功能激活状态下，车速在65-130km/h之间... |
| `BSD` | 盲区监测 |
| `BSDtips` | 对两侧的盲区进行不间断探测... |
| `RCTA` | 倒车车侧预警 |
| `RCW` | 后碰撞预警 |
| `DOW` | 开门预警 |
| `LDW` | 车道偏离预警 |
| `TSR` | 交通标志识别 |
| `SDIS` | 窄路辅助 |
| `HDC` | 陡坡缓降 |
| `ESP` | 电子稳定 |
| `FCW` | 前碰撞预警 |
| `PedestriansAlert` | 行人警示音 |

---

## 九、其他

| 属性名 | 中文 |
|---|---|
| `autohold` | 自动驻车 |
| `autoholdWhenParking` | 驻车防溜 |
| `faceStart` | 人脸识别启动车辆 |
| `bluetoothKey` | 蓝牙钥匙 |
| `keySelfBtn` | 遥控钥匙自定义键 |
| `carPower` | 车辆电源 |
| `Voltage` | 电压 |
| `current` | 电流 |
| `oneTouchACON` | 一键空调 |
| `heaterOff` | A-OFF |
| `PanoramicView` | 360° 环视 |
| `fatigueDriving` | 疲劳驾驶 |
| `pretensioner` | 预紧式安全带 |

---

## 十、用途

### 给车友的价值

1. **理解信号含义**：2534 个 CAN 信号是英文名（`BCM_BACKDOORSTS`），
   配合这份中文文案，能推断出实际功能（后备箱状态）。

2. **方向盘自定义键**：知道 `4115 CUSTOMBUTTON` 支持哪 4 种功能。

3. **ADAS 功能清单**：完整的中文说明，可直接用于做车控 UI。

### 局限

- 这 301 条是 **UI 显示文案**，不完全等于信号名
- 属性名（如 `winClose`）是 Kanzi 内部绑定名，需要通过代码逻辑确认对应哪个 eventId
- 但**已经能建立很强的对应关系**（如 `seatMassage` ↔ `SCU_*MASSAGE*`）

---

## 十一、后续可做

1. **提取更多 kzb**：`d_quickcar.kzb`（33MB）有 34 条中文，是快捷卡片
2. **英文文案**：`res-text:///` 后面的英文串（如 `Both sides`、`Liftgate`）
   可作为信号名的直接线索
3. **建立映射表**：把 UI 属性名 ↔ CAN 信号名做自动匹配
