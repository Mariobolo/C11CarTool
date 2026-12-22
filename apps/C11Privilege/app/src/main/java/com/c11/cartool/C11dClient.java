package com.c11.cartool;

import com.c11.cartool.link.MiniJson;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * c11d 常驻特权执行服务的纯 Java 客户端（2026-12-22 P0/P2 离线基础）。
 *
 * <p>协议：单行 JSON over TCP（默认 127.0.0.1:45110），每请求带 token；响应为单行 JSON。</p>
 * <p>本类不依赖 Android，可在 JVM 离线测试；默认只连回环地址（调用方仍应校验 host）。</p>
 */
public final class C11dClient {
    public static final int DEFAULT_PORT = 45110;
    public static final String CHANNEL = "c11d";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private final String host;
    private final int port;
    private final String token;
    private final int connectTimeoutMs;

    public C11dClient(String host, int port, String token, int connectTimeoutMs) {
        this.host = host == null || host.isEmpty() ? "127.0.0.1" : host;
        this.port = port > 0 ? port : DEFAULT_PORT;
        this.token = token == null ? "" : token;
        this.connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : 1200;
    }

    public C11dClient(int port, String token) {
        this("127.0.0.1", port, token, 1200);
    }

    /** 执行结果（通用 ping/status/exec 通用字段；不需要的字段保持默认）。 */
    public static final class Result {
        public boolean ok;
        public boolean pong;
        public boolean timeout;
        public boolean truncated;
        public int exit = -1;
        public long durationMs = -1L;
        public int pid = -1;
        public int workers;
        public int queue;
        public String out = "";
        public String err = "";
        public String error = "";
        public String channel = CHANNEL;
        public String version = "";
        public String raw = "";

        @Override public String toString() {
            return "Result{ok=" + ok + ", exit=" + exit + ", timeout=" + timeout + ", truncated=" + truncated
                    + ", durationMs=" + durationMs + ", pid=" + pid + ", workers=" + workers + ", queue=" + queue
                    + ", outLen=" + (out == null ? 0 : out.length()) + ", err=" + err + ", error=" + error + "}";
        }
    }

    public Result ping() {
        return request("ping", null, 0, 0, 3000);
    }

    public Result status() {
        return request("status", null, 0, 0, 5000);
    }

    public Result exec(String cmd, int timeoutMs) {
        return exec(cmd, timeoutMs, 65536);
    }

    public Result exec(String cmd, int timeoutMs, int maxOutput) {
        if (cmd == null || cmd.isEmpty()) {
            Result r = new Result();
            r.ok = false; r.error = "missing cmd";
            return r;
        }
        int readTimeout = Math.max(5000, timeoutMs + 5000);
        return request("exec", cmd, timeoutMs, maxOutput, readTimeout);
    }

    private Result request(String op, String cmd, int timeoutMs, int maxOutput, int readTimeoutMs) {
        Result r = new Result();
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("id", "j" + Long.toHexString(System.nanoTime()));
            req.put("token", token);
            req.put("op", op);
            if ("exec".equals(op)) {
                req.put("cmd", cmd);
                req.put("timeoutMs", Integer.valueOf(timeoutMs > 0 ? timeoutMs : 5000));
                req.put("maxOutput", Integer.valueOf(maxOutput > 0 ? maxOutput : 65536));
            }
            String line = MiniJson.stringify(req) + "\n";
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
                s.setSoTimeout(readTimeoutMs);
                OutputStream os = s.getOutputStream();
                os.write(line.getBytes(StandardCharsets.UTF_8));
                os.flush();
                InputStream is = s.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                int b;
                while ((b = is.read()) != -1) {
                    if (b == '\n') break;
                    if (bos.size() >= MAX_RESPONSE_BYTES) break;
                    bos.write(b);
                }
                String raw = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
                r.raw = raw;
                if (raw.isEmpty()) { r.ok = false; r.error = "empty response"; return r; }
                Map<String, Object> o = MiniJson.parseObject(raw);
                if (o == null) { r.ok = false; r.error = "invalid json"; return r; }
                r.ok = boolOf(o.get("ok"), false);
                r.pong = boolOf(o.get("pong"), false);
                r.timeout = boolOf(o.get("timeout"), false);
                r.truncated = boolOf(o.get("truncated"), false);
                r.exit = intOf(o.get("exit"), -1);
                r.durationMs = longOf(o.get("durationMs"), -1L);
                r.pid = intOf(o.get("pid"), -1);
                r.workers = intOf(o.get("workers"), 0);
                r.queue = intOf(o.get("queue"), 0);
                r.out = strOf(o.get("out"), "");
                r.err = strOf(o.get("err"), "");
                r.error = strOf(o.get("error"), "");
                r.channel = strOf(o.get("channel"), CHANNEL);
                r.version = strOf(o.get("version"), "");
                return r;
            } finally {
                try { s.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            r.ok = false;
            r.error = "io: " + t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            return r;
        }
    }

    private static boolean boolOf(Object v, boolean def) {
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof String) return "true".equalsIgnoreCase((String) v);
        return def;
    }
    private static int intOf(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) { try { return Integer.parseInt((String) v); } catch (Throwable ignored) { } }
        return def;
    }
    private static long longOf(Object v, long def) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) { try { return Long.parseLong((String) v); } catch (Throwable ignored) { } }
        return def;
    }
    private static String strOf(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }
}
