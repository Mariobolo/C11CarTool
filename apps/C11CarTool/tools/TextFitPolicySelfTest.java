package com.c11.cartool.dashboard;

/** 车友主题 v1.19 text.minTextSize 纯 JVM 策略测试（不依赖 Android/org.json/设备）。 */
public final class TextFitPolicySelfTest {
    private static int pass, fail;
    private static final TextFitPolicy.Measure LINEAR = new TextFitPolicy.Measure() {
        @Override public float widthAt(float s) { return 10f * s; }
    };

    private static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, float actual, float expected, float tol) {
        check(name + " actual=" + actual + " expected=" + expected + " tol=" + tol, Math.abs(actual - expected) <= tol);
    }

    public static void main(String[] args) {
        final int[] calls = {0};
        TextFitPolicy.Measure counting = new TextFitPolicy.Measure() {
            @Override public float widthAt(float s) { calls[0]++; return 10f * s; }
        };
        near("min=0 (off) keeps original size even when overflowing", TextFitPolicy.fitSize(20f, 0f, 50f, LINEAR), 20f, 0f);
        near("no maxWidth keeps original size even with min set", TextFitPolicy.fitSize(20f, 12f, 0f, LINEAR), 20f, 0f);
        near("negative maxWidth keeps original size", TextFitPolicy.fitSize(20f, 12f, -5f, LINEAR), 20f, 0f);
        near("already fits keeps original size", TextFitPolicy.fitSize(20f, 12f, 250f, counting), 20f, 0f);
        check("already fits measured once, no binary search", calls[0] == 1);
        near("exact fit at original size keeps it", TextFitPolicy.fitSize(20f, 12f, 200f, LINEAR), 20f, 0f);
        near("NaN maxWidth treated as disabled", TextFitPolicy.fitSize(20f, 12f, Float.NaN, LINEAR), 20f, 0f);
        near("shrinks to largest fitting size (15)", TextFitPolicy.fitSize(20f, 12f, 150f, LINEAR), 15f, 0.01f);
        near("shrinks to maxWidth exactly, no ellipsis (12)", TextFitPolicy.fitSize(20f, 12f, 120f, LINEAR), 12f, 0.001f);
        near("minTextSize below 8 clamped to 8", TextFitPolicy.fitSize(20f, 2f, 100f, LINEAR), 10f, 0.01f);
        near("minTextSize above size clamped to size", TextFitPolicy.fitSize(20f, 30f, 100f, LINEAR), 20f, 0f);
        near("still overflowing at min returns min (renderer ellipsizes)", TextFitPolicy.fitSize(20f, 12f, 50f, LINEAR), 12f, 0f);
        near("tiny min still overflowing returns min", TextFitPolicy.fitSize(12f, 8f, 10f, LINEAR), 8f, 0f);
        near("min equal to size no shrink", TextFitPolicy.fitSize(16f, 16f, 10f, LINEAR), 16f, 0f);
        near("size above 512 clamped to 512", TextFitPolicy.fitSize(1000f, 12f, 10000f, LINEAR), 512f, 0f);
        near("size below 1 clamped to 1", TextFitPolicy.fitSize(0.2f, 0f, 100f, LINEAR), 1f, 0f);
        final TextFitPolicy.Measure affine = new TextFitPolicy.Measure() {
            @Override public float widthAt(float s) { return 7.5f * s + 25f; }
        };
        // (200-25)/7.5 = 23.3333...
        near("affine font measure converges to threshold", TextFitPolicy.fitSize(40f, 8f, 200f, affine), 23.3333f, 0.01f);
        near("dot glyph advance not shrunk below baseline", TextFitPolicy.fitSize(20f, 12f, 300f, new TextFitPolicy.Measure() {
            @Override public float widthAt(float s) { return 12f; }
        }), 20f, 0f);

        // 性质：任意合法线性窗口内，结果都在 [min(size,minTextSize..), size] 内，且只有两个结果形态：
        // 结果 == size（原本适配）或 结果宽度 <= maxWidth（在最小字号可容纳）或 结果 == clampedMin（仍超宽需省略）。
        boolean invariant = true;
        float[] sizes = {8f, 12f, 20f, 32f, 96f};
        float[] mins = {0f, 2f, 8f, 10f, 16f, 20f, 40f};
        float[] widths = {0f, -1f, 1f, 30f, 80f, 120f, 160f, 320f, 1000f};
        for (float size : sizes) for (float min : mins) for (float max : widths) {
            float out = TextFitPolicy.fitSize(size, min, max, LINEAR);
            float clampedMin = Math.max(8f, Math.min(size, min));
            boolean inRange = out <= size && out >= 1f && (min > 0f && max > 0f ? out >= clampedMin : out == size);
            boolean valid = false;
            if (out == size) valid = true;
            if (min > 0f && max > 0f) {
                if (out == clampedMin && 10f * clampedMin > max) valid = true;
                else if (out >= clampedMin && 10f * out <= max && 10f * (out + 0.01f) > max) valid = true;
            }
            if (!inRange || !valid) { invariant = false; System.out.println("COUNTEREXAMPLE size=" + size + " min=" + min + " max=" + max + " out=" + out); }
        }
        check("exhaustive size/min/max combos satisfy bounds and fit-or-min rule", invariant);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
