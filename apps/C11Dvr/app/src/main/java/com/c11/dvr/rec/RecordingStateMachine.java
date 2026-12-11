package com.c11.cartool.rec;

/**
 * 录制状态机（[v0.3.37]）。
 *
 * <h3>需求</h3>
 * <ul>
 *   <li><b>强制目录选择</b>：未选择保存目录时禁止开始录制</li>
 *   <li>开始 / 暂停按钮；开机自动录制开关（可永久关闭/开启）</li>
 *   <li>选择目录前默认停止录制（安全默认）</li>
 *   <li><b>异常闪烁 → 临时详细录制</b>，直到画面稳定</li>
 * </ul>
 *
 * <h3>纯 Java 状态机，可 PC 自测</h3>
 */
public final class RecordingStateMachine {

    /** 状态 */
    public enum State {
        /** 未选择目录，无法录制 */
        NO_DIR,
        /** 空闲（可开始） */
        IDLE,
        /** 正在录制 */
        RECORDING,
        /** 暂停 */
        PAUSED,
        /** 因空间不足停止 */
        STOPPED_NO_SPACE
    }

    /** 录制模式 */
    public enum Mode {
        /** 常规录制 */
        NORMAL,
        /** 详细录制（异常闪烁时临时启用） */
        DETAILED
    }

    /** 状态变化回调（供 UI 更新） */
    public interface Listener {
        void onStateChanged(State state, Mode mode, String reason);
    }

    // ── 配置（由外部注入/持久化） ──
    private volatile boolean dirSelected = false;
    private volatile boolean autoStartOnBoot = false;
    private volatile int quotaPercent = RecordingQuotaManager.DEFAULT_PERCENT;

    // ── 运行时状态 ──
    private State state = State.NO_DIR;
    private Mode mode = Mode.NORMAL;
    /** 异常闪烁开始时间，0=无异常 */
    private long anomalyStartMs = 0;
    /** 画面稳定起始时间，0=未开始判定 */
    private long stableStartMs = 0;

    private Listener listener;

    /** 异常持续多久后进入详细录制 */
    public static final long ANOMALY_TRIGGER_MS = 1000;
    /** 画面稳定持续多久后退出详细录制 */
    public static final long STABLE_EXIT_MS = 10_000;

    public void setListener(Listener l) { this.listener = l; }

    // ══════════════════════════════════════════════════════════
    // 配置
    // ══════════════════════════════════════════════════════════

    /** 设置是否已选择保存目录（关键：未选择时禁止录制） */
    public void setDirSelected(boolean selected) {
        this.dirSelected = selected;
        if (!selected && isActive()) {
            // 目录失效 → 立即停止（安全）
            setState(State.NO_DIR, "保存目录不可用，录制已停止");
        } else if (selected && state == State.NO_DIR) {
            setState(State.IDLE, "目录已选择，可以开始录制");
        }
    }

    public boolean isDirSelected() { return dirSelected; }

    /** 开机自动录制开关 */
    public void setAutoStartOnBoot(boolean on) {
        this.autoStartOnBoot = on;
    }

    public boolean isAutoStartOnBoot() { return autoStartOnBoot; }

    /** 配额比例（50~90，越界自动归一化） */
    public void setQuotaPercent(int p) {
        this.quotaPercent = Math.max(RecordingQuotaManager.MIN_PERCENT,
                Math.min(RecordingQuotaManager.MAX_PERCENT, p));
    }

    public int getQuotaPercent() { return quotaPercent; }

    // ══════════════════════════════════════════════════════════
    // 用户操作
    // ══════════════════════════════════════════════════════════

    /**
     * 开始录制。
     * @return 是否成功开始（未选目录/空间不足时返回 false）
     */
    public boolean start() {
        if (!dirSelected) {
            setState(State.NO_DIR, "请先选择保存目录");
            return false;
        }
        if (state == State.STOPPED_NO_SPACE) {
            setState(State.STOPPED_NO_SPACE, "空间不足，请清理后重试");
            return false;
        }
        setState(State.RECORDING, "开始录制");
        return true;
    }

    /** 暂停 */
    public void pause() {
        if (state == State.RECORDING) {
            setState(State.PAUSED, "已暂停");
        }
    }

    /** 恢复 */
    public void resume() {
        if (state == State.PAUSED) {
            setState(State.RECORDING, "继续录制");
        }
    }

    /** 停止 */
    public void stop() {
        if (isActive()) {
            setState(dirSelected ? State.IDLE : State.NO_DIR, "已停止");
        }
    }

    /** 空间不足时由配额管理器调用 */
    public void onNoSpace(String reason) {
        setState(State.STOPPED_NO_SPACE, reason);
    }

    /** 开机时调用：按 autoStartOnBoot 决定是否自动开始 */
    public void onBoot() {
        if (!dirSelected) {
            setState(State.NO_DIR, "未选择目录，开机不自动录制");
            return;
        }
        if (autoStartOnBoot) {
            start();
        } else {
            setState(State.IDLE, "开机自动录制已关闭");
        }
    }

    // ══════════════════════════════════════════════════════════
    // 异常闪烁 → 详细录制
    // ══════════════════════════════════════════════════════════

    /**
     * 每帧调用：传入当前帧是否"异常"（亮度突变/撕裂/持续噪声）。
     *
     * @param abnormal 本帧是否异常
     * @param nowMs    当前时间
     */
    public void onFrame(boolean abnormal, long nowMs) {
        if (state != State.RECORDING) return;

        if (abnormal) {
            stableStartMs = 0;
            if (anomalyStartMs == 0) {
                anomalyStartMs = nowMs;
            } else if (nowMs - anomalyStartMs >= ANOMALY_TRIGGER_MS
                    && mode != Mode.DETAILED) {
                // 持续异常 → 切详细录制
                mode = Mode.DETAILED;
                setState(State.RECORDING, "检测到画面异常，切换详细录制");
            }
        } else {
            anomalyStartMs = 0;
            if (mode == Mode.DETAILED) {
                if (stableStartMs == 0) {
                    stableStartMs = nowMs;
                } else if (nowMs - stableStartMs >= STABLE_EXIT_MS) {
                    // 稳定足够久 → 恢复常规
                    mode = Mode.NORMAL;
                    stableStartMs = 0;
                    setState(State.RECORDING, "画面已稳定，恢复常规录制");
                }
            }
        }
    }

    /** 当前是否详细录制 */
    public boolean isDetailed() { return mode == Mode.DETAILED; }

    public State getState() { return state; }

    public Mode getMode() { return mode; }

    public boolean isActive() {
        return state == State.RECORDING || state == State.PAUSED;
    }

    /** 是否正在录制（非暂停） */
    public boolean isRecording() { return state == State.RECORDING; }

    private void setState(State s, String reason) {
        this.state = s;
        if (listener != null) {
            listener.onStateChanged(s, mode, reason);
        }
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // ── 场景1：未选目录禁止录制 ──
        RecordingStateMachine m = new RecordingStateMachine();
        check("初始状态NO_DIR", m.getState() == State.NO_DIR);
        check("未选目录不能录", !m.start());
        check("仍在NO_DIR", m.getState() == State.NO_DIR);

        // ── 场景2：选目录后可录 ──
        m.setDirSelected(true);
        check("选目录后IDLE", m.getState() == State.IDLE);
        check("可以开始", m.start());
        check("录制中", m.isRecording());

        // ── 场景3：暂停/恢复/停止 ──
        m.pause();
        check("已暂停", m.getState() == State.PAUSED);
        check("暂停不算录制中", !m.isRecording());
        check("但仍是活跃", m.isActive());
        m.resume();
        check("已恢复", m.isRecording());
        m.stop();
        check("已停止", m.getState() == State.IDLE);

        // ── 场景4：目录失效立即停止 ──
        m.start();
        m.setDirSelected(false);
        check("目录失效即停", m.getState() == State.NO_DIR);

        // ── 场景5：开机自动录制开关 ──
        RecordingStateMachine m5 = new RecordingStateMachine();
        m5.setDirSelected(true);
        m5.setAutoStartOnBoot(false);
        m5.onBoot();
        check("关闭时不自动录", m5.getState() == State.IDLE);
        m5.setAutoStartOnBoot(true);
        m5.onBoot();
        check("开启时自动录", m5.isRecording());

        // ── 场景6：未选目录开机不录 ──
        RecordingStateMachine m6 = new RecordingStateMachine();
        m6.setAutoStartOnBoot(true);
        m6.onBoot();
        check("无目录开机不录", m6.getState() == State.NO_DIR);

        // ── 场景7：异常闪烁 → 详细录制 ──
        RecordingStateMachine m7 = new RecordingStateMachine();
        m7.setDirSelected(true);
        m7.start();
        check("初始常规", !m7.isDetailed());
        // 持续异常 1.5 秒
        m7.onFrame(true, 1000);
        m7.onFrame(true, 2000);
        m7.onFrame(true, 2600);
        check("异常后详细录制", m7.isDetailed());

        // ── 场景8：画面稳定 10 秒后恢复常规 ──
        m7.onFrame(false, 3000);
        m7.onFrame(false, 8000);    // 稳定 5s，还不够
        check("5s仍详细", m7.isDetailed());
        m7.onFrame(false, 13500);   // 稳定 10.5s，恢复
        check("10s后恢复常规", !m7.isDetailed());

        // ── 场景9：短暂异常不触发详细 ──
        RecordingStateMachine m9 = new RecordingStateMachine();
        m9.setDirSelected(true);
        m9.start();
        m9.onFrame(true, 1000);
        m9.onFrame(false, 1500);    // 只异常 0.5s
        check("短暂异常不切换", !m9.isDetailed());

        // ── 场景10：配额比例归一化 ──
        RecordingStateMachine m10 = new RecordingStateMachine();
        m10.setQuotaPercent(30);
        check("比例下限50", m10.getQuotaPercent() == 50);
        m10.setQuotaPercent(200);
        check("比例上限90", m10.getQuotaPercent() == 90);
        m10.setQuotaPercent(85);
        check("合法值保留", m10.getQuotaPercent() == 85);

        // ── 场景11：空间不足停止 ──
        RecordingStateMachine m11 = new RecordingStateMachine();
        m11.setDirSelected(true);
        m11.start();
        m11.onNoSpace("空间不足");
        check("空间不足停止", m11.getState() == State.STOPPED_NO_SPACE);
        check("停止后不能再录", !m11.start());

        System.out.println("★ RecordingStateMachine 逻辑自测全部通过（24 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
