package com.c11.cartool.dashboard;

/**
 * 水箱表层流场：视觉近似，不是液位/姿态传感器或车辆物理模型。
 * 驻车只有小幅往复盘桓；转向的倾角建立横向流，带阻尼的二阶响应保留短时余流。
 * 波峰、波带和碎光都随同一个位移场前进，持续转弯时整片流向低侧。
 * 纯 Java，时间步长和方向可离线复现。
 */
final class WaterMotion {
    static final double FLOW_GAIN_PX_S = 300.0;
    static final double IDLE_SLOSH_PX = 42.0;
    static final double IDLE_RATE_RAD_S = 1.05;
    static final double MAX_TILT_DEG = 34.0;
    /** 满偏（±34°）时水面在屏幕左右边缘相对中心的升降像素；中央水位不随倾斜改变。 */
    static final double BANK_EDGE_PX = 64.0;
    private static final double STIFFNESS = 120.0;
    private static final double DAMPING = 14.0;
    private static final double MAX_STEP_MS = 80.0;

    private double current;
    private double velocity;
    private double flowTravel;
    private double elapsedMs;

    /** @param dtMs 距上帧的毫秒数；dtMs=0不推进，超长停顿截到80ms，负值不倒退。 */
    void step(double dtMs, double tiltDeg) {
        double dt = Math.max(0.0, Math.min(MAX_STEP_MS, dtMs)) / 1000.0;
        double target = Math.max(-1.0, Math.min(1.0, tiltDeg / MAX_TILT_DEG));
        if (dt > 0.0) {
            double accel = (target - current) * STIFFNESS - velocity * DAMPING;
            velocity += accel * dt;
            current += velocity * dt;
            flowTravel += current * FLOW_GAIN_PX_S * dt;
            elapsedMs += dt * 1000.0;
        }
    }

    /** 归一化转向流速：正=向右（低侧），负=向左（低侧）；包含回正时的短暂余流。 */
    double current() { return current; }
    /** 表层总位移（正=向右），由驻车小幅往复和转向定向流动叠加。 */
    double travelPx() {
        return flowTravel + IDLE_SLOSH_PX * Math.sin(elapsedMs / 1000.0 * IDLE_RATE_RAD_S);
    }
    /** 转向造成的净位移，不含驻车小幅往复盘桓。 */
    double flowTravelPx() { return flowTravel; }
    /** 水面已走的动画时间；暂停或帧间隔为零时不推进。 */
    double elapsedMs() { return elapsedMs; }
    /** 经弹簧平滑后的视觉倾斜角（度）：正=右转→右侧水位更低（屏幕 y 更大）、左侧更高；负相反。 */
    double bankDeg() { return current * MAX_TILT_DEG; }

    /**
     * 主水线高度，逻辑坐标（2048×768）。只用两条主波，去除此前的四条高频叠加，
     * 随 travelPx 向右/左行进；幅度比初版收敛，水面读起来是平静水体。
     */
    static double surfaceY(double x, double levelY, double travelPx) {
        return surfaceY(x, levelY, travelPx, 0.0);
    }

    /**
     * 带真实倾斜的水面高度。tiltDeg 为视觉倾斜角（正=右转→右侧低、左侧高；负反之），
     * 夹在 ±MAX_TILT_DEG；中心 x=W/2 处偏移恒为 0，左右边缘各升降 BANK_EDGE_PX，
     * 中间按 x 线性过渡，因此是一条连续斜线而不是整块旋转矩形。波形仍叠加在同一水面上。
     */
    static double surfaceY(double x, double levelY, double travelPx, double tiltDeg) {
        double u = x - travelPx;
        return levelY + bankOffsetPx(x, tiltDeg)
                + 4.2 * Math.sin(u * 0.0108 + 0.2)
                + 2.2 * Math.sin(u * 0.0191 + 1.8);
    }

    /** 倾斜引起的水位偏移（屏幕 y 增量）：中心为 0，正倾斜右缘为正（更低），负倾斜左缘为正（更低）。 */
    static double bankOffsetPx(double x, double tiltDeg) {
        if (Double.isNaN(tiltDeg) || Double.isInfinite(tiltDeg)) tiltDeg = 0.0;
        if (Double.isNaN(x) || Double.isInfinite(x)) return 0.0;
        double t = Math.max(-1.0, Math.min(1.0, tiltDeg / MAX_TILT_DEG));
        double nx = (x - WaterLayout.WIDTH * 0.5) / (WaterLayout.WIDTH * 0.5); // -1..1（越界线性外推，调用方只画屏内）
        return t * BANK_EDGE_PX * nx;
    }

    /** 水下第 layer(0..1) 两条折光带；各层同向、不等速，形成柔和层间错动。越界索引收敛到有效层。 */
    static double innerY(double x, double levelY, double travelPx, int layer) {
        layer = layer < 0 ? 0 : Math.min(1, layer);
        final double[] depths = {22.0, 58.0};
        final double[] follow = {1.08, 0.92};
        final double[] freq = {0.0115, 0.0180};
        final double[] amp = {4.2, 4.8};
        final double[] phase = {0.3, 1.7};
        double u = x - travelPx * follow[layer];
        return levelY + depths[layer]
                + amp[layer] * Math.sin(u * freq[layer] + phase[layer])
                + amp[layer] * 0.22 * Math.sin(u * 0.0052 + phase[layer] * 1.3);
    }
}
