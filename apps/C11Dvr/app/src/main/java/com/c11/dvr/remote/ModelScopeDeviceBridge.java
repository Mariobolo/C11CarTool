package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * [0.1.0-rc.32 魔搭预留接口] 车机端设备发布控制器（纯 Java，无 Android/相机实现）。
 *
 * <p>对接车友推荐的魔搭（ModelScope）创空间接口（与 LpCam v0.3.0 公开协议一致）：</p>
 * <ul>
 *   <li>传输：{@link Transport}，生产 {@link #connect(RemoteRelayConfig, Source)} 用 {@link RemoteWebSocketClient}
 *       连接运行时配置的 {@code wss://<魔搭空间>/ws/device}，自定义头 X-Device-Token；<b>不内置任何地址/令牌</b>，
 *       且生产入口强制路径为 {@code /ws/device}；</li>
 *   <li>控制：读取服务端文本 JSON，严格用 {@link RemoteViewControlCodec} 解析 watch/stop，驱动
 *       {@link RemoteViewSession}（默认通道白名单0..2、seq单调、空闲4秒自动停流）；</li>
 *   <li>媒体：编码源通过 {@link Source} 启停；调用 {@link #offerConfig(byte[])} /
 *       {@link #offerFrame(boolean, long, byte[])} 进入 {@link RemoteStreamQueue}，发送线程按0x01配置/0x02帧
 *       顺序经 Transport 发送；等待关键帧/队列满按既有 GOP 策略丢帧，不阻塞编码线程；</li>
 *   <li>生命周期：断线/发送失败/关闭时停源、清队列、RemoteViewSession.onPeerDisconnected、关闭 Transport；
 *       默认不自动启动，是否连接由上层用户显式开启。</li>
 * </ul>
 *
 * <p>边界：本类不包含真实相机取流、H264 编码器或 Android 服务/设置UI；Source 需后续接 DVR 的
 * 按需单路 AIS 取流+编码（不能与本地四路录制抢相机，需实车仲裁）；未接真实魔搭/TLS/车机验证。</p>
 */
public final class ModelScopeDeviceBridge implements Closeable {
    public static final String DEVICE_PATH = "/ws/device";
    public static final int DEFAULT_IDLE_STOP_MS = 4000;

    /** 相机/编码源启停（真实接线由后续 Android 层实现；测试用假源）。 */
    public interface Source {
        void startChannel(int channel) throws Exception;
        void stopChannel();
    }

    /** WebSocket 传输抽象；生产为 RemoteWebSocketClient 适配器，测试可注入内存假 Transport。 */
    public interface Transport extends Closeable {
        void sendBinary(byte[] data) throws IOException;
        Frame readMessage() throws IOException, ProtocolException;
        boolean isClosed();
    }

    public static final class ClientTransport implements Transport {
        private final RemoteWebSocketClient client;
        ClientTransport(RemoteWebSocketClient client) { this.client = client; }
        @Override public void sendBinary(byte[] data) throws IOException { client.sendBinary(data); }
        @Override public Frame readMessage() throws IOException, ProtocolException { return client.readMessage(); }
        @Override public boolean isClosed() { return client.isClosed(); }
        @Override public void close() { client.close(); }
    }

    public static final class Stats {
        public final boolean closed;
        public final int activeChannel;
        public final long txPackets;
        public final long txBytes;
        public final long droppedByQueue;
        public final long droppedNoChannel;
        public final int queueSize;
        public final boolean queueNeedKey;
        public final long rxControls;
        public final String lastError;
        public final long lastControlAtMs;

        Stats(ModelScopeDeviceBridge b) {
            this.closed = b.closed.get();
            this.activeChannel = b.activeChannel;
            this.txPackets = b.txPackets;
            this.txBytes = b.txBytes;
            this.droppedByQueue = b.queue.framesDropped();
            this.droppedNoChannel = b.droppedNoChannel;
            this.queueSize = b.queue.size();
            this.queueNeedKey = b.queue.needKey();
            this.rxControls = b.rxControls;
            this.lastError = b.lastError;
            this.lastControlAtMs = b.lastControlAtMs;
        }
    }

    private final Transport transport;
    private final Source source;
    private final LongSupplier clockMs;
    private final RemoteViewSession session;
    private final RemoteStreamQueue queue;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile int activeChannel = -1;
    private volatile long txPackets = 0;
    private volatile long txBytes = 0;
    private volatile long droppedNoChannel = 0;
    private volatile long rxControls = 0;
    private volatile long lastControlAtMs = 0;
    private volatile String lastError = "";
    private Thread readerThread;
    private Thread senderThread;
    private Thread tickThread;
    private volatile boolean started = false;

    /**
     * 生产连接：仅接受已显式启用且路径为 /ws/device 的 RemoteRelayConfig（wss://魔搭空间直连域名/ws/device），
     * 设备令牌只随 HTTP Upgrade 的 X-Device-Token 头发送；连接后立即 start()。
     */
    public static ModelScopeDeviceBridge connect(RemoteRelayConfig config, Source source)
            throws IOException, ProtocolException {
        if (config == null) throw new IllegalArgumentException("config required");
        if (source == null) throw new IllegalArgumentException("source required");
        if (!config.isUsable()) throw new IllegalStateException("relay config disabled");
        if (!DEVICE_PATH.equals(config.relayPath())) throw new IllegalArgumentException("path must be /ws/device for ModelScope interface");
        RemoteWebSocketClient client = RemoteWebSocketClient.connect(config);
        final LongSupplier monotonic = new LongSupplier() {
            @Override public long getAsLong() { return System.nanoTime() / 1_000_000L; }
        };
        ModelScopeDeviceBridge bridge = new ModelScopeDeviceBridge(new ClientTransport(client), source, monotonic);
        bridge.start();
        return bridge;
    }

    public ModelScopeDeviceBridge(Transport transport, Source source, LongSupplier clockMs) {
        if (transport == null || source == null || clockMs == null) throw new IllegalArgumentException("transport/source/clock required");
        this.transport = transport;
        this.source = source;
        this.clockMs = clockMs;
        this.queue = new RemoteStreamQueue();
        this.session = new RemoteViewSession(new RemoteViewSession.Port() {
            @Override public boolean startChannel(int channel) { return portStart(channel); }
            @Override public void stopChannel() { portStop(); }
        }, RemoteViewSession.DEFAULT_CHANNELS, DEFAULT_IDLE_STOP_MS);
    }

    private boolean portStart(int channel) {
        if (closed.get()) return false;
        queue.clearOutgoing();
        try {
            source.startChannel(channel);
        } catch (Throwable t) {
            lastError = "source start failed: " + t.getClass().getSimpleName();
            activeChannel = -1;
            return false;
        }
        activeChannel = channel;
        queue.clearOutgoing();
        lastError = "";
        return true;
    }

    private void portStop() {
        activeChannel = -1;
        queue.clearOutgoing();
        try { source.stopChannel(); } catch (Throwable t) { lastError = "source stop failed: " + t.getClass().getSimpleName(); }
    }

    /** 显式启用本机远程订阅（默认关闭；上层设置UI在用户开启后才应调用）。 */
    public void setUserEnabled(boolean enabled) {
        session.setEnabled(enabled, clockMs.getAsLong());
    }

    public synchronized void start() {
        if (started || closed.get()) return;
        started = true;
        readerThread = new Thread(new Runnable() { @Override public void run() { readerLoop(); } }, "DvrRemoteRx");
        senderThread = new Thread(new Runnable() { @Override public void run() { senderLoop(); } }, "DvrRemoteTx");
        tickThread = new Thread(new Runnable() { @Override public void run() { tickLoop(); } }, "DvrRemoteTick");
        readerThread.setDaemon(true); senderThread.setDaemon(true); tickThread.setDaemon(true);
        readerThread.start(); senderThread.start(); tickThread.start();
    }

    private void readerLoop() {
        while (!closed.get()) {
            try {
                Frame f = transport.readMessage();
                if (f == null) { fail("peer disconnected", true); return; }
                if (f.opcode != RemoteWebSocketFrame.OP_TEXT) continue; // 设备→观看端只发二进制；服务端多余数据忽略
                rxControls++;
                long now = clockMs.getAsLong();
                lastControlAtMs = now;
                try {
                    RemoteViewControlCodec.Command cmd = RemoteViewControlCodec.decode(new String(f.payload, StandardCharsets.UTF_8));
                    if (cmd.type == RemoteViewControlCodec.Type.WATCH) {
                        session.onWatch(cmd.channel, cmd.seq, now);
                    } else {
                        session.onStop(cmd.seq, now);
                    }
                } catch (ProtocolException bad) {
                    lastError = "bad control command";
                }
            } catch (Throwable t) {
                fail("read failed: " + t.getClass().getSimpleName(), true);
                return;
            }
        }
    }

    private void senderLoop() {
        while (!closed.get()) {
            byte[] packet = queue.poll();
            if (packet == null) {
                try { Thread.sleep(5L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                continue;
            }
            try {
                transport.sendBinary(packet);
                txPackets++;
                txBytes += packet.length;
            } catch (Throwable t) {
                fail("send failed: " + t.getClass().getSimpleName(), true);
                return;
            }
        }
    }

    private void tickLoop() {
        while (!closed.get()) {
            try {
                session.tick(clockMs.getAsLong());
                Thread.sleep(100L);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            catch (Throwable t) { lastError = "tick failed: " + t.getClass().getSimpleName(); }
        }
    }

    private void fail(String reason, boolean notifySession) {
        if (!closed.compareAndSet(false, true)) return;
        lastError = reason;
        if (notifySession) {
            try { session.onPeerDisconnected(clockMs.getAsLong()); } catch (Throwable ignored) { }
        }
        try { transport.close(); } catch (Throwable ignored) { }
    }

    /** 编码源启动后提供 AVCDecoderConfigurationRecord（SPS/PPS 配置）；无活动通道/已关闭返回 false。 */
    public boolean offerConfig(byte[] configRecord) {
        if (closed.get() || activeChannel < 0 || configRecord == null || configRecord.length == 0) return false;
        queue.offerConfigRecord(configRecord);
        return true;
    }

    /** 编码源提供一帧 AVCC（无起始码长度前缀）；等待IDR/队列满按 RemoteStreamQueue 策略丢弃；无活动通道返回 false。 */
    public boolean offerFrame(boolean keyframe, long ptsUs, byte[] avcc) {
        if (closed.get() || activeChannel < 0) { droppedNoChannel++; return false; }
        return queue.offerFrame(keyframe, ptsUs, avcc);
    }

    /** 外部也可驱动空闲停流（生产内部有100ms ticker线程）；测试可配合可控时钟。 */
    public void tick(long nowMs) { session.tick(nowMs); }

    public boolean isClosed() { return closed.get(); }
    public boolean isUserEnabled() { return session.isEnabled(); }
    public RemoteViewSession.State state() { return session.state(); }
    public int activeChannel() { return activeChannel; }
    public Stats stats() { return new Stats(this); }

    @Override public void close() {
        fail("local close", true);
        Thread t = readerThread; if (t != null) t.interrupt();
        t = senderThread; if (t != null) t.interrupt();
        t = tickThread; if (t != null) t.interrupt();
        try { if (readerThread != null) readerThread.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        try { if (senderThread != null) senderThread.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        try { if (tickThread != null) tickThread.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
}
