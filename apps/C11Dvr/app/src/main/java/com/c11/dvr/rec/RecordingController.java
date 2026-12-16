package com.c11.dvr.rec;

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
    /** [2026-12-16] 录制目录，配额决策命中时真正删除磁盘上的最早片段 */
    private java.io.File recordDir = null;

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

    /**
     * [2026-12-16 修复] 用 StatFs 刷新存储统计。
     * 之前 setStorage 从未被调用 → totalBytes=0 → quota=0 →
     * RecordingQuotaManager.decide 永远判定“已有视频仅 N 个…停止录制”。
     */
    public void refreshStorage(java.io.File dir) {
        try {
            this.recordDir = dir;
            android.os.StatFs sf = new android.os.StatFs(dir.getAbsolutePath());
            long total = sf.getBlockCountLong() * sf.getBlockSizeLong();
            long avail = sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
            setStorage(total, total - avail);
        } catch (Throwable t) {
            android.util.Log.w("C11Dvr", "refreshStorage 失败: " + t);
        }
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

    /**
     * [v0.3.49 ★多路录像] 同时录制多路摄像头（行车记录/哨兵的核心需求）。
     *
     * <p>与单路 {@link #start(String, int, int)} 的区别：</p>
     * <ul>
     *   <li>底层走 {@link QCarCamJni#safeStartMulti}，序列 open 后统一 start</li>
     *   <li>每路帧回调通过 {@code inputId} 区分，写入各自的分片文件</li>
     * </ul>
     *
     * <p>⚠ 每路需要独立的 FrameSink 实例（MediaCodec 编码器不能共享）。
     * 由 {@link #setMultiFrameSink} 注入 {@code Map<Integer, FrameSink>}。</p>
     *
     * @param inputIds 要录的 inputId 列表
     * @return 实际成功启动的路数（0=全失败）
     */
    public int startMulti(String libDir, int[] inputIds, int bufferCount) {
        if (!sm.start()) {
            if (listener != null) listener.onError("无法开始录制（目录未选或空间不足）");
            return 0;
        }
        if (!QCarCamJni.isAvailable()) {
            if (listener != null) listener.onError("JNI 不可用");
            return 0;
        }
        QCarCamJni.setCallbacks(this, this);
        int[] opened = QCarCamJni.safeStartMulti(libDir, inputIds, bufferCount);
        if (opened == null || opened.length == 0) {
            if (listener != null) listener.onError("QCarCam 多路启动失败");
            sm.stop();
            return 0;
        }
        // 为每一路建立独立分片
        for (int id : opened) {
            beginSegmentFor(id, System.currentTimeMillis());
        }
        if (listener != null) {
            listener.onState("RECORDING", "多路录制 " + opened.length + " 路");
        }
        return opened.length;
    }

    /** [v0.3.49] 每路的 FrameSink 映射（多路录制时由上层注入） */
    private final java.util.Map<Integer, FrameSink> multiSinks =
            new java.util.concurrent.ConcurrentHashMap<Integer, FrameSink>();

    /** [v0.3.49] 每路当前分片名 */
    private final java.util.Map<Integer, String> multiNames =
            new java.util.concurrent.ConcurrentHashMap<Integer, String>();

    /** [v0.3.49] 每路分片开始时间 */
    private final java.util.Map<Integer, Long> multiStartMs =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();

    /** [v0.3.49] 注入某一路的 FrameSink（多路录制用） */
    public void setFrameSinkFor(int inputId, FrameSink sink) {
        multiSinks.put(inputId, sink);
    }

    /** [v0.3.49] 为某一路开新分片 */
    private void beginSegmentFor(int inputId, long nowMs) {
        FrameSink sink = multiSinks.get(inputId);
        if (sink == null) return;
        segmentIndex++;
        String name = "cam" + inputId + "_" + segmentIndex + "_" + nowMs;
        boolean ok = sink.open(name, RecordingConfig.WIDTH,
                RecordingConfig.HEIGHT, RecordingConfig.FPS_DRIVING);
        if (ok) {
            multiNames.put(inputId, name);
            multiStartMs.put(inputId, nowMs);
        } else {
            if (listener != null) listener.onError("cam" + inputId + " 无法创建录制文件");
        }
    }

    /** [v0.3.49] 结束某一路的分片（finalize + 记账） */
    private void finishSegmentFor(int inputId) {
        FrameSink sink = multiSinks.get(inputId);
        String name = multiNames.get(inputId);
        if (sink == null || name == null) return;
        long size = sink.close();
        if (size > 0) {
            history.add(new RecordingQuotaManager.Segment(name, size,
                    multiStartMs.containsKey(inputId) ? multiStartMs.get(inputId) : 0));
            usedBytes += size;
            if (listener != null) listener.onSegmentDone(name, size);
        }
        multiNames.remove(inputId);
    }

    /** [v0.3.49] 结束所有多路分片（stop 时调用） */
    private void finishAllMultiSegments() {
        for (Integer id : new java.util.ArrayList<Integer>(multiNames.keySet())) {
            finishSegmentFor(id);
        }
    }

    /** 停止录制 */
    public void stop() {
        QCarCamJni.safeStop();
        finishAllMultiSegments();   // [v0.3.49] 多路分片全部 finalize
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
        // [v0.3.49 多路] 若该路有独立 sink，写对应文件；否则走单路 sink
        FrameSink ms = multiSinks.get(inputId);
        if (ms != null) {
            // 多路模式：本路独立分段
            Long st = multiStartMs.get(inputId);
            if (st != null && nowMs - st >= RecordingConfig.SEGMENT_MS) {
                finishSegmentFor(inputId);
                beginSegmentFor(inputId, nowMs);
            }
            ms.write(data, width, height, stride, timestampNanos);
            return;
        }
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
            // [2026-12-16 修复] 之前只从内存 history 移除、从不删磁盘文件 →
            // 配额形同虚设，磁盘会一直涨满。这里真正删掉最早片段（含残留 .tmp/.broken）。
            boolean deleted = true;
            if (recordDir != null) {
                java.io.File f = new java.io.File(recordDir, s.name);
                if (f.exists()) deleted = f.delete();
                // 顺带清可能存在的半成品/隔离文件
                String stem = s.name.endsWith(".mp4")
                        ? s.name.substring(0, s.name.length() - 4) : s.name;
                new java.io.File(recordDir, stem + SafeMp4Writer.SUFFIX_TMP).delete();
                new java.io.File(recordDir, stem + SafeMp4Writer.SUFFIX_BROKEN).delete();
            }
            if (!deleted) {
                android.util.Log.w(TAG, "配额删除失败: " + s.name);
                // 删不掉就别从统计里抹掉，避免下次重复计数丢失
                continue;
            }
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
