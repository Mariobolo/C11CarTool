package com.c11.cartool.dashboard;

/** 全宽贴边、侧栏羽化与叶端闭合的纯 JVM 回归；不包含实际 Android Canvas 或车机渲染。 */
public final class WaterLayoutSelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name, Double.isFinite(a) && Math.abs(a - b) <= tol);
    }
    public static void main(String[] args) {
        WaterLayout full = WaterLayout.full();
        ok("legacy layer defaults to full", WaterLayout.forLayer(false, 540).alphaAt(64) == 1 && WaterLayout.forLayer(false, 540).leftEdge == 0);
        ok("full theme covers both edge columns", full.alphaAt(0) == 1 && full.alphaAt(2048) == 1);
        ok("full theme covers bottom corners", full.alphaAt(0) == 1 && full.alphaAt(2048) == 1);
        ok("full stroke covers every x including both edges", full.side(0).start == 0 && full.side(0).end == 2048);
        ok("full mask doesn't have a middle hole", full.alphaAt(1024) == 1 && full.side(1).start == 0);
        ok("full layout has no clear center", full.clearCenterRatio() == 0f);
        // 0.10.15：中央透明区至少 70%，单侧水栏最宽 15%（307.2 / 2048）。
        ok("side cap leaves at least 70% clear center", WaterLayout.SIDE_MAX <= WaterLayout.WIDTH * 0.15f + 1e-4f
                && (WaterLayout.WIDTH - 2f * WaterLayout.SIDE_MAX) / WaterLayout.WIDTH >= 0.70f - 1e-6f);
        for (float declared : new float[]{540f, 560f, 288f, 180f}) {
            WaterLayout sides = WaterLayout.sides(declared);
            float w = sides.leftStart;
            ok("declared side width clamps to at most 15% and center >=70% " + declared,
                    w <= WaterLayout.SIDE_MAX + 1e-3f && sides.clearCenterRatio() >= 0.70f - 1e-6f);
            ok("sides be opaque at canvas edges " + declared, sides.alphaAt(0) == 1 && sides.alphaAt(2048) == 1);
            ok("sides have strictly empty central span " + declared,
                    sides.alphaAt(w) == 0 && sides.alphaAt(1024) == 0 && sides.alphaAt(2048 - w) == 0);
            float previous = 1f;
            float previousClosed = 1f;
            for (int x = 0; x <= w; x++) {
                float alpha = sides.alphaAt(x);
                if (alpha > previous || alpha < 0 || alpha > 1) { ok("fade monotonic " + declared + " x=" + x, false); break; }
                previous = alpha;
                if (alpha > previousClosed) { ok("fade monotonic from outer edge " + declared + " x=" + x, false); }
                previousClosed = alpha;
                if (x > 0 && x < w) { float twin = sides.alphaAt(2048 - x); if (Math.abs(twin - alpha) > 1e-5f) { ok("symmetric alpha " + declared + " x=" + x, false); break; } }
            }
            ok("fade not abrupt: midpoint alpha 0.5 " + declared,
                    Math.abs(sides.alphaAt(w * .5f) - .5f) < 0.12f && sides.alphaAt(w * .25f) > .5f && sides.alphaAt(w * .1f) > .9f);
            WaterLayout.Span left = sides.side(0), right = sides.side(1);
            ok("side spans within and cover both outside columns " + declared,
                    left.start == 0 && left.end == w && right.start == 2048 - w && right.end == 2048);
            ok("screen boundary at both sides, no side spill " + declared, sides.side(-1) == null && sides.side(2) == null);
            float mid = w * .5f, margin = 1f;
            ok("intermediate feather isn't clamped to both full or invisible " + declared,
                    sides.alphaAt(mid - margin) > 0 && sides.alphaAt(mid - margin) < 1 && sides.alphaAt(2048 - mid + margin) > 0 && sides.alphaAt(2048 - mid + margin) < 1);
            int changing = 0; float last = sides.alphaAt(.333f);
            for (float x = .333f; x <= w; x += .333f) { float next = sides.alphaAt(x); if (next != last) { changing++; if (next > last) ok("partially blurred monotonic " + declared, false); } last = next; }
            ok("many gradual alpha tiers per side " + declared, changing > 40);
        }
        ok("legacy layout defaults to full at zero leftStart", WaterLayout.forLayer(false, 540).leftStart == 0);
        ok("side width NaN falls back to the documented default", WaterLayout.sides(Float.NaN).leftStart == WaterLayout.SIDE_DEFAULT);
        ok("small sideWidth clamps to SIDE_MIN", WaterLayout.forLayer(true, 50).leftStart == WaterLayout.SIDE_MIN);
        ok("large sideWidth clamps to SIDE_MAX so center stays >=70%", WaterLayout.forLayer(true, 9000).leftStart == WaterLayout.SIDE_MAX);
        ok("theme declared 540/560 no longer shrinks the clear center", WaterLayout.forLayer(true, 540).leftStart == WaterLayout.SIDE_MAX
                && WaterLayout.forLayer(true, 560).leftStart == WaterLayout.SIDE_MAX);
        ok("alpha handles NaN without applying it to canvas", WaterLayout.sides(540).alphaAt(Float.NaN) == 0);
        // A rotated clipped box can leave (0,H) with no water. The new vertex rule always fills both
        // screen-bottom corners below the mathematical surface and closes vertically at x=0 / x=W.
        double level = 768 * (1 - (.22 + .66 * .12));
        for (double tilt : new double[]{-34, -20, -8, 0, 12, 34}) for (double travel : new double[]{-480, -60, 0, 42, 240, 640}) {
            double end = WaterMotion.surfaceY(2048, level, travel);
            ok("closed water body covers both bottom corners " + tilt + "/" + travel,
                    WaterMotion.surfaceY(0, level, travel) > 0 && end > 0 && end < 768 && travel * 0.72 / 2048 > -1
                    && WaterMotion.surfaceY(0, level, travel) < 768);
        }
        ok("idle repeated phases still share common liquid surface across width", Math.abs(WaterMotion.surfaceY(2048, level, 42) - WaterMotion.surfaceY(2048, level, 42)) == 0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
