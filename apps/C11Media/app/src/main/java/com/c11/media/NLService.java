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

    /**
     * [v0.2.0 修复] 扫描活跃的媒体会话。
     *
     * <p>★ 原 jadx 反编译失败（抛 UnsupportedOperationException），
     * 本实现从 smali 逐行还原
     * （_SECRET_C11_PRIVATE/fangkong_ref/decomp/.../NLService.smali L693-969）。</p>
     *
     * <h3>逻辑</h3>
     * <ol>
     *   <li>1 秒内复用缓存（scanCache / scanAt）</li>
     *   <li>MediaSessionManager.getActiveSessions(自己的 ComponentName)</li>
     *   <li>遍历会话，跳过：自己 / telecom / systemui</li>
     *   <li>记录第一个有效包名 → anyPkg</li>
     *   <li>若 PlaybackState.state == STATE_PLAYING(3) 且白名单 → playingPkg + title</li>
     *   <li>汇总 hasAny / hasPlaying</li>
     * </ol>
     */
    public static Scan scanSessions(Context r10) {
        long now = System.currentTimeMillis();

        // 1. 缓存：1 秒内复用
        Scan cached = scanCache;
        if (cached != null && (now - scanAt) < 1000L) {
            return cached;
        }

        Scan scan = new Scan();

        try {
            // 2. 取 MediaSessionManager
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager)
                            r10.getSystemService(Context.MEDIA_SESSION_SERVICE);

            if (msm != null) {
                // 3. 拿活跃会话（需要通知监听权限，我们已授权）
                android.content.ComponentName self =
                        new android.content.ComponentName(r10, NLService.class);
                java.util.List<android.media.session.MediaController> sessions =
                        msm.getActiveSessions(self);

                if (sessions != null) {
                    for (android.media.session.MediaController ctrl : sessions) {
                        if (ctrl == null) continue;

                        String pkg = ctrl.getPackageName();
                        if (pkg == null) continue;

                        // 跳过自己
                        if (pkg.equals(r10.getPackageName())) continue;
                        // 跳过 telecom
                        if (pkg.startsWith("com.android.server.telecom")) continue;
                        // 跳过 systemui
                        if (pkg.equals("com.android.systemui")) continue;

                        // 4. 记录第一个有效包名
                        if (scan.anyPkg == null) {
                            scan.anyPkg = pkg;
                        }

                        // 5. 检查是否正在播放
                        android.media.session.PlaybackState ps = null;
                        try {
                            ps = ctrl.getPlaybackState();
                        } catch (Throwable ignored) { }

                        boolean playing = (ps != null)
                                && (ps.getState() == android.media.session.PlaybackState.STATE_PLAYING);

                        if (playing) {
                            // 白名单检查：若已有 playingPkg 且新包不在白名单，跳过
                            if (scan.playingPkg != null
                                    && !PlayerList.isWhitelisted(scan.playingPkg)) {
                                continue;
                            }
                            scan.playingPkg = pkg;
                            try {
                                scan.playingTitle = titleOf(ctrl);
                            } catch (Throwable ignored) { }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("C11WHEEL", "scan fail: " + t);
        }

        // 6. 汇总
        scan.hasPlaying = (scan.playingPkg != null);
        scan.hasAny = (scan.anyPkg != null);

        // 7. 写缓存
        scanCache = scan;
        scanAt = now;

        return scan;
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
