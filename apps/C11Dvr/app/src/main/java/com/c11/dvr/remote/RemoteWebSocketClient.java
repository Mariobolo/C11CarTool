package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.MessageAssembler;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import javax.net.SocketFactory;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * [0.1.0-rc.27 远程查看准备] 最小 TLS WebSocket 客户端传输层（纯 Java，无 Android 依赖）。
 *
 * <p>只实现远程查看所需的客户端侧：TCP 连接 → TLS（默认 {@link SSLSocketFactory}，启用 HTTPS 端点识别/SNI）
 * → RFC6455 HTTP Upgrade → 帧收发。生产入口 {@link #connect(RemoteRelayConfig)} 只接受
 * {@code wss://} 且显式启用（{@code config.isUsable()}）的配置；不连接任何内置地址，不记录令牌或完整请求/响应。
 * </p>
 *
 * <p>安全/健壮性：</p>
 * <ul>
 *   <li>握手响应逐字节读取到 CRLFCRLF，上限 8192 字节，避免 BufferedReader 预读吞掉首帧；</li>
 *   <li>响应不匹配只抛 "websocket handshake rejected"，不回显服务端原文/令牌；</li>
 *   <li>读消息自动回复 Ping（Pong 回显原载荷）、忽略 Pong；收到 Close 回送 Close 后返回 null；</li>
 *   <li>数据帧经 {@link MessageAssembler} 分片重组；协议错误/IO 错误/EOF 均关闭 socket 后抛出或返回；</li>
 *   <li>发送使用客户端掩码帧；读写分别加锁，允许一个线程阻塞读消息时另一线程发送；</li>
 *   <li>{@link #connectPlainForTest} 仅包内可见，仅供回环自测验证握手与帧路径，不用于生产。</li>
 * </ul>
 *
 * <p>边界：仍只是传输层；未接入相机/编码器/中转服务端/网页端/登录/业务消息路由；TLS 默认信任系统 CA。
 * 文本帧按字节返回，不做 UTF-8 强校验（远程视频使用二进制帧）；不处理 HTTP 代理/重定向/压缩扩展。</p>
 */
public final class RemoteWebSocketClient implements Closeable {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 8000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 120000;
    public static final int MAX_HANDSHAKE_RESPONSE_BYTES = 8192;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final int maxPayloadBytes;
    private final int maxMessageBytes;
    private final Object readLock = new Object();
    private final Object writeLock = new Object();
    private volatile boolean closed = false;
    private boolean closeSent = false;

    private RemoteWebSocketClient(Socket socket, InputStream in, OutputStream out,
                                  int maxPayloadBytes, int maxMessageBytes) {
        if (maxPayloadBytes <= 0 || maxMessageBytes <= 0) throw new IllegalArgumentException("limits must be > 0");
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.maxPayloadBytes = maxPayloadBytes;
        this.maxMessageBytes = maxMessageBytes;
    }

    /** 生产入口：仅 wss:// + 已启用配置；TLS 使用系统默认 SSLSocketFactory 并进行 HTTPS 主机名校验。 */
    public static RemoteWebSocketClient connect(RemoteRelayConfig config)
            throws IOException, ProtocolException {
        return connectInternal(config, true, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS,
                RemoteWebSocketFrame.DEFAULT_MAX_PAYLOAD_BYTES, RemoteWebSocketFrame.DEFAULT_MAX_MESSAGE_BYTES);
    }

    /**
     * 测试专用（包内可见）：与生产共用 TCP 握手/帧逻辑，但不做 TLS 包装，仅供 127.0.0.1 回环自测。
     * 业务代码不得调用。
     */
    static RemoteWebSocketClient connectPlainForTest(RemoteRelayConfig config, int connectTimeoutMs, int readTimeoutMs,
                                                     int maxPayloadBytes, int maxMessageBytes)
            throws IOException, ProtocolException {
        return connectInternal(config, false, connectTimeoutMs, readTimeoutMs, maxPayloadBytes, maxMessageBytes);
    }

    private static RemoteWebSocketClient connectInternal(RemoteRelayConfig config, boolean tls,
                                                         int connectTimeoutMs, int readTimeoutMs,
                                                         int maxPayloadBytes, int maxMessageBytes)
            throws IOException, ProtocolException {
        if (config == null) throw new IllegalArgumentException("config == null");
        if (!config.isUsable()) throw new IllegalStateException("relay config disabled");
        if (connectTimeoutMs <= 0 || readTimeoutMs <= 0) throw new IllegalArgumentException("timeouts must be > 0");
        if (maxPayloadBytes <= 0 || maxMessageBytes <= 0) throw new IllegalArgumentException("limits must be > 0");
        final String host = config.relayHost();
        final int port;
        final String path;
        try {
            URI uri = new URI(config.relayUrl());
            int p = uri.getPort();
            port = p > 0 ? p : 443;
            path = config.relayPath();
        } catch (Exception e) {
            throw new IOException("invalid relay url");
        }
        if (port <= 0 || port > 65535) throw new IOException("invalid relay port");

        Socket conn = null;
        try {
            Socket raw = SocketFactory.getDefault().createSocket();
            // [rc.28] 创建后立即纳入统一关闭路径：connect/handshake 任一步失败都关闭底层 socket，避免 fd 泄漏。
            conn = raw;
            raw.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            raw.setSoTimeout(readTimeoutMs);
            raw.setTcpNoDelay(true);
            if (tls) {
                SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) sf.createSocket(raw, host, port, true);
                ssl.setSoTimeout(readTimeoutMs);
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
                ssl.startHandshake();
                conn = ssl;
            }
            String hostHeader = port == 443 ? host : host + ":" + port;
            String key = RemoteWebSocketHandshake.newKey();
            String request = RemoteWebSocketHandshake.buildRequest(hostHeader, path, key,
                    config.deviceTokenForConnect(), config.userAgent());
            OutputStream out = conn.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = conn.getInputStream();
            String response = readHttpHeader(in, MAX_HANDSHAKE_RESPONSE_BYTES);
            if (!RemoteWebSocketHandshake.verifyResponse(response, key)) {
                throw new ProtocolException("websocket handshake rejected");
            }
            return new RemoteWebSocketClient(conn, in, out, maxPayloadBytes, maxMessageBytes);
        } catch (IOException e) {
            closeQuietly(conn);
            throw e;
        } catch (ProtocolException e) {
            closeQuietly(conn);
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(conn);
            throw e;
        }
    }

    private static String readHttpHeader(InputStream in, int maxBytes) throws IOException, ProtocolException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        int state = 0;
        while (buf.size() < maxBytes) {
            int b = in.read();
            if (b < 0) throw new EOFException("handshake response truncated");
            buf.write(b);
            if (b == '\r') state = (state == 2) ? 3 : 1;
            else if (b == '\n') state = (state == 1) ? 2 : (state == 3 ? 4 : 0);
            else state = 0;
            if (state == 4) return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        throw new ProtocolException("handshake response headers too large");
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (Throwable ignored) { }
    }

    public boolean isClosed() { return closed; }

    /** 发送一条完整二进制消息（单帧 FIN=1，客户端掩码）。 */
    public void sendBinary(byte[] payload) throws IOException {
        synchronized (writeLock) {
            if (closed) throw new IOException("websocket closed");
            byte[] frame;
            try {
                frame = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, payload, true);
            } catch (ProtocolException e) {
                throw new IOException("encode failed: " + e.getMessage());
            }
            try {
                out.write(frame);
                out.flush();
            } catch (IOException e) {
                markClosed();
                throw e;
            }
        }
    }

    /** 发送一条完整文本消息（单帧 FIN=1、UTF-8、客户端掩码；用于 device state 等低速率控制/状态文本）。 */
    public void sendText(String text) throws IOException {
        if (text == null) throw new IOException("text required");
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            if (closed) throw new IOException("websocket closed");
            byte[] frame;
            try {
                frame = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_TEXT, payload, true);
            } catch (ProtocolException e) {
                throw new IOException("encode failed: " + e.getMessage());
            }
            try {
                out.write(frame);
                out.flush();
            } catch (IOException e) {
                markClosed();
                throw e;
            }
        }
    }

    private void sendControl(int opcode, byte[] payload) throws IOException {
        synchronized (writeLock) {
            if (closed) throw new IOException("websocket closed");
            byte[] frame;
            try {
                frame = RemoteWebSocketFrame.encodeClient(opcode, payload, true);
            } catch (ProtocolException e) {
                throw new IOException("encode failed: " + e.getMessage());
            }
            out.write(frame);
            out.flush();
            if (opcode == RemoteWebSocketFrame.OP_CLOSE) closeSent = true;
        }
    }

    /**
     * 读取下一条完整数据消息（TEXT/BINARY）。控制帧自动处理：Ping→回 Pong 并继续；Pong→忽略并继续；
     * Close→回送 Close、关闭连接并返回 null；对端正常 EOF 返回 null。协议/IO 错误关闭连接后抛出。
     */
    public Frame readMessage() throws IOException, ProtocolException {
        synchronized (readLock) {
            if (closed) return null;
            MessageAssembler assembler = new MessageAssembler(maxMessageBytes);
            try {
                while (true) {
                    Frame f = RemoteWebSocketFrame.decodeServer(in, maxPayloadBytes);
                    if (f == null) {
                        markClosed();
                        return null;
                    }
                    if (f.opcode == RemoteWebSocketFrame.OP_PING) {
                        sendControl(RemoteWebSocketFrame.OP_PONG, f.payload);
                        continue;
                    }
                    if (f.opcode == RemoteWebSocketFrame.OP_PONG) continue;
                    if (f.opcode == RemoteWebSocketFrame.OP_CLOSE) {
                        try {
                            synchronized (writeLock) {
                                if (!closeSent && !closed) {
                                    out.write(RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_CLOSE, f.payload, true));
                                    out.flush();
                                    closeSent = true;
                                }
                            }
                        } catch (IOException | ProtocolException ignored) { }
                        markClosed();
                        return null;
                    }
                    Frame complete = assembler.accept(f);
                    if (complete != null) return complete;
                }
            } catch (IOException e) {
                markClosed();
                throw e;
            } catch (ProtocolException e) {
                markClosed();
                throw e;
            }
        }
    }

    private void markClosed() {
        closed = true;
        closeQuietly(socket);
    }

    /** 尽力发送 Close（空载荷）并关闭 socket；幂等，不抛异常。 */
    @Override public void close() {
        if (closed) return;
        synchronized (writeLock) {
            if (!closed && !closeSent) {
                try {
                    out.write(RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_CLOSE, new byte[0], true));
                    out.flush();
                    closeSent = true;
                } catch (Throwable ignored) { }
            }
        }
        markClosed();
    }
}
