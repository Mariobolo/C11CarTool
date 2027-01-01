package com.c11.cartool.dashboard;

import org.json.JSONObject;

/**
 * 主题 v1.20 `image.blur` 的纯 Java 图像模糊策略：降采样 + 3-pass 可分离盒式模糊（预乘 alpha）。
 * 仅第一次绘制或图片变化时计算，结果由渲染器按键缓存；每帧不再做 CPU 模糊。
 */
final class ImageBlurPolicy {
    static final int MAX_SIDE = 512;
    static final int PASSES = 3;
    private ImageBlurPolicy() { }

    static float radius(JSONObject layer) {
        JSONObject bl = layer == null ? null : layer.optJSONObject("blur");
        if (bl == null) return 0f;
        double r = bl.optDouble("radius", 0);
        if (Double.isNaN(r) || Double.isInfinite(r)) return 0f;
        return (float) Math.max(0, Math.min(64, r));
    }

    /** 2 的幂降采样倍数，使最长边 ≤512；小图保持 1。 */
    static int downsampleFactor(int w, int h) {
        int maxSide = Math.max(Math.max(1, w), Math.max(1, h));
        int factor = 1;
        while (maxSide / factor > MAX_SIDE) factor *= 2;
        return factor;
    }

    static int scaledRadius(float radius, int factor) {
        if (radius <= 0f) return 0;
        return Math.max(1, Math.round(radius / Math.max(1, factor)));
    }

    /**
     * 对 ARGB 像素做预乘 alpha 的可分离盒式模糊；返回新数组，不修改输入。
     * radiusPx ≤0 时返回输入副本。
     */
    static int[] boxBlur(int[] argb, int w, int h, int radiusPx, int passes) {
        if (argb == null || w <= 0 || h <= 0 || argb.length < w * h) return argb == null ? new int[0] : argb.clone();
        int n = w * h;
        int[] r = new int[n], g = new int[n], b = new int[n], a = new int[n];
        for (int i = 0; i < n; i++) {
            int c = argb[i];
            int al = (c >>> 24) & 0xFF;
            a[i] = al;
            r[i] = ((c >>> 16) & 0xFF) * al / 255;
            g[i] = ((c >>> 8) & 0xFF) * al / 255;
            b[i] = (c & 0xFF) * al / 255;
        }
        if (radiusPx > 0) {
            int p = Math.max(1, Math.min(4, passes));
            for (int k = 0; k < p; k++) {
                r = blurChannel(r, w, h, radiusPx);
                g = blurChannel(g, w, h, radiusPx);
                b = blurChannel(b, w, h, radiusPx);
                a = blurChannel(a, w, h, radiusPx);
            }
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int al = Math.max(0, Math.min(255, a[i]));
            int rr = al <= 0 ? 0 : Math.min(255, Math.max(0, Math.round(r[i] * 255f / al)));
            int gg = al <= 0 ? 0 : Math.min(255, Math.max(0, Math.round(g[i] * 255f / al)));
            int bb = al <= 0 ? 0 : Math.min(255, Math.max(0, Math.round(b[i] * 255f / al)));
            out[i] = (al << 24) | (rr << 16) | (gg << 8) | bb;
        }
        return out;
    }

    private static int[] blurChannel(int[] src, int w, int h, int r) {
        int n = w * h;
        int[] tmp = new int[n], dst = new int[n];
        int div = r * 2 + 1;
        // 横向滑窗（边缘钳制）
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sum = 0;
            for (int dx = -r; dx <= r; dx++) sum += src[row + clamp(dx, 0, w - 1)];
            for (int x = 0; x < w; x++) {
                tmp[row + x] = sum / div;
                int addX = clamp(x + r + 1, 0, w - 1);
                int remX = clamp(x - r, 0, w - 1);
                sum += src[row + addX] - src[row + remX];
            }
        }
        // 纵向滑窗
        for (int x = 0; x < w; x++) {
            int sum = 0;
            for (int dy = -r; dy <= r; dy++) sum += tmp[clamp(dy, 0, h - 1) * w + x];
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = sum / div;
                int addY = clamp(y + r + 1, 0, h - 1);
                int remY = clamp(y - r, 0, h - 1);
                sum += tmp[addY * w + x] - tmp[remY * w + x];
            }
        }
        return dst;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
