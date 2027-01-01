package com.c11.cartool.dashboard;

/** 主屏打开应用时，自动入口必须 opt-in；只读校验安全管理，不访问真实车机。 */
public final class DashboardBootPolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean value) {
        if (value) pass++; else { fail++; System.out.println("FAIL " + name); }
    }
    public static void main(String[] args) {
        ok("default off on upgrade", !DashboardBootPolicy.wantsAuto(false, false));
        ok("boot auto-start key is independent and defaults off", !DashboardBootPolicy.AUTO_KEY.equals(DashboardBootPolicy.BOOT_AUTO_KEY) && DashboardBootPolicy.BOOT_AUTO_KEY.length() > 0);
        ok("fresh install with no preference does not engage", !DashboardBootPolicy.wantsAuto(false, true));
        ok("saved user choice survives an ordinary launch", DashboardBootPolicy.wantsAuto(true, false));
        ok("fresh installation preserves pre-populated opt-in", DashboardBootPolicy.wantsAuto(true, true));
        ok("old default selects 1005", "1005".equals(DashboardBootPolicy.mode(null)));
        ok("explicit none stays pure overlay, never falls back to native clearing", "none".equals(DashboardBootPolicy.mode("none")));
        ok("none permits guarded start without a native handoff", DashboardBootPolicy.shouldStart(true, true, false, false));
        for (String m : new String[]{"1004", "1005"}) {
            ok("stored valid mode " + m, m.equals(DashboardBootPolicy.mode(m)));
            ok("explicit mode " + m + " can start once", DashboardBootPolicy.shouldStart(true, true, false, false));
            ok("mode " + m + " waits for opt-in", !DashboardBootPolicy.shouldStart(false, true, false, false));
            ok("mode " + m + " only starts on first request", !DashboardBootPolicy.shouldStart(true, false, false, false));
            ok("mode " + m + " stops for persisted recovery", DashboardBootPolicy.detectBlocked(m, "idle", false, false));
        }
        ok("unknown modes fail back to existing 1005", "1005".equals(DashboardBootPolicy.mode("unsupported")));
        ok("none does not inherit an active recovery marker", !DashboardBootPolicy.detectBlocked("none", "idle", false, false));
        ok("nothing persisted or shown permits start", !DashboardBootPolicy.detectBlocked("", "idle", false, false));
        ok("existing overlay blocks start", DashboardBootPolicy.detectBlocked("", "idle", true, false));
        ok("existing preview blocks start", DashboardBootPolicy.detectBlocked("", "idle", false, true));
        ok("existing active request blocks start", DashboardBootPolicy.detectBlocked("", "await_1005", false, false));
        ok("startup in-flight cannot duplicate", !DashboardBootPolicy.shouldStart(true, true, false, true));
        ok("showing overlay cannot duplicate", !DashboardBootPolicy.shouldStart(true, true, true, false));
        ok("1005 failure never changes to 1004", "failed".equals(DashboardBootPolicy.phaseAfterResult("idle", "request_1004", false)));
        ok("1004 success passes through 1005=0", "await_1005".equals(DashboardBootPolicy.phaseAfterResult("idle", "request_1004", true)));
        ok("1005 failure leaves native restore intact", "failed".equals(DashboardBootPolicy.phaseAfterResult("await_1005", "request_1005", false)));
        ok("second 1005 failed stays stopped", "failed".equals(DashboardBootPolicy.phaseAfterResult("idle", "request_1005", false)));
        ok("second ack launches", "handoff_complete".equals(DashboardBootPolicy.phaseAfterResult("await_1005", "request_1005", true)));
        ok("only both acknowledged modes can launch", !DashboardBootPolicy.canLaunch("await_1005", true, true, false));
        ok("launch is skipped for backgrounded Activity", !DashboardBootPolicy.canLaunch("handoff_complete", false, true, false));
        ok("launch is skipped if user requested another page", !DashboardBootPolicy.canLaunch("handoff_complete", true, false, false));
        ok("launch is skipped if overlay already exists", !DashboardBootPolicy.canLaunch("handoff_complete", true, true, true));
        ok("launch after both acks permits once", DashboardBootPolicy.canLaunch("handoff_complete", true, true, false));
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
