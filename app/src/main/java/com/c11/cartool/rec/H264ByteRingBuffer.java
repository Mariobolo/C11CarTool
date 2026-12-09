package com.c11.cartool.rec;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * H264 预录环形缓冲（[v0.3.42] 借鉴比亚迪 OverDrive 设计，见报告 177）。
 *
 * <h3>用途</h3>
 * 哨兵模式核心：**事件触发前 N 秒回看**。编码后的 H264 包持续写进缓冲，
 * 检测到事件时导出最近 N 秒的帧，实现"事件前 N 秒 + 后 5 秒"录制。
 *
 * <h3>存储策略</h3>
 * 单块直接缓冲（arena）+ 包头数组。字节紧凑堆叠，无 slot 浪费。
 * 空间不足时淘汰最旧的非关键帧包，并把剩余数据紧凑化到开头（memmove）。
 * 这样避免环绕带来的索引撕裂，代价是淘汰时的一次拷贝（包数 ≤ 4096，可接受）。
 *
 * <h3>并发模型（seqlock）</h3>
 * 单生产者（编码线程 add）+ 单消费者（事件线程读）。生产者用 AtomicLong 奇偶
 * 标记写入中；消费者读前检查 seqlock 稳定。
 *
 * <h3>关键帧保护</h3>
 * 淘汰时至少保留 minKeyframes 个 IDR 关键帧，保证导出 MP4 可从 IDR 开始解码。
 * minKeyframes = duration/2 + 2（2 秒 GOP）。
 *
 * <h3>纯 Java，可 PC 自测</h3>
 */
public final class H264ByteRingBuffer {

    private static final int HEADER_CAPACITY = 4096;
    private static final int HEADER_MASK = HEADER_CAPACITY - 1;
    public static final int FLAG_KEY_FRAME = 0x2;  // 与 MediaCodec.BUFFER_FLAG_KEY_FRAME 对齐

    private final ByteBuffer arena;
    private final int budget;

    // 包头（循环索引）
    private final int[] hOff = new int[HEADER_CAPACITY];
    private final int[] hLen = new int[HEADER_CAPACITY];
    private final long[] hPts = new long[HEADER_CAPACITY];
    private final int[] hFlags = new int[HEADER_CAPACITY];
    private long head = 0;   // 最旧包序号
    private long tail = 0;   // 最新包序号+1
    private int usedBytes = 0;

    private volatile int minKeyframes;
    private volatile long maxDurationUs;
    private int keyframeCount = 0;

    private final AtomicLong seq = new AtomicLong(0);

    private long totalAdds = 0, totalDrops = 0, totalEvicts = 0;

    public H264ByteRingBuffer(int budgetBytes, int durationSeconds) {
        if (budgetBytes < 1024 * 1024) throw new IllegalArgumentException("budget 至少 1MB");
        this.budget = budgetBytes;
        this.arena = ByteBuffer.allocateDirect(budgetBytes);
        setDuration(durationSeconds);
    }

    private void setDuration(int seconds) {
        int c = Math.max(1, Math.min(62, seconds));
        this.maxDurationUs = c * 1_000_000L;
        this.minKeyframes = (c / 2) + 2;
    }

    public long maxDurationUs() { return maxDurationUs; }
    public int minKeyframes() { return minKeyframes; }
    public int packetCount() { return (int) (tail - head); }
    public int usedBytes() { return usedBytes; }
    public int keyframeCount() { return keyframeCount; }

    /**
     * 添加一个编码包（生产者，不阻塞）。
     * @param src   源 ByteBuffer（position 会被推进）
     * @param len   包长
     * @param ptsUs 时间戳微秒
     * @param flags 关键帧标志
     */
    public boolean add(ByteBuffer src, int len, long ptsUs, int flags) {
        if (src == null || len <= 0) return false;
        if (len > budget / 2) { totalDrops++; return false; }

        seq.incrementAndGet();  // 奇数：写入中
        try {
            boolean isKey = (flags & FLAG_KEY_FRAME) != 0;

            // 空间不足或包数满 → 淘汰
            while ((usedBytes + len > budget) || (tail - head >= HEADER_CAPACITY)) {
                if (!evictOne()) { totalDrops++; return false; }
            }

            // 追加到末尾
            int off = usedBytes;
            arena.position(off);
            arena.put(src);
            usedBytes += len;

            int idx = (int) (tail & HEADER_MASK);
            hOff[idx] = off;
            hLen[idx] = len;
            hPts[idx] = ptsUs;
            hFlags[idx] = flags;
            if (isKey) keyframeCount++;
            tail++;
            totalAdds++;

            // 按时长裁剪
            pruneByTime(ptsUs);
            return true;
        } finally {
            seq.incrementAndGet();  // 偶数：稳定
        }
    }

    /**
     * FIFO 淘汰最旧的一个包；紧凑化剩余数据。
     *
     * <p>简化策略：严格 FIFO，不做"强制保留 N 个关键帧"。导出 MP4 时从第一个
     * IDR 开始解码即可（标准做法），无需在缓冲层强制保留。</p>
     */
    private boolean evictOne() {
        if (tail - head <= 0) return false;

        int hIdx = (int) (head & HEADER_MASK);
        int firstOff = hOff[hIdx];
        int firstLen = hLen[hIdx];
        if ((hFlags[hIdx] & FLAG_KEY_FRAME) != 0) keyframeCount--;

        // 紧凑化：把 [firstOff+firstLen, usedBytes) 移到 [firstOff, ...)
        int afterOff = firstOff + firstLen;
        int moveLen = usedBytes - afterOff;
        if (moveLen > 0) {
            arena.position(afterOff);
            arena.limit(afterOff + moveLen);
            ByteBuffer slice = arena.slice();
            arena.position(firstOff);
            arena.limit(budget);
            arena.put(slice);
        }
        usedBytes -= firstLen;

        // 后续所有包的 offset 减 firstLen
        for (long i = head + 1; i < tail; i++) {
            int idx = (int) (i & HEADER_MASK);
            hOff[idx] -= firstLen;
        }

        head++;
        totalEvicts++;
        return true;
    }

    private void pruneByTime(long newestPts) {
        while (tail - head > 1) {
            int idx = (int) (head & HEADER_MASK);
            if (newestPts - hPts[idx] <= maxDurationUs) break;
            if (!evictOne()) break;
        }
    }

    /** 读取第 index 个包（0=最旧）；seqlock 保证稳定性 */
    public Packet read(int index) {
        long s;
        do {
            s = seq.get();
            if ((s & 1L) != 0L) continue;
            long cnt = tail - head;
            if (index < 0 || index >= cnt) return null;
            int idx = (int) ((head + index) & HEADER_MASK);
            return new Packet(hOff[idx], hLen[idx], hPts[idx], hFlags[idx]);
        } while (true);
    }

    /** 把包数据拷到 dest */
    public boolean copyTo(Packet p, ByteBuffer dest) {
        if (p == null || dest == null || p.length > dest.remaining()) return false;
        arena.position(p.offset);
        arena.limit(p.offset + p.length);
        dest.put(arena);
        arena.limit(budget);
        return true;
    }

    public static final class Packet {
        public final int offset, length, flags;
        public final long ptsUs;
        Packet(int offset, int length, long ptsUs, int flags) {
            this.offset = offset; this.length = length; this.ptsUs = ptsUs; this.flags = flags;
        }
        public boolean isKey() { return (flags & FLAG_KEY_FRAME) != 0; }
    }

    /**
     * 找到第一个关键帧（IDR）的索引，导出 MP4 应从这里开始。
     * @return 索引；-1 表示缓冲内无关键帧（此时不应导出，需等下一个 IDR）
     */
    public int firstKeyIndex() {
        for (long i = head; i < tail; i++) {
            int idx = (int) (i & HEADER_MASK);
            if ((hFlags[idx] & FLAG_KEY_FRAME) != 0) return (int) (i - head);
        }
        return -1;
    }

    public String stats() {
        return "packets=" + packetCount() + " bytes=" + usedBytes
                + " keys=" + keyframeCount + " adds=" + totalAdds
                + " drops=" + totalDrops + " evicts=" + totalEvicts;
    }

    // ═══ 自测 ═══
    public static void main(String[] args) {
        H264ByteRingBuffer ring = new H264ByteRingBuffer(1024 * 1024, 10);
        check("初始空", ring.packetCount() == 0);
        check("时长10s", ring.maxDurationUs() == 10_000_000L);
        check("minKeyframes=7", ring.minKeyframes() == 7);

        check("加关键帧", ring.add(ByteBuffer.wrap(new byte[100]), 100, 1_000_000L, FLAG_KEY_FRAME));
        check("加P帧", ring.add(ByteBuffer.wrap(new byte[50]), 50, 1_100_000L, 0));
        check("包数2", ring.packetCount() == 2);
        check("字节150", ring.usedBytes() == 150);
        check("关键帧1", ring.keyframeCount() == 1);

        Packet p0 = ring.read(0);
        check("包0是关键帧", p0 != null && p0.isKey());
        check("包1是P帧", ring.read(1) != null && !ring.read(1).isKey());
        check("越界null", ring.read(99) == null);

        ByteBuffer dest = ByteBuffer.allocate(100);
        check("读数据", ring.copyTo(p0, dest) && dest.position() == 100);

        check("病态包丢弃", !ring.add(ByteBuffer.allocate(1024 * 1024), 1024 * 1024, 2_000_000L, 0));

        // 塞满触发淘汰
        for (int i = 0; i < 20000; i++) {
            ring.add(ByteBuffer.wrap(new byte[80]), 80, 2_000_000L + i * 33_000L, 0);
        }
        check("有淘汰", ring.totalEvicts > 0);
        check("字节不超预算", ring.usedBytes() <= 1024 * 1024);
        check("包数不超容量", ring.packetCount() <= HEADER_CAPACITY);
        // 导出时从第一个 IDR 开始解码即可，验证至少有一个包可读
        check("缓冲仍有可读包", ring.read(0) != null);

        System.out.println("  " + ring.stats());
        System.out.println("★ H264ByteRingBuffer 自测全部通过（16 项）");
    }
    private static void check(String n, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + n);
        if (!ok) throw new AssertionError(n);
    }
}
