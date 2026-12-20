import com.c11.cartool.link.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * 2026-12-19 并发扇出冒烟：64 个订阅者 + 2 个并发发布线程（事件/遥测）+ 状态查询线程。
 * 验证无死锁/异常、每会话 seq 严格递增、事件/遥测均有投递；非 Android 真机长稳测试。
 */
public class LinkStressTest {
    public static void main(String[] args) throws Exception {
        final int N = 64;
        final int DURATION_MS = 2500;
        final ActiveLinkManager m = new ActiveLinkManager(600000, 10000, 15000, 5000, N + 8, 50);
        final List<ActiveLinkManager.StreamHandle> hs = new ArrayList<ActiveLinkManager.StreamHandle>();
        for (int i = 0; i < N; i++) {
            String app = "stress." + i;
            String subs;
            if (i % 4 == 0) subs = "[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]";
            else if (i % 4 == 1) subs = "[{\"topic\":\"signal.turn\",\"mode\":\"edge\"},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":20,\"fields\":[\"speed\",\"gear\"]}]";
            else if (i % 4 == 2) subs = "[{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50}]";
            else subs = "[{\"topic\":\"signal.*\",\"mode\":\"edge\"},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10,\"fields\":[\"batteryVoltage\"]}]";
            Map<String, Object> r = MiniJson.parseObject(m.register("{\"appId\":\"" + app + "\",\"subscriptions\":" + subs + "}", "tok"));
            if (!Boolean.TRUE.equals(r.get("success"))) throw new IllegalStateException("register failed " + r);
            ActiveLinkManager.StreamHandle h = m.attachStream((String) r.get("clientId"), (String) r.get("sessionToken"));
            if (h == null || h.poll(1000) == null) throw new IllegalStateException("attach/hello failed");
            hs.add(h);
        }
        final AtomicBoolean stop = new AtomicBoolean(false);
        final AtomicLong[] eventsRead = new AtomicLong[N];
        final AtomicLong[] telRead = new AtomicLong[N];
        final AtomicInteger[] overflows = new AtomicInteger[N];
        final AtomicInteger seqErrors = new AtomicInteger();
        final AtomicInteger parseErrors = new AtomicInteger();
        for (int i = 0; i < N; i++) { eventsRead[i] = new AtomicLong(); telRead[i] = new AtomicLong(); overflows[i] = new AtomicInteger(); }
        Thread[] readers = new Thread[N];
        for (int i = 0; i < N; i++) {
            final int idx = i;
            readers[i] = new Thread(new Runnable() {
                @Override public void run() {
                    long last = -1L;
                    try {
                        while (!stop.get()) {
                            String s = hs.get(idx).poll(50L);
                            if (s == null || ActiveLinkManager.CLOSE_SENTINEL.equals(s)) continue;
                            Map<String, Object> o = MiniJson.parseObject(s);
                            String type = String.valueOf(o.get("type"));
                            if ("overflow".equals(type)) { overflows[idx].incrementAndGet(); continue; }
                            if (!o.containsKey("seq")) continue;
                            long seq = ((Number) o.get("seq")).longValue();
                            if (seq <= last) seqErrors.incrementAndGet();
                            last = seq;
                            if ("event".equals(type)) eventsRead[idx].incrementAndGet();
                            else if ("telemetry".equals(type)) telRead[idx].incrementAndGet();
                        }
                    } catch (Throwable t) {
                        parseErrors.incrementAndGet();
                    }
                }
            }, "reader-" + i);
            readers[i].start();
        }
        final AtomicLong published = new AtomicLong();
        final AtomicLong telUpdates = new AtomicLong();
        final AtomicReference<Throwable> pubErr = new AtomicReference<Throwable>();
        Thread eventPub = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    long end = System.currentTimeMillis() + DURATION_MS;
                    int i = 0;
                    while (System.currentTimeMillis() < end) {
                        String topic = (i % 5 == 0) ? "signal.turn" : (i % 5 == 1 ? "signal.fault.esp" : "signal.other");
                        Map<String, Object> extra = new LinkedHashMap<String, Object>();
                        extra.put("i", i);
                        m.publishSignal(topic, String.valueOf(i), extra);
                        published.incrementAndGet();
                        i++;
                        if (i % 50 == 0) Thread.sleep(1);
                    }
                } catch (Throwable t) { pubErr.set(t); }
            }
        }, "event-pub");
        Thread telPub = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    long end = System.currentTimeMillis() + DURATION_MS;
                    int i = 0;
                    while (System.currentTimeMillis() < end) {
                        LinkedHashMap<String, Object> v = new LinkedHashMap<String, Object>();
                        v.put("speed", 10.0 + (i % 100));
                        v.put("gear", "D");
                        v.put("batteryVoltage", 345.5);
                        v.put("batteryCurrent", 0.4);
                        v.put("steeringAngle", -2.8 + (i % 30) * 0.1);
                        m.updateTelemetry(v);
                        telUpdates.incrementAndGet();
                        i++;
                        if (i % 20 == 0) Thread.sleep(1);
                    }
                } catch (Throwable t) { pubErr.set(t); }
            }
        }, "tel-pub");
        Thread statusPoll = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (!stop.get()) {
                        String st = m.statusJson();
                        if (st == null || !st.contains("\"clients\":" + N)) throw new IllegalStateException("unexpected status");
                        Thread.sleep(50L);
                    }
                } catch (Throwable t) { pubErr.set(t); }
            }
        }, "status-poll");
        long t0 = System.currentTimeMillis();
        eventPub.start(); telPub.start(); statusPoll.start();
        eventPub.join(); telPub.join();
        long elapsed = System.currentTimeMillis() - t0;
        Thread.sleep(350L); // 给读者一点时间排空
        stop.set(true);
        statusPoll.join();
        for (Thread t : readers) t.join(1500L);
        long eventsTotal = 0, telTotal = 0, ovTotal = 0;
        for (int i = 0; i < N; i++) { eventsTotal += eventsRead[i].get(); telTotal += telRead[i].get(); ovTotal += overflows[i].get(); }
        String st = m.statusJson();
        Map<String, Object> so = MiniJson.parseObject(st);
        Map<?, ?> counters = (Map<?, ?>) so.get("counters");
        System.out.println("elapsedMs=" + elapsed + " publishedEvents=" + published.get() + " telemetryUpdates=" + telUpdates.get());
        System.out.println("eventFramesRead=" + eventsTotal + " telemetryFramesRead=" + telTotal + " overflowNotices=" + ovTotal);
        System.out.println("status.counters=" + counters);
        boolean ok = pubErr.get() == null && parseErrors.get() == 0 && seqErrors.get() == 0
                && ((Number) counters.get("events")).longValue() == published.get()
                && eventsTotal > 0 && telTotal > 0;
        if (pubErr.get() != null) { System.out.println("PUBLISH ERROR: " + pubErr.get()); pubErr.get().printStackTrace(System.out); }
        System.out.println("seqErrors=" + seqErrors.get() + " parseErrors=" + parseErrors.get());
        m.shutdown();
        System.out.println(ok ? "STRESS SMOKE PASSED" : "STRESS SMOKE FAILED");
        if (!ok) System.exit(1);
    }
}
