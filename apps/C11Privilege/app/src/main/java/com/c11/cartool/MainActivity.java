package com.c11.cartool;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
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
