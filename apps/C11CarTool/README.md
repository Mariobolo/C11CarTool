# C11 CarTool · 参考客户端（0.4.0-ref1）

> 2026-12-18 完全重构版：**C11Privilege 的官方参考客户端 / 底座能力演示工作台**。  
> 旧版 C11CarTool（含本地 DF/ADB/Shizuku、多通道车控、DVR/媒体/辅助等旧代码）已停止维护并从工作树移除；旧实现快照保存在本地 Git 标签 `backup-before-base-rewrite-20261218`（及更早的提交/发布标签）作历史参考，不再作为可发布代码。

## 定位

这个应用不再自己申请/使用任何系统级权限，也不再内嵌任何提权或车控实现；它**只通过 C11Privilege 的 HTTP API 与 ActiveLink** 工作，向车友演示“一个第三方/第一方客户端如何接入底座”。

- 当前版本：`com.c11.cartool`，`versionName=0.4.0-ref1` / `versionCode=62`，minSdk 28 / targetSdk 28；
- 仅申请普通权限：`INTERNET`、`ACCESS_NETWORK_STATE`；
- 权限清单刻意保持最小：**没有** root、DF、ADB、Shizuku、通知监听、悬浮窗、无障碍、存储权限；
- 默认只读演示，不提供任何车控写操作/危险按钮。

## 已实现功能（参考实现）

1. **底座连接与 token 状态**：`/api/info`，显示 pid/port/linkFeedPort、今日 token 已获取状态（不显示明文）、endpoints 检测；token 由 `com.c11.base.BaseClient` 自动获取与缓存，401 自动刷新。
2. **动态状态**：
   - `/api/state?source=live`：ActiveLink 常驻事件流内存快照（不触发 pump）；
   - `/api/state`：完整字段新鲜时走实时快路径；daemon 活跃但休眠缺字段时返回部分快照 + Settings 兜底；daemon 未运行时回退底座原采样。
3. **Settings.Global 22 项只读**：`/api/state?source=settings`。
4. **ACL 观察列表与事件源状态**：`/api/acl/list`、`/api/link/feed?op=status`（只读展示；ACL 管理写操作不放在本页）。
5. **ActiveLink 实时监视**：`com.c11.linkclient.ActiveLinkClient` 自动注册/续租/重连，订阅 `signal.*`（边沿事件）与 `telemetry.vehicle`（2Hz 持续量），注册 `onTurn` callback 演示反向调用；界面实时显示 hello/event/telemetry/invoke/lease 消息。首次注册会触发底座后台自动启动 `leap_link`（约 20s，不阻塞）；仅展示信号，不发送车控。

## 不再包含 / 已迁移到底座

- 旧版空调/车窗/童锁/后备箱/车门锁/灯光/哨兵、扫码测控、诊断日志、方控接管、媒体卡、手势/悬浮球、3D/自定义仪表、DVR/环视录像、辅助授权页等 → 不在本重构版内。
- 上述能力的正确归属：
  - 通用/只读数据、SOME/IP、方控映射、录像生命周期、更新、ActiveLink → 底座已有接口；
  - 车辆控制固定 API（空调/车窗/锁/灯/哨兵等）→ 后续在底座按白名单/风险分级/回读校验逐项提供，再由参考客户端调用；
  - DVR/媒体能力 → C11Dvr / C11Media（各自独立演进）。
- 因此本版不是旧功能的降级替代，而是“官方参考客户端/工作台”的第一步；旧功能如需使用请联系作者/使用备份标签中的旧版本（不保证与当前底座兼容）。

## 目录结构

```text
apps/C11CarTool/
├── app/
│   ├── build.gradle               # 精简 Android Gradle（无第三方依赖）
│   └── src/main/
│       ├── AndroidManifest.xml    # 仅 INTERNET/ACCESS_NETWORK_STATE
│       ├── java/com/c11/cartool/MainActivity.java  # 工作台 UI 与只读演示
│       ├── java/com/c11/base/BaseClient.java       # 与 shared/C11Privilege 同步
│       ├── java/com/c11/linkclient/ActiveLinkClient.java # 与 shared 同步
│       └── res/values/strings.xml
├── build.gradle / settings.gradle / gradle.properties / gradlew
└── README.md
```

## 构建

环境：JDK 17、Gradle 7.6.4（AGP 7.4.2）、Android SDK Platform 28、Build-Tools 30.0.3。

```bash
cd apps/C11CarTool
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
gradle assembleDebug --offline
# 产物：app/build/outputs/apk/debug/app-debug.apk（约 45 KB）
```
`gradle.properties` 已含 `android.overridePathCheck=true`（中文路径构建）；`local.properties` 不入库，克隆后自行生成 SDK 路径。

## 使用

1. 确保车机已安装并启动 **C11Privilege**（`com.c11.privilege`，HTTP 8092）；
2. `adb install -r app/build/outputs/apk/debug/app-debug.apk`；
3. 打开「C11 CarTool · 参考客户端」，点击「刷新全部（只读）」查看底座状态、动态状态、Settings 22、ACL 列表/feed 状态；
4. 点击「开始 ActiveLink 监视」：应用会注册并订阅事件/遥测（首次会后台拉起 `leap_link`，约 20s），界面显示实时消息；「停止监视」注销/断开；
5. 本页所有操作仅读取底座数据/事件，不发送车辆控制；如底座版本较老（例如 exp.5），ACL/linkFeed 接口可能不存在，界面会如实显示 null/未支持。

## 与文档/示例的关系

- 应用说明：[docs/C11CarTool.md](../../docs/C11CarTool.md)（重构方向、使用、历史沿革）；
- 底座文档：[docs/C11Privilege.md](../../docs/C11Privilege.md)、[docs/reference/ACL.md](../../docs/reference/ACL.md)、[docs/reference/ACTIVELINK_V1.md](../../docs/reference/ACTIVELINK_V1.md)；
- 最小示例：[shared/C11CarTool/CarToolBaseExample.java](../../shared/C11CarTool/CarToolBaseExample.java)；
- 客户端依赖源：[shared/C11Privilege/BaseClient.java](../../shared/C11Privilege/BaseClient.java)、[shared/C11Privilege/ActiveLinkClient.java](../../shared/C11Privilege/ActiveLinkClient.java)。

> 说明：本重构版为离线构建验证（APK 45,299 B，SHA-256 `C7A2DC3BBF8B672C181451F2BC21AF0CCD13C75FE901D590D970E8BF82847942`）；尚未在车机上验证 UI/网络交互，后续上机验证后再正式发布。
