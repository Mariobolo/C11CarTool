package com.c11.dvr.rec;

/**
 * [2026-12-17 存储安全策略] 录像卷空间保护阈值（纯 Java，可 PC 自测）。
 *
 * <p>背景：车机 /data 是全系统共享的“内部存储”，录像写满会拖垮/system_server；
 * 因此录像只允许写到外置卷（U 盘/SD），并且外置卷也要保留安全余量：
 * <ul>
 *   <li>开始前：可用空间 &lt; {@link #freeTargetBytes(long)} 拒绝开始录制；</li>
 *   <li>录制中：清理器把可用空间维持到目标值以上；</li>
 *   <li>兜底：若清理后可用空间仍低于 {@link #stopFreeBytes(long)}，自动优雅停录（写 moov）。</li>
 * </ul>
 */
public final class StoragePolicy {

    public static final long MB = 1024L * 1024L;
    public static final long GB = 1024L * MB;

    /** 目标保留余量下限：512MB */
    public static final long MIN_TARGET_FREE_BYTES = 512L * MB;
    /** 目标保留余量上限：2GB */
    public static final long MAX_TARGET_FREE_BYTES = 2L * GB;
    /** 停录底线下限：256MB */
    public static final long MIN_STOP_FREE_BYTES = 256L * MB;

    private StoragePolicy() { }

    /**
     * 目标保留余量 = clamp(total/20, 512MB, 2GB)（即卷容量的 5%）。
     * 小卷（&lt;=2GB）额外保证不超过卷的 1/4。
     */
    public static long freeTargetBytes(long totalBytes) {
        if (totalBytes <= 0) return MIN_TARGET_FREE_BYTES;
        long fivePct = totalBytes / 20;
        long v = fivePct;
        if (v < MIN_TARGET_FREE_BYTES) v = MIN_TARGET_FREE_BYTES;
        if (v > MAX_TARGET_FREE_BYTES) v = MAX_TARGET_FREE_BYTES;
        if (totalBytes <= 2L * GB && v > totalBytes / 4) v = totalBytes / 4;
        return v;
    }

    /** 停录底线 = max(256MB, target/2)。 */
    public static long stopFreeBytes(long totalBytes) {
        long target = freeTargetBytes(totalBytes);
        long v = target / 2;
        if (v < MIN_STOP_FREE_BYTES) v = MIN_STOP_FREE_BYTES;
        if (v >= target) v = target / 2;
        return v;
    }

    /** 开始录制前检查：目标卷可用空间 ≥ 目标保留余量。 */
    public static boolean canStart(long totalBytes, long availBytes) {
        if (totalBytes <= 0 || availBytes <= 0) return false;
        return availBytes >= freeTargetBytes(totalBytes);
    }

    /** 录制中兜底检查：可用空间已跌破停录底线。 */
    public static boolean mustStop(long totalBytes, long availBytes) {
        return availBytes < stopFreeBytes(totalBytes);
    }

    public static String fmtBytes(long b) {
        if (b < 0) b = 0;
        if (b >= GB) return String.format(java.util.Locale.US, "%.2fGB", b / (double) GB);
        if (b >= MB) return String.format(java.util.Locale.US, "%.0fMB", b / (double) MB);
        return (b / 1024L) + "KB";
    }

    // ── PC 自测 ──
    public static void main(String[] args) {
        check("32GB目标≈1.6GB", freeTargetBytes(32 * GB) == 32 * GB / 20);
        check("32GB停录底线800MB", stopFreeBytes(32 * GB) == 32 * GB / 40);
        check("8GB目标512MB", freeTargetBytes(8 * GB) == 512 * MB);
        check("8GB底线256MB", stopFreeBytes(8 * GB) == 256 * MB);
        check("1GB目标256MB(1/4)", freeTargetBytes(1 * GB) == 256 * MB);
        check("1GB底线128MB", stopFreeBytes(1 * GB) == 128 * MB);
        check("999GB目标上限2GB", freeTargetBytes(999 * GB) == 2 * GB);
        check("500MB小卷目标125MB", freeTargetBytes(500 * MB) == 125 * MB);
        check("500MB底线62.5MB", stopFreeBytes(500 * MB) == 62 * MB + 512 * 1024);
        check("足够空间可开始", canStart(32 * GB, 2 * GB));
        check("空间不足不可开始", !canStart(32 * GB, 1 * GB));
        check("余量充足不停", !mustStop(32 * GB, 900 * MB));
        check("余量跌破底线停", mustStop(32 * GB, 700 * MB));
        check("0字节不可开始", !canStart(0, 1 * GB));
        System.out.println("★ StoragePolicy 自测全部通过（14 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
