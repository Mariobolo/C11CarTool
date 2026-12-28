package com.c11.cartool.someip;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [rc.19] `/api/someip?native=2` 实验入口的纯 Java 参数解析与静态校验。
 *
 * <p>只做「query → 已校验 Config」的映射，不依赖 Android，不启动进程、不读属性、不生成特权命令。
 * 真正的 argv 构造/范围校验由 {@link EnhancedHelperGuard.Builder} 完成；本类补充 native=2 专属门禁：</p>
 * <ul>
 *   <li>appName 只做格式/占用名/测试前缀的语法安全护栏；是否允许某个 app/profile 由
 *       {@code Native2PolicyGate -> PolicyEngine} 的只读 Profile/Policy 决定（ADR-010），本类不再
 *       维护测试白名单。系统常驻 {@link EnhancedHelperGuard#OCCUPIED_APPS} <b>一律拒绝</b>，
 *       不提供 allowOccupied 放行；</li>
 *   <li>service / instance / group / event 必须显式给出（不沿用 native=1/pubinit 的默认 ID）；</li>
 *   <li>未知参数、重复的单值参数一律拒绝（避免拼写错误被静默忽略）；</li>
 *   <li>计算预计硬超时并按 Guard 安全上限夹取；native2 的 Profile 上限由 PolicyEngine 准入（ADR-010）。</li>
 * </ul>
 *
 * <p>任何非法输入抛 {@link ApiException}，由 HTTP 层映射为 HTTP 200 + {@code success:false} + {@code code}/{@code field}。</p>
 */
public final class Native2Params {
    private Native2Params() { }

    /** 参数非法（缺参/越界/未知参数/类型错误）。 */
    public static final int CODE_BAD_ARGS = 1720;
    /** appName 不在允许的实验范围（占用名/非 c11test_ 前缀/非法格式/要求 allowOccupied）。 */
    public static final int CODE_APP_NOT_ALLOWED = 1721;
    /** lp_someip_route_state != 1（或读取失败），未创建 job、未启动 helper。 */
    public static final int CODE_ROUTE_NOT_READY = 1722;
    /** 已有实验 helper job 在执行（单实例拒绝，不排队）。 */
    public static final int CODE_BUSY = 1723;
    /** 预计硬超时超过 Profile 上限（由 PolicyEngine 拒绝并映射；c11d 后端自身仍限 28000ms）。 */
    public static final int CODE_ESTIMATE_TOO_LONG = 1724;
    /** 服务内部错误（线程池关闭/提交被拒）。 */
    public static final int CODE_INTERNAL = 1725;
    /** 查询的 job 不存在或已过期。 */
    public static final int CODE_JOB_NOT_FOUND = 1740;

    public static final String STATUS_BAD_ARGS = "BAD_ARGS";
    public static final String STATUS_APP_NOT_ALLOWED = "APP_NOT_ALLOWED";
    public static final String STATUS_ROUTE_NOT_READY = "ROUTE_NOT_READY";
    public static final String STATUS_BUSY = "BUSY";
    public static final String STATUS_ESTIMATE_TOO_LONG = "ESTIMATE_TOO_LONG";
    public static final String STATUS_EXEC_FAILED = "EXEC_FAILED";
    public static final String STATUS_JOB_NOT_FOUND = "JOB_NOT_FOUND";

    /** 实验入口允许的 appName 前缀。 */
    public static final String SAFE_APP_PREFIX = "c11test_";
    /** 与 guard 推导公式一致的外层余量：timeoutMs + count*intervalMs + stopMs + 2000。 */
    public static final long DERIVE_EXTRA_MS = 2000L;

    public static final int DEFAULT_COUNT = 1;
    public static final int DEFAULT_INTERVAL_MS = 100;
    public static final int DEFAULT_TIMEOUT_MS = 8000;
    public static final int DEFAULT_STOP_MS = 300;
    public static final String DEFAULT_RELIABILITY = "udp";
    public static final String DEFAULT_VALUE = "1";

    /** 单值参数：同一 key 重复出现即拒绝。 */
    private static final Set<String> SINGLE_KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "native", "action", "job", "app", "service", "instance", "value", "hex", "reliability",
            "count", "interval-ms", "pulse-gap-ms", "pulse-high", "pulse-low", "timeout-ms", "stop-ms",
            "allowOccupied", "t", "client")));
    /** 可重复/逗号分隔参数。 */
    private static final Set<String> MULTI_KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "group", "event")));
    /** 提交（提交 job）时认可的键；其余（t/client/native/action）由 HTTP 层/动作识别。 */
    private static final Set<String> SUBMIT_HINT_KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "service", "instance", "group", "event", "app", "value", "hex", "reliability", "count",
            "interval-ms", "pulse-gap-ms", "pulse-high", "pulse-low", "timeout-ms", "stop-ms", "allowOccupied")));

    /** 参数/Api 层错误：携带错误码、字段名、机器可读 status。 */
    public static final class ApiException extends Exception {
        public final int code;
        public final String field;
        public final String status;

        public ApiException(int code, String field, String status, String message) {
            super(message);
            this.code = code;
            this.field = field;
            this.status = status;
        }
    }

    /** 已校验的 native=2 请求（不可变）。 */
    public static final class Request {
        public final EnhancedHelperGuard.Config config;
        /** 预计硬超时（已按 Guard 安全上限夹取；Profile 上限由 PolicyEngine 准入）。 */
        public final long hardTimeoutMs;

        Request(EnhancedHelperGuard.Config config, long hardTimeoutMs) {
            this.config = config;
            this.hardTimeoutMs = hardTimeoutMs;
        }
    }

    // ------------------------------------------------------------------
    // query 解析
    // ------------------------------------------------------------------

    /**
     * 把原始 query（可带前导 '?'，可带 path 前缀）解析为有序多值 Map。
     * 键/值均按 UTF-8 form 规则解码（'+' → 空格），解码失败保留原文。
     */
    public static Map<String, List<String>> parseQuery(String rawQuery) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        String q = rawQuery == null ? "" : rawQuery;
        int qm = q.indexOf('?');
        if (qm >= 0) q = q.substring(qm + 1);
        if (q.isEmpty()) return out;
        String[] parts = q.split("&", -1);
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            String v = eq >= 0 ? part.substring(eq + 1) : "";
            k = decode(k);
            v = decode(v);
            List<String> l = out.get(k);
            if (l == null) {
                l = new ArrayList<String>();
                out.put(k, l);
            }
            l.add(v);
        }
        return out;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    /** 取单值首项；不存在返回 null。 */
    public static String first(Map<String, List<String>> q, String key) {
        List<String> l = q.get(key);
        return (l == null || l.isEmpty()) ? null : l.get(0);
    }

    /** 是否带任何提交类参数（用于区分「仅 native=2 自描述」与「提交」）。 */
    public static boolean hasSubmitParams(Map<String, List<String>> q) {
        for (String k : q.keySet()) {
            if (SUBMIT_HINT_KEYS.contains(k)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 解析 + 校验
    // ------------------------------------------------------------------

    /**
     * 解析并校验 native=2 提交参数；成功返回含 {@link EnhancedHelperGuard.Config} 的请求。
     * 调用方应随后做 RouteState 前置检查（本方法不读属性、不启动 helper）。
     */
    public static Request parse(String rawQuery) throws ApiException {
        return parse(parseQuery(rawQuery));
    }

    public static Request parse(Map<String, List<String>> q) throws ApiException {
        if (q == null) throw bad("query", "query 为空");
        // 1) 白名单 + 单值约束（t/client 是鉴权/审计键，忽略）
        for (Map.Entry<String, List<String>> e : q.entrySet()) {
            String k = e.getKey();
            if ("t".equals(k) || "client".equals(k)) continue;
            if (MULTI_KEYS.contains(k)) {
                if (e.getValue() == null || e.getValue().isEmpty()) throw bad(k, k + " 为空");
                continue;
            }
            if (!SINGLE_KEYS.contains(k)) {
                throw bad(k, "不支持的参数: " + k);
            }
            if (e.getValue() != null && e.getValue().size() > 1) {
                throw bad(k, "参数 " + k + " 只能出现一次");
            }
        }
        String nativeV = first(q, "native");
        if (nativeV != null && !"2".equals(nativeV)) {
            throw bad("native", "native 仅允许 2（实验入口）；native=1 请走既有通道");
        }
        String action = first(q, "action");
        if (action != null && !action.isEmpty() && !"submit".equals(action)) {
            throw bad("action", "action 仅允许 submit（提交）或 job（配合 job=<id> 查询）");
        }
        String job = first(q, "job");
        if (job != null && !job.isEmpty()) {
            throw bad("job", "提交请求不能同时携带 job 参数");
        }

        // 2) appName 门禁：默认 c11test_pub；仅 c11test_ 前缀；占用名一律拒绝
        String appRaw = first(q, "app");
        String app = (appRaw == null || appRaw.isEmpty()) ? EnhancedHelperGuard.DEFAULT_APP : appRaw;
        String allowOcc = first(q, "allowOccupied");
        if (allowOcc != null && !allowOcc.isEmpty() && !"0".equals(allowOcc)) {
            throw new ApiException(CODE_APP_NOT_ALLOWED, "allowOccupied", STATUS_APP_NOT_ALLOWED,
                    "native=2 实验入口不提供 allowOccupied 放行；禁止使用系统常驻 appName");
        }
        if (!app.matches("[a-z0-9_]{1,64}")) {
            throw new ApiException(CODE_APP_NOT_ALLOWED, "app", STATUS_APP_NOT_ALLOWED,
                    "app 仅允许小写字母/数字/下划线，长度 1..64（默认 " + EnhancedHelperGuard.DEFAULT_APP + "）");
        }
        if (EnhancedHelperGuard.OCCUPIED_APPS.contains(app)) {
            throw new ApiException(CODE_APP_NOT_ALLOWED, "app", STATUS_APP_NOT_ALLOWED,
                    "app=" + app + " 为系统常驻占用名，native=2 一律禁止（即使 allowOccupied=1）；测试请用 " + EnhancedHelperGuard.DEFAULT_APP);
        }
        if (!app.startsWith(SAFE_APP_PREFIX)) {
            throw new ApiException(CODE_APP_NOT_ALLOWED, "app", STATUS_APP_NOT_ALLOWED,
                    "native=2 实验入口仅允许 " + SAFE_APP_PREFIX + "* 测试 appName（默认 " + EnhancedHelperGuard.DEFAULT_APP + "）");
        }
        // 3) 必填 ID：service / instance / group / event 全部显式给出
        int service = parseIntReq(q, "service", 1, 65535);
        int instance = parseIntReq(q, "instance", 0, 65535);
        List<Integer> groups = parseGroups(q);
        List<EnhancedHelperGuard.EventSpec> events = parseEvents(q);

        // 4) payload / 脉冲
        String valueRaw = first(q, "value");
        String hexRaw = first(q, "hex");
        if (valueRaw != null && hexRaw != null) {
            throw bad("hex", "value 与 hex 不能同时给出");
        }
        String pulseHigh = first(q, "pulse-high");
        String pulseLow = first(q, "pulse-low");
        String pulseGapS = first(q, "pulse-gap-ms");
        boolean pulse = pulseHigh != null || pulseLow != null || pulseGapS != null;

        // 5) 其余标量参数
        String reliability = first(q, "reliability");
        if (reliability == null || reliability.isEmpty()) reliability = DEFAULT_RELIABILITY;
        int count = parseIntOpt(q, "count", DEFAULT_COUNT);
        int timeoutMs = parseIntOpt(q, "timeout-ms", DEFAULT_TIMEOUT_MS);
        int stopMs = parseIntOpt(q, "stop-ms", DEFAULT_STOP_MS);
        int pulseGap = 0;
        int intervalMs;
        if (pulse) {
            if (pulseHigh == null || pulseLow == null || pulseGapS == null) {
                throw bad("pulse", "脉冲模式必须同时给出 pulse-high、pulse-low、pulse-gap-ms");
            }
            pulseGap = parseIntOpt(q, "pulse-gap-ms", 0);
            if (valueRaw != null || hexRaw != null) {
                throw bad("pulse", "脉冲模式禁止同时设置 value/hex");
            }
            intervalMs = parseIntOpt(q, "interval-ms", pulseGap);
        } else {
            intervalMs = parseIntOpt(q, "interval-ms", DEFAULT_INTERVAL_MS);
        }

        // 6) 交给 EnhancedHelperGuard.Builder 做完整范围/argv 校验（argv 直传，无 shell）
        EnhancedHelperGuard.Builder b = EnhancedHelperGuard.config()
                .app(app)
                .service(service)
                .instance(instance)
                .reliability(reliability)
                .count(count)
                .intervalMs(intervalMs)
                .timeoutMs(timeoutMs)
                .stopMs(stopMs);
        for (Integer g : groups) b.group(g.intValue());
        for (EnhancedHelperGuard.EventSpec e : events) b.addEvent(e.event, e.protocol);

        if (pulse) {
            b.pulse(pulseHigh, pulseLow, pulseGap);
        } else if (hexRaw != null) {
            if (hexRaw.isEmpty()) throw bad("hex", "hex 为空");
            b.value("hex:" + hexRaw);
        } else {
            b.value(valueRaw == null ? DEFAULT_VALUE : valueRaw);
        }

        // 7) 预计硬超时：与 guard 推导公式一致；Profile 上限由 PolicyEngine 准入（ADR-010）
        long estimated = (long) timeoutMs + (long) count * (long) intervalMs + (long) stopMs + DERIVE_EXTRA_MS;
        // 先用 guard 自己校验各标量范围（越界时抛出带字段名的 ValidationError）
        EnhancedHelperGuard.Config probe;
        try {
            probe = b.hardTimeoutMs(500L).build();
        } catch (EnhancedHelperGuard.ValidationError ve) {
            throw new ApiException(CODE_BAD_ARGS, ve.field, STATUS_BAD_ARGS, ve.getMessage());
        }
        // probe.hardTimeoutMs 仅用于触发校验；真实硬超时用 estimated（必要时夹到 guard 允许上限再做上限判定）
        long hard = Math.max(EnhancedHelperGuard.MIN_HARD_TIMEOUT_MS,
                Math.min(EnhancedHelperGuard.MAX_HARD_TIMEOUT_MS, estimated));
        EnhancedHelperGuard.Config cfg;
        try {
            cfg = b.hardTimeoutMs(hard).build();
        } catch (EnhancedHelperGuard.ValidationError ve) {
            throw new ApiException(CODE_BAD_ARGS, ve.field, STATUS_BAD_ARGS, ve.getMessage());
        }
        return new Request(cfg, hard);
    }

    private static ApiException bad(String field, String msg) {
        return new ApiException(CODE_BAD_ARGS, field, STATUS_BAD_ARGS, msg);
    }

    private static int parseIntReq(Map<String, List<String>> q, String key, int min, int max) throws ApiException {
        String s = first(q, key);
        if (s == null || s.isEmpty()) throw bad(key, key + " 缺失（必填，十进制整数 " + min + ".." + max + "）");
        return parseStrictInt(key, s);
    }

    private static int parseIntOpt(Map<String, List<String>> q, String key, int def) throws ApiException {
        String s = first(q, key);
        if (s == null) return def;
        if (s.isEmpty()) throw bad(key, key + " 不能为空");
        return parseStrictInt(key, s);
    }

    private static int parseStrictInt(String key, String s) throws ApiException {
        String t = s.trim();
        if (t.isEmpty() || t.length() > 10) throw bad(key, key + " 必须是十进制整数（实际 \"" + s + "\"）");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') throw bad(key, key + " 必须是十进制非负整数（实际 \"" + s + "\"）");
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            throw bad(key, key + " 超出整数范围（实际 \"" + s + "\"）");
        }
    }

    private static List<Integer> parseGroups(Map<String, List<String>> q) throws ApiException {
        List<String> raw = q.get("group");
        if (raw == null || raw.isEmpty()) throw bad("group", "group 缺失（至少一个，可重复或逗号分隔）");
        Set<Integer> set = new LinkedHashSet<Integer>();
        for (String item : raw) {
            if (item == null) continue;
            String[] parts = item.split(",", -1);
            for (String p : parts) {
                String t = p.trim();
                if (t.isEmpty()) throw bad("group", "group 含空项（实际 \"" + item + "\"）");
                int g = parseStrictInt("group", t);
                if (g > 65535) throw bad("group", "group 必须在 0..65535（实际 " + g + "）");
                set.add(Integer.valueOf(g));
            }
        }
        if (set.isEmpty()) throw bad("group", "至少指定一个 group");
        return new ArrayList<Integer>(set);
    }

    private static List<EnhancedHelperGuard.EventSpec> parseEvents(Map<String, List<String>> q) throws ApiException {
        List<String> raw = q.get("event");
        if (raw == null || raw.isEmpty()) throw bad("event", "event 缺失（至少一个，可重复或逗号分隔）");
        List<EnhancedHelperGuard.EventSpec> out = new ArrayList<EnhancedHelperGuard.EventSpec>();
        Set<Integer> seen = new HashSet<Integer>();
        for (String item : raw) {
            if (item == null) continue;
            String[] parts = item.split(",", -1);
            for (String p : parts) {
                String t = p.trim();
                if (t.isEmpty()) throw bad("event", "event 含空项（实际 \"" + item + "\"）");
                String idS = t;
                String proto = null;
                int colon = t.indexOf(':');
                if (colon >= 0) {
                    idS = t.substring(0, colon);
                    proto = t.substring(colon + 1);
                    if (!("udp".equals(proto) || "tcp".equals(proto) || "both".equals(proto))) {
                        throw bad("event", "event 协议仅允许 udp|tcp|both（实际 \"" + t + "\"）");
                    }
                }
                int id = parseStrictInt("event", idS);
                if (id > 65535) throw bad("event", "event 必须在 0..65535（实际 " + id + "）");
                if (!seen.add(Integer.valueOf(id))) throw bad("event", "重复 event id: " + id);
                out.add(proto == null ? new EnhancedHelperGuard.EventSpec(id) : new EnhancedHelperGuard.EventSpec(id, proto));
            }
        }
        if (out.isEmpty()) throw bad("event", "至少指定一个 event");
        return out;
    }
}
