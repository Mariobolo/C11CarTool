package com.c11.cartool.dashboard;

/** 水面倾斜设计自测（纯 JVM）：0.10.26 的符号、幅度、中心零位、平滑转向响应；不含 Canvas 像素。 */
public final class WaterSurfaceSelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name + " actual=" + a + " expected=" + b, Math.abs(a - b) <= tol);
    }
    public static void main(String[] args) {
        final double W = WaterLayout.WIDTH, L = 420;
        final double M = WaterMotion.MAX_TILT_DEG, E = WaterMotion.BANK_EDGE_PX, S = WaterMotion.MAX_BANK_SCALE;
        ok("tilt constants: 46° / 120px / 1.25 cap", M == 46.0 && E == 120.0 && S == 1.25);
        near("center has zero bank offset at max tilt", WaterMotion.bankOffsetPx(W * 0.5, 46), 0, 1e-9);
        near("zero tilt left edge zero", WaterMotion.bankOffsetPx(0, 0), 0, 1e-9);
        near("zero tilt right edge zero", WaterMotion.bankOffsetPx(W, 0), 0, 1e-9);
        near("right turn +46: right edge lower (y +120)", WaterMotion.bankOffsetPx(W, 46), 120, 1e-9);
        near("right turn +46: left edge higher (y -120)", WaterMotion.bankOffsetPx(0, 46), -120, 1e-9);
        near("left turn -46: left edge lower (y +120)", WaterMotion.bankOffsetPx(0, -46), 120, 1e-9);
        near("left turn -46: right edge higher (y -120)", WaterMotion.bankOffsetPx(W, -46), -120, 1e-9);
        near("tilt 23°: right edge +60", WaterMotion.bankOffsetPx(W, 23), 60, 1e-9);
        near("three-quarter x offset +60 at +46", WaterMotion.bankOffsetPx(W * 0.75, 46), 60, 1e-9);
        near("left side inner edge offset at right turn", WaterMotion.bankOffsetPx(288, 46), 120.0 * (288 - 1024) / 1024, 1e-9);
        near("symmetry tilt sign", WaterMotion.bankOffsetPx(300, 21) + WaterMotion.bankOffsetPx(300, -21), 0, 1e-9);
        near("clamp positive beyond +46 uses 1.25 cap", WaterMotion.bankOffsetPx(W, 90), 120 * 1.25, 1e-9);
        near("clamp negative beyond -46 uses 1.25 cap", WaterMotion.bankOffsetPx(0, -90), 120 * 1.25, 1e-9);
        near("NaN tilt neutral", WaterMotion.bankOffsetPx(W, Double.NaN), 0, 1e-9);
        near("Infinity tilt neutral", WaterMotion.bankOffsetPx(W, Double.POSITIVE_INFINITY), 0, 1e-9);
        near("NaN x neutral", WaterMotion.bankOffsetPx(Double.NaN, 46), 0, 1e-9);
        near("center surface unchanged by tilt", WaterMotion.surfaceY(W * 0.5, L, 120, 46), WaterMotion.surfaceY(W * 0.5, L, 120), 1e-9);
        near("surface tilt delta right edge +120", WaterMotion.surfaceY(W, L, 120, 46) - WaterMotion.surfaceY(W, L, 120), 120, 1e-9);
        near("surface tilt delta left edge -120", WaterMotion.surfaceY(0, L, 120, 46) - WaterMotion.surfaceY(0, L, 120), -120, 1e-9);
        near("left turn surface delta left edge +120", WaterMotion.surfaceY(0, L, 120, -46) - WaterMotion.surfaceY(0, L, 120), 120, 1e-9);
        near("tilt only adds slope, wave delta unchanged at center", WaterMotion.surfaceY(W * 0.5, L, 0, 20) - WaterMotion.surfaceY(W * 0.5, L, 0, 0), 0, 1e-9);
        ok("right turn water surface lowers on right: y(right)>y(left)", WaterMotion.surfaceY(W, L, 50, 25) > WaterMotion.surfaceY(0, L, 50, 25));
        ok("left turn water surface lowers on left: y(left)>y(right)", WaterMotion.surfaceY(0, L, 50, -25) > WaterMotion.surfaceY(W, L, 50, -25));
        ok("three-arg legacy surface equals zero tilt", WaterMotion.surfaceY(900, L, 77) == WaterMotion.surfaceY(900, L, 77, 0));
        WaterMotion m = new WaterMotion();
        ok("before any step bank is only gentle idle rock", Math.abs(m.bankDeg()) < 2.4);
        m.step(16, 46);
        ok("right turn builds positive bank smoothly", m.current() > 0 && m.current() < 0.5 && m.bankDeg() < 46);
        for (int i = 0; i < 240; i++) m.step(16, 46);
        ok("right turn settles to +46 steering target without exceeding", m.current() > 0.999 && m.current() <= 1.0001 && m.bankDeg() >= 43.5 && m.bankDeg() <= 48.5);
        double peak = m.bankDeg();
        m.step(16, 0);
        ok("return to center has inertia (still positive after one frame)", m.bankDeg() > 0 && m.bankDeg() < peak);
        for (int i = 0; i < 300; i++) m.step(16, -46);
        ok("left turn settles toward negative bank", m.current() < -0.999 && m.bankDeg() < -40 && m.bankDeg() >= -49);
        ok("edge px constant 120", WaterMotion.BANK_EDGE_PX == 120.0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
