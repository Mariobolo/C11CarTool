package com.c11.dvr.rec;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * MediaCodec + MediaMuxer 帧写入器（[v0.3.42]）—— 实现 RecordingController.FrameSink。
 *
 * <h3>这是录像链路缺失的关键一块</h3>
 * 之前 RecordingController 有帧回调 + 状态机 + 配额 + SafeMp4Writer 断电保护，
 * 但【没有任何 FrameSink 实现】——即前端 QCarCam 帧和后端文件之间缺编码器。
 * 本类补上：UYVY 帧 → H264 硬编码 → MP4 封装 → SafeMp4Writer 断电保护。
 *
 * <h3>数据流</h3>
 * <pre>
 * QCarCam 帧(UYVY 4:2:2)
 *   → UYVY→NV12 转换(4:2:0，Java)
 *   → MediaCodec 输入(COLOR_FormatYUV420SemiPlanar)
 *   → 编码输出 H264(含 SPS/PPS)
 *   → MediaMuxer.writeSampleData(trackIndex)
 *   → 写 &lt;name&gt;.mp4.tmp
 *   → close() 时 muxer.stop() 写 moov → SafeMp4Writer rename 成 .mp4
 * </pre>
 *
 * <h3>断电保护</h3>
 * 全程写 .tmp，只有 close() 成功才 rename。突发断电时 .tmp 无 moov 不进 .mp4 列表，
 * 由 SafeMp4Writer.sweepOrphans() 下次启动清理。
 *
 * <h3>⚠ 待实机标定</h3>
 * - 帧格式：默认 UYVY（车机常见），若是 NV12 需改 write() 的转换分支
 * - stride：QCarCam 帧的 stride 可能 &gt; width*2，write() 已按 stride 参数处理
 * - 编码器 csd：MediaCodec 第一次输出 BUFFER_FLAG_CODEC_CONFIG 时配置 muxer track
 */
public final class MediaCodecFrameSink implements RecordingController.FrameSink {

    private static final String TAG = "MuxSink";
    /**
     * [v0.3.42] 编码格式：H265 优先，H264 回退。
     *
     * <p>实测依据：vendor.img 里有 OMX.qcom.video.encoder.hevc（高通 H265 硬件编码），
     * 与 AVC 共用 libOmxVenc.so 同一硬件 IP——H265 不会更耗电，但码率效率
     * 高约 40-50%，同样时长文件更小（见报告 189）。</p>
     *
     * <p>MediaMuxer 输出容器：H265 用 MUXER_OUTPUT_MPEG_4（MP4 支持 HEVC track）。</p>
     */
    private static final String MIME_PREFERRED = MediaFormat.MIMETYPE_VIDEO_HEVC;
    private static final String MIME_FALLBACK = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int COLOR_FORMAT = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;

    private final File dir;

    private MediaCodec encoder;
    private MediaMuxer muxer;
    private SafeMp4Writer writer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private long ptsUs = 0;
    private long writtenBytes = 0;
    private boolean closed = false;
    private String lastError = "";
    /** [2026-12-16] open 完成(编码器已 start+muxer 已建)才为 true；之前 write 直接丢帧不抛异常
     *  （修前几帧 IllegalStateException 竞态：safeStart 先起采集线程，sink.open 后完成）。 */
    private volatile boolean ready = false;

    /** 编码输出缓冲信息 */
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    public MediaCodecFrameSink(File outputDir) {
        this.dir = outputDir;
    }

    /** 上一次错误（供 UI 诊断） */
    public String lastError() { return lastError; }

    /** 当前实际使用的编码格式（H265=hevc / H264=avc），供 UI 显示 */
    public String activeCodec() {
        if (activeMime == null) return "";
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(activeMime)) return "H265";
        if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(activeMime)) return "H264";
        return activeMime;
    }

    /** 当前实际使用的 MIME（open 成功后可读，供 UI/日志） */
    private volatile String activeMime = "";

    @Override
    public boolean open(String segmentName, int width, int height, int fps) {
        try {
            ready = false;
            // 1) 断电安全写入器（先建 .tmp）
            writer = new SafeMp4Writer(dir, stripMp4(segmentName));
            if (!writer.open()) {
                lastError = "无法创建临时文件";
                return false;
            }

            // 2) 编码器：H265 优先，失败自动回退 H264
            //    H265 与 H264 共用高通同一硬件编码 IP，码率效率更高（≈省 40%）
            String[] candidates = { MIME_PREFERRED, MIME_FALLBACK };
            Exception lastEx = null;
            for (String mime : candidates) {
                try {
                    MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
                    fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT);
                    // H265 码率取 H264 的 60%，同画质下文件更小
                    int bitrate = MIME_PREFERRED.equals(mime)
                            ? (int) (RecordingConfig.BITRATE_DRIVING * 0.6)
                            : RecordingConfig.BITRATE_DRIVING;
                    fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                    fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                    fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, RecordingConfig.IFRAME_SEC);
                    encoder = MediaCodec.createEncoderByType(mime);
                    encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    encoder.start();
                    activeMime = mime;
                    Log.i(TAG, "编码器: " + mime + " @" + bitrate + "bps");
                    break;
                } catch (Exception e) {
                    lastEx = e;
                    if (encoder != null) {
                        try { encoder.release(); } catch (Throwable ignored) { }
                        encoder = null;
                    }
                    Log.w(TAG, "编码器 " + mime + " 不可用，尝试下一个: " + e);
                }
            }
            if (encoder == null) {
                lastError = "H265/H264 编码器均不可用: " + lastEx;
                return false;
            }

            // 3) MediaMuxer 写到 .tmp 路径
            File tmp = new File(dir, stripMp4(segmentName) + SafeMp4Writer.SUFFIX_TMP);
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            trackIndex = -1;
            muxerStarted = false;
            ptsUs = 0;
            writtenBytes = 0;
            closed = false;
            lastError = "";
            Log.i(TAG, "open: " + segmentName + " " + width + "x" + height + "@" + fps
                    + " codec=" + activeMime);
            ready = true;
            return true;
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            Log.e(TAG, "open 失败: " + t);
            releaseQuietly();
            return false;
        }
    }

    @Override
    public void write(byte[] data, int width, int height, int stride, long tsNanos) {
        if (!ready || encoder == null || closed || data == null) return;
        try {
            // 1) UYVY → NV12（4:2:2 → 4:2:0）
            byte[] nv12 = uyvyToNv12(data, width, height, stride);
            if (nv12 == null) return;

            // 2) 喂给编码器
            int inIdx = encoder.dequeueInputBuffer(10000);
            if (inIdx < 0) return;
            ByteBuffer in = encoder.getInputBuffer(inIdx);
            if (in == null) return;
            in.clear();
            in.put(nv12);
            long pts = ptsUs;
            ptsUs += 1_000_000L / Math.max(1, RecordingConfig.FPS_DRIVING);
            encoder.queueInputBuffer(inIdx, 0, nv12.length, pts, 0);

            // 3) drain 编码输出
            drain(false);
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            Log.w(TAG, "write 异常: " + t);
        }
    }

    /** drain 编码器输出（flush=true 时循环掏空） */
    private void drain(boolean flush) {
        if (encoder == null || muxer == null) return;
        int rounds = 0;
        while (rounds++ < 100) {
            int outIdx = encoder.dequeueOutputBuffer(bufferInfo, flush ? 1000 : 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    MediaFormat outFmt = encoder.getOutputFormat();
                    trackIndex = muxer.addTrack(outFmt);
                    muxer.start();
                    muxerStarted = true;
                }
                continue;
            }
            if (outIdx < 0) continue;
            ByteBuffer out = encoder.getOutputBuffer(outIdx);
            if (out == null) { encoder.releaseOutputBuffer(outIdx, false); continue; }

            if (muxerStarted && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    && bufferInfo.size > 0) {
                out.position(bufferInfo.offset);
                out.limit(bufferInfo.offset + bufferInfo.size);
                muxer.writeSampleData(trackIndex, out, bufferInfo);
                writtenBytes += bufferInfo.size;
            }
            encoder.releaseOutputBuffer(outIdx, false);
            if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            if (!flush && outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
        }
    }

    @Override
    public long close() {
        if (closed) return writtenBytes;
        closed = true;
        ready = false;
        boolean stopOk = false;
        try {
            // 1) 循环 drain 掏空编码器（最多 5 轮，帧间 sleep 20ms，与参考实现一致）
            for (int i = 0; i < 5; i++) {
                drain(true);
                if (writtenBytes > 0) {
                    try { Thread.sleep(20); } catch (InterruptedException ignored) { }
                }
            }
            // 2) muxer.stop() 才写 moov —— 成败决定 .mp4 还是 .broken
            if (muxer != null && muxerStarted) {
                muxer.stop();
                stopOk = true;
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            Log.w(TAG, "close drain/stop 失败: " + t);
        } finally {
            try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
            muxer = null;
            try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Throwable ignored) { }
            encoder = null;
        }

        // 3) SafeMp4Writer 收尾：rename .tmp → .mp4 或隔离 .broken
        if (writer != null) {
            if (stopOk && writtenBytes > 1024) {
                boolean ok = writer.finalize(true);
                return ok ? writtenBytes : -1;
            } else {
                writer.finalize(false);  // → .broken 隔离
                return -1;
            }
        }
        return -1;
    }

    @Override
    public long currentBytes() { return writtenBytes; }

    /** 异常中断：直接隔离 .tmp（断电/崩溃兜底） */
    public void abort() {
        if (closed) return;
        closed = true;
        try { if (encoder != null) encoder.stop(); } catch (Throwable ignored) { }
        try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
        encoder = null;
        muxer = null;
        if (writer != null) writer.abort();
    }

    private void releaseQuietly() {
        try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
        try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Throwable ignored) { }
        muxer = null;
        encoder = null;
    }

    /** 去掉 .mp4 后缀（SafeMp4Writer 会自己加 .mp4.tmp / .mp4） */
    private static String stripMp4(String name) {
        if (name != null && name.endsWith(".mp4")) {
            return name.substring(0, name.length() - 4);
        }
        return name == null ? "seg" : name;
    }

    /**
     * UYVY(4:2:2) → NV12(4:2:0) 转换。
     *
     * <p>UYVY 每行: U0 Y0 V0 Y1 U1 Y2 V1 Y3 ...
     * NV12: Y 平面(height 行) + UV 交错平面(height/2 行)</p>
     *
     * <p>⚠ 待实机标定：若 QCarCam 实际返回 NV12，本转换需跳过（直接透传）。
     * stride 参数已处理（每行可能 > width*2）。</p>
     */
    private static byte[] uyvyToNv12(byte[] src, int width, int height, int stride) {
        if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) return null;
        int srcStride = stride > 0 ? stride : width * 2;
        if (src == null || src.length < srcStride * height) return null;

        int ySize = width * height;
        int uvSize = width * height / 2;
        byte[] out = new byte[ySize + uvSize];

        // Y 平面：UYVY 每 4 字节含 2 个 Y，取奇数位
        for (int row = 0; row < height; row++) {
            int srcRow = row * srcStride;
            int dstRow = row * width;
            for (int col = 0; col < width; col += 2) {
                int p = srcRow + col * 2;
                out[dstRow + col]     = src[p + 1];  // Y0
                out[dstRow + col + 1] = src[p + 3];  // Y1
            }
        }

        // UV 平面：每 2 行 UYVY 合成 1 行 UV（4:2:0 垂直下采样，取偶行）
        for (int row = 0; row < height / 2; row++) {
            int srcRow = (row * 2) * srcStride;
            int uvRow = ySize + row * width;
            for (int col = 0; col < width; col += 2) {
                int p = srcRow + col * 2;
                out[uvRow + col]     = src[p];      // U
                out[uvRow + col + 1] = src[p + 2];  // V
            }
        }
        return out;
    }
}
