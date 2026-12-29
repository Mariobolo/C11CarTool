package com.c11.cartool.dashboard;

/** 方向盘内嵌 HUD 球的显示变换；输入为实际接收的转角/电量，不是车控接口。 */
final class SteeringHorizonPolicy {
    static final double MAX_ROLL_DEG = 26.0;
    static final double ROLL_RANGE_LIMIT = 540.0;
    static final double MAX_ACCEL_G = 0.32;
    static final double MAX_YAW_DEG = 3.2;

    static final class Pose {
        final double bankDeg;  // 左转正值，与旧方向盘正角约定同向
        final double vy;       // 以屏幕中心为原点的重力向下分量 g
        final double vx;
        final double visibleVx; // 仰视球面把重力投到可见的屏幕 X 轴
        final double leftToRight; // 视界中 A 到 B 的向量

        Pose(double bankDeg, double vy, double vx) {
            this.bankDeg = bankDeg;
            this.vy = vy;
            this.vx = vx;
            this.visibleVx = 0.94 * vx;
            this.leftToRight = rollOf(bankDeg - MAX_YAW_DEG);
        }
    }

    private SteeringHorizonPolicy() { }

    /** 画面绕中心顺时针滚动 θ；左低右高时曲线朝下方为负，倾斜的重力矢量方向因此取相反数。 */
    private static double rollOf(double clockwiseDeg) { return -clockwiseDeg * Math.PI / 180.0; }

    static Pose pose(Object rawAngle, double maxAngle) {
        double a = 0;
        if (rawAngle instanceof Number) {
            double d = ((Number) rawAngle).doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d)) a = d;
        }
        double range = (maxAngle >= 90 && !Double.isInfinite(maxAngle)) ? maxAngle : ROLL_RANGE_LIMIT;
        double turn = Math.max(-1, Math.min(1, a / range));
        double bank = MAX_ROLL_DEG * turn;
        double t = rollOf(bank);
        double lat = MAX_ACCEL_G * (0.45 + 0.55 * Math.abs(turn)) * turn;
        return new Pose(bank, Math.cos(t), Math.sin(t) - lat);
    }

    /** 以 SVG 球心为原点，沿角度 θ 画球，参数 r、ux/uy 由此方向确定并抵消重力，保持地心方向不变。 */
    static double gy(double theta, Pose p) { return p.vy * Math.cos(theta) - p.vx * Math.sin(theta); }
    static double gx(double theta, Pose p) { return p.vy * Math.sin(theta) + p.vx * Math.cos(theta); }

    /** 电量取协议规范的有效 0..100 百分比；未知、越界保持缺失。 */
    static Double percent(Object raw) {
        double n;
        if (raw instanceof Number) n = ((Number) raw).doubleValue();
        else if (raw instanceof String) {
            try { n = Double.parseDouble(((String) raw).trim()); }
            catch (NumberFormatException e) { return null; }
        } else return null;
        if (Double.isNaN(n) || Double.isInfinite(n) || n < 0 || n > 100) return null;
        return Double.valueOf(n);
    }
}
