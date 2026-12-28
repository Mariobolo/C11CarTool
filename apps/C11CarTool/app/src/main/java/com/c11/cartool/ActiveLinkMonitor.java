package com.c11.cartool;

import android.content.Context;

import com.c11.base.BaseClient;
import com.c11.linkclient.ActiveLinkClient;

import org.json.JSONObject;

/** ActiveLink 单连接监视器：语义 + 遥测 + 全量 raw 原始透传 + 回调，统一写入 CarStateStore。 */
public final class ActiveLinkMonitor {
    public static final String MODE_BOTH = "both", MODE_SEMANTIC = "semantic", MODE_RAW = "raw";
    private static final ActiveLinkMonitor INST = new ActiveLinkMonitor();
    public static ActiveLinkMonitor get() { return INST; }

    private volatile ActiveLinkClient client;
    private volatile Context app;
    private volatile String activeMode = "";
    private volatile boolean running = false, starting = false;
    /** start/stop 代次；在途启动线程只有仍是最新代次才可提交 client/running，防止 stop 后被复活。 */
    private volatile long generation = 0L;

    private final ActiveLinkClient.MessageHandler handler = new ActiveLinkClient.MessageHandler() {
        @Override public void onMessage(String msg) { consume(msg); }
    };

    private ActiveLinkMonitor() { }

    public boolean isRunning() { return running; }
    public boolean isStarting() { return starting; }
    public String activeMode() { return activeMode; }
    public static String modeLabel(String mode) {
        if (MODE_BOTH.equals(mode)) return "语义 + raw";
        if (MODE_SEMANTIC.equals(mode)) return "仅语义/遥测";
        if (MODE_RAW.equals(mode)) return "仅 raw 原始透传";
        return "未启动";
    }

    public synchronized void start(Context ctx, String mode) {
        if (ctx == null) return;
        app = ctx.getApplicationContext();
        final CarStateStore store = CarStateStore.get(app);
        if (running || starting) stopInternal(false);
        final String m = mode == null ? MODE_BOTH : mode;
        final long gen = ++generation;
        starting = true;
        activeMode = m;
        store.monitorState = "启动中…"; store.monitorMode = modeLabel(m); store.monitorError = "";
        store.addEvent("系统", "monitor 启动（" + modeLabel(m) + "）");
        final Context c = app;
        new Thread(new Runnable() { @Override public void run() {
            ActiveLinkClient ac = null;
            boolean committed = false;
            try {
                String token = BaseClient.currentToken();
                if (token == null || token.isEmpty()) throw new Exception("无法获取 token（底座未运行？）");
                ac = new ActiveLinkClient(BaseClient.BASE, token, "com.c11.cartool",
                        "C11 CarTool 示例程序", MainActivity.VERSION, handler);
                if (MODE_BOTH.equals(m) || MODE_SEMANTIC.equals(m)) {
                    ac.subscribeEdge("signal.*");
                    ac.subscribeContinuous("telemetry.vehicle", 2);
                    ac.callback("onTurn", "signal.turn");
                }
                if (MODE_BOTH.equals(m) || MODE_RAW.equals(m)) ac.subscribeRaw();
                synchronized (ActiveLinkMonitor.this) {
                    if (gen == generation) {
                        client = ac;
                        ac.start();
                        running = true;
                        starting = false;
                        committed = true;
                        store.monitorState = "监视中"; store.monitorMode = modeLabel(m);
                    }
                }
                if (committed) {
                    store.addEvent("系统", "monitor started: " + modeLabel(m));
                } else {
                    // stop/新 start 已发生：放弃本次在途连接，绝不把 running 改回 true。
                    try { ac.stop(); } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                if (ac != null) try { ac.stop(); } catch (Throwable ignored) { }
                boolean current;
                synchronized (ActiveLinkMonitor.this) {
                    current = gen == generation;
                    if (current) {
                        running = false;
                        starting = false;
                        store.monitorState = "启动失败"; store.monitorError = String.valueOf(t);
                    }
                }
                if (current) store.addEvent("系统", "monitor 启动失败: " + t);
            } finally {
                synchronized (ActiveLinkMonitor.this) {
                    if (gen == generation) starting = false;
                }
                store.fireExternal();
            }
        }}, "cartool-link-start").start();
    }

    public synchronized void stop() { stopInternal(true); }

    private void stopInternal(boolean log) {
        generation++; // 作废在途启动线程；它完成后只能停止自身客户端，不能提交状态。
        final ActiveLinkClient c = client;
        client = null; running = false; starting = false;
        activeMode = "";
        if (app != null) {
            CarStateStore s = CarStateStore.get(app);
            s.monitorState = "未启动"; s.monitorMode = "";
            if (log) s.addEvent("系统", "monitor stopped");
            s.fireExternal();
        }
        if (c != null) {
            new Thread(new Runnable() { @Override public void run() {
                try { c.stop(); } catch (Throwable ignored) { }
            }}, "cartool-link-stop").start();
        }
    }

    private void consume(String msg) {
        Context c = app;
        if (c == null) return;
        CarStateStore store = CarStateStore.get(c);
        try {
            JSONObject o = new JSONObject(msg);
            String type = o.optString("type", "");
            if ("telemetry".equals(type)) {
                store.onTelemetry(o.optJSONObject("data"));
            } else if ("event".equals(type)) {
                String topic = o.optString("topic", "");
                String value = o.optString("value", "");
                JSONObject extra = o.optJSONObject("extra");
                if (topic.startsWith("raw.someip.")) {
                    int evt = -1;
                    try { evt = Integer.parseInt(topic.substring("raw.someip.".length())); } catch (Throwable ignored) { }
                    if (evt >= 0) store.onRaw(evt, value, extra);
                } else {
                    store.onSemanticEvent(topic, value, extra);
                }
            } else if ("invoke".equals(type)) {
                store.addEvent("回调", "invoke " + o.optString("method") + " " + CarStateStore.compact(msg, 280));
            } else if ("lease_expiring".equals(type) || "lease_expired".equals(type) || "overflow".equals(type)
                    || "hello".equals(type) || "replay_gap".equals(type)) {
                store.addEvent("系统", type + " " + CarStateStore.compact(msg, 220));
            } else {
                store.addEvent("系统", type + " " + CarStateStore.compact(msg, 260));
            }
        } catch (Throwable t) {
            store.addEvent("系统", "无法解析帧: " + CarStateStore.compact(msg, 180));
        }
    }
}
