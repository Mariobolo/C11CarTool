package com.c11.cartool.dashboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.c11.cartool.CarStateStore;

import java.util.Map;

/**
 * [0.8.0-rc.7] display 2 顶层仪表盘：车友旧「仪表接管」(CastTest) 的实车验证做法 ——
 * createDisplayContext(display2) + WindowManager.addView + TYPE_APPLICATION_OVERLAY (2038)。
 *
 * <p>背景：本机 display 2 由 Rightware Kanzi (com.rightware.kanzi.c11carcontrol202008) 等原生图层占据；
 * 普通 Activity（setLaunchDisplayId(2)）即使拿到焦点仍被压在底层，1004 让位后只能露出底部背景。
 * 旧车友工具用系统悬浮窗 overlay 盖在上层并成功显示；这里复用同一思路，绘制仍用 CarTool 的
 * ThemeRenderer / DashboardData / .cpdash.json 主题，不依赖 ADB 或 root。</p>
 *
 * <p>需要用户授予「显示在其他应用上层」(SYSTEM_ALERT_WINDOW)。不加该权限时保持旧 Activity 回退。</p>
 */
public final class DashboardOverlay {
    private static DashboardOverlay INST;

    private final Context app;
    private final Context displayCtx;
    private final WindowManager wm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final String themeId;
    private ThemeModel model;
    private ThemeRenderer renderer;
    private View view;
    private View testBgView;
    private int[] mapCutout;
    private Paint cutoutPaint;
    private volatile boolean shown = true;
    private Runnable tick;

    private DashboardOverlay(Context app, Context displayCtx, WindowManager wm, String themeId) {
        this.app = app;
        this.displayCtx = displayCtx;
        this.wm = wm;
        this.themeId = themeId;
    }

    /** 是否已授予「显示在其他应用上层」。 */
    public static boolean canDrawOverlays(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
            return Settings.canDrawOverlays(ctx.getApplicationContext());
        } catch (Throwable t) { return false; }
    }

    public static boolean isShowing() {
        DashboardOverlay o = INST;
        return o != null && o.shown;
    }

    public static String currentThemeId() {
        DashboardOverlay o = INST;
        return o == null ? "" : o.themeId;
    }

    public static String currentThemeName(Context ctx) {
        DashboardOverlay o = INST;
        if (o == null) return "";
        if (o.model != null) return o.model.name;
        for (ThemeStore.ThemeInfo ti : ThemeStore.list(ctx)) if (o.themeId.equals(ti.id)) return ti.displayName();
        return o.themeId;
    }

    /**
     * A15 双屏地图协作：设置/清除 overlay 的挖洞矩形（物理像素 1920×720 坐标，[l,t,r,b]）。
     * 仅应由上层状态机在“1004/1005 让位确认 && 原厂高德双屏 dumpsys 验证”同时成立时传入；
     * 传 null 或非法矩形立即恢复不透明全屏绘制。本方法不做任何发送/启动。
     */
    public static void setMapCutout(final int[] rect) {
        final DashboardOverlay o = INST;
        if (o == null) return;
        final int[] safe = (rect != null && rect.length == 4 && MapCutoutPolicy.isValidRect(rect, 1920, 720))
                ? rect.clone() : null;
        o.ui.post(new Runnable() {
            @Override public void run() {
                o.mapCutout = safe;
                if (o.view != null) {
                    o.view.setBackgroundColor((o.clearBg || safe != null) ? Color.TRANSPARENT : Color.BLACK);
                    o.view.invalidate();
                }
            }
        });
    }

    /** 在 display 2 增加全屏 overlay；必须在主线程调用。 */
    public static void show(Context ctx, String themeId) throws Exception {
        if (!canDrawOverlays(ctx)) {
            throw new Exception("需要悬浮窗权限：请允许 CarTool「显示在其他应用上层」后重试（否则普通 Activity 会被车机 Kanzi 层遮挡）");
        }
        hideSync();
        Context app = ctx.getApplicationContext();
        VehicleVisuals.setApplicationContext(app);
        DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(DashboardController.INSTRUMENT_DISPLAY_ID);
        if (d == null) throw new Exception("未发现仪表副屏 display " + DashboardController.INSTRUMENT_DISPLAY_ID);
        final Context displayCtx = app.createDisplayContext(d);
        final WindowManager wm = (WindowManager) displayCtx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) throw new Exception("display 2 WindowManager 不可用");

        CarStateStore store = CarStateStore.get(app);
        try { ThemeRenderer.setCondensedTypeface(Typeface.createFromAsset(app.getAssets(), "fonts/BarlowCondensed-SemiBold.ttf")); }
        catch (Throwable ignored) { }
        try { ThemeRenderer.setAssetManager(app.getAssets()); } catch (Throwable ignored) { }
        final DashboardOverlay o = new DashboardOverlay(app, displayCtx, wm, themeId);
        o.store = store;
        try {
            o.model = ThemeStore.load(app, themeId);
            final ThemeRenderer.DataSource ds = new ThemeRenderer.DataSource() {
                @Override public Map<String, Object> snapshot() { Map<String,Object> m = DashboardData.build(store); o.renderSnap = m; return m; }
            };
            o.renderer = new ThemeRenderer(o.model, ds);
            o.fx = new DashboardFx();
            o.renderer.setFxPainter(new ThemeRenderer.FxPainter() { @Override public void draw(Canvas c) {
                try { Map<String,Object> m = o.renderSnap; if (m != null) o.fx.draw(c, m, SystemClock.uptimeMillis()); } catch (Throwable ignored) { }
            }});
        } catch (Throwable t) {
            throw new Exception("主题无法加载：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
        o.view = new OverlayView(o);
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        final boolean clear = themeId != null && themeId.endsWith("_clear");
        o.clearBg = clear;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        // [0.8.0-rc.9] 留空主题：透明背景 + 触摸穿透；窗口必须用 TRANSLUCENT（RGBA_8888 会被系统当作不透明黑底，导致没有透视）
        if (clear) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                type, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0; lp.y = 0;
        lp.setTitle("C11CarTool-Dashboard");
        // [0.8.0-rc.11] 自测底色（仅当 Settings.Global c11_test_bg=1）：同层 APPLICATION_OVERLAY 亮黄，先加、位于仪表 overlay 之下，
        // 用来区分“overlay 自身不透明”与“底层本来是黑”（1005 清空后的 Kanzi 黑底）。
        if (clear) {
            boolean testBg = false;
            try { testBg = Settings.Global.getInt(app.getContentResolver(), "c11_test_bg", 0) == 1; } catch (Throwable ignored) { }
            if (testBg) {
                View bg = new View(displayCtx);
                bg.setBackgroundColor(Color.rgb(255, 204, 0));
                WindowManager.LayoutParams bp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                        type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        PixelFormat.TRANSLUCENT);
                bp.gravity = Gravity.TOP | Gravity.START;
                bp.setTitle("C11CarTool-TestBG");
                try { wm.addView(bg, bp); o.testBgView = bg; } catch (Throwable ignored) { }
            }
        }
        try {
            wm.addView(o.view, lp);
        } catch (Throwable t) {
            throw new Exception("悬浮窗添加失败：" + t);
        }
        o.tick = new Runnable() {
            @Override public void run() {
                if (!o.shown) return;
                if (o.view != null) o.view.invalidate();
                // [0.8.0-rc.19] 动效由 onDraw 的 postInvalidateOnAnimation() 跟随 VSync 自调度；tick 只做 5fps 数据刷新/保活
                o.ui.postDelayed(this, 200L);
            }
        };
        o.ui.postDelayed(o.tick, 100L);
        INST = o;
    }

    private CarStateStore store;
    private DashboardFx fx;
    private Map<String,Object> renderSnap;
    private boolean clearBg = false;
    private final Runnable flickerTicker = new Runnable() {
        @Override public void run() {
            if (!shown || view == null || renderer == null) return;
            view.invalidate();
            ui.postDelayed(this, 1000L);
        }
    };
    private void tickFlicker() {
        if (!shown || renderer == null) return;
        float scale = android.provider.Settings.Global.getFloat(app.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        renderer.setDecorativeMotion(scale > 0f && scale <= 1f);
        renderer.setFlickerTicker(true);
        if (!renderer.hasFlickerTimer() && renderer.hasDecorativeFlicker()) {
            renderer.startFlickerTimer(); ui.postDelayed(flickerTicker, 1000L);
        }
    }

    private static final class OverlayView extends View {
        private final DashboardOverlay o;
        private Boolean lastNight;
        OverlayView(DashboardOverlay o) {
            super(o.displayCtx);
            this.o = o;
            setBackgroundColor(o.clearBg ? Color.TRANSPARENT : Color.BLACK);
            setKeepScreenOn(true);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (o.renderer == null) return;
            // [0.8.0-rc.14] 昼夜切换：低占用淡入过渡（0.72→1.0，约 260ms），主题 tokens/背景层由 sys.darkMode 自动切换
            try {
                boolean night = o.store != null && o.store.isNightMode();
                if (lastNight == null) lastNight = Boolean.valueOf(night);
                else if (lastNight.booleanValue() != night) {
                    lastNight = Boolean.valueOf(night);
                    animate().cancel(); setAlpha(0.72f); animate().alpha(1f).setDuration(260L).start();
                }
            } catch (Throwable ignored) { }
            // [0.8.0-rc.12] 留空主题：显式把整张硬件 Canvas 清为透明，否则默认清屏色为不透明黑，透明像素永远透不出来
            final int[] cut = o.mapCutout;
            final boolean punch = cut != null && cut.length == 4
                    && MapCutoutPolicy.isValidRect(cut, canvas.getWidth(), canvas.getHeight());
            if (o.clearBg || punch) {
                try { canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR); } catch (Throwable ignored) { }
            }
            long now = SystemClock.uptimeMillis();
            if (o.shown) o.tickFlicker();
            int layer = -1;
            if (punch) {
                try { layer = canvas.saveLayer(null, null); } catch (Throwable ignored) { layer = -1; }
            }
            try { o.renderer.draw(canvas, now); } catch (Throwable ignored) { }
            if (punch && layer >= 0) {
                try {
                    if (o.cutoutPaint == null) {
                        o.cutoutPaint = new Paint();
                        o.cutoutPaint.setAntiAlias(false);
                        o.cutoutPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
                    }
                    canvas.drawRect(cut[0], cut[1], cut[2], cut[3], o.cutoutPaint);
                } catch (Throwable ignored) { }
                try { canvas.restoreToCount(layer); } catch (Throwable ignored) { }
            }
            // [0.8.0-rc.19] 有 FX 时自调度下一帧（VSync），空闲不额外绘制
            if ((o.fx != null && o.fx.isActive()) || o.renderer.needsAnimation(now)) postInvalidateOnAnimation();
        }
    }

    /** 停止 overlay；可在任意线程调用。 */
    public static void hide() {
        DashboardOverlay o = INST;
        if (o == null) return;
        o.shown = false;
        o.ui.removeCallbacks(o.flickerTicker);
        if (o.renderer != null) o.renderer.stopFlickerTimer();
        if (Looper.myLooper() == Looper.getMainLooper()) o.hideOnMain();
        else o.ui.post(new Runnable() { @Override public void run() { o.hideOnMain(); } });
    }

    private static void hideSync() {
        DashboardOverlay o = INST;
        if (o != null) { o.shown = false; o.ui.removeCallbacks(o.flickerTicker); if (o.renderer != null) o.renderer.stopFlickerTimer(); if (Looper.myLooper() == Looper.getMainLooper()) o.hideOnMain(); }
    }

    private void hideOnMain() {
        shown = false;
        ui.removeCallbacks(flickerTicker);
        if (renderer != null) renderer.stopFlickerTimer();
        try { if (tick != null) ui.removeCallbacks(tick); } catch (Throwable ignored) { }
        try { if (wm != null && view != null) wm.removeViewImmediate(view); } catch (Throwable ignored) { }
        view = null;
        try { if (wm != null && testBgView != null) wm.removeViewImmediate(testBgView); } catch (Throwable ignored) { }
        testBgView = null;
        if (INST == this) INST = null;
    }
}
