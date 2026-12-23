package com.c11.cartool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * CarTool 车辆状态可视化（2026-12-23 v0.7）：纯 Canvas 绘制，
 * 展示车速/档位/转向灯/锁车/电池电压/方向盘/通道状态；无输入，只读数据。
 */
public final class DriveView extends View {
    private float speed = 0f;
    private int rawGear = -1;
    private String turn = "off";
    private double voltage = 0;
    private double steering = 0;
    private boolean locked = false;
    private boolean lockedKnown = false;
    private boolean online = false;
    private boolean c11d = false;
    private boolean pump = false;
    private long updatedAt = 0L;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;

    public DriveView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }

    public void update(boolean online, boolean c11d, boolean pump, float speed, int rawGear,
                       String turn, double voltage, double steering, boolean lockedKnown, boolean locked) {
        this.online = online; this.c11d = c11d; this.pump = pump;
        this.speed = speed; this.rawGear = rawGear;
        this.turn = turn == null ? "off" : turn;
        this.voltage = voltage; this.steering = steering;
        this.lockedKnown = lockedKnown; this.locked = locked;
        this.updatedAt = System.currentTimeMillis();
        postInvalidate();
    }

    private float x(float v) { return v * d; }
    private void text(Canvas c, String s, float x, float y, float size, int color, boolean bold, Paint.Align align) {
        p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        p.setTextSize(size * d); p.setTextAlign(align); p.setColor(color);
        c.drawText(s, x, y, p);
    }
    private void round(Canvas c, float l, float t, float r, float b, float rad, int fill, int stroke, float sw) {
        p.setStyle(Paint.Style.FILL); p.setColor(fill);
        c.drawRoundRect(new RectF(l, t, r, b), rad, rad, p);
        if (stroke != 0) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw * d); p.setColor(stroke);
            c.drawRoundRect(new RectF(l, t, r, b), rad, rad, p);
        }
    }
    private void chip(Canvas c, String s, float x, float y, int color, boolean on) {
        p.setTypeface(Typeface.DEFAULT_BOLD); p.setTextSize(10 * d); p.setTextAlign(Paint.Align.CENTER);
        float w = p.measureText(s) + 18 * d, h = 20 * d;
        round(c, x, y, x + w, y + h, 10 * d, on ? blend(0x22, color) : 0xFF182238, on ? color : 0xFF475569, 1);
        text(c, s, x + w / 2, y + 14 * d, 10, on ? color : 0xFF64748B, true, Paint.Align.CENTER);
    }
    private static int blend(int alpha, int color) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        round(c, 0, 0, w, h, 12 * d, 0xFF0D1526, 0xFF24324A, 1);
        float carL = 24 * d, carR = Math.min(w * 0.56f, 24 * d + 360 * d);
        float carT = 26 * d, carB = h - 26 * d;
        float cx = (carL + carR) / 2f, cy = (carT + carB) / 2f;

        // car body (top view)
        round(c, carL + 26 * d, carT + 20 * d, carR - 26 * d, carB - 20 * d, 34 * d, 0xFF1B2A44, 0xFF3B5277, 1.5f);
        // roof / windows
        round(c, carL + 54 * d, carT + 62 * d, carR - 54 * d, carB - 78 * d, 22 * d, 0xFF0F1B30, 0xFF2D4263, 1);
        // windshield lines
        p.setColor(0xFF60BEFF); p.setStrokeWidth(2 * d);
        c.drawLine(carL + 66 * d, carT + 74 * d, carR - 66 * d, carT + 74 * d, p);
        c.drawLine(carL + 66 * d, carB - 90 * d, carR - 66 * d, carB - 90 * d, p);
        // wheels
        int WH = 0xFF0A0F1B;
        round(c, carL + 2 * d, carT + 55 * d, carL + 24 * d, carT + 112 * d, 10 * d, WH, 0xFF334155, 1);
        round(c, carR - 24 * d, carT + 55 * d, carR - 2 * d, carT + 112 * d, 10 * d, WH, 0xFF334155, 1);
        round(c, carL + 2 * d, carB - 112 * d, carL + 24 * d, carB - 55 * d, 10 * d, WH, 0xFF334155, 1);
        round(c, carR - 24 * d, carB - 112 * d, carR - 2 * d, carB - 55 * d, 10 * d, WH, 0xFF334155, 1);
        // headlights
        p.setColor(0xFFFDE68A);
        c.drawCircle(cx - 40 * d, carT + 34 * d, 4 * d, p);
        c.drawCircle(cx + 40 * d, carT + 34 * d, 4 * d, p);

        // turn arrows
        boolean left = "left".equals(turn) || "hazard".equals(turn);
        boolean right = "right".equals(turn) || "hazard".equals(turn);
        p.setStyle(Paint.Style.FILL);
        p.setColor(left ? 0xFFFBBF24 : 0xFF26354D);
        android.graphics.Path pl = new android.graphics.Path();
        pl.moveTo(carL + 4 * d, cy); pl.lineTo(carL + 22 * d, cy - 16 * d); pl.lineTo(carL + 22 * d, cy + 16 * d); pl.close();
        c.drawPath(pl, p);
        p.setColor(right ? 0xFFFBBF24 : 0xFF26354D);
        android.graphics.Path pr = new android.graphics.Path();
        pr.moveTo(carR - 4 * d, cy); pr.lineTo(carR - 22 * d, cy - 16 * d); pr.lineTo(carR - 22 * d, cy + 16 * d); pr.close();
        c.drawPath(pr, p);

        // lock (padlock)
        int lockColor = !lockedKnown ? 0xFF64748B : (locked ? 0xFF34D399 : 0xFFFBBF24);
        float lx = cx, ly = cy + 2 * d;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * d); p.setColor(lockColor);
        c.drawArc(new RectF(lx - 11 * d, ly - 20 * d, lx + 11 * d, ly + 2 * d), 180, 180, false, p);
        p.setStyle(Paint.Style.FILL);
        round(c, lx - 16 * d, ly - 10 * d, lx + 16 * d, ly + 16 * d, 5 * d, lockColor, 0, 0);
        p.setColor(0xFF0D1526); c.drawCircle(lx, ly + 2 * d, 3 * d, p);
        text(c, !lockedKnown ? "锁状态未知" : (locked ? "已锁车" : "未锁车"), cx, ly + 40 * d, 12, lockColor, true, Paint.Align.CENTER);
        text(c, "转向：" + turnName(turn), cx, carB - 30 * d, 11, 0xFF94A3B8, false, Paint.Align.CENTER);

        // right side metrics
        float rx = carR + 28 * d, rw = w - rx - 20 * d;
        text(c, "车速", rx, 34 * d, 11, 0xFF94A3B8, false, Paint.Align.LEFT);
        text(c, speed <= 0 ? "0" : String.format("%.1f", speed), rx, 86 * d, 50, 0xFF38BDF8, true, Paint.Align.LEFT);
        text(c, "km/h", rx + (speed <= 0 ? 42 : 130) * d, 86 * d, 13, 0xFF64748B, false, Paint.Align.LEFT);

        round(c, rx, 102 * d, rx + Math.min(rw, 130 * d), 142 * d, 10 * d, 0xFF131C2E, 0xFF24324A, 1);
        text(c, "档位", rx + 12 * d, 120 * d, 10, 0xFF94A3B8, false, Paint.Align.LEFT);
        text(c, rawGear < 0 ? "—" : ("原始 " + rawGear), rx + 12 * d, 136 * d, 15, 0xFFE8EEF9, true, Paint.Align.LEFT);

        float by = 156 * d;
        text(c, "电池电压", rx, by + 12 * d, 11, 0xFF94A3B8, false, Paint.Align.LEFT);
        text(c, voltage > 0 ? String.format("%.1f V", voltage) : "—", rx + 80 * d, by + 12 * d, 15, 0xFF34D399, true, Paint.Align.LEFT);
        float barW = Math.min(rw, 190 * d);
        round(c, rx, by + 20 * d, rx + barW, by + 30 * d, 5 * d, 0xFF182238, 0, 0);
        float vf = (float) Math.max(0.0, Math.min(1.0, (voltage - 300.0) / 80.0));
        if (vf > 0.02f) round(c, rx, by + 20 * d, rx + barW * vf, by + 30 * d, 5 * d, voltage >= 395 ? 0xFFFBBF24 : 0xFF34D399, 0, 0);

        float sy = 204 * d;
        text(c, "方向盘", rx, sy + 12 * d, 11, 0xFF94A3B8, false, Paint.Align.LEFT);
        text(c, String.format("%.1f°", steering), rx + 80 * d, sy + 12 * d, 14, 0xFFE8EEF9, true, Paint.Align.LEFT);
        float sw = Math.min(rw, 210 * d), mid = rx + sw / 2f;
        round(c, rx, sy + 22 * d, rx + sw, sy + 28 * d, 3 * d, 0xFF182238, 0, 0);
        float sv = (float) Math.max(-1.0, Math.min(1.0, steering / 540.0));
        p.setColor(0xFFA78BFA); c.drawCircle(mid + sv * (sw / 2f - 6 * d), sy + 25 * d, 5 * d, p);
        p.setColor(0xFF475569); c.drawLine(mid, sy + 19 * d, mid, sy + 31 * d, p);

        float chy = Math.max(246 * d, h - 46 * d);
        float chx = rx;
        chip(c, "底座 " + (online ? "在线" : "离线"), chx, chy, 0xFF38BDF8, online); chx += 86 * d;
        chip(c, "c11d", chx, chy, 0xFF34D399, c11d); chx += 58 * d;
        chip(c, "pump", chx, chy, 0xFFFBBF24, pump);
        text(c, updatedAt <= 0 ? "待刷新 /api/state?source=live" : "更新 " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date(updatedAt)),
                rx, h - 10 * d, 10, 0xFF64748B, false, Paint.Align.LEFT);
    }

    private static String turnName(String t) {
        if ("left".equals(t)) return "左转";
        if ("right".equals(t)) return "右转";
        if ("hazard".equals(t)) return "双闪";
        if ("off".equals(t)) return "关闭";
        return t == null ? "未知" : t;
    }
}
