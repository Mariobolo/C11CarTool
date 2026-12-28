package com.c11.dvr.rec;

/**
 * QCarCam 原生接口（[v0.3.38] JNI 框架层）。
 *
 * <h3>状态说明</h3>
 * 本类只定义<b>接口与调用流程</b>。核心参数（input 表、buffer 数量、格式枚举）
 * 需实机标定，标记为 {@code ⚠待标定}。
 *
 * <h3>为什么用 JNI 而不是外部 ELF</h3>
 * 现有 {@code QCarCamEngine} 通过 ProcessBuilder 调 cam_probe/xp_capture 跑批处理：
 * <ul>
 *   <li>无法拿实时帧流（只能录完再读文件）</li>
 *   <li>无法在录制中做运动检测 / 异常判定</li>
 *   <li>每次启动进程开销大</li>
 * </ul>
 * JNI 直调 {@code libais_client.so} 可拿到回调式帧流，CPU 占用更低（共享内存零拷贝）。
 *
 * <h3>调用流程</h3>
 * <pre>
 * initialize()         初始化 AIS
 * queryInputs()        查询可用 input 表        ⚠ 返回值语义待标定
 * open(inputId)        打开指定摄像头
 * setBuffers(count)    设置帧缓冲数量           ⚠ 数量待标定
 * start()              开始采集
 *   → onFrame(...)     帧回调（持续）
 * stop()               停止采集
 * close()              关闭
 * uninitialize()       释放
 * </pre>
 *
 * <h3>安全</h3>
 * 所有 native 调用包 try/catch；库缺失时 {@link #isAvailable()} 返回 false，
 * 上层自动降级到 ProcessBuilder 方案。
 */
public final class QCarCamJni {

    private static final String TAG = "QCarCamJni";

    /** 库是否加载成功 */
    private static volatile boolean sLoaded = false;
    /** 加载失败原因 */
    private static volatile String sLoadError = "";

    static {
        try {
            System.loadLibrary("qccamjni");
            sLoaded = true;
        } catch (Throwable t) {
            sLoadError = String.valueOf(t);
            sLoaded = false;
            android.util.Log.w(TAG, "qccamjni 加载失败（将降级到外部工具方案）: " + sLoadError);
        }
    }

    /** 原生库是否可用 */
    public static boolean isAvailable() { return sLoaded; }

    public static String loadError() { return sLoadError; }

    // ══════════════════════════════════════════════════════════
    // 帧回调
    // ══════════════════════════════════════════════════════════

    /**
     * 帧回调接口。
     * <p>回调在 native 采集线程，实现方需自行切线程处理 UI。</p>
     */
    public interface FrameCallback {
        /**
         * @param inputId   摄像头 input 编号
         * @param data      帧数据（UYVY 原始格式）⚠ 格式待标定
         * @param width     宽
         * @param height    高
         * @param stride    行跨度（字节）
         * @param timestampNanos 采集时间戳（纳秒）
         * @param frameSeq  帧序号（递增）
         */
        void onFrame(int inputId, byte[] data, int width, int height,
                     int stride, long timestampNanos, long frameSeq);

        /**
         * [2026-12-16 D1 零拷贝] 帧就绪通知（不携带 byte[] 帧数据）。
         *
         * <p>native 采集线程已把该路当前帧准备好；实现方应在本回调内同步调用
         * {@link QCarCamJni#nativeConvertFrameToNv12(int, java.nio.ByteBuffer, int, int, int)}
         * 把帧直写进编码器输入 buffer（回调返回后 native 立即 release_frame，帧失效）。
         * 默认实现回退到旧 byte[] 回调（由 native 侧 directMode=0 决定不走本回调）。</p>
         *
         * @param inputId 摄像头 input 编号
         * @param width   有效宽（1280）
         * @param height  有效高（960）
         * @param stride  行跨度（3840）
         * @param timestampNanos 采集时间戳（CLOCK_MONOTONIC ns）
         * @param frameSeq 帧序号
         * @param lumaGrid 16×16 亮度采样（256 字节，供 MotionDetector 使用；与旧采样坐标一致）
         */
        default void onFrameDirect(int inputId, int width, int height, int stride,
                                   long timestampNanos, long frameSeq, byte[] lumaGrid) { }
    }

    /** 错误回调 */
    public interface ErrorCallback {
        void onError(int code, String message);
    }

    private static volatile FrameCallback sFrameCb = null;
    private static volatile ErrorCallback sErrorCb = null;

    public static void setCallbacks(FrameCallback frameCb, ErrorCallback errorCb) {
        sFrameCb = frameCb;
        sErrorCb = errorCb;
    }

    /** 由 native 层调用（勿直接调用） */
    static void dispatchFrame(int inputId, byte[] data, int width, int height,
                              int stride, long tsNanos, long seq) {
        FrameCallback cb = sFrameCb;
        if (cb != null) {
            try {
                cb.onFrame(inputId, data, width, height, stride, tsNanos, seq);
            } catch (Throwable t) {
                android.util.Log.w(TAG, "帧回调异常: " + t);
            }
        }
    }

    /** 由 native 层调用（勿直接调用）：[D1] 帧就绪通知（无大 byte[]） */
    static void dispatchFrameDirect(int inputId, int width, int height, int stride,
                                    long tsNanos, long seq, byte[] lumaGrid) {
        FrameCallback cb = sFrameCb;
        if (cb != null) {
            try {
                cb.onFrameDirect(inputId, width, height, stride, tsNanos, seq, lumaGrid);
            } catch (Throwable t) {
                android.util.Log.w(TAG, "帧直写回调异常: " + t);
            }
        }
    }

    /** 由 native 层调用（勿直接调用） */
    static void dispatchError(int code, String msg) {
        ErrorCallback cb = sErrorCb;
        if (cb != null) {
            try {
                cb.onError(code, msg);
            } catch (Throwable t) {
                android.util.Log.w(TAG, "错误回调异常: " + t);
            }
        }
    }

    // ══════════════════════════════════════════════════════════
    // 生命周期（native 实现）
    // ══════════════════════════════════════════════════════════

    /**
     * 初始化 AIS。
     * @param libDir 含 libais_client.so / libuhab.so 的目录（dlopen 用）
     * @return 0=成功，负数=失败
     */
    public static native int initialize(String libDir);

    /**
     * 查询可用 input 表。
     * @return 每项 3 个 int：[inputId, 类型, 状态]  ⚠ 语义待标定
     */
    public static native int[] queryInputs();

    /**
     * 打开摄像头。
     * @param inputId input 编号（从 queryInputs 获取）  ⚠ 具体编号待标定
     * @return 0=成功
     */
    public static native int open(int inputId);

    /**
     * 设置帧缓冲。
     * @param bufferCount 缓冲数量  ⚠ 建议 4~8，待实机标定
     * @return 0=成功
     */
    public static native int setBuffers(int bufferCount);

    /** 开始采集（帧通过 dispatchFrame 回调） */
    public static native int start();

    /** 停止采集 */
    public static native int stop();

    /** 关闭当前摄像头 */
    public static native int close();

    /** 释放 AIS */
    public static native int uninitialize();

    /** 获取最近一次错误码 */
    public static native int lastError();

    /**
     * [2026-12-16 B] 某路距最近一次成功取帧的毫秒数（native CLOCK_MONOTONIC 计算）；
     * 该路尚未取到过帧返回 -1。供 Java 帧停滞看门狗使用。
     */
    public static native long lastFrameAgeMs(int inputId);

    /**
     * [2026-12-16 D1] 选择 native 采集回调模式：
     * true=帧就绪通知（onFrameDirect + nativeConvertFrameToNv12 直写编码器输入 buffer，零 byte[] 拷贝）；
     * false=旧 byte[] 回调（回退/A-B 对照）。必须在 start() 之前调用。
     */
    public static native int setDirectMode(boolean enabled);

    /**
     * [2026-12-16 D1] 把当前回调帧（UYVY）用 NEON 转成 NV12 直接写入 dst 的 direct 地址。
     * 只能在 {@link FrameCallback#onFrameDirect} 内、同一路采集线程上调用；返回 0=成功，负=失败。
     */
    public static native int nativeConvertFrameToNv12(int inputId, java.nio.ByteBuffer dst,
                                                      int width, int height, int stride);

    // ══════════════════════════════════════════════════════════
    // 高层封装：安全调用（自动处理未加载/异常）
    // ══════════════════════════════════════════════════════════

    /** 完整启动流程（安全版）。返回 true=已开始采集 */
    public static boolean safeStart(String libDir, int inputId, int bufferCount) {
        if (!sLoaded) return false;
        try {
            int r = initialize(libDir);
            if (r != 0) { android.util.Log.w(TAG, "initialize 失败: " + r); return false; }

            r = open(inputId);
            if (r != 0) { android.util.Log.w(TAG, "open(" + inputId + ") 失败: " + r);
                uninitialize(); return false; }

            r = setBuffers(bufferCount);
            if (r != 0) { android.util.Log.w(TAG, "setBuffers 失败: " + r);
                close(); uninitialize(); return false; }

            r = start();
            if (r != 0) { android.util.Log.w(TAG, "start 失败: " + r);
                close(); uninitialize(); return false; }

            return true;
        } catch (Throwable t) {
            android.util.Log.w(TAG, "safeStart 异常: " + t);
            return false;
        }
    }

    /** 完整停止流程（安全版） */
    public static void safeStop() {
        if (!sLoaded) return;
        try { stop(); } catch (Throwable ignored) { }
        try { close(); } catch (Throwable ignored) { }
        try { uninitialize(); } catch (Throwable ignored) { }
    }

    /**
     * [v0.3.49 ★多路录像] 依次打开多个摄像头，再统一 start。
     *
     * <h3>为什么是"序列 open"而不是"一次传多个"</h3>
     * 反汇编 libais_client.so 确认：`ais_open(int inputId)` 只接受单个 inputId
     * （`qcarcam_open` 就是 `b ais_open` 尾跳转），内部把每个 input 累积到
     * 全局表里。start() 一次启动所有已打开的输入。
     * 这与 xp_capture --all 4 路同时取帧的机制一致（已上机验证 4路25FPS）。
     *
     * @param libDir   库目录
     * @param inputIds 要打开的 inputId 列表（见 RecordConfig.CAM_*）
     * @param bufferCount 每路 buffer 数
     * @return 成功打开的 inputId 数组（可能少于请求，失败的会被跳过）
     */
    public static int[] safeStartMulti(String libDir, int[] inputIds, int bufferCount) {
        if (!sLoaded || inputIds == null || inputIds.length == 0) return new int[0];
        java.util.List<Integer> opened = new java.util.ArrayList<Integer>();
        try {
            int r = initialize(libDir);
            if (r != 0) {
                android.util.Log.w(TAG, "initialize 失败: " + r);
                return new int[0];
            }
            // 逐路打开（失败的单路跳过，不影响其它路）
            for (int id : inputIds) {
                int rr = open(id);
                if (rr == 0) {
                    opened.add(id);
                } else {
                    android.util.Log.w(TAG, "open(" + id + ") 失败: " + rr + "，跳过该路");
                }
            }
            if (opened.isEmpty()) {
                android.util.Log.w(TAG, "所有摄像头打开失败");
                uninitialize();
                return new int[0];
            }
            // buffer 配置（部分实现不需要，失败不致命）
            try { setBuffers(bufferCount); } catch (Throwable ignored) { }
            // 统一启动
            r = start();
            if (r != 0) {
                android.util.Log.w(TAG, "multi start 失败: " + r);
                close();
                uninitialize();
                return new int[0];
            }
            int[] out = new int[opened.size()];
            for (int i = 0; i < out.length; i++) out[i] = opened.get(i);
            android.util.Log.i(TAG, "多路启动成功: " + java.util.Arrays.toString(out));
            return out;
        } catch (Throwable t) {
            android.util.Log.w(TAG, "safeStartMulti 异常: " + t);
            try { safeStop(); } catch (Throwable ignored) { }
            return new int[0];
        }
    }

    private QCarCamJni() { }
}
