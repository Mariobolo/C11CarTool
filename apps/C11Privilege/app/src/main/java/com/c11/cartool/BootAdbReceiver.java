package com.c11.cartool;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机快速 ADB 接收器（2026-12-19，取代一次性 {@link BootOnceReceiver} 作为 Manifest 注册入口）。
 *
 * <p>每次 {@code BOOT_COMPLETED} 都拉起前台底座服务 {@link PrivilegeService}，并让它执行
 * {@link BootAdbRuntime}：使用底座自带的 DF 快速提权原语在就绪后立即开启 wifi ADB（不再加 90 秒固定延时）。
 * 熔断/一次性标记属于旧 BootOnce 试验，不再参与本路径；本路径自身由 {@link BootAdbManager} 做有界轮次与
 * 超时控制，失败即返回，不重启、不关机、不重试到死循环。</p>
 *
 * <p>仅监听 {@code BOOT_COMPLETED}（用户解锁后的开机完成广播），不监听 LOCKED_BOOT，避免凭据存储未解锁时执行。</p>
 */
public final class BootAdbReceiver extends BroadcastReceiver {

    private static final String TAG = "C11BootAdbRx";
    /** 传给 PrivilegeService 的启动动作。 */
    public static final String ACTION_BOOT_ADB = "com.c11.privilege.action.BOOT_ADB";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            Logger.info(TAG, "收到 BOOT_COMPLETED，拉起前台底座并排队开机快速 ADB");
            Intent svc = new Intent(context, PrivilegeService.class).setAction(ACTION_BOOT_ADB);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc);
            else context.startService(svc);
        } catch (Throwable t) {
            Logger.error(TAG, "启动开机快速 ADB 失败: " + t);
        }
    }
}
