import com.c11.cartool.link.*;
import java.nio.*;
import java.util.*;

/** 2026-12-22 raw SOME/IP 透传测试：未映射事件也可由 ActiveLink raw.* 客户端取得。 */
public class RawPassthroughTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) fails++;
    }
    static String waitContains(ActiveLinkManager.StreamHandle h, String needle, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            String m = h.poll(50);
            if (m == null) continue;
            if (m.contains(needle)) return m;
        }
        return null;
    }
    static String hex(double d) {
        ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        b.putDouble(d);
        StringBuilder s = new StringBuilder();
        for (byte x : b.array()) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }
    static String drain(ActiveLinkManager.StreamHandle h) throws Exception {
        StringBuilder sb = new StringBuilder();
        String m;
        while ((m = h.poll(30)) != null) sb.append(m).append('\n');
        return sb.toString();
    }
    public static void main(String[] a) throws Exception {
        ActiveLinkManager mgr = new ActiveLinkManager(10000, 1000, 2000, 500, 4, 50);
        Map<String, Object> regRaw = MiniJson.parseObject(mgr.register(
                "{\"appId\":\"raw.test\",\"subscriptions\":[{\"topic\":\"raw.*\",\"mode\":\"edge\"}]}", "t"));
        ActiveLinkManager.StreamHandle rawH = mgr.attachStream(
                (String) regRaw.get("clientId"), (String) regRaw.get("sessionToken"));
        Map<String, Object> regSem = MiniJson.parseObject(mgr.register(
                "{\"appId\":\"sem.test\",\"subscriptions\":[{\"topic\":\"signal.*\",\"mode\":\"edge\"},"
                        + "{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10}]}", "t"));
        ActiveLinkManager.StreamHandle semH = mgr.attachStream(
                (String) regSem.get("clientId"), (String) regSem.get("sessionToken"));
        check(waitContains(rawH, "\"type\":\"hello\"", 500) != null, "raw client hello");
        check(waitContains(semH, "\"type\":\"hello\"", 500) != null, "semantic client hello");
        check(mgr.statusJson().contains("\"raw_passthrough\""), "capability raw_passthrough advertised");
        VehicleSignalNormalizer n = new VehicleSignalNormalizer(mgr);

        // 1) 未映射的 351 中任意事件：例如 9901（不在语义 switch 内）
        n.ingestHex(9901, "01000000");
        String rr = waitContains(rawH, "\"topic\":\"raw.someip.9901\"", 500);
        check(rr != null, "unmapped 9901 delivered raw.someip.9901: " + rr);
        check(rr != null && rr.contains("\"value\":\"01000000\""), "raw value is payload hex 01000000");
        check(rr != null && rr.contains("\"raw\":true"), "raw frame marked raw:true");
        check(rr != null && rr.contains("\"evt\":9901") && rr.contains("\"bus\":\"CAN\"")
                && rr.contains("\"service\":36931") && rr.contains("\"instance\":36932") && rr.contains("\"group\":17424"),
                "CAN metadata evt/bus/service/instance/group");
        check(rr != null && rr.contains("\"u32\":1") && rr.contains("\"i32\":1"), "u32/i32 little-endian hint");
        Thread.sleep(80);
        check(semH.poll(50) == null, "raw-only event NOT delivered to signal.* client");

        // 2) 已映射的 1110：语义客户端得 signal.gear；raw 客户端同时得 raw.someip.1110
        n.ingestHex(1110, "02000000");
        String sg = waitContains(semH, "\"topic\":\"signal.gear\"", 500);
        check(sg != null && sg.contains("\"value\":\"2\""), "mapped event still semantic signal.gear=2: " + sg);
        String r1110 = waitContains(rawH, "\"topic\":\"raw.someip.1110\"", 500);
        check(r1110 != null && r1110.contains("\"value\":\"02000000\"") && r1110.contains("\"u32\":2"),
                "mapped 1110 also delivered raw: " + r1110);

        // 3) WHEEL 4105
        n.ingestHex(4105, "1f000000");
        String rw = waitContains(rawH, "\"topic\":\"raw.someip.4105\"", 500);
        check(rw != null && rw.contains("\"bus\":\"WHEEL\"") && rw.contains("\"service\":4353")
                && rw.contains("\"instance\":20737") && rw.contains("\"group\":18176") && rw.contains("\"u32\":31"),
                "WHEEL raw metadata + u32=31: " + rw);

        // 4) 8-byte double hint (11166 speed 42.5)
        String hx = hex(42.5);
        n.ingestHex(11166, hx);
        String rd = waitContains(rawH, "\"topic\":\"raw.someip.11166\"", 500);
        check(rd != null && rd.contains("\"value\":\"" + hx + "\"") && rd.contains("\"double\":42.5"),
                "double hint 42.5 + payload hex preserved: " + rd);

        // 5) 隔离：raw 不进入语义 signals 快照/不增加语义事件计数；raw 快照单独存在
        check(!mgr.snapshotSignals().containsKey("raw.someip.9901")
                && !mgr.snapshotSignals().containsKey("raw.someip.1110"), "raw not in snapshotSignals()");
        check(mgr.snapshotRaw().containsKey("raw.someip.9901")
                && "01000000".equals(String.valueOf(mgr.snapshotRaw().get("raw.someip.9901"))),
                "snapshotRaw contains 9901 hex");
        check(mgr.snapshotRaw().containsKey("raw.someip.1110"), "snapshotRaw contains mapped 1110 too");
        check(mgr.rawEventCount() == 4, "rawEventCount==4, got " + mgr.rawEventCount());
        String st = mgr.statusJson();
        check(st.contains("\"rawEvents\":4"), "status counters rawEvents=4: " + st.contains("\"rawEvents\":4"));
        check(st.contains("\"events\":") && st.contains("\"rawEvents\":4"), "semantic event counter separate from raw");

        // 6) 语义客户端在 1110/11166 后应有语义帧，但绝不能看到 raw.* 帧
        String semDrained = drain(semH);
        check(!semDrained.contains("raw.someip."), "semantic client never receives raw.* frames");
        check(semDrained.contains("signal.gear") || semDrained.contains("telemetry"), "semantic client received semantic/telemetry frames");

        mgr.shutdown();
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        if (fails != 0) System.exit(1);
        System.out.println("ALL RAW PASSTHROUGH TESTS PASSED");
    }
}
