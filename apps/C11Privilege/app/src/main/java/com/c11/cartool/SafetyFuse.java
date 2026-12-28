package com.c11.cartool;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * 熔断机制（[v0.5.1]）—— 防止"开机→触发→崩溃重启→再触发"的死循环
 *
 * <h2>★ 为什么需要这个（用户核心担忧）</h2>
 * <pre>
 * 最坏情况：
 *   开机 → 自动触发 → 触发导致系统崩溃/重启
 *   → 开机 → 又自动触发 → 又崩溃 → 无限循环
 * </pre>
 *
 * <h2>★ 多层防御（任一层命中即停）</h2>
 * <ol>
 *   <li><b>一次性标记</b>：执行过就永久跳过（commit 返回值必须校验）</li>
 *   <li><b>快速重启检测</b>：两次开机间隔 &lt; 10 分钟 → 判定异常循环 → 熔断</li>
 *   <li><b>BOOTING/READY 标记</b>：上次标记为 BOOTING 但没等到 READY
 *       = 上次执行中途挂了 → 立即熔断</li>
 *   <li><b>硬熔断</b>：一旦 fused=true，永久不再执行，只能手动 reset()</li>
 * </ol>
 *
 * <h2>★ 与 df.c11 的 SafetyFuse 的区别</h2>
 * <ul>
 *   <li>本类<b>不含任何恢复出厂/重启/关机动作</b>（df.c11 的 BootLoopGuard
 *       有工厂重置，绝不移植）</li>
 *   <li>本类只做一件事：<b>决定"允不允许执行"</b>，不主动干预系统</li>
 *   <li>所有状态写在 device-protected storage（LOCKED_BOOT 时也可用）</li>
 * </ul>
 */
public final class SafetyFuse {

    private static final String TAG = "C11Fuse";
    private static final String PREFS = "c11_fuse";

    /** 连续快速重启阈值：两次开机间隔小于此值视为异常循环 */
    private static final long FAST_REBOOT_MS = 10 * 60 * 1000L;   // 10 分钟
    /** 累计快速重启几次 → 熔断 */
    private static final int FAST_REBOOT_LIMIT = 2;

    private SafetyFuse() { }

    /**
     * ★ 用 device-protected storage：
     * LOCKED_BOOT_COMPLETED 时 /data 的 credential 区还没解锁，
     * 普通 getSharedPreferences 会失败；device-protected 区解锁前就可用。
     */
    private static SharedPreferences prefs(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Context dp = c.createDeviceProtectedStorageContext();
                if (dp != null) {
                    return dp.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                }
            }
        } catch (Throwable ignored) { }
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * 每次开机调用：记录本次开机时间，判断是否处于异常循环。
     *
     * @return null = 允许执行；非 null = 熔断原因（禁止执行）
     */
    public static String onBoot(Context c) {
        SharedPreferences p = prefs(c);

        // 硬熔断状态优先
        if (p.getBoolean("fused", false)) {
            return "fused(" + p.getString("reason", "?") + ")";
        }

        long now = System.currentTimeMillis();
        long lastBoot = p.getLong("last_boot_at", 0);
        int fastCount = p.getInt("fast_reboots", 0);

        // ★ 检查 1：上次标记是 BOOTING 但没置 READY → 上次执行中途挂了
        String mark = p.getString("bootmark", "");
        boolean abnormal = "BOOTING".equals(mark)
                || (lastBoot > 0 && (now - lastBoot) < FAST_REBOOT_MS);

        if (abnormal) {
            fastCount++;
        } else {
            fastCount = 0;   // 间隔够长，视为正常开机
        }

        // 持久化本次开机信息
        boolean ok = p.edit()
                .putLong("last_boot_at", now)
                .putInt("fast_reboots", fastCount)
                .commit();   // ★ 同步写入，确保落盘

        if (!ok) {
            // 写不进去 → 状态不可信 → 为安全起见禁止执行
            return "prefs_write_failed";
        }

        // ★ 检查 2：累计快速重启达到阈值 → 硬熔断
        if (fastCount >= FAST_REBOOT_LIMIT) {
            fuse(c, "fast_reboot_x" + fastCount);
            return "fast_reboot_x" + fastCount;
        }

        // ★ 检查 3：上次 BOOTING 没完成 → 立即熔断（不等到阈值）
        if ("BOOTING".equals(mark)) {
            fuse(c, "abnormal_reboot");
            return "abnormal_reboot";
        }

        return null;
    }

    /**
     * 即将执行危险操作前调用：写 BOOTING 标记。
     *
     * @return true = 标记已落盘，可以执行；false = 写失败，禁止执行
     */
    public static boolean beforeTrigger(Context c) {
        boolean ok = prefs(c).edit()
                .putString("bootmark", "BOOTING")
                .putLong("trigger_at", System.currentTimeMillis())
                .commit();
        if (!ok) {
            Logger.warn(TAG, "BOOTING 标记写入失败，禁止执行");
        }
        return ok;
    }

    /** 执行成功后调用：清标记，解除本次告警 */
    public static void onSuccess(Context c) {
        prefs(c).edit()
                .putString("bootmark", "READY")
                .putInt("fast_reboots", 0)   // 成功则清零快速重启计数
                .putBoolean("ever_succeeded", true)
                .commit();
        Logger.info(TAG, "熔断状态：成功，计数清零");
    }

    /** 执行失败后调用（不崩溃，只是业务失败）：不熔断，但标记 READY 避免误判 */
    public static void onFailure(Context c, String reason) {
        prefs(c).edit()
                .putString("bootmark", "READY")     // 已正常结束，不是异常重启
                .putString("last_fail", reason)
                .commit();
        Logger.warn(TAG, "熔断状态：业务失败（不熔断）: " + reason);
    }

    /** 永久熔断（只能手动解除） */
    public static void fuse(Context c, String reason) {
        prefs(c).edit()
                .putBoolean("fused", true)
                .putString("reason", reason)
                .putLong("fused_at", System.currentTimeMillis())
                .commit();
        Logger.error(TAG, "★★★ 已熔断: " + reason + "（需手动 reset）");
    }

    /**
     * 判断是否允许开机自动执行（综合判定）。
     *
     * @return null = 允许；非 null = 禁止原因
     */
    public static String checkCanRun(Context c) {
        SharedPreferences p = prefs(c);

        // 1. 硬熔断
        if (p.getBoolean("fused", false)) {
            return "fused(" + p.getString("reason", "?") + ")";
        }

        // 2. 已经成功过一次 → 不再自动跑（一次性）
        if (p.getBoolean("ever_succeeded", false)) {
            return "already_succeeded";
        }

        // 3. 已经执行过（无论成败）→ 不再自动跑（一次性）
        if (p.getBoolean("boot_executed", false)) {
            return "already_executed";
        }

        return null;
    }

    /** 标记"已执行过"（在执行前调用，commit 必须成功） */
    public static boolean markExecuted(Context c) {
        boolean ok = prefs(c).edit()
                .putBoolean("boot_executed", true)
                .putLong("executed_at", System.currentTimeMillis())
                .commit();
        if (!ok) {
            Logger.error(TAG, "★ 执行标记写入失败 → 必须放弃执行（防循环）");
        }
        return ok;
    }

    /** 手动解除熔断（调试用，需显式调用） */
    public static String reset(Context c) {
        prefs(c).edit().clear().commit();
        Logger.info(TAG, "熔断已手动解除");
        return "reset OK";
    }

    /** 状态字符串（供诊断） */
    public static String status(Context c) {
        SharedPreferences p = prefs(c);
        return "fused=" + p.getBoolean("fused", false)
                + " reason=" + p.getString("reason", "-")
                + " bootmark=" + p.getString("bootmark", "-")
                + " fast_reboots=" + p.getInt("fast_reboots", 0)
                + " executed=" + p.getBoolean("boot_executed", false)
                + " succeeded=" + p.getBoolean("ever_succeeded", false);
    }
}
