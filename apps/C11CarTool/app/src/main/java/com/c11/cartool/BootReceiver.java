package com.c11.cartool;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.c11.cartool.dashboard.DashboardBootPolicy;

/**
 * 可选的车机开机自启入口：仅在用户显式开启 BOOT_AUTO_KEY 时，收到 BOOT_COMPLETED 后
 * 启动 MainActivity 并请求自动进入仪表盘。不自动改变让位模式、不授予悬浮窗权限；
 * 启动流程自身的失败保护仍由 MainActivity/DashboardBootPolicy 负责。
 */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "C11CarTool";

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            boolean enabled = context.getSharedPreferences(MainActivity.PREFS_DASH, Context.MODE_PRIVATE)
                    .getBoolean(DashboardBootPolicy.BOOT_AUTO_KEY, false);
            Log.i(TAG, "bootStart event=receive enabled=" + enabled);
            if (!enabled) return;
            Intent launch = new Intent(context, MainActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            launch.putExtra(MainActivity.EXTRA_BOOT_START, true);
            launch.putExtra(MainActivity.EXTRA_OPEN_DASH, true);
            context.startActivity(launch);
            Log.i(TAG, "bootStart event=activityRequested");
        } catch (Throwable t) {
            // 开机阶段只记录，不重试/不崩溃；用户手动打开应用仍可按 AUTO_KEY 正常进入。
            Log.w(TAG, "bootStart event=failed " + t.getClass().getSimpleName());
        }
    }
}
