package com.c11.dvr.rec;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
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
    /** [0.1.0-rc.23 UI-fix] 周期刷新服务状态，Start 后停止按钮自动可用、停止后状态自动更新。 */
    private final Runnable uiTick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            refreshAll();
            main.postDelayed(this, 500L);
        }
    };

    private RecordingStore store;
    private RecordingSettings settings;

    private TextView dirText;
    private TextView statusText;
    private TextView infoText;
    private TextView quotaText;
    private Button startBtn;
    private Button pauseBtn;
    private Button stopBtn;
    private Button autoBtn;
    private Button audioBtn;
    private Button turnBtn;
    private com.c11.dvr.ui.TurnPopup turnPopup;
    private TextView videoSummaryText;

    // ★ v0.4.0 选项标签
    private static final String[] RES_ITEMS = RecordingSettings.RES_LABELS;
    private static final String[] FPS_ITEMS = RecordingSettings.FPS_LABELS;
    private static final String[] BITRATE_ITEMS = RecordingSettings.BITRATE_LABELS;
    private static final String[] CAM_ITEMS = RecordingSettings.CAM_LABELS;
    private static final String[] SEGMENT_ITEMS = RecordingSettings.SEGMENT_LABELS;
    private static final String[] PARKED_ITEMS = RecordingSettings.PARKED_LABELS;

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
        buildUi();
        refreshAll();
        ensureStoragePermissions();
    }

    /**
     * [2026-12-17 参考 OpenCamera/SAF 常规做法] Android 6~9 传统外置存储权限：
     * manifest 声明 READ/WRITE_EXTERNAL_STORAGE 后，还需运行时向用户申请（API 23+）。
     * 当前车机已授予；换新车机/首次安装时由这里弹窗申请，避免权限未授予而误以为卷不可写。
     * 注：外置可移除卷的 App 专属目录(getExternalFilesDirs)本身不需要该权限；SAF 也不需要。
     */
    private void ensureStoragePermissions() {
        try {
            if (Build.VERSION.SDK_INT < 23) return;
            java.util.ArrayList<String> need = new java.util.ArrayList<String>();
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (!need.isEmpty()) {
                requestPermissions(need.toArray(new String[0]), 1002);
            }
        } catch (Throwable t) {
            Logger.warn(TAG, "申请存储权限失败: " + t);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1002) refreshAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAll();
        main.removeCallbacks(uiTick);
        main.postDelayed(uiTick, 300L);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(uiTick);
        super.onPause();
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

        // ── 保存位置（[2026-12-17] 外置存储自动检测；不再使用内部共享存储） ──
        root.addView(sectionTitle("保存位置（仅外置存储）"));
        dirText = new TextView(this);
        dirText.setTextColor(TEXT_DIM);
        dirText.setTextSize(13);
        dirText.setPadding(0, 0, 0, dp(8));
        root.addView(dirText);

        Button scanBtn = new Button(this);
        scanBtn.setText("重新检测外置存储");
        scanBtn.setAllCaps(false);
        scanBtn.setOnClickListener(v -> refreshAll());
        root.addView(scanBtn, btnLp());

        // [0.1.0-rc.10 SAF] 用户显式选择外置 SAF 目录（ROM 未暴露 /storage/<uuid> 时使用）
        Button safBtn = new Button(this);
        safBtn.setText("选择外置目录（SAF）");
        safBtn.setAllCaps(false);
        safBtn.setOnClickListener(v -> pickDirectory());
        root.addView(safBtn, btnLp());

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

                  // ── ★ v0.4.0 视频参数 ──
          root.addView(sectionTitle("视频参数"));
          root.addView(videoParamRow("分辨率", RES_ITEMS, () -> settings.resolutionIdx(),
                  i -> { settings.setResolutionIdx(i); store.saveVideo(settings); refreshVideo(); }));
          root.addView(videoParamRow("帧率", FPS_ITEMS, () -> settings.fpsIdx(),
                  i -> { settings.setFpsIdx(i); store.saveVideo(settings); refreshVideo(); }));
          root.addView(videoParamRow("码率", BITRATE_ITEMS, () -> settings.bitrateIdx(),
                  i -> { settings.setBitrateIdx(i); store.saveVideo(settings); refreshVideo(); }));
          root.addView(videoParamRow("摄像头", CAM_ITEMS, () -> settings.camIdx(),
                  i -> { settings.setCamIdx(i); store.saveVideo(settings); refreshVideo(); }));
          root.addView(videoParamRow("分段时长", SEGMENT_ITEMS, () -> settings.segmentIdx(),
                  i -> { settings.setSegmentIdx(i); store.saveVideo(settings); refreshVideo(); }));
          root.addView(videoParamRow("停车降帧", PARKED_ITEMS, () -> settings.parkedIdx(),
                  i -> { settings.setParkedIdx(i); store.saveVideo(settings); refreshVideo(); }));

          // 音频开关
          audioBtn = new Button(this);
          audioBtn.setAllCaps(false);
          audioBtn.setOnClickListener(v -> {
              settings.setAudioEnabled(!settings.audioEnabled());
              store.saveVideo(settings);
              refreshVideo();
          });
          root.addView(audioBtn, btnLp());

          videoSummaryText = new TextView(this);
          videoSummaryText.setTextColor(TEXT_DIM);
          videoSummaryText.setTextSize(12);
          videoSummaryText.setPadding(0, dp(8), 0, dp(16));
          root.addView(videoSummaryText);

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
                quotaText.setText("外置存储占用上限: " + v + "%（默认 80%，最高 90%）");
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
          // ── ★ v0.4.0 回放与转向弹窗 ──
          root.addView(sectionTitle("回放与弹窗"));

          Button playbackBtn = new Button(this);
          playbackBtn.setAllCaps(false);
          playbackBtn.setText("录像回放与片段管理");
          playbackBtn.setOnClickListener(v -> {
              try {
                  startActivity(new android.content.Intent(this,
                          com.c11.dvr.ui.PlaybackActivity.class));
              } catch (Throwable t) {
                  android.widget.Toast.makeText(this, "无法打开: " + t,
                          android.widget.Toast.LENGTH_SHORT).show();
              }
          });
          root.addView(playbackBtn, btnLp());

          turnBtn = new Button(this);
          turnBtn.setAllCaps(false);
          turnBtn.setOnClickListener(v -> toggleTurnPopup());
          root.addView(turnBtn, btnLp());

          TextView turnTip = new TextView(this);
          turnTip.setTextColor(TEXT_DIM);
          turnTip.setTextSize(11);
          turnTip.setPadding(0, dp(4), 0, dp(16));
          turnTip.setText("转向弹窗：打转向灯时弹出对应侧画面"
                  + "（状态来自底座 /api/state）");
          root.addView(turnTip);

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
        tip.setText("提示：录像只写入外置存储（U盘/SD 的本 App 专属目录），\n"
                + "不再写入内部共享存储（/data）。外置存储不可用或余量不足时拒绝开始。\n"
                + "外置卷达到占用上限或余量目标时自动删除最早的录像；\n"
                + "余量跌破停录底线时自动优雅停录（写完 moov 再停）。\n"
                + "开机自动录制同样只在外置存储可用时才启动。");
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
        // [0.1.0-rc.21 SAF-fix] 与 refreshAll() 的 canRecord 判定保持一致：
        // 用户已显式选择 SAF 目录时只校验该目录可写，不再被仅 File 外置卷的 StorageLocator.probe 拦截。
        // 未选择 SAF 时才走外置卷 File 自动探测（仍禁止内部共享存储）。
        boolean safMode = settings != null && settings.hasDir();
        if (safMode) {
            if (!SafTarget.canWrite(this, Uri.parse(settings.dirUri()))) {
                updateStatus("无法开始", "SAF 目录不可写/权限失效，请重新选择外置目录");
                return;
            }
        } else {
            StorageLocator.Report st = StorageLocator.probe(this);
            if (!st.usable) {
                updateStatus("无法开始", st.reason);
                return;
            }
        }
        // [2026-12-16 A] 统一入口：Activity 只发 Intent，录制由前台服务 RecordService 负责
        // （旧实现 Activity 自己 new RecordingController 录制，不走前台服务、退后台易被杀）。
        try {
            Intent i = new Intent(this, RecordService.class).setAction(RecordService.ACTION_START);
            startForegroundService(i);
            updateStatus("启动中", "已交给前台录制服务（读取已保存的视频参数）");
        } catch (Throwable t) {
            updateStatus("启动失败", String.valueOf(t));
        }
    }

    private void doPause() {
        // 暂停/恢复属于后续（服务需支持 ACTION_PAUSE）；当前不提供，避免假功能
        updateStatus("暂未开放", "暂停功能待后续版本支持");
    }

    private void doStop() {
        try {
            Intent i = new Intent(this, RecordService.class).setAction(RecordService.ACTION_STOP);
            startService(i);
            updateStatus("停止中", "服务正在收尾（写入 moov 并落盘）");
        } catch (Throwable t) {
            updateStatus("错误", "停止失败: " + t);
        }
    }

    // ══════════════════════════════════════════════════════════
    // 状态刷新
    // ══════════════════════════════════════════════════════════

    /** ★ v0.4.0 生成一行"标签 + 值 + 切换按钮"的参数行。 */
    private View videoParamRow(String label, String[] items,
                               java.util.function.IntSupplier getter,
                               java.util.function.IntConsumer setter) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView lab = new TextView(this);
        lab.setText(label);
        lab.setTextColor(TEXT);
        lab.setTextSize(14);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.34f);
        row.addView(lab, lp1);

        TextView val = new TextView(this);
        val.setTextColor(BLUE);
        val.setTextSize(14);
        val.setText(items[Math.max(0, Math.min(items.length - 1, getter.getAsInt()))]);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.46f);
        row.addView(val, lp2);

        Button sw = new Button(this);
        sw.setText("切换");
        sw.setAllCaps(false);
        sw.setTextSize(12);
        if (items.length <= 1) sw.setVisibility(View.GONE);   /* 只有一档（如分辨率 1280×960 原生）就不显示切换 */
        sw.setOnClickListener(v -> {
            int cur = getter.getAsInt();
            int next = (cur + 1) % items.length;
            setter.accept(next);
            val.setText(items[next]);
        });
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.20f);
        row.addView(sw, lp3);

        return row;
    }

    /** ★ v0.4.0 刷新视频参数相关显示。 */
    private void refreshVideo() {
        if (audioBtn != null) {
            audioBtn.setText("录制音频：" + (settings.audioEnabled() ? "开" : "关"));
        }
        if (videoSummaryText != null) {
            videoSummaryText.setText(settings.videoSummary()
                    + "\n分段 " + settings.segmentLabel()
                    + " | 停车降帧 " + settings.parkedLabel());
        }
    }

    private void refreshAll() {
        StorageLocator.Report st = null;
        boolean saf = settings != null && settings.hasDir();
        if (saf) {
            dirText.setText("保存位置：SAF 用户选择目录\n" + settings.dirName()
                    + "\n录制直接写入该 SAF 目录（不写内部缓存）；如目录失效请重新选择");
            dirText.setTextColor(GREEN);
        } else {
            try { st = StorageLocator.probe(this); } catch (Throwable t) { /* 下面按不可用处理 */ }
            if (st != null && st.usable) {
                dirText.setText("保存位置：外置存储（自动检测）\n" + StorageLocator.uiText(this, st)
                        + "\n仅写外置卷；内部共享存储 /data 不写录像");
                dirText.setTextColor(GREEN);
            } else {
                String why = (st == null) ? "存储探测异常" : st.reason;
                dirText.setText("外置存储不可用 — 录制已禁用\n" + why
                        + "\n不会回退到内部共享存储；可接入/检查 U盘或外置SD后点重新检测，或点「选择外置目录（SAF）」");
                dirText.setTextColor(RED);
            }
        }
        quotaText.setText("外置存储占用上限: " + settings.quotaPercent() + "%（默认 80%，最高 90%）");
        autoBtn.setText(settings.autoStartOnBoot() ? "开机自动录制：开" : "开机自动录制：关");
        autoBtn.setTextColor(settings.autoStartOnBoot() ? GREEN : TEXT_DIM);

        // 按钮可用性
        boolean canRecord = saf || (st != null && st.usable);
        startBtn.setEnabled(canRecord);
        startBtn.setTextColor(canRecord ? BLUE : TEXT_DIM);

        // [2026-12-16 A] 状态以服务为准（静态快照）；暂停暂未开放
        boolean active = RecordService.sRunning;
        startBtn.setEnabled(canRecord && !active);
        pauseBtn.setEnabled(false);
        pauseBtn.setTextColor(TEXT_DIM);
        stopBtn.setEnabled(active);
        if (active) {
            statusText.setText("录制中  —  前台服务运行中");
            statusText.setTextColor(GREEN);
        } else {
            CharSequence cur = statusText.getText();
            String s0 = cur == null ? "" : cur.toString();
            if (s0.startsWith("录制中") || s0.startsWith("停止中")) {
                statusText.setText("已停止  —  空闲");
                statusText.setTextColor(TEXT);
            }
        }
    }

    /** ★ v0.4.0 开关转向弹窗。 */
    private void toggleTurnPopup() {
        if (turnPopup == null) {
            turnPopup = new com.c11.dvr.ui.TurnPopup(this);
            turnPopup.setListener(new com.c11.dvr.ui.TurnPopup.Listener() {
                @Override public void onShow(int side) {
                    runOnUiThread(() -> updateTurnBtn(true, side));
                }
                @Override public void onHide() {
                    runOnUiThread(() -> updateTurnBtn(true, 0));
                }
            });
            turnPopup.start();
            updateTurnBtn(true, 0);
            android.widget.Toast.makeText(this, "转向弹窗已开启",
                    android.widget.Toast.LENGTH_SHORT).show();
        } else {
            turnPopup.stop();
            turnPopup = null;
            updateTurnBtn(false, 0);
            android.widget.Toast.makeText(this, "转向弹窗已关闭",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void updateTurnBtn(boolean on, int side) {
        if (turnBtn == null) return;
        String str = on ? "转向弹窗：开" : "转向弹窗：关";
        if (side == com.c11.dvr.ui.TurnPopup.SIDE_LEFT) str += "（左视）";
        else if (side == com.c11.dvr.ui.TurnPopup.SIDE_RIGHT) str += "（右视）";
        turnBtn.setText(str);
        turnBtn.setTextColor(on ? GREEN : TEXT_DIM);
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
        main.removeCallbacks(uiTick);
        if (turnPopup != null) { turnPopup.stop(); turnPopup = null; }
        super.onDestroy();
        // 注意：不再随 Activity 销毁而停录——录制归前台服务管理
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
