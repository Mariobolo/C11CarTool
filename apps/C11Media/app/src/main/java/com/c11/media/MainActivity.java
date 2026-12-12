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
         * [v0.2.0 修复] 原 jadx 反编译失败（抛 UnsupportedOperationException，
         * 导致 MainActivity 一启动就 FATAL EXCEPTION 崩溃）。
         * 本实现从 smali 还原
         * （_SECRET_C11_PRIVATE/fangkong_ref/decomp/.../MainActivity.smali L207-372）。
         *
         * 检查三个关键权限并把状态刷到 UI：
         *   1. 通知监听（NotificationListener）— 读媒体元数据
         *   2. 悬浮窗（SYSTEM_ALERT_WINDOW）— 显示歌词/歌名
         *   3. WRITE_SECURE_SETTINGS — 兼容旧逻辑
         */
        boolean nlOk;
        try {
            // ---- 1. 通知监听权限 ----
            boolean granted = false;
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService("notification");
                if (nm != null) {
                    android.content.ComponentName cn =
                            new android.content.ComponentName(this, NLService.class);
                    granted = nm.isNotificationListenerAccessGranted(cn);
                }
            }
            // 兜底：读 secure settings 字符串
            if (!granted) {
                String list = android.provider.Settings.Secure.getString(
                        getContentResolver(),
                        "enabled_notification_listeners");
                if (list != null) {
                    String me = getPackageName() + "/" + NLService.class.getName();
                    granted = list.contains(me);
                }
            }
            nlOk = granted;
        } catch (Throwable t) {
            nlOk = false;
        }
        mark(stNl, nlOk);

        // ---- 2. 悬浮窗权限 ----
        boolean overlayOk;
        try {
            overlayOk = android.provider.Settings.canDrawOverlays(this);
        } catch (Throwable t) {
            overlayOk = false;
        }
        mark(stOverlay, overlayOk);

        // ---- 3. WRITE_SECURE_SETTINGS ----
        boolean secureOk;
        try {
            secureOk = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            secureOk = false;
        }
        mark(stSecure, secureOk);

        // ---- 汇总提示 ----
        if (nlOk && overlayOk && secureOk) {
            if (tvNote != null) {
                tvNote.setText("三个权限都开好了，直接用方向盘就行。");
            }
        }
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
