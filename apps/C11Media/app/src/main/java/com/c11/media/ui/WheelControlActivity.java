package com.c11.media.ui;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.Toast;

import com.c11.media.base.MediaBase;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 方控接管配置页（[v2.0.0]）。
 *
 * <h2>设计原则</h2>
 * <p><b>本应用不订阅 SOME/IP、不执行按键动作</b> —— 全部交给底座
 * {@code /api/wheel}。本页只做两件事：</p>
 * <ol>
 *   <li>让用户选接管模式（旁听 / 转发 / 自定义）</li>
 *   <li>让用户给 12 个按键绑动作</li>
 * </ol>
 *
 * <h2>三种模式</h2>
 * <ul>
 *   <li><b>pass</b> —— 只旁听，原厂照常响应。适合"想知道按了什么"</li>
 *   <li><b>forward</b> —— 转发给指定 App（比如把方控交给音乐播放器）</li>
 *   <li><b>custom</b> —— 按键执行自定义动作（唤起 App / 媒体键 / 车控）</li>
 * </ul>
 */
public class WheelControlActivity extends Activity {

    private static final String TAG = "WheelUI";

    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout keyListBox;
    private TextView modeText;
    private TextView statusText;
    private Button modePassBtn;
    private Button modeForwardBtn;
    private Button modeCustomBtn;

    private static final int BG       = 0xFF0E1116;
    private static final int CARD_BG  = 0xFF161B22;
    private static final int TEXT     = 0xFFE6EDF3;
    private static final int TEXT_DIM = 0xFF8B949E;
    private static final int GREEN    = 0xFF3FB950;
    private static final int RED      = 0xFFF85149;
    private static final int BLUE     = 0xFF58A6FF;
    private static final int YELLOW   = 0xFFD29922;

    /** 可选动作预设（供选择对话框） */
    private static final String[] ACTION_PRESETS = {
            "（清除绑定）",
            "media:playpause      播放/暂停",
            "media:next           下一曲",
            "media:prev           上一曲",
            "media:play           播放",
            "media:pause          暂停",
            "launch:com.c11.media            唤起本应用",
            "launch:com.leapmotor.multimedia 唤起原厂多媒体",
            "launch:com.leapmotor.cameraaround 唤起环视",
            "exec:input keyevent 3           回桌面",
            "exec:input keyevent 223          息屏",
            "exec:input keyevent 224          亮屏",
            "exec:input keyevent 4            返回",
    };

    /** 当前映射（evt → action） */
    private final java.util.Map<Integer, String> currentActions = new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        refresh();
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("方向盘接管");
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setPadding(0, 0, 0, dp(4));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setTextColor(TEXT_DIM);
        sub.setTextSize(12);
        sub.setPadding(0, 0, 0, dp(16));
        sub.setText("接管逻辑全部由权限底座执行；本页只做配置。");
        root.addView(sub);

        // 底座状态
        statusText = new TextView(this);
        statusText.setTextColor(TEXT_DIM);
        statusText.setTextSize(12);
        statusText.setPadding(0, 0, 0, dp(12));
        root.addView(statusText);

        // ── 模式选择 ──
        section(root, "接管模式");

        modeText = new TextView(this);
        modeText.setTextColor(BLUE);
        modeText.setTextSize(14);
        modeText.setPadding(0, 0, 0, dp(8));
        root.addView(modeText);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modePassBtn = mkBtn("旁听", TEXT_DIM, v -> setMode("pass"));
        modeForwardBtn = mkBtn("转发", YELLOW, v -> setMode("forward"));
        modeCustomBtn = mkBtn("自定义", BLUE, v -> setMode("custom"));
        modeRow.addView(modePassBtn, rowLp());
        modeRow.addView(modeForwardBtn, rowLp());
        modeRow.addView(modeCustomBtn, rowLp());
        root.addView(modeRow);

        TextView modeHint = new TextView(this);
        modeHint.setTextColor(TEXT_DIM);
        modeHint.setTextSize(11);
        modeHint.setPadding(0, dp(6), 0, dp(16));
        modeHint.setText("旁听：不干预原厂  ·  转发：把按键交给指定App  ·  自定义：按下面的映射执行");
        root.addView(modeHint);

        // ── 按键列表 ──
        section(root, "按键映射");
        keyListBox = new LinearLayout(this);
        keyListBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(keyListBox);

        // ── 底部操作 ──
        section(root, "操作");
        LinearLayout opsRow = new LinearLayout(this);
        opsRow.setOrientation(LinearLayout.HORIZONTAL);
        Button refreshBtn = mkBtn("刷新", BLUE, v -> refresh());
        Button clearBtn = mkBtn("清除全部", RED, v -> clearAll());
        opsRow.addView(refreshBtn, rowLp());
        opsRow.addView(clearBtn, rowLp());
        root.addView(opsRow);

        TextView tip = new TextView(this);
        tip.setTextColor(TEXT_DIM);
        tip.setTextSize(11);
        tip.setPadding(0, dp(10), 0, 0);
        tip.setText("★ 自定义模式下，底座执行动作但【不保证阻止原厂响应】。\n"
                + "  完全拦截需要上机实测底座能力。\n"
                + "★ 阀门测试：改完映射后可点某个按键的「测试」按钮验证。");
        root.addView(tip);

        sv.addView(root);
        setContentView(sv);
    }

    // ── 刷新 ──

    private void refresh() {
        statusText.setText("读取中…");
        new Thread(() -> {
            final boolean ok = MediaBase.available();
            final String json = ok ? MediaBase.wheel() : null;
            main.post(() -> render(ok, json));
        }, "wheel-refresh").start();
    }

    private void render(boolean baseOk, String json) {
        if (!baseOk) {
            statusText.setTextColor(RED);
            statusText.setText("✗ 底座未运行，方控接管不可用（请先启动 C11Privilege）");
            keyListBox.removeAllViews();
            return;
        }
        if (json == null) {
            statusText.setTextColor(RED);
            statusText.setText("✗ 读取失败");
            return;
        }

        try {
            JSONObject o = new JSONObject(json);
            String mode = o.optString("mode", "pass");
            String target = o.optString("forwardTarget", "");

            statusText.setTextColor(GREEN);
            statusText.setText("✓ 底座已连接");

            modeText.setText("当前模式：" + modeName(mode)
                    + (target.isEmpty() ? "" : "（目标：" + target + "）"));

            // 高亮当前模式按钮
            highlightMode(mode);

            // 渲染按键
            currentActions.clear();
            keyListBox.removeAllViews();

            JSONArray keys = o.optJSONArray("keys");
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    JSONObject k = keys.getJSONObject(i);
                    int evt = k.optInt("evt");
                    String name = k.optString("name");
                    String action = k.optString("action", "");
                    if (!action.isEmpty()) currentActions.put(evt, action);
                    keyListBox.addView(keyRow(evt, name, action));
                }
            }
        } catch (Throwable t) {
            statusText.setTextColor(RED);
            statusText.setText("解析失败: " + t);
        }
    }

    private View keyRow(int evt, String name, String action) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD_BG);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(6);
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(name + "  (" + evt + ")");
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(13);
        head.addView(nameTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView actTv = new TextView(this);
        actTv.setText(action.isEmpty() ? "未绑定" : shortAction(action));
        actTv.setTextColor(action.isEmpty() ? TEXT_DIM : YELLOW);
        actTv.setTextSize(11);
        head.addView(actTv);

        card.addView(head);

        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setPadding(0, dp(6), 0, 0);

        Button bindBtn = smallBtn("绑定", BLUE);
        bindBtn.setOnClickListener(v -> showActionPicker(evt, name, action));
        acts.addView(bindBtn, rowLp());

        Button testBtn = smallBtn("测试", GREEN);
        testBtn.setOnClickListener(v -> doTest(evt));
        acts.addView(testBtn, rowLp());

        if (!action.isEmpty()) {
            Button clrBtn = smallBtn("解绑", RED);
            clrBtn.setOnClickListener(v -> doUnbind(evt));
            acts.addView(clrBtn, rowLp());
        }

        card.addView(acts);
        return card;
    }

    // ── 交互 ──

    private void setMode(String mode) {
        new Thread(() -> {
            String r = MediaBase.setMode(mode, null);
            final boolean ok = r != null && r.contains("\"success\":true");
            main.post(() -> {
                Toast.makeText(this, ok ? "已切换到" + modeName(mode) : "切换失败",
                        Toast.LENGTH_SHORT).show();
                refresh();
            });
        }, "set-mode").start();
    }

    private void showActionPicker(int evt, String keyName, String current) {
        new AlertDialog.Builder(this)
                .setTitle(keyName + " 绑定动作")
                .setItems(ACTION_PRESETS, (d, which) -> {
                    String chosen = ACTION_PRESETS[which];
                    if (which == 0) {
                        doUnbind(evt);
                        return;
                    }
                    // 去掉描述部分（取第一个空格前）
                    String action = chosen.split("\\s{2,}")[0].trim();
                    doBind(evt, action);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doBind(int evt, String action) {
        new Thread(() -> {
            String r = MediaBase.setKey(evt, action);
            final boolean ok = r != null && r.contains("\"success\":true");
            main.post(() -> {
                Toast.makeText(this, ok ? "已绑定" : "绑定失败",
                        Toast.LENGTH_SHORT).show();
                if (ok) refresh();
            });
        }, "bind").start();
    }

    private void doUnbind(int evt) {
        new Thread(() -> {
            String r = MediaBase.clearKey(evt);
            final boolean ok = r != null && r.contains("\"success\":true");
            main.post(() -> {
                Toast.makeText(this, ok ? "已解绑" : "解绑失败",
                        Toast.LENGTH_SHORT).show();
                if (ok) refresh();
            });
        }, "unbind").start();
    }

    private void doTest(int evt) {
        new Thread(() -> {
            String r = MediaBase.test(evt);
            final String result = r == null ? "无响应"
                    : MediaBase.jsonStr(r, "result");
            main.post(() -> {
                Toast.makeText(this,
                        result == null ? "测试完成" : result,
                        Toast.LENGTH_LONG).show();
            });
        }, "test").start();
    }

    private void clearAll() {
        new AlertDialog.Builder(this)
                .setTitle("清除全部绑定")
                .setMessage("确定清除全部 12 个按键的映射吗？")
                .setPositiveButton("清除", (d, w) -> new Thread(() -> {
                    String r = MediaBase.clearAll();
                    final boolean ok = r != null && r.contains("\"success\":true");
                    main.post(() -> {
                        Toast.makeText(this, ok ? "已清除" : "清除失败",
                                Toast.LENGTH_SHORT).show();
                        if (ok) refresh();
                    });
                }, "clear").start())
                .setNegativeButton("取消", null)
                .show();
    }

    // ── 工具 ──

    private void highlightMode(String mode) {
        modePassBtn.setTextColor("pass".equals(mode) ? GREEN : TEXT_DIM);
        modeForwardBtn.setTextColor("forward".equals(mode) ? GREEN : TEXT_DIM);
        modeCustomBtn.setTextColor("custom".equals(mode) ? GREEN : TEXT_DIM);
    }

    private String modeName(String m) {
        switch (m) {
            case "pass": return "旁听";
            case "forward": return "转发";
            case "custom": return "自定义";
            default: return m;
        }
    }

    private String shortAction(String a) {
        if (a.length() <= 22) return a;
        return a.substring(0, 20) + "…";
    }

    private void section(LinearLayout parent, String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(BLUE);
        t.setTextSize(13);
        t.setPadding(0, dp(14), 0, dp(6));
        parent.addView(t);
    }

    private Button mkBtn(String text, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(color);
        b.setOnClickListener(l);
        return b;
    }

    private Button smallBtn(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTextColor(color);
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        return b;
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(4);
        return lp;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
