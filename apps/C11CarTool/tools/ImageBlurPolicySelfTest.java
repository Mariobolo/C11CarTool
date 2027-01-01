package com.c11.cartool.dashboard;

import org.json.JSONObject;

/** v1.20 image.blur 纯 JVM 策略/模糊算法自测（不含 Android Bitmap/Canvas）。 */
public final class ImageBlurPolicySelfTest {
    private static int passed, failed;
    private static void ok(String name, boolean cond) {
        if (cond) passed++; else failed++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    public static void main(String[] args) throws Exception {
        ok("radius missing = 0", ImageBlurPolicy.radius(new JSONObject("{}")) == 0f);
        ok("radius 14 parsed", ImageBlurPolicy.radius(new JSONObject("{\"blur\":{\"radius\":14}}")) == 14f);
        ok("radius clamped to 64", ImageBlurPolicy.radius(new JSONObject("{\"blur\":{\"radius\":999}}")) == 64f);
        ok("negative radius clamped to 0", ImageBlurPolicy.radius(new JSONObject("{\"blur\":{\"radius\":-9}}")) == 0f);
        ok("downsample 1024x512 -> factor2", ImageBlurPolicy.downsampleFactor(1024, 512) == 2);
        ok("downsample 2048x768 -> factor4", ImageBlurPolicy.downsampleFactor(2048, 768) == 4);
        ok("downsample 512x512 -> factor1", ImageBlurPolicy.downsampleFactor(512, 512) == 1);
        ok("downsample 600x300 -> factor2", ImageBlurPolicy.downsampleFactor(600, 300) == 2);
        ok("scaled radius 14/factor2 = 7", ImageBlurPolicy.scaledRadius(14f, 2) == 7);
        ok("scaled radius 0 = 0", ImageBlurPolicy.scaledRadius(0f, 2) == 0);
        int[] constant = new int[16];
        for (int i = 0; i < constant.length; i++) constant[i] = 0xFF123456;
        int[] blurredConstant = ImageBlurPolicy.boxBlur(constant, 4, 4, 1, 3);
        boolean same = blurredConstant.length == 16;
        for (int c : blurredConstant) if (c != 0xFF123456) same = false;
        ok("constant opaque color preserved", same);
        ok("input array not modified", constant[0] == 0xFF123456);
        int[] transparent = new int[16];
        int[] b0 = ImageBlurPolicy.boxBlur(transparent, 4, 4, 2, 3);
        boolean zero = true;
        for (int c : b0) if (c != 0) zero = false;
        ok("transparent image stays transparent", zero);
        int w = 9, h = 9;
        int[] dot = new int[w * h];
        int center = (h / 2) * w + (w / 2);
        dot[center] = 0xFFFFFFFF;
        int[] bd = ImageBlurPolicy.boxBlur(dot, w, h, 2, 3);
        int ca = (bd[center] >>> 24) & 0xFF;
        int na = (bd[center + 1] >>> 24) & 0xFF;
        int far = (bd[0] >>> 24) & 0xFF;
        ok("dot spread: center alpha lowered and neighbor raised", ca > 0 && ca < 255 && na > 0);
        ok("dot spread: far corner lower than center", far < ca);
        int[] zeroRadius = ImageBlurPolicy.boxBlur(dot, w, h, 0, 3);
        ok("radius 0 returns equal copy", zeroRadius != dot && zeroRadius[center] == 0xFFFFFFFF && zeroRadius[0] == 0);
        System.out.println("RESULT pass=" + passed + " fail=" + failed);
        if (failed != 0) System.exit(1);
    }
}
