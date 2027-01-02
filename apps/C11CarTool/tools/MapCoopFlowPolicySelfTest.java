package com.c11.cartool.dashboard;

/** A15 双屏地图协作流程顺序/门控/失败策略纯 JVM 自测。 */
public final class MapCoopFlowPolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }
    public static void main(String[] args) {
        String[] start = MapCoopFlowPolicy.startPlan();
        ok("start plan order: opaque -> 1004=0 -> wait300 -> 1005=1 -> main@0 -> second@2 -> dumpsys -> cutout",
                start.length == 8
                        && eq(start[0], MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && eq(start[1], MapCoopFlowPolicy.STEP_1004_0_36935)
                        && eq(start[2], MapCoopFlowPolicy.STEP_WAIT_300MS)
                        && eq(start[3], MapCoopFlowPolicy.STEP_1005_1_36935)
                        && eq(start[4], MapCoopFlowPolicy.STEP_AM_START_MAIN_0)
                        && eq(start[5], MapCoopFlowPolicy.STEP_AM_START_SECOND_2)
                        && eq(start[6], MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY)
                        && eq(start[7], MapCoopFlowPolicy.STEP_SET_CUTOUT));
        String[] stop = MapCoopFlowPolicy.stopPlan();
        ok("stop plan order: opaque -> clear cutout -> 1004=0 -> 1005=0 -> compat -> leave second covered",
                stop.length == 6
                        && eq(stop[0], MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE)
                        && eq(stop[1], MapCoopFlowPolicy.STEP_CLEAR_CUTOUT)
                        && eq(stop[2], MapCoopFlowPolicy.STEP_1004_0_36935)
                        && eq(stop[3], MapCoopFlowPolicy.STEP_1005_0_36935)
                        && eq(stop[4], MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT)
                        && eq(stop[5], MapCoopFlowPolicy.STEP_LEAVE_SECOND_COVERED));
        start[0] = "MUTATED";
        ok("startPlan returns defensive clone", !"MUTATED".equals(MapCoopFlowPolicy.startPlan()[0]));
        ok("direct map start forbidden before yield confirmed",
                !MapCoopFlowPolicy.canStartDirect(false) && MapCoopFlowPolicy.canStartDirect(true));
        int[] cut = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, 1920, 720);
        ok("cutout only with both yield and direct verified",
                MapCoopFlowPolicy.canSetCutout(true, true, cut, 1920, 720)
                        && !MapCoopFlowPolicy.canSetCutout(false, true, cut, 1920, 720)
                        && !MapCoopFlowPolicy.canSetCutout(true, false, cut, 1920, 720)
                        && !MapCoopFlowPolicy.canSetCutout(true, true, new int[0], 1920, 720));
        ok("restore original only when overlay opaque",
                MapCoopFlowPolicy.canRestoreOriginal(true) && !MapCoopFlowPolicy.canRestoreOriginal(false));
        ok("yield step failure aborts start and keeps opaque",
                eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_1004_0_36935), "KEEP_OVERLAY_OPAQUE_ABORT_START")
                        && eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_1005_1_36935), "KEEP_OVERLAY_OPAQUE_ABORT_START")
                        && eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_WAIT_300MS), "KEEP_OVERLAY_OPAQUE_ABORT_START"));
        ok("am start/dumpsys failure keeps opaque and restores cluster",
                eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_AM_START_MAIN_0), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER")
                        && eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_AM_START_SECOND_2), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER")
                        && eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY), "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER"));
        ok("cutout step failure keeps opaque",
                eq(MapCoopFlowPolicy.onStartStepFailure(MapCoopFlowPolicy.STEP_SET_CUTOUT), "KEEP_OVERLAY_OPAQUE"));
        ok("stop failure keeps opaque and retries restore",
                eq(MapCoopFlowPolicy.onStopStepFailure(MapCoopFlowPolicy.STEP_1005_0_36935), "KEEP_OVERLAY_OPAQUE_RETRY_RESTORE")
                        && eq(MapCoopFlowPolicy.onStopStepFailure(MapCoopFlowPolicy.STEP_CLEAR_CUTOUT), "KEEP_OVERLAY_OPAQUE_RETRY_RESTORE")
                        && eq(MapCoopFlowPolicy.onStopStepFailure(MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE), "KEEP_OVERLAY_OPAQUE"));
        ok("flow requires parked vehicle", MapCoopFlowPolicy.REQUIRES_PARKED);
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
