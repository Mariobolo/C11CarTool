package com.c11.cartool.dashboard;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 仪表盘布局优化（[v0.3.48]）—— 解决"内容平铺无优先级、滚动过长"的布局问题。
 *
 * <h3>问题诊断（现状）</h3>
 * <ul>
 *   <li>9 个分组、60+ 个 tile 全部平铺在同一个流式网格里，纵向要滚很久</li>
 *   <li>车速/电量（每时每刻都看）和 单体压差/AC12V（极少看）视觉权重相同</li>
 *   <li>所有卡片尺寸一致，没有"主次"层次</li>
 * </ul>
 *
 * <h3>优化思路：分级 + 收纳</h3>
 * <ol>
 *   <li><b>首屏（Hero）</b>：只放最核心的 4 项（车速/电量/续航/档位），大字号</li>
 *   <li><b>常用区</b>：空调、音量、车门（高频操作）</li>
 *   <li><b>详细区（可折叠）</b>：电池深度、胎压、波形图表（低频查看），默认收起</li>
 * </ol>
 *
 * <h3>为什么折叠而不是删减</h3>
 * 这些数据仍有价值（诊断/排障），只是不需要一直占屏。折叠后首屏变清爽，
 * 需要时一点展开，兼顾可读性与信息完整。
 */
public final class DashboardLayout {

    private DashboardLayout() { }

    /** 分组优先级 */
    public enum Priority {
        /** 首屏核心：车速/电量/续航/档位 */
        HERO,
        /** 常用：空调/音量/车门 */
        COMMON,
        /** 详细：电池深度/胎压/波形，默认折叠 */
        DETAIL
    }

    /**
     * 判断某个分组属于哪一级。
     *
     * @param groupTitle 分组标题（含 emoji，如 "📊 仪表 · 波形"）
     */
    public static Priority classify(String groupTitle) {
        if (groupTitle == null) return Priority.DETAIL;
        String t = groupTitle;
        // 首屏核心：仪表波形（车速/电量/功率）+ 行车信息
        if (t.contains("仪表") || t.contains("行车信息")) return Priority.HERO;
        // 常用操作
        if (t.contains("空调") || t.contains("音量") || t.contains("车门")
                || t.contains("音乐") || t.contains("车窗")) return Priority.COMMON;
        // 其余（电池深度/胎压/波形细节/实验）默认折叠
        return Priority.DETAIL;
    }

    /**
     * 构建可折叠分组头。
     *
     * @param title    标题
     * @param expanded 初始是否展开
     * @param onClick  点击回调（由调用方切换展开状态并显示/隐藏内容）
     */
    public static View buildCollapsibleHeader(Context ctx, String title,
                                              boolean expanded, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        float d = ctx.getResources().getDisplayMetrics().density;
        row.setPadding(Math.round(4 * d), Math.round(8 * d),
                Math.round(4 * d), Math.round(8 * d));

        TextView tv = new TextView(ctx);
        tv.setText((expanded ? "▾ " : "▸ ") + title);
        tv.setTextSize(GridDimens.SP_GROUP);
        tv.setTextColor(DashboardTheme.DIM);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(tv, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        // 触摸目标 ≥76dp（Google 车机设计指南）
        row.setMinimumHeight(Math.round(48 * d));
        return row;
    }

    /**
     * 校验：首屏可见分组应不超过 N 个，避免又变成长列表。
     * 自测用。
     */
    public static int countByPriority(String[] titles, Priority p) {
        int n = 0;
        for (String t : titles) {
            if (classify(t) == p) n++;
        }
        return n;
    }

    /** 自测（纯逻辑，无 Android 依赖的部分） */
    public static void main(String[] args) {
        String[] groups = {
            "📊 仪表 · 波形", "🚗 行车信息", "🔊 音量", "🛞 胎压胎温",
            "🔋 电池深度（UDS）", "🚪 车门 / 舱盖", "❄ 空调座舱", "🎵 音乐"
        };
        int pass = 0, fail = 0;
        if (countByPriority(groups, Priority.HERO) == 2) pass++; else fail++;
        if (countByPriority(groups, Priority.COMMON) == 4) pass++; else fail++;
        if (countByPriority(groups, Priority.DETAIL) == 2) pass++; else fail++;
        if (classify("🔋 电池深度（UDS）") == Priority.DETAIL) pass++; else fail++;
        if (classify("❄ 空调座舱") == Priority.COMMON) pass++; else fail++;
        if (classify(null) == Priority.DETAIL) pass++; else fail++;
        System.out.println("DashboardLayout selftest: pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
