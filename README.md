# C11Suite —— 零跑 C11 车机多应用套件

> **建立**：2026-12-11 · **文档版本**：v1.0
> **保密**：本工作区含保密线内容（`C11Privilege`），禁止外泄；公开线仅 `C11CarTool`

---

## ★ 从这里开始

| 你想了解 | 看这里 |
|---|---|
| **规范（必须遵守）** | [`docs/README.md`](docs/README.md) ← **动手前必读** |
| 架构与职责边界 | [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) |
| 权限底座规范 | [`docs/SPEC-PRIVILEGE.md`](docs/SPEC-PRIVILEGE.md) |
| 接口协议 | [`docs/PROTOCOL.md`](docs/PROTOCOL.md) |
| 开发流程 | [`docs/WORKFLOW.md`](docs/WORKFLOW.md) |
| **任务清单与优先级** | [`docs/BACKLOG.md`](docs/BACKLOG.md) |
| 变更提案 | [`docs/PROPOSALS/`](docs/PROPOSALS/README.md) |

**★ 强制规则**：写代码前先读对应规范。偏离规范必须先写提案。

---

## 四应用概览

| 应用 | 包名 | 职责 | APK | 保密 |
|---|---|---|---|---|
| **C11CarTool** | `com.c11.cartool` | 仪表盘/车控/3D车模/诊断/Web中控 | 5,296 KB | 公开线 |
| **C11Privilege** | `com.c11.privilege` | ★ **权限底座**（四通道模型，端口 8092）| 2,151 KB | ★私有 |
| **C11Dvr** | `com.c11.dvr` | 录像/哨兵/BEV 环视/第三人称视角 | 206 KB | 私有 |
| **C11Media** | `com.c11.media` | 方控/媒体/通知监听（基于方控增强改造）| 8 KB | 私有 |

**职责边界、依赖规则见** [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)。

---

## 为什么拆分

原单体 `C11CarTool` 膨胀到：WebServer 71KB / Sh 37KB / AdbClient 32KB，
权限代码与功能代码混在同一进程。

**后果**：权限部分崩溃 → 整个主 App 全挂（2026-12-11 上午 App 反复消失即征兆）。

**拆分后**：权限与功能物理隔离，各应用可独立部署、独立崩溃、独立演进。

---

## 当前进度

### ✅ 已完成

| 项 | 说明 |
|---|---|
| 四应用独立部署 | 包名互不冲突，全部可装 |
| 权限桥三服务 | `system_log` / `carinfo` / `light` 全部可调用 |
| IpSec 前提 | SPI / UDP socket / ESP transform 全成功 |
| **页缓存写** | crash_dump64 + libleaplogcat.so 三处 patch 成功 |
| **hook armed** | shellcode 注入点已就位 |
| 熔断机制 | 5 层防御，7 场景离线验证通过 |
| dfx 编译 | 纯静态，修掉 SIGSEGV |
| 无锁 shellcode | 去掉 `/dev/c11binder` 阻塞（待上机验证）|
| ADB 四根因 | 最后一个（SHA1 ASN.1 头）待验证 |

### ⏳ 下一步（见 BACKLOG）

| 优先级 | 任务 |
|---|---|
| **P0-3** | 打通通道3（BridgeServer）← 唯一阻塞项 |
| **P0-4** | 上机验证无锁版 shellcode |
| **P0-1** | 权限底座去 ADB 依赖 |
| **P0-2** | 实现 `/api/exec` |
| P1-1 | C11Media 重建 |
| P1-2 | C11Dvr 对接 |

---

## 快速命令

```bash
# 应用启动
adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity

# 底座健康检查
curl "http://127.0.0.1:8092/api/info?t=c11debug"

# 熔断状态（上机前必查）
curl "http://127.0.0.1:8092/api/fuse?t=c11debug"

# 启动 root 环境
curl "http://127.0.0.1:8092/api/logserver?t=c11debug&op=open"
```

完整 API 见 [`docs/PROTOCOL.md`](docs/PROTOCOL.md)。

---

## 构建

```powershell
$env:JAVA_HOME = "D:\Stu\Android\tools\jdk17\jdk-17.0.20.1+1"
$gradle = "C:\Users\Mario\.gradle\wrapper\dists\gradle-7.6.4-bin\eq47ircvekz8t0m2yd28ebfsh\gradle-7.6.4\bin\gradle.bat"
& $gradle -p apps\C11Privilege assembleDebug
```

**注意**：
- 用默认 daemon（`--no-daemon` 会触发 JVM 崩溃）
- C11CarTool 需 `NO_NATIVE=1` + 预编译 .so
- shellinstall 不解压 `lib/arm64-v8a/`，native 库走 assets 方案

详见 [`docs/WORKFLOW.md`](docs/WORKFLOW.md) 第八节。

---

## 目录结构

```
C11Suite/
├── README.md              ← 你在这里
├── docs/                  ★ 规范文档（动手前必读）
│   ├── README.md
│   ├── ARCHITECTURE.md
│   ├── SPEC-PRIVILEGE.md
│   ├── PROTOCOL.md
│   ├── WORKFLOW.md
│   ├── BACKLOG.md
│   └── PROPOSALS/
├── apps/
│   ├── C11CarTool/
│   ├── C11Privilege/
│   ├── C11Dvr/
│   └── C11Media/
├── _archive/              原工程备份（不动）
├── shared/                共享资源
└── tools/                 构建脚本
```

---

## 保密线

| 内容 | 位置 | 规则 |
|---|---|---|
| 规范文档 | `docs/` | 可公开（不含实现细节）|
| 主工具 | `apps/C11CarTool/` | 公开线 |
| **权限底座** | `apps/C11Privilege/` | ★ **禁止外传** |
| 调研报告 | `_SECRET_C11_PRIVATE/reports/` | ★ **禁止外传** |

面向车友的接口不得暴露：sepolicy 规则、leapmotor 桥、DF、页缓存参数。

---

## 文档关系

```
C11Suite/docs/                  ← 规范（必须遵守）
C11Suite/README.md              ← 导航（本文件）
C11Suite/apps/*/README.md       ← 各应用说明
_SECRET_C11_PRIVATE/reports/    ← 历史记录（保密，非规范）
```

**★ 区分**：`docs/` 是**规则**，`reports/` 是**记录**。不要拿报告当规范用。
