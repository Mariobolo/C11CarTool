package com.c11.cartool.dashboard;

/** A15 双屏地图协作状态机纯 JVM 自测：确认证据、双条件验证、挖洞门控、失败/恢复/停止重试。 */
public final class MapCoopStateMachineSelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    private static MapCoopStateMachine afterYield() {
        MapCoopStateMachine m = new MapCoopStateMachine();
        m.beginStart(true);
        m.onStartActionSucceeded(); // overlay opaque
        m.onStartActionSucceeded(); // 1004=0 confirmed
        m.onStartActionSucceeded(); // wait 300ms elapsed
        m.onStartActionSucceeded(); // 1005=1 confirmed
        return m;
    }
    private static MapCoopStateMachine atVerify() {
        MapCoopStateMachine m = afterYield();
        m.onStartActionSucceeded(); // main@0
        m.onStartActionSucceeded(); // second@2
        return m;
    }
    private static MapCoopStateMachine active() {
        MapCoopStateMachine m = atVerify();
        m.submitDirectVerification(true, true);
        m.onStartActionSucceeded(); // set cutout
        return m;
    }

    public static void main(String[] args) {
        MapCoopStateMachine m = new MapCoopStateMachine();
        ok("initial: idle, opaque, no action, no cutout, no evidence",
                m.isIdle() && m.isOverlayOpaque() && eq(m.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && m.activeCutout(1920, 720).length == 0 && !m.isYieldConfirmed() && !m.isDirectVerified());
        ok("out-of-order calls rejected in IDLE",
                !m.onStartActionSucceeded() && !m.onStartActionFailed() && !m.onStopActionSucceeded()
                        && !m.onStopActionFailed() && !m.submitDirectVerification(true, true)
                        && !m.beginStop() && !m.beginRecovery());
        ok("beginStart rejected when not parked", !m.beginStart(false) && m.isIdle());
        ok("beginStart accepted when parked", m.beginStart(true) && m.isStarting()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));
        ok("start while already starting rejected", !m.beginStart(true) && m.isStarting());

        ok("overlay opaque success -> 1004=0", m.onStartActionSucceeded() && m.isOverlayOpaque()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_1004_0_36935));
        ok("1004 success -> wait 300ms, yield not yet confirmed", m.onStartActionSucceeded()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_WAIT_300MS) && !m.isYieldConfirmed());
        ok("wait success -> 1005=1, still not confirmed", m.onStartActionSucceeded()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_1005_1_36935) && !m.isYieldConfirmed());
        ok("1005 confirmed -> yieldConfirmed and main@0 next", m.onStartActionSucceeded()
                && m.isYieldConfirmed() && eq(m.nextAction(), MapCoopFlowPolicy.STEP_AM_START_MAIN_0));
        ok("main@0 success -> second@2, direct not yet verified", m.onStartActionSucceeded()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_AM_START_SECOND_2) && !m.isDirectVerified());
        ok("second@2 success -> dumpsys verify", m.onStartActionSucceeded()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY));
        ok("generic success cannot bypass dumpsys verification", !m.onStartActionSucceeded()
                && eq(m.nextAction(), MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY)
                && !m.isDirectVerified() && m.activeCutout(1920, 720).length == 0);
        ok("stop cannot begin while starting", !m.beginStop() && m.isStarting());

        MapCoopStateMachine halfA = atVerify();
        ok("SecondActivity@2 without MainActivity@0 fails verification",
                halfA.submitDirectVerification(false, true) && halfA.isFailed() && !halfA.isDirectVerified()
                        && halfA.isOverlayOpaque() && !halfA.isActive() && halfA.activeCutout(1920, 720).length == 0
                        && eq(halfA.lastFailure(), MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY)
                        && eq(halfA.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER")
                        && eq(halfA.nextAction(), MapCoopStateMachine.ACTION_NONE));
        MapCoopStateMachine halfB = atVerify();
        ok("MainActivity@0 without SecondActivity@2 fails verification",
                halfB.submitDirectVerification(true, false) && halfB.isFailed() && !halfB.isDirectVerified()
                        && halfB.isOverlayOpaque() && halfB.activeCutout(1920, 720).length == 0);
        MapCoopStateMachine halfC = atVerify();
        ok("neither activity verified fails verification",
                halfC.submitDirectVerification(false, false) && halfC.isFailed() && !halfC.isDirectVerified()
                        && halfC.activeCutout(1920, 720).length == 0);

        MapCoopStateMachine good = atVerify();
        ok("verification accepted only at dumpsys step", good.submitDirectVerification(true, true)
                && good.isStarting() && good.isDirectVerified()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_SET_CUTOUT) && good.isOverlayOpaque()
                && good.activeCutout(1920, 720).length == 0);
        ok("cutout applied -> ACTIVE, not opaque, right 720 rect only then",
                good.onStartActionSucceeded() && good.isActive() && !good.isOverlayOpaque()
                        && eq(good.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && java.util.Arrays.equals(good.activeCutout(1920, 720), new int[]{1200, 0, 1920, 720}));
        int[] copy = good.activeCutout(1920, 720);
        copy[0] = 0;
        ok("activeCutout returns defensive copy", good.activeCutout(1920, 720)[0] == 1200);
        ok("invalid screen yields no cutout even in ACTIVE", good.activeCutout(560, 480).length == 0);
        ok("restart/failure calls rejected in ACTIVE", !good.beginStart(true) && !good.onStartActionSucceeded()
                && !good.onStartActionFailed() && !good.onStopActionFailed() && !good.beginRecovery());

        ok("beginStop from ACTIVE -> opaque first, cutout withdrawn immediately",
                good.beginStop() && good.isStopping() && eq(good.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && !good.isOverlayOpaque() && good.activeCutout(1920, 720).length == 0);
        ok("stop overlay opaque confirmed -> CLEAR cutout", good.onStopActionSucceeded()
                && good.isOverlayOpaque() && eq(good.nextAction(), MapCoopFlowPolicy.STEP_CLEAR_CUTOUT)
                && good.activeCutout(1920, 720).length == 0);
        ok("clear cutout success -> 1004=0 restore", good.onStopActionSucceeded()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_1004_0_36935));
        ok("1004=0 restore success -> 1005=0 restore", good.onStopActionSucceeded()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_1005_0_36935));
        ok("1005=0 restore success -> compat 32785/1004=0", good.onStopActionSucceeded()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT));
        ok("compat restore success -> leave second covered", good.onStopActionSucceeded()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_LEAVE_SECOND_COVERED));
        ok("final stop step -> DONE, opaque, cleared, no cutout",
                good.onStopActionSucceeded() && good.isDone() && good.isOverlayOpaque()
                        && !good.isYieldConfirmed() && !good.isDirectVerified()
                        && eq(good.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && good.activeCutout(1920, 720).length == 0);
        ok("can restart after DONE when parked", good.beginStart(true) && good.isStarting()
                && eq(good.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));

        MapCoopStateMachine floorFail = new MapCoopStateMachine();
        floorFail.beginStart(true);
        ok("failure at first opaque step: no cluster command sent, no recovery offered",
                floorFail.onStartActionFailed() && floorFail.isFailed() && floorFail.isOverlayOpaque()
                        && eq(floorFail.lastFailure(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && eq(floorFail.lastFailureAction(), "KEEP_OVERLAY_OPAQUE")
                        && !floorFail.beginRecovery() && eq(floorFail.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && floorFail.activeCutout(1920, 720).length == 0);

        MapCoopStateMachine fail1004 = new MapCoopStateMachine();
        fail1004.beginStart(true);
        fail1004.onStartActionSucceeded();
        ok("failure at 1004=0 keeps opaque, never launches map, recovery allowed",
                fail1004.onStartActionFailed() && fail1004.isFailed() && !fail1004.isYieldConfirmed()
                        && !fail1004.isDirectVerified() && fail1004.isOverlayOpaque()
                        && eq(fail1004.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_ABORT_START")
                        && fail1004.beginRecovery() && fail1004.isRecovering()
                        && eq(fail1004.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && fail1004.activeCutout(1920, 720).length == 0);

        MapCoopStateMachine fail1005 = new MapCoopStateMachine();
        fail1005.beginStart(true);
        fail1005.onStartActionSucceeded();
        fail1005.onStartActionSucceeded();
        fail1005.onStartActionSucceeded();
        ok("failure at 1005=1 leaves yield unconfirmed, never launches map, recovery allowed",
                eq(fail1005.nextAction(), MapCoopFlowPolicy.STEP_1005_1_36935)
                        && fail1005.onStartActionFailed() && fail1005.isFailed() && !fail1005.isYieldConfirmed()
                        && fail1005.isOverlayOpaque() && fail1005.beginRecovery()
                        && eq(fail1005.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));

        MapCoopStateMachine failMain = afterYield();
        ok("failure launching main@0 keeps yield evidence, direct false, opaque, offers recovery",
                eq(failMain.nextAction(), MapCoopFlowPolicy.STEP_AM_START_MAIN_0)
                        && failMain.onStartActionFailed() && failMain.isFailed() && failMain.isYieldConfirmed()
                        && !failMain.isDirectVerified() && failMain.isOverlayOpaque()
                        && eq(failMain.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER")
                        && failMain.activeCutout(1920, 720).length == 0 && failMain.beginRecovery()
                        && failMain.isRecovering());
        String[] stopPlan = MapCoopFlowPolicy.stopPlan();
        boolean recoveryFollowedPlan = true;
        for (String expected : stopPlan) {
            if (!eq(failMain.nextAction(), expected) || !failMain.onStopActionSucceeded()) recoveryFollowedPlan = false;
        }
        ok("recovery follows full stopPlan to DONE, opaque, flags cleared, no cutout",
                recoveryFollowedPlan && failMain.isDone() && failMain.isOverlayOpaque()
                        && !failMain.isYieldConfirmed() && !failMain.isDirectVerified()
                        && eq(failMain.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && failMain.activeCutout(1920, 720).length == 0);
        ok("cannot beginRecovery from DONE", !failMain.beginRecovery());

        MapCoopStateMachine failCutout = atVerify();
        failCutout.submitDirectVerification(true, true);
        ok("failure applying cutout keeps overlay opaque, no active cutout, recovery allowed",
                eq(failCutout.nextAction(), MapCoopFlowPolicy.STEP_SET_CUTOUT)
                        && failCutout.onStartActionFailed() && failCutout.isFailed()
                        && failCutout.isDirectVerified() && failCutout.isOverlayOpaque() && !failCutout.isActive()
                        && eq(failCutout.lastFailureAction(), "KEEP_OVERLAY_OPAQUE")
                        && failCutout.activeCutout(1920, 720).length == 0 && failCutout.beginRecovery()
                        && eq(failCutout.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE));

        MapCoopStateMachine sf = active();
        sf.beginStop();
        ok("stop opaque failure stays on opaque step, not confirmed opaque, cutout still denied",
                sf.onStopActionFailed() && sf.isStopping() && eq(sf.nextAction(), MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && !sf.isOverlayOpaque() && sf.activeCutout(1920, 720).length == 0
                        && eq(sf.lastFailureAction(), "KEEP_OVERLAY_OPAQUE"));
        sf.onStopActionSucceeded();
        ok("clear-cutout failure stays on clear step, opaque remains confirmed",
                eq(sf.nextAction(), MapCoopFlowPolicy.STEP_CLEAR_CUTOUT)
                        && sf.onStopActionFailed() && sf.isStopping()
                        && eq(sf.nextAction(), MapCoopFlowPolicy.STEP_CLEAR_CUTOUT) && sf.isOverlayOpaque()
                        && eq(sf.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_RETRY_RESTORE"));
        sf.onStopActionSucceeded();
        ok("restore failure stays on current restore step and retries",
                eq(sf.nextAction(), MapCoopFlowPolicy.STEP_1004_0_36935)
                        && sf.onStopActionFailed() && eq(sf.nextAction(), MapCoopFlowPolicy.STEP_1004_0_36935)
                        && sf.isStopping() && sf.isOverlayOpaque()
                        && eq(sf.lastFailureAction(), "KEEP_OVERLAY_OPAQUE_RETRY_RESTORE"));
        boolean stoppedAfterRetry = true;
        for (int i = 0; i < 4; i++) {
            if (!sf.onStopActionSucceeded()) stoppedAfterRetry = false;
        }
        ok("retry then remaining stop steps complete to DONE with opaque overlay",
                stoppedAfterRetry && sf.isDone() && sf.isOverlayOpaque()
                        && eq(sf.nextAction(), MapCoopStateMachine.ACTION_NONE)
                        && sf.activeCutout(1920, 720).length == 0);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
