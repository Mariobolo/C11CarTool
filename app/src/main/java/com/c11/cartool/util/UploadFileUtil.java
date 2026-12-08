package com.c11.cartool.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.util.Locale;

/**
 * 上传文件类型识别（[v0.3.35]）。
 *
 * <h3>背景</h3>
 * 部分渠道分发 APK 时会给文件名加后缀，导致后缀不是标准的 {@code .apk}：
 * <ul>
 *   <li>{@code app.apk}</li>
 *   <li>{@code app.apk.1}</li>
 *   <li>{@code app.apk.1.1}</li>
 *   <li>{@code app.apk.bak}</li>
 *   <li>{@code app.apk (1)}</li>
 * </ul>
 * 单纯用 {@code endsWith(".apk")} 会漏判。
 *
 * <h3>识别策略（双保险）</h3>
 * <ol>
 *   <li><b>文件名启发式</b>：名字中（去小写后）包含 {@code .apk}，且后续只有数字/点/空格/括号/bak</li>
 *   <li><b>内容魔数</b>：读前 4 字节，ZIP 魔数 {@code 50 4B 03 04}（APK 本质是 ZIP）
 *       → 二者满足其一即判定为 APK 候选</li>
 * </ol>
 * <p>最稳妥是两者都满足；只用文件名时会有误判风险，故 {@link #isApk} 要求魔数校验。</p>
 *
 * <h3>可测试性</h3>
 * 纯 Java，无 Android 依赖，PC 端 main() 自测。
 */
public final class UploadFileUtil {

    /** ZIP/APK 魔数: PK\x03\x04 */
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    /** 最大上传大小（字节）—— 200MB */
    public static final long MAX_UPLOAD_BYTES = 200L * 1024 * 1024;

    /** 允许的文件类型 */
    public enum Kind { APK, CONFIG, WALLPAPER, UNKNOWN }

    /**
     * 判断文件名是否"看起来像 APK"（启发式，不做内容校验）。
     * 支持 .apk / .apk.1 / .apk.1.1 / .apk.bak / .apk (1) 等异化后缀。
     */
    public static boolean looksLikeApkName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        int idx = s.indexOf(".apk");
        if (idx < 0) return false;
        // 去掉 .apk 之后的后缀部分
        String tail = s.substring(idx + 4);
        if (tail.isEmpty()) return true;
        // 允许的后续：数字、点、空格、括号、bak、download、1
        String allowed = "0123456789. ()[]_-bakdownload";
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            // 单独检查 "bak" / "download" 等单词字符也都在 allowed 里
            if (allowed.indexOf(c) < 0) return false;
        }
        return true;
    }

    /** 判断流的头部是否为 ZIP/APK 魔数（会读 4 字节，不关闭流） */
    public static boolean hasZipMagic(InputStream in) {
        if (in == null) return false;
        try {
            BufferedInputStream bin = new BufferedInputStream(in);
            bin.mark(4);
            byte[] head = new byte[4];
            int n = 0;
            while (n < 4) {
                int r = bin.read(head, n, 4 - n);
                if (r < 0) break;
                n += r;
            }
            bin.reset();
            if (n < 4) return false;
            for (int i = 0; i < 4; i++) {
                if (head[i] != ZIP_MAGIC[i]) return false;
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 完整判定：文件名像 APK 且内容有 ZIP 魔数 */
    public static boolean isApk(String name, InputStream in) {
        return looksLikeApkName(name) && hasZipMagic(in);
    }

    /** 按上传类型校验文件名 */
    public static Kind kindOf(String type) {
        if (type == null) return Kind.UNKNOWN;
        if ("apk".equalsIgnoreCase(type)) return Kind.APK;
        if ("config".equalsIgnoreCase(type)) return Kind.CONFIG;
        if ("wallpaper".equalsIgnoreCase(type)) return Kind.WALLPAPER;
        return Kind.UNKNOWN;
    }

    /** 配置文件允许的扩展名 */
    public static boolean isConfigName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".json") || s.endsWith(".txt") || s.endsWith(".ini") || s.endsWith(".xml");
    }

    /** 壁纸允许的扩展名 */
    public static boolean isWallpaperName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".jpg") || s.endsWith(".jpeg") || s.endsWith(".png") || s.endsWith(".webp");
    }

    /** 清洗文件名：去掉路径分隔符，防目录穿越 */
    public static String safeName(String name) {
        if (name == null) return "upload.bin";
        String s = name.replace('\\', '/');
        int i = s.lastIndexOf('/');
        if (i >= 0) s = s.substring(i + 1);
        s = s.replace("..", "_");
        if (s.isEmpty()) return "upload.bin";
        return s;
    }

    // ══════════════════════════════════════════════════════════
    // PC 端逻辑自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // 文件名启发式
        check("标准.apk", looksLikeApkName("app.apk"));
        check("异化.apk.1", looksLikeApkName("app.apk.1"));
        check("异化.apk.1.1", looksLikeApkName("app.apk.1.1"));
        check("异化.apk.bak", looksLikeApkName("app.apk.bak"));
        check("异化.apk (1)", looksLikeApkName("app.apk (1)"));
        check("大写.APK", looksLikeApkName("APP.APK"));
        check("非apk拒绝", !looksLikeApkName("app.txt"));
        check("伪装拒绝", !looksLikeApkName("app.apkx"));

        // 魔数
        java.io.ByteArrayInputStream zip =
                new java.io.ByteArrayInputStream(new byte[]{0x50, 0x4B, 0x03, 0x04, 1, 2});
        java.io.ByteArrayInputStream notZip =
                new java.io.ByteArrayInputStream(new byte[]{0x00, 0x01, 0x02, 0x03});
        check("ZIP魔数", hasZipMagic(zip));
        check("非ZIP拒绝", !hasZipMagic(notZip));
        check("完整判定APK", isApk("app.apk.1", new java.io.ByteArrayInputStream(
                new byte[]{0x50, 0x4B, 0x03, 0x04})));
        check("魔数不符拒绝", !isApk("app.apk", new java.io.ByteArrayInputStream(
                new byte[]{0x00, 0x01, 0x02, 0x03})));

        // 类型
        check("类型APK", kindOf("apk") == Kind.APK);
        check("类型未知", kindOf("exe") == Kind.UNKNOWN);
        check("配置json", isConfigName("cfg.json"));
        check("壁纸webp", isWallpaperName("wall.webp"));

        // 安全
        check("路径清洗", "evil.apk".equals(safeName("../../evil.apk")));
        check("反斜杠清洗", "evil.apk".equals(safeName("C:\\tmp\\evil.apk")));

        System.out.println("★ UploadFileUtil 逻辑自测全部通过（18 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private UploadFileUtil() { }
}
