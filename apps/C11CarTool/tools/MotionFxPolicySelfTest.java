package com.c11.cartool.dashboard;

/** 原生动效门槛/互斥策略自测（纯 JVM；实际 Canvas 观感仍需真机目视）。 */
public final class MotionFxPolicySelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b) {
        ok(name + " actual=" + a + " expected=" + b, Math.abs(a - b) < 1e-9);
    }
    public static void main(String[] args) {
        ok("speed 0/4/20/29.9 hidden", !MotionFxPolicy.speedRaysVisible(0) && !MotionFxPolicy.speedRaysVisible(4) && !MotionFxPolicy.speedRaysVisible(20) && !MotionFxPolicy.speedRaysVisible(29.9));
        ok("speed exactly 30 hidden (must exceed 30)", !MotionFxPolicy.speedRaysVisible(30.0) && !MotionFxPolicy.speedRaysVisible("30"));
        ok("speed 30.01 visible", MotionFxPolicy.speedRaysVisible(30.01));
        ok("speed 31/38/60/120 visible", MotionFxPolicy.speedRaysVisible(31) && MotionFxPolicy.speedRaysVisible(38) && MotionFxPolicy.speedRaysVisible(60) && MotionFxPolicy.speedRaysVisible(120));
        ok("unknown/NaN/Infinity speed hidden", !MotionFxPolicy.speedRaysVisible(null) && !MotionFxPolicy.speedRaysVisible("--") && !MotionFxPolicy.speedRaysVisible(Double.NaN) && !MotionFxPolicy.speedRaysVisible(Double.POSITIVE_INFINITY) && !MotionFxPolicy.speedRaysVisible(-40));
        near("intensity 0 at 30", MotionFxPolicy.speedRayIntensity(30.0, 30), 0);
        near("intensity 0 at 29.9", MotionFxPolicy.speedRayIntensity(29.9, 30), 0);
        ok("30.1 intensity very small positive", MotionFxPolicy.speedRayIntensity(30.1, 30) > 0 && MotionFxPolicy.speedRayIntensity(30.1, 30) < 0.03);
        ok("intensity ramps in 30..38", MotionFxPolicy.speedRayIntensity(34, 30) > MotionFxPolicy.speedRayIntensity(31, 30) && MotionFxPolicy.speedRayIntensity(38, 30) > MotionFxPolicy.speedRayIntensity(34, 30));
        near("base intensity at 38 km/h full ramp", MotionFxPolicy.speedRayIntensity(38.0, 30), 0.58 + 38.0 / 125.0);
        ok("intensity bounded <=1", MotionFxPolicy.speedRayIntensity(200, 40) <= 1.0 && MotionFxPolicy.speedRayIntensity(120, 40) == 1.0);
        near("regen coasting lowers rays by 0.7", MotionFxPolicy.speedRayIntensity(50.0, -3.0), (0.58 + 50.0 / 125.0) * 0.7);
        ok("regen active at -0.81 no charging", MotionFxPolicy.regenActive(-0.81, false));
        ok("regen active at -5/-20 no charging", MotionFxPolicy.regenActive(-5, false) && MotionFxPolicy.regenActive(-20.0, false));
        ok("regen inactive at -0.5/-0.8/0/positive", !MotionFxPolicy.regenActive(-0.5, false) && !MotionFxPolicy.regenActive(-0.8, false) && !MotionFxPolicy.regenActive(0, false) && !MotionFxPolicy.regenActive(25, false));
        ok("regen inactive null/NaN/unknown", !MotionFxPolicy.regenActive(null, false) && !MotionFxPolicy.regenActive(Double.NaN, false) && !MotionFxPolicy.regenActive("--", false));
        ok("charging suppresses regen even at -20kW", !MotionFxPolicy.regenActive(-20.0, true) && !MotionFxPolicy.regenActive(-20.0, Boolean.TRUE) && !MotionFxPolicy.regenActive(-20.0, "true"));
        ok("charging false string/Boolean does not suppress real regen", MotionFxPolicy.regenActive(-3.0, "false") && MotionFxPolicy.regenActive(-3.0, Boolean.FALSE));
        near("steady green level constant full at -0.81", MotionFxPolicy.regenSteadyLevel(-0.81, false), 1.0);
        near("steady green level constant full at -20", MotionFxPolicy.regenSteadyLevel(-20.0, false), 1.0);
        near("steady green level zero idle", MotionFxPolicy.regenSteadyLevel(5.0, false), 0.0);
        near("steady green level zero while charging", MotionFxPolicy.regenSteadyLevel(-20.0, true), 0.0);
        ok("thresholds documented", MotionFxPolicy.SPEED_RAYS_MIN_KMH == 30.0 && MotionFxPolicy.SPEED_RAYS_FADE_KMH == 8.0 && MotionFxPolicy.REGEN_ON_KW == -0.8);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
