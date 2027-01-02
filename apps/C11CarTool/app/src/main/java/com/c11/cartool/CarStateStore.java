package com.c11.cartool;

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.provider.Settings;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * C11CarTool 0.8 单一数据源（示例客户端）：
 * 主动 API 调用结果 + ActiveLink 被动推送（语义/遥测/raw/回调/操作）统一进本 Store；
 * 页面、右侧实时面板、全屏仪表盘 DashboardActivity 全部从同一份内存快照渲染。
 */
public final class CarStateStore {
    private static volatile CarStateStore sInst;
    private final Context appCtx;

    public static CarStateStore get(Context ctx) {
        if (sInst == null) {
            synchronized (CarStateStore.class) {
                if (sInst == null) sInst = new CarStateStore(ctx.getApplicationContext());
            }
        }
        return sInst;
    }
    public static CarStateStore peek() { return sInst; }

    public static final class RawItem {
        public final int id;
        public final String bus, name, cn, ecu, payload, valueType, unit, range, category;
        public volatile String hex = "";
        public volatile Object decoded = null;
        public volatile long updatedAt = 0L;
        public volatile long count = 0L;
        RawItem(int id, String bus, String name, String cn, String ecu, String payload, String valueType,
                String unit, String range, String category) {
            this.id = id; this.bus = bus; this.name = name; this.cn = cn; this.ecu = ecu;
            this.payload = payload; this.valueType = valueType; this.unit = unit; this.range = range; this.category = category;
        }
        public String label() { return (cn == null || cn.isEmpty()) ? ("事件 " + id) : cn; }
    }

    public static final class Ev {
        public final long ts;
        public final String cat;
        public final String text;
        Ev(long ts, String cat, String text) { this.ts = ts; this.cat = cat; this.text = text; }
    }

    /** SSE 后台线程可追加/更新 raw，UI 线程同时遍历；必须用并发集合，不能暴露普通 ArrayList 迭代。 */
    private final List<RawItem> rawList = new CopyOnWriteArrayList<>();
    private final Map<Integer, RawItem> rawById = new ConcurrentHashMap<>();
    private final Map<String, Object> signals = new LinkedHashMap<>();
    private final Map<String, Object> telemetry = new LinkedHashMap<>();
    private final List<Ev> events = new ArrayList<>();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static final int MAX_EVENTS = 420;

    public volatile JSONObject info;
    public volatile boolean online = false;
    public volatile String infoError = "";
    public volatile String monitorState = "未启动";
    public volatile String monitorMode = "";
    public volatile String monitorError = "";
    public volatile long semanticEvents = 0L, telemetryEvents = 0L, rawEvents = 0L, otherEvents = 0L;
    public volatile long lastEventAt = 0L;
    public volatile long dataVersion = 0L, rawVersion = 0L, eventVersion = 0L;
    public volatile long lastLiveAt = 0L;

    private CarStateStore(Context ctx) { appCtx = ctx.getApplicationContext(); loadCatalog(ctx); }

    /** [0.8.0-rc.14] 车机昼夜模式：默认跟随系统 uiMode；Settings.Global c11_force_night(-1自动/0白天/1夜间) 可调试强制。 */
    public boolean isNightMode() {
        try {
            int forced = Settings.Global.getInt(appCtx.getContentResolver(), "c11_force_night", -1);
            if (forced == 0 || forced == 1) return forced == 1;
            Configuration c = appCtx.getResources().getConfiguration();
            int m = c.uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if (m == Configuration.UI_MODE_NIGHT_NO) return false;
            if (m == Configuration.UI_MODE_NIGHT_YES) return true;
            UiModeManager um = (UiModeManager) appCtx.getSystemService(Context.UI_MODE_SERVICE);
            if (um != null) { int nm = um.getNightMode(); if (nm == UiModeManager.MODE_NIGHT_NO) return false; if (nm == UiModeManager.MODE_NIGHT_YES) return true; }
        } catch (Throwable ignored) { }
        return true;
    }

    private void loadCatalog(Context ctx) {
        try {
            java.io.InputStream in = ctx.getAssets().open("signals_catalog.json");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            JSONObject o = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                JSONObject v = o.optJSONObject(it.next());
                if (v == null) continue;
                RawItem r = new RawItem(v.optInt("id"), v.optString("bus", "CAN"), v.optString("name"),
                        v.optString("cn"), v.optString("ecu"), v.optString("payload"), v.optString("valueType"),
                        v.optString("unit"), v.optString("range"), v.optString("category"));
                rawList.add(r);
            }
        } catch (Throwable ignored) { }
        // CAN 按事件号升序；WHEEL 按事件号升序；便于全量参照
        Collections.sort(rawList, new Comparator<RawItem>() {
            @Override public int compare(RawItem a, RawItem b) {
                int c = a.bus.compareTo(b.bus);
                return c != 0 ? -c : Integer.compare(a.id, b.id);
            }
        });
        for (RawItem r : rawList) rawById.put(r.id, r);
    }

    public List<RawItem> rawItems() { return rawList; }
    public RawItem raw(int evt) { return rawById.get(evt); }

    public void addListener(Runnable r) { if (r != null && !listeners.contains(r)) listeners.add(r); }
    public void removeListener(Runnable r) { listeners.remove(r); }
    private void fire() { for (Runnable r : listeners) { try { r.run(); } catch (Throwable ignored) { } } }
    public void fireExternal() { fire(); }

    public void setInfo(String json) {
        try {
            if (json == null) { online = false; infoError = "无响应"; info = null; fire(); return; }
            JSONObject o = new JSONObject(json);
            if (!o.optBoolean("success", false)) { online = false; infoError = o.optString("error", "info 失败"); fire(); return; }
            info = o; online = true; infoError = "";
        } catch (Throwable t) { online = false; infoError = String.valueOf(t); }
        fire();
    }

    public Map<String, Object> snapshotSignals() { synchronized (signals) { return new LinkedHashMap<>(signals); } }
    public Map<String, Object> snapshotTelemetry() { synchronized (telemetry) { return new LinkedHashMap<>(telemetry); } }
    public Map<String, Object> snapshotRawValues() {
        Map<String, Object> m = new LinkedHashMap<>();
        // [B3 实车后] 包含 applyRawSnapshot() 回填的 hex（count=0 但快照有值），
        // 否则静止时只有极少数实时 raw 事件，底座快照里的 ADAS 值无法被 Cart 消费。
        for (RawItem r : rawList) {
            if (r.count > 0 || (r.hex != null && !r.hex.isEmpty())) m.put("raw.someip." + r.id, r.hex);
        }
        return m;
    }
    public int rawReceivedCount() { int c = 0; for (RawItem r : rawList) if (r.count > 0) c++; return c; }

    public void applyLive(String liveJson) {
        try {
            if (liveJson == null) return;
            JSONObject o = new JSONObject(liveJson);
            if (!o.optBoolean("success", false)) return;
            JSONObject tel = o.optJSONObject("telemetry");
            if (tel != null) {
                synchronized (telemetry) {
                    Iterator<String> it = tel.keys();
                    while (it.hasNext()) { String k = it.next(); telemetry.put(k, tel.opt(k)); }
                }
            }
            JSONObject sig = o.optJSONObject("signals");
            if (sig != null) {
                synchronized (signals) {
                    Iterator<String> it = sig.keys();
                    while (it.hasNext()) { String k = it.next(); signals.put(k, sig.opt(k)); }
                }
            }
            lastLiveAt = System.currentTimeMillis();
            dataVersion++;
            fire();
        } catch (Throwable ignored) { }
    }

    public void onTelemetry(JSONObject data) {
        if (data == null) return;
        synchronized (telemetry) {
            Iterator<String> it = data.keys();
            while (it.hasNext()) { String k = it.next(); telemetry.put(k, data.opt(k)); }
        }
        telemetryEvents++;
        dataVersion++;
        lastLiveAt = System.currentTimeMillis();
        addEvent("遥测", "telemetry.vehicle " + compact(data.toString(), 260));
    }

    public void onSemanticEvent(String topic, String value, JSONObject extra) {
        synchronized (signals) { signals.put(topic, value == null ? "" : value); }
        semanticEvents++;
        dataVersion++;
        lastEventAt = System.currentTimeMillis();
        addEvent("语义", topic + " = " + value + (extra == null ? "" : "  extra=" + compact(extra.toString(), 160)));
    }

    public void onRaw(int evt, String hex, JSONObject extra) {
        RawItem r = rawById.get(evt);
        if (r == null) {
            RawItem fresh = new RawItem(evt, "CAN", "EVT_" + evt, "未收录事件 " + evt, "", "", "", "", "", "未分类");
            RawItem prev = rawById.putIfAbsent(evt, fresh);
            if (prev == null) { r = fresh; rawList.add(r); } else { r = prev; }
        }
        String summary;
        synchronized (r) {
            r.hex = hex == null ? "" : hex; r.updatedAt = System.currentTimeMillis(); r.count++;
            Object dec = null;
            summary = "len=" + (hex == null ? 0 : hex.length() / 2) + " hex=" + r.hex;
            if (extra != null) {
                if (extra.has("u32")) { dec = extra.opt("u32"); summary += " u32=" + extra.opt("u32"); }
                if (extra.has("double")) { dec = extra.opt("double"); summary += " double=" + extra.opt("double"); }
                if (extra.has("bus")) summary = extra.optString("bus") + " " + summary;
            }
            r.decoded = dec;
        }
        rawEvents++;
        rawVersion++;
        lastEventAt = System.currentTimeMillis();
        addEvent("raw", "raw.someip." + evt + " [" + r.label() + "] " + summary);
    }

    /** 用 /api/state?source=raw 的快照回填最新 hex（无事件/解码提示；配合实时 raw 使用）。 */
    public void applyRawSnapshot(String json) {
        try {
            if (json == null) return;
            JSONObject o = new JSONObject(json);
            JSONObject raw = o.optJSONObject("raw");
            if (raw == null) return;
            Iterator<String> it = raw.keys();
            while (it.hasNext()) {
                String topic = it.next();
                if (!topic.startsWith("raw.someip.")) continue;
                int evt;
                try { evt = Integer.parseInt(topic.substring("raw.someip.".length())); } catch (Throwable t) { continue; }
                RawItem r = rawById.get(evt);
                if (r != null) synchronized (r) {
                    if (r.count == 0) { r.hex = raw.optString(topic, ""); r.updatedAt = System.currentTimeMillis(); }
                }
            }
            rawVersion++;
            fire();
        } catch (Throwable ignored) { }
    }

    public void addEvent(String cat, String text) {
        long now = System.currentTimeMillis();
        lastEventAt = now;
        if (!"遥测".equals(cat) && !"语义".equals(cat) && !"raw".equals(cat)) otherEvents++;
        synchronized (events) {
            events.add(new Ev(now, cat, text == null ? "" : text));
            if (events.size() > MAX_EVENTS) events.subList(0, events.size() - MAX_EVENTS).clear();
        }
        eventVersion++;
        fire();
    }
    public List<Ev> snapshotEvents() { synchronized (events) { return new ArrayList<>(events); } }

    public void resetCounters() {
        semanticEvents = telemetryEvents = rawEvents = otherEvents = 0;
        synchronized (events) { events.clear(); }
        eventVersion++;
        fire();
    }

    public static String compact(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ");
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
