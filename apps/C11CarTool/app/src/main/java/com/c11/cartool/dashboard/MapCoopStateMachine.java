package com.c11.cartool.dashboard;

/**
 * A15 双屏地图协作的纯 Java 状态机（2027-01-02）：只跟踪确认证据和下一步动作，
 * 不发送 SOME/IP、不执行 am start、不直接操作 overlay/WindowManager。
 *
 * <p>安全不变量：</p>
 * <ul>
 *   <li>仅驻车（parked=true）且覆盖层不透明时允许开始；</li>
 *   <li>1004=0 与 300ms 等待仅在原生回读成功后推进，1005=1 回读成功才记 yieldConfirmed；</li>
 *   <li>dumpsys 必须由调用方同时报告 MainActivity@display0 与 SecondActivity@display2，
 *       两者都成立才记 directVerified，否则进入失败态且不允许挖洞；</li>
 *   <li>只有 ACTIVE 且 yieldConfirmed && directVerified 才返回有效挖洞矩形；</li>
 *   <li>停止一律先执行 SET_OVERLAY_OPAQUE，确认不透明前拒绝后续清除/恢复步骤；</li>
 *   <li>不提供 force-stop 步骤，保留 SecondActivity 由不透明覆盖层遮盖。</li>
 * </ul>
 */
final class MapCoopStateMachine {
    static final int PHASE_IDLE = 0;
    static final int PHASE_STARTING = 1;
    static final int PHASE_ACTIVE = 2;
    static final int PHASE_STOPPING = 3;
    static final int PHASE_RECOVERING = 4;
    static final int PHASE_DONE = 5;
    static final int PHASE_FAILED = 6;
    static final String ACTION_NONE = "NONE";

    private int phase = PHASE_IDLE;
    private String[] plan = new String[0];
    private int index;
    private boolean yieldConfirmed;
    private boolean directVerified;
    private boolean overlayOpaque = true;
    private String lastFailure = "";
    private String lastFailureAction = "";

    int phase() { return phase; }
    boolean isIdle() { return phase == PHASE_IDLE; }
    boolean isStarting() { return phase == PHASE_STARTING; }
    boolean isActive() { return phase == PHASE_ACTIVE; }
    boolean isStopping() { return phase == PHASE_STOPPING; }
    boolean isRecovering() { return phase == PHASE_RECOVERING; }
    boolean isDone() { return phase == PHASE_DONE; }
    boolean isFailed() { return phase == PHASE_FAILED; }

    boolean isYieldConfirmed() { return yieldConfirmed; }
    boolean isDirectVerified() { return directVerified; }
    /** 覆盖层“不透明”是否为已确认事实：ACTIVE 挖洞后为 false，SET_OVERLAY_OPAQUE 成功后才回到 true。 */
    boolean isOverlayOpaque() { return overlayOpaque; }
    String lastFailure() { return lastFailure; }
    String lastFailureAction() { return lastFailureAction; }

    /** 当前需要执行的动作（计划字符串）；非运行/恢复阶段或步骤已完成返回 {@link #ACTION_NONE}。 */
    String nextAction() {
        if (phase == PHASE_STARTING || phase == PHASE_STOPPING || phase == PHASE_RECOVERING) {
            return index < plan.length ? plan[index] : ACTION_NONE;
        }
        return ACTION_NONE;
    }

    /**
     * 从干净状态开始进场。仅驻车且覆盖层已确认不透明时受理；不发送任何指令。
     */
    boolean beginStart(boolean parked) {
        if ((phase != PHASE_IDLE && phase != PHASE_DONE) || !parked || !overlayOpaque) return false;
        plan = MapCoopFlowPolicy.startPlan();
        index = 0;
        yieldConfirmed = false;
        directVerified = false;
        overlayOpaque = true;
        lastFailure = "";
        lastFailureAction = "";
        phase = PHASE_STARTING;
        return true;
    }

    /**
     * 进场当前步骤“已确认成功”。WAIT_300MS 由调用方等待满 300ms 后调用；
     * SOME/IP 步骤必须原生回读成功才可调用，不能以“已发送”冒充确认；
     * dumpsys 步骤必须改用 {@link #submitDirectVerification(boolean, boolean)}。
     */
    boolean onStartActionSucceeded() {
        if (phase != PHASE_STARTING) return false;
        String action = nextAction();
        if (ACTION_NONE.equals(action) || MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY.equals(action)) return false;
        if (MapCoopFlowPolicy.STEP_SET_CUTOUT.equals(action)) {
            int[] rect = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, 1920, 720);
            if (!MapCoopFlowPolicy.canSetCutout(yieldConfirmed, directVerified, rect, 1920, 720)) return false;
            overlayOpaque = false;
            index++;
            phase = PHASE_ACTIVE;
            return true;
        }
        if (MapCoopFlowPolicy.STEP_1005_1_36935.equals(action)) yieldConfirmed = true;
        if (MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE.equals(action)) overlayOpaque = true;
        index++;
        return true;
    }

    /**
     * 提交 dumpsys 双屏验证结果。仅当处于 DUMPSYS 步骤时受理；
     * Main/Main@0 与 SecondActivity@2 必须同时成立，否则进入失败态并要求保持不透明。
     */
    boolean submitDirectVerification(boolean mainAtDisplay0, boolean secondAtDisplay2) {
        if (phase != PHASE_STARTING || !MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY.equals(nextAction())) return false;
        directVerified = mainAtDisplay0 && secondAtDisplay2;
        if (!directVerified) {
            lastFailure = MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY;
            lastFailureAction = MapCoopFlowPolicy.onStartStepFailure(lastFailure);
            overlayOpaque = true;
            phase = PHASE_FAILED;
            return true;
        }
        index++;
        return true;
    }

    /**
     * 进场当前步骤失败/超时。覆盖层仍为不透明（挖洞仅在最后一步成功后才生效）；
     * 在失败动作允许时可通过 {@link #beginRecovery()} 走恢复序列。
     */
    boolean onStartActionFailed() {
        if (phase != PHASE_STARTING) return false;
        String action = nextAction();
        if (ACTION_NONE.equals(action)) return false;
        lastFailure = action;
        lastFailureAction = MapCoopFlowPolicy.onStartStepFailure(action);
        overlayOpaque = true;
        phase = PHASE_FAILED;
        return true;
    }

    /**
     * 失败后发起恢复（按 stopPlan：先不透明→清洞→1004=0→1005=0→兼容帧→保留副屏被遮盖）。
     * 覆盖层先设为不透明这一步失败时没有发出任何车机指令，不提供恢复序列；
     * 其余任何失败（含让位超时、拉起失败、验证失败、挖洞应用失败）都允许恢复。
     */
    boolean beginRecovery() {
        if (phase != PHASE_FAILED || lastFailure.isEmpty()
                || MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE.equals(lastFailure)) {
            return false;
        }
        plan = MapCoopFlowPolicy.stopPlan();
        index = 0;
        phase = PHASE_RECOVERING;
        return true;
    }

    /** 仅在 ACTIVE 时受理停止请求；立即返回置不透明的下一步，但事实上的不透明仍要等成功确认。 */
    boolean beginStop() {
        if (phase != PHASE_ACTIVE) return false;
        plan = MapCoopFlowPolicy.stopPlan();
        index = 0;
        phase = PHASE_STOPPING;
        return true;
    }

    /**
     * 停止/恢复当前步骤成功。必须先在 SET_OVERLAY_OPAQUE 成功后，才受理清洞/还原仪表/保留副屏步骤。
     */
    boolean onStopActionSucceeded() {
        if (phase != PHASE_STOPPING && phase != PHASE_RECOVERING) return false;
        String action = nextAction();
        if (ACTION_NONE.equals(action)) return false;
        if (MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE.equals(action)) {
            overlayOpaque = true;
            index++;
            return true;
        }
        if (!overlayOpaque) return false;
        if (MapCoopFlowPolicy.STEP_CLEAR_CUTOUT.equals(action)) {
            index++;
            return true;
        }
        if (MapCoopFlowPolicy.STEP_1004_0_36935.equals(action)
                || MapCoopFlowPolicy.STEP_1005_0_36935.equals(action)
                || MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT.equals(action)) {
            if (!MapCoopFlowPolicy.canRestoreOriginal(overlayOpaque)) return false;
            index++;
            return true;
        }
        if (MapCoopFlowPolicy.STEP_LEAVE_SECOND_COVERED.equals(action)) {
            if (!MapCoopFlowPolicy.canRestoreOriginal(overlayOpaque)) return false;
            index++;
            phase = PHASE_DONE;
            plan = new String[0];
            yieldConfirmed = false;
            directVerified = false;
            overlayOpaque = true;
            return true;
        }
        return false;
    }

    /** 停止/恢复某步骤失败：停留在当前步骤，可重试；不推进到任何还原步骤。 */
    boolean onStopActionFailed() {
        if (phase != PHASE_STOPPING && phase != PHASE_RECOVERING) return false;
        String action = nextAction();
        if (ACTION_NONE.equals(action)) return false;
        lastFailure = action;
        lastFailureAction = MapCoopFlowPolicy.onStopStepFailure(action);
        return true;
    }

    /**
     * 当前允许实际打洞的矩形（右侧 720×720）。只有 ACTIVE 且双条件证据仍成立才返回非空；
     * 其余阶段返回空数组，渲染层不得据此挖洞。
     */
    int[] activeCutout(int screenW, int screenH) {
        if (phase != PHASE_ACTIVE) return new int[0];
        int[] rect = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, screenW, screenH);
        if (!MapCoopFlowPolicy.canSetCutout(yieldConfirmed, directVerified, rect, screenW, screenH)) return new int[0];
        return rect;
    }
}
