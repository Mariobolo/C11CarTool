package com.c11.cartool;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/**
 * C11Privilege 授权底座服务（[v0.1.0]）
 *
 * <h3>职责（按 C11Suite/README.md 规划）</h3>
 * <ol>
 *   <li><b>内部接口（全权限）</b>：供 C11CarTool / C11Dvr / C11Media 调用
 *       <ul>
 *         <li>{@code /api/logserver}  —— 启停 leap_logcat (uid0)</li>
 *         <li>{@code /api/leap-bridge} —— leapmotor 域 Binder 调用</li>
 *         <li>{@code /api/df-probe}    —— DF 页缓存写前提验证</li>
 *       </ul>
 *   </li>
 *   <li><b>★ 车友公开接口（只读）</b>：能力查询 / VIN / 只读信号
 *       —— 用调用方 UID 白名单区分（待实现）</li>
 * </ol>
 *
 * <h3>架构原则</h3>
 * <p>本应用是【权限底座】，独立于功能应用。功能应用（C11CarTool 等）
 * 不再内嵌权限代码，而是通过 HTTP 调用本底座端口 <b>8092</b>。</p>
 *
 * <h3>安全约束（用户红线）</h3>
 * <ul>
 *   <li>★ START_NOT_STICKY：被杀后不自启</li>
 *   <li>★ 不写 init.rc / 不装开机自启</li>
 *   <li>★ 不写系统分区</li>
 *   <li>★ SELinux 保持 Enforcing</li>
 * </ul>
 */
public final class PrivilegeService extends Service {

    private static final String TAG = "PrivilegeSvc";

    private PrivilegeWebServer web;

    @Override public void onCreate() {
        super.onCreate();
        /*
         * ★★★ [v1.1.0 关键修复] 必须做成【前台服务】！
         *
         * 实测问题：底座启动后一切正常，但只要用户切到别的 App
         * （比如导航），Activity 进后台 → 系统判定服务可回收 →
         * PrivilegeService 被 Destroy → 8092 socket 关闭 →
         * 但进程还活着 → 表现为"端口没监听、API 无响应、进程存在"。
         *
         * 这正是反复出现的"底座莫名其妙死掉"的根因。
         * 解法：startForeground + 常驻通知，系统不会回收。
         */
        startForegroundSafely();

        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                Log.i(TAG, "C11Privilege 授权底座初始化开始");
                try {
                    Sh.setContext(app);
                    Log.i(TAG, "Sh.setContext OK");
                } catch (Throwable t) {
                    Log.w(TAG, "Sh.setContext 失败: " + t);
                }
                try {
                    String token = AuthToken.init(app);
                    Log.i(TAG, "鉴权 token 就绪 (" + token.substring(0, Math.min(8, token.length())) + "...)");
                } catch (Throwable t) {
                    Log.e(TAG, "AuthToken.init 失败: " + t);
                }
                try {
                    web = new PrivilegeWebServer(app);
                    Log.i(TAG, "权限底座 HTTP 服务已就绪");
                } catch (Throwable t) {
                    Log.e(TAG, "权限底座 HTTP 启动失败: " + t);
                }
            }
        }, "priv-init").start();
        Log.i(TAG, "C11Privilege onCreate 已返回（初始化在后台线程）");
    }

    /** [v1.1.0] 前台服务 + 常驻通知，避免被系统回收。 */
    private void startForegroundSafely() {
        try {
            final String CH = "c11_priv";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService("notification");
                if (nm != null) {
                    android.app.NotificationChannel ch = new android.app.NotificationChannel(
                            CH, "C11 权限底座", android.app.NotificationManager.IMPORTANCE_MIN);
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
            }
            android.app.Notification n =
                    (android.os.Build.VERSION.SDK_INT >= 26
                            ? new android.app.Notification.Builder(this, CH)
                            : new android.app.Notification.Builder(this))
                    .setContentTitle("C11 权限底座")
                    .setContentText("运行中 · 端口 8092")
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setOngoing(true)
                    .build();
            startForeground(1001, n);
            Log.i(TAG, "已进入前台服务模式");
        } catch (Throwable t) {
            Log.w(TAG, "startForeground 失败（可能缺权限）: " + t);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // ★ START_NOT_STICKY：不作开机自启，被杀不重启
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        // TODO: Binder 接口（规划中的"权限用 Binder"通道）
        return null;
    }

    @Override public void onDestroy() {
        if (web != null) {
            try { web.stop(); } catch (Throwable ignored) { }
        }
        Log.i(TAG, "C11Privilege 授权底座停止");
        super.onDestroy();
    }
}
