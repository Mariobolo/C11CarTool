# LP CAM P0 评估（2026-12-25）

> 归档：`00_知识库\归档_分享包\_SHARE_LpCam_20261224\`（`LpCamOpenSource-v0.3.0.zip`、`extracted\LpCamOpenSource`、`LP_CAM_对比与可复用建议_20261224.md`、`MANIFEST.md`）。

## 1. 许可与合规结论：不能直接并入发布包
- 归档与源码**没有根 LICENSE / COPYING / NOTICE**；仅 README 提到：
  - `libs/Java-WebSocket-1.5.7.jar`（MIT）
  - `libs/slf4j-api-2.0.6.jar`（MIT）
- `car` 端依赖 `libais_client.so`、`libbase.so`、`libc++.so`、`shellinstall.dex` 等第三方/车厂闭源组件，未附授权/许可说明；`server` 侧依赖也需逐一核对。
- 结论：**LP CAM 只能作为内部参考/可选实验模块，不进入 C11Suite 正式 Release/更新中心/助手内置包**；若要正式集成，必须先取得作者/权利人对 LP CAM 自身代码及 AIS/shellinstall 等组件的授权，或替换为自研/许可兼容实现。

## 2. 架构与已有安全设计（来自 README/归档）
- 设备端：AIS 直读（高配 0=车内720p / 1=环视720p / 2=正前1080p，30fps H.264）→ NV21 → YuvEncoder → AVCC → WSS `/ws/device`（outbound 443，`X-Device-Token`）→ FastAPI relay → 浏览器 WebCodecs。
- 已有：按需 watch/stop、空闲 4s 停流、队列 180/GOP 丢弃、浏览器 cookie + 一次性 WS ticket、HMAC cookie、IP 限速、CSP；设备鉴权用 `X-Device-Token` 而非 `Authorization`（避免 `.ms.show` 网关拦截）。
- 未实现/缺口：低配 `direct=true` 未实现；无哨兵/自动布防/本地录像（由 C11Dvr 承担）；无根 LICENSE。

## 3. P0 接入闸门（不满足不合并）
1. **许可**：LP CAM 自身 + AIS/shellinstall/其他第三方组件授权文件齐备；否则保持独立内部实验，不发布。
2. **默认关闭**：远程查看默认 OFF，用户显式开启；每次开启显示隐私提示（车内/车外摄像头预览）；提供一键关闭/状态指示。
3. **令牌与传输**：`X-Device-Token` 不写明文 prefs/日志；用 Android Keystore/加密存储；WSS 仅 TLS（证书校验/必要时 pin）；relay 仅 HTTPS/WSS；禁止明文 ws/http 公网。
4. **鉴权与会话**：一次性 WS ticket + 短 TTL；HMAC cookie；IP/设备限速；单设备同时最多 1–2 个 viewer；会话审计日志（不含 token/画面）；异常多次失败锁定/告警。
5. **部署面**：默认只允许局域网/私有 relay；公网 relay 需单独评估；relay 不落盘视频、不记录敏感 URL；CSP/安全响应头保持。
6. **资源/隐私**：watch 空闲 4s 自动停流；队列满丢 GOP 不阻塞编码线程；相机被 DVR/环视占用时明确拒绝或仲裁；关闭即释放相机与 WSS。

## 4. P1 工程任务（获许可后才启动）
- 设备端：AIS+YuvEncoder+AVCC 抽取为独立模块；WSS 重连/心跳/退避；watch/stop 状态机；单流限制；
- relay：本地/私有部署脚本与配置模板；ticket/HMAC/限速/CSP 回归测试；WebCodecs 浏览器播放验收；
- 与 C11Dvr：远程查看按需开启，与本地录像做相机单流仲裁/共享解码；远程期间暂停/错开录制或降帧；会话超时自动关闭；事件片段回看（后续与 SentrySession 事件库联动）。

## 5. 验收（P1）
- 5–10 分钟稳定预览（局域网）；断网重连；stop 后 ≤4s 停流；无 token/画面泄漏到日志；多 viewer/异常输入被限速/拒绝；相机被占用时不崩溃且给出明确状态。
- 低配 `direct=true` 另立任务，不在 P1 阻塞项。

## 6. 当前决定
- 暂不集成 LP CAM 到发布包；先把 C11Dvr 本地录像/哨兵做扎实。LP CAM 仅保留归档/内部评估，等待许可或替代方案。

## 7. 口径更新（2026-12-25 22:35，用户确认）
- 用户确认：LP CAM **公开可用但禁止商用**。因此定位为 **非商用/个人研究可选模块**：可在非商业 C11Suite 个人构建中参考/集成，不得用于销售、商业运营或商业分发；需保留原作者署名/来源说明，且仍需核对 AIS/shellinstall 等第三方组件授权（无根 LICENSE 文件）。
- 若未来涉及商业发布/付费/预装，必须先取得作者明确书面许可并补齐 LICENSE/NOTICE；否则保持不并入发布包。
- 其余 P0 安全闸门（默认关闭、令牌加密、TLS、ticket/HMAC、限速、隐私提示、相机单流仲裁）不变。

