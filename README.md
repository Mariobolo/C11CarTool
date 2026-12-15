# C11Suite — 零跑 C11 车机应用套件

> 2023 款零跑 C11（`msmnile_gvmq` / Android 9 / API 28）
> 版本：v1.2.0 · 2026-12-15

一套面向 C11 车机的**解耦多应用套件**：一个能力底座 + 三个功能应用，各自独立部署、独立崩溃、独立演进。

---

## 目录结构

```
C11Suite/
├── apps/
│   ├── C11CarTool/      主仪表盘 / 车控 / 诊断 / Web 中控（独立子仓库）
│   ├── C11Privilege/    ★ 权限底座（HTTP :8092，唯一持有跨域能力的组件）
│   ├── C11Dvr/          录像 / 哨兵 / 环视
│   └── C11Media/        方控 / 媒体 / 通知监听
├── shared/              共享基础代码
├── docs/                公开文档
├── tools/               公开工具脚本
└── README.md
```

> `_private/`（内部资料）与 `_archive/`（历史备份）已加入 `.gitignore`，只在本地保留，不随仓库发布。

---

## 四应用概览

| 应用 | 包名 | 职责 |
|---|---|---|
| **C11Privilege** | `com.c11.privilege` | 权限底座。唯一持有跨域能力的组件，HTTP 端口 8092，其余应用只调它的 API |
| **C11CarTool** | `com.c11.cartool` | 仪表盘 UI / 车控 / 诊断 / Web 中控 |
| **C11Dvr** | `com.c11.dvr` | 录像 / 哨兵 / 环视 / 第三人称视角 |
| **C11Media** | `com.c11.media` | 方控 / 媒体 / 通知监听 |

**设计原则（强烈建议共创者先读）：**

1. **权限与功能物理隔离** —— 权限代码只出现在 `C11Privilege`，功能应用通过 HTTP 调它。
2. **单一职责** —— 每个应用只做一件事。
3. **可独立部署** —— 任一应用崩溃不影响其他应用。
4. **能力自足** —— 底座的能力来源必须是它自己，不依赖外部条件。

---

## 已实现的能力（v1.2.0）

### C11Privilege（底座）

| 能力 | 接口 |
|---|---|
| 仪表让位 / 撤遮罩 | `/api/someip?native=1&...`（1004 让位 / 1005 撤遮罩）|
| 氛围灯（RGB）| `/api/state?light=255,0,0` |
| 车辆信号（22 项）| `/api/state?source=settings` |
| 系统 SDK（VIN / 车型 / 位置 / 地址等）| `/api/vehicle?get=vin` |
| 命令执行 | `/api/exec?cmd=...` |
| 方控映射 / 录像水位 / 熔断 | `/api/wheel` `/api/record` `/api/fuse` |
| 通用 SOME/IP 发送 | `/api/someip?native=1&app=&service=&instance=&group=&event=&value=` |
| 当日 token | `/api/info` |

`C11Privilege` 的详细协议与调度说明在 `apps/C11Privilege/README.md`。

### C11CarTool

主仪表盘、车控、诊断、Web 中控 —— 详见 `apps/C11CarTool/README.md`。

### C11Dvr / C11Media

详见各自目录下的 README。

---

## 快速开始

### 环境

- JDK 17，Gradle 7.6.4
- Android SDK Platform 28，build-tools
- 构建（示例）：

```bash
cd apps/C11Privilege
gradle assembleDebug        # 或使用 gradlew
```

产物在 `apps/<app>/app/build/outputs/apk/debug/app-debug.apk`。

> Windows 下注意：各子项目有各自的 `local.properties`（含本机 SDK 路径），
> 已在 `.gitignore` 中排除，克隆后请自行生成。

### 安装

普通 ADB 安装：`adb install -r app-debug.apk`。
应用内的接口说明见各应用的 README。

---

## 参与共创 / Contributing

欢迎一起把 C11 车机体验做好，也欢迎提交 bug 报告、改进建议或代码。

- **先看 [CONTRIBUTING.md](CONTRIBUTING.md)**：贡献流程、代码规范、隐私要求。
- **提 issue**：请附日志（脱敏）、设备信息、复现步骤。
- **提 PR**：请基于 `main` 分支，一个小 PR 做一个事。
- **讨论**：可以先在 issue 里聊，再动手。

### 隐私与脱敏（重要）

提交内容**不要包含**：

- 个人身份信息（真实姓名、邮箱、车牌、VIN、设备序列号、GPS 位置）
- 第三方应用名称、包名、签名、反编译内容
- 账号、token、密钥、私有服务器地址、内网 IP
- 从车机抓取的原始日志（请先脱敏）

> 违反以上要求的 PR 会被直接关闭。详细见 CONTRIBUTING.md。

---

## 文档

- [CONTRIBUTING.md](CONTRIBUTING.md) — 贡献指南
- `apps/*/README.md` — 各应用说明
- `docs/` — 公开技术文档

---

## 许可

见 [LICENSE](LICENSE)（如有）。
