import com.c11.dvr.rec.FrameFeedHub;
import com.c11.dvr.rec.FrameFeedHub.Frame;
import com.c11.dvr.rec.FrameFeedHub.Subscriber;

import java.util.concurrent.atomic.AtomicLong;

public final class FrameFeedHubSelfTest {
    private static int pass = 0, fail = 0;
    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }
    private static byte[] data(int tag) { return new byte[]{(byte) tag, (byte) (tag >>> 8)}; }

    public static void main(String[] args) {
        try {
            FrameFeedHub hub = new FrameFeedHub();
            ok("publish with no subscriber returns false and keeps seq 0", !hub.publish(0, FrameFeedHub.TYPE_JPEG, data(1), 100L) && hub.lastSeq() == 0L);

            Subscriber s = hub.subscribe(0);
            ok("publish returns true with subscriber", hub.publish(0, FrameFeedHub.TYPE_JPEG, data(10), 1000L) && hub.subscriberCount(0) == 1);
            ok("single delivered frame fields preserved", s.hasPending());
            Frame f = s.pollLatest();
            ok("frame fields channel/type/bytes/seq/timestamp", f != null && f.channel == 0 && f.type == FrameFeedHub.TYPE_JPEG && f.seq == 1L && f.timestampMs == 1000L && f.bytes.length == 2 && f.bytes[0] == 10 && f.bytes[1] == 0);
            ok("poll clears slot and second poll null", !s.hasPending() && s.pollLatest() == null && s.deliveredCount() == 1L && s.droppedCount() == 0L);

            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(11), 2000L);
            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(12), 3000L);
            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(13), 4000L);
            Frame latest = s.pollLatest();
            ok("slow subscriber keeps newest and drops old pending", latest != null && latest.seq == 4L && latest.bytes[0] == 13 && s.droppedCount() == 2L && s.deliveredCount() == 2L);

            Subscriber fast = hub.subscribe(0);
            int got = 0;
            boolean order = true;
            long prev = -1;
            for (int i = 0; i < 5; i++) {
                hub.publish(0, FrameFeedHub.TYPE_JPEG, data(20 + i), 5000L + i);
                if (s.pollLatest() == null) order = false; else got++;
                Frame ff = fast.pollLatest();
                if (ff == null) order = false; else { got++; if (ff.seq <= prev) order = false; prev = ff.seq; }
            }
            ok("two subscribers get independent same sequence frames", order && got == 10 && s.deliveredCount() == 7L && fast.deliveredCount() == 5L && fast.droppedCount() == 0L);

            Subscriber c1 = hub.subscribe(1);
            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(30), 6000L);
            ok("channel isolation: ch1 unaffected by ch0 publish", !c1.hasPending() && c1.pollLatest() == null && hub.subscriberCount(0) == 2 && hub.subscriberCount(1) == 1);
            hub.publish(1, FrameFeedHub.TYPE_RAW, data(31), 6001L);
            Frame rf = c1.pollLatest();
            ok("ch1 raw frame delivered", rf != null && rf.channel == 1 && rf.type == FrameFeedHub.TYPE_RAW && rf.bytes[0] == 31);
            s.pollLatest(); fast.pollLatest(); // 清掉 ch0 当前 pending

            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(40), 7000L);
            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(41), 7001L);
            int cleared = hub.clearPending(0);
            ok("clearPending drops pending for all ch0 subscribers", cleared == 2 && !s.hasPending() && !fast.hasPending() && !c1.hasPending());
            hub.publish(0, FrameFeedHub.TYPE_JPEG, data(42), 7002L);
            ok("after clear next frame still delivered", s.pollLatest() != null && fast.pollLatest() != null);

            long fastDroppedBefore = fast.droppedCount();
            fast.close();
            fast.close(); // idempotent
            boolean pubAfter = hub.publish(0, FrameFeedHub.TYPE_JPEG, data(43), 8000L);
            ok("close removes subscriber idempotently and publish still goes to remaining", pubAfter && fast.isClosed() && fast.pollLatest() == null && hub.subscriberCount(0) == 1 && fast.deliveredCount() == 7L && fast.droppedCount() == fastDroppedBefore);
            ok("remaining subscriber still gets post-close frame", s.pollLatest() != null && s.hasPending() == false);
            s.close(); c1.close();
            ok("all unsubscribed -> publish false and counts zero", !hub.publish(0, FrameFeedHub.TYPE_JPEG, data(44), 9000L) && hub.subscriberCount(0) == 0 && hub.subscriberCount(1) == 0);

            // 非法参数
            boolean bad = false;
            try { hub.subscribe(-1); } catch (IllegalArgumentException e) { bad = true; }
            boolean bad2 = false;
            try { hub.publish(0, FrameFeedHub.TYPE_JPEG, null, 1L); } catch (IllegalArgumentException e) { bad2 = true; }
            boolean bad3 = false;
            try { hub.publish(-1, FrameFeedHub.TYPE_JPEG, data(1), 1L); } catch (IllegalArgumentException e) { bad3 = true; }
            ok("invalid channel/null data rejected", bad && bad2 && bad3);

            // 大量发布不增长内存：单槽只保留最后1帧
            Subscriber bulk = hub.subscribe(2);
            for (int i = 0; i < 20000; i++) hub.publish(2, FrameFeedHub.TYPE_JPEG, data(i), i);
            Frame bulkLast = bulk.pollLatest();
            ok("20000 publish keeps only latest slot", bulkLast != null && bulkLast.seq == hub.lastSeq() && bulkLast.bytes[0] == (byte) (19999 & 0xFF) && bulk.droppedCount() == 19999L && bulk.deliveredCount() == 1L && !bulk.hasPending());
            bulk.close();

            // 并发发布/消费不抛异常，最终计数守恒（delivered+dropped+pending == offered 或 <=）
            final FrameFeedHub ch = new FrameFeedHub();
            final Subscriber cs = ch.subscribe(3);
            final int total = 20000;
            final AtomicLong published = new AtomicLong();
            Thread prod = new Thread(new Runnable() { public void run() { for (int i = 0; i < total; i++) { if (ch.publish(3, FrameFeedHub.TYPE_JPEG, data(i), i)) published.incrementAndGet(); } } });
            Thread cons = new Thread(new Runnable() { public void run() { for (int i = 0; i < total; i++) cs.pollLatest(); } });
            prod.start(); cons.start(); prod.join(); cons.join();
            Frame pend = cs.pollLatest();
            long accounted = cs.deliveredCount() + cs.droppedCount() + (pend != null ? 0 : 0);
            // 最后一个未消费帧若被 poll 到 delivered+1；所有发布都给唯一订阅者，守恒。
            ok("concurrent publish/poll conserves delivered+dropped == published", accounted == published.get() && published.get() == total);
            cs.close();
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
