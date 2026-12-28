# C11Suite

面向 **2023 款零跑 C11 车机**（`msmnile_gvmq` / Android 9 / API 28）的车机应用套件：一个权限/整车总线底座，加上三款独立应用。

> 当前处于**开发与稳定化阶段**，尚不是正式稳定发布。现阶段优先推进 **C11Privilege（底座）与 C11CarTool 的稳定版工作**；C11Dvr、C11Media 暂停开发，等待后续源码/目标整合。最新候选：**底座 `0.10.1/vc31`、CarTool `0.10.4/vc103`**（按负责人决定暂沿用 debug 证书，作为公测预发布稳定候选；正式签名在公测与审计后切换）。底座已 clean 离线构建、归档并装车：修复 pubinit 日志截断与 PID 归因，并把持久脱敏审计、只读健康门禁与证据投影接入 native2 运行时；CarTool 实车空调写入/恢复、仪表 1005 投屏/停止恢复均已通过，并新增主题 ID 纵深/同名覆盖确认/元数据缓存、超深 group 拒绝及图片严格解码与像素采样上限。CarTool 0.10.2 已删除私有 BaseClient/ActiveLinkClient 副本，改为直接从 `shared/C11Privilege` 权威源编译；0.10.3 把主题原子导入保存抽为纯 Java 核心并用真实临时目录验证同名不覆盖/确认覆盖/失败清理；0.10.4 为共享 BaseClient 增加 localhost HTTP 行为回归并已装车，复验共享客户端后的仪表 1005 投屏/恢复、空调 ON/OFF 回读恢复通过，恶意12000×12000灰度PNG主题主屏预览无OOM/崩溃且PSS受控。两者仍是稳定候选，不是最终稳定版。

## 文档入口

仓库对外只保留四份文档，方便车友使用与审计：

| 文档 | 内容 |
|---|---|
| [应用说明](docs/APPS.md) | 四个应用分别做什么、目标设计、当前边界与暂停状态 |
| [简明历程](CHANGELOG.md) | 项目从拆分、重构到近期真机验证的关键里程碑 |
| [应用更新](docs/UPDATES.md) | 各应用当前版本、最近更新内容与下载/验证状态 |
| 本页 | 快速了解项目与运行测试 |

架构、规划、协议细节、内部审查与历史发布明细属于内部研发资料，**不随公开仓库维护**；本地留存于维护者私有目录，不参与版本控制。

## 应用一览

| 应用 | 包名 | 定位 | 当前公开状态 |
|---|---|---|---|
| **C11Privilege** | `com.c11.privilege` | 权限/执行通道与整车总线接口底座，提供本机 HTTP API 与 ActiveLink | **`0.10.1 / 31`**：debug 签名公测稳定候选；修复 pubinit 日志截断与 PID 归因，接入持久脱敏审计/只读健康门禁/证据投影；停车场约31分钟前台观察通过；完整矩阵、独立对端证据适配器与正式签名待后续 |
| **C11CarTool** | `com.c11.cartool` | 底座官方参考客户端 / 完整能力演示工作台（**非只读设计**） | **`0.10.4 / 103`**：debug 签名公测稳定候选；已装车PID28248。含写操作结构化回执、投屏/恢复确认与持久化对账；空调与仪表 1005 投屏/恢复共享客户端后实车复验通过；主题加固、共享 BaseClient/ActiveLinkClient 权威源、原子导入真实文件系统测试、正常重启重连烟雾；大像素PNG主题真实主屏预览无OOM/崩溃、PSS受控；共享 BaseClient localhost HTTP行为38项 |
| **C11Dvr** | `com.c11.dvr` | 多路行车记录、哨兵与环视 | `0.1.0-rc.15 / 16`：离线 QA 构建，**暂停**，等待整合车友提供的成型源码后再推进 |
| **C11Media** | `com.c11.media` | 替代原厂方向盘媒体控制的软件（多级、多方案自动切换） | `1.0.0 / 1`：开发版，**暂停**，后续按新目标规范推进 |

## C11CarTool 说明

CarTool 是展示底座完整能力的**完全体参考客户端**，并非只读查看器。设计演示范围包括车辆数据、状态与事件、主题仪表，以及车控、灯光、方控、仪表让位/全屏 overlay 等交互；其中写入类能力应在驻车、授权与明确确认下使用。当前工作重点是让这些能力稳定、可靠、可回退，而不是删除演示功能。

## 快速验证

纯 JVM 离线回归不需要 Android SDK、网络或车辆：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tests\offline\run.ps1
```

当前包含 **35 组**：17 组旧基线（含共享 BaseClient token 边界 14 项、共享 API 表面与 localhost HTTP 行为 38 项）、13 组受管发布自测（3197 项，含 pubinit 293 项与运行时治理 63 项）、2 组 DVR 组件自测（40 项）、3 组 CarTool 纯 JVM 自测（主题表达式加固 20 项 + 主题资源/ID/原子导入加固 114 项 + 写操作回执分级 31 项 = 165 项）。均为离线/合成输入验证，不等同于真机验收。

Android 应用使用 JDK 17、Android SDK 28、Gradle 7.6.4 离线构建。CarTool 示例：

```powershell
$env:NO_NATIVE = '1'
cd apps\C11CarTool
java -classpath gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain clean assembleDebug --offline --console=plain
```

## 使用边界

- 仅用于合法授权车辆与驻车/台架研究；不要在驾驶中操作车控或仪表。
- 当前产物为开发/候选签名，不代表最终发布质量；真机测试可能涉及底座权限通道，请先审阅应用说明与更新记录。
- 未经授权的功能变更、系统修改或数据上传不在本项目默认能力内。

许可证与声明见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。
