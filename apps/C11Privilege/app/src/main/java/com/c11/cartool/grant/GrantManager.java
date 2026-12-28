package com.c11.cartool.grant;

import com.c11.cartool.link.MiniJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * /api/grant 核心：ADB shell 执行 + 回读校验（纯 Java，无 Android 依赖，可离线单测）。
 *
 * <h3>为什么重写</h3>
 * <ul>
 *   <li>旧实现 {@code Sh.run(cmd, ..., true)} 名为强制 ADB，实际 {@code runDirect} 在 ADB 未连接时
 *       会静默回退到应用自身 uid 的本地 shell，却仍回报 {@code channel:"adb-forced"}；</li>
 *   <li>旧实现只看命令退出码 {@code exit==0} 判成功，不检查权限是否真的生效；tananaev ADB 通道的
 *       {@code shell:} 协议没有退出码（恒为 0），更容易假阳性；</li>
 *   <li>旧的 Tananaev 通道连接成功后，/api/grant 也完全不会使用它。</li>
 * </ul>
 *
 * <h3>新口径</h3>
 * <ol>
 *   <li><b>只认真实已连接的 ADB shell（uid 2000）</b>：由 {@code Shell} 适配器提供；没有连接就返回
 *       {@code success:false, code:1104}，不执行任何授权、不回退本地 shell；</li>
 *   <li><b>每项授权后回读校验</b>：{@code ok = verified}：
 *       <ul>
 *         <li>nl：{@code settings get secure enabled_notification_listeners} 中包含该组件；</li>
 *         <li>overlay：{@code appops get pkg SYSTEM_ALERT_WINDOW} 模式为 {@code allow}；</li>
 *         <li>secure：{@code dumpsys package pkg} 中 WRITE_SECURE_SETTINGS 为 {@code granted=true}。</li>
 *       </ul>
 *       退出码只作诊断字段返回，不再单独作为成功依据；</li>
 *   <li><b>如实报告通道</b>：{@code channel} 为实际执行命令的通道（adb / adb-tn），未连接为 none。</li>
 * </ol>
 *
 * <p>注意：本类不负责建立 ADB 连接、不设置 wifiadb、不申请 adb_keys 授权；没有车机实测前不得宣称
 * “静默授权已端到端可用”。</p>
 */
public final class GrantManager {

    private GrantManager() { }

    /** 省略 what 时的默认项。 */
    public static final String DEFAULT_WHAT = "nl,overlay,secure";
    public static final String PERM_SECURE = "android.permission.WRITE_SECURE_SETTINGS";
    public static final String OP_OVERLAY = "SYSTEM_ALERT_WINDOW";
    static final String BIND_NL = "android.service.notification.NotificationListenerService";
    static final String PERM_BIND_NL = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE";

    /** 单条只读探测/回读命令超时上限（毫秒）。 */
    public static final long PROBE_TIMEOUT_MS = 8000L;
    /** 单条写入类命令超时上限（毫秒）。 */
    public static final long WRITE_TIMEOUT_MS = 12000L;

    /** 一次 ADB shell 命令的结果（不绑定 Android 类型，便于离线单测）。 */
    public static final class Outcome {
        public final int exit;
        public final String out;
        public final String err;
        public final String channel;
        /** 通道是否确认流正常结束；仅有部分输出/超时/读异常时为 false，回读不得据此判定已生效。 */
        public final boolean complete;

        public Outcome(int exit, String out, String err, String channel) {
            this(exit, out, err, channel, true);
        }

        public Outcome(int exit, String out, String err, String channel, boolean complete) {
            this.exit = exit;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.channel = channel == null ? "" : channel;
            this.complete = complete;
        }
    }

    /** 已连接的 ADB shell 执行器；实现方必须保证不会回退到应用自身 uid 的本地 shell。 */
    public interface Shell {
        Outcome exec(String command, long timeoutMs);
    }

    /**
     * 处理一次授权请求。
     *
     * @param shell 已连接的 ADB shell；null 表示 ADB 通道不可用
     * @param pkg   目标应用包名
     * @param what  逗号分隔的 nl / overlay / secure；null 或空白 = 全部
     * @return JSON 字符串（成功处理请求 success=true，逐项看 ok/verified/okCount；参数或通道问题 success=false）
     */
    public static String handle(Shell shell, String pkg, String what) {
        String p = pkg == null ? "" : pkg.trim();
        if (p.isEmpty()) return error("缺少 pkg 参数", 1101);
        if (!isValidPkg(p)) return error("pkg 非法", 1102);

        List<String> caps;
        try {
            caps = capabilities(what);
        } catch (IllegalArgumentException e) {
            return error(e.getMessage(), 1103);
        }

        if (shell == null) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("success", Boolean.FALSE);
            root.put("error", "ADB 通道不可用：未连接 ADB，未执行任何授权（不回退应用自身 shell）。"
                    + "请先连接 ADB（如 /api/adb-tn?op=connect 并获授权）后重试");
            root.put("code", 1104);
            root.put("channel", "none");
            root.put("okCount", 0);
            root.put("total", caps.size());
            return MiniJson.stringify(root);
        }

        List<Map<String, Object>> results = new ArrayList<>();
        int okCount = 0;
        String channel = "";
        for (String cap : caps) {
            Map<String, Object> item;
            if ("nl".equals(cap)) item = doNl(shell, p);
            else if ("overlay".equals(cap)) item = doOverlay(shell, p);
            else item = doSecure(shell, p);
            Object c = item.get("channel");
            if (c instanceof String && !((String) c).isEmpty()) channel = (String) c;
            if (Boolean.TRUE.equals(item.get("ok"))) okCount++;
            results.add(item);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("success", Boolean.TRUE);
        root.put("pkg", p);
        root.put("okCount", okCount);
        root.put("total", caps.size());
        root.put("allVerified", okCount == caps.size() && !caps.isEmpty());
        root.put("results", results);
        root.put("channel", channel.isEmpty() ? "unknown" : channel);
        return MiniJson.stringify(root);
    }

    // ══════════════════ 各项：执行 + 回读 ══════════════════

    private static Map<String, Object> doNl(Shell shell, String pkg) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("what", "nl");
        String channel = "";

        Outcome probe = run(shell, "dumpsys package " + pkg, PROBE_TIMEOUT_MS);
        channel = pick(channel, probe.channel);
        String comp = probe.exit == 0 && probe.complete ? findListenerComponent(pkg, probe.out) : null;
        if (comp == null) {
            item.put("ok", Boolean.FALSE);
            item.put("verified", Boolean.FALSE);
            item.put("exit", probe.exit);
            item.put("err", join("未找到 NotificationListenerService 组件（应用需声明 BIND_NOTIFICATION_LISTENER_SERVICE 服务）",
                    probe.err));
            item.put("channel", channel);
            return item;
        }
        item.put("comp", comp);

        Outcome r = run(shell, "cmd notification allow_listener " + comp, WRITE_TIMEOUT_MS);
        channel = pick(channel, r.channel);
        Outcome v = run(shell, "settings get secure enabled_notification_listeners", PROBE_TIMEOUT_MS);
        channel = pick(channel, v.channel);
        // 只有回读流完整结束才认可；命令退出码仍仅作诊断（如 pm grant 可能非零但权限确已授予）。
        boolean complete = v.complete;
        boolean verified = complete && isListenerEnabled(v.out, comp);

        item.put("ok", verified);
        item.put("verified", verified);
        item.put("exit", r.exit);
        item.put("out", r.out);
        item.put("err", join(join(r.err, v.err), complete ? "" : "回读不完整，未证实授权生效"));
        item.put("readback", v.out);
        item.put("readbackComplete", complete);
        item.put("channel", channel);
        return item;
    }

    private static Map<String, Object> doOverlay(Shell shell, String pkg) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("what", "overlay");
        String channel = "";

        Outcome r = run(shell, "appops set " + pkg + " " + OP_OVERLAY + " allow", WRITE_TIMEOUT_MS);
        channel = pick(channel, r.channel);
        Outcome v = run(shell, "appops get " + pkg + " " + OP_OVERLAY, PROBE_TIMEOUT_MS);
        channel = pick(channel, v.channel);
        String mode = parseOverlayMode(v.out);
        boolean complete = v.complete;
        boolean verified = complete && "allow".equals(mode);

        item.put("ok", verified);
        item.put("verified", verified);
        item.put("mode", mode);
        item.put("exit", r.exit);
        item.put("out", r.out);
        item.put("err", join(join(r.err, v.err), complete ? "" : "回读不完整，未证实授权生效"));
        item.put("readback", v.out);
        item.put("readbackComplete", complete);
        item.put("channel", channel);
        return item;
    }

    private static Map<String, Object> doSecure(Shell shell, String pkg) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("what", "secure");
        String channel = "";

        Outcome r = run(shell, "pm grant " + pkg + " " + PERM_SECURE, WRITE_TIMEOUT_MS);
        channel = pick(channel, r.channel);
        Outcome v = run(shell, "dumpsys package " + pkg, PROBE_TIMEOUT_MS);
        channel = pick(channel, v.channel);
        Boolean granted = parseSecureGranted(v.out);
        boolean complete = v.complete;
        boolean verified = complete && Boolean.TRUE.equals(granted);

        item.put("ok", verified);
        item.put("verified", verified);
        item.put("granted", granted);
        item.put("exit", r.exit);
        item.put("out", r.out);
        item.put("err", join(join(r.err, v.err), complete ? "" : "回读不完整，未证实授权生效"));
        item.put("readbackComplete", complete);
        item.put("channel", channel);
        return item;
    }

    private static Outcome run(Shell shell, String cmd, long timeoutMs) {
        try {
            Outcome o = shell.exec(cmd, timeoutMs);
            return o != null ? o : new Outcome(-1, "", "shell 返回 null", "", false);
        } catch (Throwable t) {
            return new Outcome(-1, "", "shell 异常: " + t, "", false);
        }
    }

    private static String pick(String current, String next) {
        return (next != null && !next.isEmpty()) ? next : current;
    }

    private static String join(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.isEmpty()) return y;
        if (y.isEmpty() || x.contains(y)) return x;
        return x + " | " + y;
    }

    private static String error(String msg, int code) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("success", Boolean.FALSE);
        root.put("error", msg);
        root.put("code", code);
        return MiniJson.stringify(root);
    }

    // ══════════════════ 纯解析/校验函数（可单测） ══════════════════

    /** 包名：沿用旧字符集 [A-Za-z0-9_.]+，但拒绝空段/首尾点，防命令注入。 */
    static boolean isValidPkg(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255) return false;
        if (!pkg.matches("[A-Za-z0-9_.]+")) return false;
        if (pkg.startsWith(".") || pkg.endsWith(".") || pkg.contains("..")) return false;
        return true;
    }

    /**
     * 解析 what：null/空白 = 默认三项；否则按逗号拆分、去空白、去重；未知项直接报错（不静默忽略）。
     */
    public static List<String> capabilities(String what) {
        String raw = (what == null || what.trim().isEmpty()) ? DEFAULT_WHAT : what;
        Set<String> out = new LinkedHashSet<>();
        for (String tok : raw.split(",")) {
            String t = tok.trim();
            if (t.isEmpty()) continue;
            if (!"nl".equals(t) && !"overlay".equals(t) && !"secure".equals(t)) {
                throw new IllegalArgumentException("what 含未知项: " + t + "（仅支持 nl,overlay,secure）");
            }
            out.add(t);
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("what 为空或仅含未知项（仅支持 nl,overlay,secure）");
        }
        return new ArrayList<>(out);
    }

    /**
     * 从 {@code dumpsys package <pkg>} 输出中找该包的 NotificationListenerService 组件，
     * 返回规范形式 {@code pkg/pkg.Class}（如 com.c11.media/com.c11.media.NLService）。
     *
     * <p>实测 Android 9 车机格式：</p>
     * <pre>
     * Service Resolver Table:
     *   Non-Data Actions:
     *       android.service.notification.NotificationListenerService:
     *         33e1e3a com.c11.media/.NLService filter 1c9f394 permission android.permission.BIND_NOTIFICATION_LISTENER_SERVICE
     *           Action: "android.service.notification.NotificationListenerService"
     * </pre>
     * 另有回退分支兼容“权限名在邻近行/下一行 Action 才出现”的变体。
     */
    public static String findListenerComponent(String pkg, String packageDump) {
        if (!isValidPkg(pkg) || packageDump == null || packageDump.isEmpty()) return null;
        String[] lines = packageDump.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (!line.contains(PERM_BIND_NL)) continue;
            int at = line.indexOf(pkg + "/");
            if (at < 0) continue;
            int end = at;
            while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
            String comp = normalizeComp(pkg, line.substring(at, end));
            if (comp != null) return comp;
        }
        String cur = null;
        for (String raw : lines) {
            String line = raw.trim();
            int at = line.indexOf(pkg + "/");
            if (at >= 0) {
                int end = at;
                while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
                String comp = normalizeComp(pkg, line.substring(at, end));
                if (comp != null) {
                    cur = comp;
                    continue;
                }
            }
            if (cur != null && line.startsWith("Action:") && line.contains(BIND_NL)) return cur;
        }
        return null;
    }

    /** com.pkg/.Svc -> com.pkg/com.pkg.Svc；只接受 pkg 自己命名空间内、字符安全的组件名。 */
    public static String normalizeComp(String pkg, String comp) {
        if (pkg == null || comp == null) return null;
        String s = comp.trim();
        while (s.endsWith("}") || s.endsWith(",") || s.endsWith(";")) s = s.substring(0, s.length() - 1).trim();
        int slash = s.indexOf('/');
        if (slash <= 0 || slash != s.lastIndexOf('/')) return null;
        String p = s.substring(0, slash);
        String c = s.substring(slash + 1);
        if (!isValidPkg(p) || !p.equals(pkg)) return null;
        if (c.startsWith(".")) c = p + c;
        if (!c.startsWith(p + ".")) return null;
        if (!c.matches("[A-Za-z0-9_.$]+") || c.contains("..") || c.endsWith(".")) return null;
        return p + "/" + c;
    }

    /**
     * 判断 {@code settings get secure enabled_notification_listeners} 的输出（冒号分隔）是否包含目标组件。
     * 条目可写成 pkg/pkg.Class 或 pkg/.Class，统一规范化后精确比较（避免前缀误判）。
     */
    public static boolean isListenerEnabled(String settingsOut, String comp) {
        if (settingsOut == null || comp == null) return false;
        String s = settingsOut.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return false;
        int slash = comp.indexOf('/');
        if (slash <= 0) return false;
        String pkg = comp.substring(0, slash);
        for (String raw : s.split(":")) {
            String e = raw.trim();
            if (e.isEmpty()) continue;
            String norm = normalizeComp(pkg, e);
            if (norm != null && norm.equals(comp)) return true;
        }
        return false;
    }

    /**
     * 解析 {@code appops get <pkg> SYSTEM_ALERT_WINDOW} 的当前模式：
     * 实测格式 {@code SYSTEM_ALERT_WINDOW: allow; time=+5d...} → "allow"；无该行/空 → null。
     */
    public static String parseOverlayMode(String appopsOut) {
        if (appopsOut == null) return null;
        for (String raw : appopsOut.split("\\r?\\n")) {
            String line = raw.trim();
            int at = line.indexOf(OP_OVERLAY + ":");
            if (at < 0) continue;
            String rest = line.substring(at + OP_OVERLAY.length() + 1).trim();
            int semi = rest.indexOf(';');
            if (semi >= 0) rest = rest.substring(0, semi).trim();
            if (rest.isEmpty()) continue;
            String[] parts = rest.split("\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) continue;
            return parts[0].toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /**
     * 从 {@code dumpsys package <pkg>} 判断 WRITE_SECURE_SETTINGS 是否已授予：
     * 读到 {@code android.permission.WRITE_SECURE_SETTINGS: granted=true} → TRUE；
     * 只有 granted=false → FALSE；只有 requested permissions 裸行/读不到 granted 行 → null（未证实）。
     */
    public static Boolean parseSecureGranted(String packageDump) {
        if (packageDump == null) return null;
        Boolean result = null;
        for (String raw : packageDump.split("\\r?\\n")) {
            String line = raw.trim();
            int at = line.indexOf(PERM_SECURE);
            if (at < 0) continue;
            String rest = line.substring(at + PERM_SECURE.length()).trim();
            if (!rest.startsWith(":")) continue;
            rest = rest.substring(1).trim();
            if (rest.startsWith("granted=true")) return Boolean.TRUE;
            if (rest.startsWith("granted=false")) result = Boolean.FALSE;
        }
        return result;
    }
}