import com.c11.cartool.car.CarControlManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 2026-12-22 固定车控串行队列 + 250ms 防抖离线测试（纯 JVM，无 Android 依赖）。
 */
public class CarControlQueueTest {
    static int checks = 0;
    static int failures = 0;

    static void check(boolean cond, String msg) {
        checks++;
        if (!cond) { failures++; System.out.println("FAIL " + msg); }
        else System.out.println("PASS " + msg);
    }

    static final class FakeGate implements CarControlManager.SettingsGate {
        final Map<String, String> kv = new HashMap<>();
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger maxActive = new AtomicInteger();
        volatile long writeDelayMs = 0;
        @Override public boolean canWrite() { return true; }
        @Override public String read(String key) { return kv.get(key); }
        @Override public boolean write(String key, String value) throws Exception {
            int a = active.incrementAndGet();
            maxActive.accumulateAndGet(a, Math::max);
            writes.incrementAndGet();
            try { if (writeDelayMs > 0) Thread.sleep(writeDelayMs); } finally { active.decrementAndGet(); }
            kv.put(key, value);
            return true;
        }
    }

    static final CarControlManager.Sleeper NO_SLEEP = ms -> { };

    public static void main(String[] args) throws Exception {
        FakeGate gate = new FakeGate();

        // 1) 首次 ac.power on 正常写入并回读
        String r1 = CarControlManager.handleControl("GET", "cmd=ac.power&state=on", "test.client", gate, NO_SLEEP, null);
        check(r1.contains("\"success\":true") && r1.contains("\"verified\":true"), "first ac.power on writes+verified");
        check(gate.writes.get() == 1 && "1".equals(gate.kv.get("strCarAirSwitch")), "write count=1, key=1");
        check(!r1.contains("\"debounced\":true"), "first not debounced");

        // 2) 250ms 内完全相同的请求（t/client 不同、参数顺序不同）命中防抖，不再写
        String r2 = CarControlManager.handleControl("GET", "t=c1189D021433EBC&state=on&cmd=ac.power&client=other", "other.client", gate, NO_SLEEP, null);
        check(r2.contains("\"debounced\":true") && r2.contains("\"verified\":true"), "duplicate within 250ms returns debounced cached verified result");
        check(gate.writes.get() == 1, "duplicate did not write again (writes=" + gate.writes.get() + ")");

        // 3) 超过防抖窗口后再次调用会真正写入
        Thread.sleep(CarControlManager.DEBOUNCE_WINDOW_MS + 120);
        String r3 = CarControlManager.handleControl("GET", "cmd=ac.power&state=on", "test.client", gate, NO_SLEEP, null);
        check(!r3.contains("\"debounced\":true") && gate.writes.get() == 2, "after window, same request writes again (writes=" + gate.writes.get() + ")");

        // 4) 不同命令并发：串行执行，写入不重叠（maxActive==1）
        gate.writeDelayMs = 80;
        final FakeGate g2 = new FakeGate();
        g2.writeDelayMs = 80;
        final CountDownLatch start = new CountDownLatch(1);
        final List<String> results = Collections.synchronizedList(new ArrayList<>());
        Thread tA = new Thread(() -> {
            try { start.await(); results.add(CarControlManager.handleControl("GET", "cmd=ac.fan&speed=5", "app.a", g2, NO_SLEEP, null)); }
            catch (Exception e) { results.add("ERR " + e); }
        });
        Thread tB = new Thread(() -> {
            try { start.await(); results.add(CarControlManager.handleControl("GET", "cmd=ac.fan&speed=6", "app.b", g2, NO_SLEEP, null)); }
            catch (Exception e) { results.add("ERR " + e); }
        });
        tA.start(); tB.start(); start.countDown(); tA.join(5000); tB.join(5000);
        check(results.size() == 2, "both concurrent requests completed");
        check(g2.maxActive.get() == 1, "concurrent writes serialized (maxActive=" + g2.maxActive.get() + ")");
        check(g2.writes.get() == 2, "two different commands both wrote (writes=" + g2.writes.get() + ")");
        check(("5".equals(g2.kv.get("strCarAirWind")) || "6".equals(g2.kv.get("strCarAirWind"))), "final fan value is one of 5/6");
        for (String r : results) {
            check(r.contains("\"success\":true") && r.contains("\"verified\":true"), "concurrent result success+verified");
        }

        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        if (failures != 0) System.exit(1);
        System.out.println("ALL CAR CONTROL QUEUE TESTS PASSED");
    }
}
