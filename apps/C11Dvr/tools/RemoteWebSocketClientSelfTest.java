package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** 本机回环自测：不访问任何外部网络；仅验证握手/帧/控制帧路径，不验证真实 TLS 证书链。 */
public final class RemoteWebSocketClientSelfTest {
    private static int pass = 0, fail = 0;
    private static final String TOKEN = "0123456789abcdefghijklmnopqrstuvwx";
    private static final byte[] CLOSE_1000 = new byte[]{3, (byte) 0xE8};

    private interface ThrowingRunnable { void run() throws Exception; }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void runCase(String name, ThrowingRunnable r) {
        try { r.run(); pass++; System.out.println("PASS " + name); }
        catch (Throwable t) {
            fail++;
            System.out.println("FAIL " + name + " (" + t + ")");
            t.printStackTrace(System.out);
        }
    }

    private static void expect(Class<? extends Throwable> type, ThrowingRunnable r) throws Exception {
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return;
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing thrown");
    }

    private static RemoteRelayConfig configFor(int port, boolean enabled) {
        return RemoteRelayConfig.create(enabled, "wss://127.0.0.1:" + port + "/dvr/relay", TOKEN);
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static void writeAscii(OutputStream o, String s) throws IOException {
        o.write(s.getBytes(StandardCharsets.ISO_8859_1));
        o.flush();
    }

    private static byte[] serverFrame(boolean fin, int opcode, byte[] payload) {
        int len = payload.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write((fin ? 0x80 : 0) | opcode);
        if (len <= 125) o.write(len);
        else if (len <= 0xFFFF) { o.write(126); o.write((len >>> 8) & 0xFF); o.write(len & 0xFF); }
        else {
            o.write(127);
            long l = len;
            for (int s = 56; s >= 0; s -= 8) o.write((int) ((l >>> s) & 0xFF));
        }
        o.write(payload, 0, len);
        return o.toByteArray();
    }

    private static final class ClientFrame {
        final boolean fin; final int opcode; final byte[] payload;
        ClientFrame(boolean fin, int opcode, byte[] payload) { this.fin = fin; this.opcode = opcode; this.payload = payload; }
    }

    /** 读取客户端发来的 masked 帧并校验 MASK 位。 */
    private static ClientFrame readClientFrame(InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0) throw new EOFException("client frame missing");
        int b1 = in.read();
        if (b1 < 0) throw new EOFException("client frame header truncated");
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        if (!masked) throw new AssertionError("client frame must be masked");
        long len = b1 & 0x7F;
        if (len == 126) { len = ((in.read() & 0xFFL) << 8) | (in.read() & 0xFFL); }
        else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | (in.read() & 0xFFL); }
        byte[] mask = readExactly(in, 4);
        byte[] data = readExactly(in, (int) len);
        for (int i = 0; i < data.length; i++) data[i] = (byte) (data[i] ^ mask[i & 3]);
        return new ClientFrame(fin, opcode, data);
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new EOFException("truncated: expected " + n + " got " + off);
            off += r;
        }
        return b;
    }

    private static String readHttpRequest(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        int state = 0;
        while (buf.size() < 8192) {
            int b = in.read();
            if (b < 0) throw new EOFException("request truncated");
            buf.write(b);
            if (b == '\r') state = (state == 2) ? 3 : 1;
            else if (b == '\n') state = (state == 1) ? 2 : (state == 3 ? 4 : 0);
            else state = 0;
            if (state == 4) return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        throw new AssertionError("request too large");
    }

    private static String header(String request, String name) {
        String[] lines = request.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx <= 0) continue;
            if (lines[i].substring(0, idx).trim().equalsIgnoreCase(name)) return lines[i].substring(idx + 1).trim();
        }
        return null;
    }

    private static void write101(Socket s, String request) throws IOException {
        String key = header(request, "Sec-WebSocket-Key");
        check(key != null && key.length() == 24, "client key must be 24 chars");
        String resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + RemoteWebSocketHandshake.accept(key) + "\r\n\r\n";
        writeAscii(s.getOutputStream(), resp);
    }

    private interface Handler { void handle(Socket s, String request, TestServer server) throws Exception; }

    private static final class TestServer implements AutoCloseable {
        final ServerSocket serverSocket;
        final Thread thread;
        volatile Throwable error;
        TestServer(Handler h) throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            serverSocket.setSoTimeout(5000);
            thread = new Thread(() -> {
                try (Socket s = serverSocket.accept()) {
                    s.setSoTimeout(3000);
                    String req = readHttpRequest(s.getInputStream());
                    h.handle(s, req, this);
                } catch (Throwable t) { error = t; }
            }, "ws-client-selftest-server");
            thread.setDaemon(true);
            thread.start();
        }
        int port() { return serverSocket.getLocalPort(); }
        @Override public void close() {
            try { serverSocket.close(); } catch (Throwable ignored) { }
            try { thread.join(6000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (thread.isAlive()) { fail++; System.out.println("FAIL server thread hung"); }
            if (error != null) throw new AssertionError("server error: " + error, error);
        }
    }

    public static void main(String[] args) {
        runCase("disabled config rejected before network", () -> {
            RemoteRelayConfig dis = configFor(1, false);
            expect(IllegalStateException.class, () -> RemoteWebSocketClient.connectPlainForTest(dis, 500, 500, 1024, 1024));
        });
        runCase("null config rejected", () ->
                expect(IllegalArgumentException.class, () -> RemoteWebSocketClient.connect(null)));
        runCase("non-positive timeout rejected before network", () ->
                expect(IllegalArgumentException.class, () -> RemoteWebSocketClient.connectPlainForTest(configFor(1, true), 0, 500, 1024, 1024)));
        runCase("connection refused surfaces as IOException", () -> {
            int deadPort;
            try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                deadPort = tmp.getLocalPort();
            }
            expect(IOException.class, () -> RemoteWebSocketClient.connectPlainForTest(configFor(deadPort, true), 1000, 1000, 1024, 1024));
        });

        runCase("handshake, binary send/recv, ping->pong, close echo, post-close send fails", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                check(req.startsWith("GET /dvr/relay HTTP/1.1\r\n"), "request line: " + req);
                check(("127.0.0.1:" + server.port()).equals(header(req, "Host")), "Host header should include port");
                check("websocket".equalsIgnoreCase(header(req, "Upgrade")), "Upgrade header");
                check(header(req, "Connection").toLowerCase().contains("upgrade"), "Connection header");
                check("13".equals(header(req, "Sec-WebSocket-Version")), "version header");
                check(TOKEN.equals(header(req, "X-Device-Token")), "device token header");
                check(header(req, "Sec-WebSocket-Key").length() == 24, "key length");
                write101(s, req);
                OutputStream o = s.getOutputStream();
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_BINARY, utf8("hello")));
                o.flush();
                ClientFrame cf = readClientFrame(s.getInputStream());
                check(cf.fin && cf.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(cf.payload, utf8("from-client")), "client masked binary payload");
                byte[] ping = utf8("p1");
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_PING, ping));
                o.flush();
                ClientFrame pong = readClientFrame(s.getInputStream());
                check(pong.fin && pong.opcode == RemoteWebSocketFrame.OP_PONG && Arrays.equals(pong.payload, ping), "client Pong echoes Ping payload");
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_BINARY, utf8("second")));
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_CLOSE, CLOSE_1000));
                o.flush();
                ClientFrame close = readClientFrame(s.getInputStream());
                check(close.fin && close.opcode == RemoteWebSocketFrame.OP_CLOSE && Arrays.equals(close.payload, CLOSE_1000), "client echoes Close payload");
            })) {
                RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 1024, 1024);
                try {
                    Frame f1 = c.readMessage();
                    check(f1 != null && f1.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(f1.payload, utf8("hello")), "first binary");
                    c.sendBinary(utf8("from-client"));
                    Frame f2 = c.readMessage();
                    check(f2 != null && f2.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(f2.payload, utf8("second")), "ping auto-handled then second binary");
                    Frame fin = c.readMessage();
                    check(fin == null, "Close yields null");
                    check(c.isClosed(), "client closed after Close");
                    expect(IOException.class, () -> c.sendBinary(utf8("after-close")));
                } finally { c.close(); }
            }
        });

        runCase("fragmented text reassembly, unsolicited Pong ignored, interleaved Ping answered", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                OutputStream o = s.getOutputStream();
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_PONG, utf8("ignored")));
                o.write(serverFrame(false, RemoteWebSocketFrame.OP_TEXT, utf8("ab")));
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_PING, utf8("hb")));
                o.write(serverFrame(false, RemoteWebSocketFrame.OP_CONTINUATION, utf8("cd")));
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_CONTINUATION, utf8("ef")));
                o.flush();
                ClientFrame pong = readClientFrame(s.getInputStream());
                check(pong.opcode == RemoteWebSocketFrame.OP_PONG && Arrays.equals(pong.payload, utf8("hb")), "pong mid-fragment");
            })) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 1024, 1024)) {
                    Frame f = c.readMessage();
                    check(f != null && f.opcode == RemoteWebSocketFrame.OP_TEXT && Arrays.equals(f.payload, utf8("abcdef")), "complete text message");
                    Frame eof = c.readMessage();
                    check(eof == null && c.isClosed(), "peer EOF yields null and closed");
                }
            }
        });

        runCase("bad Sec-WebSocket-Accept rejected without leaking token", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                String key = header(req, "Sec-WebSocket-Key");
                writeAscii(s.getOutputStream(), "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: invalid\r\n\r\n");
                check(key != null, "key present");
            })) {
                try {
                    RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 2000, 1024, 1024);
                    throw new AssertionError("bad accept should be rejected");
                } catch (ProtocolException e) {
                    check("websocket handshake rejected".equals(e.getMessage()), "generic rejection message");
                    check(!String.valueOf(e.getMessage()).contains(TOKEN), "token not leaked in error");
                }
            }
        });

        runCase("non-101 HTTP response rejected", () -> {
            try (TestServer srv = new TestServer((s, req, server) ->
                    writeAscii(s.getOutputStream(), "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"))) {
                expect(ProtocolException.class, () -> RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 2000, 1024, 1024));
            }
        });

        runCase("oversized handshake headers rejected", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                try {
                    StringBuilder sb = new StringBuilder("HTTP/1.1 101 Switching Protocols\r\n");
                    for (int i = 0; i < 200; i++) sb.append("X-Fill-").append(i).append(": aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\r\n");
                    writeAscii(s.getOutputStream(), sb.toString());
                } catch (IOException ignored) { }
            })) {
                try {
                    RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 2000, 1024, 1024);
                    throw new AssertionError("oversized headers should be rejected");
                } catch (ProtocolException e) {
                    check(e.getMessage().contains("too large"), "oversize message");
                }
            }
        });

        runCase("truncated handshake response raises EOF", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                try { writeAscii(s.getOutputStream(), "HTTP/1.1 101 Switching"); } catch (IOException ignored) { }
            })) {
                try {
                    RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 2000, 1024, 1024);
                    throw new AssertionError("truncated response should fail");
                } catch (EOFException expected) { }
            }
        });

        runCase("clean EOF after handshake yields null on read", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> write101(s, req))) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 1024, 1024)) {
                    Frame f = c.readMessage();
                    check(f == null && c.isClosed(), "EOF -> null + closed");
                }
            }
        });

        runCase("single frame above maxPayload rejected before allocation", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                s.getOutputStream().write(serverFrame(true, RemoteWebSocketFrame.OP_BINARY, new byte[9]));
                s.getOutputStream().flush();
            })) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 8, 16)) {
                    expect(ProtocolException.class, c::readMessage);
                    check(c.isClosed(), "protocol error closes client");
                }
            }
        });

        runCase("fragmented message above maxMessage rejected", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                OutputStream o = s.getOutputStream();
                o.write(serverFrame(false, RemoteWebSocketFrame.OP_BINARY, utf8("12345")));
                o.write(serverFrame(true, RemoteWebSocketFrame.OP_CONTINUATION, utf8("67890")));
                o.flush();
            })) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 16, 8)) {
                    expect(ProtocolException.class, c::readMessage);
                    check(c.isClosed(), "oversize message closes client");
                }
            }
        });

        runCase("single frame above maxMessage rejected", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                s.getOutputStream().write(serverFrame(true, RemoteWebSocketFrame.OP_BINARY, utf8("12345")));
                s.getOutputStream().flush();
            })) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 16, 4)) {
                    expect(ProtocolException.class, c::readMessage);
                    check(c.isClosed(), "single oversize message closes client");
                }
            }
        });

        runCase("masked server frame rejected", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                byte[] masked = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, utf8("x"), true);
                s.getOutputStream().write(masked);
                s.getOutputStream().flush();
            })) {
                try (RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 1024, 1024)) {
                    expect(ProtocolException.class, c::readMessage);
                    check(c.isClosed(), "masked server frame closes client");
                }
            }
        });

        runCase("close is idempotent, sends empty Close and blocks later sends", () -> {
            try (TestServer srv = new TestServer((s, req, server) -> {
                write101(s, req);
                ClientFrame cf = readClientFrame(s.getInputStream());
                check(cf.fin && cf.opcode == RemoteWebSocketFrame.OP_CLOSE && cf.payload.length == 0, "empty close frame");
            })) {
                RemoteWebSocketClient c = RemoteWebSocketClient.connectPlainForTest(configFor(srv.port(), true), 2000, 3000, 1024, 1024);
                c.close();
                c.close();
                check(c.isClosed(), "closed after close()");
                check(c.readMessage() == null, "read after local close returns null");
                expect(IOException.class, () -> c.sendBinary(utf8("x")));
            }
        });

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
