package com.c11.cartool;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * CarTool 可视化设计系统（离线实现、零第三方依赖）。
 *
 * 参考开源设计规范/项目：
 *  - Material Design 3 Navigation Rail / Cards / Badges（左侧导航 + 卡片层级）
 *  - shadcn/ui + Tailwind CSS 深色配色（slate/zinc 背景 + sky/emerald/amber/rose 语义色）
 *  - Grafana / Home Assistant 仪表盘（状态 pill、分组卡片、刷新控制）
 *  - Postman / Insomnia / Swagger UI（底部常驻请求/响应控制台、只读与写操作明确分组）
 */
public final class UiKit {
    public static final int BG = 0xFF0B1220;
    public static final int BG2 = 0xFF0F172A;
    public static final int CARD = 0xFF131C2E;
    public static final int CARD_HI = 0xFF172238;
    public static final int BORDER = 0xFF24324A;
    public static final int FG = 0xFFE8EEF9;
    public static final int MUTED = 0xFF94A3B8;
    public static final int DIM = 0xFF64748B;
    public static final int BLUE = 0xFF38BDF8;
    public static final int GREEN = 0xFF34D399;
    public static final int AMBER = 0xFFFBBF24;
    public static final int RED = 0xFFF87171;
    public static final int VIOLET = 0xFFA78BFA;
    public static final int PINK = 0xFFF472B6;

    private UiKit() { }

    public static int dp(Context c, float v) {
        return Math.round(c.getResources().getDisplayMetrics().density * v);
    }

    public static GradientDrawable rounded(int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp);
        if (stroke != 0) d.setStroke((int) Math.max(1, strokeDp), stroke);
        return d;
    }

    public static GradientDrawable pill(int color) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        int bg = Color.argb(38, r, g, b);
        return rounded(bg, 99, Color.argb(85, r, g, b), 1);
    }

    public static TextView tv(Context c, String text, float sp, int color, boolean bold, boolean mono) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        if (mono) t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setLineSpacing(0f, 1.12f);
        return t;
    }

    public static TextView badge(Context c, String text, int color) {
        TextView t = tv(c, text, 11, color, true, false);
        t.setBackground(pill(color));
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        t.setSingleLine(true);
        return t;
    }

    public static Button btn(Context c, String text, int bgColor, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(12);
        b.setAllCaps(false);
        // 亮色按钮用深色文字；深色/中间色按钮（CARD_HI 等）用浅色文字，保证对比度。
        int lum = (Color.red(bgColor) * 299 + Color.green(bgColor) * 587 + Color.blue(bgColor) * 114) / 1000;
        b.setTextColor(lum < 135 ? FG : BG);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(bgColor, dp(c, 8), 0, 0));
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 38));
        lp.rightMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 8);
        b.setLayoutParams(lp);
        return b;
    }

    public static Button ghostBtn(Context c, String text, int textColor, View.OnClickListener l) {
        Button b = btn(c, text, CARD_HI, l);
        b.setTextColor(textColor);
        b.setBackground(rounded(CARD_HI, dp(c, 8), BORDER, 1));
        return b;
    }

    public static EditText input(Context c, String hint, String value, int widthDp) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value == null ? "" : value);
        e.setHintTextColor(DIM);
        e.setTextColor(FG);
        e.setTextSize(12);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setBackground(rounded(0xFF0D1526, dp(c, 7), BORDER, 1));
        e.setPadding(dp(c, 9), dp(c, 6), dp(c, 9), dp(c, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                widthDp > 0 ? dp(c, widthDp) : ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 38));
        if (widthDp == 0) lp.weight = 1;
        lp.rightMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 8);
        e.setLayoutParams(lp);
        return e;
    }

    /** 卡片：左侧 4dp 强调条 + 标题/说明；返回 vertical 容器，调用方继续 addView 内容。 */
    public static LinearLayout card(Context c, String title, String subtitle, int accent) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(CARD, dp(c, 12), BORDER, 1));
        card.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(c, 12);
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View bar = new View(c);
        bar.setBackground(rounded(accent, dp(c, 2), 0, 0));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(c, 4), dp(c, 20));
        blp.rightMargin = dp(c, 9);
        head.addView(bar, blp);
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t = tv(c, title, 15, FG, true, false);
        titles.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = tv(c, subtitle, 11, MUTED, false, false);
            s.setPadding(0, dp(c, 2), 0, 0);
            titles.addView(s);
        }
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);
        return card;
    }

    /** 卡片内横向按钮/控件行（水平滚动，避免小屏溢出）。 */
    public static HorizontalScrollView flow(Context c, View... views) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(c, 8), 0, 0);
        if (views != null) {
            for (View v : views) {
                if (v != null) row.addView(v);
            }
        }
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(row);
        return hs;
    }

    /** 普通文本行（可包含说明/静态索引）。 */
    public static TextView note(Context c, String text, int color) {
        TextView t = tv(c, text, 11, color, false, false);
        t.setPadding(0, dp(c, 7), 0, dp(c, 2));
        return t;
    }

    public static void add(Context c, LinearLayout parent, View v) {
        parent.addView(v);
    }
}
