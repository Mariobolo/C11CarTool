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
        ok("speed 0/4/20/54.9 hidden", !MotionFxPolicy.speedRaysVisible(0) && !MotionFxPolicy.speedRaysVisible(4) && !MotionFxPolicy.speedRaysVisible(20) && !MotionFxPolicy.speedRaysVisible(54.9));
        ok("speed exactly 55 visible (new threshold)", MotionFxPolicy.speedRaysVisible(55.0) && MotionFxPolicy.speedRaysVisible("55"));
        ok("speed 55.01 visible", MotionFxPolicy.speedRaysVisible(55.01));
        ok("speed 56/63/60/120 visible", MotionFxPolicy.speedRaysVisible(56) && MotionFxPolicy.speedRaysVisible(63) && MotionFxPolicy.speedRaysVisible(60) && MotionFxPolicy.speedRaysVisible(120));
        ok("unknown/NaN/Infinity speed hidden", !MotionFxPolicy.speedRaysVisible(null) && !MotionFxPolicy.speedRaysVisible("--") && !MotionFxPolicy.speedRaysVisible(Double.NaN) && !MotionFxPolicy.speedRaysVisible(Double.POSITIVE_INFINITY) && !MotionFxPolicy.speedRaysVisible(-40));
        near("intensity 0 at 54.9", MotionFxPolicy.speedRayIntensity(54.9, 30), 0);
        ok("55 intensity visible but below 56", MotionFxPolicy.speedRayIntensity(55, 30) > 0.15 && MotionFxPolicy.speedRayIntensity(55, 30) < 0.2);
        ok("intensity ramps in 55..63", MotionFxPolicy.speedRayIntensity(60, 30) > MotionFxPolicy.speedRayIntensity(56, 30) && MotionFxPolicy.speedRayIntensity(63, 30) > MotionFxPolicy.speedRayIntensity(60, 30));
        ok("intensity keeps rising with speed above 63", MotionFxPolicy.speedRayIntensity(80, 30) > MotionFxPolicy.speedRayIntensity(70, 30) && MotionFxPolicy.speedRayIntensity(120, 30) > MotionFxPolicy.speedRayIntensity(80, 30) && MotionFxPolicy.speedRayIntensity(175, 30) > MotionFxPolicy.speedRayIntensity(120, 30));
        ok("intensity bounded <=1", MotionFxPolicy.speedRayIntensity(200, 40) <= 1.0 && MotionFxPolicy.speedRayIntensity(175, 40) > 0.99);
        near("regen coasting lowers rays by 0.7", MotionFxPolicy.speedRayIntensity(60.0, -3.0), MotionFxPolicy.speedRayIntensity(60.0, 30.0) * 0.7);
        ok("water visible normally but hidden while charging", MotionFxPolicy.waterVisible(null) && MotionFxPolicy.waterVisible(false) && MotionFxPolicy.waterVisible("false") && !MotionFxPolicy.waterVisible(true) && !MotionFxPolicy.waterVisible("true") && !MotionFxPolicy.waterVisible(Boolean.TRUE));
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
        ok("thresholds documented", MotionFxPolicy.SPEED_RAYS_MIN_KMH == 55.0 && MotionFxPolicy.SPEED_RAYS_FADE_KMH == 8.0 && MotionFxPolicy.REGEN_ON_KW == -0.8);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
