package com.c11.cartool.install;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.c11.cartool.Sh;
import com.c11.cartool.SelfCheck;
import com.c11.cartool.update.UpdateManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * C11 底座统一安装引擎（2026-12-22）。
 *
 * <p>目标：一键/尽量后台静默安装，兼容“更新升级”与“首次安装”两类场景：
 * <ul>
 *   <li>读取来源：本地路径（/sdcard/...）或 content:// URI；接受 .apk / .apk.1 / .apk.1.1，统一复制到
 *       /sdcard/.c/install_&lt;id&gt;.apk 再安装（规范扩展名、可被子进程访问）；</li>
 *   <li>校验：解析 APK 包名/versionCode/签名；若已安装，签名必须一致；</li>
 *   <li>auto/upgrade：pm install -r --install-reason 64 → pm install -r → shellinstall.dex → 系统安装器确认；</li>
 *   <li>first：pm install -r --install-reason 64 → shellinstall.dex → 系统安装器确认；</li>
 *   <li>system：直接提交系统安装器；shell：仅 shellinstall.dex；pm/adb：仅 pm 链；</li>
 *   <li>安装过程在后台线程，Toast 心跳每 3 秒 + 通知栏安装进度；底座 PrivilegeService 前台常驻通知(1001)
 *       保持进程存活，安装进度用独立通知 1002（结束自动取消）；</li>
 *   <li>有界尝试（最长约 2 分钟/步）、结果状态可供 /api/install?op=status 查询。</li>
 * </ul>
 * 不写系统分区，不做签名绕过；silent 依赖底座已有 c11d/pump 特权通道与 shellinstall.dex(0x40)。
 */
public final class InstallEngine {
    private static final String TAG = "C11Install";
    public static final String WORK_DIR = "/sdcard/.c";
    public static final String DEX_REMOTE = WORK_DIR + "/shellinstall.dex";
    private static final String ASSET_DEX = "shellinstall.dex";
    private static final long MAX_APK_BYTES = 256L * 1024 * 1024;
    private static final int NOTIFY_ID = 1002;
    private static final String CH = "c11_install";
    private static final String[] MODES = {"auto", "upgrade", "first", "pm", "adb", "shell", "system"};

    private static final ReentrantLock LOCK = new ReentrantLock(true);
    private static final AtomicInteger SEQ = new AtomicInteger(0);
    private static volatile Job currentJob;
    private static volatile JSONObject lastResult;

    private InstallEngine() { }

    public interface Progress {
        void onProgress(String phase, int percent, String msg);
    }

    public static final class Result {
        public boolean ok;
        public String status = "FAILED";
        public String message = "";
        public String modeUsed = "";
        public String pkg = "";
        public int versionCode;
        public String versionName = "";
        public long elapsedMs;
        public String jobId = "";
        public JSONArray attempts = new JSONArray();

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("success", ok);
                o.put("ok", ok);
                o.put("status", status);
                o.put("message", message);
                o.put("modeUsed", modeUsed);
                o.put("packageName", pkg);
                o.put("versionCode", versionCode);
                o.put("versionName", versionName);
                o.put("elapsedMs", elapsedMs);
                o.put("jobId", jobId);
                o.put("attempts", attempts);
            } catch (Throwable ignored) { }
            return o;
        }
    }

    private static final class Job {
        final String id;
        final String source;
        final String requestedMode;
        volatile String pkg = "";
        volatile String phase = "queued";
        volatile String message = "排队中";
        volatile long startMs = System.currentTimeMillis();
        volatile long endMs;
        volatile boolean running = true;
        int versionCode;

        Job(String id, String source, String mode) {
            this.id = id;
            this.source = source;
            this.requestedMode = mode;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("jobId", id);
                o.put("state", running ? "running" : (phase.equals("failed") ? "failed" : "done"));
                o.put("phase", phase);
                o.put("message", message);
                o.put("mode", requestedMode);
                o.put("packageName", pkg);
                o.put("versionCode", versionCode);
                long end = endMs > 0 ? endMs : System.currentTimeMillis();
                o.put("elapsedMs", Math.max(0, end - startMs));
            } catch (Throwable ignored) { }
            return o;
        }
    }

    public static String modesJson() {
        JSONArray a = new JSONArray();
        for (String m : MODES) a.put(m);
        return a.toString();
    }

    public static boolean isValidMode(String mode) {
        if (mode == null) return false;
        for (String m : MODES) if (m.equalsIgnoreCase(mode)) return true;
        return false;
    }

    /** 查询当前/最近一次安装任务（供 /api/install?op=status）。 */
    public static JSONObject statusJson() {
        return statusJson(null);
    }

    public static JSONObject statusJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("success", true);
            Job j = currentJob;
            if (j != null) o.put("job", j.toJson());
            JSONObject lr = lastResult;
            if (lr != null) o.put("last", lr);
            o.put("modes", new JSONArray(modesJson()));
            o.put("notificationChannel", CH);
            o.put("foregroundServiceNotificationId", 1001);
            o.put("installNotificationId", NOTIFY_ID);
            o.put("accepts", "path=/sdcard/.../x.apk|.apk.1|.apk.1.1 or content:// URI");
            if (ctx != null) o.put("selfCheck", SelfCheck.checkAll(ctx));
        } catch (Throwable ignored) { }
        return o;
    }

    /** 异步启动（/api/install、文件关联）。成功入队返回 queued/job；已有任务运行返回 busy。 */
    public static JSONObject startAsync(final Context ctx, final String source, final String mode) {
        JSONObject out = new JSONObject();
        Job running = currentJob;
        if (running != null && running.running) {
            try {
                out.put("success", false);
                out.put("status", "BUSY");
                out.put("message", "已有安装任务进行中");
                out.put("job", running.toJson());
            } catch (Throwable ignored) { }
            return out;
        }
        final String m = mode == null || mode.trim().isEmpty() ? "auto" : mode.trim().toLowerCase(Locale.US);
        if (!isValidMode(m)) {
            try {
                out.put("success", false);
                out.put("status", "INVALID_MODE");
                out.put("message", "不支持的安装模式：" + m + "（可选 " + modesJson() + "）");
            } catch (Throwable ignored) { }
            return out;
        }
        final Job job = new Job(String.valueOf(SEQ.incrementAndGet()), source, m);
        currentJob = job;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                boolean locked = false;
                try {
                    locked = LOCK.tryLock(1500, TimeUnit.MILLISECONDS);
                    if (!locked) {
                        throw new Exception("另一个安装任务正在占用安装锁");
                    }
                    Result r = runInstall(ctx.getApplicationContext(), source, m, null, job);
                    lastResult = r.toJson();
                } catch (Throwable e) {
                    try {
                        Result r = failResult(job, "FAILED", String.valueOf(e));
                        lastResult = r.toJson();
                    } catch (Throwable ignored) { }
                } finally {
                    if (locked) try { LOCK.unlock(); } catch (Throwable ignored) { }
                    job.running = false;
                    job.endMs = System.currentTimeMillis();
                }
            }
        }, "c11-install-" + job.id);
        t.setDaemon(true);
        t.start();
        try {
            out.put("success", true);
            out.put("queued", true);
            out.put("job", job.toJson());
            out.put("message", "安装任务已入队：" + job.id + " mode=" + m);
        } catch (Throwable ignored) { }
        return out;
    }

    /**
     * 同步安装（更新中心、内部调用）。失败/占用返回 Result；等待安装器完成后返回。
     */
    public static Result installBlocking(Context ctx, String source, String mode, Progress progress) {
        final String m = mode == null || mode.trim().isEmpty() ? "auto" : mode.trim().toLowerCase(Locale.US);
        if (!isValidMode(m)) {
            Result r = new Result();
            r.ok = false; r.status = "INVALID_MODE";
            r.message = "不支持的安装模式：" + m + "（可选 " + modesJson() + "）";
            return r;
        }
        boolean locked;
        try {
            locked = LOCK.tryLock(3000, TimeUnit.MILLISECONDS);
        } catch (Throwable t) { locked = false; }
        if (!locked) {
            Result r = new Result();
            r.ok = false; r.status = "BUSY";
            r.message = "已有安装任务进行中（请稍后或查询 /api/install?op=status）";
            Job j = currentJob;
            if (j != null) r.jobId = j.id;
            return r;
        }
        Job job = new Job(String.valueOf(SEQ.incrementAndGet()), source, m);
        currentJob = job;
        try {
            Result r = runInstall(ctx.getApplicationContext(), source, m, progress, job);
            lastResult = r.toJson();
            return r;
        } catch (Throwable t) {
            return failResult(job, "FAILED", String.valueOf(t));
        } finally {
            job.running = false;
            job.endMs = System.currentTimeMillis();
            try { LOCK.unlock(); } catch (Throwable ignored) { }
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 主流程
    // ══════════════════════════════════════════════════════════════

    private static Result runInstall(final Context ctx, String source, String mode, Progress progress, Job job) {
        long t0 = System.currentTimeMillis();
        Result r = new Result();
        r.jobId = job.id;
        job.running = true;
        job.startMs = t0;
        job.phase = "prepare";
        job.message = "准备安装";
        File tmpApk = null;
        File stageApk = null;
        startHeartbeat(ctx, job);
        notifyProgress(ctx, "准备安装：" + shortSrc(source) + " · mode=" + mode);
        toast(ctx, "C11 安装开始：" + shortSrc(source) + "（mode=" + mode + "）");
        try {
            progress(progress, "prepare", 0, "规范化 APK 来源…");
            tmpApk = prepareApk(ctx, source, job);
            PackageManager pm = ctx.getPackageManager();
            PackageInfo ai = pm.getPackageArchiveInfo(tmpApk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (ai == null) throw new Exception("APK 解析失败（文件损坏或不是有效 APK）");
            final String pkg = ai.packageName;
            if (pkg == null || pkg.isEmpty()) throw new Exception("APK 无包名");
            final int newCode = (int) (Build.VERSION.SDK_INT >= 28 ? ai.getLongVersionCode() : ai.versionCode);
            job.pkg = pkg;
            job.versionCode = newCode;
            r.pkg = pkg;
            r.versionCode = newCode;
            r.versionName = ai.versionName == null ? "" : ai.versionName;
            job.phase = "verify";
            job.message = "校验 APK / 签名";
            progress(progress, "verify", 5, "校验 APK：" + pkg + " v" + r.versionName + " (" + newCode + ")");

            PackageInfo cur = null;
            try { cur = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES); } catch (Throwable ignored) { }
            boolean installedBefore = cur != null;
            int beforeCode = cur == null ? -1
                    : (int) (Build.VERSION.SDK_INT >= 28 ? cur.getLongVersionCode() : cur.versionCode);
            if (installedBefore) {
                String sNew = signerSha(ai), sCur = signerSha(cur);
                if (sNew != null && sCur != null && !sNew.equalsIgnoreCase(sCur)) {
                    throw new Exception("签名不一致，拒绝升级安装（已装 " + safe(sCur) + "…，新包 " + safe(sNew) + "…）");
                }
            }

            String m = mode;
            if ("auto".equals(m)) m = installedBefore ? "upgrade" : "first";
            job.phase = "install";
            job.message = "开始安装（" + m + "）";
            r.modeUsed = m;
            if ("system".equals(m)) {
                progress(progress, "install", 95, "提交系统安装器，请确认安装…");
                systemPrompt(ctx, tmpApk, job);
                r.ok = true; r.status = "SYSTEM_PROMPTED";
                r.message = "已提交系统安装器（" + pkg + " v" + r.versionName + "），请在车机屏幕确认安装";
                job.phase = "system_prompted"; job.message = r.message;
                return finishResult(ctx, job, r, t0, progress);
            }

            // [2026-12-22 rc.4] 外部暂存只是特权 pm/shellinstall 的可选前提：
            // 先探针/静默自修；失败也不抛裸 EACCES，直接降级系统安装器（从私有缓存提交）。
            progress(progress, "stage", 10, "检查 /sdcard/.c 写入权限…");
            boolean storageOk = SelfCheck.ensureStorageQuiet(ctx);
            if (storageOk) {
                stageApk = stageToExternal(ctx, tmpApk, job);
            }
            if (stageApk == null) {
                addAttempt(job, r, "stage", "/sdcard/.c/install_" + job.id + ".apk",
                        storageOk ? "external staging failed (I/O)" : "PERMISSION_STORAGE: /sdcard/.c 不可写（存储权限未授予，请到主页点修复）", false);
                job.message = "外部暂存不可用，将回退内部缓存 + 系统安装器";
            }

            // 统一尝试链
            boolean needPlainPm = "upgrade".equals(m) || "pm".equals(m) || "adb".equals(m);
            boolean needShell = !("pm".equals(m) || "adb".equals(m));
            boolean allowSystemFallback = "upgrade".equals(m) || "first".equals(m);

            File privApk = stageApk;
            if (privApk != null) {
                // 1) pm install -r --install-reason 64（shell 模式跳过；system 已提前返回）
                if (!"shell".equals(m)) {
                    if (attemptPm(ctx, job, r, pm, privApk, pkg, newCode, beforeCode, true, progress))
                    return finishSuccess(ctx, job, r, t0, "pm(--install-reason 64)", progress);
                    // 2) pm install -r（已安装覆盖升级 / 普通 Android；首次在 Leapcar 会 -116）
                    if (needPlainPm && attemptPm(ctx, job, r, pm, privApk, pkg, newCode, beforeCode, false, progress))
                        return finishSuccess(ctx, job, r, t0, "pm(-r)", progress);
                }
                // 3) shellinstall.dex 会话安装（installReason=0x40；先特权后本地 app_process 回退）
                if (needShell) {
                    // 3a 特权通道执行 shellinstall
                    if (attemptShellPrivileged(ctx, job, r, pm, privApk, pkg, newCode, beforeCode, progress))
                        return finishSuccess(ctx, job, r, t0, "shellinstall.dex(特权)", progress);
                    // 3b app uid 本地 app_process 回退
                    if (attemptShellLocal(ctx, job, r, pm, privApk, pkg, newCode, beforeCode, progress))
                        return finishSuccess(ctx, job, r, t0, "shellinstall.dex(本地)", progress);
                }
            }

            // 4) 系统安装器确认兜底
            if (allowSystemFallback) {
                progress(progress, "install", 95, stageApk == null ? "外部暂存不可用，提交系统安装器确认…" : "静默安装未成功，提交系统安装器确认…");
                addAttempt(job, r, "system", "PackageInstaller", stageApk == null ? "fallback after permission/staging issue" : "fallback", true);
                systemPrompt(ctx, tmpApk, job);
                r.ok = true; r.status = "SYSTEM_PROMPTED";
                r.message = (stageApk == null
                        ? "存储权限/外部暂存不可用，已回退系统安装器（" + pkg + " v" + r.versionName + "）；请确认，并在主页修复存储权限"
                        : "静默安装未成功，已提交系统安装器（" + pkg + " v" + r.versionName + "），请确认");
                job.phase = "system_prompted"; job.message = r.message;
                return finishResult(ctx, job, r, t0, progress);
            }

            r.ok = false; r.status = "FAILED";
            r.message = "所有安装方式均失败（" + r.attempts.length() + " 次尝试，见 attempts）";
            job.phase = "failed"; job.message = r.message;
            return finishResult(ctx, job, r, t0, progress);
        } catch (Throwable t) {
            Log.w(TAG, "install failed: " + t);
            return finishFail(ctx, job, r, t0, messageOf(t), progress);
        } finally {
            job.running = false;
            job.endMs = System.currentTimeMillis();
            clearProgressNotification(ctx);
            if (tmpApk != null) { try { if (tmpApk.getName().startsWith("install_")) tmpApk.delete(); } catch (Throwable ignored) { } }
            if (stageApk != null) { try { if (stageApk.getName().startsWith("install_")) stageApk.delete(); } catch (Throwable ignored) { } }
        }
    }

    private static Result finishSuccess(Context ctx, Job job, Result r, long t0, String used, Progress progress) {
        r.ok = true;
        r.status = "INSTALLED";
        r.modeUsed = used;
        r.message = "安装成功（" + used + "）：" + r.pkg + " v" + r.versionName + " (" + r.versionCode + ")";
        r.elapsedMs = System.currentTimeMillis() - t0;
        job.phase = "done"; job.message = r.message; job.endMs = System.currentTimeMillis();
        progress(progress, "install", 100, r.message);
        notifyProgress(ctx, r.message);
        toast(ctx, "C11 安装成功：" + r.pkg + " v" + r.versionName);
        Log.i(TAG, r.message + " " + r.elapsedMs + "ms");
        return r;
    }

    private static Result finishResult(Context ctx, Job job, Result r, long t0, Progress progress) {
        if (r.elapsedMs <= 0) r.elapsedMs = System.currentTimeMillis() - t0;
        if (r.ok) {
            notifyProgress(ctx, r.message);
            toast(ctx, "C11 安装：" + r.message);
        } else {
            notifyProgress(ctx, r.message);
            toast(ctx, "C11 安装失败：" + r.message);
        }
        progress(progress, "install", r.ok ? 96 : 0, r.message);
        return r;
    }

    private static Result finishFail(Context ctx, Job job, Result r, long t0, String msg, Progress progress) {
        r.ok = false; r.status = "FAILED"; r.message = msg;
        r.elapsedMs = System.currentTimeMillis() - t0;
        job.phase = "failed"; job.message = msg; job.endMs = System.currentTimeMillis();
        progress(progress, "install", 0, msg);
        notifyProgress(ctx, "安装失败：" + msg);
        toast(ctx, "C11 安装失败：" + msg);
        return r;
    }

    private static Result failResult(Job job, String status, String msg) {
        Result r = new Result();
        r.ok = false; r.status = status; r.message = msg; r.jobId = job.id;
        r.elapsedMs = System.currentTimeMillis() - Math.max(job.startMs, 0);
        return r;
    }

    // ══════════════════════════════════════════════════════════════
    // 来源准备 / 校验
    // ══════════════════════════════════════════════════════════════

    private static File prepareApk(Context ctx, String source, Job job) throws Exception {
        if (source == null || source.trim().isEmpty()) throw new Exception("缺少 APK 来源（path/URI）");
        String src = source.trim();
        InputStream in = null;
        try {
            if (src.startsWith("content://")) {
                Uri uri = Uri.parse(src);
                in = ctx.getContentResolver().openInputStream(uri);
                if (in == null) throw new Exception("无法打开 content URI: " + src);
            } else {
                String path = src.startsWith("file://") ? Uri.parse(src).getPath() : src;
                if (path == null) throw new Exception("无效路径");
                String low = path.toLowerCase(Locale.US);
                boolean okExt = low.endsWith(".apk") || low.endsWith(".apk.1") || low.endsWith(".apk.1.1");
                if (!okExt) throw new Exception("仅接受 .apk / .apk.1 / .apk.1.1 文件");
                try {
                    in = new FileInputStream(path);
                } catch (Throwable e) {
                    if (!SelfCheck.storagePermissionGranted(ctx)) {
                        throw new Exception("PERMISSION_STORAGE_READ: 无法读取 APK 来源（未授予存储权限）；请到底座主页点【修复存储权限】");
                    }
                    throw new Exception("无法读取 APK 来源：" + path + "（" + e.getMessage() + "）");
                }
            }
            // [2026-12-22 rc.4] 始终先复制到 App 私有缓存（内部存储，不需要外部存储权限；供系统安装器直接提交）。
            File dir = new File(ctx.getCacheDir(), "install");
            if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建内部缓存安装目录");
            File out = new File(dir, "install_" + job.id + ".apk");
            job.phase = "copy";
            job.message = "复制到内部缓存 install_" + job.id + ".apk";
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_APK_BYTES) throw new Exception("APK 超过 256MB 上限");
                    fos.write(buf, 0, n);
                }
                fos.flush();
                try { fos.getFD().sync(); } catch (Throwable ignored) { }
            } finally {
                try { fos.close(); } catch (Throwable ignored) { }
            }
            if (!out.exists() || out.length() <= 0) throw new Exception("APK 复制失败/空文件");
            return out;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 可选外部暂存：供特权 pm / shellinstall 通过 /sdcard/.c 读取。
     * 失败（未授予存储权限、目录不可写、I/O）返回 null，由调用方降级系统安装器，不抛 EACCES。
     */
    private static File stageToExternal(Context ctx, File cacheApk, Job job) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            File dir = new File(SelfCheck.WORK_DIR);
            if (!dir.exists() && !dir.mkdirs()) return null;
            File dst = new File(dir, "install_" + job.id + ".apk");
            byte[] buf = new byte[64 * 1024];
            in = new FileInputStream(cacheApk);
            out = new FileOutputStream(dst);
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            try { out.getFD().sync(); } catch (Throwable ignored) { }
            return dst.exists() && dst.length() > 0 ? dst : null;
        } catch (Throwable t) {
            Log.w(TAG, "stageToExternal failed: " + t);
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (out != null) out.close(); } catch (Throwable ignored) { }
        }
    }

    private static boolean verified(PackageManager pm, String pkg, int newCode) {
        try {
            PackageInfo now = pm.getPackageInfo(pkg, 0);
            int code = (int) (Build.VERSION.SDK_INT >= 28 ? now.getLongVersionCode() : now.versionCode);
            return code >= newCode;
        } catch (Throwable t) { return false; }
    }

    private static String signerSha(PackageInfo info) {
        try {
            Signature[] sigs = info.signatures;
            if (sigs == null || sigs.length == 0) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) { return null; }
    }

    // ══════════════════════════════════════════════════════════════
    // 安装方式
    // ══════════════════════════════════════════════════════════════

    private static boolean attemptPm(Context ctx, Job job, Result r, PackageManager pm, File apk, String pkg,
                                  int newCode, int beforeCode, boolean withReason, Progress progress) {
        String label = withReason ? "pm(--install-reason 64)" : "pm(-r)";
        String cmd = "pm install -r " + (withReason ? "--install-reason 64 " : "") + q(apk.getAbsolutePath());
        job.phase = "install " + label;
        job.message = "尝试 " + label;
        progress(progress, "install", 20, "尝试 " + label + "…");
        notifyProgress(ctx, "尝试 " + label + "…");
        String out = "";
        boolean okRes = false;
        try {
            Sh.Result sr = Sh.run(cmd, 120000L);
            out = "exit=" + sr.exit + " channel=" + sr.channel + " ok=" + sr.ok() + " timeout=" + sr.timeout
                    + " failReason=" + sr.failReason + "\n" + safe(sr.out) + "\n" + safe(sr.err);
            okRes = sr.ok();
        } catch (Throwable t) {
            out = "exception: " + t;
        }
        // 无论命令结果，回读确认（超时但实际完成也算成功）
        boolean v = treatAsInstalled(pm, pkg, newCode, beforeCode, okRes);
        addAttempt(job, r, label, cmd, tail(out, 700), v || okRes);
        if (v) {
            job.phase = "installed " + label;
            job.message = label + " 安装核验成功";
        } else if (out.toLowerCase(Locale.US).contains("unknown option") && out.contains("install-reason")) {
            job.message = label + " 不支持 --install-reason（将回退）";
        } else {
            job.message = label + " 未成功（继续回退）";
        }
        return v;
    }

    private static boolean attemptShellPrivileged(Context ctx, Job job, Result r, PackageManager pm, File apk,
                                               String pkg, int newCode, int beforeCode, Progress progress) {
        String label = "shellinstall.dex(特权)";
        job.phase = "install " + label;
        job.message = "尝试 " + label;
        progress(progress, "install", 45, "尝试 " + label + "…");
        notifyProgress(ctx, "尝试 " + label + "…");
        String out = "";
        boolean okRes = false;
        try {
            deployDex(ctx);
            String cmd = "CLASSPATH=" + q(DEX_REMOTE) + " app_process /system ShellInstall "
                    + q(apk.getAbsolutePath()) + " " + q(pkg);
            Sh.Result sr = Sh.run(cmd, 120000L);
            out = "exit=" + sr.exit + " channel=" + sr.channel + " ok=" + sr.ok() + " timeout=" + sr.timeout
                    + " failReason=" + sr.failReason + "\n" + safe(sr.out) + "\n" + safe(sr.err);
            okRes = sr.ok() && (out.contains("RESULT:OK") || out.contains("committed"));
        } catch (Throwable t) {
            out = "exception: " + t;
        }
        boolean v = treatAsInstalled(pm, pkg, newCode, beforeCode, okRes);
        addAttempt(job, r, label, "CLASSPATH=" + DEX_REMOTE + " app_process /system ShellInstall <apk> " + pkg,
                tail(out, 700), v || okRes);
        job.message = v ? label + " 安装核验成功" : label + " 未成功（尝试本地回退）";
        return v;
    }

    private static boolean attemptShellLocal(Context ctx, Job job, Result r, PackageManager pm, File apk,
                                          String pkg, int newCode, int beforeCode, Progress progress) {
        String label = "shellinstall.dex(本地app_process)";
        job.phase = "install " + label;
        job.message = "尝试 " + label;
        progress(progress, "install", 55, "尝试 " + label + "…");
        notifyProgress(ctx, "尝试 " + label + "…");
        String out = "";
        boolean okRes = false;
        Process p = null;
        try {
            deployDex(ctx);
            ProcessBuilder pb = new ProcessBuilder("/system/bin/app_process", "/system", "ShellInstall",
                    apk.getAbsolutePath(), pkg);
            pb.environment().put("CLASSPATH", DEX_REMOTE);
            pb.redirectErrorStream(true);
            p = pb.start();
            final StringBuilder sb = new StringBuilder();
            final InputStream in = p.getInputStream();
            Thread reader = new Thread(new Runnable() { @Override public void run() {
                try {
                    byte[] b = new byte[4096]; int n;
                    while ((n = in.read(b)) > 0) {
                        if (sb.length() < 16384) sb.append(new String(b, 0, n, "UTF-8"));
                    }
                } catch (Throwable ignored) { }
            }}, "c11-shellinst-out");
            reader.setDaemon(true); reader.start();
            boolean done = p.waitFor(120, TimeUnit.SECONDS);
            if (!done) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
            try { reader.join(1500); } catch (Throwable ignored) { }
            out = "exit=" + (done ? p.exitValue() : -1) + " timeout=" + (!done) + "\n" + sb;
            okRes = done && p.exitValue() == 0 && (sb.indexOf("RESULT:OK") >= 0 || sb.indexOf("committed") >= 0);
        } catch (Throwable t) {
            out = "exception: " + t;
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
        }
        boolean v = treatAsInstalled(pm, pkg, newCode, beforeCode, okRes);
        addAttempt(job, r, label, "app_process /system ShellInstall <apk> " + pkg, tail(out, 700), v || okRes);
        job.message = v ? label + " 安装核验成功" : label + " 未成功";
        return v;
    }

    /** 回读核验：升级/首次以回读 versionCode 为准；同版本重装必须命令成功且回读成功，避免旧版本误判。 */
    private static boolean treatAsInstalled(PackageManager pm, String pkg, int newCode, int beforeCode, boolean cmdOk) {
        boolean v = verified(pm, pkg, newCode);
        if (beforeCode >= newCode) return cmdOk && v;
        return v;
    }

    private static void systemPrompt(Context ctx, File apk, Job job) throws Exception {
        try {
            UpdateManager.commitInstall(ctx, apk);
        } catch (Throwable t) {
            String m = messageOf(t);
            if (m.contains("Permission") || m.contains("permission") || m.contains("REQUEST_INSTALL_PACKAGES")
                    || m.contains("not allowed") || m.contains("SecurityException")) {
                throw new Exception("PERMISSION_INSTALL_UNKNOWN: 未允许安装未知应用（请到主页点【修复】允许未知来源后重试）；详情: " + m);
            }
            throw new Exception("系统安装器提交失败: " + m);
        }
        job.phase = "system_prompted";
        job.message = "已提交系统安装器确认";
    }

    private static void deployDex(Context ctx) throws Exception {
        File dir = new File(WORK_DIR);
        if (!dir.exists()) dir.mkdirs();
        File dst = new File(DEX_REMOTE);
        InputStream is = ctx.getAssets().open(ASSET_DEX);
        FileOutputStream fos = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.flush();
        } finally {
            try { fos.close(); } catch (Throwable ignored) { }
            try { is.close(); } catch (Throwable ignored) { }
        }
    }

    private static void addAttempt(Job job, Result r, String mode, String cmd, String output, boolean ok) {
        try {
            JSONObject a = new JSONObject();
            a.put("mode", mode);
            a.put("command", cmd);
            a.put("ok", ok);
            a.put("output", output == null ? "" : output);
            r.attempts.put(a);
        } catch (Throwable ignored) { }
    }

    // ══════════════════════════════════════════════════════════════
    // 3 秒 Toast 心跳 + 进度通知
    // ══════════════════════════════════════════════════════════════

    private static void startHeartbeat(final Context ctx, final Job job) {
        job.running = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                final Handler main = new Handler(Looper.getMainLooper());
                while (job.running) {
                    try { Thread.sleep(3000L); } catch (InterruptedException e) { break; }
                    if (!job.running) break;
                    long el = Math.max(0, System.currentTimeMillis() - job.startMs) / 1000L;
                    String msg = "C11 安装中：" + (job.pkg == null || job.pkg.isEmpty() ? "APK" : job.pkg)
                            + " · " + job.phase + " · " + el + "s";
                    final String fm = msg;
                    main.post(new Runnable() { @Override public void run() {
                        try { Toast.makeText(ctx, fm, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
                    }});
                    notifyProgress(ctx, msg);
                }
            }
        }, "c11-install-heartbeat");
        t.setDaemon(true);
        t.start();
    }

    private static void notifyProgress(Context ctx, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH, "C11 安装进度", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
                b = new Notification.Builder(ctx, CH);
            } else {
                b = new Notification.Builder(ctx);
            }
            Intent open = new Intent(ctx, com.c11.cartool.MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(ctx, 0, open,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            b.setContentTitle("C11 底座 · 安装")
                    .setContentText(text == null ? "" : text)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            nm.notify(NOTIFY_ID, b.build());
        } catch (Throwable ignored) { }
    }

    private static void clearProgressNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFY_ID);
        } catch (Throwable ignored) { }
    }

    private static void toast(Context ctx, final String msg) {
        try {
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                try { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
            }});
        } catch (Throwable ignored) { }
    }

    private static void progress(Progress p, String phase, int pct, String msg) {
        if (p == null) return;
        try { p.onProgress(phase, pct, msg); } catch (Throwable ignored) { }
    }

    private static String q(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String safe(String s) { return s == null ? "" : s; }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    private static String shortSrc(String s) {
        if (s == null) return "?";
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private static String messageOf(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }
}
