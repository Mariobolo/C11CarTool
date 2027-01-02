package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * [0.1.0-rc.34 魔搭/LpCam 兼容补全] 车机端设备发布控制器（纯 Java，无 Android/相机实现）。
 *
 * <p>对接车友推荐的魔搭（ModelScope）创空间接口，按 LpCam 0.1.0/0.2.0 源码核对的真实线格式实现：
 * 媒体 0x01/0x02 一致；控制为字符串通道 watch（front=2/around=1/inside=0）、无 seq 的 stop、20s 空闲 ping。
 * 生产 {@link #connect} 使用 {@link ControlMode#RELAY}；保留 {@link ControlMode#STRICT_SEQ} 供内部严格 seq 测试。</p>
 * <ul>
 *   <li>传输：{@link Transport}，生产 {@link #connect(RemoteRelayConfig, Source)} 用 {@link RemoteWebSocketClient}
 *       连接运行时配置的 {@code wss://<魔搭空间>/ws/device}，自定义头 X-Device-Token；<b>不内置任何地址/令牌</b>，
 *       且生产入口强制路径为 {@code /ws/device}；</li>
 *   <li>控制（RELAY）：文本经 {@link RemoteViewControlCodec#decodeRelay(String)} 严格解析；
 *       watch 持久有效直到真实 stop/切换通道/对端断开（本地 idleStopMs=0，不因服务端不续期而在4s误停），
 *       内部为每次 watch/stop 合成递增 seq 驱动 {@link RemoteViewSession}；ping/未知合法类型静默忽略；
 *       默认关闭时收到的 watch 记作待处理通道，用户显式开启后立即开始；</li>
 *   <li>控制（STRICT_SEQ）：旧内部模式，整数通道+必需 seq，4000ms 无续期本地自动停流（仅测试/内部协议）；</li>
 *   <li>媒体：编码源通过 {@link Source} 启停；调用 {@link #offerConfig(byte[])} /
 *       {@link #offerFrame(boolean, long, byte[])} 进入 {@link RemoteStreamQueue}，发送线程按0x01配置/0x02帧
 *       顺序经 Transport 发送；等待关键帧/队列满按既有 GOP 策略丢帧，不阻塞编码线程；</li>
 *   <li>生命周期：断线/发送失败/关闭时停源、清队列、RemoteViewSession.onPeerDisconnected、关闭 Transport；
 *       默认不自动启动，是否连接由上层用户显式开启。</li>
 * </ul>
 *
 * <p>边界：本类不包含真实相机取流、H264 编码器或 Android 服务/设置UI；Source 需后续接 DVR 的
 * 按需单路 AIS 取流+编码（不能与本地四路录制抢相机，需实车仲裁）；未接真实魔搭/TLS/车机验证；
 * rc.34 在 RELAY 模式通过 WebSocket TEXT 上报 LpCam 0.2.0 兼容的 device state（capturing+channel /
 * stopped / error，10s 心跳；不含 fps/码率等未测指标）；未实现 0.2.0 文件/回放通道。</p>
 */
public final class ModelScopeDeviceBridge implements Closeable {
    public static final String DEVICE_PATH = "/ws/device";
    public static final int DEFAULT_IDLE_STOP_MS = 4000;

    /** 控制面模式：RELAY=真实 LpCam/魔搭服务端文本；STRICT_SEQ=旧自研整数通道+seq。 */
    public enum ControlMode { STRICT_SEQ, RELAY }

    /** 相机/编码源启停（真实接线由后续 Android 层实现；测试用假源）。 */
    public interface Source {
        void startChannel(int channel) throws Exception;
        void stopChannel();
    }

    /** WebSocket 传输抽象；生产为 RemoteWebSocketClient 适配器，测试可注入内存假 Transport。 */
    public interface Transport extends Closeable {
        void sendBinary(byte[] data) throws IOException;
        /** 发送文本消息（RELAY 模式的 device state；STRICT 模式不会调用）。 */
        void sendText(String text) throws IOException;
        Frame readMessage() throws IOException, ProtocolException;
        boolean isClosed();
    }

    public static final class ClientTransport implements Transport {
        private final RemoteWebSocketClient client;
        ClientTransport(RemoteWebSocketClient client) { this.client = client; }
        @Override public void sendBinary(byte[] data) throws IOException { client.sendBinary(data); }
        @Override public void sendText(String text) throws IOException { client.sendText(text); }
        @Override public Frame readMessage() throws IOException, ProtocolException { return client.readMessage(); }
        @Override public boolean isClosed() { return client.isClosed(); }
        @Override public void close() { client.close(); }
    }

    public static final class Stats {
        public final boolean closed;
        public final int activeChannel;
        public final long txPackets;
        public final long txBytes;
        public final long txStateMessages;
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
            this.txStateMessages = b.txStateMessages;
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
    private final ControlMode mode;
    private final Object controlLock = new Object();
    private long relaySeq = 0L;
    private volatile int pendingRelayChannel = -1;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<String> pendingState = new AtomicReference<String>();
    private volatile int activeChannel = -1;
    private volatile long txPackets = 0;
    private volatile long txBytes = 0;
    private volatile long txStateMessages = 0;
    private volatile long lastStateAtMs = 0;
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
        ModelScopeDeviceBridge bridge = new ModelScopeDeviceBridge(new ClientTransport(client), source, monotonic, ControlMode.RELAY);
        bridge.start();
        return bridge;
    }

    public ModelScopeDeviceBridge(Transport transport, Source source, LongSupplier clockMs) {
        this(transport, source, clockMs, ControlMode.STRICT_SEQ);
    }

    public ModelScopeDeviceBridge(Transport transport, Source source, LongSupplier clockMs, ControlMode mode) {
        if (transport == null || source == null || clockMs == null) throw new IllegalArgumentException("transport/source/clock required");
        this.transport = transport;
        this.source = source;
        this.clockMs = clockMs;
        this.mode = (mode == null) ? ControlMode.STRICT_SEQ : mode;
        this.queue = new RemoteStreamQueue();
        this.session = new RemoteViewSession(new RemoteViewSession.Port() {
            @Override public boolean startChannel(int channel) { return portStart(channel); }
            @Override public void stopChannel() { portStop(); }
        }, RemoteViewSession.DEFAULT_CHANNELS, this.mode == ControlMode.RELAY ? 0L : DEFAULT_IDLE_STOP_MS);
    }

    private boolean portStart(int channel) {
        if (closed.get()) return false;
        queue.clearOutgoing();
        try {
            source.startChannel(channel);
        } catch (Throwable t) {
            lastError = "source start failed: " + t.getClass().getSimpleName();
            activeChannel = -1;
            queueStateError();
            return false;
        }
        activeChannel = channel;
        queue.clearOutgoing();
        lastError = "";
        queueStateCapturing(channel);
        return true;
    }

    private void portStop() {
        activeChannel = -1;
        queue.clearOutgoing();
        try { source.stopChannel(); } catch (Throwable t) { lastError = "source stop failed: " + t.getClass().getSimpleName(); }
        queueStateStopped();
    }

    // ---- device state text (LpCam 0.2.0 /ws/device text JSON: type=state; server merges state/channel/message) ----
    private static String relayChannelKey(int channel) {
        if (channel == 2) return "front";
        if (channel == 1) return "around";
        if (channel == 0) return "inside";
        return null;
    }

    private void queueStateCapturing(int channel) {
        if (mode != ControlMode.RELAY) return;
        String key = relayChannelKey(channel);
        if (key == null) return;
        pendingState.set("{\"type\":\"state\",\"state\":\"capturing\",\"channel\":\"" + key + "\"}");
        lastStateAtMs = clockMs.getAsLong();
    }

    private void queueStateStopped() {
        if (mode != ControlMode.RELAY) return;
        pendingState.set("{\"type\":\"state\",\"state\":\"stopped\"}");
        lastStateAtMs = clockMs.getAsLong();
    }

    private void queueStateError() {
        if (mode != ControlMode.RELAY) return;
        pendingState.set("{\"type\":\"state\",\"state\":\"error\",\"message\":\"source start failed\"}");
        lastStateAtMs = clockMs.getAsLong();
    }

    /** 显式启用本机远程订阅（默认关闭；上层设置UI在用户开启后才应调用）。 */
    public void setUserEnabled(boolean enabled) {
        long now = clockMs.getAsLong();
        int pendingChannel = -1;
        int pendingSeq = 0;
        synchronized (controlLock) {
            if (mode == ControlMode.RELAY) {
                if (!enabled) pendingRelayChannel = -1;
                session.setEnabled(enabled, now);
                if (enabled && !closed.get() && pendingRelayChannel >= 0) {
                    pendingChannel = pendingRelayChannel;
                    pendingRelayChannel = -1;
                    pendingSeq = ++relaySeq == Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) relaySeq;
                }
            } else {
                session.setEnabled(enabled, now);
            }
        }
        if (pendingChannel >= 0) {
            boolean ok = session.onWatch(pendingChannel, pendingSeq, now);
            if (!ok) pendingRelayChannel = -1;
        }
    }

    /** 当前控制面模式。 */
    public ControlMode controlMode() { return mode; }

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
                String text = new String(f.payload, StandardCharsets.UTF_8);
                if (mode == ControlMode.RELAY) {
                    handleRelayText(text, now);
                } else {
                    try {
                        RemoteViewControlCodec.Command cmd = RemoteViewControlCodec.decode(text);
                        if (cmd.type == RemoteViewControlCodec.Type.WATCH) {
                            session.onWatch(cmd.channel, cmd.seq, now);
                        } else {
                            session.onStop(cmd.seq, now);
                        }
                    } catch (ProtocolException bad) {
                        lastError = "bad control command";
                    }
                }
            } catch (Throwable t) {
                fail("read failed: " + t.getClass().getSimpleName(), true);
                return;
            }
        }
    }

    /** RELAY 模式：解析真实 LpCam 控制文本；watch/stop 合成递增本地 seq，ping/未知合法类型不改变状态与错误。 */
    private void handleRelayText(String text, long now) {
        final RemoteViewControlCodec.RelayCommand cmd;
        try {
            cmd = RemoteViewControlCodec.decodeRelay(text);
        } catch (ProtocolException bad) {
            lastError = "bad control command";
            return;
        }
        if (cmd.type == RemoteViewControlCodec.RelayType.WATCH) {
            if (!session.isEnabled()) {
                // 默认关闭时记住观看请求；用户显式启用后再启动（不因关闭期间的控制而自动启用）。
                pendingRelayChannel = cmd.channel;
                return;
            }
            pendingRelayChannel = -1;
            int seq;
            synchronized (controlLock) {
                if (++relaySeq >= Integer.MAX_VALUE) relaySeq = Integer.MAX_VALUE;
                seq = (int) relaySeq;
            }
            boolean ok = session.onWatch(cmd.channel, seq, now);
            if (!ok && cmd.channel >= 0 && !session.isEnabled()) pendingRelayChannel = cmd.channel;
        } else if (cmd.type == RemoteViewControlCodec.RelayType.STOP) {
            pendingRelayChannel = -1;
            int seq;
            synchronized (controlLock) {
                if (++relaySeq >= Integer.MAX_VALUE) relaySeq = Integer.MAX_VALUE;
                seq = (int) relaySeq;
            }
            session.onStop(seq, now);
        }
        // PING / IGNORED：静默忽略，不写 lastError，不停流。
    }

    private void senderLoop() {
        while (!closed.get()) {
            String stateText = pendingState.getAndSet(null);
            if (stateText != null) {
                try {
                    transport.sendText(stateText);
                    txStateMessages++;
                } catch (Throwable t) {
                    fail("send failed: " + t.getClass().getSimpleName(), true);
                    return;
                }
            }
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
                long now = clockMs.getAsLong();
                session.tick(now);
                if (mode == ControlMode.RELAY && !closed.get() && session.isEnabled()
                        && session.state() == RemoteViewSession.State.STREAMING && activeChannel >= 0
                        && pendingState.get() == null && now - lastStateAtMs >= 10_000L) {
                    queueStateCapturing(activeChannel);
                }
                Thread.sleep(100L);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            catch (Throwable t) { lastError = "tick failed: " + t.getClass().getSimpleName(); }
        }
    }

    private void fail(String reason, boolean notifySession) {
        if (!closed.compareAndSet(false, true)) return;
        pendingRelayChannel = -1;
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
