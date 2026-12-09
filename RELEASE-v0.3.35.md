# C11CarTool v0.3.35 — 二维码页面文件上传

本版本为扫码测控页面增加文件上传能力：配置文件、壁纸、安装包，并带完整的安全校验与安装确认流程。

---

## 📤 文件上传

### 入口
扫码测控网页底部新增 **「📤 上传」** 按钮，打开上传弹窗，三种类型标签页：
- **配置**（json / txt / ini / xml）
- **壁纸**（jpg / png / webp）
- **安装包**（apk 及异化后缀）

### 安装包异化后缀识别（重点）
部分渠道分发 APK 会加后缀，如 `.apk.1`、`.apk.1.1`、`.apk.bak`、`.apk (1)`。
单纯 `endsWith(".apk")` 会漏判。

采用**双保险识别**：
1. **文件名启发式**：包含 `.apk`，后续只允许数字/点/空格/括号/bak/download
2. **内容魔数校验**：前 4 字节必须是 ZIP 魔数 `50 4B 03 04`（APK 本质是 ZIP）

> 只有两者都满足才判定为 APK，避免误把伪装文件当安装包。

### 待安装确认流程
上传 APK 后**不立即安装**，而是：
1. 用 `PackageManager.getPackageArchiveInfo()` 解析出包名/版本
2. 检查是否已安装同包名 → 自动决定默认动作
   - 已安装 → 默认「**更新安装**」
   - 未安装 → 默认「**新安装**」
3. 弹出确认框显示：文件名 / 包名 / 版本 / 已装版本
4. 用户点「安装 / 更新 / 取消」后才执行

### 安全设计
| 项 | 措施 |
|---|---|
| 鉴权 | `/api/upload`、`/api/pending-install`、`/api/install-confirm` 全部需 token |
| 体积 | 上限 200MB，超限拒绝 |
| 类型 | 白名单校验（扩展名 + 魔数） |
| 路径 | 文件名去路径分隔符、去 `..`，防目录穿越 |
| 存储 | 仅保存到 `filesDir/uploads/<type>/` |
| 确认 | 安装前必须用户确认，绝不自动装 |

### 一个关键实现细节
原 WebServer 用 `BufferedReader` 读请求——它会预读缓冲，**破坏二进制上传的字节位置**。
本版本改为**逐字节读取请求行与 header**（`readLineRaw`），保证 header 之后 `InputStream` 位置精确落在 body 起点。上传 body 由 `MultipartParser` 完整提取并正确切掉尾部 boundary。

---

## 🧪 逻辑自测（无车机）

三个纯 Java 工具类，PC 端 `main()` 自测全部通过：

| 类 | 覆盖 | 结果 |
|---|---|---|
| `UploadFileUtil` | 异化后缀、魔数、类型、路径清洗 | **18 项 ✓** |
| `MultipartParser` | multipart 提取、boundary 切分 | **6 项 ✓** |
| `PendingInstallManager` | 新装/更新判定、JSON 转义 | **4 项 ✓** |

> 再次实践「先模拟完善逻辑」：上传与安装决策的正确性不依赖车机即可验证。

---

## 📋 其他改动

- 新增 `util/UploadFileUtil.java`、`util/MultipartParser.java`
- 新增 `util/FileUploadHandler.java`、`util/PendingInstallManager.java`
- `WebServer`：二进制上传分流、逐字节 header 读取、3 个新 API、鉴权白名单扩展
- `WebPages`：上传弹窗、待安装确认弹窗、相关 JS
- `DashboardActivity`：注入 Context 给 WebServer

---

## 📦 安装

```bash
adb install -r C11CarTool_v0.3.35_debug.apk
```

**版本信息**：versionCode 41 / versionName 0.3.35
**新增 API**：
```
POST /api/upload?type=config|wallpaper|apk&t=<token>   (multipart/form-data)
GET  /api/pending-install?t=<token>
POST /api/install-confirm?t=<token>  body={"action":"install|update|cancel"}
```

---

## ⚠ 说明

- 上传与安装逻辑已 PC 端自测，但**实车 Web 交互行为待上车确认**
- 200MB 上传会占用较多内存/存储，建议分片上传大文件（后续可优化）
