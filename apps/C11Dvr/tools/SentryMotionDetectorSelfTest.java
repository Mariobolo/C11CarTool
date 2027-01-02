import com.c11.dvr.rec.SentryMotionDetector;
import com.c11.dvr.rec.SentryMotionGate;
import com.c11.dvr.rec.SentrySession;

import java.util.Arrays;

public final class SentryMotionDetectorSelfTest {
    private static int pass = 0, fail = 0;
    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }
    private static byte[] solid(int v) {
        byte[] b = new byte[SentryMotionDetector.GRID_SIZE];
        Arrays.fill(b, (byte) v);
        return b;
    }
    private static void rect(byte[] blocks, int bx, int by, int w, int h, int v) {
        for (int y = by; y < by + h; y++) for (int x = bx; x < bx + w; x++) blocks[y * SentryMotionDetector.GRID_W + x] = (byte) v;
    }

    public static void main(String[] args) {
        try {
            // 1) 首帧基线，不报警
            SentryMotionDetector d = new SentryMotionDetector();
            ok("first frame initializes baseline without event", !d.feedBlocks(solid(100), 0L) && d.frames() == 1 && d.lastEventAtMs() < 0 && d.lastActiveBlocks() == 0);
            // 2) 静止画面不报
            boolean any = false;
            for (int i = 1; i <= 10; i++) any |= d.feedBlocks(solid(100), i * 500L);
            ok("static frames never alert", !any && d.lastActiveBlocks() == 0 && d.lastLargestGroup() == 0 && d.consecutiveHits() == 0);
            // 3) 整帧亮度漂移被扣除
            byte[] bright = solid(130);
            any = false;
            any |= d.feedBlocks(bright, 6500L);
            double firstShift = d.lastGlobalShift();
            for (int i = 2; i <= 5; i++) any |= d.feedBlocks(bright, 6000L + i * 500L);
            ok("global brightness shift +30 suppressed", !any && Math.abs(firstShift - 30.0) < 0.01 && d.lastActiveBlocks() == 0);
            // 4) 孤立小块/噪声不成团不报警
            SentryMotionDetector iso = new SentryMotionDetector();
            iso.feedBlocks(solid(100), 0L);
            any = false;
            for (int i = 1; i <= 6; i++) {
                byte[] f = solid(100);
                f[5] = (byte) 180; f[20] = (byte) 180; f[300] = (byte) 20; // 三个互不相邻单块
                any |= iso.feedBlocks(f, i * 500L);
            }
            ok("isolated noise blocks below group threshold never alert", !any && iso.lastLargestGroup() == 1 && iso.lastEventAtMs() < 0);
            // 5) 2×2 成团连续3拍触发
            SentryMotionDetector g = new SentryMotionDetector();
            g.feedBlocks(solid(100), 0L);
            byte[] obj = solid(100);
            rect(obj, 10, 6, 2, 2, 160);
            boolean r1 = g.feedBlocks(obj, 500L);
            boolean r2 = g.feedBlocks(obj, 1000L);
            boolean r3 = g.feedBlocks(obj, 1500L);
            ok("grouped 2x2 change confirms on 3rd consecutive tick", !r1 && !r2 && r3 && g.lastEventAtMs() == 1500L && g.lastActiveBlocks() == 4 && g.lastLargestGroup() == 4);
            // 6) 冷却期内不重复 + 背景逐渐吸收静止形状
            any = false;
            boolean absorbed = false;
            for (int i = 1; i <= 20; i++) {
                boolean e = g.feedBlocks(obj, 1500L + i * 500L);
                any |= e;
                if (!e && g.lastLargestGroup() == 0) absorbed = true;
            }
            ok("cooldown suppresses repeats and background absorbs static change", !any && absorbed && g.lastEventAtMs() == 1500L);
            // 7) 冷却后可再次触发（自定义冷却 1000ms）
            SentryMotionDetector cd = new SentryMotionDetector(SentryMotionDetector.DEFAULT_DIFF_THRESHOLD, 4, 3, 1000L);
            cd.feedBlocks(solid(100), 0L);
            boolean e1 = cd.feedBlocks(obj, 500L) | cd.feedBlocks(obj, 1000L) | cd.feedBlocks(obj, 1500L);
            boolean e2 = cd.feedBlocks(obj, 2000L) | cd.feedBlocks(obj, 2500L) | cd.feedBlocks(obj, 3000L);
            ok("event can repeat after cooldown and 3 fresh ticks", e1 && e2 && cd.lastEventAtMs() == 3000L);
            // 8) 整帧漂移 + 局部成团仍可触发
            SentryMotionDetector mix = new SentryMotionDetector();
            mix.feedBlocks(solid(100), 0L);
            byte[] mixF = solid(120);
            rect(mixF, 20, 10, 2, 2, 200); // 相对(100+20)=120 局部+80
            boolean m1 = mix.feedBlocks(mixF, 500L), m2 = mix.feedBlocks(mixF, 1000L), m3 = mix.feedBlocks(mixF, 1500L);
            ok("global drift with local grouped change still alerts", !m1 && !m2 && m3 && mix.lastGlobalShift() > 10.0 && mix.lastLargestGroup() == 4);
            // 9) 亮度帧下采样 + stride 忽略填充
            SentryMotionDetector lum = new SentryMotionDetector();
            int w = 64, h = 36, stride = 70;
            byte[] frame = new byte[stride * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) frame[y * stride + x] = (byte) 80;
            for (int y = 0; y < h; y++) for (int x = w; x < stride; x++) frame[y * stride + x] = (byte) 255; // padding must be ignored
            boolean l0 = lum.feedLuma(frame, w, h, stride, 0L);
            for (int by = 6; by <= 7; by++) for (int bx = 10; bx <= 11; bx++) {
                for (int y = by * 2; y < by * 2 + 2; y++) for (int x = bx * 2; x < bx * 2 + 2; x++) frame[y * stride + x] = (byte) 200;
            }
            boolean l1 = lum.feedLuma(frame, w, h, stride, 500L);
            boolean l2 = lum.feedLuma(frame, w, h, stride, 1000L);
            boolean l3 = lum.feedLuma(frame, w, h, stride, 1500L);
            ok("luma downsample honors stride and detects 4-block group", !l0 && !l1 && !l2 && l3 && lum.lastLargestGroup() == 4 && lum.lastGlobalShift() < 1.0);
            // 10) reset 后首帧重新当背景
            g.reset();
            ok("reset clears baseline/counters", g.frames() == 0 && g.lastEventAtMs() < 0 && !g.feedBlocks(obj, 99999L));
            // 11) 非法输入不抛异常不触发
            boolean bad = g.feedBlocks(null, 1L) || g.feedBlocks(new byte[10], 2L) || g.feedLuma(null, 64, 36, 64, 3L) || g.feedLuma(new byte[10], 64, 36, 64, 4L) || g.feedLuma(new byte[100], 31, 18, 31, 5L);
            ok("invalid inputs return false safely", !bad);
            // 12) 参数校验
            boolean iae = false;
            try { new SentryMotionDetector(0, 4, 3, 1000L); } catch (IllegalArgumentException e) { iae = true; }
            boolean iae2 = false;
            try { new SentryMotionDetector(24, 0, 3, 1000L); } catch (IllegalArgumentException e) { iae2 = true; }
            boolean iae3 = false;
            try { new SentryMotionDetector(24, 4, 3, -1L); } catch (IllegalArgumentException e) { iae3 = true; }
            ok("invalid constructor params rejected", iae && iae2 && iae3);
            // 13) 门控：未启用/OFF 时 fail-closed 不馈入检测器
            SentrySession s = new SentrySession();
            SentryMotionDetector gd = new SentryMotionDetector();
            SentryMotionGate gate = new SentryMotionGate(s, gd);
            boolean gOff = gate.feedBlocks(solid(100), 0L) || gate.feedBlocks(obj, 500L);
            ok("gate disabled/OFF returns false and resets detector", !gOff && gd.frames() == 0 && s.state() == SentrySession.State.OFF);
            // 14) ARMED 后门控驱动检测，第3拍触发并使 SentrySession 进入 ACTIVE
            s.setUserEnabled(true);
            s.updateInputs(1000L, true, true, true, true, true, 0.0, true, false);
            s.tick(4000L); // parked debounce 3s -> ARMED
            ok("session armed after parked+locked debounce", s.state() == SentrySession.State.ARMED);
            boolean g0 = gate.feedBlocks(solid(100), 5000L);
            boolean g1 = gate.feedBlocks(obj, 5500L);
            boolean g2 = gate.feedBlocks(obj, 6000L);
            boolean g3 = gate.feedBlocks(obj, 6500L);
            ok("gate feeds armed detector and triggers ACTIVE on 3rd tick", !g0 && !g1 && !g2 && g3 && s.state() == SentrySession.State.ACTIVE && gd.lastEventAtMs() == 6500L);
            // 15) 禁用在 ACTIVE 时立即 OFF 并清基线；再次 feed 不触发
            s.setUserEnabled(false);
            boolean gAfter = gate.feedBlocks(obj, 7000L);
            ok("disable stops active session and resets gate baseline", !gAfter && s.state() == SentrySession.State.OFF && gd.frames() == 0);
            // 16) 门控非法 detector 参数抛 IAE
            boolean gateIae = false;
            try { new SentryMotionGate(null, gd); } catch (IllegalArgumentException e) { gateIae = true; }
            ok("gate rejects null session", gateIae);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
