package com.c11.dvr.rec;

/**
 * [0.1.0-rc.14 S2] 待机移动检测包装（纯 Java，基于 MotionDetector）。
 * 用途：ARMED 低功耗待机时喂入低帧率帧/lumaGrid → 返回是否触发移动；不启动正式录制。
 * 真实相机取流接线（QCarCamJni 低帧率/低分辨率）待台架验证；当前离线可单测。
 */
public final class StandbyDetector {
    private final MotionDetector detector = new MotionDetector();
    private volatile long lastMotionAt = -1L;
    private volatile double lastScore = 0.0;

    public void reset() { detector.reset(); lastMotionAt = -1L; lastScore = 0.0; }
    public long lastMotionAt() { return lastMotionAt; }
    public long lastScore() { return (long) (lastScore * 100.0); }

    /** 喂入一帧原始帧（YUV/NV21 等，MotionDetector 内部按 stride 采样 luma）；返回是否触发移动。 */
    public boolean feedFrame(byte[] data, int width, int height, int stride, long nowMs) {
        boolean abnormal = detector.isAbnormal(data, width, height, stride);
        return record(abnormal, nowMs);
    }

    /** 喂入 16×16 lumaGrid（native 直写路径已有）；返回是否触发移动。 */
    public boolean feedGrid(byte[] lumaGrid, long nowMs) {
        boolean abnormal = detector.isAbnormalGrid(lumaGrid);
        return record(abnormal, nowMs);
    }

    private boolean record(boolean abnormal, long nowMs) {
        if (!abnormal) { lastScore = 0.0; return false; }
        lastMotionAt = nowMs; lastScore = 1.0; return true;
    }

    public int motionThreshold() { return detector.motionThreshold; }
    public void setMotionThreshold(int v) { detector.motionThreshold = v; }
    public int anomalyThreshold() { return detector.anomalyThreshold; }
    public void setAnomalyThreshold(int v) { detector.anomalyThreshold = v; }
}
