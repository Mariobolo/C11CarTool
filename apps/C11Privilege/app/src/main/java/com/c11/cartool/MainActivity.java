package com.c11.cartool;

import android.app.Activity;
import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * C11Privilege 授权底座 —— 入口 Activity + 能力清单（2026-12-21 重写）
 *
 * <p>旧的 v0.5.0 手写说明已下线/过期（仍把已下线的 /api/someip 等列为可用）。
 * 现在页面由共享能力清单 {@code shared/capabilities/c11_capabilities.json} 动态渲染：
 * 同一份 JSON 既是本页的唯一数据源，也是 docs/reference/SIGNALS_AND_CAR_CONTROL_USAGE.md
 * 引用的接口清单，避免前端、文档与实现各说各话。</p>
 *
 * <p>本应用是独立权限底座，不与 C11CarTool 混进程。</p>
 */
public final class MainActivity extends Activity {

    private static final String MANIFEST_ASSET = "c11_capabilities.json";

    private static final int BG = Color.rgb(12, 18, 34);
    private static final int FG = Color.rgb(228, 228, 231);
    private static final int DIM = Color.rgb(139, 143, 163);
    private static final int FAINT = Color.rgb(90, 94, 110);
    private static final int BLUE = Color.rgb(59, 130, 246);
    private static final int GREEN = Color.rgb(34, 197, 94);
    private static final int AMBER = Color.rgb(234, 179, 8);

    private TextView statusView;
    private TextView tokenView;
    private LinearLayout checkBox;
    private TextView checkSummary;
    private TextView checkDiag;
    private static final int REQ_STORAGE = 7001;
    private boolean repairing = false;
    private final android.os.Handler healHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean resumed = false;
    private volatile boolean checkInFlight = false;
    private volatile String healStage = "";
    private boolean autoHealStarted = false;
    private boolean autoStorageRequested = false;
    private boolean autoPrivilegedDone = false;
    private static final Runnable NOOP = new Runnable() { @Override public void run() { } };
    private final Runnable healPoller = new Runnable() {
        @Override public void run() {
            if (!resumed || checkBox == null) return;
            refreshSelfCheck();
            autoHealTick();
            healHandler.postDelayed(this, 1200L);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 48, 40, 48);
        scroll.addView(root);

        // ── 标题 ──
        title(root, "C11 Privilege", 32, FG, true);
        sub(root, "权限底座 · v" + AppInfo.runtimeVersion(this) + "（实验版）· 端口 8092", 14, DIM);
        root.addView(buildSelfCheckCard());

        // ── 状态 ──
        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setTextColor(GREEN);
        statusView.setPadding(0, 24, 0, 8);
        statusView.setText("● 服务已启动中…");
        root.addView(statusView);

        // ── 更新中心入口 ──
        android.widget.Button updateBtn = new android.widget.Button(this);
        updateBtn.setText("更新中心 · 检查 GitHub / Gitee 发布");
        updateBtn.setAllCaps(false);
        updateBtn.setTextColor(BLUE);
        updateBtn.setTextSize(15);
        updateBtn.setPadding(0, 18, 0, 18);
        updateBtn.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                try {
                    startActivity(new Intent(MainActivity.this, com.c11.cartool.update.UpdateActivity.class));
                } catch (Throwable t) {
                    android.widget.Toast.makeText(MainActivity.this, "无法打开更新中心: " + t,
                            android.widget.Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(updateBtn);

        // ── ★ 鉴权 token ──
        section(root, "鉴权 token");
        tokenView = new TextView(this);
        tokenView.setTextSize(13);
        tokenView.setTextColor(BLUE);
        tokenView.setTypeface(android.graphics.Typeface.MONOSPACE);
        tokenView.setPadding(0, 10, 0, 6);
        tokenView.setText("读取中…");
        root.addView(tokenView);

        // ── 共享能力清单动态渲染 ──
        try {
            JSONObject manifest = new JSONObject(readAsset(MANIFEST_ASSET));
            renderManifest(root, manifest);
        } catch (Throwable t) {
            section(root, "能力清单加载失败");
            note(root, "未能读取 assets/" + MANIFEST_ASSET + ": " + t);
            note(root, "请核对 shared/capabilities/c11_capabilities.json 是否已打包进 APK；协议详情见仓库 docs/reference/PROTOCOL.md。");
        }

        setContentView(scroll);

        // 启动服务
        try {
            startService(new Intent(this, PrivilegeService.class));
        } catch (Throwable t) {
            statusView.setTextColor(0xFFEF4444);
            statusView.setText("✗ 服务启动失败: " + t);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        try { Sh.setContext(getApplicationContext()); } catch (Throwable ignored) { }
        refreshSelfCheck();
        healHandler.removeCallbacks(healPoller);
        healHandler.postDelayed(healPoller, 600L);
        autoHealOnce();
        if (statusView != null) {
            /*
             * ★ 查服务状态只用 Sh.runDirect（本地 shell，毫秒级），绝不能用 Sh.run()：
             *   Sh.run() 优先走 pump（20~30 秒），会阻塞/ANR 把底座进程拖死。放在后台线程。
             */
            Sh.setContext(getApplicationContext());
            final android.widget.TextView sv = statusView;
            new Thread(new Runnable() {
                @Override public void run() {
                    String s = "?";
                    try {
                        Sh.Result r = Sh.runDirect("getprop init.svc.leap_logcat", 3000);
                        if (r != null && r.out != null && !r.out.trim().isEmpty()) {
                            s = r.out.trim();
                        }
                    } catch (Throwable ignored) { }
                    final String svcStr = s;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            sv.setText("● 运行中  pid=" + android.os.Process.myPid()
                                    + "   端口=8092"
                                    + "   leap_logcat=" + svcStr);
                        }
                    });
                }
            }, "ui-status").start();
            statusView.setText("● 运行中  pid=" + android.os.Process.myPid()
                    + "   端口=8092");
        }
        if (tokenView != null) {
            try {
                String tk = AuthToken.current();
                if (tk == null) {
                    tokenView.setText("token 未生成（服务可能未启动）");
                } else {
                    tokenView.setText("t=" + tk);
                }
            } catch (Throwable t) {
                tokenView.setText("token 读取失败: " + t);
            }
        }
    }

    @Override protected void onPause() {
        resumed = false;
        healHandler.removeCallbacks(healPoller);
        super.onPause();
    }

    @Override protected void onDestroy() {
        healHandler.removeCallbacks(healPoller);
        super.onDestroy();
    }

    // ══════════════════════════════════════════════════════════════
    // 权限与安装自检（主页逐步指示灯 + 修复）
    // ══════════════════════════════════════════════════════════════

    private GradientDrawable selfRound(int fill, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (stroke != 0) d.setStroke(1, stroke);
        return d;
    }

    private Button selfBtn(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(color);
        b.setBackground(selfRound(0xFF1E293B, 8, 0xFF334155));
        b.setPadding(18, 4, 18, 4);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = 10;
        lp.bottomMargin = 4;
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout buildSelfCheckCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(18, 16, 18, 12);
        card.setBackground(selfRound(0xFF161E31, 14, 0xFF2A3650));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = 20;
        card.setLayoutParams(clp);

        TextView t = new TextView(this);
        t.setText("权限与安装自检 · 逐步指示灯");
        t.setTextColor(FG);
        t.setTextSize(20);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(t);
        TextView s = new TextView(this);
        s.setText("● 绿=正常   ● 黄=降级可用/建议修复   ● 红=阻塞（如新装未授予存储）  · 修完点更新/安装前先看这里");
        s.setTextColor(DIM);
        s.setTextSize(12);
        s.setPadding(0, 6, 0, 10);
        card.addView(s);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button recheck = selfBtn("重新自检", BLUE);
        recheck.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshSelfCheck(); }
        });
        Button repairAll = selfBtn("一键修复", GREEN);
        repairAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onRepairAll(); }
        });
        btns.addView(recheck);
        btns.addView(repairAll);
        Button copyDiag = selfBtn("复制诊断", BLUE);
        copyDiag.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyBootstrapDiagnostics(); }
        });
        btns.addView(copyDiag);
        card.addView(btns);

        checkSummary = new TextView(this);
        checkSummary.setTextColor(DIM);
        checkSummary.setTextSize(12);
        checkSummary.setPadding(0, 4, 0, 8);
        checkSummary.setText("自检中…");
        card.addView(checkSummary);

        checkDiag = new TextView(this);
        checkDiag.setTextColor(0xFF94A3B8);
        checkDiag.setTextSize(10);
        checkDiag.setTypeface(android.graphics.Typeface.MONOSPACE);
        checkDiag.setPadding(0, 0, 0, 8);
        checkDiag.setText("预热诊断：等待自检/尝试绑定…（失败时点上方【复制诊断】发给开发者）");
        card.addView(checkDiag);

        checkBox = new LinearLayout(this);
        checkBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(checkBox);
        return card;
    }

    private void refreshSelfCheck() {
        if (checkBox == null || checkInFlight) return;
        checkInFlight = true;
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                final JSONObject res = SelfCheck.checkAll(app);
                runOnUiThread(new Runnable() {
                    @Override public void run() { checkInFlight = false; renderSelfCheck(res); }
                });
            }
        }, "selfcheck").start();
    }

    private int selfStateColor(String state) {
        if (SelfCheck.STATE_OK.equals(state)) return 0xFF34D399;
        if (SelfCheck.STATE_BAD.equals(state)) return 0xFFF87171;
        return 0xFFFBBF24;
    }

    private void renderSelfCheck(JSONObject res) {
        if (checkBox == null || res == null) return;
        try {
            checkBox.removeAllViews();
            JSONArray arr = res.optJSONArray("checks");
            if (arr == null) {
                checkSummary.setText("自检失败：" + res.optString("error", "unknown"));
                return;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                final String state = it.optString("state", SelfCheck.STATE_WARN);
                final String action = it.optString("fixAction", "");
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, 7, 0, 7);

                TextView led = new TextView(this);
                led.setText("●");
                led.setTextSize(22);
                led.setTextColor(selfStateColor(state));
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(34,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                row.addView(led, llp);

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView label = new TextView(this);
                label.setText(it.optString("label", it.optString("id", "?")));
                label.setTextColor(FG);
                label.setTextSize(14);
                label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                col.addView(label);
                TextView detail = new TextView(this);
                detail.setText(it.optString("detail", ""));
                detail.setTextColor(DIM);
                detail.setTextSize(12);
                detail.setPadding(0, 2, 0, 0);
                col.addView(detail);
                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (it.optBoolean("fixable", false) && !SelfCheck.STATE_OK.equals(state)) {
                    Button fix = selfBtn("修复", 0xFFFBBF24);
                    fix.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { onFixItem(action); }
                    });
                    LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    flp.leftMargin = 8;
                    row.addView(fix, flp);
                }
                checkBox.addView(row);
            }
            boolean ready = res.optBoolean("installReady", false);
            if (repairing) {
                checkSummary.setTextColor(0xFFFBBF24);
                checkSummary.setText("修复中… " + (healStage == null ? "" : healStage));
            } else if (C11dBootstrap.isRunning() && !SelfCheck.c11dAvailable()) {
                JSONObject bs = res.optJSONObject("bootstrap");
                checkSummary.setTextColor(0xFFFBBF24);
                checkSummary.setText("自动预热中… " + (bs == null ? "" : bs.optString("message", ""))
                        + " · " + (bs == null ? 0 : bs.optLong("elapsedMs", 0) / 1000) + "s（完成自动变绿）");
            } else {
                checkSummary.setTextColor(ready ? 0xFF34D399 : 0xFFFBBF24);
                checkSummary.setText((ready ? "安装就绪 ✓  " : "建议先修复 ⚠  ") + res.optString("summary", ""));
            }
            if (checkDiag != null) {
                JSONObject bs = res.optJSONObject("bootstrap");
                String last = C11dBootstrap.lastAttemptSummary();
                String ph = bs == null ? "" : bs.optString("phase", "");
                if (!last.isEmpty()) checkDiag.setText("预热诊断（" + ph + "）：" + last);
                else if (bs != null && !"idle".equals(ph)) checkDiag.setText("预热诊断（" + ph + "）：" + bs.optString("message", ""));
            }
        } catch (Throwable t) {
            checkSummary.setText("渲染自检失败：" + t);
        }
    }

    private void copyBootstrapDiagnostics() {
        try {
            final String text = C11dBootstrap.diagnosticText(getApplicationContext());
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("C11Privilege bootstrap diag", text));
            android.widget.Toast.makeText(this, "诊断信息已复制（含最近 6 轮详情、pump 输出、探活结果）；请粘贴到反馈群/发给开发者", android.widget.Toast.LENGTH_LONG).show();
            if (checkDiag != null) checkDiag.setText("已复制诊断信息（" + text.length() + " 字符）：\n" + C11dBootstrap.lastAttemptSummary());
        } catch (Throwable t) {
            android.widget.Toast.makeText(this, "复制诊断失败：" + t, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void setHealStage(final String stage) {
        healStage = stage == null ? "" : stage;
        runOnUiThread(new Runnable() { @Override public void run() {
            if (checkSummary != null) {
                checkSummary.setTextColor(0xFFFBBF24);
                checkSummary.setText("修复中… " + healStage);
            }
        }});
    }

    /** 启动自动自检修复：首次存储弹窗必须用户点允许；授权后自动预热 c11d → 自动补齐权限，无需再点。 */
    private void autoHealOnce() {
        if (autoHealStarted) return;
        if (!SelfCheck.storagePermissionGranted(this) || !SelfCheck.probeStorage()) {
            if (!autoStorageRequested) {
                autoStorageRequested = true;
                requestStorageAndContinue("首次自检：需要允许存储权限，授权后自动启动 c11d 并补齐权限");
            }
            return;
        }
        autoHealStarted = true;
        if (!SelfCheck.c11dAvailable() && !C11dBootstrap.isRunning()
                && !"failed".equals(C11dBootstrap.statusJson().optString("phase", ""))) {
            healStage = "自动预热常驻 c11d…";
            C11dBootstrap.requestAsync(getApplicationContext());
        }
    }

    /** 轮询自动衔接：c11d 预热完成后自动执行一次特权修复（授权/目录），失败不刷循环。 */
    private void autoHealTick() {
        if (!resumed || !autoHealStarted || autoPrivilegedDone || repairing) return;
        if (SelfCheck.c11dAvailable()) {
            autoPrivilegedDone = true;
            runPrivilegedRepair(false);
        }
    }

    private void onFixItem(String action) {
        if ("storage".equals(action)) {
            if (SelfCheck.storagePermissionGranted(this) && SelfCheck.probeStorage()) {
                runPrivilegedRepair(false);
            } else {
                autoHealStarted = true;
                requestStorageAndContinue("修复存储权限：请在系统弹窗点允许，授权后自动继续");
            }
        } else if ("notification".equals(action) || "install_notify".equals(action)) {
            SelfCheck.openAppNotificationSettings(this);
        } else if ("unknown".equals(action)) {
            runPrivilegedRepair(true);
        } else if ("c11d".equals(action) || "privileged".equals(action)) {
            // [2026-12-23 修复] SelfCheck 特权项 fixAction 是 "c11d"；旧代码只匹配 "privileged" 导致按钮不生效。
            runPrivilegedRepair(false);
        } else if ("secure".equals(action)) {
            runPrivilegedRepair(false);
        }
    }

    private void onRepairAll() {
        if (!SelfCheck.storagePermissionGranted(this) || !SelfCheck.probeStorage()) {
            autoHealStarted = true;
            requestStorageAndContinue("一键修复：请先允许存储权限，授权后自动继续预热/修复");
            return;
        }
        runPrivilegedRepair(true);
    }

    private void requestStorageAndContinue(String reason) {
        android.widget.Toast.makeText(this, reason == null ? "需要存储权限才能写 /sdcard/.c；请在系统弹窗点允许" : reason,
                android.widget.Toast.LENGTH_LONG).show();
        requestPermissions(new String[]{
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
        }, REQ_STORAGE);
    }

    /**
     * 统一修复编排（按钮/自动共用）：若 c11d 未就绪先等待自动预热（每 0.8s 更新进度、显示阶段/次数/秒数），
     * 就绪后再执行特权授权/目录修复；预热未完成不会提前调用 repairPrivileged 误报失败。
     */
    private void runPrivilegedRepair(final boolean fallbackUnknownSettings) {
        if (repairing) return;
        repairing = true;
        autoHealStarted = true;
        healStage = "准备修复…";
        setHealStage(healStage);
        final Context app = getApplicationContext();
        android.widget.Toast.makeText(this, "开始自动修复：先确保 c11d 预热就绪（可能需 15–60s）", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                JSONObject r = null;
                boolean ok = false;
                String err = "";
                boolean needUnknownSettings = false;
                try {
                    int rounds = 0;
                    while (!SelfCheck.c11dAvailable() && rounds < 2) {
                        rounds++;
                        if (!C11dBootstrap.isRunning()) {
                            JSONObject bs0 = C11dBootstrap.statusJson();
                            if (!"failed".equals(bs0.optString("phase", ""))
                                    && !"storage_needed".equals(bs0.optString("phase", ""))) {
                                C11dBootstrap.requestAsync(app);
                            } else if (rounds > 1) {
                                break;
                            } else if ("failed".equals(bs0.optString("phase", ""))) {
                                // 用户主动点击修复：允许再触发一轮预热
                                C11dBootstrap.requestAsync(app);
                            }
                        }
                        long t0 = System.currentTimeMillis();
                        while (System.currentTimeMillis() - t0 < 75000L) {
                            if (SelfCheck.c11dAvailable()) break;
                            JSONObject bs = C11dBootstrap.statusJson();
                            boolean running = bs.optBoolean("running", false);
                            String phase = bs.optString("phase", "");
                            long el = bs.optLong("elapsedMs", 0L) / 1000L;
                            String stage;
                            if (running) {
                                stage = "预热 c11d 第 " + bs.optInt("attempt", 0) + "/" + bs.optInt("maxAttempts", 12)
                                        + " 次 · " + bs.optString("message", "进行中") + " · 已用 " + el + "s";
                            } else {
                                stage = "等待 c11d 预热状态 · " + bs.optString("message", phase) + " · " + el + "s";
                            }
                            setHealStage(stage);
                            if (!running && !"queued".equals(phase)) {
                                if ("storage_needed".equals(phase)) err = "存储权限未授予";
                                else if ("failed".equals(phase)) err = bs.optString("lastError", bs.optString("message", "预热失败"));
                                break;
                            }
                            try { Thread.sleep(800L); } catch (InterruptedException ignored) { }
                        }
                        if (SelfCheck.c11dAvailable()) break;
                        JSONObject bsEnd = C11dBootstrap.statusJson();
                        if ("storage_needed".equals(bsEnd.optString("phase", ""))) {
                            err = "存储权限未授予";
                            break;
                        }
                        if (rounds == 1) {
                            setHealStage("c11d 首次预热未完成，自动再试一次…");
                            try { Thread.sleep(1200L); } catch (InterruptedException ignored) { }
                            C11dBootstrap.requestAsync(app);
                        }
                    }
                    if (SelfCheck.c11dAvailable()) {
                        setHealStage("c11d 已就绪；正在自动授予存储/未知来源/车控写权限并修正目录…");
                        r = SelfCheck.repairPrivileged(app);
                        ok = r != null && r.optBoolean("success", false);
                        if (!ok && r != null) err = r.optString("error", "特权修复失败");
                        needUnknownSettings = fallbackUnknownSettings && !SelfCheck.unknownSourcesAllowed(app);
                    } else {
                        if (err == null || err.isEmpty()) err = C11dBootstrap.statusJson().optString("lastError", "c11d 预热未完成");
                    }
                } catch (Throwable t) {
                    err = String.valueOf(t);
                }
                final JSONObject fr = r;
                final boolean fok = ok;
                final String ferr = err;
                final boolean fUnknown = needUnknownSettings;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        repairing = false;
                        autoPrivilegedDone = true;
                        healStage = "";
                        android.widget.Toast.makeText(MainActivity.this,
                                fok ? "自动修复完成：存储=" + (fr != null && fr.optBoolean("storageOk", false) ? "OK" : "检查")
                                        + " 未知来源=" + (fr != null && fr.optBoolean("unknownSourcesOk", false) ? "OK" : "未允许")
                                        + (fr != null && fr.optBoolean("secureSettingsOk", false) ? " 车控写=OK" : "")
                                        : "修复未完成：" + ferr + "（可再点修复重试；当前仍可用 pump/系统安装器）",
                                android.widget.Toast.LENGTH_LONG).show();
                        if (fUnknown && !SelfCheck.unknownSourcesAllowed(MainActivity.this)) {
                            SelfCheck.openUnknownSourcesSettings(MainActivity.this);
                        }
                        refreshSelfCheck();
                    }
                });
            }
        }, "selfrepair").start();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        boolean ok = SelfCheck.storagePermissionGranted(this) && SelfCheck.probeStorage();
        android.widget.Toast.makeText(this,
                ok ? "存储权限已授予，继续自检修复…" : "存储权限未授予：更新/安装将失败或回退到内部缓存+系统安装器；请再次点修复并允许",
                android.widget.Toast.LENGTH_LONG).show();
        refreshSelfCheck();
        if (ok) {
            autoHealStarted = true;
            runPrivilegedRepair(false);
        } else {
            autoHealStarted = true;
            autoPrivilegedDone = true;
        }
    }

    /** 从共享能力清单 JSON 渲染整页内容（只读展示，不发起任何网络请求）。 */
    private void renderManifest(LinearLayout root, JSONObject m) throws Exception {
        String updated = m.optString("updated", "");
        sub(root, "能力清单 · " + m.optString("title", "") + " · updated " + updated, 13, DIM);

        JSONObject svc = m.optJSONObject("service");
        if (svc != null) {
            section(root, "服务与鉴权");
            code(root, svc.optString("baseUrl", ""));
            note(root, svc.optString("authNote", ""));
        }

        JSONArray qs = m.optJSONArray("quickStart");
        if (qs != null && qs.length() > 0) {
            section(root, "快速开始");
            for (int i = 0; i < qs.length(); i++) {
                note(root, qs.optString(i, ""));
            }
        }

        JSONArray groups = m.optJSONArray("groups");
        if (groups != null) {
            for (int gi = 0; gi < groups.length(); gi++) {
                JSONObject g = groups.optJSONObject(gi);
                if (g == null) continue;
                section(root, g.optString("title", ""));
                JSONArray items = g.optJSONArray("items");
                if (items == null) continue;
                for (int ii = 0; ii < items.length(); ii++) {
                    JSONObject it = items.optJSONObject(ii);
                    if (it == null) continue;
                    String access = it.optString("access", "");
                    String head = it.optString("path", "") + "  ·  " + it.optString("name", "");
                    api(root, head, "[" + access + "]  " + it.optString("desc", ""), colorFor(access));
                    JSONArray ex = it.optJSONArray("examples");
                    if (ex != null) {
                        for (int ei = 0; ei < ex.length(); ei++) {
                            code(root, ex.optString(ei, ""));
                        }
                    }
                }
            }
        }

        JSONArray channels = m.optJSONArray("channels");
        if (channels != null) {
            section(root, "通道说明");
            for (int i = 0; i < channels.length(); i++) {
                JSONObject ch = channels.optJSONObject(i);
                if (ch != null) table(root, ch.optString("name", ""), ch.optString("desc", ""));
            }
        }

        JSONArray disabled = m.optJSONArray("disabled");
        if (disabled != null && disabled.length() > 0) {
            section(root, "已下线 / 不可用（不要调用）");
            for (int i = 0; i < disabled.length(); i++) {
                JSONObject d = disabled.optJSONObject(i);
                if (d != null) note(root, "✗ " + d.optString("path", "") + " — " + d.optString("desc", ""));
            }
        }

        JSONArray redlines = m.optJSONArray("redlines");
        if (redlines != null && redlines.length() > 0) {
            section(root, "安全红线与边界");
            for (int i = 0; i < redlines.length(); i++) {
                note(root, "★ " + redlines.optString(i, ""));
            }
        }

        JSONArray docs = m.optJSONArray("docs");
        if (docs != null && docs.length() > 0) {
            section(root, "相关文档（仓库 docs/ 与 shared/）");
            for (int i = 0; i < docs.length(); i++) {
                code(root, docs.optString(i, ""));
            }
        }
    }

    private int colorFor(String access) {
        if (access.contains("实验")) return AMBER;
        if (access.startsWith("开放只读") || access.startsWith("只读开放")) return GREEN;
        if (access.contains("不可用") || access.contains("已下线")) return AMBER;
        return BLUE;
    }

    private String readAsset(String name) throws Exception {
        InputStream in = getAssets().open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    // ── UI 辅助 ──

    private void title(LinearLayout p, String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        p.addView(t);
    }

    private void sub(LinearLayout p, String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, 6, 0, 0);
        p.addView(t);
    }

    private void section(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(19);
        t.setTextColor(FG);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, 36, 0, 10);
        p.addView(t);
    }

    private void api(LinearLayout p, String name, String desc, int color) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(15);
        t.setTextColor(color);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setPadding(0, 16, 0, 2);
        p.addView(t);
        TextView d = new TextView(this);
        d.setText("    " + desc);
        d.setTextSize(13);
        d.setTextColor(DIM);
        p.addView(d);
    }

    private void code(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText("    " + s);
        t.setTextSize(12);
        t.setTextColor(FAINT);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setPadding(0, 3, 0, 3);
        p.addView(t);
    }

    private void note(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText("· " + s);
        t.setTextSize(13);
        t.setTextColor(DIM);
        t.setPadding(0, 4, 0, 4);
        p.addView(t);
    }

    private void table(LinearLayout p, String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 5, 0, 5);
        TextView kt = new TextView(this);
        kt.setText(k);
        kt.setTextSize(13);
        kt.setTextColor(BLUE);
        kt.setTypeface(android.graphics.Typeface.MONOSPACE);
        kt.setWidth(260);
        row.addView(kt);
        TextView vt = new TextView(this);
        vt.setText(v);
        vt.setTextSize(13);
        vt.setTextColor(DIM);
        row.addView(vt);
        p.addView(row);
    }
}
