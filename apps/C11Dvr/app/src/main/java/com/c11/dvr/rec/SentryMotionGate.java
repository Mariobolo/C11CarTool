package com.c11.dvr.rec;

/**
 * [0.1.0-rc.30 P0 哨兵识别] 自研块变化检测到 SentrySession 的门控适配（纯 Java）。
 *
 * <p>仅当用户启用哨兵且状态为 ARMED/ACTIVE 时参与检测；OFF/IDLE/FAULT 或无效输入一律重置检测基线并返回 false
 * （fail-closed，不放旧基线误触发）。检测器确认事件后调用 {@code session.onMotion(nowMs, 1.0)}：
 * ARMED → ACTIVE，ACTIVE 只续期。真实待机取流喂帧尚未接入；本类只做策略接线，可纯 JVM 单测。</p>
 */
public final class SentryMotionGate {
    private final SentrySession session;
    private final SentryMotionDetector detector;

    public SentryMotionGate(SentrySession session, SentryMotionDetector detector) {
        if (session == null || detector == null) throw new IllegalArgumentException("session/detector required");
        this.session = session;
        this.detector = detector;
    }

    public SentrySession session() { return session; }
    public SentryMotionDetector detector() { return detector; }

    private boolean armedForDetection() {
        SentrySession.State st = session.state();
        return session.isUserEnabled() && (st == SentrySession.State.ARMED || st == SentrySession.State.ACTIVE);
    }

    public boolean feedBlocks(byte[] blocks32x18, long nowMs) {
        if (blocks32x18 == null || blocks32x18.length < SentryMotionDetector.GRID_SIZE) return false;
        if (!armedForDetection()) { detector.reset(); return false; }
        boolean hit = detector.feedBlocks(blocks32x18, nowMs);
        if (hit) session.onMotion(nowMs, 1.0d);
        return hit;
    }

    public boolean feedLuma(byte[] luma, int width, int height, int stride, long nowMs) {
        if (luma == null || width < SentryMotionDetector.GRID_W || height < SentryMotionDetector.GRID_H || stride < width) return false;
        if (!armedForDetection()) { detector.reset(); return false; }
        boolean hit = detector.feedLuma(luma, width, height, stride, nowMs);
        if (hit) session.onMotion(nowMs, 1.0d);
        return hit;
    }

    /** 撤防/停用/销毁时清基线，避免下次布防拿旧帧比较。 */
    public void reset() { detector.reset(); }
}
