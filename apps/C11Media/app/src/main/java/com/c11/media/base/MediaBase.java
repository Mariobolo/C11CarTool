package com.c11.media.base;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 底座客户端（C11Media 方控版）。
 *
 * <h2>设计原则</h2>
 * <p>方控接管需要订阅 SOME/IP（要 root）。本应用<b>不再自己订阅</b>，
 * 而是调用底座 {@code /api/wheel} —— 底座负责订阅和执行，
 * 本应用只负责"告诉底座按哪个键做什么"。</p>
 *
 * <h2>本应用用到的底座能力</h2>
 * <ul>
 *   <li>{@link #wheel()} —— 查 12 个按键和当前模式</li>
 *   <li>{@link #setMode()} —— 切换三种模式</li>
 *   <li>{@link #setKey()} —— 给按键绑定动作</li>
 *   <li>{@link #test()} —— 模拟触发（调试）</li>
 *   <li>{@link #turn()} —— 转向灯（辅助判断）</li>
 * </ul>
 *
 * <p>与 shared/BaseClient.java 保持同步。</p>
 */
public final class MediaBase {

    public static final String BASE = "http://127.0.0.1:8092";
    private static final String CLIENT_ID = "com.c11.media";

    // ══════════════════════════════════════════════════════
    // 健康检查
    // ══════════════════════════════════════════════════════

    public static boolean available() {
        String s = get("/api/info", 1500);
        return s != null && s.contains("\"success\":true");
    }

    // ══════════════════════════════════════════════════════
    // 方控接管
    // ══════════════════════════════════════════════════════

    /** 查方控状态（模式 + 12 键 + 映射表）。 */
    public static String wheel() {
        return get("/api/wheel", 8000);
    }

    /**
     * 设置接管模式。
     * @param mode pass（旁听）/ forward（转发）/ custom（自定义）
     * @param target forward 模式的目标包名，可 null
     */
    public static String setMode(String mode, String target) {
        StringBuilder u = new StringBuilder("/api/wheel?mode=").append(enc(mode));
        if (target != null) u.append("&target=").append(enc(target));
        return get(u.toString(), 8000);
    }

    /**
     * 给按键绑定动作。
     *
     * @param evt 12 个按键之一（4105/4112/4114/4115/4116/4118/
     *            4119/4120/4128/4129/4130/4131）
     * @param action 语法：
     *   {@code launch:com.pkg}
     *   {@code media:play|pause|playpause|next|prev|stop}
     *   {@code publish:service,event,value}
     *   {@code exec:shell命令}
     */
    public static String setKey(int evt, String action) {
        return get("/api/wheel?key=" + evt + "&action=" + enc(action), 8000);
    }

    /** 清除按键绑定。 */
    public static String clearKey(int evt) {
        return get("/api/wheel?key=" + evt + "&action=", 8000);
    }

    /** 清除全部绑定。 */
    public static String clearAll() {
        return get("/api/wheel?clear=1", 8000);
    }

    /** 模拟触发按键（调试）。 */
    public static String test(int evt) {
        return get("/api/wheel?test=" + evt, 20000);
    }

    // ══════════════════════════════════════════════════════
    // 按键常量（与底座 WheelService 一致）
    // ══════════════════════════════════════════════════════

    public static final int KEY_VOLUME_WHEEL  = 4105;
    public static final int KEY_MUSIC         = 4112;
    public static final int KEY_SPEECH        = 4114;
    public static final int KEY_CUSTOM        = 4115;
    public static final int KEY_AUTO_PARKING  = 4116;
    public static final int KEY_MUTE          = 4118;
    public static final int KEY_LOW_SPEED     = 4119;
    public static final int KEY_UNLOCK        = 4120;
    public static final int KEY_REAR_MIRROR   = 4128;
    public static final int KEY_MUTE_LITE     = 4129;
    public static final int KEY_SCREEN_OFF    = 4130;
    public static final int KEY_VIEW_360      = 4131;

    public static final int[] ALL_KEYS = {
            KEY_VOLUME_WHEEL, KEY_MUSIC, KEY_SPEECH, KEY_CUSTOM,
            KEY_AUTO_PARKING, KEY_MUTE, KEY_LOW_SPEED, KEY_UNLOCK,
            KEY_REAR_MIRROR, KEY_MUTE_LITE, KEY_SCREEN_OFF, KEY_VIEW_360
    };

    /** 按键中文名。 */
    public static String keyName(int evt) {
        switch (evt) {
            case KEY_VOLUME_WHEEL: return "音量滚轮";
            case KEY_MUSIC:        return "音乐键";
            case KEY_SPEECH:       return "语音键";
            case KEY_CUSTOM:       return "自定义键";
            case KEY_AUTO_PARKING: return "自动泊车";
            case KEY_MUTE:         return "静音";
            case KEY_LOW_SPEED:    return "低速提示音";
            case KEY_UNLOCK:       return "车辆解锁";
            case KEY_REAR_MIRROR:  return "后视镜";
            case KEY_MUTE_LITE:    return "静音(精简)";
            case KEY_SCREEN_OFF:   return "息屏";
            case KEY_VIEW_360:     return "360环视";
            default:               return "未知(" + evt + ")";
        }
    }

    // ══════════════════════════════════════════════════════
    // 车辆状态（辅助）
    // ══════════════════════════════════════════════════════

    /** 转向灯状态。 */
    public static String turn() {
        String s = get("/api/state?what=turn", 8000);
        return s == null ? null : jsonStr(s, "turn");
    }

    // ══════════════════════════════════════════════════════
    // 内部
    // ══════════════════════════════════════════════════════

    public static String jsonStr(String json, String key) {
        if (json == null || key == null) return null;
        String pat = "\"" + key + "\":\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int s = i + pat.length();
        int e = json.indexOf('"', s);
        return e > s ? json.substring(s, e) : null;
    }

    private static volatile String sToken;
    private static volatile long sTokenAt;

    /** 从 /api/info 获取并缓存当前每日 token；敏感接口（wheel 写操作/grant/exec）需要。 */
    public static String currentToken() {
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
            String tk = currentToken();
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

    private static String rawGet(String path, long timeoutMs) {
        HttpResult r = httpGet(path, timeoutMs);
        return r.code == 200 ? r.body : null;
    }

    private static String enc(String s) {
        if (s == null) return "";
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    private MediaBase() { }
}
