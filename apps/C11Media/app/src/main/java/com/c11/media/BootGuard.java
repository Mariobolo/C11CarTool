package com.c11.media;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * 循环重启检测 + 自启开关（[v0.1.0]）
 *
 * <h2>★ 如何判断是否正处于无限重启中</h2>
 * <p>不需要复杂逻辑，<b>只用两个数字</b>：</p>
 * <pre>
 *   boot_count    连续快速启动次数
 *   last_boot_at  上次开机时间戳
 *
 *   每次开机：
 *     if (now - last_boot_at &lt; 3 分钟)  boot_count++
 *     else                               boot_count = 0      // 正常启动清零
 *     保存 last_boot_at = now
 *
 *     if (boot_count &gt;= 3)  → 判定为循环重启，跳过本次自启
 * </pre>
 *
 * <p><b>为什么 3 分钟 / 3 次</b>：正常用车不会 3 分钟内重启；
 * 连续 3 次一定在循环。阈值低、反应快、无需多因子。</p>
 *
 * <h2>★ 用户开关</h2>
 * <p>自启默认<b>开启</b>（自动接管方控是好事），但用户可关闭。</p>
 */
public final class BootGuard {

    private static final String TAG = "C11MEDIA";
    private static final String PREFS = "c11_media_boot";

    /** 快速重启判定阈值：3 分钟 */
    private static final long FAST_REBOOT_MS = 3 * 60 * 1000L;
    /** 连续几次判为循环 */
    private static final int LOOP_THRESHOLD = 3;

    private BootGuard() { }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * 每次开机调用：更新计数并判断是否在循环重启中。
     *
     * @return true = 处于循环重启，应跳过自启
     */
    public static boolean isRebootLoop(Context c) {
        try {
            SharedPreferences p = sp(c);
            long now = System.currentTimeMillis();
            long last = p.getLong("last_boot_at", 0);
            int count = p.getInt("boot_count", 0);

            boolean fast = last > 0 && (now - last) < FAST_REBOOT_MS;
            count = fast ? count + 1 : 0;

            boolean ok = p.edit()
                    .putLong("last_boot_at", now)
                    .putInt("boot_count", count)
                    .commit();
            if (!ok) {
                // 写不进去 → 状态不可信 → 保守跳过
                Log.w(TAG, "boot 状态写入失败，保守跳过自启");
                return true;
            }

            if (count >= LOOP_THRESHOLD) {
                Log.e(TAG, "★★ 判定为循环重启（连续 " + count + " 次快速启动），跳过自启");
                return true;
            }
            Log.i(TAG, "开机检测: count=" + count + " fast=" + fast);
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "isRebootLoop 异常，保守跳过: " + t);
            return true;
        }
    }

    /** 自启开关是否开启（默认开） */
    public static boolean autoStartEnabled(Context c) {
        try {
            return sp(c).getBoolean("autostart", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 设置自启开关 */
    public static void setAutoStartEnabled(Context c, boolean on) {
        try {
            sp(c).edit().putBoolean("autostart", on).commit();
            Log.i(TAG, "自启开关: " + (on ? "开" : "关"));
        } catch (Throwable ignored) { }
    }

    /** 健康启动确认：应用正常跑起来后调用，清零计数 */
    public static void onHealthyStart(Context c) {
        try {
            sp(c).edit().putInt("boot_count", 0).commit();
            Log.i(TAG, "健康启动，计数清零");
        } catch (Throwable ignored) { }
    }

    /** 状态（供 UI 显示） */
    public static String status(Context c) {
        try {
            SharedPreferences p = sp(c);
            return "自启=" + (autoStartEnabled(c) ? "开" : "关")
                    + " 连续快速启动=" + p.getInt("boot_count", 0) + "次";
        } catch (Throwable t) {
            return "未知";
        }
    }
}
