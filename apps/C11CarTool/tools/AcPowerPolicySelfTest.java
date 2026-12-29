package com.c11.cartool.api;

/** 空调ON风量决策纯JVM测试：0风量必须补非零档，已有风量不覆盖，读取异常fail-closed。 */
public final class AcPowerPolicySelfTest {
    private static int pass, fail;
    private static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }
    private static void eq(String name, Object a, Object e) {
        check(name + " actual=" + a + " expected=" + e, a == null ? e == null : a.equals(e));
    }
    public static void main(String[] args) {
        eq("default fan conservative low", AcPowerPolicy.targetFan(0), 1);
        eq("remembered valid fan reused", AcPowerPolicy.targetFan(4), 4);
        eq("invalid saved below range -> default", AcPowerPolicy.targetFan(-1), 1);
        eq("invalid saved above range -> default", AcPowerPolicy.targetFan(8), 1);
        eq("stored valid retained", AcPowerPolicy.storedFan(7), 7);
        eq("stored zero means none", AcPowerPolicy.storedFan(0), 0);
        check("wind0 requires fan write", AcPowerPolicy.needsFanWrite(0));
        check("wind1 no fan write", !AcPowerPolicy.needsFanWrite(1));
        check("wind7 no fan write", !AcPowerPolicy.needsFanWrite(7));
        check("negative wind unknown", !AcPowerPolicy.knownWind(-1));
        check("wind8 unknown", !AcPowerPolicy.knownWind(8));
        eq("parse settings numeric string", AcPowerPolicy.parseWindFromSettingsJson("{\"success\":true,\"values\":{\"strCarAirWind\":\"0\",\"other\":3}}"), 0);
        eq("parse settings numeric int", AcPowerPolicy.parseWindFromSettingsJson("{\"values\":{\"strCarAirWind\":5}}"), 5);
        eq("parse settings missing -> -1", AcPowerPolicy.parseWindFromSettingsJson("{\"values\":{\"x\":1}}"), -1);
        eq("parse settings null -> -1", AcPowerPolicy.parseWindFromSettingsJson(null), -1);
        eq("parse settings negative -> -1", AcPowerPolicy.parseWindFromSettingsJson("{\"strCarAirWind\":-2}"), -1);
        eq("parse settings too high -> -1", AcPowerPolicy.parseWindFromSettingsJson("{\"strCarAirWind\":8}"), -1);
        eq("parse settings malformed value -> -1", AcPowerPolicy.parseWindFromSettingsJson("\"strCarAirWind\":\"x\""), -1);
        eq("fan path parse3", AcPowerPolicy.fanSpeedFromControlPath("/api/car/control?cmd=ac.fan&speed=3"), 3);
        eq("fan path with token parse7", AcPowerPolicy.fanSpeedFromControlPath("/api/car/control?cmd=ac.fan&speed=7&t=abc"), 7);
        eq("fan path speed0 invalid", AcPowerPolicy.fanSpeedFromControlPath("/api/car/control?cmd=ac.fan&speed=0"), -1);
        eq("fan path speed8 invalid", AcPowerPolicy.fanSpeedFromControlPath("/api/car/control?cmd=ac.fan&speed=8"), -1);
        eq("other command not fan", AcPowerPolicy.fanSpeedFromControlPath("/api/car/control?cmd=ac.power&state=on"), -1);
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
