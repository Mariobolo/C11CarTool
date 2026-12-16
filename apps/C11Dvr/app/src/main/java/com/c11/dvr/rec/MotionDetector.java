package com.c11.dvr.rec;

/**
 * 运动/异常检测（[v0.3.38]）—— 帧差法。
 *
 * <p>从 {@link RecordingController} 抽出为独立类，保持<b>无 Android 依赖</b>，
 * 便于 PC 端完整自测。</p>
 *
 * <h3>用途</h3>
 * <ul>
 *   <li><b>哨兵模式</b>：检测到显著变化即认为"有活动"</li>
 *   <li><b>异常闪烁识别</b>：亮度突变幅度极大或持续剧烈变化 → 切详细录制</li>
 * </ul>
 *
 * <h3>算法</h3>
 * 把帧降采样为 16×16 亮度网格（UYVY 格式取 Y 分量），
 * 与上一帧逐格比较：平均差 ≥ motionThreshold 视为运动，
 * ≥ anomalyThreshold 或单格极大突变视为异常。
 */
public final class MotionDetector {

    /** 运动阈值（平均亮度差，0-255） */
    public int motionThreshold = 8;
    /** 异常阈值（判定为闪烁/撕裂） */
    public int anomalyThreshold = 45;

    /** 降采样网格 */
    private static final int GW = 16, GH = 16;

    /** 上一帧亮度采样 */
    private int[] prevLuma = null;

    /**
     * 是否检测到异常（应切详细录制）。
     *
     * @param data   UYVY 帧数据（Y 在偶数位）
     * @param w      宽
     * @param h      高
     * @param stride 行跨度（字节）
     */
    public boolean isAbnormal(byte[] data, int w, int h, int stride) {
        if (data == null || w <= 0 || h <= 0 || stride <= 0) return false;

        int[] cur = sampleLuma(data, w, h, stride);
        if (cur == null) return false;

        if (prevLuma == null) {
            prevLuma = cur;
            return false;
        }

        long sumDiff = 0;
        int maxDiff = 0;
        for (int i = 0; i < cur.length; i++) {
            int d = Math.abs(cur[i] - prevLuma[i]);
            sumDiff += d;
            if (d > maxDiff) maxDiff = d;
        }
        int avgDiff = (int) (sumDiff / cur.length);
        prevLuma = cur;

        // 异常判定：整体剧烈变化 或 局部极大突变
        return avgDiff >= anomalyThreshold || maxDiff >= anomalyThreshold * 2;
    }

    /**
     * [2026-12-16 D1 零拷贝] 直接用 native 采好的 16×16 亮度网格判异常（256 字节，行优先）。
     * 与 {@link #isAbnormal(byte[], int, int, int)} 使用同一套阈值与 prevLuma 状态；
     * 不再需要整帧 byte[]。synchronized：多路采集线程并发调用时保护 prevLuma。
     */
    public synchronized boolean isAbnormalGrid(byte[] grid) {
        if (grid == null || grid.length < GW * GH) return false;
        if (prevLuma == null) {
            int[] cur = new int[GW * GH];
            for (int i = 0; i < cur.length; i++) cur[i] = grid[i] & 0xFF;
            prevLuma = cur;
            return false;
        }
        long sumDiff = 0;
        int maxDiff = 0;
        for (int i = 0; i < GW * GH; i++) {
            int v = grid[i] & 0xFF;
            int d = Math.abs(v - prevLuma[i]);
            sumDiff += d;
            if (d > maxDiff) maxDiff = d;
            prevLuma[i] = v;
        }
        int avgDiff = (int) (sumDiff / (GW * GH));
        return avgDiff >= anomalyThreshold || maxDiff >= anomalyThreshold * 2;
    }

    /** 是否有运动（比异常更宽松） */
    public boolean hasMotion(byte[] data, int w, int h, int stride) {
        if (data == null || w <= 0 || h <= 0 || stride <= 0) return false;

        int[] cur = sampleLuma(data, w, h, stride);
        if (cur == null) return false;

        if (prevLuma == null) {
            prevLuma = cur;
            return false;
        }
        long sum = 0;
        for (int i = 0; i < cur.length; i++) sum += Math.abs(cur[i] - prevLuma[i]);
        prevLuma = cur;
        return (sum / cur.length) >= motionThreshold;
    }

    /** 采样 16×16 亮度网格 */
    private static int[] sampleLuma(byte[] data, int w, int h, int stride) {
        int[] cur = new int[GW * GH];
        int stepX = Math.max(1, w / GW);
        int stepY = Math.max(1, h / GH);

        for (int gy = 0; gy < GH; gy++) {
            for (int gx = 0; gx < GW; gx++) {
                int x = gx * stepX;
                int y = gy * stepY;
                int off = y * stride + x * 2;   // UYVY: 2 字节/像素
                if (off >= 0 && off < data.length) {
                    cur[gy * GW + gx] = data[off] & 0xFF;
                }
            }
        }
        return cur;
    }

    /** 重置（重新开始时调用） */
    public void reset() { prevLuma = null; }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        int W = 1920, H = 1080;

        // 首帧不判异常
        MotionDetector det = new MotionDetector();
        check("首帧不异常", !det.isAbnormal(frame(W, H, 100), W, H, W * 2));

        // 相同帧不判异常
        check("相同帧不异常", !det.isAbnormal(frame(W, H, 100), W, H, W * 2));

        // 轻微变化不判异常
        det.reset();
        det.isAbnormal(frame(W, H, 100), W, H, W * 2);
        check("轻微变化不异常", !det.isAbnormal(frame(W, H, 103), W, H, W * 2));

        // 剧烈突变是异常
        det.reset();
        det.isAbnormal(frame(W, H, 50), W, H, W * 2);
        check("剧烈突变是异常", det.isAbnormal(frame(W, H, 200), W, H, W * 2));

        // 局部亮块（运动物体）是异常
        det.reset();
        det.isAbnormal(frame(W, H, 80), W, H, W * 2);
        check("局部亮块是异常", det.isAbnormal(frameWithBlock(W, H, 80, 220), W, H, W * 2));

        // hasMotion 更宽松
        det.reset();
        det.hasMotion(frame(W, H, 100), W, H, W * 2);
        check("中度变化有运动", det.hasMotion(frame(W, H, 112), W, H, W * 2));

        // 静止无运动
        det.reset();
        det.hasMotion(frame(W, H, 100), W, H, W * 2);
        check("静止无运动", !det.hasMotion(frame(W, H, 101), W, H, W * 2));

        // reset 后首帧不异常
        det.reset();
        check("reset后首帧不异常", !det.isAbnormal(frame(W, H, 150), W, H, W * 2));

        // 空数据安全
        det.reset();
        check("空数据安全", !det.isAbnormal(null, W, H, W * 2));
        check("零宽安全", !det.isAbnormal(frame(W, H, 100), 0, 0, 0));

        // 帧大小正确
        check("帧大小正确", frame(W, H, 128).length == W * 2 * H);

        // 阈值可调
        MotionDetector d2 = new MotionDetector();
        d2.anomalyThreshold = 100;
        d2.isAbnormal(frame(W, H, 50), W, H, W * 2);
        check("高阈值不误报", !d2.isAbnormal(frame(W, H, 120), W, H, W * 2));

        System.out.println("★ MotionDetector 逻辑自测全部通过（13 项）");
    }

    private static byte[] frame(int w, int h, int luma) {
        int stride = w * 2;
        byte[] d = new byte[stride * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int off = y * stride + x * 2;
                d[off] = (byte) luma;
                d[off + 1] = (byte) 128;
            }
        }
        return d;
    }

    private static byte[] frameWithBlock(int w, int h, int baseLuma, int blockLuma) {
        byte[] d = frame(w, h, baseLuma);
        int stride = w * 2;
        int bx = w / 4, by = h / 4, bw = w / 2, bh = h / 2;
        for (int y = by; y < by + bh && y < h; y++) {
            for (int x = bx; x < bx + bw && x < w; x++) {
                d[y * stride + x * 2] = (byte) blockLuma;
            }
        }
        return d;
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
