package com.c11.cartool.dashboard;

/**
 * 背景水面高度映射（纯 Java，可离线单测）。
 *
 * <p>0.10.31 起水位高度直接等于电池百分比：0% 在屏底、100% 在屏顶。
 * 旧版 0.22 + 0.66 × 百分比只是把水位压缩到屏高 22%..88%，与电量读数不一致，已废弃。
 * 电量取协议规范的有效 0..100 百分比并按显示精度四舍五入；未知/越界仍用 50% 中性水位。</p>
 */
final class WaterLevelPolicy {
    /** 未知电量时的中性水位（屏高一半）。 */
    static final float UNKNOWN_RATIO = 0.5f;

    private WaterLevelPolicy() { }

    /** 水位占屏高的比例 0..1：电池 0..100% 直接对应 0..1；未知返回 0.5。 */
    static float heightRatio(Object socRaw) {
        Double pct = SteeringHorizonPolicy.percent(socRaw);
        if (pct == null) return UNKNOWN_RATIO;
        int soc = (int) Math.round(pct);
        return Math.max(0f, Math.min(1f, soc / 100f));
    }

    /** 水面中心线 y 坐标（屏高 height；0=屏顶，height=屏底）。 */
    static float levelY(float height, Object socRaw) {
        return height * (1f - heightRatio(socRaw));
    }
}
