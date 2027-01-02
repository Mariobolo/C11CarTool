package com.c11.dvr.rec;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.c11.dvr.base.DvrBase;

import java.io.File;
import java.util.List;

/**
 * 独立录像服务 —— 录制链路的唯一入口（[2026-12-16 A]）。
 *
 * <h3>完整链路（全部自己的代码，可控）</h3>
 * <pre>
 *   QCarCam JNI 取帧
 *     → RecordingController（每路 Channel / 单调时钟分段 / 历史重建）
 *     → MediaCodecFrameSink（UYVY→NV12 → H265/H264 → IDR 处切段 → MP4）
 *     → SafeMp4Writer（.tmp → rename，断电保护）
 *     → StorageJanitor（30s 周期清理 / 90% 唤醒门 / bounded trim / 孤儿清扫）
 * </pre>
 *
 * <h3>安全约束（用户明确）</h3>
 * <ul>
 *   <li>★ 只【手动启动】，绝不写 init.rc / 绝不装开机自启（防循环重启）</li>
 *   <li>★ 不写系统分区，只写 app 外部私有目录 recordings/</li>
 *   <li>★ 不改 SELinux</li>
 *   <li>★ 录像不以 ACC 作为停录条件（ignoreAcc 默认 true）</li>
 * </ul>
 *
 * <h3>用法</h3>
 * <pre>
 *   // 启动（从 UI 或 adb shell am start-foreground-service）
 *   am start-foreground-service -n com.c11.dvr/.rec.RecordService -a com.c11.dvr.rec.START
 *       可选 extras: camera=0..3  fps=15|20|25|30  multiCam=true  segmentMs=毫秒(调试)
 *   // 停止
 *   am start-foreground-service -n com.c11.dvr/.rec.RecordService -a com.c11.dvr.rec.STOP
 * </pre>
 */
public final class RecordService extends Service {

    private static final String TAG = "DvrSvc";
    public static final String ACTION_START = "com.c11.dvr.rec.START";
    public static final String ACTION_STOP  = "com.c11.dvr.rec.STOP";
    /** [0.1.0-rc.8 S1] 内部哨兵开关（exported=false；默认 false，不改现有手动录像） */
    public static final String ACTION_SENTRY_START = "com.c11.dvr.rec.SENTRY_START";
    public static final String ACTION_SENTRY_STOP  = "com.c11.dvr.rec.SENTRY_STOP";
    /** [0.1.0-rc.9 S2] 内部运动触发（仅 exported=false 内部调用/测试）：给 SentrySession.onMotion 注入 score=1.0 */
    public static final String ACTION_SENTRY_MOTION = "com.c11.dvr.rec.SENTRY_MOTION";
    /** [0.1.0-rc.16 S3] 内部待机网格注入（仅 exported=false 内部调用/测试）：256B 16×16 luma grid。 */
    public static final String ACTION_SENTRY_STANDBY_GRID = "com.c11.dvr.rec.SENTRY_STANDBY_GRID";
    private static final String SENTRY_PREFS = "c11_dvr_sentry";
    private static final String KEY_AUTO_SENTRY = "autoSentry";
    private SentrySession sentry;
    private StandbyDetector standbyDetector;
    private SentryStandbyGate standbyGate;
    private volatile long sentryStorageCheckAt = 0L;
    private volatile boolean sentryStorageOk = false;
    private HandlerThread sentryThread;
    private Handler sentryHandler;
    private volatile boolean sentryDriven = false;
    private volatile Uri activeSafUri = null;
    private static final long SENTRY_POLL_MS = 1000L;
    private final Runnable sentryPoll = new Runnable() {
        @Override public void run() {
            try {
                boolean enabled = getSharedPreferences(SENTRY_PREFS, MODE_PRIVATE).getBoolean(KEY_AUTO_SENTRY, false);
                if (sentry == null) return;
                if (!enabled) { sentry.setUserEnabled(false); return; }
                long now = SystemClock.elapsedRealtime();
                sentry.setUserEnabled(true);
                // [0.1.0-rc.20 S1-fix] 接入 SentrySession.onStorage：此前从未调用，存储不可用不会进 FAULT。
                // 每 5s 按 startRecording 相同口径探测（SAF canWrite 或外置卷 usable+余量）；异常 fail-closed。
                if (now - sentryStorageCheckAt >= 5000L) {
                    sentryStorageCheckAt = now;
                    sentryStorageOk = sentryStorageHealthy();
                    sentry.onStorage(sentryStorageOk, sentryStorageOk ? "ok" : "外置存储不可用或余量告急");
                }
                boolean lockedKnown = false, locked = false, gearKnown = false, parkedGear = false;
                boolean accKnown = false, accOn = false;
                try {
                    String lv = Settings.Global.getString(getContentResolver(), "strCarVehicleLock");
                    if (lv != null) { int v = Integer.parseInt(lv.trim()); lockedKnown = (v == 0 || v == 1); locked = (v == 1); }
                } catch (Throwable ignored) { }
                try {
                    String gv = Settings.Global.getString(getContentResolver(), "gear_level");
                    if (gv != null) { int v = Integer.parseInt(gv.trim()); gearKnown = true; parkedGear = (v == 2); } // 仅 N 可靠；P 无可靠 raw 不伪造
                } catch (Throwable ignored) { }
                try {
                    String av = Settings.Global.getString(getContentResolver(), "camera_acc_sts");
                    if (av != null) { int v = Integer.parseInt(av.trim()); accKnown = (v == 0 || v == 1); accOn = (v == 1); }
                } catch (Throwable ignored) { }
                double speed = DvrBase.liveSpeedKmh();
                boolean speedKnown = !Double.isNaN(speed);
                sentry.updateInputs(now, lockedKnown, locked, gearKnown, parkedGear, speedKnown, speedKnown ? speed : -1, accKnown, accOn);
                sentry.tick(now);
            } catch (Throwable t) {
                Log.w(TAG, "sentryPoll 异常: " + t);
            } finally {
                Handler h = sentryHandler;
                if (h != null) h.postDelayed(this, SENTRY_POLL_MS);
            }
        }
    };
    private void startSentryPoll() {
        if (sentryThread != null) return;
        sentryThread = new HandlerThread("DvrSentry");
        sentryThread.start();
        sentryHandler = new Handler(sentryThread.getLooper());
        sentryHandler.postDelayed(sentryPoll, 1500L);
    }

    /**
     * [0.1.0-rc.20 S1-fix] 哨兵存储健康检查（与 startRecording 的存储选择一致）：
     * 用户配置了 SAF 目录 -> 只认 SafTarget.canWrite（不回退其它卷）；
     * 否则外置卷 StorageLocator.probe 必须 usable 且未达到 StoragePolicy 停录底线。
     * 任何异常返回 false（fail-closed）。
     */
    private boolean sentryStorageHealthy() {
        try {
            RecordingSettings rs = new RecordingStore(this).load();
            if (rs != null && rs.hasDir()) {
                Uri u = Uri.parse(rs.dirUri());
                return SafTarget.canWrite(this, u);
            }
            StorageLocator.Report st = StorageLocator.probe(this);
            if (!st.usable) return false;
            return !StoragePolicy.mustStop(st.totalBytes, st.availBytes);
        } catch (Throwable t) {
            return false;
        }
    }
    /** 停止收尾有界等待预算（毫秒）：与 OverDrive shutdown hook 的 8s 一致 */
    public static final long SHUTDOWN_BUDGET_MS = 8000L;
    /** [2026-12-16 B] native 每路独立句柄/ION/采集线程已就绪，"四路全景"走 4 路同时录制 */
    private static final boolean NATIVE_MULTI_CAM_READY = true;
    /** [2026-12-16 A] 供 UI 读取的录制状态快照（服务为唯一录制入口） */
    public static volatile boolean sRunning = false;

    private RecordingController controller;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Handler powerHandler = new Handler(Looper.getMainLooper());
    private PowerStateWatcher powerWatcher;
    private volatile boolean running = false;
    private int currentCamera = RecordConfig.CAM_LEFT;
    private int fps = RecordConfig.FPS_DEFAULT;
    private boolean cameraExplicit = false;
    private boolean fpsExplicit = false;
    private boolean multiCam = false;
    private volatile long segmentOverrideMs = 0L;
    /** [调试] Intent extra quotaLimitMb：指定配额上限(MB)用于上机验证清理路径；0=按设置比例 */
    private volatile long debugQuotaLimitBytes = 0L;
    /** [调试/B 阶梯验证] Intent extra camList，如 "0,2"；非空时优先于设置/其它摄像头参数 */
    private volatile int[] camListOverride = null;
    /** [调试/D1 A-B 对照] Intent extra direct：-1=默认（直写开），0=旧 byte[] 路径，1=强制直写 */
    private volatile int directOverride = -1;
    /** [2026-12-16 用户定调] 录像不涉及 ACC：默认忽略 ACC 信号。 */
    private boolean ignoreAcc = true;
    private volatile int quotaPercent = RecordingQuotaManager.DEFAULT_PERCENT;
    private volatile File recDir;
    /** [2026-12-17 存储安全] 最近一次存储不可用原因 / 当前实际录像目录（供 UI 与诊断） */
    public static volatile String sLastStorageError = "";
    public static volatile String sRecordDir = "";
    /** [2026-12-17] 开机自启路径：外置卷尚未就绪时最多等待 60s（仅延迟重试，绝不回退内部存储） */
    private volatile boolean pendingAutoBoot = false;
    private int autoBootRetryCount = 0;
    private static final int AUTO_BOOT_RETRY_MAX = 12;
    private static final long AUTO_BOOT_RETRY_MS = 5000L;
    private final Runnable autoBootRetry = new Runnable() {
        @Override public void run() {
            if (running || stopping || !pendingAutoBoot) return;
            startRecording();
        }
    };

    // 存储清理
    private final StorageJanitor janitor = new StorageJanitor();
    private HandlerThread janitorThread;
    private volatile Handler janitorHandler;

    // 停止收尾
    private final Object stopLock = new Object();
    private volatile boolean stopping = false;
    private volatile Thread stopThread = null;
    private volatile boolean destroyed = false;

    /** [0.1.0-rc.5 M2] 看门狗：运行中超过 8s 无新帧（含启动后一直无帧）→ 停止收尾，避免假录制。 */
    private static final long WATCHDOG_INTERVAL_MS = 2000L;
    private static final long WATCHDOG_STALL_MS = 8000L;
    /** [0.1.0-rc.6 M2] 运行中错误/无帧收尾后的有界自动重启（用户 STOP/ACC 停止不重启；启动失败不循环） */
    private static final int MAX_AUTO_RESTARTS = 3;
    private static final long AUTO_RESTART_DELAY_MS = 2000L;
    /** [0.1.0-rc.17 M2-fix] 自动重启预算状态机（纯 Java）。修复原 doStopWork 先清 pending
     *  再投递 runnable 导致 runnable 永远早退的缺陷；同时让 ACC OFF 可取消待执行重启。 */
    private final RecordingRestartPolicy restartPolicy = new RecordingRestartPolicy(MAX_AUTO_RESTARTS);
    private final Runnable autoRestartRunnable = new Runnable() {
        @Override public void run() {
            if (destroyed || running || stopping) return;
            if (!restartPolicy.takeScheduled()) return;
            Log.i(TAG, "M2 自动重启录制 attempt " + restartPolicy.count() + "/" + MAX_AUTO_RESTARTS);
            startRecording();
        }
    };
    private final Runnable watchdogTick = new Runnable() {
        @Override public void run() {
            if (!running || stopping) return;
            long last = controller.lastFrameElapsedMs();
            long now = SystemClock.elapsedRealtime();
            if (last > 0 && now - last > WATCHDOG_STALL_MS) {
                Log.e(TAG, "M2 看门狗: 超过 " + (now - last) + "ms 无新帧，停止收尾");
                restartPolicy.requestRestart();
                stopRecording(false);
                return;
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };
    private void armWatchdog() {
        mainHandler.removeCallbacks(watchdogTick);
        mainHandler.postDelayed(watchdogTick, WATCHDOG_INTERVAL_MS);
    }

    private final Runnable powerPoll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            int acc = readAcc();
            if (!ignoreAcc) powerWatcher.feed(acc);
            powerHandler.postDelayed(this, RecordConfig.POWER_POLL_MS);
        }
    };

    /** 周期清理：立即跑一次，若仍在录制则 30s 后再跑 */
    private final Runnable janitorTick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            runJanitorOnce();
            Handler h = janitorHandler;
            if (h != null && running) h.postDelayed(this, StorageJanitor.CLEANUP_INTERVAL_MS);
        }
    };

    /** 一次性清理（分段事件触发），不再续排 */
    private final Runnable janitorOnce = new Runnable() {
        @Override public void run() {
            if (running) runJanitorOnce();
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // [0.1.0-rc.2 P0] 空 intent 不再默认启动录制（避免系统异常重投递时无参数自启）
        if (intent == null) {
            Log.w(TAG, "onStartCommand: null intent -> ignore");
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_SENTRY_START.equals(action) || ACTION_SENTRY_STOP.equals(action)) {
            // 仅内部显式启动（exported=false）；只改哨兵总开关，不启动/停止手动录像
            boolean on = ACTION_SENTRY_START.equals(action);
            getSharedPreferences(SENTRY_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_AUTO_SENTRY, on).apply();
            Log.i(TAG, "SentrySession userEnabled=" + on);
            if (!on && sentryDriven) {
                sentryDriven = false;
                stopRecording(false);
            }
            if (!on && standbyGate != null) standbyGate.reset();
            return START_NOT_STICKY;
        }
        if (ACTION_SENTRY_STANDBY_GRID.equals(action)) {
            // [0.1.0-rc.16 S3] 待机 luma 网格（16×16=256B）经 SentryStandbyGate：
            // 仅用户启用且 ARMED/ACTIVE 时检测；命中 -> onMotion；其余状态 fail-closed。
            try {
                byte[] grid = intent != null ? intent.getByteArrayExtra("grid") : null;
                boolean hit = standbyGate != null && standbyGate.feedGrid(grid, SystemClock.elapsedRealtime());
                Log.i(TAG, "SENTRY_STANDBY gridLen=" + (grid == null ? -1 : grid.length)
                        + " hit=" + hit + " state=" + (sentry == null ? "?" : sentry.state()));
            } catch (Throwable t) {
                Log.w(TAG, "SENTRY_STANDBY 异常: " + t);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_SENTRY_MOTION.equals(action)) {
            if (sentry != null) {
                long now = SystemClock.elapsedRealtime();
                Log.i(TAG, "SENTRY_MOTION trigger (state=" + sentry.state() + ")");
                sentry.onMotion(now, 1.0);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            pendingAutoBoot = false;
            restartPolicy.reset();
            mainHandler.removeCallbacks(autoRestartRunnable);
            mainHandler.removeCallbacks(autoBootRetry);
            stopRecording(false);
            return START_NOT_STICKY;
        }
        boolean autoBoot = false;
        if (intent != null) {
            cameraExplicit = intent.hasExtra("camera");
            int cam = intent.getIntExtra("camera", RecordConfig.CAM_LEFT);
            if (cam >= 0 && cam <= 3) currentCamera = cam;
            fpsExplicit = intent.hasExtra("fps");
            int f = intent.getIntExtra("fps", RecordConfig.FPS_DEFAULT);
            if (RecordConfig.validFps(f)) fps = f;
            multiCam = intent.getBooleanExtra("multiCam", false);
            ignoreAcc = intent.getBooleanExtra("ignoreAcc", true);
            // [0.1.0-rc.2 P0] 调试 extras 范围校验：拒绝异常值，防止坏参数影响分段/配额/取流路径
            long seg = intent.getLongExtra("segmentMs", 0L);
            if (seg != 0L && (seg < 2000L || seg > 600000L)) { Log.w(TAG, "segmentMs 越界，忽略: " + seg); seg = 0L; }
            segmentOverrideMs = seg;
            long qMb = intent.getLongExtra("quotaLimitMb", 0L);
            if (qMb < 0L || qMb > 262144L) { Log.w(TAG, "quotaLimitMb 越界，忽略: " + qMb); qMb = 0L; }
            debugQuotaLimitBytes = qMb * 1024L * 1024L;
            camListOverride = parseCamList(intent.getStringExtra("camList"));
            int d = intent.getIntExtra("direct", -1);
            directOverride = (d == 0 || d == 1) ? d : -1;
            autoBoot = intent.getBooleanExtra("autoBoot", false);
        }
        if (!running && !stopping) {
            pendingAutoBoot = autoBoot;
            autoBootRetryCount = 0;
            // 新的显式启动/开机启动：重置自动重启计数与待重启标志
            restartPolicy.reset();
            mainHandler.removeCallbacks(autoRestartRunnable);
            mainHandler.removeCallbacks(autoBootRetry);
        }
        startForeground(1001, buildNotification());
        startRecording();
        // ★ START_NOT_STICKY：服务被系统杀掉后不自动重启（用户红线：不自启）
        return START_NOT_STICKY;
    }

    @Override public void onCreate() {
        super.onCreate();
        controller = new RecordingController();
        controller.setListener(new RecordingController.Listener() {
            @Override public void onState(String state, String reason) {
                Log.i(TAG, "state=" + state + " reason=" + reason);
                // 分段开始/切换时顺带做一次配额预检（轻量，目录内文件数很少）
                if (reason != null && reason.contains("分段") && running) {
                    Handler h = janitorHandler;
                    if (h != null) h.post(janitorOnce);
                }
            }
            @Override public void onSegmentDone(String name, long bytes) {
                Log.i(TAG, "segment done: " + name + " bytes=" + bytes);
                Uri su = running ? activeSafUri : null;
                if (su != null) {
                    try { SafTarget.deleteOrphans(RecordService.this, su, SafeMp4Writer.ORPHAN_GRACE_MS); } catch (Throwable ignored) { }
                    try { SafTarget.trimToQuota(RecordService.this, su, quotaPercent, name); } catch (Throwable ignored) { }
                }
            }
            @Override public void onError(String msg) {
                Log.e(TAG, "error: " + msg);
                // [0.1.0-rc.4 P0] 录制中相机/底层报错：不能只记日志留下“假录制中”僵尸服务；
                // 主动停止并 finalize 已写片段（自动重启/恢复留给后续 M2 看门狗）。
                if (running && !stopping) {
                    mainHandler.post(new Runnable() {
                        public void run() {
                            if (running && !stopping) {
                                Log.w(TAG, "录制中收到底层错误，停止并收尾: " + msg);
                                restartPolicy.requestRestart();
                                stopRecording(false);
                            }
                        }
                    });
                }
            }
        });

        powerWatcher = new PowerStateWatcher(new PowerStateWatcher.Listener() {
            @Override public void onAccOff() {
                // [0.1.0-rc.17 M2-fix] ACC OFF 属用户/车辆停止：取消待执行/待收尾自动重启并清预算。
                Log.w(TAG, "ACC OFF → 立即收尾录制（取消自动重启）");
                restartPolicy.reset();
                mainHandler.removeCallbacks(autoRestartRunnable);
                stopRecording(false);
            }
            @Override public void onAccOn() {
                Log.i(TAG, "ACC ON");
            }
        });
        controller.setPowerWatcher(powerWatcher);
        // [0.1.0-rc.8 S1] 自研哨兵状态机（默认关闭；未知输入 fail-closed）
        sentry = new SentrySession();
        sentry.setListener(new SentrySession.Listener() {
            @Override public void onState(final SentrySession.State from, final SentrySession.State to, final String reason) {
                Log.i(TAG, "SentrySession " + from + " -> " + to + " : " + reason);
                if (to == SentrySession.State.ACTIVE) {
                    mainHandler.post(new Runnable() { public void run() {
                        if (destroyed || stopping) return;
                        if (!running) {
                            Log.i(TAG, "SentrySession ACTIVE -> startRecording");
                            sentryDriven = true;
                            startRecording();
                        }
                    }});
                } else if (from == SentrySession.State.ACTIVE) {
                    mainHandler.post(new Runnable() { public void run() {
                        if (sentryDriven) {
                            sentryDriven = false;
                            if (running) {
                                Log.i(TAG, "SentrySession leave ACTIVE -> stopRecording");
                                stopRecording(false);
                            }
                        }
                    }});
                }
            }
        });
        standbyDetector = new StandbyDetector();
        standbyGate = new SentryStandbyGate(sentry, standbyDetector);
        startSentryPoll();
    }

    // ══════════════════════════════════════════════════════════
    // 启动
    // ══════════════════════════════════════════════════════════

    private void startRecording() {
        if (running || stopping) return;
        sRunning = false;
        activeSafUri = null; // [QA] 每次启动先清旧 SAF 句柄，防止切回 File 模式后误删旧 SAF 目录
        // [0.1.0-rc.10 SAF] 用户显式选择 SAF tree 时优先直写 SAF；否则走外置卷 File 自动探测
        Uri safUri = null; boolean safRequested = false;
        try {
            RecordingSettings rs0 = new RecordingStore(this).load();
            if (rs0 != null && rs0.hasDir()) {
                safRequested = true;
                Uri u = Uri.parse(rs0.dirUri());
                if (SafTarget.canWrite(this, u)) safUri = u;
                else Log.w(TAG, "SAF 目录不可写/权限失效: " + rs0.dirUri());
            }
        } catch (Throwable t) { Log.w(TAG, "SAF 检测异常: " + t); }
        if (safRequested && safUri == null) {
            // [0.1.0-rc.11] 用户显式选择 SAF 但目录不可写：fail-closed 拒绝录制，不静默回退到其它卷
            sLastStorageError = "SAF 目录不可写/权限失效，请重新选择外置目录（SAF）";
            sRecordDir = ""; recDir = null; pendingAutoBoot = false;
            Log.e(TAG, "拒绝录制: " + sLastStorageError);
            mainHandler.post(new Runnable() { public void run() {
                if (!running && !stopping) { try { stopForeground(true); } catch (Throwable ignored) { } stopSelf(); }
            }});
            return;
        }
        if (safUri != null) {
            sLastStorageError = ""; sRecordDir = safUri.toString(); recDir = null; activeSafUri = safUri;
            Log.i(TAG, "SAF 存储模式: " + safUri);
            try { int n = SafTarget.deleteOrphans(this, safUri, SafeMp4Writer.ORPHAN_GRACE_MS); Log.i(TAG, "SAF 孤儿清理: " + n); } catch (Throwable t) { Log.w(TAG, "SAF 孤儿清理异常: " + t); }
            try { int n2 = SafTarget.trimToQuota(this, safUri, quotaPercent, null); Log.i(TAG, "SAF 配额清理: " + n2); } catch (Throwable t) { Log.w(TAG, "SAF 配额清理异常: " + t); }
        }
        // [2026-12-17 存储安全修复] 只允许外置可移除卷（U盘/SD）；绝不使用内部共享存储
        // /storage/emulated/0（它在 /data 上，和 system_server/所有 App 共用同一分区）。
        if (safUri == null) {
        StorageLocator.Report st = StorageLocator.probe(this);
        Log.i(TAG, "存储探测: found=" + st.found + " usable=" + st.usable + " dir=" + st.dir
                + " avail=" + st.availBytes + " total=" + st.totalBytes
                + " source=" + st.source + " reason=" + st.reason + " | " + st.diag);
        if (!st.usable) {
            sLastStorageError = st.reason;
            sRecordDir = "";
            Log.e(TAG, "拒绝录制（存储策略：仅外置）: " + st.reason);
            if (pendingAutoBoot && autoBootRetryCount < AUTO_BOOT_RETRY_MAX) {
                autoBootRetryCount++;
                Log.i(TAG, "开机自动录制等待外置存储就绪，重试 " + autoBootRetryCount + "/" + AUTO_BOOT_RETRY_MAX);
                mainHandler.removeCallbacks(autoBootRetry);
                mainHandler.postDelayed(autoBootRetry, AUTO_BOOT_RETRY_MS);
                return;
            }
            pendingAutoBoot = false;
            // 不把失败伪装成“录制中”：撤掉前台通知并结束服务；内部存储写入 0 字节录像
            mainHandler.post(new Runnable() {
                public void run() {
                    if (!running && !stopping) {
                        stopForeground(true);
                        stopSelf();
                    }
                }
            });
            return;
        }
        sLastStorageError = "";
        recDir = st.dir;
        sRecordDir = st.dir.getAbsolutePath();
        pendingAutoBoot = false;
        Log.i(TAG, "存储策略 OK: 外置-only dir=" + recDir + " (" + st.source + ") 可用="
                + StoragePolicy.fmtBytes(st.availBytes) + "/" + StoragePolicy.fmtBytes(st.totalBytes));
        } // end safUri == null (File storage probe)

        // 启动前：扫描旧成品重建历史 + 清残留孤儿（SAF 模式跳过 File 历史/清理）
        if (safUri == null) {
            controller.refreshStorage(recDir);
            controller.rebuildHistoryFromDir(recDir);
            try { SafeMp4Writer.sweepOrphans(recDir); } catch (Throwable t) { Log.w(TAG, "sweepOrphans 异常: " + t); }
        }

        RecordingSettings rs = null;
        try {
            rs = new RecordingStore(this).load();
        } catch (Throwable t) {
            Log.w(TAG, "读取录制设置失败，用默认: " + t);
        }
        controller.stateMachine().setDirSelected(true);
        quotaPercent = rs != null ? rs.quotaPercent() : RecordingQuotaManager.DEFAULT_PERCENT;
        controller.stateMachine().setQuotaPercent(quotaPercent);

        // 运行时参数：分段/帧率/码率 从设置读取（旧实现这些 UI 设置只存不用）
        long segMs = rs != null ? rs.segmentMs() : RecordingConfig.SEGMENT_MS;
        if (segmentOverrideMs >= 10_000L) segMs = segmentOverrideMs;
        int useFps;
        if (fpsExplicit) {
            useFps = fps;
        } else if (rs != null) {
            useFps = RecordingSettings.FPS_VALUES[idx(rs.fpsIdx(), RecordingSettings.FPS_VALUES.length)];
        } else {
            useFps = RecordingConfig.FPS_DRIVING;
        }
        int useBitrate = rs != null
                ? RecordingSettings.BITRATE_VALUES[idx(rs.bitrateIdx(), RecordingSettings.BITRATE_VALUES.length)]
                : RecordingConfig.BITRATE_DRIVING;
        controller.setSegmentMs(segMs);
        controller.setVideoParams(useFps, useBitrate, RecordingConfig.IFRAME_SEC);

        // 摄像头选择：adb extra 优先 > 设置项
        int[] ids;
        if (camListOverride != null && camListOverride.length > 0) {
            ids = camListOverride;
        } else if (multiCam) {
            ids = RecordConfig.ALL_CAMERAS;
        } else if (cameraExplicit) {
            ids = new int[]{ currentCamera };
        } else {
            int camMode = rs != null ? RecordingSettings.CAM_MODES[idx(rs.camIdx(), RecordingSettings.CAM_MODES.length)]
                    : RecordConfig.CAM_LEFT;
            if (camMode == -1) {
                if (NATIVE_MULTI_CAM_READY) {
                    ids = RecordConfig.ALL_CAMERAS;
                } else {
                    Log.w(TAG, "四路同时录制需 native 句柄数组（B 阶段），当前先录 LEFT");
                    ids = new int[]{ RecordConfig.CAM_LEFT };
                }
            } else {
                ids = new int[]{ camMode };
            }
        }

        // 周期清理：File 模式才启用（SAF 模式不跑 File janitor）
        if (safUri == null) {
            startJanitor();
            Handler jh = janitorHandler;
            if (jh != null) jh.post(janitorTick);
        }

        controller.resetFrameSinks();
        // [D1] 直写模式开关（默认开；direct=0 走旧 byte[] 路径用于 A/B 实测）
        controller.setDirectEnabled(directOverride != 0);
        String libDir = new File(getFilesDir(), RecordConfig.LIB_SUBDIR).getAbsolutePath();

        if (ids.length > 1) {
            for (int id : ids) controller.setFrameSinkFor(id, safUri != null ? new MediaCodecFrameSink(this, safUri) : new MediaCodecFrameSink(recDir));
            int n;
            try {
                n = controller.startMulti(libDir, ids, RecordConfig.BUFFER_COUNT);
            } catch (Throwable t) {
                failStartAndStop("startMulti 异常: " + t);
                return;
            }
            running = n > 0;
            sRunning = running;
            if (running) {
                Log.i(TAG, "多路录制启动 OK: " + n + " 路 fps=" + useFps + " bitrate=" + useBitrate
                        + " segMs=" + segMs + " direct=" + controller.isUsingDirect() + " dir=" + (safUri != null ? safUri : recDir));
                powerHandler.post(powerPoll);
                armWatchdog();
            } else {
                failStartAndStop("多路录制启动失败 n=" + n);
            }
            return;
        }

        controller.setFrameSink(safUri != null ? new MediaCodecFrameSink(this, safUri) : new MediaCodecFrameSink(recDir));
        boolean ok;
        try {
            ok = controller.start(libDir, ids[0], RecordConfig.BUFFER_COUNT);
        } catch (Throwable t) {
            failStartAndStop("controller.start 异常: " + t);
            return;
        }
        running = ok;
        sRunning = ok;
        if (ok) {
            Log.i(TAG, "录制启动 OK: cam=" + RecordConfig.camName(ids[0]) + " fps=" + useFps
                    + " bitrate=" + useBitrate + " segMs=" + segMs
                    + " direct=" + controller.isUsingDirect() + " dir=" + (safUri != null ? safUri : recDir));
            powerHandler.post(powerPoll);
            armWatchdog();
        } else {
            failStartAndStop("单路录制启动失败 cam=" + ids[0]);
        }
    }

    /** [0.1.0-rc.3 P0] 启动失败统一收尾：释放 controller/取流线程，撤前台通知并 stopSelf，避免服务残留/状态卡死。 */
    private void failStartAndStop(String reason) {
        Log.e(TAG, "录制启动失败，执行收尾: " + reason);
        running = false; sRunning = false; pendingAutoBoot = false; restartPolicy.reset();
        if (sentryDriven) sentryDriven = false;
        mainHandler.removeCallbacks(autoRestartRunnable);
        mainHandler.removeCallbacks(watchdogTick);
        mainHandler.removeCallbacks(autoBootRetry);
        powerHandler.removeCallbacks(powerPoll);
        stopJanitor();
        try { controller.stop(); } catch (Throwable t) { Log.w(TAG, "启动失败收尾 controller.stop 异常: " + t); }
        mainHandler.post(new Runnable() {
            public void run() {
                if (!running && !stopping) {
                    try { stopForeground(true); } catch (Throwable ignored) { }
                    stopSelf();
                }
            }
        });
    }

    private static int idx(int i, int len) {
        return (i < 0 || i >= len) ? 0 : i;
    }

    /** 解析调试用 camList（"0,2" → {0,2}）；无效返回 null */
    private static int[] parseCamList(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        String[] parts = s.split(",");
        java.util.LinkedHashSet<Integer> set = new java.util.LinkedHashSet<Integer>();
        for (String p : parts) {
            try {
                int id = Integer.parseInt(p.trim());
                if (id >= 0 && id <= 3) set.add(id);
            } catch (Throwable ignored) { }
        }
        if (set.isEmpty()) return null;
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer v : set) out[i++] = v;
        return out;
    }

    // ══════════════════════════════════════════════════════════
    // 存储清理
    // ══════════════════════════════════════════════════════════

    private void startJanitor() {
        stopJanitor();
        HandlerThread t = new HandlerThread("DvrStorageJanitor");
        t.start();
        janitorThread = t;
        janitorHandler = new Handler(t.getLooper());
    }

    private void stopJanitor() {
        Handler h = janitorHandler;
        janitorHandler = null;
        if (h != null) {
            try { h.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        }
        HandlerThread t = janitorThread;
        janitorThread = null;
        if (t != null) {
            try { t.quitSafely(); } catch (Throwable ignored) { }
        }
    }

    private void runJanitorOnce() {
        try {
            File dir = recDir;
            if (dir == null || controller == null) return;
            android.os.StatFs sf = new android.os.StatFs(dir.getAbsolutePath());
            long total = sf.getBlockCountLong() * sf.getBlockSizeLong();
            long avail = sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
            long now = System.currentTimeMillis();
            janitor.sweepOrphans(dir, now);
            List<String> deleted;
            if (debugQuotaLimitBytes > 0L) {
                deleted = janitor.tickWithLimit(dir, debugQuotaLimitBytes, avail,
                        controller.activeSegmentNames(), now);
            } else {
                deleted = janitor.tick(dir, total, avail, quotaPercent,
                        controller.activeSegmentNames(), now);
            }
            if (!deleted.isEmpty()) controller.onFilesDeleted(deleted);
            guardVolumeSpace(dir);
        } catch (Throwable t) {
            Log.w(TAG, "janitor tick 异常: " + t);
        }
    }

    /**
     * [2026-12-17 存储安全] 外置卷余量兜底：清理后可用空间仍低于停录底线 → 自动优雅停录（写 moov）。
     * 外置卷写满不会影响 /data 系统分区，但仍要避免产生坏段/丢数据。
     */
    private void guardVolumeSpace(File dir) {
        if (dir == null) return;
        if (!dir.isDirectory()) {
            Log.e(TAG, "外置存储目录不可访问（可能被拔出），自动停录");
            stopRecording(false);
            return;
        }
        long[] s = StorageLocator.stat(dir);
        if (s == null) {
            Log.e(TAG, "外置存储 StatFs 失败，自动停录");
            stopRecording(false);
            return;
        }
        long total = s[0], avail = s[1];
        if (StoragePolicy.mustStop(total, avail)) {
            Log.e(TAG, "外置存储余量告急: 可用 " + StoragePolicy.fmtBytes(avail)
                    + " < 底线 " + StoragePolicy.fmtBytes(StoragePolicy.stopFreeBytes(total))
                    + "（卷总 " + StoragePolicy.fmtBytes(total) + "），自动停录");
            stopRecording(false);
        }
    }

    // ══════════════════════════════════════════════════════════
    // 停止（异步收尾 + 有界等待）
    // ══════════════════════════════════════════════════════════

    /**
     * @param waitForFinish true=调用线程最多等待 SHUTDOWN_BUDGET_MS（供 onDestroy 用）；
     *                      false=立即返回，收尾在工作线程完成后自行 stopSelf
     */
    private void stopRecording(boolean waitForFinish) {
        activeSafUri = null; // [QA] 停录清空 SAF 句柄
        Thread t;
        synchronized (stopLock) {
            if (!running && !stopping) {
                if (!waitForFinish) {
                    mainHandler.post(new Runnable() {
                        public void run() { if (!running && !stopping) stopSelf(); }
                    });
                }
                return;
            }
            if (stopping) {
                t = stopThread;
            } else {
                running = false;
                stopping = true;
                sRunning = false;
                mainHandler.removeCallbacks(watchdogTick);
                powerHandler.removeCallbacks(powerPoll);
                stopJanitor();
                t = new Thread(new Runnable() {
                    @Override public void run() { doStopWork(); }
                }, "DvrStopFinalizer");
                stopThread = t;
                t.start();
            }
        }
        if (waitForFinish && t != null) {
            try {
                t.join(SHUTDOWN_BUDGET_MS);
            } catch (InterruptedException ignored) { }
            if (t.isAlive()) {
                Log.e(TAG, "收尾超时(" + SHUTDOWN_BUDGET_MS + "ms)，放弃等待（进程退出兜底）");
            }
        }
    }

    /** 工作线程：native safeStop(join) → 每路 drain/muxer.stop/rename */
    private void doStopWork() {
        long t0 = SystemClock.elapsedRealtime();
        try {
            controller.stop();
        } catch (Throwable t) {
            Log.w(TAG, "controller.stop 异常: " + t);
        }
        long cost = SystemClock.elapsedRealtime() - t0;
        Log.i(TAG, "录制已停止（文件已 finalize）耗时 " + cost + "ms");
        boolean restart = false;
        synchronized (stopLock) {
            stopping = false;
            stopThread = null;
            boolean hadPending = restartPolicy.hasPending();
            restart = restartPolicy.completeStop(destroyed);
            if (hadPending && !restart) {
                Log.w(TAG, "M2 自动重启已达上限(" + MAX_AUTO_RESTARTS + ")或已销毁，停止服务");
            }
        }
        if (restart) {
            mainHandler.postDelayed(autoRestartRunnable, AUTO_RESTART_DELAY_MS);
        } else if (!destroyed) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (!running && !stopping) stopSelf();
                }
            });
        }
    }

    /** 读取 ACC 电源信号（settings global camera_acc_sts） */
    private int readAcc() {
        try {
            String v = Settings.Global.getString(getContentResolver(), "camera_acc_sts");
            if (v == null) return PowerStateWatcher.ACC_UNKNOWN;
            return Integer.parseInt(v.trim());
        } catch (Throwable t) {
            return PowerStateWatcher.ACC_UNKNOWN;
        }
    }

    private Notification buildNotification() {
        String channel = "dvr";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        channel, "行车记录", NotificationManager.IMPORTANCE_LOW));
            }
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, channel);
        } else {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("C11 行车记录")
                .setContentText("录制中 · " + RecordConfig.camName(currentCamera))
                .setOngoing(true)
                .build();
    }

    @Override public void onDestroy() {
        destroyed = true;
        pendingAutoBoot = false; restartPolicy.reset();
        mainHandler.removeCallbacks(autoRestartRunnable);
        mainHandler.removeCallbacks(watchdogTick);
        mainHandler.removeCallbacks(autoBootRetry);
        // [0.1.0-rc.8 S1] 停 SentrySession 轮询线程并关闭哨兵
        try { if (sentry != null) sentry.setUserEnabled(false); } catch (Throwable ignored) { }
        try { if (sentryHandler != null) sentryHandler.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        try { if (sentryThread != null) sentryThread.quitSafely(); } catch (Throwable ignored) { }
        // 有界收尾：正常 ACTION_STOP 已在工作线程完成/进行中；系统销毁时在这里等最多 8s
        stopRecording(true);
        powerHandler.removeCallbacks(powerPoll);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
