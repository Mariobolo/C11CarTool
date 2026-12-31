package com.c11.cartool.dashboard;

/**
 * 原生动效的显示门槛与互斥规则（纯 Java，可离线测试）。
 *
 * <p>速度线只在超过 30 km/h 后出现，并在 30→38 km/h 短区间渐入，避免低速蠕行时突兀出现；
 * 动能回收绿色常亮与充电特效互斥：一旦处于外部充电，回收层完全不参与绘制。</p>
 */
final class MotionFxPolicy {
    static final double SPEED_RAYS_MIN_KMH = 30.0;
    static final double SPEED_RAYS_FADE_KMH = 8.0;
    static final double REGEN_ON_KW = -0.8;

    private MotionFxPolicy() { }

    private static double num(Object o, double def) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? def : d;
        }
        return def;
    }

    private static boolean truthy(Object o) {
        return o instanceof Boolean ? ((Boolean) o) : "true".equalsIgnoreCase(String.valueOf(o));
    }

    /** 只有已知且严格大于 30 km/h 的车速才显示速度线；未知/NaN/负值/30.0 均不显示。 */
    static boolean speedRaysVisible(Object speedKmh) {
        return num(speedKmh, 0) > SPEED_RAYS_MIN_KMH;
    }

    /** 速度线强度：30 km/h 以下为 0，30→38 渐入；超速段随速度缓慢增强，回收工况略降。 */
    static double speedRayIntensity(Object speedKmh, Object powerKw) {
        double sp = num(speedKmh, 0);
        if (!(sp > SPEED_RAYS_MIN_KMH)) return 0.0;
        double ramp = Math.max(0.0, Math.min(1.0, (sp - SPEED_RAYS_MIN_KMH) / SPEED_RAYS_FADE_KMH));
        double base = Math.max(0.58, Math.min(1.0, 0.58 + sp / 125.0));
        if (num(powerKw, 0) < -1.0) base *= 0.7;
        return base * ramp;
    }

    /** 动能回收绿层：仅外部充电=false 且回收功率低于 -0.8kW 时点亮；充电时恒为 false。 */
    static boolean regenActive(Object powerKw, Object extCharging) {
        if (truthy(extCharging)) return false;
        return num(powerKw, 0) < REGEN_ON_KW;
    }

    /** 回收绿色常亮：激活期间透明度不随瞬时功率呼吸/闪烁，固定为 1（日间柔化由绘制层另乘常量）。 */
    static double regenSteadyLevel(Object powerKw, Object extCharging) {
        return regenActive(powerKw, extCharging) ? 1.0 : 0.0;
    }
}
