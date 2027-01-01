package com.c11.cartool.dashboard;

import org.json.JSONObject;

/** v1.21 enter.sweep 纯 JVM 自测（不依赖 Android/Canvas）。 */
public final class TransitionSweepPolicySelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name + " actual=" + a + " expected=" + b, Math.abs(a - b) <= tol);
    }
    public static void main(String[] args) throws Exception {
        JSONObject enter = new JSONObject("{\"durationMs\":700,\"delayMs\":40,\"easing\":\"spring\",\"sweep\":{\"startRotate\":-215,\"peakRotate\":35,\"forwardMs\":300,\"holdMs\":340,\"backMs\":900,\"forwardEasing\":\"easeOut\",\"backEasing\":\"easeInOut\"}}");
        ok("sweep exists", TransitionSweepPolicy.sweep(enter) != null);
        ok("total = delay + max(duration, forward+hold+back) = 40+1540", TransitionSweepPolicy.totalMs(enter) == 1580L);
        ok("active before start false", !TransitionSweepPolicy.isSweeping(enter, 39));
        ok("active through sweep", TransitionSweepPolicy.isSweeping(enter, 40) && TransitionSweepPolicy.isSweeping(enter, 1130) && TransitionSweepPolicy.isSweeping(enter, 1579));
        ok("inactive at end", !TransitionSweepPolicy.isSweeping(enter, 1580));
        near("before delay holds startRotate", TransitionSweepPolicy.angleAt(enter, 0, 120), -215, 1e-9);
        near("forward half with easeOut", TransitionSweepPolicy.angleAt(enter, 190, 120), 3.75, 1e-9);
        near("forward end reaches peak", TransitionSweepPolicy.angleAt(enter, 340, 120), 35, 1e-9);
        near("hold stays peak", TransitionSweepPolicy.angleAt(enter, 680, 120), 35, 1e-9);
        near("back half easeInOut to real rotate", TransitionSweepPolicy.angleAt(enter, 1130, 120), 77.5, 1e-9);
        near("after sweep returns layer real rotate", TransitionSweepPolicy.angleAt(enter, 1580, 120), 120, 1e-9);
        enter.put("durationMs", 2000);
        ok("longer duration extends total 40+2000", TransitionSweepPolicy.totalMs(enter) == 2040L);
        JSONObject plain = new JSONObject("{\"durationMs\":700,\"delayMs\":40}");
        ok("no sweep keeps total 740", TransitionSweepPolicy.totalMs(plain) == 740L);
        near("no sweep angle returns realRotate", TransitionSweepPolicy.angleAt(plain, 100, 58), 58, 1e-9);
        ok("no sweep never active", !TransitionSweepPolicy.isSweeping(plain, 100));
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
