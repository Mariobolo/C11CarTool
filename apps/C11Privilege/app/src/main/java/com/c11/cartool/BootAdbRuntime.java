package com.c11.cartool;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 开机快速 ADB 的 Android 侧接线（2026-12-19）：配置、持久化结果、把 {@link BootAdbManager.Device}
 * 映射到现有底座原语（{@link DfExecutor} / {@link com.c11.cartool.vehicle.SystemSdkBridge} /
 * {@link LeapmotorBridge} / {@link Sh}）。
 *
 * <p>仅由 {@link BootAdbReceiver} 在收到 {@code BOOT_COMPLETED} 后触发；不碰车锁、哨兵、车控、
 * {@code Settings.Global}。安全提示：成功后会开启 adbd 的 wifi ADB 监听；可用
 * {@code /api/boot-adb?op=disable}（需当前管理员 token）持久关闭。</p>
 */
public final class BootAdbRuntime {

    private static final String TAG = BootAdbManager.TAG;
    private static final String PREFS = "c11_boot_adb";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_LAST_JSON = "last_json";
    private static final String KEY_LAST_AT = "last_finish_at";
    private static final String KEY_RUNS = "runs";

    private static final Object RUN_LOCK = new Object();
    private static final BootAdbManager MANAGER = new BootAdbManager();

    private static volatile boolean running = false;
    private static volatile String lastJson = null;
    private static volatile long lastFinishAt = 0L;
    private static volatile int runs = 0;

    private BootAdbRuntime() { }

    private static SharedPreferences prefs(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Context dp = ctx.createDeviceProtectedStorageContext();
                if (dp != null) return dp.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            }
        } catch (Throwable ignored) { }
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        try {
            return prefs(ctx).getBoolean(KEY_ENABLED, BootAdbManager.DEFAULT_ENABLED);
        } catch (Throwable t) {
            return BootAdbManager.DEFAULT_ENABLED;
        }
    }

    public static boolean setEnabled(Context ctx, boolean enabled) {
        try {
            return prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).commit();
        } catch (Throwable t) {
            Logger.warn(TAG, "保存开关失败: " + t);
            return false;
        }
    }

    public static boolean isRunning() { return running; }

    /**
     * 同步执行一次开机 ADB 流程（在后台线程调用；HTTP 手动 run 会占用该请求线程直到结束）。
     * 同一进程内串行；不会因为重复调用并发起两套 DF 注入。
     */
    public static BootAdbManager.Result runBlocking(Context ctx) {
        return runBlocking(ctx, false);
    }

    public static BootAdbManager.Result runBlocking(Context ctx, boolean force) {
        synchronized (RUN_LOCK) {
            Context app = ctx.getApplicationContext();
            running = true;
            BootAdbManager.Result r;
            // 与通用 pump 共用同一把互斥锁：/sdcard/.c/run 是全局单文件，开机快速 ADB 在真正的
            // DF 注入/触发期间占用它，避免被同时启动的 leap_link pump 等覆盖；不是冷却，也不延时。
            boolean locked = false;
            try {
                if (!isEnabled(app)) {
                    r = new BootAdbManager.Result();
                    r.enabled = false;
                    r.success = false;
                    r.status = "disabled";
                    r.message = "boot adb disabled by config";
                } else {
                    locked = ExecChannels.PumpChannel.sharedLock().tryLock();
                    if (!locked) {
                        r = new BootAdbManager.Result();
                        r.enabled = true;
                        r.success = false;
                        r.status = "failed";
                        r.message = "busy: pump/root command in progress; boot adb skipped this time";
                    } else {
                        Sh.setContext(app);
                        r = MANAGER.run(new DeviceImpl(app), force);
                    }
                }
            } catch (Throwable t) {
                r = new BootAdbManager.Result();
                r.enabled = isEnabled(app);
                r.success = false;
                r.status = "failed";
                r.message = "runtime error: " + t;
            } finally {
                if (locked) {
                    try { ExecChannels.PumpChannel.sharedLock().unlock(); } catch (Throwable ignored) { }
                }
                running = false;
            }
            lastJson = r.toJson();
            lastFinishAt = System.currentTimeMillis();
            runs++;
            try {
                prefs(app).edit().putString(KEY_LAST_JSON, lastJson)
                        .putLong(KEY_LAST_AT, lastFinishAt)
                        .putInt(KEY_RUNS, runs).commit();
            } catch (Throwable ignored) { }
            return r;
        }
    }

    /** 状态 JSON（供 /api/boot-adb?op=status）。 */
    public static String statusJson(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String lj = lastJson;
        long at = lastFinishAt;
        int n = runs;
        if (lj == null) {
            try {
                lj = p.getString(KEY_LAST_JSON, null);
                at = p.getLong(KEY_LAST_AT, 0L);
                n = p.getInt(KEY_RUNS, 0);
            } catch (Throwable ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\"success\":true,\"enabled\":").append(isEnabled(ctx))
          .append(",\"defaultEnabled\":").append(BootAdbManager.DEFAULT_ENABLED)
          .append(",\"running\":").append(running)
          .append(",\"runs\":").append(n)
          .append(",\"lastFinishAt\":").append(at)
          .append(",\"last\":").append(lj == null ? "null" : lj)
          .append(",\"endpoint\":\"/api/boot-adb\",\"ops\":[\"status\",\"enable\",\"disable\",\"run\"]}")
          ;
        return sb.toString();
    }

    // ───────────────────────── Android hooks ─────────────────────────

    private static final class DeviceImpl implements BootAdbManager.Device {
        private final Context ctx;
        DeviceImpl(Context ctx) { this.ctx = ctx; }

        @Override public long elapsedRealtime() { return android.os.SystemClock.elapsedRealtime(); }
        @Override public boolean isEnabled() { return BootAdbRuntime.isEnabled(ctx); }
        @Override public void log(String msg) { Logger.info(TAG, msg); }

        @Override public boolean prepareScript() {
            try {
                File dir = new File("/sdcard/.c");
                if (!dir.isDirectory()) {
                    dir.mkdirs();
                    if (!dir.isDirectory()) {
                        try { Sh.runDirect("mkdir -p /sdcard/.c", 3000); } catch (Throwable ignored) { }
                    }
                }
                if (!dir.isDirectory()) return false;
                // dfx 的 shellcode 固定执行 `. /sdcard/.c/run`；run 指向本次专用脚本。
                // 当前 assets/dfx 是通用 run-file 变体（里面没有硬编码 wifiadb），所以命令必须显式写入。
                String script = "{ id ; setprop persist.sys.leap.wifiadb 1 ; } > /sdcard/.c/bootadb.out 2>&1";
                if (!Sh.writeTextFile("/sdcard/.c/c_bootadb.sh", script)) return false;
                if (!Sh.writeTextFile("/sdcard/.c/run", ". /sdcard/.c/c_bootadb.sh")) return false;
                try { new File("/sdcard/.c/bootadb.out").delete(); } catch (Throwable ignored) { }
                return true;
            } catch (Throwable t) {
                Logger.warn(TAG, "prepareScript 异常: " + t);
                return false;
            }
        }

        @Override public String readWifiAdb() { return readProp("persist.sys.leap.wifiadb"); }
        @Override public String readAdbdState() { return readProp("init.svc.adbd"); }

        @Override public boolean isAdbdListening() {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress("127.0.0.1", 5555), 150);
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                try { s.close(); } catch (Throwable ignored) { }
            }
        }

        @Override public boolean isLogServerRunning() {
            return "running".equals(readProp("init.svc.leap_logcat"));
        }

        @Override public boolean closeLogServer() {
            try {
                com.c11.cartool.vehicle.SystemSdkBridge.Result r =
                        com.c11.cartool.vehicle.SystemSdkBridge.closeLogServer();
                return r != null; // 返回值不可信，编排器会轮询 init.svc.leap_logcat 复核
            } catch (Throwable t) {
                Logger.warn(TAG, "closeLogServer 异常: " + t);
                return false;
            }
        }

        @Override public boolean openLogServer() {
            try {
                com.c11.cartool.vehicle.SystemSdkBridge.Result r =
                        com.c11.cartool.vehicle.SystemSdkBridge.openLogServer();
                return r != null;
            } catch (Throwable t) {
                Logger.warn(TAG, "openLogServer 异常: " + t);
                return false;
            }
        }

        @Override public boolean isLogServiceRegistered() {
            try { return LeapmotorBridge.serviceExists("system_log_service"); }
            catch (Throwable t) { return false; }
        }

        @Override public boolean injectDf() {
            try {
                long t0 = SystemClockElapsed();
                DfExecutor.Result r = DfExecutor.execute(ctx, true);
                long cost = SystemClockElapsed() - t0;
                String out = r == null ? "" : oneLine(r.dfxOut);
                boolean ok = r != null && r.transformOk && r.nativePath != null
                        && r.error == null && BootAdbManager.dfxOutputIndicatesSuccess(r.dfxOut);
                Logger.info(TAG, "DF inject " + cost + "ms transformOk=" + (r != null && r.transformOk)
                        + " native=" + (r != null && r.nativePath != null) + " err="
                        + (r == null ? "null" : r.error) + " out=" + limit(out, 320));
                return ok;
            } catch (Throwable t) {
                Logger.warn(TAG, "DF inject 异常: " + t);
                return false;
            }
        }

        @Override public boolean triggerSyncLog() {
            try {
                String s = LeapmotorBridge.callSyncLog("system_log_service");
                Logger.info(TAG, "syncLog -> " + limit(s, 160));
                return s != null && s.startsWith("transact ok=true");
            } catch (Throwable t) {
                Logger.warn(TAG, "syncLog 异常: " + t);
                return false;
            }
        }

        @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }

        private static long SystemClockElapsed() { return android.os.SystemClock.elapsedRealtime(); }

        private static String readProp(String name) {
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                try {
                    Object v = sp.getMethod("get", String.class, String.class).invoke(null, name, "");
                    return v == null ? "" : String.valueOf(v).trim();
                } catch (NoSuchMethodException nsme) {
                    Object v = sp.getMethod("get", String.class).invoke(null, name);
                    return v == null ? "" : String.valueOf(v).trim();
                }
            } catch (Throwable ignored) { }
            try {
                Sh.Result r = Sh.runDirect("getprop " + name, 1500);
                return r == null || r.out == null ? "" : r.out.trim();
            } catch (Throwable t) {
                return "";
            }
        }

        private static String oneLine(String s) {
            return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim();
        }

        private static String limit(String s, int n) {
            if (s == null) return "";
            return s.length() <= n ? s : s.substring(0, n) + "...";
        }
    }
}
