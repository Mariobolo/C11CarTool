package com.c11.cartool.dashboard;

/** 水位高度直接跟随电池百分比的自测（纯 JVM）。 */
public final class WaterLevelPolicySelfTest {
    private static int passed, failed;

    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static void near(String name, double a, double b, double tol) {
        ok(name + " actual=" + a + " expected=" + b, Math.abs(a - b) <= tol);
    }

    public static void main(String[] args) {
        final float H = 768f;
        near("0% -> screen bottom (y=768)", WaterLevelPolicy.levelY(H, 0), 768, 1e-4);
        near("25% -> y=576", WaterLevelPolicy.levelY(H, 25), 576, 1e-4);
        near("50% -> y=384", WaterLevelPolicy.levelY(H, 50), 384, 1e-4);
        near("68% -> y=245.76", WaterLevelPolicy.levelY(H, 68), 245.76, 1e-3);
        near("100% -> screen top (y=0)", WaterLevelPolicy.levelY(H, 100), 0, 1e-4);
        near("height ratio at 12% is 0.12 (old mapping gave 0.2992)", WaterLevelPolicy.heightRatio(12), 0.12, 1e-6);
        near("height ratio at 68% is 0.68", WaterLevelPolicy.heightRatio(68), 0.68, 1e-6);
        near("unknown -> neutral 50%", WaterLevelPolicy.levelY(H, null), 384, 1e-4);
        near("NaN -> neutral 50%", WaterLevelPolicy.levelY(H, Double.NaN), 384, 1e-4);
        near("out of range -> neutral 50%", WaterLevelPolicy.levelY(H, 101), 384, 1e-4);
        near("string percentage accepted", WaterLevelPolicy.levelY(H, "25"), 576, 1e-4);
        near("rounded to displayed integer percent", WaterLevelPolicy.heightRatio(68.4), 0.68, 1e-6);
        ok("monotonic: higher battery -> higher water (lower y)",
                WaterLevelPolicy.levelY(H, 20) > WaterLevelPolicy.levelY(H, 40)
                        && WaterLevelPolicy.levelY(H, 40) > WaterLevelPolicy.levelY(H, 80));
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
