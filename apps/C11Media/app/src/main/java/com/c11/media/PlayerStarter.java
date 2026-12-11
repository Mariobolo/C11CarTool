package com.c11.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import java.util.List;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public final class PlayerStarter {
    private static final String ACTION_BROWSE = "android.media.browse.MediaBrowserService";
    private static final long CONNECT_TIMEOUT_MS = 1200;
    private static final long SKIP_DELAY_MS = 1200;
    private static final String TAG = "C11WHEEL";
    private static final long VERIFY_MS = 6500;
    private static final long[] BOOTSTRAP_DELAYS = {0, 1200, 2600};
    private static final Handler H = new Handler(Looper.getMainLooper());

    private PlayerStarter() {
    }

    public static void startBest(Context context, List<String> list, int i) {
        if (list == null || list.isEmpty()) {
            return;
        }
        tryCandidate(context, list, 0, i);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void tryCandidate(final Context context, final List<String> list, final int i, final int i2) {
        if (i >= list.size()) {
            Log.i(TAG, "all candidates failed");
            return;
        }
        final String str = list.get(i);
        Log.i(TAG, "tryCandidate[" + i + "] " + str);
        start(context, str, i2);
        Handler handler = H;
        handler.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.1
            @Override // java.lang.Runnable
            public void run() {
                if (NLService.hasActivePlaying || PlayerStarter.isMusicActive(context)) {
                    return;
                }
                Log.i(PlayerStarter.TAG, "retry start once: " + str);
                PlayerStarter.start(context, str, i2);
            }
        }, 2600L);
        handler.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.2
            @Override // java.lang.Runnable
            public void run() {
                if (NLService.hasActivePlaying || PlayerStarter.isMusicActive(context)) {
                    Log.i(PlayerStarter.TAG, "candidate " + str + " is playing now");
                    return;
                }
                Log.i(PlayerStarter.TAG, "candidate " + str + " silent, try next");
                PlayerStarter.tryCandidate(context, list, i + 1, i2);
            }
        }, VERIFY_MS);
    }

    public static void start(final Context context, final String str, final int i) {
        if (str == null || str.isEmpty()) {
            return;
        }
        Prefs.markWoke(context, str);
        ComponentName findBrowserService = findBrowserService(context, str);
        if (findBrowserService == null) {
            Log.i(TAG, "start: " + str + " 没有 MediaBrowserService");
            bootstrap(context, str, i);
            return;
        }
        final boolean[] zArr = {false};
        final MediaBrowser[] mediaBrowserArr = new MediaBrowser[1];
        try {
            MediaBrowser mediaBrowser = new MediaBrowser(context, findBrowserService, new MediaBrowser.ConnectionCallback() { // from class: com.c11.media.PlayerStarter.3
                @Override // android.media.browse.MediaBrowser.ConnectionCallback
                public void onConnected() {
                    boolean[] zArr2 = zArr;
                    if (zArr2[0]) {
                        PlayerStarter.disconnect(mediaBrowserArr[0]);
                        return;
                    }
                    zArr2[0] = true;
                    try {
                        MediaBrowser mediaBrowser2 = mediaBrowserArr[0];
                        MediaSession.Token sessionToken = mediaBrowser2 == null ? null : mediaBrowser2.getSessionToken();
                        if (sessionToken == null) {
                            Log.i(PlayerStarter.TAG, "browser connected but token=null -> bootstrap");
                            PlayerStarter.disconnect(mediaBrowserArr[0]);
                            PlayerStarter.bootstrap(context, str, i);
                            return;
                        }
                        final MediaController.TransportControls transportControls = new MediaController(context, sessionToken).getTransportControls();
                        transportControls.play();
                        Log.i(PlayerStarter.TAG, "browser play ok: " + str);
                        PlayerStarter.H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.3.1
                            @Override // java.lang.Runnable
                            public void run() {
                                if (PlayerStarter.isMusicActive(context)) {
                                    return;
                                }
                                Log.i(PlayerStarter.TAG, "browser play silent -> launch ui: " + str);
                                PlayerStarter.launch(context, str);
                            }
                        }, 2600L);
                        int i2 = i;
                        if (i2 == 87 || i2 == 88) {
                            PlayerStarter.H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.3.2
                                @Override // java.lang.Runnable
                                public void run() {
                                    try {
                                        if (i == 87) {
                                            transportControls.skipToNext();
                                        } else {
                                            transportControls.skipToPrevious();
                                        }
                                        Log.i(PlayerStarter.TAG, "browser skip ok: " + str);
                                    } catch (Throwable th) {
                                        Log.w(PlayerStarter.TAG, "skip fail: " + th);
                                    }
                                }
                            }, 1200L);
                        }
                        PlayerStarter.H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.3.3
                            @Override // java.lang.Runnable
                            public void run() {
                                PlayerStarter.disconnect(mediaBrowserArr[0]);
                            }
                        }, 2200L);
                    } catch (Throwable th) {
                        Log.w(PlayerStarter.TAG, "browser control fail: " + th);
                        PlayerStarter.disconnect(mediaBrowserArr[0]);
                        PlayerStarter.bootstrap(context, str, i);
                    }
                }

                @Override // android.media.browse.MediaBrowser.ConnectionCallback
                public void onConnectionFailed() {
                    boolean[] zArr2 = zArr;
                    if (zArr2[0]) {
                        return;
                    }
                    zArr2[0] = true;
                    Log.i(PlayerStarter.TAG, "browser connect failed: " + str + " -> bootstrap");
                    PlayerStarter.bootstrap(context, str, i);
                }

                @Override // android.media.browse.MediaBrowser.ConnectionCallback
                public void onConnectionSuspended() {
                    Log.i(PlayerStarter.TAG, "browser suspended: " + str);
                }
            }, null);
            mediaBrowserArr[0] = mediaBrowser;
            mediaBrowser.connect();
            H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.4
                @Override // java.lang.Runnable
                public void run() {
                    boolean[] zArr2 = zArr;
                    if (zArr2[0]) {
                        return;
                    }
                    zArr2[0] = true;
                    Log.i(PlayerStarter.TAG, "browser timeout: " + str + " -> bootstrap");
                    PlayerStarter.disconnect(mediaBrowserArr[0]);
                    PlayerStarter.bootstrap(context, str, i);
                }
            }, 1200L);
        } catch (Throwable th) {
            Log.w(TAG, "browser create fail: " + th);
            bootstrap(context, str, i);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void bootstrap(final Context context, final String str, final int i) {
        for (long j : BOOTSTRAP_DELAYS) {
            H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.5
                @Override // java.lang.Runnable
                public void run() {
                    Log.i(PlayerStarter.TAG, "bootstrap play -> " + str + " ok=" + PlayerStarter.sendMediaButton(context, str, 126));
                }
            }, j);
        }
        if (i == 87 || i == 88) {
            H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.6
                @Override // java.lang.Runnable
                public void run() {
                    PlayerStarter.sendMediaButton(context, str, i);
                }
            }, 3600L);
        }
        if (!hasMediaButtonReceiver(context, str)) {
            launch(context, str);
        } else {
            H.postDelayed(new Runnable() { // from class: com.c11.media.PlayerStarter.7
                @Override // java.lang.Runnable
                public void run() {
                    if (PlayerStarter.isMusicActive(context)) {
                        return;
                    }
                    Log.i(PlayerStarter.TAG, "bootstrap silent -> launch ui: " + str);
                    PlayerStarter.launch(context, str);
                }
            }, 4200L);
        }
    }

    public static boolean sendKeyDirect(Context context, String str, int i) {
        return sendMediaButton(context, str, i);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean sendMediaButton(Context context, String str, int i) {
        ComponentName findMediaButtonReceiver = findMediaButtonReceiver(context, str);
        if (findMediaButtonReceiver == null) {
            return false;
        }
        try {
            int[] iArr = {0, 1};
            for (int i2 = 0; i2 < 2; i2++) {
                int i3 = iArr[i2];
                Intent intent = new Intent("android.intent.action.MEDIA_BUTTON");
                intent.setComponent(findMediaButtonReceiver);
                intent.putExtra("android.intent.extra.KEY_EVENT", new KeyEvent(i3, i));
                intent.addFlags(268435488);
                context.sendBroadcast(intent);
            }
            Log.i(TAG, "media button -> " + findMediaButtonReceiver.flattenToShortString() + " code=" + i);
            return true;
        } catch (Throwable th) {
            Log.w(TAG, "sendMediaButton fail: " + th);
            return false;
        }
    }

    private static ComponentName findMediaButtonReceiver(Context context, String str) {
        List<ResolveInfo> queryBroadcastReceivers = null;   // [v0.1.0 修复] 初始化
        try {
            Intent intent = new Intent("android.intent.action.MEDIA_BUTTON");
            intent.setPackage(str);
            queryBroadcastReceivers = context.getPackageManager().queryBroadcastReceivers(intent, 0);
        } catch (Throwable th) {
            Log.w(TAG, "findMediaButtonReceiver fail: " + th);
        }
        if (queryBroadcastReceivers == null) {
            return null;
        }
        for (ResolveInfo resolveInfo : queryBroadcastReceivers) {
            if (resolveInfo != null && resolveInfo.activityInfo != null && resolveInfo.activityInfo.exported) {
                return new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name);
            }
        }
        return null;
    }

    private static boolean hasMediaButtonReceiver(Context context, String str) {
        return findMediaButtonReceiver(context, str) != null;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean isMusicActive(Context context) {
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService("audio");
            if (audioManager != null) {
                return audioManager.isMusicActive();
            }
            return false;
        } catch (Throwable unused) {
            return false;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void launch(Context context, String str) {
        try {
            Intent launchIntentForPackage = context.getPackageManager().getLaunchIntentForPackage(str);
            if (launchIntentForPackage == null) {
                Log.i(TAG, "launch: " + str + " 没有可启动的界面");
                return;
            }
            launchIntentForPackage.addFlags(268435456);
            context.startActivity(launchIntentForPackage);
            Log.i(TAG, "launched " + str + " (fallback)");
        } catch (Throwable th) {
            Log.w(TAG, "launch fail: " + th);
        }
    }

    private static ComponentName findBrowserService(Context context, String str) {
        List<ResolveInfo> queryIntentServices = null;   // [v0.1.0 修复] 初始化
        try {
            Intent intent = new Intent(ACTION_BROWSE);
            intent.setPackage(str);
            queryIntentServices = context.getPackageManager().queryIntentServices(intent, 0);
        } catch (Throwable th) {
            Log.w(TAG, "findBrowserService fail: " + th);
        }
        if (queryIntentServices == null) {
            return null;
        }
        for (ResolveInfo resolveInfo : queryIntentServices) {
            if (resolveInfo != null && resolveInfo.serviceInfo != null && resolveInfo.serviceInfo.exported) {
                return new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name);
            }
        }
        return null;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void disconnect(MediaBrowser mediaBrowser) {
        if (mediaBrowser != null) {
            try {
                mediaBrowser.disconnect();
            } catch (Throwable unused) {
            }
        }
    }
}
