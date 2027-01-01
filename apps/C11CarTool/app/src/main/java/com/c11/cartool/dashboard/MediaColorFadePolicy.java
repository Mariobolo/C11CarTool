package com.c11.cartool.dashboard;

/**
 * 主题 v1.21 媒体封面主色/次色的纯 Java 过渡策略：
 * 切歌后 760ms 指数缓动到新颜色；无歌（hasTrack=false）后保留旧颜色 900ms 供主题淡出，超时清空。
 * 仅色彩计算，不读取媒体、不依赖 Android；真实封面 Bitmap 由数据源提供后接入。
 */
final class MediaColorFadePolicy {
    static final long COLOR_FADE_MS = 760L;
    static final long NO_TRACK_HOLD_MS = 900L;
    private static final double NORM = 1.0 - Math.exp(-4.0);
    private MediaColorFadePolicy() { }

    /** 0..1 的归一化指数缓动：elapsed=0→0，elapsed≥760→1。 */
    static double progress(long elapsedMs) {
        if (elapsedMs <= 0) return 0.0;
        if (elapsedMs >= COLOR_FADE_MS) return 1.0;
        return (1.0 - Math.exp(-4.0 * elapsedMs / COLOR_FADE_MS)) / NORM;
    }

    /** 解析 #RRGGBB 或 #AARRGGBB；空/非法返回 0（透明）。 */
    static int parseColor(String s) {
        if (s == null) return 0;
        String t = s.trim();
        if (!t.startsWith("#")) return 0;
        t = t.substring(1);
        if (t.length() == 6) t = "FF" + t;
        if (t.length() != 8) return 0;
        try {
            long v = Long.parseLong(t, 16);
            return (int) v;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static String formatColor(int argb) {
        if (argb == 0) return "";
        return String.format(java.util.Locale.US, "#%08X", argb);
    }

    /** ARGB 分量线性插值；t 钳制 0..1。 */
    static int lerpArgb(int from, int to, double t) {
        double k = t <= 0 ? 0 : (t >= 1 ? 1 : t);
        int a = (int) Math.round(((from >>> 24) & 0xFF) + (((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * k);
        int r = (int) Math.round(((from >>> 16) & 0xFF) + (((to >>> 16) & 0xFF) - ((from >>> 16) & 0xFF)) * k);
        int g = (int) Math.round(((from >>> 8) & 0xFF) + (((to >>> 8) & 0xFF) - ((from >>> 8) & 0xFF)) * k);
        int b = (int) Math.round((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * k);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** 单通道（如 coverColor / coverColorAlt）的平滑状态；由数据源每帧喂 raw，再取显示值。 */
    static final class Smoother {
        private int current, from, target;
        private long startMs;
        private boolean active;
        private String lastRaw = "";
        private long noTrackSince = Long.MIN_VALUE;

        /**
         * @param nowMs 当前帧单调时间
         * @param rawColor 数据源当前原始颜色字符串（空串/非法表示无封面主色）
         * @param hasTrack 是否仍有曲目；false 时启动/继续 900ms 无歌保留窗
         */
        void accept(long nowMs, String rawColor, boolean hasTrack) {
            String raw = rawColor == null ? "" : rawColor.trim();
            int parsed = parseColor(raw);
            if (hasTrack && parsed != 0) {
                noTrackSince = Long.MIN_VALUE;
                if (raw.equals(lastRaw)) return;
                lastRaw = raw;
                from = current;
                target = parsed;
                startMs = nowMs;
                if (current == 0 || current == target) {
                    current = target;
                    active = false;
                } else {
                    active = true;
                }
                return;
            }
            // 无曲目（或没有有效颜色）：保留旧值 900ms 后清空。
            if (noTrackSince == Long.MIN_VALUE) noTrackSince = nowMs;
            if (nowMs - noTrackSince >= NO_TRACK_HOLD_MS) {
                current = 0;
                target = 0;
                from = 0;
                active = false;
                lastRaw = "";
            }
        }

        /** 当前显示颜色（ARGB整数；0 表示空）。推进指数缓动；到达 760ms 后落定。 */
        int valueAt(long nowMs) {
            if (active) {
                long el = nowMs - startMs;
                if (el >= COLOR_FADE_MS) {
                    current = target;
                    active = false;
                } else {
                    current = lerpArgb(from, target, progress(el));
                }
            }
            return current;
        }

        /** 当前显示颜色字符串；空为 ""。 */
        String valueStringAt(long nowMs) {
            return formatColor(valueAt(nowMs));
        }

        boolean isActive() { return active; }

        /** 是否仍在渐变，或处于无歌 900ms 保留窗内（需要宿主继续重绘）。 */
        boolean activeOrHolding(long nowMs) {
            if (active) return true;
            return current != 0 && noTrackSince != Long.MIN_VALUE
                    && (nowMs - noTrackSince) < NO_TRACK_HOLD_MS;
        }
    }
}
