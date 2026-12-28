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
    /** 生效的底座地址；默认固定回环8092，仅包内测试可重定向到本机临时HTTP桩。 */
    private static volatile String sBase = BASE;
    /** 当前每日 token 缓存（从开放引导接口 /api/info 获取；敏感接口必须携带） */
    private static volatile String sToken;
    private static volatile long sTokenAt;
    /** 调用方标识（X-C11-Client；用于底座 ACL 观察/允许列表；默认 generic） */
    private static volatile String sClientId = "c11-shared-client";

    public static void setClientId(String id) {
        if (id != null && !id.trim().isEmpty()) sClientId = id.trim();
    }

    /** 仅包内测试使用的地址注入；不改变生产默认回环地址，也不对外暴露为公共 API。 */
    static void setBaseUrlForTest(String base) {
        if (base != null && !base.trim().isEmpty()) sBase = base.trim();
    }

    /** 当前每日 token（供 ActiveLinkClient 等需要显式 token 的组件使用）。 */
    public static String currentToken() { return token(); }

    /** 通用 GET（自动附带当前每日 token；供全接口演示页直接调用任意底座 HTTP 路由）。 */
    public static String getApi(String path, long timeoutMs) {
        return get(path, timeoutMs);
    }

    /**
     * 只读 GET 的结果明细：供只读状态面板区分「底座不可达 / HTTP 非 200 / 401 鉴权失败」。
     * 与 {@link #getApi} 共用同一条 token 获取、401 刷新重试与 X-C11-Client 逻辑，不新增任何绕过通道。
     */
    public static final class ApiResult {
        /** HTTP 状态码；0 表示未拿到任何 HTTP 响应（连接失败/超时）。 */
        public final int code;
        /** 仅 code==200 时为响应体，否则为 null。 */
        public final String body;
        /** 人类可读错误（null 表示成功）。 */
        public final String error;
        public final long elapsedMs;

        ApiResult(int code, String body, String error, long elapsedMs) {
            this.code = code; this.body = body; this.error = error; this.elapsedMs = elapsedMs;
        }
        public boolean ok() { return code == 200 && body != null; }
    }

    /**
     * GET 请求明细（带状态码/错误说明，自动附带当前每日 token；401 时刷新 token 重试一次，
     * 其它 HTTP 错误与传输失败不重试）。仅读取返回值/错误，不改变服务端状态。
     */
    public static ApiResult getApiResult(String path, long timeoutMs) {
        long t0 = System.currentTimeMillis();
        HttpResult r = getEx(path, timeoutMs);
        long el = System.currentTimeMillis() - t0;
        String err = null;
        if (r.code == 200 && r.body != null) err = null;
        else if (r.code == 401) err = "HTTP 401 鉴权失败（已刷新 token 重试 1 次）";
        else if (r.code == 403) err = "HTTP 403 拒绝访问（底座 ACL 不允许）";
        else if (r.code > 0) err = "HTTP " + r.code;
        else err = r.error == null || r.error.isEmpty() ? "底座不可达（无 HTTP 响应）" : r.error;
        return new ApiResult(r.code, r.code == 200 ? r.body : null, err, el);
    }

    /** 固定车控原语（/api/car/control：cmd + 声明参数；仅目录内命令）。 */
    public static String carControl(String cmd, String... kv) {
        StringBuilder p = new StringBuilder("/api/car/control?cmd=").append(enc(cmd));
        if (kv != null) {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                p.append("&").append(enc(kv[i])).append("=").append(enc(kv[i + 1]));
            }
        }
        return get(p.toString(), 30_000L);
    }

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

    /** 车辆自描述（只读，get 9 项说明与当前值）。 */
    public static String vehicleInfo() {
        return get("/api/vehicle", T_INFO);
    }

    /** 固定车控目录（只读，6 条受控原语定义）。 */
    public static String carCatalog() {
        return get("/api/car/catalog", T_INFO);
    }

    /** 方向盘服务状态（只读，mode/keys 等）。 */
    public static String wheelInfo() {
        return get("/api/wheel", T_INFO);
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
    // 车辆动态状态（v0.2.0 新增）
    // ══════════════════════════════════════════════════════

    /**
     * 读车辆状态（转向灯/车速/档位/方向盘）。
     * @param what null=全部；turn/speed/gear/steering
     * @param force 忽略 2 秒缓存
     */
    public static String state(String what, boolean force) {
        StringBuilder u = new StringBuilder("/api/state");
        if (what != null) u.append("?what=").append(enc(what));
        if (force) u.append(what == null ? "?refresh=1" : "&refresh=1");
        return get(u.toString(), T_INFO);
    }

    /** 只读：ActiveLink 常驻事件流内存快照（/api/state?source=live，不触发 pump）。 */
    public static String liveState() {
        return get("/api/state?source=live", T_INFO);
    }

    /** 只读：ACL 观察列表状态。 */
    public static String aclStatus() {
        return get("/api/acl/status", T_INFO);
    }

    /** 只读：Settings.Global 22 项。 */
    public static String settings() {
        return get("/api/state?source=settings", T_INFO);
    }

    /** 只读：ACL 全部调用方能力条目。 */
    public static String aclList() {
        return get("/api/acl/list", T_INFO);
    }

    /** 只读：ActiveLink 事件源状态。 */
    public static String feedStatus() {
        return get("/api/link/feed?op=status", T_INFO);
    }

    /** 只读：更新检查。 */
    public static String update() {
        return get("/api/update", 30_000L);
    }

    /** 只读转向灯：left / right / off / hazard / unknown */
    public static String turn() {
        return get("/api/state?what=turn", T_INFO);
    }

    // ══════════════════════════════════════════════════════
    // 方控接管（v0.2.0 新增）
    // ══════════════════════════════════════════════════════

    /** 方控状态（模式 + 12 键 + 映射）。 */
    public static String wheel() {
        return get("/api/wheel", T_INFO);
    }

    /** 设置接管模式：pass / forward / custom。 */
    public static String wheelMode(String mode, String target) {
        StringBuilder u = new StringBuilder("/api/wheel?mode=").append(enc(mode));
        if (target != null) u.append("&target=").append(enc(target));
        return get(u.toString(), T_INFO);
    }

    /**
     * 注册按键动作。
     * @param action 语法：
     *   launch:com.pkg
     *   media:play|pause|playpause|next|prev|stop
     *   publish:service,event,value
     *   exec:shell命令
     */
    public static String wheelKey(int evt, String action) {
        return get("/api/wheel?key=" + evt + "&action=" + enc(action), T_INFO);
    }

    /** 模拟触发按键（调试）。 */
    public static String wheelTest(int evt) {
        return get("/api/wheel?test=" + evt, 20_000);
    }

    /** 清除所有按键映射。 */
    public static String wheelClear() {
        return get("/api/wheel?clear=1", T_INFO);
    }

    // ══════════════════════════════════════════════════════
    // 录像生命周期（v0.2.0 新增）
    // ══════════════════════════════════════════════════════

    /** 录像用量 + 片段列表。 */
    public static String record() {
        return get("/api/record", 20_000);
    }

    /** 设置录像目录。 */
    public static String recordDir(String dir) {
        return get("/api/record?dir=" + enc(dir), T_INFO);
    }

    /** 设置存储水位。 */
    public static String recordWater(int high, int low) {
        return get("/api/record?high=" + high + "&low=" + low, T_INFO);
    }

    /** 能否继续录（会尝试自动清理）。 */
    public static String recordCanContinue() {
        return get("/api/record?canrecord=1", 30_000);
    }

    /** 手动清理。 */
    public static String recordClean() {
        return get("/api/record?clean=1", 30_000);
    }

    /** 标记/取消重要（重要片段永不自动删除）。 */
    public static String recordMark(String clip, boolean important) {
        return get("/api/record?mark=" + enc(clip) + "&keep=" + (important ? 1 : 0), T_INFO);
    }

    /** 删除片段。 */
    public static String recordDelete(String clip, boolean force) {
        return get("/api/record?del=" + enc(clip) + "&force=" + (force ? 1 : 0), T_INFO);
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

    /**
     * 获取当前每日 token：从 /api/info 的 auth.token 读取并缓存 5 分钟；
     * 遇到 401 会强制刷新重试一次。/api/info 保持开放作为 token 引导入口。
     */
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
                        if (e > s) {
                            sToken = info.substring(s, e);
                            sTokenAt = now;
                        }
                    }
                }
            }
        }
        return sToken;
    }

    private static void refreshToken() {
        sToken = null;
        sTokenAt = 0L;
    }

    /** GET 请求（自动附带当前每日 token；401 时刷新 token 重试一次），失败返回 null。 */
    private static String get(String path, long timeoutMs) {
        HttpResult r = getEx(path, timeoutMs);
        return r.code == 200 ? r.body : null;
    }

    /** GET 请求明细（自动附带当前每日 token；401 时刷新 token 重试一次）。 */
    private static HttpResult getEx(String path, long timeoutMs) {
        HttpResult last = new HttpResult();
        for (int attempt = 0; attempt < 2; attempt++) {
            String tk = token();
            String p = withTokenIfMissing(path, tk);
            HttpResult r = httpGet(p, timeoutMs);
            last = r;
            if (r.code == 200) return r;
            // 传输层失败（code==0）重试没有意义；非 401 的 HTTP 错误也不重试。
            if (r.code != 401) return r;
            if (attempt == 0) refreshToken();
        }
        return last;
    }

    /**
     * 仅在查询参数边界缺少 t= 时追加 token。
     * 不能用 contains("t=")：set=location、event=1004、test=x 等参数尾部都含 "t="，
     * 会误判为已带 token 而漏加，导致强制鉴权写接口返回 401。
     */
    static String withTokenIfMissing(String path, String token) {
        String p = path == null ? "" : path;
        String tk = token == null ? "" : token;
        if (tk.isEmpty()) return p;
        boolean hasQueryToken = false;
        for (int i = 0; i + 2 < p.length(); i++) {
            char c = p.charAt(i);
            if ((c == '?' || c == '&') && p.charAt(i + 1) == 't' && p.charAt(i + 2) == '=') {
                hasQueryToken = true;
                break;
            }
        }
        if (hasQueryToken) return p;
        return p + (p.indexOf('?') >= 0 ? "&" : "?") + "t=" + enc(tk);
    }

    private static final class HttpResult {
        int code;
        String body;
        String error;
    }

    private static HttpResult httpGet(String path, long timeoutMs) {
        HttpResult res = new HttpResult();
        HttpURLConnection c = null;
        try {
            URL u = new URL(sBase + path);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout((int) Math.min(3000, timeoutMs));
            c.setReadTimeout((int) timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("X-C11-Client", sClientId);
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
            String m = t.getMessage();
            res.error = t.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + m);
            return res;
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) { }
            }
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

    private BaseClient() { }
}
