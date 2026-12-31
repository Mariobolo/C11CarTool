package com.c11.cartool.dashboard;

/**
 * 水体的屏幕覆盖率与左右留空规则，纯 Java；规则由主题读取器传入，JVM 不依赖 Android。
 * 全宽主题从 0 到 W 绘制，以屏幕底边为闭合边界；不旋转水体矩形。
 * 留空主题只用同一液面场裁剪出两条侧栏。alphaAt 是水体本身的覆盖，不含主题蒙版或文字。
 * 0.10.15 起留空主题的中央透明区严格 ≥70%：单侧水栏最宽 15%（307.2/2048），
 * 只贴屏幕外缘向中央羽化；主题声明更大的侧栏会被夹紧，旧满铺主题不受影响。
 */
final class WaterLayout {
    static final float WIDTH = 2048f;
    static final float HEIGHT = 768f;
    /** 单侧水栏上下限；上限保证中央留空 ≥70%。 */
    static final float SIDE_MIN = 180f;
    static final float SIDE_MAX = WIDTH * 0.15f;
    static final float SIDE_DEFAULT = 288f;
    static final float CLEAR_CENTER_MIN_RATIO = 0.70f;

    final boolean clearCenter;
    final float leftEdge;
    final float leftStart;
    final float rightStart;
    final float rightEdge;
    final float leftSolid;
    final float rightSolid;

    private WaterLayout(boolean clearCenter, float leftEdge, float leftStart, float rightStart, float rightEdge) {
        this.clearCenter = clearCenter;
        this.leftEdge = leftEdge;
        this.leftStart = leftStart;
        this.rightStart = rightStart;
        this.rightEdge = rightEdge;
        float mid = (leftStart + rightStart) * 0.5f;
        float solidLeft = leftEdge + (leftStart - leftEdge) * 0.30f;
        float solidRight = rightEdge - (rightEdge - rightStart) * 0.30f;
        if (solidLeft > mid) solidLeft = mid;
        if (solidRight < solidLeft) solidRight = solidLeft;
        this.leftSolid = solidLeft;
        this.rightSolid = solidRight;
    }

    static WaterLayout full() { return new WaterLayout(false, 0f, 0f, WIDTH, WIDTH); }

    /** 两条不重叠的等宽侧栏；中央区间 [leftStart,rightStart) 完全透明，宽度 ≥70%。 */
    static WaterLayout sides(float width) {
        float w = Float.isFinite(width) ? Math.min(SIDE_MAX, Math.max(SIDE_MIN, width)) : SIDE_DEFAULT;
        return new WaterLayout(true, 0f, w, WIDTH - w, WIDTH);
    }

    /** 中央透明区占比（0..1）；满铺主题为 0。 */
    float clearCenterRatio() {
        return clearCenter ? (rightStart - leftStart) / WIDTH : 0f;
    }

    /**
     * 水体本身 alpha，连续、无负值。满铺恒为 1；侧栏从实到透明先缓后快（smoothstep），
     * 与原 gl/gr 由 42/58% 向中央显隐的渐变一致，但只作用于水层，不删除原蒙版与信息层。
     */
    float alphaAt(float x) {
        if (!clearCenter || !Float.isFinite(x)) return clearCenter ? 0f : 1f;
        if (x >= leftStart && x <= rightStart) return 0f;
        float u = x < leftStart
                ? (leftStart > leftEdge ? clamp01((leftStart - x) / (leftStart - leftEdge)) : 0f)
                : (rightEdge > rightStart ? clamp01((x - rightStart) / (rightEdge - rightStart)) : 0f);
        return u * u * (3f - 2f * u);
    }

    /** 一侧的实端（不透明边缘）与向中央的透明端，均为屏幕逻辑横坐标。 */
    final class Span {
        final float start, end;
        private Span(float start, float end) { this.start = start; this.end = end; }
        /** 在保留完整液面曲线的前提下，光效自然收束于此端的有效水平张角。 */
        float bounds(float x, float extent) { return Math.abs(x - (start + end) * 0.5f) <= extent * 0.5f ? 1f : 0f; }
    }

    /** side=0 左栏、1 右栏；未知值返回 null。左右两栏伸出画布的外缘不参与绘制。 */
    Span side(int side) {
        if (side != 0 && side != 1) return null;
        if (!clearCenter) return new Span(0f, WIDTH);
        float x0 = side == 0 ? Math.max(0f, leftEdge) : Math.min(WIDTH, rightStart);
        float x1 = side == 0 ? Math.min(WIDTH, leftStart) : Math.min(WIDTH, rightEdge);
        return x1 > x0 && x1 > 0f && x0 < WIDTH ? new Span(x0, x1) : null;
    }

    /** 由主题读取器传入 mode 和 sideWidth；旧主题/缺字段/非 sides 默认满铺，侧栏宽度有上下限。 */
    static WaterLayout forLayer(boolean sides, double width) {
        return sides ? sides((float) width) : full();
    }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }
}
