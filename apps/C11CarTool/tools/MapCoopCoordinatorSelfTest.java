package com.c11.cartool.dashboard;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A15 纯编排器假端口自测：验证策略组合、证据门、失败/恢复/停止重试与未决 compat 安全停留。 */
public final class MapCoopCoordinatorSelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    private static String mediationBody(String event, String value) throws Exception {
        JSONObject o = new JSONObject();
        o.put("success", true); o.put("mode", "native"); o.put("status", "ok");
        o.put("app", "mediation_pub"); o.put("service", 36935); o.put("instance", 36936); o.put("group", 37168);
        o.put("event", Integer.parseInt(event)); o.put("value", value);
        o.put("registered", true); o.put("notified", true); o.put("attempted", true);
        o.put("deliveryKnown", true); o.put("helperCompleted", true);
        o.put("evidence", "helper_log+logcat"); o.put("registrationEvidence", "positive");
        o.put("warnings", new JSONArray().put("local only warning"));
        o.put("errorCode", JSONObject.NULL); o.put("channel", "c11d");
        o.put("helperPid", 12345); o.put("consoleTruncated", false);
        o.put("exit", 0); o.put("timeout", false); o.put("incomplete", false); o.put("channelFailed", false);
        return o.toString();
    }
    private static String execBody(boolean success, boolean okFlag, int exit, String out,
                                   boolean incomplete, boolean timeout, String channel) throws Exception {
        JSONObject o = new JSONObject();
        o.put("success", success); o.put("dangerous", false); o.put("exit", exit);
        o.put("out", out); o.put("err", ""); o.put("durationMs", 12); o.put("timeout", timeout);
        o.put("channel", channel); o.put("ok", okFlag); o.put("incomplete", incomplete);
        o.put("channelFailed", false); o.put("failReason", JSONObject.NULL);
        return o.toString();
    }

    private static final String DASH_ONLY = "Display #0 (activities from top to bottom):\n"
            + "  * ActivityRecord{111 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.activity.MainActivity t1}\n"
            + "Display #2 (activities from top to bottom):\n"
            + "  * ActivityRecord{333 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.dashboard.DashboardActivity t2}\n";
    private static final String DUAL_OK = DASH_ONLY
            + "  * ActivityRecord{444 u0 com.leapmotor.autonavi/com.leapmotor.autonavi.ui.second.activity.SecondActivity t2}\n";

    static final class Fakes implements MapCoopCoordinator.MediationPort, MapCoopCoordinator.ExecPort,
            MapCoopCoordinator.OverlayPort, MapCoopCoordinator.PeerEvidence {
        final List<String> mediationSent = new ArrayList<>();
        final List<String> execSent = new ArrayList<>();
        final List<String> overlayLog = new ArrayList<>();
        final List<String> peerQueries = new ArrayList<>();
        final java.util.Map<String, String> mediationBodies = new java.util.HashMap<>();
        final java.util.Map<String, String> execBodies = new java.util.HashMap<>();
        final Set<String> peerTrue = new HashSet<>(Arrays.asList("1004:0", "1005:1", "1005:0"));
        boolean opaqueResult = true, applyResult = true, clearResult = true;
        boolean throwOpaque = false, throwMediation = false, throwExec = false;
        int lastExecTimeout = -1;
        int[] lastCutout;

        Fakes() throws Exception {
            mediationBodies.put("1004:0", mediationBody("1004", "0"));
            mediationBodies.put("1005:1", mediationBody("1005", "1"));
            mediationBodies.put("1005:0", mediationBody("1005", "0"));
            execBodies.put(MapCoopCommandPolicy.CMD_AM_MAIN,
                    execBody(true, true, 0, "Starting: Intent { cmp=com.leapmotor.autonavi/.activity.MainActivity }\n", false, false, "c11d"));
            execBodies.put(MapCoopCommandPolicy.CMD_AM_SECOND,
                    execBody(true, true, 0, "Starting: Intent { cmp=com.leapmotor.autonavi/.activity.LeapmotorStartSecondActivity }\n", false, false, "c11d"));
            execBodies.put(MapCoopCommandPolicy.CMD_DUMPSYS, execBody(true, true, 0, DUAL_OK, false, false, "c11d"));
        }
        @Override public String send(String event, String value) {
            String key = event + ":" + value;
            mediationSent.add(key);
            if (throwMediation) throw new IllegalStateException("fake mediation failure");
            return mediationBodies.get(key);
        }
        @Override public String exec(String command, int timeoutMs) {
            execSent.add(command);
            lastExecTimeout = timeoutMs;
            if (throwExec) throw new IllegalStateException("fake exec failure");
            return execBodies.get(command);
        }
        @Override public boolean coverOpaque() {
            overlayLog.add("coverOpaque");
            if (throwOpaque) throw new IllegalStateException("fake overlay failure");
            return opaqueResult;
        }
        @Override public boolean applyCutout(int[] rect) {
            lastCutout = rect == null ? null : rect.clone();
            overlayLog.add("applyCutout:" + Arrays.toString(rect));
            if (rect != null) rect[0] = 7; // 模拟端口篡改，验证状态机/调用方不受影响
            return applyResult;
        }
        @Override public boolean clearCutout() {
            overlayLog.add("clearCutout");
            return clearResult;
        }
        @Override public boolean isEffectObserved(int event, int value) {
            String key = event + ":" + value;
            peerQueries.add(key);
            return peerTrue.contains(key);
        }
    }

    private static final class Rig {
        final Fakes f; final MapCoopStateMachine m = new MapCoopStateMachine(); final MapCoopCoordinator c;
        Rig() throws Exception {
            f = new Fakes();
            c = new MapCoopCoordinator(m, f, f, f, f);
        }
    }
    private static void driveToMain(Rig r) {
        r.c.beginStart(true);
        r.c.runNext(); // overlay opaque
        r.c.runNext(); // 1004=0
        r.c.runNext(); // WAIT_300MS
        r.c.notifyWaitElapsed();
        r.c.runNext(); // 1005=1
    }
    private static void driveToCutout(Rig r) {
        driveToMain(r);
        r.c.runNext(); // main@0
        r.c.runNext(); // second@2
        r.c.runNext(); // dumpsys
    }
    private static Rig activeRig() {
        Rig r;
        try { r = new Rig(); } catch (Exception e) { throw new RuntimeException(e); }
        driveToCutout(r);
        MapCoopCoordinator.StepResult res = r.c.runNext();
        if (!res.ok()) throw new RuntimeException("failed to reach ACTIVE: " + res.action + " " + res.outcome + " " + res.detail);
        return r;
    }

    public static void main(String[] args) throws Exception {
        Rig h = new Rig();
        ok("beginStart rejected when not parked", !h.c.beginStart(false) && h.m.isIdle());
        ok("beginStart accepted when parked", h.c.beginStart(true) && h.m.isStarting()
                && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));
        MapCoopCoordinator.StepResult r = h.c.runNext();
        ok("step1 overlay opaque via OverlayPort only", r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                && h.f.overlayLog.equals(Arrays.asList("coverOpaque")) && h.m.isOverlayOpaque() && h.f.execSent.isEmpty());
        r = h.c.runNext();
        ok("step2 1004=0 requires dispatch accepted AND peer evidence",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_1004_0_36935) && h.f.mediationSent.equals(Arrays.asList("1004:0"))
                        && h.f.peerQueries.equals(Arrays.asList("1004:0")) && !h.m.isYieldConfirmed());
        r = h.c.runNext();
        ok("step3 WAIT_300MS returns WAIT_REQUIRED without sending more or auto-advancing",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_WAIT_REQUIRED) && eq(r.action, MapCoopFlowPolicy.STEP_WAIT_300MS)
                        && h.f.mediationSent.equals(Arrays.asList("1004:0")) && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_WAIT_300MS));
        ok("notifyWaitElapsed accepted only at WAIT step", h.c.notifyWaitElapsed() && !h.c.notifyWaitElapsed()
                && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_1005_1_36935));
        r = h.c.runNext();
        ok("step4 1005=1 dispatch+peer -> yieldConfirmed true",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_1005_1_36935) && h.m.isYieldConfirmed()
                        && h.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1"))
                        && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_AM_START_MAIN_0));
        r = h.c.runNext();
        ok("step5 am start MainActivity@0 uses exact whitelisted command+default timeout",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_AM_START_MAIN_0)
                        && h.f.execSent.equals(Arrays.asList(MapCoopCommandPolicy.CMD_AM_MAIN))
                        && h.f.lastExecTimeout == MapCoopCommandPolicy.DEFAULT_TIMEOUT_MS
                        && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_AM_START_SECOND_2));
        r = h.c.runNext();
        ok("step6 am start LeapmotorStartSecondActivity@display2 uses exact whitelisted command",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_AM_START_SECOND_2)
                        && h.f.execSent.equals(Arrays.asList(MapCoopCommandPolicy.CMD_AM_MAIN, MapCoopCommandPolicy.CMD_AM_SECOND))
                        && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY));
        r = h.c.runNext();
        ok("step7 dumpsys verified Main@0+Second@2 -> directVerified true, ready cutout",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY) && h.m.isDirectVerified()
                        && h.f.execSent.equals(Arrays.asList(MapCoopCommandPolicy.CMD_AM_MAIN, MapCoopCommandPolicy.CMD_AM_SECOND, MapCoopCommandPolicy.CMD_DUMPSYS))
                        && eq(h.m.nextAction(), MapCoopFlowPolicy.STEP_SET_CUTOUT));
        r = h.c.runNext();
        ok("step8 cutout applied only with ACTIVE dual evidence, right 720 rect, port mutation isolated",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_SET_CUTOUT) && h.m.isActive() && !h.m.isOverlayOpaque()
                        && h.f.lastCutout != null && Arrays.equals(h.f.lastCutout, new int[]{1200, 0, 1920, 720})
                        && Arrays.equals(h.m.activeCutout(1920, 720), new int[]{1200, 0, 1920, 720})
                        && h.f.overlayLog.get(h.f.overlayLog.size() - 1).startsWith("applyCutout:[1200, 0, 1920, 720]"));
        r = h.c.runNext();
        ok("no runnable action in ACTIVE returns NOT_RUNNING",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_NOT_RUNNING) && eq(r.action, MapCoopStateMachine.ACTION_NONE));

        Rig p1 = new Rig(); p1.f.peerTrue.remove("1004:0");
        p1.c.beginStart(true); p1.c.runNext();
        r = p1.c.runNext();
        ok("peer evidence missing on 1004=0 fails start: no wait/1005/exec, overlay stays opaque",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && p1.m.isFailed() && !p1.m.isYieldConfirmed()
                        && p1.f.mediationSent.equals(Arrays.asList("1004:0")) && p1.f.execSent.isEmpty()
                        && p1.m.isOverlayOpaque() && !p1.c.notifyWaitElapsed() && p1.m.activeCutout(1920, 720).length == 0);

        Rig p2 = new Rig(); p2.f.peerTrue.remove("1005:1");
        p2.c.beginStart(true); p2.c.runNext(); p2.c.runNext(); p2.c.runNext(); p2.c.notifyWaitElapsed();
        r = p2.c.runNext();
        ok("local dispatch accepted on 1005=1 but peer not observed -> FAILED, no yield/no map/no cutout",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("peer effect not independently observed")
                        && p2.m.isFailed() && !p2.m.isYieldConfirmed() && !p2.m.isDirectVerified()
                        && p2.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1")) && p2.f.execSent.isEmpty()
                        && !p2.f.overlayLog.toString().contains("applyCutout") && p2.m.isOverlayOpaque());

        Rig p3 = new Rig(); p3.f.mediationBodies.put("1004:0", "{\"success\":true}");
        p3.c.beginStart(true); p3.c.runNext();
        r = p3.c.runNext();
        ok("incomplete mediation response rejected before peer query",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("MODE_NOT_NATIVE")
                        && p3.f.peerQueries.isEmpty() && p3.m.isFailed() && p3.m.isOverlayOpaque());

        Rig p4 = new Rig(); p4.f.mediationBodies.put("1004:0", "not-json");
        p4.c.beginStart(true); p4.c.runNext();
        r = p4.c.runNext();
        ok("malformed mediation response rejected before peer query",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("BAD_JSON")
                        && p4.f.peerQueries.isEmpty() && p4.m.isFailed());

        Rig e1 = new Rig();
        e1.f.execBodies.put(MapCoopCommandPolicy.CMD_AM_MAIN,
                execBody(true, true, 0, "Starting: Intent { }\nError: Activity not started, unable to resolve Intent\n", false, false, "c11d"));
        driveToMain(e1);
        r = e1.c.runNext();
        ok("am main output Error line fails even when exec exit=0/success=true",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("Activity not started")
                        && e1.m.isFailed() && e1.m.isYieldConfirmed() && !e1.m.isDirectVerified()
                        && e1.f.execSent.equals(Arrays.asList(MapCoopCommandPolicy.CMD_AM_MAIN))
                        && !e1.f.overlayLog.toString().contains("applyCutout") && e1.m.isOverlayOpaque()
                        && eq(e1.m.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER"));
        ok("main launch failure allows beginRecovery via coordinator", e1.c.beginRecovery() && e1.m.isRecovering());
        List<String> recActions = new ArrayList<>();
        List<String> recOutcomes = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            r = e1.c.runNext(); recActions.add(r.action); recOutcomes.add(r.outcome);
        }
        ok("recovery: opaque -> clear -> 36935 restore 1004=0/1005=0 -> stops UNSUPPORTED at compat, never done/not sent",
                recOutcomes.equals(Arrays.asList("OK", "OK", "OK", "OK", "UNSUPPORTED_STEP"))
                        && recActions.equals(Arrays.asList(MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE, MapCoopFlowPolicy.STEP_CLEAR_CUTOUT,
                        MapCoopFlowPolicy.STEP_1004_0_36935, MapCoopFlowPolicy.STEP_1005_0_36935, MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT))
                        && e1.m.isRecovering() && eq(e1.m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT)
                        && e1.m.isOverlayOpaque() && e1.m.activeCutout(1920, 720).length == 0
                        && e1.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1", "1004:0", "1005:0"))
                        && !e1.f.execSent.toString().contains("force-stop"));
        r = e1.c.runNext();
        ok("compat step remains non-sending and non-advancing on retry", eq(r.outcome, MapCoopCoordinator.OUTCOME_UNSUPPORTED_STEP)
                && e1.f.mediationSent.size() == 4 && e1.m.isRecovering());

        Rig e2 = new Rig();
        e2.f.execBodies.put(MapCoopCommandPolicy.CMD_AM_SECOND, execBody(true, true, 0, "Starting", false, true, "c11d"));
        driveToMain(e2);
        e2.c.runNext();
        r = e2.c.runNext();
        ok("am second timeout response fails; dumpsys never executed",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("TIMEOUT") && e2.m.isFailed()
                        && e2.f.execSent.equals(Arrays.asList(MapCoopCommandPolicy.CMD_AM_MAIN, MapCoopCommandPolicy.CMD_AM_SECOND))
                        && !e2.m.isDirectVerified() && e2.m.isOverlayOpaque());

        Rig e3 = new Rig();
        e3.f.execBodies.put(MapCoopCommandPolicy.CMD_DUMPSYS, execBody(true, true, 0, DASH_ONLY, false, false, "c11d"));
        driveToMain(e3);
        e3.c.runNext(); // main
        e3.c.runNext(); // second
        r = e3.c.runNext();
        ok("dumpsys with only DashboardActivity@2 fails verification; directVerified false, no cutout applied",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("main@0=true second@2=false")
                        && e3.m.isFailed() && !e3.m.isDirectVerified() && e3.m.isOverlayOpaque()
                        && !e3.f.overlayLog.toString().contains("applyCutout") && e3.m.activeCutout(1920, 720).length == 0
                        && e3.f.execSent.size() == 3);

        Rig e4 = new Rig();
        e4.f.execBodies.put(MapCoopCommandPolicy.CMD_DUMPSYS, execBody(true, true, 0, DUAL_OK, true, false, "c11d"));
        driveToMain(e4);
        e4.c.runNext(); // main
        e4.c.runNext(); // second
        r = e4.c.runNext();
        ok("incomplete dumpsys exec result fails closed even if output text looks valid",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("exec=INCOMPLETE")
                        && !e4.m.isDirectVerified() && e4.m.isFailed() && e4.m.isOverlayOpaque());

        Rig o1 = new Rig(); o1.f.applyResult = false;
        driveToCutout(o1);
        r = o1.c.runNext();
        ok("overlay applyCutout false -> FAILED, overlay still opaque, no active cutout, recovery offered",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("overlay cutout apply failed")
                        && o1.m.isFailed() && o1.m.isOverlayOpaque() && o1.m.isDirectVerified()
                        && o1.m.activeCutout(1920, 720).length == 0 && o1.c.beginRecovery()
                        && eq(o1.m.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));

        Rig o2 = new Rig(); o2.f.throwOpaque = true;
        o2.c.beginStart(true);
        r = o2.c.runNext();
        ok("overlay port exception treated as failure at first step; no commands sent, no recovery offered",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && o2.m.isFailed() && o2.f.mediationSent.isEmpty()
                        && o2.f.execSent.isEmpty() && !o2.c.beginRecovery());

        Rig o3 = new Rig();
        driveToMain(o3);
        o3.f.throwExec = true;
        r = o3.c.runNext();
        ok("exec port exception at main treated as failure, never throws out",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("exec port exception IllegalStateException")
                        && o3.m.isFailed() && o3.m.isOverlayOpaque());

        Rig w = new Rig();
        ok("wait notifications rejected outside WAIT step", !w.c.notifyWaitElapsed() && !w.c.notifyWaitFailed());
        w.c.beginStart(true); w.c.runNext(); w.c.runNext(); w.c.runNext();
        ok("notifyWaitFailed at WAIT -> FAILED with WAIT failure action and recovery offered",
                w.c.notifyWaitFailed() && w.m.isFailed() && eq(w.m.lastFailure(), MapCoopFlowPolicy.STEP_WAIT_300MS)
                        && eq(w.m.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_ABORT_START")
                        && w.c.beginRecovery());

        Rig s = activeRig();
        ok("beginStop from ACTIVE accepted, then stops at compat with overlay opaque and no force-stop",
                s.c.beginStop() && s.m.isStopping());
        r = s.c.runNext();
        ok("stop step1 overlay opaque confirmed before anything else",
                r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE) && s.m.isOverlayOpaque()
                        && eq(s.m.nextAction(), MapCoopFlowPolicy.STEP_CLEAR_CUTOUT) && s.m.activeCutout(1920, 720).length == 0);
        r = s.c.runNext();
        ok("stop step2 clearCutout via OverlayPort only", r.ok() && eq(r.action, MapCoopFlowPolicy.STEP_CLEAR_CUTOUT)
                && s.f.overlayLog.get(s.f.overlayLog.size() - 1).equals("clearCutout")
                && eq(s.m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_36935));
        r = s.c.runNext();
        ok("stop step3 36935/1004=0 restore requires dispatch+peer", r.ok()
                && eq(r.action, MapCoopFlowPolicy.STEP_1004_0_36935) && s.m.isOverlayOpaque()
                && s.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1", "1004:0"))
                && eq(s.m.nextAction(), MapCoopFlowPolicy.STEP_1005_0_36935));
        r = s.c.runNext();
        ok("stop step4 36935/1005=0 restore requires dispatch+peer", r.ok()
                && eq(r.action, MapCoopFlowPolicy.STEP_1005_0_36935)
                && s.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1", "1004:0", "1005:0"))
                && eq(s.m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT));
        r = s.c.runNext();
        ok("stop compat step UNSUPPORTED_STEP: no send, no advance, overlay opaque, not DONE",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_UNSUPPORTED_STEP) && s.m.isStopping()
                        && eq(s.m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT)
                        && s.m.isOverlayOpaque() && s.f.mediationSent.size() == 4
                        && !s.f.execSent.toString().contains("force-stop"));

        Rig sr = activeRig();
        sr.f.peerTrue.remove("1005:0"); // 1004:0 peer remains true for restore
        sr.c.beginStop(); sr.c.runNext(); sr.c.runNext(); sr.c.runNext();
        r = sr.c.runNext();
        ok("restore 1005=0 peer missing -> FAILED but stays STOPPING at same step, opaque",
                eq(r.outcome, MapCoopCoordinator.OUTCOME_FAILED) && r.detail.contains("restore dispatched but peer effect not independently observed")
                        && sr.m.isStopping() && eq(sr.m.nextAction(), MapCoopFlowPolicy.STEP_1005_0_36935)
                        && sr.m.isOverlayOpaque() && sr.m.activeCutout(1920, 720).length == 0);
        sr.f.peerTrue.add("1005:0");
        r = sr.c.runNext();
        ok("retry restore 1005=0 with peer observed advances to compat",
                r.ok() && eq(sr.m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT)
                        && sr.f.mediationSent.equals(Arrays.asList("1004:0", "1005:1", "1004:0", "1005:0", "1005:0")));

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
