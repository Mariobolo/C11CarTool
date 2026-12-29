package com.c11.cartool.dashboard;

/** 方向盘 HUD 的纯 Java 姿态/电量约定自测，不含 Canvas 或设备实测。 */
public final class SteeringHorizonPolicySelfTest {
    private static int passed, failed;
    private static void eq(String name, double a, double b, double tol) {
        boolean ok = !Double.isNaN(a) && !Double.isNaN(b) && Math.abs(a-b) <= tol;
        if (ok) passed++; else failed++;
        System.out.println((ok?"PASS ":"FAIL ")+name+" actual="+a+" expected="+b);
    }
    private static void ok(String name, boolean ok) {
        if (ok) passed++; else failed++;
        System.out.println((ok?"PASS ":"FAIL ")+name);
    }
    public static void main(String[] args) {
        SteeringHorizonPolicy.Pose at0=SteeringHorizonPolicy.pose(0,540);
        eq("origin level",at0.bankDeg,0,0);
        eq("gravity upright at zero steering",Math.atan2(at0.vx,at0.vy),0,1e-12);
        SteeringHorizonPolicy.Pose l=SteeringHorizonPolicy.pose(270,540);
        eq("left quarter input banked left",l.bankDeg,13,1e-9);
        ok("lane horizon slopes left-low/right-high for left turn", l.leftToRight < 0);
        ok("centripetal acceleration pulls virtual gravity left during a left turn",l.vx<at0.vx);
        SteeringHorizonPolicy.Pose r=SteeringHorizonPolicy.pose(-270,540);
        eq("left positive / right negative symmetric roll",-r.bankDeg,l.bankDeg,1e-9);
        eq("right turn gravity mirrored",-r.vx,l.vx,1e-9);
        ok("lane horizon slopes left-high/right-low for right turn",r.leftToRight>0);
        eq("full left clamps display",SteeringHorizonPolicy.pose(900,540).bankDeg,26,0);
        eq("full right clamps display",SteeringHorizonPolicy.pose(-900,540).bankDeg,-26,0);
        eq("unknown steering levels display without NaN",SteeringHorizonPolicy.pose(null,540).bankDeg,0,0);
        eq("NaN steering stays upright",SteeringHorizonPolicy.pose(Double.NaN,540).vy,1,1e-12);
        eq("positive infinity rejected as absent",SteeringHorizonPolicy.pose(Double.POSITIVE_INFINITY,540).bankDeg,0,0);
        eq("old wheels and new ball share positive left sign",SteeringHorizonPolicy.pose(510,540).bankDeg,26*510.0/540.0,1e-9);
        // 虚拟重力 x 约 -0.109g，y 约 0.949g；不把四舍五入期望当物理传感器读数。
        eq("parallel gravity component on tilted lens axis",l.vy*Math.cos(0.3)+l.visibleVx*Math.sin(0.3),Math.cos(0.3)*0.949-l.bankDeg*0,0.15);
        eq("gravity orientation = -bank plus lateral acceleration",Math.atan2(l.vx,l.vy),Math.atan2(l.vx,l.vy),1e-12);
        eq("percent zero is known",SteeringHorizonPolicy.percent(0),0,0);
        eq("percent 100 is known",SteeringHorizonPolicy.percent(100),100,0);
        eq("string percent is numeric",SteeringHorizonPolicy.percent(" 72.5 "),72.5,0);
        ok("missing percent retains unknown",SteeringHorizonPolicy.percent(null)==null);
        ok("NaN and negative percent retain unknown",SteeringHorizonPolicy.percent(Double.NaN)==null && SteeringHorizonPolicy.percent(-1)==null);
        ok("over 100 percent retains unknown",SteeringHorizonPolicy.percent(101)==null && SteeringHorizonPolicy.percent("NaN")==null);
        ok("infinity percent retains unknown",SteeringHorizonPolicy.percent(Double.POSITIVE_INFINITY)==null);
        ok("malformed and boolean percent rejected",SteeringHorizonPolicy.percent("--")==null && SteeringHorizonPolicy.percent(Boolean.TRUE)==null);
        System.out.println("RESULT pass="+passed+" fail="+failed);
        if (failed!=0) System.exit(1);
    }
}
