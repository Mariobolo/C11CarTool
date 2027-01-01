package com.c11.cartool.dashboard;

/**
 * 原生动效的显示门槛与互斥规则（纯 Java，可离线测试）。
 *
 * <p>速度线在 55 km/h 起出现（55→63 短渐入），出现后线条速度/长度/亮度仍随车速增强；
 * 动能回收绿色常亮与充电特效互斥：一旦处于外部充电，回收层完全不参与绘制；
 * 外部充电期间水池背景关闭，只显示充电动效，充电结束后恢复水池。</p>
 */
final class MotionFxPolicy {
    static final double SPEED_RAYS_MIN_KMH = 55.0;
    static final double SPEED_RAYS_FADE_KMH = 8.0;
    static final double REGEN_ON_KW = -0.8;

    private MotionFxPolicy() { }

    private static double num(Object o, double def) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? def : d;
        }
        if (o instanceof String) {
            try {
                double d = Double.parseDouble(((String) o).trim());
                return Double.isNaN(d) || Double.isInfinite(d) ? def : d;
            } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    private static boolean truthy(Object o) {
        return o instanceof Boolean ? ((Boolean) o) : "true".equalsIgnoreCase(String.valueOf(o));
    }

    /** 55 km/h（含）起显示速度线；未知/NaN/负值/54.9 均不显示。 */
    static boolean speedRaysVisible(Object speedKmh) {
        return num(speedKmh, 0) >= SPEED_RAYS_MIN_KMH;
    }

    /**
     * 速度线强度：55 km/h 以下为 0；55 起有可视线条（ramp 0.35 起步），55→63 渐入；
     * 63 以上仍随速度增强（55→175 线性到 1.0），回收工况乘 0.7。线条运动速度在绘制层另随车速提高。
     */
    static double speedRayIntensity(Object speedKmh, Object powerKw) {
        double sp = num(speedKmh, 0);
        if (!(sp >= SPEED_RAYS_MIN_KMH)) return 0.0;
        double ramp = 0.35 + 0.65 * Math.max(0.0, Math.min(1.0, (sp - SPEED_RAYS_MIN_KMH) / SPEED_RAYS_FADE_KMH));
        double base = 0.52 + 0.48 * Math.max(0.0, Math.min(1.0, (sp - SPEED_RAYS_MIN_KMH) / 120.0));
        if (num(powerKw, 0) < -1.0) base *= 0.7;
        return base * ramp;
    }

    /** 水池背景是否显示：外部充电期间关闭，充电结束恢复；未知/false 显示。 */
    static boolean waterVisible(Object extCharging) {
        return !truthy(extCharging);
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
