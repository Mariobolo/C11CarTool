package com.c11.dvr.rec;

import android.app.Activity;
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
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.c11.dvr.Logger;

import java.io.File;

/**
 * 行车记录控制页（[v0.3.39]）。
 *
 * <h3>功能</h3>
 * <ul>
 *   <li>选择保存目录（SAF，未选时禁止录制）</li>
 *   <li>开始 / 暂停 / 停止</li>
 *   <li>配额比例滑块（50~90，默认 80）</li>
 *   <li>开机自动录制开关</li>
 *   <li>状态与片段信息展示</li>
 * </ul>
 */
public class RecordingActivity extends Activity {

    private static final String TAG = "RecUI";
    private static final int REQ_TREE = 1001;

    private final Handler main = new Handler(Looper.getMainLooper());

    private RecordingStore store;
    private RecordingSettings settings;
    private RecordingController controller;

    private TextView dirText;
    private TextView statusText;
    private TextView infoText;
    private TextView quotaText;
    private Button startBtn;
    private Button pauseBtn;
    private Button stopBtn;
    private Button autoBtn;

    private static final int BG       = 0xFF0E1116;
    private static final int CARD_BG  = 0xFF161B22;
    private static final int TEXT     = 0xFFE6EDF3;
    private static final int TEXT_DIM = 0xFF8B949E;
    private static final int GREEN    = 0xFF3FB950;
    private static final int RED      = 0xFFF85149;
    private static final int YELLOW   = 0xFFD29922;
    private static final int BLUE     = 0xFF58A6FF;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new RecordingStore(this);
        settings = store.load();
        controller = new RecordingController();
        controller.setListener(new RecordingController.Listener() {
            public void onState(String state, String reason) {
                main.post(() -> updateStatus(state, reason));
            }
            public void onSegmentDone(String name, long bytes) {
                main.post(() -> updateInfo("片段: " + name
                        + (bytes > 0 ? "  " + (bytes / 1024 / 1024) + "MB" : "")));
            }
            public void onError(String msg) {
                main.post(() -> updateStatus("错误", msg));
            }
        });
        buildUi();
        refreshAll();
    }

    // ══════════════════════════════════════════════════════════
    // UI
    // ══════════════════════════════════════════════════════════

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("行车记录");
        title.setTextColor(TEXT);
        title.setTextSize(24);
        title.setPadding(0, 0, 0, dp(12));
        root.addView(title);

        // ── 保存目录 ──
        root.addView(sectionTitle("保存目录"));
        dirText = new TextView(this);
        dirText.setTextColor(TEXT_DIM);
        dirText.setTextSize(13);
        dirText.setPadding(0, 0, 0, dp(8));
        root.addView(dirText);

        Button pickBtn = new Button(this);
        pickBtn.setText("选择保存目录");
        pickBtn.setAllCaps(false);
        pickBtn.setOnClickListener(v -> pickDirectory());
        root.addView(pickBtn, btnLp());

        // ── 录制控制 ──
        root.addView(sectionTitle("录制控制"));
        statusText = new TextView(this);
        statusText.setTextColor(TEXT);
        statusText.setTextSize(15);
        statusText.setPadding(0, 0, 0, dp(8));
        root.addView(statusText);

        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        startBtn = mkBtn("开始", BLUE, v -> doStart());
        pauseBtn = mkBtn("暂停", YELLOW, v -> doPause());
        stopBtn  = mkBtn("停止", RED, v -> doStop());
        ctrlRow.addView(startBtn, rowLp());
        ctrlRow.addView(pauseBtn, rowLp());
        ctrlRow.addView(stopBtn, rowLp());
        root.addView(ctrlRow);

        infoText = new TextView(this);
        infoText.setTextColor(TEXT_DIM);
        infoText.setTextSize(12);
        infoText.setPadding(0, dp(8), 0, 0);
        root.addView(infoText);

        // ── 存储配额 ──
        root.addView(sectionTitle("存储配额"));
        quotaText = new TextView(this);
        quotaText.setTextColor(TEXT_DIM);
        quotaText.setTextSize(13);
        root.addView(quotaText);

        SeekBar sb = new SeekBar(this);
        sb.setMax(RecordingSettings.MAX_QUOTA - RecordingSettings.MIN_QUOTA);
        sb.setProgress(settings.quotaPercent() - RecordingSettings.MIN_QUOTA);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                int v = RecordingSettings.MIN_QUOTA + p;
                quotaText.setText("占用上限: " + v + "%（默认 80%，最高 90%）");
                if (fromUser) {
                    settings.setQuotaPercent(v);
                    store.saveQuota(v);
                }
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(sb, btnLp());

        // ── 开机自动 ──
        root.addView(sectionTitle("开机行为"));
        autoBtn = new Button(this);
        autoBtn.setAllCaps(false);
        autoBtn.setOnClickListener(v -> {
            settings.setAutoStartOnBoot(!settings.autoStartOnBoot());
            store.saveAutoBoot(settings.autoStartOnBoot());
            // ★ [v0.1.0] 同步到 BootGuard（开机自启开关 + 循环重启检测共用）
            com.c11.dvr.BootGuard.setAutoStartEnabled(this, settings.autoStartOnBoot());
            refreshAll();
        });
        root.addView(autoBtn, btnLp());

        TextView tip = new TextView(this);
        tip.setText("提示：未选择保存目录时无法开始录制；\n"
                + "配额达到上限时自动删除最早的视频；\n"
                + "待删视频只剩 2 个或空间仍不足时停止录制并提示。");
        tip.setTextColor(TEXT_DIM);
        tip.setTextSize(11);
        tip.setPadding(0, dp(16), 0, 0);
        root.addView(tip);

        sv.addView(root);
        setContentView(sv);

        // ★ [v0.1.0] 首次启动时同步自启开关到 BootGuard，并标记健康启动
        com.c11.dvr.BootGuard.setAutoStartEnabled(this, settings.autoStartOnBoot());
        com.c11.dvr.BootGuard.onHealthyStart(this);
    }

    private TextView sectionTitle(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextColor(BLUE);
        tv.setTextSize(15);
        tv.setPadding(0, dp(16), 0, dp(6));
        return tv;
    }

    private Button mkBtn(String text, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(color);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(0, dp(52), 1f);
        p.rightMargin = dp(6);
        return p;
    }

    // ══════════════════════════════════════════════════════════
    // 目录选择（SAF）
    // ══════════════════════════════════════════════════════════

    private void pickDirectory() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) {
            Logger.warn(TAG, "打开目录选择器失败: " + t);
            updateStatus("错误", "无法打开目录选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE || resultCode != RESULT_OK || data == null) return;

        Uri tree = data.getData();
        if (tree == null) return;

        String name = tree.getLastPathSegment();
        if (name == null) name = tree.toString();

        if (store.saveDir(this, tree, name)) {
            settings = store.load();
            refreshAll();
            updateStatus("目录已选择", name + "  可以开始录制");
        } else {
            updateStatus("错误", "保存目录失败");
        }
    }

    // ══════════════════════════════════════════════════════════
    // 录制控制
    // ══════════════════════════════════════════════════════════

    private void doStart() {
        if (!settings.canRecord()) {
            updateStatus("无法开始", "请先选择保存目录");
            return;
        }
        // 同步目录状态到状态机
        controller.stateMachine().setDirSelected(true);
        controller.stateMachine().setAutoStartOnBoot(settings.autoStartOnBoot());
        controller.stateMachine().setQuotaPercent(settings.quotaPercent());

        // [v0.3.42] 注入 MediaCodec+MediaMuxer 帧写入器（录像链路后端）
        // 写入位置：app 外部私有目录（MediaMuxer 需要真实文件路径，SAF treeUri 无直接路径）。
        // ⚠ 后续增强：close() 后复制到用户 SAF 目录。
        File recDir = new File(getExternalFilesDir(null), "recordings");
        if (!recDir.exists()) recDir.mkdirs();
        controller.setFrameSink(new MediaCodecFrameSink(recDir));

        // ⚠ QCarCam 参数待实机标定，此处用占位值
        String libDir = new java.io.File(getFilesDir(), "qccam/lib").getAbsolutePath();
        boolean ok = controller.start(libDir, 0 /* ⚠ inputId 待标定 */,
                4 /* ⚠ buffer 数待标定 */);
        if (!ok) {
            updateStatus("启动失败", "QCarCam 未就绪（参数待实机标定）");
        }
    }

    private void doPause() {
        if (controller.stateMachine().isRecording()) {
            controller.stateMachine().pause();
            updateStatus("已暂停", "点击开始可继续");
        } else if (controller.stateMachine().getState()
                == RecordingStateMachine.State.PAUSED) {
            controller.stateMachine().resume();
            updateStatus("录制中", "已恢复");
        }
    }

    private void doStop() {
        controller.stop();
        updateStatus("已停止", "");
    }

    // ══════════════════════════════════════════════════════════
    // 状态刷新
    // ══════════════════════════════════════════════════════════

    private void refreshAll() {
        if (settings.hasDir()) {
            dirText.setText("已选择: " + settings.dirName());
            dirText.setTextColor(GREEN);
        } else {
            dirText.setText(store.everSelected()
                    ? "目录已失效，请重新选择（录制已禁用）"
                    : "未选择（录制已禁用，请先选择）");
            dirText.setTextColor(RED);
        }
        quotaText.setText("占用上限: " + settings.quotaPercent() + "%（默认 80%，最高 90%）");
        autoBtn.setText(settings.autoStartOnBoot() ? "开机自动录制：开" : "开机自动录制：关");
        autoBtn.setTextColor(settings.autoStartOnBoot() ? GREEN : TEXT_DIM);

        // 按钮可用性
        boolean canRecord = settings.canRecord();
        startBtn.setEnabled(canRecord);
        startBtn.setTextColor(canRecord ? BLUE : TEXT_DIM);

        RecordingStateMachine st = controller.stateMachine();
        pauseBtn.setEnabled(st.isActive());
        stopBtn.setEnabled(st.isActive());
    }

    private void updateStatus(String state, String reason) {
        statusText.setText(state + (reason == null || reason.isEmpty() ? "" : "  —  " + reason));
        int color = TEXT;
        if (state.contains("录制中")) color = GREEN;
        else if (state.contains("错误") || state.contains("失败")
                || state.contains("无法")) color = RED;
        else if (state.contains("暂停") || state.contains("停止")) color = YELLOW;
        statusText.setTextColor(color);
        refreshAll();
    }

    private void updateInfo(String s) {
        infoText.setText(s);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { controller.stop(); } catch (Throwable ignored) { }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
