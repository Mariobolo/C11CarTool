package com.c11.cartool;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 一次性开机触发（[v0.5.1]）—— 带多重熔断保护
 *
 * <h2>★ 用户核心担忧：防止"开机→触发→崩溃重启→再触发"死循环</h2>
 *
 * <h2>五层防御（任一层命中即停）</h2>
 * <ol>
 *   <li><b>快速重启检测</b>：两次开机间隔 &lt; 10 分钟 → 计数，累计 2 次 → 硬熔断</li>
 *   <li><b>BOOTING 标记</b>：执行时写 BOOTING，成功后才置 READY；
 *       下次开机若发现还是 BOOTING = 上次中途崩了 → 立即熔断</li>
 *   <li><b>一次性执行</b>：boot_executed 标记（commit 返回值必须为 true）</li>
 *   <li><b>成功即停</b>：ever_succeeded 标记，成功一次后永不自动跑</li>
 *   <li><b>硬熔断</b>：fused=true 后永久禁止，只能手动 reset()</li>
 * </ol>
 *
 * <h2>★ 绝对不做的事（红线）</h2>
 * <ul>
 *   <li>不重启系统（不调 reboot/powerctl）</li>
 *   <li>不关机</li>
 *   <li>不恢复出厂设置（df.c11 的 BootLoopGuard 有这个，绝不移植）</li>
 *   <li>不改 SELinux</li>
 *   <li>不写系统分区</li>
 * </ul>
 *
 * <h2>执行内容</h2>
 * <p>只做<b>低风险</b>操作：启动底座服务 + openLogServer（恢复 ADB 可用性）。
 * <b>不做</b> DF 页缓存写（风险高，必须人工确认）。</p>
 */
public final class BootOnceReceiver extends BroadcastReceiver {

    private static final String TAG = "C11Boot";
    private static final int DELAY_SEC = 90;   // 延迟 90s，等系统完全稳定

    @Override public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        Logger.info(TAG, "收到广播: " + action);

        final Context app = ctx.getApplicationContext();

        // ══════════════════════════════════════════════════════
        // 第 1 层：记录本次开机，检测异常重启
        // ══════════════════════════════════════════════════════
        String bootReason;
        try {
            bootReason = SafetyFuse.onBoot(app);
        } catch (Throwable t) {
            // 连熔断状态都读不出来 → 绝对不执行
            Logger.error(TAG, "★ 熔断检查异常，拒绝执行: " + t);
            return;
        }
        if (bootReason != null) {
            Logger.warn(TAG, "★ 熔断拦截（不执行）: " + bootReason);
            Logger.warn(TAG, "   状态: " + SafetyFuse.status(app));
            return;
        }

        // ══════════════════════════════════════════════════════
        // 第 2/3/4 层：检查是否可以执行
        // ══════════════════════════════════════════════════════
        String canRun;
        try {
            canRun = SafetyFuse.checkCanRun(app);
        } catch (Throwable t) {
            Logger.error(TAG, "★ canRun 检查异常，拒绝执行: " + t);
            return;
        }
        if (canRun != null) {
            Logger.info(TAG, "跳过执行: " + canRun);
            return;
        }

        // ══════════════════════════════════════════════════════
        // 第 5 层：执行前写"已执行"标记（commit 必须成功）
        // ══════════════════════════════════════════════════════
        if (!SafetyFuse.markExecuted(app)) {
            // 标记写不进去 → 下次开机还会执行 → 必须放弃
            Logger.error(TAG, "★ 无法写入执行标记，放弃执行（防循环）");
            return;
        }
        // 写 BOOTING 标记（用于检测"执行中途崩溃"）
        if (!SafetyFuse.beforeTrigger(app)) {
            Logger.error(TAG, "★ 无法写入 BOOTING 标记，放弃执行");
            return;
        }

        Logger.info(TAG, "★ 所有熔断检查通过，将在 " + DELAY_SEC + "s 后执行一次");

        // ══════════════════════════════════════════════════════
        // 延迟执行（一次性，不重试）
        // ══════════════════════════════════════════════════════
        new Thread(() -> {
            try {
                Thread.sleep(DELAY_SEC * 1000L);
                Logger.info(TAG, "=== 开机任务开始（只执行这一次）===");

                // 1. 启动底座服务
                try {
                    app.startService(new Intent(app, PrivilegeService.class));
                    Thread.sleep(5000);
                } catch (Throwable t) {
                    Logger.warn(TAG, "启动底座失败: " + t);
                }

                // 2. 只做低风险操作：openLogServer
                boolean bizOk = false;
                try {
                    Sh.setContext(app);
                    com.c11.cartool.vehicle.SystemSdkBridge.Result r =
                            com.c11.cartool.vehicle.SystemSdkBridge.openLogServer();
                    bizOk = r.ok;
                    Logger.info(TAG, "openLogServer: ok=" + bizOk);
                    Thread.sleep(3000);
                } catch (Throwable t) {
                    Logger.warn(TAG, "openLogServer 失败: " + t);
                }

                // 3. 记录结果
                try {
                    String svc = Sh.run("getprop init.svc.leap_logcat").out.trim();
                    String adb = Sh.run("getprop persist.sys.leap.wifiadb").out.trim();
                    Logger.info(TAG, "leap_logcat=" + svc + " wifiadb=" + adb);
                } catch (Throwable ignored) { }

                // ★ 关键：无论成败都置 READY，避免下次开机误判为"异常重启"
                if (bizOk) {
                    SafetyFuse.onSuccess(app);
                } else {
                    SafetyFuse.onFailure(app, "openLogServer_failed");
                }
                Logger.info(TAG, "=== 开机任务结束（绝不重试）===");
            } catch (Throwable t) {
                // 即使这里抛异常，也必须置 READY，否则下次开机被判定异常重启
                Logger.error(TAG, "任务异常: " + t);
                try {
                    SafetyFuse.onFailure(app, "exception:" + t.getClass().getSimpleName());
                } catch (Throwable ignored) { }
            }
        }, "c11-boot-once").start();
    }

    /** 调试用：完全重置熔断状态（清除所有标记） */
    public static String resetAll(Context ctx) {
        return SafetyFuse.reset(ctx);
    }

    /** 调试用：查看熔断状态 */
    public static String status(Context ctx) {
        return SafetyFuse.status(ctx);
    }
}
