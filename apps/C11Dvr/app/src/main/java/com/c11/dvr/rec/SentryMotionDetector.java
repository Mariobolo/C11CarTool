package com.c11.dvr.rec;

import java.util.Arrays;

/**
 * [0.1.0-rc.30 P0 哨兵识别] 自研停车哨兵画面变化检测（纯 Java，无 Android/相机依赖）。
 *
 * <p>设计目标：停车画面几乎静止，用画面局部成团变化作为“有人/车靠近”的低成本证据，
 * 不依赖传感器/雷达；只做传统视觉判定，不做 AI 分类（ncnn/YOLO 模型后置）。</p>
 *
 * <p>算法（每帧 32×18=576 个块亮度均值）：</p>
 * <ol>
 *   <li>首帧仅初始化背景，不报警；</li>
 *   <li>每帧计算整帧平均亮度相对背景的漂移 globalShift，并从背景偏移中扣除，
 *       整幅变亮/变暗（车灯扫过、明暗变化）不计为局部靠近；</li>
 *   <li>逐块计算 |当前-背景-整帧漂移|，超过阈值记为前景块；</li>
 *   <li>对前景块做 4 邻域连通成团，最大团块数达到 minGroupBlocks 才算“成团变化”，
 *       单块噪声/孤立闪点不算；</li>
 *   <li>连续 confirmTicks 拍都命中才确认事件；同一次动静在 cooldownMs 内不重复报；</li>
 *   <li>背景每拍向当前帧移动 1/8（自适应吸收静止后的新物体、树影、缓慢光照变化），
 *       避免长期把已停稳的景物反复当事件。</li>
 * </ol>
 *
 * <p>复用说明：真正的待机低功耗相机取流/定时喂帧仍未接入车机；本类只提供可单测的策略核心，
 * 由调用方每拍喂入亮度块/亮度帧并读取返回事件。允许主动丢帧换延迟；不承诺真实场景零误报/零漏报，
 * 阈值需实车数据标定，勿把测试常量当作实车结论。</p>
 */
public final class SentryMotionDetector {
    public static final int GRID_W = 32;
    public static final int GRID_H = 18;
    public static final int GRID_SIZE = GRID_W * GRID_H;
    public static final int DEFAULT_DIFF_THRESHOLD = 24;
    public static final int DEFAULT_MIN_GROUP_BLOCKS = 4;
    public static final int DEFAULT_CONFIRM_TICKS = 3;
    public static final long DEFAULT_EVENT_COOLDOWN_MS = 20000L;
    public static final int BACKGROUND_DIVISOR = 8;

    private final int diffThreshold;
    private final int minGroupBlocks;
    private final int confirmTicks;
    private final long cooldownMs;
    private final int[] background = new int[GRID_SIZE];

    private boolean hasBackground = false;
    private int consecutiveHits = 0;
    private long lastEventAtMs = -1L;
    private int lastActiveBlocks = 0;
    private int lastLargestGroup = 0;
    private double lastGlobalShift = 0.0d;
    private long frames = 0;

    public SentryMotionDetector() {
        this(DEFAULT_DIFF_THRESHOLD, DEFAULT_MIN_GROUP_BLOCKS, DEFAULT_CONFIRM_TICKS, DEFAULT_EVENT_COOLDOWN_MS);
    }

    public SentryMotionDetector(int diffThreshold, int minGroupBlocks, int confirmTicks, long cooldownMs) {
        if (diffThreshold < 1 || diffThreshold > 255) throw new IllegalArgumentException("diffThreshold must be 1..255");
        if (minGroupBlocks < 1 || minGroupBlocks > GRID_SIZE) throw new IllegalArgumentException("minGroupBlocks must be 1.." + GRID_SIZE);
        if (confirmTicks < 1 || confirmTicks > 100) throw new IllegalArgumentException("confirmTicks must be 1..100");
        if (cooldownMs < 0L) throw new IllegalArgumentException("cooldownMs must be >= 0");
        this.diffThreshold = diffThreshold;
        this.minGroupBlocks = minGroupBlocks;
        this.confirmTicks = confirmTicks;
        this.cooldownMs = cooldownMs;
    }

    /** 清空基线/计数；下次调用重新把首帧当背景。 */
    public synchronized void reset() {
        hasBackground = false;
        Arrays.fill(background, 0);
        consecutiveHits = 0;
        lastEventAtMs = -1L;
        lastActiveBlocks = 0;
        lastLargestGroup = 0;
        lastGlobalShift = 0.0d;
        frames = 0;
    }

    /**
     * 喂入一帧 32×18 块亮度均值（每块 0..255）。
     *
     * @return 仅在本拍确认并上报一次事件时 true；首帧/未成团/未满连续拍/冷却期内 false
     */
    public synchronized boolean feedBlocks(byte[] blocks, long nowMs) {
        if (blocks == null || blocks.length < GRID_SIZE) return false;
        frames++;
        if (!hasBackground) {
            for (int i = 0; i < GRID_SIZE; i++) background[i] = blocks[i] & 0xFF;
            hasBackground = true;
            consecutiveHits = 0;
            lastActiveBlocks = 0;
            lastLargestGroup = 0;
            lastGlobalShift = 0.0d;
            return false;
        }
        long sumCur = 0L, sumBg = 0L;
        for (int i = 0; i < GRID_SIZE; i++) {
            int cur = blocks[i] & 0xFF;
            sumCur += cur;
            sumBg += background[i];
        }
        double shift = (sumCur - sumBg) / (double) GRID_SIZE;
        int shiftRounded = (int) Math.round(shift);
        boolean[] mask = new boolean[GRID_SIZE];
        int active = 0;
        for (int i = 0; i < GRID_SIZE; i++) {
            int cur = blocks[i] & 0xFF;
            int residual = cur - (background[i] + shiftRounded);
            if (residual >= diffThreshold || residual <= -diffThreshold) {
                mask[i] = true;
                active++;
            }
        }
        int largest = largestComponent(mask);
        // 检测完成后背景再向当前帧移动 1/8；检测使用更新前的背景。
        for (int i = 0; i < GRID_SIZE; i++) {
            int cur = blocks[i] & 0xFF;
            background[i] += (cur - background[i]) / BACKGROUND_DIVISOR;
            if (background[i] < 0) background[i] = 0;
            else if (background[i] > 255) background[i] = 255;
        }
        lastActiveBlocks = active;
        lastLargestGroup = largest;
        lastGlobalShift = shift;
        boolean grouped = largest >= minGroupBlocks;
        if (grouped) consecutiveHits++;
        else consecutiveHits = 0;
        boolean event = false;
        if (consecutiveHits >= confirmTicks) {
            if (lastEventAtMs < 0L || nowMs - lastEventAtMs >= cooldownMs) {
                event = true;
                lastEventAtMs = nowMs;
            }
            consecutiveHits = 0;
        }
        return event;
    }

    /** 喂入一帧亮度平面（Y），自动下采样为 32×18 块均值后调用 {@link #feedBlocks}。 */
    public synchronized boolean feedLuma(byte[] luma, int width, int height, int stride, long nowMs) {
        if (luma == null || width < GRID_W || height < GRID_H || stride < width) return false;
        if ((long) stride * height > luma.length) return false;
        byte[] blocks = new byte[GRID_SIZE];
        for (int by = 0; by < GRID_H; by++) {
            int y0 = by * height / GRID_H;
            int y1 = (by + 1) * height / GRID_H;
            if (y1 <= y0) y1 = y0 + 1;
            for (int bx = 0; bx < GRID_W; bx++) {
                int x0 = bx * width / GRID_W;
                int x1 = (bx + 1) * width / GRID_W;
                if (x1 <= x0) x1 = x0 + 1;
                long sum = 0L;
                int count = 0;
                for (int y = y0; y < y1 && y < height; y++) {
                    int base = y * stride;
                    for (int x = x0; x < x1 && x < width; x++) {
                        sum += (luma[base + x] & 0xFF);
                        count++;
                    }
                }
                int avg = count == 0 ? 0 : (int) ((sum + count / 2L) / count);
                blocks[by * GRID_W + bx] = (byte) Math.max(0, Math.min(255, avg));
            }
        }
        return feedBlocks(blocks, nowMs);
    }

    /** 4 邻域前景连通成团：返回最大团块包含的块数；单点不扩散。 */
    private static int largestComponent(boolean[] mask) {
        boolean[] visited = new boolean[GRID_SIZE];
        int[] queue = new int[GRID_SIZE];
        int largest = 0;
        for (int start = 0; start < GRID_SIZE; start++) {
            if (!mask[start] || visited[start]) continue;
            int head = 0, tail = 0;
            queue[tail++] = start;
            visited[start] = true;
            while (head < tail) {
                int idx = queue[head++];
                int x = idx % GRID_W;
                int y = idx / GRID_W;
                if (x > 0) {
                    int n = idx - 1;
                    if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n; }
                }
                if (x < GRID_W - 1) {
                    int n = idx + 1;
                    if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n; }
                }
                if (y > 0) {
                    int n = idx - GRID_W;
                    if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n; }
                }
                if (y < GRID_H - 1) {
                    int n = idx + GRID_W;
                    if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n; }
                }
            }
            if (tail > largest) largest = tail;
        }
        return largest;
    }

    public synchronized int lastActiveBlocks() { return lastActiveBlocks; }
    public synchronized int lastLargestGroup() { return lastLargestGroup; }
    public synchronized double lastGlobalShift() { return lastGlobalShift; }
    public synchronized int consecutiveHits() { return consecutiveHits; }
    public synchronized long lastEventAtMs() { return lastEventAtMs; }
    public synchronized long frames() { return frames; }
    public int diffThreshold() { return diffThreshold; }
    public int minGroupBlocks() { return minGroupBlocks; }
    public int confirmTicks() { return confirmTicks; }
    public long cooldownMs() { return cooldownMs; }
}
