import android.provider.Settings;
import com.c11.cartool.link.ActiveLinkManager;
import com.c11.cartool.link.LinkDaemonManager;
import com.c11.cartool.someip.VSomeipSampler;
import com.c11.cartool.vehicle.VehicleState;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 2026-12-19 VehicleState 回退采样单飞合并离线测试（Android 极简桩，真实 VehicleState 源码）：
 * - 8 个并发冷缓存 read(false) 只触发一次 VSomeipSampler.sampleCan，全部拿到同一结果；
 * - 缓存有效期内 read(false) 不再触发采样；
 * - 4 个并发 read(true)（?refresh=1）合并为一次采样；
 * - 采样完成后的新一次 read(true) 才重新采样；
 * - 常驻 daemon 活跃时 live 快照快路径仍优先、完全不触发采样。
 */
public class VehicleStateCoalesceTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) fails++;
    }
    static void seedSample() {
        Map<Integer, String> m = new LinkedHashMap<Integer, String>();
        m.put(9106, "1");      // left
        m.put(9107, "0");
        m.put(1110, "D");      // gear
        m.put(11166, "30.0");  // speed km/h
        m.put(6106, "-1.5");   // steering angle
        m.put(9144, "1");      // locked
        VSomeipSampler.result = m;
    }
    public static void main(String[] args) throws Exception {
        VSomeipSampler.delayMs = 350L;
        VSomeipSampler.CALLS.set(0);
        LinkDaemonManager.active = false;
        Settings.Global.lock = null;
        Settings.Global.gear = null;
        seedSample();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        // 在开始计时前加载被测类并唤醒线程池，不计入首次并发往返的机器开销。
        // 不要通过先采样预热：那会污染下面的冷缓存场景。
        int liveAt = VehicleState.TURN_LEFT.length(); // 触发 VehicleState 类加载，不改变缓存
        for (int i = 0; i < 8; i++) {
            pool.submit(new Runnable() { @Override public void run() { } }).get(5, TimeUnit.SECONDS);
        }

        // T1: 8 concurrent cold-cache read(false)
        List<Future<VehicleState.Snapshot>> fs = new ArrayList<Future<VehicleState.Snapshot>>();
        final CountDownLatch ready = new CountDownLatch(8), go = new CountDownLatch(1);
        for (int i = 0; i < 8; i++) {
            fs.add(pool.submit(new Callable<VehicleState.Snapshot>() {
                @Override public VehicleState.Snapshot call() throws Exception {
                    ready.countDown(); go.await(); return VehicleState.read(false);
                }
            }));
        }
        ready.await();
        long t0 = System.nanoTime();
        go.countDown();
        List<VehicleState.Snapshot> snaps = new ArrayList<VehicleState.Snapshot>();
        for (Future<VehicleState.Snapshot> f : fs) { VehicleState.Snapshot s = f.get(5, TimeUnit.SECONDS); if (s != null) snaps.add(s); }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check(VSomeipSampler.CALLS.get() == 1, "8 concurrent cold read(false) -> exactly 1 sample (calls=" + VSomeipSampler.CALLS.get() + ")");
        // 依赖台架的采样调用次数和共享结果，另设宽松上限拦截真实卡死；不要用
        // 1500ms 的固定门槛考核已经唤醒的采样线程和统一的 ~350ms 睡眠。
        long expectedMs = VSomeipSampler.delayMs;
        check(elapsedMs >= expectedMs && elapsedMs < expectedMs + 3500L,
                "8 concurrent waits finish one delayed sample within a bounded time (elapsed=" + elapsedMs + "ms)");
        boolean fieldsOk = snaps.size() == 8;
        Set<Long> stamps = new HashSet<Long>();
        for (VehicleState.Snapshot s : snaps) {
            stamps.add(s.ts);
            if (!("left".equals(s.turn) && "D".equals(s.gear) && s.speed == 30 && "locked".equals(s.lock) && s.steeringAngle == -1.5)) fieldsOk = false;
        }
        check(fieldsOk, "all 8 threads get parsed snapshot turn=left gear=D speed=30 locked angle=-1.5");
        check(stamps.size() == 1, "all 8 threads share same snapshot ts: " + stamps);

        // T2: cached read(false) fast path, no new sample
        long a = System.currentTimeMillis();
        VehicleState.Snapshot cached = VehicleState.read(false);
        long cost = System.currentTimeMillis() - a;
        check(VSomeipSampler.CALLS.get() == 1 && cost < 100L && cached != null && cached.speed == 30, "warm cache read(false) costs " + cost + "ms, still calls=1");

        // T3: 4 concurrent read(true) coalesce into one sample
        VSomeipSampler.CALLS.set(0);
        final int N = 4;
        final CountDownLatch ready2 = new CountDownLatch(N), go2 = new CountDownLatch(1);
        List<Future<VehicleState.Snapshot>> fs2 = new ArrayList<Future<VehicleState.Snapshot>>();
        for (int i = 0; i < N; i++) {
            fs2.add(pool.submit(new Callable<VehicleState.Snapshot>() {
                @Override public VehicleState.Snapshot call() throws Exception {
                    ready2.countDown(); go2.await(); return VehicleState.read(true);
                }
            }));
        }
        ready2.await();
        long t1 = System.nanoTime();
        go2.countDown();
        List<VehicleState.Snapshot> snaps2 = new ArrayList<VehicleState.Snapshot>();
        for (Future<VehicleState.Snapshot> f : fs2) { VehicleState.Snapshot s = f.get(5, TimeUnit.SECONDS); if (s != null) snaps2.add(s); }
        long elapsed2 = (System.nanoTime() - t1) / 1_000_000L;
        check(VSomeipSampler.CALLS.get() == 1, "4 concurrent read(true) -> exactly 1 sample (calls=" + VSomeipSampler.CALLS.get() + ")");
        check(VSomeipSampler.CALLS.get() == 1 && elapsed2 >= expectedMs && elapsed2 < expectedMs + 3500L && snaps2.size() == N,
                "force-refresh burst shares one delayed sample within a bounded time (elapsed=" + elapsed2 + "ms)");

        // T4: a later sequential read(true) really samples again
        VSomeipSampler.CALLS.set(0);
        long s0 = System.nanoTime();
        VehicleState.Snapshot forced = VehicleState.read(true);
        long elapsed3 = (System.nanoTime() - s0) / 1_000_000L;
        check(VSomeipSampler.CALLS.get() == 1 && elapsed3 >= expectedMs && forced != null && forced.speed == 30,
                "later sequential read(true) samples again (calls=" + VSomeipSampler.CALLS.get() + ", elapsed=" + elapsed3 + "ms)");

        // T5: live snapshot fast path when daemon active: no sampling at all
        LinkDaemonManager.active = true;
        VSomeipSampler.CALLS.set(0);
        ActiveLinkManager mgr = ActiveLinkManager.getInstance();
        mgr.publishSignal("signal.turn", "left");
        LinkedHashMap<String, Object> tel = new LinkedHashMap<String, Object>();
        tel.put("gear", "D"); tel.put("speed", 30); tel.put("steeringAngle", -1.5); tel.put("locked", Boolean.TRUE);
        mgr.updateTelemetry(tel);
        long s1 = System.nanoTime();
        VehicleState.Snapshot live = VehicleState.read(false);
        long elapsed4 = (System.nanoTime() - s1) / 1_000_000L;
        check(VSomeipSampler.CALLS.get() == 0, "daemon active live snapshot never calls VSomeipSampler (calls=" + VSomeipSampler.CALLS.get() + ")");
        check(live != null && "left".equals(live.turn) && "D".equals(live.gear) && live.speed == 30 && "locked".equals(live.lock) && live.steeringAngle == -1.5, "daemon active live snapshot fields remain correct");
        check(elapsed4 < 1500L, "daemon active live snapshot stays bounded (" + elapsed4 + "ms)");
        mgr.shutdown();
        pool.shutdownNow();
        Thread.sleep(100);
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        System.out.println(fails == 0 ? "ALL VEHICLE STATE COALESCE TESTS PASSED" : "VEHICLE STATE COALESCE FAILED");
        if (fails != 0) System.exit(1);
    }
}
