package com.c11.cartool.dashboard;

import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.HashMap;
import java.util.Map;

/** [0.8.0-rc.17] 原生 Canvas 动效层：油门蓝白弧、80%橙红功率弧、透视速度线、回收雨滴、充电蓄水池+右→左雨滴。 */
public final class DashboardFx {
    private static final float W = 2048f, H = 768f;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Map<String, Bitmap> cache = new HashMap<String, Bitmap>();
    private volatile boolean active = false;

    public boolean isActive() { return active; }

    private static double hash(double n) { return Math.abs(Math.sin(n * 127.1 + 311.7) * 43758.5453) % 1.0; }
    private static double clamp(double v, double a, double b) { return Math.max(a, Math.min(b, v)); }
    private static double smooth(double t) { return t < 0.12 ? t / 0.12 : (t > 0.9 ? (1 - t) / 0.1 : 1); }
    private static double num(Object o, double def) { if (o instanceof Number) return ((Number) o).doubleValue(); try { return Double.parseDouble(String.valueOf(o)); } catch (Throwable t) { return def; } }
    private static boolean truthy(Object o) { return o instanceof Boolean ? ((Boolean) o) : "true".equalsIgnoreCase(String.valueOf(o)); }

    public void draw(Canvas c, Map<String, Object> s, long nowMs) {
        double sp = num(s.get("vehicle.speedKmh"), 0), pw = num(s.get("vehicle.powerValue"), 0);
        double th = clamp(num(s.get("vehicle.throttleFxPct"), 0) / 100.0, 0, 1);
        boolean charging = truthy(s.get("vehicle.extCharging"));
        double soc = clamp(num(s.get("vehicle.chargeSocPct"), num(s.get("vehicle.socPercent"), 0)) / 100.0, 0, 1);
        boolean day = !truthy(s.get("sys.darkMode")); // sys.darkMode=true 夜间；白天时用较柔和的日间色
        boolean regen = MotionFxPolicy.regenActive(pw, charging);
        boolean speedRays = MotionFxPolicy.speedRaysVisible(sp);
        boolean any = charging || th > 0.01 || speedRays || regen || pw > 15;
        active = any;
        if (!any) return;
        double now = nowMs / 1000.0;
        int save = c.save();
        try {
            c.clipRect(0, 0, W, H);
            // 充电特效与动能回收绿色互斥：充电时只画蓄水池，不画回收绿晕/回收雨点。
            if (charging) { drawCharging(c, now, pw, soc, day); return; }
            float h = (float) (240.0 * Math.pow(th, 0.9));
            if (th > 0.01) {
                c.drawBitmap(arcBitmap(h, day, false), null, new RectF(0, 0, W, H), null);
                float pInt = (float) clamp((pw - 15.0) / 15.0, 0, 1);
                if (pInt > 0.01) {
                    Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
                    ap.setAlpha((int) (255 * pInt));
                    c.drawBitmap(arcBitmap(h * 0.8f, day, true), null, new RectF(0, 0, W, H), ap);
                }
            }
            if (speedRays) {
                double sInt = MotionFxPolicy.speedRayIntensity(sp, pw);
                if (sInt > 0.001) drawRays(c, now, sp, sInt, day);
            }
            if (regen) drawRegen(c, now, day);
        } catch (Throwable ignored) {
        } finally {
            c.restoreToCount(save);
        }
    }

    private Bitmap arcBitmap(float hLogical, boolean day, boolean power) {
        int hb = Math.max(4, Math.round(hLogical / 4f) * 4);
        String key = (power ? "P" : "B") + (day ? "d" : "n") + hb;
        Bitmap b = cache.get(key);
        if (b != null) return b;
        b = Bitmap.createBitmap(512, 192, Bitmap.Config.ARGB_8888);
        Canvas x = new Canvas(b);
        float y0 = 188f, lx = power ? 51f : 8f, rx = power ? 461f : 504f, cx = 256f, hs = hb * 0.25f;
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        bp.setMaskFilter(new BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL));
        int c0, c1, c2;
        if (power) {
            c0 = day ? 0xE6E08A05 : 0xB8FFA82D; c1 = day ? 0xBFE55A20 : 0x76FF7037; c2 = day ? 0x4DD93535 : 0x12FF413C;
        } else {
            c0 = day ? 0xE60B57E6 : 0xA31269FF; c1 = day ? 0xB03B8CFF : 0x6B46B9FF; c2 = day ? 0x3370B8FF : 0x10E1F5FF;
        }
        bp.setShader(new LinearGradient(0, y0, 0, y0 - 2 * hs, new int[]{c0, c1, c2}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        Path path = new Path();
        path.moveTo(lx, y0); path.quadTo(cx, y0 - 2 * hs, rx, y0); path.lineTo(rx + 20, y0 + 20); path.lineTo(lx - 20, y0 + 20); path.close();
        x.drawPath(path, bp);
        cache.put(key, b);
        return b;
    }

    private void drawRays(Canvas c, double now, double sp, double inten, boolean day) {
        Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lp.setStyle(Paint.Style.STROKE);
        lp.setStrokeCap(Paint.Cap.ROUND);
        lp.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        float vx = 1024f, vy = 384f; // 0.10.21: 透视消失点降到屏幕一半高（768/2）
        int n = 20;
        for (int i = 0; i < n; i++) {
            int ai = (int) Math.floor((i + 0.5) * 56 / n);
            double u = (ai + hash(ai + 3) * 0.55) / 56.0, ang = -1.12 + 2.24 * u, rad = 1500;
            float ax = (float) (vx + Math.sin(ang) * rad), ay = (float) (vy + Math.cos(ang) * rad);
            double a2 = 0.55 + hash(ai + 9) * 0.9, a3 = hash(ai + 17) * 0.25;
            double ph = ((now * (0.44 + sp / 78.0) + hash(i + 31) * 0.93 + a3) % 1.0);
            double fade = smooth(ph);
            if (fade <= 0.002) continue;
            double len = (0.17 + 0.14 * a2) * clamp(inten, 0.2, 1), p2 = Math.max(0, ph - len);
            float x1 = (float) (vx + (ax - vx) * (1 - ph)), y1 = (float) (vy + (ay - vy) * (1 - ph));
            float x2 = (float) (vx + (ax - vx) * (1 - p2)), y2 = (float) (vy + (ay - vy) * (1 - p2));
            int al = (int) (255 * clamp(inten * fade, 0, 1));
            int[] rgb = day ? new int[]{225, 62, 28} : new int[]{255, 70, 48};
            gradLine(c, lp, x2, y2, x1, y1, rgb, (int) (al * 0.62), 6.2f);
            int[] rgb2 = day ? new int[]{170, 32, 16} : new int[]{255, 242, 230};
            gradLine(c, lp, x2, y2, x1, y1, rgb2, al, 2.3f);
        }
    }

    private void gradLine(Canvas c, Paint lp, float x1, float y1, float x2, float y2, int[] rgb, int alpha, float width) {
        lp.setShader(new LinearGradient(x1, y1, x2, y2, new int[]{
                Color.argb(0, rgb[0], rgb[1], rgb[2]), Color.argb((int) (alpha * 0.35), rgb[0], rgb[1], rgb[2]),
                Color.argb((int) (alpha * 0.9), rgb[0], rgb[1], rgb[2]), Color.argb(0, rgb[0], rgb[1], rgb[2])},
                new float[]{0f, 0.30f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        lp.setStrokeWidth(width);
        c.drawLine(x1, y1, x2, y2, lp);
    }

    private void radial(Canvas c, Paint rp, float x, float y, float r, int[] rgb, int alpha) {
        if (alpha <= 0 || r <= 0) return;
        rp.setShader(new RadialGradient(x, y, r, new int[]{Color.argb(alpha, rgb[0], rgb[1], rgb[2]), Color.argb((int) (alpha * 0.42), rgb[0], rgb[1], rgb[2]), Color.argb(0, rgb[0], rgb[1], rgb[2])}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, rp);
    }

    /**
     * 动能回收（0.10.17）：绿色常亮，不随瞬时回收功率呼吸或变暗；顶部羽化带由 340px 缩短为 176px，
     * 亮度更早到位，边界更清楚。激活期间同时落下 24 颗小型雨点（细短尾+亮点，约 1.8–4.2px 半径）；
     * 充电时入口早已返回 drawCharging，本方法不会被调用，所以回收绿层与充电绿池不会叠加。
     */
    private void drawRegen(Canvas c, double now, boolean day) {
        float base = day ? 0.92f : 1.0f;
        // 短羽化绿带：从 H-176 开始，仅 0.10 行程即升至 16% alpha，0.72 行程达到 72%，边界清晰且仍柔和。
        final float top = H - 176f;
        Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        gp.setShader(new LinearGradient(0, top, 0, H, new int[]{
                0x001EFF96, Color.argb((int) (255 * 0.16f * base), 45, 255, 165), Color.argb((int) (255 * 0.42f * base), 55, 255, 175),
                Color.argb((int) (255 * 0.72f * base), 80, 255, 190), Color.argb((int) (255 * 0.88f * base), 110, 255, 200)},
                new float[]{0f, 0.10f, 0.38f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, top, W, H, gp);
        // 底部绿色光池：常亮，缩小半径与羽化距离（430→360，主亮度保持在中心 56% 内）。
        Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
        rp.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        for (int k = 0; k < 4; k++) {
            float gx = W * (0.12f + 0.19f * k);
            rp.setShader(new RadialGradient(gx, H + 8, 360, new int[]{Color.argb((int) (255 * 0.30 * base), 55, 255, 170), Color.argb((int) (255 * 0.12 * base), 35, 255, 150), 0x001EFF96}, new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(gx - 360, H - 352, gx + 360, H + 12, rp);
        }
        // 回收小雨点：只在动能回收激活时绘制，恒亮、不闪烁；细短尾向下落，与充电的 32 条长横向流光区分。
        Paint tail = new Paint(Paint.ANTI_ALIAS_FLAG);
        tail.setStyle(Paint.Style.STROKE); tail.setStrokeCap(Paint.Cap.ROUND);
        tail.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        for (int i = 0; i < 24; i++) {
            float x = (float) (W * (0.035 + 0.93 * hash(i + 41)));
            double ph = ((now * (0.30 + 0.12 * hash(i + 53)) + hash(i + 67)) % 1.0);
            float y = (float) (H - 210 + ph * 204);
            float r = (float) (1.8 + hash(i + 71) * 2.4);
            float a = (float) (clamp(Math.sin(Math.PI * Math.min(1, ph * 1.06)), 0, 1) * base);
            int[] rgb = i % 4 == 0 ? new int[]{245, 255, 250} : new int[]{125, 255, 205};
            float tailLen = r * (2.6f + 1.6f * (float) hash(i + 79));
            tail.setShader(new LinearGradient(x, y - tailLen, x, y, new int[]{Color.argb(0, 125, 255, 205), Color.argb((int) (255 * 0.62f * a), rgb[0], rgb[1], rgb[2])}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            tail.setStrokeWidth(Math.max(1.2f, r * 0.72f));
            c.drawLine(x, y - tailLen, x, y, tail);
            radial(c, rp, x, y, r * 1.55f, rgb, (int) (255 * a));
        }
    }

    private Bitmap reservoirBitmap(float bwLogical, boolean day) {
        int keyW = Math.round(bwLogical / 8f) * 8;
        String key = "R" + (day ? "d" : "n") + keyW;
        Bitmap b = cache.get(key);
        if (b != null) return b;
        b = Bitmap.createBitmap(512, 192, Bitmap.Config.ARGB_8888);
        Canvas x = new Canvas(b);
        Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
        vp.setShader(new LinearGradient(0, 0, 0, 192, new int[]{
                day ? 0x66007A4F : 0x29B4D073, day ? 0x8C009462 : 0x4DE6A032, day ? 0xB000B070 : 0x7A28FFA5, day ? 0xCC00C47E : 0xAD69FFC3},
                new float[]{0f, 0.35f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        x.drawRect(0, 0, 512, 192, vp);
        Paint mp = new Paint(Paint.ANTI_ALIAS_FLAG);
        mp.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        float xr = (float) (clamp(bwLogical / W, 0, 1) * 512), fade = Math.max(18f, 80f / W * 512f);
        mp.setShader(new LinearGradient(0, 0, 512, 0, new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0x00FFFFFF, 0x00FFFFFF}, new float[]{0f, Math.max(0f, (xr - fade) / 512f), Math.min(1f, Math.max(0.001f, (xr + 4) / 512f)), 1f}, Shader.TileMode.CLAMP));
        x.drawRect(0, 0, 512, 192, mp);
        cache.put(key, b);
        return b;
    }

    private void drawCharging(Canvas c, double now, double pw, double soc, boolean day) {
        float bw = (float) Math.max(2, W * soc), cp = (float) Math.abs(pw);
        float inten = (float) clamp(cp / 25f, 0.42, 1), base = day ? 0.92f : 0.98f;
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        bp.setAlpha((int) (255 * (0.55f + 0.45f * inten)));
        c.drawBitmap(reservoirBitmap(bw, day), null, new RectF(0, 0, W, H), bp);
        Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
        rp.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        for (int k = 0; k < 6; k++) {
            float rx = (float) ((0.08 + 0.84 * hash(k + 401)) * bw + Math.sin(now * (0.38 + 0.14 * hash(k + 411)) + k) * 26);
            float ry = (float) (H * (0.18 + 0.68 * hash(k + 421))), rr = (float) Math.min(Math.max(bw * 0.55, 140), 260 + 160 * hash(k + 431));
            int al = (int) (255 * (0.06 + 0.10 * hash(k + 441)) * base * inten);
            rp.setShader(new RadialGradient(rx, ry, rr, new int[]{Color.argb(al, 150, 255, 215), Color.argb((int) (al * 0.55), 50, 255, 170), 0x0028FFA0}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(rx, ry, rr, rp);
        }
        for (int i = 0; i < 20; i++) {
            double ph = ((now * (0.055 + 0.07 * hash(i + 451)) + hash(i + 461)) % 1.0);
            float x = (float) (bw - ph * bw * 0.92), y = (float) (H * (0.12 + 0.82 * hash(i + 471)) + Math.sin(now * 0.6 + i) * 8);
            float a = (float) (clamp(Math.sin(Math.PI * Math.min(1, ph * 1.05)), 0, 1) * inten * base * 0.55), r = (float) (1.8 + hash(i + 481) * 4.6);
            radial(c, rp, x, y, r * 2.8f, day ? (i % 3 == 0 ? new int[]{0, 140, 88} : new int[]{0, 170, 105}) : (i % 3 == 0 ? new int[]{240, 255, 248} : new int[]{110, 255, 195}), (int) (255 * a));
        }
        double travel = Math.max(84, W - bw) + 30;
        Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
        dp.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        dp.setStyle(Paint.Style.STROKE); dp.setStrokeCap(Paint.Cap.ROUND);
        Paint hp = new Paint(Paint.ANTI_ALIAS_FLAG);
        hp.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        for (int i = 0; i < 32; i++) {
            double ph = ((now * (0.44 + 0.40 * inten) + hash(i + 501)) % 1.0);
            float x = (float) (W - ph * travel), y = (float) (10 + hash(i + 511) * (H - 20) + Math.sin(now * 1.2 + i) * 3);
            if (x < bw - 4) continue;
            double fi = clamp(ph / 0.10, 0, 1), fo = clamp((1 - ph) / 0.28, 0, 1);
            float a = (float) (smooth(clamp(ph, 0, 1)) * fi * fo * inten * (day ? 0.55 : 0.98)), r = (float) (2.0 + hash(i + 521) * 4.0);
            float tl = Math.min(70, Math.max(18, r * 11));
            int[] cr = day ? (i % 3 == 0 ? new int[]{0, 125, 80} : new int[]{0, 172, 108}) : (i % 3 == 0 ? new int[]{240, 255, 248} : new int[]{110, 255, 195});
            dp.setShader(new LinearGradient(x, 0, x + tl, 0, new int[]{Color.argb((int) (255 * a * 0.5), cr[0], cr[1], cr[2]), Color.argb(0, 40, 255, 160)}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            dp.setStrokeWidth(r * 0.9f);
            c.drawLine(x, y, x + tl, y, dp);
            radial(c, hp, x, y, r * 3.0f, cr, (int) (255 * a));
        }
        // 蓄水池右边界吸收光带
        Paint eg = new Paint(Paint.ANTI_ALIAS_FLAG);
        eg.setXfermode(day ? null : new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        float bx = bw;
        eg.setShader(new LinearGradient(bx - 36, 0, bx + 26, 0, new int[]{0x0028FFAA, Color.argb((int) (255 * 0.16 * base * inten), 150, 255, 215), 0x0028FFA0}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(bx - 36, 0, bx + 26, H, eg);
    }
}
