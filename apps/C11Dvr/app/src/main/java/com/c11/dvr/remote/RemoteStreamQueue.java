package com.c11.dvr.remote;

import java.util.ArrayDeque;

/**
 * [0.1.0-rc.19 远程查看准备] 有界远程帧发送队列与 GOP 丢帧策略（纯 Java、线程安全）。
 *
 * <p>目标：网络阻塞/断线时绝不阻塞编码线程；队列有界（默认 180 条 = 6 秒@30fps）；
 * 队列满/等待关键帧时丢弃到下一个 IDR，并在 IDR 前重新放入配置包，保证解码器可恢复。
 * 行为参考车友 LpCam 记录的公开协议语义，代码为自研实现：</p>
 * <ul>
 *   <li>初始 needKey=true；未配置/未等到 IDR 前的非关键帧一律丢弃；</li>
 *   <li>关键帧到达且（needKey 或剩余容量 &lt; 2）→ 清空队列、重新入队配置包、再入队该关键帧；</li>
 *   <li>非关键帧遇到 needKey → 丢弃；入队失败 → needKey=true 并丢弃（之后等下一个 IDR）；</li>
 *   <li>clearOutgoing() 清空队列、丢弃配置并重新等待关键帧（用于断线/停止）。</li>
 * </ul>
 *
 * <p>边界：本类不实现 WebSocket/TLS/重连/鉴权；只负责消息排队/丢弃策略，未接入现有流程。</p>
 */
public final class RemoteStreamQueue {
    public static final int DEFAULT_CAPACITY = 180;

    private final int capacity;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<byte[]>();
    private byte[] configPacket;
    private boolean needKey = true;
    private long framesDropped = 0L;
    private long framesEnqueued = 0L;

    public RemoteStreamQueue() { this(DEFAULT_CAPACITY); }

    public RemoteStreamQueue(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    public synchronized int capacity() { return capacity; }
    public synchronized int size() { return queue.size(); }
    public synchronized int remainingCapacity() { return capacity - queue.size(); }
    public synchronized boolean needKey() { return needKey; }
    public synchronized boolean hasConfig() { return configPacket != null; }
    public synchronized long framesDropped() { return framesDropped; }
    public synchronized long framesEnqueued() { return framesEnqueued; }

    /** 真正的有界入队：ArrayDeque 自身无界，必须在这里检查容量。 */
    private boolean tryOffer(byte[] msg) {
        if (queue.size() >= capacity) return false;
        queue.offer(msg);
        return true;
    }

    /**
     * 设置/更新 AVCDecoderConfigurationRecord：清空旧队列，保存配置包，并重新等待关键帧。
     * 配置包立即入队（若容量允许）。
     */
    public synchronized void offerConfigRecord(byte[] configRecord) {
        byte[] cfg = RemoteStreamPacket.config(configRecord);
        queue.clear();
        configPacket = cfg;
        needKey = true;
        tryOffer(cfg);
    }

    /**
     * 入队一帧（AVCC access unit）。
     *
     * @return true=帧已入队；false=被丢弃（未等到 IDR / 队列满 / 参数无效）
     */
    public synchronized boolean offerFrame(boolean keyframe, long ptsUs, byte[] avcc) {
        if (avcc == null || avcc.length == 0) {
            framesDropped++;
            return false;
        }
        final byte[] msg;
        try {
            msg = RemoteStreamPacket.frame(keyframe, ptsUs, avcc);
        } catch (IllegalArgumentException e) {
            framesDropped++;
            return false;
        }
        if (keyframe) {
            if (needKey || remainingCapacity() < 2) {
                queue.clear();
                byte[] cfg = configPacket;
                if (cfg != null) tryOffer(cfg);
            }
            needKey = false;
            if (!tryOffer(msg)) {
                needKey = true;
                framesDropped++;
                return false;
            }
            framesEnqueued++;
            return true;
        }
        if (needKey) {
            framesDropped++;
            return false;
        }
        if (!tryOffer(msg)) {
            // 让队列自然排空，之后只在下一个 IDR 恢复（并重新带配置）
            needKey = true;
            framesDropped++;
            return false;
        }
        framesEnqueued++;
        return true;
    }

    /** 发送线程取一条待发消息；空队列返回 null。 */
    public synchronized byte[] poll() {
        return queue.poll();
    }

    /** 断线/停止/重建编码器：清空队列与配置，重新等待关键帧。 */
    public synchronized void clearOutgoing() {
        queue.clear();
        configPacket = null;
        needKey = true;
    }
}
