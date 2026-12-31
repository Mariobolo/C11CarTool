package com.c11.cartool.dashboard;

import java.util.LinkedHashMap;
import java.util.Map;

/** 充电判定 + 故障计数策略自测（纯 JVM；样本来自 2026-12-31 08:49 实车充电 raw/live）。 */
public final class ChargingPolicySelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static Map<String, Object> sigs() { return new LinkedHashMap<String, Object>(); }
    private static boolean ch(Object status, Object ac, Object dc, Object gun, Object obc, Object cc, Object remain) {
        return ChargingPolicy.isExternalCharging(status, ac, dc, gun, obc, cc, remain);
    }
    public static void main(String[] args) {
        // ---- ChargingPolicy ----
        ok("REAL 08:49 charging: status1 ac0 dc0 gun1 obc2 cc1 remain390 => true",
                ch(1.0, 0.0, 0.0, 1.0, 2.0, 1.0, 390.0));
        ok("old AC evidence still true", ch(1, 1, 0, 0, 0, 0, 0));
        ok("old DC evidence still true", ch(1, 0, 1, 0, 0, 0, 0));
        ok("gun lock alone + status1 true", ch(1, 0, 0, 1, 0, 0, 0));
        ok("CC connect alone + status1 true", ch(1, 0, 0, 0, 0, 1, 0));
        ok("OBC working alone + status1 true", ch(1, 0, 0, 0, 2, 0, 0));
        ok("remaining time alone + status1 true", ch(1, 0, 0, 0, 0, 0, 390));
        ok("status1 with no connection evidence false", !ch(1, 0, 0, 0, 0, 0, 0));
        ok("status0 with all connection bits false", !ch(0, 1, 1, 1, 2, 1, 390));
        ok("status5 internal regen with connection bits false", !ch(5, 0, 0, 0, 0, 0, 0) && !ch(5, 1, 0, 1, 2, 1, 390));
        ok("status2/3/4 not treated as charging", !ch(2, 1, 0, 1, 2, 1, 390) && !ch(3, 1, 0, 1, 2, 1, 390) && !ch(4, 1, 0, 1, 2, 1, 390));
        ok("missing status false even with gun/CC/OBC", !ch(null, 1, 1, 1, 2, 1, 390) && !ch("--", 1, 1, 1, 2, 1, 390));
        ok("numeric strings accepted", ch("1", "0", "0", "1", "2", "1", "390"));
        ok("remaining 0/negative not evidence", !ch(1, 0, 0, 0, 0, 0, 0) && !ch(1, 0, 0, 0, 0, 0, -1));
        ok("OBC negative not evidence", !ch(1, 0, 0, 0, -1, 0, 0));
        ok("OBC1 positive counts as working", ch(1, 0, 0, 0, 1, 0, 0));
        ok("NaN/Infinity status or bits neutral", !ch(Double.NaN, 0, 0, 0, 0, 0, 0) && !ch(1, Double.NaN, 0, 0, 0, 0, Double.POSITIVE_INFINITY));
        ok("boolean not numeric evidence", !ch(1, true, false, false, false, false, false));
        ok("whitespace numeric string accepted", ch(" 1 ", " 0 ", "0", " 1 ", "0", "0", "0"));
        ok("trailing junk string rejected", !ch("1x", 0, 0, 0, 0, 0, 0) && !ch(1, 0, 0, "1a", 0, 0, 0));

        // ---- FaultPolicy ----
        Map<String, Object> chargingSig = sigs();
        chargingSig.put("signal.fault.vehicle", "off");
        chargingSig.put("signal.fault.braking", "off");
        chargingSig.put("signal.fault.rmcuWarningLevel", "off");
        chargingSig.put("signal.fault.bmsWarningLevel", "off");
        chargingSig.put("signal.fault.eps", "off");
        chargingSig.put("signal.fault.esp", "on");
        chargingSig.put("signal.fault.abs", "on");
        chargingSig.put("signal.fault.ebd", "on");
        chargingSig.put("signal.fault.avh", "on");
        chargingSig.put("signal.fault.esci", "on");
        ok("REAL 08:54 charging: five lamp-derived on but charging => faultCount 0", FaultPolicy.countFaults(chargingSig, true) == 0);
        ok("same lamp states while NOT charging still counted 5", FaultPolicy.countFaults(chargingSig, false) == 5);
        Map<String, Object> mixed = sigs();
        mixed.put("signal.fault.esp", "on"); mixed.put("signal.fault.abs", "on");
        mixed.put("signal.fault.vehicle", "on"); mixed.put("signal.fault.braking", "on");
        mixed.put("signal.fault.bmsWarningLevel", "on");
        ok("charging: real confirmed sources still counted (vehicle/braking/bms=3)", FaultPolicy.countFaults(mixed, true) == 3);
        ok("not charging: mixed counts all five", FaultPolicy.countFaults(mixed, false) == 5);
        ok("charging: genuine eps fault still counted", FaultPolicy.countFaults(mapOf("signal.fault.eps", "on", "signal.fault.esp", "on"), true) == 1);
        ok("charging: unknown future fault name still counted", FaultPolicy.countFaults(mapOf("signal.fault.motorTemp", "on", "signal.fault.avh", "on"), true) == 1);
        Map<String, Object> unknownVals = sigs();
        unknownVals.put("signal.fault.vehicle", "off");
        unknownVals.put("signal.fault.esp", "1");
        unknownVals.put("signal.fault.abs", "true");
        unknownVals.put("signal.fault.ebd", "unknown");
        ok("off / unknown values not counted", FaultPolicy.countFaults(unknownVals, true) == 0);
        ok("only exact 'on' counted even charging lamp", FaultPolicy.countFaults(mapOf("signal.fault.esp", "ON", "signal.fault.abs", "on"), false) == 1);
        ok("non-fault signals ignored", FaultPolicy.countFaults(mapOf("signal.gear", "on", "signal.turn", "on", "signal.fault.esp", "off"), false) == 0);
        ok("null/empty signals => 0", FaultPolicy.countFaults(null, true) == 0 && FaultPolicy.countFaults(new LinkedHashMap<String, Object>(), false) == 0);
        ok("null key ignored safely", FaultPolicy.countFaults(mapOf((String) null, "on", "signal.fault.esp", "on"), true) == 0);
        ok("charging lamp-derived whitelist exact", FaultPolicy.LAMP_DERIVED_DURING_CHARGING.size() == 5
                && FaultPolicy.LAMP_DERIVED_DURING_CHARGING.contains("esp") && !FaultPolicy.LAMP_DERIVED_DURING_CHARGING.contains("vehicle"));
        // ---- integration intent: charging wins over regen ----
        ok("charging overrides negative power regen in MotionFxPolicy", !MotionFxPolicy.regenActive(-6.15, true) && MotionFxPolicy.regenActive(-6.15, false));
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> m = new LinkedHashMap<String, Object>(); m.put(k1, v1); m.put(k2, v2); return m;
    }
    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2, String k3, Object v3, String k4, Object v4) {
        Map<String, Object> m = mapOf(k1, v1, k2, v2); m.put(k3, v3); m.put(k4, v4); return m;
    }
    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2, String k3, Object v3) {
        Map<String, Object> m = mapOf(k1, v1, k2, v2); m.put(k3, v3); return m;
    }
    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2, String k3, Object v3,
                                             String k4, Object v4, String k5, Object v5, String k6, Object v6,
                                             String k7, Object v7, String k8, Object v8) {
        Map<String, Object> m = mapOf(k1, v1, k2, v2); m.put(k3, v3); m.put(k4, v4); m.put(k5, v5); m.put(k6, v6); m.put(k7, v7); m.put(k8, v8); return m;
    }
}
