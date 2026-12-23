package com.c11.cartool.dashboard;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.view.Display;

/** 全屏仪表盘启动控制：Android 原生 DisplayManager + ActivityOptions.setLaunchDisplayId(2)，不依赖 ADB。 */
public final class DashboardController {
    public static final int INSTRUMENT_DISPLAY_ID = 2;
    public static volatile DashboardActivity current;
    /** CarTool 页停止/恢复时由页面自己等待 1004=0/1005=0 结果；避免 Activity 销毁时重复触发导致提前显示成功。 */
    public static volatile boolean suppressAutoRestore = false;

    private DashboardController() { }

    public static Display instrumentDisplay(Context ctx) {
        try {
            DisplayManager dm = (DisplayManager) ctx.getApplicationContext().getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return null;
            return dm.getDisplay(INSTRUMENT_DISPLAY_ID);
        } catch (Throwable t) { return null; }
    }

    /** 投屏到 display 2（原生副屏管理）。返回 null 表示已发起；抛异常给出可读原因。 */
    public static void launchOnInstrument(Context ctx, String themeId) throws Exception {
        Display d = instrumentDisplay(ctx);
        if (d == null) throw new Exception("未发现仪表副屏 display " + INSTRUMENT_DISPLAY_ID + "（请确认车机副屏已启用）");
        DashHandoff.resetRestoreGate();
        suppressAutoRestore = false;
        Intent i = new Intent(ctx, DashboardActivity.class);
        i.putExtra(DashboardActivity.EXTRA_THEME_ID, themeId);
        i.putExtra(DashboardActivity.EXTRA_PREVIEW_MAIN, false);
        ActivityOptions opts = ActivityOptions.makeBasic();
        opts.setLaunchDisplayId(INSTRUMENT_DISPLAY_ID);
        if (!(ctx instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i, opts.toBundle());
    }

    /** 主屏全屏预览（不占仪表盘、不需要先让位；用于先看样式）。 */
    public static void previewOnMain(Context ctx, String themeId) {
        Intent i = new Intent(ctx, DashboardActivity.class);
        i.putExtra(DashboardActivity.EXTRA_THEME_ID, themeId);
        i.putExtra(DashboardActivity.EXTRA_PREVIEW_MAIN, true);
        if (!(ctx instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }

    public static boolean isShowing() {
        DashboardActivity a = current;
        return a != null && !a.isFinishing();
    }

    public static String currentThemeId() {
        DashboardActivity a = current;
        return a == null ? "" : a.themeIdForStatus();
    }

    public static void stop() {
        DashboardActivity a = current;
        if (a != null) {
            try { a.finish(); } catch (Throwable ignored) { }
        }
        current = null;
    }
}
