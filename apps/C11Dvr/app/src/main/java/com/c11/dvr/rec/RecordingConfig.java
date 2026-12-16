package com.c11.dvr.rec;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 录制参数与文件命名（[v0.3.37]）。
 *
 * <h3>规划依据</h3>
 * 行车记录仪通用折中值：过短（&lt;1min）文件数暴涨、检索开销大；
 * 过长（&gt;10min）单文件过大、损坏时丢失内容多。取 3 分钟 / 约 180MB。
 *
 * <h3>纯 Java，可 PC 自测</h3>
 */
public final class RecordingConfig {

    /** 单文件时长（毫秒）：3 分钟 */
    public static final long SEGMENT_MS = 3 * 60 * 1000L;

    /** 行车码率 8Mbps → 3min ≈ 180MB */
    public static final int BITRATE_DRIVING = 8_000_000;
    /** 停放码率 2Mbps */
    public static final int BITRATE_PARKED = 2_000_000;

    /** 帧率 */
    public static final int FPS_DRIVING = 30;
    public static final int FPS_PARKED = 5;

    /** 关键帧间隔（秒）：便于快速定位 */
    public static final int IFRAME_SEC = 1;

    /** 分辨率
     * [2026-12-16 实测修正] 缓冲区 1920×1300（4,992,000B）但**有效画面是 1280×960**
     * （raw dump：每行 1280 px 有数据，行 stride 3840，其余全 0）。
     * 之前按 1920×1300 编码 → 画面只占左上 1280×960、右下纯绿。
     * 现在编码器按有效尺寸 1280×960 开。 */
    public static final int WIDTH = 1280;
    public static final int HEIGHT = 960;

    /** 停车多久后降帧率（毫秒）：1 小时 */
    public static final long PARKED_AFTER_MS = 60 * 60 * 1000L;
    /** 停车多久后改事件触发（毫秒）：3 小时 */
    public static final long EVENT_ONLY_AFTER_MS = 3 * 60 * 60 * 1000L;

    /**
     * 生成文件名：YYYYMMDD_HHMMSS_序号.mp4
     * <p>时间戳排序即最早→最新，便于配额删除时判断"最早"。</p>
     */
    public static String segmentName(long startMs, int index) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        return f.format(new Date(startMs)) + "_" + String.format(Locale.US, "%03d", index) + ".mp4";
    }

    /**
     * [2026-12-16 A] 多路/单路统一命名：cam{inputId}_{yyyyMMdd_HHmmss}_{seq}.mp4
     * <p>带摄像头前缀，多路同时录制时文件名天然区分；seq 递增保证唯一；
     * 墙上时钟只用于命名，切段计时一律用帧的单调时间戳。</p>
     */
    public static String segmentName(int inputId, long startMs, int seq) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        return "cam" + inputId + "_" + f.format(new Date(startMs))
                + "_" + String.format(Locale.US, "%03d", seq) + ".mp4";
    }

    /** 按码率估算某时长的大小（字节） */
    public static long estimateBytes(int bitrateBps, long durationMs) {
        return bitrateBps / 8 * durationMs / 1000;
    }

    /** 单片段估算大小（行车模式） */
    public static long segmentBytesDriving() {
        return estimateBytes(BITRATE_DRIVING, SEGMENT_MS);
    }

    /** 根据停车时长决定当前应使用的帧率 */
    public static int fpsFor(long parkedMs) {
        if (parkedMs >= EVENT_ONLY_AFTER_MS) return 0;   // 0 = 仅事件触发
        if (parkedMs >= PARKED_AFTER_MS) return FPS_PARKED;
        return FPS_DRIVING;
    }

    /** 根据停车时长决定码率 */
    public static int bitrateFor(long parkedMs) {
        if (parkedMs >= PARKED_AFTER_MS) return BITRATE_PARKED;
        return BITRATE_DRIVING;
    }

    /** 是否应改为"仅事件触发"模式 */
    public static boolean eventOnly(long parkedMs) {
        return parkedMs >= EVENT_ONLY_AFTER_MS;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // 命名格式
        String n = segmentName(0L, 1);
        check("命名格式", n.matches("\\d{8}_\\d{6}_\\d{3}\\.mp4"));
        check("序号补零", n.endsWith("_001.mp4"));
        // [2026-12-16 A] 带摄像头前缀的命名
        String n2 = segmentName(2, 0L, 7);
        check("cam前缀命名", n2.matches("cam2_\\d{8}_\\d{6}_007\\.mp4"));

        // 大小估算：8Mbps × 180s = 180,000,000 字节 ≈ 180 MB（十进制）≈ 171.7 MiB
        long est = segmentBytesDriving();
        check("3分钟约180MB(十进制)", est == 180_000_000L);
        check("约171MiB", Math.abs(est / (1024L * 1024L) - 172) <= 1);

        // 帧率决策
        check("行驶30fps", fpsFor(0) == FPS_DRIVING);
        check("停车1h后5fps", fpsFor(PARKED_AFTER_MS) == FPS_PARKED);
        check("停车3h后事件触发", fpsFor(EVENT_ONLY_AFTER_MS) == 0);
        check("eventOnly判断", eventOnly(EVENT_ONLY_AFTER_MS));

        // 码率决策
        check("行驶8Mbps", bitrateFor(0) == BITRATE_DRIVING);
        check("停车2Mbps", bitrateFor(PARKED_AFTER_MS) == BITRATE_PARKED);

        // 边界
        check("刚满1h降帧", fpsFor(PARKED_AFTER_MS - 1) == FPS_DRIVING);
        check("未满3h仍录", !eventOnly(EVENT_ONLY_AFTER_MS - 1));

        System.out.println("★ RecordingConfig 逻辑自测全部通过（11 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private RecordingConfig() { }
}
