package com.c11.cartool.car;

import com.c11.cartool.link.MiniJson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 固定车控 API 核心（纯 Java，无 Android 依赖，可离线单测）。
 *
 * <p>只处理 {@link CarCommands} 登记的固定命令：严格解析 query（仅 t/client/cmd 与该命令声明参数，
 * 不接受 URL 编码、任意 settings key、原始广播、shell 或 SOME/IP 写）；写前检查
 * WRITE_SECURE_SETTINGS；写入后最多 3 次回读（立即 / 250ms / 500ms，严格 equals）；
 * 每次调用（含校验失败、未开放、权限不足、写入失败、回读未证实）都产出一条结构化审计事件。</p>
 *
 * <p><b>本类不代表已上机验证：</b>回读 verified=true 只表示本次写入后 settings 值严格等于期望值，
 * 不证明执行器物理动作/整车语义已标定。不自动控车、锁车或开启哨兵，不回退 ADB/shell/广播。</p>
 */
public final class CarControlManager {

    private CarControlManager() { }

    public static final String CHANNEL = "settings-global";
    public static final String API_CATALOG = "/api/car/catalog";
    public static final String API_CONTROL = "/api/car/control";
    public static final int MAX_QUERY_LENGTH = 512;

    /** [2026-12-22] 控制命令串行队列：公平锁保证多 App/重复调用排队执行，避免同时写同一执行器。 */
    private static final ReentrantLock CONTROL_QUEUE_LOCK = new ReentrantLock(true);
    /** 供其它通用写通道（SOME/IP 发布/氛围灯/vehicle set-op/Binder/方控动作）共享的全局串行锁。 */
    public static ReentrantLock writeLock() { return CONTROL_QUEUE_LOCK; }
    /** 同一控制请求（忽略 t/client、参数排序）在成功后该窗口内的重复调用直接返回缓存结果，不重复写。 */
    public static final long DEBOUNCE_WINDOW_MS = 250L;
    private static String lastDebounceSig;
    private static long lastDebounceAt;
    private static String lastDebounceJson;

    /** 回读节奏：立即，250ms 后，500ms 后。 */
    public static final long[] READBACK_DELAYS_MS = {0L, 250L, 500L};

    public static final int CODE_OK = 0;
    public static final int CODE_INVALID_QUERY = 1200;
    public static final int CODE_UNKNOWN_COMMAND = 1201;
    public static final int CODE_INVALID_ARGUMENT = 1202;
    public static final int CODE_COMMAND_NOT_OPEN = 1203;
    public static final int CODE_PERMISSION_DENIED = 1204;
    public static final int CODE_WRITE_FAILED = 1205;
    public static final int CODE_VERIFY_FAILED = 1206;
    public static final int CODE_INTERRUPTED = 1207;
    public static final int CODE_METHOD_NOT_ALLOWED = 1208;
    public static final int CODE_INTERNAL = 1299;

    public static final String CALIBRATION_NOTE = "键名、取值范围与编码来自旧 CarTool 源码及历史记录，仍标记 legacy-source 未标定；"
            + "2026-12-18 已在车机完成受控写入与回读实测（只写当前值）。"
            + "verified 仅表示写入后回读与期望值严格一致，不证明执行器物理动作或整车语义已标定。";

    /** 设置读写通道；由 Android 适配器或离线测试提供。只允许 Settings.Global，不得含隐藏回退。 */
    public interface SettingsGate {
        /** WRITE_SECURE_SETTINGS 是否已授予。 */
        boolean canWrite();

        /** 读取一个固定 settings key；返回值 null 表示缺失/读取不到，不会被当作验证成功。 */
        String read(String key) throws Exception;

        /** 写入一个固定 settings key；返回底层 putString 的 boolean 结果，异常原样抛出。 */
        boolean write(String key, String value) throws Exception;
    }

    /** 可注入等待器，便于离线测试回读节奏。 */
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    /** 结构化审计输出；服务端序列化后写入 Logger 的 Audit 通道，不记录 token。 */
    public interface AuditSink {
        void record(Map<String, Object> event);
    }

    private static final Sleeper DEFAULT_SLEEPER = new Sleeper() {
        @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
    };

    // ══════════════════════ 对外入口 ══════════════════════

    /** 只读目录。仅接受 GET；query 只允许协议参数 t/client（均不进入审计值）。 */
    public static String handleCatalog(String method, String rawQuery, String client, AuditSink audit) {
        Map<String, Object> event = baseEvent(API_CATALOG, method, client);
        Map<String, Object> response = null;
        try {
            if (!"GET".equals(method)) {
                fail(event, CODE_METHOD_NOT_ALLOWED, "只支持 GET");
            } else {
                Map<String, String> q = parseQuery(rawQuery);
                boolean ok = true;
                for (String k : q.keySet()) {
                    if (!"t".equals(k) && !"client".equals(k)) {
                        fail(event, CODE_INVALID_QUERY, "catalog 不接受业务参数：仅允许 t/client");
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    response = buildCatalog();
                    event.put("success", Boolean.TRUE);
                    event.put("code", Integer.valueOf(CODE_OK));
                }
            }
        } catch (QueryError e) {
            fail(event, e.code, e.getMessage());
        } catch (Throwable t) {
            event.put("success", Boolean.FALSE);
            event.put("code", Integer.valueOf(CODE_INTERNAL));
            event.put("error", "内部错误，未证实成功");
            response = null;
        }
        recordAudit(audit, event);
        return MiniJson.stringify(response != null ? response : event);
    }

    /** 车控执行。仅接受 GET；每次调用都经 recordAudit 产出一条审计事件。 */
    public static String handleControl(String method, String rawQuery, String client,
                                       SettingsGate gate, Sleeper sleeper, AuditSink audit) {
        final String sig = debounceSignature(rawQuery);
        CONTROL_QUEUE_LOCK.lock();
        try {
            long now = System.currentTimeMillis();
            if (sig != null && sig.equals(lastDebounceSig) && lastDebounceJson != null
                    && now >= lastDebounceAt && now - lastDebounceAt < DEBOUNCE_WINDOW_MS) {
                String cached = lastDebounceJson;
                // 保留原响应字段，仅标记本次是防抖命中（未再次写入/未再次回读）。
                if (cached.startsWith("{")) cached = "{\"debounced\":true," + cached.substring(1);
                return cached;
            }
            Map<String, Object> event = baseEvent(API_CONTROL, method, client);
            try {
                executeControl(event, method, rawQuery, gate, sleeper != null ? sleeper : DEFAULT_SLEEPER);
            } catch (Throwable t) {
                event.put("success", Boolean.FALSE);
                event.put("code", Integer.valueOf(CODE_INTERNAL));
                event.put("error", "内部错误，未证实成功");
                event.put("verified", Boolean.FALSE);
            }
            recordAudit(audit, event);
            String json = MiniJson.stringify(event);
            if (Boolean.TRUE.equals(event.get("success"))
                    && Integer.valueOf(CODE_OK).equals(event.get("code"))) {
                lastDebounceSig = sig;
                lastDebounceAt = System.currentTimeMillis();
                lastDebounceJson = json;
            } else if (sig != null && sig.equals(lastDebounceSig)) {
                lastDebounceSig = null;
                lastDebounceJson = null;
            }
            return json;
        } finally {
            CONTROL_QUEUE_LOCK.unlock();
        }
    }

    /** 防抖签名：去掉鉴权/调用方字段 t/client，其余请求项排序，避免参数顺序差异绕过防抖。 */
    private static String debounceSignature(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return null;
        String[] parts = rawQuery.split("&", -1);
        List<String> keep = new ArrayList<>();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            int eq = p.indexOf('=');
            String k = eq >= 0 ? p.substring(0, eq) : p;
            if ("t".equals(k) || "client".equals(k)) continue;
            keep.add(p);
        }
        if (keep.isEmpty()) return null;
        Collections.sort(keep);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keep.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(keep.get(i));
        }
        return sb.toString();
    }

    // ══════════════════════ 执行 ══════════════════════

    private static void executeControl(Map<String, Object> event, String method, String rawQuery,
                                       SettingsGate gate, Sleeper sleeper) {
        if (!"GET".equals(method)) {
            fail(event, CODE_METHOD_NOT_ALLOWED, "只支持 GET");
            return;
        }
        Map<String, String> q;
        try {
            q = parseQuery(rawQuery);
        } catch (QueryError e) {
            fail(event, e.code, e.getMessage());
            return;
        }
        String cmd = q.get("cmd");
        if (cmd == null) {
            fail(event, CODE_INVALID_QUERY, "缺少 cmd 参数");
            return;
        }
        event.put("command", cmd);
        CarCommands.CommandDef def = CarCommands.find(cmd);
        if (def == null) {
            fail(event, CODE_UNKNOWN_COMMAND, "未知命令：仅允许固定目录内已登记的命令");
            return;
        }
        event.put("title", def.title);
        event.put("risk", def.risk);
        if (!def.enabled) {
            fail(event, CODE_COMMAND_NOT_OPEN, "命令未开放：" + def.disabledReason);
            return;
        }

        // 参数：仅允许该命令声明的参数；缺失、未知、类型/范围/枚举非法都拒绝，不裁剪、不写入。
        Map<String, Object> validated = new LinkedHashMap<>();
        try {
            for (String k : q.keySet()) {
                if ("t".equals(k) || "client".equals(k) || "cmd".equals(k)) continue;
                if (def.param(k) == null) {
                    throw new QueryError(CODE_INVALID_ARGUMENT, "包含该命令未声明的参数：" + k);
                }
            }
            for (CarCommands.ParamSpec p : def.params) {
                String raw = q.get(p.name);
                if (raw == null) {
                    throw new QueryError(CODE_INVALID_ARGUMENT, "缺少必需参数：" + p.name);
                }
                if ("enum".equals(p.type)) {
                    if (!Arrays.asList(p.values).contains(raw)) {
                        throw new QueryError(CODE_INVALID_ARGUMENT, "参数 " + p.name + " 不在允许值内");
                    }
                    validated.put(p.name, raw);
                } else {
                    int v = parseCanonicalInt(raw);
                    if (v < p.min || v > p.max) {
                        throw new QueryError(CODE_INVALID_ARGUMENT,
                                "参数 " + p.name + " 超出范围 [" + p.min + "," + p.max + "]（不裁剪）");
                    }
                    validated.put(p.name, Integer.valueOf(v));
                }
            }
        } catch (QueryError e) {
            event.put("params", validated);
            fail(event, e.code, e.getMessage());
            return;
        }

        String targetKey;
        String expected;
        switch (def.id) {
            case CarCommands.AC_POWER:
                targetKey = CarCommands.K_AIR_SWITCH;
                expected = "on".equals(validated.get("state")) ? "1" : "0";
                break;
            case CarCommands.AC_FAN:
                targetKey = CarCommands.K_AIR_WIND;
                expected = String.valueOf(((Integer) validated.get("speed")).intValue());
                break;
            case CarCommands.AC_TEMPERATURE:
                targetKey = "driver".equals(validated.get("zone"))
                        ? CarCommands.K_TEMP_DRIVER : CarCommands.K_TEMP_PASSENGER;
                expected = String.valueOf(((Integer) validated.get("celsius")).intValue() * 2);
                break;
            case CarCommands.AC_CIRCULATION:
                targetKey = CarCommands.K_AIR_INNER;
                expected = "in".equals(validated.get("mode")) ? "1" : "0";
                break;
            default:
                throw new IllegalStateException("enabled command without encoder: " + def.id);
        }

        event.put("params", validated);
        event.put("targetKey", targetKey);
        event.put("expected", expected);

        boolean canWrite;
        try {
            canWrite = gate != null && gate.canWrite();
        } catch (Throwable t) {
            canWrite = false;
        }
        if (!canWrite) {
            fail(event, CODE_PERMISSION_DENIED, "权限不足：未授予 WRITE_SECURE_SETTINGS，未尝试写入");
            return;
        }

        event.put("writeAttempted", Boolean.TRUE);
        boolean writeOk;
        try {
            writeOk = gate.write(targetKey, expected);
        } catch (Throwable t) {
            event.put("writeOk", Boolean.FALSE);
            event.put("writeError", errorType(t));
            if (t instanceof SecurityException) {
                fail(event, CODE_PERMISSION_DENIED, "权限被拒绝：写入抛出 SecurityException，未证实成功");
            } else {
                fail(event, CODE_WRITE_FAILED, "写入异常：未证实成功，不回退其他通道");
            }
            return;
        }
        event.put("writeOk", Boolean.valueOf(writeOk));
        if (!writeOk) {
            fail(event, CODE_WRITE_FAILED, "写入返回失败：未回读、未证实成功，不回退其他通道");
            return;
        }

        // 写入仅一次；回读最多 3 次，严格相等，绝不裁剪或猜测。
        int attempts = 0;
        long waitedMs = 0L;
        String lastReadback = null;
        String lastReadError = null;
        for (int i = 0; i < READBACK_DELAYS_MS.length; i++) {
            long delay = READBACK_DELAYS_MS[i];
            if (delay > 0) {
                try {
                    sleeper.sleep(delay);
                    waitedMs += delay;
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    event.put("readback", lastReadback);
                    event.put("readbackAttempts", Integer.valueOf(attempts));
                    event.put("waitedMs", Long.valueOf(waitedMs));
                    if (lastReadError != null) event.put("readbackError", lastReadError);
                    fail(event, CODE_INTERRUPTED, "回读等待被中断：未证实成功，已恢复中断标志");
                    return;
                }
            }
            attempts++;
            lastReadback = null;
            lastReadError = null;
            try {
                lastReadback = gate.read(targetKey);
            } catch (Throwable t) {
                if (t instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    event.put("readback", null);
                    event.put("readbackAttempts", Integer.valueOf(attempts));
                    event.put("waitedMs", Long.valueOf(waitedMs));
                    event.put("readbackError", errorType(t));
                    fail(event, CODE_INTERRUPTED, "回读被中断：未证实成功，已恢复中断标志");
                    return;
                }
                lastReadError = errorType(t);
            }
            if (lastReadError == null && expected.equals(lastReadback)) {
                event.put("readback", lastReadback);
                event.put("readbackAttempts", Integer.valueOf(attempts));
                event.put("waitedMs", Long.valueOf(waitedMs));
                event.remove("readbackError");
                event.put("verified", Boolean.TRUE);
                event.put("success", Boolean.TRUE);
                event.put("code", Integer.valueOf(CODE_OK));
                event.remove("error");
                return;
            }
        }
        event.put("readback", lastReadback);
        event.put("readbackAttempts", Integer.valueOf(attempts));
        event.put("waitedMs", Long.valueOf(waitedMs));
        if (lastReadError != null) event.put("readbackError", lastReadError);
        fail(event, CODE_VERIFY_FAILED, "回读未证实：写入后最多 3 次回读均未与期望值严格相等");
    }

    // ══════════════════════ 严格解析 ══════════════════════

    private static final class QueryError extends Exception {
        final int code;

        QueryError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /**
     * rawQuery 是不含 '?' 的原始 query 字符串（null/空串 = 无参数）。
     * 不做 URL 解码；任何空段、缺少 '='、多余 '='、非法字符、超长、重复 key 都拒绝。
     */
    private static Map<String, String> parseQuery(String rawQuery) throws QueryError {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return out;
        if (rawQuery.length() > MAX_QUERY_LENGTH) {
            throw new QueryError(CODE_INVALID_QUERY, "query 过长");
        }
        int start = 0;
        while (start <= rawQuery.length()) {
            int amp = rawQuery.indexOf('&', start);
            String seg = amp < 0 ? rawQuery.substring(start) : rawQuery.substring(start, amp);
            if (seg.isEmpty()) throw new QueryError(CODE_INVALID_QUERY, "query 含空段");
            int eq = seg.indexOf('=');
            if (eq <= 0 || eq == seg.length() - 1 || seg.indexOf('=', eq + 1) >= 0) {
                throw new QueryError(CODE_INVALID_QUERY, "query 项必须为 k=v 且值非空");
            }
            String k = seg.substring(0, eq);
            String v = seg.substring(eq + 1);
            checkKey(k);
            checkValue(k, v);
            if (out.containsKey(k)) throw new QueryError(CODE_INVALID_QUERY, "query 参数重复：" + k);
            out.put(k, v);
            if (amp < 0) break;
            start = amp + 1;
        }
        return out;
    }

    private static void checkKey(String k) throws QueryError {
        if (k.length() < 1 || k.length() > 32) throw new QueryError(CODE_INVALID_QUERY, "参数名长度非法");
        char c0 = k.charAt(0);
        if (c0 < 'a' || c0 > 'z') throw new QueryError(CODE_INVALID_QUERY, "参数名含非法字符");
        for (int i = 1; i < k.length(); i++) {
            char c = k.charAt(i);
            boolean lower = c >= 'a' && c <= 'z';
            boolean digit = c >= '0' && c <= '9';
            if (!lower && !digit && c != '_') throw new QueryError(CODE_INVALID_QUERY, "参数名含非法字符");
        }
    }

    private static void checkValue(String k, String v) throws QueryError {
        if ("t".equals(k)) {
            if (v.length() > 128) throw new QueryError(CODE_INVALID_QUERY, "token 格式非法");
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if (!hex) throw new QueryError(CODE_INVALID_QUERY, "token 格式非法");
            }
            return;
        }
        if ("client".equals(k)) {
            if (v.length() > 64) throw new QueryError(CODE_INVALID_QUERY, "client 过长");
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
                if (!letter && c != '_' && c != '.' && c != ':' && c != '@' && c != '-') {
                    throw new QueryError(CODE_INVALID_QUERY, "client 含非法字符");
                }
            }
            return;
        }
        if ("cmd".equals(k)) {
            if (v.length() > 48) throw new QueryError(CODE_INVALID_QUERY, "cmd 过长");
            char c0 = v.charAt(0);
            if (c0 < 'a' || c0 > 'z') throw new QueryError(CODE_INVALID_QUERY, "cmd 格式非法");
            for (int i = 1; i < v.length(); i++) {
                char c = v.charAt(i);
                boolean lower = c >= 'a' && c <= 'z';
                boolean digit = c >= '0' && c <= '9';
                if (!lower && !digit && c != '.') throw new QueryError(CODE_INVALID_QUERY, "cmd 格式非法");
            }
            return;
        }
        // 业务参数与未知参数一律只接受小写字母/数字，拒绝 URL 编码、符号、空白与 Unicode。
        if (v.length() > 32) throw new QueryError(CODE_INVALID_QUERY, "参数值过长");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            boolean lower = c >= 'a' && c <= 'z';
            boolean digit = c >= '0' && c <= '9';
            if (!lower && !digit) throw new QueryError(CODE_INVALID_QUERY, "参数值含非法字符");
        }
    }

    /** 严格十进制整数：仅数字、无前导零（"0" 除外）、不溢出 int。 */
    private static int parseCanonicalInt(String s) throws QueryError {
        if (s.isEmpty()) throw new QueryError(CODE_INVALID_ARGUMENT, "参数值不能为空");
        if (s.length() > 1 && s.charAt(0) == '0') {
            throw new QueryError(CODE_INVALID_ARGUMENT, "整数不接受前导零");
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') throw new QueryError(CODE_INVALID_ARGUMENT, "参数值必须为十进制整数");
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new QueryError(CODE_INVALID_ARGUMENT, "整数超出可处理范围");
        }
    }

    // ══════════════════════ 目录与公共 ══════════════════════

    private static Map<String, Object> buildCatalog() {
        List<Map<String, Object>> cmds = new ArrayList<>();
        int enabled = 0;
        for (CarCommands.CommandDef d : CarCommands.all()) {
            cmds.add(d.toJson());
            if (d.enabled) enabled++;
        }
        Map<String, Object> levels = new LinkedHashMap<>();
        levels.put(CarCommands.RISK_COMFORT, "低风险座舱舒适项：enabled=true，可写单个固定 settings key 并回读验证");
        levels.put(CarCommands.RISK_RESTRICTED, "安全/视野/热管理相关：仅登记 enabled=false，调用返回 code 1203 且不读写");

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("success", Boolean.TRUE);
        root.put("code", Integer.valueOf(CODE_OK));
        root.put("channel", CHANNEL);
        root.put("calibration", CarCommands.CALIBRATION_LEGACY);
        root.put("calibrationNote", CALIBRATION_NOTE);
        root.put("riskLevels", levels);
        root.put("total", Integer.valueOf(cmds.size()));
        root.put("enabledCount", Integer.valueOf(enabled));
        root.put("commands", cmds);
        return root;
    }

    private static Map<String, Object> baseEvent(String api, String method, String client) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("success", Boolean.FALSE);
        e.put("code", Integer.valueOf(CODE_INTERNAL));
        e.put("api", api);
        e.put("method", method == null ? "" : method);
        e.put("client", auditClient(client));
        e.put("command", null);
        e.put("title", null);
        e.put("risk", null);
        e.put("params", new LinkedHashMap<String, Object>());
        e.put("channel", CHANNEL);
        e.put("calibration", CarCommands.CALIBRATION_LEGACY);
        e.put("writeAttempted", Boolean.FALSE);
        e.put("writeOk", Boolean.FALSE);
        e.put("expected", null);
        e.put("readback", null);
        e.put("verified", Boolean.FALSE);
        e.put("readbackAttempts", Integer.valueOf(0));
        e.put("waitedMs", Long.valueOf(0L));
        return e;
    }

    private static void fail(Map<String, Object> event, int code, String error) {
        event.put("success", Boolean.FALSE);
        event.put("code", Integer.valueOf(code));
        event.put("error", error);
    }

    private static void recordAudit(AuditSink audit, Map<String, Object> event) {
        if (audit == null) return;
        try {
            audit.record(Collections.unmodifiableMap(new LinkedHashMap<String, Object>(event)));
        } catch (Throwable ignored) {
            // 审计输出故障不得改变业务结果；正常由服务端 Logger 落盘。
        }
    }

    /** 审计用 client 标签：仅保留安全字符，超长截断，空则 unknown；绝不读取 token。 */
    private static String auditClient(String client) {
        if (client == null || client.isEmpty()) return "unknown";
        StringBuilder b = new StringBuilder();
        int max = Math.min(client.length(), 64);
        for (int i = 0; i < max; i++) {
            char c = client.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == ':' || c == '@' || c == '-';
            b.append(ok ? c : '_');
        }
        return b.toString();
    }

    private static String errorType(Throwable t) {
        String n = t.getClass().getSimpleName();
        return n == null || n.isEmpty() ? "Exception" : n;
    }
}
