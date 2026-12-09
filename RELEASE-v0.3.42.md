# C11CarTool v0.3.42 —— 录像链路完整化 + H265 优先

本版本补上录像链路的最后几块：编码器实现、断电预录缓冲、SAF 复制、H265 优先。
94 个 java 文件全量编译通过，新增类自测全部通过。

---

## 一、★ MediaCodecFrameSink —— 录像链路的关键缺口

之前 `RecordingController.FrameSink` 接口**没有任何实现**——前端 QCarCam 帧和后端
文件之间缺编码器。本版本补上：

- UYVY(4:2:2) → NV12(4:2:0) 转换（按 stride 处理）
- MediaCodec 硬编码 + MediaMuxer 封装
- 写 `.mp4.tmp` → `muxer.stop()` 写 moov → SafeMp4Writer rename 成 `.mp4`
- `abort()` 断电隔离 `.broken`
- 已在 `RecordingActivity.doStart()` 注入

## 二、★ H265 优先 + H264 回退

从 vendor.img 挖到确凿证据（报告 189）：
```
OMX.qcom.video.encoder.hevc       ← H265 硬件编码
OMX.qcom.video.encoder.avc        ← H264 硬件编码
```
两者共用 `libOmxVenc.so` 同一硬件 IP——H265 不更耗电，码率效率高约 40-50%。

实现：
- 优先 H265（MIMETYPE_VIDEO_HEVC），创建失败自动回退 H264
- H265 码率取 H264 的 60%（8Mbps → 4.8Mbps）
- 3 分钟分片从 ~180MB 降到 ~110MB
- `activeCodec()` 供 UI 显示实际编码格式

## 三、★ H264ByteRingBuffer —— 哨兵预录环形缓冲

借鉴比亚迪 OverDrive（报告 177）：
- 单块直接缓冲 + 包头数组，字节紧凑（64MB 可存约 50 秒，10 倍于 slot-pool）
- seqlock 无锁并发（单生产者/单消费者）
- FIFO 淘汰 + 紧凑化（避免环绕索引撕裂）
- `firstKeyIndex()` 定位 IDR，导出 MP4 从关键帧开始
- **16 项自测通过**

## 四、SafCopyHelper —— SAF 目录复制

MediaMuxer 需要真实文件路径，用户选的 SAF treeUri 没有直接路径。
解决：录像先写 app 外部私有目录，close 后用原生 `DocumentsContract`
（无 support 库依赖）复制到用户 SAF 目录。

## 五、权限/通道研究成果（见私有报告 186~190）

- 车控通道收敛：Settings 直写优先（DirectVehicleControl），29 个调用点已提速
- SOME/IP 订阅：不 hook 系统服务（触红线且目标错位），走 Binder 桥（依赖 B1）
- QNX root 空口令线索：需写 QNX 分区（红线），零成本先试 `nc -zv 192.168.1.1 22`
- UDP 直连 30515/30516：已验证有响应但语义未明，不作为主线

---

## 验证清单（下次上车）

1. H265 编码是否真的启用（看 `activeCodec()` / logcat "编码器: hevc"）
2. UYVY→NV12 转换是否正确（帧格式/stride 待标定）
3. 录像 `.mp4.tmp` → `.mp4` rename 是否正常
4. 断电/强杀后 `.broken` 隔离与孤儿清扫
5. SAF 复制是否成功

## 已知限制

- 编码器当前用 byte[] 输入（Java 转换），单路可行；4 路同时录需改 Surface 输入（DMA-BUF 零拷贝）
- QCarCam 取帧参数（inputId/buffer/格式/stride）仍待实车标定（B6）
- H265 若车机 MediaCodec 不支持会自动回退 H264
