import com.c11.dvr.rec.SentrySession;
import com.c11.dvr.rec.SentryStandbyGate;
import com.c11.dvr.rec.StandbyDetector;

/**
 * [0.1.0-rc.16 S3] 纯 Java 自测：SentryStandbyGate + SentrySession + StandbyDetector。
 * 不依赖 Android；不启动相机/编码器/服务。
 */
public final class SentryStandbyGateSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static byte[] uniform(int v) {
        byte[] g = new byte[256];
        java.util.Arrays.fill(g, (byte) v);
        return g;
    }

    private static byte[] block(int base, int block) {
        byte[] g = uniform(base);
        for (int y = 4; y < 12; y++) for (int x = 4; x < 12; x++) g[y * 16 + x] = (byte) block;
        return g;
    }

    private static void parkedInputs(SentrySession s, long now, boolean parked) {
        s.updateInputs(now, true, parked, true, parked, true, parked ? 0.0 : 30.0, true, false);
    }

    public static void main(String[] args) {
        SentrySession s = new SentrySession();
        SentryStandbyGate gate = new SentryStandbyGate(s, new StandbyDetector());
        byte[] g1 = uniform(30);
        byte[] gSmall = uniform(32);
        byte[] g2 = block(30, 200);

        ok("default OFF", s.state() == SentrySession.State.OFF);
        ok("OFF: grid ignored (false)", !gate.feedGrid(g1, 1000) && !gate.feedGrid(g2, 1100));
        ok("OFF: no state change", s.state() == SentrySession.State.OFF);

        s.setUserEnabled(true);
        ok("enable -> IDLE", s.state() == SentrySession.State.IDLE);
        ok("IDLE: baseline/trigger grid both ignored", !gate.feedGrid(g1, 2000) && !gate.feedGrid(g2, 2100));
        ok("IDLE: stays IDLE", s.state() == SentrySession.State.IDLE);

        parkedInputs(s, 3000, true);
        s.tick(6001);
        ok("parked/locked/ACC-off debounce -> ARMED", s.state() == SentrySession.State.ARMED);

        ok("ARMED: first frame is baseline (no trigger)", !gate.feedGrid(g1, 7000));
        ok("ARMED: same frame no trigger", !gate.feedGrid(g1, 7100));
        ok("ARMED: small luma diff below threshold no trigger", !gate.feedGrid(gSmall, 7200));
        ok("ARMED: large changed block triggers", gate.feedGrid(g2, 7300));
        ok("trigger moves ARMED -> ACTIVE", s.state() == SentrySession.State.ACTIVE);

        ok("ACTIVE: same frame again no re-trigger", !gate.feedGrid(g2, 7400));
        ok("ACTIVE: stays ACTIVE", s.state() == SentrySession.State.ACTIVE);

        ok("ACTIVE: new motion triggers/extends hold", gate.feedGrid(g1, 8000));
        ok("ACTIVE: still ACTIVE after extension", s.state() == SentrySession.State.ACTIVE);
        s.tick(37999);
        ok("ACTIVE: hold not expired before 30s", s.state() == SentrySession.State.ACTIVE);
        s.tick(38000);
        ok("ACTIVE: hold expired -> ARMED", s.state() == SentrySession.State.ARMED);

        parkedInputs(s, 39000, false);
        ok("input not parked -> IDLE/disarm", s.state() == SentrySession.State.IDLE);
        ok("disarmed: gate resets and refuses grids", !gate.feedGrid(g1, 40000) && !gate.feedGrid(g2, 40100));
        ok("disarmed: stays IDLE", s.state() == SentrySession.State.IDLE);

        parkedInputs(s, 41000, true);
        s.tick(44001);
        ok("re-arm after debounce -> ARMED", s.state() == SentrySession.State.ARMED);
        ok("re-arm: first frame is baseline again (no stale prevLuma)", !gate.feedGrid(g2, 45000));
        ok("re-arm: changed frame triggers after baseline", gate.feedGrid(g1, 45100));
        ok("re-arm: trigger -> ACTIVE", s.state() == SentrySession.State.ACTIVE);

        s.onStorage(false, "usb removed");
        ok("storage unavailable -> FAULT", s.state() == SentrySession.State.FAULT);
        ok("FAULT: grid ignored/resets", !gate.feedGrid(g1, 46000) && !gate.feedGrid(g2, 46100));
        ok("FAULT: stays FAULT", s.state() == SentrySession.State.FAULT);
        s.onStorage(true, "usb ok");
        ok("storage restored -> IDLE", s.state() == SentrySession.State.IDLE);

        parkedInputs(s, 47000, true);
        s.tick(50001);
        ok("fault recovery re-arm -> ARMED", s.state() == SentrySession.State.ARMED);
        ok("fault recovery: baseline needed again", !gate.feedGrid(g1, 51000));

        ok("invalid grid: null/short/empty rejected safely",
                !gate.feedGrid(null, 52000) && !gate.feedGrid(new byte[10], 52100)
                        && !gate.feedGrid(new byte[0], 52200));
        ok("invalid grid: session state unchanged", s.state() == SentrySession.State.ARMED);

        s.setUserEnabled(false);
        ok("user disabled -> OFF", s.state() == SentrySession.State.OFF);
        ok("OFF after disable: grid ignored", !gate.feedGrid(g1, 53000));

        ok("null session safe", !new SentryStandbyGate(null, new StandbyDetector()).feedGrid(g2, 1));
        ok("null detector safe", !new SentryStandbyGate(new SentrySession(), null).feedGrid(g2, 1));
        gate.reset();
        ok("reset safe", true);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
