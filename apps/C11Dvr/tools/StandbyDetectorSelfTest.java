import com.c11.dvr.rec.StandbyDetector;

/** 纯 Java 自测：StandbyDetector（MotionDetector 包装）。 */
public final class StandbyDetectorSelfTest {
    static int pass = 0, fail = 0;
    static void check(boolean c, String m) { if (c) { pass++; System.out.println("PASS " + m); } else { fail++; System.out.println("FAIL " + m); } }
    static byte[] frame(int w, int h, int base, int bx, int by, int bw, int bh, int block) {
        byte[] f = new byte[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
            f[y * w + x] = (byte) ((x >= bx && x < bx + bw && y >= by && y < by + bh) ? block : base);
        return f;
    }
    public static void main(String[] a) {
        int W = 64, H = 48;
        StandbyDetector d = new StandbyDetector();
        byte[] base = frame(W, H, 40, 0, 0, 0, 0, 40);
        check(!d.feedFrame(base, W, H, W, 1000), "first baseline frame no trigger");
        check(!d.feedFrame(base, W, H, W, 1200), "same frame no trigger");
        byte[] moved = frame(W, H, 40, 16, 12, 32, 24, 220);
        boolean trig = d.feedFrame(moved, W, H, W, 1400);
        check(trig, "large changed block triggers");
        check(d.lastMotionAt() == 1400, "lastMotionAt updated");
        check(d.lastScore() == 100, "score=1.0");
        check(!d.feedFrame(moved, W, H, W, 1600), "same moved frame again no trigger (prev updated)");
        d.reset();
        check(!d.feedFrame(base, W, H, W, 2000), "after reset baseline initializes prev, no trigger");
        check(!d.feedFrame(base, W, H, W, 2200), "after reset same frame no trigger");
        // lumaGrid: 16x16 = 256; baseline then changed block
        byte[] g1 = new byte[256]; java.util.Arrays.fill(g1, (byte) 30);
        check(!d.feedGrid(g1, 3000), "grid baseline no trigger");
        byte[] g2 = new byte[256]; java.util.Arrays.fill(g2, (byte) 30);
        for (int y = 4; y < 12; y++) for (int x = 4; x < 12; x++) g2[y * 16 + x] = (byte) 200;
        check(d.feedGrid(g2, 3200), "grid changed block triggers");
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
