package com.c11.dvr.rec;

/**
 * [0.1.0-rc.7 S0] C11Dvr 自研哨兵状态机（纯 Java，无 Android 依赖，便于单测）。
 * 不依赖原车 GuardService/MMI；默认关闭；未知输入一律 fail-closed（不布防）。
 * 注意：S0 仅提供状态机，尚未接入 RecordService；实际布防/录像由后续 S1 接线。
 */
public final class SentrySession {
    public enum State { OFF, IDLE, ARMED, ACTIVE, FAULT }
    public interface Listener { void onState(State from, State to, String reason); }

    public static final long ARM_DEBOUNCE_MS = 3000L;
    public static final long EVENT_HOLD_MS = 30000L;
    public static final double PARK_SPEED_KMH = 0.5;
    public static final double MOTION_TRIGGER = 0.35;

    private State state = State.OFF;
    private Listener listener;
    private boolean userEnabled = false;
    private boolean parkedOk = false;
    private long parkedSince = -1L;
    private long lastMotionAt = -1L;

    public SentrySession() { }
    public void setListener(Listener l) { listener = l; }
    public State state() { return state; }
    public boolean isUserEnabled() { return userEnabled; }
    public boolean isArmedOrActive() { return state == State.ARMED || state == State.ACTIVE; }

    private void transition(State to, String reason) {
        if (state == to) return;
        State from = state; state = to;
        Listener l = listener;
        if (l != null) { try { l.onState(from, to, reason); } catch (Throwable ignored) { } }
    }

    /** 用户总开关（默认 false）。关闭立即撤防并退出事件。 */
    public synchronized void setUserEnabled(boolean enabled) {
        userEnabled = enabled;
        if (!enabled) { parkedOk = false; parkedSince = -1L; lastMotionAt = -1L; transition(State.OFF, "user disabled"); }
        else if (state == State.OFF) transition(State.IDLE, "user enabled");
    }

    /**
     * 更新车辆输入。所有 known 必须为 true 且条件满足才算驻车；任一未知/不满足 → 不布防/立即撤防。
     * @param parkedGear 档位为 P 或 N（由调用方按可靠档位源判定；P 无 raw 时不要伪造）
     * @param accKnown/accOn ACC 状态（未知 fail-closed）
     */
    public synchronized void updateInputs(long nowMs, boolean lockedKnown, boolean locked,
                                          boolean gearKnown, boolean parkedGear,
                                          boolean speedKnown, double speedKmh,
                                          boolean accKnown, boolean accOn) {
        if (!userEnabled) { transition(State.OFF, "disabled"); return; }
        if (state == State.FAULT) { return; } // 等待 onStorage(true) 恢复
        boolean ok = lockedKnown && locked && gearKnown && parkedGear
                && speedKnown && speedKmh >= 0 && speedKmh <= PARK_SPEED_KMH
                && accKnown && !accOn;
        if (ok) {
            if (parkedSince < 0) parkedSince = nowMs;
        } else {
            parkedSince = -1L;
            if (state == State.ARMED || state == State.ACTIVE) {
                lastMotionAt = -1L;
                transition(State.IDLE, "vehicle input not parked/locked/acc -> disarm");
            }
            return;
        }
        if (state == State.IDLE && nowMs - parkedSince >= ARM_DEBOUNCE_MS) {
            transition(State.ARMED, "parked+locked debounce ok");
        } else if (state == State.ACTIVE && nowMs - lastMotionAt >= EVENT_HOLD_MS) {
            lastMotionAt = -1L;
            transition(State.ARMED, "event hold expired");
        }
    }

    /** 移动/震动检测回调（score 0..1）；仅 ARMED 时触发事件，ACTIVE 时续期。 */
    public synchronized void onMotion(long nowMs, double score) {
        if (!userEnabled || state == State.FAULT) return;
        if (score < MOTION_TRIGGER) return;
        if (state == State.ARMED) {
            lastMotionAt = nowMs;
            transition(State.ACTIVE, "motion trigger score=" + score);
        } else if (state == State.ACTIVE) {
            lastMotionAt = nowMs;
        }
    }

    /** 周期 tick：处理防抖到点/事件冷却；不产生副作用（由调用方根据状态启停录制）。 */
    public synchronized void tick(long nowMs) {
        if (!userEnabled) return;
        if (state == State.FAULT) return;
        if (state == State.IDLE && parkedSince >= 0 && nowMs - parkedSince >= ARM_DEBOUNCE_MS) {
            transition(State.ARMED, "debounce elapsed");
        } else if (state == State.ACTIVE && lastMotionAt >= 0 && nowMs - lastMotionAt >= EVENT_HOLD_MS) {
            lastMotionAt = -1L;
            transition(State.ARMED, "event hold expired");
        }
    }

    /** 存储状态：不可用 → FAULT（不降级写内部）；恢复且仍满足条件 → IDLE 重新防抖。 */
    public synchronized void onStorage(boolean ok, String reason) {
        if (!ok) {
            parkedSince = -1L; lastMotionAt = -1L;
            transition(State.FAULT, "storage unavailable: " + (reason == null ? "" : reason));
            return;
        }
        if (state == State.FAULT) {
            parkedSince = -1L; lastMotionAt = -1L;
            transition(userEnabled ? State.IDLE : State.OFF, "storage ok");
        }
    }

    /** 仅供单测/诊断重置。 */
    public synchronized void reset() {
        parkedOk = false; parkedSince = -1L; lastMotionAt = -1L;
        userEnabled = false; transition(State.OFF, "reset");
    }
}
