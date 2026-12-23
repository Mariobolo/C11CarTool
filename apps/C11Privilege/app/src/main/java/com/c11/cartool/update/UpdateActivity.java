package com.c11.cartool.update;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * [2026-12-17 更新中心 v1] 底座内置的模块更新页。
 *
 * <p>检查 GitHub + Gitee 两个平台最新 Release，列出套件各模块（底座/DVR/车控/媒体）的
 * 已安装版本、最新版本、是否可更新；由用户逐项点击“下载并安装”，再经系统安装器确认。
 * 绝不后台自动下载/自动安装。</p>
 */
public final class UpdateActivity extends Activity {

    private static final String TAG = "C11UpdateUI";

    private static final int BG = 0xFF0C1222;
    private static final int CARD = 0xFF161E31;
    private static final int FG = 0xFFE4E4E7;
    private static final int DIM = 0xFF9CA3AF;
    private static final int BLUE = 0xFF3B82F6;
    private static final int GREEN = 0xFF22C55E;
    private static final int AMBER = 0xFFEAB308;
    private static final int RED = 0xFFEF4444;

    // [2026-12-22] 推荐手机助手（CarAdb 车机助手 v4.5）Release 直连；二维码 assets/phone_assistant_qr.png 编码同一 URL。
    private static final String PHONE_ASSISTANT_URL =
            "https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.8/car-adb-assistant.apk";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout listBox;
    private TextView statusView;
    private TextView summaryView;
    private Button checkBtn;
    private volatile boolean busy = false;
    private boolean firstAutoCheck = true;
    private static final int REQ_STORAGE_INSTALL = 7002;
    private JSONObject pendingInstallMo;
    private Button pendingInstallBtn;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
    }

    @Override protected void onResume() {
        super.onResume();
        if (firstAutoCheck && !busy) {
            firstAutoCheck = false;
            checkNow();
        }
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(22);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);

        // [2026-12-22] 更新页左上角：推荐安装手机助手 + 二维码（扫码/点按钮直达 Release 下载）
        root.addView(buildPhoneAssistantPromo());

        TextView title = new TextView(this);
        title.setText("更新中心");
        title.setTextColor(FG);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("实验版 · 检查 GitHub / Gitee 官方 Release · 由你选择是否安装更新");
        sub.setTextColor(DIM);
        sub.setTextSize(13);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        checkBtn = mkBtn("检查更新", BLUE);
        checkBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { checkNow(); }
        });
        Button backBtn = mkBtn("返回", DIM);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp1.rightMargin = dp(8);
        row.addView(checkBtn, lp1);
        row.addView(backBtn, new LinearLayout.LayoutParams(0, dp(48), 0.55f));
        root.addView(row);

        statusView = new TextView(this);
        statusView.setTextColor(FG);
        statusView.setTextSize(14);
        statusView.setPadding(0, dp(10), 0, dp(4));
        statusView.setText("准备检查…");
        root.addView(statusView);

        summaryView = new TextView(this);
        summaryView.setTextColor(DIM);
        summaryView.setTextSize(12);
        summaryView.setPadding(0, 0, 0, dp(8));
        root.addView(summaryView);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);

        TextView tip = new TextView(this);
        tip.setText("说明：只读取固定仓库的 Release 信息与资产；下载后校验 SHA-256、包名、版本与签名证书，"
                + "然后调用系统安装器，必须你在车机屏幕点“安装”才会安装。不会自动安装，也不会读取/上传车辆数据。");
        tip.setTextColor(DIM);
        tip.setTextSize(11);
        tip.setPadding(0, dp(14), 0, 0);
        root.addView(tip);

        setContentView(sv);
    }

    /** 顶部推荐安装卡片：左上二维码 + 右侧说明/下载按钮（均打开 Release 直连）。 */
    private View buildPhoneAssistantPromo() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackgroundColor(CARD);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(12);
        card.setLayoutParams(clp);

        ImageView qr = new ImageView(this);
        try {
            Bitmap bm = BitmapFactory.decodeStream(getAssets().open("phone_assistant_qr.png"));
            if (bm != null) qr.setImageBitmap(bm);
        } catch (Throwable ignored) { }
        qr.setAdjustViewBounds(true);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(104), dp(104));
        qlp.rightMargin = dp(12);
        qr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneAssistant(); }
        });
        card.addView(qr, qlp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText("推荐安装：CarAdb 车机助手 v4.5（手机端）");
        t.setTextColor(FG);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        TextView d = new TextView(this);
        d.setText("车友手机助手：一键安装应用/白名单/Dock 快捷功能；内置底座 APK 与双模式安装。\n扫码或点下方按钮下载 APK（GitHub Release 直连）。");
        d.setTextColor(DIM);
        d.setTextSize(12);
        d.setPadding(0, dp(3), 0, dp(6));
        col.addView(d);
        Button dl = mkBtn("下载手机助手 APK（扫码同链接）", BLUE);
        dl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneAssistant(); }
        });
        col.addView(dl, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    private void openPhoneAssistant() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PHONE_ASSISTANT_URL)));
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开下载链接，请手动访问：" + PHONE_ASSISTANT_URL, Toast.LENGTH_LONG).show();
        }
    }

    // ── 检查 ──

    private void checkNow() {
        if (busy) return;
        busy = true;
        checkBtn.setEnabled(false);
        statusView.setTextColor(FG);
        statusView.setText("正在检查 GitHub / Gitee 发布…");
        new Thread(new Runnable() {
            @Override public void run() {
                final JSONObject result = UpdateManager.check(getApplicationContext());
                ui.post(new Runnable() {
                    @Override public void run() { render(result); }
                });
            }
        }, "update-check").start();
    }

    private void render(JSONObject root) {
        busy = false;
        checkBtn.setEnabled(true);
        listBox.removeAllViews();
        boolean ok = root.optBoolean("success", false);
        JSONObject gh = root.optJSONObject("github");
        JSONObject gtee = root.optJSONObject("gitee");
        summaryView.setText("GitHub: " + sourceText(gh) + "    Gitee: " + sourceText(gtee));
        if (!ok) {
            statusView.setTextColor(RED);
            statusView.setText("检查失败：" + root.optString("error", "未知错误"));
        } else {
            statusView.setTextColor(GREEN);
            statusView.setText("检查完成 · " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()));
        }
        JSONArray mods = root.optJSONArray("modules");
        if (mods != null) {
            for (int i = 0; i < mods.length(); i++) {
                JSONObject mo = mods.optJSONObject(i);
                if (mo != null) listBox.addView(buildCard(mo));
            }
        }
    }

    private static String sourceText(JSONObject src) {
        if (src == null) return "?";
        if (src.optBoolean("ok", false)) return "正常(" + src.optInt("matched", 0) + ")";
        return "失败: " + shortText(src.optString("error", ""));
    }

    private View buildCard(final JSONObject mo) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(10);
        card.setLayoutParams(clp);

        String status = mo.optString("status", "");
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(mo.optString("name", mo.optString("id", "?")));
        name.setTextColor(FG);
        name.setTextSize(17);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView badge = new TextView(this);
        badge.setText(statusLabel(status));
        badge.setTextColor(statusColor(status));
        badge.setTextSize(13);
        head.addView(badge);
        card.addView(head);

        boolean installed = mo.optBoolean("installed", false);
        TextView line1 = new TextView(this);
        line1.setText(installed
                ? "已安装：v" + mo.optString("installedVersionName", "?")
                    + "（versionCode " + mo.optInt("installedVersionCode", 0) + "）"
                : "未安装");
        line1.setTextColor(installed ? FG : DIM);
        line1.setTextSize(13);
        line1.setPadding(0, dp(6), 0, 0);
        card.addView(line1);

        JSONObject latest = mo.optJSONObject("latest");
        TextView line2 = new TextView(this);
        if (latest == null) {
            line2.setText("最新发布：暂无（该模块尚未发布 Release）");
            line2.setTextColor(DIM);
        } else {
            String channel = "experimental".equals(latest.optString("channel")) ? "实验版" : "正式版";
            StringBuilder sb = new StringBuilder();
            sb.append("最新发布：v").append(latest.optString("versionName", "?"))
                    .append("（versionCode ").append(latest.optInt("versionCode", 0)).append("）")
                    .append(" · ").append(channel);
            long sz = latest.optLong("size", 0);
            if (sz > 0) sb.append(" · ").append(UpdateManager.fmtBytes(sz));
            JSONArray dl = latest.optJSONArray("downloads");
            if (dl != null && dl.length() > 0) {
                sb.append(" · 来源:");
                for (int i = 0; i < dl.length(); i++) {
                    JSONObject d = dl.optJSONObject(i);
                    if (d != null) sb.append(" ").append(d.optString("platform", "?"));
                }
            }
            line2.setText(sb.toString());
            line2.setTextColor(FG);
        }
        line2.setTextSize(13);
        line2.setPadding(0, dp(3), 0, 0);
        card.addView(line2);

        JSONObject sources = mo.optJSONObject("sources");
        if (sources != null && (!"ok".equals(sources.optString("github")) || !"ok".equals(sources.optString("gitee")))) {
            TextView sl = new TextView(this);
            sl.setText("GitHub: " + sources.optString("github", "?") + " · Gitee: " + sources.optString("gitee", "?"));
            sl.setTextColor(AMBER);
            sl.setTextSize(11);
            sl.setPadding(0, dp(3), 0, 0);
            card.addView(sl);
        }

        final Button action = mkBtn("", BLUE);
        action.setTextSize(14);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        alp.topMargin = dp(10);
        boolean canInstall = "UPDATE_AVAILABLE".equals(status) || "NOT_INSTALLED".equals(status);
        if (canInstall) {
            action.setText("NOT_INSTALLED".equals(status) ? "下载并安装" : "下载并安装更新");
            action.setTextColor(BLUE);
            action.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onInstallClicked(mo, action); }
            });
        } else {
            action.setEnabled(false);
            action.setText(status == null || status.isEmpty() ? "—" : statusLabel(status));
            action.setTextColor(DIM);
        }
        card.addView(action, alp);
        return card;
    }

    private void onInstallClicked(final JSONObject mo, final Button btn) {
        // [2026-12-22 rc.4] 首次安装未授予存储权限时：运行时申请；授权后自动继续下载安装。
        if (!com.c11.cartool.SelfCheck.storagePermissionGranted(this)
                || !com.c11.cartool.SelfCheck.probeStorage()) {
            pendingInstallMo = mo;
            pendingInstallBtn = btn;
            Toast.makeText(this, "需要存储权限写 /sdcard/.c；请在系统弹窗点允许，授权后自动继续", Toast.LENGTH_LONG).show();
            requestPermissions(new String[]{
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE_INSTALL);
            return;
        }
        startDownloadInstall(mo, btn);
    }

    private void startDownloadInstall(final JSONObject mo, final Button btn) {
        btn.setEnabled(false);
        btn.setTextColor(AMBER);
        btn.setText("准备下载…");
        final String id = mo.optString("id", "");
        statusView.setTextColor(FG);
        statusView.setText("正在准备 " + mo.optString("name", id) + " …");
        new Thread(new Runnable() {
            @Override public void run() {
                final JSONObject res = UpdateManager.downloadAndInstall(getApplicationContext(), mo,
                        new UpdateManager.Progress() {
                            @Override public void onProgress(final String phase, final int percent, final String msg) {
                                ui.post(new Runnable() {
                                    @Override public void run() {
                                        statusView.setText(msg);
                                        if ("download".equals(phase)) {
                                            btn.setText("下载中 " + percent + "%");
                                        } else if ("install".equals(phase)) {
                                            btn.setText("安装中…");
                                        } else {
                                            btn.setText("校验/准备中…");
                                        }
                                    }
                                });
                            }
                        });
                ui.post(new Runnable() {
                    @Override public void run() {
                        boolean success = res.optBoolean("success", false);
                        String msg = res.optString("message", "");
                        String status = res.optString("status", "");
                        statusView.setText(msg);
                        statusView.setTextColor(success ? GREEN : RED);
                        if (success) {
                            btn.setText("INSTALLED".equals(status) ? "安装完成" : "等待系统安装确认…");
                            btn.setEnabled(false);
                            Toast.makeText(UpdateActivity.this, msg, Toast.LENGTH_LONG).show();
                        } else {
                            btn.setText("重试");
                            btn.setEnabled(true);
                            Toast.makeText(UpdateActivity.this, "失败: " + msg, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "update-download").start();
    }

    private static String statusLabel(String s) {
        if ("UP_TO_DATE".equals(s)) return "已是最新";
        if ("UPDATE_AVAILABLE".equals(s)) return "可更新";
        if ("NOT_INSTALLED".equals(s)) return "未安装";
        if ("LOCAL_NEWER".equals(s)) return "本地版本较新";
        if ("NO_RELEASE".equals(s)) return "暂无发布";
        return s == null ? "?" : s;
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE_INSTALL) return;
        boolean ok = com.c11.cartool.SelfCheck.storagePermissionGranted(this)
                && com.c11.cartool.SelfCheck.probeStorage();
        JSONObject mo = pendingInstallMo;
        Button btn = pendingInstallBtn;
        pendingInstallMo = null;
        pendingInstallBtn = null;
        if (ok && mo != null && btn != null) {
            Toast.makeText(this, "存储权限已授予，继续安装…", Toast.LENGTH_SHORT).show();
            startDownloadInstall(mo, btn);
        } else {
            Toast.makeText(this, "未授予存储权限：将尝试系统安装器兜底（需要允许未知来源）；请到底座主页修复权限", Toast.LENGTH_LONG).show();
            if (mo != null && btn != null) startDownloadInstall(mo, btn);
        }
    }

    private static int statusColor(String s) {
        if ("UP_TO_DATE".equals(s)) return GREEN;
        if ("UPDATE_AVAILABLE".equals(s)) return AMBER;
        if ("NOT_INSTALLED".equals(s)) return BLUE;
        if ("LOCAL_NEWER".equals(s)) return AMBER;
        return DIM;
    }

    private static String shortText(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= 70 ? s : s.substring(0, 70) + "…";
    }

    private Button mkBtn(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(color);
        b.setTextSize(15);
        return b;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
