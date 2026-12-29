package com.c11.cartool.dashboard;

/**
 * v1.19 text.minTextSize 自适应字号策略（纯 Java，可离线单测）。
 * 当 maxWidth>0 且 minTextSize>0、原字号超宽时，在 [minTextSize, size] 内寻找仍能容纳文本的最大字号；
 * 最小字号仍超宽则返回 minTextSize，由绘制方继续省略。未启用或原字号已适配时保持不变。
 * 测量宽度须随字号单调不减。
 */
public final class TextFitPolicy {
    public static final float MIN_ALLOWED = 8f;
    public static final float MAX_ALLOWED = 512f;
    private static final int ITERATIONS = 14;

    public interface Measure {
        float widthAt(float textSize);
    }

    private TextFitPolicy() { }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** @param minTextSize 0/未设置表示关闭；正数按规范钳制到 [8, size]。 */
    public static float fitSize(float size, float minTextSize, float maxWidth, Measure measure) {
        float s = clamp(size, 1f, MAX_ALLOWED);
        if (!(maxWidth > 0f) || !(minTextSize > 0f) || measure == null) return s;
        float mn = clamp(minTextSize, MIN_ALLOWED, s);
        if (!(mn < s) || measure.widthAt(s) <= maxWidth) return s;
        if (!(measure.widthAt(mn) <= maxWidth)) return mn;
        float lo = mn, hi = s;
        for (int i = 0; i < ITERATIONS; i++) {
            float mid = (lo + hi) * 0.5f;
            if (measure.widthAt(mid) <= maxWidth) lo = mid; else hi = mid;
        }
        return lo;
    }
}
