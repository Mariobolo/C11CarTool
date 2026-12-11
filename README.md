# C11Suite —— 零跑 C11 车机多应用套件 · 完整规划

> **建立日期**：2026-12-11
> **状态**：架构拆分实施中
> **保密**：本工作区含保密线内容（`C11Privilege`），禁止外泄；公开线仅 `C11CarTool`

---

## 一、为什么要拆分（架构决策依据）

原单体 `C11CarTool` 已膨胀到：
- WebServer 71KB / Sh 37KB / AdbClient 32KB / WorkbenchTest 32KB
- `rec/` 16 类 + `dashboard/` 24 类 + `vehicle/` 13 类
- 权限代码（LeapmotorBridge/SystemSdkBridge）与功能代码混在同一进程

**问题**：权限部分崩溃 → 整个主 App 全挂（2026-12-11 上午 v0.3.53~55 App 反复消失就是征兆）；生命周期不同、风险不隔离。

**这是回归项目最初设计**：报告 114 里权限底座本来就是多个独立 APK（`C11Silent_savebuf_binder` / `passive` / `loopguard_v2` / `DFRootC11`）。

---

## 二、四应用架构

| 应用 | 包名 | 内容 | 基础状态 | 保密 |
|---|---|---|---|---|
| **C11CarTool** | `com.c11.cartool` | 仪表盘/车控/3D车模/诊断/Web中控 | ✅ 源码已入工作区（214文件，7包完整）；与原工程一致，native 编译在原环境已验证 | 公开线 |
| **C11Privilege** | `com.c11.privilege` | ★ **独立授权底座（HTTP 8092）**：logserver / leap-bridge / df-probe | ✅ **已独立部署运行**（APK 173KB）| ★私有 |
| **C11Dvr** | `com.c11.dvr` | 录像/哨兵/BEV/行车第三人称视角 | ✅ rec/16类 + avm/4类 已复制；待接口对接后编译 | 私有 |
| **C11Media** | `com.c11.media` | 基于方控增强 APK 改造（去 Shizuku，用我们底座）| ✅ 骨架+README；源码待搬迁（见 apps/C11Media/README.md）| 私有 |

## 编译状态（2026-12-11 基础阶段完成）

| 应用 | 编译结果 | APK 大小 |
|---|---|---|
| C11CarTool | ✅ SUCCESS | 5,288 KB |
| C11Privilege | ✅ SUCCESS | 78 KB |
| C11Dvr | ✅ SUCCESS | 206 KB |
| C11Media | ✅ SUCCESS | 8 KB |

编译方式：`NO_NATIVE=1 gradle assembleDebug`
（本机 cmake.exe 有 `0xC0000135` DLL 缺失的环境问题，基础阶段用原工程
预编译的 `libqccamjni.so` 放入 jniLibs 绕过；完善阶段修复环境后恢复 native 构建）

> **2026-12-11 已全部部署到车机**：四个应用独立安装成功（包名互不冲突）。
> 主应用功能验证：权限桥 + DF 前提全部可用。

> **基础阶段定义**：目录 + Gradle + 源码 + **可编译 APK** 全部就绪。
> 后期逐个完善时再处理跨应用接口、包名统一、功能实现。

**诊断不独立**：与主控硬耦合（DiagnosticMode 直接调 VehicleController/Sh.run），并入 C11CarTool。

---

## 三、当前权限底座状态（攻关重点）

### 已验证（2026-12-11 上机实证）
- ✅ `system_sdk_service` code 6→5 → 启动 uid=0 的 `leapmotor` 域进程
- ✅ sepolicy 三条规则铁证：
  ```
  (allow leapmotor_28_0     leapmotor_service_28_0 (service_manager (add)))
  (allow untrusted_app_28_0 leapmotor_service_28_0 (service_manager (find)))
  (allow untrusted_app_28_0 leapmotor_28_0       (binder (call transfer)))
  ```
- ✅ Binder 通路实测：`IllegalArgumentException`（非 SecurityException）→ 权限已开
- ✅ `leapmotor` 域地图：14 进程 7 个 root（`someip_route`/`lp_around`/`lp_mesh`/`lp_habGw` 等）

### ★ 2026-12-11 下午上机：权限桥已完全打通
- ✅ **三个 leapmotor 域服务全部可调用**：
  - `system_log_service` / `com.leapmotor.logCtrl.ILogCtrlSDK`
    code=3 = syncLog()（无参），实测 `transact ok=true` 可重复
  - `leap_carinfo_service` / `com.leapmotor.carinfo.ILeapCarinfo`
    code=1（返回32字节）/ code=2（返回8字节）
  - `leap_light_service` / ★ `com.leapmotor.light.ILeapLight`（本次逆向）
    code=1 = setRgb(16, int[16])，实测返回 112 成功
- ✅ **IpSecService 13 个事务码全部可调**（无 SecurityException）

### ★★★ DF 页缓存写三大前提全部验证成功
- ✅ `spiOk`        SPI 分配成功（IpSecManager.allocateSecurityParameterIndex）
- ✅ `socketOk`     UDP 封装 socket 成功（port 必须 1~65535，不能用 0）
- ✅ `transformOk`  AES-CBC + HMAC-SHA256 ESP Transform 建立成功

**推翻旧结论**：DF 分两阶段，阶段1（页缓存写）**不需要 KO**！
之前报告247"缺 4.14 KO 即死路"是错的。

### 唯一剩余工作
ESP 包构造 + splice 到目标文件页缓存（纯工程实现）
- 参考源码：`c11_root_forensics\poc\DFRoot_src\exp.c`
- IV = AES_ECB_DEC(key, 当前内容) ⊕ 目标内容
- payload：复用 `C11Silent_savebuf_binder.apk` 内的

### 车友公开接口边界
- **可公开**：能力查询（VIN/车型）、只读信号/诊断、30秒自研被动底座
- **禁止公开**：sepolicy 三规则、leapmotor Binder 桥、DF/GhostLock、页缓存注入参数
- 用调用方 UID 白名单区分内部/公开接口

---

## 四、应用间通信

- **功能间**：HTTP（各应用固定端口：主 8082 / Dvr 8090 / Media 8091 / **Privilege 8092**）
- **权限**：Binder（sepolicy 已开通道）
- **状态同步**：本地广播

### ★★★ 2026-12-11 架构落地实证

**C11Privilege 已作为独立应用运行**（进程 u0_a175，PID 26604，端口 8092）：

| API（`http://127.0.0.1:8092`，均需 `&t=c11debug`） | 实测结果 |
|---|---|
| `/api/info` | ✅ `{"app":"C11Privilege","pid":26604,"port":8092}` |
| `/api/logserver?op=open` | ✅ `svc:running`（启动 uid0 leap_logcat）|
| `/api/leap-bridge` | ✅ 列出 4 个 leapmotor 服务 |
| `/api/leap-bridge&sync=system_log_service` | ✅ `transact ok=true replySize=4` |
| `/api/df-probe` | ✅ **spiOk/socketOk/transformOk 全 true** |

⇒ ★ 权限底座与功能应用【完全解耦】：
   - 权限崩溃不影响 C11CarTool
   - 功能应用通过 HTTP 调用，不再内嵌权限代码

---

## 五、实施顺序（渐进式，保留原件）

1. **搭建工作区** ✅ 本目录
2. **备份原工程** → `_archive/`（复制，不移动）
3. **C11Privilege 骨架** → 复制权限代码，独立工程
4. **权限桥攻坚** → 路径 A/B
5. **C11Media** → 基于 `fangkong_ref/decomp/` 改造，去 Shizuku
6. **C11Dvr** → 复制 rec/+avm/，加第三人称视角
7. **主 App 精简** → 移除已拆走部分

**原则**：复制而非移动，原 `projects/C11CarTool` 保持不动，防止丢失和未来复用。

---

## 六、关键事实（设备基线）

- SA8155P `msmnile_gvmq`，Android 9/API 28，kernel 4.14.156-perf，SELinux Enforcing
- CPU **4 核**（`possible: 0-3`），futex hashsize = 1024
- IP 会变：历史 `10.44.139.14`，2026-12-11 为 `10.138.131.14`（连不上先扫网段 5555）
- 相机取帧：4 路 25FPS，1920×1300 UYVY，左0/右3/后1/前2
- 已放弃：GhostLock（15 碰撞 0 重复=噪声）、KernelSnitch
- ★ DF：页缓存写路线【已打通】（不需要KO），仅剩 ESP 包构造工程实现

---

## 七、文档索引

- 保密线报告：`D:\Stu\Android\_SECRET_C11_PRIVATE\INDEX.md`（172 份）
- 单一真相源：`_SECRET_C11_PRIVATE\CONTEXT.md`
- 架构决策：报告 254（拆分决策）、255（用户反馈修订）
- 权限桥：报告 246（code6→5）、250（sepolicy 铁证）、251（Binder 验证）

---

## 八、保密红线

1. 不写 `/system`、`/vendor`、`/persist`、`/dev/block`、`/boot`、QNX 分区
2. 不改 init 脚本、**绝不写开机自启**（防循环重启）
3. SELinux 保持 Enforcing（除最终 root 后的显式 permissive 目标）
4. `_SECRET_C11_PRIVATE` 与 `C11Privilege` 禁止外泄
5. 公开项目不得含第三方名/包名
