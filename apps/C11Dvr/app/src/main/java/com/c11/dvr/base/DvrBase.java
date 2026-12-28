package com.c11.dvr.base;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 底座客户端（C11Dvr 版）。
 *
 * <p><b>设计原则</b>：录像应用不做权限、不做存储清理、不订阅 SOME/IP。
 * 这些都通过底座统一提供，底座升级后应用自动受益。</p>
 *
 * <h3>本应用用到的底座能力</h3>
 * <ul>
 *   <li>{@link #turn()} —— 转向灯状态（左右摄像头随转向弹出）</li>
 *   <li>{@link #recordCanContinue()} —— 能否继续录（存储自动管理）</li>
 *   <li>{@link #record()} —— 用量与片段列表（回放页用）</li>
 *   <li>{@link #recordMark} —— 标记重要片段</li>
 *   <li>{@link #recordDelete} —— 删除片段</li>
 * </ul>
 *
 * <p>与 shared/BaseClient.java 保持同步：底座新增能力时两边一起更新。</p>
 */
public final class DvrBase {

    public static final String BASE = "http://127.0.0.1:8092";
    private static final String CLIENT_ID = "com.c11.dvr";

    // ══════════════════════════════════════════════════════
    // 健康检查
    // ══════════════════════════════════════════════════════

    /** 底座是否可用。 */
    public static boolean available() {
        String s = get("/api/info", 1500);
        return s != null && s.contains("\"success\":true");
    }

    // ══════════════════════════════════════════════════════
    // 转向灯（左右摄像头随转向弹出）
    // ══════════════════════════════════════════════════════

    /**
     * 读转向灯状态。
     * @return "left" / "right" / "off" / "hazard" / "unknown" / null(失败)
     */
    public static String turn() {
        String s = get("/api/state?what=turn", 8000);
        if (s == null) return null;
        return jsonStr(s, "turn");
    }

    /** 读完整车辆状态 JSON。 */
    public static String state() {
        return get("/api/state", 10000);
    }

    /** 读档位（停车时可不录像）。 */
    public static String gear() {
        String s = get("/api/state?what=gear", 8000);
        return s == null ? null : jsonStr(s, "gear");
    }

    // ══════════════════════════════════════════════════════
    // 录像存储管理（全在底座）
    // ══════════════════════════════════════════════════════

    /** 用量 + 片段列表 JSON。 */
    public static String record() {
        return get("/api/record", 20000);
    }

    /** 设置录像目录。 */
    public static String recordDir(String dir) {
        return get("/api/record?dir=" + enc(dir), 5000);
    }

    /** 设置存储水位。 */
    public static String recordWater(int high, int low) {
        return get("/api/record?high=" + high + "&low=" + low, 5000);
    }

    /**
     * 能否继续录（底座会尝试自动清理普通片段）。
     * @return true=可以录，false=存储不足应停止
     */
    public static boolean recordCanContinue() {
        String s = get("/api/record?canrecord=1", 30000);
        if (s == null) return true;   // 底座不可用时默认允许（不阻断录像）
        return s.contains("\"canRecord\":true");
    }

    /** 手动触发清理。 */
    public static String recordClean() {
        return get("/api/record?clean=1", 30000);
    }

    /** 标记/取消重要片段（重要片段永不自动删除）。 */
    public static String recordMark(String clipName, boolean important) {
        return get("/api/record?mark=" + enc(clipName)
                 + "&keep=" + (important ? 1 : 0), 5000);
    }

    /** 删除片段。 */
    public static String recordDelete(String clipName, boolean force) {
        return get("/api/record?del=" + enc(clipName)
                 + "&force=" + (force ? 1 : 0), 8000);
    }

    // ══════════════════════════════════════════════════════
    // 悬浮窗能力授权（转向弹窗需要悬浮窗）
    // ══════════════════════════════════════════════════════

    /** 申请悬浮窗 + 通知监听权限。 */
    public static String requestOverlay() {
        return get("/api/grant?pkg=com.c11.dvr&what=overlay,nl", 30000);
    }

    // ══════════════════════════════════════════════════════
    // 内部
    // ══════════════════════════════════════════════════════

    /** 简易 JSON 取值。 */
    public static String jsonStr(String json, String key) {
        if (json == null || key == null) return null;
        String pat = "\"" + key + "\":\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int s2 = i + pat.length();
        int e = json.indexOf('"', s2);
        return e > s2 ? json.substring(s2, e) : null;
    }

    /** 简易 JSON 取数。 */
    public static long jsonNum(String json, String key, long def) {
        if (json == null || key == null) return def;
        String pat = "\"" + key + "\":";
        int i = json.indexOf(pat);
        if (i < 0) return def;
        int s2 = i + pat.length();
        int e = s2;
        while (e < json.length()
                && (Character.isDigit(json.charAt(e)) || json.charAt(e) == '-')) e++;
        try { return Long.parseLong(json.substring(s2, e)); }
        catch (Throwable t) { return def; }
    }

    private static volatile String sToken;
    private static volatile long sTokenAt;

    private static String token() {
        long now = System.currentTimeMillis();
        if (sToken != null && now - sTokenAt < 300_000L) return sToken;
        String info = rawGet("/api/info", 2500L);
        if (info != null) {
            String pat = "\"token\"";
            int i = info.indexOf(pat);
            if (i >= 0) {
                int c = info.indexOf(':', i + pat.length());
                if (c >= 0) {
                    int s = c + 1;
                    while (s < info.length() && Character.isWhitespace(info.charAt(s))) s++;
                    if (s < info.length() && info.charAt(s) == '"') {
                        s++;
                        int e = info.indexOf('"', s);
                        if (e > s) { sToken = info.substring(s, e); sTokenAt = now; }
                    }
                }
            }
        }
        return sToken;
    }

    private static void refreshToken() { sToken = null; sTokenAt = 0L; }

    private static String get(String path, long timeoutMs) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String tk = token();
            String p = path;
            if (tk != null && !tk.isEmpty() && !p.contains("t=")) {
                p = p + (p.indexOf('?') >= 0 ? "&" : "?") + "t=" + enc(tk);
            }
            HttpResult r = httpGet(p, timeoutMs);
            if (r.code == 401 && attempt == 0) { refreshToken(); continue; }
            return r.code == 200 ? r.body : null;
        }
        return null;
    }

    private static final class HttpResult { int code; String body; }

    private static HttpResult httpGet(String path, long timeoutMs) {
        HttpResult res = new HttpResult();
        HttpURLConnection c = null;
        try {
            URL u = new URL(BASE + path);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout((int) Math.min(3000, timeoutMs));
            c.setReadTimeout((int) timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("X-C11-Client", CLIENT_ID);
            int code = c.getResponseCode();
            res.code = code;
            if (code != 200) return res;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            res.body = sb.toString();
            return res;
        } catch (Throwable t) {
            return res;
        } finally {
            if (c != null) { try { c.disconnect(); } catch (Throwable ignored) { } }
        }
    }

    /** [0.1.0-rc.8 S1] 只读实时车速 km/h；不可用/解析失败返回 NaN（调用方 fail-closed，不得当 0）。 */
    public static double liveSpeedKmh() {
        String s = get("/api/state?source=live", 1800);
        if (s == null) s = get("/api/state", 1200);
        if (s == null) return Double.NaN;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"speed\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)").matcher(s);
            if (m.find()) return Double.parseDouble(m.group(1));
        } catch (Throwable ignored) { }
        return Double.NaN;
    }

    private static String rawGet(String path, long timeoutMs) {
        HttpResult r = httpGet(path, timeoutMs);
        return r.code == 200 ? r.body : null;
    }

    private static String enc(String s) {
        if (s == null) return "";
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    private DvrBase() { }
}
