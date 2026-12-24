package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * c11d 自动部署/拉起（rc.8 诊断增强版）。
 *
 * 根因修复：旧版 Sh.run(cmd, 30000L) 让 pump 预算只有 30s；pump 一次完整流程含 df-run +
 * logserver close(1.8s)/open(9s) + trigger + 最多 20s 轮询；30s 预算常在真正触发/探活前耗尽。
 * 现在给足 60s 预算、每轮后额外探活 12s，只有明确命令失败才提前停止；并在失败时保留
 * 通道/exit/failReason/耗时/pump 输出尾部/探活结果，供主页“复制诊断信息”反馈。
 *
 * 注意：pump 锁只在底座进程内生效；车机其它程序（BootAdb/日志工具/其它用 DF 的 App）
 * 可能占用同一日志服务或覆写 /sdcard/.c/run，诊断里会记录 pump 忙/输出为空/无退出标记等线索。
 */
public final class C11dBootstrap {
    private static final String TAG = "C11dBootstrap";
    private static final String ASSET = "c11d";
    private static final String DIR = "/sdcard/.c";
    private static final String LOCAL_BIN = DIR + "/c11d.bin";
    private static final String TOKEN_FILE = C11dChannel.TOKEN_FILE;
    private static final String DEV_BIN = "/dev/c11d";
    private static final int PORT = C11dChannel.PORT;
    /** 6 轮上限；每轮 pump 预算 60s + 探活 12s（正常首轮约 15~35s）。 */
    private static final int MAX_ATTEMPTS = 6;
    private static final long PUMP_TIMEOUT_MS = 60000L;

    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static volatile String phase = "idle";
    private static volatile String message = "未启动";
    private static volatile String lastError = "";
    private static volatile long startedAt = 0L, updatedAt = 0L;
    private static volatile boolean ready = false;
    private static volatile long lastReadyAt = 0L;
    private static volatile int attempt = 0;
    private static volatile String lastChannel = "", lastExit = "", lastFailReason = "", lastOutput = "", lastProbe = "", lastDuration = "";
    private static volatile String lastPumpStage = "", lastPingDetail = "", lastPumpProbe = "";
    private static final List<String> LOGS = new ArrayList<String>();

    private C11dBootstrap() { }

    public static boolean isRunning() { return RUNNING.get(); }

    /** 最近一次 c11d 就绪时间（0=从未）；用于 /api/exec、native 发布避免刚就绪就再触发 bootstrap。 */
    public static boolean wasReadyWithin(long windowMs) {
        long t = lastReadyAt;
        return t > 0L && System.currentTimeMillis() - t <= Math.max(0L, windowMs);
    }
    public static long lastReadyAt() { return lastReadyAt; }

    private static void setPhase(String p, String msg) {
        phase = p;
        if (msg != null) message = msg;
        updatedAt = System.currentTimeMillis();
    }
    private static String now() { return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()); }
    private static String tail(String s, int max) {
        if (s == null) return "";
        s = s.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return s.length() <= max ? s : "…" + s.substring(s.length() - max);
    }
    private static synchronized void logLine(String line) {
        LOGS.add(now() + " " + line);
        while (LOGS.size() > 24) LOGS.remove(0);
    }

    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            long nowMs = System.currentTimeMillis();
            o.put("running", RUNNING.get());
            o.put("ready", ready);
            o.put("phase", phase);
            o.put("message", message);
            o.put("attempt", attempt);
            o.put("maxAttempts", MAX_ATTEMPTS);
            o.put("lastError", lastError == null ? "" : lastError);
            o.put("elapsedMs", startedAt <= 0 ? 0L : Math.max(0L, nowMs - startedAt));
            o.put("updatedAt", updatedAt);
            o.put("lastReadyAt", lastReadyAt);
            o.put("lastChannel", lastChannel);
            o.put("lastExit", lastExit);
            o.put("lastFailReason", lastFailReason);
            o.put("lastDuration", lastDuration);
            o.put("lastOutput", lastOutput);
            o.put("lastProbe", lastProbe);
            o.put("lastPumpStage", lastPumpStage);
            o.put("lastPingDetail", lastPingDetail);
            o.put("lastPumpProbe", lastPumpProbe);
        } catch (Throwable ignored) { }
        return o;
    }

    public static synchronized String attemptLogsText() { return android.text.TextUtils.join("\n", LOGS); }

    /** 主页短诊断（一行/两行），便于直接看最近失败点。 */
    public static String lastAttemptSummary() {
        if (LOGS.isEmpty()) return "";
        String last = LOGS.get(LOGS.size() - 1);
        return last;
    }

    /** 完整可复制诊断（不含 token 明文；用于车友反馈）。 */
    public static String diagnosticText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("=== C11Privilege 底座诊断（复制给开发者） ===\n");
            sb.append("生成时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
            sb.append("baseVersion: ").append("0.9.0-rc.12").append('\n');
            JSONObject st = statusJson();
            sb.append("bootstrap: ").append(st.toString()).append('\n');
            String tok = "";
            try { tok = Sh.readTextFile(TOKEN_FILE); } catch (Throwable ignored) { }
            tok = tok == null ? "" : tok.trim();
            sb.append("tokenFile: ").append(new File(TOKEN_FILE).exists() ? "exists" : "missing").append(" len=").append(tok.length()).append('\n');
            File bin = new File(LOCAL_BIN);
            sb.append("c11d.bin: ").append(bin.exists() ? bin.length() + " B" : "missing").append('\n');
            sb.append("c11dAvailable(ping): ").append(C11dChannel.isAvailable()).append('\n');
            sb.append("pumpBusy(in-process): ").append(ExecChannels.PumpChannel.isBusy()).append('\n');
            try {
                InputStream dfx = ctx.getAssets().open("dfx"); sb.append("asset dfx: present\n"); dfx.close();
            } catch (Throwable t) { sb.append("asset dfx: MISSING\n"); }
            try {
                InputStream binAsset = ctx.getAssets().open("c11d"); sb.append("asset c11d: present\n"); binAsset.close();
            } catch (Throwable t) { sb.append("asset c11d: MISSING\n"); }
            sb.append("lastChannel=").append(lastChannel).append(" lastExit=").append(lastExit)
                    .append(" failReason=").append(lastFailReason).append(" duration=").append(lastDuration)
                    .append(" lastProbe=").append(lastProbe).append('\n');
            sb.append("lastOutput=").append(lastOutput).append('\n');
            sb.append("lastPingDetail=").append(lastPingDetail).append('\n');
            sb.append("lastReadyAt=").append(lastReadyAt).append(" c11d.lastOkAt=").append(C11dChannel.lastOkAt()).append(" c11d.lastLostAt=").append(C11dChannel.lastLostAt()).append('\n');
            sb.append("lastPumpStage=").append(lastPumpStage).append('\n');
            sb.append("lastPumpProbe=").append(lastPumpProbe).append('\n');
            sb.append("--- attempt logs ---\n").append(attemptLogsText()).append('\n');
            sb.append("提示: pump 忙/无输出/无退出标记 可能由 BootAdb、日志工具或其它写 /sdcard/.c/run 的 App 冲突引起；\n");
            sb.append("      若 lastOutput 含 Permission denied/SELinux/cannot execute/Address already in use 请一并反馈。\n");
        } catch (Throwable t) { sb.append("diagnostic error: ").append(t).append('\n'); }
        return sb.toString();
    }

    public static void requestAsync(final Context ctx) {
        if (ctx == null) return;
        if (C11dChannel.isAvailable()) {
            ready = true; lastReadyAt = System.currentTimeMillis(); phase = "ready"; message = "c11d 已运行"; updatedAt = lastReadyAt;
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context app = ctx.getApplicationContext();
        startedAt = System.currentTimeMillis(); updatedAt = startedAt; ready = false; attempt = 0; lastError = "";
        lastChannel = lastExit = lastFailReason = lastOutput = lastProbe = lastDuration = ""; lastPumpStage = lastPingDetail = lastPumpProbe = "";
        synchronized (C11dBootstrap.class) { LOGS.clear(); }
        logLine("requestAsync start");
        setPhase("queued", "已排队自动预热 c11d（每轮 pump 最长 60s，正常约 15–30s）…");
        Thread t = new Thread(new Runnable() { @Override public void run() {
            try { runOnce(app); }
            catch (Throwable e) {
                Log.w(TAG, "bootstrap 异常: " + e);
                lastError = "bootstrap 异常: " + e; logLine("exception: " + e);
                setPhase("failed", "c11d 预热异常: " + e);
            } finally {
                RUNNING.set(false); updatedAt = System.currentTimeMillis();
                if (!ready && phase != null && !"failed".equals(phase) && !"storage_needed".equals(phase)) {
                    String err = lastError == null || lastError.isEmpty() ? "未知原因" : lastError;
                    setPhase("failed", "c11d 预热未成功：" + tail(err, 120) + "（已保留诊断，可复制反馈/重试）");
                }
            }
        }}, "c11d-bootstrap");
        t.setDaemon(true); t.start();
    }

    private static void runOnce(Context ctx) {
        if (!SelfCheck.storagePermissionGranted(ctx) || !SelfCheck.probeStorage()) {
            lastError = "PERMISSION_STORAGE: 存储权限未授予或 /sdcard/.c 不可写";
            phase = "storage_needed"; message = "需要先允许存储权限（首次系统弹窗）；授权后会自动预热 c11d";
            updatedAt = System.currentTimeMillis(); logLine("storage check failed: " + lastError);
            return;
        }
        try {
            setPhase("extract", "解压 c11d.bin…");
            File dir = new File(DIR); if (!dir.exists()) dir.mkdirs();
            InputStream is = ctx.getAssets().open(ASSET);
            FileOutputStream fos = new FileOutputStream(LOCAL_BIN);
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.flush(); try { fos.getFD().sync(); } catch (Throwable ignored) { } fos.close(); is.close();
            logLine("extracted c11d.bin size=" + new File(LOCAL_BIN).length());
            if (new File(LOCAL_BIN).length() <= 0) throw new Exception("c11d.bin empty");
        } catch (Throwable e) {
            lastError = "解压 c11d 失败: " + e; logLine("extract failed: " + e);
            setPhase("failed", "解压 c11d 失败：" + e); return;
        }
        setPhase("token", "准备 c11d token…");
        String tok = readToken();
        if (tok == null || tok.isEmpty()) {
            tok = genToken();
            try {
                FileOutputStream fos = new FileOutputStream(TOKEN_FILE);
                fos.write(tok.getBytes("UTF-8")); fos.close();
                logLine("token generated len=" + tok.length());
            } catch (Throwable e) {
                lastError = "写 token 失败: " + e; logLine("token write failed: " + e);
                setPhase("failed", "写 c11d token 失败：" + e); return;
            }
        } else logLine("existing token len=" + tok.length());
        C11dChannel.invalidateAvailabilityCache();

        String cmd = "cp " + LOCAL_BIN + " " + DEV_BIN + " && chmod 755 " + DEV_BIN
                + " && exec " + DEV_BIN + " --port " + PORT + " --token-file " + TOKEN_FILE;
        boolean pumpProbeDone = false;
        for (int i = 1; i <= MAX_ATTEMPTS; i++) {
            attempt = i;
            if (i > 1) sleep(1800L);
            setPhase("wait_lock", "第 " + i + "/" + MAX_ATTEMPTS + " 次：等待/申请 pump…（正常约 15–35s）");
            sleep(i == 1 ? 1200L : 200L);
            if (C11dChannel.isAvailable()) { onReady(ctx, i, "already_available"); return; }
            setPhase("pump_start", "第 " + i + "/" + MAX_ATTEMPTS + " 次：pump 部署并拉起 c11d（预算最长 60s）…");
            long t0 = System.currentTimeMillis();
            Sh.Result r = null;
            try { r = Sh.run(cmd, PUMP_TIMEOUT_MS); } catch (Throwable e) { logLine("attempt " + i + " Sh.run exception: " + e); }
            long dur = System.currentTimeMillis() - t0;
            lastPumpStage = tail(ExecChannels.PumpChannel.lastStage(), 420);
            lastChannel = r == null ? "null" : (r.channel == null ? "?" : r.channel);
            lastExit = r == null ? "?" : String.valueOf(r.exit);
            lastFailReason = r == null ? "null_result" : (r.failReason == null ? "" : r.failReason);
            lastDuration = String.format(Locale.US, "%.1fs", dur / 1000.0);
            String out = r == null ? "" : tail((r.out == null ? "" : r.out) + " " + (r.err == null ? "" : r.err), 480);
            lastOutput = out;
            logLine("attempt " + i + "/" + MAX_ATTEMPTS + " ch=" + lastChannel + " exit=" + lastExit + " fail=" + lastFailReason
                    + " dur=" + lastDuration + " out=[" + out + "] stage=[" + lastPumpStage + "]");
            // 探活：给 pump 触发后的 c11d 最多 12s（pump 自身可能已等一部分）
            setPhase("probe", "第 " + i + "/" + MAX_ATTEMPTS + " 次：探活 c11d（通道=" + lastChannel + " exit=" + lastExit + "）…");
            boolean up = false;
            for (int k = 0; k < 24; k++) {
                sleep(500L);
                C11dChannel.invalidateAvailabilityCache();
                if (C11dChannel.isAvailable()) { up = true; break; }
            }
            if (up) { lastProbe = "available"; lastPingDetail = "pong"; }
            else { lastPingDetail = pingDetail(tok); lastProbe = "no_pong(" + lastPingDetail + ")"; }
            logLine("attempt " + i + " probe=" + lastProbe);
            if (up) { onReady(ctx, i, lastChannel); return; }
            // [rc.8-hotfix] 失败后做一次 pump echo 自检：区分“pump 本身没执行命令”与“c11d 启动/认证问题”
            if (!pumpProbeDone) {
                pumpProbeDone = true;
                setPhase("pump_probe", "第 " + i + " 次失败后：pump 自检（echo C11_PUMP_PROBE_OK）…");
                Sh.Result pr = null;
                try { pr = Sh.run("echo C11_PUMP_PROBE_OK", PUMP_TIMEOUT_MS); } catch (Throwable t) { logLine("pump preflight exception: " + t); }
                String pout = pr == null ? "" : tail((pr.out == null ? "" : pr.out) + " " + (pr.err == null ? "" : pr.err), 200);
                lastPumpProbe = "ch=" + (pr == null ? "null" : pr.channel) + " exit=" + (pr == null ? "?" : pr.exit)
                        + " fail=" + (pr == null ? "" : pr.failReason) + " dur=" + (pr == null ? "?" : (System.currentTimeMillis() - t0 - dur) + "ms")
                        + " out=[" + pout + "] stage=[" + tail(ExecChannels.PumpChannel.lastStage(), 320) + "]";
                logLine("pump preflight: " + lastPumpProbe);
                boolean probeOk = pr != null && pr.ok() && pr.out != null && pr.out.contains("C11_PUMP_PROBE_OK");
                if (!probeOk) {
                    lastError = "pump 通道自检失败（连 echo 都没有正常返回）：pump 本身未真正执行命令；可能 DF/hook 未落、logserver 重建/trigger 失败，或被其它程序占用/覆盖 /sdcard/.c/run；" + lastPumpProbe;
                    setPhase("failed", "pump 通道自检失败：echo 未返回（DF/trigger 冲突或外部占用）；请复制诊断反馈");
                    break;
                }
            }
            boolean explicitFailure = r != null && !r.channelFailed && !r.timeout && !r.incomplete && r.failReason == null && r.exit > 0;
            if (Sh.Result.FAIL_CHANNEL_BUSY.equals(lastFailReason)) {
                lastError = "pump 被占用（其它程序/BootAdb/日志工具正在执行；本轮未真正执行）";
            } else if (explicitFailure) {
                lastError = "pump 命令执行失败 exit=" + r.exit + "：" + tail((r.out == null ? "" : r.out) + " " + (r.err == null ? "" : r.err), 300);
                setPhase("failed", "c11d 启动命令失败（第 " + i + " 次，exit=" + r.exit + "）：" + tail(lastError, 140));
                break; // 明确失败不再机械重试，保留现场供诊断
            } else if (lastOutput.isEmpty()) {
                lastError = "pump 无输出/未收到退出标记（可能未真正触发：被其它程序占用、DF/hook 未落、日志服务异常）";
            } else if (lastFailReason.contains("timeout") || (r != null && r.incomplete)) {
                lastError = "pump 已触发但超时/未收到退出标记（c11d 常驻属预期），探活 12s 仍无响应：可能 c11d 启动失败/崩溃、/dev 不可执行、SELinux 拒绝或旧进程 token 不一致；输出=" + tail(lastOutput, 200);
            } else {
                lastError = "第 " + i + " 次未成功（ch=" + lastChannel + " exit=" + lastExit + " fail=" + lastFailReason + "）：" + tail(lastOutput, 240);
            }
            setPhase("retry_wait", "第 " + i + "/" + MAX_ATTEMPTS + " 次未成功：" + tail(lastError, 100) + "；准备重试…");
        }
        if (lastError == null || lastError.isEmpty()) lastError = "c11d 预热未成功（" + MAX_ATTEMPTS + " 次后仍不可用）";
        logLine("bootstrap failed: " + lastError);
        setPhase("failed", "c11d 预热未成功：" + tail(lastError, 130) + "（可复制诊断反馈/再点修复重试）");
        Log.w(TAG, "c11d bootstrap failed: " + lastError);
    }

    private static void onReady(Context ctx, int atAttempt, String via) {
        ready = true; lastReadyAt = System.currentTimeMillis(); phase = "heal_permissions";
        message = "c11d 已就绪（第 " + atAttempt + "/" + MAX_ATTEMPTS + " 次，通道=" + (via == null ? "" : via) + "）；正在自动补齐底座权限…";
        updatedAt = System.currentTimeMillis();
        logLine("READY attempt=" + atAttempt + " channel=" + via + " len=" + String.format(Locale.US, "%.1fs", (System.currentTimeMillis() - startedAt) / 1000.0));
        try { JSONObject r = SelfCheck.repairPrivileged(ctx); logLine("auto repair: " + tail(r.toString(), 200)); }
        catch (Throwable t) { logLine("auto repair failed: " + t); }
        setPhase("ready", "c11d 常驻已就绪（第 " + atAttempt + " 次，通道=" + (via == null ? "" : via) + "），权限已自动补齐");
        Log.i(TAG, "c11d 启动成功（attempt " + atAttempt + " via " + via + "）并完成自动权限修复");
    }

    private static String pingDetail(String tok) {
        try {
            C11dClient.Result pr = new C11dClient("127.0.0.1", PORT, tok == null ? "" : tok, 800).ping();
            if (pr == null) return "null";
            if (pr.ok && pr.pong) return "pong";
            String e = pr.error == null || pr.error.isEmpty() ? pr.raw : pr.error;
            return "error=" + tail(e, 100);
        } catch (Throwable t) { return "exception=" + t; }
    }

    private static String readToken() {
        try { return Sh.readTextFile(TOKEN_FILE); } catch (Throwable ignored) { return ""; }
    }
    private static String genToken() {
        byte[] b = new byte[22]; new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder("c11d");
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }
    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
