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

        // 1. 用户开关
        if (!BootGuard.autoStartEnabled(context)) {
            Log.i(TAG, "用户已关闭自启，跳过");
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
