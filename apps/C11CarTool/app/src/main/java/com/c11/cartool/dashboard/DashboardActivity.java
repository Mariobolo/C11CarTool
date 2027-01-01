package com.c11.cartool.dashboard;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.c11.cartool.ActiveLinkMonitor;
import com.c11.cartool.CarStateStore;

import java.util.Map;

/**
 * 独立全屏仪表盘 Activity（CarTool 0.8）：由全屏仪表盘页通过 Android 原生副屏管理投到 display 2，
 * 或在主屏全屏预览；原生 Canvas 渲染 .cpdash.json 主题，实时数据来自 CarStateStore/ActiveLink。
 * 不依赖 ADB/am start；非导出 Activity，仅本 App 启动。
 */
public final class DashboardActivity extends Activity {
    public static final String EXTRA_THEME_ID = "theme_id";
    public static final String EXTRA_PREVIEW_MAIN = "preview_main";

    private String themeId = ThemeStore.BUILTIN_ID;
    private boolean previewMain = false;
    private ThemeRenderer renderer;
    private DashboardFx fx;
    private ThemeModel model;
    private CarStateStore store;
    private DashboardView view;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean resumed = false;
    private String error = "";
    private final Runnable flickerTicker = new Runnable() {
        @Override public void run() {
            if (!resumed || view == null || renderer == null) return;
            view.invalidate();
            ui.postDelayed(this, 1000L);
        }
    };

    private final Runnable invalidateTick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            if (view != null) view.invalidate();
            ui.postDelayed(this, 400L);
        }
    };
    private final Runnable storeTick = new Runnable() {
        @Override public void run() { if (resumed && view != null) view.invalidate(); }
    };

    public String themeIdForStatus() { return themeId; }
    public String themeNameForStatus() {
        if (model != null) return model.name;
        DashboardActivity a = this;
        for (ThemeStore.ThemeInfo ti : ThemeStore.list(this)) if (themeId.equals(ti.id)) return ti.displayName();
        return themeId;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        VehicleVisuals.setApplicationContext(getApplicationContext());
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        if (b != null) {
            themeId = b.getString("theme_id", ThemeStore.BUILTIN_ID);
            previewMain = b.getBoolean("preview_main", false);
        } else {
            themeId = getIntent().getStringExtra(EXTRA_THEME_ID);
            previewMain = getIntent().getBooleanExtra(EXTRA_PREVIEW_MAIN, false);
            if (themeId == null || themeId.isEmpty()) themeId = ThemeStore.lastSelected(this);
        }
        store = CarStateStore.get(this);
        try { ThemeRenderer.setCondensedTypeface(Typeface.createFromAsset(getAssets(), "fonts/BarlowCondensed-SemiBold.ttf")); }
        catch (Throwable ignored) { }
        try { ThemeRenderer.setAssetManager(getAssets()); } catch (Throwable ignored) { }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        try {
            model = ThemeStore.load(this, themeId);
            final ThemeRenderer.DataSource ds = new ThemeRenderer.DataSource() {
                @Override public Map<String, Object> snapshot() { return DashboardData.build(store); }
            };
            renderer = new ThemeRenderer(model, ds);
            // 0.10.36：主屏预览与 display2 overlay 共用同一套加速/速度线/能量回收特效；
            // 充电时仅保留充电动效（DashboardFx 内部互斥），不再出现“预览没有动效”的割裂。
            fx = new DashboardFx();
            renderer.setFxPainter(new ThemeRenderer.FxPainter() {
                @Override public void draw(Canvas c) {
                    try { if (store != null && fx != null) fx.draw(c, DashboardData.build(store), SystemClock.uptimeMillis()); }
                    catch (Throwable ignored) { }
                }
            });
            view = new DashboardView(this);
            root.addView(view, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            view.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    Toast.makeText(DashboardActivity.this, "退出全屏仪表盘", Toast.LENGTH_SHORT).show();
                    finish();
                    return true;
                }
            });
        } catch (Throwable t) {
            error = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
            TextView tv = new TextView(this);
            tv.setText("默认主题/所选主题无法显示\n\n" + error + "\n\n长按任意位置退出；也可在 CarTool 全屏仪表盘页停止投屏。");
            tv.setTextColor(0xFFE8EEF9); tv.setTextSize(20); tv.setGravity(Gravity.CENTER);
            tv.setPadding(48, 48, 48, 48);
            tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { finish(); return true; }
            });
            root.addView(tv, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        if (previewMain || !error.isEmpty()) {
            TextView exit = new TextView(this);
            exit.setText(previewMain ? "退出预览" : "退出仪表盘");
            exit.setTextColor(0xFFE8EEF9); exit.setTextSize(12); exit.setPadding(24, 10, 24, 10);
            exit.setBackgroundColor(0x99101722);
            exit.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { finish(); }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.END; lp.rightMargin = 14; lp.bottomMargin = 12;
            root.addView(exit, lp);
        }
        setContentView(root);
    }

    private final class DashboardView extends View {
        DashboardView(Activity a) { super(a); setBackgroundColor(Color.BLACK); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (renderer == null) return;
            long now = SystemClock.uptimeMillis();
            if (resumed) tickFlicker();
            try { renderer.draw(canvas, now); } catch (Throwable t) { error = String.valueOf(t); }
            if ((fx != null && fx.isActive()) || renderer.needsAnimation(now)) postInvalidateOnAnimation();
        }
    }

    private void tickFlicker() {
        if (!resumed || renderer == null) return;
        float scale = android.provider.Settings.Global.getFloat(getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        renderer.setDecorativeMotion(scale > 0f && scale <= 1f);
        renderer.setFlickerTicker(true);
        // 本主题没有 flicker 时不安排任何新任务；常规 invalidate 继续处理其余动画。
        if (!renderer.hasFlickerTimer() && renderer.hasDecorativeFlicker()) {
            renderer.startFlickerTimer(); ui.postDelayed(flickerTicker, 1000L);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        DashboardController.current = this;
        store.addListener(storeTick);
        try {
            if (!ActiveLinkMonitor.get().isRunning() && !ActiveLinkMonitor.get().isStarting()) {
                ActiveLinkMonitor.get().start(this, ActiveLinkMonitor.MODE_BOTH);
            }
        } catch (Throwable ignored) { }
        ui.removeCallbacks(invalidateTick);
        ui.postDelayed(invalidateTick, 100L);
        if (view != null) view.invalidate();
    }

    @Override protected void onPause() {
        resumed = false;
        ui.removeCallbacks(flickerTicker);
        if (renderer != null) renderer.stopFlickerTimer();
        ui.removeCallbacks(invalidateTick);
        try { store.removeListener(storeTick); } catch (Throwable ignored) { }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("theme_id", themeId);
        out.putBoolean("preview_main", previewMain);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(flickerTicker);
        DashboardController.current = DashboardController.current == this ? null : DashboardController.current;
        // 离开仪表盘（返回/长按退出/CarTool 停止）→ 原生 SOME/IP 1004=0、1005=0 恢复原仪表（一次）
        if (!previewMain && isFinishing() && !DashboardController.suppressAutoRestore) {
            try { DashHandoff.restoreOnceAsync(getApplicationContext(), null); } catch (Throwable ignored) { }
        }
        ui.removeCallbacks(invalidateTick);
        try { if (store != null) store.removeListener(storeTick); } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
