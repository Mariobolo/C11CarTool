package com.c11.cartool.dashboard;

import org.json.JSONObject;

import java.net.URLDecoder;

/** A15 固定命令白名单、/api/exec 严格响应、am 输出、dumpsys 双屏判定与 mediation SOME/IP 路径纯 JVM 自测。 */
public final class MapCoopCommandPolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    private static String execJson(boolean success, boolean ok, int exit, String out,
                                   boolean incomplete, boolean timeout, String channel) throws Exception {
        JSONObject o = new JSONObject();
        o.put("success", success);
        o.put("dangerous", false);
        o.put("exit", exit);
        o.put("out", out);
        o.put("err", "");
        o.put("durationMs", 12);
        o.put("timeout", timeout);
        o.put("channel", channel);
        o.put("ok", ok);
        o.put("incomplete", incomplete);
        o.put("channelFailed", false);
        o.put("failReason", JSONObject.NULL);
        return o.toString();
    }
    private static String queryParam(String path, String key) throws Exception {
        int q = path.indexOf('?');
        for (String part : path.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && key.equals(part.substring(0, eq))) return URLDecoder.decode(part.substring(eq + 1), "UTF-8");
        }
        return null;
    }
    private static final String VALID_DUMPSYS = "Display #0 (activities from top to bottom):\n"
            + "  * ActivityRecord{111 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity t1}\n"
            + "  * ActivityRecord{112 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.dashboard.DashboardActivity t1}\n"
            + "Display #1 (activities from top to bottom):\n"
            + "  * ActivityRecord{222 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.second.activity.SecondActivity t9}\n"
            + "Display #2 (activities from top to bottom):\n"
            + "  * ActivityRecord{333 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.dashboard.DashboardActivity t2}\n"
            + "  * ActivityRecord{444 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.second.activity.SecondActivity t2}\n";

    public static void main(String[] args) throws Exception {
        String[] cmds = MapCoopCommandPolicy.amStartCommands();
        ok("am start commands: main@display0 then LeapmotorStartSecondActivity@display2",
                cmds.length == 2
                        && eq(cmds[0], "am start --display 0 -n com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity")
                        && eq(cmds[1], "am start --display 2 -n com.leapmotor.autonavi/com.leapmotor.autonavi.activity.LeapmotorStartSecondActivity"));
        cmds[0] = "MUTATED";
        ok("amStartCommands returns defensive copy",
                eq(MapCoopCommandPolicy.amStartCommands()[0], MapCoopCommandPolicy.CMD_AM_MAIN));
        ok("dumpsys command is fixed read-only filter",
                eq(MapCoopCommandPolicy.dumpsysCommand(),
                        "dumpsys activity activities | grep -E 'Display #[0-9]+|com\\.leapmotor\\.autonavi'"));
        ok("exactly three fixed commands are allowed",
                MapCoopCommandPolicy.isAllowedExecCommand(MapCoopCommandPolicy.CMD_AM_MAIN)
                        && MapCoopCommandPolicy.isAllowedExecCommand(MapCoopCommandPolicy.CMD_AM_SECOND)
                        && MapCoopCommandPolicy.isAllowedExecCommand(MapCoopCommandPolicy.CMD_DUMPSYS));
        String[] denied = {
                null, "", " " + MapCoopCommandPolicy.CMD_AM_MAIN, MapCoopCommandPolicy.CMD_AM_MAIN + " ",
                MapCoopCommandPolicy.CMD_AM_MAIN + "; reboot", MapCoopCommandPolicy.CMD_AM_MAIN + " && id",
                "am force-stop com.leapmotor.autonavi", "am force-stop com.leapmotor.meditation",
                "am start --display 0 -n com.leapmotor.autonavi/com.leapmotor.autonavi.ui.dashboard.DashboardActivity",
                "am start --display 3 -n com.leapmotor.autonavi/" + MapCoopCommandPolicy.OEM_SECOND_ACTIVITY,
                "dumpsys activity activities", "dumpsys activity activities; id",
                MapCoopCommandPolicy.CMD_DUMPSYS + " | sh", "reboot", "rm -rf /sdcard/.c"
        };
        boolean allDenied = true;
        for (String d : denied) if (MapCoopCommandPolicy.isAllowedExecCommand(d)) allDenied = false;
        ok("non-whitelisted / force-stop / extra args / other display / dangerous commands denied", allDenied);
        boolean nullPaths = true;
        for (String d : denied) if (MapCoopCommandPolicy.execApiPath(d, 15000) != null) nullPaths = false;
        ok("execApiPath denies every non-whitelisted command", nullPaths);
        ok("execApiPath enforces timeout bounds",
                MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, 999) == null
                        && MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, 30001) == null
                        && MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, 0) == null
                        && MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, -1) == null
                        && MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, 1000) != null
                        && MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_MAIN, 30000) != null);
        String p1 = MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_AM_SECOND);
        ok("exec path defaults /api/exec 15000ms and round-trips exact command",
                p1 != null && p1.startsWith("/api/exec?cmd=") && p1.endsWith("&timeout=15000")
                        && eq(queryParam(p1, "cmd"), MapCoopCommandPolicy.CMD_AM_SECOND)
                        && eq(queryParam(p1, "timeout"), "15000") && !p1.contains("&t="));
        String pd = MapCoopCommandPolicy.execApiPath(MapCoopCommandPolicy.CMD_DUMPSYS);
        ok("dumpsys exec path round-trips pipe/quotes/regex",
                pd != null && eq(queryParam(pd, "cmd"), MapCoopCommandPolicy.CMD_DUMPSYS));

        String goodAm = execJson(true, true, 0, "Starting: Intent { cmp=com.leapmotor.autonavi/com.leapmotor.autonavi.activity.LeapmotorStartSecondActivity }\n",
                false, false, "c11d");
        MapCoopCommandPolicy.ExecOutcome ao = MapCoopCommandPolicy.parseExecResponse(goodAm);
        ok("strict accepted exec response exposes channel/exit/output",
                ao.accepted && ao.exit == 0 && eq(ao.channel, "c11d") && eq(ao.reason, "OK")
                        && ao.out.contains("Starting: Intent") && MapCoopCommandPolicy.execAccepted(goodAm)
                        && eq(MapCoopCommandPolicy.execOutput(goodAm), ao.out));
        ok("am start accepted only with strict exec acceptance and clean output",
                MapCoopCommandPolicy.amStartAcceptedFromExec(goodAm)
                        && MapCoopCommandPolicy.amStartError(ao.out) == null);
        ok("malformed/empty exec responses fail closed",
                !MapCoopCommandPolicy.execAccepted(null) && eq(MapCoopCommandPolicy.parseExecResponse(null).reason, "EMPTY_RESPONSE")
                        && !MapCoopCommandPolicy.execAccepted("") && !MapCoopCommandPolicy.execAccepted("not-json")
                        && eq(MapCoopCommandPolicy.parseExecResponse("{bad").reason, "BAD_JSON")
                        && MapCoopCommandPolicy.execOutput("not-json") == null);
        MapCoopCommandPolicy.ExecOutcome f1 = MapCoopCommandPolicy.parseExecResponse(
                execJson(false, true, 0, "Starting", false, false, "c11d"));
        MapCoopCommandPolicy.ExecOutcome f2 = MapCoopCommandPolicy.parseExecResponse(
                execJson(true, false, 0, "Starting", false, false, "c11d"));
        MapCoopCommandPolicy.ExecOutcome f3 = MapCoopCommandPolicy.parseExecResponse(
                execJson(true, true, 1, "Starting", false, false, "c11d"));
        MapCoopCommandPolicy.ExecOutcome f4 = MapCoopCommandPolicy.parseExecResponse(
                execJson(true, true, 0, "Starting", true, false, "c11d"));
        MapCoopCommandPolicy.ExecOutcome f5 = MapCoopCommandPolicy.parseExecResponse(
                execJson(true, true, 0, "Starting", false, true, "c11d"));
        ok("success=false fails and reason is SUCCESS_FALSE",
                !f1.accepted && eq(f1.reason, "SUCCESS_FALSE") && !MapCoopCommandPolicy.amStartAcceptedFromExec(
                        execJson(false, true, 0, "Starting", false, false, "c11d")));
        ok("ok=false fails and reason is OK_FALSE", !f2.accepted && eq(f2.reason, "OK_FALSE"));
        ok("nonzero exit fails and reason is NONZERO_EXIT", !f3.accepted && eq(f3.reason, "NONZERO_EXIT"));
        ok("incomplete output fails and reason is INCOMPLETE", !f4.accepted && eq(f4.reason, "INCOMPLETE"));
        ok("timeout fails and reason is TIMEOUT", !f5.accepted && eq(f5.reason, "TIMEOUT"));
        JSONObject missing = new JSONObject();
        missing.put("success", true);
        missing.put("ok", true);
        missing.put("exit", 0);
        missing.put("out", "Starting");
        ok("missing incomplete/timeout/channel fields fail closed",
                !MapCoopCommandPolicy.parseExecResponse(missing.toString()).accepted
                        && eq(MapCoopCommandPolicy.parseExecResponse(missing.toString()).reason, "INCOMPLETE"));
        JSONObject missingTimeout = new JSONObject(missing.toString());
        missingTimeout.put("incomplete", false);
        ok("missing timeout field still fails closed",
                !MapCoopCommandPolicy.parseExecResponse(missingTimeout.toString()).accepted
                        && eq(MapCoopCommandPolicy.parseExecResponse(missingTimeout.toString()).reason, "TIMEOUT"));

        ok("am output clean Starting line -> no error",
                MapCoopCommandPolicy.amStartError("Starting: Intent { cmp=com.leapmotor.autonavi/.activity.MainActivity }\n") == null);
        ok("am output 'Error: Activity not started' detected",
                MapCoopCommandPolicy.amStartError("Starting: Intent { }\nError: Activity not started, unable to resolve Intent\n") != null);
        ok("am output 'Error type 3' detected", MapCoopCommandPolicy.amStartError("Error type 3\nError: Activity class does not exist.") != null);
        ok("am output SecurityException / Permission Denial detected",
                MapCoopCommandPolicy.amStartError("java.lang.SecurityException: Permission Denial: starting Intent") != null
                        && MapCoopCommandPolicy.amStartError("Permission Denial: not allowed to start activity") != null);
        ok("am output Exception / does not exist detected",
                MapCoopCommandPolicy.amStartError("Exception occurred while executing 'start'") != null
                        && MapCoopCommandPolicy.amStartError("Activity class {x} does not exist.") != null);
        ok("am output empty/null is not accepted",
                eq(MapCoopCommandPolicy.amStartError(null), "NO_OUTPUT")
                        && eq(MapCoopCommandPolicy.amStartError("  \n "), "NO_OUTPUT"));
        String badOutAm = execJson(true, true, 0, "Starting: Intent { }\nError: Activity not started\n", false, false, "pump");
        ok("exec success JSON with am Error line rejected by amStartAcceptedFromExec",
                MapCoopCommandPolicy.execAccepted(badOutAm) && !MapCoopCommandPolicy.amStartAcceptedFromExec(badOutAm));

        ok("dumpsys parser finds SecondActivity on Display #2 and MainActivity on #0",
                MapCoopCommandPolicy.dumpsysShowsMarker(VALID_DUMPSYS, MapCoopCommandPolicy.SECOND_MARKER, 2)
                        && MapCoopCommandPolicy.dumpsysShowsMarker(VALID_DUMPSYS, MapCoopCommandPolicy.MAIN_MARKER, 0)
                        && MapCoopCommandPolicy.directVerified(VALID_DUMPSYS));
        String dashboardOnly = "Display #0 (activities from top to bottom):\n"
                + "  * ActivityRecord{111 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity t1}\n"
                + "Display #2 (activities from top to bottom):\n"
                + "  * ActivityRecord{333 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.dashboard.DashboardActivity t2}\n";
        ok("DashboardActivity card on Display #2 does not count as SecondActivity",
                !MapCoopCommandPolicy.directVerified(dashboardOnly));
        ok("SecondActivity@2 alone without MainActivity@0 fails",
                !MapCoopCommandPolicy.directVerified(
                        "Display #2 (activities from top to bottom):\n"
                                + "  * ActivityRecord{444 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.second.activity.SecondActivity t2}\n"));
        ok("MainActivity@0 alone without SecondActivity@2 fails",
                !MapCoopCommandPolicy.directVerified(
                        "Display #0 (activities from top to bottom):\n"
                                + "  * ActivityRecord{111 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity t1}\n"));
        ok("both markers on wrong displays fail (Second on #1, Main on #1)",
                !MapCoopCommandPolicy.directVerified(
                        "Display #1 (activities from top to bottom):\n"
                                + "  * ActivityRecord{111 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity t1}\n"
                                + "  * ActivityRecord{444 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.second.activity.SecondActivity t2}\n"));
        ok("dumpsys null/empty/short marker rejected",
                !MapCoopCommandPolicy.directVerified(null) && !MapCoopCommandPolicy.directVerified("")
                        && !MapCoopCommandPolicy.dumpsysShowsMarker(VALID_DUMPSYS, "short", 0)
                        && !MapCoopCommandPolicy.dumpsysShowsMarker(VALID_DUMPSYS, MapCoopCommandPolicy.MAIN_MARKER, -1));
        String goodDump = execJson(true, true, 0, VALID_DUMPSYS, false, false, "c11d");
        String badDumpAm = execJson(true, true, 0, VALID_DUMPSYS, false, true, "c11d");
        ok("directVerifiedFromExec requires accepted exec + both markers",
                MapCoopCommandPolicy.directVerifiedFromExec(goodDump)
                        && !MapCoopCommandPolicy.directVerifiedFromExec(badDumpAm)
                        && !MapCoopCommandPolicy.directVerifiedFromExec(
                                execJson(true, true, 0, dashboardOnly, false, false, "c11d"))
                        && !MapCoopCommandPolicy.directVerifiedFromExec(null));

        ok("mediation SOME/IP 1004=0 uses svc36935/inst36936/group37168/app mediation_pub",
                eq(MapCoopCommandPolicy.mediationSomeIpPath("1004", "0"), MapCoopCommandPolicy.SOMEIP_1004_RESET)
                        && MapCoopCommandPolicy.SOMEIP_1004_RESET.contains("service=36935&instance=36936&group=37168&app=mediation_pub")
                        && MapCoopCommandPolicy.SOMEIP_1004_RESET.endsWith("&event=1004&value=0")
                        && !MapCoopCommandPolicy.SOMEIP_1004_RESET.contains("iqiyi")
                        && !MapCoopCommandPolicy.SOMEIP_1004_RESET.contains("36913"));
        ok("mediation SOME/IP 1005=1 yield and 1005=0 restore share 36935 identity",
                eq(MapCoopCommandPolicy.mediationSomeIpPath("1005", "1"), MapCoopCommandPolicy.SOMEIP_1005_YIELD)
                        && eq(MapCoopCommandPolicy.mediationSomeIpPath("1005", "0"), MapCoopCommandPolicy.SOMEIP_1005_RESTORE)
                        && MapCoopCommandPolicy.SOMEIP_1005_YIELD.endsWith("&event=1005&value=1")
                        && MapCoopCommandPolicy.SOMEIP_1005_RESTORE.endsWith("&event=1005&value=0"));
        ok("mediation path rejects other event/value combinations",
                MapCoopCommandPolicy.mediationSomeIpPath("1004", "1") == null
                        && MapCoopCommandPolicy.mediationSomeIpPath("1004", "00") == null
                        && MapCoopCommandPolicy.mediationSomeIpPath("1005", "2") == null
                        && MapCoopCommandPolicy.mediationSomeIpPath("1006", "0") == null
                        && MapCoopCommandPolicy.mediationSomeIpPath(null, "0") == null
                        && MapCoopCommandPolicy.mediationSomeIpPath("1005", null) == null);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
