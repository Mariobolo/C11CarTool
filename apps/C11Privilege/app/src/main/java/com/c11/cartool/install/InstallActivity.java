package com.c11.cartool.install;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import com.c11.cartool.PrivilegeService;
import com.c11.cartool.Sh;

import org.json.JSONObject;

/**
 * 文件关联一键安装入口（2026-12-22）。
 *
 * <p>关联 .apk / .apk.1 / .apk.1.1 的 VIEW（content:// 或 file://）：启动底座前台服务保活，
 * 调用与更新中心/HTTP 完全相同的 InstallEngine（auto 双模式 + 系统确认兜底），
 * 立即返回并以后台 Toast（每 3 秒）/安装通知汇报进度。</p>
 */
public final class InstallActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        Uri data = in == null ? null : in.getData();
        try { Sh.setContext(getApplicationContext()); } catch (Throwable ignored) { }
        try { startService(new Intent(this, PrivilegeService.class)); } catch (Throwable ignored) { }
        if (data == null) {
            Toast.makeText(this, "C11 一键安装：未收到 APK 文件", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        String mode = in == null ? null : in.getStringExtra("mode");
        JSONObject res = InstallEngine.startAsync(getApplicationContext(), data.toString(), mode);
        boolean queued = res.optBoolean("success", false);
        String msg = queued
                ? "C11 一键安装已启动：" + (data.getLastPathSegment() == null ? "APK" : data.getLastPathSegment())
                + "（后台执行，每 3 秒 Toast 汇报）"
                : "C11 安装未启动：" + res.optString("message", res.optString("status", "未知原因"));
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
