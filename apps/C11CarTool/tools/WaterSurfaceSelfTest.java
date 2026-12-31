package com.c11.cartool.dashboard;

/** 水面倾斜设计自测（纯 JVM）：符号、幅度、中心零位、平滑转向响应；不含 Canvas 像素。 */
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
        near("center has zero bank offset at any tilt", WaterMotion.bankOffsetPx(W * 0.5, 34), 0, 1e-9);
        near("zero tilt left edge zero", WaterMotion.bankOffsetPx(0, 0), 0, 1e-9);
        near("zero tilt right edge zero", WaterMotion.bankOffsetPx(W, 0), 0, 1e-9);
        near("right turn +34: right edge lower (y +64)", WaterMotion.bankOffsetPx(W, 34), 64, 1e-9);
        near("right turn +34: left edge higher (y -64)", WaterMotion.bankOffsetPx(0, 34), -64, 1e-9);
        near("left turn -34: left edge lower (y +64)", WaterMotion.bankOffsetPx(0, -34), 64, 1e-9);
        near("left turn -34: right edge higher (y -64)", WaterMotion.bankOffsetPx(W, -34), -64, 1e-9);
        near("half right turn: right edge +32", WaterMotion.bankOffsetPx(W, 17), 32, 1e-9);
        near("three-quarter x offset +32 at +34", WaterMotion.bankOffsetPx(W * 0.75, 34), 32, 1e-9);
        near("left side inner edge offset -46 at right turn", WaterMotion.bankOffsetPx(288, 34), 64 * (288 - 1024) / 1024, 1e-9);
        near("symmetry tilt sign", WaterMotion.bankOffsetPx(300, 21) + WaterMotion.bankOffsetPx(300, -21), 0, 1e-9);
        near("clamp positive beyond +34", WaterMotion.bankOffsetPx(W, 90), 64, 1e-9);
        near("clamp negative beyond -34", WaterMotion.bankOffsetPx(0, -90), 64, 1e-9);
        near("NaN tilt neutral", WaterMotion.bankOffsetPx(W, Double.NaN), 0, 1e-9);
        near("Infinity tilt neutral", WaterMotion.bankOffsetPx(W, Double.POSITIVE_INFINITY), 0, 1e-9);
        near("NaN x neutral", WaterMotion.bankOffsetPx(Double.NaN, 34), 0, 1e-9);
        near("center surface unchanged by tilt", WaterMotion.surfaceY(W * 0.5, L, 120, 34), WaterMotion.surfaceY(W * 0.5, L, 120), 1e-9);
        near("surface tilt delta right edge +64", WaterMotion.surfaceY(W, L, 120, 34) - WaterMotion.surfaceY(W, L, 120), 64, 1e-9);
        near("surface tilt delta left edge -64", WaterMotion.surfaceY(0, L, 120, 34) - WaterMotion.surfaceY(0, L, 120), -64, 1e-9);
        near("left turn surface delta left edge +64", WaterMotion.surfaceY(0, L, 120, -34) - WaterMotion.surfaceY(0, L, 120), 64, 1e-9);
        near("tilt only adds slope, wave delta unchanged at center", WaterMotion.surfaceY(W * 0.5, L, 0, 20) - WaterMotion.surfaceY(W * 0.5, L, 0, 0), 0, 1e-9);
        ok("right turn water surface lowers on right: y(right)>y(left)", WaterMotion.surfaceY(W, L, 50, 25) > WaterMotion.surfaceY(0, L, 50, 25));
        ok("left turn water surface lowers on left: y(left)>y(right)", WaterMotion.surfaceY(0, L, 50, -25) > WaterMotion.surfaceY(W, L, 50, -25));
        ok("three-arg legacy surface equals zero tilt", WaterMotion.surfaceY(900, L, 77) == WaterMotion.surfaceY(900, L, 77, 0));
        WaterMotion m = new WaterMotion();
        near("before any step bank is 0", m.bankDeg(), 0, 1e-9);
        m.step(16, 34);
        ok("right turn builds positive bank smoothly", m.bankDeg() > 0 && m.bankDeg() < 34);
        for (int i = 0; i < 240; i++) m.step(16, 34);
        ok("right turn settles toward +34 without exceeding", m.bankDeg() > 33 && m.bankDeg() <= 34.01);
        double peak = m.bankDeg();
        m.step(16, 0);
        ok("return to center has inertia (still positive after one frame)", m.bankDeg() > 0 && m.bankDeg() < peak);
        for (int i = 0; i < 300; i++) m.step(16, -34);
        ok("left turn settles toward negative bank", m.bankDeg() < -33 && m.bankDeg() >= -34.01);
        ok("edge px constant sane", WaterMotion.BANK_EDGE_PX == 64.0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
