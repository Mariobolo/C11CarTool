package com.c11.cartool.dashboard;

/**
 * A15 双屏地图协作流程纯 Java 规约：把“先发 SOME/IP 让位、再原厂高德双屏直达、dumpsys 双条件验证、
 * 才允许 overlay 右侧挖洞；恢复先不透明再还原仪表，不 force-stop 原厂高德”固化成步骤/门控/失败策略。
 * 本类只描述计划，不执行发送、不启动 Activity、不读设备。高风险，首次实车仅驻车且用户在场。
 */
final class MapCoopFlowPolicy {
    static final String STEP_OVERLAY_OPAQUE = "SET_OVERLAY_OPAQUE";
    static final String STEP_1004_0_36935 = "SOMEIP_1004_0_36935";
    static final String STEP_WAIT_300MS = "WAIT_300MS";
    static final String STEP_1005_1_36935 = "SOMEIP_1005_1_36935";
    static final String STEP_AM_START_MAIN_0 = "AM_START_MAIN_DISPLAY0";
    static final String STEP_AM_START_SECOND_2 = "AM_START_SECOND_DISPLAY2";
    static final String STEP_DUMPSYS_VERIFY = "DUMPSYS_VERIFY_SECOND2_MAIN0";
    static final String STEP_SET_CUTOUT = "SET_MAP_CUTOUT_RIGHT";
    static final String STEP_CLEAR_CUTOUT = "CLEAR_MAP_CUTOUT";
    static final String STEP_1005_0_36935 = "SOMEIP_1005_0_36935";
    static final String STEP_1004_0_32785_COMPAT = "SOMEIP_1004_0_32785_COMPAT";
    static final String STEP_LEAVE_SECOND_COVERED = "LEAVE_SECOND_ACTIVITY_NO_FORCE_STOP";
    static final boolean REQUIRES_PARKED = true;

    private static final String[] START = {
            STEP_OVERLAY_OPAQUE,
            STEP_1004_0_36935,
            STEP_WAIT_300MS,
            STEP_1005_1_36935,
            STEP_AM_START_MAIN_0,
            STEP_AM_START_SECOND_2,
            STEP_DUMPSYS_VERIFY,
            STEP_SET_CUTOUT
    };
    private static final String[] STOP = {
            STEP_OVERLAY_OPAQUE,
            STEP_CLEAR_CUTOUT,
            STEP_1004_0_36935,
            STEP_1005_0_36935,
            STEP_1004_0_32785_COMPAT,
            STEP_LEAVE_SECOND_COVERED
    };

    private MapCoopFlowPolicy() { }

    static String[] startPlan() { return START.clone(); }
    static String[] stopPlan() { return STOP.clone(); }

    /** 没有确认让位（1004=0→1005=1 回读成功）前，不得 am start 地图/不得切透明。 */
    static boolean canStartDirect(boolean yieldConfirmed) {
        return yieldConfirmed;
    }

    /** 挖洞仅由 MapCutoutPolicy 双条件+合法矩形放行。 */
    static boolean canSetCutout(boolean yieldConfirmed, boolean directVerified, int[] rect, int screenW, int screenH) {
        return MapCutoutPolicy.canReveal(yieldConfirmed, directVerified, rect, screenW, screenH);
    }

    /** 恢复原厂仪表前 overlay 必须先保持不透明，避免还原瞬间露出孔洞/半截原仪表。 */
    static boolean canRestoreOriginal(boolean overlayOpaque) {
        return overlayOpaque;
    }

    /** 进场某步骤失败后的安全动作；未知步骤默认保持不透明。 */
    static String onStartStepFailure(String step) {
        if (STEP_1004_0_36935.equals(step) || STEP_WAIT_300MS.equals(step) || STEP_1005_1_36935.equals(step)) {
            return "KEEP_OVERLAY_OPAQUE_ABORT_START";
        }
        if (STEP_AM_START_MAIN_0.equals(step) || STEP_AM_START_SECOND_2.equals(step) || STEP_DUMPSYS_VERIFY.equals(step)) {
            return "KEEP_OVERLAY_OPAQUE_RESTORE_CLUSTER";
        }
        if (STEP_SET_CUTOUT.equals(step)) return "KEEP_OVERLAY_OPAQUE";
        return "KEEP_OVERLAY_OPAQUE";
    }

    /** 恢复某步骤失败后的安全动作；保持不透明并重试恢复，绝不露出半截。 */
    static String onStopStepFailure(String step) {
        if (STEP_OVERLAY_OPAQUE.equals(step)) return "KEEP_OVERLAY_OPAQUE";
        return "KEEP_OVERLAY_OPAQUE_RETRY_RESTORE";
    }
}
