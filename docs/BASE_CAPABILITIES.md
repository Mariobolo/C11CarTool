# C11Privilege 能力清单（底座 v0.2.0）

> **设计原则：能力全在底座，应用只消费。**
> 底座升级（发现更准的信号、更好的算法），所有应用自动受益，不需重写。

---

## 端点总览（14 个）

| 端点 | 能力 | 谁用 |
|---|---|---|
| `/api/info` | 状态 + 端点清单 | 全部 |
| **`/api/state`** | **★ 车辆动态状态** | 录像（转向弹窗）|
| **`/api/wheel`** | **★ 方控接管** | 方控应用 |
| **`/api/record`** | **★ 录像生命周期** | 录像应用 |
| `/api/vehicle` | 车辆静态信息（15 方法）| 车控 |
| `/api/someip` | SOME/IP 发布/采样/常驻 | 全部 |
| `/api/exec` | 命令执行 | 全部 |
| `/api/logserver` | 日志服务 | 底座内部 |
| `/api/leap-bridge` | 跨域 Binder | 底座内部 |
| `/api/grant` | 能力授权 | 全部 |
| `/api/fuse` | 熔断状态 | 底座内部 |
| `/api/df-probe` `/api/df-run` `/api/adb-tn` | 实验性 | — |

---

## 一、`/api/state` —— 车辆动态状态（v0.2.0 新增）

### 为什么放底座

转向灯状态，录像应用要用来做"转向弹窗"，车控要用来显示状态。
各写一套订阅代码 = 重复；底座统一采一次，大家共用。

### 用法

```bash
# 全部状态
curl -s '.../api/state'

# 只读转向灯（最快）
curl -s '.../api/state?what=turn'

# 只读车速 / 档位 / 方向盘
curl -s '.../api/state?what=speed'
curl -s '.../api/state?what=gear'
curl -s '.../api/state?what=steering'

# 忽略 2 秒缓存强制重采
curl -s '.../api/state?refresh=1'
```

### 返回

```json
{
  "success": true,
  "turn": "left",
  "speed": -1,
  "gear": "1",
  "steeringAngle": 12.5,
  "steeringTorque": 0.3,
  "ts": 1700000000000,
  "raw": {"9106":"1","9107":"0"}
}
```

`turn` 取值：`left` / `right` / `off` / `hazard` / `unknown`

### 信号来源（从 2534 个 CAN 信号筛出）

| 信号 | eventId | 说明 |
|---|---|---|
| `BCM_TURNLEFTSWTSTS` | **9106** | 左转向灯开关状态（最可靠）|
| `BCM_TURNRIGHTSWTSTS` | **9107** | 右转向灯开关状态 |
| `BCM_TURNLEFTCTRL` | 9109 | 左转向灯控制 |
| `BCM_TURNRIGHTCTRL` | 9111 | 右转向灯控制 |
| `ADAS_LKA_STEERINGWHEELANGLE` | 14134 | 方向盘角度 |
| `EPS_STEERINGTORQUE` | 6108 | 转向扭矩 |
| 档位 | 1110 | GEAR |

**注意**：没有找到独立的方向盘角度信号，只有 ADAS LKA 域的。
所以**用转向灯开关判断用户意图更可靠**。

### 缓存策略

- 默认 2 秒缓存（避免每个应用频繁触发采样）
- `?refresh=1` 强制重采
- 采样本身耗时 4 秒（CAN 信号周期）

---

## 二、`/api/wheel` —— 方控接管（v0.2.0 新增）

### 三种接管模式

| 模式 | 行为 | 适用 |
|---|---|---|
| **pass** | 只旁听，不干预原厂 | 监控按键 |
| **forward** | 转发给指定 App | 把方控交给某个 App |
| **custom** | 执行自定义动作 | 完全接管 |

### 12 个按键（WHEEL 服务 4353/20737/18176）

| eventId | 按键 |
|---|---|
| 4105 | 音量滚轮 |
| 4112 | 音乐键 |
| 4114 | 语音键 |
| **4115** | **自定义键** |
| **4116** | **自动泊车** |
| 4118 | 静音 |
| 4119 | 低速提示音 |
| **4120** | **车辆解锁** |
| 4128 | 后视镜 |
| 4129 | 静音(精简) |
| **4130** | **息屏** |
| **4131** | **360环视** |

### 用法

```bash
# 查状态
curl -s '.../api/wheel'

# 模式设置
curl -s '.../api/wheel?mode=pass'
curl -s '.../api/wheel?mode=forward&target=com.c11.media'
curl -s '.../api/wheel?mode=custom'

# 注册按键动作
curl -s '.../api/wheel?key=4112&action=media:playpause'
curl -s '.../api/wheel?key=4131&action=launch:com.leapmotor.cameraaround'
curl -s '.../api/wheel?key=4115&action=publish:36931,45102,1'
curl -s '.../api/wheel?key=4130&action=exec:input%20keyevent%20223'

# 调试：模拟按一次
curl -s '.../api/wheel?test=4112'

# 清除所有映射
curl -s '.../api/wheel?clear=1'
```

### 动作语法

| 语法 | 行为 |
|---|---|
| `launch:com.pkg` | 唤起 App |
| `media:play\|pause\|playpause\|next\|prev\|stop` | 标准媒体键 |
| `publish:service,event,value` | 发 SOME/IP |
| `exec:任意命令` | 执行 shell |

### 关于"拦截原厂"

**需要上机验证**：SOME/IP 是广播，原厂也会收到按键。

三种可行路径：
1. **状态判断**——原厂不该响应时它自己不响应
2. **抢占信号**——发一个信号让原厂忽略
3. **改 Settings**——让原厂走我们的路径

**当前实现**：`custom` 模式下底座会执行动作，但**不保证阻止原厂响应**。
这一层留待上机实测。

---

## 三、`/api/record` —— 录像生命周期（v0.2.0 新增）

### 为什么放底座

录像应用只管"录"，"存不下怎么办"统一由底座管理。
应用换了也不用重写清理逻辑。

### 存储策略

```
水位 < 高水位(默认90%)   → 正常录制
水位 ≥ 高水位             → 删除最早的普通片段，直到降到低水位(80%)
普通片段删完仍不够        → canRecord=false，应用应停止录制
```

### 重要片段

标记后**永不自动删除**，需手动清理。

实现：在同目录创建 `片段名.keep` 文件作为标记，**不改文件名**（避免影响播放）。

### 用法

```bash
# 用量 + 片段列表
curl -s '.../api/record'

# 设置目录
curl -s '.../api/record?dir=/sdcard/C11Dvr'

# 设置水位
curl -s '.../api/record?high=90&low=80'

# 能否继续录（自动清理后判断）
curl -s '.../api/record?canrecord=1'

# 手动清理
curl -s '.../api/record?clean=1'

# 标记重要（永不自动删）
curl -s '.../api/record?mark=20261213_120000.mp4&keep=1'

# 取消标记
curl -s '.../api/record?mark=xxx.mp4&keep=0'

# 删除（force=1 可删重要）
curl -s '.../api/record?del=xxx.mp4&force=1'

# 只列片段
curl -s '.../api/record?clips=50'
```

### 返回

```json
{
  "success": true,
  "dir": "/sdcard/C11Dvr",
  "total": 128000000000,
  "free": 45000000000,
  "usedByUs": 7200000000,
  "percent": 5,
  "highWater": 90,
  "lowWater": 80,
  "clipCount": 48,
  "importantCount": 3,
  "clips": [
    {"name":"20261213_120000.mp4","size":150000000,
     "modified":1700000000000,"important":false}
  ]
}
```

---

## 四、应用如何消费（BaseClient）

所有应用共用 `shared/BaseClient.java`：

```java
// 转向弹窗（录像应用）
String turn = BaseClient.turn();
if (turn.contains("\"turn\":\"left\"")) {
    showLeftCamera();
}

// 方控接管
BaseClient.wheelMode("custom", null);
BaseClient.wheelKey(4112, "media:playpause");
BaseClient.wheelKey(4131, "launch:com.leapmotor.cameraaround");

// 录像存储管理
String r = BaseClient.recordCanContinue();
if (r.contains("\"canRecord\":false")) {
    stopRecording();
}

// 标记重要
BaseClient.recordMark("20261213_120000.mp4", true);
```

**原则**：
- 所有调用放后台线程
- 失败返回 null，应用降级
- 不内嵌任何权限代码

---

## 五、待上机验证

| 能力 | 验证点 |
|---|---|
| `/api/state` | 打转向灯，看 `turn` 是否变 left/right |
| `/api/wheel` | 按键，看能否收到 12 个事件 |
| `/api/wheel` custom | 验证动作执行 + 是否真能阻止原厂 |
| `/api/record` | 验证自动清理、重要标记持久化 |

**转向灯信号（9106/9107）是最有把握的**——它是 BCM 直接上报的开关状态。

---

## 六、底座升级路线

```
v0.2.0（当前）
  ├─ /api/state     转向灯/车速/档位/方向盘
  ├─ /api/wheel     方控 12 键 + 三种模式
  └─ /api/record    存储/清理/标记

v0.3.0（计划）
  ├─ 方控按键事件推送（长轮询/WebSocket，替代轮询）
  ├─ 转向弹窗的直接接口（底座判断+通知应用）
  └─ 录像片段元数据（时长/缩略图）

v0.4.0（计划）
  ├─ 3D HMI 数据源（车辆姿态/速度/转向角）
  └─ 多应用并发订阅（一个订阅源，多消费者）
```

**关键**：应用只依赖 HTTP 接口，底座内部怎么实现、用哪个信号，
应用都不用管。这样升级不会造成应用重写。
