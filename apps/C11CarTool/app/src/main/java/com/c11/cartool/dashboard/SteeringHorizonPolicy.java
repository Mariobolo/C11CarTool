package com.c11.cartool.dashboard;

/**
 * 车机水箱背景的倾角/电量映射（纯 Java，可离线单测）。
 *
 * <p>实车标定：6106 原始角度左转为负、右转为正；转弯时车体外的水面因惯性向弯外抬升，
 * 所以左转(raw&lt;0)应让背景水平面左低右高（Canvas 逆时针），右转相反。映射只描述视觉方向与幅度，
 * 不是车辆姿态/防侧翻控制信号。</p>
 */
final class SteeringHorizonPolicy {
    /**
     * 全屏背景最大视觉倾斜（度）；主题 maxAngle=360° 时，方向盘半圈 180° 对应 23°，
     * 360°（含）以上封顶 46°。比旧版 34°/540° 更易在常规转弯时看出来。
     */
    static final double MAX_ROLL_DEG = 46.0;
    static final double ROLL_RANGE_LIMIT = 360.0;
    /**
     * 0.10.36：渐进转向响应（|turn|^0.80）。中低角度比线性更明显：90° 约 15.2°（原 11.5°），
     * 半圈 180° 约 26.4°（原 23°），满偏仍封顶 46°。仅视觉映射，不参与任何车控。
     */
    static final double RESPONSE_POWER = 0.80;

    static final class Pose {
        /** 已按实车符号映射的视觉倾角：负=左转(左低右高)，正=右转(右低左高)。 */
        final double bankDeg;

        Pose(double bankDeg) {
            this.bankDeg = bankDeg;
        }
    }

    private SteeringHorizonPolicy() { }

    /**
     * @param rawAngle 6106 原始角度（度）；null/NaN/Infinity 视为无数据回中
     * @param maxAngle 主题配置的满偏转角，至少90°；非法时回退360°
     */
    static Pose pose(Object rawAngle, double maxAngle) {
        double a = 0;
        if (rawAngle instanceof Number) {
            double d = ((Number) rawAngle).doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d)) a = d;
        }
        double range = (maxAngle >= 90 && !Double.isInfinite(maxAngle)) ? maxAngle : ROLL_RANGE_LIMIT;
        double turn = Math.max(-1, Math.min(1, a / range));
        double shaped = Math.signum(turn) * Math.pow(Math.abs(turn), RESPONSE_POWER);
        return new Pose(MAX_ROLL_DEG * shaped);
    }

    /** 电量取协议规范的有效 0..100 百分比；未知、越界保持缺失，由绘制方使用中性水位。 */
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
