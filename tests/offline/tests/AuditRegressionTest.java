import com.c11.cartool.link.*;
import java.util.*;

public class AuditRegressionTest {
    static int fails = 0;
    static void check(boolean ok, String msg) { System.out.println((ok ? "PASS " : "FAIL ") + msg); if (!ok) fails++; }
    static Map<String, Object> obj(String s) { return MiniJson.parseObject(s); }
    static String waitType(ActiveLinkManager.StreamHandle h, String type, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            String m = h.poll(30); if (m == null) continue;
            if (ActiveLinkManager.CLOSE_SENTINEL.equals(m)) return "<CLOSE>";
            if (m.contains("\"type\":\"" + type + "\"")) return m;
        }
        return null;
    }
    public static void main(String[] a) throws Exception {
        // R1: old SSE handler blocked on shared queue must not steal new connection's hello after same-session re-attach.
        ActiveLinkManager mgr = new ActiveLinkManager(5000, 1000, 1000, 500, 2, 50);
        Map<String, Object> ro = obj(mgr.register("{\"appId\":\"app.reuse\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"}]}", "t"));
        check(Boolean.TRUE.equals(ro.get("success")), "R1 register");
        String cid = (String) ro.get("clientId"), st = (String) ro.get("sessionToken");
        ActiveLinkManager.StreamHandle h1 = mgr.attachStream(cid, st);
        check(waitType(h1, "hello", 500) != null, "R1 old stream gets first hello");
        final String[] oldResult = new String[1];
        Thread oldPoll = new Thread(() -> { try { oldResult[0] = h1.poll(3000); } catch (Throwable t) { oldResult[0] = "ERR:" + t; } });
        oldPoll.start();
        Thread.sleep(120);
        ActiveLinkManager.StreamHandle h2 = mgr.attachStream(cid, st);
        oldPoll.join(1500);
        check(!oldPoll.isAlive(), "R1 old poll thread unblocked on re-attach");
        check(ActiveLinkManager.CLOSE_SENTINEL.equals(oldResult[0]), "R1 old stream got CLOSE sentinel, not new hello: " + oldResult[0]);
        String hello2 = waitType(h2, "hello", 800);
        check(hello2 != null, "R1 new stream receives hello after old handler retires");
        h2.detach();

        // R2: failed renew (appId mismatch + changed subscriptions) must not mutate existing subscription plan.
        ActiveLinkManager m2 = new ActiveLinkManager(5000, 1000, 1000, 500, 2, 50);
        Map<String, Object> r2 = obj(m2.register("{\"appId\":\"app.atomic\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"}]}", "t"));
        String cid2 = (String) r2.get("clientId"), st2 = (String) r2.get("sessionToken");
        ActiveLinkManager.StreamHandle h3 = m2.attachStream(cid2, st2);
        check(waitType(h3, "hello", 500) != null, "R2 register+attach");
        String badRenew = "{\"appId\":\"wrong.app\",\"clientId\":\"" + cid2 + "\",\"sessionToken\":\"" + st2 + "\",\"subscriptions\":[{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":5,\"fields\":[\"speed\"]}]}";
        Map<String, Object> rr = obj(m2.register(badRenew, "t"));
        check(Boolean.FALSE.equals(rr.get("success")) && ((Number) rr.get("code")).intValue() == 400, "R2 mismatch renew rejected 400");
        m2.publishSignal("signal.turn", "left");
        String ev = waitType(h3, "event", 500);
        check(ev != null && ev.contains("signal.turn") && ev.contains("left"), "R2 old subscription plan still active after failed renew: " + ev);
        h3.detach();

        // R3: shutdown() 后同进程重新 register 必须复活调度器，租约能正常过期关流（N-03）。
        ActiveLinkManager m3 = new ActiveLinkManager(450, 100, 100, 50, 4, 32);
        m3.shutdown();
        Map<String, Object> r3 = obj(m3.register("{\"appId\":\"app.revive\",\"subscriptions\":[]}", "t"));
        check(Boolean.TRUE.equals(r3.get("success")), "R3 register after shutdown revives manager");
        String cid3 = (String) r3.get("clientId"), st3 = (String) r3.get("sessionToken");
        ActiveLinkManager.StreamHandle h4 = m3.attachStream(cid3, st3);
        check(h4 != null && waitType(h4, "hello", 500) != null, "R3 post-shutdown stream gets hello");
        boolean closed = false;
        long closeEnd = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < closeEnd) {
            String m = h4.poll(100);
            if (ActiveLinkManager.CLOSE_SENTINEL.equals(m)) { closed = true; break; }
        }
        check(closed, "R3 shutdown->register->lease scheduler expires stream (scheduler revived)");
        check(obj(m3.statusJson()).get("clients") instanceof Number && ((Number) obj(m3.statusJson()).get("clients")).intValue() == 0, "R3 expired session cleaned after revived timer");
        m3.shutdown();

        System.out.println("CHECKS=" + (12 - fails) + " FAILURES=" + fails);
        System.out.println(fails == 0 ? "ALL AUDIT REGRESSION TESTS PASSED" : "AUDIT REGRESSION FAILED");
        if (fails != 0) System.exit(1);
    }
}
