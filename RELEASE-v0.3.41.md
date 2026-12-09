# C11CarTool v0.3.41 —— ADB授权修复 + 车控通道收敛 + 断电保护

本版本聚焦三个痛点：**ADB 重复授权**、**车控通道迂回拥堵**、**行车记录断电损坏**。
全部为纯 Java / 反射实现，已通过 91 文件全量编译验证。

---

## 一、★ ADB 重复授权根因修复

现象：车机点"始终允许"后，下次连接仍弹授权框；其他软件无此问题。

**根因**：公钥二进制格式错误。
- 原实现：SSH2 格式，**263 字节**（3字节长度 + 'A' + 大端 modulus + exponent）
- ADB 要求：Android `RSAPublicKey` 结构，**524 字节**
  （words + n0inv + modulus[64]小端 + rr[64]小端 + exponent）

格式错误 → adbd 存进 `adb_keys` 后**下次读取解析失败直接跳过** → 又弹窗 → "始终允许"失效。

**修复**：`AdbClient.buildAdbPublicKey()` 改为标准 524 字节格式（words=64, exponent=65537 已验证）。

**配套优化**：`Sh.autoConnect` 指数退避（9次固定10s → 6次 10/20/40/80s）+ 无障碍就绪等待，减少"白弹"授权框。

> ⚠ 上车验证：必须先在车机"开发者选项"里**撤销 USB 调试授权**清掉旧的错误记录。
> 修复后首次仍需点一次允许，第二次起应免授权。

---

## 二、★ 车控通道收敛（不再迂回）

### 问题
之前车控散落 5 条通道，语音通道（handMessage）有**语音播报副作用**且**高频触发拥堵**。

### 方案（借鉴车友 carvoice 的降级策略）
```
① Settings 直写（ContentResolver）  ← 最优，5-20ms，无 ADB/无播报/无拥堵
② 广播 tocarcontrol                 ← 无 settings 键的灯光/场景
③ SOME/IP 发布                      ← 座椅加热/通风/能量回收
④ 语音语义 handMessage              ← 最后手段，有播报副作用
```

### 落地
- `DirectVehicleControl.java`：ContentResolver 直读写 settings + **回读校验**（3次重试）+ 批量读取
- `VehicleController.putGlobal()` 改为优先走它（**29 个调用点一次改动全部提速**），ADB 失败才回退
- `SomeIpDirectControl.java`：反射封装车机 `VSomeipPubNative`，64 事件常量 +
  **双发机制**（真实值 + "#" 哨兵，车友源码证明必须双发）+ 4 个已确认命令
  （1505座椅加热 / 1506座椅通风 / 1703能量回收 / 1600自动驻车）
- `VoiceEntityCatalog.java`：138 个语音实体名 + 别名归一（童锁→儿童锁等），25 项自测通过

---

## 三、★ 行车记录断电保护（借鉴比亚迪 OverDrive）

同源架构（SA8155P + QNX + AIS/QCarCam），OverDrive 源码完整可参考。

- `SafeMp4Writer.java`：`.mp4.tmp` → rename → `.broken` 隔离 + 孤儿清扫，
  **16 项自测通过**。解决 QNX 拔电时 moov 未写入导致文件损坏。
- `PowerStateWatcher.java`：`camera_acc_sts` 翻转 → `onAccOff` 触发录制收尾，
  **16 项自测通过**（含去抖）。
- `RecordingController`：新增 `feedPowerState()` / `setPowerWatcher()` 接入点。

---

## 四、B13 system_sdk_service 封装

零漏洞权限放大器（untrusted_app 可 find+call，服务在 leapmotor 域能写属性/启停 uid0 进程）。

- `SystemSdkBridge.java`：17 个 transact code 完整封装，含
  code 5/6 启停 leap_logcat（DF 注入"重启即命中 trampoline"的关键）。
- ⚠ 两条铁律：返回值恒 true 不可信（必须 getprop 复核）；code 序 ≠ AIDL 声明序。
- 权限自检页新增"🔍 探测 system_sdk_service"按钮，可直接验证 VIN/whitelist/音频配置。

---

## 五、信号字典补全

`DashboardRepository` 新增 33 个 strCar* 键（40→73），来自离场前只读抓取。

---

## 验证清单（下次上车）

1. ADB：撤销授权 → 连一次点允许 → 重连应免授权
2. 权限页：点"探测 system_sdk_service"，看 VIN/whitelist 能否读出
3. SOME/IP：1505/1506/1703 是否生效；1600 未 addEvent 存疑；双发是否必须
4. 待标定：camera_acc_sts 值域、gear_level 值域、环视四宫格象限

## 技术说明

- 全部新增类均为纯 Java / 反射，无新增编译期依赖
- 91 个 java 文件 javac 全量编译通过
- 涉及 carvoice/OverDrive 的机制均来自本地反编译源码，标注来源见私有报告 177~187
