package com.c11.cartool.link;

import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * C11 ActiveLink v1 —— 底座主动接口核心（纯 Java，无 Android 依赖，可离线单测）。
 *
 * <p>设计约束：</p>
 * <ul>
 *   <li>注册表只在内存；租约 TTL 到期/断开宽限超时/显式注销即清理，不持久化死注册；</li>
 *   <li>新注册、续租、更新订阅统一走 {@link #register(String, String)}；</li>
 *   <li>一对多扇出：每个客户端独立有界队列，慢客户端只丢自己的旧遥测/事件，不拖累其他人；</li>
 *   <li>事件（edge）驱动 + 持续遥测按订阅 rateHz 合并出口，不在源头轮询。</li>
 * </ul>
 */
public final class ActiveLinkManager {
    public static final String PROTOCOL = "c11-link/1";
    public static final long DEFAULT_TTL_MS = 60_000L;
    public static final long DEFAULT_WARN_BEFORE_MS = 10_000L;
    public static final long DEFAULT_RENEW_AFTER_MS = 15_000L;
    public static final long DEFAULT_DISCONNECT_GRACE_MS = 5_000L;
    public static final int DEFAULT_MAX_CLIENTS = 32;
    public static final int MAX_SUBSCRIPTIONS_PER_CLIENT = 32;
    public static final int MAX_CALLBACKS_PER_CLIENT = 16;
    public static final int MAX_RATE_HZ = 50;
    public static final int DEFAULT_RATE_HZ = 10;
    public static final int QUEUE_CAPACITY = 128;
    /** StreamHandle.poll 返回该哨兵表示必须关闭连接并退出流线程。 */
    public static final String CLOSE_SENTINEL = "\u0000C11LINK_CLOSE";

    private static final Pattern TOPIC_RE = Pattern.compile("[A-Za-z0-9_.*:-]{1,64}");
    private static final Pattern METHOD_RE = Pattern.compile("[A-Za-z0-9_$.]{1,64}");
    private static final Pattern CALLBACK_TOPIC_RE = Pattern.compile("[A-Za-z0-9_.*:-]{1,64}");
    private static final Pattern APPID_RE = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

    private static final ActiveLinkManager INSTANCE = new ActiveLinkManager(
            DEFAULT_TTL_MS, DEFAULT_WARN_BEFORE_MS, DEFAULT_RENEW_AFTER_MS,
            DEFAULT_DISCONNECT_GRACE_MS, DEFAULT_MAX_CLIENTS, 50L);

    public static ActiveLinkManager getInstance() { return INSTANCE; }

    public interface Sink { void log(String msg); }

    private final Object lock = new Object();
    private final long ttlMs;
    private final long warnBeforeMs;
    private final long renewAfterMs;
    private final long disconnectGraceMs;
    private final int maxClients;
    private final long tickMs;
    private final SecureRandom random = new SecureRandom();
    private final AtomicLong globalSeq = new AtomicLong(0);
    private final Map<String, ClientSession> sessions = new LinkedHashMap<>();
    private final Map<String, Object> latestTelemetry = new LinkedHashMap<>();
    private long telemetryUpdatedAt = 0L;
    private long telemetryVersion = 0L;
    private final Map<String, Object> latestSignals = new LinkedHashMap<>();
    private long signalsUpdatedAt = 0L;
    private final Map<String, Long> telemetryFieldAt = new LinkedHashMap<>();
    private final Map<String, Long> signalsAt = new LinkedHashMap<>();
    private volatile Sink sink;
    private Thread scheduler;
    private volatile boolean stopped = false;
    private long evictions = 0;
    private long droppedTotal = 0;
    private long registerCount = 0;
    private long invokeCount = 0;
    private long eventCount = 0;

    public ActiveLinkManager(long ttlMs, long warnBeforeMs, long renewAfterMs,
                             long disconnectGraceMs, int maxClients, long tickMs) {
        this.ttlMs = Math.max(100L, ttlMs);
        this.warnBeforeMs = Math.max(0L, Math.min(warnBeforeMs, this.ttlMs));
        this.renewAfterMs = Math.max(50L, Math.min(renewAfterMs, this.ttlMs));
        this.disconnectGraceMs = Math.max(50L, disconnectGraceMs);
        this.maxClients = Math.max(1, maxClients);
        this.tickMs = Math.max(50L, tickMs);
    }

    public void setLogSink(Sink sink) { this.sink = sink; }

    private void log(String msg) {
        Sink s = sink;
        if (s != null) {
            try { s.log(msg); } catch (Throwable ignored) { }
        }
    }

    private void ensureScheduler() {
        if (scheduler != null && scheduler.isAlive()) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() { schedulerLoop(); }
        }, "c11-activelink-lease");
        t.setDaemon(true);
        scheduler = t;
        t.start();
    }

    private void schedulerLoop() {
        while (!stopped) {
            try {
                Thread.sleep(tickMs);
            } catch (InterruptedException e) {
                if (stopped) return;
            }
            try { tick(); } catch (Throwable t) { log("tick error: " + t); }
        }
    }

    // ───────────────────────── public protocol API ─────────────────────────

    /**
     * 新注册 / 续租 / 更新订阅（统一入口）。
     * 带 clientId+sessionToken 表示续租/更新，不带表示新注册。
     */
    public String register(String body, String token) {
        Map<String, Object> obj;
        try {
            obj = MiniJson.parseObject(body == null ? "" : body);
        } catch (Throwable t) {
            return err(400, "invalid json: " + t.getMessage());
        }
        String clientId = str(obj.get("clientId"));
        String sessionToken = str(obj.get("sessionToken"));
        synchronized (lock) {
            long now = now();
            if (!clientId.isEmpty()) {
                ClientSession s = sessions.get(clientId);
                if (s == null || s.closed || !s.sessionToken.equals(sessionToken)
                        || now >= s.expiresAt) {
                    if (s != null && now >= s.expiresAt) {
                        closeSessionLocked(s, "expired_on_renew");
                    }
                    return err(404, "session expired or invalid; register without clientId");
                }
                // 更新订阅/回调（仅在请求携带时更新）
                if (obj.containsKey("subscriptions")) {
                    try {
                        s.subscriptions = parseSubscriptions(obj.get("subscriptions"));
                    } catch (Throwable t) {
                        return err(400, "invalid subscriptions: " + t.getMessage());
                    }
                }
                if (obj.containsKey("callbacks")) {
                    try {
                        s.callbacks = parseCallbacks(obj.get("callbacks"));
                    } catch (Throwable t) {
                        return err(400, "invalid callbacks: " + t.getMessage());
                    }
                }
                if (obj.get("appId") != null) {
                    String a = str(obj.get("appId")).trim();
                    if (!a.isEmpty() && !a.equals(s.appId)) return err(400, "appId mismatch");
                }
                s.expiresAt = now + ttlMs;
                s.warnedExpiring = false;
                s.disconnectedAt = 0L;
                return okRegistration(s, token, now);
            }

            // 新注册
            String appId = str(obj.get("appId")).trim();
            if (appId.isEmpty() || !APPID_RE.matcher(appId).matches()) {
                return err(400, "appId required ([A-Za-z0-9_.-]{1,128})");
            }
            String pkg = truncate(str(obj.get("package")).trim(), 128);
            String name = truncate(str(obj.get("name")).trim(), 64);
            String version = truncate(str(obj.get("version")).trim(), 32);
            if (pkg.isEmpty()) pkg = appId;
            List<Subscription> subs;
            List<CallbackDef> cbs;
            try {
                subs = parseSubscriptions(obj.get("subscriptions"));
                cbs = parseCallbacks(obj.get("callbacks"));
            } catch (Throwable t) {
                return err(400, String.valueOf(t.getMessage()));
            }
            purgeDeadLocked(now);
            // 同一 appId 重复新注册：替换旧会话（旧会话关闭并给旧流发关闭哨兵）
            String oldId = null;
            for (ClientSession old : new ArrayList<>(sessions.values())) {
                if (!old.closed && appId.equals(old.appId) && old.streamAttached) {
                    oldId = old.clientId;
                    closeSessionLocked(old, "replaced_by_new_register");
                    evictions++;
                } else if (!old.closed && appId.equals(old.appId) && !old.streamAttached) {
                    oldId = old.clientId;
                    closeSessionLocked(old, "replaced_by_new_register");
                }
            }
            if (sessions.size() >= maxClients) {
                return err(429, "max clients reached (" + maxClients + ")");
            }
            ClientSession s = new ClientSession();
            s.clientId = randomHex(8);
            s.sessionToken = randomHex(16);
            s.appId = appId;
            s.pkg = pkg;
            s.name = name;
            s.version = version;
            s.subscriptions = subs;
            s.callbacks = cbs;
            s.createdAt = now;
            s.lastRenewAt = now;
            s.expiresAt = now + ttlMs;
            s.nextTelemetryAt = now;
            s.queue = new LinkedBlockingDeque<>(QUEUE_CAPACITY);
            sessions.put(s.clientId, s);
            registerCount++;
            ensureScheduler();
            log("register client=" + s.clientId + " appId=" + appId + " subs=" + subs.size()
                    + " callbacks=" + cbs.size() + " old=" + oldId);
            return okRegistration(s, token, now);
        }
    }

    /** 主动注销。 */
    public String unregister(String body) {
        Map<String, Object> obj;
        try {
            obj = MiniJson.parseObject(body == null ? "" : body);
        } catch (Throwable t) {
            return err(400, "invalid json");
        }
        String clientId = str(obj.get("clientId"));
        String sessionToken = str(obj.get("sessionToken"));
        synchronized (lock) {
            ClientSession s = sessions.get(clientId);
            if (s == null) return okSimple("unregistered");
            if (!s.sessionToken.equals(sessionToken)) return err(403, "invalid sessionToken");
            closeSessionLocked(s, "client_unregister");
            log("unregister client=" + clientId + " appId=" + s.appId);
            return okSimple("unregistered");
        }
    }

    /** 可选：客户端对 invoke 的回执（v1 仅校验会话并记录，不做阻塞等待）。 */
    public String reply(String body) {
        Map<String, Object> obj;
        try {
            obj = MiniJson.parseObject(body == null ? "" : body);
        } catch (Throwable t) {
            return err(400, "invalid json");
        }
        String clientId = str(obj.get("clientId"));
        String sessionToken = str(obj.get("sessionToken"));
        String id = str(obj.get("id"));
        synchronized (lock) {
            ClientSession s = sessions.get(clientId);
            if (s == null || !s.sessionToken.equals(sessionToken)) return err(404, "session invalid");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("success", true);
            m.put("type", "reply_ack");
            m.put("id", id);
            m.put("ts", now());
            return MiniJson.stringify(m);
        }
    }

    /** SSE 流接入句柄。 */
    public static final class StreamHandle {
        final ActiveLinkManager mgr;
        final ClientSession session;
        StreamHandle(ActiveLinkManager mgr, ClientSession session) {
            this.mgr = mgr; this.session = session;
        }
        public String getClientId() { return session.clientId; }
        public String poll(long timeoutMs) throws InterruptedException {
            synchronized (mgr.lock) {
                if (session.handle != this) return CLOSE_SENTINEL;
            }
            return session.queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }
        public boolean isClosed() {
            synchronized (mgr.lock) {
                return session.closed || session.handle != this
                        || mgr.sessions.get(session.clientId) != session;
            }
        }
        public void detach() {
            synchronized (mgr.lock) {
                if (session.handle == this) {
                    session.handle = null;
                    session.streamAttached = false;
                    session.disconnectedAt = now();
                }
            }
        }
    }

    /** 供 SSE handler 调用；校验 clientId+sessionToken，绑定流并发送 hello。 */
    public StreamHandle attachStream(String clientId, String sessionToken) {
        synchronized (lock) {
            if (clientId == null || clientId.isEmpty()) return null;
            ClientSession s = sessions.get(clientId);
            if (s == null || s.closed) return null;
            if (sessionToken == null || !s.sessionToken.equals(sessionToken)) return null;
            long now = now();
            if (now >= s.expiresAt) { closeSessionLocked(s, "expired_on_attach"); return null; }
            StreamHandle h = new StreamHandle(this, s);
            s.handle = h;
            s.streamAttached = true;
            s.everAttached = true;
            s.disconnectedAt = 0L;
            s.queue.clear(); // 新连接重建，避免旧连接残留消息
            // hello 首帧
            Map<String, Object> hello = new LinkedHashMap<>();
            hello.put("type", "hello");
            hello.put("protocol", PROTOCOL);
            hello.put("clientId", s.clientId);
            hello.put("serverTime", now);
            hello.put("leaseTtlMs", ttlMs);
            hello.put("warnBeforeMs", warnBeforeMs);
            hello.put("renewAfterMs", renewAfterMs);
            hello.put("expiresAt", s.expiresAt);
            hello.put("seq", nextSeq());
            offerLocked(s, MiniJson.stringify(hello));
            // 接入即给一帧当前遥测快照（仅当已有遥测数据且存在 continuous 订阅；不等待下一 tick）
            String initialTelemetry = makeTelemetryLocked(s, now);
            if (initialTelemetry != null) offerTelemetryLocked(s, initialTelemetry);
            log("stream attach client=" + clientId + " appId=" + s.appId);
            return h;
        }
    }

    // ───────────────────────── signals / telemetry / invoke ─────────────────────────

    /** 发布离散语义事件（如 signal.turn=left）；匹配 edge 订阅与 callbacks。 */
    public void publishSignal(String topic, Object value, Map<String, Object> extra) {
        if (topic == null || !TOPIC_RE.matcher(topic).matches()) return;
        synchronized (lock) {
            long now = now();
            eventCount++;
            latestSignals.put(topic, value == null ? "" : value);
            signalsUpdatedAt = now;
            signalsAt.put(topic, now);
            for (ClientSession s : new ArrayList<>(sessions.values())) {
                if (s.closed || now >= s.expiresAt) continue;
                boolean matched = false;
                for (Subscription sub : s.subscriptions) {
                    if (!"edge".equals(sub.mode)) continue;
                    if (matches(sub.topic, topic)) { matched = true; break; }
                }
                if (matched) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("type", "event");
                    m.put("seq", nextSeq());
                    m.put("ts", now);
                    m.put("topic", topic);
                    m.put("value", value == null ? "" : value);
                    if (extra != null && !extra.isEmpty()) m.put("extra", new LinkedHashMap<>(extra));
                    offerLocked(s, MiniJson.stringify(m));
                }
                for (CallbackDef cb : s.callbacks) {
                    if (!matches(cb.when, topic)) continue;
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("topic", topic);
                    params.put("value", value == null ? "" : value);
                    params.put("ts", now);
                    if (extra != null && !extra.isEmpty()) params.put("extra", new LinkedHashMap<>(extra));
                    Map<String, Object> inv = new LinkedHashMap<>();
                    inv.put("type", "invoke");
                    long sid = nextSeq();
                    inv.put("seq", sid);
                    inv.put("id", "inv-" + sid);
                    inv.put("ts", now);
                    inv.put("method", cb.method);
                    inv.put("params", params);
                    offerLocked(s, MiniJson.stringify(inv));
                    invokeCount++;
                }
            }
        }
    }

    public void publishSignal(String topic, Object value) {
        publishSignal(topic, value, null);
    }

    /** 更新持续遥测量（如 speed/motorVoltage/regenPower/powerKw/...）；出口按订阅 rateHz 合并发送。 */
    public void updateTelemetry(Map<String, Object> values) {
        if (values == null || values.isEmpty()) return;
        synchronized (lock) {
            long now = now();
            latestTelemetry.putAll(values);
            for (String k : values.keySet()) telemetryFieldAt.put(k, now);
            telemetryUpdatedAt = now;
            telemetryVersion++;
            // [2026-12-18 高频优化] 事件驱动出口：每个遥测样本到达即按订阅 rateHz 合并发送（不再等 200ms 调度 tick）
            for (ClientSession s : new ArrayList<>(sessions.values())) {
                if (s.closed || now >= s.expiresAt || !s.streamAttached) continue;
                if (now < s.nextTelemetryAt) continue;
                String msg = makeTelemetryLocked(s, now);
                if (msg != null) offerTelemetryLocked(s, msg);
            }
        }
    }

    /** 更新语义信号快照（即使值没有变化也更新；供 /api/state 常驻快照快速路径使用）。 */
    public void updateSignalSnapshot(String topic, Object value) {
        if (topic == null) return;
        synchronized (lock) {
            long now = now();
            latestSignals.put(topic, value == null ? "" : value);
            signalsUpdatedAt = now;
            signalsAt.put(topic, now);
        }
    }

    /** 当前语义信号快照副本。 */
    public Map<String, Object> snapshotSignals() {
        synchronized (lock) { return new LinkedHashMap<>(latestSignals); }
    }

    /** 当前遥测快照副本。 */
    public Map<String, Object> snapshotTelemetry() {
        synchronized (lock) { return new LinkedHashMap<>(latestTelemetry); }
    }

    /** 最近一次信号/遥测快照更新时间（ms）。 */
    public long snapshotUpdatedAt() {
        synchronized (lock) { return Math.max(signalsUpdatedAt, telemetryUpdatedAt); }
    }

    public long signalUpdatedAt(String topic) {
        synchronized (lock) {
            Long v = signalsAt.get(topic);
            return v == null ? 0L : v;
        }
    }

    public long telemetryFieldUpdatedAt(String field) {
        synchronized (lock) {
            Long v = telemetryFieldAt.get(field);
            return v == null ? 0L : v;
        }
    }

    // ───────────────────────── lease / telemetry tick ─────────────────────────

    private void tick() {
        synchronized (lock) {
            long now = now();
            List<ClientSession> copy = new ArrayList<>(sessions.values());
            for (ClientSession s : copy) {
                if (s.closed) continue;
                if (now >= s.expiresAt) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("type", "lease_expired");
                    m.put("ts", now);
                    m.put("seq", nextSeq());
                    offerLocked(s, MiniJson.stringify(m));
                    s.closed = true;
                    s.streamAttached = false;
                    s.queue.offer(CLOSE_SENTINEL);
                    sessions.remove(s.clientId);
                    log("lease expired client=" + s.clientId + " appId=" + s.appId);
                    continue;
                }
                long remaining = s.expiresAt - now;
                if (!s.warnedExpiring && remaining <= warnBeforeMs) {
                    s.warnedExpiring = true;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("type", "lease_expiring");
                    m.put("ts", now);
                    m.put("seq", nextSeq());
                    m.put("remainingMs", remaining);
                    m.put("expiresAt", s.expiresAt);
                    m.put("renewUrl", "/api/link/register");
                    offerLocked(s, MiniJson.stringify(m));
                    log("lease expiring client=" + s.clientId + " remainingMs=" + remaining);
                }
                if (!s.streamAttached && s.everAttached && s.disconnectedAt > 0
                        && now - s.disconnectedAt > disconnectGraceMs) {
                    s.closed = true;
                    sessions.remove(s.clientId);
                    evictions++;
                    log("disconnect grace expired client=" + s.clientId + " appId=" + s.appId);
                    continue;
                }
                // 兜底：事件驱动的遥测在限速窗口内可能留下“最后一个样本”未发；到期后若遥测版本更新过则补发最新合并帧。
                if (s.streamAttached && now >= s.nextTelemetryAt
                        && s.lastTelemetrySentVersion != telemetryVersion) {
                    String pending = makeTelemetryLocked(s, now);
                    if (pending != null) offerTelemetryLocked(s, pending);
                }
            }
        }
    }

    /**
     * 为会话生成一帧过滤后的遥测（按 continuous 订阅的最高 rateHz 更新 nextTelemetryAt）。
     * 高频率由事件驱动（updateTelemetry/attachStream），调度 tick 只负责租约/清理。
     */
    private String makeTelemetryLocked(ClientSession s, long now) {
        int maxRate = 0;
        boolean anyAllFields = false;
        Set<String> fields = new LinkedHashSet<>();
        for (Subscription sub : s.subscriptions) {
            if (!"continuous".equals(sub.mode)) continue;
            if (!matches(sub.topic, "telemetry.vehicle") && !"telemetry.vehicle".equals(sub.topic)) continue;
            if (sub.rateHz > maxRate) maxRate = sub.rateHz;
            if (sub.fields == null || sub.fields.isEmpty()) anyAllFields = true;
            else fields.addAll(sub.fields);
        }
        if (maxRate <= 0 || latestTelemetry.isEmpty()) return null;
        Map<String, Object> data = new LinkedHashMap<>();
        if (anyAllFields) data.putAll(latestTelemetry);
        else {
            for (String f : fields) if (latestTelemetry.containsKey(f)) data.put(f, latestTelemetry.get(f));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "telemetry");
        m.put("seq", nextSeq());
        m.put("ts", now);
        m.put("topic", "telemetry.vehicle");
        m.put("data", data);
        s.nextTelemetryAt = now + Math.max(1L, 1000L / maxRate);
        s.lastTelemetrySentVersion = telemetryVersion;
        return MiniJson.stringify(m);
    }

    /** 遥测入队：移除尚未被读走的旧 telemetry 帧，只保留最新一帧；事件/invoke/租约消息不受影响。 */
    private void offerTelemetryLocked(ClientSession s, String msg) {
        try {
            java.util.Iterator<String> it = s.queue.iterator();
            while (it.hasNext()) {
                String q = it.next();
                if (q != null && q.contains("\"type\":\"telemetry\"")) it.remove();
            }
        } catch (Throwable ignored) { }
        offerLocked(s, msg);
    }

    private void purgeDeadLocked(long now) {
        List<ClientSession> copy = new ArrayList<>(sessions.values());
        for (ClientSession s : copy) {
            if (s.closed || now >= s.expiresAt
                    || (!s.streamAttached && s.everAttached && s.disconnectedAt > 0
                        && now - s.disconnectedAt > disconnectGraceMs)) {
                closeSessionLocked(s, "purge_dead");
            }
        }
    }

    private void closeSessionLocked(ClientSession s, String reason) {
        if (s.closed && !sessions.containsKey(s.clientId)) return;
        s.closed = true;
        s.streamAttached = false;
        sessions.remove(s.clientId);
        try { s.queue.offer(CLOSE_SENTINEL); } catch (Throwable ignored) { }
        log("close client=" + s.clientId + " appId=" + s.appId + " reason=" + reason);
    }

    private boolean offerLocked(ClientSession s, String msg) {
        boolean ok = s.queue.offer(msg);
        if (!ok) {
            // 慢客户端：丢弃最旧的消息，保留最新；后续消息继续尝试
            s.queue.poll();
            ok = s.queue.offer(msg);
            if (!ok) s.queue.poll();
            s.dropped++;
            droppedTotal++;
        }
        return ok;
    }

    /** 状态查询 JSON（供 /api/link/status）。 */
    public String statusJson() {
        synchronized (lock) {
            long now = now();
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("success", true);
            root.put("protocol", PROTOCOL);
            root.put("serverTime", now);
            root.put("clients", sessions.size());
            Map<String, Object> limits = new LinkedHashMap<>();
            limits.put("maxClients", maxClients);
            limits.put("maxSubscriptionsPerClient", MAX_SUBSCRIPTIONS_PER_CLIENT);
            limits.put("maxCallbacksPerClient", MAX_CALLBACKS_PER_CLIENT);
            limits.put("maxRateHz", MAX_RATE_HZ);
            limits.put("queueCapacity", QUEUE_CAPACITY);
            root.put("limits", limits);
            Map<String, Object> ttl = new LinkedHashMap<>();
            ttl.put("leaseTtlMs", ttlMs);
            ttl.put("warnBeforeMs", warnBeforeMs);
            ttl.put("renewAfterMs", renewAfterMs);
            ttl.put("disconnectGraceMs", disconnectGraceMs);
            root.put("lease", ttl);
            root.put("telemetryUpdatedAt", telemetryUpdatedAt);
            Map<String, Object> counters = new LinkedHashMap<>();
            counters.put("register", registerCount);
            counters.put("events", eventCount);
            counters.put("invokes", invokeCount);
            counters.put("evictions", evictions);
            counters.put("dropped", droppedTotal);
            root.put("counters", counters);
            List<Object> list = new ArrayList<>();
            for (ClientSession s : sessions.values()) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("clientId", s.clientId);
                o.put("appId", s.appId);
                o.put("package", s.pkg);
                o.put("name", s.name);
                o.put("version", s.version);
                o.put("streamAttached", s.streamAttached);
                o.put("remainingMs", Math.max(0L, s.expiresAt - now));
                o.put("expiresAt", s.expiresAt);
                o.put("warnedExpiring", s.warnedExpiring);
                o.put("dropped", s.dropped);
                o.put("subscriptions", s.subscriptions.size());
                o.put("callbacks", s.callbacks.size());
                list.add(o);
            }
            root.put("sessions", list);
            return MiniJson.stringify(root);
        }
    }

    /** 停止调度并关闭所有会话（底座停止/测试清理）。 */
    public void shutdown() {
        stopped = true;
        Thread t = scheduler;
        if (t != null) t.interrupt();
        synchronized (lock) {
            for (ClientSession s : new ArrayList<>(sessions.values())) {
                closeSessionLocked(s, "shutdown");
            }
            sessions.clear();
        }
    }

    // ───────────────────────── helpers ─────────────────────────

    private String okRegistration(ClientSession s, String token, long now) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", true);
        r.put("protocol", PROTOCOL);
        r.put("clientId", s.clientId);
        r.put("sessionToken", s.sessionToken);
        r.put("leaseTtlMs", ttlMs);
        r.put("warnBeforeMs", warnBeforeMs);
        r.put("renewAfterMs", renewAfterMs);
        r.put("expiresAt", s.expiresAt);
        r.put("serverTime", now);
        String t = token == null ? "" : token;
        try { t = URLEncoder.encode(t, "UTF-8"); } catch (Throwable ignored) { }
        r.put("streamUrl", "/api/link/stream?t=" + t + "&clientId=" + s.clientId
                + "&sessionToken=" + s.sessionToken);
        return MiniJson.stringify(r);
    }

    private static String okSimple(String msg) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", true);
        r.put("message", msg);
        return MiniJson.stringify(r);
    }

    private static String err(int code, String error) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", false);
        r.put("code", code);
        r.put("error", error);
        return MiniJson.stringify(r);
    }

    private List<Subscription> parseSubscriptions(Object o) {
        List<Subscription> out = new ArrayList<>();
        if (o == null) return out;
        if (!(o instanceof List)) throw new IllegalArgumentException("subscriptions must be an array");
        List<?> arr = (List<?>) o;
        if (arr.size() > MAX_SUBSCRIPTIONS_PER_CLIENT) {
            throw new IllegalArgumentException("too many subscriptions (max " + MAX_SUBSCRIPTIONS_PER_CLIENT + ")");
        }
        for (Object item : arr) {
            if (!(item instanceof Map)) throw new IllegalArgumentException("subscription must be an object");
            Map<?, ?> m = (Map<?, ?>) item;
            String topic = str(m.get("topic")).trim();
            if (topic.isEmpty() || !TOPIC_RE.matcher(topic).matches()) {
                throw new IllegalArgumentException("invalid subscription topic");
            }
            Subscription sub = new Subscription();
            sub.topic = topic;
            String mode = str(m.get("mode")).trim().toLowerCase();
            if (mode.isEmpty()) mode = "edge";
            if (!"edge".equals(mode) && !"continuous".equals(mode)) {
                throw new IllegalArgumentException("mode must be edge|continuous");
            }
            sub.mode = mode;
            int rate = DEFAULT_RATE_HZ;
            Object r = m.get("rateHz");
            if (r instanceof Number) rate = ((Number) r).intValue();
            if (rate < 1) rate = 1;
            if (rate > MAX_RATE_HZ) rate = MAX_RATE_HZ;
            sub.rateHz = rate;
            Object f = m.get("fields");
            if (f instanceof List) {
                if (((List<?>) f).size() > 32) throw new IllegalArgumentException("too many fields");
                for (Object x : (List<?>) f) {
                    String fs = str(x).trim();
                    if (!fs.isEmpty()) sub.fields.add(truncate(fs, 32));
                }
            }
            out.add(sub);
        }
        return out;
    }

    private List<CallbackDef> parseCallbacks(Object o) {
        List<CallbackDef> out = new ArrayList<>();
        if (o == null) return out;
        if (!(o instanceof List)) throw new IllegalArgumentException("callbacks must be an array");
        List<?> arr = (List<?>) o;
        if (arr.size() > MAX_CALLBACKS_PER_CLIENT) {
            throw new IllegalArgumentException("too many callbacks (max " + MAX_CALLBACKS_PER_CLIENT + ")");
        }
        for (Object item : arr) {
            if (!(item instanceof Map)) throw new IllegalArgumentException("callback must be an object");
            Map<?, ?> m = (Map<?, ?>) item;
            String method = str(m.get("method")).trim();
            String when = str(m.get("when")).trim();
            if (method.isEmpty() || !METHOD_RE.matcher(method).matches()) {
                throw new IllegalArgumentException("invalid callback method");
            }
            if (when.isEmpty() || !CALLBACK_TOPIC_RE.matcher(when).matches()) {
                throw new IllegalArgumentException("invalid callback when");
            }
            CallbackDef cb = new CallbackDef();
            cb.method = method;
            cb.when = when;
            out.add(cb);
        }
        return out;
    }

    private long nextSeq() { return globalSeq.incrementAndGet(); }
    private static long now() { return System.currentTimeMillis(); }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String truncate(String s, int n) {
        return s == null ? "" : (s.length() <= n ? s : s.substring(0, n));
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    /** topic 匹配：精确、*、前缀.* 或前缀*。 */
    static boolean matches(String pattern, String topic) {
        if (pattern == null || topic == null) return false;
        if (pattern.equals(topic) || "*".equals(pattern)) return true;
        if (pattern.endsWith(".*")) return topic.startsWith(pattern.substring(0, pattern.length() - 1));
        if (pattern.endsWith("*")) return topic.startsWith(pattern.substring(0, pattern.length() - 1));
        return false;
    }

    private static final class Subscription {
        String topic;
        String mode;
        int rateHz = DEFAULT_RATE_HZ;
        final Set<String> fields = new LinkedHashSet<>();
    }

    private static final class CallbackDef {
        String method;
        String when;
    }

    private static final class ClientSession {
        String clientId;
        String sessionToken;
        String appId;
        String pkg;
        String name;
        String version;
        List<Subscription> subscriptions = Collections.emptyList();
        List<CallbackDef> callbacks = Collections.emptyList();
        long createdAt;
        long lastRenewAt;
        long expiresAt;
        long disconnectedAt;
        boolean warnedExpiring;
        boolean streamAttached;
        boolean everAttached;
        boolean closed;
        BlockingDeque<String> queue;
        long nextTelemetryAt;
        long lastTelemetrySentVersion;
        long dropped;
        StreamHandle handle;
    }
}
