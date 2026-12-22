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
import android.widget.EditText;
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
 * C11CarTool 0.5.0-rc.1 · 官方参考客户端 / 全接口可视化演示工作台（2026-12-22 重构）。
 *
 * <p>定位：给车友演示“如何实际调用底座 C11Privilege”——只走底座 HTTP API / ActiveLink，
 * 不含 root/DF/ADB/Shizuku/本地车控实现；全部写操作走底座 token/ACL/公平锁/审计。</p>
 *
 * <p>界面参考：Material 3 Navigation Rail/Card/Badge、shadcn/ui+Tailwind 深色配色、
 * Grafana/Home Assistant 仪表盘卡片、Postman/Insomnia 请求-响应控制台。</p>
 */
public final class MainActivity extends Activity {
    private static final String VERSION = "0.6.0-rc.3";
    private static final String PHONE_ASSISTANT_URL =
            "https://github.com/Mariobolo/C11CarTool/releases/download/car-adb-assistant-v4.5/car-adb-assistant.apk";
    private static final int MAX_EVENT_CHARS = 12000;

    private static final String[] PAGE_TITLES = {
            "总览", "车辆状态", "动作 / 车控", "通用通道", "ActiveLink", "录像 DVR", "系统 / 诊断", "更新 / 调试"
    };
    private static final String[] PAGE_SUBS = {
            "底座在线、通道、能力地图与快捷入口（只读 /api/info）",
            "动态状态、车辆自描述、固定车控目录与方向盘（只读）",
            "固定车控原语 + 通用写通道（全部需确认；请驻车/授权车辆）",
            "SOME/IP 发布/采样/daemon、leap-bridge transact、/api/exec 命令执行",
            "ActiveLink 实时事件 / 遥测 / 反向调用监视（只读展示）",
            "录像生命周期 /api/record（Base 接口；C11Dvr 0.1.0 仍为开发预览）",
            "授权、ADB/ADB-TN、BootAdb、logserver、fuse、DF、ACL 管理（运维/高危需确认）",
            "更新检查、H5 /debug 调试台、CarAdb 手机助手 v4.5 与完整接口索引"
    };

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean alive = true;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private LinearLayout pageBox;
    private ScrollView pageScroll;
    private TextView topOnline, topPid, topToken, overviewBody;
    private TextView consoleMeta, consoleBody;
    private final Button[] navButtons = new Button[PAGE_TITLES.length];
    private int currentPage = -1;

    // ActiveLink 监视
    private volatile ActiveLinkClient link;
    private TextView eventsView;
    private final Object eventLock = new Object();
    private final StringBuilder eventBuf = new StringBuilder();
    private final ActiveLinkClient.MessageHandler linkHandler = new ActiveLinkClient.MessageHandler() {
        @Override public void onMessage(String msg) { appendEvent(msg); }
    };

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
    // 外壳：顶栏 + 左侧导航 + 内容 + 底部请求/响应控制台
    // ══════════════════════════════════════════════════════════════

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        root.addView(buildTopBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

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
        right.addView(buildConsole(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));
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
        TextView ver = UiKit.badge(this, "v" + VERSION + " · 参考客户端 / 全接口演示", UiKit.BLUE);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(10); vlp.rightMargin = dp(12);
        bar.addView(ver, vlp);

        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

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
            @Override public void onClick(View v) { refreshInfo(); }
        });
        bar.addView(compactBtn(copyTok));
        bar.addView(compactBtn(refresh));
        return bar;
    }

    private Button compactBtn(Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        lp.rightMargin = dp(6);
        lp.bottomMargin = 0; lp.topMargin = 0;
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

        TextView h = UiKit.tv(this, "工作台导航", 10, UiKit.DIM, true, false);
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
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            lp.bottomMargin = dp(3);
            rail.addView(b, lp);
            navButtons[i] = b;
        }

        View spacer = new View(this);
        rail.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        TextView foot = UiKit.tv(this,
                "设计参考\nMaterial 3 · shadcn/ui\nGrafana · Postman\n\n只调用底座 HTTP/ActiveLink\n不含 root/DF/ADB/本地车控",
                10, UiKit.DIM, false, false);
        foot.setLineSpacing(0f, 1.2f);
        foot.setPadding(dp(6), dp(8), dp(4), dp(4));
        rail.addView(foot);
        return rail;
    }

    private View buildConsole() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF0A1020);
        panel.setPadding(dp(12), dp(6), dp(12), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.tv(this, "请求与响应控制台", 12, UiKit.FG, true, false));
        consoleMeta = UiKit.tv(this, "等待操作…", 11, UiKit.DIM, false, true);
        consoleMeta.setSingleLine(true);
        consoleMeta.setPadding(dp(10), 0, dp(8), 0);
        head.addView(consoleMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button cp = UiKit.ghostBtn(this, "复制响应", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(consoleBody.getText().toString(), "响应已复制"); }
        });
        Button cl = UiKit.ghostBtn(this, "清空", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { consoleMeta.setText("已清空"); consoleBody.setText(""); }
        });
        head.addView(compactBtn(cp));
        head.addView(compactBtn(cl));
        panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        ScrollView cs = new ScrollView(this);
        consoleBody = UiKit.tv(this, "点击任意接口按钮：这里显示 GET 路径、耗时与格式化 JSON 响应。", 11, UiKit.FG, false, true);
        consoleBody.setTextIsSelectable(true);
        consoleBody.setPadding(dp(8), dp(6), dp(8), dp(6));
        consoleBody.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        cs.addView(consoleBody);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cslp.topMargin = dp(5);
        panel.addView(cs, cslp);
        return panel;
    }

    private void selectPage(int idx) {
        if (idx < 0 || idx >= PAGE_TITLES.length) return;
        currentPage = idx;
        for (int i = 0; i < navButtons.length; i++) {
            boolean on = i == idx;
            navButtons[i].setBackground(UiKit.rounded(on ? 0xFF1D3A5C : Color.TRANSPARENT, dp(8),
                    on ? 0xFF2F6FA8 : 0, on ? 1 : 0));
            navButtons[i].setTextColor(on ? Color.WHITE : UiKit.MUTED);
            navButtons[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        overviewBody = null;
        if (idx != 4) eventsView = null;
        pageBox.removeAllViews();
        pageBox.addView(UiKit.tv(this, PAGE_TITLES[idx], 24, UiKit.FG, true, false));
        TextView sub = UiKit.tv(this, PAGE_SUBS[idx], 12, UiKit.MUTED, false, false);
        sub.setPadding(0, dp(2), 0, dp(10));
        pageBox.addView(sub);

        View page;
        switch (idx) {
            case 1: page = buildReadPage(); break;
            case 2: page = buildActionPage(); break;
            case 3: page = buildChannelPage(); break;
            case 4: page = buildLinkPage(); break;
            case 5: page = buildRecordPage(); break;
            case 6: page = buildSystemPage(); break;
            case 7: page = buildUpdatePage(); break;
            default: page = buildOverview(); break;
        }
        pageBox.addView(page);
        pageScroll.scrollTo(0, 0);
        if (idx == 0) refreshInfo();
    }

    // ══════════════════════════════════════════════════════════════
    // 公共：API 调用 / 确认 / 控制台 / 信息解析 / 工具
    // ══════════════════════════════════════════════════════════════

    private int dp(int v) { return UiKit.dp(this, v); }

    private void callApi(final String label, final String path, final long timeoutMs) {
        if (!alive) return;
        ui.post(new Runnable() { @Override public void run() {
            consoleMeta.setText("GET " + path + " · " + label + " · 请求中…");
            consoleBody.setText("…");
        }});
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            String body = null; String err = null;
            try { body = BaseClient.getApi(path, timeoutMs); }
            catch (Throwable t) { err = String.valueOf(t); }
            final long el = System.currentTimeMillis() - t0;
            final String b = body, e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (e != null) setConsole(label, path, "异常: " + e, el, false);
                else if (b == null) setConsole(label, path, "无响应（底座未运行 / 超时 / token 失败）", el, false);
                else {
                    setConsole(label, path, pretty(b), el, true);
                    if (path.startsWith("/api/info")) applyInfo(b);
                }
            }});
        }});
    }

    private void setConsole(String label, String path, String body, long elapsed, boolean ok) {
        consoleMeta.setText((ok ? "● " : "✕ ") + label + " · GET " + path + " · " + elapsed + "ms");
        consoleMeta.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
        consoleBody.setText(body);
    }

    private void confirmApi(final String title, final String msg, final String path, final long timeoutMs) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg + "\n\n请求：GET " + path + "\n\n请确认车辆处于驻车/授权研究状态。")
                .setPositiveButton("确认执行", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { callApi(title, path, timeoutMs); }
                })
                .setNegativeButton("取消", null)
                .show();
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
        if (!online) {
            topOnline.setText("● 底座离线");
            topOnline.setBackground(UiKit.pill(UiKit.RED));
            topOnline.setTextColor(UiKit.RED);
            topPid.setText("pid —");
            topToken.setText("token —");
            if (overviewBody != null) overviewBody.setText("无法连接 C11Privilege（http://127.0.0.1:8092）。\n请先安装并启动底座 com.c11.privilege；本应用仅调用 HTTP/ActiveLink，无需 root/ADB 权限。");
            return;
        }
        try {
            JSONObject jo = new JSONObject(info);
            topOnline.setText("● 底座在线");
            topOnline.setBackground(UiKit.pill(UiKit.GREEN));
            topOnline.setTextColor(UiKit.GREEN);
            topPid.setText("pid " + jo.optInt("pid", -1) + " · :" + jo.optInt("port", 8092));
            JSONObject auth = jo.optJSONObject("auth");
            String token = auth != null ? auth.optString("token", "") : "";
            topToken.setText(token.isEmpty() ? "token —"
                    : "token …" + token.substring(Math.max(0, token.length() - 4)));
            StringBuilder ch = new StringBuilder();
            JSONArray arr = jo.optJSONArray("channels");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.optJSONObject(i);
                    if (c == null) continue;
                    if (ch.length() > 0) ch.append("  ");
                    ch.append(c.optString("name", "?")).append(c.optBoolean("available", false) ? " ✓" : " ✕");
                }
            }
            if (overviewBody != null) {
                overviewBody.setText(
                        "app      " + jo.optString("app", "C11Privilege") + "\n" +
                        "pid      " + jo.optInt("pid", -1) + "    port " + jo.optInt("port", 8092)
                                + "    linkFeedPort " + jo.optInt("linkFeedPort", 18093) + "\n" +
                        "token    " + (token.isEmpty() ? "未获取" : "已自动获取（" + token.length() + " 位，右上角可复制）") + "\n" +
                        "channels " + ch + "\n" +
                        "auth     " + (auth == null ? "" : auth.optString("mode", "open") + " / " + auth.optString("day", "")) + "\n" +
                        "设计参考  Material 3 / shadcn-ui / Grafana / Postman（离线自绘，无第三方依赖）");
            }
        } catch (Throwable t) {
            if (overviewBody != null) overviewBody.setText("解析 /api/info 失败：" + t + "\n原始：" + limit(info, 800));
        }
    }

    private void copyText(String text, String toast) {
        if (text == null) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("C11CarTool", text));
            toast(toast);
        } catch (Throwable t) { toast("复制失败: " + t); }
    }

    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

    private void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Throwable t) { toast("无法打开链接：" + url); }
    }

    private Button callBtn(String text, int color, final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { callApi(text, path, timeout); }
        });
    }

    private Button ghostCallBtn(String text, int color, final String path, final long timeout) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { callApi(text, path, timeout); }
        });
    }

    private Button confirmBtn(String text, int color, final String title, final String msg,
                              final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApi(title, msg, path, timeout); }
        });
    }

    private Button jumpBtn(String text, int color, final int page) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) { selectPage(page); }
        });
    }

    private EditText ed(String hint, String val, int widthDp) { return UiKit.input(this, hint, val, widthDp); }

    private TextView lbl(String text, int color) {
        TextView t = UiKit.tv(this, text, 11, color, false, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(4); lp.bottomMargin = dp(8); lp.topMargin = dp(2);
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout card(String title, String sub, int accent) {
        return UiKit.card(this, title, sub, accent);
    }

    private void addFlow(LinearLayout card, View... views) {
        card.addView(UiKit.flow(this, views));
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

    private static String limit(String s, int n) {
        if (s == null) return "null";
        return s.length() <= n ? s : s.substring(0, n) + "\n…（已截断）";
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 0：总览
    // ══════════════════════════════════════════════════════════════

    private View buildOverview() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout hero = card("底座 · 实时概览", "只读 /api/info；统一查看连接、pid、token、通道与入口", UiKit.BLUE);
        addFlow(hero,
                callBtn("刷新 /api/info", UiKit.BLUE, "/api/info", 8000),
                jumpBtn("打开 H5 调试台", UiKit.BLUE, 7),
                jumpBtn("手机助手 v4.5", UiKit.VIOLET, 7),
                callBtn("检查更新 /api/update", UiKit.AMBER, "/api/update", 30000));
        overviewBody = UiKit.tv(this, "读取中…", 12, UiKit.FG, false, true);
        overviewBody.setPadding(dp(10), dp(8), dp(10), dp(8));
        overviewBody.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        hero.addView(overviewBody);
        page.addView(hero);

        LinearLayout nav = card("快速演示导航", "8 个页面覆盖底座全部可用 HTTP / ActiveLink 接口", UiKit.VIOLET);
        addFlow(nav,
                jumpBtn("▤ 车辆状态", UiKit.BLUE, 1),
                jumpBtn("⚡ 动作 / 车控", UiKit.AMBER, 2),
                jumpBtn("⇄ 通用通道", UiKit.GREEN, 3),
                jumpBtn("◉ ActiveLink", UiKit.VIOLET, 4),
                jumpBtn("▣ 录像 DVR", UiKit.PINK, 5),
                jumpBtn("⚙ 系统 / 诊断", UiKit.RED, 6),
                jumpBtn("⬇ 更新 / 调试", UiKit.BLUE, 7));
        page.addView(nav);

        LinearLayout map = card("全接口能力地图（演示用例清单）", "按页面分组的实际调用路径；任意接口响应显示在底部控制台", UiKit.GREEN);
        TextView mt = UiKit.tv(this,
                "① 总览：/api/info、/api/update、/debug（H5）\n" +
                "② 状态：/api/state（live / state / settings / what=turn|speed|gear|steering）\n" +
                "        /api/vehicle（自描述 + 9 个 get）、/api/car/catalog、/api/wheel\n" +
                "        /api/record、/api/acl/status|list、/api/link/status、/api/link/feed?op=status、/api/fuse、/api/boot-adb?op=status\n" +
                "③ 动作：/api/car/control（ac.power/ac.fan/ac.temperature/ac.circulation + 2 restricted）\n" +
                "        /api/state?light=r,g,b,a、/api/vehicle?set|op、/api/wheel（mode/key/test/clear）\n" +
                "④ 通道：/api/someip（native/普通 publish、collect/wheel/raw/face 采样、s_svc 自定义采样、daemon start/stop/status/snapshot/tail）\n" +
                "        /api/leap-bridge（服务列表、sync、svc/desc/code/args transact）、/api/exec\n" +
                "⑤ ActiveLink：POST /api/link/register、GET /api/link/stream(SSE)、/api/link/unregister、/api/link/status、/api/link/feed\n" +
                "⑥ DVR：/api/record（用量、dir、high/low、canrecord、clean、mark/keep、del/force）\n" +
                "⑦ 系统：/api/grant、/api/adb-tn（status/connect/disconnect/exec）、/api/boot-adb（status/enable/disable/run）\n" +
                "        /api/logserver（open/close；c11d 运行时 1630 保护）、/api/fuse、/api/fuse?reset=1、/api/df-probe、/api/df-run\n" +
                "        /api/acl（status/list/set/remove/mode/clear?observed=1）\n" +
                "⑧ 更新/调试：/api/update、H5 /debug、手机助手 Release 二维码、接口索引",
                11, UiKit.MUTED, false, true);
        mt.setLineSpacing(0f, 1.25f);
        map.addView(mt);
        page.addView(map);

        LinearLayout safety = card("调用边界与安全说明", "与底座架构一致：通用底层接口 + token/ACL/队列/审计", UiKit.AMBER);
        safety.addView(UiKit.note(this,
                "• 本应用只调用 C11Privilege HTTP API / ActiveLink；权限仅 INTERNET + ACCESS_NETWORK_STATE；不含 root/DF/ADB/Shizuku/悬浮窗/无障碍/本地车控代码。\n" +
                "• 底座不写死业务：SOME/IP、氛围灯、vehicle、leap-bridge、wheel、固定车控原语由调用方组合；全车信号/全车控由你按字典组装。\n" +
                "• 所有写/执行操作需当日 token（页面自动获取并附加）；底座统一公平锁串行 + 同签名 250ms 防抖 + 审计；本页面所有写操作再弹确认框。\n" +
                "• c11d 常驻服务可用时 /api/exec 毫秒级优先，否则自动回退 pump（首次约 15–25s）；c11d 存在时 /api/logserver close/open 返回 1630、/api/boot-adb run 返回 1631 防互杀。\n" +
                "• 请在驻车、本人/已授权车辆上使用写操作；行车中只读。", UiKit.MUTED));
        page.addView(safety);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 1：车辆状态（只读）
    // ══════════════════════════════════════════════════════════════

    private View buildReadPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout s1 = card("动态状态 & Settings.Global", "/api/state 快路径/实时快照/Settings 22 项/单项 what", UiKit.BLUE);
        addFlow(s1,
                callBtn("live 快照", UiKit.BLUE, "/api/state?source=live", 10000),
                callBtn("state ?refresh=1", UiKit.BLUE, "/api/state?refresh=1", 20000),
                callBtn("Settings 22 项", UiKit.BLUE, "/api/state?source=settings", 10000),
                callBtn("转向灯 turn", UiKit.VIOLET, "/api/state?what=turn", 10000),
                callBtn("车速 speed", UiKit.VIOLET, "/api/state?what=speed", 10000),
                callBtn("档位 gear", UiKit.VIOLET, "/api/state?what=gear", 10000),
                callBtn("方向盘 steering", UiKit.VIOLET, "/api/state?what=steering", 10000));
        s1.addView(UiKit.note(this, "示例：/api/state?what=turn|speed|gear|steering；?source=live 读取 ActiveLink 内存快照（不触发 pump）。", UiKit.MUTED));
        page.addView(s1);

        LinearLayout s2 = card("车辆信息 /api/vehicle", "自描述 + 9 个 get 方法（vin/model/location/address/audio/hwaudio/vmoslist/logenable/ktvplaying）", UiKit.GREEN);
        addFlow(s2, callBtn("自描述/全部方法", UiKit.BLUE, "/api/vehicle", 8000));
        final String[] methods = {"vin", "model", "location", "address", "audio", "hwaudio", "vmoslist", "logenable", "ktvplaying"};
        Button[] mbs = new Button[methods.length];
        for (int i = 0; i < methods.length; i++) {
            mbs[i] = callBtn(methods[i], UiKit.CARD_HI, "/api/vehicle?get=" + methods[i], 8000);
            mbs[i].setTextColor(UiKit.FG);
            mbs[i].setBackground(UiKit.rounded(UiKit.CARD_HI, dp(8), UiKit.BORDER, 1));
        }
        addFlow(s2, mbs);
        s2.addView(UiKit.note(this, "写位置/地址与系统操作见「动作 / 车控」页（需确认）。", UiKit.MUTED));
        page.addView(s2);

        LinearLayout s3 = card("固定车控目录 /api/car/catalog", "6 条固定原语：4 comfort 可写 + 2 restricted 仅登记；返回契约/编码/风险", UiKit.AMBER);
        addFlow(s3, callBtn("读取目录（6 条）", UiKit.AMBER, "/api/car/catalog", 8000));
        s3.addView(UiKit.note(this, "目录仅返回定义与标定；实际执行在「动作 / 车控」页，legacy-source 未物理标定。", UiKit.MUTED));
        page.addView(s3);

        LinearLayout s4 = card("方向盘 /api/wheel", "方向盘服务状态：mode / forwardTarget / 12 键映射", UiKit.VIOLET);
        addFlow(s4, callBtn("读取 /api/wheel", UiKit.VIOLET, "/api/wheel", 8000));
        page.addView(s4);

        LinearLayout s5 = card("录像 / ACL / ActiveLink / 系统只读", "其它模块只读入口（各详情页也有）", UiKit.PINK);
        addFlow(s5,
                callBtn("录像用量+片段", UiKit.PINK, "/api/record", 20000),
                callBtn("ACL status", UiKit.MUTED, "/api/acl/status", 8000),
                callBtn("ACL list", UiKit.MUTED, "/api/acl/list", 8000),
                callBtn("ActiveLink status", UiKit.VIOLET, "/api/link/status", 8000),
                callBtn("feed status", UiKit.VIOLET, "/api/link/feed?op=status", 8000),
                callBtn("fuse status", UiKit.RED, "/api/fuse", 8000),
                callBtn("boot-adb status", UiKit.RED, "/api/boot-adb?op=status", 8000));
        page.addView(s5);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 2：动作 / 车控（全部确认）
    // ══════════════════════════════════════════════════════════════

    private View buildActionPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("⚠ 动作/写操作需确认",
                "以下请求会真实写 Settings.Global / 灯光 / SDK / 方控映射或执行命令：仅驻车/授权研究；与底座固定车控共用公平锁 + 250ms 防抖；每次按钮都弹确认。",
                UiKit.AMBER));

        LinearLayout car = card("固定车控原语 /api/car/control",
                "4 条 comfort 可写（ac.power / ac.fan / ac.temperature / ac.circulation）+ 2 restricted（返回 1203）", UiKit.AMBER);
        addFlow(car,
                confirmBtn("空调 ON", UiKit.AMBER, "固定车控 · 空调 ON", "cmd=ac.power&state=on → strCarAirSwitch=1", "/api/car/control?cmd=ac.power&state=on", 30000),
                confirmBtn("空调 OFF", UiKit.AMBER, "固定车控 · 空调 OFF", "cmd=ac.power&state=off → strCarAirSwitch=0", "/api/car/control?cmd=ac.power&state=off", 30000),
                callBtn("读取目录", UiKit.CARD_HI, "/api/car/catalog", 8000));
        final EditText fanSpeed = ed("档位 1-7", "3", 70);
        Button fanBtn = UiKit.btn(this, "设置风量", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("固定车控 · 风量", "ac.fan speed=" + fanSpeed.getText(),
                        "/api/car/control?cmd=ac.fan&speed=" + enc(fanSpeed.getText().toString().trim()), 30000);
            }
        });
        addFlow(car, lbl("风量", UiKit.MUTED), fanSpeed, fanBtn);
        final EditText tempZone = ed("driver|passenger", "driver", 110);
        final EditText tempC = ed("16-32", "24", 60);
        Button tempBtn = UiKit.btn(this, "设置温度", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("固定车控 · 温度", "ac.temperature zone=" + tempZone.getText() + " celsius=" + tempC.getText(),
                        "/api/car/control?cmd=ac.temperature&zone=" + enc(tempZone.getText().toString().trim())
                                + "&celsius=" + enc(tempC.getText().toString().trim()), 30000);
            }
        });
        addFlow(car, lbl("温度", UiKit.MUTED), tempZone, lbl("°C", UiKit.MUTED), tempC, tempBtn);
        addFlow(car,
                confirmBtn("外循环 out", UiKit.BLUE, "固定车控 · 外循环", "ac.circulation mode=out → strCarAirInner=0", "/api/car/control?cmd=ac.circulation&mode=out", 30000),
                confirmBtn("内循环 in", UiKit.BLUE, "固定车控 · 内循环", "ac.circulation mode=in → strCarAirInner=1", "/api/car/control?cmd=ac.circulation&mode=in", 30000),
                confirmBtn("前除霜（restricted）", UiKit.RED, "固定车控 · 前除霜（受限）", "ac.defrost position=front → 预期 code=1203（仅登记/未开放）", "/api/car/control?cmd=ac.defrost&position=front&state=on", 30000),
                confirmBtn("后除霜（restricted）", UiKit.RED, "固定车控 · 后除霜（受限）", "ac.defrost position=rear → 预期 code=1203", "/api/car/control?cmd=ac.defrost&position=rear&state=on", 30000),
                confirmBtn("后视镜加热（restricted）", UiKit.RED, "固定车控 · 后视镜加热（受限）", "mirror.heat state=on → 预期 code=1203", "/api/car/control?cmd=mirror.heat&state=on", 30000));
        car.addView(UiKit.note(this, "参数严格校验：风量 1–7、温度 16–32、枚举小写；受限项只返回 1203 不会写入。", UiKit.MUTED));
        page.addView(car);

        LinearLayout light = card("通用写通道 · 氛围灯 /api/state?light",
                "GET /api/state?light=r,g,b[,a]（0–255；a 省略=0；0,0,0 关闭）", UiKit.PINK);
        final EditText lr = ed("R", "255", 56);
        final EditText lg = ed("G", "190", 56);
        final EditText lb = ed("B", "90", 56);
        final EditText la = ed("A", "0", 56);
        Button setLight = UiKit.btn(this, "发送灯光", UiKit.PINK, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String r = lr.getText().toString().trim(), g = lg.getText().toString().trim(),
                        b = lb.getText().toString().trim(), a = la.getText().toString().trim();
                confirmApi("氛围灯 · 自定义", "light=" + r + "," + g + "," + b + "," + a,
                        "/api/state?light=" + enc(r) + "," + enc(g) + "," + enc(b) + "," + enc(a), 30000);
            }
        });
        addFlow(light, lbl("rgb(a)", UiKit.MUTED), lr, lg, lb, la, setLight);
        Button[] presets = new Button[3];
        presets[0] = UiKit.btn(this, "暖白 255,190,90", UiKit.AMBER, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApi("氛围灯 · 暖白", "light=255,190,90,0", "/api/state?light=255,190,90,0", 30000); }
        });
        presets[1] = UiKit.btn(this, "冰蓝 60,170,255", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApi("氛围灯 · 冰蓝", "light=60,170,255,0", "/api/state?light=60,170,255,0", 30000); }
        });
        presets[2] = UiKit.btn(this, "关闭 0,0,0", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApi("氛围灯 · 关闭", "light=0,0,0,0", "/api/state?light=0,0,0,0", 30000); }
        });
        addFlow(light, presets);
        page.addView(light);

        LinearLayout veh = card("通用写通道 · /api/vehicle set / op",
                "写位置/地址；系统操作 logopen / logclose / ktvopen / ktvclose（走 system_sdk_service）", UiKit.GREEN);
        final EditText vKey = ed("set key", "location", 110);
        final EditText vVal = ed("value", "demo", 180);
        Button vSet = UiKit.btn(this, "写入 set", UiKit.GREEN, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String k = vKey.getText().toString().trim(), val = vVal.getText().toString().trim();
                confirmApi("vehicle · set", "set=" + k + " value=" + val,
                        "/api/vehicle?set=" + enc(k) + "&value=" + enc(val), 30000);
            }
        });
        addFlow(veh, lbl("key", UiKit.MUTED), vKey, lbl("value", UiKit.MUTED), vVal, vSet);
        addFlow(veh,
                confirmBtn("logopen", UiKit.BLUE, "vehicle · logopen", "op=logopen", "/api/vehicle?op=logopen", 30000),
                confirmBtn("logclose", UiKit.BLUE, "vehicle · logclose", "op=logclose", "/api/vehicle?op=logclose", 30000),
                confirmBtn("ktvopen", UiKit.VIOLET, "vehicle · ktvopen", "op=ktvopen", "/api/vehicle?op=ktvopen", 30000),
                confirmBtn("ktvclose", UiKit.VIOLET, "vehicle · ktvclose", "op=ktvclose", "/api/vehicle?op=ktvclose", 30000));
        page.addView(veh);

        LinearLayout wheel = card("方向盘接管 /api/wheel",
                "mode=pass|forward|custom；key=<evt>&action=launch:|media:|publish:|exec:；test / clear", UiKit.VIOLET);
        final EditText wMode = ed("mode", "pass", 80);
        final EditText wTarget = ed("target pkg(可选)", "", 170);
        Button wModeBtn = UiKit.btn(this, "应用 mode", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String m = wMode.getText().toString().trim(), t = wTarget.getText().toString().trim();
                String path = "/api/wheel?mode=" + enc(m) + (t.isEmpty() ? "" : "&target=" + enc(t));
                confirmApi("方向盘 · mode", "mode=" + m + (t.isEmpty() ? "" : " target=" + t), path, 30000);
            }
        });
        addFlow(wheel, lbl("mode", UiKit.MUTED), wMode, lbl("target", UiKit.MUTED), wTarget, wModeBtn);
        final EditText wEvt = ed("evt", "4115", 70);
        final EditText wAct = ed("action（launch:/media:/publish:/exec:）", "launch:com.c11.cartool", 280);
        Button wKeyBtn = UiKit.btn(this, "注册按键映射", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String ev = wEvt.getText().toString().trim(), act = wAct.getText().toString().trim();
                confirmApi("方向盘 · 注册映射", "key=" + ev + " action=" + act,
                        "/api/wheel?key=" + enc(ev) + "&action=" + enc(act), 30000);
            }
        });
        addFlow(wheel, lbl("evt", UiKit.MUTED), wEvt, lbl("action", UiKit.MUTED), wAct, wKeyBtn);
        addFlow(wheel,
                confirmBtn("模拟触发 evt", UiKit.AMBER, "方向盘 · 模拟触发", "test=evt（执行当前映射，可能触发动作）",
                        "/api/wheel?test=4115", 30000),
                confirmBtn("清空矩阵映射", UiKit.RED, "方向盘 · 清空映射", "clear=1 清除所有按键映射",
                        "/api/wheel?clear=1", 30000),
                callBtn("读取状态", UiKit.CARD_HI, "/api/wheel", 8000));
        wheel.addView(UiKit.note(this, "launch:pkg 唤起应用；media:play|pause|playpause|next|prev|stop；publish:svc,event,val；exec:... 高权限动作仅调试。", UiKit.MUTED));
        page.addView(wheel);
        return page;
    }

    private LinearLayout warnCard(String title, String msg, int accent) {
        LinearLayout c = card(title, null, accent);
        TextView t = UiKit.tv(this, msg, 12, accent, false, false);
        c.addView(t);
        return c;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 3：通用通道（SOME/IP / leap-bridge / exec）
    // ══════════════════════════════════════════════════════════════

    private View buildChannelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pub = card("SOME/IP 发布 /api/someip",
                "native=1（leap_someip_pub）或普通发布（service/event/value/count/targets）；高危，必须确认", UiKit.AMBER);
        final EditText nSvc = ed("svc", "36931", 68);
        final EditText nInst = ed("inst", "36932", 68);
        final EditText nGrp = ed("group", "17424", 68);
        final EditText nEvt = ed("event", "45102", 70);
        final EditText nApp = ed("app", "c11_cartool", 110);
        final EditText nVal = ed("value", "1", 70);
        final EditText nPre = ed("prestop pkg(可选)", "", 140);
        Button nativeBtn = UiKit.btn(this, "原生发布 native=1", UiKit.AMBER, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = "/api/someip?native=1&service=" + enc(nSvc.getText().toString().trim())
                        + "&instance=" + enc(nInst.getText().toString().trim())
                        + "&group=" + enc(nGrp.getText().toString().trim())
                        + "&event=" + enc(nEvt.getText().toString().trim())
                        + "&app=" + enc(nApp.getText().toString().trim())
                        + "&value=" + enc(nVal.getText().toString().trim());
                String pre = nPre.getText().toString().trim();
                if (!pre.isEmpty()) p += "&prestop=" + enc(pre);
                confirmApi("SOME/IP · 原生发布", "由调用方决定 service/event/value；请先在台架确认影响", p, 60000);
            }
        });
        addFlow(pub, lbl("svc", UiKit.MUTED), nSvc, lbl("inst", UiKit.MUTED), nInst, lbl("group", UiKit.MUTED), nGrp, lbl("event", UiKit.MUTED), nEvt);
        addFlow(pub, lbl("app", UiKit.MUTED), nApp, lbl("value", UiKit.MUTED), nVal, lbl("prestop", UiKit.MUTED), nPre, nativeBtn);

        final EditText pSvc = ed("service", "36931", 70);
        final EditText pEvt = ed("event", "45102", 70);
        final EditText pVal = ed("value", "1", 80);
        final EditText pCnt = ed("count 1-50", "1", 56);
        final EditText pTgt = ed("targets(可选)", "", 140);
        Button pubBtn = UiKit.btn(this, "普通发布", UiKit.AMBER, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = "/api/someip?service=" + enc(pSvc.getText().toString().trim())
                        + "&event=" + enc(pEvt.getText().toString().trim())
                        + "&value=" + enc(pVal.getText().toString().trim())
                        + "&count=" + enc(pCnt.getText().toString().trim());
                String t = pTgt.getText().toString().trim();
                if (!t.isEmpty()) p += "&targets=" + enc(t);
                confirmApi("SOME/IP · 普通发布", "service=" + pSvc.getText() + " event=" + pEvt.getText() + " value=" + pVal.getText(), p, 60000);
            }
        });
        addFlow(pub, lbl("service", UiKit.MUTED), pSvc, lbl("event", UiKit.MUTED), pEvt, lbl("value", UiKit.MUTED), pVal, lbl("count", UiKit.MUTED), pCnt, lbl("targets", UiKit.MUTED), pTgt, pubBtn);
        pub.addView(UiKit.note(this, "value 支持普通字符串或 hex:0A0B；native 需 pump 时可能较慢（c11d 可用时优先）。", UiKit.MUTED));
        page.addView(pub);

        LinearLayout sample = card("SOME/IP 采样 /api/someip",
                "自定义 s_svc/s_inst/s_group/s_event/seconds 或预置 collect/wheel/raw/face；只读采样", UiKit.GREEN);
        final EditText sSvc = ed("s_svc", "36931", 70);
        final EditText sInst = ed("s_inst", "36932", 70);
        final EditText sGrp = ed("s_group", "17424", 70);
        final EditText sEvt = ed("s_event（逗号分隔）", "1110", 130);
        final EditText sSec = ed("seconds 3-60", "5", 64);
        Button sampleBtn = UiKit.btn(this, "自定义采样", UiKit.GREEN, new View.OnClickListener() {
            @Override public void onClick(View v) {
                int sec = 5;
                try { sec = Integer.parseInt(sSec.getText().toString().trim()); } catch (Throwable ignored) { }
                if (sec < 3) sec = 3; if (sec > 60) sec = 60;
                String p = "/api/someip?s_svc=" + enc(sSvc.getText().toString().trim())
                        + "&s_inst=" + enc(sInst.getText().toString().trim())
                        + "&s_group=" + enc(sGrp.getText().toString().trim())
                        + "&s_event=" + enc(sEvt.getText().toString().trim())
                        + "&seconds=" + sec;
                callApi("SOME/IP · 自定义采样", p, (sec + 45) * 1000L);
            }
        });
        addFlow(sample, lbl("svc", UiKit.MUTED), sSvc, lbl("inst", UiKit.MUTED), sInst, lbl("group", UiKit.MUTED), sGrp, lbl("event", UiKit.MUTED), sEvt, lbl("秒", UiKit.MUTED), sSec, sampleBtn);
        addFlow(sample,
                callBtn("collect=6 核心采集", UiKit.GREEN, "/api/someip?collect=6", 65000),
                callBtn("wheel=8 方控采样", UiKit.GREEN, "/api/someip?wheel=8", 65000),
                callBtn("raw=1&collect=6 原始文本", UiKit.GREEN, "/api/someip?raw=1&collect=6", 65000),
                callBtn("face=5", UiKit.GREEN, "/api/someip?face=5", 65000));
        page.addView(sample);

        LinearLayout daemon = card("常驻采样 daemon /api/someip?daemon=...",
                "start preset / stop / status / snapshot / tail；preset 参考 media/wheel/nap/face/remote/icu/gps/voice/can", UiKit.VIOLET);
        final EditText preset = ed("preset", "media", 100);
        Button dStart = UiKit.btn(this, "start", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("SOME/IP daemon · start", "启动常驻采样 preset=" + preset.getText(),
                        "/api/someip?daemon=start&preset=" + enc(preset.getText().toString().trim()), 90000);
            }
        });
        final EditText dLines = ed("lines", "50", 64);
        Button dSnap = UiKit.btn(this, "snapshot", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                callApi("daemon snapshot", "/api/someip?daemon=snapshot&lines=" + enc(dLines.getText().toString().trim()), 25000);
            }
        });
        Button dTail = UiKit.btn(this, "tail", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                callApi("daemon tail", "/api/someip?daemon=tail&lines=" + enc(dLines.getText().toString().trim()), 25000);
            }
        });
        addFlow(daemon, lbl("preset", UiKit.MUTED), preset, dStart, callBtn("status", UiKit.CARD_HI, "/api/someip?daemon=status", 10000),
                lbl("lines", UiKit.MUTED), dLines, dSnap, dTail,
                confirmBtn("stop", UiKit.RED, "SOME/IP daemon · stop", "停止当前 daemon 子进程", "/api/someip?daemon=stop", 25000));
        daemon.addView(UiKit.note(this, "注意：daemon=custom 的 c11sub 旧方案曾启动后被杀（已由 c11d 常驻服务替代）；采样优先用自定义 s_svc/s_event。", UiKit.MUTED));
        page.addView(daemon);

        LinearLayout bridge = card("跨域 Binder /api/leap-bridge",
                "服务列表 / sync 存盘 / svc+desc+code+args transact；任意 Binder 调用高危，仅明确目标时使用", UiKit.RED);
        addFlow(bridge, callBtn("服务列表/自描述", UiKit.RED, "/api/leap-bridge", 10000));
        final EditText bSvc = ed("svc", "system_log_service", 150);
        final EditText bDesc = ed("desc", "", 140);
        final EditText bCode = ed("code", "1", 60);
        final EditText bArgs = ed("args e.g. 1,2", "", 120);
        Button bTx = UiKit.btn(this, "transact", UiKit.RED, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = "/api/leap-bridge?svc=" + enc(bSvc.getText().toString().trim())
                        + "&desc=" + enc(bDesc.getText().toString().trim())
                        + "&code=" + enc(bCode.getText().toString().trim());
                String a = bArgs.getText().toString().trim();
                if (!a.isEmpty()) p += "&args=" + enc(a);
                confirmApi("leap-bridge · transact", "svc/desc/code/args 由调用方负责编码与安全影响", p, 45000);
            }
        });
        addFlow(bridge, lbl("svc", UiKit.MUTED), bSvc, lbl("desc", UiKit.MUTED), bDesc, lbl("code", UiKit.MUTED), bCode, lbl("args", UiKit.MUTED), bArgs, bTx);
        final EditText bSync = ed("sync serviceName", "system_log_service", 180);
        Button bSyncBtn = UiKit.btn(this, "sync 触发日志存盘", UiKit.AMBER, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("leap-bridge · sync", "sync=" + bSync.getText(),
                        "/api/leap-bridge?sync=" + enc(bSync.getText().toString().trim()), 90000);
            }
        });
        addFlow(bridge, lbl("sync", UiKit.MUTED), bSync, bSyncBtn);
        page.addView(bridge);

        LinearLayout exec = card("通用命令执行 /api/exec",
                "c11d 可用时优先毫秒级；不可用自动回退 pump（约 15–25s）；返回 channel/exit/timeout/channelFailed", UiKit.BLUE);
        final EditText eCmd = ed("命令（sh -c）", "id", 360);
        final EditText eTmo = ed("timeoutMs", "30000", 90);
        Button execBtn = UiKit.btn(this, "执行命令", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("通用命令执行", "cmd=" + eCmd.getText() + " timeout=" + eTmo.getText() + "ms（高危）",
                        "/api/exec?cmd=" + enc(eCmd.getText().toString().trim()) + "&timeout=" + enc(eTmo.getText().toString().trim()), 120000);
            }
        });
        addFlow(exec, eCmd, eTmo, execBtn);
        addFlow(exec,
                ghostCallBtn("id", UiKit.BLUE, "/api/exec?cmd=id&timeout=15000", 60000),
                ghostCallBtn("uname -a", UiKit.BLUE, "/api/exec?cmd=" + enc("uname -a") + "&timeout=15000", 60000),
                ghostCallBtn("getprop init.svc.leap_logcat", UiKit.BLUE, "/api/exec?cmd=" + enc("getprop init.svc.leap_logcat") + "&timeout=15000", 60000),
                ghostCallBtn("ls -l /dev/c11d", UiKit.BLUE, "/api/exec?cmd=" + enc("ls -l /dev/c11d") + "&timeout=15000", 60000));
        exec.addView(UiKit.note(this, "普通命令可直接点快捷按钮（仍会确认）；timeout 上限 5 分钟；输出写入 sdcard 临时文件。", UiKit.MUTED));
        page.addView(exec);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 4：ActiveLink
    // ══════════════════════════════════════════════════════════════

    private View buildLinkPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout st = card("ActiveLink 状态", "link 状态与 feed 事件源状态（只读）", UiKit.VIOLET);
        addFlow(st,
                callBtn("link/status", UiKit.VIOLET, "/api/link/status", 8000),
                callBtn("feed?op=status", UiKit.VIOLET, "/api/link/feed?op=status", 8000));
        page.addView(st);

        LinearLayout mon = card("订阅与实时监视",
                "POST /api/link/register → GET /api/link/stream(SSE) → 停止时 /api/link/unregister；回调 onTurn 示例", UiKit.VIOLET);
        final EditText pattern = ed("edge pattern", "signal.*", 120);
        final EditText fields = ed("continuous fields（逗号）", "speed,gear,batteryVoltage,batteryCurrent,locked", 320);
        Button start = UiKit.btn(this, "开始监视", UiKit.GREEN, new View.OnClickListener() {
            @Override public void onClick(View v) {
                startMonitor(pattern.getText().toString().trim(), fields.getText().toString().trim());
            }
        });
        Button stop = UiKit.btn(this, "停止监视", UiKit.RED, new View.OnClickListener() {
            @Override public void onClick(View v) { stopMonitor(); }
        });
        addFlow(mon, lbl("edge", UiKit.MUTED), pattern, lbl("telemetry.vehicle 字段", UiKit.MUTED), fields, start, stop);
        eventsView = UiKit.tv(this, eventBuf.length() > 0 ? eventBuf.toString()
                        : "尚未开始监视。\n点击「开始监视」后：signal.* 边沿 + telemetry.vehicle 持续遥测 + onTurn 回调事件会实时显示在这里。\n注意：仅展示信号，不发送任何车辆控制；首次注册会自动后台启动 leap_link（约 20s），完备数据依赖 ECU 唤醒。",
                11, UiKit.FG, false, true);
        eventsView.setPadding(dp(10), dp(8), dp(10), dp(8));
        eventsView.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        mon.addView(eventsView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        page.addView(mon);

        LinearLayout api = card("ActiveLink 协议接口索引", "经由 ActiveLinkClient 或直接 HTTP/SSE 调用；所有 /api/link/* 强制 token", UiKit.BLUE);
        api.addView(UiKit.note(this,
                "• POST /api/link/register      注册客户端（token/appId/clientName/clientVersion/订阅计划）\n" +
                "• GET  /api/link/stream        SSE 长连接（After hello/event/telemetry/overflow/control）\n" +
                "• POST /api/link/unregister    注销（或由开始/停止按钮自动处理）\n" +
                "• GET  /api/link/status        当前会话/统计\n" +
                "• GET  /api/link/feed?op=status|start|stop  底层事件源（leap_link）状态\n" +
                "• POST /api/link/reply         反向调用回复（需要反向 invoke 事件配合；本演示未触发）", UiKit.MUTED));
        page.addView(api);
        return page;
    }

    private void startMonitor(String pattern, String fieldsCsv) {
        if (link != null) { appendEvent("monitor already running"); return; }
        final String pat = pattern == null || pattern.trim().isEmpty() ? "signal.*" : pattern.trim();
        final String[] fs;
        String csv = fieldsCsv == null ? "" : fieldsCsv.trim();
        if (csv.isEmpty()) fs = new String[]{"speed", "gear", "batteryVoltage", "batteryCurrent", "locked"};
        else {
            String[] raw = csv.split(",");
            java.util.ArrayList<String> list = new java.util.ArrayList<String>();
            for (String s : raw) { String t = s.trim(); if (!t.isEmpty()) list.add(t); }
            fs = list.toArray(new String[0]);
        }
        appendEvent("正在启动监视：edge=" + pat + " fields=" + csv);
        bg.execute(new Runnable() { @Override public void run() {
            try {
                String token = BaseClient.currentToken();
                if (token == null || token.isEmpty()) { appendEvent("无法获取今日 token（底座未运行？）"); return; }
                synchronized (eventLock) { eventBuf.setLength(0); }
                ui.post(new Runnable() { @Override public void run() { if (eventsView != null) eventsView.setText(""); }});
                ActiveLinkClient c = new ActiveLinkClient(
                        BaseClient.BASE, token, "com.c11.cartool",
                        "C11 CarTool 参考客户端 / 演示工作台", VERSION, linkHandler);
                c.subscribeEdge(pat);
                if (fs.length > 0) c.subscribeContinuous("telemetry.vehicle", 2, fs);
                c.callback("onTurn", "signal.turn");
                link = c;
                c.start();
                appendEvent("monitor started：register + SSE；首次注册会自动后台启动 leap_link（约 20s）");
            } catch (Throwable t) {
                appendEvent("startMonitor error: " + t);
            }
        }});
    }

    private void stopMonitor() {
        final ActiveLinkClient l = link;
        link = null;
        if (l != null) {
            bg.execute(new Runnable() { @Override public void run() {
                try { l.stop(); } catch (Throwable ignored) { }
                appendEvent("monitor stopped（unregister）");
            }});
        } else appendEvent("monitor not running");
    }

    private void appendEvent(String msg) {
        if (!alive) return;
        String line = clock.format(new Date()) + "  " + (msg == null ? "" : msg);
        if (line.length() > 900) line = line.substring(0, 900) + "…";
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
    // 页面 5：录像 DVR
    // ══════════════════════════════════════════════════════════════

    private View buildRecordPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("录像模块边界", "C11Dvr 0.1.0 仍为开发预览（M2/M3/M4/哨兵状态机未完成），本页仅演示底座 /api/record 生命周期接口；清理/删除会真实删除录像片段，全部需确认。", UiKit.AMBER));

        LinearLayout q = card("录像查询 /api/record", "用量/片段列表、能否继续录（会尝试自动清理）", UiKit.PINK);
        addFlow(q,
                callBtn("读取用量+片段", UiKit.PINK, "/api/record", 20000),
                callBtn("能否继续录 canrecord=1", UiKit.BLUE, "/api/record?canrecord=1", 35000),
                confirmBtn("手动清理 clean=1", UiKit.RED, "录像 · 手动清理", "按低水位清理旧片段（重要片段保留）", "/api/record?clean=1", 35000));
        page.addView(q);

        LinearLayout cfg = card("目录与水位", "dir=<路径>；high/low=<水位百分比/字节策略以底座实现为准>", UiKit.BLUE);
        final EditText rDir = ed("录像目录", "/sdcard/Movies/C11Dvr", 280);
        Button dirBtn = UiKit.btn(this, "设置目录", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("录像 · 设置目录", "dir=" + rDir.getText(),
                        "/api/record?dir=" + enc(rDir.getText().toString().trim()), 30000);
            }
        });
        addFlow(cfg, lbl("dir", UiKit.MUTED), rDir, dirBtn);
        final EditText rHigh = ed("high", "90", 64);
        final EditText rLow = ed("low", "70", 64);
        Button waterBtn = UiKit.btn(this, "设置水位", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("录像 · 设置水位", "high=" + rHigh.getText() + " low=" + rLow.getText(),
                        "/api/record?high=" + enc(rHigh.getText().toString().trim()) + "&low=" + enc(rLow.getText().toString().trim()), 30000);
            }
        });
        addFlow(cfg, lbl("high", UiKit.MUTED), rHigh, lbl("low", UiKit.MUTED), rLow, waterBtn);
        page.addView(cfg);

        LinearLayout mark = card("片段标记 / 删除", "mark=<片段名>&keep=1|0；del=<片段名>&force=1；建议先读取片段列表确认名称", UiKit.RED);
        final EditText clip = ed("片段名", "", 260);
        addFlow(mark, lbl("clip", UiKit.MUTED), clip);
        addFlow(mark,
                clipAction("标记重要 keep=1", UiKit.AMBER, clip, "/api/record?mark=", "&keep=1", "标记重要（重要片段永不自动删除）"),
                clipAction("取消重要 keep=0", UiKit.BLUE, clip, "/api/record?mark=", "&keep=0", "取消重要标记"),
                clipAction("强制删除 force=1", UiKit.RED, clip, "/api/record?del=", "&force=1", "强制删除片段（不可恢复，高危险）"));
        page.addView(mark);
        return page;
    }

    private Button clipAction(String text, int color, final EditText clip, final String prefix,
                              final String suffix, final String warn) {
        return UiKit.btn(this, text, color, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String c = clip.getText().toString().trim();
                if (c.isEmpty()) { toast("请先填写片段名"); return; }
                confirmApi("录像 · " + text, warn + "；clip=" + c, prefix + enc(c) + suffix, 30000);
            }
        });
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 6：系统 / 诊断
    // ══════════════════════════════════════════════════════════════

    private View buildSystemPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(warnCard("运维/高危接口区",
                "本页包含提权/ADB/BootAdb/logserver/fuse/DF/ACL 管理；与普通只读演示不同，可能改变系统状态或中断 c11d/pump。全部操作弹确认；c11d 运行时 logserver close/open 返回 1630、BootAdb run 返回 1631（互斥保护）。", UiKit.RED));

        LinearLayout adb = card("授权 / ADB-TN", "/api/grant 与 /api/adb-tn status|connect|disconnect|exec", UiKit.BLUE);
        final EditText gPkg = ed("pkg", "com.c11.privilege", 170);
        final EditText gWhat = ed("what(nl,overlay,secure)", "secure", 140);
        Button grantBtn = UiKit.btn(this, "申请授权 grant", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("授权 · /api/grant", "pkg=" + gPkg.getText() + " what=" + gWhat.getText(),
                        "/api/grant?pkg=" + enc(gPkg.getText().toString().trim()) + "&what=" + enc(gWhat.getText().toString().trim()), 90000);
            }
        });
        addFlow(adb, lbl("pkg", UiKit.MUTED), gPkg, lbl("what", UiKit.MUTED), gWhat, grantBtn);
        addFlow(adb,
                callBtn("adb-tn status", UiKit.BLUE, "/api/adb-tn", 10000),
                ghostCallBtn("connect(op=connect)", UiKit.BLUE, "/api/adb-tn?op=connect", 20000),
                ghostCallBtn("disconnect", UiKit.BLUE, "/api/adb-tn?op=disconnect", 20000));
        final EditText aExec = ed("adb exec", "id", 180);
        Button aExecBtn = UiKit.btn(this, "adb-tn 执行", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("ADB-TN · exec", "执行 " + aExec.getText(),
                        "/api/adb-tn?exec=" + enc(aExec.getText().toString().trim()) + "&timeout=15000", 30000);
            }
        });
        addFlow(adb, lbl("exec", UiKit.MUTED), aExec, aExecBtn);
        page.addView(adb);

        LinearLayout boot = card("BootAdb / logserver", "开机快速 ADB 开关/运行；日志服务 close/open；注意互斥保护", UiKit.AMBER);
        addFlow(boot,
                callBtn("boot-adb status", UiKit.BLUE, "/api/boot-adb?op=status", 8000),
                confirmBtn("boot-adb enable", UiKit.AMBER, "BootAdb · enable", "开启开机快速 ADB（默认每开机尝试启用 wifiadb）", "/api/boot-adb?op=enable", 15000),
                confirmBtn("boot-adb disable", UiKit.BLUE, "BootAdb · disable", "关闭开机快速 ADB", "/api/boot-adb?op=disable", 15000),
                confirmBtn("boot-adb run", UiKit.RED, "BootAdb · run", "立即执行 BootAdb pump（c11d 运行时会 1631 阻止）", "/api/boot-adb?op=run", 60000),
                confirmBtn("logserver close", UiKit.RED, "logserver · close", "关闭 leap_logcat（c11d 运行时 1630 阻止）", "/api/logserver?op=close", 30000),
                confirmBtn("logserver open", UiKit.BLUE, "logserver · open", "打开 leap_logcat（c11d 运行时 1630 阻止）", "/api/logserver?op=open", 30000));
        page.addView(boot);

        LinearLayout fuse = card("Fuse / DF 工具", "熔断状态与复位；DF probe/run 高危诊断（不用于日常）", UiKit.RED);
        addFlow(fuse,
                callBtn("fuse status", UiKit.BLUE, "/api/fuse", 8000),
                confirmBtn("fuse reset=1", UiKit.RED, "Fuse · reset", "复位熔断状态", "/api/fuse?reset=1", 10000),
                callBtn("df-probe", UiKit.AMBER, "/api/df-probe", 30000),
                confirmBtn("df-run(高危)", UiKit.RED, "DF · run", "执行 DF 注入/提权流程；仅明确研究与台架风险自担", "/api/df-run", 90000));
        page.addView(fuse);

        LinearLayout acl = card("ACL 管理 /api/acl",
                "status/list/set/remove/mode/clear；state=allow|deny|observed；mode=observe|enforce；default-allow 阶段", UiKit.VIOLET);
        addFlow(acl,
                callBtn("status", UiKit.VIOLET, "/api/acl/status", 8000),
                callBtn("list", UiKit.VIOLET, "/api/acl/list", 8000),
                confirmBtn("mode=observe", UiKit.BLUE, "ACL · observe", "只记录不拦截", "/api/acl/mode?value=observe", 10000),
                confirmBtn("mode=enforce", UiKit.AMBER, "ACL · enforce", "仅显式 deny 拦截（未知仍允许）", "/api/acl/mode?value=enforce", 10000),
                confirmBtn("clear observed", UiKit.RED, "ACL · clear observed", "清除全部 observed 条目（保留 allow/deny）", "/api/acl/clear?observed=1", 10000));
        final EditText cClient = ed("client", "com.c11.cartool", 150);
        final EditText cCap = ed("capability", "/api/state", 120);
        final EditText cState = ed("state allow|deny|observed", "allow", 150);
        Button aclSet = UiKit.btn(this, "set 条目", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("ACL · set", "client=" + cClient.getText() + " cap=" + cCap.getText() + " state=" + cState.getText(),
                        "/api/acl/set?client=" + enc(cClient.getText().toString().trim())
                                + "&capability=" + enc(cCap.getText().toString().trim())
                                + "&state=" + enc(cState.getText().toString().trim()), 10000);
            }
        });
        Button aclRm = UiKit.btn(this, "remove 条目", UiKit.RED, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmApi("ACL · remove", "client=" + cClient.getText() + " cap=" + cCap.getText(),
                        "/api/acl/remove?client=" + enc(cClient.getText().toString().trim())
                                + "&capability=" + enc(cCap.getText().toString().trim()), 10000);
            }
        });
        addFlow(acl, lbl("client", UiKit.MUTED), cClient, lbl("cap", UiKit.MUTED), cCap, lbl("state", UiKit.MUTED), cState, aclSet, aclRm);
        page.addView(acl);
        return page;
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 7：更新 / 调试
    // ══════════════════════════════════════════════════════════════

    private View buildUpdatePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout upd = card("更新中心 /api/update 与入口",
                "检查 GitHub/Gitee Release；底座内置更新中心左上角有手机助手推荐卡片/二维码", UiKit.BLUE);
        addFlow(upd,
                callBtn("检查更新 /api/update", UiKit.BLUE, "/api/update", 30000));
        Button openBase = UiKit.ghostBtn(this, "打开 C11Privilege 底座 App", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent i = getPackageManager().getLaunchIntentForPackage("com.c11.privilege");
                    if (i == null) { toast("未安装底座 com.c11.privilege"); return; }
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable t) { toast("无法打开底座: " + t); }
            }
        });
        Button openDebug = UiKit.ghostBtn(this, "打开 H5 调试台（WebView）", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, DebugWebActivity.class)); }
        });
        addFlow(upd, openDebug, openBase);
        upd.addView(UiKit.note(this, "底座更新中心：C11Privilege → 更新中心；本应用仅调用 /api/update 只读检查。H5 /debug 由底座同源托管，WebView 加载 http://127.0.0.1:8092/debug。", UiKit.MUTED));
        page.addView(upd);

        LinearLayout install = card("一键安装 /api/install（底座统一安装引擎）",
                "更新/首次安装：pm --install-reason 64 → pm -r/升级 → shellinstall.dex(0x40) → 系统确认兜底；支持 .apk/.apk.1/.apk.1.1", UiKit.GREEN);
        final EditText iPath = ed("APK 路径（/sdcard/...apk[.1[.1]]）", "/sdcard/Download/app.apk", 360);
        final EditText iMode = ed("mode auto|upgrade|first|pm|adb|shell|system", "auto", 220);
        Button iStart = UiKit.btn(this, "一键安装（异步）", UiKit.GREEN, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = iPath.getText().toString().trim(), m = iMode.getText().toString().trim();
                if (p.isEmpty()) { toast("请填写 APK 路径"); return; }
                confirmApi("一键安装 · /api/install", "path=" + p + "\nmode=" + m + "\n将由底座后台安装，每 3 秒 Toast 进度 + 通知栏；需要时可回退系统安装器确认。",
                        "/api/install?op=start&path=" + enc(p) + "&mode=" + enc(m), 20000);
            }
        });
        addFlow(install, lbl("path", UiKit.MUTED), iPath, lbl("mode", UiKit.MUTED), iMode, iStart);
        addFlow(install,
                callBtn("安装状态 op=status", UiKit.BLUE, "/api/install?op=status", 10000),
                callBtn("可用模式 op=modes", UiKit.BLUE, "/api/install?op=modes", 10000));
        install.addView(UiKit.note(this,
                "更新中心已接入同一引擎：下载校验后自动安装（静默优先，失败回退系统确认）。\n" +
                "文件关联：底座 InstallActivity 接收 .apk/.apk.1/.apk.1.1（VIEW content://|file://）后后台自动安装；手机助手也可双模式安装。\n" +
                "防杀：底座 PrivilegeService 前台常驻通知（1001）；安装期间通知栏 1002 显示进度，每 3 秒 Toast 心跳，结束自动清除。", UiKit.MUTED));
        page.addView(install);

        LinearLayout phone = card("推荐手机助手 · CarAdb v4.5", "手机端安装/白名单/Dock 快捷功能；GitHub Release 直连", UiKit.VIOLET);
        LinearLayout prow = new LinearLayout(this);
        prow.setOrientation(LinearLayout.HORIZONTAL);
        prow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView qr = new ImageView(this);
        try {
            qr.setImageBitmap(BitmapFactory.decodeStream(getAssets().open("phone_assistant_qr.png")));
        } catch (Throwable ignored) { }
        qr.setAdjustViewBounds(true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(116), dp(116));
        qlp.rightMargin = dp(12); qlp.topMargin = dp(8);
        prow.addView(qr, qlp);
        LinearLayout pcol = new LinearLayout(this);
        pcol.setOrientation(LinearLayout.VERTICAL);
        TextView pt = UiKit.tv(this, "CarAdb 车机助手 v4.5（com.car.adb）", 15, UiKit.FG, true, false);
        pcol.addView(pt);
        pcol.addView(UiKit.tv(this, "扫码或点按钮下载 APK（GitHub Release 直连）；支持 installReason 64 / shellinstall.dex 双模式安装；内置底座 APK 与 arm64 adb bundle。", 11, UiKit.MUTED, false, false));
        Button dl = UiKit.btn(this, "下载手机助手 APK", UiKit.VIOLET, new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(PHONE_ASSISTANT_URL); }
        });
        addFlow(pcol, dl);
        prow.addView(pcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        phone.addView(prow);
        page.addView(phone);

        LinearLayout idx = card("全接口演示覆盖索引", "本演示程序所有页面覆盖的接口（完整练习底座可用能力）", UiKit.GREEN);
        idx.addView(UiKit.note(this,
                "✔ /api/info                        总览 / 顶栏刷新\n" +
                "✔ /api/state                       live / state / settings / what=turn|speed|gear|steering / ?light 写\n" +
                "✔ /api/vehicle                     自描述 + 9 get / set location|address / op logopen|logclose|ktvopen|ktvclose\n" +
                "✔ /api/car/catalog, /api/car/control  6 条固定原语（4 comfort + 2 restricted）\n" +
                "✔ /api/wheel                       status / mode / key / test / clear\n" +
                "✔ /api/someip                      native publish / normal publish / collect|wheel|raw|face / 自定义 s_svc.. / daemon start|stop|status|snapshot|tail\n" +
                "✔ /api/leap-bridge                 服务列表 / sync / svc|desc|code|args transact\n" +
                "✔ /api/exec                        通用命令执行（c11d 优先 / pump 回退）\n" +
                "✔ /api/link/*                      register / stream(SSE) / unregister / status / feed / reply 说明（原生 ActiveLinkClient）\n" +
                "✔ /api/record                      用量/片段 / dir / water / canrecord / clean / mark / del\n" +
                "✔ /api/grant, /api/adb-tn          grant / status / connect / disconnect / exec\n" +
                "✔ /api/boot-adb, /api/logserver    status / enable / disable / run；open / close（互斥保护）\n" +
                "✔ /api/fuse, /api/df-probe, /api/df-run  熔断 + DF 诊断/高危\n" +
                "✔ /api/acl/*                       status / list / set / remove / mode / clear observed\n" +
                "✔ /api/update, /debug (WebView)    更新检查 + H5 调试台\n" +
                "✔ /api/install                     一键安装（.apk/.apk.1/.apk.1.1；auto/upgrade/first/pm/adb/shell/system；op=status/modes）\n" +
                "✔ 手机助手 v4.5 Release 二维码 / 下载直连", UiKit.MUTED));
        page.addView(idx);

        LinearLayout about = card("关于 C11CarTool", "四套件之一：官方参考客户端 / 演示工作台", UiKit.BLUE);
        about.addView(UiKit.note(this,
                "版本：" + VERSION + "（versionCode 66）· 老 debug 签名发布候选\n" +
                "权限：仅 INTERNET + ACCESS_NETWORK_STATE；无 root / DF / ADB / Shizuku / 悬浮窗 / 无障碍 / 本地车控代码。\n" +
                "依赖：仅底座 HTTP http://127.0.0.1:8092 + ActiveLink Feed http://127.0.0.1:18093；不直连 c11d，不持有底座 token 之外的凭证。\n" +
                "界面参考：Material 3 Navigation Rail/Card/Badge、shadcn/ui + Tailwind 深色调色板、Grafana/Home Assistant 仪表盘、Postman/Insomnia 控制台。\n" +
                "完整接口说明：docs/PHONE_ASSISTANT.md / docs/releases/C11CarTool-v0.5.0-rc.1.md / docs/reference/*。", UiKit.MUTED));
        page.addView(about);
        return page;
    }
}
