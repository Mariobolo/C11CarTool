package com.c11.cartool.rec;

/**
 * 录制控制器（[v0.3.38]）—— 把 QCarCam 帧流与录制逻辑串起来。
 *
 * <h3>职责</h3>
 * <ol>
 *   <li>接收 {@link QCarCamJni} 的帧回调</li>
 *   <li>做运动/异常检测，驱动 {@link RecordingStateMachine}</li>
 *   <li>按 {@link RecordingConfig} 分段</li>
 *   <li>每段结束前用 {@link RecordingQuotaManager} 决策是否可继续</li>
 * </ol>
 *
 * <h3>当前状态</h3>
 * <ul>
 *   <li>✅ 帧回调 → 状态机 → 配额决策 链路已通</li>
 *   <li>✅ 运动检测（帧差法）已实现，纯 Java 可自测</li>
 *   <li>⚠ 帧数据写入 MP4（MediaCodec/MediaMuxer）待实机</li>
 *   <li>⚠ 帧格式（UYVY）与 stride 待实机标定</li>
 * </ul>
 */
public final class RecordingController implements QCarCamJni.FrameCallback,
        QCarCamJni.ErrorCallback {

    private static final String TAG = "RecCtrl";

    /** 帧写入器（由上层注入；实机接入 MediaCodec 后实现） */
    public interface FrameSink {
        /**
         * 开始一段新文件。
         *
         * <p>[v0.3.41] 断电安全要求：实现方应配合
         * {@link SafeMp4Writer} 的语义——写文件先落
         * {@code <name>.mp4.tmp}，{@link #close()} 里调 {@code muxer.stop()}
         * 拿到 moov 后 rename 成 {@code <name>.mp4}，失败则隔离成
         * {@code <name>.mp4.broken}。启动时用
         * {@link SafeMp4Writer#sweepOrphans(java.io.File)} 清理残留。
         * 详见 {@link SafeMp4Writer} 的断电保护设计。</p>
         */
        boolean open(String segmentName, int width, int height, int fps);
        /** 写入一帧 */
        void write(byte[] data, int width, int height, int stride, long tsNanos);
        /**
         * 结束当前文件，返回文件大小（字节）；失败返回 -1。
         *
         * <p>[v0.3.41] 断电安全：本方法即 SafeMp4Writer 的
         * {@code finalize()} 语义——必须先 {@code muxer.stop()} 拿到 moov，
         * 再 flush + fsync + rename。若 muxer.stop() 失败，返回 -1 且
         * 隔离成 .broken，绝不返回一个"看似成功但无法播放"的文件。</p>
         */
        long close();
        /** 当前已写入字节数（用于配额预判） */
        long currentBytes();
    }

    /** 事件回调（供 UI） */
    public interface Listener {
        void onState(String state, String reason);
        void onSegmentDone(String name, long bytes);
        void onError(String msg);
    }

    private final RecordingStateMachine sm = new RecordingStateMachine();
    private final MotionDetector detector = new MotionDetector();

    private FrameSink sink;
    private Listener listener;

    /** 当前片段开始时间 */
    private long segmentStartMs = 0;
    /** 当前片段序号 */
    private int segmentIndex = 0;
    /** 当前片段名 */
    private String currentName = "";

    /** 已录制片段列表（供配额决策） */
    private final java.util.List<RecordingQuotaManager.Segment> history =
            new java.util.ArrayList<RecordingQuotaManager.Segment>();

    /** 存储总容量（字节），由上层注入 */
    private long totalBytes = 0;
    /** 当前已用（字节），由上层注入 */
    private long usedBytes = 0;

    public RecordingController() {
        sm.setListener(new RecordingStateMachine.Listener() {
            public void onStateChanged(RecordingStateMachine.State st,
                                       RecordingStateMachine.Mode mode, String reason) {
                if (listener != null) {
                    listener.onState(st.name() + (mode == RecordingStateMachine.Mode.DETAILED
                            ? "/DETAILED" : ""), reason);
                }
            }
        });
    }

    public void setFrameSink(FrameSink s) { this.sink = s; }
    public void setListener(Listener l) { this.listener = l; }
    public void setStorage(long totalBytes, long usedBytes) {
        this.totalBytes = totalBytes;
        this.usedBytes = usedBytes;
    }

    public RecordingStateMachine stateMachine() { return sm; }

    // ══════════════════════════════════════════════════════════
    // 启停
    // ══════════════════════════════════════════════════════════

    /** 启动录制（含 QCarCam 初始化） */
    public boolean start(String libDir, int inputId, int bufferCount) {
        if (!sm.start()) {
            if (listener != null) listener.onError("无法开始录制（目录未选或空间不足）");
            return false;
        }
        if (!QCarCamJni.isAvailable()) {
            if (listener != null) listener.onError("JNI 不可用，降级到外部工具方案");
            return false;
        }
        QCarCamJni.setCallbacks(this, this);
        boolean ok = QCarCamJni.safeStart(libDir, inputId, bufferCount);
        if (!ok) {
            if (listener != null) listener.onError("QCarCam 启动失败");
            sm.stop();
            return false;
        }
        beginNewSegment(System.currentTimeMillis());
        return true;
    }

    /** 停止录制 */
    public void stop() {
        QCarCamJni.safeStop();
        finishCurrentSegment();
        sm.stop();
    }

    /**
     * [v0.3.41] 电源断电立即收尾的接入点。
     *
     * <p>由上层（录制常驻服务/开机自动化）每轮采集到 ACC 状态后调用，
     * 当检测到 ACC OFF 边沿时立即触发 {@link #stop()}，保证 SafeMp4Writer
     * 在 QNX 拔电前完成 finalize（写 moov + rename）。</p>
     *
     * <p>推荐用法（配合 {@link PowerStateWatcher}）：</p>
     * <pre>
     * PowerStateWatcher watcher = new PowerStateWatcher(new Listener() {
     *     public void onAccOff() { controller.stop(); }
     *     public void onAccOn()  { /* 可选：ACC ON 时按需重启录制 *&#47; }
     * });
     * // 每轮采集：watcher.feed(读取 camera_acc_sts 的值)
     * </pre>
     *
     * <p>⚠ 接入前提：录制链路实机跑通后（QCarCam 标定 B6 完成）再接，
     * 现在 controller.start() 的参数仍是占位值。</p>
     *
     * @param accRaw settings global camera_acc_sts 的整数值（-1=读不到）
     */
    public void feedPowerState(int accRaw) {
        if (watcher == null) return;
        watcher.feed(accRaw);
    }

    /** 电源监听器（由上层注入；null 表示未启用断电收尾） */
    public void setPowerWatcher(PowerStateWatcher w) { this.watcher = w; }
    private volatile PowerStateWatcher watcher = null;

    // ══════════════════════════════════════════════════════════
    // 帧回调
    // ══════════════════════════════════════════════════════════

    @Override
    public void onFrame(int inputId, byte[] data, int width, int height,
                        int stride, long timestampNanos, long frameSeq) {
        if (!sm.isRecording()) return;

        long nowMs = timestampNanos / 1_000_000L;

        // 1) 运动/异常检测 → 驱动状态机（决定是否切详细录制）
        boolean abnormal = detector.isAbnormal(data, width, height, stride);
        sm.onFrame(abnormal, nowMs);

        // 2) 分段：超时则切新片段
        if (nowMs - segmentStartMs >= RecordingConfig.SEGMENT_MS) {
            finishCurrentSegment();
            if (!beginNewSegment(nowMs)) {
                // 空间不足，已由 beginNewSegment 处理停止
                return;
            }
        }

        // 3) 写入当前片段
        if (sink != null) {
            sink.write(data, width, height, stride, timestampNanos);
        }
    }

    @Override
    public void onError(int code, String message) {
        if (listener != null) listener.onError("QCarCam 错误 " + code + ": " + message);
    }

    // ══════════════════════════════════════════════════════════
    // 分段管理
    // ══════════════════════════════════════════════════════════

    /** 开始新片段（含配额预判） */
    private boolean beginNewSegment(long nowMs) {
        long estimate = RecordingConfig.segmentBytesDriving();

        // 配额决策
        RecordingQuotaManager.Decision d = RecordingQuotaManager.decide(
                history, totalBytes, usedBytes, estimate, sm.getQuotaPercent());

        if (!d.canRecord) {
            sm.onNoSpace(d.stopReason);
            if (listener != null) listener.onError(d.stopReason);
            return false;
        }

        // 执行删除决策（由上层实际删文件；这里只更新统计）
        for (RecordingQuotaManager.Segment s : d.toDelete) {
            history.remove(s);
            usedBytes -= s.sizeBytes;
        }

        segmentIndex++;
        currentName = RecordingConfig.segmentName(nowMs, segmentIndex);
        segmentStartMs = nowMs;

        if (sink != null) {
            boolean ok = sink.open(currentName, RecordingConfig.WIDTH,
                    RecordingConfig.HEIGHT,
                    sm.isDetailed() ? RecordingConfig.FPS_DRIVING
                                    : RecordingConfig.FPS_DRIVING);
            if (!ok) {
                if (listener != null) listener.onError("无法创建录制文件: " + currentName);
                return false;
            }
        }
        if (listener != null) listener.onSegmentDone(currentName, 0);
        return true;
    }

    /** 结束当前片段 */
    private void finishCurrentSegment() {
        if (sink == null || currentName.isEmpty()) return;
        long size = sink.close();
        if (size > 0) {
            history.add(new RecordingQuotaManager.Segment(currentName, size, segmentStartMs));
            usedBytes += size;
            if (listener != null) listener.onSegmentDone(currentName, size);
        }
        currentName = "";
    }

    /** 已有片段数（测试用） */
    public int segmentCount() { return history.size(); }

}
