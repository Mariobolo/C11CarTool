package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 可选真实 TLS 回环自测（需外部 keytool 生成临时 PKCS12 服务端密钥库，并用系统属性指定信任库）。
 * 仅连接 127.0.0.1 临时端口；不访问外网。证书 CN=localhost、SAN=dns:localhost。
 * 用法：java -Djavax.net.ssl.trustStore=trust.p12 -Djavax.net.ssl.trustStorePassword=changeit
 *        -Djavax.net.ssl.trustStoreType=PKCS12 -cp out com.c11.dvr.remote.RemoteWebSocketTlsLoopbackSelfTest server.p12 changeit
 */
public final class RemoteWebSocketTlsLoopbackSelfTest {
    private static final String TOKEN = "0123456789abcdefghijklmnopqrstuvwx";
    private static int pass = 0, fail = 0;
    private static void check(boolean c, String m) { if (!c) throw new AssertionError(m); }
    private static void ok(String name, boolean c) { if (c) { pass++; System.out.println("PASS " + name); } else { fail++; System.out.println("FAIL " + name); } }
    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static byte[] serverFrame(boolean fin, int opcode, byte[] payload) {
        int len = payload.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write((fin ? 0x80 : 0) | opcode);
        if (len <= 125) o.write(len);
        else { o.write(126); o.write((len >>> 8) & 0xFF); o.write(len & 0xFF); }
        o.write(payload, 0, len);
        return o.toByteArray();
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

    private static String header(String req, String name) {
        String[] lines = req.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx > 0 && lines[i].substring(0, idx).trim().equalsIgnoreCase(name)) return lines[i].substring(idx + 1).trim();
        }
        return null;
    }

    private static void write101(Socket s, String req) throws IOException {
        String key = header(req, "Sec-WebSocket-Key");
        check(key != null && key.length() == 24, "key length");
        String resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + RemoteWebSocketHandshake.accept(key) + "\r\n\r\n";
        OutputStream o = s.getOutputStream();
        o.write(resp.getBytes(StandardCharsets.ISO_8859_1));
        o.flush();
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] b = new byte[n]; int off = 0;
        while (off < n) { int r = in.read(b, off, n - off); if (r < 0) throw new EOFException("truncated"); off += r; }
        return b;
    }

    private static final class ClientFrame {
        final int opcode; final byte[] payload;
        ClientFrame(int opcode, byte[] payload) { this.opcode = opcode; this.payload = payload; }
    }

    private static ClientFrame readClientFrameFull(InputStream in) throws IOException {
        int b0 = in.read(), b1 = in.read();
        if (b0 < 0 || b1 < 0) throw new EOFException("client frame missing");
        check((b1 & 0x80) != 0, "client frame masked");
        int len = b1 & 0x7F;
        if (len == 126) len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
        byte[] mask = readExactly(in, 4);
        byte[] data = readExactly(in, len);
        for (int i = 0; i < data.length; i++) data[i] = (byte) (data[i] ^ mask[i & 3]);
        return new ClientFrame(b0 & 0x0F, data);
    }

    public static void main(String[] args) {
        try {
            check(args.length >= 2, "usage: server.p12 password");
            char[] password = args[1].toCharArray();
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (FileInputStream fis = new FileInputStream(args[0])) { ks.load(fis, password); }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, password);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            final SSLServerSocket server = (SSLServerSocket) ctx.getServerSocketFactory()
                    .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            final int port = server.getLocalPort();
            final Throwable[] serverError = new Throwable[1];
            Thread t = new Thread(() -> {
                try {
                    // 1) 正常 TLS WebSocket 会话
                    try (SSLSocket s = (SSLSocket) server.accept()) {
                        s.setSoTimeout(5000);
                        s.startHandshake();
                        InputStream in = s.getInputStream();
                        String req = readHttpRequest(in);
                        check(req.startsWith("GET /dvr/relay HTTP/1.1\r\n"), "request line");
                        check(("localhost:" + port).equals(header(req, "Host")), "Host header localhost:port");
                        check(TOKEN.equals(header(req, "X-Device-Token")), "token header");
                        write101(s, req);
                        OutputStream o = s.getOutputStream();
                        o.write(serverFrame(true, RemoteWebSocketFrame.OP_BINARY, utf8("tls-hello")));
                        o.flush();
                        ClientFrame cf = readClientFrameFull(in);
                        check(cf.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(cf.payload, utf8("tls-client")), "client payload over TLS");
                        o.write(serverFrame(true, RemoteWebSocketFrame.OP_CLOSE, new byte[]{3, (byte) 0xE8}));
                        o.flush();
                        ClientFrame close = readClientFrameFull(in);
                        check(close.opcode == RemoteWebSocketFrame.OP_CLOSE && Arrays.equals(close.payload, new byte[]{3, (byte) 0xE8}), "close echo over TLS");
                    }
                    // 2) 主机名不匹配连接：客户端应拒绝；服务端只接受连接并尝试握手，异常可忽略
                    try (SSLSocket s2 = (SSLSocket) server.accept()) {
                        s2.setSoTimeout(5000);
                        try { s2.startHandshake(); } catch (IOException ignored) { }
                    }
                } catch (Throwable ex) { serverError[0] = ex; }
            }, "ws-tls-selftest-server");
            t.setDaemon(true);
            t.start();

            // 真实生产入口：wss://localhost:<port> → SSLSocketFactory 包装 + HTTPS 主机名校验 + SNI
            RemoteRelayConfig cfg = RemoteRelayConfig.create(true, "wss://localhost:" + port + "/dvr/relay", TOKEN);
            check(SSLSocketFactory.getDefault() != null, "default SSLSocketFactory available");
            try (RemoteWebSocketClient c = RemoteWebSocketClient.connect(cfg)) {
                Frame f = c.readMessage();
                ok("real TLS loopback handshake + server binary received", f != null && f.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(f.payload, utf8("tls-hello")));
                c.sendBinary(utf8("tls-client"));
                Frame eof = c.readMessage();
                ok("real TLS close handshake yields null and closes", eof == null && c.isClosed());
            }

            // 同一证书仅 SAN=dns:localhost；改用 IP 主机名必须被端点识别拒绝
            RemoteRelayConfig bad = RemoteRelayConfig.create(true, "wss://127.0.0.1:" + port + "/dvr/relay", TOKEN);
            boolean rejected = false;
            try (RemoteWebSocketClient ignored = RemoteWebSocketClient.connect(bad)) {
            } catch (IOException expected) {
                rejected = true;
                System.out.println("PASS hostname mismatch rejected (" + expected.getClass().getSimpleName() + ")");
                pass++;
            }
            if (!rejected) { fail++; System.out.println("FAIL hostname mismatch was accepted"); }

            t.join(7000);
            if (t.isAlive()) { fail++; System.out.println("FAIL TLS server thread hung"); }
            if (serverError[0] != null) { fail++; System.out.println("FAIL TLS server error: " + serverError[0]); serverError[0].printStackTrace(System.out); }
            server.close();
        } catch (Throwable ex) {
            fail++;
            System.out.println("FAIL unexpected " + ex);
            ex.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
