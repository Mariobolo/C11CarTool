package com.c11.cartool.dashboard;

/**
 * A15 双屏地图协作的纯 Java 编排器（2027-01-02）：把 {@link MapCoopStateMachine} 的下一步
 * 接到注入的抽象端口上，并用既有纯策略严格校验返回。
 *
 * <p>本类不包含任何真实网络/ADB/WindowManager 实现，只定义端口；生产调用方尚未接入。
 * 安全要点：</p>
 * <ul>
 *   <li>让位/恢复的 HTTP 响应即使完整，也只算本地登记发送；还必须由独立
 *       {@link PeerEvidence#isEffectObserved(int, int)} 报告对端/画面回读命中，才推进状态机；</li>
 *   <li>am start 必须 /api/exec 严格受理且无 am 错误行；dumpsys 必须 Main@0 且 Second@2 才允许下一步；</li>
 *   <li>WAIT_300MS 不由编排器假睡或自动成功，必须调用方在真实 300ms 后调用 notifyWaitElapsed；</li>
 *   <li>旧兼容恢复帧 32785/1004=0 尚无已确认载体与证据判定，编排器返回 UNSUPPORTED_STEP 且不推进，
 *       保持已确认不透明；不能静默跳过或伪造成功；</li>
 *   <li>端口异常一律视为失败，不抛出到流程外，不前进到更危险状态。</li>
 * </ul>
 */
final class MapCoopCoordinator {
    interface MediationPort { String send(String event, String value); }
    interface ExecPort { String exec(String command, int timeoutMs); }
    interface OverlayPort {
        boolean coverOpaque();
        boolean applyCutout(int[] rect);
        boolean clearCutout();
    }
    /** 独立于 native=1 HTTP 响应的对端/画面回读证据；值 0 表示恢复原仪表效果。 */
    interface PeerEvidence { boolean isEffectObserved(int event, int value); }

    static final String OUTCOME_OK = "OK";
    static final String OUTCOME_FAILED = "FAILED";
    static final String OUTCOME_WAIT_REQUIRED = "WAIT_REQUIRED";
    static final String OUTCOME_NOT_RUNNING = "NOT_RUNNING";
    static final String OUTCOME_UNSUPPORTED_STEP = "UNSUPPORTED_STEP";
    static final int[] SCREEN = {1920, 720};

    static final class StepResult {
        final String action;
        final String outcome;
        final String detail;

        StepResult(String action, String outcome, String detail) {
            this.action = action == null ? MapCoopStateMachine.ACTION_NONE : action;
            this.outcome = outcome;
            this.detail = detail == null ? "" : detail;
        }

        boolean ok() { return OUTCOME_OK.equals(outcome); }
    }

    private final MapCoopStateMachine machine;
    private final MediationPort mediation;
    private final ExecPort exec;
    private final OverlayPort overlay;
    private final PeerEvidence peer;

    MapCoopCoordinator(MapCoopStateMachine machine, MediationPort mediation, ExecPort exec,
                       OverlayPort overlay, PeerEvidence peer) {
        if (machine == null || mediation == null || exec == null || overlay == null || peer == null) {
            throw new IllegalArgumentException("all ports and state machine are required");
        }
        this.machine = machine;
        this.mediation = mediation;
        this.exec = exec;
        this.overlay = overlay;
        this.peer = peer;
    }

    MapCoopStateMachine machine() { return machine; }
    boolean beginStart(boolean parked) { return machine.beginStart(parked); }
    boolean beginStop() { return machine.beginStop(); }
    boolean beginRecovery() { return machine.beginRecovery(); }

    /** 只有确实处于 WAIT_300MS 步骤才受理；调用方负责真实等待满 300ms 后调用。 */
    boolean notifyWaitElapsed() {
        if (!machine.isStarting() || !MapCoopFlowPolicy.STEP_WAIT_300MS.equals(machine.nextAction())) return false;
        return machine.onStartActionSucceeded();
    }

    boolean notifyWaitFailed() {
        if (!machine.isStarting() || !MapCoopFlowPolicy.STEP_WAIT_300MS.equals(machine.nextAction())) return false;
        return machine.onStartActionFailed();
    }

    /** 执行状态机当前一步；不循环、不重试、不自动停止。 */
    StepResult runNext() {
        final String action = machine.nextAction();
        if (MapCoopStateMachine.ACTION_NONE.equals(action)) {
            return new StepResult(action, OUTCOME_NOT_RUNNING, "no runnable action in current phase");
        }
        try {
            if (MapCoopFlowPolicy.STEP_WAIT_300MS.equals(action)) {
                return new StepResult(action, OUTCOME_WAIT_REQUIRED, "caller must wait 300ms then notifyWaitElapsed");
            }
            if (MapCoopFlowPolicy.STEP_OVERLAY_OPAQUE.equals(action)) return handleOpaque(action);
            if (MapCoopFlowPolicy.STEP_1004_0_36935.equals(action)) {
                if (machine.isStarting()) return handleStartMediation(action, "1004", "0");
                return handleStopMediation(action, "1004", "0");
            }
            if (MapCoopFlowPolicy.STEP_1005_1_36935.equals(action)) return handleStartMediation(action, "1005", "1");
            if (MapCoopFlowPolicy.STEP_1005_0_36935.equals(action)) return handleStopMediation(action, "1005", "0");
            if (MapCoopFlowPolicy.STEP_1004_0_32785_COMPAT.equals(action)) {
                // 未决项：未映射兼容帧的已确认发送/回读载体；停留原地且不推进，覆盖层此前已确认不透明。
                return new StepResult(action, OUTCOME_UNSUPPORTED_STEP,
                        "compat 32785/1004=0 transport+confirmation not mapped; stay opaque, not advanced");
            }
            if (MapCoopFlowPolicy.STEP_AM_START_MAIN_0.equals(action)) return handleAmStart(action, MapCoopCommandPolicy.CMD_AM_MAIN);
            if (MapCoopFlowPolicy.STEP_AM_START_SECOND_2.equals(action)) return handleAmStart(action, MapCoopCommandPolicy.CMD_AM_SECOND);
            if (MapCoopFlowPolicy.STEP_DUMPSYS_VERIFY.equals(action)) return handleDumpsys(action);
            if (MapCoopFlowPolicy.STEP_SET_CUTOUT.equals(action)) return handleCutout(action);
            if (MapCoopFlowPolicy.STEP_CLEAR_CUTOUT.equals(action)) return handleClearCutout(action);
            if (MapCoopFlowPolicy.STEP_LEAVE_SECOND_COVERED.equals(action)) {
                return machine.onStopActionSucceeded()
                        ? new StepResult(action, OUTCOME_OK, "second activity left covered by opaque overlay")
                        : new StepResult(action, OUTCOME_FAILED, "state refused final covered stop step");
            }
            return new StepResult(action, OUTCOME_UNSUPPORTED_STEP, "unknown action");
        } catch (Throwable t) {
            return fail(action, "unexpected " + t.getClass().getSimpleName());
        }
    }

    private StepResult ok(String action, String detail) {
        return new StepResult(action, OUTCOME_OK, detail);
    }

    private StepResult fail(String action, String detail) {
        if (machine.isStarting()) machine.onStartActionFailed();
        else if (machine.isStopping() || machine.isRecovering()) machine.onStopActionFailed();
        return new StepResult(action, OUTCOME_FAILED, detail);
    }

    private StepResult refuse(String action, String detail) {
        return new StepResult(action, OUTCOME_FAILED, detail);
    }

    private StepResult handleOpaque(String action) {
        boolean wasStarting = machine.isStarting();
        boolean ok;
        try {
            ok = overlay.coverOpaque();
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) return fail(action, "overlay opaque not confirmed");
        boolean advanced = wasStarting ? machine.onStartActionSucceeded() : machine.onStopActionSucceeded();
        return advanced ? ok(action, "overlay opaque confirmed") : refuse(action, "state refused opaque confirmation");
    }

    private StepResult handleStartMediation(String action, String event, String value) {
        final String body;
        try {
            body = mediation.send(event, value);
        } catch (Throwable t) {
            return fail(action, "mediation port exception " + t.getClass().getSimpleName());
        }
        MediationYieldResponsePolicy.Outcome o = MediationYieldResponsePolicy.evaluate(body, event, value);
        if (!o.dispatchAccepted) return fail(action, "dispatch not accepted: " + o.reason);
        if (!peerObserved(event, value)) return fail(action, "local dispatch accepted but peer effect not independently observed");
        return machine.onStartActionSucceeded() ? ok(action, "dispatch+peer confirmed") : refuse(action, "state refused start mediation success");
    }

    private StepResult handleStopMediation(String action, String event, String value) {
        final String body;
        try {
            body = mediation.send(event, value);
        } catch (Throwable t) {
            return fail(action, "mediation port exception " + t.getClass().getSimpleName());
        }
        MediationYieldResponsePolicy.Outcome o = MediationYieldResponsePolicy.evaluate(body, event, value);
        if (!o.dispatchAccepted) return fail(action, "restore dispatch not accepted: " + o.reason);
        if (!peerObserved(event, value)) return fail(action, "restore dispatched but peer effect not independently observed");
        return machine.onStopActionSucceeded() ? ok(action, "restore dispatch+peer confirmed") : refuse(action, "state refused restore success");
    }

    private boolean peerObserved(String event, String value) {
        try {
            return peer.isEffectObserved(Integer.parseInt(event), Integer.parseInt(value));
        } catch (Throwable t) {
            return false;
        }
    }

    private StepResult handleAmStart(String action, String command) {
        final String body;
        try {
            body = exec.exec(command, MapCoopCommandPolicy.DEFAULT_TIMEOUT_MS);
        } catch (Throwable t) {
            return fail(action, "exec port exception " + t.getClass().getSimpleName());
        }
        MapCoopCommandPolicy.ExecOutcome o = MapCoopCommandPolicy.parseExecResponse(body);
        if (!MapCoopCommandPolicy.amStartAcceptedFromExec(body)) {
            String err = o.accepted ? String.valueOf(MapCoopCommandPolicy.amStartError(o.out)) : o.reason;
            return fail(action, "am start not accepted: " + err);
        }
        return machine.onStartActionSucceeded() ? ok(action, "am start accepted via " + o.channel) : refuse(action, "state refused am start success");
    }

    private StepResult handleDumpsys(String action) {
        final String body;
        try {
            body = exec.exec(MapCoopCommandPolicy.CMD_DUMPSYS, MapCoopCommandPolicy.DEFAULT_TIMEOUT_MS);
        } catch (Throwable t) {
            return fail(action, "exec port exception " + t.getClass().getSimpleName());
        }
        MapCoopCommandPolicy.ExecOutcome o = MapCoopCommandPolicy.parseExecResponse(body);
        boolean main = o.accepted && MapCoopCommandPolicy.dumpsysShowsMarker(o.out, MapCoopCommandPolicy.MAIN_MARKER, MapCoopCommandPolicy.MAIN_DISPLAY);
        boolean second = o.accepted && MapCoopCommandPolicy.dumpsysShowsMarker(o.out, MapCoopCommandPolicy.SECOND_MARKER, MapCoopCommandPolicy.SECOND_DISPLAY);
        if (!machine.submitDirectVerification(main, second)) return refuse(action, "state refused verification result");
        if (main && second) return ok(action, "verified Main@0 + SecondActivity@2 via " + o.channel);
        return new StepResult(action, OUTCOME_FAILED,
                "verification failed: exec=" + o.reason + " main@0=" + main + " second@2=" + second);
    }

    private StepResult handleCutout(String action) {
        // 注意：打洞动作发生在 STARTING 的 SET_MAP_CUTOUT_RIGHT 步骤，而 machine.activeCutout()
        // 只在成功进入 ACTIVE 后才返回矩形。这里必须用同一套 MapCutoutPolicy/MapCoopFlowPolicy
        // 双证据门校验“待应用”的矩形；overlay apply 成功并推进状态机后才算 ACTIVE。
        int[] rect = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, SCREEN[0], SCREEN[1]);
        if (!MapCoopFlowPolicy.canSetCutout(machine.isYieldConfirmed(), machine.isDirectVerified(), rect, SCREEN[0], SCREEN[1])) {
            return fail(action, "dual evidence gate refused pending cutout");
        }
        boolean applied;
        try {
            applied = overlay.applyCutout(rect.clone());
        } catch (Throwable t) {
            applied = false;
        }
        if (!applied) return fail(action, "overlay cutout apply failed");
        return machine.onStartActionSucceeded() ? ok(action, "cutout applied") : refuse(action, "state refused cutout success");
    }

    private StepResult handleClearCutout(String action) {
        boolean cleared;
        try {
            cleared = overlay.clearCutout();
        } catch (Throwable t) {
            cleared = false;
        }
        if (!cleared) return fail(action, "overlay clear cutout failed");
        return machine.onStopActionSucceeded() ? ok(action, "cutout cleared") : refuse(action, "state refused clear cutout success");
    }
}
