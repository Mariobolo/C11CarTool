package com.c11.dvr;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * 开机自启 —— 自动启动哨兵模式（[v0.1.0]）
 *
 * <h2>执行条件（全部满足才启动）</h2>
 * <ol>
 *   <li>用户开关为开（默认开）</li>
 *   <li><b>不在循环重启中</b>（{@link BootGuard#isRebootLoop}）</li>
 * </ol>
 *
 * <h2>★ 为什么判断循环重启</h2>
 * <p>若应用导致系统循环重启，每次开机又自动启动会形成死循环。
 * 用「开机不足 3 分钟」判定快速重启，连续 3 次则跳过本次自启。</p>
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "C11DVR";

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        Log.i(TAG, "收到广播: " + action);
        // [0.1.0-rc.1 P0 安全加固] 只接受系统开机广播，拒绝任意 action 的显式广播触发自启
        if (!"android.intent.action.BOOT_COMPLETED".equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            Log.i(TAG, "非开机广播，忽略: " + action);
            return;
        }

        // 1. 用户开关（[2026-12-17] 统一以 RecordingStore 的“开机自动录制”为准，
        //    与 UI 显示一致；不再使用 BootGuard 里默认 true 的旧副本，避免清除数据后又偷偷自启）。
        boolean autoOn = false;
        try {
            com.c11.dvr.rec.RecordingSettings rs =
                    new com.c11.dvr.rec.RecordingStore(context).load();
            autoOn = rs.autoStartOnBoot();
        } catch (Throwable t) {
            Log.w(TAG, "读取开机自动录制开关失败，保守跳过: " + t);
        }
        if (!autoOn) {
            Log.i(TAG, "开机自动录制未开启，跳过");
            return;
        }

        // 2. ★ 循环重启检测
        if (BootGuard.isRebootLoop(context)) {
            Log.w(TAG, "检测到循环重启，本次跳过自启");
            return;
        }

        // 3. 启动录像/哨兵服务
        try {
            Intent svc = new Intent(context, com.c11.dvr.rec.RecordService.class);
            // [2026-12-17] 标明开机自启：服务只允许写外置卷；外置卷暂未挂载时最多等待 60s，
            // 等不到就放弃本次自启（绝不回退写内部共享存储 /data）。
            svc.putExtra("autoBoot", true);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
            Log.i(TAG, "✓ 已自启录像/哨兵服务");
        } catch (Throwable t) {
            Log.w(TAG, "自启失败: " + t);
        }
    }
}
