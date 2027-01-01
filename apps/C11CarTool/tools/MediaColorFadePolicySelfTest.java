package com.c11.cartool.dashboard;

/** v1.21 媒体封面色切歌 760ms 指数缓动 / 无歌 900ms 保留纯 JVM 自测。 */
public final class MediaColorFadePolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static void near(String name, double a, double b, double tol) {
        ok(name + " actual=" + a + " expected=" + b, Math.abs(a - b) <= tol);
    }
    public static void main(String[] args) {
        near("progress 0 = 0", MediaColorFadePolicy.progress(0), 0.0, 1e-12);
        near("progress 760 = 1", MediaColorFadePolicy.progress(760), 1.0, 1e-12);
        ok("progress monotonic and half > 0.5", MediaColorFadePolicy.progress(380) > 0.5
                && MediaColorFadePolicy.progress(380) < MediaColorFadePolicy.progress(600)
                && MediaColorFadePolicy.progress(600) < 1.0);
        ok("parse #RRGGBB adds FF alpha", MediaColorFadePolicy.parseColor("#112233") == 0xFF112233);
        ok("parse #AARRGGBB keeps alpha", MediaColorFadePolicy.parseColor("#80112233") == 0x80112233);
        ok("parse invalid -> 0", MediaColorFadePolicy.parseColor(null) == 0
                && MediaColorFadePolicy.parseColor("") == 0 && MediaColorFadePolicy.parseColor("--") == 0
                && MediaColorFadePolicy.parseColor("#12") == 0);
        ok("format ARGB and empty", "#FF112233".equals(MediaColorFadePolicy.formatColor(0xFF112233))
                && "#80112233".equals(MediaColorFadePolicy.formatColor(0x80112233))
                && "".equals(MediaColorFadePolicy.formatColor(0)));
        ok("lerp endpoints", MediaColorFadePolicy.lerpArgb(0xFF112233, 0xFF445566, 0) == 0xFF112233
                && MediaColorFadePolicy.lerpArgb(0xFF112233, 0xFF445566, 1) == 0xFF445566);
        int mid = MediaColorFadePolicy.lerpArgb(0xFF000000, 0xFFFFFFFF, 0.5);
        ok("lerp midpoint ~0xFF808080", mid == 0xFF808080 || mid == 0xFF7F7F7F);

        MediaColorFadePolicy.Smoother s = new MediaColorFadePolicy.Smoother();
        ok("initial empty", s.valueAt(0) == 0 && "".equals(s.valueStringAt(0)));
        s.accept(500, "#FF112233", true);
        ok("first valid color applies immediately", s.valueAt(500) == 0xFF112233 && !s.isActive());
        s.accept(1000, "#FF445566", true);
        ok("new song starts 760ms fade from old", s.valueAt(1000) == 0xFF112233 && s.isActive());
        int expectedHalf = MediaColorFadePolicy.lerpArgb(0xFF112233, 0xFF445566, MediaColorFadePolicy.progress(380));
        ok("fade at +380ms matches exponential lerp", s.valueAt(1380) == expectedHalf && s.isActive());
        ok("fade settles at +760ms", s.valueAt(1760) == 0xFF445566 && !s.isActive());
        s.accept(2000, "", false);
        ok("no-track keeps old color inside 900ms hold", s.valueAt(2500) == 0xFF445566
                && "#FF445566".equals(s.valueStringAt(2899)));
        s.accept(2900, "", false);
        ok("no-track clears after 900ms", s.valueAt(2900) == 0 && "".equals(s.valueStringAt(2900)));
        s.accept(3000, "#112233", true);
        ok("valid color after clear applies immediately", s.valueAt(3000) == 0xFF112233);
        s.accept(4000, "", false);
        s.accept(4300, "#FF445566", true);
        ok("new song during no-track hold cancels clearing", s.valueAt(4060) == 0xFF112233 && s.isActive());
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
