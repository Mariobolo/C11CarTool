package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;

/**
 * c11d 自动部署/拉起（2026-12-22 rc.4 初版；rc.6 增加状态机/进度/自动权限补齐/服务启动预热）。
 *
 * <p>由底座服务启动、/api/exec、native SOME/IP 发布或主页修复触发：
 * 1) assets/c11d -> /sdcard/.c/c11d.bin，读取/生成 token；
 * 2) 通过一次 pump 执行 cp -> /dev/c11d + chmod + exec c11d；
 * 3) 轮询 ping；就绪后自动调用 SelfCheck.repairPrivileged 补齐存储/未知来源/车控写权限与目录；
 * 4) 有界重试（最多 12 轮，每轮等待+探活约 6s），失败保留 pump 通道并记录 failed 原因供 UI 重试。</p>
 *
 * <p>statusJson() 供主页 LED/修复按钮轮询展示“预热中 第 N/12 次 · 阶段 · 已用 Xs”，不会在预热期间
 * 误报失败。</p>
 */
public final class C11dBootstrap {
    private static final String TAG = "C11dBootstrap";
    private static final String ASSET = "c11d";
    private static final String DIR = "/sdcard/.c";
    private static final String LOCAL_BIN = DIR + "/c11d.bin";
    private static final String TOKEN_FILE = C11dChannel.TOKEN_FILE;
    private static final String DEV_BIN = "/dev/c11d";
    private static final int PORT = C11dChannel.PORT;
    private static final int MAX_ATTEMPTS = 12;

    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static volatile String phase = "idle";
    private static volatile String message = "未启动";
    private static volatile String lastError = "";
    private static volatile long startedAt = 0L;
    private static volatile long updatedAt = 0L;
    private static volatile boolean ready = false;
    private static volatile int attempt = 0;

    private C11dBootstrap() { }

    public static boolean isRunning() { return RUNNING.get(); }

    /** UI 轮询的状态：{running,ready,phase,message,attempt,maxAttempts,lastError,elapsedMs}。 */
    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            o.put("running", RUNNING.get());
            o.put("ready", ready);
            o.put("phase", phase);
            o.put("message", message);
            o.put("attempt", attempt);
            o.put("maxAttempts", MAX_ATTEMPTS);
            o.put("lastError", lastError == null ? "" : lastError);
            o.put("elapsedMs", startedAt <= 0 ? 0L : Math.max(0L, now - startedAt));
            o.put("updatedAt", updatedAt);
        } catch (Throwable ignored) { }
        return o;
    }

    private static void setPhase(String p, String msg) {
        phase = p;
        if (msg != null) message = msg;
        updatedAt = System.currentTimeMillis();
    }

    /** 异步触发（幂等，已有 bootstrap 在跑则忽略；c11d 已可用直接记 ready）。 */
    public static void requestAsync(final Context ctx) {
        if (ctx == null) return;
        if (C11dChannel.isAvailable()) {
            ready = true;
            phase = "ready";
            message = "c11d 已运行";
            updatedAt = System.currentTimeMillis();
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context app = ctx.getApplicationContext();
        startedAt = System.currentTimeMillis();
        updatedAt = startedAt;
        ready = false;
        attempt = 0;
        lastError = "";
        setPhase("queued", "已排队自动预热 c11d…");
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    runOnce(app);
                } catch (Throwable e) {
                    Log.w(TAG, "bootstrap 异常: " + e);
                    lastError = String.valueOf(e);
                    setPhase("failed", "c11d 预热异常: " + e);
                } finally {
                    RUNNING.set(false);
                    updatedAt = System.currentTimeMillis();
                    if (!ready && phase != null && !"failed".equals(phase)) {
                        setPhase("failed", "c11d 预热未成功（仍可用 pump；可点修复重试）");
                    }
                }
            }
        }, "c11d-bootstrap");
        t.setDaemon(true);
        t.start();
    }

    private static void runOnce(Context ctx) {
        // 0) 存储权限/可写前置（新装未授权时必须先由系统弹窗允许；避免这里误报 pending）
        if (!SelfCheck.storagePermissionGranted(ctx) || !SelfCheck.probeStorage()) {
            lastError = "PERMISSION_STORAGE: 存储权限未授予或 /sdcard/.c 不可写";
            phase = "storage_needed";
            message = "需要先允许存储权限（首次系统弹窗）；授权后会自动预热 c11d";
            updatedAt = System.currentTimeMillis();
            return;
        }
        // 1) 解压 assets/c11d 到 /sdcard/.c/c11d.bin
        try {
            setPhase("extract", "解压 c11d.bin…");
            File dir = new File(DIR);
            if (!dir.exists()) dir.mkdirs();
            InputStream is = ctx.getAssets().open(ASSET);
            FileOutputStream fos = new FileOutputStream(LOCAL_BIN);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close();
            is.close();
            Log.i(TAG, "已解压 c11d 到 " + LOCAL_BIN + " (" + new File(LOCAL_BIN).length() + " B)");
        } catch (Throwable e) {
            Log.w(TAG, "解压 c11d 失败: " + e);
            lastError = "解压 c11d 失败: " + e;
            setPhase("failed", "解压 c11d 失败：" + e);
            return;
        }

        // 2) token：已有非空则用；否则生成 44 字符随机 token
        setPhase("token", "准备 c11d token…");
        String tok = readToken();
        if (tok == null || tok.isEmpty()) {
            tok = genToken();
            try {
                FileOutputStream fos = new FileOutputStream(TOKEN_FILE);
                fos.write(tok.getBytes("UTF-8"));
                fos.close();
                Log.i(TAG, "已生成 c11d token (" + tok.length() + " chars) -> " + TOKEN_FILE);
            } catch (Throwable e) {
                Log.w(TAG, "写 token 失败: " + e);
                lastError = "写 token 失败: " + e;
                setPhase("failed", "写 c11d token 失败：" + e);
                return;
            }
        }
        C11dChannel.invalidateAvailabilityCache();

        // 3) 有界重试：等待 pump 锁释放 → pump 部署+拉起 → 探活
        String cmd = "cp " + LOCAL_BIN + " " + DEV_BIN
                + " && chmod 755 " + DEV_BIN
                + " && exec " + DEV_BIN + " --port " + PORT + " --token-file " + TOKEN_FILE;
        for (int i = 1; i <= MAX_ATTEMPTS; i++) {
            attempt = i;
            setPhase("wait_lock", "第 " + i + "/" + MAX_ATTEMPTS + " 次：等待特权通道空闲…");
            sleep(2000L);
            if (C11dChannel.isAvailable()) {
                onReady(ctx, i);
                return;
            }
            setPhase("pump_start", "第 " + i + "/" + MAX_ATTEMPTS + " 次：部署并拉起 c11d（pump/DF 约 15–25s）…");
            Sh.Result r = null;
            try { r = Sh.run(cmd, 30000L); } catch (Throwable e) { Log.w(TAG, "pump 拉起异常: " + e); }
            if (r != null) {
                Log.i(TAG, "bootstrap attempt " + i + " channel=" + r.channel
                        + " exit=" + r.exit + " failReason=" + r.failReason);
            }
            setPhase("probe", "第 " + i + "/" + MAX_ATTEMPTS + " 次：探活 c11d…");
            for (int k = 0; k < 8; k++) {
                sleep(500L);
                C11dChannel.invalidateAvailabilityCache();
                if (C11dChannel.isAvailable()) {
                    onReady(ctx, i);
                    return;
                }
            }
        }
        lastError = "c11d 预热未成功（" + MAX_ATTEMPTS + " 次后仍不可用）";
        setPhase("failed", "c11d 预热未成功；仍可用 pump，可再点修复重试");
        Log.w(TAG, "c11d bootstrap 未成功，保持/回退 pump 通道");
    }

    /** c11d 就绪：自动补齐底座权限/目录（高度自动化，无需用户点修复），再标记 ready。 */
    private static void onReady(Context ctx, int atAttempt) {
        ready = true;
        phase = "heal_permissions";
        message = "c11d 已就绪（第 " + atAttempt + " 次）；正在自动补齐底座权限…";
        updatedAt = System.currentTimeMillis();
        try {
            JSONObject r = SelfCheck.repairPrivileged(ctx);
            Log.i(TAG, "auto repair after c11d ready: " + r);
        } catch (Throwable t) {
            Log.w(TAG, "auto repair after c11d ready failed: " + t);
        }
        setPhase("ready", "c11d 常驻已就绪，权限已自动补齐");
        Log.i(TAG, "c11d 启动成功（attempt " + atAttempt + "）并完成自动权限修复");
    }

    private static String readToken() {
        try { return Sh.readTextFile(TOKEN_FILE); } catch (Throwable ignored) { return ""; }
    }

    private static String genToken() {
        byte[] b = new byte[22];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder("c11d");
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
