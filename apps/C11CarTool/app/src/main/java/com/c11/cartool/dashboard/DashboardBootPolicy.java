package com.c11.cartool.dashboard;

/**
 * 仪表启动偏好。AUTO_KEY 仅用户打开本应用时消费；BOOT_AUTO_KEY 是独立的系统开机自启
 * opt-in，由 BootReceiver 在 BOOT_COMPLETED 后消费。两者都默认关，不授予悬浮窗或车载控制权限。
 */
public final class DashboardBootPolicy {
    public static final String AUTO_KEY = "open_dashboard_on_app_start";
    /** 独立开机自启开关；默认关，首次安装/升级不会自动打开。 */
    public static final String BOOT_AUTO_KEY = "boot_autostart_enabled";
    public static final String MODE_NONE = "none";
    public static final String MODE_1004 = "1004";
    public static final String MODE_1005 = "1005";
    public static final String DEFAULT_MODE = MODE_1005;

    private DashboardBootPolicy() { }

    /** 新行为 opt-in；升级不会让原本未开启的导航/车控页突变为全屏。 */
    public static boolean wantsAuto(boolean stored, boolean freshInstall) {
        return stored;
    }

    public static String mode(String stored) {
        return MODE_1004.equals(stored) || MODE_1005.equals(stored) || MODE_NONE.equals(stored) ? stored : DEFAULT_MODE;
    }

    /** 用户明确选择，首次请求可以写；尚未获得授权/进程重启/失败不自动发总线写入。 */
    public static boolean shouldStart(boolean auto, boolean requested, boolean pendingOrShowing, boolean busy) {
        return auto && requested && !pendingOrShowing && !busy;
    }

    /** 自动投屏遇到上一份恢复订单或同一宿主残留时停止，不覆盖在途状态。 */
    public static boolean detectBlocked(String pending, String phase, boolean overlayShown, boolean activityShowing) {
        return MODE_1004.equals(pending) || MODE_1005.equals(pending) || !"idle".equals(phase) || overlayShown || activityShowing;
    }

    /** 启动后用显式标记、传播异常与步骤控制，不把计时猜作 fault 证据。 */
    public static String phaseAfterResult(String phase, String step, boolean success) {
        if ("request_1004".equals(step)) return success ? "await_1005" : "failed";
        if ("request_1005".equals(step) || "request_none".equals(step)) return success ? "handoff_complete" : "failed";
        return phase;
    }

    /** 原生展示成功才算完成，启动期间若用户退出不继续叠加显示。 */
    public static boolean canLaunch(String phase, boolean alive, boolean auto, boolean showing) {
        return "handoff_complete".equals(phase) && alive && auto && !showing;
    }
}
