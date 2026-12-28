package com.c11.cartool.dashboard;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** CarTool 主题安全策略纯 JVM 自测：ID/路径、Base64 资源上限、位图采样边界。 */
public final class ThemeHardeningSelfTest {
    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }

    private static void eq(String name, Object actual, Object expected) {
        check(name + " (actual=" + actual + ", expected=" + expected + ")",
                actual == null ? expected == null : actual.equals(expected));
    }

    private static void expectIae(String name, Runnable r) {
        try { r.run(); check(name + " rejects IllegalArgumentException", false); }
        catch (IllegalArgumentException e) { check(name + " rejects IllegalArgumentException", true); }
        catch (Throwable t) { check(name + " wrong rejection " + t, false); }
    }

    private static String repeat(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }

    public static void main(String[] args) {
        try {
            // ---------- ID / 文件名 ----------
            for (String ok : new String[]{"a", "A1", "custom", "a_b-C9", "x" + repeat('y', 63)}) {
                check("valid id " + ok.length() + " chars", ThemeIdPolicy.isValid(ok));
            }
            for (String bad : new String[]{null, "", " ", "-bad", "_bad", ".bad", "a.b", "a/b", "a\\b", "../x", "a b", "a:b", "主题", "x\n", "x" + repeat('y', 64)}) {
                check("invalid id rejected len=" + (bad == null ? -1 : bad.length()), !ThemeIdPolicy.isValid(bad));
            }
            for (String r : new String[]{"default", "minimal_clear", "full", "full_clear",
                    "builtin_style_1", "builtin_style_2", "builtin_style_3", "builtin_style_4"}) {
                check("reserved id not stored: " + r, ThemeIdPolicy.isValid(r) && ThemeIdPolicy.isReserved(r) && !ThemeIdPolicy.isStoredId(r));
            }
            check("custom id is stored", ThemeIdPolicy.isStoredId("custom_1"));
            eq("fileNameFor valid", ThemeIdPolicy.fileNameFor("custom_1"), "custom_1.cpdash.json");
            eq("idFromFileName valid", ThemeIdPolicy.idFromFileName("custom_1.cpdash.json"), "custom_1");
            for (String badName : new String[]{null, "", "custom.json", "default.cpdash.json", "minimal_clear.cpdash.json", "../x.cpdash.json", "a/b.cpdash.json", "a.cpdash.json.bak", ".cpdash.json", "custom.CPDASH.JSON"}) {
                check("unsafe file name ignored: " + badName, ThemeIdPolicy.idFromFileName(badName) == null);
            }
            for (String bad : new String[]{"../x", "a/b", "default", null, "", "a b"}) {
                expectIae("fileNameFor rejects " + bad, new Runnable() { @Override public void run() { ThemeIdPolicy.fileNameFor(bad); } });
            }

            // ---------- Base64 / Data URI ----------
            eq("png Hello padded", new String(ThemeAssetPolicy.decodeDataUri("data:image/png;base64,SGVsbG8="), StandardCharsets.UTF_8), "Hello");
            eq("jpeg unpadded accepted", new String(ThemeAssetPolicy.decodeDataUri("data:image/jpeg;base64,SGVsbG8"), StandardCharsets.UTF_8), "Hello");
            eq("jpg with whitespace accepted", new String(ThemeAssetPolicy.decodeDataUri("data:image/jpg;base64, SGVs\nbG8= "), StandardCharsets.UTF_8), "Hello");
            eq("webp uppercase header accepted", new String(ThemeAssetPolicy.decodeDataUri("DATA:IMAGE/WEBP;BASE64,SGVsbG8="), StandardCharsets.UTF_8), "Hello");
            for (String bad : new String[]{null, "", "http://example.com/a.png", "file:///sdcard/a.png", "data:image/png,SGVsbG8=", "data:image/gif;base64,SGVsbG8=", "data:text/plain;base64,SGVsbG8=", "data:image/png;base64,", "data:image/png;base64,   \n", "data:image/png;base64,SGVs!G8=", "data:image/png;base64,SG=V", "data:image/png;base64,A", "data:image/png;base64,AAAAA", "data:image/png;base64,====", "data:image/png;base64,A===", "data:image/png;base64,AA=A"}) {
                final String f = bad;
                expectIae("bad data URI rejected " + (bad == null ? "null" : bad.length()), new Runnable() { @Override public void run() { ThemeAssetPolicy.decodeDataUri(f); } });
            }
            String tooLongEncoded = "data:image/png;base64," + repeat('A', ThemeAssetPolicy.MAX_BASE64_CHARS + 4);
            expectIae("base64 over encoded cap rejected before decode", new Runnable() { @Override public void run() { ThemeAssetPolicy.decodeDataUri(tooLongEncoded); } });
            String maxFits = "data:image/png;base64," + repeat('A', ThemeAssetPolicy.MAX_BASE64_CHARS - 4);
            eq("largest base64 that decodes under 1MB accepted", ThemeAssetPolicy.decodeDataUri(maxFits).length, ThemeAssetPolicy.MAX_ASSET_BYTES - 1);
            String decodesTwoOver = "data:image/png;base64," + repeat('A', ThemeAssetPolicy.MAX_BASE64_CHARS);
            expectIae("encoded cap still decoding over 1MB rejected after exact byte count", new Runnable() { @Override public void run() { ThemeAssetPolicy.decodeDataUri(decodesTwoOver); } });
            check("asset limits sane", ThemeAssetPolicy.MAX_ASSET_BYTES == 1024 * 1024 && ThemeAssetPolicy.MAX_BASE64_CHARS == 1_398_104
                    && ThemeAssetPolicy.MAX_DECODED_PIXELS == 2_000_000 && ThemeAssetPolicy.MAX_SOURCE_SIDE == 16384);

            // ---------- 位图尺寸/采样 ----------
            eq("1x1 sample", ThemeAssetPolicy.sampleSizeForDimensions(1, 1), 1);
            eq("2048x768 canvas no downsample", ThemeAssetPolicy.sampleSizeForDimensions(2048, 768), 1);
            eq("exact 2M pixels accepted at sample 1", ThemeAssetPolicy.sampleSizeForDimensions(2000, 1000), 1);
            eq("just over 2M pixels samples to 2", ThemeAssetPolicy.sampleSizeForDimensions(2001, 1000), 2);
            eq("3000x1000 samples to 2", ThemeAssetPolicy.sampleSizeForDimensions(3000, 1000), 2);
            eq("2048 square samples to 2", ThemeAssetPolicy.sampleSizeForDimensions(2048, 2048), 2);
            eq("4K UHD samples to 4", ThemeAssetPolicy.sampleSizeForDimensions(4096, 2160), 4);
            eq("8K square samples to 8", ThemeAssetPolicy.sampleSizeForDimensions(8192, 8192), 8);
            eq("16K square max source samples to 16", ThemeAssetPolicy.sampleSizeForDimensions(16384, 16384), 16);
            eq("thin 16K strip samples to side cap", ThemeAssetPolicy.sampleSizeForDimensions(16384, 1), 4);
            eq("thin vertical 16K strip samples to side cap", ThemeAssetPolicy.sampleSizeForDimensions(1, 16384), 4);
            eq("4096 wide accepted sample1", ThemeAssetPolicy.sampleSizeForDimensions(4096, 1), 1);
            eq("4097 wide samples to 2", ThemeAssetPolicy.sampleSizeForDimensions(4097, 1), 2);
            for (final int[] bad : new int[][]{{0, 10}, {10, 0}, {-1, 10}, {10, -1}, {16385, 1}, {1, 16385}, {Integer.MAX_VALUE, Integer.MAX_VALUE}}) {
                expectIae("bad/huge dimensions rejected " + bad[0] + "x" + bad[1], new Runnable() { @Override public void run() { ThemeAssetPolicy.sampleSizeForDimensions(bad[0], bad[1]); } });
            }
            // 所有允许源尺寸的实际采样结果都在像素/边长上限内（边界穷举）。
            int[] dims = {1, 2, 1024, 2047, 2048, 2049, 2160, 3000, 4096, 4097, 8192, 12000, 16384};
            boolean allWithin = true;
            for (int w : dims) for (int h : dims) {
                int s = ThemeAssetPolicy.sampleSizeForDimensions(w, h);
                long dw = ((long) w + s - 1) / s, dh = ((long) h + s - 1) / s;
                if (dw > ThemeAssetPolicy.MAX_DECODED_SIDE || dh > ThemeAssetPolicy.MAX_DECODED_SIDE
                        || dw * dh > ThemeAssetPolicy.MAX_DECODED_PIXELS || (s & (s - 1)) != 0) { allWithin = false; break; }
            }
            check("all allowed dimension combinations fit sample/pixel/side caps", allWithin);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected throwable " + t.getClass().getName() + ": " + t.getMessage());
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
