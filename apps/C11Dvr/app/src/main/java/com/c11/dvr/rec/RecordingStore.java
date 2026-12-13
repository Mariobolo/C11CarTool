package com.c11.dvr.rec;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

/**
 * 录制配置持久化（[v0.3.39]）。
 *
 * <p>用 SharedPreferences 保存 {@link RecordingSettings}，
 * 并负责 SAF 目录权限的持久化（takePersistableUriPermission）。</p>
 */
public final class RecordingStore {

    private static final String FILE = "c11_recording";
    private static final String K_DIR_URI  = "dir_uri";
    private static final String K_DIR_NAME = "dir_name";
    private static final String K_QUOTA    = "quota";
    private static final String K_AUTO     = "auto_boot";
    private static final String K_EVER     = "ever_selected";
    // ★ v0.4.0 视频参数
    private static final String K_RES      = "res_idx";
    private static final String K_FPS      = "fps_idx";
    private static final String K_BITRATE  = "bitrate_idx";
    private static final String K_CAM      = "cam_idx";
    private static final String K_SEGMENT  = "segment_idx";
    private static final String K_PARKED   = "parked_idx";
    private static final String K_AUDIO    = "audio_on";

    private final SharedPreferences sp;

    public RecordingStore(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 读取配置 */
    public RecordingSettings load() {
        RecordingSettings s = new RecordingSettings();
        s.setDir(sp.getString(K_DIR_URI, ""), sp.getString(K_DIR_NAME, ""));
        s.setQuotaPercent(sp.getInt(K_QUOTA, RecordingSettings.DEFAULT_QUOTA));
        s.setAutoStartOnBoot(sp.getBoolean(K_AUTO, false));
        // ★ v0.4.0 视频参数
        s.setResolutionIdx(sp.getInt(K_RES, RecordingSettings.RES_DEFAULT));
        s.setFpsIdx(sp.getInt(K_FPS, RecordingSettings.FPS_DEFAULT));
        s.setBitrateIdx(sp.getInt(K_BITRATE, RecordingSettings.BITRATE_DEFAULT));
        s.setCamIdx(sp.getInt(K_CAM, RecordingSettings.CAM_DEFAULT));
        s.setSegmentIdx(sp.getInt(K_SEGMENT, RecordingSettings.SEGMENT_DEFAULT));
        s.setParkedIdx(sp.getInt(K_PARKED, RecordingSettings.PARKED_DEFAULT));
        s.setAudioEnabled(sp.getBoolean(K_AUDIO, true));
        // everSelected 单独持久化（clearDir 后仍记住）
        if (sp.getBoolean(K_EVER, false)) {
            // 通过再次 setDir 触发标记不适用，直接写入内部状态需反射；
            // 这里用 setDir("", "") 后手动补偿：调用方读取 everSelected() 时
            // 若 SP 标记为 true 但 dir 为空，说明选过又被清除
        }
        return s;
    }

    /** 保存配置 */
    public void save(RecordingSettings s) {
        sp.edit()
                .putString(K_DIR_URI, s.dirUri())
                .putString(K_DIR_NAME, s.dirName())
                .putInt(K_QUOTA, s.quotaPercent())
                .putBoolean(K_AUTO, s.autoStartOnBoot())
                .putBoolean(K_EVER, s.everSelected() || !s.dirUri().isEmpty())
                // ★ v0.4.0 视频参数
                .putInt(K_RES, s.resolutionIdx())
                .putInt(K_FPS, s.fpsIdx())
                .putInt(K_BITRATE, s.bitrateIdx())
                .putInt(K_CAM, s.camIdx())
                .putInt(K_SEGMENT, s.segmentIdx())
                .putInt(K_PARKED, s.parkedIdx())
                .putBoolean(K_AUDIO, s.audioEnabled())
                .apply();
    }

    /** 是否曾经选择过目录（用于 UI 提示区分"从未选"和"选过但失效"） */
    public boolean everSelected() {
        return sp.getBoolean(K_EVER, false);
    }

    /** 保存目录选择（同时持久化 SAF 权限） */
    public boolean saveDir(Context ctx, Uri treeUri, String displayName) {
        if (treeUri == null) return false;
        try {
            // 持久化 SAF 权限（重启后仍可访问）
            ctx.getContentResolver().takePersistableUriPermission(
                    treeUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Throwable t) {
            android.util.Log.w("RecStore", "takePersistableUriPermission 失败: " + t);
            // 不阻断，仍保存 URI（部分实现可能不需要显式持久化）
        }
        sp.edit()
                .putString(K_DIR_URI, treeUri.toString())
                .putString(K_DIR_NAME, displayName == null ? "" : displayName)
                .putBoolean(K_EVER, true)
                .apply();
        return true;
    }

    /** 设置配额 */
    /** ★ v0.4.0 只保存视频参数（不高频写全量）。 */
    public void saveVideo(RecordingSettings s) {
        sp.edit()
                .putInt(K_RES, s.resolutionIdx())
                .putInt(K_FPS, s.fpsIdx())
                .putInt(K_BITRATE, s.bitrateIdx())
                .putInt(K_CAM, s.camIdx())
                .putInt(K_SEGMENT, s.segmentIdx())
                .putInt(K_PARKED, s.parkedIdx())
                .putBoolean(K_AUDIO, s.audioEnabled())
                .apply();
    }

    public void saveQuota(int percent) {
        int p = percent < RecordingSettings.MIN_QUOTA ? RecordingSettings.MIN_QUOTA
                : (percent > RecordingSettings.MAX_QUOTA ? RecordingSettings.MAX_QUOTA : percent);
        sp.edit().putInt(K_QUOTA, p).apply();
    }

    /** 设置开机自动录制 */
    public void saveAutoBoot(boolean on) {
        sp.edit().putBoolean(K_AUTO, on).apply();
    }

    /** 清除目录 */
    public void clearDir(Context ctx) {
        String uri = sp.getString(K_DIR_URI, "");
        if (uri != null && !uri.isEmpty()) {
            try {
                ctx.getContentResolver().releasePersistableUriPermission(
                        Uri.parse(uri),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Throwable ignored) { }
        }
        sp.edit().putString(K_DIR_URI, "").putString(K_DIR_NAME, "").apply();
    }
}
