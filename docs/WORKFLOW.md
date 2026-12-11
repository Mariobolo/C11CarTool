# C11Suite 开发流程规范

> 版本 v1.0 · 2026-12-11
> **本文定义开发、变更、测试、发布的流程。动手前必读。**

---

## 一、核心工作循环

```
┌─────────────────────────────────────────────────────────────┐
│  1. 读规范（docs/）                                          │
│  2. 查 BACKLOG 确认任务与优先级                               │
│  3. 若偏离规范 → 写 PROPOSAL，讨论确认，先改文档再改代码       │
│  4. 实现                                                     │
│  5. 自测（编译 + 离线验证 + 风险评估）                        │
│  6. 更新 BACKLOG 状态                                         │
│  7. 提交（commit message 规范见第五节）                       │
│  8. 上机验证（如需）→ 记录结果到 reports/                     │
└─────────────────────────────────────────────────────────────┘
```

---

## 二、变更管控（★ 最重要）

### 2.1 什么情况需要提案

| 情况 | 需要提案？ |
|---|---|
| 修改 `ARCHITECTURE.md` 定义的架构 | ✅ 必须 |
| 修改 `SPEC-PRIVILEGE.md` 的通道/能力边界 | ✅ 必须 |
| 新增/删除应用 | ✅ 必须 |
| 新增 API 接口 | ⚠️ 建议（简单接口可直接加，但需更新 PROTOCOL.md）|
| 修 bug | ❌ 不需要 |
| 优化性能 | ❌ 不需要（除非影响架构）|

### 2.2 提案流程

```
1. 在 docs/PROPOSALS/ 创建 YYYYMMDD-简述.md（模板见该目录）
2. 内容必须包含：
   · 现状问题（为什么现有规范不够）
   · 提议方案
   · 影响范围（哪些应用/文档/任务受影响）
   · 风险评估
   · 是否可回退
3. 与用户讨论确认
4. 确认后：先更新 docs/ 下的规范文档 → 再改代码
5. 提案文档保留，标记「已采纳」或「已否决」
```

### 2.3 ★ 铁律

**不得先改代码再补文档。** 发现规范与实现冲突时：
- 实现错了 → 改实现
- 规范错了 → 走提案，改规范，再改实现

---

## 三、任务管理

### 3.1 BACKLOG 结构

任务按优先级分：
- **P0**：阻塞性，不做就没法继续
- **P1**：核心功能
- **P2**：重要但不紧急
- **P3**：优化/长期

每个任务必须有：
- 编号（如 `P0-1`）
- 标题
- 状态（待做/进行中/完成/阻塞）
- 依赖（若有）
- 验收标准

### 3.2 任务状态流转

```
待做 → 进行中 → 完成
  ↓
阻塞（需说明阻塞原因）
```

**每次会话结束前必须更新 BACKLOG 状态。**

---

## 四、测试要求

### 4.1 离线测试（必须）

| 类型 | 要求 |
|---|---|
| **编译** | 必须通过，无 error |
| **静态检查** | 关键逻辑需写离线验证脚本（如熔断 7 场景）|
| **逻辑验证** | 涉及状态机的（熔断/认证/录制）必须模拟异常路径 |

### 4.2 上机测试（条件允许时）

**前置检查（★ 强制）**：
```bash
# 1. 查熔断状态
curl "http://127.0.0.1:8092/api/fuse?t=c11debug"    # 需 canRun=true

# 2. 确认车机健康
adb shell getprop sys.boot_completed    # 需 1
adb shell cat /proc/uptime

# 3. 确认 SELinux 状态
adb shell getenforce                    # 需 Enforcing
```

**测试后必须检查**：
```bash
adb shell getprop sys.boot_completed     # 仍为 1？
adb shell getenforce                     # 仍 Enforcing？
adb shell dmesg | grep -E 'oops|panic'   # 无内核崩溃？
```

### 4.3 风险评估（写代码前必须做）

每个功能实现前，先明确回答：

| 问题 | 说明 |
|---|---|
| 最坏情况是什么？ | 如：车机崩溃、失联、需要重启 |
| 有恢复手段吗？ | 如：重启恢复、卸载应用 |
| 违反哪条红线？ | 见第一节「红线清单」|
| 需要用户确认吗？ | 高风险操作必须人工确认 |

---

## 五、提交规范

### 5.1 Commit message 格式

```
<type>: <简述>

<可选：详细说明>
```

**type**：
| type | 用途 |
|---|---|
| `feat` | 新功能 |
| `fix` | 修 bug |
| `docs` | 文档 |
| `refactor` | 重构 |
| `test` | 测试 |
| `chore` | 杂项 |

**示例**：
```
fix: v0.5.2 ADB签名补SHA1 ASN.1头（采用tananaev/adblib标准实现）
feat: C11Privilege 加 /api/exec 通用命令执行
docs: 建立 docs/ 规范体系 v1.0
```

### 5.2 提交前检查

- [ ] 编译通过
- [ ] 相关文档已更新
- [ ] BACKLOG 状态已更新
- [ ] 无硬编码的临时代码
- [ ] 无调试日志残留（或明确标注为诊断用）

---

## 六、红线清单（★ 违反即违规）

### 6.1 系统安全

```
❌ 禁止写 /system /vendor /persist /dev/block /boot
❌ 禁止修改 init 脚本 / init.rc
❌ 禁止在开机自启中执行 DF 页缓存写/提权（允许方控/哨兵等应用层功能自启）
❌ 禁止把 SELinux 改成 Permissive（除明确讨论的最终目标）
❌ 禁止主动重启/关机/恢复出厂
```

### 6.2 操作安全

```
❌ 禁止在未确认车已停放时执行 DF 页缓存写
❌ 禁止实现"失败就重试"的循环逻辑
✅ 自启必须实现循环重启检测（3分钟内连续3次开机→跳过）+ 用户开关
```

### 6.3 保密

```
❌ C11Privilege 及其文档禁止外传
❌ _SECRET_C11_PRIVATE 目录禁止外传
❌ 面向车友的接口不得暴露：sepolicy 规则、leapmotor 桥、DF、页缓存参数
```

### 6.4 工程

```
❌ 禁止先改代码后补文档
❌ 禁止删除原有工程（projects/ 下的，只复制不移动）
❌ 禁止在功能应用里写权限代码
```

---

## 七、目录规范

### 7.1 代码放哪

| 内容 | 位置 |
|---|---|
| 应用源码 | `C11Suite/apps/<AppName>/` |
| 规范文档 | `C11Suite/docs/` |
| 变更提案 | `C11Suite/docs/PROPOSALS/` |
| 构建脚本 | `C11Suite/tools/` |
| 原工程备份 | `C11Suite/_archive/` |
| **调研报告** | `_SECRET_C11_PRIVATE/reports/`（保密，非规范）|
| 会话上下文 | `_SECRET_C11_PRIVATE/CONTEXT.md` |

### 7.2 ★ 规范 vs 记录

```
docs/      = 必须遵守的规则（可公开）
reports/   = 做过什么的记录（保密，供追溯）
```

**不要把报告内容直接当规范用。** 报告是历史的，规范是当前的。

---

## 八、构建规范

### 8.1 环境

```powershell
$env:JAVA_HOME = "D:\Stu\Android\tools\jdk17\jdk-17.0.20.1+1"
$gradle = "C:\Users\Mario\.gradle\wrapper\dists\gradle-7.6.4-bin\eq47ircvekz8t0m2yd28ebfsh\gradle-7.6.4\bin\gradle.bat"
& $gradle -p <app目录> assembleDebug
```

**注意**：
- 用默认 daemon 模式（`--no-daemon` 会触发 JVM 崩溃）
- C11CarTool 需要 `NO_NATIVE=1` + 预编译 .so

### 8.2 部署

```bash
adb push app-debug.apk /data/local/tmp/x.apk
adb shell "cd /data/local/tmp && CLASSPATH=/data/local/tmp/shellinstall.dex app_process /system/bin /data/local/tmp/x.apk <包名>"
```

**注意**：shellinstall 不解压 `lib/arm64-v8a/`，native 库须走 assets 方案。

---

## 九、变更历史

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-12-11 | v1.0 | 初版：工作循环、变更管控、测试要求、提交规范、红线清单 |
