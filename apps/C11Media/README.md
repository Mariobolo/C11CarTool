# C11Media 改造说明（骨架阶段）

## 来源
`C11方控增强-v1.8.apk`（`com.c11.wheelbridge`，676KB，MD5 A6B2D4AC...）
反编译产物：`D:\Stu\Android\02_核心研究\_SECRET_C11_PRIVATE\fangkong_ref\decomp\`

## 核心类（保留）
| 类 | 用途 |
|---|---|
| `NLService` | 通知监听 → 媒体元数据（TITLE/封面/播放器）|
| `MediaOverlay` | 悬浮歌词/媒体信息 |
| `BridgeService` | 方控桥接核心 |
| `PlayerStarter` | 启动播放器 |
| `PlayerList` / `AudioInfo` | 播放器列表 / 音频信息 |
| `AdbClient` / `Shell` | ADB 命令通道（需替换）|

## ★ 去 Shizuku 化（用户明确要求）
- 删除 `Shell.smali` 中 `Shizuku.newProcess(["sh","-c",cmd])`
- 删除 `rikka/shizuku/*`、`moe/shizuku/*` 全部依赖（约40个类）
- 删除 Manifest 权限 `moe.shizuku.manager.permission.API_V23`
- 新建 `Shell` 类，接口不变（`run(ctx,cmd)`），内部走我们的授权底座（Binder/HTTP → Sh.run）

## 它执行的命令（我们 Sh.run 100% 覆盖）
- `pm list packages -U`（查播放器）
- `pm grant <pkg> <perm>`（授权）
- `input keyevent 85/87/88`（播放/暂停/上下曲）

## 后续任务（完善阶段）
1. 复制反编译的核心 smali/源码到本工程
2. 改包名 `com.c11.wheelbridge` → `com.c11.media`
3. 替换 Shell 为授权底座调用
4. 对接 C11Privilege 的 Binder 接口
5. 上机验证：媒体按键 / 播放器扫描 / 悬浮信息

## 当前状态
骨架阶段：目录 + Gradle 已建，源码待搬迁。
