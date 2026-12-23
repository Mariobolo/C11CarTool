package com.c11.cartool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.c11.base.BaseClient;
import com.c11.linkclient.ActiveLinkClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * C11CarTool 0.7.0-rc.1 · 可视化操作台（2026-12-23 用户要求重做）。
 *
 * <p>设计原则：界面只有【数值 / 图像 / 按钮】——没有任何输入框或参数表单；所有功能做成
 * 预设按钮（写/运维操作弹确认），结果在底部“最近操作结果”里以格式化数值/JSON 显示。
 * 数据来自底座 C11Privilege HTTP API / ActiveLink（不直连 c11d/无 root/ADB/本地车控代码）。</p>
 */
public final class MainActivity extends Activity {
    private static final String VERSION = "0.7.0-rc.1";
    private static final String PHONE_ASSISTANT_URL =
            "https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.8/car-adb-assistant.apk";
    private static final int MAX_EVENT_CHARS = 12000;
    private static final String[] PAGE_TITLES = {"总览", "车辆状态", "车控", "通用通道", "ActiveLink", "录像", "系统", "安装 / 更新"};
    private static final String[] PAGE_SUBS = {
            "实时仪表图 + 关键数值 + 一键快捷入口（按钮驱动，无输入）",
            "只读数值：状态/Settings/车辆信息/目录/方向盘/录像/ACL/ActiveLink",
            "全部固定车控与通用写动作预设按钮（驻车确认）",
            "SOME/IP 发布/采样/daemon、leap-bridge、/api/exec 预设按钮",
            "ActiveLink 实时事件监视：语义 / raw 透传一键切换",
            "录像用量/清理/目录/水位与动态片段按钮",
            "授权、ADB-TN、BootAdb、logserver、Fuse/DF、ACL 管理按钮",
            "更新检查、H5 调试台、手机助手下载、安装自检与状态按钮"
    };

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean alive = true;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private LinearLayout pageBox;
    private ScrollView pageScroll;
    private TextView topOnline, topPid, topToken;
    private TextView resultMeta, resultBody;
    private final Button[] navButtons = new Button[PAGE_TITLES.length];
    private int currentPage = -1;

    // 总览仪表
    private DriveView dashView;
    private TextView dashInfo;
    private volatile boolean dashOnline = false, dashC11d = false, dashPump = false;
    private volatile float dashSpeed = 0f;
    private volatile int dashRawGear = -1;
    private volatile String dashTurn = "unknown";
    private volatile double dashVoltage = 0, dashSteering = 0, dashCurrent = 0, dashPower = 0, dashSoc = 0;
    private volatile boolean dashLockedKnown = false, dashLocked = false;
    private volatile boolean dashCurrentKnown = false, dashPowerKnown = false, dashSocKnown = false;

    // ActiveLink
    private volatile ActiveLinkClient link;
    private volatile String linkModeText = "未启动";
    private TextView eventsView, linkStatusView;
    private final Object eventLock = new Object();
    private final StringBuilder eventBuf = new StringBuilder();
    private final ActiveLinkClient.MessageHandler linkHandler = new ActiveLinkClient.MessageHandler() {
        @Override public void onMessage(String msg) {
            handleLinkMessage(msg);
            appendEvent(msg);
        }
    };

    // 录像动态片段按钮容器
    private LinearLayout recordClipsBox;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildShell());
        refreshInfo();
        selectPage(0);
    }

    @Override protected void onDestroy() {
        alive = false;
        ActiveLinkClient l = link;
        link = null;
        if (l != null) { try { l.stop(); } catch (Throwable ignored) { } }
        bg.shutdownNow();
        super.onDestroy();
    }

    // ══════════════════════════════════════════════════════════════
    // 外壳：顶栏 + 左侧导航 + 内容 + 最近操作结果（纯显示）
    // ══════════════════════════════════════════════════════════════

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        root.addView(buildTopBar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(buildRail(), new LinearLayout.LayoutParams(dp(184), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setBackgroundColor(UiKit.BG);
        pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        pageBox.setPadding(dp(16), dp(12), dp(16), dp(14));
        pageScroll.addView(pageBox);
        right.addView(pageScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        right.addView(buildResultPanel(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
        body.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiKit.BG2);
        bar.setPadding(dp(14), 0, dp(12), 0);

        bar.addView(UiKit.tv(this, "C11 CarTool", 20, UiKit.FG, true, false));
        TextView ver = UiKit.badge(this, "v" + VERSION + " · 可视化操作台", UiKit.BLUE);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(10); vlp.rightMargin = dp(12);
        bar.addView(ver, vlp);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        topOnline = UiKit.badge(this, "● 检测中…", UiKit.AMBER);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.rightMargin = dp(8);
        bar.addView(topOnline, olp);
        topPid = UiKit.tv(this, "pid —", 11, UiKit.MUTED, false, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.rightMargin = dp(8);
        bar.addView(topPid, plp);
        topToken = UiKit.tv(this, "token —", 11, UiKit.MUTED, false, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = dp(8);
        bar.addView(topToken, tlp);

        Button copyTok = UiKit.ghostBtn(this, "复制 token", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(BaseClient.currentToken(), "token 已复制"); }
        });
        Button refresh = UiKit.btn(this, "刷新", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { refreshInfo(); refreshDashboard(); }
        });
        bar.addView(compactBtn(copyTok));
        bar.addView(compactBtn(refresh));
        return bar;
    }

    private Button compactBtn(Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        lp.rightMargin = dp(6); lp.bottomMargin = 0; lp.topMargin = 0;
        b.setLayoutParams(lp);
        b.setTextSize(11);
        b.setPadding(dp(10), 0, dp(10), 0);
        return b;
    }

    private View buildRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(UiKit.BG2);
        rail.setPadding(dp(10), dp(12), dp(10), dp(10));
        TextView h = UiKit.tv(this, "可视化导航", 10, UiKit.DIM, true, false);
        h.setPadding(dp(6), 0, 0, dp(8));
        rail.addView(h);
        for (int i = 0; i < PAGE_TITLES.length; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(PAGE_TITLES[i]);
            b.setTextSize(13);
            b.setAllCaps(false);
            b.setGravity(Gravity.CENTER_VERTICAL);
            b.setPadding(dp(12), 0, dp(8), 0);
            b.setTextColor(UiKit.MUTED);
            b.setBackground(UiKit.rounded(Color.TRANSPARENT, dp(8), 0, 0));
            b.setStateListAnimator(null);
            b.setMinHeight(0); b.setMinimumHeight(0);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectPage(idx); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            lp.bottomMargin = dp(3);
            rail.addView(b, lp);
            navButtons[i] = b;
        }
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        TextView foot = UiKit.tv(this, "纯按钮 · 数值 · 图像\n无输入框/无参数表单\n\n只调用底座 HTTP / ActiveLink\n非 root/DF/ADB/本地车控", 10, UiKit.DIM, false, false);
        foot.setLineSpacing(0f, 1.2f);
        foot.setPadding(dp(6), dp(8), dp(4), dp(4));
        rail.addView(foot);
        return rail;
    }

    private View buildResultPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF0A1020);
        panel.setPadding(dp(12), dp(6), dp(12), dp(8));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.tv(this, "最近操作结果", 12, UiKit.FG, true, false));
        resultMeta = UiKit.tv(this, "等待操作…", 11, UiKit.DIM, false, true);
        resultMeta.setSingleLine(true);
        resultMeta.setPadding(dp(10), 0, dp(8), 0);
        head.addView(resultMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button cp = UiKit.ghostBtn(this, "复制结果", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(resultBody.getText().toString(), "结果已复制"); }
        });
        Button cl = UiKit.ghostBtn(this, "清空", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { resultMeta.setText("已清空"); resultBody.setText(""); }
        });
        head.addView(compactBtn(cp));
        head.addView(compactBtn(cl));
        panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));
        ScrollView cs = new ScrollView(this);
        resultBody = UiKit.tv(this, "点击任意按钮，这里显示数值/结果（不显示请求参数表单）。", 11, UiKit.FG, false, true);
        resultBody.setTextIsSelectable(true);
        resultBody.setPadding(dp(8), dp(6), dp(8), dp(6));
        resultBody.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        cs.addView(resultBody);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cslp.topMargin = dp(5);
        panel.addView(cs, cslp);
        return panel;
    }

    private void selectPage(int idx) {
        if (idx < 0 || idx >= PAGE_TITLES.length) return;
        currentPage = idx;
        for (int i = 0; i < navButtons.length; i++) {
            boolean on = i == idx;
            navButtons[i].setBackground(UiKit.rounded(on ? 0xFF1D3A5C : Color.TRANSPARENT, dp(8), on ? 0xFF2F6FA8 : 0, on ? 1 : 0));
            navButtons[i].setTextColor(on ? Color.WHITE : UiKit.MUTED);
            navButtons[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        dashView = null; dashInfo = null; eventsView = null; linkStatusView = null; recordClipsBox = null;
        pageBox.removeAllViews();
        pageBox.addView(UiKit.tv(this, PAGE_TITLES[idx], 24, UiKit.FG, true, false));
        TextView sub = UiKit.tv(this, PAGE_SUBS[idx], 12, UiKit.MUTED, false, false);
        sub.setPadding(0, dp(2), 0, dp(10));
        pageBox.addView(sub);

        View page;
        switch (idx) {
            case 1: page = buildVehiclePage(); break;
            case 2: page = buildControlPage(); break;
            case 3: page = buildChannelPage(); break;
            case 4: page = buildLinkPage(); break;
            case 5: page = buildRecordPage(); break;
            case 6: page = buildSystemPage(); break;
            case 7: page = buildInstallPage(); break;
            default: page = buildOverview(); break;
        }
        pageBox.addView(page);
        pageScroll.scrollTo(0, 0);
        if (idx == 0) refreshDashboard();
        if (idx == 5) refreshRecordClips();
    }

    // ══════════════════════════════════════════════════════════════
    // 公共：API 调用（结果展示）/确认/视图工具
    // ══════════════════════════════════════════════════════════════

    private int dp(int v) { return UiKit.dp(this, v); }

    private void callApi(final String label, final String path, final long timeoutMs) {
        if (!alive) return;
        ui.post(new Runnable() { @Override public void run() {
            resultMeta.setText(label + " · 读取中…");
            resultMeta.setTextColor(UiKit.MUTED);
            resultBody.setText("…");
        }});
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            String body = null; String err = null;
            try { body = BaseClient.getApi(path, timeoutMs); } catch (Throwable t) { err = String.valueOf(t); }
            final long el = System.currentTimeMillis() - t0;
            final String b = body, e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (e != null) setResult(label, "异常: " + e, el, false);
                else if (b == null) setResult(label, "无响应（底座未运行 / 超时 / token 失败）", el, false);
                else {
                    setResult(label, pretty(b), el, true);
                    if (path.startsWith("/api/info")) applyInfo(b);
                }
            }});
        }});
    }

    private void setResult(String label, String body, long elapsed, boolean ok) {
        resultMeta.setText((ok ? "● " : "✕ ") + label + " · " + elapsed + "ms");
        resultMeta.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
        resultBody.setText(body);
    }

    private void confirmApi(final String title, final String msg, final String path, final long timeoutMs) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg + "\n\n请确认车辆处于驻车/授权研究状态。")
                .setPositiveButton("确认执行", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { callApi(title, path, timeoutMs); }
                })
                .setNegativeButton("取消", null).show();
    }

    private Button b(String text, int color, final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { callApi(text, path, timeout); }
        });
    }
    private Button g(String text, int color, final String path, final long timeout) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { callApi(text, path, timeout); }
        });
    }
    private Button c(String text, int color, final String title, final String msg, final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApi(title, msg, path, timeout); }
        });
    }
    private Button jump(String text, int color, final int page) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { selectPage(page); }
        });
    }
    private LinearLayout card(String title, String sub, int accent) { return UiKit.card(this, title, sub, accent); }
    private void addFlow(LinearLayout card, View... views) { card.addView(UiKit.flow(this, views)); }
    private void note(LinearLayout card, String text) { card.addView(UiKit.note(this, text == null ? "" : text, UiKit.MUTED)); }
    private LinearLayout warnCard(String title, String msg, int accent) {
        LinearLayout c = card(title, null, accent);
        c.addView(UiKit.tv(this, msg, 12, accent, false, false));
        return c;
    }

    private void refreshInfo() {
        bg.execute(new Runnable() { @Override public void run() {
            String info = null;
            try { info = BaseClient.info(); } catch (Throwable ignored) { }
            final String s = info;
            ui.post(new Runnable() { @Override public void run() { if (alive) applyInfo(s); }});
        }});
    }

    private void applyInfo(String info) {
        boolean online = info != null && info.contains("\"success\":true");
        dashOnline = online;
        if (!online) {
            topOnline.setText("● 底座离线"); topOnline.setBackground(UiKit.pill(UiKit.RED)); topOnline.setTextColor(UiKit.RED);
            topPid.setText("pid —"); topToken.setText("token —");
            dashC11d = false; dashPump = false;
            pushDrive();
            if (dashInfo != null) dashInfo.setText("底座离线：请先启动 C11Privilege（127.0.0.1:8092）");
            return;
        }
        try {
            JSONObject jo = new JSONObject(info);
            topOnline.setText("● 底座在线"); topOnline.setBackground(UiKit.pill(UiKit.GREEN)); topOnline.setTextColor(UiKit.GREEN);
            topPid.setText("pid " + jo.optInt("pid", -1) + " · :" + jo.optInt("port", 8092));
            JSONObject auth = jo.optJSONObject("auth");
            String token = auth != null ? auth.optString("token", "") : "";
            topToken.setText(token.isEmpty() ? "token —" : "token …" + token.substring(Math.max(0, token.length() - 4)));
            JSONArray arr = jo.optJSONArray("channels");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject ch = arr.optJSONObject(i);
                    if (ch == null) continue;
                    if ("c11d".equals(ch.optString("name"))) dashC11d = ch.optBoolean("available", false);
                    if ("pump".equals(ch.optString("name"))) dashPump = ch.optBoolean("available", false);
                }
            }
            pushDrive();
        } catch (Throwable t) {
            if (dashInfo != null) dashInfo.setText("解析 /api/info 失败: " + t);
        }
    }

    private void refreshDashboard() {
        bg.execute(new Runnable() { @Override public void run() {
            String info = null, live = null;
            try { info = BaseClient.info(); } catch (Throwable ignored) { }
            try { live = BaseClient.getApi("/api/state?source=live", 10000); } catch (Throwable ignored) { }
            final String fi = info, fl = live;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                applyInfo(fi);
                applyLive(fl);
            }});
        }});
    }

    private void applyLive(String live) {
        if (live == null) {
            if (dashInfo != null) dashInfo.setText("无法读取 /api/state?source=live（底座离线？）");
            return;
        }
        try {
            JSONObject o = new JSONObject(live);
            if (!o.optBoolean("success", false)) {
                if (dashInfo != null) dashInfo.setText("live 快照失败: " + o.optString("error", "未知"));
                return;
            }
            JSONObject tel = o.optJSONObject("telemetry");
            if (tel != null) applyTelemetryObject(tel);
            JSONObject sig = o.optJSONObject("signals");
            if (sig != null) applySignalsObject(sig);
            pushDrive();
        } catch (Throwable t) {
            if (dashInfo != null) dashInfo.setText("解析 live 失败: " + t);
        }
    }

    private void applyTelemetryObject(JSONObject tel) {
        if (tel == null) return;
        try {
            if (tel.has("speed")) dashSpeed = (float) tel.optDouble("speed", 0);
            if (tel.has("gear")) dashRawGear = parseIntSafe(tel.optString("gear", ""), -1);
            if (tel.has("batteryVoltage")) dashVoltage = tel.optDouble("batteryVoltage", 0);
            if (tel.has("steeringAngle")) dashSteering = tel.optDouble("steeringAngle", 0);
            if (tel.has("locked")) { dashLockedKnown = true; dashLocked = tel.optBoolean("locked", false); }
            if (tel.has("batteryCurrent")) { dashCurrentKnown = true; dashCurrent = tel.optDouble("batteryCurrent", 0); }
            if (tel.has("batteryPowerKw")) { dashPowerKnown = true; dashPower = tel.optDouble("batteryPowerKw", 0); }
            if (tel.has("batterySoeRaw")) { dashSocKnown = true; dashSoc = tel.optDouble("batterySoeRaw", 0); }
        } catch (Throwable ignored) { }
    }

    private void applySignalsObject(JSONObject sig) {
        try {
            if (sig.has("signal.turn")) dashTurn = String.valueOf(sig.opt("signal.turn"));
            if (sig.has("signal.locked")) {
                String v = String.valueOf(sig.opt("signal.locked"));
                if ("on".equals(v) || "off".equals(v)) { dashLockedKnown = true; dashLocked = "on".equals(v); }
            }
            if (sig.has("signal.gear")) dashRawGear = parseIntSafe(String.valueOf(sig.opt("signal.gear")), dashRawGear);
        } catch (Throwable ignored) { }
    }

    private void pushDrive() {
        ui.post(new Runnable() { @Override public void run() {
            if (!alive) return;
            if (dashView != null) {
                dashView.update(dashOnline, dashC11d, dashPump, dashSpeed, dashRawGear, dashTurn,
                        dashVoltage, dashSteering, dashLockedKnown, dashLocked);
            }
            if (dashInfo != null) {
                StringBuilder s = new StringBuilder();
                s.append("车速 ").append(dashSpeed <= 0 ? "0" : String.format(Locale.US, "%.1f", dashSpeed)).append(" km/h");
                s.append("   ｜   档位原始 ").append(dashRawGear < 0 ? "—" : String.valueOf(dashRawGear));
                s.append("   ｜   转向 ").append(dashTurn);
                s.append("   ｜   锁 ").append(!dashLockedKnown ? "未知" : (dashLocked ? "已锁" : "未锁"));
                if (dashVoltage > 0) s.append("   ｜   电池 ").append(String.format(Locale.US, "%.1f", dashVoltage)).append(" V");
                if (dashCurrentKnown) s.append("   ｜   电流 ").append(String.format(Locale.US, "%.1f", dashCurrent)).append(" A");
                if (dashPowerKnown) s.append("   ｜   功率 ").append(String.format(Locale.US, "%.1f", dashPower)).append(" kW");
                if (dashSocKnown) s.append("   ｜   SoeRaw ").append(String.format(Locale.US, "%.1f", dashSoc));
                dashInfo.setText(s.toString());
            }
        }});
    }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    private void copyText(String text, String toastMsg) {
        if (text == null) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("C11CarTool", text));
            Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) { Toast.makeText(this, "复制失败: " + t, Toast.LENGTH_SHORT).show(); }
    }

    private void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Throwable t) { Toast.makeText(this, "无法打开链接：" + url, Toast.LENGTH_LONG).show(); }
    }

    private static String enc(String s) {
        try { return Uri.encode(s == null ? "" : s, "UTF-8"); } catch (Throwable t) { return s == null ? "" : s; }
    }

    private static String pretty(String raw) {
        if (raw == null || raw.isEmpty()) return "(empty)";
        try {
            String t = raw.trim();
            if (t.startsWith("[")) return new JSONArray(t).toString(2);
            if (t.startsWith("{")) return new JSONObject(t).toString(2);
        } catch (Throwable ignored) { }
        return raw;
    }

    private void handleLinkMessage(String msg) {
        if (msg == null) return;
        try {
            JSONObject o = new JSONObject(msg);
            String type = o.optString("type", "");
            if ("telemetry".equals(type)) {
                applyTelemetryObject(o.optJSONObject("data"));
                pushDrive();
            } else if ("event".equals(type)) {
                String topic = o.optString("topic", "");
                if ("signal.turn".equals(topic)) { dashTurn = o.optString("value", dashTurn); pushDrive(); }
                else if ("signal.locked".equals(topic)) {
                    String v = o.optString("value", "");
                    if ("on".equals(v) || "off".equals(v)) { dashLockedKnown = true; dashLocked = "on".equals(v); pushDrive(); }
                }
            }
        } catch (Throwable ignored) { }
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 0：总览
    // ══════════════════════════════════════════════════════════════

    private View buildOverview() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout hero = card("实时车辆仪表", "只读 /api/info + /api/state?source=live；图像+数值，自动刷新", UiKit.BLUE);
        dashView = new DriveView(this);
        hero.addView(dashView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(258)));
        dashInfo = UiKit.tv(this, "读取中…", 12, UiKit.FG, false, true);
        dashInfo.setPadding(dp(8), dp(6), dp(8), dp(6));
        dashInfo.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        hero.addView(dashInfo);
        Button dashRefresh = UiKit.btn(this, "刷新仪表", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { refreshDashboard(); resultMeta.setText("刷新仪表 · 读取 /api/info + live 快照…"); }
        });
        addFlow(hero,
                dashRefresh,
                b("完整状态", UiKit.BLUE, "/api/state?refresh=1", 20000),
                b("Settings 22", UiKit.BLUE, "/api/state?source=settings", 10000));
        page.addView(hero);
        Button debugB = UiKit.ghostBtn(this, "H5 调试台（WebView）", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, DebugWebActivity.class)); }
        });
        Button phoneB = UiKit.ghostBtn(this, "下载手机助手 v4.7", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(PHONE_ASSISTANT_URL); }
        });
        hero.addView(UiKit.flow(this, debugB, phoneB));

        LinearLayout nav = card("快捷入口", "所有页面均为按钮/数值/图像，无输入框", UiKit.VIOLET);
        addFlow(nav,
                jump("车辆状态", UiKit.BLUE, 1), jump("车控", UiKit.AMBER, 2), jump("通用通道", UiKit.GREEN, 3),
                jump("ActiveLink", UiKit.VIOLET, 4), jump("录像", UiKit.PINK, 5), jump("系统", UiKit.RED, 6), jump("安装/更新", UiKit.BLUE, 7));
        page.addView(nav);

        LinearLayout map = card("功能一览（全部直观按钮）", "每个功能都是预设按钮；写入/运维弹确认", UiKit.GREEN);
        note(map,
                "● 车辆状态：车速/档位/转向/锁/电压/电流/功率/方向盘（实时仪表）+ Settings/车辆 9 项/目录/录像/ACL/ActiveLink\n" +
                "● 车控：空调 ON/OFF、风量 1–7 档、主/副驾 22/24/26/28℃、内外循环、除霜/后视镜（受限按钮）、氛围灯 4 色、\n" +
                "  车辆 SDK 演示位置/地址与 4 个开关、方向盘 3 模式/4 映射/清除/模拟/读取\n" +
                "● 通用通道：SOME/IP 原生 1004/1005 预设、普通发布 1005、采样 4 种、daemon start/stop/status/snapshot/tail、\n" +
                "  leap-bridge 服务列表/sync、exec 5 个预设命令\n" +
                "● ActiveLink：一键开始（语义+raw）/仅语义/仅 raw/停止；事件与遥测数值直接显示\n" +
                "● 录像：用量/可继续录/清理/目录/水位；片段动态按钮（标重要/取消/删除）\n" +
                "● 系统：grant 3 预设、ADB-TN 4 按钮、BootAdb 4 按钮、logserver、Fuse/DF、ACL 8 按钮\n" +
                "● 安装/更新：更新检查、打开底座 App/更新中心、H5 调试台、手机助手下载二维码、安装自检/状态/模式\n" +
                "● 全接口原始 JSON 在底部“最近操作结果”显示；raw 透传：ActiveLink 里选择“仅 raw”或“语义+raw”。");
        page.addView(map);

        LinearLayout safety = card("说明", "四套件之一：C11CarTool 官方参考客户端", UiKit.AMBER);
        note(safety, "只调用底座 HTTP 127.0.0.1:8092 / ActiveLink 18093；权限仅 INTERNET + ACCESS_NETWORK_STATE；不直连 c11d、不含 root/DF/ADB/Shizuku/本地车控代码。写/执行请确认驻车与授权车辆。");
        page.addView(safety);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 1：车辆状态（只读按钮）
    // ══════════════════════════════════════════════════════════════

    private View buildVehiclePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout s1 = card("动态数值（只读）", "/api/state / live / Settings / 单项", UiKit.BLUE);
        addFlow(s1,
                b("live 快照", UiKit.BLUE, "/api/state?source=live", 10000),
                b("完整状态", UiKit.BLUE, "/api/state?refresh=1", 20000),
                b("Settings 22 项", UiKit.BLUE, "/api/state?source=settings", 10000),
                b("转向灯", UiKit.VIOLET, "/api/state?what=turn", 10000),
                b("车速", UiKit.VIOLET, "/api/state?what=speed", 10000),
                b("档位", UiKit.VIOLET, "/api/state?what=gear", 10000),
                b("方向盘转角", UiKit.VIOLET, "/api/state?what=steering", 10000));
        page.addView(s1);

        LinearLayout s2 = card("车辆信息 /api/vehicle（只读）", "自描述 + 9 个 get 预设按钮", UiKit.GREEN);
        addFlow(s2, b("自描述/全部方法", UiKit.GREEN, "/api/vehicle", 8000));
        String[] methods = {"vin", "model", "location", "address", "audio", "hwaudio", "vmoslist", "logenable", "ktvplaying"};
        Button[] mb = new Button[methods.length];
        for (int i = 0; i < methods.length; i++) mb[i] = b(methods[i], UiKit.CARD_HI, "/api/vehicle?get=" + methods[i], 8000);
        addFlow(s2, mb);
        page.addView(s2);

        LinearLayout s3 = card("车辆能力 / 方向盘（只读）", "固定目录 / wheel 状态", UiKit.AMBER);
        addFlow(s3, b("固定车控目录", UiKit.AMBER, "/api/car/catalog", 8000), b("方向盘状态", UiKit.VIOLET, "/api/wheel", 8000));
        page.addView(s3);

        LinearLayout s4 = card("录像 / ACL / ActiveLink / 系统（只读）", "其它模块只读查询按钮", UiKit.PINK);
        addFlow(s4,
                b("录像用量+片段", UiKit.PINK, "/api/record", 20000),
                b("ACL status", UiKit.MUTED, "/api/acl/status", 8000),
                b("ACL list", UiKit.MUTED, "/api/acl/list", 8000),
                b("ActiveLink status", UiKit.VIOLET, "/api/link/status", 8000),
                b("feed status", UiKit.VIOLET, "/api/link/feed?op=status", 8000),
                b("fuse 状态", UiKit.RED, "/api/fuse", 8000),
                b("BootAdb 状态", UiKit.RED, "/api/boot-adb?op=status", 8000));
        page.addView(s4);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 2：车控（全部预设按钮 + 确认）
    // ══════════════════════════════════════════════════════════════

    private View buildControlPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("⚠ 车控写操作需确认", "以下都是真实写 Settings.Global/灯光/SDK/方控映射；仅驻车/授权研究；与底座固定车控共享公平锁+250ms防抖。", UiKit.AMBER));

        LinearLayout car = card("固定车控原语", "空调/风量/温度/循环 + 2 条受限（返回 1203）", UiKit.AMBER);
        addFlow(car,
                c("空调 ON", UiKit.AMBER, "空调 ON", "cmd=ac.power&state=on → strCarAirSwitch=1", "/api/car/control?cmd=ac.power&state=on", 30000),
                c("空调 OFF", UiKit.AMBER, "空调 OFF", "cmd=ac.power&state=off → strCarAirSwitch=0", "/api/car/control?cmd=ac.power&state=off", 30000));
        Button[] fans = new Button[7];
        for (int i = 1; i <= 7; i++) fans[i - 1] = c("风量 " + i + "档", UiKit.BLUE, "风量 " + i + "档", "cmd=ac.fan&speed=" + i, "/api/car/control?cmd=ac.fan&speed=" + i, 30000);
        addFlow(car, fans);
        for (int temp : new int[]{22, 24, 26, 28}) {
            addFlow(car,
                    c("主驾 " + temp + "℃", UiKit.BLUE, "主驾温度 " + temp + "℃", "cmd=ac.temperature&zone=driver&celsius=" + temp,
                            "/api/car/control?cmd=ac.temperature&zone=driver&celsius=" + temp, 30000),
                    c("副驾 " + temp + "℃", UiKit.VIOLET, "副驾温度 " + temp + "℃", "cmd=ac.temperature&zone=passenger&celsius=" + temp,
                            "/api/car/control?cmd=ac.temperature&zone=passenger&celsius=" + temp, 30000));
        }
        addFlow(car,
                c("外循环 out", UiKit.BLUE, "外循环", "cmd=ac.circulation&mode=out → strCarAirInner=0", "/api/car/control?cmd=ac.circulation&mode=out", 30000),
                c("内循环 in", UiKit.BLUE, "内循环", "cmd=ac.circulation&mode=in → strCarAirInner=1", "/api/car/control?cmd=ac.circulation&mode=in", 30000),
                c("前除霜（受限）", UiKit.RED, "前除霜（受限）", "ac.defrost front → 预期 code=1203", "/api/car/control?cmd=ac.defrost&position=front&state=on", 30000),
                c("后除霜（受限）", UiKit.RED, "后除霜（受限）", "ac.defrost rear → 预期 code=1203", "/api/car/control?cmd=ac.defrost&position=rear&state=on", 30000),
                c("后视镜加热（受限）", UiKit.RED, "后视镜加热（受限）", "mirror.heat → 预期 code=1203", "/api/car/control?cmd=mirror.heat&state=on", 30000));
        page.addView(car);

        LinearLayout light = card("氛围灯（预设颜色）", "/api/state?light=r,g,b,a", UiKit.PINK);
        addFlow(light,
                c("暖白", UiKit.AMBER, "氛围灯 · 暖白", "light=255,190,90,0", "/api/state?light=255,190,90,0", 30000),
                c("冰蓝", UiKit.BLUE, "氛围灯 · 冰蓝", "light=60,170,255,0", "/api/state?light=60,170,255,0", 30000),
                c("极光紫", UiKit.VIOLET, "氛围灯 · 极光紫", "light=150,80,255,0", "/api/state?light=150,80,255,0", 30000),
                c("关闭", UiKit.MUTED, "氛围灯 · 关闭", "light=0,0,0,0", "/api/state?light=0,0,0,0", 30000));
        page.addView(light);

        LinearLayout veh = card("车辆 SDK 写/操作", "位置/地址仅演示预设值；系统开关 4 项", UiKit.GREEN);
        addFlow(veh,
                c("写演示位置", UiKit.GREEN, "vehicle · 写位置", "set=location value=C11演示位置", "/api/vehicle?set=location&value=" + enc("C11演示位置"), 30000),
                c("写演示地址", UiKit.GREEN, "vehicle · 写地址", "set=address value=C11演示地址", "/api/vehicle?set=address&value=" + enc("C11演示地址"), 30000),
                c("logopen", UiKit.BLUE, "vehicle · logopen", "op=logopen", "/api/vehicle?op=logopen", 30000),
                c("logclose", UiKit.BLUE, "vehicle · logclose", "op=logclose", "/api/vehicle?op=logclose", 30000),
                c("ktvopen", UiKit.VIOLET, "vehicle · ktvopen", "op=ktvopen", "/api/vehicle?op=ktvopen", 30000),
                c("ktvclose", UiKit.VIOLET, "vehicle · ktvclose", "op=ktvclose", "/api/vehicle?op=ktvclose", 30000));
        page.addView(veh);

        LinearLayout wheel = card("方向盘接管", "模式 / 按键映射 / 测试 / 清除（全部预设按钮）", UiKit.VIOLET);
        addFlow(wheel,
                c("接管 pass", UiKit.MUTED, "方向盘 · pass", "mode=pass（交还原车）", "/api/wheel?mode=pass", 30000),
                c("自定义 custom", UiKit.VIOLET, "方向盘 · custom", "mode=custom", "/api/wheel?mode=custom", 30000),
                c("转发 CarTool", UiKit.BLUE, "方向盘 · forward", "mode=forward target=com.c11.cartool", "/api/wheel?mode=forward&target=com.c11.cartool", 30000),
                b("读取状态", UiKit.CARD_HI, "/api/wheel", 8000));
        addFlow(wheel,
                c("自定义键→上一首", UiKit.BLUE, "方控映射 · 上一首", "key=4115 action=media:prev", "/api/wheel?key=4115&action=" + enc("media:prev"), 30000),
                c("自定义键→下一首", UiKit.BLUE, "方控映射 · 下一首", "key=4115 action=media:next", "/api/wheel?key=4115&action=" + enc("media:next"), 30000),
                c("自定义键→打开 CarTool", UiKit.GREEN, "方控映射 · 打开 CarTool", "key=4115 action=launch:com.c11.cartool", "/api/wheel?key=4115&action=" + enc("launch:com.c11.cartool"), 30000),
                c("模拟自定义键", UiKit.AMBER, "方控 · 模拟 4115", "test=4115（按当前映射触发）", "/api/wheel?test=4115", 30000),
                c("清除映射", UiKit.RED, "方控 · 清除映射", "clear=1 清除全部按键映射", "/api/wheel?clear=1", 30000));
        page.addView(wheel);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 3：通用通道（预设按钮）
    // ══════════════════════════════════════════════════════════════

    private View buildChannelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pub = card("SOME/IP 发布（预设，高危需确认）", "原生 native（1004/1005 让位/撤遮罩，pump/c11d）与普通 UDP", UiKit.AMBER);
        String mediBase = "/api/someip?native=1&service=36935&instance=36936&group=37168&app=meditation_pub&prestop=" + enc("com.leapmotor.meditation") + "&event=";
        addFlow(pub,
                c("原生 1005 撤遮罩", UiKit.AMBER, "SOME/IP · 原生 1005=1", "medi_pub 1005=1（撤遮罩/全屏；native 走 c11d 或 pump）", mediBase + "1005&value=1", 60000),
                c("原生 1005=0", UiKit.AMBER, "SOME/IP · 原生 1005=0", "medi_pub 1005=0", mediBase + "1005&value=0", 60000),
                c("原生 1004 让位", UiKit.AMBER, "SOME/IP · 原生 1004=1", "medi_pub 1004=1（仪表让位）", mediBase + "1004&value=1", 60000));
        addFlow(pub,
                c("普通发布 1005", UiKit.BLUE, "SOME/IP · 普通 1005=1", "UDP 直发 service=36913 event=1005 value=1", "/api/someip?service=36913&event=1005&value=1", 15000),
                c("普通发布 1004", UiKit.BLUE, "SOME/IP · 普通 1004=1", "UDP 直发 service=36913 event=1004 value=1", "/api/someip?service=36913&event=1004&value=1", 15000));
        note(pub, "延迟说明：native=1 需特权 ejecución（pubinit/vsomeip），首次或 c11d 未就绪走 pump 约 15–25s，触发本身 <1s；普通发布是 UDP 直发 <1s。");
        page.addView(pub);

        LinearLayout sample = card("SOME/IP 采样（只读）", "预设：核心 CAN / 方向盘 / 原始文本 / 人脸", UiKit.GREEN);
        addFlow(sample,
                b("采集核心 CAN", UiKit.GREEN, "/api/someip?collect=6", 65000),
                b("方向盘按键采样", UiKit.GREEN, "/api/someip?wheel=8", 65000),
                b("原始文本采样", UiKit.GREEN, "/api/someip?raw=1&collect=6", 65000),
                b("人脸/摄像头采样", UiKit.GREEN, "/api/someip?face=5", 65000));
        page.addView(sample);

        LinearLayout daemon = card("常驻采样 daemon", "预设 start / stop / status / snapshot / tail", UiKit.VIOLET);
        addFlow(daemon,
                c("启动 media", UiKit.VIOLET, "daemon · 启动 media", "preset=media", "/api/someip?daemon=start&preset=media", 90000),
                c("启动 wheel", UiKit.VIOLET, "daemon · 启动 wheel", "preset=wheel", "/api/someip?daemon=start&preset=wheel", 90000),
                c("停止 daemon", UiKit.RED, "daemon · 停止", "停止常驻采样", "/api/someip?daemon=stop", 25000),
                b("状态", UiKit.BLUE, "/api/someip?daemon=status", 10000),
                b("snapshot 100", UiKit.BLUE, "/api/someip?daemon=snapshot&lines=100", 25000),
                b("tail 30", UiKit.BLUE, "/api/someip?daemon=tail&lines=30", 25000));
        page.addView(daemon);

        LinearLayout bridge = card("跨域 Binder / leap-bridge", "预设：服务列表 / 日志 sync；任意 transact 请用 H5 调试台", UiKit.RED);
        addFlow(bridge,
                b("服务列表", UiKit.RED, "/api/leap-bridge", 10000),
                c("sync 日志存盘", UiKit.AMBER, "leap-bridge · sync", "触发 system_log_service 日志存盘", "/api/leap-bridge?sync=system_log_service", 90000));
        page.addView(bridge);

        LinearLayout exec = card("命令执行 /api/exec（预设）", "c11d 就绪毫秒级；否则 pump 约 15–25s", UiKit.BLUE);
        addFlow(exec,
                c("id", UiKit.CARD_HI, "exec · id", "执行 id", "/api/exec?cmd=id&timeout=15000", 60000),
                c("uname -a", UiKit.CARD_HI, "exec · uname", "系统内核", "/api/exec?cmd=" + enc("uname -a") + "&timeout=15000", 60000),
                c("logcat 服务状态", UiKit.CARD_HI, "exec · init.svc.leap_logcat", "getprop init.svc.leap_logcat", "/api/exec?cmd=" + enc("getprop init.svc.leap_logcat") + "&timeout=15000", 60000),
                c("/dev/c11d 权限", UiKit.CARD_HI, "exec · ls /dev/c11d", "ls -l /dev/c11d", "/api/exec?cmd=" + enc("ls -l /dev/c11d") + "&timeout=15000", 60000),
                c("echo c11d-ok", UiKit.CARD_HI, "exec · echo", "回显", "/api/exec?cmd=" + enc("echo c11d-ok") + "&timeout=15000", 60000));
        page.addView(exec);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 4：ActiveLink（按钮切换监视模式）
    // ══════════════════════════════════════════════════════════════

    private View buildLinkPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = card("ActiveLink 状态", "只读按钮", UiKit.VIOLET);
        addFlow(top,
                b("link/status", UiKit.VIOLET, "/api/link/status", 8000),
                b("feed status", UiKit.VIOLET, "/api/link/feed?op=status", 8000));
        linkStatusView = UiKit.tv(this, "监视：" + linkModeText, 12, UiKit.FG, false, false);
        top.addView(linkStatusView);
        page.addView(top);

        LinearLayout mon = card("实时监视（一键按钮）", "语义=signal.* + telemetry.vehicle；raw=全部 351 CAN + WHEEL 原始透传 raw.someip.<evt>", UiKit.VIOLET);
        addFlow(mon,
                UiKit.btn(this, "开始：语义 + raw", UiKit.GREEN, new View.OnClickListener() {
                    @Override public void onClick(View v) { startMonitor(1); }
                }),
                UiKit.btn(this, "仅语义/遥测", UiKit.BLUE, new View.OnClickListener() {
                    @Override public void onClick(View v) { startMonitor(2); }
                }),
                UiKit.btn(this, "仅 raw 原始透传", UiKit.AMBER, new View.OnClickListener() {
                    @Override public void onClick(View v) { startMonitor(3); }
                }),
                UiKit.btn(this, "停止监视", UiKit.RED, new View.OnClickListener() {
                    @Override public void onClick(View v) { stopMonitor(); }
                }));
        eventsView = UiKit.tv(this, eventBuf.length() > 0 ? eventBuf.toString()
                        : "点击上方按钮开始监视。\n语义模式：signal.* 边沿 + telemetry.vehicle 持续遥测（实时更新顶部仪表）。\nraw 模式：全部 SOME/IP 原始事件 raw.someip.<evt>（value=payload hex，extra 含 evt/bus/service 等）。\n仅展示/订阅，不发送车辆控制。",
                11, UiKit.FG, false, true);
        eventsView.setPadding(dp(10), dp(8), dp(10), dp(8));
        eventsView.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        mon.addView(eventsView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        page.addView(mon);

        LinearLayout api = card("ActiveLink 协议说明", "数值/事件显示区；客户端用 subscribeRaw()/subscribeEdge(raw.*)", UiKit.BLUE);
        note(api,
                "● 语义：signal.turn/hazard/gear/locked/fault.*/wheel.key/media.key + telemetry.vehicle（speed/gear/batteryVoltage/batteryCurrent/locked/steeringAngle 等）\n" +
                "● raw：raw.someip.<evt>，351 CAN 全量 + WHEEL 12 键；value=payload hex；extra={evt,len,data,bus,service,instance,group,u32,i32,double}\n" +
                "● raw 不进语义快照/遥测/replay/回调；/api/state?source=raw 可取最新值快照；慢客户端只丢自己的旧消息。\n" +
                "● 事件显示区按行显示 type/seq/ts/topic/value/extra；遥测数值同步刷新总览仪表图。");
        page.addView(api);
        return page;
    }

    private void startMonitor(int mode) {
        if (link != null) { appendEvent("监视已在运行，请先点【停止监视】再切换模式"); return; }
        final int m = mode;
        final String label = m == 1 ? "语义 + raw" : (m == 2 ? "仅语义/遥测" : "仅 raw 原始透传");
        linkModeText = label + "（启动中…）";
        if (linkStatusView != null) linkStatusView.setText("监视：" + linkModeText);
        bg.execute(new Runnable() { @Override public void run() {
            try {
                String token = BaseClient.currentToken();
                if (token == null || token.isEmpty()) { appendEvent("无法获取今日 token（底座未运行？）"); return; }
                synchronized (eventLock) { eventBuf.setLength(0); }
                ui.post(new Runnable() { @Override public void run() { if (eventsView != null) eventsView.setText(""); }});
                ActiveLinkClient c = new ActiveLinkClient(BaseClient.BASE, token, "com.c11.cartool",
                        "C11 CarTool 可视化操作台", VERSION, linkHandler);
                if (m == 1 || m == 2) {
                    c.subscribeEdge("signal.*");
                    c.subscribeContinuous("telemetry.vehicle", 2, "speed", "gear", "batteryVoltage", "batteryCurrent", "locked", "steeringAngle");
                    c.callback("onTurn", "signal.turn");
                }
                if (m == 1 || m == 3) c.subscribeRaw();
                link = c;
                linkModeText = label;
                c.start();
                appendEvent("monitor started: " + label + "（register + SSE；首次可能后台启动 leap_link 约 20s）");
                ui.post(new Runnable() { @Override public void run() { if (linkStatusView != null) linkStatusView.setText("监视：" + linkModeText); }});
            } catch (Throwable t) {
                appendEvent("startMonitor error: " + t);
            }
        }});
    }

    private void stopMonitor() {
        final ActiveLinkClient l = link;
        link = null;
        linkModeText = "未启动";
        ui.post(new Runnable() { @Override public void run() { if (linkStatusView != null) linkStatusView.setText("监视：停止中…"); }});
        if (l != null) {
            bg.execute(new Runnable() { @Override public void run() {
                try { l.stop(); } catch (Throwable ignored) { }
                appendEvent("monitor stopped（unregister）");
                ui.post(new Runnable() { @Override public void run() { if (linkStatusView != null) linkStatusView.setText("监视：未启动"); }});
            }});
        } else appendEvent("monitor not running");
    }

    private void appendEvent(String msg) {
        if (!alive) return;
        String line = clock.format(new Date()) + "  " + (msg == null ? "" : msg);
        if (line.length() > 800) line = line.substring(0, 800) + "…";
        final String snap;
        synchronized (eventLock) {
            eventBuf.append(line).append('\n');
            if (eventBuf.length() > MAX_EVENT_CHARS) eventBuf.delete(0, eventBuf.length() - MAX_EVENT_CHARS);
            snap = eventBuf.toString();
        }
        ui.post(new Runnable() { @Override public void run() {
            if (alive && eventsView != null) eventsView.setText(snap);
        }});
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 5：录像（动态片段按钮）
    // ══════════════════════════════════════════════════════════════

    private View buildRecordPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("录像边界", "C11Dvr 0.1.0 仍为开发预览；本页仅底座 /api/record 生命周期按钮演示。清理/删除片段不可恢复，均需确认。", UiKit.AMBER));

        LinearLayout q = card("录像状态与清理", "只读/操作按钮", UiKit.PINK);
        addFlow(q,
                b("读取用量+片段", UiKit.PINK, "/api/record", 20000),
                b("能否继续录", UiKit.BLUE, "/api/record?canrecord=1", 35000),
                c("手动清理旧片段", UiKit.RED, "录像 · 手动清理", "按低水位清理旧片段（重要片段保留）", "/api/record?clean=1", 35000));
        Button refreshClips = UiKit.ghostBtn(this, "刷新片段列表", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { refreshRecordClips(); }
        });
        addFlow(q, refreshClips);
        page.addView(q);

        LinearLayout cfg = card("目录与水位预设", "固定安全默认值：录像目录 / 水位 90/70", UiKit.BLUE);
        addFlow(cfg,
                c("设置默认录像目录", UiKit.BLUE, "录像 · 设置目录", "dir=/sdcard/Movies/C11Dvr", "/api/record?dir=" + enc("/sdcard/Movies/C11Dvr"), 30000),
                c("设置水位 90/70", UiKit.BLUE, "录像 · 设置水位", "high=90 low=70", "/api/record?high=90&low=70", 30000));
        page.addView(cfg);

        LinearLayout clips = card("片段按钮列表", "从 /api/record 读取片段后，每个片段显示【标重要/取消/删除】按钮", UiKit.GREEN);
        recordClipsBox = new LinearLayout(this);
        recordClipsBox.setOrientation(LinearLayout.VERTICAL);
        recordClipsBox.setPadding(0, dp(6), 0, 0);
        clips.addView(recordClipsBox);
        page.addView(clips);
        return page;
    }

    private void refreshRecordClips() {
        bg.execute(new Runnable() { @Override public void run() {
            String body = null;
            try { body = BaseClient.getApi("/api/record", 20000); } catch (Throwable ignored) { }
            JSONArray clips = null;
            String err = "";
            try {
                if (body != null) {
                    JSONObject o = new JSONObject(body);
                    clips = o.optJSONArray("clips");
                    if (clips == null) clips = new JSONArray();
                    if (!o.optBoolean("success", false)) err = o.optString("error", "读取失败");
                } else err = "无响应";
            } catch (Throwable t) { err = String.valueOf(t); }
            final JSONArray fclips = clips;
            final String ferr = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive || recordClipsBox == null) return;
                recordClipsBox.removeAllViews();
                if (fclips == null || fclips.length() == 0) {
                    recordClipsBox.addView(UiKit.note(MainActivity.this, ferr.isEmpty() ? "暂无录像片段" : ("读取失败：" + ferr), UiKit.MUTED));
                    return;
                }
                int max = Math.min(fclips.length(), 8);
                for (int i = 0; i < max; i++) {
                    JSONObject c = fclips.optJSONObject(i);
                    if (c == null) continue;
                    final String name = c.optString("name", "");
                    if (name.isEmpty()) continue;
                    boolean imp = c.optBoolean("important", false);
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    TextView t = UiKit.tv(MainActivity.this, name + (imp ? " ★重要" : ""), 12, UiKit.FG, false, true);
                    row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    final String encName = enc(name);
                    row.addView(c("标重要", UiKit.AMBER, "片段 · 标重要", "mark=" + name + " keep=1", "/api/record?mark=" + encName + "&keep=1", 30000));
                    row.addView(c("取消重要", UiKit.BLUE, "片段 · 取消重要", "mark=" + name + " keep=0", "/api/record?mark=" + encName + "&keep=0", 30000));
                    row.addView(c("删除", UiKit.RED, "片段 · 强制删除", "del=" + name + " force=1（不可恢复）", "/api/record?del=" + encName + "&force=1", 30000));
                    recordClipsBox.addView(row);
                }
            }});
        }});
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 6：系统 / 诊断（按钮）
    // ══════════════════════════════════════════════════════════════

    private View buildSystemPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("运维/高危区", "提权/ADB/BootAdb/logserver/Fuse/DF/ACL 管理；可能改变系统状态或中断 c11d/pump；全部弹确认；c11d 运行时 logserver close/open 返回 1630、BootAdb run 1631 保护。", UiKit.RED));

        LinearLayout g = card("授权 / ADB-TN", "预设目标 com.c11.privilege；ADB 连接状态/命令", UiKit.BLUE);
        addFlow(g,
                c("授权 secure", UiKit.BLUE, "授权 · secure", "grant com.c11.privilege what=secure", "/api/grant?pkg=com.c11.privilege&what=secure", 90000),
                c("授权 overlay", UiKit.VIOLET, "授权 · overlay", "grant com.c11.privilege what=overlay", "/api/grant?pkg=com.c11.privilege&what=overlay", 90000),
                c("授权 nl", UiKit.VIOLET, "授权 · nl", "grant com.c11.privilege what=nl", "/api/grant?pkg=com.c11.privilege&what=nl", 90000));
        addFlow(g,
                b("ADB-TN 状态", UiKit.BLUE, "/api/adb-tn", 10000),
                g("连接 ADB-TN", UiKit.BLUE, "/api/adb-tn?op=connect", 20000),
                g("断开 ADB-TN", UiKit.BLUE, "/api/adb-tn?op=disconnect", 20000),
                c("ADB-TN 执行 id", UiKit.BLUE, "ADB-TN · exec", "exec id", "/api/adb-tn?exec=id&timeout=15000", 30000));
        page.addView(g);

        LinearLayout boot = card("BootAdb / logserver", "按钮预设；状态自动查询", UiKit.AMBER);
        addFlow(boot,
                b("BootAdb 状态", UiKit.BLUE, "/api/boot-adb?op=status", 8000),
                c("BootAdb enable", UiKit.AMBER, "BootAdb · enable", "开启开机快速 ADB", "/api/boot-adb?op=enable", 15000),
                c("BootAdb disable", UiKit.BLUE, "BootAdb · disable", "关闭开机快速 ADB", "/api/boot-adb?op=disable", 15000),
                c("BootAdb run", UiKit.RED, "BootAdb · run", "立即执行 BootAdb pump（c11d 运行时 1631 阻止）", "/api/boot-adb?op=run", 60000));
        addFlow(boot,
                c("logserver close", UiKit.RED, "logserver · close", "关闭 leap_logcat（c11d 运行时 1630 阻止）", "/api/logserver?op=close", 30000),
                c("logserver open", UiKit.BLUE, "logserver · open", "打开 leap_logcat（c11d 运行时 1630 阻止）", "/api/logserver?op=open", 30000));
        page.addView(boot);

        LinearLayout fuse = card("Fuse / DF 工具", "熔断状态/复位；DF 诊断（高危）", UiKit.RED);
        addFlow(fuse,
                b("Fuse 状态", UiKit.BLUE, "/api/fuse", 8000),
                c("Fuse reset", UiKit.RED, "Fuse · reset", "复位熔断", "/api/fuse?reset=1", 10000),
                b("df-probe", UiKit.AMBER, "/api/df-probe", 30000),
                c("df-run（高危）", UiKit.RED, "DF · run", "执行 DF 注入/提权；仅明确研究/台架风险自担", "/api/df-run", 90000));
        page.addView(fuse);

        LinearLayout acl = card("ACL 管理", "预设示例：com.c11.cartool 对 /api/state", UiKit.VIOLET);
        addFlow(acl,
                b("ACL status", UiKit.VIOLET, "/api/acl/status", 8000),
                b("ACL list", UiKit.VIOLET, "/api/acl/list", 8000),
                c("示例 allow", UiKit.BLUE, "ACL · set allow", "client=com.c11.cartool capability=/api/state state=allow",
                        "/api/acl/set?client=" + enc("com.c11.cartool") + "&capability=" + enc("/api/state") + "&state=allow", 10000),
                c("示例 deny", UiKit.AMBER, "ACL · set deny", "client=com.c11.cartool capability=/api/state state=deny",
                        "/api/acl/set?client=" + enc("com.c11.cartool") + "&capability=" + enc("/api/state") + "&state=deny", 10000),
                c("移除示例条目", UiKit.RED, "ACL · remove", "client=com.c11.cartool capability=/api/state",
                        "/api/acl/remove?client=" + enc("com.c11.cartool") + "&capability=" + enc("/api/state"), 10000));
        addFlow(acl,
                c("模式 observe", UiKit.BLUE, "ACL · observe", "只记录不拦截", "/api/acl/mode?value=observe", 10000),
                c("模式 enforce", UiKit.AMBER, "ACL · enforce", "仅显式 deny 拦截（未知仍允许）", "/api/acl/mode?value=enforce", 10000),
                c("清 observed", UiKit.RED, "ACL · 清 observed", "清除全部 observed 条目（保留 allow/deny）", "/api/acl/clear?observed=1", 10000));
        page.addView(acl);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 7：安装 / 更新（按钮 + 二维码图像）
    // ══════════════════════════════════════════════════════════════

    private View buildInstallPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout upd = card("更新 / 安装入口", "更新中心与手机助手负责一键安装；本页提供检查/自检/状态按钮", UiKit.BLUE);
        addFlow(upd,
                b("检查更新 /api/update", UiKit.BLUE, "/api/update", 30000),
                b("安装自检 preflight", UiKit.GREEN, "/api/install?op=preflight", 10000),
                b("安装状态", UiKit.GREEN, "/api/install?op=status", 10000),
                b("可用模式", UiKit.GREEN, "/api/install?op=modes", 10000));
        Button openBase = UiKit.ghostBtn(this, "打开底座 App / 更新中心", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent i = getPackageManager().getLaunchIntentForPackage("com.c11.privilege");
                    if (i == null) { Toast.makeText(MainActivity.this, "未安装 com.c11.privilege", Toast.LENGTH_SHORT).show(); return; }
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable t) { Toast.makeText(MainActivity.this, "无法打开底座: " + t, Toast.LENGTH_SHORT).show(); }
            }
        });
        Button openDebug = UiKit.ghostBtn(this, "打开 H5 调试台（WebView）", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, DebugWebActivity.class)); }
        });
        addFlow(upd, openBase, openDebug);
        note(upd, "底座更新中心已接入 InstallEngine：下载校验后自动静默安装（pm/shellinstall.dex），失败回退系统确认；权限自检/修复在底座主页 LED。安装/更新 APK 请点【打开底座 App / 更新中心】按钮，不需要输入任何路径。");
        page.addView(upd);

        LinearLayout phone = card("推荐手机助手 · CarAdb v4.7", "手机端安装/白名单/Dock 快捷功能；内置最新底座 rc.6", UiKit.VIOLET);
        LinearLayout prow = new LinearLayout(this);
        prow.setOrientation(LinearLayout.HORIZONTAL);
        prow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView qr = new ImageView(this);
        try { qr.setImageBitmap(BitmapFactory.decodeStream(getAssets().open("phone_assistant_qr.png"))); } catch (Throwable ignored) { }
        qr.setAdjustViewBounds(true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(116), dp(116));
        qlp.rightMargin = dp(12); qlp.topMargin = dp(8);
        prow.addView(qr, qlp);
        LinearLayout pcol = new LinearLayout(this);
        pcol.setOrientation(LinearLayout.VERTICAL);
        pcol.addView(UiKit.tv(this, "CarAdb 车机助手 v4.7（com.car.adb）", 15, UiKit.FG, true, false));
        pcol.addView(UiKit.tv(this, "扫码或点按钮下载 APK；内置 C11Privilege rc.6，支持双模式安装/权限自检。", 11, UiKit.MUTED, false, false));
        Button dl = UiKit.btn(this, "下载手机助手 APK", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(PHONE_ASSISTANT_URL); }
        });
        addFlow(pcol, dl);
        prow.addView(pcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        phone.addView(prow);
        page.addView(phone);

        LinearLayout about = card("关于 C11CarTool", "四套件之一：官方参考客户端 / 可视化操作台", UiKit.BLUE);
        note(about,
                "版本：" + VERSION + "（versionCode 67）· 老 debug 签名发布候选\n" +
                "界面：只读仪表图/数值 + 预设按钮 + 确认弹窗 + 最近操作结果（无输入框/无参数表单）。\n" +
                "权限：仅 INTERNET + ACCESS_NETWORK_STATE；不含 root/DF/ADB/Shizuku/悬浮窗/无障碍/本地车控代码。\n" +
                "数据：C11Privilege HTTP 8092 + ActiveLink 18093；raw 透传 raw.someip.<evt>；不直连 c11d。\n" +
                "文档：docs/reference/ACTIVELINK_V1.md §9 / docs/PHONE_ASSISTANT.md / docs/releases/*。");
        page.addView(about);
        return page;
    }
}
