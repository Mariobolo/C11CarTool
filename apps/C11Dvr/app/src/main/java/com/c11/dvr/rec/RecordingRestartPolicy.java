package com.c11.dvr.rec;

/**
 * [0.1.0-rc.17 M2-fix] 录制自动重启预算状态机（纯 Java，无 Android 依赖）。
 *
 * <p>修复原 RecordService 的缺陷：doStopWork 先把 restartPending=false 再投递
 * autoRestartRunnable，runnable 又检查 !restartPending 直接返回，导致自动重启永不执行。
 * 本类用两个明确状态区分：</p>
 * <ul>
 *   <li>{@code pending}：看门狗/底层错误已请求重启，等待停止收尾完成；</li>
 *   <li>{@code scheduled}：收尾完成且预算允许，已批准在延迟后启动一次重启。</li>
 * </ul>
 *
 * <p>规则：只有 requestRestart() 后才能 completeStop() 批准；总预算默认 3 次；
 * reset() 由显式开始/用户 STOP/ACC OFF/启动失败/销毁调用，清空 pending+scheduled+计数；
 * destroyed 时 completeStop 绝不再批准。</p>
 */
public final class RecordingRestartPolicy {
    private final int maxRestarts;
    private int count;
    private boolean pending;
    private boolean scheduled;

    public RecordingRestartPolicy(int maxRestarts) {
        this.maxRestarts = Math.max(0, maxRestarts);
    }

    public synchronized int maxRestarts() { return maxRestarts; }
    public synchronized int count() { return count; }
    public synchronized boolean hasPending() { return pending; }
    public synchronized boolean isScheduled() { return scheduled; }

    /** 看门狗/底层错误：请求一次自动重启（若已批准待执行则不改变）。 */
    public synchronized void requestRestart() {
        if (!scheduled) pending = true;
    }

    /** 停止收尾完成：消费 pending，预算允许则计数 +1 并标记 scheduled，返回 true。 */
    public synchronized boolean completeStop(boolean destroyed) {
        if (!pending) return false;
        pending = false;
        if (destroyed || count >= maxRestarts) return false;
        count++;
        scheduled = true;
        return true;
    }

    /** 延迟重启 runnable 到点：一次性取走 scheduled 批准；没有则返回 false（不启动）。 */
    public synchronized boolean takeScheduled() {
        if (!scheduled) return false;
        scheduled = false;
        return true;
    }

    /** 取消待执行/待收尾重启并清零预算（显式 STOP/ACC OFF/新显式启动/销毁）。 */
    public synchronized void reset() {
        pending = false;
        scheduled = false;
        count = 0;
    }

    /** 只取消尚未执行的批准，不改变已用预算（供需要保留计数的场景）。 */
    public synchronized void cancelScheduled() {
        pending = false;
        scheduled = false;
    }
}
