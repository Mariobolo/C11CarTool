# C11Privilege 编译环境与构建规范

> 更新：2026-12-17。目标：检出公开仓库后可直接编译出包含当前全部核心能力的 `C11Privilege` 调试 APK。
> 适用范围：`C11Suite/apps/C11Privilege`。使用说明见 [docs/C11Privilege.md](../C11Privilege.md)。

---

## 1. 工具链版本（已实测）

| 组件 | 版本/要求 | 说明 |
|---|---|---|
| JDK | **17** | 本地实测 `jdk-17.0.20.1+1` |
| Gradle | **7.6.4** | `apps/C11Privilege/gradle/wrapper/gradle-wrapper.properties` 指定；也可用本机 `gradle 7.6.4` |
| Android Gradle Plugin | 7.4.2 | 根 `build.gradle` 固定 |
| Android SDK Platform | **API 28** (`compileSdk 28` / `targetSdk 28` / `minSdk 28`) | 必须安装 |
| Android Build-Tools | 30.0.3（或兼容 28+ 版本） | `aapt`/`apksigner` 用 |
| NDK / CMake | **不需要** | 普通构建直接用仓库内已编译原生二进制，不调用 NDK；只有维护私有 native 源码时才需要 NDK r27c |
| 环境变量 | `JAVA_HOME`、`ANDROID_HOME`（或 `local.properties` 里 `sdk.dir`）、`NO_NATIVE=1` | `NO_NATIVE=1` 可避免无意义的 native 构建步骤 |
| 网络 | 首次构建需联网下载 Gradle 依赖；依赖缓存后可用 `--offline` | 本项目 `app/build.gradle` 无额外第三方依赖 |

## 2. 原生载荷资产（已随仓库提交，无需额外放置）

为让公开检出可以直接构建完整成品，`apps/C11Privilege/app/src/main/assets/` 下当前必需的原生二进制**已纳入版本管理**（源码不公开，仅分发编译产物）：

| 资产（相对 `app/src/main/assets/`） | 大小 | SHA-256 | 作用 |
|---|---:|---|---|
| `dfx` | 2,238,808 B | `7F8BD4D642557F05435F0591F21A772E35A4450823EC7C40638CF682AF3B6967` | DF 页缓存写 helper；pump/`/api/exec` 命令转发关键载荷 |
| `pubinit` | 49,368 B | `04FC8EAEBBD27165BCEA660FF801A91818F62A6509C16B317DD25939EBA2C68F` | `leap_someip_pub` 原生发布器；`/api/someip?native=1` 用 |
| `someip/vsomeip_sub` | 57,296 B | `2FCCF209A162CDF95436D68D05919E09481C5DFE4E90D102473D62F4D6B4CB56` | **新**vsomeip 本地订阅器；`/api/state` 动态状态用 |
| `someip/c11sub` | 2,390,640 B | `81F0BB7D7B7D12981074E149A223EA867D516E00261212EDEC5C0A731E826D95` | 旧 SOME/IP-SD/UDP 订阅器；仅旧 `/api/someip` 采样路径兼容保留 |
| `someip/leap_link` | 65,048 B | `7C5D0B564BE16875D2B8139F5B14549DD35BB092B8E2D3E2C003F6DCD9A15D87` | vsomeip CAN(36931/36932/17424) + WHEEL(4353/20737/18176，12 键) 常驻只读订阅 + 本地回环事件推送 daemon（`LinkDaemonManager` 启停；自动启停已上机验证 2026-12-18；WHEEL 订阅成功，真实按键事件待标定） |
| `someip/events351.txt` | 2,027 B | `3B30444F56B7EEB24A57F7D4DF5F83C530E642CB9073487CD1F4316073C6F443` | leap_link 订阅事件列表（351 个事件 ID，逗号分隔） |

> **资产来源核对（2026-12-21，维护者离线实测）**：`assets/someip/c11sub` 与维护者归档产物 `c11sub_v6_fix`（2,390,640 B）**SHA-256 逐字节一致**（`81F0BB7D…26D95`）；相对同版本 `c11sub_v6_raw` 仅偏移 `0x188` 一字节不同（`08→40`，即 `PT_TLS` 的 `p_align` 对齐修复，与上条说明吻合）。`assets/someip/vsomeip_sub` 与归档 `leap_f9`（57,296 B）逐字节一致（`2FCCF209…4CB56`）。`assets/someip/leap_link` 与归档 `leap_link`（65,048 B）逐字节一致（`7C5D0B56…A15D87`）。**未核实部分**：归档未保留编译命令行/工具链记录，无法离线重编复现哈希；归档内 `c11sub.c`（23,666 B）的修改时间晚于内置产物对应版本（与 `c11sub_v7_*` 2,390,824 B 同批），即现存源码可能已先行迭代而内置资产仍为 v6 修复版；`leap_f10`（57,464 B）亦为 `vsomeip_sub` 之后的新迭代。

校验（PowerShell）：

```powershell
Get-ChildItem apps/C11Privilege/app/src/main/assets -Recurse -File |
  ForEach-Object { "$($_.FullName.Substring((Get-Location).Path.Length+1))  $((Get-FileHash $_.FullName -Algorithm SHA256).Hash)  $($_.Length)" }
```

### 已废弃并删除
- `assets/bridge.dex`：旧 BridgeServer（通道 3）dex，leapmotor 无法执行 app_process，已从资产和代码中移除；
- `assets/splicehelper`：当前代码无引用，已删除。

以上旧资产对应的代码路径已清理（`DfExecutor` 不再释放 `bridge.dex`）。无需再按旧 README “自行生成/放置 assets”操作。

### 运行时说明
- `assets/someip/vsomeip_sub` 运行时需要 `libc++_shared.so`；底座部署时会建立 `/dev/leaplibs/libc++_shared.so -> /system/lib64/libc++.so`，随后 pump 把二进制部署到 `/dev/vsomeip_sub`。无需在仓库中携带该 .so。
- `/dev/leaplibs`、`/dev/c11sub`、`/dev/vsomeip_sub`、`/sdcard/.c/someip/*` 均为设备运行时产物，不提交 git。
- `vsomeip_sub` 注册的 app 槽位是 `car_main_sub (0x9003)`，需空闲；`dfx` 运行时由底座解压到 app 私有目录执行；`c11sub` 为 TLS 对齐修复版（PT_TLS `p_align=0x40`）。

## 3. 构建步骤

### Windows（PowerShell，实测命令）

```powershell
$repo = "D:\path\to\C11Suite"
$env:JAVA_HOME = "D:\path\to\jdk-17"          # JDK17
$env:ANDROID_HOME = "C:\Users\<user>\AppData\Local\Android\Sdk"
$env:NO_NATIVE = "1"

cd $repo\apps\C11Privilege
.\gradlew.bat assembleDebug --offline
# 或使用已安装的 Gradle 7.6.4：
# & "C:\path\to\gradle-7.6.4\bin\gradle.bat" -p $repo\apps\C11Privilege assembleDebug --offline
```

### Linux / macOS

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=$HOME/Android/Sdk
export NO_NATIVE=1
cd C11Suite/apps/C11Privilege
./gradlew assembleDebug --offline
```

首次在无缓存环境构建可去掉 `--offline`，让 Gradle 拉取 AGP 7.4.2 等依赖。

> **改动 Java 源码后请用 `clean assembleDebug`**：2026-12-21 实测增量 `assembleDebug` 可能报告 `packageDebug` 已执行却保留旧 APK（dex 无新符号）；以 `clean` 后的文件大小、SHA-256 与 dex 符号核对为准。

### 产物

```
apps/C11Privilege/app/build/outputs/apk/debug/app-debug.apk
```

> 只构建 C11Privilege 即可获得底座；C11Dvr/C11CarTool/C11Media 各自有独立工程/README，不在本文范围。

## 4. 签名与更新中心（重要）

- `app/build.gradle` 未配置自定义 `signingConfigs`，`assembleDebug` 使用本机默认 Android debug keystore（Windows: `%USERPROFILE%\.android\debug.keystore`；Linux: `~/.android/debug.keystore`）。
- 官方发布包使用同一调试证书签名，其 SHA-256 固定为：
  `967db0db697dbe130e99fe29c01e5592b4f60a4efc712db716bd0927a9d3ca8b`
- 更新中心 `UpdateRegistry.expectedCert` 会校验该证书；**用自己的 debug keystore 编出的 APK 证书不同**：
  - 可以 `adb install -r` 手动安装；
  - 但官方 Release 的更新包会因签名不符被拒绝；反过来官方版本也无法被自编包覆盖（除非卸载/同签名重装）。
  - 如需与官方更新链一致：使用同一 debug keystore（调试证书非机密，但需自行保管），或修改 `UpdateRegistry.expectedCert` / 以自有签名发布自己的 Release。
- 发布步骤、版本号 bump、Release notes `<!-- c11-release {...} -->` 元数据标记等流程属于维护者内部流程；公开构建说明见本文件与根 README。

## 5. 安装与最小验证

```bash
# 设备连接（可 USB 或无线 adb connect <ip>:<port>）
adb install -r apps/C11Privilege/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.c11.privilege/com.c11.cartool.MainActivity
```

底座启动后（默认 8092）：

```bash
curl -s 'http://127.0.0.1:8092/api/info'                         # 在线状态/每日 token
curl -s 'http://127.0.0.1:8092/api/fuse'                         # fused=false canRun=true 才可 pump
curl -s 'http://127.0.0.1:8092/api/fuse?reset=1'                 # 熔断后手动复位（调试/恢复）
curl -s 'http://127.0.0.1:8092/api/state?source=settings'        # 零权限 Settings 22 项
curl -s --max-time 45 'http://127.0.0.1:8092/api/state'          # vsomeip 动态状态（首调约40s；后续缓存/约20s）
```

- pump 冷启动一次约 20s；`/api/state` 首调约 40s（解压部署 vsomeip_sub + 3s 采样 + pump），15s 内重复查询走缓存。
- 若 `/api/fuse` 显示 `fused=true`，先 `curl 'http://127.0.0.1:8092/api/fuse?reset=1'`；若 8092 不在，手动 `am start` 拉起底座（当前版本开机自启受熔断保护，不自动执行 DF）。
- 首次在车机上调用 `/api/state` 若返回空/超时，看 `logcat -s SomeIpVSub` 的部署与执行日志；确认 `car_main_sub` 槽位未被占用。

## 6. 常见问题

| 现象 | 原因/处理 |
|---|---|
| 构建提示 `SDK location not found` | 设 `ANDROID_HOME` 或生成 `local.properties`（`sdk.dir=...`）；`local.properties` 不入库 |
| 更新中心提示签名不一致 | 自编包 debug keystore 与官方不同；见第 4 节 |
| `/api/someip?native=1` 返回失败 | 检查 pump/fuse、app 槽位是否被占用、`/dev/pubinit` 是否部署；详见 [docs/C11Privilege.md](../C11Privilege.md) |
| `/api/state` 首次约 40s、之后约 20s | 当前动态状态每次 refresh 走 pump 采样；缓存 15s；常驻化优化列在 ROADMAP |
| `/api/exec?cmd=pm grant...` 无效 | pump 直接执行受 Binder 限制；应走 ADB shell（uid=2000）：pump `setprop persist.sys.leap.wifiadb 1` → ADB client 连 `127.0.0.1:5555` 并获 adb_keys 授权 → 执行 `pm grant/appops/am/settings`。`/api/grant` 已离线改为只消费真实已连接 ADB 并回读校验（未连返回 1104，不回退本地 shell），但“静默开启→自动连接→授权”闭环仍待完善/上机，详见 [GRANT.md](GRANT.md) 与 [docs/C11Privilege.md](../C11Privilege.md) |

## 7. 相关文档

- [docs/C11Privilege.md](../C11Privilege.md) — 底座使用说明（Settings 22 / 动态状态 / SOME/IP / 车控 / ADB 现状 / ActiveLink）
- [PROTOCOL.md](PROTOCOL.md) — HTTP API 规范
- [SOMEIP_SIGNALS_351.json](SOMEIP_SIGNALS_351.json) — 351 条信号释义（机器可读）
- [apps/C11Privilege/README.md](../../apps/C11Privilege/README.md) — 底座目录与文档索引
