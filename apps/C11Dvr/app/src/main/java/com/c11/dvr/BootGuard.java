package com.c11.dvr;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

/**
 * 循环重启检测 + 自启开关（[v0.2.0 简化版]）
 *
 * <h2>★ 关键简化：不用自己维护 last_boot_at</h2>
 * <p>系统自带 {@link SystemClock#elapsedRealtime()}（开机后毫秒数，重启归零），
 * 直接读就行。只需自己存一个"连续快速启动次数"。</p>
 *
 * <h2>判定逻辑（只有两步）</h2>
 * <pre>
 *   uptime = SystemClock.elapsedRealtime()      // 开机多久了，系统给的
 *
 *   if (uptime &lt; 3 分钟) {                       // 刚开机不久
 *       count++                                  // 可能是快速重启
 *   } else {
 *       count = 0                                // 正常，清零
 *   }
 *
 *   if (count &gt;= 3) → 判定循环重启，跳过自启
 * </pre>
 *
 * <h2>更可靠的补充：btime</h2>
 * <p>{@code /proc/stat} 的 {@code btime} 是系统启动的 Unix 时间戳，
 * 每次真实重启才变，进程重启不变。可用于二次确认（需要读 /proc/stat）。</p>
 *
 * <h2>★ 用户开关</h2>
 * <p>自启默认开启（自动启动哨兵是好事），用户可关闭。</p>
 */
public final class BootGuard {

    private static final String TAG = "C11DVR";
    private static final String PREFS = "c11_dvr_boot";

    /** 快速重启判定：开机不足 3 分钟 */
    private static final long FAST_BOOT_WINDOW_MS = 3 * 60 * 1000L;
    /** 连续几次判为循环 */
    private static final int LOOP_THRESHOLD = 3;

    private BootGuard() { }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * 是否处于循环重启中。
     *
     * <p>★ 只用系统给的 {@code elapsedRealtime()}，不自己维护时间戳。</p>
     *
     * @return true = 循环重启，应跳过自启
     */
    public static boolean isRebootLoop(Context c) {
        try {
            SharedPreferences p = sp(c);
            long uptime = SystemClock.elapsedRealtime();   // ★ 系统自带，重启归零
            int count = p.getInt("boot_count", 0);

            if (uptime < FAST_BOOT_WINDOW_MS) {
                count++;
            } else {
                count = 0;
            }

            boolean ok = p.edit().putInt("boot_count", count).commit();
            if (!ok) {
                Log.w(TAG, "boot_count 写入失败，保守跳过自启");
                return true;
            }

            if (count >= LOOP_THRESHOLD) {
                Log.e(TAG, "★★ 循环重启（连续 " + count + " 次在 "
                        + (FAST_BOOT_WINDOW_MS / 1000) + "s 内启动），跳过自启");
                return true;
            }
            Log.i(TAG, "开机检测: uptime=" + (uptime / 1000) + "s count=" + count);
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "isRebootLoop 异常，保守跳过: " + t);
            return true;
        }
    }

    /**
     * 读 btime（系统启动 Unix 时间戳）用于二次确认。
     *
     * <p>来源：{@code /proc/stat} 的 {@code btime} 行。
     * 每次真实重启才变，进程重启不变。</p>
     *
     * @return btime 秒数；读不到返回 -1
     */
    public static long readBtime() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader("/proc/stat"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("btime ")) {
                        return Long.parseLong(line.substring(6).trim());
                    }
                }
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "读 btime 失败: " + t);
        }
        return -1;
    }

    /**
     * 旧副本开关（默认关）。[2026-12-17] 开机自启的唯一权威是
     * RecordingStore 的 {@code autoStartOnBoot}（默认 false，与 UI 一致）；
     * BootReceiver 已改为直接读 RecordingStore，避免清除数据后旧默认值 true 造成“幽灵自启”。
     */
    public static boolean autoStartEnabled(Context c) {
        try {
            return sp(c).getBoolean("autostart", false);
        } catch (Throwable t) {
            return false;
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
            long up = SystemClock.elapsedRealtime() / 1000;
            return "自启=" + (autoStartEnabled(c) ? "开" : "关")
                    + " 已开机=" + up + "s"
                    + " 连续快启=" + p.getInt("boot_count", 0) + "次";
        } catch (Throwable t) {
            return "未知";
        }
    }
}
