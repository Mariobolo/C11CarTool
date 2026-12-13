package com.c11.base;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 底座客户端（C11Suite 统一权限调用层）。
 *
 * <h2>为什么需要它</h2>
 * <p>按架构原则，功能应用（CarTool / Dvr / Media）<b>不内嵌权限代码</b>，
 * 一律通过底座 {@code http://127.0.0.1:8092} 调用能力。本类是唯一入口。</p>
 *
 * <h2>使用约定</h2>
 * <ul>
 *   <li><b>必须在后台线程调用</b>：{@code /api/exec} 可能 25 秒</li>
 *   <li><b>先调 {@link #available()}</b>：不可用时降级，不要假设底座在跑</li>
 *   <li><b>失败返回 null</b>：不抛异常，调用方自行判断</li>
 * </ul>
 *
 * <h2>示例</h2>
 * <pre>
 *   if (!BaseClient.available()) { showRetry(); return; }
 *   String vin = BaseClient.vehicle("vin");
 *   BaseClient.publish(36931, 45102, "1", 3);   // 上一曲
 * </pre>
 */
public final class BaseClient {

    /** 底座地址 */
    public static final String BASE = "http://127.0.0.1:8092";

    /** 常用超时 */
    public static final long T_QUICK   = 1_500;    // 状态探测
    public static final long T_INFO    = 5_000;    // 信息查询
    public static final long T_PUBLISH = 8_000;    // SOME/IP 发布
    public static final long T_EXEC    = 120_000;  // 命令执行（pump 慢）
    public static final long T_DAEMON  = 90_000;   // 常驻启动

    // ══════════════════════════════════════════════════════
    // 健康检查
    // ══════════════════════════════════════════════════════

    /** 底座是否可用（快速探测，1.5 秒超时）。 */
    public static boolean available() {
        String s = get("/api/info", T_QUICK);
        return s != null && s.contains("\"success\":true");
    }

    /** 底座完整状态（JSON）。 */
    public static String info() {
        return get("/api/info", T_INFO);
    }

    /** 提取 JSON 里的字符串值（简易解析，够用）。 */
    public static String jsonStr(String json, String key) {
        if (json == null || key == null) return null;
        String pat = "\"" + key + "\":\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int s = i + pat.length();
        int e = json.indexOf('"', s);
        return e > s ? json.substring(s, e) : null;
    }

    /** 提取 JSON 里的布尔值。 */
    public static boolean jsonBool(String json, String key) {
        if (json == null || key == null) return false;
        String pat = "\"" + key + "\":";
        int i = json.indexOf(pat);
        if (i < 0) return false;
        return json.startsWith("true", i + pat.length());
    }

    /** 提取 JSON 里的整数。 */
    public static long jsonNum(String json, String key, long def) {
        if (json == null || key == null) return def;
        String pat = "\"" + key + "\":";
        int i = json.indexOf(pat);
        if (i < 0) return def;
        int s = i + pat.length();
        int e = s;
        while (e < json.length()
                && (Character.isDigit(json.charAt(e)) || json.charAt(e) == '-')) e++;
        try { return Long.parseLong(json.substring(s, e)); }
        catch (Throwable t) { return def; }
    }

    // ══════════════════════════════════════════════════════
    // 车辆信息
    // ══════════════════════════════════════════════════════

    /**
     * 读车辆信息。
     * @param method vin / model / location / address / audio / hwaudio
     *               / vmoslist / logenable / ktvplaying
     */
    public static String vehicle(String method) {
        return get("/api/vehicle?get=" + enc(method), T_INFO);
    }

    /** 写位置/地址。 */
    public static String vehicleSet(String key, String value) {
        return get("/api/vehicle?set=" + enc(key) + "&value=" + enc(value), T_INFO);
    }

    /** 日志服务开关。 */
    public static String logServer(boolean open) {
        return get("/api/logserver?op=" + (open ? "open" : "close"), 30_000);
    }

    // ══════════════════════════════════════════════════════
    // SOME/IP 发布（不需 root）
    // ══════════════════════════════════════════════════════

    /**
     * 发布 SOME/IP 事件。
     *
     * @param service 服务 ID（如 36931 = CAN）
     * @param event   事件 ID（如 45102 = 上一曲）
     * @param value   payload（如 "1"）
     * @param count   重复次数（1-50）
     */
    public static String publish(int service, int event, String value, int count) {
        return get("/api/someip?service=" + service + "&event=" + event
                 + "&value=" + enc(value) + "&count=" + count, T_PUBLISH);
    }

    /** 发布（自定义目标地址）。 */
    public static String publishTo(int service, int event, String value,
                                   int count, String targets) {
        return get("/api/someip?service=" + service + "&event=" + event
                 + "&value=" + enc(value) + "&count=" + count
                 + "&targets=" + enc(targets), T_PUBLISH);
    }

    // ══════════════════════════════════════════════════════
    // SOME/IP 采样
    // ══════════════════════════════════════════════════════

    /**
     * 采样。
     * @param mode media / wheel / nap / face / remote / icu / gps / voice / collect
     * @param seconds 采样秒数（3-60）
     */
    public static String sample(String mode, int seconds) {
        return get("/api/someip?" + mode + "=" + seconds, (seconds + 40) * 1000L);
    }

    /** 通用采样（任意 service/event）。 */
    public static String sampleAny(int svc, int inst, String groups, String events, int seconds) {
        return get("/api/someip?s_svc=" + svc + "&s_inst=" + inst
                 + "&s_group=" + enc(groups) + "&s_event=" + enc(events)
                 + "&seconds=" + seconds, (seconds + 40) * 1000L);
    }

    // ══════════════════════════════════════════════════════
    // SOME/IP 常驻
    // ══════════════════════════════════════════════════════

    /** 启动常驻（preset: media/wheel/nap/face/remote/icu/gps/voice/can）。 */
    public static String daemonStart(String preset) {
        return get("/api/someip?daemon=start&preset=" + enc(preset), T_DAEMON);
    }

    /** 停止常驻。 */
    public static String daemonStop() {
        return get("/api/someip?daemon=stop", 20_000);
    }

    /** 常驻状态。 */
    public static String daemonStatus() {
        return get("/api/someip?daemon=status", T_INFO);
    }

    /** 取每个事件最新值。 */
    public static String daemonSnapshot(int lines) {
        return get("/api/someip?daemon=snapshot&lines=" + lines, 20_000);
    }

    /** 取原始尾部。 */
    public static String daemonTail(int lines) {
        return get("/api/someip?daemon=tail&lines=" + lines, 20_000);
    }

    // ══════════════════════════════════════════════════════
    // 命令执行 / 授权
    // ══════════════════════════════════════════════════════

    /** 执行命令（慢，可能 25 秒）。 */
    public static String exec(String cmd) {
        return get("/api/exec?cmd=" + enc(cmd), T_EXEC);
    }

    /** 申请能力授权。 */
    public static String grant(String pkg, String what) {
        return get("/api/grant?pkg=" + enc(pkg) + "&what=" + enc(what), 30_000);
    }

    // ══════════════════════════════════════════════════════
    // 内部 HTTP
    // ══════════════════════════════════════════════════════

    /** GET 请求，失败返回 null（不抛异常）。 */
    private static String get(String path, long timeoutMs) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(BASE + path);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout((int) Math.min(3000, timeoutMs));
            c.setReadTimeout((int) timeoutMs);
            c.setUseCaches(false);

            int code = c.getResponseCode();
            if (code != 200) return null;

            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) { }
            }
        }
    }

    private static String enc(String s) {
        if (s == null) return "";
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    private BaseClient() { }
}
