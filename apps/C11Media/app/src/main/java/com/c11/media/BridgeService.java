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
    public static final String ACTION = "com.leapmotor.action.METER.CTRL";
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
        registerReceiver(broadcastReceiver, new IntentFilter(ACTION));
        Log.i(TAG, "service started, receiver registered");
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
        Bundle extras;
        int i;
        if (intent == null || (extras = intent.getExtras()) == null) {
            return;
        }
        int intOf = intOf(extras.get("value"));
        Log.i(TAG, "wheel value=" + intOf + " type=" + intOf(extras.get("playMediaType")) + " raw=" + extras.keySet());
        long uptimeMillis = SystemClock.uptimeMillis();
        if (intOf != this.lastValue || uptimeMillis - this.lastTime >= 350) {
            this.lastValue = intOf;
            this.lastTime = uptimeMillis;
            if (intOf == 1) {
                i = 88;
            } else if (intOf == 2) {
                i = 87;
            } else if (intOf != 3) {
                return;
            } else {
                i = 85;
            }
            perform(this, i);
        }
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
            if (TextUtils.isEmpty(str)) {
                str = Prefs.lastPkg(context);
            }
            if (TextUtils.isEmpty(str)) {
                Log.i(TAG, "no target, fallback dispatch " + i);
                dispatch(context, i);
            } else if (PlayerList.isWhitelisted(str)) {
                Log.i(TAG, "target=" + str + " whitelist -> vendor handles it");
            } else {
                boolean z = true;
                boolean z2 = !TextUtils.isEmpty(source) && source.equals(str);
                if (!z2) {
                    if (scan == null) {
                        scan = NLService.scanSessions(context);
                    }
                    z2 = (scan != null && scan.hasPlaying && str.equals(scan.playingPkg)) ? false : false;
                }
                pokeTitleLater(context);
                if (PlayerStarter.sendKeyDirect(context, str, i)) {
                    Log.i(TAG, "direct key " + i + " -> " + str);
                    return;
                }
                Log.i(TAG, "no media button receiver: " + str + " code=" + i + " live=" + z2);
                if (z2) {
                    dispatch(context, i);
                } else if (i == 85) {
                    ArrayList arrayList = new ArrayList();
                    arrayList.add(str);
                    for (String str2 : Prefs.recent(context)) {
                        if (!arrayList.contains(str2) && !PlayerList.isWhitelisted(str2)) {
                            arrayList.add(str2);
                        }
                    }
                    PlayerStarter.startBest(context, arrayList, i);
                } else {
                    dispatch(context, i);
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
        AudioManager audioManager = (AudioManager) context.getSystemService("audio");
        if (audioManager == null) {
            return;
        }
        try {
            long uptimeMillis = SystemClock.uptimeMillis();
            audioManager.dispatchMediaKeyEvent(new KeyEvent(uptimeMillis, uptimeMillis, 0, i, 0));
            audioManager.dispatchMediaKeyEvent(new KeyEvent(uptimeMillis, uptimeMillis, 1, i, 0));
            Log.i(TAG, "dispatched " + i);
        } catch (Throwable th) {
            Log.w(TAG, "dispatch fail: " + th);
        }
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
