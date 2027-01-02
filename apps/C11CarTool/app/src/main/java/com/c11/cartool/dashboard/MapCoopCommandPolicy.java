package com.c11.cartool.dashboard;

import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A15 双屏地图协作的固定命令/响应判定策略（纯 Java，2027-01-02）。
 *
 * <p>本类不执行命令、不发 HTTP、不发送 SOME/IP，只提供：</p>
 * <ul>
 *   <li>唯一允许的三条命令：两条原厂高德双屏 am start、一条只读 dumpsys activities 过滤；</li>
 *   <li>把这些命令编码为底座 {@code /api/exec} 路径（仅精确白名单命令、超时范围受限）；</li>
 *   <li>严格解析 {@code /api/exec} JSON（success/ok/exit/incomplete/timeout 全部满足才算受理）；</li>
 *   <li>am start 输出错误行识别、dumpsys 分 Display 段的 Main@0 + Second@2 双条件判定；</li>
 *   <li>A15 专用 mediation_pub 身份（36935）SOME/IP 路径，区分于 CarTool 旧 1004 的 iqiyi_pub(36913)。</li>
 * </ul>
 *
 * <p>底座 {@code /api/exec} 本身不做命令白名单；若未来接入运行时，调用方必须只传入本类产出的固定命令，
 * 并保持默认关闭、驻车、用户明确许可。当前没有任何调用方。</p>
 */
final class MapCoopCommandPolicy {
    static final String OEM_PACKAGE = "com.leapmotor.autonavi";
    static final String OEM_MAIN_ACTIVITY = "com.leapmotor.autonavi.activity.MainActivity";
    static final String OEM_SECOND_ACTIVITY =
            "com.leapmotor.autonavi.activity.LeapmotorStartSecondActivity";
    static final String MAIN_MARKER = "activity.MainActivity";
    /** 原厂 SecondActivity 的真实 ActivityRecord 类名锚点；同包 DashboardActivity 卡片不算。 */
    static final String SECOND_MARKER = "ui.second.activity.SecondActivity";
    static final int MAIN_DISPLAY = 0;
    static final int SECOND_DISPLAY = 2;

    static final String CMD_AM_MAIN =
            "am start --display 0 -n " + OEM_PACKAGE + "/" + OEM_MAIN_ACTIVITY;
    static final String CMD_AM_SECOND =
            "am start --display 2 -n " + OEM_PACKAGE + "/" + OEM_SECOND_ACTIVITY;
    static final String CMD_DUMPSYS =
            "dumpsys activity activities | grep -E 'Display #[0-9]+|com\\.leapmotor\\.autonavi'";

    static final String EXEC_ENDPOINT = "/api/exec";
    static final int DEFAULT_TIMEOUT_MS = 15000;
    static final int MIN_TIMEOUT_MS = 1000;
    static final int MAX_TIMEOUT_MS = 30000;

    private static final Pattern DISPLAY_HEADER = Pattern.compile("Display #(\\d+)");

    private MapCoopCommandPolicy() { }

    /** 按进场顺序返回固定双屏命令副本：MainActivity@display0、LeapmotorStartSecondActivity@display2。 */
    static String[] amStartCommands() {
        return new String[]{CMD_AM_MAIN, CMD_AM_SECOND};
    }

    static String dumpsysCommand() { return CMD_DUMPSYS; }

    /** 仅精确等于三条固定命令之一才放行；不裁剪空白、不接受附加参数/管道/分号。 */
    static boolean isAllowedExecCommand(String command) {
        return CMD_AM_MAIN.equals(command) || CMD_AM_SECOND.equals(command) || CMD_DUMPSYS.equals(command);
    }

    /**
     * 构造底座 /api/exec 路径（不含 token；由 BaseClient 统一追加）。非白名单命令、超时越界返回 null。
     * 这里只编码字符串，不调用 BaseClient.getApi。
     */
    static String execApiPath(String command, int timeoutMs) {
        if (!isAllowedExecCommand(command) || timeoutMs < MIN_TIMEOUT_MS || timeoutMs > MAX_TIMEOUT_MS) return null;
        try {
            return EXEC_ENDPOINT + "?cmd=" + URLEncoder.encode(command, "UTF-8") + "&timeout=" + timeoutMs;
        } catch (UnsupportedEncodingException e) {
            return null;
        }
    }

    static String execApiPath(String command) { return execApiPath(command, DEFAULT_TIMEOUT_MS); }

    /** /api/exec 响应解析结果；accepted 需要所有成功标志同时成立，缺字段按失败处理。 */
    static final class ExecOutcome {
        final boolean accepted;
        final int exit;
        final String channel;
        final String out;
        final String reason;

        ExecOutcome(boolean accepted, int exit, String channel, String out, String reason) {
            this.accepted = accepted;
            this.exit = exit;
            this.channel = channel == null ? "" : channel;
            this.out = out == null ? "" : out;
            this.reason = reason;
        }
    }

    /**
     * 严格解析 /api/exec 响应。只有 success=true、ok=true、exit=0、incomplete=false、timeout=false
     * 同时成立才 accepted=true；其余返回 accepted=false 与机器可读 reason。
     */
    static ExecOutcome parseExecResponse(String body) {
        if (body == null || body.trim().isEmpty()) return new ExecOutcome(false, -1, "", "", "EMPTY_RESPONSE");
        final JSONObject o;
        try {
            o = new JSONObject(body);
        } catch (Throwable t) {
            return new ExecOutcome(false, -1, "", "", "BAD_JSON");
        }
        String channel = o.optString("channel", "");
        String out = o.optString("out", "");
        int exit = o.optInt("exit", -1);
        boolean success = o.optBoolean("success", false);
        boolean ok = o.optBoolean("ok", false);
        // 缺字段时按不安全默认失败：incomplete 默认 true、timeout 默认 true。
        boolean incomplete = o.optBoolean("incomplete", true);
        boolean timeout = o.optBoolean("timeout", true);
        String reason;
        if (!success) reason = "SUCCESS_FALSE";
        else if (!ok) reason = "OK_FALSE";
        else if (exit != 0) reason = "NONZERO_EXIT";
        else if (incomplete) reason = "INCOMPLETE";
        else if (timeout) reason = "TIMEOUT";
        else reason = "OK";
        boolean accepted = "OK".equals(reason);
        return new ExecOutcome(accepted, exit, channel, out, reason);
    }

    static boolean execAccepted(String body) { return parseExecResponse(body).accepted; }

    static String execOutput(String body) {
        ExecOutcome o = parseExecResponse(body);
        return o.accepted ? o.out : null;
    }

    /**
     * am start 输出错误行识别：am 失败时退出码未必非零，含 Error/Exception/Permission Denial/does not exist 即失败。
     * 正常输出返回 null；空/null 输出按 NO_OUTPUT 失败（不能把无输出当成功）。
     */
    static String amStartError(String output) {
        if (output == null || output.trim().isEmpty()) return "NO_OUTPUT";
        String[] lines = output.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.startsWith("Error") || line.contains("Exception")
                    || line.contains("Permission Denial") || line.contains("does not exist")) {
                return line;
            }
        }
        return null;
    }

    /** 仅当 /api/exec 被严格受理且 am start 输出无错误行时返回 true。 */
    static boolean amStartAcceptedFromExec(String body) {
        ExecOutcome o = parseExecResponse(body);
        return o.accepted && amStartError(o.out) == null;
    }

    /** dumpsys activities 分段解析：目标 Display #N 段内是否出现指定 Activity marker。 */
    static boolean dumpsysShowsMarker(String output, String marker, int displayId) {
        if (output == null || marker == null || marker.length() < 6 || displayId < 0) return false;
        int current = -1;
        for (String raw : output.split("\\r?\\n")) {
            String line = raw == null ? "" : raw.trim();
            Matcher m = DISPLAY_HEADER.matcher(line);
            if (m.find()) {
                try { current = Integer.parseInt(m.group(1)); } catch (Throwable ignored) { current = -1; }
            }
            if (current == displayId && line.contains(marker)) return true;
        }
        return false;
    }

    /**
     * 双屏验证：display2 段必须含 ui.second.activity.SecondActivity（不是 DashboardActivity 卡片），
     * 且 display0 段含 activity.MainActivity；任一不满足返回 false。
     */
    static boolean directVerified(String dumpsysOutput) {
        return dumpsysShowsMarker(dumpsysOutput, SECOND_MARKER, SECOND_DISPLAY)
                && dumpsysShowsMarker(dumpsysOutput, MAIN_MARKER, MAIN_DISPLAY);
    }

    /** 同时要求 /api/exec 被严格受理且 dumpsys 输出满足双屏双条件。 */
    static boolean directVerifiedFromExec(String body) {
        ExecOutcome o = parseExecResponse(body);
        return o.accepted && directVerified(o.out);
    }

    // ===== A15 专用 mediation_pub SOME/IP 路径（与现有 DashHandoff 旧 1004/iqiyi 36913 区分） =====
    private static final String SOMEIP_MEDIATION_BASE =
            "/api/someip?native=1&service=36935&instance=36936&group=37168&app=mediation_pub"
                    + "&prestop=com.leapmotor.meditation";
    static final String SOMEIP_1004_RESET =
            SOMEIP_MEDIATION_BASE + "&event=1004&value=0";
    static final String SOMEIP_1005_YIELD =
            SOMEIP_MEDIATION_BASE + "&event=1005&value=1";
    static final String SOMEIP_1005_RESTORE =
            SOMEIP_MEDIATION_BASE + "&event=1005&value=0";

    /**
     * A15 新让位/恢复所需的 36935/mediation_pub 路径：仅 (1004,0)、(1005,1)、(1005,0)。
     * 其他组合返回 null；这只是字符串规范，不代表 native=1 helper 已在 36935/1004 上被实车确认。
     */
    static String mediationSomeIpPath(String event, String value) {
        if ("1004".equals(event) && "0".equals(value)) return SOMEIP_1004_RESET;
        if ("1005".equals(event) && "1".equals(value)) return SOMEIP_1005_YIELD;
        if ("1005".equals(event) && "0".equals(value)) return SOMEIP_1005_RESTORE;
        return null;
    }
}
