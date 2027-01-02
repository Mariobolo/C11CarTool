package com.c11.cartool.adas;

import java.util.LinkedHashMap;
import java.util.Map;

/** A16 后续纯 JVM 自测：ADAS UDP 快照 → DashboardData 字段映射（不依赖 Android/网络）。 */
public final class AdasDashboardMapperSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static Map<String, Object> base() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("vehicle.adasAebModeText", "5");
        m.put("vehicle.adasLkaModeText", "0");
        return m;
    }

    public static void main(String[] args) {
        AdasDashboardMapper.apply(null, true, null); // must not throw

        Map<String, Object> m = base();
        Map<Integer, String> vals = new LinkedHashMap<>();
        vals.put(14102, "3");
        vals.put(14128, "6");
        vals.put(14130, "2");
        vals.put(14113, "1");
        AdasDashboardMapper.apply(m, false, vals);
        ok("not running: adasUdpActive false", Boolean.FALSE.equals(m.get("vehicle.adasUdpActive")));
        ok("not running: new fields show --", "--".equals(m.get("vehicle.adasAccModeText"))
                && "--".equals(m.get("vehicle.adasAccWorkingText")));
        ok("not running: existing raw AEB/LKA kept", "5".equals(m.get("vehicle.adasAebModeText"))
                && "0".equals(m.get("vehicle.adasLkaModeText")));

        Map<String, Object> m2 = base();
        AdasDashboardMapper.apply(m2, true, new LinkedHashMap<Integer, String>());
        ok("running but no values: active false", Boolean.FALSE.equals(m2.get("vehicle.adasUdpActive")));
        ok("running but no values: existing kept, new --", "5".equals(m2.get("vehicle.adasAebModeText"))
                && "0".equals(m2.get("vehicle.adasLkaModeText"))
                && "--".equals(m2.get("vehicle.adasLccStatusText")));

        Map<String, Object> m3 = base();
        vals.put(14105, "1");
        vals.put(14180, "4");
        vals.put(14321, "1");
        vals.put(14302, "1");
        vals.put(14300, "0");
        vals.put(10114, "2");
        vals.put(14141, "1");
        vals.put(14144, "0");
        AdasDashboardMapper.apply(m3, true, vals);
        ok("running+values: active true", Boolean.TRUE.equals(m3.get("vehicle.adasUdpActive")));
        ok("running+values: ACC fields mapped", "3".equals(m3.get("vehicle.adasAccModeText"))
                && "1".equals(m3.get("vehicle.adasAccAvailableText"))
                && "1".equals(m3.get("vehicle.adasAccWorkingText")));
        ok("running+values: ALC/AEB fields mapped", "4".equals(m3.get("vehicle.adasAlcModeText"))
                && "1".equals(m3.get("vehicle.adasAlcAvailableText"))
                && "1".equals(m3.get("vehicle.adasAebAvailableText"))
                && "0".equals(m3.get("vehicle.adasAebWorkingText")));
        ok("running+values: LCC/360/ACC calib mapped", "2".equals(m3.get("vehicle.adasLccStatusText"))
                && "1".equals(m3.get("vehicle.adas360CalibText"))
                && "0".equals(m3.get("vehicle.adasAccCalibText")));
        ok("running+values: existing AEB/LKA overridden only when present",
                "6".equals(m3.get("vehicle.adasAebModeText")) && "2".equals(m3.get("vehicle.adasLkaModeText")));

        Map<String, Object> m4 = base();
        Map<Integer, String> partial = new LinkedHashMap<>();
        partial.put(14102, "1");
        partial.put(14113, "");
        AdasDashboardMapper.apply(m4, true, partial);
        ok("partial map: present mapped, empty shows --", "1".equals(m4.get("vehicle.adasAccModeText"))
                && "--".equals(m4.get("vehicle.adasAccWorkingText")));
        ok("partial map: absent does not override existing raw", "5".equals(m4.get("vehicle.adasAebModeText"))
                && "0".equals(m4.get("vehicle.adasLkaModeText")));
        ok("input values map not mutated", vals.size() == 12 && partial.size() == 2);

        // [B3 实车后回退] raw.someip.<evt> 十六进制 → 仪表字段；UDP 有值时优先
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("raw.someip.14102", "00000000");
        raw.put("raw.someip.14113", "00000000");
        raw.put("raw.someip.14130", "00000000");
        raw.put("raw.someip.14128", "05000000");
        raw.put("raw.someip.14141", "01000000");
        raw.put("raw.someip.14144", "01000000");
        raw.put("raw.someip.14180", "00000000");
        Map<String, Object> m5 = base();
        AdasDashboardMapper.apply(m5, false, new LinkedHashMap<Integer, String>(), raw);
        ok("raw fallback: udpActive=false dataKnown=true source=raw",
                Boolean.FALSE.equals(m5.get("vehicle.adasUdpActive"))
                        && Boolean.TRUE.equals(m5.get("vehicle.adasDataKnown"))
                        && "raw".equals(m5.get("vehicle.adasSource")));
        ok("raw fallback decodes LE hex values",
                "0".equals(m5.get("vehicle.adasAccModeText"))
                        && "0".equals(m5.get("vehicle.adasAccWorkingText"))
                        && "0".equals(m5.get("vehicle.adasLkaModeText"))
                        && "5".equals(m5.get("vehicle.adasAebModeText"))
                        && "1".equals(m5.get("vehicle.adas360CalibText"))
                        && "1".equals(m5.get("vehicle.adasAccCalibText"))
                        && "0".equals(m5.get("vehicle.adasAlcModeText")));
        ok("raw missing events remain --", "--".equals(m5.get("vehicle.adasLccStatusText"))
                && "--".equals(m5.get("vehicle.adasAebAvailableText")));
        ok("raw fallback does not treat non-adas raw keys", "--".equals(m5.get("vehicle.adasAccAvailableText")));

        Map<Integer, String> udp1 = new LinkedHashMap<>();
        udp1.put(14128, "6");
        Map<String, Object> m6 = base();
        AdasDashboardMapper.apply(m6, true, udp1, raw);
        ok("UDP overrides same event while raw fills others",
                Boolean.TRUE.equals(m6.get("vehicle.adasUdpActive"))
                        && "udp".equals(m6.get("vehicle.adasSource"))
                        && "6".equals(m6.get("vehicle.adasAebModeText"))
                        && "0".equals(m6.get("vehicle.adasAccModeText"))
                        && "1".equals(m6.get("vehicle.adas360CalibText")));

        Map<String, Object> m7 = base();
        AdasDashboardMapper.apply(m7, true, vals, raw);
        ok("full UDP values override raw on all present events",
                "3".equals(m7.get("vehicle.adasAccModeText"))
                        && "2".equals(m7.get("vehicle.adasLkaModeText"))
                        && "6".equals(m7.get("vehicle.adasAebModeText")));

        Map<String, Object> m8 = base();
        AdasDashboardMapper.apply(m8, false, null, new LinkedHashMap<String, Object>());
        ok("no UDP/no raw: dataKnown=false source=none, existing raw telemetry kept",
                Boolean.FALSE.equals(m8.get("vehicle.adasDataKnown"))
                        && "none".equals(m8.get("vehicle.adasSource"))
                        && "5".equals(m8.get("vehicle.adasAebModeText"))
                        && "--".equals(m8.get("vehicle.adasAccModeText")));
        ok("decodeRawHex invalid/odd/empty safe",
                "".equals(AdasSignalPolicy.decodeRawHex(null))
                        && "".equals(AdasSignalPolicy.decodeRawHex(""))
                        && "".equals(AdasSignalPolicy.decodeRawHex("123"))
                        && "".equals(AdasSignalPolicy.decodeRawHex("ZZZZ"))
                        && "5".equals(AdasSignalPolicy.decodeRawHex("05000000")));
        ok("collectValues raw-only returns decoded entries", AdasDashboardMapper.collectValues(
                false, null, raw).size() == 7 && "5".equals(AdasDashboardMapper.collectValues(false, null, raw).get(14128)));
        Map<Integer, String> cv = AdasDashboardMapper.collectValues(true, udp1, raw);
        ok("collectValues UDP overrides same event, raw fills rest",
                "6".equals(cv.get(14128)) && "0".equals(cv.get(14102)) && cv.size() == 7);
        ok("collectValues ignores udp values when not running",
                "5".equals(AdasDashboardMapper.collectValues(false, udp1, raw).get(14128)));
        ok("collectValues empty udp + empty raw -> empty", AdasDashboardMapper.collectValues(
                true, new LinkedHashMap<Integer, String>(), new LinkedHashMap<String, Object>()).isEmpty());

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
