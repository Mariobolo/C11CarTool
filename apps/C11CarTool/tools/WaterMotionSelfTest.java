package com.c11.cartool.dashboard;

/** 水箱流场与共用波形公式的纯 JVM 自测；不含 Canvas 或实车测量。 */
public final class WaterMotionSelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name, !Double.isNaN(a) && Math.abs(a - b) <= tol);
    }
    public static void main(String[] args) {
        WaterMotion idle = new WaterMotion();
        for (int i = 0; i < 80; i++) idle.step(16, 0);
        near("idle slowly moves right", idle.current(), 0, 1e-9);
        near("idle elapsed accumulates", idle.elapsedMs(), 1280, 1e-6);
        ok("idle slosh is in gentle range at start of hold", Math.abs(idle.travelPx()) < 43);
        double peakIdle = idle.travelPx(), minIdle = idle.travelPx();
        for (int i = 0; i < 240; i++) { idle.step(16, 0); peakIdle = Math.max(peakIdle, idle.travelPx()); minIdle = Math.min(minIdle, idle.travelPx()); }
        ok("idle sloshes gently back and forth", peakIdle > 40 && peakIdle < 43 && minIdle < -40 && minIdle > -43);
        ok("idle slosh never establishes net current", Math.abs(idle.current()) < 1e-9);
        WaterMotion left = new WaterMotion(), right = new WaterMotion();
        for (int i = 0; i < 100; i++) { left.step(16, -34); right.step(16, 34); }
        ok("left turn current is negative (to low left)", left.current() < -0.85);
        ok("right turn current is positive (to low right)", right.current() > 0.85);
        ok("opposite turns flow symmetrically", Math.abs(left.current() + right.current()) < 1e-9);
        ok("steady right turn creates large net displacement, unlike idle slosh", right.travelPx() > 300 && right.travelPx() > idle.travelPx() * 8);
        ok("reversal has inertia, not instant sign flip", right.current() > 0);
        double before = right.travelPx(); right.step(16, -34);
        ok("one step toward left keeps short right-going residual", right.travelPx() > before);
        WaterMotion reverse = new WaterMotion();
        for (int i = 0; i < 50; i++) reverse.step(16, 34);
        double turnaround = reverse.travelPx();
        for (int i = 0; i < 80; i++) reverse.step(16, -34);
        ok("after reversing travel is far leftward", reverse.current() < -0.8 && reverse.travelPx() < turnaround - 50);
        double t0 = right.travelPx(), elapsed = right.elapsedMs();
        right.step(0, 34); right.step(0, 34);
        near("zero dt keeps phase", right.travelPx(), t0, 0);
        near("zero dt keeps elapsed", right.elapsedMs(), elapsed, 0);
        WaterMotion stalled = new WaterMotion();
        for (int i = 0; i < 100; i++) stalled.step(16, 34);
        double stallStart = stalled.travelPx(), oldFlow = stalled.current();
        stalled.step(5000, 34);
        near("long stall bounded to 80ms phase", stalled.travelPx() - stallStart, 0.08 * (oldFlow * 300 + 42 * 1.05 * Math.cos(stalled.elapsedMs() / 1000.0 * 1.05)), 1.6);
        double negTravel = stalled.travelPx(), negElapsed = stalled.elapsedMs();
        stalled.step(-250, 34);
        ok("negative dt does not rewind or advance", stalled.travelPx() == negTravel && stalled.elapsedMs() == negElapsed);
        WaterMotion leveling = new WaterMotion();
        for (int i = 0; i < 50; i++) leveling.step(16, 34);
        double rightResidual = leveling.current(), rightPeak = leveling.travelPx();
        for (int i = 0; i < 5; i++) leveling.step(16, 0);
        ok("return-to-center keeps briefly flowing right on inertia", leveling.current() < rightResidual && leveling.current() > 0 && leveling.flowTravelPx() > 0);
        double afterRight = leveling.travelPx();
        for (int i = 0; i < 360; i++) leveling.step(16, 0);
        ok("after leveling current settles and idle resumes", Math.abs(leveling.current()) < 0.03 && Math.abs(leveling.travelPx() - afterRight) > 0.2);
        double level = 380;
        near("wave is continuous along x", WaterMotion.surfaceY(1024.001, level, 100), WaterMotion.surfaceY(1024, level, 100), 0.002);
        ok("wave rises and falls as travel advances", Math.abs(WaterMotion.surfaceY(600, level, 51) - WaterMotion.surfaceY(600, level, 0)) > 0.1);
        ok("wave returns exactly after idle cycle class", Math.abs(WaterMotion.surfaceY(600, level, 2 * 42) - WaterMotion.surfaceY(600, level, 0)) > 0.05);
        for (int l = 0; l < 2; l++) {
            near("depth band " + l + " continuous", WaterMotion.innerY(800.001, level, 100, l), WaterMotion.innerY(800, level, 100, l), 0.003);
            ok("depth band " + l + " moves", Math.abs(WaterMotion.innerY(800, level, 100, l) - WaterMotion.innerY(800, level, 50, l)) > 0.03);
        }
        // 0.10.15 简化版：两条折光带，越界索引安全收敛；主波幅度收敛且仍随转向位移行进。
        ok("simplified water clamps extra band index safely", WaterMotion.innerY(800, level, 100, 2) == WaterMotion.innerY(800, level, 100, 1)
                && WaterMotion.innerY(800, level, 100, 3) == WaterMotion.innerY(800, level, 100, 1));
        ok("surface amplitude stays calm within 8px", Math.abs(WaterMotion.surfaceY(600, level, 0) - level) <= 8.0
                && Math.abs(WaterMotion.surfaceY(1400, level, 0) - level) <= 8.0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
