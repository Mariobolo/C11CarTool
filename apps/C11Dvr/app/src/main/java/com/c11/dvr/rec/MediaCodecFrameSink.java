package com.c11.dvr.rec;

import android.content.Context;
import android.net.Uri;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * MediaCodec + MediaMuxer 帧写入器 —— 实现 RecordingController.FrameSink。
 *
 * <h3>数据流</h3>
 * <pre>
 * QCarCam 帧(UYVY 4:2:2, stride 3840)
 *   → UYVY→NV12 转换(4:2:0，复用同一块 scratch，不再每帧分配)
 *   → MediaCodec 输入(COLOR_FormatYUV420SemiPlanar)
 *   → 编码输出 H265/H264
 *   → MediaMuxer.writeSampleData(trackIndex)
 *   → 写 &lt;name&gt;.mp4.tmp → close/切段时 muxer.stop() 写 moov → rename .mp4
 * </pre>
 *
 * <h3>[2026-12-16 A] 本次加固</h3>
 * <ul>
 *   <li><b>PTS 来自帧时间戳</b>：每段首帧为原点，ptsUs=(tsNanos-origin)/1000；
 *       不再按固定 30fps 合成（旧实现实际约 24fps 采集 → 回放偏快约 20%）。</li>
 *   <li><b>两阶段切段（IDR splice）</b>：{@link #requestRotate} 只 ARM 并请求同步帧；
 *       在 drain 收到带 {@code BUFFER_FLAG_KEY_FRAME} 的输出包时才把旧 muxer 停掉、
 *       落盘、用保存的 {@code savedFormat} 建新 muxer，并把该关键帧写成新段首帧。</li>
 *   <li><b>EOS 收尾</b>：close() 先入队 END_OF_STREAM，再 drain 到 EOS（总预算 2.5s）。</li>
 *   <li><b>写失败 latch</b>：muxer 连续写失败 ≥5 次 → aborted，close 强制 .broken 隔离。</li>
 *   <li><b>返回真实文件大小</b>：close()/切段回调给的是落盘后文件的 length()，不是负载字节数。</li>
 *   <li><b>线程安全</b>：open/write/requestRotate/close 全部在同一把锁内。</li>
 * </ul>
 */
public final class MediaCodecFrameSink implements RecordingController.FrameSink {

    private static final String TAG = "MuxSink";
    private static final String MIME_PREFERRED = MediaFormat.MIMETYPE_VIDEO_HEVC;
    private static final String MIME_FALLBACK = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int COLOR_FORMAT = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;

    /** 切段：请求同步帧后多久没等到 IDR 就重发请求 */
    public static final long ROTATE_SYNC_REREQUEST_MS = 5000L;
    /** 切段：ARM 后最长等待 IDR 的时间，超时在任意输出帧处强行切换 */
    public static final long ROTATE_SPLICE_DEADLINE_MS = 10000L;
    /** close 时等待 EOS/尾部输出的总预算 */
    public static final long CLOSE_DRAIN_BUDGET_MS = 2500L;
    /** muxer 连续写失败多少次后判定本段损坏 */
    public static final int MAX_WRITE_FAILURES = 5;

    private final Object lock = new Object();
    private final File dir;
    private final Context ctx;
    private final Uri safTree;

    private MediaCodec encoder;
    private MediaMuxer muxer;
    private SafeMp4Writer writer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    /** 编码器输出格式（新段 addTrack 复用，不需要重新等 FORMAT_CHANGED） */
    private MediaFormat savedFormat;

    private String currentSegmentName = "";
    private long writtenBytes = 0;
    private long lastClosedSize = -1;
    private boolean closed = false;
    private boolean aborted = false;
    private int writeFailures = 0;
    private int encoderFailures = 0;
    private String lastError = "";
    private volatile boolean ready = false;
    private volatile String activeMime = "";
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    // 视频参数（open 前由 controller 注入）
    private int width = RecordingConfig.WIDTH;
    private int height = RecordingConfig.HEIGHT;
    private int fps = RecordingConfig.FPS_DRIVING;
    private int bitrateBps = RecordingConfig.BITRATE_DRIVING;
    private int iFrameSec = RecordingConfig.IFRAME_SEC;

    // PTS
    private long ptsOriginNs = -1;
    private long lastPtsUs = -1;
    /** 当前分片第一帧的绝对 PTS，写出时减去它使每段从 0 开始 */
    private long segmentBasePtsUs = -1;

    // EOS
    private boolean eosQueued = false;
    private boolean eosSeen = false;

    // 切段 ARM 状态
    private boolean rotateArmed = false;
    private boolean syncRequested = false;
    private long rotateArmedAtMs = 0;
    private long lastSyncAtMs = 0;
    private String nextSegmentName = null;
    private RecordingController.FrameSink.RotateCallback rotateCb = null;

    // NV12 复用缓冲（每帧不再 new byte[1.8MB]）
    private byte[] nv12Scratch = null;
    /** [D1] 非 direct 输入 buffer 的兜底中转（仅在 getInputBuffer 非 direct 或 native 直写失败时惰性分配） */
    private ByteBuffer directScratch = null;

    // [D1] 直写模式统计（每 30s 打一条：直写帧数/回退次数/转换与 drain 平均耗时）
    private long statFrames = 0;
    private long statConvertNs = 0;
    private long statDrainNs = 0;
    private long statFallback = 0;
    private long statAttempts = 0;
    private long statNoInputBuf = 0;
    private long statInNull = 0;
    private long statFed = 0;
    private long statEmpty = 0;
    private long statLastLogMs = 0;
    private int statLastCam = -1;
    private boolean statDirectLogged = false;

    public MediaCodecFrameSink(File outputDir) {
        this.dir = outputDir; this.ctx = null; this.safTree = null;
    }

    /** [0.1.0-rc.10 SAF] 直接写入用户选择的 SAF tree（不写内部缓存）。 */
    public MediaCodecFrameSink(Context ctx, Uri safTree) {
        this.dir = null; this.ctx = ctx == null ? null : ctx.getApplicationContext(); this.safTree = safTree;
    }

    private SafeMp4Writer createWriter(String segmentName) {
        return safTree != null ? new SafeMp4Writer(ctx, safTree, stripMp4(segmentName)) : new SafeMp4Writer(dir, stripMp4(segmentName));
    }
    private MediaMuxer createMuxer(SafeMp4Writer w, String segmentName) throws java.io.IOException {
        if (safTree != null) {
            java.io.FileDescriptor fd = w.tempFileDescriptor();
            if (fd == null) throw new java.io.IOException("SAF temp fd null");
            return new MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }
        File tmp = new File(dir, stripMp4(segmentName) + SafeMp4Writer.SUFFIX_TMP);
        return new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    /** 上一次错误（供 UI 诊断） */
    public String lastError() { return lastError; }

    /** 当前实际使用的编码格式（H265=hevc / H264=avc），供 UI 显示 */
    public String activeCodec() {
        String m = activeMime;
        if (m == null) return "";
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(m)) return "H265";
        if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(m)) return "H264";
        return m;
    }

    /** 本段是否已判定损坏/不可续写 */
    public boolean isAborted() { return aborted; }

    @Override
    public void setVideoParams(int bitrateBps, int iFrameSec) {
        synchronized (lock) {
            if (bitrateBps > 0) this.bitrateBps = bitrateBps;
            if (iFrameSec > 0) this.iFrameSec = iFrameSec;
        }
    }

    /** [D1] 支持 native 直写编码器输入 buffer（零 byte[] 拷贝 / 无 Java 逐像素转换 / 无每帧堆分配） */
    @Override
    public boolean supportsDirect() { return true; }

    // ══════════════════════════════════════════════════════════
    // 打开第一段
    // ══════════════════════════════════════════════════════════

    @Override
    public boolean open(String segmentName, int width, int height, int fps) {
        synchronized (lock) {
            ready = false;
            this.width = width;
            this.height = height;
            this.fps = fps > 0 ? fps : 30;
            try {
                writer = createWriter(segmentName);
                if (!writer.open()) {
                    lastError = "无法创建临时文件";
                    return false;
                }

                // 编码器：H265 优先，失败自动回退 H264
                String[] candidates = { MIME_PREFERRED, MIME_FALLBACK };
                Exception lastEx = null;
                for (String mime : candidates) {
                    try {
                        MediaFormat fmt = MediaFormat.createVideoFormat(mime, this.width, this.height);
                        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT);
                        int bitrate = MIME_PREFERRED.equals(mime)
                                ? (int) (bitrateBps * 0.6)
                                : bitrateBps;
                        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, this.fps);
                        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameSec);
                        encoder = MediaCodec.createEncoderByType(mime);
                        encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                        encoder.start();
                        activeMime = mime;
                        Log.i(TAG, "编码器: " + mime + " @" + bitrate + "bps " + this.width + "x" + this.height + "@" + this.fps + " iFrame=" + iFrameSec);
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
                    releaseAfterOpenFailureLocked();
                    return false;
                }

                // MediaMuxer 写到 .mp4.tmp 路径
                muxer = createMuxer(writer, segmentName);

                resetSessionStateLocked();
                currentSegmentName = segmentName;
                closed = false;
                lastClosedSize = -1;
                lastError = "";
                Log.i(TAG, "open: " + segmentName + " " + this.width + "x" + this.height + "@" + this.fps + " codec=" + activeMime);
                ready = true;
                return true;
            } catch (Throwable t) {
                lastError = String.valueOf(t);
                Log.e(TAG, "open 失败: " + t);
                releaseAfterOpenFailureLocked();
                return false;
            }
        }
    }

    private void resetSessionStateLocked() {
        trackIndex = -1;
        muxerStarted = false;
        savedFormat = null;
        writtenBytes = 0;
        aborted = false;
        writeFailures = 0;
        encoderFailures = 0;
        ptsOriginNs = -1;
        lastPtsUs = -1;
        segmentBasePtsUs = -1;
        eosQueued = false;
        eosSeen = false;
        rotateArmed = false;
        syncRequested = false;
        rotateArmedAtMs = 0;
        lastSyncAtMs = 0;
        nextSegmentName = null;
        rotateCb = null;
        nv12Scratch = null;
    }

    private void releaseAfterOpenFailureLocked() {
        try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
        try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Throwable ignored) { }
        muxer = null;
        encoder = null;
        try { if (writer != null) writer.abort(); } catch (Throwable ignored) { }
        writer = null;
    }

    // ══════════════════════════════════════════════════════════
    // 写帧
    // ══════════════════════════════════════════════════════════

    @Override
    public void write(byte[] data, int width, int height, int stride, long tsNanos) {
        synchronized (lock) {
            if (!ready || encoder == null || closed || data == null) return;
            if (aborted) return;
            try {
                long ts = tsNanos > 0 ? tsNanos : System.nanoTime();
                // 已 ARM 切段但还没发过同步帧请求 / 等太久没等到 IDR → 重发请求
                if (rotateArmed) maybeRequestSyncLocked();

                // 1) UYVY → NV12（复用 scratch）
                byte[] nv12 = uyvyToNv12Locked(data, width, height, stride);
                if (nv12 == null) return;

                // 2) 喂给编码器（PTS 用帧时间戳）
                long pts = nextPtsLocked(ts);
                int inIdx = encoder.dequeueInputBuffer(10000);
                if (inIdx < 0) return;
                ByteBuffer in = encoder.getInputBuffer(inIdx);
                if (in == null) {
                    encoder.queueInputBuffer(inIdx, 0, 0, pts, 0);
                    return;
                }
                in.clear();
                in.put(nv12);
                encoder.queueInputBuffer(inIdx, 0, nv12.length, pts, 0);
                encoderFailures = 0;

                // 3) drain 编码输出（切段 swap 发生在这里）
                drainLocked(false);
            } catch (Throwable t) {
                noteEncoderFailureLocked(t);
                Log.w(TAG, "write 异常: " + t);
            }
        }
    }

    /**
     * [2026-12-16 D1 零拷贝] 帧就绪直写：
     * 在 native 采集线程回调内 dequeueInputBuffer → getInputBuffer → native NEON 转 NV12
     * 直接写入该 buffer 的 direct 地址 → queueInputBuffer → drain。
     *
     * <p>消除：JNI NewByteArray(3.7MB/帧/路) + SetByteArrayRegion 拷贝、Java 逐像素转换循环、
     * ByteBuffer.put 拷贝、每帧 3.7MB 短命垃圾（GC）。若 getInputBuffer 非 direct 或 native 直写失败，
     * 自动回退到"复用 directScratch + put"（仍省 JNI 拷贝/Java 循环/GC，只保留一次 1.84MB 拷贝）。</p>
     */
    @Override
    public boolean writeDirect(int inputId, int width, int height, int stride, long tsNanos) {
        synchronized (lock) {
            if (!ready || encoder == null || closed) return false;
            if (aborted) return false;
            statAttempts++;
            try {
                long ts = tsNanos > 0 ? tsNanos : System.nanoTime();
                if (rotateArmed) maybeRequestSyncLocked();

                int nv12Size = width * height * 3 / 2;
                if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0
                        || stride < width * 2 || nv12Size <= 0) {
                    return false;
                }

                long pts = nextPtsLocked(ts);
                int inIdx = encoder.dequeueInputBuffer(10000);
                if (inIdx < 0) { statNoInputBuf++; return false; }
                ByteBuffer in = encoder.getInputBuffer(inIdx);
                if (in == null) {
                    statInNull++;
                    encoder.queueInputBuffer(inIdx, 0, 0, pts, 0);
                    return false;
                }

                long t0 = System.nanoTime();
                boolean fed = false;
                in.clear();
                boolean direct = in.isDirect();
                int r = -1;
                if (direct) {
                    r = QCarCamJni.nativeConvertFrameToNv12(inputId, in, width, height, stride);
                }
                if (direct && r == 0) {
                    // native 已把紧凑 NV12 写入 buffer 起始处；与旧路径 put(nv12) 后 position=size 对齐
                    in.position(nv12Size);
                    fed = true;
                } else {
                    // 回退：native 转到复用的 direct 中转，再 put 进编码器输入（仍无 byte[]/GC/Java 循环）
                    if (!statDirectLogged) {
                        statDirectLogged = true;
                        Log.w(TAG, "直写回退: cam" + inputId + " inputDirect=" + direct
                                + " nativeRc=" + r + "（改用 directScratch 中转）");
                    }
                    if (directScratch == null || directScratch.capacity() < nv12Size) {
                        directScratch = ByteBuffer.allocateDirect(nv12Size);
                    }
                    directScratch.clear();
                    int rr = QCarCamJni.nativeConvertFrameToNv12(inputId, directScratch, width, height, stride);
                    if (rr == 0) {
                        directScratch.position(0);
                        directScratch.limit(nv12Size);
                        in.clear();
                        in.put(directScratch);
                        fed = true;
                        statFallback++;
                    } else {
                        Log.w(TAG, "直写失败: cam" + inputId + " nativeRc=" + rr + "，丢弃本帧");
                    }
                }
                long t1 = System.nanoTime();
                // fed=false 时也入队一个空 buffer 占位/PTS 不递增；与旧实现 in==null 时行为一致
                encoder.queueInputBuffer(inIdx, 0, fed ? nv12Size : 0, pts, 0);
                if (fed) { encoderFailures = 0; statFed++; } else { statEmpty++; }

                drainLocked(false);
                long t2 = System.nanoTime();
                statFrames++;
                statConvertNs += (t1 - t0);
                statDrainNs += (t2 - t1);
                maybeLogDirectStatsLocked(inputId, t2);
                return fed;
            } catch (Throwable t) {
                noteEncoderFailureLocked(t);
                Log.w(TAG, "writeDirect 异常: " + t);
                return false;
            }
        }
    }

    private void maybeLogDirectStatsLocked(int inputId, long nowNs) {
        if (statLastLogMs == 0) {
            statLastLogMs = nowNs;
            statLastCam = inputId;
            return;
        }
        if (nowNs - statLastLogMs < 30_000_000_000L) return;
        long frames = statFrames;
        if (frames > 0) {
            Log.i(TAG, "直写统计 cam" + statLastCam + " frames=" + frames
                    + " fallback=" + statFallback
                    + " avgConvertUs=" + (statConvertNs / frames / 1000L)
                    + " avgQueueDrainUs=" + (statDrainNs / frames / 1000L));
        }
        statFrames = 0;
        statConvertNs = 0;
        statDrainNs = 0;
        statFallback = 0;
        statLastLogMs = nowNs;
        statLastCam = inputId;
    }

    private long nextPtsLocked(long tsNanos) {
        if (ptsOriginNs < 0) ptsOriginNs = tsNanos;
        long pts = (tsNanos - ptsOriginNs) / 1000L;
        if (pts < 0) pts = 0;
        if (pts <= lastPtsUs) pts = lastPtsUs + 1;
        lastPtsUs = pts;
        return pts;
    }

    private void maybeRequestSyncLocked() {
        long now = SystemClock.elapsedRealtime();
        if (syncRequested && now - lastSyncAtMs < ROTATE_SYNC_REREQUEST_MS) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(b);
            Log.i(TAG, "已请求同步帧(IDR) " + currentSegmentName + " → " + nextSegmentName);
        } catch (Throwable t) {
            Log.w(TAG, "request sync frame 失败: " + t);
        }
        syncRequested = true;
        lastSyncAtMs = now;
    }

    private void noteEncoderFailureLocked(Throwable t) {
        lastError = String.valueOf(t);
        encoderFailures++;
        if (encoderFailures >= MAX_WRITE_FAILURES) {
            aborted = true;
            Log.e(TAG, "编码器连续异常 " + encoderFailures + " 次，标记本段损坏: " + t);
        }
    }

    // ══════════════════════════════════════════════════════════
    // 切段 ARM
    // ══════════════════════════════════════════════════════════

    @Override
    public boolean requestRotate(String nextSegmentName, RotateCallback cb) {
        synchronized (lock) {
            if (!ready || closed || aborted || rotateArmed || encoder == null) return false;
            if (nextSegmentName == null || nextSegmentName.isEmpty()) return false;
            this.nextSegmentName = nextSegmentName;
            this.rotateCb = cb;
            this.rotateArmed = true;
            this.syncRequested = false;
            this.rotateArmedAtMs = SystemClock.elapsedRealtime();
            this.lastSyncAtMs = 0;
            Log.i(TAG, "切段 ARM: " + currentSegmentName + " → " + nextSegmentName);
            return true;
        }
    }

    // ══════════════════════════════════════════════════════════
    // drain / 切段 swap
    // ══════════════════════════════════════════════════════════

    /** drain 编码器输出；flush=true 时给 dequeue 1ms 超时 */
    private void drainLocked(boolean flush) {
        if (encoder == null) return;
        int rounds = 0;
        while (rounds++ < 200) {
            int outIdx;
            try {
                outIdx = encoder.dequeueOutputBuffer(bufferInfo, flush ? 1000 : 0);
            } catch (Throwable t) {
                noteEncoderFailureLocked(t);
                Log.w(TAG, "dequeueOutputBuffer 异常: " + t);
                return;
            }
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                try {
                    savedFormat = encoder.getOutputFormat();
                    if (!muxerStarted && muxer != null && savedFormat != null) {
                        trackIndex = muxer.addTrack(savedFormat);
                        muxer.start();
                        muxerStarted = true;
                        Log.i(TAG, "muxer started: " + currentSegmentName + " track=" + trackIndex);
                    }
                } catch (Throwable t) {
                    noteEncoderFailureLocked(t);
                    Log.w(TAG, "处理输出格式失败: " + t);
                }
                continue;
            }
            if (outIdx < 0) continue;

            boolean eos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean key = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            ByteBuffer out = null;
            try { out = encoder.getOutputBuffer(outIdx); } catch (Throwable t) { noteEncoderFailureLocked(t); }

            if (out != null && !aborted) {
                boolean deadlinePassed = rotateArmed
                        && SystemClock.elapsedRealtime() - rotateArmedAtMs >= ROTATE_SPLICE_DEADLINE_MS;
                if (rotateArmed && muxerStarted && savedFormat != null && (key || deadlinePassed)) {
                    try {
                        swapSegmentLocked(key);
                    } catch (Throwable t) {
                        lastError = "切段异常: " + t;
                        Log.e(TAG, lastError);
                        aborted = true;
                    }
                }
                boolean cfg = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (muxerStarted && muxer != null && !cfg && bufferInfo.size > 0) {
                    writeSampleLocked(out);
                }
            }
            try { encoder.releaseOutputBuffer(outIdx, false); } catch (Throwable t) { noteEncoderFailureLocked(t); }
            if (eos) {
                eosSeen = true;
                break;
            }
        }
    }

    private void writeSampleLocked(ByteBuffer out) {
        try {
            out.position(bufferInfo.offset);
            out.limit(bufferInfo.offset + bufferInfo.size);
            if (segmentBasePtsUs < 0) segmentBasePtsUs = bufferInfo.presentationTimeUs;
            long relPts = bufferInfo.presentationTimeUs - segmentBasePtsUs;
            if (relPts < 0) relPts = 0;
            long origPts = bufferInfo.presentationTimeUs;
            bufferInfo.presentationTimeUs = relPts;
            try {
                muxer.writeSampleData(trackIndex, out, bufferInfo);
                writtenBytes += bufferInfo.size;
                writeFailures = 0;
            } finally {
                bufferInfo.presentationTimeUs = origPts;
            }
        } catch (Throwable t) {
            writeFailures++;
            lastError = "muxer 写入失败: " + t;
            Log.w(TAG, "muxer 写入失败(" + writeFailures + "/" + MAX_WRITE_FAILURES + "): " + t);
            if (writeFailures >= MAX_WRITE_FAILURES) {
                aborted = true;
                Log.e(TAG, "muxer 连续失败 " + writeFailures + " 次，本段将隔离为 .broken");
            }
        }
    }

    /**
     * 真正的切段：旧 muxer.stop()→release→SafeMp4Writer 落盘；用 savedFormat 建新 muxer；
     * 之后当前输出包（关键帧或超时兜底帧）会写进新 muxer。
     */
    private void swapSegmentLocked(boolean keyFrame) {
        String oldName = currentSegmentName;
        long oldPayload = writtenBytes;
        SafeMp4Writer oldWriter = writer;
        MediaMuxer oldMuxer = muxer;
        boolean oldStarted = muxerStarted;
        MediaFormat fmt = savedFormat;
        String newName = nextSegmentName;
        RotateCallback cb = rotateCb;
        rotateArmed = false;
        syncRequested = false;
        nextSegmentName = null;
        rotateCb = null;
        if (newName == null || fmt == null) {
            Log.w(TAG, "swap 取消：newName/savedFormat 为空");
            return;
        }

        // 1) 旧段收尾
        boolean stopOk = false;
        try {
            if (oldMuxer != null && oldStarted) {
                oldMuxer.stop();
                stopOk = true;
            }
        } catch (Throwable t) {
            lastError = "切段旧 muxer.stop 失败: " + t;
            Log.w(TAG, lastError);
        }
        try { if (oldMuxer != null) oldMuxer.release(); } catch (Throwable ignored) { }
        long finalSize = -1;
        if (oldWriter != null) {
            boolean ok = stopOk && oldPayload > SafeMp4Writer.MIN_VALID_BYTES && !aborted && writeFailures == 0;
            try {
                oldWriter.finalize(ok);
                if (ok) finalSize = oldWriter.lastFinalSize();
            } catch (Throwable t) {
                Log.w(TAG, "旧段 finalize 异常: " + t);
            }
        }

        // 2) 先把状态切到新段，再建新 muxer（失败时状态仍自洽）
        SafeMp4Writer newWriter = createWriter(newName);
        writer = newWriter;
        muxer = null;
        muxerStarted = false;
        trackIndex = -1;
        currentSegmentName = newName;
        writtenBytes = 0;
        segmentBasePtsUs = -1;
        eosQueued = false;
        eosSeen = false;
        writeFailures = 0;
        encoderFailures = 0;

        MediaMuxer newMuxer = null;
        boolean ok = false;
        try {
            if (!newWriter.open()) throw new java.io.IOException("无法创建临时文件 " + newName);
            newMuxer = createMuxer(newWriter, newName);
            int newTrack = newMuxer.addTrack(fmt);
            newMuxer.start();
            muxer = newMuxer;
            trackIndex = newTrack;
            muxerStarted = true;
            aborted = false;
            lastError = "";
            ok = true;
            Log.i(TAG, "切段完成: " + oldName + " (" + finalSize + "B) → " + newName
                    + (keyFrame ? " [IDR]" : " [deadline fallback]"));
        } catch (Throwable t) {
            lastError = "切段新 muxer 失败: " + t;
            Log.e(TAG, lastError);
            try { if (newMuxer != null) newMuxer.release(); } catch (Throwable ignored) { }
            muxer = null;
            muxerStarted = false;
            trackIndex = -1;
            aborted = true;
            try { newWriter.abort(); } catch (Throwable ignored) { }
        }

        // 3) 无论新段是否建成功都要通知上层：旧段已落盘（finalSize>0 表示成功）
        if (cb != null) {
            try {
                cb.onSegmentRotated(oldName, finalSize, newName);
            } catch (Throwable t) {
                Log.w(TAG, "rotate 回调异常: " + t);
            }
        }
        if (!ok) {
            Log.e(TAG, "切段失败，后续帧将被丢弃直到上层重建 sink");
        }
    }

    // ══════════════════════════════════════════════════════════
    // 收尾
    // ══════════════════════════════════════════════════════════

    @Override
    public long close() {
        synchronized (lock) {
            if (closed) return lastClosedSize;
            closed = true;
            ready = false;
            rotateArmed = false;
            syncRequested = false;
            nextSegmentName = null;
            rotateCb = null;

            boolean stopOk = false;
            long result = -1;
            try {
                if (encoder != null && !aborted) {
                    // 1) 入队 EOS
                    try {
                        long eosPts = lastPtsUs >= 0 ? lastPtsUs + 1 : 0;
                        int inIdx = encoder.dequeueInputBuffer(50000);
                        if (inIdx >= 0) {
                            encoder.queueInputBuffer(inIdx, 0, 0, eosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            eosQueued = true;
                        }
                    } catch (Throwable t) {
                        lastError = "EOS 入队失败: " + t;
                        Log.w(TAG, lastError);
                    }
                    // 2) drain 到 EOS 或预算耗尽
                    long deadline = SystemClock.elapsedRealtime() + CLOSE_DRAIN_BUDGET_MS;
                    while (!eosSeen && SystemClock.elapsedRealtime() < deadline) {
                        drainLocked(true);
                        if (eosSeen) break;
                        try { Thread.sleep(10); } catch (InterruptedException ignored) { break; }
                    }
                    // 3) muxer.stop() 才写 moov
                    if (muxer != null && muxerStarted) {
                        try {
                            muxer.stop();
                            stopOk = true;
                        } catch (Throwable t) {
                            lastError = "muxer.stop 失败: " + t;
                            Log.w(TAG, "close muxer.stop 失败: " + t);
                        }
                    }
                }
            } finally {
                try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
                muxer = null;
                try { if (encoder != null) encoder.stop(); } catch (Throwable ignored) { }
                try { if (encoder != null) encoder.release(); } catch (Throwable ignored) { }
                encoder = null;
            }

            // 4) 落盘 / 隔离
            if (writer != null) {
                boolean ok = stopOk && !aborted && writeFailures == 0
                        && writtenBytes > SafeMp4Writer.MIN_VALID_BYTES;
                try {
                    boolean fin = writer.finalize(ok);
                    if (fin) result = writer.lastFinalSize();
                } catch (Throwable t) {
                    lastError = "finalize 失败: " + t;
                    Log.w(TAG, lastError);
                }
            }
            lastClosedSize = result;
            Log.i(TAG, "close: " + currentSegmentName + " result=" + result + " stopOk=" + stopOk
                    + " aborted=" + aborted + " payload=" + writtenBytes + " eos=" + eosSeen
                    + " attempts=" + statAttempts + " fed=" + statFed + " empty=" + statEmpty
                    + " noBuf=" + statNoInputBuf + " inNull=" + statInNull
                    + " fallback=" + statFallback);
            return result;
        }
    }

    @Override
    public long currentBytes() {
        synchronized (lock) {
            return writtenBytes;
        }
    }

    /** 异常中断：直接隔离 .tmp（断电/崩溃兜底） */
    public void abort() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            ready = false;
            aborted = true;
            try { if (encoder != null) encoder.stop(); } catch (Throwable ignored) { }
            try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
            encoder = null;
            muxer = null;
            if (writer != null) writer.abort();
            lastClosedSize = -1;
        }
    }

    /** 去掉 .mp4 后缀（SafeMp4Writer 会自己加 .mp4.tmp / .mp4） */
    private static String stripMp4(String name) {
        if (name != null && name.endsWith(".mp4")) {
            return name.substring(0, name.length() - 4);
        }
        return name == null ? "seg" : name;
    }

    /**
     * UYVY(4:2:2) → NV12(4:2:0)，写进复用的 {@link #nv12Scratch}。
     *
     * <p>UYVY 每行: U0 Y0 V0 Y1 U1 Y2 V1 Y3 ...；NV12: Y 平面(height 行) + UV 交错平面(height/2 行)。
     * stride 参数已处理（实测行 stride=3840，有效宽 1280）。</p>
     */
    private byte[] uyvyToNv12Locked(byte[] src, int width, int height, int stride) {
        if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) return null;
        int srcStride = stride > 0 ? stride : width * 2;
        if (src == null || src.length < srcStride * height) return null;

        int ySize = width * height;
        int uvSize = width * height / 2;
        int need = ySize + uvSize;
        if (nv12Scratch == null || nv12Scratch.length != need) {
            nv12Scratch = new byte[need];
        }
        byte[] out = nv12Scratch;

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
