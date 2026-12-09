package com.c11.cartool.assist;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.c11.cartool.Logger;

/**
 * 权限自检页（[v0.3.31]）。
 *
 * <p>打开即自动静默自检 + 静默授权，用户无需操作。
 * 仅当存在无法静默获取的项时，才显示对应的手动引导按钮（最小打扰）。</p>
 */
public class PermissionsActivity extends Activity {

    private static final String TAG = "PermUI";

    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout list;
    private TextView summary;
    private TextView hint;
    private Button retryBtn;
    private TextView boostDetail;
    /** [v0.3.41] B13: system_sdk_service 探测结果展示 */
    private TextView sdkDetail;

    private static final int BG        = 0xFF0E1116;
    private static final int CARD_BG   = 0xFF161B22;
    private static final int TEXT      = 0xFFE6EDF3;
    private static final int TEXT_DIM  = 0xFF8B949E;
    private static final int GREEN     = 0xFF3FB950;
    private static final int RED       = 0xFFF85149;
    private static final int YELLOW    = 0xFFD29922;
    private static final int BLUE      = 0xFF58A6FF;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        // 打开即静默自检 + 授权
        runCheckAsync(true);
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("权限自检");
        title.setTextColor(TEXT);
        title.setTextSize(24);
        title.setPadding(0, 0, 0, dp(6));
        root.addView(title);

        summary = new TextView(this);
        summary.setTextColor(TEXT_DIM);
        summary.setTextSize(14);
        summary.setPadding(0, 0, 0, dp(4));
        root.addView(summary);

        hint = new TextView(this);
        hint.setTextColor(TEXT_DIM);
        hint.setTextSize(12);
        hint.setPadding(0, 0, 0, dp(16));
        hint.setText("正在进行静默自检与授权…");
        root.addView(hint);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        retryBtn = new Button(this);
        retryBtn.setText("重新检测");
        retryBtn.setAllCaps(false);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        lp.topMargin = dp(20);
        retryBtn.setLayoutParams(lp);
        retryBtn.setOnClickListener(v -> runCheckAsync(true));
        root.addView(retryBtn);

        // [v0.3.33] 增强能力一键安装
        Button boostBtn = new Button(this);
        boostBtn.setText("⚡ 一键启用增强能力");
        boostBtn.setAllCaps(false);
        LinearLayout.LayoutParams blp =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        blp.topMargin = dp(10);
        boostBtn.setLayoutParams(blp);
        boostBtn.setOnClickListener(v -> doBoostInstall());
        root.addView(boostBtn);

        boostDetail = new TextView(this);
        boostDetail.setTextColor(TEXT_DIM);
        boostDetail.setTextSize(12);
        boostDetail.setPadding(0, dp(8), 0, 0);
        root.addView(boostDetail);

        // ── [v0.3.41] B13: system_sdk_service 探测面板 ──
        TextView sdkTitle = new TextView(this);
        sdkTitle.setText("系统 SDK 通道探测（system_sdk_service）");
        sdkTitle.setTextColor(BLUE);
        sdkTitle.setTextSize(15);
        sdkTitle.setPadding(0, dp(24), 0, dp(8));
        root.addView(sdkTitle);

        Button sdkProbe = new Button(this);
        sdkProbe.setText("🔍 探测 system_sdk_service");
        sdkProbe.setAllCaps(false);
        LinearLayout.LayoutParams slp =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        sdkProbe.setLayoutParams(slp);
        sdkProbe.setOnClickListener(v -> doSdkProbe());
        root.addView(sdkProbe);

        sdkDetail = new TextView(this);
        sdkDetail.setTextColor(TEXT_DIM);
        sdkDetail.setTextSize(12);
        sdkDetail.setPadding(0, dp(8), 0, 0);
        sdkDetail.setText("未探测。点击上方按钮检测该通道是否可用（零漏洞权限放大器）。\n"
                + "只读项：VIN / whitelist / 音频配置 / 车型\n"
                + "写入项：启停 leap_logcat（⚠ 必须用 getprop 复核实际效果）");
        root.addView(sdkDetail);

        sv.addView(root);
        setContentView(sv);
        refreshBoostDetail();
    }

    /** [v0.3.41] B13: 探测 system_sdk_service，展示可用性与只读数据 */
    private void doSdkProbe() {
        sdkDetail.setText("探测中…");
        new Thread(() -> {
            final StringBuilder sb = new StringBuilder();
            try {
                boolean avail = com.c11.cartool.vehicle.SystemSdkBridge.isAvailable();
                sb.append("服务可用: ").append(avail ? "✓ 是" : "✗ 否（服务未注册或 SELinux 拒绝 find）").append("\n");
                if (!avail) {
                    sb.append("\n可能原因：\n")
                      .append("  · 系统未启动到该服务\n")
                      .append("  · 当前域无 find 权限（shell 域无权限，App/untrusted_app 应有）\n");
                } else {
                    // 只读探测
                    com.c11.cartool.vehicle.SystemSdkBridge.Result vin =
                            com.c11.cartool.vehicle.SystemSdkBridge.getVinCode();
                    sb.append("VIN: ").append(vin.ok ? (vin.hasStr() ? vin.strVal : "(空)") : ("✗ " + vin.error)).append("\n");

                    com.c11.cartool.vehicle.SystemSdkBridge.Result model =
                            com.c11.cartool.vehicle.SystemSdkBridge.getCarModel();
                    sb.append("车型编号: ").append(model.ok ? String.valueOf(model.intVal) : ("✗ " + model.error)).append("\n");

                    com.c11.cartool.vehicle.SystemSdkBridge.Result ac =
                            com.c11.cartool.vehicle.SystemSdkBridge.getAudioConfig();
                    sb.append("音频配置: ").append(ac.ok ? String.valueOf(ac.intVal) : ("✗ " + ac.error)).append("\n");

                    com.c11.cartool.vehicle.SystemSdkBridge.Result logEn =
                            com.c11.cartool.vehicle.SystemSdkBridge.isLogEnable();
                    sb.append("logcat 开关(isLogEnable): ").append(logEn.ok ? String.valueOf(logEn.boolVal) : ("✗ " + logEn.error)).append("\n");

                    com.c11.cartool.vehicle.SystemSdkBridge.Result wl =
                            com.c11.cartool.vehicle.SystemSdkBridge.getVmosWhiteAppList();
                    sb.append("whitelist: ").append(wl.ok
                            ? (wl.hasStr() ? (wl.strVal.length() > 200 ? wl.strVal.substring(0, 200) + "…" : wl.strVal) : "(空)")
                            : ("✗ " + wl.error)).append("\n");

                    sb.append("\n⚠ 写入类方法未在此自动调用（会启停 uid0 进程）。\n")
                      .append("如需验证，用 DF 触发流程里的 code 6→5。");
                }
            } catch (Throwable t) {
                sb.append("探测异常: ").append(t);
            }
            final String out = sb.toString();
            main.post(() -> sdkDetail.setText(out));
            Logger.info(TAG, "system_sdk 探测:\n" + out);
        }, "sdk-probe").start();
    }

    /** 异步执行：自检 → 静默授权 → 再自检 → 刷新 UI */
    private void runCheckAsync(final boolean autoGrant) {
        retryBtn.setEnabled(false);
        hint.setText(autoGrant ? "正在静默授权…" : "正在检测…");
        render(null);

        new Thread(() -> {
            final int granted;
            if (autoGrant) {
                granted = PermissionCenter.autoGrant(getApplicationContext());
            } else {
                granted = 0;
            }
            final PermissionCenter.Report rep = PermissionCenter.check(getApplicationContext());
            rep.autoGranted = granted;
            main.post(() -> {
                render(rep);
                retryBtn.setEnabled(true);
            });
        }, "perm-check").start();
    }

    /** 渲染报告 */
    private void render(PermissionCenter.Report rep) {
        list.removeAllViews();
        if (rep == null) {
            summary.setText("检测中…");
            hint.setText("");
            return;
        }

        summary.setText(rep.summary());
        summary.setTextColor(rep.allRequiredOk ? GREEN : YELLOW);

        if (rep.autoGranted > 0) {
            hint.setText("已静默授予 " + rep.autoGranted + " 项，无需手动操作");
        } else if (rep.allRequiredOk) {
            hint.setText("全部必需权限已就绪");
        } else {
            hint.setText("部分权限需手动开启，点下方按钮前往");
        }

        for (PermissionCenter.Item it : rep.items) {
            list.addView(buildRow(it));
        }
    }

    /** 单个权限行 */
    private View buildRow(PermissionCenter.Item it) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(CARD_BG);
        int p = dp(14);
        row.setPadding(p, p, p, p);
        LinearLayout.LayoutParams rlp =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(8);
        row.setLayoutParams(rlp);

        // 左：文字区
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(tlp);

        TextView name = new TextView(this);
        name.setText(it.title);
        name.setTextColor(TEXT);
        name.setTextSize(16);
        texts.addView(name);

        TextView desc = new TextView(this);
        desc.setText(it.desc);
        desc.setTextColor(TEXT_DIM);
        desc.setTextSize(12);
        desc.setPadding(0, dp(2), 0, 0);
        texts.addView(desc);

        row.addView(texts);

        // 中：状态
        TextView st = new TextView(this);
        st.setText(it.statusText());
        st.setTextSize(13);
        st.setTextColor(it.granted ? GREEN : (it.required ? RED : YELLOW));
        st.setPadding(dp(8), 0, dp(8), 0);
        row.addView(st);

        // 右：手动引导按钮（仅缺失且无法静默时显示）
        if (!it.granted) {
            String label = null;
            View.OnClickListener act = null;
            if ("悬浮窗".equals(it.title)) {
                label = "开启";
                act = v -> PermissionCenter.openOverlaySettings(this);
            } else if ("无障碍服务".equals(it.title)) {
                label = "开启";
                act = v -> PermissionCenter.openAccessibilitySettings(this);
            } else if ("ADB 连接".equals(it.title)) {
                label = "去连接";
                act = v -> {
                    // 打开辅助页，用户在那里开启 ADB（含无障碍自动点击）
                    finish();
                };
            }
            if (label != null) {
                Button b = new Button(this);
                b.setText(label);
                b.setAllCaps(false);
                b.setTextSize(12);
                b.setOnClickListener(act);
                row.addView(b);
            }
        }
        return row;
    }

    /** 刷新增强能力状态摘要 */
    private void refreshBoostDetail() {
        try {
            EnhanceInstaller.Env env = EnhanceInstaller.check(getApplicationContext());
            boostDetail.setText("增强能力: " + (env.installed ? env.installedVersion : "未安装")
                    + "\n" + env.recommend);
        } catch (Throwable t) {
            boostDetail.setText("增强能力: 检测失败");
        }
    }

    /** 一键安装增强能力 */
    private void doBoostInstall() {
        hint.setText("正在准备增强能力…");
        EnhanceInstaller.install(this, new EnhanceInstaller.Callback() {
            public void onProgress(String msg) {
                hint.setText(msg);
            }
            public void onDone(boolean ok, String detail) {
                hint.setText(detail);
                refreshBoostDetail();
                runCheckAsync(false);
            }
        });
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
