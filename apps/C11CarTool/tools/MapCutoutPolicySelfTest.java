package com.c11.cartool.dashboard;

/** A15 双屏地图挖洞几何/双条件门控纯 JVM 自测（不依赖 Android/Canvas）。 */
public final class MapCutoutPolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    public static void main(String[] args) {
        int[] r720 = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, 1920, 720);
        ok("720x720 right cutout [1200,0,1920,720]",
                java.util.Arrays.equals(r720, new int[]{1200, 0, 1920, 720}));
        int[] r35 = MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_560x480, 1920, 720);
        ok("560x480 right-top cutout [1360,0,1920,480]",
                java.util.Arrays.equals(r35, new int[]{1360, 0, 1920, 480}));
        ok("NONE mode returns empty", MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_NONE, 1920, 720).length == 0);
        ok("unknown mode returns empty", MapCutoutPolicy.cutoutFor(99, 1920, 720).length == 0);
        ok("too small screen returns empty", MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_720, 640, 480).length == 0
                && MapCutoutPolicy.cutoutFor(MapCutoutPolicy.MODE_RIGHT_560x480, 500, 480).length == 0);
        ok("valid cutout passes rect validation", MapCutoutPolicy.isValidRect(r720, 1920, 720)
                && MapCutoutPolicy.isValidRect(r35, 1920, 720));
        ok("small/out-of-screen rect rejected", !MapCutoutPolicy.isValidRect(new int[]{0, 0, 63, 64}, 1920, 720)
                && !MapCutoutPolicy.isValidRect(new int[]{1800, 0, 1921, 720}, 1920, 720)
                && !MapCutoutPolicy.isValidRect(new int[]{0, 0, 720, 721}, 1920, 720)
                && !MapCutoutPolicy.isValidRect(null, 1920, 720));
        ok("reveal requires both yieldConfirmed AND directVerified",
                MapCutoutPolicy.canReveal(true, true, r720, 1920, 720)
                        && !MapCutoutPolicy.canReveal(false, true, r720, 1920, 720)
                        && !MapCutoutPolicy.canReveal(true, false, r720, 1920, 720)
                        && !MapCutoutPolicy.canReveal(false, false, r720, 1920, 720));
        ok("reveal requires valid cutout",
                !MapCutoutPolicy.canReveal(true, true, new int[0], 1920, 720)
                        && !MapCutoutPolicy.canReveal(true, true, new int[]{0, 0, 10, 10}, 1920, 720));
        ok("fallback reason YIELD_NOT_CONFIRMED has priority",
                "YIELD_NOT_CONFIRMED".equals(MapCutoutPolicy.fallbackReason(false, false, r720, 1920, 720))
                        && "YIELD_NOT_CONFIRMED".equals(MapCutoutPolicy.fallbackReason(false, true, r720, 1920, 720)));
        ok("fallback reason MAP_NOT_VERIFIED then NO_CUTOUT then OK",
                "MAP_NOT_VERIFIED".equals(MapCutoutPolicy.fallbackReason(true, false, r720, 1920, 720))
                        && "NO_CUTOUT".equals(MapCutoutPolicy.fallbackReason(true, true, new int[0], 1920, 720))
                        && "OK".equals(MapCutoutPolicy.fallbackReason(true, true, r720, 1920, 720)));
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
