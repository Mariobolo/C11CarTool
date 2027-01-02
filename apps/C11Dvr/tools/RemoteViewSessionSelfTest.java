import com.c11.dvr.remote.RemoteViewSession;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** [0.1.0-rc.24] 纯 Java 自测：远程查看控制面状态机（假 Port；不接相机/网络）。 */
public final class RemoteViewSessionSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    static final class FakePort implements RemoteViewSession.Port {
        final List<Integer> starts = new ArrayList<Integer>();
        int stops = 0;
        boolean startResult = true;
        boolean throwStart = false, throwStop = false;

        @Override public boolean startChannel(int channel) {
            if (throwStart) throw new RuntimeException("start boom");
            starts.add(channel);
            return startResult;
        }
        @Override public void stopChannel() {
            stops++;
            if (throwStop) throw new RuntimeException("stop boom");
        }
    }

    public static void main(String[] args) {
        FakePort p = new FakePort();
        RemoteViewSession s = new RemoteViewSession(p);
        ok("default disabled + idle + channels {0,1,2} + idle 4000ms",
                !s.isEnabled() && s.state() == RemoteViewSession.State.IDLE
                        && s.activeChannel() == -1 && s.lastSeq() == 0 && s.idleStopMs() == 4000L
                        && Arrays.equals(RemoteViewSession.DEFAULT_CHANNELS, new int[]{0, 1, 2}));
        ok("disabled rejects watch and never calls port", !s.onWatch(1, 1, 1000L)
                && p.starts.isEmpty() && p.stops == 0 && s.state() == RemoteViewSession.State.IDLE);

        s.setEnabled(true, 1000L);
        ok("enable -> enabled IDLE", s.isEnabled() && s.state() == RemoteViewSession.State.IDLE);
        ok("invalid channel rejected without consuming seq",
                !s.onWatch(9, 1, 1100L) && s.lastSeq() == 0 && p.starts.isEmpty());
        ok("negative channel rejected", !s.onWatch(-1, 1, 1100L) && s.lastSeq() == 0);
        ok("stale/zero seq rejected", !s.onWatch(1, 0, 1100L) && s.lastSeq() == 0);

        ok("watch ch2 seq1 starts only ch2", s.onWatch(2, 1, 2000L)
                && s.state() == RemoteViewSession.State.STREAMING && s.activeChannel() == 2
                && p.starts.equals(Arrays.asList(2)) && p.stops == 0 && s.lastSeq() == 1);
        ok("same channel seq2 refreshes viewer without restart", s.onWatch(2, 2, 2500L)
                && p.starts.equals(Arrays.asList(2)) && p.stops == 0 && s.lastViewerAtMs() == 2500L);
        ok("stale seq1 ignored after seq2", !s.onWatch(0, 1, 2600L)
                && s.activeChannel() == 2 && p.starts.equals(Arrays.asList(2)) && p.stops == 0);
        ok("duplicate seq2 ignored", !s.onWatch(0, 2, 2600L)
                && s.activeChannel() == 2 && p.starts.equals(Arrays.asList(2)) && p.stops == 0);

        ok("watch different ch0 seq3 stops old then starts new", s.onWatch(0, 3, 3000L)
                && s.activeChannel() == 0 && p.stops == 1 && p.starts.equals(Arrays.asList(2, 0))
                && s.state() == RemoteViewSession.State.STREAMING && s.lastSeq() == 3);

        // idle timeout from last accepted watch (3000 + 4000 = 7000)
        ok("idle before 4000ms does not stop", !s.tick(6999L) && p.stops == 1
                && s.activeChannel() == 0 && s.state() == RemoteViewSession.State.STREAMING);
        ok("idle at 4000ms stops and releases", s.tick(7000L)
                && p.stops == 2 && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && "idle timeout".equals(s.lastError()));
        ok("tick on idle is no-op", !s.tick(8000L) && p.stops == 2);

        // stop command
        ok("watch ch1 seq4 starts again", s.onWatch(1, 4, 8000L) && s.activeChannel() == 1
                && p.starts.equals(Arrays.asList(2, 0, 1)) && p.stops == 2);
        ok("stop seq5 immediately stops stream", s.onStop(5, 8100L) && p.stops == 3
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastSeq() == 5);
        ok("stale stop seq5 ignored", !s.onStop(5, 8200L) && p.stops == 3 && s.lastSeq() == 5);
        ok("stop seq6 while idle accepted but no port call", s.onStop(6, 8300L)
                && p.stops == 3 && s.activeChannel() == -1 && s.lastSeq() == 6);

        // start failure (return false)
        p.startResult = false;
        ok("start returns false -> IDLE, no active channel, error", !s.onWatch(1, 7, 9000L)
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastError().contains("start channel failed") && s.lastSeq() == 7);
        p.startResult = true;
        ok("retry after failed start works with newer seq", s.onWatch(1, 8, 9100L)
                && s.activeChannel() == 1 && s.state() == RemoteViewSession.State.STREAMING
                && "".equals(s.lastError()));
        // switch channel with start failure: old channel must be stopped, state IDLE
        int beforeStops = p.stops, beforeStarts = p.starts.size();
        p.startResult = false;
        ok("switch to failing channel stops old first and stays IDLE", !s.onWatch(2, 9, 9200L)
                && p.stops == beforeStops + 1 && p.starts.size() == beforeStarts + 1
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE);
        p.startResult = true;

        // start exception
        p.throwStart = true;
        ok("start exception -> safe IDLE with error", !s.onWatch(1, 10, 10000L)
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastError().startsWith("start failed: RuntimeException"));
        p.throwStart = false;

        // stop exception best-effort clears active
        ok("recover start ch0 seq11", s.onWatch(0, 11, 11000L) && s.activeChannel() == 0);
        p.throwStop = true;
        ok("stop command with port exception still clears active", s.onStop(12, 11100L)
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastError().startsWith("stop failed: RuntimeException"));
        p.throwStop = false;

        // peer disconnect resets seq and stops active
        ok("start ch1 seq13", s.onWatch(1, 13, 12000L) && s.activeChannel() == 1);
        int st = p.stops;
        s.onPeerDisconnected(12100L);
        ok("peer disconnect stops active + resets seq + error", p.stops == st + 1
                && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastSeq() == 0 && "peer disconnected".equals(s.lastError()));
        ok("new peer seq1 accepted after disconnect", s.onWatch(2, 1, 13000L)
                && s.activeChannel() == 2 && s.lastSeq() == 1);

        // disable stops active, rejects, resets seq
        st = p.stops;
        s.setEnabled(false, 13100L);
        ok("disable stops active + resets seq + rejects watch", p.stops == st + 1
                && !s.isEnabled() && s.activeChannel() == -1 && s.state() == RemoteViewSession.State.IDLE
                && s.lastSeq() == 0 && "disabled".equals(s.lastError())
                && !s.onWatch(0, 1, 13200L) && s.activeChannel() == -1);
        s.setEnabled(true, 14000L);
        ok("re-enable accepts watch again", s.isEnabled() && s.onWatch(0, 1, 14100L)
                && s.activeChannel() == 0);

        // custom whitelist + idle disabled/0 + tick while disabled
        FakePort p2 = new FakePort();
        RemoteViewSession s2 = new RemoteViewSession(p2, new int[]{5}, 0L);
        s2.setEnabled(true, 0L);
        ok("custom whitelist rejects default ch0, accepts ch5", !s2.onWatch(0, 1, 100L)
                && s2.onWatch(5, 2, 100L) && s2.activeChannel() == 5);
        ok("idleStopMs=0 disables auto idle stop", !s2.tick(100000L) && s2.activeChannel() == 5);
        ok("negative idle clamped to 0, null allowed uses default",
                new RemoteViewSession(p2, null, -5L).idleStopMs() == 0L
                        && new RemoteViewSession(p2, null, 4000L).idleStopMs() == 4000L);
        boolean npe = false;
        try { new RemoteViewSession(null); } catch (IllegalArgumentException e) { npe = true; }
        ok("null port rejected with IAE", npe);
        ok("tick while disabled no-op", !new RemoteViewSession(p2).tick(1L));

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
