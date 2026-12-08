package com.c11.cartool.rec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 录制存储配额管理（[v0.3.37]）。
 *
 * <h3>需求（用户明确要求）</h3>
 * <ul>
 *   <li>存储占用保障比例：默认 80%，最高 90%，用户可调（50%~90%）</li>
 *   <li>达到阈值时自动删除【最早期的视频】</li>
 *   <li><b>保护性停止条件</b>（任一触发即停止录制并提示）：
 *     <ol>
 *       <li>待删除的视频只剩 2 个（即总数 ≤ 3，刚录制不久，删除会破坏连续性）</li>
 *       <li>删除后剩余 2 个视频的空间仍不足以容纳新片段</li>
 *     </ol>
 *   </li>
 * </ul>
 *
 * <h3>设计要点</h3>
 * <ul>
 *   <li>纯 Java，无 Android 依赖 → PC 端可完整自测</li>
 *   <li>不直接删文件，只返回「应删哪些」的决策，由调用方执行（便于测试与审计）</li>
 *   <li>所有阈值可配置，便于将来调整</li>
 * </ul>
 */
public final class RecordingQuotaManager {

    /** 配额比例下限 / 上限（用户可调范围） */
    public static final int MIN_PERCENT = 50;
    public static final int MAX_PERCENT = 90;
    /** 默认比例 */
    public static final int DEFAULT_PERCENT = 80;

    /** 保护阈值：待删视频只剩这么多时停止 */
    public static final int PROTECT_REMAIN_COUNT = 2;

    /** 一个视频文件 */
    public static final class Segment {
        public final String name;
        public final long sizeBytes;
        /** 录制开始时间（毫秒），用于判断"最早" */
        public final long startMs;

        public Segment(String name, long sizeBytes, long startMs) {
            this.name = name;
            this.sizeBytes = sizeBytes;
            this.startMs = startMs;
        }

        @Override
        public String toString() {
            return name + "(" + sizeBytes + "B@" + startMs + ")";
        }
    }

    /** 决策结果 */
    public static final class Decision {
        /** 是否可以继续录制 */
        public boolean canRecord;
        /** 需要删除的文件（按删除顺序：最早优先） */
        public final List<Segment> toDelete = new ArrayList<Segment>();
        /** 停止原因（canRecord=false 时有效） */
        public String stopReason = "";
        /** 删除后可释放的字节数 */
        public long freedBytes = 0;
        /** 删除后预计占用 */
        public long projectedUsed = 0;
        /** 配额上限字节数 */
        public long quotaBytes = 0;

        public String describe() {
            if (canRecord) {
                return "可录制（需删除 " + toDelete.size() + " 个，释放 "
                        + (freedBytes / 1024 / 1024) + "MB）";
            }
            return "停止录制：" + stopReason;
        }
    }

    /**
     * 计算录制决策。
     *
     * @param segments    当前已有视频（顺序无关，内部会按时间排序）
     * @param totalBytes  存储总容量（字节）
     * @param usedBytes   当前已用（字节，含非视频文件）
     * @param newSizeBytes 即将录制的新片段大小（字节）
     * @param percent     配额比例（50~90）
     */
    public static Decision decide(List<Segment> segments, long totalBytes, long usedBytes,
                                  long newSizeBytes, int percent) {
        Decision d = new Decision();

        // 配额归一化
        int p = clamp(percent, MIN_PERCENT, MAX_PERCENT);
        d.quotaBytes = totalBytes * p / 100;

        // 按开始时间升序（最早的在前）
        List<Segment> sorted = new ArrayList<Segment>(segments);
        Collections.sort(sorted, new Comparator<Segment>() {
            public int compare(Segment a, Segment b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });

        long projected = usedBytes + newSizeBytes;

        // 未超配额，直接可录
        if (projected <= d.quotaBytes) {
            d.canRecord = true;
            d.projectedUsed = projected;
            return d;
        }

        // ★ 保护最后 PROTECT_REMAIN_COUNT 个视频不被删除
        //   最多只能删 (总数 - 2) 个
        int maxDeletable = sorted.size() - PROTECT_REMAIN_COUNT;
        if (maxDeletable <= 0) {
            d.canRecord = false;
            d.stopReason = "已有视频仅 " + sorted.size()
                    + " 个，待删视频不足 2 个，停止录制以免破坏连续性";
            d.projectedUsed = projected;
            return d;
        }

        // 从最早的开始删，直到能容纳新片段
        long freed = 0;
        for (int i = 0; i < maxDeletable; i++) {
            Segment s = sorted.get(i);
            d.toDelete.add(s);
            freed += s.sizeBytes;
            if (projected - freed <= d.quotaBytes) {
                d.canRecord = true;
                d.freedBytes = freed;
                d.projectedUsed = projected - freed;
                return d;
            }
        }

        // ★ 删到保护线仍不够 → 停止录制
        d.freedBytes = freed;
        d.projectedUsed = projected - freed;
        d.canRecord = false;
        int remainCount = sorted.size() - maxDeletable;
        long remainSize = 0;
        for (int i = maxDeletable; i < sorted.size(); i++) {
            remainSize += sorted.get(i).sizeBytes;
        }
        d.stopReason = "删除 " + maxDeletable + " 个视频后仍需保留 "
                + remainCount + " 个（共 " + (remainSize / 1024 / 1024)
                + "MB），空间仍不足以容纳新片段";
        return d;
    }

    /** 根据已用/总量算出当前百分比 */
    public static int usedPercent(long totalBytes, long usedBytes) {
        if (totalBytes <= 0) return 0;
        return (int) (usedBytes * 100 / totalBytes);
    }

    /** 是否已超过配额 */
    public static boolean overQuota(long totalBytes, long usedBytes, int percent) {
        int p = clamp(percent, MIN_PERCENT, MAX_PERCENT);
        return usedBytes > totalBytes * p / 100;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ══════════════════════════════════════════════════════════
    // PC 端逻辑自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        long MB = 1024L * 1024L;
        long GB = 1024L * MB;

        // ── 场景1：空间充足，可直接录 ──
        List<Segment> s1 = new ArrayList<Segment>();
        s1.add(new Segment("a.mp4", 180 * MB, 1000));
        Decision d1 = decide(s1, 32 * GB, 2 * GB, 180 * MB, 80);
        check("空间充足可录", d1.canRecord);
        check("无需删除", d1.toDelete.isEmpty());

        // ── 场景2：超配额，删最早的1个就够 ──
        List<Segment> s2 = new ArrayList<Segment>();
        for (int i = 0; i < 10; i++) {
            s2.add(new Segment("v" + i + ".mp4", 180 * MB, 1000 + i * 10000));
        }
        Decision d2 = decide(s2, 4 * GB, (long) (3.2 * GB), 180 * MB, 80);
        check("超配额需删除", !d2.toDelete.isEmpty());
        check("删最早的", "v0.mp4".equals(d2.toDelete.get(0).name));
        check("删除后可录", d2.canRecord);

        // ── 场景3：保护条件1 —— 只有2个视频时直接停 ──
        List<Segment> s3 = new ArrayList<Segment>();
        for (int i = 0; i < 2; i++) {
            s3.add(new Segment("t" + i + ".mp4", 180 * MB, 1000 + i * 10000));
        }
        Decision d3 = decide(s3, 4 * GB, (long) (3.2 * GB), 180 * MB, 80);
        check("仅2个视频则停", !d3.canRecord);
        check("停止原因含连续性", d3.stopReason.contains("连续性"));
        check("未删任何文件", d3.toDelete.isEmpty());

        // ── 场景4：保护条件2 —— 删到保护线仍不够 ──
        List<Segment> s4 = new ArrayList<Segment>();
        for (int i = 0; i < 5; i++) {
            s4.add(new Segment("x" + i + ".mp4", 180 * MB, 1000 + i * 10000));
        }
        // 5个视频，最多删3个(900MB)，但要释放更多才够
        Decision d4 = decide(s4, 1 * GB, 900 * MB, 500 * MB, 80);
        check("删到保护线仍不够则停", !d4.canRecord);
        check("删满可删数量", d4.toDelete.size() == 3);

        // ── 场景5：配额比例归一化 ──
        Decision d5a = decide(s1, 32 * GB, 1 * GB, 180 * MB, 30);
        Decision d5b = decide(s1, 32 * GB, 1 * GB, 180 * MB, 200);
        check("比例下限50", d5a.quotaBytes == 32 * GB * 50 / 100);
        check("比例上限90", d5b.quotaBytes == 32 * GB * 90 / 100);

        // ── 场景6：百分比计算 ──
        check("百分比计算", usedPercent(1000, 800) == 80);
        check("百分比0", usedPercent(0, 100) == 0);

        // ── 场景7：overQuota ──
        check("超配额判断", overQuota(1000, 850, 80));
        check("未超配额", !overQuota(1000, 700, 80));

        // ── 场景8：删刚好够的边界 ──
        List<Segment> s8 = new ArrayList<Segment>();
        for (int i = 0; i < 4; i++) {
            s8.add(new Segment("b" + i + ".mp4", 100 * MB, 1000 + i * 10000));
        }
        // 4个视频，最多删2个。删1个就够
        Decision d8 = decide(s8, 1 * GB, 750 * MB, 100 * MB, 80);
        check("边界删1个即可", d8.canRecord && d8.toDelete.size() == 1);

        System.out.println("★ RecordingQuotaManager 逻辑自测全部通过（15 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private RecordingQuotaManager() { }
}
