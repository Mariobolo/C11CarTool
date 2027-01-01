package com.c11.cartool.dashboard;

import org.json.JSONObject;

/**
 * 主题 v1.21 `transition.enter.sweep`（指针自检扫表）的纯 Java 时序策略。
 *
 * <p>enter.sweep 仅用于进场：从 startRotate 扫到 peakRotate（forwardMs，forwardEasing），
 * 停留 holdMs，再回落到该层自身动态 rotate 真实角度（backMs，backEasing）；期间输出绝对角度，
 * 不与图层自身 rotate 重复叠加。总进场时长 = delayMs + max(durationMs, forwardMs+holdMs+backMs)。</p>
 */
final class TransitionSweepPolicy {
    private TransitionSweepPolicy() { }

    static JSONObject sweep(JSONObject enter) {
        return enter == null ? null : enter.optJSONObject("sweep");
    }

    static long totalMs(JSONObject enter) {
        JSONObject sw = sweep(enter);
        double delay = Math.max(0, rawNum(enter, "delayMs", 0));
        double dur = Math.max(1, rawNum(enter, "durationMs", 560));
        if (sw != null) {
            double sweepTotal = Math.max(0, rawNum(sw, "forwardMs", 0))
                    + Math.max(0, rawNum(sw, "holdMs", 0))
                    + Math.max(0, rawNum(sw, "backMs", 0));
            dur = Math.max(dur, sweepTotal);
        }
        return Math.round(delay + dur);
    }

    /** 返回 enter.sweep 的绝对角度；无 sweep 返回 realRotate；尚未开始返回 startRotate。 */
    static double angleAt(JSONObject enter, long elapsedMs, double realRotate) {
        JSONObject sw = sweep(enter);
        if (sw == null) return realRotate;
        double delay = Math.max(0, rawNum(enter, "delayMs", 0));
        double t = elapsedMs - delay;
        double start = rawNum(sw, "startRotate", 0);
        double peak = rawNum(sw, "peakRotate", 0);
        double forward = Math.max(0, rawNum(sw, "forwardMs", 0));
        double hold = Math.max(0, rawNum(sw, "holdMs", 0));
        double back = Math.max(0, rawNum(sw, "backMs", 0));
        if (t <= 0) return start;
        if (forward > 0 && t < forward) {
            return lerp(start, peak, ease(rawStr(sw, "forwardEasing", "easeOut"), t / forward));
        }
        if (t < forward + hold) return peak;
        double bt = t - forward - hold;
        if (back > 0 && bt < back) {
            return lerp(peak, realRotate, ease(rawStr(sw, "backEasing", "easeInOut"), bt / back));
        }
        return realRotate;
    }

    static boolean isSweeping(JSONObject enter, long elapsedMs) {
        JSONObject sw = sweep(enter);
        if (sw == null) return false;
        double delay = Math.max(0, rawNum(enter, "delayMs", 0));
        double total = Math.max(0, rawNum(sw, "forwardMs", 0))
                + Math.max(0, rawNum(sw, "holdMs", 0))
                + Math.max(0, rawNum(sw, "backMs", 0));
        double t = elapsedMs - delay;
        return t >= 0 && t < total;
    }

    private static double ease(String name, double u) {
        u = clamp(u, 0, 1);
        String n = name == null ? "" : name.trim();
        if ("linear".equals(n)) return u;
        if ("easeOut".equals(n)) return 1 - Math.pow(1 - u, 3);
        if ("easeIn".equals(n)) return u * u * u;
        // easeInOut / 默认
        return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2.0;
    }

    private static double rawNum(JSONObject o, String k, double def) {
        if (o == null) return def;
        Object v = o.opt(k);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? def : d;
        }
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); }
            catch (Throwable ignored) { return def; }
        }
        return def;
    }

    private static String rawStr(JSONObject o, String k, String def) {
        if (o == null) return def;
        Object v = o.opt(k);
        return v == null || v == JSONObject.NULL ? def : String.valueOf(v);
    }

    private static double clamp(double v, double a, double b) {
        return v < a ? a : (v > b ? b : v);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
