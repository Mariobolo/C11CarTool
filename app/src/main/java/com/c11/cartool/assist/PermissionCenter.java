package com.c11.cartool.assist;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.c11.cartool.Logger;
import com.c11.cartool.Sh;

import java.util.ArrayList;
import java.util.List;

/**
 * 权限自检与静默授权（[v0.3.31]）。
 *
 * <h3>设计目标</h3>
 * 用户零打扰：启动时静默自检，能静默拿到的一律静默拿，不能的才提示。
 *
 * <h3>静默获取路径（按优先级）</h3>
 * <ol>
 *   <li><b>ADB 通道</b>：已连 ADB 时，直接用 {@code pm grant} / {@code appops set} 静默授予</li>
 *   <li><b>无障碍自动点击</b>：ADB 授权弹窗由 {@link C11AssistService} 自动确认</li>
 *   <li><b>系统设置页跳转</b>：仅当以上都不可用时，才引导用户手动操作（最小打扰）</li>
 * </ol>
 *
 * <h3>权限分级</h3>
 * <ul>
 *   <li><b>必须</b>：缺了核心功能不可用（WRITE_SECURE_SETTINGS）</li>
 *   <li><b>可选</b>：缺了只是部分功能受限（悬浮窗、定位等）</li>
 * </ul>
 */
public final class PermissionCenter {

    private static final String TAG = "PermCenter";
    private static final String SELF = "com.c11.cartool";

    // ══════════════════════════════════════════════════════════
    // 权限项定义
    // ══════════════════════════════════════════════════════════

    /** 单个权限项 */
    public static final class Item {
        /** 显示名 */
        public final String title;
        /** 用途说明 */
        public final String desc;
        /** 是否必须（缺了核心不可用） */
        public final boolean required;
        /** 当前是否已获得 */
        public boolean granted;

        public Item(String title, String desc, boolean required) {
            this.title = title;
            this.desc = desc;
            this.required = required;
        }

        /** 状态文本 */
        public String statusText() {
            return granted ? "已获得" : (required ? "缺失（必须）" : "缺失（可选）");
        }
    }

    // ══════════════════════════════════════════════════════════
    // 自检
    // ══════════════════════════════════════════════════════════

    /** 执行一次权限自检（不授予，只检测） */
    public static Report check(Context ctx) {
        Report r = new Report();

        Item adbConn = new Item("ADB 连接", "车辆数据与车控的基础通道", true);
        Item writeSecure = new Item("安全设置写入",
                "车控功能（空调/车窗/灯光等）依赖此项", true);
        Item overlay = new Item("悬浮窗", "悬浮球与浮层组件", false);
        Item accessibility = new Item("无障碍服务",
                "ADB 授权弹窗自动确认，减少手动操作", false);
        Item location = new Item("定位权限", "GPS 相关显示", false);
        Item udsGateway = new Item("UDS 诊断网关",
                "电池深度参数（纯 TCP，无需授权）", false);

        adbConn.granted = Sh.isAdbConnected();
        writeSecure.granted = hasWriteSecure(ctx);
        overlay.granted = canDrawOverlay(ctx);
        accessibility.granted = isAccessibilityOn(ctx);
        location.granted = hasLocation(ctx);
        udsGateway.granted = probeUds();

        r.items.add(adbConn);
        r.items.add(writeSecure);
        r.items.add(overlay);
        r.items.add(accessibility);
        r.items.add(location);
        r.items.add(udsGateway);

        boolean ok = true;
        for (Item i : r.items) {
            if (i.required && !i.granted) ok = false;
        }
        r.allRequiredOk = ok;
        return r;
    }

    /** 结果汇总 */
    public static final class Report {
        public final List<Item> items = new ArrayList<Item>();
        /** 必须项是否全部满足 */
        public boolean allRequiredOk = false;
        /** 本批静默授予成功的项数 */
        public int autoGranted = 0;

        /** 缺失的必须项 */
        public List<Item> missingRequired() {
            List<Item> out = new ArrayList<Item>();
            for (Item i : items) {
                if (i.required && !i.granted) out.add(i);
            }
            return out;
        }

        /** 一句话摘要 */
        public String summary() {
            List<Item> miss = missingRequired();
            if (miss.isEmpty()) {
                int opt = 0;
                for (Item i : items) {
                    if (!i.required && !i.granted) opt++;
                }
                return opt == 0 ? "✅ 权限完备" : "✅ 核心权限完备（" + opt + " 项可选未开）";
            }
            return "⚠ 缺 " + miss.size() + " 项必需权限";
        }
    }

    // ══════════════════════════════════════════════════════════
    // 自检
    // ══════════════════════════════════════════════════════════

    /** 执行一次权限自检（不授予，只检测） */
    /** WRITE_SECURE_SETTINGS 是否已授予（该权限无法自检，用写入试探） */
    private static boolean hasWriteSecure(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                // 系统权限无法通过 checkSelfPermission 查到（不在应用清单校验范围）
                // 用一次无害的写入试探：写回当前值，不改变任何状态
                String key = "c11_perm_probe";
                String old = Settings.Global.getString(ctx.getContentResolver(), key);
                if (old == null) old = "0";
                boolean ok = Settings.Global.putString(ctx.getContentResolver(), key, old);
                return ok;
            }
        } catch (Throwable t) {
            Logger.debug(TAG, "hasWriteSecure: " + t);
        }
        return false;
    }

    /** 是否有悬浮窗权限 */
    private static boolean canDrawOverlay(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                return Settings.canDrawOverlays(ctx);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 无障碍服务是否已启用 */
    private static boolean isAccessibilityOn(Context ctx) {
        try {
            String enabled = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            return enabled.contains(C11AssistService.SERVICE_NAME);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是否有定位权限 */
    private static boolean hasLocation(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED
                        || ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** UDS 网关是否可达（纯 TCP，无需授权） */
    private static boolean probeUds() {
        try {
            return com.c11.cartool.vehicle.UdsClient.probe();
        } catch (Throwable t) {
            return false;
        }
    }

    // ══════════════════════════════════════════════════════════
    // 静默授权（ADB 通道）
    // ══════════════════════════════════════════════════════════

    /**
     * 尝试静默授予所有可通过 ADB 拿到的权限。
     * <p>仅在 ADB 已连接时有效；未连接时直接返回，不做任何打扰。</p>
     *
     * @return 成功授予的项数
     */
    public static int autoGrant(Context ctx) {
        if (!Sh.isAdbConnected()) {
            Logger.debug(TAG, "autoGrant 跳过：ADB 未连接");
            return 0;
        }
        int ok = 0;

        // ── 关键系统权限：pm grant ──
        if (grantSystemPerm("android.permission.WRITE_SECURE_SETTINGS")) ok++;
        if (grantSystemPerm("android.permission.READ_LOGS")) ok++;

        // ── 悬浮窗：appops ──
        if (setAppOp("android:system_alert_window", "allow")) ok++;

        // ── 无障碍服务：直接写入已启用服务列表 ──
        if (enableAccessibility()) ok++;

        Logger.info(TAG, "autoGrant 完成，成功 " + ok + " 项");
        return ok;
    }

    /** pm grant 一个系统权限（ADB shell 身份执行） */
    private static boolean grantSystemPerm(String perm) {
        try {
            Sh.Result r = Sh.run("pm grant " + SELF + " " + perm + " 2>&1");
            // pm grant 成功时通常无输出；有 "Operation not allowed" 等则是失败
            String out = (r.out == null ? "" : r.out).trim();
            boolean ok = r.ok() && !out.contains("Error") && !out.contains("not allowed")
                       && !out.contains("Unknown");
            if (!ok) Logger.debug(TAG, "grant " + perm + " 失败: " + out);
            return ok;
        } catch (Throwable t) {
            Logger.debug(TAG, "grant " + perm + " 异常: " + t);
            return false;
        }
    }

    /** appops 设置 */
    private static boolean setAppOp(String op, String mode) {
        try {
            Sh.Result r = Sh.run("appops set " + SELF + " " + op + " " + mode + " 2>&1");
            String out = (r.out == null ? "" : r.out).trim();
            return r.ok() && !out.contains("Error") && !out.contains("Unknown");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 启用本应用的无障碍服务（写入 secure settings）。
     * <p>做法与系统设置页一致：读取现有列表 → 追加本服务 → 写回。</p>
     */
    private static boolean enableAccessibility() {
        try {
            Sh.Result r = Sh.run("settings get secure enabled_accessibility_services 2>&1");
            String cur = (r.out == null ? "" : r.out).trim();
            if ("null".equals(cur)) cur = "";
            if (cur.contains(C11AssistService.SERVICE_NAME)) return true;

            String merged = cur.isEmpty()
                    ? C11AssistService.SERVICE_NAME
                    : cur + ":" + C11AssistService.SERVICE_NAME;

            Sh.Result w1 = Sh.run("settings put secure enabled_accessibility_services \""
                    + merged + "\" 2>&1");
            Sh.Result w2 = Sh.run("settings put secure accessibility_enabled 1 2>&1");
            return w1.ok() && w2.ok();
        } catch (Throwable t) {
            Logger.debug(TAG, "enableAccessibility: " + t);
            return false;
        }
    }

    // ══════════════════════════════════════════════════════════
    // 手动兜底（仅在前述都失败时调用，最小打扰）
    // ══════════════════════════════════════════════════════════

    /** 跳转悬浮窗授权页 */
    public static void openOverlaySettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + SELF));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            Logger.warn(TAG, "openOverlaySettings: " + t);
        }
    }

    /** 跳转无障碍设置页 */
    public static void openAccessibilitySettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            Logger.warn(TAG, "openAccessibilitySettings: " + t);
        }
    }

    private PermissionCenter() { }
}
