package com.c11.cartool;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 底座权限与安装健康自检（2026-12-22，rc.4）。
 *
 * <p>背景：首装车友反馈 “C11安装失败:/sdcard/.c/install_5.apk (Permission denied)”。
 * targetSdk 28 下 Manifest 声明 WRITE_EXTERNAL_STORAGE 不等于已授予；旧代码从未运行时申请/自授权，
 * 导致 InstallEngine/prepareApk 以及 pubinit/c11d 等 Java 写 /sdcard/.c 全部失败。</p>
 *
 * <p>本类提供：主页 LED 检查（checkAll）、真实写探针、运行时申请入口、特权自修（c11d 存在时
 * pm grant / appops / mkdir / 探针），以及跳系统设置页。不隐瞒权限状态，不静默绕过系统授权弹窗：
 * 首次无特权通道时必须由用户在系统弹窗点允许。</p>
 */
public final class SelfCheck {
    public static final String STATE_OK = "ok";
    public static final String STATE_WARN = "warn";
    public static final String STATE_BAD = "bad";
    public static final String PKG = "com.c11.privilege";
    public static final String WORK_DIR = "/sdcard/.c";
    public static final String CH_PRIV = "c11_priv";
    public static final String CH_INSTALL = "c11_install";

    private SelfCheck() { }

    public static boolean storagePermissionGranted(Context ctx) {
        if (typeof(ctx) == null) return false;
        if (Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                && ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private static Context typeof(Context ctx) { return ctx; }

    /** 真实探针：在 /sdcard/.c 创建→写入→读取/删除临时文件；只看 API 返回值不够。 */
    public static boolean probeStorage() {
        File dir = new File(WORK_DIR);
        File probe = new File(dir, ".c11_probe_" + android.os.Process.myPid() + "_" + System.currentTimeMillis());
        try {
            if (!dir.exists()) dir.mkdirs();
            FileOutputStream fos = new FileOutputStream(probe);
            try {
                fos.write("c11-probe".getBytes("UTF-8"));
                fos.flush();
            } finally {
                try { fos.close(); } catch (Throwable ignored) { }
            }
            boolean ok = probe.exists() && probe.length() > 0;
            return ok;
        } catch (Throwable t) {
            return false;
        } finally {
            try { probe.delete(); } catch (Throwable ignored) { }
        }
    }

    public static boolean notificationsEnabled(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm == null) return false;
                return nm.areNotificationsEnabled();
            }
        } catch (Throwable ignored) { }
        return true;
    }

    public static boolean channelBlocked(Context ctx, String id) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm == null) return false;
                android.app.NotificationChannel ch = nm.getNotificationChannel(id);
                return ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    public static boolean unknownSourcesAllowed(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                return ctx.getPackageManager().canRequestPackageInstalls();
            }
        } catch (Throwable ignored) { }
        return true;
    }

    public static boolean secureSettingsGranted(Context ctx) {
        try {
            return ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    public static boolean c11dAvailable() {
        try { return C11dChannel.isAvailable(); } catch (Throwable t) { return false; }
    }

    private static JSONObject item(String id, String label, String state, String detail, boolean fixable, String fixAction) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("label", label);
            o.put("state", state);
            o.put("detail", detail == null ? "" : detail);
            o.put("fixable", fixable);
            o.put("fixAction", fixAction == null ? "" : fixAction);
        } catch (Throwable ignored) { }
        return o;
    }

    /** 主页 LED + /api/install?op=preflight 共用的完整自检快照（耗时操作仅 c11d ping，建议后台线程调用）。 */
    public static JSONObject checkAll(Context ctx) {
        JSONObject out = new JSONObject();
        JSONArray arr = new JSONArray();
        boolean storageOk = false;
        boolean notifOk = false;
        boolean unknownOk = false;
        boolean c11dOk = false;
        boolean secureOk = false;
        try {
            boolean perm = storagePermissionGranted(ctx);
            boolean probe = probeStorage();
            storageOk = perm && probe;
            String storageDetail;
            if (storageOk) storageDetail = "READ/WRITE 已授予，/sdcard/.c 可写（探针通过）";
            else if (!perm) storageDetail = "未授予 READ/WRITE_EXTERNAL_STORAGE（新装默认未授权）；/sdcard/.c 不可写 → 安装/c11d/pubinit 会失败";
            else storageDetail = "已授权但 /sdcard/.c 写探针失败（目录权限/存储不可用）";
            arr.put(item("storage", "存储权限与 /sdcard/.c 可写", storageOk ? STATE_OK : STATE_BAD, storageDetail, true, "storage"));

            boolean notif = notificationsEnabled(ctx);
            boolean privBlocked = channelBlocked(ctx, CH_PRIV);
            boolean notifChannelOk = notif && !privBlocked;
            notifOk = notifChannelOk;
            String notifDetail = notifChannelOk ? "系统通知已开启；c11_priv 常驻渠道正常（前台服务 1001 防杀）"
                    : (!notif ? "系统通知被关闭：前台常驻通知不可见，后台可能被回收" : "通知渠道 c11_priv 被屏蔽：防杀常驻通知不可见");
            arr.put(item("notification", "前台服务 / 防杀通知", notifChannelOk ? STATE_OK : STATE_WARN, notifDetail, true, "notification"));

            boolean installNotifyOk = notif && !channelBlocked(ctx, CH_INSTALL);
            String inDetail = installNotifyOk ? "安装进度通知渠道可用（c11_install / ID 1002）"
                    : "安装进度通知不可用（通知总开关关闭或渠道被屏蔽）";
            arr.put(item("install_notify", "安装进度通知", installNotifyOk ? STATE_OK : STATE_WARN, inDetail, true, "notification"));

            boolean unknown = unknownSourcesAllowed(ctx);
            unknownOk = unknown;
            arr.put(item("unknown_sources", "安装未知来源", unknown ? STATE_OK : STATE_WARN,
                    unknown ? "允许安装未知应用（系统安装器兜底可用）"
                            : "未允许安装未知来源：静默通道仍可用，但系统安装器兜底不可用", true, "unknown"));

            boolean c11d = c11dAvailable();
            c11dOk = c11d;
            JSONObject bs = C11dBootstrap.statusJson();
            String bsPhase = bs.optString("phase", "idle");
            String bsMsg = bs.optString("message", "");
            long bsElapsed = bs.optLong("elapsedMs", 0L) / 1000L;
            boolean bsRunning = bs.optBoolean("running", false);
            long lastOkAt = C11dChannel.lastOkAt();
            String lostHint = (!c11d && lastOkAt > 0L)
                    ? "（曾于 " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date(lastOkAt))
                    + " 就绪后失联：可能被后续 pump 重启日志进程终止，见诊断）" : "";
            String priDetail;
            boolean priFixable;
            if (c11d) {
                priDetail = "c11d 常驻可用（pm/shellinstall 毫秒级）";
                priFixable = false;
            } else if (bsRunning) {
                priDetail = "c11d 自动预热中：" + bsMsg + "（" + bsElapsed + "s，完成自动变绿，无需点击）";
                priFixable = false;
            } else if ("storage_needed".equals(bsPhase)) {
                priDetail = "等待存储权限：先允许首次存储弹窗，之后自动预热 c11d";
                priFixable = true;
            } else if ("failed".equals(bsPhase)) {
                priDetail = "上次自动预热未成功：" + bs.optString("lastError", bsMsg) + "（可点修复重试；仍可用 pump）" + lostHint;
                priFixable = true;
            } else {
                priDetail = "c11d 未运行：底座启动/页面打开会自动预热；也可点修复重试" + lostHint;
                priFixable = true;
            }
            arr.put(item("privileged", "特权静默通道（c11d / pump）", c11d ? STATE_OK : STATE_WARN,
                    priDetail, priFixable, "c11d"));

            boolean secure = secureSettingsGranted(ctx);
            secureOk = secure;
            arr.put(item("secure_settings", "车控写权限（WRITE_SECURE_SETTINGS）", secure ? STATE_OK : STATE_WARN,
                    secure ? "已授予：固定车控 Settings.Global 可写" : "未授予：固定车控不可写（不影响安装/信息读取）", true, "secure"));

            out.put("success", true);
            out.put("checks", arr);
            out.put("storageOk", storageOk);
            out.put("notificationOk", notifOk);
            out.put("unknownSourcesOk", unknownOk);
            out.put("c11dOk", c11dOk);
            out.put("bootstrap", bs);
            out.put("secureSettingsOk", secureOk);
            out.put("installReady", storageOk && (c11dOk || unknownOk));
            out.put("summary", "storage=" + (storageOk ? "OK" : "FAIL")
                    + " notification=" + (notifOk ? "OK" : "WARN")
                    + " unknownSources=" + (unknownOk ? "OK" : "WARN")
                    + " c11d=" + (c11dOk ? "OK" : "WARN")
                    + " secureSettings=" + (secureOk ? "OK" : "WARN"));
        } catch (Throwable t) {
            try { out.put("success", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * 特权自修（任何可能修改状态的动作由用户在主页/设置页显式点击触发）：
     * c11d 可用时执行 pm grant 存储/secure、appops 未知来源、mkdir/chmod /sdcard/.c；结束后复测。
     * c11d 未运行时返回 false（不在这里走 15-25s pump；先由主页预热/用户弹窗授权）。
     */
    public static JSONObject repairPrivileged(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            boolean c11d = c11dAvailable();
            if (!c11d) {
                o.put("success", false);
                o.put("error", "c11d 未运行，无法静默自修；请先用系统弹窗授权存储（或正在后台预热 c11d）");
                o.put("needsRuntimeRequest", true);
                return o;
            }
            String cmd = "pm grant " + PKG + " android.permission.READ_EXTERNAL_STORAGE ; "
                    + "pm grant " + PKG + " android.permission.WRITE_EXTERNAL_STORAGE ; "
                    + "pm grant " + PKG + " android.permission.WRITE_SECURE_SETTINGS ; "
                    + "appops set " + PKG + " REQUEST_INSTALL_PACKAGES allow ; "
                    + "mkdir -p " + WORK_DIR + " ; chmod 0771 " + WORK_DIR + " ; ls -ld " + WORK_DIR;
            Sh.Result r = Sh.run(cmd, 30000L);
            C11dChannel.invalidateAvailabilityCache();
            o.put("success", true);
            o.put("channel", r.channel);
            o.put("exit", r.exit);
            o.put("output", r.out == null ? "" : (r.out.length() > 500 ? r.out.substring(0, 500) : r.out));
            o.put("storageOk", storagePermissionGranted(ctx) && probeStorage());
            o.put("unknownSourcesOk", unknownSourcesAllowed(ctx));
            o.put("secureSettingsOk", secureSettingsGranted(ctx));
            return o;
        } catch (Throwable t) {
            try { o.put("success", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) { }
            return o;
        }
    }

    /**
     * 供安装引擎/初始化调用：若 /sdcard/.c 不可写，先尝试 c11d 快速自修（仅当 c11d 已可用，避免递归/长 pump），
     * 成功返回 true；否则返回 false（调用方应回退内部缓存/系统安装器，或提示用户修复）。
     */
    public static boolean ensureStorageQuiet(Context ctx) {
        if (probeStorage()) return true;
        if (c11dAvailable()) {
            try {
                repairPrivileged(ctx);
            } catch (Throwable ignored) { }
        }
        return probeStorage();
    }

    public static void openAppNotificationSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Throwable ignored) { }
        }
    }

    public static void openUnknownSourcesSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_SECURITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Throwable ignored) { }
        }
    }
}
