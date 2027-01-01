package com.c11.cartool.dashboard;

import java.util.function.DoubleUnaryOperator;

/** 水箱流场与共用波形公式的纯 JVM 自测；不含 Canvas 或实车测量。 */
public final class WaterMotionSelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name + " actual=" + a + " expected=" + b, !Double.isNaN(a) && Math.abs(a - b) <= tol);
    }
    private static double runMaxSurge(DoubleUnaryOperator speedAt, boolean brake, double power, double tilt) {
        WaterMotion m = new WaterMotion();
        double max = 0;
        for (int i = 0; i < 180; i++) {
            double t = i * 33.0 / 1000.0;
            double sp = speedAt.applyAsDouble(t);
            m.step(i == 0 ? 0 : 33, tilt, sp, brake, power);
            if (Math.abs(m.surgePx()) > Math.abs(max)) max = m.surgePx();
        }
        return max;
    }
    private static int runSurgePulses(DoubleUnaryOperator speedAt, boolean brake, double power, double tilt) {
        WaterMotion m = new WaterMotion();
        for (int i = 0; i < 240; i++) {
            double t = i * 33.0 / 1000.0;
            m.step(i == 0 ? 0 : 33, tilt, speedAt.applyAsDouble(t), brake, power);
        }
        return m.surgeCount();
    }
    private static double waveRange(double elapsedMs, double surgePx, double tiltDeg) {
        double level = 380.0, mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
        for (int x = 0; x <= WaterLayout.WIDTH; x += 16) {
            double wave = WaterMotion.surfaceY(x, level, 20.0, tiltDeg, elapsedMs, surgePx)
                    - (level + WaterMotion.bankOffsetPx(x, tiltDeg));
            mn = Math.min(mn, wave); mx = Math.max(mx, wave);
        }
        return mx - mn;
    }
    public static void main(String[] args) {
        // 0.10.26：平时不靠单一正弦，而是多频叠加；仍只做轻微流动/摇晃，不建立净转向流。
        WaterMotion idle = new WaterMotion();
        for (int i = 0; i < 80; i++) idle.step(16, 0);
        near("idle steering current stays zero", idle.current(), 0, 1e-9);
        near("idle elapsed accumulates", idle.elapsedMs(), 1280, 1e-6);
        near("idle travel equals multi-frequency formula", idle.travelPx(), WaterMotion.idleTravelPx(1280), 1e-9);
        ok("idle travel stays gently bounded (not a large current)", Math.abs(idle.travelPx()) <= 36);
        ok("idle gentle rock stays within ±1.2 deg", Math.abs(WaterMotion.idleRockDeg(1280)) <= 1.2);
        double peakIdle = idle.travelPx(), minIdle = idle.travelPx();
        for (int i = 0; i < 1800; i++) {
            idle.step(16, 0);
            peakIdle = Math.max(peakIdle, idle.travelPx());
            minIdle = Math.min(minIdle, idle.travelPx());
        }
        ok("idle sloshes gently both directions over 30s (0.10.33 lighter ±23px)", peakIdle > 15 && peakIdle < 30 && minIdle < -15 && minIdle > -30);
        ok("idle slosh never establishes net current", Math.abs(idle.current()) < 1e-9);
        ok("idle travel is deterministic (same time → same px)", WaterMotion.idleTravelPx(3456) == WaterMotion.idleTravelPx(3456));
        ok("idle travel has multiple frequency components, not one pure sine", Math.abs(WaterMotion.idleTravelPx(1000) - WaterMotion.idleTravelPx(1600)) > 1e-3
                && Math.abs(WaterMotion.idleTravelPx(2000) - WaterMotion.idleTravelPx(2600)) > 1e-3);

        // 转向仍按方向流动并有阻尼余流；0.10.26 满偏 ±46° 视觉倾角。
        WaterMotion left = new WaterMotion(), right = new WaterMotion();
        for (int i = 0; i < 100; i++) { left.step(16, -46); right.step(16, 46); }
        ok("left turn current is negative (to low left)", left.current() < -0.85);
        ok("right turn current is positive (to low right)", right.current() > 0.85);
        ok("opposite turns flow symmetrically", Math.abs(left.current() + right.current()) < 1e-9);
        ok("steady right turn creates large net flow displacement", right.flowTravelPx() > 300 && right.flowTravelPx() > 300);
        double beforeFlow = right.flowTravelPx();
        right.step(16, -46);
        ok("one step toward left keeps short right-going residual", right.current() > 0 && right.flowTravelPx() > beforeFlow);
        WaterMotion reverse = new WaterMotion();
        for (int i = 0; i < 50; i++) reverse.step(16, 46);
        double turnaround = reverse.flowTravelPx();
        for (int i = 0; i < 80; i++) reverse.step(16, -46);
        ok("after reversing travel is far leftward", reverse.current() < -0.8 && reverse.flowTravelPx() < turnaround - 50);

        // 0ms / 超长停滞 / 负 dt 的边界行为。
        double t0 = right.elapsedMs(), f0 = right.flowTravelPx();
        right.step(0, 46); right.step(0, 46);
        near("zero dt keeps elapsed", right.elapsedMs(), t0, 0);
        near("zero dt keeps flow travel", right.flowTravelPx(), f0, 0);
        WaterMotion stalled = new WaterMotion();
        for (int i = 0; i < 100; i++) stalled.step(16, 46);
        double stallElapsed = stalled.elapsedMs(), stallFlow = stalled.flowTravelPx(), oldCurrent = stalled.current();
        stalled.step(5000, 46);
        near("long stall bounded to 80ms phase", stalled.elapsedMs() - stallElapsed, 80, 1e-6);
        ok("flow advances with bounded stall (no giant jump)", stalled.flowTravelPx() > stallFlow && stalled.flowTravelPx() - stallFlow <= 0.08 * (oldCurrent + 0.01) * 300 + 1.5);
        double negTravel = stalled.travelPx(), negElapsed = stalled.elapsedMs();
        stalled.step(-250, 46);
        ok("negative dt does not rewind or advance", stalled.travelPx() == negTravel && stalled.elapsedMs() == negElapsed);

        // 回正：短暂余流后回到日常流动（无涌动时 travel = flow + idle）。
        WaterMotion leveling = new WaterMotion();
        for (int i = 0; i < 50; i++) leveling.step(16, 46);
        double rightResidual = leveling.current();
        for (int i = 0; i < 5; i++) leveling.step(16, 0);
        ok("return-to-center keeps briefly flowing right on inertia", leveling.current() < rightResidual && leveling.current() > 0 && leveling.flowTravelPx() > 0);
        for (int i = 0; i < 360; i++) leveling.step(16, 0);
        ok("after leveling current settles", Math.abs(leveling.current()) < 0.03);
        near("after leveling idle travel resumes with no surge", leveling.travelPx(), leveling.flowTravelPx() + WaterMotion.idleTravelPx(leveling.elapsedMs()), 1e-9);

        // 波形几何保持原有约束。
        double level = 380;
        near("wave is continuous along x", WaterMotion.surfaceY(1024.001, level, 100), WaterMotion.surfaceY(1024, level, 100), 0.002);
        ok("wave rises and falls as travel advances", Math.abs(WaterMotion.surfaceY(600, level, 51) - WaterMotion.surfaceY(600, level, 0)) > 0.1);
        for (int l = 0; l < 2; l++) {
            near("depth band " + l + " continuous", WaterMotion.innerY(800.001, level, 100, l), WaterMotion.innerY(800, level, 100, l), 0.003);
            ok("depth band " + l + " moves", Math.abs(WaterMotion.innerY(800, level, 100, l) - WaterMotion.innerY(800, level, 50, l)) > 0.03);
        }
        ok("simplified water clamps extra band index safely", WaterMotion.innerY(800, level, 100, 2) == WaterMotion.innerY(800, level, 100, 1)
                && WaterMotion.innerY(800, level, 100, 3) == WaterMotion.innerY(800, level, 100, 1));
        ok("surface amplitude stays calm within 8px", Math.abs(WaterMotion.surfaceY(600, level, 0) - level) <= 8.0
                && Math.abs(WaterMotion.surfaceY(1400, level, 0) - level) <= 8.0);

        // 0.10.26：急减速/制动触发欠阻尼横向涌动，稳态与轻滑行不误触发。
        near("steady 72 km/h never surges", runMaxSurge(t -> 72.0, false, 0.0, 0.0), 0, 1e-9);
        near("gentle coast (2 km/h/s) never surges", runMaxSurge(t -> t <= 0.3 ? 60.0 : Math.max(55.0, 60.0 - (t - 0.3) * 2.0), false, 0.0, 0.0), 0, 1e-9);
        double hard = runMaxSurge(t -> t <= 1.0 ? 72.0 : Math.max(16.0, 72.0 - (t - 1.0) * 56.0), false, -30.0, 0.0);
        ok("hard deceleration triggers vigorous surge", Math.abs(hard) > 80 && Math.abs(hard) <= 280);
        double brake = runMaxSurge(t -> t <= 0.3 ? 60.0 : Math.max(30.0, 60.0 - (t - 0.3) * 30.0), true, -25.0, 0.0);
        ok("brake-assisted deceleration triggers vigorous surge", Math.abs(brake) > 80 && Math.abs(brake) <= 280);
        double gentleBrake = runMaxSurge(t -> t <= 0.3 ? 60.0 : Math.max(56.0, 60.0 - (t - 0.3) * 5.0), true, -5.0, 0.0);
        ok("gentle braking still gives a clear temporary surge", Math.abs(gentleBrake) > 60 && Math.abs(gentleBrake) <= 280);
        ok("steady/coast/gentle-brake pulse counts", runSurgePulses(t -> 72.0, false, 0.0, 0.0) == 0
                && runSurgePulses(t -> t <= 0.3 ? 60.0 : Math.max(55.0, 60.0 - (t - 0.3) * 2.0), false, 0.0, 0.0) == 0
                && runSurgePulses(t -> t <= 0.3 ? 60.0 : Math.max(30.0, 60.0 - (t - 0.3) * 30.0), true, -25.0, 0.0) == 1
                && runSurgePulses(t -> t <= 0.3 ? 60.0 : Math.max(56.0, 60.0 - (t - 0.3) * 5.0), true, -5.0, 0.0) == 1);
        ok("brake-held long deceleration pulses only once", runSurgePulses(t -> t <= 0.3 ? 80.0 : Math.max(0.0, 80.0 - (t - 0.3) * 20.0), true, -10.0, 0.0) == 1);
        // 0.10.35：刹车涌动改为窄槽两阶驻波峰谷；转向只给 mean slope，不再与涌动抢倾角/限幅或要求方向盘回零。
        double calmRange = waveRange(1000.0, 0.0, 0.0);
        double strongRange = waveRange(1000.0, 180.0, 0.0);
        ok("daily standing-wave peak-to-peak is gentle (8..20px)", calmRange > 8.0 && calmRange < 20.0);
        ok("braking surge creates strong standing-wave peaks/troughs (>90px p2p)", strongRange > 90.0 && strongRange <= 180.0);
        near("tilt 0 vs 23 does not change wave range (no conflict with steering)", waveRange(1000.0, 180.0, 23.0), strongRange, 1e-9);
        near("mean slope still adds steering bank edge delta (±60px at 23°, 0.10.36 edge 120)",
                WaterMotion.bankOffsetPx(WaterLayout.WIDTH, 23.0) - WaterMotion.bankOffsetPx(0.0, 23.0), 120.0, 1e-9);
        WaterMotion steerNoBrake = new WaterMotion(), steerWithBrake = new WaterMotion();
        double maxSteerSurge = 0.0;
        for (int i = 0; i < 120; i++) {
            double t = i * 33.0 / 1000.0;
            double sp = t <= 0.3 ? 60.0 : Math.max(56.0, 60.0 - (t - 0.3) * 5.0);
            steerNoBrake.step(i == 0 ? 0 : 33, 23.0, sp, false, 0.0);
            steerWithBrake.step(i == 0 ? 0 : 33, 23.0, sp, true, -5.0);
            maxSteerSurge = Math.max(maxSteerSurge, Math.abs(steerWithBrake.surgePx()));
        }
        ok("braking during 23° steering still builds wave surge", steerWithBrake.surgeCount() >= 1 && maxSteerSurge > 20.0);
        ok("surge does not enter steering bankDeg or horizontal travel",
                steerNoBrake.surgeCount() == 0 && Math.abs(steerNoBrake.bankDeg() - steerWithBrake.bankDeg()) < 1e-9
                        && Math.abs(steerNoBrake.travelPx() - steerWithBrake.travelPx()) < 1e-9);
        WaterMotion decay = new WaterMotion();
        for (int i = 0; i < 60; i++) decay.step(i == 0 ? 0 : 33, 0, 72.0, false, 0.0);
        for (int i = 0; i < 50; i++) decay.step(33, 0, Math.max(16.0, 72.0 - i * 1.12), false, -30.0);
        double early = Math.abs(decay.surgePx());
        for (int i = 0; i < 300; i++) decay.step(33, 0, 16.0, false, 0.0);
        ok("surge was active then decays to rest", early > 1.0 && Math.abs(decay.surgePx()) < 5.0);
        ok("surge visual can exceed steering tilt only within configured cap",
                WaterMotion.MAX_BANK_SCALE >= 1.0 && WaterMotion.BANK_EDGE_PX == 120.0 && WaterMotion.MAX_TILT_DEG == 46.0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
