import com.c11.cartool.link.*;
import java.util.*;

/**
 * 2026-12-19 多应用分发增强离线测试（纯 JVM，无 Android）：
 * 共享事件帧 / 订阅计划更新 / 遥测模板与顺序 / hello 信号快照 / lastSeq 重放 /
 * 跨会话重放 / replay_gap / 无游标旧行为 / overflow 通知 / 默认限额常量。
 */
public class LinkFanoutV2Test {
    static int fails = 0;
    static int checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) fails++;
    }
    static Map<String, Object> obj(String s) { return MiniJson.parseObject(s); }
    static Map<String, Object> frame(ActiveLinkManager.StreamHandle h, long ms) throws Exception {
        String s = h.poll(ms);
        return s == null ? null : MiniJson.parseObject(s);
    }
    static long lng(Map<String, Object> o, String k) { return ((Number) o.get(k)).longValue(); }
    static String str(Map<String, Object> o, String k) { Object v = o.get(k); return v == null ? null : String.valueOf(v); }

    public static void main(String[] args) throws Exception {
        testProtocolAndSharedFanout();
        testReplay();
        testReplayGap();
        testOverflowNotice();
        testTelemetryTemplatesAndLimits();
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        System.out.println(fails == 0 ? "ALL FANOUT V2 TESTS PASSED" : "FANOUT V2 FAILED");
        if (fails != 0) System.exit(1);
    }

    static void testProtocolAndSharedFanout() throws Exception {
        System.out.println("--- T1 protocol/hello/shared fan-out/plan update ---");
        ActiveLinkManager m = new ActiveLinkManager(60000, 10000, 15000, 5000, 16, 100, 8);
        Map<String, Object> rA = obj(m.register("{\"appId\":\"app.a\",\"subscriptions\":["
                + "{\"topic\":\"signal.turn\",\"mode\":\"edge\"},"
                + "{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"},"
                + "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10,\"fields\":[\"speed\",\"gear\"]}],"
                + "\"callbacks\":[{\"method\":\"openCamera\",\"when\":\"signal.turn\"}]}", "tok"));
        check(Boolean.TRUE.equals(rA.get("success")), "app.a register success");
        check(rA.get("epoch") instanceof String && ((String) rA.get("epoch")).length() > 0, "register carries epoch=" + rA.get("epoch"));
        check(rA.get("capabilities") instanceof List && ((List<?>) rA.get("capabilities")).contains("event_replay"), "register advertises event_replay capability");
        check(lng(rA, "eventReplayCapacity") == 8L, "register advertises eventReplayCapacity=8");
        Map<String, Object> rB = obj(m.register("{\"appId\":\"app.b\",\"subscriptions\":[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]}", "tok"));
        check(Boolean.TRUE.equals(rB.get("success")), "app.b register success");
        String cidA = str(rA, "clientId"), stA = str(rA, "sessionToken");
        String cidB = str(rB, "clientId"), stB = str(rB, "sessionToken");
        ActiveLinkManager.StreamHandle hA = m.attachStream(cidA, stA);
        ActiveLinkManager.StreamHandle hB = m.attachStream(cidB, stB);
        Map<String, Object> helloA = frame(hA, 1000);
        Map<String, Object> helloB = frame(hB, 1000);
        check(helloA != null && "hello".equals(helloA.get("type")) && "c11-link/1".equals(helloA.get("protocol")), "hello keeps type/protocol");
        check(helloA.containsKey("serverTime") && helloA.containsKey("leaseTtlMs") && helloA.containsKey("warnBeforeMs")
                && helloA.containsKey("renewAfterMs") && helloA.containsKey("expiresAt") && helloA.containsKey("seq"), "hello keeps all v1 fields");
        check(str(helloA, "epoch").equals(str(rA, "epoch")), "hello.epoch == register.epoch");
        check(helloA.get("capabilities") instanceof List && ((List<?>) helloA.get("capabilities")).contains("overflow_notice"), "hello advertises capabilities");
        check(!helloA.containsKey("signals"), "hello omits signals before any publish");
        long helloSeq = lng(helloA, "seq");
        check(helloA.containsKey("latestSeq") && lng(helloA, "latestSeq") == helloSeq - 1L, "hello.latestSeq is last seq allocated before hello");

        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("source", "test");
        m.publishSignal("signal.turn", "left", extra);
        String rawA = hA.poll(1000);
        String rawB = hB.poll(1000);
        check(rawA != null && rawA.equals(rawB), "same event frame shared verbatim by two subscribers");
        Map<String, Object> evA = obj(rawA);
        check("event".equals(evA.get("type")) && "signal.turn".equals(evA.get("topic")) && "left".equals(evA.get("value"))
                && evA.get("extra") instanceof Map && "test".equals(((Map<?, ?>) evA.get("extra")).get("source")), "event fields intact");
        long eventSeq = lng(evA, "seq");
        Map<String, Object> invA = frame(hA, 500);
        check(invA != null && "invoke".equals(invA.get("type")) && "openCamera".equals(invA.get("method")) && lng(invA, "seq") > eventSeq, "invoke still delivered after event");
        check(str(invA, "id").equals("inv-" + lng(invA, "seq")), "invoke id derives from its own seq");
        check(hB.poll(120) == null, "app.b receives no invoke (no callback registered)");

        m.publishSignal("signal.other", "v");
        Map<String, Object> evOther = frame(hB, 500);
        check(evOther != null && "signal.other".equals(evOther.get("topic")), "signal.* wildcard receives signal.other");
        check(hA.poll(120) == null, "app.a (turn,fault.*) does not receive signal.other");

        m.publishSignal("signal.fault.esp", "on");
        String rawFaultA = hA.poll(500), rawFaultB = hB.poll(500);
        check(rawFaultA != null && rawFaultA.equals(rawFaultB) && rawFaultA.contains("signal.fault.esp"), "fault.* and signal.* share same fault frame");

        LinkedHashMap<String, Object> tel = new LinkedHashMap<String, Object>();
        tel.put("speed", 42); tel.put("gear", "D"); tel.put("batteryVoltage", 12.3); tel.put("other", "x");
        m.updateTelemetry(tel);
        Map<String, Object> tA = frame(hA, 500);
        check(tA != null && "telemetry".equals(tA.get("type")) && "telemetry.vehicle".equals(tA.get("topic")), "telemetry frame type/topic");
        Map<?, ?> td = (Map<?, ?>) tA.get("data");
        check(new ArrayList<Object>(td.keySet()).equals(Arrays.<Object>asList("speed", "gear")), "telemetry fields filtered in declared order: " + td.keySet());
        check(Long.valueOf(42L).equals(td.get("speed")) && "D".equals(td.get("gear")), "telemetry values intact");
        check(hB.poll(120) == null, "edge-only client receives no telemetry");

        LinkedHashMap<String, Object> tel2 = new LinkedHashMap<String, Object>();
        tel2.put("speed", 43);
        m.updateTelemetry(tel2);
        Map<String, Object> tA2 = frame(hA, 500);
        check(tA2 != null && Long.valueOf(43L).equals(((Map<?, ?>) tA2.get("data")).get("speed")) && Long.valueOf(lng(tA2, "seq")) > lng(tA, "seq"), "second telemetry frame has new seq and value");

        // renew updates subscription plan + removes callbacks
        String renew = "{\"appId\":\"app.a\",\"clientId\":\"" + cidA + "\",\"sessionToken\":\"" + stA + "\","
                + "\"subscriptions\":[{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"}],\"callbacks\":[]}";
        Map<String, Object> rr = obj(m.register(renew, "tok"));
        check(Boolean.TRUE.equals(rr.get("success")), "renew/update subscription success");
        m.publishSignal("signal.turn", "right");
        check(hA.poll(150) == null, "after plan update app.a no longer receives signal.turn");
        Map<String, Object> evB = frame(hB, 500);
        check(evB != null && "signal.turn".equals(evB.get("topic")) && "right".equals(evB.get("value")), "app.b still receives signal.turn");
        m.publishSignal("signal.fault.brake", "on");
        Map<String, Object> evFA = frame(hA, 500);
        check(evFA != null && "signal.fault.brake".equals(evFA.get("topic")), "updated plan still receives signal.fault.*");
        m.shutdown();
    }

    static void testReplay() throws Exception {
        System.out.println("--- T2 lastSeq replay / hello signals snapshot / cross-session replay ---");
        ActiveLinkManager m = new ActiveLinkManager(60000, 10000, 15000, 5000, 16, 100, 8);
        Map<String, Object> rA = obj(m.register("{\"appId\":\"app.replay\",\"subscriptions\":["
                + "{\"topic\":\"signal.turn\",\"mode\":\"edge\"},{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"}],"
                + "\"callbacks\":[{\"method\":\"openCamera\",\"when\":\"signal.turn\"}]}", "tok"));
        String cid = str(rA, "clientId"), st = str(rA, "sessionToken");
        ActiveLinkManager.StreamHandle h = m.attachStream(cid, st);
        frame(h, 1000); // hello
        m.publishSignal("signal.turn", "left");
        Map<String, Object> liveEvent = frame(h, 500);
        Map<String, Object> liveInvoke = frame(h, 500);
        check(liveEvent != null && liveInvoke != null && "invoke".equals(liveInvoke.get("type")), "live event+invoke before disconnect");
        long cursor = lng(liveInvoke, "seq"); // 客户端已处理的最大 seq（含 invoke）
        h.detach();

        m.publishSignal("signal.fault.esp", "on");
        Map<String, Object> extra = new LinkedHashMap<String, Object>(); extra.put("raw", "x");
        m.publishSignal("signal.other", "ignored");
        m.publishSignal("signal.turn", "right", extra);

        ActiveLinkManager.StreamHandle h2 = m.attachStream(cid, st, Long.valueOf(cursor));
        Map<String, Object> hello2 = frame(h2, 1000);
        check(hello2 != null && "hello".equals(hello2.get("type")), "resume attach hello first");
        check(hello2.get("signals") instanceof Map, "hello carries signals snapshot on late attach");
        Map<?, ?> sig = (Map<?, ?>) hello2.get("signals");
        check("right".equals(sig.get("signal.turn")) && "on".equals(sig.get("signal.fault.esp")) && "ignored".equals(sig.get("signal.other")), "hello signals has latest values for all topics: " + sig);
        Map<String, Object> r1 = frame(h2, 500);
        Map<String, Object> r2 = frame(h2, 500);
        check(r1 != null && "event".equals(r1.get("type")) && "signal.fault.esp".equals(r1.get("topic")) && lng(r1, "seq") > cursor, "replay #1 signal.fault.esp after cursor");
        check(r2 != null && "event".equals(r2.get("type")) && "signal.turn".equals(r2.get("topic")) && "right".equals(r2.get("value"))
                && r2.get("extra") instanceof Map && "x".equals(((Map<?, ?>) r2.get("extra")).get("raw")), "replay #2 signal.turn with extra");
        check(lng(r2, "seq") > lng(r1, "seq"), "replayed events ordered by seq");
        check(lng(hello2, "latestSeq") >= lng(r2, "seq") && lng(hello2, "latestSeq") < lng(hello2, "seq"), "hello.latestSeq is >= replayed event seq and < hello.seq (latestSeq=" + lng(hello2, "latestSeq") + " r2seq=" + lng(r2, "seq") + " helloSeq=" + lng(hello2, "seq") + ")");
        check(h2.poll(150) == null, "no unrelated event, no replayed invoke, no duplicate live frame");
        Map<String, Object> stt = obj(m.statusJson());
        Map<?, ?> counters = (Map<?, ?>) stt.get("counters");
        check(((Number) counters.get("replayedEvents")).longValue() == 2L, "status counters.replayedEvents=2");
        check(((Number) counters.get("replayGaps")).longValue() == 0L, "status counters.replayGaps=0");
        Map<?, ?> replay = (Map<?, ?>) stt.get("replay");
        check(((Number) replay.get("buffered")).intValue() == 4 && ((Number) replay.get("capacity")).intValue() == 8, "status replay buffered=4 capacity=8");

        // no cursor => old behavior (no replay)
        Map<String, Object> rB = obj(m.register("{\"appId\":\"app.legacy\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"}]}", "tok"));
        ActiveLinkManager.StreamHandle hB = m.attachStream(str(rB, "clientId"), str(rB, "sessionToken"));
        Map<String, Object> helloB = frame(hB, 1000);
        check(helloB != null && "hello".equals(helloB.get("type")) && helloB.get("signals") instanceof Map, "legacy attach gets hello (+signals additive)");
        check(hB.poll(150) == null, "attach without lastSeq does not replay missed events");
        hB.detach();

        // brand-new session can resume from global ring using its own subscriptions
        Map<String, Object> rC = obj(m.register("{\"appId\":\"app.cross\",\"subscriptions\":[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]}", "tok"));
        ActiveLinkManager.StreamHandle hC = m.attachStream(str(rC, "clientId"), str(rC, "sessionToken"), Long.valueOf(cursor));
        frame(hC, 1000); // hello
        List<String> topics = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            Map<String, Object> e = frame(hC, 500);
            if (e != null) topics.add(str(e, "topic"));
        }
        check(topics.equals(Arrays.asList("signal.fault.esp", "signal.other", "signal.turn")), "new session with signal.* resumes all 3 missed events: " + topics);
        check(hC.poll(150) == null, "no extra replay frames for new session");
        Map<?, ?> counters2 = (Map<?, ?>) obj(m.statusJson()).get("counters");
        check(((Number) counters2.get("replayedEvents")).longValue() == 5L, "replayedEvents accumulates across sessions (2+3=5)");
        m.shutdown();
    }

    static void testReplayGap() throws Exception {
        System.out.println("--- T3 replay window overflow -> replay_gap ---");
        ActiveLinkManager m = new ActiveLinkManager(60000, 10000, 15000, 5000, 16, 100, 4);
        Map<String, Object> rA = obj(m.register("{\"appId\":\"app.gap\",\"subscriptions\":[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]}", "tok"));
        String cid = str(rA, "clientId"), st = str(rA, "sessionToken");
        ActiveLinkManager.StreamHandle h = m.attachStream(cid, st);
        Map<String, Object> hello = frame(h, 1000);
        long lastProcessed = lng(hello, "seq"); // 假设客户端只处理了 hello，未收到随后的 a 就断线
        m.publishSignal("signal.a", "1");
        Map<String, Object> ea = frame(h, 500);
        long seqA = lng(ea, "seq");
        h.detach();
        m.publishSignal("signal.b", "2");
        m.publishSignal("signal.c", "3");
        m.publishSignal("signal.d", "4");
        m.publishSignal("signal.e", "5");
        // ring capacity=4: a evicted, b..e retained
        ActiveLinkManager.StreamHandle h2 = m.attachStream(cid, st, Long.valueOf(lastProcessed));
        Map<String, Object> hello2 = frame(h2, 1000);
        check(hello2 != null && "hello".equals(hello2.get("type")), "gap resume hello");
        Map<String, Object> gap = frame(h2, 500);
        check(gap != null && "replay_gap".equals(gap.get("type")), "replay_gap control frame after hello");
        check(lng(gap, "requestedAfterSeq") == lastProcessed && lng(gap, "evictedThroughSeq") == seqA, "gap reports requestedAfterSeq and evictedThroughSeq");
        check(lng(gap, "capacity") == 4L && lng(gap, "earliestReplaySeq") > seqA && lng(gap, "latestEventSeq") > lng(gap, "earliestReplaySeq"), "gap window metadata capacity/earliest/latest");
        List<String> vals = new ArrayList<String>();
        long prev = -1; boolean ordered = true;
        for (int i = 0; i < 4; i++) {
            Map<String, Object> e = frame(h2, 500);
            if (e == null) { vals.add("null"); continue; }
            vals.add(str(e, "value"));
            long seq = lng(e, "seq");
            if (seq <= prev) ordered = false;
            prev = seq;
            if (i == 0) check(seq == lng(gap, "earliestReplaySeq"), "first replayed event seq == gap.earliestReplaySeq");
            if (i == 3) check(seq == lng(gap, "latestEventSeq"), "last replayed event seq == gap.latestEventSeq");
        }
        check(vals.equals(Arrays.asList("2", "3", "4", "5")) && ordered, "still replays buffered matching events in order: " + vals);
        check(h2.poll(150) == null, "no extra frames after gap replay");
        Map<String, Object> st1 = obj(m.statusJson());
        Map<?, ?> c1 = (Map<?, ?>) st1.get("counters");
        check(((Number) c1.get("replayGaps")).longValue() == 1L && ((Number) c1.get("replayedEvents")).longValue() == 4L, "status replayGaps=1 replayedEvents=4");

        // boundary: cursor == evictedThroughSeq means nothing replayable was missed => no gap
        Map<String, Object> rB = obj(m.register("{\"appId\":\"app.boundary\",\"subscriptions\":[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]}", "tok"));
        ActiveLinkManager.StreamHandle h3 = m.attachStream(str(rB, "clientId"), str(rB, "sessionToken"), Long.valueOf(seqA));
        frame(h3, 1000); // hello
        Map<String, Object> first = frame(h3, 500);
        check(first != null && "event".equals(first.get("type")) && "2".equals(first.get("value")), "cursor at evicted boundary: first frame is a real event, not replay_gap (got " + (first == null ? "null" : first.get("type")) + ")");
        int cnt = 1;
        for (int i = 0; i < 3; i++) { if (frame(h3, 500) != null) cnt++; }
        check(cnt == 4, "boundary cursor replays all 4 retained events");
        Map<?, ?> c2 = (Map<?, ?>) obj(m.statusJson()).get("counters");
        check(((Number) c2.get("replayGaps")).longValue() == 1L && ((Number) c2.get("replayedEvents")).longValue() == 8L, "boundary resume adds no gap, replayedEvents=8");
        m.shutdown();
    }

    static void testOverflowNotice() throws Exception {
        System.out.println("--- T4 slow-consumer overflow notice ---");
        ActiveLinkManager m = new ActiveLinkManager(60000, 10000, 15000, 5000, 8, 100, 16);
        Map<String, Object> rA = obj(m.register("{\"appId\":\"app.slow\",\"subscriptions\":[{\"topic\":\"signal.burst\",\"mode\":\"edge\"}]}", "tok"));
        ActiveLinkManager.StreamHandle h = m.attachStream(str(rA, "clientId"), str(rA, "sessionToken"));
        Map<String, Object> hello = frame(h, 1000);
        check(hello != null && "hello".equals(hello.get("type")), "slow client hello drained first");
        int total = ActiveLinkManager.QUEUE_CAPACITY + 44;
        for (int i = 1; i <= total; i++) m.publishSignal("signal.burst", String.valueOf(i));
        Map<String, Object> ov = frame(h, 1000);
        check(ov != null && "overflow".equals(ov.get("type")), "first poll after overflow returns overflow notice");
        check(lng(ov, "pending") == 44L && lng(ov, "droppedTotal") == 44L, "overflow notice pending=44 droppedTotal=44 (got " + ov + ")");
        check(!ov.containsKey("seq"), "overflow notice carries no seq (never advances resume cursor)");

        List<String> vals = new ArrayList<String>();
        long prev = -1; boolean ordered = true; int events = 0;
        String f;
        while ((f = h.poll(200)) != null) {
            Map<String, Object> o = obj(f);
            if (!"event".equals(o.get("type"))) { vals.add("BAD:" + o.get("type")); continue; }
            events++;
            vals.add(str(o, "value"));
            long seq = lng(o, "seq");
            if (seq <= prev) ordered = false;
            prev = seq;
        }
        check(events == ActiveLinkManager.QUEUE_CAPACITY, "queue retains exactly QUEUE_CAPACITY events: " + events);
        check(vals.size() == events && "45".equals(vals.get(0)) && String.valueOf(total).equals(vals.get(vals.size() - 1)) && ordered, "oldest 44 evicted, retained values 45..300 ordered; first=" + (vals.isEmpty() ? "none" : vals.get(0)) + " last=" + (vals.isEmpty() ? "none" : vals.get(vals.size() - 1)));
        check(h.poll(150) == null, "no duplicate overflow notice after queue drained");
        Map<String, Object> st = obj(m.statusJson());
        Map<?, ?> c = (Map<?, ?>) st.get("counters");
        check(((Number) c.get("dropped")).longValue() == 44L && ((Number) c.get("overflowNotices")).longValue() == 1L, "status counters dropped=44 overflowNotices=1");
        Map<?, ?> s0 = (Map<?, ?>) ((List<?>) st.get("sessions")).get(0);
        check(((Number) s0.get("dropped")).longValue() == 44L && ((Number) s0.get("queueDepth")).intValue() == 0, "session dropped=44 queueDepth=0");
        m.shutdown();
    }

    static void testTelemetryTemplatesAndLimits() throws Exception {
        System.out.println("--- T5 telemetry template cache/order/defaults ---");
        check(ActiveLinkManager.DEFAULT_MAX_CLIENTS == 64, "DEFAULT_MAX_CLIENTS == 64");
        check(ActiveLinkManager.QUEUE_CAPACITY == 256, "QUEUE_CAPACITY == 256");
        check(ActiveLinkManager.EVENT_REPLAY_CAPACITY == 128, "EVENT_REPLAY_CAPACITY == 128");
        ActiveLinkManager m = new ActiveLinkManager(60000, 10000, 15000, 5000, 64, 100);
        String[] apps = {"app.all1", "app.all2", "app.c", "app.d", "app.missing", "app.multi"};
        String[] subs = {
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50}",
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50}",
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50,\"fields\":[\"batteryVoltage\",\"speed\"]}",
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50,\"fields\":[\"speed\",\"batteryVoltage\"]}",
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50,\"fields\":[\"motorVoltage\"]}",
                "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":5,\"fields\":[\"speed\"]},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":20,\"fields\":[\"gear\"]}"
        };
        List<ActiveLinkManager.StreamHandle> hs = new ArrayList<ActiveLinkManager.StreamHandle>();
        for (int i = 0; i < apps.length; i++) {
            Map<String, Object> r = obj(m.register("{\"appId\":\"" + apps[i] + "\",\"subscriptions\":[" + subs[i] + "]}", "tok"));
            ActiveLinkManager.StreamHandle h = m.attachStream(str(r, "clientId"), str(r, "sessionToken"));
            frame(h, 1000); // hello
            hs.add(h);
        }
        LinkedHashMap<String, Object> tel = new LinkedHashMap<String, Object>();
        tel.put("speed", 42); tel.put("gear", "D"); tel.put("batteryVoltage", 12.3); tel.put("batteryCurrent", 0.4);
        m.updateTelemetry(tel);
        String[] raw = new String[apps.length];
        Map<String, Object>[] parsed = new Map[apps.length];
        for (int i = 0; i < apps.length; i++) { raw[i] = hs.get(i).poll(1000); parsed[i] = raw[i] == null ? null : obj(raw[i]); }
        check(parsed[0] != null && "telemetry".equals(parsed[0].get("type")) && "telemetry.vehicle".equals(parsed[0].get("topic")), "all-fields frame valid");
        Map<?, ?> d0 = (Map<?, ?>) parsed[0].get("data");
        check(new ArrayList<Object>(d0.keySet()).equals(Arrays.<Object>asList("speed", "gear", "batteryVoltage", "batteryCurrent")), "all-fields keeps insertion order: " + d0.keySet());
        check(parsed[1] != null && d0.equals(parsed[1].get("data")), "two all-fields clients get equal data");
        String d0json = raw[0].substring(raw[0].indexOf("\"data\":") + 7);
        String d1json = raw[1] == null ? "" : raw[1].substring(raw[1].indexOf("\"data\":") + 7);
        check(d0json.equals(d1json), "two all-fields clients share identical data JSON template");
        check(lng(parsed[0], "seq") != lng(parsed[1], "seq"), "each telemetry frame still has its own seq");
        Map<?, ?> d2 = (Map<?, ?>) parsed[2].get("data");
        Map<?, ?> d3 = (Map<?, ?>) parsed[3].get("data");
        check(parsed[2] != null && new ArrayList<Object>(d2.keySet()).equals(Arrays.<Object>asList("batteryVoltage", "speed")), "subset C preserves declared field order: " + d2.keySet());
        check(parsed[3] != null && new ArrayList<Object>(d3.keySet()).equals(Arrays.<Object>asList("speed", "batteryVoltage")), "subset D keeps its own declared order: " + d3.keySet());
        check(parsed[4] != null && ((Map<?, ?>) parsed[4].get("data")).isEmpty(), "missing-field-only subscription gets empty data object as before");
        Map<?, ?> d5 = (Map<?, ?>) parsed[5].get("data");
        check(parsed[5] != null && new ArrayList<Object>(d5.keySet()).equals(Arrays.<Object>asList("speed", "gear")), "multiple continuous subscriptions union fields in order: " + d5.keySet());

        Thread.sleep(40L); // 跨过 50Hz 限速窗口
        LinkedHashMap<String, Object> tel2 = new LinkedHashMap<String, Object>();
        tel2.put("speed", 43); tel2.put("gear", "R");
        m.updateTelemetry(tel2);
        Map<String, Object> t0b = frame(hs.get(0), 500);
        Map<String, Object> t2b = frame(hs.get(2), 500);
        check(t0b != null && Long.valueOf(43L).equals(((Map<?, ?>) t0b.get("data")).get("speed")) && "R".equals(((Map<?, ?>) t0b.get("data")).get("gear")), "second update reaches all-fields client with new values");
        check(t2b != null && Long.valueOf(43L).equals(((Map<?, ?>) t2b.get("data")).get("speed")) && ((Map<?, ?>) t2b.get("data")).size() == 2, "second update reaches subset client");
        // app.multi rate: max(5,20)=20Hz -> after 40ms it must also get tel2; allowed
        Map<String, Object> t5b = frame(hs.get(5), 500);
        check(t5b != null && Long.valueOf(43L).equals(((Map<?, ?>) t5b.get("data")).get("speed")), "multi-subscription client uses union fields on later update");
        m.shutdown();
    }
}
