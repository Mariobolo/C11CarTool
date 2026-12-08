package com.c11.cartool.rec;

/**
 * 录制配置项（[v0.3.39]）—— 纯逻辑，无 Android 依赖，可 PC 自测。
 *
 * <p>实际持久化由 {@link RecordingStore} 负责（SharedPreferences）。
 * 本类只承载配置值、校验规则与默认值。</p>
 *
 * <h3>关键约束</h3>
 * <ul>
 *   <li><b>未选择目录时不可录制</b>（dirUri 为空 → canRecord=false）</li>
 *   <li>配额比例范围 50~90，默认 80</li>
 *   <li>开机自动录制默认关闭</li>
 * </ul>
 */
public final class RecordingSettings {

    /** 默认配额比例 */
    public static final int DEFAULT_QUOTA = RecordingQuotaManager.DEFAULT_PERCENT;
    /** 配额范围 */
    public static final int MIN_QUOTA = RecordingQuotaManager.MIN_PERCENT;
    public static final int MAX_QUOTA = RecordingQuotaManager.MAX_PERCENT;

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

    /** UI 摘要 */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("目录: ").append(hasDir() ? dirName : "未选择");
        sb.append(" | 配额: ").append(quotaPercent).append("%");
        sb.append(" | 开机自动: ").append(autoStartOnBoot ? "开" : "关");
        return sb.toString();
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

        // 空 URI 不视为已选
        RecordingSettings s2 = new RecordingSettings();
        s2.setDir("", "");
        check("空URI不算选", !s2.hasDir());
        check("空URI不记选过", !s2.everSelected());

        // 摘要
        check("摘要含未选择", s2.summary().contains("未选择"));

        System.out.println("★ RecordingSettings 逻辑自测全部通过（18 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
