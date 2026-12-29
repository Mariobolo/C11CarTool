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

    /** 主水线高度，逻辑坐标（2048×768）；各波长叠加，随 travelPx 向右/左行进。 */
    static double surfaceY(double x, double levelY, double travelPx) {
        double u = x - travelPx;
        return levelY
                + 10.5 * Math.sin(u * 0.0139 + 0.2)
                + 5.0 * Math.sin(u * 0.0271 + 1.8)
                + 2.7 * Math.sin(u * 0.0490 + 0.5)
                + 1.6 * Math.sin(u * 0.0057 - 0.9);
    }

    /** 水下第 layer(0..3) 条折光带；各层同向、不等速，形成层间错动。 */
    static double innerY(double x, double levelY, double travelPx, int layer) {
        final double[] depths = {20.0, 44.0, 76.0, 112.0};
        final double[] follow = {1.12, 0.91, 0.76, 1.24};
        final double[] freq = {0.0144, 0.0240, 0.0360, 0.0190};
        final double[] amp = {5.5, 7.2, 4.1, 6.2};
        final double[] phase = {0.3, 1.7, 2.5, 4.1};
        double u = x - travelPx * follow[layer];
        return levelY + depths[layer]
                + amp[layer] * Math.sin(u * freq[layer] + phase[layer])
                + amp[layer] * 0.32 * Math.sin(u * 0.0073 + phase[layer] * 1.3);
    }
}
