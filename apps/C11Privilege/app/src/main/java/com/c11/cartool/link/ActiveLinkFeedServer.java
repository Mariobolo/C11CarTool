package com.c11.cartool.link;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ActiveLink 事件输入桥：监听本机回环 TCP（默认 127.0.0.1:18093），接收 native vsomeip
 * daemon 在事件回调里直接推送的行（[MSG] evt=... len=... data=...），立即交给
 * {@link VehicleSignalNormalizer} 转为 canonical 事件/遥测。
 *
 * <p>这是事件驱动通道（阻塞 read 被数据唤醒），不是文件轮询；每个连接一个守护线程。
 * 仅绑定 loopback；后续可加 daemon 与底座共享的握手密钥/白名单。</p>
 */
public final class ActiveLinkFeedServer {
    public static final int DEFAULT_PORT = 18093;
    private static final int MAX_LINE = 2048;

    public interface LogSink { void log(String msg); }

    private final VehicleSignalNormalizer normalizer;
    private final ServerSocket server;
    private final Thread acceptThread;
    private volatile boolean running = true;
    private volatile LogSink logSink;
    private final AtomicLong connections = new AtomicLong(0);
    private final AtomicLong active = new AtomicLong(0);
    private final AtomicLong lines = new AtomicLong(0);
    private final AtomicLong parsed = new AtomicLong(0);
    private final AtomicLong errors = new AtomicLong(0);

    public ActiveLinkFeedServer(int port, VehicleSignalNormalizer normalizer) throws Exception {
        this.normalizer = normalizer;
        ServerSocket ss = null;
        Exception last = null;
        for (int i = 0; i < 8; i++) {
            try {
                ss = new ServerSocket(port + i, 8, InetAddress.getByName("127.0.0.1"));
                break;
            } catch (Exception e) {
                last = e;
            }
        }
        if (ss == null) throw last != null ? last : new Exception("cannot bind feed port");
        this.server = ss;
        this.acceptThread = new Thread(this::acceptLoop, "c11-link-feed");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    public int getPort() { return server.getLocalPort(); }
    public long getActiveConnections() { return active.get(); }
    public long getConnections() { return connections.get(); }
    public long getLines() { return lines.get(); }
    public void setLogSink(LogSink s) { this.logSink = s; }

    private void log(String msg) {
        LogSink s = logSink;
        if (s != null) {
            try { s.log(msg); } catch (Throwable ignored) { }
        }
    }

    private void acceptLoop() {
        while (running && !server.isClosed()) {
            try {
                final Socket c = server.accept();
                long n = connections.incrementAndGet();
                log("daemon connected #" + n + " from " + c.getRemoteSocketAddress());
                Thread t = new Thread(() -> readLoop(c), "c11-link-feed-conn");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (running) {
                    try { Thread.sleep(200L); } catch (InterruptedException ignored) { }
                }
            }
        }
    }

    private void readLoop(Socket c) {
        active.incrementAndGet();
        try (Socket sock = c;
             BufferedReader br = new BufferedReader(
                     new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (running && (line = br.readLine()) != null) {
                if (line.length() > MAX_LINE) {
                    line = line.substring(0, MAX_LINE);
                }
                lines.incrementAndGet();
                if (line.startsWith("[MSG]") || line.contains(" evt=")) {
                    if (normalizer.ingestLine(line)) parsed.incrementAndGet();
                    else errors.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
            // daemon 断开/重启：等待下一次连接
        } finally {
            active.decrementAndGet();
            log("daemon disconnected");
        }
    }

    public String statsJson() {
        return "{\"port\":" + getPort() + ",\"connections\":" + connections.get()
                + ",\"active\":" + active.get()
                + ",\"lines\":" + lines.get() + ",\"parsed\":" + parsed.get()
                + ",\"errors\":" + errors.get() + "}";
    }

    public void stop() {
        running = false;
        try { server.close(); } catch (Throwable ignored) { }
    }
}
