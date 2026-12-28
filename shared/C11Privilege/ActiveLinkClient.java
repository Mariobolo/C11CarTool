package com.c11.linkclient;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * C11 ActiveLink v1 最小客户端示例（纯 Java，无第三方依赖；可直接复制进车友 Android 工程）。
 *
 * <p>特性：自动注册/每 15s 自动续租（同一 register 接口）、收到 lease_expiring 立即续租、
 * SSE 断线重连、会话过期自动重新注册、把 data: JSON 交给 MessageHandler。</p>
 *
 * <p>2026-12-19 多应用分发增强（对旧底座向后兼容）：记录已处理帧的最大 seq；断线重连时在流地址追加
 * {@code lastSeq=<seq>}，底座据此重放错过的离散事件；通过 hello.epoch 区分底座进程重启并重置游标。
 * 若底座返回 {@code replay_gap}（错过的事件已超出重放窗口）或 {@code overflow}（本端太慢曾丢帧），
 * 应用应重新拉取一次 {@code GET /api/state?source=live} 对齐当前状态。</p>
 *
 * <p>用法：</p>
 * <pre>
 *   ActiveLinkClient c = new ActiveLinkClient("http://127.0.0.1:8092", "c11xxxx",
 *       "com.example.cam", "360 影像联动", "1.0.0", msg -&gt; {
 *           // msg 是 JSON 文本，例如 {"type":"invoke","method":"openCamera",...}
 *       });
 *   c.subscribeEdge("signal.turn");
 *   c.subscribeContinuous("telemetry.vehicle", 10, "speed", "gear", "motorVoltage");
 *   c.callback("openCamera", "signal.turn");
 *   c.start();
 * </pre>
 */
public final class ActiveLinkClient {
    public interface MessageHandler {
        /** msg 为一帧 JSON 文本（event / telemetry / invoke / lease_expiring / lease_expired / hello）。 */
        void onMessage(String msg);
    }

    private final String baseUrl;
    private final String token;
    private final String appId;
    private final String packageName;
    private final String name;
    private final String version;
    private final MessageHandler handler;
    private final List<String> subParts = new ArrayList<>();
    private final List<String> cbParts = new ArrayList<>();

    private final Object stateLock = new Object();
    /** 每次 start/stop 递增；旧主循环/流线程/注册响应只能操作自己的代次，禁止复活或覆盖新连接状态。 */
    private final Object lifecycleLock = new Object();
    private volatile long runGeneration = 0L;
    private volatile boolean running = false;
    private volatile String clientId;
    private volatile String sessionToken;
    private volatile String streamUrl;
    private volatile long renewAfterMs = 15_000L;
    private volatile long nextRegisterAt = 0L;
    private volatile boolean forceRenew = false;
    /** 已处理的数据帧最大 seq；-1 表示尚无游标（首次连接不带 lastSeq）。 */
    private volatile long lastSeq = -1L;
    /** 底座进程实例标识；变化说明底座重启，旧游标作废。 */
    private volatile String serverEpoch;
    private volatile Thread mainThread;
    private volatile Thread streamThread;

    public ActiveLinkClient(String baseUrl, String token, String appId, String name,
                            String version, MessageHandler handler) {
        this(baseUrl, token, appId, appId, name, version, handler);
    }

    public ActiveLinkClient(String baseUrl, String token, String appId, String packageName,
                            String name, String version, MessageHandler handler) {
        this.baseUrl = baseUrl != null && baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1) : String.valueOf(baseUrl);
        this.token = token == null ? "" : token;
        this.appId = appId;
        this.packageName = packageName == null ? appId : packageName;
        this.name = name == null ? appId : name;
        this.version = version == null ? "1.0.0" : version;
        this.handler = handler;
    }

    /** 订阅离散事件（边沿）。 */
    public ActiveLinkClient subscribeEdge(String topic) {
        subParts.add("{\"topic\":\"" + esc(topic) + "\",\"mode\":\"edge\"}");
        return this;
    }

    /**
     * [2026-12-22] 订阅全量 SOME/IP 原始透传：raw.someip.&lt;evt&gt;（value=payload hex；extra 含 evt/len/data/bus/service/instance/group 与 u32/i32/double 解码提示）。
     * 等价于 subscribeEdge("raw.*")；可再订阅语义 signal.* / telemetry 混合使用；raw 不进语义快照/重放。
     */
    public ActiveLinkClient subscribeRaw() {
        return subscribeEdge("raw.*");
    }

    /** 订阅持续遥测；fields 为空表示全部可用字段。rateHz 会被服务端限制到 1..50（事件驱动出口；实际受源频率约束）。 */
    public ActiveLinkClient subscribeContinuous(String topic, int rateHz, String... fields) {
        StringBuilder b = new StringBuilder();
        b.append("{\"topic\":\"").append(esc(topic)).append("\",\"mode\":\"continuous\",\"rateHz\":")
                .append(rateHz);
        if (fields != null && fields.length > 0) {
            b.append(",\"fields\":[");
            for (int i = 0; i < fields.length; i++) {
                if (i > 0) b.append(',');
                b.append('"').append(esc(fields[i])).append('"');
            }
            b.append(']');
        }
        b.append('}');
        subParts.add(b.toString());
        return this;
    }

    /** 注册可被底座反向调用的方法；when 为触发主题（支持 signal.fault.* 这类通配）。 */
    public ActiveLinkClient callback(String method, String when) {
        cbParts.add("{\"method\":\"" + esc(method) + "\",\"when\":\"" + esc(when) + "\"}");
        return this;
    }

    public void start() {
        synchronized (lifecycleLock) {
            if (running) return;
            running = true;
            final long gen = ++runGeneration;
            nextRegisterAt = 0L;
            Thread t = new Thread(() -> mainLoop(gen), "c11-link-main");
            mainThread = t;
            t.setDaemon(true);
            t.start();
        }
    }

    public void stop() {
        final Thread m, s;
        final String cid, st;
        synchronized (lifecycleLock) {
            running = false;
            runGeneration++;
            m = mainThread; s = streamThread;
            mainThread = null; streamThread = null;
        }
        if (m != null) m.interrupt();
        if (s != null) s.interrupt();
        synchronized (stateLock) {
            cid = clientId; st = sessionToken;
            clientId = null; sessionToken = null; streamUrl = null;
        }
        Thread t = new Thread(() -> {
            if (cid != null && st != null) {
                try { post("/api/link/unregister", "{\"token\":\"" + esc(token)
                        + "\",\"clientId\":\"" + esc(cid) + "\",\"sessionToken\":\"" + esc(st) + "\"}"); }
                catch (Throwable ignored) { }
            }
        }, "c11-link-stop");
        t.setDaemon(true);
        t.start();
    }

    private boolean isActive(long gen) {
        return running && runGeneration == gen;
    }

    private void mainLoop(long gen) {
        while (isActive(gen)) {
            try {
                long now = System.currentTimeMillis();
                if (forceRenew) {
                    forceRenew = false;
                    nextRegisterAt = 0L;
                }
                if (now >= nextRegisterAt) {
                    if (doRegister(gen)) {
                        nextRegisterAt = now + renewAfterMs;
                    } else {
                        nextRegisterAt = now + 1500L;
                    }
                }
                if (isActive(gen) && streamUrl != null && (streamThread == null || !streamThread.isAlive())) {
                    startStream(gen);
                }
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                if (!isActive(gen)) return;
            } catch (Throwable t) {
                try { Thread.sleep(1000L); } catch (InterruptedException ignored) { if (!isActive(gen)) return; }
            }
        }
    }

    private String buildRegisterBody() {
        String cid, st;
        synchronized (stateLock) { cid = clientId; st = sessionToken; }
        StringBuilder b = new StringBuilder();
        b.append("{\"protocol\":\"c11-link/1\",\"token\":\"").append(esc(token)).append('"')
                .append(",\"appId\":\"").append(esc(appId)).append('"')
                .append(",\"package\":\"").append(esc(packageName)).append('"')
                .append(",\"name\":\"").append(esc(name)).append('"')
                .append(",\"version\":\"").append(esc(version)).append('"');
        if (cid != null && st != null) {
            b.append(",\"clientId\":\"").append(esc(cid)).append('"')
                    .append(",\"sessionToken\":\"").append(esc(st)).append('"');
        }
        b.append(",\"subscriptions\":[");
        for (int i = 0; i < subParts.size(); i++) { if (i > 0) b.append(','); b.append(subParts.get(i)); }
        b.append("],\"callbacks\":[");
        for (int i = 0; i < cbParts.size(); i++) { if (i > 0) b.append(','); b.append(cbParts.get(i)); }
        b.append("]}");
        return b.toString();
    }

    private boolean doRegister(long gen) {
        if (!isActive(gen)) return false;
        try {
            Response r = post("/api/link/register", buildRegisterBody());
            if (!isActive(gen)) return false; // stop/start 已发生：旧响应绝不能写入/重置新代次游标。
            if (r.code == 200 && r.body.contains("\"success\":true")) {
                String cid = getString(r.body, "clientId");
                String st = getString(r.body, "sessionToken");
                String su = getString(r.body, "streamUrl");
                long ra = getLong(r.body, "renewAfterMs", 15000L);
                String ep = getString(r.body, "epoch");
                synchronized (lifecycleLock) {
                    if (!isActive(gen)) return false;
                    synchronized (stateLock) {
                        if (ep != null && !ep.isEmpty()) {
                            if (serverEpoch != null && !ep.equals(serverEpoch)) lastSeq = -1L;
                            serverEpoch = ep;
                        }
                        clientId = cid; sessionToken = st; streamUrl = su;
                        renewAfterMs = Math.max(1000L, Math.min(ra, 30000L));
                    }
                }
                return true;
            }
            if (r.code == 404 || r.code == 401) {
                synchronized (lifecycleLock) {
                    if (isActive(gen)) synchronized (stateLock) { clientId = null; sessionToken = null; streamUrl = null; }
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private void startStream(long gen) {
        final String su;
        final long since;
        synchronized (stateLock) { su = streamUrl; since = lastSeq; }
        if (su == null) return;
        // 只允许同源/本机回环底座返回的流地址，拒绝被篡改响应导向任意明文主机。
        String u;
        if (su.startsWith("/")) u = baseUrl + su;
        else if (su.equals(baseUrl) || su.startsWith(baseUrl + "/")) u = su;
        else if (su.contains("://")) return;
        else u = baseUrl + "/" + su;
        if (since > 0L) u += (u.indexOf('?') >= 0 ? "&" : "?") + "lastSeq=" + since;
        final String url = u;
        if (!isActive(gen)) return;
        Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(0);
                conn.setRequestProperty("Accept", "text/event-stream");
                conn.setRequestProperty("X-C11-Client", appId);
                int code = conn.getResponseCode();
                if (code != 200) {
                    if (code == 404 || code == 401) {
                        synchronized (lifecycleLock) {
                            if (isActive(gen)) {
                                synchronized (stateLock) { clientId = null; sessionToken = null; streamUrl = null; }
                                forceRenew = true;
                            }
                        }
                    }
                    return;
                }
                try (InputStream in = conn.getInputStream();
                     BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while (isActive(gen) && (line = br.readLine()) != null) {
                        if (line.startsWith("data:")) {
                            String json = line.substring(5).trim();
                            if (json.isEmpty()) continue;
                            String type = getString(json, "type");
                            long seq = -1L;
                            if ("hello".equals(type)) {
                                String ep = getString(json, "epoch");
                                synchronized (lifecycleLock) {
                                    if (isActive(gen)) {
                                        synchronized (stateLock) {
                                            if (ep != null && !ep.isEmpty()) {
                                                if (serverEpoch != null && !ep.equals(serverEpoch)) lastSeq = -1L;
                                                serverEpoch = ep;
                                            }
                                        }
                                    }
                                }
                            } else if ("event".equals(type)) {
                                // 只有可重放的离散 event 才推进续传游标；telemetry/invoke/lease/控制帧不推进，
                                // 否则后续帧的 seq 会越过 handler 失败或 overflow 丢失的事件导致其永不重放。
                                seq = getLong(json, "seq", -1L);
                            }
                            if ("lease_expiring".equals(type)) forceRenew = true;
                            boolean delivered = true;
                            if (handler != null) {
                                try { handler.onMessage(json); } catch (Throwable ignored) { delivered = false; }
                            }
                            // 仅当处理函数成功返回后才推进游标：处理抛异常时下次重连可重放该事件（至少一次语义）。
                            if (delivered && seq > 0L) {
                                synchronized (lifecycleLock) {
                                    if (isActive(gen)) synchronized (stateLock) { if (seq > lastSeq) lastSeq = seq; }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
                synchronized (lifecycleLock) {
                    if (runGeneration == gen && streamThread == Thread.currentThread()) streamThread = null;
                }
            }
        }, "c11-link-stream");
        synchronized (lifecycleLock) {
            if (!isActive(gen)) return;
            streamThread = t;
            t.setDaemon(true);
            t.start();
        }
    }

    private static final class Response {
        int code; String body;
    }

    private Response post(String path, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-C11-Client", appId);
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream os = c.getOutputStream()) { os.write(b); os.flush(); }
            Response r = new Response();
            r.code = c.getResponseCode();
            InputStream is = r.code >= 200 && r.code < 400 ? c.getInputStream() : c.getErrorStream();
            if (is == null) { r.body = ""; return r; }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            r.body = sb.toString();
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static String getString(String json, String key) {
        String k = "\"" + key + "\"";
        int i = json.indexOf(k);
        if (i < 0) return null;
        int c = json.indexOf(':', i + k.length());
        if (c < 0) return null;
        int q = json.indexOf('"', c + 1);
        if (q < 0) return null;
        StringBuilder b = new StringBuilder();
        for (int p = q + 1; p < json.length(); p++) {
            char ch = json.charAt(p);
            if (ch == '"') break;
            if (ch == '\\' && p + 1 < json.length()) {
                char e = json.charAt(++p);
                if (e == 'n') b.append('\n');
                else if (e == 'r') b.append('\r');
                else if (e == 't') b.append('\t');
                else b.append(e);
            } else b.append(ch);
        }
        return b.toString();
    }

    private static long getLong(String json, String key, long fallback) {
        String k = "\"" + key + "\"";
        int i = json.indexOf(k);
        if (i < 0) return fallback;
        int c = json.indexOf(':', i + k.length());
        if (c < 0) return fallback;
        int p = c + 1;
        while (p < json.length() && json.charAt(p) == ' ') p++;
        int start = p;
        while (p < json.length() && (Character.isDigit(json.charAt(p)) || json.charAt(p) == '-')) p++;
        try { return Long.parseLong(json.substring(start, p)); } catch (Throwable t) { return fallback; }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }
}
