package com.c11.media;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import com.c11.media.AudioInfo;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public class NLService extends NotificationListenerService {
    static final int DEAD_TYPE = 65535;
    private static final String KEY_FG = "display_0_resume";
    private static final String KEY_MV = "C11_MV_STATE";
    private static final String KEY_TYPE = "LAST_PLAY_MEDIA_TYPE";
    static final int LEGACY_DEAD_TYPE = 28;
    private static final String TAG = "C11WHEEL";
    private static volatile NLService inst;
    private static long scanAt;
    private static Scan scanCache;
    private MediaController curMc;
    private static final String[] FULLSCREEN_PKGS = {"com.leapmotor.cameraaround", "com.rightware.kanzi.c11autoparking", "com.leapmotor.iqiyi.activity.PlayUi", "com.leapmotor.ucarhu", "com.thunder.carplay"};
    public static volatile boolean hasActivePlaying = false;
    public static volatile boolean hasAnySession = false;
    public static volatile String activePkg = null;
    public static volatile String activeTitle = "";
    public static volatile String anySessionPkg = null;
    private static volatile String lastTarget = "";
    private String curMcPkg = "";
    private final MediaController.Callback mcCb = new MediaController.Callback() { // from class: com.c11.media.NLService.1
        @Override // android.media.session.MediaController.Callback
        public void onMetadataChanged(MediaMetadata mediaMetadata) {
            try {
                if (TextUtils.isEmpty(NLService.this.curMcPkg)) {
                    return;
                }
                String valueOf = mediaMetadata == null ? "" : String.valueOf(mediaMetadata.getText("android.media.metadata.TITLE"));
                if (!TextUtils.isEmpty(valueOf)) {
                    NLService nLService = NLService.this;
                    Prefs.setTitle(nLService, nLService.curMcPkg, valueOf);
                }
                NLService.this.scheduleUpdate();
            } catch (Throwable unused) {
            }
        }

        @Override // android.media.session.MediaController.Callback
        public void onPlaybackStateChanged(PlaybackState playbackState) {
            try {
                NLService.this.scheduleUpdate();
            } catch (Throwable unused) {
            }
        }
    };
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable hideTask = new Runnable() { // from class: com.c11.media.NLService.2
        @Override // java.lang.Runnable
        public void run() {
            MediaOverlay.hide();
        }
    };
    private final Runnable tick = new Runnable() { // from class: com.c11.media.NLService.3
        @Override // java.lang.Runnable
        public void run() {
            NLService.this.update();
            NLService.this.h.postDelayed(this, 3000L);
        }
    };
    private final Runnable updateOnce = new Runnable() { // from class: com.c11.media.NLService.4
        @Override // java.lang.Runnable
        public void run() {
            NLService.this.update();
        }
    };

    /* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
    public static final class Scan {
        public String anyPkg;
        public boolean hasAny;
        public boolean hasPlaying;
        public String playingPkg;
        public String playingTitle;
    }

    /* JADX WARN: Removed duplicated region for block: B:15:0x003b A[Catch: all -> 0x0097, TRY_LEAVE, TryCatch #2 {all -> 0x0097, blocks: (B:8:0x001a, B:10:0x0024, B:12:0x0031, B:13:0x0035, B:15:0x003b, B:21:0x004b, B:24:0x0056, B:27:0x005f, B:30:0x0068, B:32:0x006c, B:37:0x0076, B:42:0x0082, B:44:0x0086, B:46:0x008e), top: B:65:0x001a }] */
    /*
        Code decompiled incorrectly, please refer to instructions dump.
        To view partially-correct add '--show-bad-code' argument
    */
    public static com.c11.media.NLService.Scan scanSessions(android.content.Context r10) {
        /*
            long r0 = java.lang.System.currentTimeMillis()
            com.c11.media.NLService$Scan r2 = com.c11.media.NLService.scanCache
            if (r2 == 0) goto L13
            long r3 = com.c11.media.NLService.scanAt
            long r3 = r0 - r3
            r5 = 1000(0x3e8, double:4.94E-321)
            int r3 = (r3 > r5 ? 1 : (r3 == r5 ? 0 : -1))
            if (r3 >= 0) goto L13
            return r2
        L13:
            com.c11.media.NLService$Scan r2 = new com.c11.media.NLService$Scan
            r2.<init>()
            r3 = 1
            r4 = 0
            java.lang.String r5 = "media_session"
            java.lang.Object r5 = r10.getSystemService(r5)     // Catch: java.lang.Throwable -> L97
            android.media.session.MediaSessionManager r5 = (android.media.session.MediaSessionManager) r5     // Catch: java.lang.Throwable -> L97
            if (r5 == 0) goto Lb0
            android.content.ComponentName r6 = new android.content.ComponentName     // Catch: java.lang.Throwable -> L97
            java.lang.Class<com.c11.media.NLService> r7 = com.c11.media.NLService.class
            r6.<init>(r10, r7)     // Catch: java.lang.Throwable -> L97
            java.util.List r5 = r5.getActiveSessions(r6)     // Catch: java.lang.Throwable -> L97
            if (r5 == 0) goto Lb0
            java.util.Iterator r5 = r5.iterator()     // Catch: java.lang.Throwable -> L97
        L35:
            boolean r6 = r5.hasNext()     // Catch: java.lang.Throwable -> L97
            if (r6 == 0) goto Lb0
            java.lang.Object r6 = r5.next()     // Catch: java.lang.Throwable -> L97
            android.media.session.MediaController r6 = (android.media.session.MediaController) r6     // Catch: java.lang.Throwable -> L97
            if (r6 != 0) goto L44
            goto L35
        L44:
            java.lang.String r7 = r6.getPackageName()     // Catch: java.lang.Throwable -> L35
            if (r7 != 0) goto L4b
            goto L35
        L4b:
            java.lang.String r8 = r10.getPackageName()     // Catch: java.lang.Throwable -> L97
            boolean r8 = r7.equals(r8)     // Catch: java.lang.Throwable -> L97
            if (r8 == 0) goto L56
            goto L35
        L56:
            java.lang.String r8 = "com.android.server.telecom"
            boolean r8 = r7.startsWith(r8)     // Catch: java.lang.Throwable -> L97
            if (r8 == 0) goto L5f
            goto L35
        L5f:
            java.lang.String r8 = "com.android.systemui"
            boolean r8 = r7.equals(r8)     // Catch: java.lang.Throwable -> L97
            if (r8 == 0) goto L68
            goto L35
        L68:
            java.lang.String r8 = r2.anyPkg     // Catch: java.lang.Throwable -> L97
            if (r8 != 0) goto L6e
            r2.anyPkg = r7     // Catch: java.lang.Throwable -> L97
        L6e:
            android.media.session.PlaybackState r8 = r6.getPlaybackState()     // Catch: java.lang.Throwable -> L73
            goto L74
        L73:
            r8 = 0
        L74:
            if (r8 == 0) goto L7f
            int r8 = r8.getState()     // Catch: java.lang.Throwable -> L97
            r9 = 3
            if (r8 != r9) goto L7f
            r8 = r3
            goto L80
        L7f:
            r8 = r4
        L80:
            if (r8 == 0) goto L35
            java.lang.String r8 = r2.playingPkg     // Catch: java.lang.Throwable -> L97
            if (r8 == 0) goto L8e
            java.lang.String r8 = r2.playingPkg     // Catch: java.lang.Throwable -> L97
            boolean r8 = com.c11.media.PlayerList.isWhitelisted(r8)     // Catch: java.lang.Throwable -> L97
            if (r8 == 0) goto L35
        L8e:
            r2.playingPkg = r7     // Catch: java.lang.Throwable -> L97
            java.lang.String r6 = titleOf(r6)     // Catch: java.lang.Throwable -> L97
            r2.playingTitle = r6     // Catch: java.lang.Throwable -> L97
            goto L35
        L97:
            r10 = move-exception
            java.lang.StringBuilder r5 = new java.lang.StringBuilder
            r5.<init>()
            java.lang.String r6 = "scan fail: "
            java.lang.StringBuilder r5 = r5.append(r6)
            java.lang.StringBuilder r10 = r5.append(r10)
            java.lang.String r10 = r10.toString()
            java.lang.String r5 = "C11WHEEL"
            android.util.Log.w(r5, r10)
        Lb0:
            java.lang.String r10 = r2.playingPkg
            if (r10 == 0) goto Lb6
            r10 = r3
            goto Lb7
        Lb6:
            r10 = r4
        Lb7:
            r2.hasPlaying = r10
            java.lang.String r10 = r2.anyPkg
            if (r10 == 0) goto Lbe
            goto Lbf
        Lbe:
            r3 = r4
        Lbf:
            r2.hasAny = r3
            com.c11.media.NLService.scanCache = r2
            com.c11.media.NLService.scanAt = r0
            return r2
        */
        throw new UnsupportedOperationException("Method not decompiled: com.c11.media.NLService.scanSessions(android.content.Context):com.c11.media.NLService$Scan");
    }

    @Override // android.service.notification.NotificationListenerService
    public void onListenerConnected() {
        inst = this;
        Log.i(TAG, "NL connected");
        this.h.removeCallbacks(this.tick);
        this.h.post(this.tick);
    }

    @Override // android.service.notification.NotificationListenerService, android.app.Service
    public void onDestroy() {
        try {
            MediaController mediaController = this.curMc;
            if (mediaController != null) {
                mediaController.unregisterCallback(this.mcCb);
            }
        } catch (Throwable unused) {
        }
        if (inst == this) {
            inst = null;
        }
        this.h.removeCallbacks(this.tick);
        this.h.removeCallbacks(this.hideTask);
        if (!BridgeService.appCenterWheelOn(this)) {
            restoreVendorType(this);
        }
        super.onDestroy();
    }

    @Override // android.service.notification.NotificationListenerService
    public void onNotificationPosted(StatusBarNotification statusBarNotification) {
        if (statusBarNotification == null) {
            return;
        }
        try {
            String packageName = statusBarNotification.getPackageName();
            String str = lastTarget;
            if (!TextUtils.isEmpty(str) && str.equals(packageName)) {
                String titleFromNotification = titleFromNotification(statusBarNotification.getNotification());
                if (TextUtils.isEmpty(titleFromNotification)) {
                    return;
                }
                Prefs.setNotifTitle(this, packageName, titleFromNotification);
                Log.i(TAG, "notif title " + packageName + " -> " + titleFromNotification);
                scheduleUpdate();
            }
        } catch (Throwable unused) {
        }
    }

    public static void pokeTitle(Context context) {
        NLService nLService = inst;
        if (nLService == null) {
            return;
        }
        String str = lastTarget;
        if (TextUtils.isEmpty(str)) {
            return;
        }
        try {
            nLService.update();
        } catch (Throwable unused) {
        }
        try {
            StatusBarNotification[] activeNotifications = nLService.getActiveNotifications();
            if (activeNotifications == null) {
                return;
            }
            for (StatusBarNotification statusBarNotification : activeNotifications) {
                if (statusBarNotification != null && str.equals(statusBarNotification.getPackageName())) {
                    String titleFromNotification = nLService.titleFromNotification(statusBarNotification.getNotification());
                    if (!TextUtils.isEmpty(titleFromNotification)) {
                        Prefs.setNotifTitle(nLService, str, titleFromNotification);
                        nLService.scheduleUpdate();
                        return;
                    }
                }
            }
        } catch (Throwable unused2) {
        }
    }

    private String titleFromNotification(Notification notification) {
        if (notification != null) {
            try {
                if (notification.extras == null) {
                    return "";
                }
                CharSequence charSequence = notification.extras.getCharSequence("android.title");
                if (TextUtils.isEmpty(charSequence)) {
                    charSequence = notification.extras.getCharSequence("android.text");
                }
                return charSequence == null ? "" : charSequence.toString().trim();
            } catch (Throwable unused) {
                return "";
            }
        }
        return "";
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void scheduleUpdate() {
        this.h.removeCallbacks(this.updateOnce);
        this.h.postDelayed(this.updateOnce, 150L);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void update() {
        try {
            if (BridgeService.appCenterWheelOn(this)) {
                hideLater(0L);
                return;
            }
            AudioInfo.Info current = AudioInfo.current(this);
            String str = current == null ? null : current.playerPkg;
            Scan scanSessions = scanSessions(this);
            hasActivePlaying = scanSessions.hasPlaying;
            activePkg = scanSessions.playingPkg;
            hasAnySession = scanSessions.hasAny;
            anySessionPkg = scanSessions.anyPkg;
            String str2 = TextUtils.isEmpty(str) ? scanSessions.hasPlaying ? scanSessions.playingPkg : scanSessions.anyPkg : str;
            if (TextUtils.isEmpty(str2)) {
                str2 = Prefs.lastPkg(this);
            }
            if (TextUtils.isEmpty(str2)) {
                restoreVendorType(this);
                hideLater(500L);
                return;
            }
            MediaController findSession = findSession(str2);
            MediaController mediaController = this.curMc;
            if (findSession != mediaController) {
                if (mediaController != null) {
                    try {
                        mediaController.unregisterCallback(this.mcCb);
                    } catch (Throwable unused) {
                    }
                }
                this.curMc = findSession;
                this.curMcPkg = str2;
                if (findSession != null) {
                    try {
                        findSession.registerCallback(this.mcCb);
                    } catch (Throwable unused2) {
                    }
                }
            }
            PlaybackState playbackState = findSession != null ? findSession.getPlaybackState() : null;
            boolean z = playbackState != null && playbackState.getState() == 3;
            String titleOf = findSession == null ? "" : titleOf(findSession);
            if (!TextUtils.isEmpty(titleOf)) {
                Prefs.setTitle(this, str2, titleOf);
            } else {
                titleOf = Prefs.notifTitle(this, str2);
                if (TextUtils.isEmpty(titleOf)) {
                    titleOf = Prefs.title(this, str2);
                }
            }
            if (PlayerList.isWhitelisted(str2)) {
                setVendorType(PlayerList.vendorType(str2));
                Prefs.setLastPlayer(this, str2, titleOf);
                hasActivePlaying = findSession != null;
                activePkg = str2;
                activeTitle = titleOf;
                hideLater(0L);
                Log.i(TAG, "target=" + str2 + " whitelist, stay out");
                return;
            }
            lastTarget = str2;
            setVendorType(DEAD_TYPE);
            String foreground = foreground();
            boolean z2 = !TextUtils.isEmpty(foreground) && foreground.contains(str2);
            if (((!TextUtils.isEmpty(str) && str.equals(str2)) || (scanSessions.hasPlaying && str2.equals(scanSessions.playingPkg))) || (z2 && !Prefs.wokeRecently(this, str2, 60000L))) {
                Prefs.addRecent(this, str2);
                Prefs.setLastPlayer(this, str2, titleOf);
            }
            hasActivePlaying = findSession != null;
            activePkg = str2;
            activeTitle = titleOf;
            boolean z3 = !TextUtils.isEmpty(str) && str.equals(str2);
            boolean r8 = false;   // [v0.1.0 修复] jadx 丢失声明
            if ((z || z3) && !isFullscreen(foreground()) && !TextUtils.isEmpty(titleOf)) {
                r8 = true;
            }
            if (r8) {
                this.h.removeCallbacks(this.hideTask);
                MediaOverlay.update(this, str2, titleOf, true, true);
            } else {
                hideLater(0L);
            }
            StringBuilder append = new StringBuilder().append("target=").append(str2).append(" show=");
            if (!r8) {
                titleOf = "-";
            }
            Log.i(TAG, append.append(titleOf).append(" live=").append(str).append(" playing=").append(z).toString());
        } catch (Throwable th) {
            Log.w(TAG, "update fail: " + th);
        }
    }

    private MediaController findSession(String str) {
        if (TextUtils.isEmpty(str)) {
            return null;
        }
        try {
            MediaSessionManager mediaSessionManager = (MediaSessionManager) getSystemService("media_session");
            if (mediaSessionManager == null) {
                return null;
            }
            MediaController mediaController = null;
            for (MediaController mediaController2 : mediaSessionManager.getActiveSessions(new ComponentName(this, NLService.class))) {
                if (str.equals(mediaController2.getPackageName())) {
                    PlaybackState playbackState = mediaController2.getPlaybackState();
                    if (playbackState != null && playbackState.getState() == 3) {
                        return mediaController2;
                    }
                    if (mediaController == null) {
                        mediaController = mediaController2;
                    }
                }
            }
            return mediaController;
        } catch (Throwable unused) {
            return null;
        }
    }

    private void hideLater(long j) {
        this.h.removeCallbacks(this.hideTask);
        if (j <= 0) {
            this.h.post(this.hideTask);
        } else {
            this.h.postDelayed(this.hideTask, j);
        }
    }

    private String foreground() {
        try {
            String string = Settings.Global.getString(getContentResolver(), KEY_FG);
            return string == null ? "" : string;
        } catch (Throwable unused) {
            return "";
        }
    }

    private int mvState() {
        try {
            return Settings.Global.getInt(getContentResolver(), KEY_MV, 0);
        } catch (Throwable unused) {
            return 0;
        }
    }

    private int parkingVideo() {
        try {
            return Settings.Global.getInt(getContentResolver(), "parking_video_state", 0);
        } catch (Throwable unused) {
            return 0;
        }
    }

    private boolean isFullscreen(String str) {
        if (mvState() == 1 || parkingVideo() == 1) {
            return true;
        }
        if (TextUtils.isEmpty(str)) {
            return false;
        }
        for (String str2 : FULLSCREEN_PKGS) {
            if (str.contains(str2)) {
                return true;
            }
        }
        return false;
    }

    private void setVendorType(int i) {
        try {
            int i2 = Settings.Global.getInt(getContentResolver(), KEY_TYPE, -1);
            if (i2 == i) {
                return;
            }
            if (i2 != DEAD_TYPE) {
                Prefs.backupVendorType(this, i2);
            }
            Settings.Global.putInt(getContentResolver(), KEY_TYPE, i);
            Log.i(TAG, "media type " + i2 + " -> " + i);
        } catch (Throwable unused) {
        }
    }

    public static void restoreVendorType(Context context) {
        if (context == null) {
            return;
        }
        try {
            int i = Settings.Global.getInt(context.getContentResolver(), KEY_TYPE, -1);
            if (i == DEAD_TYPE || i == LEGACY_DEAD_TYPE) {
                int vendorTypeBackup = Prefs.vendorTypeBackup(context);
                vendorTypeBackup = (vendorTypeBackup == DEAD_TYPE || vendorTypeBackup == LEGACY_DEAD_TYPE || vendorTypeBackup < 0) ? 12 : 12;
                Settings.Global.putInt(context.getContentResolver(), KEY_TYPE, vendorTypeBackup);
                Log.i(TAG, "restore media type " + i + " -> " + vendorTypeBackup);
            }
        } catch (Throwable unused) {
        }
    }

    private static String titleOf(MediaController mediaController) {
        CharSequence text;
        try {
            MediaMetadata metadata = mediaController.getMetadata();
            if (metadata != null && (text = metadata.getText("android.media.metadata.TITLE")) != null) {
                return text.toString();
            }
            return "";
        } catch (Throwable unused) {
            return "";
        }
    }
}
