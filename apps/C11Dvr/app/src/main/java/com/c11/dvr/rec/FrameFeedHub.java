package com.c11.dvr.rec;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [0.1.0-rc.31 P0 补盲/预览帧直通] 进程内单槽丢旧帧的帧分发 Hub（纯 Java，无 Android/相机依赖）。
 *
 * <p>用途：录制进程已拿到的帧（例如后续旁路生成的 JPEG/NV12）在进程内分发给补盲、预览、哨兵取样等消费者，
 * 避免每个消费者另开相机导致抢占/死锁；发布方永不等待慢消费者，队列长度恒为每个订阅者 1 帧，
 * 旧帧被新帧覆盖时计入 droppedCount，消费者 poll 时计入 deliveredCount。</p>
 *
 * <p>线程安全：publish 只在短暂锁内置换各订阅者 latest 引用，不调用任何消费者回调；poll/close 独立。
 * 帧字节数组由发布方创建后只读共享，Hub 不复制（调用方必须保证发布后不再修改该数组）。
 * 订阅为按 channel 独立的多播：每个订阅者各自维护最新槽；同一 channel 的多订阅者互不影响；
 * 关闭订阅后自动移除，不再接收；clearPending 可清掉指定 channel 的积压并计入 dropped。</p>
 *
 * <p>边界：仅内存管线；不等同真实相机/JPEG编码/EGL渲染；未接入 RecordService；默认不改变任何现有录像/预览行为。</p>
 */
public final class FrameFeedHub {
    public static final byte TYPE_JPEG = 1;
    public static final byte TYPE_RAW = 2;

    /** 一帧只读数据（发布后 bytes 不得修改）。 */
    public static final class Frame {
        public final int channel;
        public final byte type;
        public final byte[] bytes;
        public final long seq;
        public final long timestampMs;

        Frame(int channel, byte type, byte[] bytes, long seq, long timestampMs) {
            this.channel = channel; this.type = type; this.bytes = bytes; this.seq = seq; this.timestampMs = timestampMs;
        }
    }

    /** 每个订阅者仅保留最新一帧的拉取端。 */
    public static final class Subscriber implements Closeable {
        private final FrameFeedHub hub;
        private final int channel;
        private Frame latest;
        private long delivered = 0;
        private long dropped = 0;
        private boolean closed = false;

        Subscriber(FrameFeedHub hub, int channel) { this.hub = hub; this.channel = channel; }

        synchronized void offer(Frame f) {
            if (closed) return;
            if (latest != null) dropped++;
            latest = f;
        }

        /** 取走并清空当前最新帧；没有新帧/已关闭返回 null。 */
        public synchronized Frame pollLatest() {
            if (closed) return null;
            Frame f = latest;
            latest = null;
            if (f != null) delivered++;
            return f;
        }

        public synchronized boolean hasPending() { return !closed && latest != null; }
        public synchronized long deliveredCount() { return delivered; }
        public synchronized long droppedCount() { return dropped; }
        public int channel() { return channel; }
        public synchronized boolean isClosed() { return closed; }

        synchronized int clearPending() {
            if (closed || latest == null) return 0;
            latest = null;
            dropped++;
            return 1;
        }

        synchronized void markClosed() {
            closed = true;
            latest = null;
        }

        @Override public void close() { hub.unsubscribe(this); }
    }

    private final Object lock = new Object();
    private final Map<Integer, List<Subscriber>> groups = new HashMap<>();
    private final AtomicLong seq = new AtomicLong(0L);

    public Subscriber subscribe(int channel) {
        if (channel < 0) throw new IllegalArgumentException("channel must be >= 0");
        Subscriber s = new Subscriber(this, channel);
        synchronized (lock) {
            List<Subscriber> list = groups.get(channel);
            if (list == null) { list = new ArrayList<>(); groups.put(channel, list); }
            list.add(s);
        }
        return s;
    }

    /**
     * 发布一帧；无订阅者时返回 false 且不分配 seq？为保证 seq 只在被需要时增长，先检查订阅者再分配。
     * 永不阻塞等待消费者；对每个订阅者 O(1) 置最新。data 为 null/channel<0 抛 IAE。
     */
    public boolean publish(int channel, byte type, byte[] data, long timestampMs) {
        if (channel < 0) throw new IllegalArgumentException("channel must be >= 0");
        if (data == null) throw new IllegalArgumentException("data required");
        synchronized (lock) {
            List<Subscriber> list = groups.get(channel);
            if (list == null || list.isEmpty()) return false;
            Frame f = new Frame(channel, type, data, seq.incrementAndGet(), timestampMs);
            for (int i = 0; i < list.size(); i++) list.get(i).offer(f);
            return true;
        }
    }

    void unsubscribe(Subscriber s) {
        if (s == null) return;
        synchronized (lock) {
            List<Subscriber> list = groups.get(s.channel);
            if (list != null) {
                list.remove(s);
                if (list.isEmpty()) groups.remove(s.channel);
            }
        }
        s.markClosed();
    }

    /** 丢弃指定 channel 所有订阅者当前未取走的帧（计入 dropped）；返回丢弃的订阅者槽数。 */
    public int clearPending(int channel) {
        int n = 0;
        synchronized (lock) {
            List<Subscriber> list = groups.get(channel);
            if (list != null) for (int i = 0; i < list.size(); i++) n += list.get(i).clearPending();
        }
        return n;
    }

    public int subscriberCount(int channel) {
        synchronized (lock) {
            List<Subscriber> list = groups.get(channel);
            return list == null ? 0 : list.size();
        }
    }

    public long lastSeq() { return seq.get(); }
}
