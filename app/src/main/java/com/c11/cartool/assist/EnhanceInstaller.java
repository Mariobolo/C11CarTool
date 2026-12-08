package com.c11.cartool.assist;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import com.c11.cartool.Logger;
import com.c11.cartool.Sh;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 增强能力一键安装（[v0.3.33]）。
 *
 * <h3>目标</h3>
 * 用户点一次按钮，自动完成：
 * <ol>
 *   <li>检测系统条件（是否已安装 / ADB 是否连通 / 权限是否足够）</li>
 *   <li>选择最优安装路径</li>
 *   <li>释放内置安装包 → 安装 → 触发首次启动</li>
 *   <li>等待初始化 → 自检结果</li>
 * </ol>
 *
 * <h3>发布约束</h3>
 * 内置的是【30 秒版】（自研，可公开）。秒级版仅自用，不进入任何公开产物。
 *
 * <h3>安装路径（按优先级）</h3>
 * <ol>
 *   <li>已安装且 `wifiadb==1` → 直接完成，无需重装</li>
 *   <li>ADB shell (uid 2000) 可用 → `pm install -r` 静默安装</li>
 *   <li>root 可用 → `pm install -r` 静默安装</li>
 *   <li>以上都不可用 → 引导用户用系统安装器（一次性手动）</li>
 * </ol>
 */
public final class EnhanceInstaller {

    private static final String TAG = "EnhanceInstall";

    /** 内置安装包（30 秒版，自研可公开） */
    private static final String ASSET_APK = "boost/c11_boost.apk";

    /** 增强能力包名 */
    public static final String BOOST_PKG = "df.c11";

    /** 初始化等待时间（毫秒）—— 30 秒版需要约 30 秒 */
    private static final long INIT_WAIT_MS = 40000L;

    // ══════════════════════════════════════════════════════════
    // 回调
    // ══════════════════════════════════════════════════════════

    public interface Callback {
        /** 进度更新（主线程） */
        void onProgress(String msg);
        /** 完成（主线程） */
        void onDone(boolean ok, String detail);
    }

    /** 环境检测结果 */
    public static final class Env {
        /** 增强能力是否已安装 */
        public boolean installed = false;
        /** 已安装版本名 */
        public String installedVersion = "";
        /** ADB 是否连通 */
        public boolean adb = false;
        /** ADB shell uid（2000=shell, 0=root） */
        public int adbUid = -1;
        /** wifiadb 属性是否已开 */
        public boolean wifiAdbOn = false;
        /** 推荐路径 */
        public String recommend = "";

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("已安装: ").append(installed ? installedVersion : "否").append("\n");
            sb.append("ADB: ").append(adb ? ("连通(uid=" + adbUid + ")") : "未连接").append("\n");
            sb.append("wifiadb: ").append(wifiAdbOn ? "已开启" : "未开启").append("\n");
            sb.append("推荐: ").append(recommend);
            return sb.toString();
        }
    }

    // ══════════════════════════════════════════════════════════
    // 环境检测
    // ══════════════════════════════════════════════════════════

    /** 检测环境并给出推荐路径 */
    public static Env check(Context ctx) {
        Env e = new Env();
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(BOOST_PKG, 0);
            e.installed = true;
            e.installedVersion = pi.versionName;
        } catch (Throwable t) {
            e.installed = false;
        }

        e.adb = Sh.isAdbConnected();
        e.adbUid = Sh.getAdbUid();

        try {
            Sh.Result r = Sh.run("getprop persist.sys.leap.wifiadb", 5000);
            String v = (r.out == null ? "" : r.out).trim();
            e.wifiAdbOn = "1".equals(v);
        } catch (Throwable ignored) { }

        // 推荐路径
        if (e.installed && e.wifiAdbOn) {
            e.recommend = "无需安装（增强能力已就绪）";
        } else if (e.adb && e.adbUid == 0) {
            e.recommend = "静默安装（root 权限）";
        } else if (e.adb && e.adbUid == 2000) {
            e.recommend = "静默安装（ADB shell 权限）";
        } else {
            e.recommend = "需先连接 ADB，或使用系统安装器";
        }
        return e;
    }

    // ══════════════════════════════════════════════════════════
    // 一键安装
    // ══════════════════════════════════════════════════════════

    /**
     * 执行一键安装（异步，回调主线程）。
     * 不阻塞调用线程。
     */
    public static void install(final Context ctx, final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                doInstall(ctx.getApplicationContext(), msg -> {
                    main.post(() -> cb.onProgress(msg));
                }, (ok, detail) -> {
                    main.post(() -> cb.onDone(ok, detail));
                });
            } catch (Throwable t) {
                main.post(() -> cb.onDone(false, "安装异常: " + t));
            }
        }, "boost-install").start();
    }

    /** 实际安装流程（后台线程） */
    private static void doInstall(Context ctx, Progress prog, Done done) {
        Env env = check(ctx);

        // 1) 已就绪则直接完成
        if (env.installed && env.wifiAdbOn) {
            prog.on("增强能力已就绪，无需重装");
            // 触发首次打开
            prog.on("触发增强能力…");
            boolean started = launchBoost(ctx);
            done.on(true, started ? "已就绪并触发" : "已就绪（触发失败，请手动打开一次）");
            return;
        }

        // 2) 释放内置 APK
        prog.on("释放内置组件…");
        File apk = extractApk(ctx);
        if (apk == null || !apk.exists()) {
            done.on(false, "内置组件释放失败");
            return;
        }

        // 3) 选择安装方式
        boolean ok = false;
        if (env.adb) {
            prog.on("静默安装中（" + (env.adbUid == 0 ? "root" : "shell") + "）…");
            Sh.Result r = Sh.run("pm install -r " + apk.getAbsolutePath(), 120000);
            String out = (r.out == null ? "" : r.out).trim();
            ok = r.ok() && (out.contains("Success") || out.isEmpty());
            if (!ok) {
                Logger.warn(TAG, "pm install 失败: " + out);
            }
        }

        if (!ok) {
            prog.on("静默安装不可用，打开系统安装器…");
            openInstaller(ctx, apk);
            done.on(false, "已打开系统安装器，请手动完成安装后重试");
            return;
        }

        // 4) 触发首次启动
        prog.on("安装成功，触发首次启动…");
        launchBoost(ctx);

        // 5) 等待初始化（30 秒版约需 30 秒）
        prog.on("等待初始化（约 30~40 秒）…");
        try { Thread.sleep(INIT_WAIT_MS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        // 6) 自检结果
        Sh.Result r = Sh.run("getprop persist.sys.leap.wifiadb", 5000);
        String v = (r.out == null ? "" : r.out).trim();
        boolean success = "1".equals(v);
        prog.on(success ? "初始化完成" : "初始化未完成（可稍后重试）");

        // 7) 成功后静默授权
        int granted = 0;
        if (success) {
            prog.on("正在静默授权…");
            granted = PermissionCenter.autoGrant(ctx);
            Logger.info(TAG, "增强能力授权 " + granted + " 项");
        }

        done.on(success, success
                ? "增强能力已启用（已静默授权 " + granted + " 项）"
                : "请稍后重新检测，或检查车机状态");
    }

    /** 释放内置 APK 到 filesDir */
    private static File extractApk(Context ctx) {
        try {
            File out = new File(ctx.getFilesDir(), "boost.apk");
            InputStream is = ctx.getAssets().open(ASSET_APK);
            OutputStream os = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            os.close();
            is.close();
            out.setExecutable(true, false);
            return out;
        } catch (Throwable t) {
            Logger.warn(TAG, "extractApk: " + t);
            return null;
        }
    }

    /** 触发增强能力首次启动 */
    private static boolean launchBoost(Context ctx) {
        try {
            Intent i = new Intent();
            i.setClassName(BOOST_PKG, BOOST_PKG + ".MainActivity");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Logger.warn(TAG, "launchBoost: " + t);
            return false;
        }
    }

    /** 打开系统安装器（手动兜底） */
    private static void openInstaller(Context ctx, File apk) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= 24) {
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            ctx.startActivity(i);
        } catch (Throwable t) {
            Logger.warn(TAG, "openInstaller: " + t);
        }
    }

    // 内部回调接口
    private interface Progress { void on(String msg); }
    private interface Done { void on(boolean ok, String detail); }

    private EnhanceInstaller() { }
}
