import com.c11.dvr.remote.RemoteStreamPacket;
import com.c11.dvr.remote.RemoteStreamQueue;

/** [0.1.0-rc.19] 纯 Java 自测：远程流消息打包/解析 + 有界 GOP 队列（不依赖 Android/网络）。 */
public final class RemoteStreamQueueSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static byte[] bytes(int n, int v) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (v + i);
        return b;
    }

    public static void main(String[] args) {
        byte[] cfg = bytes(12, 0x11);
        byte[] avcc1 = bytes(8, 0x21);
        byte[] avcc2 = bytes(5, 0x31);
        long pts = 0x0102030405060708L;

        // ---- packet format ----
        byte[] c = RemoteStreamPacket.config(cfg);
        ok("config packet = 1 + record", c.length == 13 && c[0] == 1 && c[1] == 0x11 && c[12] == (byte) 0x1C);
        RemoteStreamPacket.Parsed pc = RemoteStreamPacket.parse(c);
        ok("config parse roundtrip", pc != null && pc.type == 1 && java.util.Arrays.equals(pc.configRecord, cfg));

        byte[] f = RemoteStreamPacket.frame(true, pts, avcc1);
        ok("frame packet = 2 + flags + 8B ptsUs BE + avcc",
                f.length == 10 + avcc1.length && f[0] == 2 && f[1] == 1
                        && f[2] == 0x01 && f[3] == 0x02 && f[4] == 0x03 && f[5] == 0x04
                        && f[6] == 0x05 && f[7] == 0x06 && f[8] == 0x07 && f[9] == 0x08
                        && f[10] == 0x21);
        RemoteStreamPacket.Parsed pf = RemoteStreamPacket.parse(f);
        ok("frame parse roundtrip", pf != null && pf.type == 2 && pf.keyframe && pf.ptsUs == pts
                && java.util.Arrays.equals(pf.avcc, avcc1));
        byte[] fn = RemoteStreamPacket.frame(false, 123L, avcc2);
        RemoteStreamPacket.Parsed pn = RemoteStreamPacket.parse(fn);
        ok("non-key frame flags=0 and pts 123", pn != null && !pn.keyframe && pn.ptsUs == 123L && pn.avcc.length == 5);
        ok("invalid packet safe null",
                RemoteStreamPacket.parse(null) == null && RemoteStreamPacket.parse(new byte[0]) == null
                        && RemoteStreamPacket.parse(new byte[]{9, 1, 2}) == null
                        && RemoteStreamPacket.parse(new byte[]{1}) == null
                        && RemoteStreamPacket.parse(new byte[]{2, 1, 0, 0, 0, 0, 0, 0, 0, 0}) == null);
        boolean threwEmptyCfg = false, threwEmptyAu = false;
        try { RemoteStreamPacket.config(null); } catch (IllegalArgumentException e) { threwEmptyCfg = true; }
        try { RemoteStreamPacket.frame(true, 1L, new byte[0]); } catch (IllegalArgumentException e) { threwEmptyAu = true; }
        ok("empty config/avcc rejected", threwEmptyCfg && threwEmptyAu);
        ok("negative/large pts encoded big-endian", RemoteStreamPacket.parse(
                RemoteStreamPacket.frame(false, -1L, avcc2)).ptsUs == -1L);

        // ---- queue policy ----
        RemoteStreamQueue q = new RemoteStreamQueue(4);
        ok("initial: needKey, empty, no config", q.needKey() && q.size() == 0 && !q.hasConfig()
                && q.capacity() == 4 && q.framesDropped() == 0);
        ok("non-key before any config/IDR dropped", !q.offerFrame(false, 10L, avcc2)
                && q.size() == 0 && q.framesDropped() == 1 && q.needKey());
        q.offerConfigRecord(cfg);
        ok("config queued, clears and waits key", q.hasConfig() && q.size() == 1 && q.needKey());
        ok("non-key while waiting key dropped; config stays", !q.offerFrame(false, 20L, avcc2)
                && q.size() == 1 && q.framesDropped() == 2);
        ok("IDR accepted; config re-queued before it", q.offerFrame(true, 30L, avcc1)
                && q.size() == 2 && !q.needKey() && q.framesDropped() == 2 && q.framesEnqueued() == 1);
        byte[] p0 = q.poll();
        byte[] p1 = q.poll();
        ok("poll order: config packet then IDR frame",
                p0 != null && p0[0] == 1 && p1 != null && p1[0] == 2 && p1[1] == 1
                        && RemoteStreamPacket.parse(p1).ptsUs == 30L);
        ok("empty poll null", q.poll() == null && q.size() == 0);
        ok("non-key accepted after GOP started", q.offerFrame(false, 40L, avcc2) && q.size() == 1);
        q.offerFrame(false, 41L, avcc2);
        q.offerFrame(false, 42L, avcc2);
        q.offerFrame(false, 43L, avcc2);
        ok("fill to capacity 4", q.size() == 4 && q.remainingCapacity() == 0 && q.framesDropped() == 2);
        ok("overflow non-key -> drop + needKey", !q.offerFrame(false, 44L, avcc2)
                && q.size() == 4 && q.needKey() && q.framesDropped() == 3);
        ok("further non-key dropped while needKey", !q.offerFrame(false, 45L, avcc2)
                && q.size() == 4 && q.framesDropped() == 4);
        // IDR arrives with needKey: clear old GOP, requeue config + IDR (even though queue was full)
        ok("IDR after overflow resets queue with config+IDR", q.offerFrame(true, 50L, avcc1)
                && q.size() == 2 && !q.needKey() && q.framesDropped() == 4);
        byte[] r0 = q.poll();
        byte[] r1 = q.poll();
        ok("reset queue content config+IDR(50)", r0 != null && r0[0] == 1 && r1 != null
                && RemoteStreamPacket.parse(r1).keyframe && RemoteStreamPacket.parse(r1).ptsUs == 50L);

        // capacity==1: IDR would need config+frame; capacity 2 works, capacity 1 documented edge
        RemoteStreamQueue q2 = new RemoteStreamQueue(2);
        q2.offerConfigRecord(cfg);
        ok("cap2: IDR clears and queues config+IDR (size 2)", q2.offerFrame(true, 60L, avcc1)
                && q2.size() == 2 && !q2.needKey());
        RemoteStreamQueue q1 = new RemoteStreamQueue(1);
        q1.offerConfigRecord(cfg);
        ok("cap1 edge: IDR tries config+frame, frame dropped, needKey reset (documented limit)",
                !q1.offerFrame(true, 61L, avcc1) && q1.needKey() && q1.size() == 1);

        // config change mid-stream resets
        RemoteStreamQueue q3 = new RemoteStreamQueue(10);
        q3.offerConfigRecord(cfg);
        q3.offerFrame(true, 70L, avcc1);
        q3.offerFrame(false, 71L, avcc2);
        byte[] cfg2 = bytes(10, 0x55);
        q3.offerConfigRecord(cfg2);
        ok("re-config clears old frames/waits key", q3.size() == 1 && q3.needKey()
                && q3.poll()[0] == 1 && q3.poll() == null);
        q3.clearOutgoing();
        ok("clearOutgoing empties/config cleared/needKey",
                q3.size() == 0 && !q3.hasConfig() && q3.needKey() && q3.poll() == null);

        // invalid avcc/null dropped safely
        RemoteStreamQueue q4 = new RemoteStreamQueue(4);
        long before = q4.framesDropped();
        ok("null/empty avcc dropped safely", !q4.offerFrame(true, 1L, null)
                && !q4.offerFrame(true, 1L, new byte[0]) && q4.framesDropped() == before + 2);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
