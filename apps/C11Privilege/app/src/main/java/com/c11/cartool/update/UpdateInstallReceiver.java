package com.c11.cartool.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import android.widget.Toast;

/**
 * [2026-12-17 更新中心 v1] 接收 PackageInstaller 会话状态：
 * - STATUS_PENDING_USER_ACTION：拉起系统安装确认界面（用户必须点“安装/更新”）；
 * - STATUS_SUCCESS：提示安装完成；
 * - 其他：记录并 Toast 失败原因。
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {

    private static final String TAG = "C11Update";
    public static final String ACTION_STATUS = "com.c11.privilege.UPDATE_INSTALL_STATUS";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i(TAG, "install status=" + status + " msg=" + msg);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                } catch (Throwable t) {
                    Log.w(TAG, "start install confirm failed: " + t);
                    toast(context, "无法打开系统安装确认: " + t);
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            toast(context, "安装成功");
        } else {
            String reason;
            if (status == PackageInstaller.STATUS_FAILURE_ABORTED) reason = "用户取消";
            else if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) reason = "被系统阻止（请允许“安装未知应用”）";
            else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) reason = "与已安装应用冲突（签名/版本）";
            else if (status == PackageInstaller.STATUS_FAILURE_INVALID) reason = "安装包无效";
            else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) reason = "与设备不兼容";
            else reason = "错误码 " + status;
            toast(context, "安装未完成：" + reason + (msg == null ? "" : " " + msg));
        }
    }

    private static void toast(Context c, String s) {
        try { Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
    }
}
