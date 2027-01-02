package com.c11.dvr.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import com.c11.dvr.base.DvrBase;
import com.c11.dvr.rec.RecordingSettings;
import com.c11.dvr.rec.RecordingStore;
import com.c11.dvr.rec.SafTarget;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 录像回放与片段管理页（[v0.4.0]）。
 *
 * <h2>设计原则</h2>
 * <p><b>全部数据来自底座</b> —— 片段列表、存储用量、重要标记都由
 * {@code /api/record} 提供。本页不做任何文件扫描/删除逻辑，
 * 底座升级（比如换了存储策略）这里自动生效。</p>
 *
 * <h2>功能</h2>
 * <ul>
 *   <li>列出片段（最新在前），显示大小/时间/是否重要</li>
 *   <li>点击播放（调系统播放器）</li>
 *   <li>标记/取消重要（重要片段永不自动删除）</li>
 *   <li>删除单个片段</li>
 *   <li>显示存储用量与水位</li>
 *   <li>手动清理</li>
 * </ul>
 */
public class PlaybackActivity extends Activity {

    private static final String TAG = "Playback";

    private final Handler main = new Handler(Looper.getMainLooper());

    private RecordingStoreLike storeLike;  // 简化的目录读取

    private LinearLayout listBox;
    private TextView usageText;
    private TextView emptyText;
    private Button refreshBtn;
    private Button cleanBtn;

    private static final int BG       = 0xFF0E1116;
    private static final int TEXT     = 0xFFE6EDF3;
    private static final int TEXT_DIM = 0xFF8B949E;
    private static final int GREEN    = 0xFF3FB950;
    private static final int RED      = 0xFFF85149;
    private static final int BLUE     = 0xFF58A6FF;
    private static final int YELLOW   = 0xFFD29922;

    /** 极简持有：只存目录路径 */
    private boolean safMode = false;
    private Uri safTree = null;

    private static final class RecordingStoreLike {
        String dir = "/sdcard/C11Dvr";
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        storeLike = new RecordingStoreLike();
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
        title.setText("录像回放");
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setPadding(0, 0, 0, dp(8));
        root.addView(title);

        usageText = new TextView(this);
        usageText.setTextColor(TEXT_DIM);
        usageText.setTextSize(13);
        usageText.setPadding(0, 0, 0, dp(12));
        root.addView(usageText);

        // 操作行
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        refreshBtn = mkBtn("刷新", BLUE, v -> refresh());
        cleanBtn = mkBtn("清理旧文件", YELLOW, v -> doClean());
        btnRow.addView(refreshBtn, rowLp());
        btnRow.addView(cleanBtn, rowLp());
        root.addView(btnRow);

        // 底座状态提示
        TextView baseHint = new TextView(this);
        baseHint.setTextColor(TEXT_DIM);
        baseHint.setTextSize(11);
        baseHint.setPadding(0, dp(6), 0, dp(12));
        baseHint.setText("数据来自权限底座 /api/record；"
                + "标记为「重要」的片段不会被自动删除");
        root.addView(baseHint);

        // 列表
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);

        emptyText = new TextView(this);
        emptyText.setTextColor(TEXT_DIM);
        emptyText.setTextSize(13);
        emptyText.setPadding(0, dp(20), 0, 0);
        emptyText.setText("暂无录像片段");
        emptyText.setVisibility(View.GONE);
        root.addView(emptyText);

        sv.addView(root);
        setContentView(sv);
    }

    // ── 刷新 ──

    private void refresh() {
        usageText.setText("读取中…");
        RecordingSettings rs = null;
        try { rs = new RecordingStore(this).load(); } catch (Throwable ignored) { }
        if (rs != null && rs.hasDir()) {
            safMode = true; safTree = Uri.parse(rs.dirUri());
            final String dirName = rs.dirName();
            new Thread(() -> {
                final java.util.List<SafTarget.Item> items = SafTarget.listRecordings(this, safTree);
                main.post(() -> renderSaf(dirName, items));
            }, "playback-refresh-saf").start();
            return;
        }
        safMode = false; safTree = null;
        new Thread(() -> {
            final boolean baseOk = DvrBase.available();
            final String json = baseOk ? DvrBase.record() : null;
            main.post(() -> render(baseOk, json));
        }, "playback-refresh").start();
    }

    private void renderSaf(String dirName, java.util.List<SafTarget.Item> items) {
        listBox.removeAllViews();
        long used = 0; for (SafTarget.Item it : items) used += it.size;
        usageText.setTextColor(TEXT_DIM);
        usageText.setText("SAF 目录：" + dirName + "  ·  " + items.size() + " 个片段，共 " + mb(used) + "（SAF 不参与底座配额/重要标记）");
        if (items.isEmpty()) { emptyText.setVisibility(View.VISIBLE); emptyText.setText("SAF 目录暂无录像片段"); return; }
        emptyText.setVisibility(View.GONE);
        for (SafTarget.Item it : items) listBox.addView(clipRow(it.name, it.size, it.lastModified, false));
    }

    private void render(boolean baseOk, String json) {
        listBox.removeAllViews();

        if (!baseOk) {
            usageText.setTextColor(RED);
            usageText.setText("权限底座未运行，无法读取录像列表");
            emptyText.setVisibility(View.VISIBLE);
            emptyText.setText("请先启动 C11Privilege 权限底座");
            return;
        }
        if (json == null) {
            usageText.setTextColor(RED);
            usageText.setText("读取失败（底座返回空）");
            return;
        }

        try {
            JSONObject o = new JSONObject(json);

            long used = o.optLong("usedByUs", 0);
            long total = o.optLong("total", 0);
            int percent = o.optInt("percent", 0);
            int high = o.optInt("highWater", 90);
            int count = o.optInt("clipCount", 0);
            int keep = o.optInt("importantCount", 0);

            usageText.setTextColor(percent >= high ? RED : TEXT_DIM);
            usageText.setText("占用 " + mb(used) + " / 上限 " + pct(percent)
                    + "%（高水位 " + high + "%）"
                    + "  ·  " + count + " 个片段，其中 " + keep + " 个重要");

            JSONArray clips = o.optJSONArray("clips");
            if (clips == null || clips.length() == 0) {
                emptyText.setVisibility(View.VISIBLE);
                emptyText.setText("暂无录像片段");
                return;
            }
            emptyText.setVisibility(View.GONE);

            for (int i = 0; i < clips.length(); i++) {
                JSONObject c = clips.getJSONObject(i);
                listBox.addView(clipRow(
                        c.optString("name"),
                        c.optLong("size", 0),
                        c.optLong("modified", 0),
                        c.optBoolean("important", false)));
            }
        } catch (Throwable t) {
            usageText.setTextColor(RED);
            usageText.setText("解析失败: " + t);
        }
    }

    private View clipRow(String name, long size, long modified, boolean important) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(0xFF161B22);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(8);
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(important ? YELLOW : TEXT);
        nameTv.setTextSize(13);
        nameTv.setSingleLine(true);
        head.addView(nameTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (important) {
            TextView mark = new TextView(this);
            mark.setText("★重要");
            mark.setTextColor(YELLOW);
            mark.setTextSize(11);
            head.addView(mark);
        }
        card.addView(head);

        TextView info = new TextView(this);
        info.setText(mb(size) + "  ·  " + time(modified));
        info.setTextColor(TEXT_DIM);
        info.setTextSize(11);
        info.setPadding(0, dp(4), 0, dp(6));
        card.addView(info);

        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);

        Button play = smallBtn("播放", BLUE);
        play.setOnClickListener(v -> playClip(name));
        acts.addView(play, rowLp());

        if (!safMode) {
            Button mark = smallBtn(important ? "取消重要" : "标记重要",
                    important ? TEXT_DIM : YELLOW);
            mark.setOnClickListener(v -> toggleMark(name, !important));
            acts.addView(mark, rowLp());
        }

        Button del = smallBtn("删除", RED);
        del.setOnClickListener(v -> {
            if (safMode) {
                new Thread(() -> {
                    SafTarget.Item it = SafTarget.findByName(this, safTree, name);
                    if (it != null) SafTarget.delete(this, it.uri);
                    main.post(() -> refresh());
                }, "playback-del-saf").start();
            } else doDelete(name, important);
        });
        acts.addView(del, rowLp());

        card.addView(acts);
        return card;
    }

    // ── 操作 ──

    private void playClip(String name) {
        if (safMode && safTree != null) {
            new Thread(() -> {
                SafTarget.Item it = SafTarget.findByName(this, safTree, name);
                main.post(() -> {
                    if (it == null) { usageText.setText("SAF 片段不存在: " + name); return; }
                    playInApp(it.uri, name);
                });
            }, "playback-play-saf").start();
            return;
        }
        new Thread(() -> {
            // 底座给的是片段名，完整路径 = dir + "/" + name
            String json = DvrBase.record();
            String dir = DvrBase.jsonStr(json, "dir");
            if (dir == null) dir = storeLike.dir;
            final String path = dir + "/" + name;
            main.post(() -> playInApp(Uri.fromFile(new java.io.File(path)), name));
        }, "play").start();
    }

    /**
     * [0.1.0-rc.23 Playback-fix] 应用内播放（VideoView + MediaController）：
     * 车机没有注册外部 video/mp4 VIEW 播放器，原 ACTION_VIEW 会 ActivityNotFoundException；
     * 直接在同一应用内用 VideoView 打开 SAF content URI（已有持久权限）或文件 URI。
     */
    private void playInApp(Uri uri, String name) {
        try {
            final VideoView vv = new VideoView(this);
            MediaController mc = new MediaController(this);
            vv.setMediaController(mc);
            mc.setAnchorView(vv);
            vv.setVideoURI(uri);
            final AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle("播放 " + name)
                    .setView(vv)
                    .setNegativeButton("关闭", null)
                    .setOnDismissListener(d -> {
                        try { vv.stopPlayback(); } catch (Throwable ignored) { }
                    })
                    .create();
            vv.setOnPreparedListener(mp -> {
                usageText.setText("播放中: " + name);
                try { vv.start(); } catch (Throwable ignored) { }
            });
            vv.setOnErrorListener((mp, what, extra) -> {
                usageText.setText("无法播放: " + what + "/" + extra);
                return true;
            });
            vv.setOnCompletionListener(mp -> usageText.setText("播放完成: " + name));
            dlg.show();
        } catch (Throwable t) {
            usageText.setText("无法播放: " + t);
            Toast.makeText(this, "无法播放: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleMark(String name, boolean mark) {
        new Thread(() -> {
            String r = DvrBase.recordMark(name, mark);
            final boolean ok = r != null && r.contains("\"success\":true");
            main.post(() -> {
                Toast.makeText(this, ok
                        ? (mark ? "已标记重要（永不自动删除）" : "已取消标记")
                        : "操作失败", Toast.LENGTH_SHORT).show();
                if (ok) refresh();
            });
        }, "mark").start();
    }

    private void doDelete(String name, boolean important) {
        // 重要片段需二次确认（force=1）
        final boolean force = important;
        new Thread(() -> {
            String r = DvrBase.recordDelete(name, force);
            final boolean ok = r != null && r.contains("\"success\":true");
            main.post(() -> {
                Toast.makeText(this,
                        ok ? "已删除" : (force ? "删除失败" : "重要片段需强制删除"),
                        Toast.LENGTH_SHORT).show();
                if (ok) refresh();
            });
        }, "delete").start();
    }

    private void doClean() {
        cleanBtn.setEnabled(false);
        cleanBtn.setText("清理中…");
        new Thread(() -> {
            String r = DvrBase.recordClean();
            final int n = (int) DvrBase.jsonNum(r, "deleted", -1);
            main.post(() -> {
                cleanBtn.setEnabled(true);
                cleanBtn.setText("清理旧文件");
                Toast.makeText(this,
                        n >= 0 ? "已清理 " + n + " 个旧片段" : "清理失败",
                        Toast.LENGTH_SHORT).show();
                refresh();
            });
        }, "clean").start();
    }

    // ── 工具 ──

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
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        return b;
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(6);
        return lp;
    }

    private String mb(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        if (bytes < 1024L * 1024 * 1024) return (bytes / 1024 / 1024) + " MB";
        return String.format("%.1f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }

    private String pct(int p) {
        return String.valueOf(p);
    }

    private String time(long ms) {
        if (ms <= 0) return "-";
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("MM-dd HH:mm");
        return f.format(new java.util.Date(ms));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
