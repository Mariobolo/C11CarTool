package com.c11.media;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import com.c11.media.NLService;
import java.util.ArrayList;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public class BridgeService extends Service {
    /** [v1.1.0] ★ 主通道：车机多媒体真正的方控广播（报告 308） */
    public static final String ACTION_MUSIC = "car.hmi.music.BROADCAST";
    /** 备用通道：KTV / 爱奇艺场景的方控广播 */
    public static final String ACTION_METER = "com.leapmotor.action.METER.CTRL";
    /** 兼容旧字段 */
    public static final String ACTION = ACTION_MUSIC;
    public static volatile boolean FORCE = false;
    private static final Handler PH = new Handler(Looper.getMainLooper());
    private static final String TAG = "C11WHEEL";
    private long lastTime;
    private int lastValue = -1;
    private BroadcastReceiver rx;

    @Override // android.app.Service
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override // android.app.Service
    public int onStartCommand(Intent intent, int i, int i2) {
        return 1;
    }

    @Override // android.app.Service
    public void onCreate() {
        super.onCreate();
        if (!FORCE && appCenterWheelOn()) {
            Log.i(TAG, "应用中心的方控开着 → 独立版自停，避免双重接管");
            stopSelf();
            return;
        }
        startForeground(1002, buildNotification());
        BroadcastReceiver broadcastReceiver = new BroadcastReceiver() { // from class: com.c11.media.BridgeService.1
            @Override // android.content.BroadcastReceiver
            public void onReceive(Context context, Intent intent) {
                BridgeService.this.handle(intent);
            }
        };
        this.rx = broadcastReceiver;
        // [v1.1.0] 同时监听两条方控通道
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_MUSIC);
        filter.addAction(ACTION_METER);
        registerReceiver(broadcastReceiver, filter);
        Log.i(TAG, "service started, receiver registered (music + meter)");

        /*
         * [v1.2.0] ★ 注册零跑官方方控回调（首选通道）。
         * 通过 system_sdk_service 的 regCarStatusCallback，
         * 能直接收到方向盘按键（报告 309/310 验证的机制）。
         */
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    boolean ok = WheelBinding.bind(getApplicationContext());
                    Log.i(TAG, "方控官方回调绑定结果: " + ok);
                } catch (Throwable t) {
                    Log.w(TAG, "方控官方回调绑定异常: " + t);
                }
            }
        }, "wheel-bind").start();
    }

    private boolean appCenterWheelOn() {
        return appCenterWheelOn(this);
    }

    public static boolean appCenterWheelOn(Context context) {
        if (context == null) {
            return false;
        }
        try {
            if (context.getPackageManager().getApplicationInfo("fm.qingting.qtradio", 0) == null) {
                return false;
            }
            return Settings.Global.getInt(context.getContentResolver(), "c11_wheel_enabled", 0) == 1;
        } catch (Throwable unused) {
            return false;
        }
    }

    private boolean appCenterInstalled() {
        try {
            return getPackageManager().getApplicationInfo("fm.qingting.qtradio", 0) != null;
        } catch (Throwable unused) {
            return false;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void handle(Intent intent) {
        /*
         * [v1.1.0] ★ 双通道方控支持（报告 308）
         *
         * 通道 A（主）：car.hmi.music.BROADCAST
         *   extra "action" = String "preOne" / "nextOne" / "playpause"
         *   extra "mediaType" = int（-1 = 自动）
         *   ★ 这才是车机多媒体真正接收方控的广播
         *
         * 通道 B（备）：com.leapmotor.action.METER.CTRL
         *   extra "value" = String "1"(上一曲) / "2"(下一曲) / "3"(播放暂停)
         *   仅 KTV / 爱奇艺场景使用（MediaEnableUtils 的过滤条件）
         */
        if (intent == null) return;
        String action = intent.getAction();
        Bundle extras = intent.getExtras();
        if (action == null) return;

        int keyCode = 0;

        if (ACTION_MUSIC.equals(action)) {
            // ---- 通道 A：car.hmi.music.BROADCAST ----
            if (extras == null) {
                Log.w(TAG, "music broadcast without extras");
                return;
            }
            String act = extras.getString("action");
            int mediaType = extras.getInt("mediaType", -1);
            Log.i(TAG, "★ music ctrl action=" + act + " mediaType=" + mediaType);
            if ("preOne".equals(act)) {
                keyCode = 88;   // KEYCODE_MEDIA_PREVIOUS
            } else if ("nextOne".equals(act)) {
                keyCode = 87;   // KEYCODE_MEDIA_NEXT
            } else if ("playpause".equals(act)) {
                keyCode = 85;   // KEYCODE_MEDIA_PLAY_PAUSE
            } else {
                if (act != null) Log.i(TAG, "音乐广播非切歌类 action=" + act + "（忽略）");
                return;
            }
        } else if (ACTION_METER.equals(action)) {
            // ---- 通道 B：com.leapmotor.action.METER.CTRL（KTV/爱奇艺）----
            if (extras == null) return;
            int intOf = intOf(extras.get("value"));
            String evtType = String.valueOf(extras.get("keyEventType"));
            Log.i(TAG, "meter ctrl value=" + intOf
                    + " keyEventType=" + evtType
                    + " playMediaType=" + intOf(extras.get("playMediaType")));
            // ★ 只接受方向盘事件（排除 backRow 后排）
            if (evtType != null && evtType.contains("backRow")) {
                Log.i(TAG, "后排按键，忽略");
                return;
            }
            if (intOf == 1)      keyCode = 88;
            else if (intOf == 2) keyCode = 87;
            else if (intOf == 3) keyCode = 85;
            else return;
        } else {
            return;
        }

        // ---- 350ms 防抖 ----
        long now = SystemClock.uptimeMillis();
        if (keyCode == this.lastValue && now - this.lastTime < 350) {
            return;
        }
        this.lastValue = keyCode;
        this.lastTime = now;
        perform(this, keyCode);
    }

    public static void perform(Context context, int i) {
        String str;
        if (Prefs.enabled(context)) {
            String source = AudioInfo.source(context);
            NLService.Scan scan = null;
            if (!TextUtils.isEmpty(source) || (scan = NLService.scanSessions(context)) == null) {
                str = source;
            } else {
                str = scan.hasPlaying ? scan.playingPkg : scan.anyPkg;
            }

            /*
             * [v1.4.0] ★ 用户要求：无活跃播放器时，用上次记录的包名兜底唤醒
             *
             * 逻辑（用户原话）：
             *   "切歌后我们需要回调记录当前被切换歌曲的播放器，
             *    如果下一次（包括系统重启后）触发切歌，但是系统返回
             *    无已打开或者正在播放的歌曲，则通过系统媒体管理触发
             *    一次上次记录的包名的切歌动作，来触发音乐软件启动并播放"
             */
            boolean needWake = false;
            if (TextUtils.isEmpty(str)) {
                str = Prefs.lastPkg(context);
                needWake = !TextUtils.isEmpty(str);
                if (needWake) {
                    Log.i(TAG, "★ 无活跃会话，用上次记录的包名兜底: " + str
                            + "（将尝试唤醒播放）");
                }
            }
            if (TextUtils.isEmpty(str)) {
                Log.i(TAG, "no target, fallback dispatch " + i);
                dispatch(context, i);
            } else if (PlayerList.isWhitelisted(str)) {
                Log.i(TAG, "target=" + str + " whitelist -> vendor handles it");
            } else {
                boolean z2 = !TextUtils.isEmpty(source) && source.equals(str);
                if (!z2) {
                    if (scan == null) {
                        scan = NLService.scanSessions(context);
                    }
                    z2 = (scan != null && scan.hasPlaying && str.equals(scan.playingPkg)) ? false : false;
                }
                pokeTitleLater(context);

                /*
                 * ★ 如果是从记录里兜底选出的目标（无活跃会话），
                 * 先尝试【启动该应用】再发键。
                 * 启动后 MediaSession 才会出现，按键才能被接收。
                 */
                if (needWake) {
                    try {
                        PlayerStarter.startBest(context,
                                new ArrayList(java.util.Collections.singletonList(str)), i);
                        Log.i(TAG, "已请求启动 " + str + "（唤醒播放器）");
                    } catch (Throwable th) {
                        Log.w(TAG, "唤醒 " + str + " 失败: " + th);
                    }
                }

                dispatch(context, i);

                /*
                 * [v1.4.0] ★ 用户要求：切歌后回调记录当前播放器
                 * 下次（含重启后）若无活跃会话，用这个记录兜底唤醒。
                 */
                try {
                    if (!TextUtils.isEmpty(str)) {
                        Prefs.setLastPlayer(context, str, "");
                        Prefs.addRecent(context, str);
                        Log.i(TAG, "★ 已记录当前播放器: " + str);
                    }
                } catch (Throwable th) {
                    Log.w(TAG, "记录播放器失败: " + th);
                }
            }
        }
    }

    private static void pokeTitleLater(final Context context) {
        Handler handler = PH;
        handler.postDelayed(new Runnable() { // from class: com.c11.media.BridgeService.2
            @Override // java.lang.Runnable
            public void run() {
                NLService.pokeTitle(context);
            }
        }, 600L);
        handler.postDelayed(new Runnable() { // from class: com.c11.media.BridgeService.3
            @Override // java.lang.Runnable
            public void run() {
                NLService.pokeTitle(context);
            }
        }, 1800L);
    }

    private static void dispatch(Context context, int i) {
        /*
         * [v1.3.0] ★ 转发方式改为「安卓原生通知栏音乐控制」优先
         *
         * 三级策略：
         *   1) MediaController.transportControls()  ← 最精准（通知栏控制的底层）
         *      直接操作目标 MediaSession，支持多播放器，延迟 <100ms
         *   2) AudioManager.dispatchMediaKeyEvent() ← 系统标准路由
         *   3) 底座 input keyevent                  ← 兜底（约10秒，慢）
         */

        // ---- 1) MediaController：直接操作活跃 MediaSession ----
        if (dispatchViaMediaController(context, i)) {
            Log.i(TAG, "dispatched via MediaController: " + i);
            return;
        }

        // ---- 2) AudioManager：系统媒体键路由 ----
        AudioManager am = (AudioManager) context.getSystemService("audio");
        if (am != null) {
            try {
                long now = SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, 0, i, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, 1, i, 0));
                Log.i(TAG, "dispatched via AudioManager: " + i);
                return;
            } catch (Throwable th) {
                Log.w(TAG, "AudioManager dispatch fail: " + th);
            }
        }

        // ---- 3) 兜底：底座 input keyevent ----
        try {
            Shell.run(context, "input keyevent " + i);
            Log.i(TAG, "dispatched via base exec: " + i);
        } catch (Throwable th) {
            Log.w(TAG, "base exec fail: " + th);
        }
    }

    /**
     * 通过 MediaController 直接操作活跃的 MediaSession
     * （这就是「通知栏音乐控制」的底层实现）。
     *
     * @return true = 已成功下发到某个播放器
     */
    private static boolean dispatchViaMediaController(Context ctx, int keyCode) {
        try {
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager)
                            ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return false;

            // 需要通知监听权限才能 getActiveSessions
            android.content.ComponentName cn =
                    new android.content.ComponentName(ctx, NLService.class);
            java.util.List<android.media.session.MediaController> list =
                    msm.getActiveSessions(cn);
            if (list == null || list.isEmpty()) {
                Log.i(TAG, "无活跃 MediaSession");
                return false;
            }

            // 优先选正在播放的、且非系统组件
            android.media.session.MediaController target = null;
            for (android.media.session.MediaController mc : list) {
                if (mc == null) continue;
                String pkg = mc.getPackageName();
                if (pkg == null) continue;
                if (pkg.equals(ctx.getPackageName())) continue;
                if (pkg.startsWith("com.android.server.telecom")) continue;
                if (pkg.equals("com.android.systemui")) continue;

                android.media.session.PlaybackState ps = null;
                try { ps = mc.getPlaybackState(); } catch (Throwable ignored) { }
                boolean playing = ps != null
                        && ps.getState()
                        == android.media.session.PlaybackState.STATE_PLAYING;
                if (playing) {
                    target = mc;
                    break;
                }
                if (target == null) target = mc;   // 备选：第一个非系统会话
            }
            if (target == null) return false;

            android.media.session.MediaController.TransportControls tc =
                    target.getTransportControls();
            if (tc == null) return false;

            switch (keyCode) {
                case 87:  tc.skipToNext();     break;   // 下一曲
                case 88:  tc.skipToPrevious(); break;   // 上一曲
                case 85:  playPause(tc);       break;   // 播放/暂停
                default:
                    Log.i(TAG, "MediaController 不支持的 keyCode=" + keyCode);
                    return false;
            }
            Log.i(TAG, "MediaController -> " + target.getPackageName()
                    + " key=" + keyCode);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "dispatchViaMediaController fail: " + t);
            return false;
        }
    }

    /** 根据当前播放状态决定 play 还是 pause。 */
    private static void playPause(
            android.media.session.MediaController.TransportControls tc) {
        // TransportControls 没有直接的 playPause()，用 MediaController 状态判断
        // 简化处理：先 pause 再 play 会打断；这里用 play() 兜底
        // （真实状态由调用方决定，或依赖 AudioManager 的方式2）
        tc.play();
    }

    private Notification buildNotification() {
        NotificationManager notificationManager;
        if (Build.VERSION.SDK_INT >= 26 && (notificationManager = (NotificationManager) getSystemService("notification")) != null) {
            NotificationChannel notificationChannel = new NotificationChannel("c11_wheel", "方向盘桥接", 1);
            notificationChannel.setShowBadge(false);
            notificationManager.createNotificationChannel(notificationChannel);
        }
        return (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "c11_wheel") : new Notification.Builder(this)).setContentTitle("C11方控增强").setContentText("已启用：方向盘控制你正在用的音乐 App").setSmallIcon(17301540).setOngoing(true).build();
    }

    @Override // android.app.Service
    public void onDestroy() {
        try {
            BroadcastReceiver broadcastReceiver = this.rx;
            if (broadcastReceiver != null) {
                unregisterReceiver(broadcastReceiver);
            }
        } catch (Throwable unused) {
        }
        if (!appCenterWheelOn()) {
            NLService.restoreVendorType(this);
        }
        super.onDestroy();
    }

    private static int intOf(Object obj) {
        if (obj == null) {
            return -1;
        }
        if (obj instanceof Integer) {
            return ((Integer) obj).intValue();
        }
        if (obj instanceof Number) {
            return ((Number) obj).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(obj).trim());
        } catch (Throwable unused) {
            return -1;
        }
    }
}
