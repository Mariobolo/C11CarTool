package com.c11.cartool.rec;

/**
 * 电源状态监听器（[v0.3.41] 借鉴 OverDrive 断电保护设计）。
 *
 * <h3>背景</h3>
 * QNX Hypervisor 架构下，熄火（ACC OFF）会很快切断 Android 供电。
 * 行车记录必须在 ACC OFF 边沿【立即收尾】当前视频分片（调
 * {@link RecordingController#stop()} → SafeMp4Writer finalize），
 * 否则正在写的 .mp4.tmp 会因断电失去 moov 而无法播放。
 *
 * <h3>信号源</h3>
 * 零跑 C11 的 ACC 电源信号候选是 {@code settings global camera_acc_sts}：
 * <ul>
 *   <li>{@code 0} = ACC OFF（熄火）</li>
 *   <li>{@code 1} = ACC ON（通电）</li>
 * </ul>
 * ⚠ 值域【待实车标定】：0/1 与 ACC 状态的对应关系，需熄火/通电时各读一次确认。
 * 在标定前，本类按「0=OFF、非0=ON」的假设工作，标定后若相反，改
 * {@link #isAccOn(int)} 一处即可。
 *
 * <h3>纯 Java，可 PC 自测</h3>
 * 状态翻转判定逻辑不依赖 Android，用 main() 完整验证。
 */
public final class PowerStateWatcher {

    /** ACC 状态回调 */
    public interface Listener {
        /** ACC ON → OFF（熄火），应立即收尾录制 */
        void onAccOff();
        /** ACC OFF → ON（通电） */
        void onAccOn();
    }

    /** 状态未知（尚未读到有效值） */
    public static final int ACC_UNKNOWN = -1;
    /** ACC OFF（熄火） */
    public static final int ACC_OFF = 0;
    /** ACC ON（通电） */
    public static final int ACC_ON = 1;

    /** 翻转去抖：连续 N 次读到新状态才确认（防 settings 抖动/瞬时误读） */
    private static final int DEBOUNCE_COUNT = 2;

    private final Listener listener;
    private int lastState = ACC_UNKNOWN;
    private int pendingState = ACC_UNKNOWN;
    private int pendingCount = 0;

    public PowerStateWatcher(Listener listener) {
        this.listener = listener;
    }

    /**
     * 每轮采集调用：喂入本轮读到的 ACC 状态原始值。
     *
     * @param raw settings 里 camera_acc_sts 的整数值（-1 表示读不到）
     */
    public void feed(int raw) {
        int state = normalize(raw);
        if (state == ACC_UNKNOWN) {
            // 读不到：不改变状态，也不清 pending（等下一轮）
            return;
        }

        if (state == lastState) {
            // 与当前一致，清 pending
            pendingState = ACC_UNKNOWN;
            pendingCount = 0;
            return;
        }

        // 与当前不同：进入去抖
        if (state == pendingState) {
            pendingCount++;
            if (pendingCount >= DEBOUNCE_COUNT) {
                commit(state);
            }
        } else {
            pendingState = state;
            pendingCount = 1;
        }
    }

    /** 提交状态翻转（去抖通过） */
    private void commit(int state) {
        int old = lastState;
        lastState = state;
        pendingState = ACC_UNKNOWN;
        pendingCount = 0;
        if (listener == null) return;
        if (state == ACC_OFF && old != ACC_OFF) {
            listener.onAccOff();
        } else if (state == ACC_ON && old != ACC_ON) {
            listener.onAccOn();
        }
    }

    /** 当前状态（ACC_UNKNOWN/ACC_OFF/ACC_ON） */
    public int getState() { return lastState; }

    /** 归一化：只有 0 算 OFF，其它正数都算 ON（标定前假设；标定后改这里） */
    public static int normalize(int raw) {
        if (raw < 0) return ACC_UNKNOWN;
        return raw == 0 ? ACC_OFF : ACC_ON;
    }

    /** 是否判为 ACC ON（供外部直接判断） */
    public static boolean isAccOn(int raw) {
        return normalize(raw) == ACC_ON;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        final int[] accOffCount = {0};
        final int[] accOnCount = {0};
        PowerStateWatcher w = new PowerStateWatcher(new Listener() {
            @Override public void onAccOff() { accOffCount[0]++; }
            @Override public void onAccOn() { accOnCount[0]++; }
        });

        check("初始未知", w.getState() == ACC_UNKNOWN);

        // 首次读到 ON：去抖 2 次后确认
        w.feed(1);
        check("首次ON未确认", w.getState() == ACC_UNKNOWN);
        w.feed(1);
        check("ON去抖确认", w.getState() == ACC_ON);
        check("触发onAccOn", accOnCount[0] == 1);
        check("未触发onAccOff", accOffCount[0] == 0);

        // 读到 OFF：去抖
        w.feed(0);
        check("OFF未确认", w.getState() == ACC_ON);
        w.feed(0);
        check("OFF确认", w.getState() == ACC_OFF);
        check("触发onAccOff", accOffCount[0] == 1);

        // 抖动：OFF 后立刻回 ON（只 1 次），不应触发
        w.feed(1);
        check("抖动未确认", w.getState() == ACC_OFF);
        w.feed(1);
        check("回ON确认", w.getState() == ACC_ON);
        check("onAccOn计数2", accOnCount[0] == 2);

        // 读不到值（-1）不影响状态
        w.feed(-1);
        check("未知值不变", w.getState() == ACC_ON);

        // normalize 语义
        check("normalize 0=OFF", normalize(0) == ACC_OFF);
        check("normalize 1=ON", normalize(1) == ACC_ON);
        check("normalize 2=ON", normalize(2) == ACC_ON);
        check("normalize -1=UNKNOWN", normalize(-1) == ACC_UNKNOWN);
        check("isAccOn(1)", isAccOn(1));
        check("!isAccOn(0)", !isAccOn(0));

        System.out.println("★ PowerStateWatcher 断电收尾监听自测全部通过（16 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
