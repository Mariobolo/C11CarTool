package com.c11.cartool.dashboard;

import android.content.Context;
import android.view.Display;

/** 启动方式与权限守卫；不修改系统设置，不负责写总线。 */
public final class DashStartPolicy {
    private DashStartPolicy() { }
    public static boolean autoOn(boolean saved) { return saved; }
    public static boolean allowed(String source, boolean explicit, boolean launcher) { return explicit || "activity:open".equals(source) || launcher; }
    public static boolean hasOverlayAuthority(Context ctx) { return DashboardOverlay.canDrawOverlays(ctx); }
    public static boolean hasInstrument(Display display) { return display != null; }
}
