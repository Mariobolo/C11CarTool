package com.c11.cartool.dashboard;

import java.util.HashMap;
import java.util.Map;

/** 车灯 raw.someip.<evt> 小端解码自测；纯 JVM，不依赖 Android 或车机。 */
public final class LightStatePolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else { fail++; System.out.println("FAIL " + name); }
    }
    private static Map<String, Object> raw(String evt, String hex) {
        Map<String, Object> m = new HashMap<>();
        m.put("raw.someip." + evt, hex);
        return m;
    }
    public static void main(String[] args) {
        ok("missing raw map is off", !LightStatePolicy.on(null, LightStatePolicy.EVT_POSITION_LIGHT));
        ok("missing evt is off", !LightStatePolicy.on(new HashMap<String, Object>(), LightStatePolicy.EVT_LOW_BEAM));
        ok("little-endian 1 is on", LightStatePolicy.on(raw("9112", "01000000"), LightStatePolicy.EVT_POSITION_LIGHT));
        ok("zero is off", !LightStatePolicy.on(raw("9112", "00000000"), LightStatePolicy.EVT_POSITION_LIGHT));
        ok("low beam on", LightStatePolicy.on(raw("9113", "01000000"), LightStatePolicy.EVT_LOW_BEAM));
        ok("high beam on", LightStatePolicy.on(raw("9114", "01000000"), LightStatePolicy.EVT_HIGH_BEAM));
        ok("rear fog on", LightStatePolicy.on(raw("9117", "01000000"), LightStatePolicy.EVT_REAR_FOG));
        ok("brake lamp on", LightStatePolicy.on(raw("9121", "01000000"), LightStatePolicy.EVT_BRAKE_LAMP));
        ok("uppercase hex accepted", LightStatePolicy.on(raw("9113", "01000000"), 9113));
        ok("0x prefix accepted", LightStatePolicy.on(raw("9114", "0x01000000"), 9114));
        ok("wrong evt is not treated as another light", !LightStatePolicy.on(raw("9113", "01000000"), 9112));
        ok("non-hex is off", !LightStatePolicy.on(raw("9112", "zz"), 9112));
        ok("odd-length hex is off", !LightStatePolicy.on(raw("9112", "010"), 9112));
        ok("empty hex is off", !LightStatePolicy.on(raw("9112", ""), 9112));
        ok("non-zero in high byte counts", LightStatePolicy.on(raw("9112", "00000001"), 9112));
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
