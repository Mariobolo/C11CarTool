package com.c11.media;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.Switch;
import android.widget.TextView;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public class MainActivity extends Activity {
    private TextView stNl;
    private TextView stOverlay;
    private TextView stSecure;
    private TextView tvNote;
    private TextView tvStatus;

    @Override // android.app.Activity
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_main);
        BridgeService.FORCE = true;
        try {
            startService(new Intent(this, BridgeService.class));
        } catch (Throwable unused) {
        }
        requestShizuku();
        this.stNl = (TextView) findViewById(R.id.stNl);
        this.stOverlay = (TextView) findViewById(R.id.stOverlay);
        this.stSecure = (TextView) findViewById(R.id.stSecure);
        this.tvStatus = (TextView) findViewById(R.id.tvStatus);
        this.tvNote = (TextView) findViewById(R.id.tvPermNote);
        Switch r2 = (Switch) findViewById(R.id.swOverlay);
        if (r2 != null) {
            r2.setChecked(Prefs.overlayOn(this));
            r2.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() { // from class: com.c11.media.MainActivity.1
                @Override // android.widget.CompoundButton.OnCheckedChangeListener
                public void onCheckedChanged(CompoundButton compoundButton, boolean z) {
                    Prefs.setOverlayOn(MainActivity.this, z);
                    if (z) {
                        return;
                    }
                    MediaOverlay.hide();
                }
            });
        }
        // ★ [v0.1.0] 开机自启开关（默认开，用户可关）
        Switch swAuto = (Switch) findViewById(R.id.swAutoStart);
        if (swAuto != null) {
            swAuto.setChecked(BootGuard.autoStartEnabled(this));
            swAuto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton cb, boolean on) {
                    BootGuard.setAutoStartEnabled(MainActivity.this, on);
                }
            });
        }
        findViewById(R.id.btnNl).setOnClickListener(new View.OnClickListener() { // from class: com.c11.media.MainActivity.2
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                try {
                    MainActivity.this.startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
                } catch (Throwable unused2) {
                    MainActivity.this.tvNote.setText("打不开设置页，请在系统设置里手动找到『通知使用权』");
                }
            }
        });
        findViewById(R.id.btnOverlay).setOnClickListener(new View.OnClickListener() { // from class: com.c11.media.MainActivity.3
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                try {
                    MainActivity.this.startActivity(new Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION", Uri.parse("package:" + MainActivity.this.getPackageName())));
                } catch (Throwable unused2) {
                    MainActivity.this.tvNote.setText("打不开悬浮窗设置页，请在系统设置里手动开启『悬浮窗/显示在其他应用上层』");
                }
            }
        });
        findViewById(R.id.btnSecure).setOnClickListener(new View.OnClickListener() { // from class: com.c11.media.MainActivity.4
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.grantAll();
            }
        });
        bind(R.id.btnPrev, 88);
        bind(R.id.btnPlay, 85);
        bind(R.id.btnNext, 87);
        refreshPerms();
        refreshStatus();
    }

        /**
     * [v0.1.0 改造] 原来请求 Shizuku 授权。
     *
     * <p>现在不需要了 —— 命令走 C11Privilege 权限底座（HTTP 8092）。
     * 本方法改为检查底座可用性，仅记录日志。</p>
     */
    private void requestShizuku() {
        try {
            boolean ok = Shell.available(this);
            String ch = Shell.channel(this);
            Log.i("C11MEDIA", "执行通道: " + ch + " (可用=" + ok + ")");
        } catch (Throwable t) {
            Log.w("C11MEDIA", "检查执行通道失败: " + t);
        }
    }

    @Override // android.app.Activity
    protected void onResume() {
        super.onResume();
        refreshPerms();
        refreshStatus();
    }

    private void bind(int i, final int i2) {
        Button button = (Button) findViewById(i);
        if (button == null) {
            return;
        }
        button.setOnClickListener(new View.OnClickListener() { // from class: com.c11.media.MainActivity.5
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                BridgeService.perform(MainActivity.this, i2);
                view.postDelayed(new Runnable() { // from class: com.c11.media.MainActivity.5.1
                    @Override // java.lang.Runnable
                    public void run() {
                        MainActivity.this.refreshStatus();
                    }
                }, 600L);
            }
        });
    }

    /* JADX INFO: Access modifiers changed from: private */
        /**
     * [v0.1.0 改造] 一键授权。
     *
     * <p>原来通过自带的 AdbClient 走 ADB；现在改为通过 C11Privilege 权限底座
     * （见 {@link Shell#run}）。底座可用时身份是 leapmotor 域 uid=0，能力更强。</p>
     */
    public void grantAll() {
        this.tvNote.setText("正在通过权限底座授权…");
        final String packageName = getPackageName();
        final String cmd = "pm grant " + packageName
                + " android.permission.WRITE_SECURE_SETTINGS"
                + "; appops set " + packageName + " SYSTEM_ALERT_WINDOW allow"
                + "; cmd notification allow_listener " + packageName
                + "/" + NLService.class.getName();

        new Thread(new Runnable() {
            @Override public void run() {
                String out = Shell.run(MainActivity.this, cmd);
                final boolean ok = out != null && !out.contains("Error")
                        && !out.contains("Exception");
                MainActivity.this.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (ok) {
                            MainActivity.this.tvNote.setText("授权命令已执行，正在刷新状态…（如果没有生效，重新打开本页面）");
                        } else {
                            MainActivity.this.tvNote.setText("授权命令返回：" + out + "\n若未生效，可在系统设置里手动开启。");
                        }
                    }
                });
                MainActivity.this.tvNote.postDelayed(new Runnable() {
                    @Override public void run() {
                        MainActivity.this.refreshPerms();
                    }
                }, 1000L);
            }
        }, "grant-all").start();
    }

    /* JADX INFO: Access modifiers changed from: private */
    /* JADX WARN: Removed duplicated region for block: B:23:0x006f  */
    /*
        Code decompiled incorrectly, please refer to instructions dump.
        To view partially-correct add '--show-bad-code' argument
    */
    public void refreshPerms() {
        /*
            r5 = this;
            r0 = 1
            r1 = 0
            int r2 = android.os.Build.VERSION.SDK_INT     // Catch: java.lang.Throwable -> L55
            r3 = 27
            if (r2 < r3) goto L21
            java.lang.String r2 = "notification"
            java.lang.Object r2 = r5.getSystemService(r2)     // Catch: java.lang.Throwable -> L55
            android.app.NotificationManager r2 = (android.app.NotificationManager) r2     // Catch: java.lang.Throwable -> L55
            if (r2 == 0) goto L55
            android.content.ComponentName r3 = new android.content.ComponentName     // Catch: java.lang.Throwable -> L55
            java.lang.Class<com.c11.media.NLService> r4 = com.c11.media.NLService.class
            r3.<init>(r5, r4)     // Catch: java.lang.Throwable -> L55
            boolean r2 = r2.isNotificationListenerAccessGranted(r3)     // Catch: java.lang.Throwable -> L55
            if (r2 == 0) goto L55
        L1f:
            r2 = r0
            goto L56
        L21:
            android.content.ContentResolver r2 = r5.getContentResolver()     // Catch: java.lang.Throwable -> L55
            java.lang.String r3 = "enabled_notification_listeners"
            java.lang.String r2 = android.provider.Settings.Secure.getString(r2, r3)     // Catch: java.lang.Throwable -> L55
            if (r2 == 0) goto L55
            java.lang.StringBuilder r3 = new java.lang.StringBuilder     // Catch: java.lang.Throwable -> L55
            r3.<init>()     // Catch: java.lang.Throwable -> L55
            java.lang.String r4 = r5.getPackageName()     // Catch: java.lang.Throwable -> L55
            java.lang.StringBuilder r3 = r3.append(r4)     // Catch: java.lang.Throwable -> L55
            java.lang.String r4 = "/"
            java.lang.StringBuilder r3 = r3.append(r4)     // Catch: java.lang.Throwable -> L55
            java.lang.Class<com.c11.media.NLService> r4 = com.c11.media.NLService.class
            java.lang.String r4 = r4.getName()     // Catch: java.lang.Throwable -> L55
            java.lang.StringBuilder r3 = r3.append(r4)     // Catch: java.lang.Throwable -> L55
            java.lang.String r3 = r3.toString()     // Catch: java.lang.Throwable -> L55
            boolean r2 = r2.contains(r3)     // Catch: java.lang.Throwable -> L55
            if (r2 == 0) goto L55
            goto L1f
        L55:
            r2 = r1
        L56:
            android.widget.TextView r3 = r5.stNl
            r5.mark(r3, r2)
            boolean r3 = android.provider.Settings.canDrawOverlays(r5)     // Catch: java.lang.Throwable -> L60
            goto L61
        L60:
            r3 = r1
        L61:
            android.widget.TextView r4 = r5.stOverlay
            r5.mark(r4, r3)
            java.lang.String r4 = "android.permission.WRITE_SECURE_SETTINGS"
            int r4 = r5.checkSelfPermission(r4)
            if (r4 != 0) goto L6f
            goto L70
        L6f:
            r0 = r1
        L70:
            android.widget.TextView r1 = r5.stSecure
            r5.mark(r1, r0)
            if (r2 == 0) goto L82
            if (r3 == 0) goto L82
            if (r0 == 0) goto L82
            android.widget.TextView r0 = r5.tvNote
            java.lang.String r1 = "三个权限都开好了，直接用方向盘就行。"
            r0.setText(r1)
        L82:
            return
        */
        throw new UnsupportedOperationException("Method not decompiled: com.c11.media.MainActivity.refreshPerms():void");
    }

    private void mark(TextView textView, boolean z) {
        if (textView == null) {
            return;
        }
        textView.setText(z ? R.string.perm_ok : R.string.perm_no);
        textView.setTextColor(z ? -16724121 : -38037);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void refreshStatus() {
        if (this.tvStatus == null) {
            return;
        }
        String lastPkg = Prefs.lastPkg(this);
        if (TextUtils.isEmpty(lastPkg)) {
            this.tvStatus.setText("当前接管：（还没有记录，用一次音乐 App 就有了）");
        } else {
            this.tvStatus.setText("当前接管：" + lastPkg);
        }
    }
}
