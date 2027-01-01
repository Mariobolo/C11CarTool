package com.c11.cartool.dashboard;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;


import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [0.8.0-rc.26] 只读原生矢量可视化：方向盘随 6106 转角转动、车辆俯视图（转向灯/双闪、刹车灯、外接充电、能量回收、车锁、车门未关），
 * 以及顶栏 status chips。车身默认使用 APK 内打包的实拍俯视图，缺资源时回退 Canvas 矢量车身；不发任何车控指令。
 *
 * 数据口径：
 *  - 转角 vehicle.steeringAngle（6106，单位°）；仅数值有效才转动，缺失显示 "--°" 且轮盘回正灰显。视觉限幅 ±maxAngle（默认 540°）。
 *    符号约定：正角=左转（轮盘逆时针），负角=右转；该左右符号为离线假设，需实车核对，若相反只需把 rotate(-angle) 取反。
 *  - 转向灯/双闪：leftTurnOn/rightTurnOn/hazardOn + turnBlinkOn（仅闪烁亮相位点亮）。
 *  - 刹车灯：brakeLampText=="开"（9121 raw）。外接充电：extCharging。回收：!extCharging && powerValue < -1。
 *  - 车锁：vehicle.locked（9144 bool，可空）；兼容 lockText "已锁"/"未锁"。
 *  - 车门：仅 vehicle.anyDoorOpen；为真时四门位置一起琥珀高亮 + 通用“车门未关”，不指明哪一扇；为假/未知不高亮。
 *  - 前照灯/位置灯/远光无可靠源：只画未点亮灯罩装饰，不发光、不当真实状态。
 */
public final class VehicleVisuals {
    private VehicleVisuals() { }

    private static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    private static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface COND = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    private static final int D_TEXT = 0xFFF2F7FF, D_SUB = 0xFFA9BCD2, D_DIM = 0xFF6F86A0, D_ACCENT = 0xFF4D9BFF, D_CYAN = 0xFF4CE0FF,
            D_OK = 0xFF32E39B, D_WARN = 0xFFFFC14A, D_AMBER = 0xFFFFB224, D_ERROR = 0xFF5A8FFC, D_PANEL = 0xCC0D1725, D_TRACK = 0xFF2A3C52;
    private static final int L_TEXT = 0xFF0B1626, L_SUB = 0xFF3D5168, L_DIM = 0xFF7A8DA3, L_ACCENT = 0xFF1565E8, L_CYAN = 0xFF0E9BD8,
            L_OK = 0xFF0D9F5F, L_WARN = 0xFFB45309, L_AMBER = 0xFFD97706, L_ERROR = 0xFFD92D20, L_PANEL = 0xE6FFFFFF, L_TRACK = 0xFFC5D2E0;

    private static double num(Object o, double def) {
        if (o instanceof Number) { double d = ((Number) o).doubleValue(); return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d; }
        if (o != null) { try { double d = Double.parseDouble(String.valueOf(o).trim()); return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d; } catch (Throwable ignored) { } }
        return def;
    }
    private static boolean truthy(Object o) {
        if (o instanceof Boolean) return ((Boolean) o);
        return "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o)) || "on".equalsIgnoreCase(String.valueOf(o));
    }
    private static float lf(JSONObject l, String k, float d) {
        if (l == null) return d;
        double v = l.optDouble(k, d);
        return (Double.isNaN(v) || Double.isInfinite(v)) ? d : (float) v;
    }
    private static boolean dark(Map<String, Object> s) {
        Object d = s == null ? null : s.get("sys.darkMode");
        return !(d instanceof Boolean && !((Boolean) d));
    }
    private static int col(boolean dark, int darkColor, int lightColor) { return dark ? darkColor : lightColor; }
    private static int alpha(int color, int a) { return (color & 0x00FFFFFF) | ((Math.max(0, Math.min(255, a))) << 24); }
    private static float clamp(float v, float a, float b) { return Math.max(a, Math.min(b, v)); }
    private static double clamp(double v, double a, double b) { return Math.max(a, Math.min(b, v)); }
    // 只加载打包进本 APK 的 RAW 图；不读取下载目录、网络路径或模板提供的任意文件。
    private static volatile Context sContext;
    public static void setApplicationContext(Context context) {
        if (context != null) sContext = context.getApplicationContext();
    }
    private static volatile Bitmap sCarBitMap;
    private static volatile boolean sCarTried;
    private static Bitmap bundledCar() {
        if (sCarTried) return sCarBitMap;
        synchronized (VehicleVisuals.class) {
            if (sCarTried) return sCarBitMap;
            try {
                Context ctx = sContext;
                Resources res = ctx == null ? null : ctx.getResources();
                if (res != null) {
                    int id = res.getIdentifier("che_tu_c11_topview", "raw", ctx.getPackageName());
                    if (id != 0) sCarBitMap = BitmapFactory.decodeResource(res, id);
                }
            } catch (RuntimeException ignored) { }
            // 只在启动时尝试，不因单帧缺资源反复解码；找不到回退原矢量车身。
            sCarTried = true;
            return sCarBitMap;
        }
    }
    private static Paint fill(int color) { Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setStyle(Paint.Style.FILL); p.setColor(color); return p; }
    private static Paint stroke(int color, float w, Paint.Cap cap) { Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(w); p.setStrokeCap(cap); p.setStrokeJoin(Paint.Join.ROUND); return p; }
    private static Paint text(int color, float size, Typeface tf, Paint.Align align) { Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(color); p.setTextSize(size); p.setTypeface(tf); p.setTextAlign(align); return p; }
    private static float measure(String s, Paint p) { return s == null ? 0f : p.measureText(s); }

    // =====================================================================================
    // 1) 方向盘：固定外圈刻度盘 + 可旋转三辐轮盘 + 中心回正/角度/百分比
    // =====================================================================================
    public static boolean drawSteering(Canvas c, JSONObject l, Map<String, Object> s, long nowMs) {
        boolean dk = dark(s);
        int kText = col(dk, D_TEXT, L_TEXT), kSub = col(dk, D_SUB, L_SUB), kDim = col(dk, D_DIM, L_DIM), kAcc = col(dk, D_ACCENT, L_ACCENT),
                kCyan = col(dk, D_CYAN, L_CYAN), kOk = col(dk, D_OK, L_OK), kWarn = col(dk, D_WARN, L_WARN), kTrack = col(dk, D_TRACK, L_TRACK);
        float x = lf(l, "x", 0), y = lf(l, "y", 0), w = lf(l, "w", 360), h = lf(l, "h", 380);
        float cx = x + w * 0.5f, cy = y + h * 0.46f;
        float size = Math.min(w, h);
        float R = size * 0.34f;
        float maxA = lf(l, "maxAngle", 540f);
        if (maxA < 90f) maxA = 540f;
        Object sa = s == null ? null : s.get("vehicle.steeringAngle");
        boolean known = sa instanceof Number && !Double.isNaN(((Number) sa).doubleValue()) && !Double.isInfinite(((Number) sa).doubleValue());
        double raw = known ? ((Number) sa).doubleValue() : 0;
        double a = clamp(raw, -maxA, maxA);
        float gaugeR = R * 1.16f;
        double zeroCv = 270.0, spanCv = 120.0; // 画布角：270°=正上方；+角(左转)向逆时针(210°)移动
        double ga = zeroCv - (a / maxA) * spanCv;

        int save = c.save();
        try {
            c.clipRect(0f, 0f, 2048f, 768f);
            // 玻璃底盘：压住背景速度线，让轮盘有独立层次
            Paint bd = new Paint(Paint.ANTI_ALIAS_FLAG);
            bd.setShader(new RadialGradient(cx, cy, R * 1.62f, new int[]{
                    dk ? 0xE60A111D : 0xF2FFFFFF, dk ? 0xB80A111D : 0xD9F4F8FF, dk ? 0x000A111D : 0x00F4F8FF}, new float[]{0f, 0.74f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, R * 1.62f, bd);
            Paint ringStroke = stroke(alpha(kAcc, 70), 1.6f, Paint.Cap.ROUND);
            c.drawCircle(cx, cy, R * 1.50f, ringStroke);
            ringStroke.setColor(alpha(kAcc, 26)); ringStroke.setStrokeWidth(6f);
            c.drawCircle(cx, cy, R * 1.50f, ringStroke);

            // 固定角度弧 + 刻度（±maxA 映射到顶部左右各 120°）
            RectF oval = new RectF(cx - gaugeR, cy - gaugeR, cx + gaugeR, cy + gaugeR);
            Paint arc = stroke(alpha(kTrack, dk ? 190 : 230), R * 0.05f, Paint.Cap.ROUND);
            c.drawArc(oval, 150f, 240f, false, arc);
            if (known && Math.abs(a) > 0.15) {
                float s0 = (float) Math.min(zeroCv, ga), sw = (float) Math.abs(zeroCv - ga);
                arc.setColor(kAcc); arc.setAlpha(235);
                c.drawArc(oval, s0, sw, false, arc);
                // 指针光点
                double pr = Math.toRadians(ga);
                float px = cx + (float) Math.cos(pr) * gaugeR, py = cy + (float) Math.sin(pr) * gaugeR;
                Paint dot = fill(kCyan); c.drawCircle(px, py, R * 0.065f, dot);
                Paint dot2 = fill(0xFFFFFFFF); c.drawCircle(px, py, R * 0.03f, dot2);
            }
            // 刻度：-maxA..+maxA，每 60° 一根小刻度，每 180° 一根主刻度
            Paint tick = stroke(0, R * 0.022f, Paint.Cap.ROUND);
            for (int i = -9; i <= 9; i++) {
                double val = i * 60.0;
                if (Math.abs(val) > maxA + 0.01) continue;
                double ang = zeroCv - (val / maxA) * spanCv;
                double rad = Math.toRadians(ang);
                boolean major = (i % 3 == 0);
                boolean hot = known && Math.abs(a) > 0.3 && ((a > 0 && val >= 0 && val <= a + 0.01) || (a < 0 && val <= 0 && val >= a - 0.01));
                float r1 = gaugeR + R * (major ? 0.070f : 0.058f);
                float r2 = gaugeR + R * (major ? 0.150f : 0.112f);
                if (i == 0) { r2 += R * 0.035f; tick.setStrokeWidth(R * 0.034f); }
                else tick.setStrokeWidth(R * (major ? 0.030f : 0.018f));
                tick.setColor(i == 0 ? kCyan : (hot ? kAcc : alpha(kDim, major ? 220 : 140)));
                float cs = (float) Math.cos(rad), sn = (float) Math.sin(rad);
                c.drawLine(cx + cs * r1, cy + sn * r1, cx + cs * r2, cy + sn * r2, tick);
            }
            // 刻度数字：-maxA / -maxA/2 / 0 / +maxA/2 / +maxA
            Paint lab = text(kDim, R * 0.115f, MED, Paint.Align.CENTER);
            Paint.FontMetrics lfm = lab.getFontMetrics();
            for (int i = -2; i <= 2; i++) {
                double val = i * maxA / 2.0;
                double ang = zeroCv - (val / maxA) * spanCv;
                double rad = Math.toRadians(ang);
                float rr = gaugeR + R * 0.285f;
                float tx = cx + (float) Math.cos(rad) * rr, ty = cy + (float) Math.sin(rad) * rr - (lfm.ascent + lfm.descent) * 0.5f;
                lab.setColor(i == 0 ? kCyan : kDim);
                String txt = i == 0 ? "0" : (i > 0 ? "+" + Math.round(val) : String.valueOf(Math.round(val)));
                c.drawText(txt, tx, ty, lab);
            }

            // ---------------- 旋转的轮盘 ----------------
            int saveR = c.save();
            c.rotate((float) (-a), cx, cy);
            // 投影 + 皮革/金属外圈
            Paint rim = stroke(0x77000000, R * 0.185f, Paint.Cap.ROUND);
            c.drawCircle(cx, cy + R * 0.035f, R, rim);
            rim.setColor(0xFF0B1018); rim.setStrokeWidth(R * 0.175f);
            c.drawCircle(cx, cy, R, rim);
            SweepGradient sg = new SweepGradient(cx, cy, new int[]{
                    0xFF1A2432, 0xFF2C3E55, 0xFF6E8AA8, 0xFF2A3A4E, 0xFF131B27, 0xFF26374C, 0xFF8AA6C2, 0xFF344B64,
                    0xFF18222F, 0xFF2B3D52, 0xFF6E8AA8, 0xFF1A2432}, null);
            Paint rg = new Paint(Paint.ANTI_ALIAS_FLAG); rg.setStyle(Paint.Style.STROKE); rg.setStrokeWidth(R * 0.112f); rg.setShader(sg);
            c.drawCircle(cx, cy, R, rg);
            Paint rimHi = stroke(alpha(kCyan, dk ? 70 : 70), R * 0.018f, Paint.Cap.ROUND);
            c.drawCircle(cx, cy, R - R * 0.062f, rimHi);
            c.drawCircle(cx, cy, R + R * 0.060f, rimHi);
            // 12 点方向回正标记（随盘转动）
            Paint mark = fill(kCyan);
            RectF mf = new RectF(cx - R * 0.032f, cy - R - R * 0.050f, cx + R * 0.032f, cy - R + R * 0.050f);
            c.drawRoundRect(mf, R * 0.032f, R * 0.032f, mark);
            Paint grip = fill(0x33000000);
            c.drawCircle(cx - R * 0.94f, cy, R * 0.075f, grip);
            c.drawCircle(cx + R * 0.94f, cy, R * 0.075f, grip);

            // 三辐：左/右/下，带金属高光
            int[] spokeAngles = {0, 180, 90};
            for (int i = 0; i < spokeAngles.length; i++) {
                int sv = c.save();
                c.rotate(spokeAngles[i], cx, cy);
                Path sp = new Path();
                sp.moveTo(cx + R * 0.16f, cy - R * 0.115f);
                sp.lineTo(cx + R * 0.56f, cy - R * 0.088f);
                sp.quadTo(cx + R * 0.80f, cy - R * 0.072f, cx + R * 0.955f, cy - R * 0.060f);
                sp.lineTo(cx + R * 0.955f, cy + R * 0.060f);
                sp.quadTo(cx + R * 0.80f, cy + R * 0.072f, cx + R * 0.56f, cy + R * 0.088f);
                sp.lineTo(cx + R * 0.16f, cy + R * 0.115f);
                sp.close();
                Paint spf = new Paint(Paint.ANTI_ALIAS_FLAG);
                spf.setShader(new LinearGradient(cx + R * 0.16f, cy - R * 0.10f, cx + R * 0.30f, cy + R * 0.11f,
                        new int[]{0xFF93AECB, 0xFF405A78, 0xFF1C2A3C}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                c.drawPath(sp, spf);
                Paint spe = stroke(0x66A9C6E6, R * 0.018f, Paint.Cap.ROUND);
                c.drawLine(cx + R * 0.18f, cy - R * 0.098f, cx + R * 0.55f, cy - R * 0.074f, spe);
                c.restoreToCount(sv);
            }
            c.restoreToCount(saveR);
            // 中心喇叭区 / 读数（固定不随轮盘旋转，保证数字始终正向可读）
            float hubR = R * 0.375f;
            Paint hub = new Paint(Paint.ANTI_ALIAS_FLAG);
            hub.setShader(new RadialGradient(cx - R * 0.09f, cy - R * 0.11f, hubR * 1.35f,
                    new int[]{0xFF415A77, 0xFF1B2A3D, 0xFF0A111B}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, hubR, hub);
            c.drawCircle(cx, cy + R * 0.01f, hubR, stroke(dk ? 0x997FA3C8 : 0xAA4D6F96, R * 0.030f, Paint.Cap.ROUND));
            c.drawCircle(cx, cy, hubR - R * 0.062f, stroke(0x55000000, R * 0.022f, Paint.Cap.ROUND));
            Paint hv = text(known ? (Math.abs(a) < 1.5 ? kOk : kText) : kDim, R * 0.245f, COND, Paint.Align.CENTER);
            String degTxt = known ? ((a > 0.5 ? "+" : "") + Math.round(a) + "°") : "--°";
            c.drawText(degTxt, cx, cy + R * 0.045f, hv);
            String sub = !known ? "转角未知" : (Math.abs(a) < 1.5 ? "回正" : ((a > 0 ? "左转 " : "右转 ") + Math.round(Math.abs(a) / maxA * 100) + "%"));
            Paint hs = text(!known ? kDim : (Math.abs(a) < 1.5 ? kOk : kCyan), R * 0.118f, MED, Paint.Align.CENTER);
            c.drawText(sub, cx, cy + R * 0.275f, hs);
            // 底部小字：说明数据源/限幅（仅装饰，不抢核心）
            Paint foot = text(alpha(kDim, 190), R * 0.098f, MED, Paint.Align.CENTER);
            String fs = known ? ("6106 · 限幅 ±" + Math.round(maxA) + "°") : "6106 · 转角未收到";
            c.drawText(fs, cx, y + h - 2f, foot);
        } catch (Throwable ignored) {
        } finally {
            c.restoreToCount(save);
        }
        return known && Math.abs(a) > 0.5;
    }

    private static final Paint WATER_FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint WATER_LINE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint WATER_SHADE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint WATER_CLEAR = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private static final Paint WATER_FEATHER = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF WATER_BOUNDS = new RectF(0f, 0f, WaterLayout.WIDTH, WaterLayout.HEIGHT);
    private static final Map<Object, WaterMotion> WATER_MOTION = new java.util.WeakHashMap<>();
    private static LinearGradient sWaterClearMask;
    private static float sWaterClearMaskWidth = -1f;
    private static long sWaterLastFrameMs = Long.MIN_VALUE;

    /**
     * 0.10.16 起的水层遮罩：必须覆盖整条 2048 画布，并在中央 [w, W-w] 的 alpha 严格为 0。
     * 0.10.15 只在左右两个矩形上做 DST_IN，中央没有参与混合，所以中间仍透出完整水线/色带。
     * 0.10.20：中部留空边界改为 7 段对称缓出曲线（外缘不透明 → 向中央平滑衰减到 0），
     * 消除栏内缘看起来被“一刀截断”的生硬感；中央 [w, W-w] 仍严格全透明。
     * 这里用一条全宽线性渐变：外缘不透明 → 栏内缘透明 → 中央透明 → 右缘恢复。
     */
    private static String sWaterClearMaskKey;
    private static void ensureWaterClearMask(float sideW, org.json.JSONObject spec, boolean darkMode) {
        // 0.10.25：水栏羽化直接跟随当前模式（夜间 gl/gr、白天 gl_light/gr_light）的背景遮罩参数；
        // 主题 water.fade.dark / water.fade.light 与对应可见遮罩的 stops/alpha 完全一致。
        float[] leftPos = {0f, 0.42f, 1f};
        float[] leftAlpha = darkMode ? new float[]{250f / 255f, 224f / 255f, 0f} : new float[]{250f / 255f, 230f / 255f, 0f};
        org.json.JSONObject fade = spec == null ? null : spec.optJSONObject("fade");
        if (fade != null) {
            org.json.JSONObject modeFade = fade.optJSONObject(darkMode ? "dark" : "light");
            if (modeFade != null) fade = modeFade;
            org.json.JSONArray ps = fade.optJSONArray("pos"), as = fade.optJSONArray("alpha");
            if (ps != null && as != null && ps.length() >= 2 && ps.length() == as.length()) {
                float[] p2 = new float[ps.length()], a2 = new float[as.length()];
                boolean ok = true;
                for (int i = 0; i < ps.length(); i++) {
                    p2[i] = (float) ps.optDouble(i, 0); a2[i] = (float) as.optDouble(i, 0);
                    if (i > 0 && p2[i] <= p2[i - 1]) ok = false;
                    if (p2[i] < 0 || p2[i] > 1 || a2[i] < 0 || a2[i] > 1) ok = false;
                }
                if (ok) { leftPos = p2; leftAlpha = a2; }
            }
        }
        String key = sideW + "/" + java.util.Arrays.toString(leftPos) + "/" + java.util.Arrays.toString(leftAlpha);
        if (sWaterClearMask != null && key.equals(sWaterClearMaskKey)) return;
        final float W = WaterLayout.WIDTH;
        float k = sideW / W;
        int n = leftPos.length;
        // 左右两栏各自拥有内缘 alpha=0 的 stop；中间两个零 alpha 位置不同，不能用同一个 stop 代替。
        // 0.10.36 修复：旧版 2*n-1 且索引 2*n-2-i 在 i=n-1 时与左栏零 stop 冲突，
        // 导致左栏内缘没有羽化（alpha 一路线性拖到右侧内缘），右栏却正常。
        int[] colors = new int[2 * n];
        float[] pos = new float[2 * n];
        for (int i = 0; i < n; i++) {
            int a = Math.round(Math.max(0f, Math.min(1f, leftAlpha[i])) * 255f);
            colors[i] = (a << 24) | 0x00050505;
            pos[i] = leftPos[i] * k;
            colors[2 * n - 1 - i] = colors[i];
            pos[2 * n - 1 - i] = 1f - leftPos[i] * k;
        }
        sWaterClearMask = new LinearGradient(0f, 0f, W, 0f, colors, pos, Shader.TileMode.CLAMP);
        sWaterClearMaskWidth = sideW; sWaterClearMaskKey = key;
    }

    /**
     * 极简程序水（0.10.16）：只保留一片柔和渐变水体 + 一条低幅水线（柔光晕 + 清晰主线两道描边）。
     * 已移除全部折光带、碎光和分层描边；不再有多条平行波纹。
     * 留空主题只为左右两条侧栏各自建立闭合水体路径，再在整层上做全宽 DST_IN；中央必清零。
     * 满铺主题直接画全宽，不经 saveLayer/DST_IN，并保留底边闭合与轻量暗角。
     */
    static boolean drawWaterBackground(Canvas c, JSONObject l, Map<String, Object> s, float tiltDeg, long nowMs) {
        if (c == null || l == null) return false;
        boolean dk = dark(s);
        Double pct = SteeringHorizonPolicy.percent(s == null ? null : s.get("vehicle.socPercent"));
        int soc = pct == null ? -1 : (int) Math.round(pct);
        final float W = WaterLayout.WIDTH, H = WaterLayout.HEIGHT;
        JSONObject spec = l.optJSONObject("water");
        boolean sides = spec != null && "sides".equals(spec.optString("mode", "").trim());
        WaterLayout layout = WaterLayout.forLayer(sides, spec == null ? WaterLayout.SIDE_DEFAULT : spec.optDouble("sideWidth", WaterLayout.SIDE_DEFAULT));
        // 0.10.31：水位高度直接等于电池百分比（0%=屏底，100%=屏顶；未知仍为 50% 中性水位）。
        float levelY = WaterLevelPolicy.levelY(H, s == null ? null : s.get("vehicle.socPercent"));
        synchronized (WATER_MOTION) {
            WaterMotion motion = WATER_MOTION.get(l);
            if (motion == null) { motion = new WaterMotion(); WATER_MOTION.put(l, motion); }
            long dt = sWaterLastFrameMs == Long.MIN_VALUE ? 0L : Math.max(0L, nowMs - sWaterLastFrameMs);
            sWaterLastFrameMs = nowMs;
            // 只读车速/制动灯/功率仅用于视觉触发：急减速时注入一次水面涌动；不产生任何车控写入。
            double speedKmh = num(s == null ? null : s.get("vehicle.speedKmh"), Double.NaN);
            boolean braking = "开".equals(String.valueOf(s == null ? "" : s.get("vehicle.brakeLampText")));
            double powerKw = num(s == null ? null : s.get("vehicle.powerValue"), 0.0);
            motion.step(dt, tiltDeg, speedKmh, braking, powerKw);
            // 总位移：转向余流 + 多频日常流动 + 急减速涌动位移。
            double travel = motion.travelPx();
            // 真实水面倾斜：弹簧平滑后的转向 bankDeg + 日常轻微摇摆 + 急减速涌动摇晃。
            double bank = motion.bankDeg();
                int save = c.save();
            try {
                if (layout.clearCenter) {
                    // 仅留空主题建层；后续 DST_IN 必须覆盖整层，不能只画左右矩形。
                    c.saveLayer(WATER_BOUNDS, WATER_CLEAR);
                }
                WATER_SHADE.setAntiAlias(true);
                WATER_SHADE.setAlpha(255); WATER_SHADE.setShader(null); WATER_SHADE.setStyle(Paint.Style.FILL);
                int[] fill = dk ? new int[]{0xFF168EA7, 0xFF0A617C, 0xFF074358}
                               : new int[]{0xFFBCEFFA, 0xFF85DCF0, 0xFF4BBADB};
                float[] stops = {0f, 0.32f, 1f};
                WATER_FILL.setShader(new LinearGradient(0f, levelY, 0f, levelY + H * 1.2f, fill, stops, Shader.TileMode.CLAMP));
                boolean lip = soc >= 0 && soc <= 20;
                int spans = layout.clearCenter ? 2 : 1;
                for (int si = 0; si < spans; si++) {
                    WaterLayout.Span span = layout.clearCenter ? layout.side(si) : null;
                    if (layout.clearCenter && span == null) continue;
                    float x0 = span == null ? 0f : span.start;
                    float x1 = span == null ? W : span.end;
                    if (!(x1 > x0)) continue;
                    // 一条闭合水体：从水线向下铺到屏底。左右栏各自闭合，中央根本不产生绘制。
                    Path body = new Path();
                    body.moveTo(x0, H + 0.75f);
                    body.lineTo(x0, (float) WaterMotion.surfaceY(x0, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    for (float x = x0 + 12f; x < x1; x += 12f) body.lineTo(x, (float) WaterMotion.surfaceY(x, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    body.lineTo(x1, (float) WaterMotion.surfaceY(x1, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    body.lineTo(x1, H + 0.75f);
                    body.close();
                    c.save(); c.clipRect(x0, 0f, x1, H); c.drawPath(body, WATER_FILL); c.restore();
                    // 同一条水线：只画一道柔光晕 + 一道清晰主线，不再有折光带/碎光/多层平行线。
                    Path ridge = new Path();
                    ridge.moveTo(x0, (float) WaterMotion.surfaceY(x0, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    for (float x = x0 + 12f; x < x1; x += 12f) ridge.lineTo(x, (float) WaterMotion.surfaceY(x, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    ridge.lineTo(x1, (float) WaterMotion.surfaceY(x1, levelY, travel, bank, motion.elapsedMs(), motion.surgePx()));
                    WATER_LINE.setStyle(Paint.Style.STROKE);
                    WATER_LINE.setStrokeCap(Paint.Cap.ROUND); WATER_LINE.setStrokeJoin(Paint.Join.ROUND);
                    c.save(); c.clipRect(x0, 0f, x1, H);
                    WATER_LINE.setStrokeWidth(dk ? 7.0f : 6.0f);
                    WATER_LINE.setColor(alpha(0xFF83ECFF, dk ? 38 : 52));
                    c.drawPath(ridge, WATER_LINE);
                    WATER_LINE.setStrokeWidth(2.4f);
                    WATER_LINE.setColor(alpha(lip ? 0xFFFFD08A : (dk ? 0xFFD6FBFF : 0xFFFFFFFF), 235));
                    c.drawPath(ridge, WATER_LINE);
                    c.restore();
                }
                if (!layout.clearCenter) c.drawRect(0f, H - 0.75f, W, H + 4f, WATER_FILL);
                if (layout.clearCenter) {
                    // 全宽蒙版：alpha 在外缘=1、内缘=0；中央两个 stop 都是 alpha=0，DST_IN 会把中央全部清零。
                    ensureWaterClearMask(layout.leftStart, spec, dk);
                    WATER_FEATHER.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
                    WATER_FEATHER.setShader(sWaterClearMask);
                    c.drawRect(0f, 0f, W, H, WATER_FEATHER);
                    WATER_FEATHER.setShader(null); WATER_FEATHER.setXfermode(null);
                    c.restore(); // saveLayer
                }
            } finally {
                c.restoreToCount(save);
                WATER_LINE.setAlpha(255); WATER_LINE.setShader(null);
                WATER_SHADE.setShader(null); WATER_SHADE.setAlpha(255);
            }
        }
        return true;
    }

    private static Bitmap sWaterAir, sWaterVignette;
    private static boolean sWaterCacheDark;
    private static int sWaterCacheSoc = Integer.MIN_VALUE;
    private static final RectF WATER_BACKDROP_DST = new RectF(0f, 0f, 2048f, 768f);

    /** 只缓存不随动画变化的空气着色（先画）与暗角（最后画）；不包含水体、水线或碎光。 */
    private static void drawWaterBackdrop(Canvas c, boolean dk, int soc, boolean air) {
        if (sWaterCacheDark != dk || sWaterCacheSoc != soc || sWaterAir == null || sWaterVignette == null
                || sWaterAir.isRecycled() || sWaterVignette.isRecycled()) {
            Bitmap a = makeWaterBackdrop(dk, true), v = makeWaterBackdrop(dk, false);
            if (a != null && v != null) {
                sWaterAir = a; sWaterVignette = v;
                sWaterCacheDark = dk; sWaterCacheSoc = soc;
            }
        }
        Bitmap target = air ? sWaterAir : sWaterVignette;
        if (target != null && !target.isRecycled()) c.drawBitmap(target, null, WATER_BACKDROP_DST, WATER_SHADE);
    }

    private static Bitmap makeWaterBackdrop(boolean dk, boolean air) {
        try {
            Bitmap bitmap = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888);
            Canvas bc = new Canvas(bitmap);
            bc.scale(0.5f, 0.5f);
            final float W = 2048f, H = 768f;
            if (air) {
                Paint airPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                airPaint.setShader(new LinearGradient(0, 0, 0, H,
                        dk ? new int[]{0xFF020812, 0xFF071B2D, 0xFF0B2B3D} : new int[]{0xFFF8FCFF, 0xFFE4F4FC, 0xFFCFEAF7},
                        new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
                bc.drawRect(0f, 0f, W, H, airPaint);
                Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
                sheen.setColor(alpha(dk ? 0xFF54C8FF : 0xFFFFFFFF, dk ? 14 : 42));
                Path beam = new Path();
                beam.moveTo(-100f, 40f); beam.lineTo(700f, -40f); beam.lineTo(1350f, H + 40f); beam.lineTo(500f, H + 80f); beam.close();
                bc.drawPath(beam, sheen);
            } else {
                Paint vignette = new Paint(Paint.ANTI_ALIAS_FLAG);
                vignette.setShader(new RadialGradient(W / 2, H / 2, W * 0.72f,
                        new int[]{0x00000000, dk ? 0xB3000610 : 0x33072035}, new float[]{0.55f, 1f}, Shader.TileMode.CLAMP));
                bc.drawRect(0f, 0f, W, H, vignette);
            }
            return bitmap;
        } catch (Throwable t) { return null; }
    }

    // =====================================================================================
    // 2) 车辆俯视图
    // =====================================================================================
    private static float halfWidth(double v) {
        // v: 0=车头 -> 1=车尾；返回半宽比例（0..0.5）
        if (v < 0.0) v = 0; if (v > 1.0) v = 1;
        if (v < 0.045) { double t = v / 0.045; return (float) (0.31 + 0.155 * Math.sqrt(t)); }
        if (v < 0.20) { double t = (v - 0.045) / 0.155; t = t * t * (3 - 2 * t); return (float) (0.465 + 0.035 * t); }
        if (v < 0.82) return 0.5f;
        if (v < 0.955) { double t = (v - 0.82) / 0.135; t = t * t * (3 - 2 * t); return (float) (0.5 - 0.04 * t); }
        double t = (v - 0.955) / 0.045; return (float) (0.46 - 0.13 * Math.sqrt(Math.max(0, Math.min(1, t))));
    }
    private static Path buildBodyPath(float cx, float top, float cw, float L) {
        Path p = new Path();
        int n = 48;
        for (int i = 0; i <= n; i++) {
            double v = i / (double) n;
            float x = cx + halfWidth(v) * cw, y = top + (float) (v * L);
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        for (int i = n; i >= 0; i--) {
            double v = i / (double) n;
            p.lineTo(cx - halfWidth(v) * cw, top + (float) (v * L));
        }
        p.close();
        return p;
    }

    public static boolean drawTopView(Canvas c, JSONObject l, Map<String, Object> s, long nowMs) {
        if (s == null) s = new java.util.HashMap<String, Object>();
        boolean dk = dark(s);
        int kDim = col(dk, D_DIM, L_DIM), kOk = col(dk, D_OK, L_OK), kWarn = col(dk, D_WARN, L_WARN);
        float x = lf(l, "x", 0), y = lf(l, "y", 0), w = lf(l, "w", 220), h = lf(l, "h", 480);
        // [0.8.0-rc.27] 可选紧凑模式（默认 false，default/full 行为不变）：把充电/回收/刹车尾晕的环境光半径限制在图层盒内，
        // 供 full_clear / minimal_clear 在左右羽化侧栏空位绘制车辆图时不外溢遮盖中央透明地图区。
        boolean compact = l.optBoolean("compact", false);
        double now = nowMs / 1000.0;
        float cx = x + w * 0.5f;
        float L = Math.min(h - 42f, w * 2.10f);
        float cw = Math.min(w * 0.815f, L * 0.47f);
        if (L < 60f || cw < 30f) return false;
        float top = y + 10f + (h - 42f - L) * 0.5f;

        boolean charging = truthy(s.get("vehicle.extCharging"));
        double pw = num(s.get("vehicle.powerValue"), 0);
        boolean regen = !charging && pw < -1.0;
        boolean brake = "开".equals(String.valueOf(s.get("vehicle.brakeLampText")));
        boolean hazard = truthy(s.get("vehicle.hazardOn"));
        boolean leftOn = truthy(s.get("vehicle.leftTurnOn")) || hazard;
        boolean rightOn = truthy(s.get("vehicle.rightTurnOn")) || hazard;
        boolean blink = truthy(s.get("vehicle.turnBlinkOn"));
        boolean turnLit = (leftOn || rightOn) && blink;
        boolean door = truthy(s.get("vehicle.anyDoorOpen"));
        Boolean locked = null;
        Object lk = s.get("vehicle.locked");
        if (lk instanceof Boolean) locked = (Boolean) lk;
        else { String lt = String.valueOf(s.get("vehicle.lockText")); if ("已锁".equals(lt)) locked = Boolean.TRUE; else if ("未锁".equals(lt)) locked = Boolean.FALSE; }
        Object stO = s.get("vehicle.steeringAngle");
        double steerA = stO instanceof Number ? clamp(((Number) stO).doubleValue(), -540, 540) : 0;
        float pulse = (float) (0.62 + 0.38 * Math.sin(now * Math.PI * 2 * 0.9));
        float doorPulse = (float) (0.70 + 0.30 * Math.sin(now * Math.PI * 2 * 1.25));

        int save = c.save();
        try {
            c.clipRect(0f, 0f, 2048f, 768f);
            float midY = top + L * 0.54f;
            Bitmap photo = bundledCar();
            if (photo != null && !photo.isRecycled() && photo.getWidth() > 0 && photo.getHeight() > 0) {
                drawBundledTopView(c, l, s, photo, x, y, w, h, top, L, cx, midY, compact, dk, now, pulse,
                        charging, regen, brake, door, locked, leftOn, rightOn, blink);
                return charging || regen || door || brake || (leftOn || rightOn);
            }
            // ---- 环境光：充电绿/青呼吸、回收绿、刹车红尾晕、车门琥珀 ----
            if (charging) {
                float glowR = compact ? w * 0.50f : cw * 1.35f;
                Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.setShader(new RadialGradient(cx, midY, glowR, new int[]{alpha(0xFF24E6C0, (int) (110 * pulse)), alpha(0xFF24B8FF, (int) (46 * pulse)), 0x0024E6C0},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, midY, glowR, g);
                // 外扩能量环
                Paint ring = stroke(alpha(0xFF3CF0D0, 150), 2.2f, Paint.Cap.ROUND);
                for (int i = 0; i < 3; i++) {
                    double ph = (now * 0.62 + i / 3.0) % 1.0;
                    float rx = compact ? (w * 0.50f) * (0.86f + 0.14f * (float) ph) : cw * (0.62f + 0.10f * (float) ph);
                    float ry = compact ? L * (0.500f + 0.050f * (float) ph) : L * (0.505f + 0.060f * (float) ph);
                    ring.setColor(alpha(i == 0 ? 0xFF4CF0E0 : 0xFF3CC8FF, (int) (190 * (1 - ph) * (0.55 + 0.45 * pulse))));
                    rndOval(c, cx, midY, rx, ry, ring);
                }
            } else if (regen) {
                float glowR = compact ? w * 0.50f : cw * 1.22f;
                Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.setShader(new RadialGradient(cx, midY, glowR, new int[]{alpha(0xFF23E89A, (int) (72 * pulse)), 0x0023E89A}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, midY, glowR, g);
            }
            if (brake && !charging) {
                Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
                float by = top + L * 0.955f;
                float glowR = compact ? w * 0.50f : cw * 1.05f;
                g.setShader(new RadialGradient(cx, by, glowR, new int[]{0xAAFF2D2D, 0x44FF2D2D, 0x00FF2D2D}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, by, glowR, g);
            }
            // ---- 车底阴影 ----
            Paint sh = fill(0x66000000);
            c.drawRoundRect(new RectF(cx - cw * 0.52f, top + L * 0.07f + 7f, cx + cw * 0.52f, top + L * 0.95f + 7f), cw * 0.22f, cw * 0.22f, sh);
            Paint sh2 = fill(dk ? 0x33000000 : 0x22102038);
            c.drawOval(new RectF(cx - cw * 0.68f, top + L * 0.16f, cx + cw * 0.68f, top + L * 0.94f), sh2);

            // ---- 轮胎（前轮可随转角轻微偏转，体现转向） ----
            Paint tire = fill(dk ? 0xFF05080D : 0xFF161B22);
            float tw = cw * 0.155f, th = L * 0.145f;
            float frontTurn = (float) (-Math.toRadians(steerA) * 0.32); // 视觉最大约 ±24°（540°时）
            float[] tyreU = {-0.5f, 0.5f};
            for (int side = 0; side < 2; side++) {
                float tx = side == 0 ? cx - cw * 0.5f - tw * 0.30f : cx + cw * 0.5f - tw * 0.70f;
                for (int ax = 0; ax < 2; ax++) {
                    float ty = ax == 0 ? top + L * 0.155f : top + L * 0.715f;
                    int sv = c.save();
                    if (ax == 0) c.rotate((float) Math.toDegrees(frontTurn), tx + tw * 0.5f, ty + th * 0.5f);
                    c.drawRoundRect(new RectF(tx, ty, tx + tw, ty + th), tw * 0.34f, tw * 0.34f, tire);
                    Paint tp = stroke(0x553E5670, 1.2f, Paint.Cap.ROUND);
                    c.drawRoundRect(new RectF(tx + tw * 0.18f, ty + th * 0.18f, tx + tw * 0.82f, ty + th * 0.82f), tw * 0.22f, tw * 0.22f, tp);
                    c.restoreToCount(sv);
                }
            }

            // ---- 车身 ----
            Path body = buildBodyPath(cx, top, cw, L);
            Paint bodyP = new Paint(Paint.ANTI_ALIAS_FLAG);
            bodyP.setShader(new LinearGradient(cx - cw * 0.5f, 0, cx + cw * 0.5f, 0, new int[]{
                    0xFF263548, 0xFF5A7594, 0xFFA9C2DD, 0xFFE2EFFB, 0xFFB2C9E2, 0xFF627E9E, 0xFF293A4E},
                    new float[]{0f, 0.16f, 0.38f, 0.50f, 0.62f, 0.84f, 1f}, Shader.TileMode.CLAMP));
            c.drawPath(body, bodyP);
            Paint bodyEdge = stroke(dk ? 0x99C9E0FA : 0xAA37526F, 1.8f, Paint.Cap.ROUND); bodyEdge.setStrokeJoin(Paint.Join.ROUND);
            c.drawPath(body, bodyEdge);
            // 引擎盖折线 / 腰线
            Paint crease = stroke(0x33324A66, 1.5f, Paint.Cap.ROUND);
            for (int side = -1; side <= 1; side += 2) {
                Path hp = new Path();
                hp.moveTo(cx + side * cw * 0.30f, top + L * 0.282f);
                hp.quadTo(cx + side * cw * 0.265f, top + L * 0.17f, cx + side * cw * 0.185f, top + L * 0.075f);
                c.drawPath(hp, crease);
                Path bp = new Path();
                bp.moveTo(cx + side * cw * 0.35f, top + L * 0.77f);
                bp.quadTo(cx + side * cw * 0.31f, top + L * 0.86f, cx + side * cw * 0.22f, top + L * 0.925f);
                c.drawPath(bp, crease);
            }
            // 后视镜
            Paint mirror = new Paint(Paint.ANTI_ALIAS_FLAG);
            mirror.setShader(new LinearGradient(cx - cw * 0.62f, 0, cx + cw * 0.62f, 0, new int[]{0xFF3B5069, 0xFF8EA9C6, 0xFFD7E7F7, 0xFF8EA9C6, 0xFF3B5069}, new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, Shader.TileMode.CLAMP));
            for (int side = -1; side <= 1; side += 2) {
                float mx0 = side < 0 ? cx - cw * 0.605f : cx + cw * 0.495f;
                float mx1 = side < 0 ? cx - cw * 0.495f : cx + cw * 0.605f;
                RectF mr = new RectF(mx0, top + L * 0.372f, mx1, top + L * 0.432f);
                c.drawRoundRect(mr, cw * 0.045f, cw * 0.045f, mirror);
                c.drawRoundRect(mr, cw * 0.045f, cw * 0.045f, stroke(0x66E3F1FF, 1.1f, Paint.Cap.ROUND));
            }

            // ---- 玻璃：前挡 / 全景车顶 / 后挡 / 侧窗 ----
            Paint glassEdge = stroke(0x664A739B, 1.3f, Paint.Cap.ROUND);
            RectF ws = new RectF(cx - cw * 0.365f, top + L * 0.282f, cx + cw * 0.365f, top + L * 0.372f);
            Paint wsP = new Paint(Paint.ANTI_ALIAS_FLAG);
            wsP.setShader(new LinearGradient(cx - cw * 0.2f, top + L * 0.282f, cx + cw * 0.16f, top + L * 0.372f, new int[]{0xFF0A1422, 0xFF243E5B, 0xFF3D6288, 0xFF0B1726}, new float[]{0f, 0.42f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(ws, cw * 0.105f, cw * 0.105f, wsP);
            c.drawRoundRect(ws, cw * 0.105f, cw * 0.105f, glassEdge);
            RectF roof = new RectF(cx - cw * 0.342f, top + L * 0.372f, cx + cw * 0.342f, top + L * 0.684f);
            Paint roofP = new Paint(Paint.ANTI_ALIAS_FLAG);
            roofP.setShader(new LinearGradient(cx - cw * 0.28f, top + L * 0.372f, cx + cw * 0.30f, top + L * 0.684f, new int[]{0xFF07101B, 0xFF183049, 0xFF274766, 0xFF101F32, 0xFF08111D}, new float[]{0f, 0.30f, 0.52f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(roof, cw * 0.115f, cw * 0.115f, roofP);
            // 车顶反光条（裁剪在车顶内）
            int svClip = c.save();
            Path roofClip = new Path(); roofClip.addRoundRect(roof, cw * 0.115f, cw * 0.115f, Path.Direction.CW); c.clipPath(roofClip);
            Paint glint = stroke(0x26FFFFFF, cw * 0.032f, Paint.Cap.ROUND);
            c.drawLine(cx - cw * 0.27f, top + L * 0.405f, cx + cw * 0.09f, top + L * 0.48f, glint);
            glint.setColor(0x14FFFFFF); glint.setStrokeWidth(cw * 0.018f);
            c.drawLine(cx - cw * 0.10f, top + L * 0.405f, cx + cw * 0.29f, top + L * 0.49f, glint);
            c.restoreToCount(svClip);
            c.drawRoundRect(roof, cw * 0.115f, cw * 0.115f, glassEdge);
            RectF rw = new RectF(cx - cw * 0.365f, top + L * 0.684f, cx + cw * 0.365f, top + L * 0.770f);
            Paint rwP = new Paint(Paint.ANTI_ALIAS_FLAG);
            rwP.setShader(new LinearGradient(cx - cw * 0.2f, top + L * 0.684f, cx + cw * 0.16f, top + L * 0.770f, new int[]{0xFF0A1420, 0xFF223C57, 0xFF152B42, 0xFF08111C}, new float[]{0f, 0.4f, 0.7f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(rw, cw * 0.095f, cw * 0.095f, rwP);
            c.drawRoundRect(rw, cw * 0.095f, cw * 0.095f, glassEdge);
            Paint sideGlass = fill(0xFF0A1624);
            for (int side = -1; side <= 1; side += 2) {
                float gx0 = side < 0 ? cx - cw * 0.472f : cx + cw * 0.372f;
                float gx1 = side < 0 ? cx - cw * 0.372f : cx + cw * 0.472f;
                RectF sd = new RectF(gx0, top + L * 0.408f, gx1, top + L * 0.654f);
                c.drawRoundRect(sd, cw * 0.042f, cw * 0.042f, sideGlass);
                c.drawRoundRect(sd, cw * 0.042f, cw * 0.042f, stroke(0x445D84A8, 1.0f, Paint.Cap.ROUND));
            }
            // 门把手
            Paint handle = stroke(0x66E9F3FF, cw * 0.026f, Paint.Cap.ROUND);
            for (int side = -1; side <= 1; side += 2) {
                float hx = cx + side * cw * 0.468f;
                c.drawLine(hx, top + L * 0.508f, hx, top + L * 0.545f, handle);
                c.drawLine(hx, top + L * 0.625f, hx, top + L * 0.662f, handle);
            }

            // ---- 前照灯：无可靠点亮源 -> 仅未点亮灯罩（暗色，不发光） ----
            float hlY = top + L * 0.066f, hlH = L * 0.038f, hlW = cw * 0.135f;
            for (int side = -1; side <= 1; side += 2) {
                float hx0 = side < 0 ? cx - cw * 0.452f : cx + cw * 0.452f - hlW;
                RectF hl = new RectF(hx0, hlY, hx0 + hlW, hlY + hlH);
                c.drawRoundRect(hl, hlH * 0.48f, hlH * 0.48f, fill(0xFF152030));
                c.drawRoundRect(hl, hlH * 0.48f, hlH * 0.48f, stroke(0x66718CA8, 1.1f, Paint.Cap.ROUND));
                Paint led = stroke(0x55A9C2DD, 1.4f, Paint.Cap.ROUND);
                c.drawLine(hx0 + hlW * 0.18f, hlY + hlH * 0.38f, hx0 + hlW * 0.78f, hlY + hlH * 0.38f, led);
                c.drawLine(hx0 + hlW * 0.24f, hlY + hlH * 0.68f, hx0 + hlW * 0.72f, hlY + hlH * 0.68f, led);
            }

            // ---- 尾灯组基础灯罩 ----
            RectF tailBar = new RectF(cx - cw * 0.405f, top + L * 0.933f, cx + cw * 0.405f, top + L * 0.958f);
            Paint tailBase = fill(0xFF541C24);
            c.drawRoundRect(tailBar, L * 0.012f, L * 0.012f, tailBase);
            c.drawRoundRect(tailBar, L * 0.012f, L * 0.012f, stroke(0x66E06A6A, 1.0f, Paint.Cap.ROUND));
            for (int side = -1; side <= 1; side += 2) {
                float tx0 = side < 0 ? cx - cw * 0.458f : cx + cw * 0.36f;
                RectF cluster = new RectF(tx0, top + L * 0.906f, tx0 + cw * 0.098f, top + L * 0.952f);
                c.drawRoundRect(cluster, L * 0.016f, L * 0.016f, fill(0xFF5E1E26));
                c.drawRoundRect(cluster, L * 0.016f, L * 0.016f, stroke(0x66E06A6A, 1.0f, Paint.Cap.ROUND));
            }
            // ---- 刹车灯（brakeLampText=="开"）----
            if (brake) {
                Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
                glow.setShader(new RadialGradient(cx, top + L * 0.945f, cw * 0.82f, new int[]{0xCCFF2E2E, 0x55FF2E2E, 0x00FF2E2E}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, top + L * 0.945f, cw * 0.82f, glow);
                Paint hotRed = fill(0xFFFF3B3B);
                c.drawRoundRect(tailBar, L * 0.012f, L * 0.012f, hotRed);
                Paint hotCore = fill(0xFFFFD2D2);
                c.drawRoundRect(new RectF(cx - cw * 0.37f, top + L * 0.938f, cx + cw * 0.37f, top + L * 0.943f), L * 0.004f, L * 0.004f, hotCore);
                for (int side = -1; side <= 1; side += 2) {
                    float tx0 = side < 0 ? cx - cw * 0.458f : cx + cw * 0.36f;
                    RectF cluster = new RectF(tx0, top + L * 0.906f, tx0 + cw * 0.098f, top + L * 0.952f);
                    c.drawRoundRect(cluster, L * 0.016f, L * 0.016f, fill(0xFFFF4A4A));
                    c.drawRoundRect(new RectF(tx0 + cw * 0.018f, top + L * 0.918f, tx0 + cw * 0.080f, top + L * 0.940f), L * 0.008f, L * 0.008f, fill(0xFFFFC9C9));
                }
                // 高位刹车灯（后挡上沿）
                c.drawRoundRect(new RectF(cx - cw * 0.12f, top + L * 0.681f, cx + cw * 0.12f, top + L * 0.690f), 2f, 2f, fill(0xFFFF5A5A));
            }

            // ---- 转向灯 / 双闪（琥珀，随 turnBlinkOn 闪烁）----
            float indGlow = 1f;
            for (int side = -1; side <= 1; side += 2) {
                boolean litSide = (side < 0 ? leftOn : rightOn) && blink;
                // 前转向灯位置（左前/右前翼子板）
                float fx0 = side < 0 ? cx - cw * 0.466f : cx + cw * 0.407f;
                RectF fi = new RectF(fx0, top + L * 0.112f, fx0 + cw * 0.060f, top + L * 0.112f + L * 0.016f);
                // 后转向灯位置（尾灯外侧上方）
                float rx0 = side < 0 ? cx - cw * 0.466f : cx + cw * 0.398f;
                RectF ri = new RectF(rx0, top + L * 0.884f, rx0 + cw * 0.068f, top + L * 0.884f + L * 0.017f);
                if (litSide) {
                    int gc = alpha(0xFFFFB224, (int) (190 * indGlow));
                    Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
                    glow.setShader(new RadialGradient(fx0 + cw * 0.03f, top + L * 0.12f, cw * 0.20f, new int[]{0xCCFFB224, 0x44FFB224, 0x00FFB224}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    c.drawCircle(fx0 + cw * 0.03f, top + L * 0.12f, cw * 0.20f, glow);
                    glow.setShader(new RadialGradient(rx0 + cw * 0.034f, top + L * 0.886f, cw * 0.20f, new int[]{0xCCFFB224, 0x44FFB224, 0x00FFB224}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    c.drawCircle(rx0 + cw * 0.034f, top + L * 0.886f, cw * 0.20f, glow);
                    c.drawRoundRect(fi, 3f, 3f, fill(0xFFFFC83A));
                    c.drawRoundRect(ri, 3f, 3f, fill(0xFFFFC83A));
                    Paint core = fill(0xFFFFF3C4);
                    c.drawRoundRect(new RectF(fi.left + 2, fi.top + fi.height() * 0.3f, fi.right - 2, fi.bottom - fi.height() * 0.3f), 2f, 2f, core);
                    c.drawRoundRect(new RectF(ri.left + 2, ri.top + ri.height() * 0.3f, ri.right - 2, ri.bottom - ri.height() * 0.3f), 2f, 2f, core);
                } else {
                    c.drawRoundRect(fi, 3f, 3f, fill(0xFF6B4A16));
                    c.drawRoundRect(ri, 3f, 3f, fill(0xFF6B4A16));
                }
            }

            // ---- 能量回收：绿色内向箭头能量流（不声称具体哪只轮） ----
            if (regen) {
                float flowPulse = (float) (0.62 + 0.38 * Math.sin(now * Math.PI * 2 * 1.1));
                for (int side = -1; side <= 1; side += 2) {
                    for (int j = 0; j < 3; j++) {
                        double ph = (now * 0.9 + j / 3.0) % 1.0;
                        float yy = midY + (j - 1) * L * 0.105f;
                        float move = (float) (0.55 + 0.45 * ph);
                        float bx = cx + side * (cw * 0.50f + 15f + 12f * (1 - move));
                        float sz = cw * 0.060f;
                        int al = (int) (255 * (0.35 + 0.65 * Math.sin(Math.PI * ph)) * (0.6 + 0.4 * flowPulse));
                        Paint ap = fill(alpha(0xFF2DF0A0, al));
                        Path ah = new Path();
                        // 箭头指向车身中心
                        ah.moveTo(bx - side * sz * 0.55f, yy);
                        ah.lineTo(bx + side * sz * 0.55f, yy - sz * 0.72f);
                        ah.lineTo(bx + side * sz * 0.55f, yy + sz * 0.72f);
                        ah.close();
                        c.drawPath(ah, ap);
                    }
                }
                // 车顶能量流线：从车尾向中心聚拢的绿色光点
                for (int i = 0; i < 5; i++) {
                    double ph = (now * 0.7 + i * 0.2) % 1.0;
                    float yy = top + L * (0.92f - 0.26f * (float) ph);
                    float xx = cx + (i - 2) * cw * 0.055f * (1f - (float) ph * 0.5f);
                    Paint dp = fill(alpha(0xFF5CFFC0, (int) (220 * Math.sin(Math.PI * ph))));
                    c.drawCircle(xx, yy, cw * 0.018f * (0.7f + 0.6f * (1 - (float) ph)), dp);
                }
            }
            // 充电：车体轮廓呼吸描边 + 闪电徽标
            if (charging) {
                Paint halo = stroke(alpha(0xFF2AF0D0, (int) (95 * pulse)), cw * 0.075f, Paint.Cap.ROUND); halo.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(body, halo);
                Paint edge = stroke(alpha(0xFF7CFFE8, (int) (210 * pulse)), 2.2f, Paint.Cap.ROUND); edge.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(body, edge);
            }
            if (regen) {
                Paint edge = stroke(alpha(0xFF3BF0A0, (int) (120 + 80 * pulse)), 1.8f, Paint.Cap.ROUND); edge.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(body, edge);
            }
            // ---- 车门未关：仅通用整车门提示（四门区域一起琥珀高亮，不指定单门）----
            if (door) {
                int da = (int) (255 * doorPulse);
                Paint dz = fill(alpha(0xFFFFB224, (int) (90 * doorPulse)));
                Paint dzo = stroke(alpha(0xFFFFD166, da), 2.4f, Paint.Cap.ROUND);
                for (int side = -1; side <= 1; side += 2) {
                    float dx0 = side < 0 ? cx - cw * 0.494f : cx + cw * 0.452f;
                    for (int seg = 0; seg < 2; seg++) {
                        float y0 = top + L * (seg == 0 ? 0.392f : 0.560f);
                        float y1 = top + L * (seg == 0 ? 0.545f : 0.708f);
                        RectF dr = new RectF(dx0, y0, dx0 + cw * 0.042f, y1);
                        c.drawRoundRect(dr, cw * 0.022f, cw * 0.022f, dz);
                        c.drawRoundRect(dr, cw * 0.022f, cw * 0.022f, dzo);
                    }
                }
                Paint halo = stroke(alpha(0xFFFFB224, (int) (110 * doorPulse)), cw * 0.050f, Paint.Cap.ROUND); halo.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(body, halo);
                // 通用文字徽标：车门未关（不指明哪扇门）
                String msg = "车门未关";
                Paint dpill = fill(alpha(0xFFFFB224, (int) (54 * doorPulse + 32)));
                Paint dborder = stroke(alpha(0xFFFFC14A, da), 1.8f, Paint.Cap.ROUND);
                Paint dtxt = text(alpha(0xFFFFD98A, da), Math.max(15f, Math.min(20f, w * 0.085f)), BOLD, Paint.Align.LEFT);
                float twd = measure(msg, dtxt);
                float pw0 = twd + 46f, ph0 = 30f, bx0 = cx - pw0 * 0.5f, by0 = y + h - ph0 - 4f;
                RectF pill = new RectF(bx0, by0, bx0 + pw0, by0 + ph0);
                c.drawRoundRect(pill, ph0 * 0.5f, ph0 * 0.5f, dpill);
                c.drawRoundRect(pill, ph0 * 0.5f, ph0 * 0.5f, dborder);
                Paint.FontMetrics dfm = dtxt.getFontMetrics();
                c.drawText(msg, bx0 + 33f, by0 + ph0 * 0.5f - (dfm.ascent + dfm.descent) * 0.5f, dtxt);
                // 小三角 !
                drawWarnTriangle(c, bx0 + 18f, by0 + ph0 * 0.5f, 9.5f, 0xFFFFC14A, null);
            }

            // ---- 车锁徽标（左上，矢量挂锁）----
            float lbx = x + 20f, lby = y + 20f, lbr = 16f;
            int lockColor = locked == null ? kDim : (locked ? kOk : kWarn);
            c.drawCircle(lbx, lby, lbr, fill(dk ? 0xDD0A1420 : 0xF2FFFFFF));
            c.drawCircle(lbx, lby, lbr, stroke(alpha(lockColor, locked == null ? 110 : 200), 1.8f, Paint.Cap.ROUND));
            drawLockShape(c, lockColor, lbx, lby + 0.5f, 14.5f, locked != null && !locked);
            // ---- 充电徽标（右上，脉冲光环 + 闪电）----
            if (charging) {
                float cbx = x + w - 20f, cby = y + 20f, cbr = 16f;
                for (int i = 0; i < 2; i++) {
                    double ph = (now * 0.8 + i * 0.5) % 1.0;
                    c.drawCircle(cbx, cby, cbr + (float) (14 * ph), stroke(alpha(0xFF3CF0D8, (int) (150 * (1 - ph))), 1.8f, Paint.Cap.ROUND));
                }
                c.drawCircle(cbx, cby, cbr, fill(0xFF0B3A3A));
                c.drawCircle(cbx, cby, cbr, stroke(alpha(0xFF4CFFE0, 220), 1.9f, Paint.Cap.ROUND));
                drawBolt(c, cbx, cby, 17f, 0xFF7CFFE8);
            }
        } catch (Throwable ignored) {
        } finally {
            c.restoreToCount(save);
        }
        return charging || regen || door || brake || (leftOn || rightOn);
    }

    private static void drawBundledTopView(Canvas c, JSONObject l, Map<String, Object> s, Bitmap photo,
            float x, float y, float w, float h, float top, float L, float cx, float midY, boolean compact, boolean dk,
            double now, float pulse, boolean charging, boolean regen, boolean brake, boolean door, Boolean locked,
            boolean leftOn, boolean rightOn, boolean blink) {
        float cw = Math.min(w * 0.862f, L * 1.09f);
        float scale = Math.min(w * 0.97f / photo.getWidth(), L / photo.getHeight());
        float dw = photo.getWidth() * scale, dh = photo.getHeight() * scale;
        float dx = cx - dw * 0.5f, dy = top + (L - dh) * 0.5f;
        // 车身光源始终位于图外，不覆盖用户给出的照片主体。
        if (charging) {
            float gr = compact ? w * 0.50f : cw * 0.92f;
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setShader(new RadialGradient(cx, midY, gr, new int[]{alpha(0xFF24E6C0, (int) (80 * pulse)), alpha(0xFF24B8FF, 36), 0x0024E6C0}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, midY, gr, g);
            Paint ring = stroke(alpha(0xFF3CF0D0, 160), 1.8f, Paint.Cap.ROUND);
            for (int i = 0; i < 3; i++) {
                double ph = (now * 0.62 + i / 3.0) % 1.0;
                ring.setColor(alpha(0xFF3CF0D0, (int) (150 * (1 - ph) * (0.55 + 0.45 * pulse))));
                rndOval(c, cx, midY, (compact ? w * 0.48f : cw * 0.54f) * (0.92f + 0.08f * (float) ph),
                        L * (0.44f + 0.026f * (float) ph), ring);
            }
        } else if (regen) {
            float gr = compact ? w * 0.5f : cw * 0.92f;
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setShader(new RadialGradient(cx, midY, gr, new int[]{alpha(0xFF23E89A, (int) (72 * pulse)), 0x0023E89A}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, midY, gr, g);
        }
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setFilterBitmap(true); p.setDither(true);
        p.setAlpha(door ? Math.round(255 * (0.76f + 0.24f * (float) (0.5 + 0.5 * Math.sin(now * Math.PI * 2 * 1.25)))) : 255);
        RectF dst = new RectF(dx, dy, dx + dw, dy + dh);
        int save = c.save();
        // 紧贴原布局卡位裁剪，避免照片/灯光侵入相邻信息卡。
        c.clipRect(Math.max(x, lf(l, "minX", -4096)), Math.max(y, lf(l, "minY", -4096)),
                Math.min(x + w, lf(l, "maxX", 4096)), Math.min(y + h, lf(l, "maxY", 4096)));
        c.drawBitmap(photo, null, dst, p);
        c.restoreToCount(save);
        if (brake) {
            float by = dy + dh * 0.944f;
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setShader(new RadialGradient(cx, by, cw * 0.67f, new int[]{0x99FF3030, 0x44FF3030, 0x00FF3030}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, by, cw * 0.67f, g);
            Paint bar = fill(0xE6FF4242);
            c.drawRoundRect(new RectF(cx - cw * 0.344f, dy + dh * 0.936f, cx + cw * 0.344f, dy + dh * 0.948f), L * 0.006f, L * 0.006f, bar);
        }
        for (int side = -1; side <= 1; side += 2) {
            boolean lit = (side < 0 ? leftOn : rightOn) && blink;
            float xx = cx + side * cw * 0.401f;
            float fy = dy + dh * 0.089f, ry = dy + dh * 0.95f;
            if (lit) {
                Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.setShader(new RadialGradient(xx, fy, cw * 0.16f, new int[]{0xD9FFB224, 0x44FFB224, 0x00FFB224}, null, Shader.TileMode.CLAMP));
                c.drawCircle(xx, fy, cw * 0.16f, g);
                g.setShader(new RadialGradient(xx, ry, cw * 0.16f, new int[]{0xD9FFB224, 0x44FFB224, 0x00FFB224}, null, Shader.TileMode.CLAMP));
                c.drawCircle(xx, ry, cw * 0.16f, g);
                Paint lamp = fill(0xFFFFC83A);
                c.drawRoundRect(new RectF(xx - cw * 0.028f, fy - L * 0.010f, xx + cw * 0.022f, fy + L * 0.010f), 2.4f, 2.4f, lamp);
                c.drawRoundRect(new RectF(xx - cw * 0.028f, ry - L * 0.010f, xx + cw * 0.022f, ry + L * 0.010f), 2.4f, 2.4f, lamp);
            }
        }
        if (charging && !regen) {
            // 资源轮廓较亮，充电提示仅用外圈光晕与右上闪电徽标，不覆盖照片。
            Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
            halo.setStyle(Paint.Style.STROKE); halo.setColor(alpha(0xFF44EED0, (int) (52 + 58 * pulse)));
            halo.setStrokeWidth(Math.max(1.6f, cw * 0.009f));
            c.drawRoundRect(new RectF(dx - 1.5f, dy + dh * 0.061f, dx + dw + 1.5f, dy + dh * 0.951f), cw * 0.105f, cw * 0.105f, halo);
            float bx = x + w - 20f, by = y + 20f;
            c.drawCircle(bx, by, 16f, fill(0xFF0B3A3A));
            c.drawCircle(bx, by, 16f, stroke(alpha(0xFF4CFFE0, 220), 1.9f, Paint.Cap.ROUND));
            drawBolt(c, bx, by, 17f, 0xFF7CFFE8);
        }
        if (door) {
            Paint dr = stroke(alpha(0xFFFFB224, (int) (150 + 80 * pulse)), 2f, Paint.Cap.ROUND);
            for (int side = -1; side <= 1; side += 2) {
                float hx = cx + side * cw * 0.463f;
                for (int k = 0; k < 2; k++) {
                    float ya = dy + dh * (k == 0 ? 0.407f : 0.565f);
                    c.drawRoundRect(new RectF(hx - cw * 0.026f, ya, hx + cw * 0.026f, ya + dh * 0.118f), cw * 0.025f, cw * 0.025f, dr);
                }
            }
            Paint dt = text(alpha(0xFFFFD98A, 230), Math.max(15f, Math.min(20f, w * 0.085f)), BOLD, Paint.Align.LEFT);
            float twd = measure("车门未关", dt);
            float pillY = y + h - 34f;
            c.drawRoundRect(new RectF(cx - (twd + 42f) / 2, pillY, cx + (twd + 42f) / 2, pillY + 30f), 15f, 15f, fill(alpha(0xFFFFB224, 85)));
            c.drawText("车门未关", cx - twd * 0.5f, pillY + 21f, dt);
        }
        int lkColor = locked == null ? col(dk, D_DIM, L_DIM) : (locked ? col(dk, D_OK, L_OK) : col(dk, D_WARN, L_WARN));
        float bx0 = x + 20f, by0 = y + 20f;
        c.drawCircle(bx0, by0, 16f, fill(dk ? 0xDD0A1420 : 0xF2FFFFFF));
        c.drawCircle(bx0, by0, 16f, stroke(alpha(lkColor, locked == null ? 110 : 200), 1.8f, Paint.Cap.ROUND));
        drawLockShape(c, lkColor, bx0, by0 + 0.5f, 14.5f, locked != null && !locked);
    }

    private static void rndOval(Canvas c, float cx, float cy, float rx, float ry, Paint p) {
        RectF r = new RectF(cx - rx, cy - ry, cx + rx, cy + ry);
        c.drawOval(r, p);
    }
    private static void drawWarnTriangle(Canvas c, float cx, float cy, float r, int color, Paint unused) {
        Path t = new Path();
        t.moveTo(cx, cy - r); t.lineTo(cx + r * 1.05f, cy + r * 0.82f); t.lineTo(cx - r * 1.05f, cy + r * 0.82f); t.close();
        c.drawPath(t, fill(color));
        Paint bg = stroke(0xFF1B1408, r * 0.24f, Paint.Cap.ROUND);
        c.drawLine(cx, cy - r * 0.38f, cx, cy + r * 0.22f, bg);
        bg.setStrokeWidth(r * 0.28f); c.drawPoint(cx, cy + r * 0.52f, bg);
    }
    private static void drawBolt(Canvas c, float cx, float cy, float s, int color) {
        Path b = new Path();
        b.moveTo(cx + s * 0.10f, cy - s * 0.52f);
        b.lineTo(cx - s * 0.36f, cy + s * 0.05f);
        b.lineTo(cx - s * 0.05f, cy + s * 0.05f);
        b.lineTo(cx - s * 0.14f, cy + s * 0.54f);
        b.lineTo(cx + s * 0.38f, cy - s * 0.08f);
        b.lineTo(cx + s * 0.07f, cy - s * 0.08f);
        b.close();
        c.drawPath(b, fill(color));
    }
    /** 矢量挂锁：尺寸 s≈14~18；open=true 画开锁（锁梁一侧抬起）。 */
    private static void drawLockShape(Canvas c, int color, float cx, float cy, float s, boolean open) {
        Paint p = stroke(color, Math.max(1.6f, s * 0.14f), Paint.Cap.ROUND);
        Paint f = fill(color);
        float bw = s * 0.74f, bh = s * 0.56f, by = cy - s * 0.02f;
        c.drawRoundRect(new RectF(cx - bw * 0.5f, by, cx + bw * 0.5f, by + bh), s * 0.13f, s * 0.13f, f);
        Paint hole = fill(0xCC0A1420);
        c.drawCircle(cx, by + bh * 0.42f, s * 0.095f, hole);
        c.drawRect(cx - s * 0.045f, by + bh * 0.45f, cx + s * 0.045f, by + bh * 0.76f, hole);
        // 锁梁
        RectF arc = new RectF(cx - s * 0.29f, cy - s * 0.62f, cx + s * 0.29f, cy - s * 0.04f);
        if (open) {
            c.drawArc(arc, 180f, 150f, false, p);
            c.drawLine(cx + s * 0.035f, cy - s * 0.50f, cx + s * 0.30f, cy - s * 0.52f, p);
        } else {
            c.drawArc(arc, 180f, 180f, false, p);
            c.drawLine(cx - s * 0.29f, cy - s * 0.33f, cx - s * 0.29f, by + 1f, p);
            c.drawLine(cx + s * 0.29f, cy - s * 0.33f, cx + s * 0.29f, by + 1f, p);
        }
    }

    // =====================================================================================
    // 3) 顶栏状态 chips（灰=未激活/未知，彩色=可靠激活；纯显示，不是车控按钮）
    // =====================================================================================
    private static final class Chip {
        String label, icon; int color; boolean active;
        Chip(String label, String icon, int color, boolean active) { this.label = label; this.icon = icon; this.color = color; this.active = active; }
    }
    public static void drawChips(Canvas c, JSONObject l, Map<String, Object> s, long nowMs) {
        if (s == null) s = new java.util.HashMap<String, Object>();
        boolean dk = dark(s);
        float x = lf(l, "x", 430), y = lf(l, "y", 42), w = lf(l, "w", 1188), h = lf(l, "h", 52);
        int kOk = col(dk, D_OK, L_OK), kWarn = col(dk, D_WARN, L_WARN), kAmber = col(dk, D_AMBER, L_AMBER), kErr = col(dk, 0xFFFF6161, L_ERROR),
                kCyan = col(dk, 0xFF2CE6C4, 0xFF0E9BD8), kMuted = col(dk, 0xFF8196B0, 0xFF7A8DA3);
        boolean isReady = truthy(s.get("vehicle.isReady"));
        Object lk = s.get("vehicle.locked"); Boolean locked = null;
        if (lk instanceof Boolean) locked = (Boolean) lk;
        else { String lt = String.valueOf(s.get("vehicle.lockText")); if ("已锁".equals(lt)) locked = Boolean.TRUE; else if ("未锁".equals(lt)) locked = Boolean.FALSE; }
        boolean charging = truthy(s.get("vehicle.extCharging"));
        double pw = num(s.get("vehicle.powerValue"), 0);
        boolean regen = !charging && pw < -1.0;
        boolean brake = "开".equals(String.valueOf(s.get("vehicle.brakeLampText")));
        boolean hazard = truthy(s.get("vehicle.hazardOn"));
        boolean leftOn = (truthy(s.get("vehicle.leftTurnOn")) || hazard) && truthy(s.get("vehicle.turnBlinkOn"));
        boolean rightOn = (truthy(s.get("vehicle.rightTurnOn")) || hazard) && truthy(s.get("vehicle.turnBlinkOn"));
        int faults = (int) Math.max(0, num(s.get("vehicle.faultCount"), 0));
        List<Chip> chips = new ArrayList<>();
        chips.add(new Chip("READY", "ready", kOk, isReady));
        if (locked == null) chips.add(new Chip("车锁 --", "lock", kMuted, false));
        else if (locked) chips.add(new Chip("已锁", "lock", kOk, true));
        else chips.add(new Chip("未锁", "unlock", kWarn, true));
        chips.add(new Chip("左转", "left", kAmber, leftOn));
        chips.add(new Chip("右转", "right", kAmber, rightOn));
        chips.add(new Chip("双闪", "hazard", kAmber, hazard && truthy(s.get("vehicle.turnBlinkOn"))));
        chips.add(new Chip("刹车灯", "brake", dk ? 0xFFFF5A5A : L_ERROR, brake));
        chips.add(new Chip("能量回收", "regen", kOk, regen));
        chips.add(new Chip("充电中", "charge", kCyan, charging));
        chips.add(new Chip("故障 " + faults, "fault", kErr, faults > 0));

        Paint tp = text(kMuted, 20f, MED, Paint.Align.LEFT);
        float iconR = 9.2f, iconGap = 7f, padH = 13f, gap = 8f, chipH = 40f;
        float total = 0f;
        float[] tws = new float[chips.size()];
        for (int i = 0; i < chips.size(); i++) {
            tws[i] = measure(chips.get(i).label, tp);
            total += padH + iconR * 2f + iconGap + tws[i] + padH;
        }
        total += gap * (chips.size() - 1);
        float scale = Math.min(1f, w / total);
        float startX = x + (w - total * scale) * 0.5f, baseY = y + (h - chipH * scale) * 0.5f;
        int save = c.save();
        try {
            c.clipRect(0f, 0f, 2048f, 768f);
            c.translate(startX, baseY); c.scale(scale, scale);
            float cur = 0f;
            for (int i = 0; i < chips.size(); i++) {
                Chip ch = chips.get(i);
                float cw0 = padH + iconR * 2f + iconGap + tws[i] + padH;
                // 0.10.17：去掉每个状态外面的圆角小卡片/方块底，只保留图标与文字直接融入背景；
                // 激活项用其语义色点亮，未激活项保持低对比，不再出现一排“许多小方块”。
                int tc = ch.active ? ch.color : kMuted;
                float ix = cur + padH + iconR, iy = chipH * 0.5f;
                drawChipIcon(c, ch.icon, ix, iy, iconR, tc, ch.active, dk);
                tp.setColor(tc);
                Paint.FontMetrics fm = tp.getFontMetrics();
                c.drawText(ch.label, cur + padH + iconR * 2f + iconGap, iy - (fm.ascent + fm.descent) * 0.5f, tp);
                cur += cw0 + gap;
            }
        } catch (Throwable ignored) {
        } finally {
            c.restoreToCount(save);
        }
    }

    private static void drawChipIcon(Canvas c, String icon, float cx, float cy, float r, int color, boolean active, boolean dk) {
        if ("ready".equals(icon)) {
            c.drawCircle(cx, cy, r * 0.86f, stroke(color, r * 0.22f, Paint.Cap.ROUND));
            Paint ck = stroke(color, r * 0.24f, Paint.Cap.ROUND);
            Path p = new Path(); p.moveTo(cx - r * 0.42f, cy + r * 0.03f); p.lineTo(cx - r * 0.08f, cy + r * 0.36f); p.lineTo(cx + r * 0.48f, cy - r * 0.34f);
            c.drawPath(p, ck);
        } else if ("lock".equals(icon) || "unlock".equals(icon)) {
            drawLockShape(c, color, cx, cy, r * 1.75f, "unlock".equals(icon));
        } else if ("left".equals(icon) || "right".equals(icon)) {
            float dir = "left".equals(icon) ? -1f : 1f;
            Path p = new Path();
            p.moveTo(cx + dir * r * 0.82f, cy);
            p.lineTo(cx - dir * r * 0.62f, cy - r * 0.80f);
            p.lineTo(cx - dir * r * 0.30f, cy);
            p.lineTo(cx - dir * r * 0.62f, cy + r * 0.80f);
            p.close();
            c.drawPath(p, fill(color));
        } else if ("hazard".equals(icon)) {
            drawWarnTriangle(c, cx, cy, r * 0.92f, color, null);
        } else if ("brake".equals(icon)) {
            c.drawCircle(cx, cy, r * 0.78f, stroke(color, r * 0.22f, Paint.Cap.ROUND));
            c.drawArc(new RectF(cx - r * 0.38f, cy - r * 1.10f, cx + r * 0.38f, cy + r * 1.10f), -58f, 116f, false, stroke(color, r * 0.20f, Paint.Cap.ROUND));
            c.drawArc(new RectF(cx - r * 0.38f, cy - r * 1.10f, cx + r * 0.38f, cy + r * 1.10f), 122f, 116f, false, stroke(color, r * 0.20f, Paint.Cap.ROUND));
            c.drawLine(cx, cy - r * 0.40f, cx, cy + r * 0.12f, stroke(color, r * 0.22f, Paint.Cap.ROUND));
            c.drawPoint(cx, cy + r * 0.42f, stroke(color, r * 0.28f, Paint.Cap.ROUND));
        } else if ("regen".equals(icon)) {
            Paint p = stroke(color, r * 0.22f, Paint.Cap.ROUND);
            RectF ov = new RectF(cx - r * 0.74f, cy - r * 0.74f, cx + r * 0.74f, cy + r * 0.74f);
            c.drawArc(ov, -55f, 285f, false, p);
            // 箭头位于 -55° 端，切线方向指向下方
            double th = Math.toRadians(-55);
            float ex = cx + (float) Math.cos(th) * r * 0.74f, ey = cy + (float) Math.sin(th) * r * 0.74f;
            Path ah = new Path();
            ah.moveTo(ex - r * 0.05f, ey + r * 0.52f);
            ah.lineTo(ex - r * 0.44f, ey - r * 0.08f);
            ah.lineTo(ex + r * 0.42f, ey - r * 0.10f);
            ah.close();
            c.drawPath(ah, fill(color));
        } else if ("charge".equals(icon)) {
            drawBolt(c, cx, cy, r * 1.95f, color);
        } else if ("fault".equals(icon)) {
            Paint p = stroke(color, r * 0.24f, Paint.Cap.ROUND);
            Path t = new Path();
            t.moveTo(cx, cy - r * 0.86f); t.lineTo(cx + r * 0.92f, cy + r * 0.72f); t.lineTo(cx - r * 0.92f, cy + r * 0.72f); t.close();
            c.drawPath(t, p);
            c.drawLine(cx, cy - r * 0.32f, cx, cy + r * 0.18f, p);
            c.drawPoint(cx, cy + r * 0.45f, stroke(color, r * 0.30f, Paint.Cap.ROUND));
        }
    }
}
