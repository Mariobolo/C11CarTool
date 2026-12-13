package com.c11.dvr.rec;

/**
 * 录制配置项（[v0.4.0]）—— 纯逻辑，无 Android 依赖，可 PC 自测。
 *
 * <p>实际持久化由 {@link RecordingStore} 负责（SharedPreferences）。
 * 本类只承载配置值、校验规则与默认值。</p>
 *
 * <h3>关键约束</h3>
 * <ul>
 *   <li><b>未选择目录时不可录制</b>（dirUri 为空 → canRecord=false）</li>
 *   <li>配额比例范围 50~90，默认 80</li>
 *   <li>开机自动录制默认关闭</li>
 *   <li>★ v0.4.0 新增：分辨率 / 码率 / 帧率 / 摄像头选择</li>
 * </ul>
 */
public final class RecordingSettings {

    /** 默认配额比例 */
    public static final int DEFAULT_QUOTA = RecordingQuotaManager.DEFAULT_PERCENT;
    /** 配额范围 */
    public static final int MIN_QUOTA = RecordingQuotaManager.MIN_PERCENT;
    public static final int MAX_QUOTA = RecordingQuotaManager.MAX_PERCENT;

    // ══════════════════════════════════════════════════════════
    // ★ v0.4.0 新增：视频参数选项
    // ══════════════════════════════════════════════════════════

    /** 分辨率选项：标签 + 宽高 */
    public static final String[] RES_LABELS = {
            "1920×1080 (1080P)", "1280×720 (720P)", "960×540 (540P)"
    };
    public static final int[][] RES_SIZES = {
            {1920, 1080}, {1280, 720}, {960, 540}
    };
    public static final int RES_DEFAULT = 0;

    /** 码率选项（bps） */
    public static final String[] BITRATE_LABELS = {
            "高 (10 Mbps)", "中 (8 Mbps)", "低 (4 Mbps)", "省空间 (2 Mbps)"
    };
    public static final int[] BITRATE_VALUES = {
            10_000_000, 8_000_000, 4_000_000, 2_000_000
    };
    public static final int BITRATE_DEFAULT = 1;

    /** 帧率选项 */
    public static final String[] FPS_LABELS = {"30 fps", "25 fps", "20 fps", "15 fps"};
    public static final int[] FPS_VALUES = {30, 25, 20, 15};
    public static final int FPS_DEFAULT = 1;

    /** 摄像头选项（名称 + 索引，索引对应 {@link RecordConfig}） */
    public static final String[] CAM_LABELS = {
            "四路全景（默认）", "前视", "后视", "左视", "右视"
    };
    public static final int[] CAM_MODES = { -1, RecordConfig.CAM_FRONT,
            RecordConfig.CAM_REAR, RecordConfig.CAM_LEFT, RecordConfig.CAM_RIGHT };
    public static final int CAM_DEFAULT = 0;

    /** 分段时长选项（分钟） */
    public static final String[] SEGMENT_LABELS = {"1 分钟", "3 分钟（默认）", "5 分钟", "10 分钟"};
    public static final int[] SEGMENT_MINUTES = {1, 3, 5, 10};
    public static final int SEGMENT_DEFAULT = 1;

    /** 停车后降帧延时（分钟，0=不降帧） */
    public static final String[] PARKED_LABELS = {
            "不降帧", "30 分钟", "60 分钟（默认）", "120 分钟"
    };
    public static final int[] PARKED_MINUTES = {0, 30, 60, 120};
    public static final int PARKED_DEFAULT = 2;

    // ── 持久化字段 ──

    /** 保存目录 URI（SAF），空 = 未选择 */
    private String dirUri = "";
    /** 目录显示名（用于 UI 展示） */
    private String dirName = "";
    /** 配额比例 */
    private int quotaPercent = DEFAULT_QUOTA;
    /** 开机自动录制 */
    private boolean autoStartOnBoot = false;
    /** 是否已选择过目录（一旦选择过，即使暂时不可用也记住） */
    private boolean everSelected = false;

    /** ★ 分辨率索引 */
    private int resolutionIdx = RES_DEFAULT;
    /** ★ 码率索引 */
    private int bitrateIdx = BITRATE_DEFAULT;
    /** ★ 帧率索引 */
    private int fpsIdx = FPS_DEFAULT;
    /** ★ 摄像头模式索引 */
    private int camIdx = CAM_DEFAULT;
    /** ★ 分段时长索引 */
    private int segmentIdx = SEGMENT_DEFAULT;
    /** ★ 停车降帧索引 */
    private int parkedIdx = PARKED_DEFAULT;
    /** ★ 是否录制音频 */
    private boolean audioEnabled = true;

    // ══════════════════════════════════════════════════════════
    // 访问器
    // ══════════════════════════════════════════════════════════

    public String dirUri() { return dirUri == null ? "" : dirUri; }
    public String dirName() { return dirName == null ? "" : dirName; }
    public int quotaPercent() { return quotaPercent; }
    public boolean autoStartOnBoot() { return autoStartOnBoot; }
    public boolean everSelected() { return everSelected; }

    /** 是否已选择目录（录制前提） */
    public boolean hasDir() { return dirUri != null && !dirUri.isEmpty(); }

    /**
     * 是否可以开始录制（核心判断）。
     * @return 未选目录时返回 false
     */
    public boolean canRecord() { return hasDir(); }

    // ── 视频参数访问器 ──

    public int resolutionIdx() { return resolutionIdx; }
    public int bitrateIdx() { return bitrateIdx; }
    public int fpsIdx() { return fpsIdx; }
    public int camIdx() { return camIdx; }
    public int segmentIdx() { return segmentIdx; }
    public int parkedIdx() { return parkedIdx; }
    public boolean audioEnabled() { return audioEnabled; }

    public int width()  { return RES_SIZES[resolutionIdx][0]; }
    public int height() { return RES_SIZES[resolutionIdx][1]; }
    public int bitrate() { return BITRATE_VALUES[bitrateIdx]; }
    public int fps() { return FPS_VALUES[fpsIdx]; }

    /** 摄像头模式：-1=四路全景，0..3=单路（对应 RecordConfig.CAM_*） */
    public int camMode() { return CAM_MODES[camIdx]; }

    /** 是否四路全景 */
    public boolean isAllCameras() { return camMode() < 0; }

    /** 分段时长（毫秒） */
    public long segmentMs() { return SEGMENT_MINUTES[segmentIdx] * 60_000L; }

    /** 停车后降帧延时（毫秒），0=不降帧 */
    public long parkedAfterMs() { return PARKED_MINUTES[parkedIdx] * 60_000L; }

    /** 序号 → 标签（供 UI 用） */
    public String resolutionLabel() { return RES_LABELS[resolutionIdx]; }
    public String bitrateLabel()    { return BITRATE_LABELS[bitrateIdx]; }
    public String fpsLabel()        { return FPS_LABELS[fpsIdx]; }
    public String camLabel()        { return CAM_LABELS[camIdx]; }
    public String segmentLabel()    { return SEGMENT_LABELS[segmentIdx]; }
    public String parkedLabel()     { return PARKED_LABELS[parkedIdx]; }

    /**
     * 计算每小时预估占用（字节），供 UI 显示。
     * 参考 {@link RecordingConfig#estimateBytes}。
     */
    public long estimatedBytesPerHour() {
        return (long) bitrate() / 8 * 3600;
    }

    /** 预估占用文本（MB/小时） */
    public String estimatedUsageText() {
        long mb = estimatedBytesPerHour() / (1024L * 1024L);
        return "约 " + mb + " MB/小时";
    }

    // ══════════════════════════════════════════════════════════
    // 设置器（带校验）
    // ══════════════════════════════════════════════════════════

    /** 设置目录 */
    public void setDir(String uri, String name) {
        this.dirUri = uri == null ? "" : uri;
        this.dirName = name == null ? "" : name;
        if (!this.dirUri.isEmpty()) everSelected = true;
    }

    /** 清除目录（用户主动取消授权等） */
    public void clearDir() {
        this.dirUri = "";
        this.dirName = "";
    }

    /** 设置配额（自动归一化到 50~90） */
    public void setQuotaPercent(int p) {
        this.quotaPercent = p < MIN_QUOTA ? MIN_QUOTA : (p > MAX_QUOTA ? MAX_QUOTA : p);
    }

    public void setAutoStartOnBoot(boolean on) { this.autoStartOnBoot = on; }

    /** 设置分辨率索引（越界自动归零） */
    public void setResolutionIdx(int i) {
        this.resolutionIdx = (i < 0 || i >= RES_LABELS.length) ? RES_DEFAULT : i;
    }

    /** 设置码率索引（越界自动归默认） */
    public void setBitrateIdx(int i) {
        this.bitrateIdx = (i < 0 || i >= BITRATE_LABELS.length) ? BITRATE_DEFAULT : i;
    }

    /** 设置帧率索引（越界自动归默认） */
    public void setFpsIdx(int i) {
        this.fpsIdx = (i < 0 || i >= FPS_LABELS.length) ? FPS_DEFAULT : i;
    }

    /** 设置摄像头模式索引（越界自动归默认） */
    public void setCamIdx(int i) {
        this.camIdx = (i < 0 || i >= CAM_LABELS.length) ? CAM_DEFAULT : i;
    }

    /** 设置分段时长索引（越界自动归默认） */
    public void setSegmentIdx(int i) {
        this.segmentIdx = (i < 0 || i >= SEGMENT_LABELS.length) ? SEGMENT_DEFAULT : i;
    }

    /** 设置停车降帧索引（越界自动归默认） */
    public void setParkedIdx(int i) {
        this.parkedIdx = (i < 0 || i >= PARKED_LABELS.length) ? PARKED_DEFAULT : i;
    }

    public void setAudioEnabled(boolean on) { this.audioEnabled = on; }

    /** UI 摘要 */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("目录: ").append(hasDir() ? dirName : "未选择");
        sb.append(" | 配额: ").append(quotaPercent).append("%");
        sb.append(" | 开机自动: ").append(autoStartOnBoot ? "开" : "关");
        return sb.toString();
    }

    /** 视频参数摘要（供 UI 一行显示） */
    public String videoSummary() {
        return resolutionLabel() + " · " + fpsLabel() + " · " + bitrateLabel()
                + " · " + camLabel() + " · " + estimatedUsageText();
    }

    /** 完整摘要 */
    public String fullSummary() {
        return summary() + "\n" + videoSummary()
                + "\n分段: " + segmentLabel() + " | 停车降帧: " + parkedLabel()
                + " | 音频: " + (audioEnabled ? "开" : "关");
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        RecordingSettings s = new RecordingSettings();

        // 默认状态
        check("默认无目录", !s.hasDir());
        check("默认不能录", !s.canRecord());
        check("默认配额80", s.quotaPercent() == 80);
        check("默认不自动录", !s.autoStartOnBoot());
        check("默认未选过", !s.everSelected());

        // v0.4.0 新默认值
        check("默认分辨率1080P", s.width() == 1920 && s.height() == 1080);
        check("默认码率8M", s.bitrate() == 8_000_000);
        check("默认帧率25", s.fps() == 25);
        check("默认四路全景", s.isAllCameras());
        check("默认分段3分钟", s.segmentMs() == 3 * 60_000L);
        check("默认停车60分钟降帧", s.parkedAfterMs() == 60 * 60_000L);
        check("默认音频开", s.audioEnabled());

        // 设置目录后
        s.setDir("content://tree/abc", "U盘/行车记录");
        check("设置后有目录", s.hasDir());
        check("设置后能录", s.canRecord());
        check("记住已选过", s.everSelected());
        check("目录名正确", "U盘/行车记录".equals(s.dirName()));

        // 清除目录
        s.clearDir();
        check("清除后无目录", !s.hasDir());
        check("清除后不能录", !s.canRecord());
        check("仍记住选过", s.everSelected());

        // 配额归一化
        s.setQuotaPercent(30);
        check("下限50", s.quotaPercent() == 50);
        s.setQuotaPercent(200);
        check("上限90", s.quotaPercent() == 90);
        s.setQuotaPercent(85);
        check("合法保留", s.quotaPercent() == 85);

        // 开机自动
        s.setAutoStartOnBoot(true);
        check("自动录已开", s.autoStartOnBoot());

        // ── v0.4.0 视频参数 ──
        s.setResolutionIdx(1);
        check("720P", s.width() == 1280 && s.height() == 720);
        s.setBitrateIdx(3);
        check("2M码率", s.bitrate() == 2_000_000);
        s.setFpsIdx(0);
        check("30帧", s.fps() == 30);
        s.setCamIdx(1);
        check("前视", s.camMode() == RecordConfig.CAM_FRONT);
        check("非全景", !s.isAllCameras());
        s.setSegmentIdx(3);
        check("10分钟分段", s.segmentMs() == 10 * 60_000L);
        s.setParkedIdx(0);
        check("不降帧", s.parkedAfterMs() == 0);
        s.setAudioEnabled(false);
        check("音频关", !s.audioEnabled());

        // 越界重置
        s.setResolutionIdx(99);
        check("越界归默认", s.resolutionIdx() == RES_DEFAULT);
        s.setBitrateIdx(-1);
        check("负越界归默认", s.bitrateIdx() == BITRATE_DEFAULT);

        // 预估占用
        s.setBitrateIdx(1);   // 8Mbps
        long expect = 8_000_000L / 8 * 3600;   // 3.6GB
        check("预估字节正确", s.estimatedBytesPerHour() == expect);
        check("预估文本含MB", s.estimatedUsageText().contains("MB"));

        // 摘要
        check("摘要含未选择", s.summary().contains("未选择"));
        check("视频摘要含1080P", s.videoSummary().contains("1080P"));

        // 空 URI 不视为已选
        RecordingSettings s2 = new RecordingSettings();
        s2.setDir("", "");
        check("空URI不算选", !s2.hasDir());
        check("空URI不记选过", !s2.everSelected());

        System.out.println("★ RecordingSettings 逻辑自测全部通过（38 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
