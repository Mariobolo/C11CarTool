package com.c11.cartool.dashboard;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原厂本地资源白名单（纯 Java，可离线测试）。仅接受随 APK 打包的 OEM 壁纸/状态图标逻辑名，
 * 不接受任意路径、外链或用户输入；资源只在本机使用，不进入公开主题包。
 *
 * <p>逻辑名形如 {@code oem:wallpaper/lake_night}、{@code oem:telltale/operation_day_26}；
 * 文件名由固定前缀 + 受控下标推导，避免路径穿越。{@code oem:} 属于本地资源，
 * 不占用主题内嵌图片（Data URI）的 16MB 解码预算，但仍有独立的尺寸/字节上限。</p>
 */
public final class OemAssets {
    public static final String PREFIX = "oem:";
    /** 本地 OEM 图片单张解码前字节上限：两张 1920×1080 原厂壁纸均在该范围内。 */
    public static final int MAX_BUNDLED_BYTES = 2 * 1024 * 1024;
    /** 本地 OEM 图片尺寸上限（原厂壁纸 1920×1080，留出少量余量，仍拒绝异常巨图）。 */
    public static final int MAX_BUNDLED_WIDTH = 2400;
    public static final int MAX_BUNDLED_HEIGHT = 1200;
    public static final int TELLTALE_COUNT = 33;

    private static final Pattern TELLTALE = Pattern.compile("^oem:telltale/(operation|warning)_(day|night)_(0[1-9]|[12][0-9]|3[0-3])$");

    private OemAssets() { }

    /** 是否为受支持的打包 OEM 资源逻辑名。 */
    public static boolean isBuiltin(String key) {
        return assetPath(key) != null;
    }

    /** 把逻辑名映射为 APK assets 内的相对路径；未知/非法名返回 null，不抛异常。 */
    public static String assetPath(String key) {
        if (key == null) return null;
        String k = key.trim();
        if ("oem:wallpaper/lake_night".equals(k)) return "oem/wallpaper/lake_night.png";
        if ("oem:wallpaper/lake_day".equals(k)) return "oem/wallpaper/lake_day.png";
        Matcher m = TELLTALE.matcher(k);
        if (!m.matches()) return null;
        return "oem/telltales/" + m.group(1).toLowerCase(Locale.ROOT) + "_" + m.group(2).toLowerCase(Locale.ROOT) + "_" + m.group(3) + ".png";
    }

    /** 打包资源总数：2 张原厂壁纸 + 4 组 × 33 张原厂状态图标 = 134。 */
    public static int bundledCount() { return 2 + 4 * TELLTALE_COUNT; }
}
