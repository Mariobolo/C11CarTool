package com.c11.dvr.rec;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import java.io.File;

/**
 * 独立录像服务（[v0.3.47]）—— 基于自研实现，不依赖外部黑盒工具。
 *
 * <h3>完整链路（全部我们自己的代码，可控）</h3>
 * <pre>
 *   QCarCam JNI 取帧(4路)
 *     → RecordingController（状态机/分段/配额/运动检测）
 *     → MediaCodecFrameSink（UYVY→NV12 → H265 硬编码 → MP4）
 *     → SafeMp4Writer（.tmp → rename，断电保护）
 *     → PowerStateWatcher（ACC OFF 立即收尾）
 * </pre>
 *
 * <h3>安全约束（用户明确）</h3>
 * <ul>
 *   <li>★ 只【手动启动】，绝不写 init.rc / 绝不装开机自启（防循环重启）</li>
 *   <li>★ 不写系统分区，只写 app 外部私有目录 recordings/</li>
 *   <li>★ 不改 SELinux</li>
 * </ul>
 *
 * <h3>用法</h3>
 * <pre>
 *   // 启动（从 UI 或 adb shell am start-service）
 *   ContextCompat.startForegroundService(ctx,
 *       new Intent(ctx, RecordService.class).setAction(ACTION_START));
 *   // 停止
 *   ctx.stopService(new Intent(ctx, RecordService.class));
 * </pre>
 */
public final class RecordService extends Service {

    private static final String TAG = "DvrSvc";
    public static final String ACTION_START = "com.c11.dvr.rec.START";
    public static final String ACTION_STOP  = "com.c11.dvr.rec.STOP";

    private RecordingController controller;
    private final Handler powerHandler = new Handler(Looper.getMainLooper());
    private PowerStateWatcher powerWatcher;
    private volatile boolean running = false;
    private int currentCamera = RecordConfig.CAM_LEFT;
    private int fps = RecordConfig.FPS_DEFAULT;
    /** [v0.3.49] 是否 4 路同时录制 */
    private boolean multiCam = false;
    /** [2026-12-16 用户定调] 录像不涉及 ACC：默认忽略 AC 信号（camera_acc_sts=0 曾被当 OFF → 1 秒就停；
     * 哨兵本来就是熄火录）。ignoreAcc 默认 true；保留字段便于以后重新设计。 */
    private boolean ignoreAcc = true;

    private final Runnable powerPoll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            int acc = readAcc();
            if (!ignoreAcc) powerWatcher.feed(acc);
            powerHandler.postDelayed(this, RecordConfig.POWER_POLL_MS);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopRecording();
            stopSelf();
            return START_NOT_STICKY;
        }
        // 解析可选参数
        if (intent != null) {
            int cam = intent.getIntExtra("camera", RecordConfig.CAM_LEFT);
            int f = intent.getIntExtra("fps", RecordConfig.FPS_DEFAULT);
            if (cam >= 0 && cam <= 3) currentCamera = cam;
            if (RecordConfig.validFps(f)) fps = f;
            multiCam = intent.getBooleanExtra("multiCam", false);
            ignoreAcc = intent.getBooleanExtra("ignoreAcc", true);   /* [2026-12-16] 默认不涉及 ACC */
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
            }
            @Override public void onSegmentDone(String name, long bytes) {
                Log.i(TAG, "segment done: " + name + " bytes=" + bytes);
            }
            @Override public void onError(String msg) {
                Log.e(TAG, "error: " + msg);
            }
        });

        // 电源监听：ACC OFF 立即 stop（SafeMp4Writer finalize）
        powerWatcher = new PowerStateWatcher(new PowerStateWatcher.Listener() {
            @Override public void onAccOff() {
                Log.w(TAG, "ACC OFF → 立即收尾录制");
                stopRecording();
            }
            @Override public void onAccOn() {
                Log.i(TAG, "ACC ON");
            }
        });
        controller.setPowerWatcher(powerWatcher);
    }

    private void startRecording() {
        if (running) return;
        File recDir = new File(getExternalFilesDir(null), "recordings");
        if (!recDir.exists()) recDir.mkdirs();
        // 启动前清理上次断电残留的 .tmp（SafeMp4Writer 断电保护）
        SafeMp4Writer.sweepOrphans(recDir);
        controller.refreshStorage(recDir);   // [2026-12-16] 补存储统计（之前 totalBytes=0 → 永远空间不足）
        // [2026-12-16] 补状态机设置（原来只有 RecordingActivity 设过；RecordService 没设 → NO_DIR "请先选择保存目录"）
        try {
            RecordingSettings rs = new RecordingStore(this).load();
            controller.stateMachine().setDirSelected(true);
            controller.stateMachine().setQuotaPercent(rs.quotaPercent());
        } catch (Throwable t) {
            controller.stateMachine().setDirSelected(true);
            android.util.Log.w(TAG, "读取录制设置失败，用默认配额: " + t);
        }

        String libDir = new File(getFilesDir(), RecordConfig.LIB_SUBDIR).getAbsolutePath();

        /*
         * [v0.3.49 ★多路录像] 两种模式：
         *  · 单路（multiCam=false）：原有行为，一个 controller + 一个 sink
         *  · 多路（multiCam=true） ：每路独立 MediaCodecFrameSink，
         *    底层序列 open 后统一 start（与 xp_capture --all 4路同机制）
         */
        if (multiCam) {
            int[] ids = RecordConfig.ALL_CAMERAS;
            for (int id : ids) {
                controller.setFrameSinkFor(id, new MediaCodecFrameSink(recDir));
            }
            int n = controller.startMulti(libDir, ids, RecordConfig.BUFFER_COUNT);
            running = n > 0;
            if (running) {
                Log.i(TAG, "多路录制启动 OK: " + n + " 路, dir=" + recDir);
                powerHandler.post(powerPoll);
            } else {
                Log.e(TAG, "多路录制启动失败");
            }
            return;
        }

        controller.setFrameSink(new MediaCodecFrameSink(recDir));
        // 用实车标定的参数（不再是占位值）
        boolean ok = controller.start(libDir, currentCamera, RecordConfig.BUFFER_COUNT);
        running = ok;
        if (ok) {
            Log.i(TAG, "录制启动 OK: cam=" + RecordConfig.camName(currentCamera)
                    + " fps=" + fps + " dir=" + recDir);
            powerHandler.post(powerPoll);
        } else {
            Log.e(TAG, "录制启动失败");
        }
    }

    private void stopRecording() {
        if (!running) return;
        running = false;
        powerHandler.removeCallbacks(powerPoll);
        controller.stop();
        Log.i(TAG, "录制已停止（文件已 finalize）");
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
        stopRecording();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
