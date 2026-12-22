package com.c11.cartool;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.c11.base.BaseClient;
import com.c11.linkclient.ActiveLinkClient;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * C11CarTool 重构版 —— C11Privilege 官方参考客户端 / 底座能力演示工作台。
 *
 * <p>设计约束（2026-12-18 重构）：</p>
 * <ul>
 *   <li><b>只调用底座 HTTP API / ActiveLink</b>；不包含 root/DF/ADB/Shizuku/悬浮窗/无障碍/多通道车控等本地权限实现；</li>
 *   <li>默认只读演示：底座状态、动态状态、实时快照、Settings 22、ACL 调用方列表、ActiveLink 事件监视；</li>
 *   <li>任何写操作/车控都留给底座固定 API（后续带 token/白名单/风险分级），本页不提供危险按钮；</li>
 *   <li>token 由 BaseClient 自动从 /api/info 获取；ActiveLinkClient 从 BaseClient.currentToken() 取。</li>
 * </ul>
 */
public final class MainActivity extends Activity {
    private static final int BG = Color.rgb(12, 16, 28);
    private static final int CARD = Color.rgb(24, 32, 50);
    private static final int FG = Color.rgb(230, 236, 248);
    private static final int MUTED = Color.rgb(142, 158, 184);
    private static final int ACCENT = Color.rgb(96, 190, 255);
    private static final int WARN = Color.rgb(255, 196, 96);
    private static final int MAX_EVENT_CHARS = 12000;

    private TextView statusView;
    private TextView stateView;
    private TextView settingsView;
    private TextView aclView;
    private TextView capView;
    private TextView eventsView;
    private Button refreshBtn;
    private Button startBtn;
    private Button stopBtn;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Object eventLock = new Object();
    private final StringBuilder eventBuf = new StringBuilder();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private volatile ActiveLinkClient link;
    private volatile boolean alive = true;

    private final ActiveLinkClient.MessageHandler linkHandler = new ActiveLinkClient.MessageHandler() {
        @Override public void onMessage(String msg) {
            appendEvent(msg);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        refreshAll();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        ActiveLinkClient l = link;
        link = null;
        if (l != null) {
            try { l.stop(); } catch (Throwable ignored) { }
        }
        bg.shutdownNow();
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private TextView label(String text, int sizeSp, int color, boolean bold, boolean mono) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        if (mono) t.setTypeface(Typeface.MONOSPACE);
        t.setLineSpacing(0f, 1.15f);
        t.setTextIsSelectable(true);
        return t;
    }

    private LinearLayout card(String title, TextView body) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(CARD);
        c.setPadding(dp(14), dp(10), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        c.addView(label(title, 14, ACCENT, true, false));
        body.setTextSize(12);
        body.setTextColor(FG);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setPadding(0, dp(6), 0, 0);
        c.addView(body);
        return c;
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(16), dp(20), dp(20));
        scroll.addView(root);

        TextView title = label("C11 CarTool · 参考客户端 / 底座工作台", 24, FG, true, false);
        root.addView(title);
        TextView sub = label("重构版只调用 C11Privilege HTTP API / ActiveLink；不含 root/DF/ADB/Shizuku/本地车控代码。默认只读演示，写操作由底座固定 API 后续统一提供。", 13, MUTED, false, false);
        sub.setPadding(0, dp(4), 0, dp(12));
        root.addView(sub);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.setPadding(0, 0, 0, dp(12));
        refreshBtn = makeButton("刷新全部（只读）");
        startBtn = makeButton("开始 ActiveLink 监视");
        stopBtn = makeButton("停止监视");
        buttons.addView(refreshBtn, weighted());
        buttons.addView(startBtn, weightedWithMargin(dp(8)));
        buttons.addView(stopBtn, weighted());
        root.addView(buttons);

        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshAll(); }
        });
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startMonitor(); }
        });
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopMonitor(); }
        });

        // [2026-12-22] H5 调试台入口：由底座同源托管 /debug（不把协议测试脚本塞进 CarTool Java）
        Button debugBtn = makeButton("打开 H5 调试台（WebView · 底座 /debug）");
        LinearLayout.LayoutParams dbgLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dbgLp.bottomMargin = dp(12);
        root.addView(debugBtn, dbgLp);
        debugBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DebugWebActivity.class));
            }
        });

        statusView = new TextView(this);
        stateView = new TextView(this);
        settingsView = new TextView(this);
        aclView = new TextView(this);
        capView = new TextView(this);
        eventsView = new TextView(this);
        root.addView(card("底座连接 / token 状态", statusView));
        root.addView(card("动态状态：/api/state（快路径）与 /api/state?source=live 快照", stateView));
        root.addView(card("Settings.Global 22 项（只读）", settingsView));
        root.addView(card("ACL 调用方能力列表 / ActiveLink 事件源状态（只读）", aclView));
        root.addView(card("车辆能力 / 固定车控目录 / 方向盘状态（只读：/api/vehicle + /api/car/catalog + /api/wheel）", capView));
        root.addView(card("ActiveLink 实时事件 / 遥测 / 反向调用监视（只读）", eventsView));

        statusView.setText("点击「刷新全部」开始。");
        stateView.setText("—");
        settingsView.setText("—");
        aclView.setText("—");
        capView.setText("—");
        eventsView.setText("尚未开始监视。\n注册 ActiveLink 会在底座后台自动启动 leap_link（首次约 20s）；完备数据依赖车辆 ECU 唤醒状态。\n仅展示信号，不发送任何车辆控制。");
        return scroll;
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.rgb(40, 72, 120));
        b.setTextColor(Color.WHITE);
        return b;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private LinearLayout.LayoutParams weightedWithMargin(int leftMargin) {
        LinearLayout.LayoutParams lp = weighted();
        lp.leftMargin = leftMargin;
        return lp;
    }

    private void setView(final TextView view, final String text) {
        if (view == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (!alive) return;
                view.setText(text);
            }
        });
    }

    private void refreshAll() {
        if (!alive) return;
        btnEnabled(refreshBtn, false);
        setView(statusView, "刷新中…");
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    String info = BaseClient.info();
                    if (info == null || !info.contains("\"success\":true")) {
                        setView(statusView, "底座未响应（127.0.0.1:8092）。\n请先安装并启动 C11Privilege（com.c11.privilege）。");
                        setView(stateView, "—");
                        setView(settingsView, "—");
                        setView(aclView, "—");
                        setView(capView, "—");
                        return;
                    }
                    String token = BaseClient.currentToken();
                    StringBuilder st = new StringBuilder();
                    st.append("在线 ✓  app=").append(BaseClient.jsonStr(info, "app"))
                            .append("  pid=").append(BaseClient.jsonNum(info, "pid", 0))
                            .append("  port=").append(BaseClient.jsonNum(info, "port", 0))
                            .append("  linkFeedPort=").append(BaseClient.jsonNum(info, "linkFeedPort", 0))
                            .append("\n今日 token: ").append(token == null ? "未获取" : "已获取（" + token.length() + " 位，已缓存供请求自动附带，不显示明文）")
                            .append("\nX-C11-Client: com.c11.cartool")
                            .append("\nendpoints: link=").append(info.contains("\"link\""))
                            .append(" linkFeed=").append(info.contains("\"linkFeed\""))
                            .append(" acl=").append(info.contains("\"acl\""))
                            .append("\n本应用无 root/DF/ADB/Shizuku 代码；仅 HTTP + ActiveLink。");
                    setView(statusView, st.toString());

                    // 动态状态：先读 live 快照（不触发 pump），再读 /api/state（若 daemon 运行则快路径；否则回退慢采样）
                    String live = BaseClient.liveState();
                    String state = BaseClient.state(null, false);
                    StringBuilder ss = new StringBuilder();
                    ss.append("live 快照 /api/state?source=live:\n").append(limit(live, 1800))
                            .append("\n\n/api/state（快路径或回退采样）:\n").append(limit(state, 1600));
                    setView(stateView, ss.toString());

                    String settings = BaseClient.settings();
                    setView(settingsView, limit(settings, 2200));

                    String acl = BaseClient.aclList();
                    String feed = BaseClient.feedStatus();
                    StringBuilder sa = new StringBuilder();
                    sa.append("ACL 列表 /api/acl/list（仅观察，默认全部允许）:\n").append(limit(acl, 2600))
                            .append("\n\nActiveLink 事件源 /api/link/feed?op=status:\n").append(limit(feed, 1200));
                    setView(aclView, sa.toString());

                    // [2026-12-22] 原生演示：车辆能力只读查询（vehicle 自描述 / car catalog / wheel 状态）
                    String veh = BaseClient.vehicleInfo();
                    String cat = BaseClient.carCatalog();
                    String wh = BaseClient.wheelInfo();
                    StringBuilder sc = new StringBuilder();
                    sc.append("/api/vehicle（自描述 + 当前 get 值）:\n").append(limit(veh, 2200))
                            .append("\n\n/api/car/catalog（固定 6 条受控车控原语）:\n").append(limit(cat, 2200))
                            .append("\n\n/api/wheel（方向盘服务状态）:\n").append(limit(wh, 1200));
                    setView(capView, sc.toString());
                } catch (Throwable t) {
                    setView(statusView, "刷新异常: " + t);
                } finally {
                    btnEnabled(refreshBtn, true);
                }
            }
        });
    }

    private void startMonitor() {
        if (link != null) {
            appendEvent("monitor already running");
            return;
        }
        btnEnabled(startBtn, false);
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    String token = BaseClient.currentToken();
                    if (token == null || token.isEmpty()) {
                        appendEvent("无法获取今日 token（底座未运行？）");
                        btnEnabled(startBtn, true);
                        return;
                    }
                    synchronized (eventLock) { eventBuf.setLength(0); }
                    setView(eventsView, "");
                    ActiveLinkClient c = new ActiveLinkClient(
                            BaseClient.BASE, token, "com.c11.cartool",
                            "C11 CarTool 参考客户端", "0.4.0-ref1", linkHandler);
                    c.subscribeEdge("signal.*");
                    c.subscribeContinuous("telemetry.vehicle", 2, "speed", "gear",
                            "batteryVoltage", "batteryCurrent", "locked");
                    c.callback("onTurn", "signal.turn");
                    link = c;
                    c.start();
                    appendEvent("monitor started: register + SSE；首次注册会自动后台启动 leap_link（约 20s）");
                } catch (Throwable t) {
                    appendEvent("startMonitor error: " + t);
                } finally {
                    btnEnabled(startBtn, true);
                }
            }
        });
    }

    private void stopMonitor() {
        ActiveLinkClient l = link;
        link = null;
        if (l != null) {
            try { l.stop(); } catch (Throwable ignored) { }
            appendEvent("monitor stopped");
        } else {
            appendEvent("monitor not running");
        }
    }

    private void btnEnabled(final Button b, final boolean on) {
        if (b == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() { if (alive && b != null) b.setEnabled(on); }
        });
    }

    private void appendEvent(String msg) {
        if (!alive) return;
        String line = clock.format(new Date()) + " " + (msg == null ? "" : msg);
        if (line.length() > 600) line = line.substring(0, 600) + "…";
        String snapshot;
        synchronized (eventLock) {
            eventBuf.append(line).append('\n');
            if (eventBuf.length() > MAX_EVENT_CHARS) {
                eventBuf.delete(0, eventBuf.length() - MAX_EVENT_CHARS);
            }
            snapshot = eventBuf.toString();
        }
        setView(eventsView, snapshot);
    }

    private static String limit(String s, int n) {
        if (s == null) return "null";
        return s.length() <= n ? s : s.substring(0, n) + "\n…（已截断）";
    }
}
