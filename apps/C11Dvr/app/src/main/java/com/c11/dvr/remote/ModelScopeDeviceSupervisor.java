package com.c11.dvr.remote;

import java.io.Closeable;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * [0.1.0-rc.35 远程发布准备] 魔搭/LpCam 设备端连接监督器（纯 Java，无 Android/服务依赖）。
 *
 * <p>用途：在生产中按运行时配置与相机/编码源反复建立 {@link ModelScopeDeviceBridge} 连接，
 * 当对端断开、网络读写失败或连接异常时按指数退避自动重连；用户关闭/停止后不再重连。</p>
 *
 * <ul>
 *   <li><b>默认不自动启动</b>：必须由上层显式调用 {@link #start()}；{@link #setUserEnabled(boolean)} 默认 false，
 *       并会记住该状态：新连接/重连后的 bridge 自动继承；true 才允许远程 watch 启动源（由 bridge/session 强制）。</li>
 *   <li>重连策略：连接成功后若存活不足 {@code stableMs}（默认10s）即断开，退避按 初始1s→2s→4s… 指数增长至上限
 *       {@code maxBackoffMs}（默认30s）；连接稳定存活 ≥ stableMs 后下一次断线重置回初始退避。
 *       连接尝试抛异常同样按退避重试，错误文本只记简单类名（不含地址/令牌/异常原文）。</li>
 *   <li>停止语义：{@link #stop()} 停止当前 bridge（关闭 transport、停源、清理线程）并阻止新重连；
 *       {@link #close()} 幂等且永久关闭，之后 {@link #start()} 为空操作。stop 后允许再次 start（重新连接）。</li>
 *   <li>线程：单个 daemon 工作线程（名 DvrRemoteLink）；连接/关闭均在锁外执行，避免回调阻塞状态读写。</li>
 * </ul>
 *
 * <p>边界：不含 TLS/WebSocket/相机/编码器/Android 服务/设置 UI；生产工厂 {@link #connect} 复用
 * {@link ModelScopeDeviceBridge#connect}（强制 wss:// + /ws/device，不内置地址/令牌）。尚未接入
 * RecordService/Manifest/设置界面，也未在真实魔搭网关或车机验证；仅在纯 JVM 用假连接器测试。</p>
 */
public final class ModelScopeDeviceSupervisor implements Closeable {
    public static final long DEFAULT_INITIAL_BACKOFF_MS = 1000L;
    public static final long DEFAULT_MAX_BACKOFF_MS = 30000L;
    public static final long DEFAULT_STABLE_MS = 10000L;

    /** 创建新的已启动 bridge 连接；生产实现调用 ModelScopeDeviceBridge.connect(config, source)。 */
    public interface Connector {
        ModelScopeDeviceBridge connect() throws Exception;
    }

    /** 可注入睡眠（测试用假实现记录退避并短睡；生产用 Thread.sleep）。 */
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    private final Connector connector;
    private final Sleeper sleeper;
    private final LongSupplier clockMs;
    private final long initialBackoffMs;
    private final long maxBackoffMs;
    private final long stableMs;

    private final Object lock = new Object();
    private final AtomicLong attempts = new AtomicLong();
    private final AtomicLong connects = new AtomicLong();
    private volatile boolean running = false;
    private volatile boolean closed = false;
    private volatile boolean userEnabled = false;
    private volatile ModelScopeDeviceBridge current;
    private volatile String lastError = "";
    private Thread worker;

    /**
     * 生产工厂：校验运行时配置（必须已显式启用且路径为 /ws/device）后创建监督器；
     * 不会自动 start，也不会自动启用远程订阅。真实连接在 start() 后由工作线程执行。
     */
    public static ModelScopeDeviceSupervisor connect(RemoteRelayConfig config, ModelScopeDeviceBridge.Source source) {
        if (config == null) throw new IllegalArgumentException("config required");
        if (source == null) throw new IllegalArgumentException("source required");
        if (!config.isUsable()) throw new IllegalStateException("relay config disabled");
        if (!ModelScopeDeviceBridge.DEVICE_PATH.equals(config.relayPath())) {
            throw new IllegalArgumentException("path must be /ws/device for ModelScope interface");
        }
        final RemoteRelayConfig cfg = config;
        final ModelScopeDeviceBridge.Source src = source;
        return new ModelScopeDeviceSupervisor(
                new Connector() {
                    @Override public ModelScopeDeviceBridge connect() throws Exception {
                        return ModelScopeDeviceBridge.connect(cfg, src);
                    }
                },
                new Sleeper() {
                    @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
                },
                new LongSupplier() {
                    @Override public long getAsLong() { return System.nanoTime() / 1_000_000L; }
                },
                DEFAULT_INITIAL_BACKOFF_MS, DEFAULT_MAX_BACKOFF_MS, DEFAULT_STABLE_MS);
    }

    public ModelScopeDeviceSupervisor(Connector connector, Sleeper sleeper, LongSupplier clockMs) {
        this(connector, sleeper, clockMs, DEFAULT_INITIAL_BACKOFF_MS, DEFAULT_MAX_BACKOFF_MS, DEFAULT_STABLE_MS);
    }

    public ModelScopeDeviceSupervisor(Connector connector, Sleeper sleeper, LongSupplier clockMs,
                                      long initialBackoffMs, long maxBackoffMs, long stableMs) {
        if (connector == null || sleeper == null || clockMs == null) throw new IllegalArgumentException("connector/sleeper/clock required");
        if (initialBackoffMs <= 0L || maxBackoffMs < initialBackoffMs || stableMs < 0L) {
            throw new IllegalArgumentException("invalid backoff/stable settings");
        }
        this.connector = connector;
        this.sleeper = sleeper;
        this.clockMs = clockMs;
        this.initialBackoffMs = initialBackoffMs;
        this.maxBackoffMs = maxBackoffMs;
        this.stableMs = stableMs;
    }

    /** 启动监督线程；幂等；关闭后为空操作。默认不启动。 */
    public void start() {
        synchronized (lock) {
            if (closed || running) return;
            running = true;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { runLoop(); }
            }, "DvrRemoteLink");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
    }

    /**
     * 记住本机用户是否允许远程查看并即时应用到当前 bridge。默认 false；
     * 新连接/重连得到的 bridge 会自动继承该值。false 会立即停止当前源（由 session 强制）。
     */
    public void setUserEnabled(boolean enabled) {
        userEnabled = enabled;
        ModelScopeDeviceBridge b = current;
        if (b != null) b.setUserEnabled(enabled);
    }

    public boolean isUserEnabled() { return userEnabled; }

    /** 停止监督并关闭当前连接，阻止重连；可再次 start()。阻塞至多约1.5s等待工作线程退出。 */
    public void stop() {
        ModelScopeDeviceBridge b;
        Thread t;
        synchronized (lock) {
            running = false;
            b = current;
            t = worker;
        }
        if (b != null) b.close();
        if (t != null) t.interrupt();
        if (t != null && t != Thread.currentThread()) {
            try { t.join(1500L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    @Override public void close() {
        synchronized (lock) { closed = true; }
        stop();
    }

    public boolean isRunning() { return running; }
    public boolean isClosed() { return closed; }
    public boolean isConnected() {
        ModelScopeDeviceBridge b = current;
        return b != null && !b.isClosed();
    }
    public ModelScopeDeviceBridge current() { return current; }
    public long attempts() { return attempts.get(); }
    public long connects() { return connects.get(); }
    public String lastError() { return lastError; }

    private void runLoop() {
        long backoff = initialBackoffMs;
        try {
            while (running && !closed) {
                ModelScopeDeviceBridge b = null;
                long connectedAt = 0L;
                try {
                    attempts.incrementAndGet();
                    b = connector.connect();
                    if (b == null) throw new IllegalStateException("connector returned null");
                    b.setUserEnabled(userEnabled);
                    synchronized (lock) {
                        if (!running || closed) {
                            b.close();
                            return;
                        }
                        current = b;
                        lastError = "";
                    }
                    connects.incrementAndGet();
                    connectedAt = clockMs.getAsLong();
                    while (running && !closed && !b.isClosed()) Thread.sleep(50L);
                    String reason = b.isClosed() ? b.stats().lastError : "";
                    synchronized (lock) { if (current == b) current = null; }
                    if (!running || closed) return;
                    lastError = (reason == null || reason.isEmpty()) ? "disconnected" : reason;
                    long lived = clockMs.getAsLong() - connectedAt;
                    if (lived >= stableMs) backoff = initialBackoffMs;
                    sleeper.sleep(backoff);
                    backoff = Math.min(maxBackoffMs, safeDouble(backoff));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable t) {
                    lastError = "connect failed: " + t.getClass().getSimpleName();
                    if (!running || closed) return;
                    try {
                        sleeper.sleep(backoff);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    backoff = Math.min(maxBackoffMs, safeDouble(backoff));
                } finally {
                    if (b != null) {
                        synchronized (lock) { if (current == b) current = null; }
                        try { b.close(); } catch (Throwable ignored) { }
                    }
                }
            }
        } finally {
            ModelScopeDeviceBridge last;
            synchronized (lock) {
                last = current;
                current = null;
                running = false;
            }
            if (last != null) {
                try { last.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private static long safeDouble(long v) {
        return v > Long.MAX_VALUE / 2L ? Long.MAX_VALUE : v * 2L;
    }
}
