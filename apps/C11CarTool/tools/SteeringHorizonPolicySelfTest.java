package com.c11.cartool.dashboard;

/** 车友主题全屏水箱背景的转向/电量纯 Java 映射自测，不含 Canvas 或设备实测。 */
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
        eq("max roll now 46", SteeringHorizonPolicy.MAX_ROLL_DEG, 46, 0);
        eq("visual range fallback now 360", SteeringHorizonPolicy.ROLL_RANGE_LIMIT, 360, 0);
        eq("origin level",SteeringHorizonPolicy.pose(0.0,360).bankDeg,0,0);
        eq("left half turn -180 maps -23",SteeringHorizonPolicy.pose(-180.0,360).bankDeg,-23,1e-9);
        eq("right half turn +180 maps +23",SteeringHorizonPolicy.pose(180.0,360).bankDeg,23,1e-9);
        ok("left turn gives negative visual roll (left low / right high water)",SteeringHorizonPolicy.pose(-180.0,360).bankDeg<0);
        ok("right turn gives positive visual roll (right low / left high water)",SteeringHorizonPolicy.pose(180.0,360).bankDeg>0);
        eq("left/right symmetric mapping",-SteeringHorizonPolicy.pose(-180.0,360).bankDeg,SteeringHorizonPolicy.pose(180.0,360).bankDeg,1e-9);
        eq("full left clamps -46",SteeringHorizonPolicy.pose(-900.0,360).bankDeg,-46,0);
        eq("full right clamps +46",SteeringHorizonPolicy.pose(900.0,360).bankDeg,46,0);
        eq("actual car left capture -365.5 clamps -46",SteeringHorizonPolicy.pose(-365.5,360).bankDeg,-46,0);
        eq("actual car right capture +175.7 maps +22.4500",SteeringHorizonPolicy.pose(175.7,360).bankDeg,46*175.7/360.0,1e-9);
        eq("actual neutral +2.9 tiny positive",SteeringHorizonPolicy.pose(2.9,360).bankDeg,46*2.9/360.0,1e-9);
        eq("missing steering keeps level",SteeringHorizonPolicy.pose(null,360).bankDeg,0,0);
        eq("NaN steering keeps level",SteeringHorizonPolicy.pose(Double.NaN,360).bankDeg,0,0);
        eq("positive infinity keeps level",SteeringHorizonPolicy.pose(Double.POSITIVE_INFINITY,360).bankDeg,0,0);
        eq("negative infinity keeps level",SteeringHorizonPolicy.pose(Double.NEGATIVE_INFINITY,360).bankDeg,0,0);
        eq("non-numeric steering keeps level",SteeringHorizonPolicy.pose("--",360).bankDeg,0,0);
        eq("custom maxAngle540 half turn -270 maps -23",SteeringHorizonPolicy.pose(-270.0,540).bankDeg,-23,1e-9);
        eq("too small maxAngle falls back360",SteeringHorizonPolicy.pose(-540.0,10).bankDeg,-46,0);
        eq("NaN maxAngle falls back360",SteeringHorizonPolicy.pose(-180.0,Double.NaN).bankDeg,-23,1e-9);
        eq("percent zero is known",SteeringHorizonPolicy.percent(0),0,0);
        eq("percent 100 is known",SteeringHorizonPolicy.percent(100),100,0);
        eq("string percent is numeric",SteeringHorizonPolicy.percent(" 72.5 "),72.5,0);
        ok("missing percent retains unknown",SteeringHorizonPolicy.percent(null)==null);
        ok("NaN/negative percent retain unknown",SteeringHorizonPolicy.percent(Double.NaN)==null && SteeringHorizonPolicy.percent(-1)==null);
        ok("over 100/infinity percent retain unknown",SteeringHorizonPolicy.percent(101)==null && SteeringHorizonPolicy.percent(Double.POSITIVE_INFINITY)==null);
        ok("malformed and boolean percent rejected",SteeringHorizonPolicy.percent("--")==null && SteeringHorizonPolicy.percent(Boolean.TRUE)==null);
        System.out.println("RESULT pass="+passed+" fail="+failed);
        if (failed!=0) System.exit(1);
    }
}
