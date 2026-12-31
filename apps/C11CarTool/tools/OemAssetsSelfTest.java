package com.c11.cartool.dashboard;

/** 原厂本地资源白名单策略自测（纯 JVM；APK 内实际 PNG 解码由构建后资源检查与真机验收覆盖）。 */
public final class OemAssetsSelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    public static void main(String[] args) {
        ok("wallpaper night listed", OemAssets.isBuiltin("oem:wallpaper/lake_night")
                && "oem/wallpaper/lake_night.png".equals(OemAssets.assetPath("oem:wallpaper/lake_night")));
        ok("wallpaper day listed", OemAssets.isBuiltin("oem:wallpaper/lake_day")
                && "oem/wallpaper/lake_day.png".equals(OemAssets.assetPath("oem:wallpaper/lake_day")));
        ok("bundle count 134", OemAssets.bundledCount() == 134);
        boolean all = true;
        for (String fam : new String[]{"operation", "warning"}) {
            for (String mode : new String[]{"day", "night"}) {
                for (int n = 1; n <= 33; n++) {
                    String key = "oem:telltale/" + fam + "_" + mode + "_" + String.format(java.util.Locale.ROOT, "%02d", n);
                    String p = OemAssets.assetPath(key);
                    if (p == null || !p.equals("oem/telltales/" + fam + "_" + mode + "_" + String.format(java.util.Locale.ROOT, "%02d", n) + ".png")) all = false;
                }
            }
        }
        ok("all 132 telltale logical names map to packaged paths", all);
        ok("night warning 23 used by fault badge", "oem/telltales/warning_night_23.png".equals(OemAssets.assetPath("oem:telltale/warning_night_23")));
        ok("day warning 23 used by light fault badge", "oem/telltales/warning_day_23.png".equals(OemAssets.assetPath("oem:telltale/warning_day_23")));
        ok("operation P icon reserved by index only", "oem/telltales/operation_night_26.png".equals(OemAssets.assetPath("oem:telltale/operation_night_26")));
        ok("null rejected", !OemAssets.isBuiltin(null) && OemAssets.assetPath(null) == null);
        ok("empty rejected", !OemAssets.isBuiltin(""));
        ok("plain asset path rejected", !OemAssets.isBuiltin("oem/wallpaper/lake_night.png"));
        ok("data uri not builtin", !OemAssets.isBuiltin("data:image/png;base64,AAAA"));
        ok("unknown wallpaper rejected", !OemAssets.isBuiltin("oem:wallpaper/other"));
        ok("traversal ../ rejected", !OemAssets.isBuiltin("oem:wallpaper/../fonts/NotoSansSC-VF"));
        ok("traversal encoded rejected", !OemAssets.isBuiltin("oem:telltale/operation_day_..%2f..%2fmanifest"));
        ok("tell tale index 00 rejected", !OemAssets.isBuiltin("oem:telltale/operation_day_00"));
        ok("tell tale index 34 rejected", !OemAssets.isBuiltin("oem:telltale/operation_day_34"));
        ok("tell tale index 1 not zero padded rejected", !OemAssets.isBuiltin("oem:telltale/operation_day_1"));
        ok("tell tale family rejected", !OemAssets.isBuiltin("oem:telltale/car_state_01"));
        ok("tell tale mode rejected", !OemAssets.isBuiltin("oem:telltale/operation_dusk_01"));
        ok("uppercase rejected", !OemAssets.isBuiltin("oem:telltale/OPERATION_day_01"));
        ok("extra suffix rejected", !OemAssets.isBuiltin("oem:telltale/operation_day_01.png"));
        ok("absolute path rejected", !OemAssets.isBuiltin("/oem/wallpaper/lake_night"));
        ok("limits sane", OemAssets.MAX_BUNDLED_BYTES == 2 * 1024 * 1024
                && OemAssets.MAX_BUNDLED_WIDTH == 2400 && OemAssets.MAX_BUNDLED_HEIGHT == 1200);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
