package com.c11.dvr.rec;

/**
 * [0.1.0-rc.16 S3] 哨兵待机运动检测仲裁（纯 Java，无 Android 依赖）。
 *
 * <p>把 {@link StandbyDetector} 的 16×16 luma 网格运动检测接到 {@link SentrySession}：
 * 只在用户已启用且状态为 ARMED/ACTIVE 时参与检测；OFF/IDLE/FAULT 一律重置基线并返回
 * false（fail-closed，不因旧基线误触发）。命中时调用 {@code session.onMotion(nowMs, 1.0)}：
 * ARMED 会进入 ACTIVE（由 RecordService 监听器启动正式录制），ACTIVE 只续期保持。</p>
 *
 * <p>真实低功耗相机取流（ARMED 时低帧率/低分辨率）仍未接线，需台架验证；本类只提供
 * 可单测的仲裁层，调用方是 RecordService 内部待机网格注入入口。</p>
 */
public final class SentryStandbyGate {
    private final SentrySession session;
    private final StandbyDetector detector;

    public SentryStandbyGate(SentrySession session, StandbyDetector detector) {
        this.session = session;
        this.detector = detector;
    }

    public SentrySession session() { return session; }
    public StandbyDetector detector() { return detector; }

    /**
     * 喂入一帧 16×16 luma 网格（256 字节，行优先）。
     *
     * @return true 表示检测到移动且已通知 SentrySession.onMotion；false 表示忽略/未命中/无效输入
     */
    public boolean feedGrid(byte[] lumaGrid, long nowMs) {
        if (session == null || detector == null || lumaGrid == null || lumaGrid.length < 256) return false;
        SentrySession.State st = session.state();
        if (!session.isUserEnabled()
                || (st != SentrySession.State.ARMED && st != SentrySession.State.ACTIVE)) {
            detector.reset();
            return false;
        }
        boolean hit = detector.feedGrid(lumaGrid, nowMs);
        if (hit) session.onMotion(nowMs, 1.0);
        return hit;
    }

    /** 撤防/停用/销毁时重置基线，避免下次布防时拿旧帧比较。 */
    public void reset() {
        if (detector != null) detector.reset();
    }
}
