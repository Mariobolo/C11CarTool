package com.c11.dvr.rec;

import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 录制控制器 —— 把 QCarCam 帧流与录制逻辑串起来。
 *
 * <h3>[2026-12-16 A 录制内核重构]</h3>
 * <ul>
 *   <li><b>每路独立 Channel</b>：单路/多路统一为 {@code Map<inputId, Channel>}，
 *       各自持有 sink、当前段名、首帧时间戳，互不干扰（旧实现多路会误触发单路切段）。</li>
 *   <li><b>时间基准统一</b>：切段判断只用帧时间戳（native CLOCK_MONOTONIC 纳秒），
 *       墙上时钟只用于生成文件名（旧实现 start 用 currentTimeMillis 设起点、onFrame 用
 *       单调时钟比较 → 差值恒负 → 单路永不切段）。</li>
 *   <li><b>首帧懒开段</b>：第一帧到达才 open sink 并以该帧时间戳为段起点；
 *       若相机无帧不会留下空文件。</li>
 *   <li><b>IDR 切段</b>：段时长到达后调用 {@link FrameSink#requestRotate} ARM，
 *       由 sink 在下一个 IDR 输出处完成旧段落盘 + 新段开始（见 MediaCodecFrameSink）；
 *       sink 不支持/已损坏时退回同步 close+open。</li>
 *   <li><b>重启后历史重建</b>：{@link #rebuildHistoryFromDir(File)} 扫描目录旧成品，
 *       配额/清理器据此轮换旧文件（旧实现 history 仅进程内累积 → 旧文件永不删）。</li>
 * </ul>
 */
public final class RecordingController implements QCarCamJni.FrameCallback,
        QCarCamJni.ErrorCallback {

    private static final String TAG = "RecCtrl";

    /** 帧写入器（由上层注入；MediaCodecFrameSink 为唯一实现） */
    public interface FrameSink {
        /** 开始一段新文件。实现方应配合 SafeMp4Writer 的 .tmp/.broken 语义。 */
        boolean open(String segmentName, int width, int height, int fps);
        /** 写入一帧；tsNanos 为帧采集单调时间戳（纳秒） */
        void write(byte[] data, int width, int height, int stride, long tsNanos);
        /** 结束当前文件，返回落盘后的实际文件大小（字节）；失败/隔离返回 -1 */
        long close();
        /** 当前已写入字节数（负载，用于诊断） */
        long currentBytes();

        /** [2026-12-16 A] 运行时视频参数（码率/关键帧间隔）；默认忽略 */
        default void setVideoParams(int bitrateBps, int iFrameSec) { }

        /** [2026-12-16 D1] 是否支持帧就绪直写（native 直接写入编码器输入 direct buffer） */
        default boolean supportsDirect() { return false; }

        /**
         * [2026-12-16 D1] 帧就绪直写：在 native 采集线程回调内同步把当前帧转 NV12 写入编码器输入。
         * 仅当 {@link #supportsDirect()} 返回 true 且 native directMode 已开启时由 controller 调用。
         * @return true=已喂入编码器；false=本帧被丢弃（无输入 buffer/未就绪/已中止）
         */
        default boolean writeDirect(int inputId, int width, int height, int stride, long tsNanos) {
            return false;
        }

        /**
         * [2026-12-16 A] 请求在下一个 IDR 输出处切到 nextSegmentName。
         * 只 ARM 不阻塞；真正 swap 由 sink 在输出 drain 时完成并回调。
         * @return true=已受理；false=不支持/已损坏/已有待处理切段 → controller 走 close+open 兜底
         */
        default boolean requestRotate(String nextSegmentName, RotateCallback cb) { return false; }

        /** 切段完成回调（在 sink 的写帧线程内触发，回调里不要反向调用 sink） */
        interface RotateCallback {
            void onSegmentRotated(String oldSegmentName, long oldBytes, String newSegmentName);
        }
    }

    /** 事件回调（供 UI/日志） */
    public interface Listener {
        void onState(String state, String reason);
        void onSegmentDone(String name, long bytes);
        void onError(String msg);
    }

    /** 单路录制通道 */
    private static final class Channel {
        final int inputId;
        final FrameSink sink;
        volatile String segmentName;      // 当前段名；null=尚未开段
        volatile long segmentStartNs;     // 当前段首帧的单调时间戳（ns）
        volatile long lastFrameNs;        // 最近一帧的单调时间戳
        volatile long frames;
        volatile boolean rotating;        // 已 ARM 等 IDR
        volatile String pendingName;      // ARM 时预定的下一段名

        Channel(int inputId, FrameSink sink) {
            this.inputId = inputId;
            this.sink = sink;
        }
    }

    private final RecordingStateMachine sm = new RecordingStateMachine();
    private final MotionDetector detector = new MotionDetector();
    private final Map<Integer, Channel> channels = new ConcurrentHashMap<Integer, Channel>();

    private Listener listener;

    // ── 运行时参数（由 RecordService/设置注入）──
    private volatile long segmentMs = RecordingConfig.SEGMENT_MS;
    private volatile int videoFps = RecordingConfig.FPS_DRIVING;
    private volatile int videoBitrate = RecordingConfig.BITRATE_DRIVING;
    private volatile int videoIFrameSec = RecordingConfig.IFRAME_SEC;
    private volatile int videoWidth = RecordingConfig.WIDTH;
    private volatile int videoHeight = RecordingConfig.HEIGHT;
    /** [D1] true=允许 native 直写模式（默认 true；调试 extra direct=0 可关，用于 A/B 对照） */
    private volatile boolean directRequested = true;
    private volatile boolean usingDirect = false;

    // ── 存储统计 ──
    private volatile long totalBytes = 0;
    /** [0.1.0-rc.5 M2] 最近一次收到帧的 elapsedRealtime ms（看门狗用） */
    private volatile long lastFrameElapsedMs = 0L;
    public long lastFrameElapsedMs() { return lastFrameElapsedMs; }
    /** 录制目录内成品总大小（字节） */
    private volatile long usedBytes = 0;
    private volatile File recordDir = null;

    /** 已录制片段（含启动时扫描到的旧成品），供统计/诊断 */
    private final List<RecordingQuotaManager.Segment> history =
            new ArrayList<RecordingQuotaManager.Segment>();
    private final Object historyLock = new Object();

    private final AtomicInteger nameSeq = new AtomicInteger(0);

    // ── 兼容旧接口的 sink 注入 ──
    private volatile FrameSink primarySink;
    private final Map<Integer, FrameSink> multiSinks = new ConcurrentHashMap<Integer, FrameSink>();

    public RecordingController() {
        sm.setListener(new RecordingStateMachine.Listener() {
            public void onStateChanged(RecordingStateMachine.State st,
                                       RecordingStateMachine.Mode mode, String reason) {
                Listener l = listener;
                if (l != null) {
                    try {
                        l.onState(st.name() + (mode == RecordingStateMachine.Mode.DETAILED
                                ? "/DETAILED" : ""), reason);
                    } catch (Throwable ignored) { }
                }
            }
        });
    }

    public void setListener(Listener l) { this.listener = l; }

    /** 单路 sink（保持旧 API；多路请用 setFrameSinkFor） */
    public void setFrameSink(FrameSink s) { this.primarySink = s; }

    /** 多路：注入某一路的 FrameSink */
    public void setFrameSinkFor(int inputId, FrameSink sink) {
        multiSinks.put(inputId, sink);
    }

    /** [2026-12-16 A] 每次启动前清空旧的 sink 注入，避免上一次会话的残留映射 */
    public void resetFrameSinks() {
        multiSinks.clear();
        primarySink = null;
    }

    private FrameSink sinkFor(int inputId) {
        FrameSink s = multiSinks.get(inputId);
        if (s != null) return s;
        return primarySink;
    }

    // ══════════════════════════════════════════════════════════
    // 运行时参数
    // ══════════════════════════════════════════════════════════

    /** 分段时长（毫秒），运行时可设；默认 3 分钟 */
    public void setSegmentMs(long ms) {
        if (ms >= 10_000L) this.segmentMs = ms;
    }
    public long segmentMs() { return segmentMs; }

    /** 视频参数：帧率/码率/关键帧间隔（秒） */
    public void setVideoParams(int fps, int bitrateBps, int iFrameSec) {
        if (fps > 0) this.videoFps = fps;
        if (bitrateBps > 0) this.videoBitrate = bitrateBps;
        if (iFrameSec > 0) this.videoIFrameSec = iFrameSec;
    }
    public int videoFps() { return videoFps; }
    public int videoBitrate() { return videoBitrate; }

    /** [D1] 开关直写模式（下次 start 生效）；false 走旧 byte[] 路径，用于 A/B 对照 */
    public void setDirectEnabled(boolean enabled) { this.directRequested = enabled; }
    public boolean isUsingDirect() { return usingDirect; }

    // ══════════════════════════════════════════════════════════
    // 存储 / 历史
    // ══════════════════════════════════════════════════════════

    public void setStorage(long totalBytes, long usedBytes) {
        this.totalBytes = totalBytes;
        this.usedBytes = usedBytes;
    }

    /** 用 StatFs 刷新存储统计，并记下录制目录 */
    public void refreshStorage(File dir) {
        try {
            this.recordDir = dir;
            android.os.StatFs sf = new android.os.StatFs(dir.getAbsolutePath());
            long total = sf.getBlockCountLong() * sf.getBlockSizeLong();
            long avail = sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
            this.totalBytes = total;
            // 注意：这里的 usedBytes 是【录制目录自身】的成品总大小（由 rebuild/新增/删除维护），
            // 不再是整卷已用；整卷可用空间由 StorageJanitor 通过 StatFs 单独检查。
            try {
                this.usedBytes = dirSizeOfMp4(dir);
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            Log.w(TAG, "refreshStorage 失败: " + t);
        }
    }

    public long totalBytes() { return totalBytes; }
    public long usedBytes() { return usedBytes; }
    public File recordDir() { return recordDir; }

    /** 扫描录制目录，用已有成品重建 history（重启后旧文件也能参与配额轮换） */
    public void rebuildHistoryFromDir(File dir) {
        if (dir == null) return;
        this.recordDir = dir;
        List<RecordingQuotaManager.Segment> found = new ArrayList<RecordingQuotaManager.Segment>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName();
                if (!n.endsWith(SafeMp4Writer.SUFFIX_MP4)) continue;   // 排除 .mp4.tmp / .mp4.broken
                found.add(new RecordingQuotaManager.Segment(n, f.length(), f.lastModified()));
            }
        }
        Collections.sort(found, new Comparator<RecordingQuotaManager.Segment>() {
            public int compare(RecordingQuotaManager.Segment a, RecordingQuotaManager.Segment b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        long sum = 0;
        for (RecordingQuotaManager.Segment s : found) sum += s.sizeBytes;
        synchronized (historyLock) {
            history.clear();
            history.addAll(found);
        }
        this.usedBytes = sum;
        Log.i(TAG, "历史重建: " + found.size() + " 个成品, 共 " + sum + " B");
    }

    /** 外部清理器删除成品后同步内存账本 */
    public void onFilesDeleted(List<String> names) {
        if (names == null || names.isEmpty()) return;
        synchronized (historyLock) {
            for (String n : names) {
                for (int i = history.size() - 1; i >= 0; i--) {
                    RecordingQuotaManager.Segment s = history.get(i);
                    if (s.name.equals(n)) {
                        history.remove(i);
                        usedBytes = Math.max(0, usedBytes - s.sizeBytes);
                        break;
                    }
                }
            }
        }
    }

    private static long dirSizeOfMp4(File dir) {
        long sum = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(SafeMp4Writer.SUFFIX_MP4)) sum += f.length();
        }
        return sum;
    }

    /** 当前正在写的成品名集合（清理器保护这些文件不被删） */
    public java.util.Set<String> activeSegmentNames() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        for (Channel ch : channels.values()) {
            String n = ch.segmentName;
            if (n != null && !n.isEmpty()) out.add(n);
        }
        return out;
    }

    /** 每路最近一帧的单调时间戳（ns）；没有通道返回 -1（供看门狗使用） */
    public long lastFrameNs(int inputId) {
        Channel ch = channels.get(inputId);
        return ch == null ? -1L : ch.lastFrameNs;
    }

    public RecordingStateMachine stateMachine() { return sm; }

    // ══════════════════════════════════════════════════════════
    // 启停
    // ══════════════════════════════════════════════════════════

    /** 启动单路录制 */
    public boolean start(String libDir, int inputId, int bufferCount) {
        return startInternal(libDir, new int[]{ inputId }, bufferCount) > 0;
    }

    /**
     * 同时录制多路：底层走 QCarCamJni.safeStartMulti，每路独立 FrameSink。
     * @return 实际成功启动的路数（0=全失败）
     */
    public int startMulti(String libDir, int[] inputIds, int bufferCount) {
        return startInternal(libDir, inputIds, bufferCount);
    }

    private synchronized int startInternal(String libDir, int[] inputIds, int bufferCount) {
        if (inputIds == null || inputIds.length == 0) return 0;
        if (!sm.start()) {
            notifyError("无法开始录制（目录未选或空间不足）");
            return 0;
        }
        if (!QCarCamJni.isAvailable()) {
            notifyError("JNI 不可用");
            sm.stop();
            return 0;
        }
        for (int id : inputIds) {
            if (sinkFor(id) == null) {
                notifyError("cam" + id + " 未注入 FrameSink");
                sm.stop();
                return 0;
            }
        }
        QCarCamJni.setCallbacks(this, this);
        // [D1] 决定本次会话是否走 native 直写（所有路 sink 支持 + native 设置成功）
        boolean useDirect = directRequested;
        if (useDirect) {
            for (int id : inputIds) {
                if (!sinkFor(id).supportsDirect()) { useDirect = false; break; }
            }
        }
        if (useDirect) {
            try {
                QCarCamJni.setDirectMode(true);
            } catch (Throwable t) {
                Log.w(TAG, "setDirectMode(true) 失败，回退 byte[] 模式: " + t);
                useDirect = false;
            }
        }
        if (!useDirect) {
            try { QCarCamJni.setDirectMode(false); } catch (Throwable ignored) { }
        }
        usingDirect = useDirect;
        int[] opened;
        if (inputIds.length == 1) {
            boolean ok = QCarCamJni.safeStart(libDir, inputIds[0], bufferCount);
            opened = ok ? new int[]{ inputIds[0] } : new int[0];
        } else {
            opened = QCarCamJni.safeStartMulti(libDir, inputIds, bufferCount);
        }
        if (opened == null || opened.length == 0) {
            notifyError("QCarCam 启动失败");
            sm.stop();
            return 0;
        }
        channels.clear();
        lastFrameElapsedMs = SystemClock.elapsedRealtime(); // M2 看门狗起点：启动后无帧也会触发
        for (int id : opened) {
            FrameSink s = sinkFor(id);
            s.setVideoParams(videoBitrate, videoIFrameSec);
            channels.put(id, new Channel(id, s));
        }
        Listener l = listener;
        if (l != null) {
            try {
                l.onState("RECORDING", (opened.length > 1 ? "多路录制 " : "录制 ")
                        + opened.length + " 路");
            } catch (Throwable ignored) { }
        }
        Log.i(TAG, "start OK: " + opened.length + " 路, segmentMs=" + segmentMs
                + " fps=" + videoFps + " bitrate=" + videoBitrate
                + " direct=" + usingDirect);
        return opened.length;
    }

    /** 停止录制：先停 native（join 采集线程），再逐路 finalize */
    public void stop() {
        try { QCarCamJni.safeStop(); } catch (Throwable t) { Log.w(TAG, "safeStop 异常: " + t); }
        finishAllChannels();
        sm.stop();
    }

    private void finishAllChannels() {
        for (Channel ch : new ArrayList<Channel>(channels.values())) {
            finishChannel(ch);
        }
        channels.clear();
    }

    private void finishChannel(Channel ch) {
        String name = ch.segmentName;
        if (name == null) return;
        long size = -1;
        long t0 = System.currentTimeMillis();
        try {
            size = ch.sink.close();
        } catch (Throwable t) {
            Log.w(TAG, "cam" + ch.inputId + " close 异常: " + t);
        }
        long cost = System.currentTimeMillis() - t0;
        ch.segmentName = null;
        ch.rotating = false;
        ch.pendingName = null;
        if (size > 0) {
            addHistory(name, size, ch.segmentStartNs);
            Listener l = listener;
            if (l != null) {
                try { l.onSegmentDone(name, size); } catch (Throwable ignored) { }
            }
            Log.i(TAG, "分段完成 cam" + ch.inputId + " " + name + " " + size + "B closeMs=" + cost);
        } else {
            Log.w(TAG, "收尾未产出成品 cam" + ch.inputId + " " + name + " result=" + size + " closeMs=" + cost);
        }
    }

    /**
     * 兼容旧接口：[v0.3.41] 电源断电立即收尾接入点。由上层每轮喂 ACC 状态；
     * 注：2026-12-16 用户定调录像不涉及 ACC，默认不启用（ignoreAcc=true）。
     */
    public void feedPowerState(int accRaw) {
        if (watcher == null) return;
        watcher.feed(accRaw);
    }

    public void setPowerWatcher(PowerStateWatcher w) { this.watcher = w; }
    private volatile PowerStateWatcher watcher = null;

    // ══════════════════════════════════════════════════════════
    // 帧回调（native 采集线程）
    // ══════════════════════════════════════════════════════════

    @Override
    public void onFrame(int inputId, byte[] data, int width, int height,
                        int stride, long timestampNanos, long frameSeq) {
        if (!sm.isRecording()) return;
        Channel ch = channels.get(inputId);
        if (ch == null || data == null) return;
        lastFrameElapsedMs = SystemClock.elapsedRealtime();

        // 帧时间戳为 native CLOCK_MONOTONIC 纳秒；个别异常值兜底用 nanoTime
        long nowNs = timestampNanos > 0 ? timestampNanos : System.nanoTime();
        handleFrame(ch, nowNs, width, height, stride, timestampNanos, data, null);
    }

    /**
     * [2026-12-16 D1 零拷贝] 帧就绪回调：不再有 byte[] 整帧；运动检测用 native 采好的 256B 网格，
     * 写帧走 {@link FrameSink#writeDirect}（native 直接转 NV12 写入编码器输入 direct buffer）。
     */
    @Override
    public void onFrameDirect(int inputId, int width, int height, int stride,
                              long timestampNanos, long frameSeq, byte[] lumaGrid) {
        if (!sm.isRecording()) return;
        Channel ch = channels.get(inputId);
        if (ch == null) return;
        lastFrameElapsedMs = SystemClock.elapsedRealtime();
        long nowNs = timestampNanos > 0 ? timestampNanos : System.nanoTime();
        handleFrame(ch, nowNs, width, height, stride, timestampNanos, null, lumaGrid);
    }

    /** 单帧公共处理（旧 byte[] 路径与 D1 直写路径共用） */
    private void handleFrame(Channel ch, long nowNs, int width, int height, int stride,
                             long timestampNanos, byte[] data, byte[] lumaGrid) {
        final int inputId = ch.inputId;
        ch.lastFrameNs = nowNs;
        ch.frames++;
        try {
            // 1) 运动/异常检测 → 驱动状态机（保留原有行为）
            boolean abnormal = (lumaGrid != null)
                    ? detector.isAbnormalGrid(lumaGrid)
                    : detector.isAbnormal(data, width, height, stride);
            sm.onFrame(abnormal, nowNs / 1_000_000L);

            // 2) 首帧懒开段
            if (ch.segmentName == null) {
                if (!openChannelSegment(ch, nowNs)) return;
            }

            // 3) 切段判定：只用单调帧时间戳（每路独立）
            if (!ch.rotating && nowNs - ch.segmentStartNs >= segmentMs * 1_000_000L) {
                final Channel fch = ch;
                String next = nextSegmentName(inputId);
                boolean armed = false;
                try {
                    armed = ch.sink.requestRotate(next, new FrameSink.RotateCallback() {
                        @Override
                        public void onSegmentRotated(String oldName, long oldBytes, String newName) {
                            onChannelRotated(fch, oldName, oldBytes, newName);
                        }
                    });
                } catch (Throwable t) {
                    Log.w(TAG, "requestRotate 异常: " + t);
                }
                if (armed) {
                    ch.rotating = true;
                    ch.pendingName = next;
                } else {
                    // sink 不支持/已损坏 → 同步 close + open 兜底
                    fallbackRotate(ch, next, nowNs);
                }
            }

            // 4) 写入本路当前段（D1：native 直写编码器输入；旧：byte[] + Java 转换）
            if (lumaGrid != null) {
                ch.sink.writeDirect(inputId, width, height, stride, timestampNanos);
            } else {
                ch.sink.write(data, width, height, stride, timestampNanos);
            }
            // 5) [自愈] 写入/切段过程中 sink 判定损坏 → 立即隔离旧段，下一帧重建 sink
            if (isSinkAborted(ch.sink)) {
                Log.e(TAG, "cam" + ch.inputId + " sink 损坏(aborted)，隔离当前段并重建");
                try { ch.sink.close(); } catch (Throwable ignored) { }
                ch.segmentName = null;
                ch.rotating = false;
                ch.pendingName = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "onFrame cam" + inputId + " 异常: " + t);
            notifyError("cam" + inputId + " 写帧异常: " + t);
        }
    }

    @Override
    public void onError(int code, String message) {
        notifyError("QCarCam 错误 " + code + ": " + message);
    }

    private void notifyError(String msg) {
        Listener l = listener;
        if (l != null) {
            try { l.onError(msg); } catch (Throwable ignored) { }
        }
    }

    private static boolean isSinkAborted(FrameSink s) {
        return (s instanceof MediaCodecFrameSink) && ((MediaCodecFrameSink) s).isAborted();
    }

    // ══════════════════════════════════════════════════════════
    // 分段管理
    // ══════════════════════════════════════════════════════════

    private String nextSegmentName(int inputId) {
        return RecordingConfig.segmentName(inputId, System.currentTimeMillis(), nameSeq.incrementAndGet());
    }

    /** 首帧到达时打开第一段 */
    private boolean openChannelSegment(Channel ch, long firstFrameNs) {
        String name = nextSegmentName(ch.inputId);
        return openChannelSegmentNamed(ch, name, firstFrameNs);
    }

    private boolean openChannelSegmentNamed(Channel ch, String name, long firstFrameNs) {
        ch.sink.setVideoParams(videoBitrate, videoIFrameSec);
        boolean ok = false;
        String err = "";
        try {
            ok = ch.sink.open(name, videoWidth, videoHeight, videoFps);
            if (!ok && ch.sink instanceof MediaCodecFrameSink) {
                err = ((MediaCodecFrameSink) ch.sink).lastError();
            }
        } catch (Throwable t) {
            err = String.valueOf(t);
        }
        if (!ok) {
            notifyError("cam" + ch.inputId + " 无法创建录制文件 " + name + " " + err);
            return false;
        }
        ch.segmentName = name;
        ch.segmentStartNs = firstFrameNs;
        ch.rotating = false;
        ch.pendingName = null;
        Log.i(TAG, "开始分段 cam" + ch.inputId + " " + name);
        Listener l = listener;
        if (l != null) {
            try { l.onState("RECORDING", "cam" + ch.inputId + " 开始分段 " + name); } catch (Throwable ignored) { }
        }
        return true;
    }

    /** sink 在 IDR 输出处完成 swap 后回调（capture 线程、sink 锁内） */
    private void onChannelRotated(Channel ch, String oldName, long oldBytes, String newName) {
        if (oldBytes > 0) {
            addHistory(oldName, oldBytes, ch.segmentStartNs);
            Listener l = listener;
            if (l != null) {
                try { l.onSegmentDone(oldName, oldBytes); } catch (Throwable ignored) { }
            }
            Log.i(TAG, "切段旧段完成 cam" + ch.inputId + " " + oldName + " " + oldBytes + "B");
        } else {
            Log.w(TAG, "切段旧段未产出成品 cam" + ch.inputId + " " + oldName + " result=" + oldBytes);
        }
        ch.rotating = false;
        ch.pendingName = null;
        boolean aborted = (ch.sink instanceof MediaCodecFrameSink)
                && ((MediaCodecFrameSink) ch.sink).isAborted();
        if (aborted) {
            // 新段建立失败 → 下一帧重新 open（open 会重建编码器/muxer）
            ch.segmentName = null;
            Log.w(TAG, "cam" + ch.inputId + " 新段 sink 处于损坏状态，下一帧重开");
            return;
        }
        ch.segmentName = newName;
        ch.segmentStartNs = ch.lastFrameNs;
        Log.i(TAG, "cam" + ch.inputId + " 已切到新段 " + newName);
        Listener l = listener;
        if (l != null) {
            try { l.onState("RECORDING", "cam" + ch.inputId + " 分段 " + newName); } catch (Throwable ignored) { }
        }
    }

    /** 同步兜底切段：close 旧段 → open 新段（sink 不支持 IDR 切段或已损坏时） */
    private void fallbackRotate(Channel ch, String next, long nowNs) {
        String oldName = ch.segmentName;
        long size = -1;
        try { size = ch.sink.close(); } catch (Throwable t) { Log.w(TAG, "兜底切段 close 异常: " + t); }
        ch.segmentName = null;
        ch.rotating = false;
        ch.pendingName = null;
        if (size > 0) {
            addHistory(oldName, size, ch.segmentStartNs);
            Listener l = listener;
            if (l != null) {
                try { l.onSegmentDone(oldName, size); } catch (Throwable ignored) { }
            }
        }
        // 下一帧会重新 open；这里直接用预定名开段，避免丢这一帧
        openChannelSegmentNamed(ch, next, nowNs);
    }

    private void addHistory(String name, long size, long startNs) {
        synchronized (historyLock) {
            history.add(new RecordingQuotaManager.Segment(name, size,
                    startNs > 0 ? startNs / 1_000_000L : System.currentTimeMillis()));
            while (history.size() > 5000) history.remove(0);
        }
        usedBytes += size;
    }

    /** 已有片段数（测试/诊断） */
    public int segmentCount() {
        synchronized (historyLock) { return history.size(); }
    }

    /** 历史副本（诊断） */
    public List<RecordingQuotaManager.Segment> historySnapshot() {
        synchronized (historyLock) { return new ArrayList<RecordingQuotaManager.Segment>(history); }
    }
}
