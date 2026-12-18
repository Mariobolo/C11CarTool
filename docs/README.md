# C11Suite 规范与设计文档

> **这是项目的唯一权威规范来源。所有代码实现必须符合本目录的文档。**
> 建立：2026-12-11 · 版本：v1.0

---

## ★ 强制规则（Rule 0）

**动手写代码之前，必须先读对应规范。**

| 你要做的事 | 必读文档 |
|---|---|
| 新增/修改应用 | `ARCHITECTURE.md` |
| 改权限相关功能 | `SPEC-PRIVILEGE.md` |
| 加/改 API 接口 | `PROTOCOL.md` |
| 提交代码 | `WORKFLOW.md` |
| 排任务优先级 | `BACKLOG.md` |

**发现文档有问题或需要优化 → 不改代码，先提 `PROPOSALS/` 提案，讨论后更新文档，再改代码。**

---

## 文档清单

| 文档 | 用途 | 状态 |
|---|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | 四应用架构、职责边界、通信模型 | ✅ |
| [SPEC-PRIVILEGE.md](SPEC-PRIVILEGE.md) | 权限底座规范（四通道模型、能力分级） | ✅ |
| [PROTOCOL.md](PROTOCOL.md) | 接口协议（HTTP API、Binder、错误码） | ✅ |
| [WORKFLOW.md](WORKFLOW.md) | 开发流程、版本管理、测试要求 | ✅ |
| [BACKLOG.md](BACKLOG.md) | 任务清单、优先级、依赖关系 | ✅ |
| [CAPABILITY_PROFILE_v1.2.0.md](CAPABILITY_PROFILE_v1.2.0.md) | 能力档案：能做到什么 / 做不到什么 / 怎么用 | ✅ |
| [IMPLEMENTATION_PRINCIPLES.md](IMPLEMENTATION_PRINCIPLES.md) | 实现原理：DF 页缓存写、秒级触发、SOME/IP | ✅ |
| [BASE_CAPABILITIES.md](BASE_CAPABILITIES.md) | 底座已有能力速查 | ✅ |
| [BUILD_ENVIRONMENT.md](BUILD_ENVIRONMENT.md) | ★ 编译环境、原生资产清单/校验、签名与构建步骤（2026-12-17） | ✅ |
| [BASE_USAGE_EXAMPLES.md](BASE_USAGE_EXAMPLES.md) | ★ 底座使用举例：Settings 22 项、动态状态、SOME/IP、车控/ADB 现状（2026-12-17） | ✅ |
| [ACTIVELINK_V1.md](ACTIVELINK_V1.md) | ★ C11 ActiveLink v1 主动接口标准：注册/续租/SSE 推送/遥测/反向调用/租约管理 + 最小客户端示例（2026-12-18） | ✅ 离线实现，待上机联调 |
| [SOMEIP_SIGNALS.md](SOMEIP_SIGNALS.md) | SOME/IP 服务与信号表 | ✅ |
| [SOMEIP_SIGNALS_351.csv](SOMEIP_SIGNALS_351.csv) / [SOMEIP_SIGNALS_351.json](SOMEIP_SIGNALS_351.json) | 车友 351 条 SOME/IP 信号释义（载荷/值域/换算/分类/样本） | ✅ |
| [SOMEIP_DATA_FORMAT.md](SOMEIP_DATA_FORMAT.md) | SOME/IP 数据格式 | ✅ |
| [MASK_1004_1005_SEMANTICS.md](MASK_1004_1005_SEMANTICS.md) | 1004/1005 让位/撤遮罩的反汇编级语义 | ✅ |
| [CARTTOOL_BASE_MIGRATION_PLAN.md](CARTTOOL_BASE_MIGRATION_PLAN.md) | ★ C11CarTool 走底座改造方案（给执行模型的任务书，2026-12-16） | ✅ |
| [ROADMAP_20261216.md](ROADMAP_20261216.md) | ★ 综合推进路线：零拷贝分级与收益、DVR/底座/CarTool 里程碑（2026-12-16） | ✅ |
| PROPOSALS/ | 变更提案目录（尚未创建；需要时在 docs/ 下新建） | ⬜ |

---

## 与其他文档的关系

```
C11Suite/docs/              ← 本目录：权威规范（可公开）
C11Suite/README.md          ← 项目导航
C11Suite/apps/*/README.md   ← 各应用自身说明
```

> 历史调研报告、原工程备份等内部资料不随仓库发布（仅本地保留）。

**关键区分**：
- `docs/` 是 **规范**：必须遵守的规则
- 内部报告是 **记录**：做过什么、发现了什么（供追溯，不强制约束）

---

## 文档维护规则

1. **规范先行**：新功能先写规范，再写代码
2. **单一真相**：同一规则只在一处定义，其他文档引用
3. **变更留痕**：改规范必须记录在文档末尾的「变更历史」
4. **提案机制**：偏离规范的实现，必须先走 `PROPOSALS/`
