package com.c11.cartool.someip;

import android.util.Log;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SD 订阅到的 SOME/IP 事件缓存。
 *
 * <p>SD 订阅器收到事件后写入这里，{@code /api/state?source=someip} 从这里读。</p>
 *
 * <h2>设计</h2>
 * <ul>
 *   <li>按 {@code svc:evt} 为 key，保留最后一次的值 + 时间戳</li>
 *   <li>解析：4 字节当 int32（小端，规则来自 c11carcontrol XmlUtils），8 字节当 double</li>
 *   <li>其它长度当 ASCII 或 hex</li>
 * </ul>
 */
public final class SdCache {

    private static final String TAG = "C11SdCache";

    /** key = "svc:evt"，value = Entry */
    private static final Map<String, Entry> CACHE = new LinkedHashMap<>();

    public static final class Entry {
        public int serviceId;
        public int eventId;
        public byte[] payload;
        public String text;       // 解析出的可读值
        public long ts;           // 收到时间
        public int count;         // 累计次数
    }

    private SdCache() { }

    /**
     * 写入一条事件。
     */
    public static void put(int svc, int evt, byte[] payload) {
        String key = svc + ":" + evt;
        Entry e = CACHE.get(key);
        if (e == null) {
            e = new Entry();
            e.serviceId = svc;
            e.eventId = evt;
            CACHE.put(key, e);
        }
        e.payload = payload;
        e.text = parse(payload);
        e.ts = System.currentTimeMillis();
        e.count++;
        Log.i(TAG, "缓存 svc=0x" + Integer.toHexString(svc) + " evt=" + evt
                + " -> " + e.text + " (累计 " + e.count + ")");
    }

    /**
     * 解析负载。
     *
     * <p>规则来自 c11carcontrol 的 XmlUtils 逆向：</p>
     * <pre>
     *   4 字节 → int32（小端）
     *   8 字节 → double（小端 longBitsToDouble）
     *   其它   → ASCII（可打印时）或 hex
     * </pre>
     */
    public static String parse(byte[] p) {
        if (p == null || p.length == 0) return "";
        try {
            if (p.length == 4) {
                int v = (p[3] & 0xFF) << 24 | (p[2] & 0xFF) << 16
                        | (p[1] & 0xFF) << 8 | (p[0] & 0xFF);
                return String.valueOf(v);
            }
            if (p.length == 8) {
                long bits = 0;
                for (int i = 7; i >= 0; i--) bits = (bits << 8) | (p[i] & 0xFF);
                double d = Double.longBitsToDouble(bits);
                if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(bits);
                return String.format(java.util.Locale.US, "%.2f", d);
            }
            boolean printable = true;
            for (byte b : p) {
                if (b < 0x20 || b > 0x7E) { printable = false; break; }
            }
            if (printable) return new String(p, "UTF-8");
            StringBuilder sb = new StringBuilder();
            for (byte b : p) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 全部缓存转 JSON。 */
    public static String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("success", true);
            JSONObject vals = new JSONObject();
            JSONObject meta = new JSONObject();
            long now = System.currentTimeMillis();
            for (Entry e : CACHE.values()) {
                String k = e.eventId + "";
                vals.put(k, e.text == null ? "" : e.text);
                JSONObject m = new JSONObject();
                m.put("svc", e.serviceId);
                m.put("ageMs", now - e.ts);
                m.put("count", e.count);
                m.put("len", e.payload == null ? 0 : e.payload.length);
                meta.put(k, m);
            }
            root.put("count", CACHE.size());
            root.put("values", vals);
            root.put("meta", meta);
            return root.toString();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + t + "\"}";
        }
    }

    /** 单个事件。 */
    public static String get(int svc, int evt) {
        Entry e = CACHE.get(svc + ":" + evt);
        if (e == null) return null;
        return e.text;
    }

    /** 缓存大小。 */
    public static int size() { return CACHE.size(); }

    /** 清空。 */
    public static void clear() { CACHE.clear(); }
}
