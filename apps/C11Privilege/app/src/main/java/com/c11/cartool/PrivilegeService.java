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
 *   <li><b>★ 公开接口（只读）</b>：能力查询 / VIN / 只读信号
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
    private static final java.util.concurrent.atomic.AtomicBoolean BOOT_ADB_WORKER_STARTED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /* ★ SD 订阅器实例（常驻，App 层） */
    private static com.c11.cartool.someip.SdSubscriber sSdSub;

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
                    Log.i(TAG, "鉴权 token 就绪 (" + LogRedactor.length("token", token) + ")");
                } catch (Throwable t) {
                    Log.e(TAG, "AuthToken.init 失败: " + t);
                }
                try {
                    web = new PrivilegeWebServer(app);
                    Log.i(TAG, "权限底座 HTTP 服务已就绪");
                } catch (Throwable t) {
                    Log.e(TAG, "权限底座 HTTP 启动失败: " + t);
                }

                /*
                 * ★★★ [v0.3.0] SD 订阅器（纯 UDP，不需提权）
                 *
                 * 上机实测结论：vsomeip 的 unix socket 需要 system_app 域，
                 * 普通 App 被 avc 拒绝。
                 * 但 SD 服务发现是纯 UDP 组播（224.224.244.245:30490），
                 * 而 untrusted_app 有完整的 UDP 权限（sepolicy 只对特定 ioctl 做 neverallow）。
                 *
                 * 所以在 App 常驻 Service 里做 SD 订阅，没有命令泵的 1.5 秒限制。
                 */
                startSdSubscriber(app);

                // [2026-12-23 rc.6] 底座启动即自动预热常驻 c11d（无需用户点修复）；存储未授权时等主页弹窗授权后触发。
                try {
                    if (!C11dChannel.isAvailable() && SelfCheck.storagePermissionGranted(app)
                            && SelfCheck.probeStorage()) {
                        Logger.info(TAG, "底座启动：自动预热/拉起 c11d 常驻服务");
                        C11dBootstrap.requestAsync(app);
                    } else if (!SelfCheck.storagePermissionGranted(app)) {
                        Logger.info(TAG, "底座启动：存储权限未授予，待主页授权后自动预热 c11d");
                    }
                } catch (Throwable t) {
                    Logger.warn(TAG, "启动自动预热 c11d 触发失败: " + t);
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
        // 2026-12-19：BOOT_COMPLETED 由 BootAdbReceiver 拉起前台服务（带 ACTION_BOOT_ADB）；
        // 该动作只在本进程首次收到时启动一次快速 ADB 工作线程（有界、就绪轮询，不再用旧 BootOnce 的 90s 一次性熔断路径）。
        if (intent != null && BootAdbReceiver.ACTION_BOOT_ADB.equals(intent.getAction())) {
            if (BOOT_ADB_WORKER_STARTED.compareAndSet(false, true)) {
                Logger.info(TAG, "收到开机快速 ADB 动作，启动后台工作线程");
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            BootAdbRuntime.runBlocking(getApplicationContext());
                        } catch (Throwable ex) {
                            Logger.warn(TAG, "开机快速 ADB 工作线程异常: " + ex);
                        }
                    }
                }, "c11-boot-adb");
                t.setDaemon(true);
                t.start();
            } else {
                Logger.info(TAG, "开机快速 ADB 工作线程已启动过，忽略重复动作");
            }
        }
        // ★ START_NOT_STICKY：被杀后不自动重启（下次开机由 BootAdbReceiver 再拉起）
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        // TODO: Binder 接口（规划中的"权限用 Binder"通道）
        return null;
    }


    /**
     * 启动 SD 订阅器（纯 UDP，不需提权）。
     *
     * <p>订阅的是配置里真实存在的服务 0x8011（32785）。
     * 如果收到数据，会写进缓存，</p>
     */
    private void startSdSubscriber(final android.content.Context app) {
        /* ★先把 pubinit 解压到 /sdcard/.c/（供 native 发布用） */
        try {
            java.io.File out = new java.io.File("/sdcard/.c/pubinit");
            long assetLen = -1;
            try {
                java.io.InputStream is0 = app.getAssets().open("pubinit");
                assetLen = is0.available();
                is0.close();
            } catch (Throwable ignored) { }
            if (!out.exists() || out.length() != assetLen) {
                java.io.InputStream is = app.getAssets().open("pubinit");
                java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                byte[] buf = new byte[65536];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                fos.close();
                is.close();
                Log.i(TAG, "pubinit 已解压到 /sdcard/.c/ (" + out.length() + " B)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "pubinit 解压失败: " + t);
        }

        try {
            com.c11.cartool.someip.SdSubscriber.Listener l =
                    new com.c11.cartool.someip.SdSubscriber.Listener() {
                @Override public void onEvent(int svc, int evt, int type,
                                              byte[] payload, byte[] raw) {
                    com.c11.cartool.someip.SdCache.put(svc, evt, payload);
                }
                @Override public void onSd(int type, byte[] raw) {
                    Log.i(TAG, "SD 报文 type=0x" + Integer.toHexString(type));
                }
            };
            sSdSub = new com.c11.cartool.someip.SdSubscriber(30555, l);
            boolean ok = sSdSub.start(32785, 32786, 32768);
            Log.i(TAG, "SD 订阅器启动: " + ok);
        } catch (Throwable t) {
            Log.w(TAG, "SD 订阅器启动失败: " + t);
        }
    }

    /** 供 API 查询 SD 订阅状态。 */
    public static com.c11.cartool.someip.SdSubscriber getSdSubscriber() {
        return sSdSub;
    }

    @Override public void onDestroy() {
        if (web != null) {
            try { web.stop(); } catch (Throwable ignored) { }
        }
        Log.i(TAG, "C11Privilege 授权底座停止");
        super.onDestroy();
    }
}
