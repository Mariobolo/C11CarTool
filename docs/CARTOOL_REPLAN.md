# C11CarTool 重新规划与底座对接路线

> 版本：v1.0 草案
> 日期：2026-12-13
> 目标：把车控应用从"自己搞权限"改成"统一走底座"，并按新的 SOME/IP 能力重新设计功能

---

## 一、现状问题

### 1.1 权限路径混乱

C11CarTool（`com.c11.cartool`，5.3MB，100 个 Java 文件）当前：

```
❌ 内嵌 Sh.java（全套 ADB 客户端 + 通道管理）
❌ 内嵌 AdbClient.java（30KB）
❌ 自己连接 127.0.0.1:5555
❌ 权限代码与业务代码混在一起
```

**这违反了底座架构原则**（功能应用不内嵌权限代码）。

### 1.2 与 C11Dvr 重复

```
C11CarTool: Sh.java 33KB + AdbClient.java 33KB
C11Dvr:     Sh.java 37KB + AdbClient.java 32KB
```

**两套几乎一样的权限代码，各改各的，容易不同步。**

### 1.3 未用上 SOME/IP 能力

现在底座已经有：
- 12 个服务 / 47 个事件
- 2534 个 CAN 信号
- 通用发布（UDP）
- 采样 + 常驻订阅

**C11CarTool 一个都没用。**

---

## 二、目标架构

```
┌──────────────────────────────────────────────────────┐
│  C11Privilege（权限底座，唯一有权限的）               │
│    :8092 HTTP                                          │
│    ├─ /api/info      状态                             │
│    ├─ /api/vehicle   车辆信息（15 方法）               │
│    ├─ /api/someip    发布 / 采样 / 常驻               │
│    ├─ /api/exec      命令执行                         │
│    └─ /api/grant     能力授权                         │
└───────────────┬──────────────────────────────────────┘
                │ 全部走这个
    ┌───────────┼───────────┬───────────┐
    ↓           ↓           ↓           ↓
┌────────┐ ┌────────┐ ┌────────┐ ┌────────┐
│CarTool │ │  Dvr   │ │ Media  │ │ 其他   │
│车控UI  │ │ 录像   │ │ 媒体   │ │        │
└────────┘ └────────┘ └────────┘ └────────┘
   全部只做 UI + 业务逻辑，不碰权限
```

### 原则

1. **权限只有一份** —— 全在底座
2. **应用只做 UI + 业务** —— 通过 HTTP 调能力
3. **失败可降级** —— 底座不可用时给出明确提示，不崩溃
4. **能力可发现** —— 先 `/api/info` 查有什么，再决定怎么用

---

## 三、C11CarTool 功能重新规划

### 3.1 保留（核心价值）

| 模块 | 说明 | 底座依赖 |
|---|---|---|
| **车辆信息** | VIN / 车型 / 位置 | `/api/vehicle` |
| **仪表盘** | 车速 / 档位 / 续航 / 电量 | `/api/someip` 订阅 |
| **车控** | 空调 / 座椅 / 车窗 / 灯光 | `/api/someip` 发布 |
| **诊断** | 日志查看、信号探测 | `/api/someip` + `/api/logserver` |
| **Web 中控** | 局域网页面 | 自身 HTTP（无底座依赖）|

### 3.2 新增（SOME/IP 能力带来）

| 模块 | 能力 | 用到的服务 |
|---|---|---|
| **哨兵模式** | 触发/查询 | REMOTE 738 |
| **遥控泊车** | 触发 | REMOTE 729 |
| **充电管理** | 预约充电、限值 | MMI 16896 / CHARGE |
| **ADAS 状态** | NAP/ACC/LKA 状态 | NAP / ADAS 信号 |
| **人脸管理** | 注册/登录结果 | FACE 4097/4098 |
| **信号监视器** | 实时看 2534 个信号 | `/api/someip?daemon=` |

### 3.3 移除（不该做的）

| 模块 | 原因 |
|---|---|
| 内嵌 Sh/AdbClient | 改用底座 `/api/exec` |
| 自己的提权代码 | 全在底座 |
| 3D 车模（Kanzi） | 太重，5.3MB 里大部分是它 |

**预期 APK 从 5.3MB 降到 ~1.5MB。**

---

## 四、对接底座的代码规范

### 4.1 统一客户端类（每个应用复制一份，~200 行）

```java
package com.c11.xxx.base;

/** 底座客户端 —— 所有应用共用同一份代码。 */
public final class BaseClient {

    private static final String BASE = "http://127.0.0.1:8092";

    /** 底座是否可用（快速探测，200ms 超时） */
    public static boolean available() {
        try {
            String s = get("/api/info", 800);
            return s != null && s.contains("\"success\":true");
        } catch (Throwable t) { return false; }
    }

    /** 车辆信息 */
    public static String vehicle(String method) {
        return get("/api/vehicle?get=" + method, 5000);
    }

    /** SOME/IP 发布 */
    public static String publish(int service, int event, String value, int count) {
        return get("/api/someip?service=" + service + "&event=" + event
                 + "&value=" + urlEnc(value) + "&count=" + count, 8000);
    }

    /** SOME/IP 采样 */
    public static String sample(String mode, int seconds) {
        return get("/api/someip?" + mode + "=" + seconds, (seconds + 30) * 1000L);
    }

    /** 常驻订阅 */
    public static String daemon(String op, String preset) {
        String u = "/api/someip?daemon=" + op;
        if (preset != null) u += "&preset=" + preset;
        return get(u, 90000);
    }

    /** 执行命令 */
    public static String exec(String cmd) {
        return get("/api/exec?cmd=" + urlEnc(cmd), 120000);
    }

    // ── 内部 ──
    private static String get(String path, long timeoutMs) { ... }
}
```

### 4.2 调用规范

| 规则 | 说明 |
|---|---|
| **非 UI 线程** | 所有调用放后台线程（`/api/exec` 可能 25 秒）|
| **超时充足** | 采样：`(seconds+30)*1000`；发布：8 秒；常驻：90 秒 |
| **先探测** | 启动时调 `available()`，不可用则禁用相关入口 |
| **失败友好** | 不抛异常给用户，显示"底座未运行"提示 + 重试按钮 |
| **降级** | 底座不可用时，隐藏/禁用 SOME/IP 相关功能，保留本地功能 |

### 4.3 禁止事项

```
❌ 不要内嵌 Sh.java / AdbClient.java
❌ 不要自己连 127.0.0.1:5555
❌ 不要在 UI 线程调 /api/exec
❌ 不要假设底座一定在运行
```

---

## 五、分阶段实施

### 阶段 1：底座客户端（离线可做，1 天）

- [ ] 写 `BaseClient.java`（统一客户端）
- [ ] 写 `BaseStatus.java`（连接状态管理 + 自动重试）
- [ ] 单元测试（用 mock server 验证解析）

### 阶段 2：CarTool 剥离权限代码（离线可做，2 天）

- [ ] 删除 `Sh.java` / `AdbClient.java`
- [ ] 所有调用改走 `BaseClient`
- [ ] 编译验证
- [ ] APK 体积对比

### 阶段 3：新增 SOME/IP 功能页（离线可做，2 天）

- [ ] 信号监视器（实时看 2534 个信号）
- [ ] 哨兵模式控制页
- [ ] 充电管理页
- [ ] ADAS 状态页
- [ ] 全部基于 `BaseClient`

### 阶段 4：Dvr / Media 同步改造（离线可做，1 天）

- [ ] Dvr 删 Sh/AdbClient，改 BaseClient
- [ ] Media 同上
- [ ] 三应用共用同一份 BaseClient

### 阶段 5：联调（需上机，0.5 天）

- [ ] 底座 + 三应用端到端验证
- [ ] 断连/重连测试
- [ ] 底座未运行时降级验证

---

## 六、风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| **底座被系统杀掉** | 所有应用失效 | 已修：前台服务常驻；应用侧加自动重连 |
| **pump 通道慢** | `/api/exec` 25 秒 | 应用侧不阻塞 UI；显示进度 |
| **SOME/IP 未验证** | 新功能可能不可用 | 标为实验性；先做信号监视器验证 |
| **APK 体积** | 删除 3D 车模后可能影响体验 | 先保留，后续再评估 |

---

## 七、立即可以开始的

**阶段 1 和 2 完全离线可做，不需要上机。**

建议顺序：
1. 先写 `BaseClient`（1 小时）
2. 再剥离 CarTool 权限代码（2 小时）
3. 编译验证 + 体积对比（30 分钟）

做完这三步，CarTool 就符合架构原则了，且**不会影响现有功能**（只是换调用路径）。

---

## 八、附：底座 API 速查

```bash
# 状态
GET /api/info

# 车辆信息（15 方法）
GET /api/vehicle?get=vin|model|location|address|audio|hwaudio|vmoslist|logenable|ktvplaying
GET /api/vehicle?set=location|address&value=xxx
GET /api/vehicle?op=logopen|logclose|ktvopen|ktvclose

# SOME/IP 发布（不需 root）
GET /api/someip?service=<id>&event=<id>&value=<v>&count=<n>[&targets=ip:port]

# SOME/IP 采样
GET /api/someip?media=10          # 媒体键
GET /api/someip?wheel=10          # 方向盘
GET /api/someip?nap|face|remote|icu|gps|voice|collect=<秒>
GET /api/someip?s_svc=&s_inst=&s_group=&s_event=&seconds=   # 通用
GET /api/someip?engine=1|2        # 1=app_process 2=native

# SOME/IP 常驻
GET /api/someip?daemon=start&preset=media
GET /api/someip?daemon=status|stop
GET /api/someip?daemon=snapshot&lines=500
GET /api/someip?daemon=tail&lines=30

# 命令执行
GET /api/exec?cmd=<urlencoded>

# 日志服务
GET /api/logserver?op=open|close

# 授权
GET /api/grant?pkg=<包名>&what=nl,overlay
```
