import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.EnhancedHelperGuard.Builder;
import com.c11.cartool.someip.EnhancedHelperGuard.Clock;
import com.c11.cartool.someip.EnhancedHelperGuard.Config;
import com.c11.cartool.someip.EnhancedHelperGuard.Guard;
import com.c11.cartool.someip.EnhancedHelperGuard.ProcessStarter;
import com.c11.cartool.someip.EnhancedHelperGuard.Result;
import com.c11.cartool.someip.EnhancedHelperGuard.RouteState;
import com.c11.cartool.someip.EnhancedHelperGuard.StartedProcess;
import com.c11.cartool.someip.EnhancedHelperGuard.ValidationError;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 纯 JVM 离线自测（不依赖 Android/JUnit）。
 * 复跑：
 *   javac -encoding UTF-8 -d $out EnhancedHelperGuard.java EnhancedHelperGuardSelfTest.java
 *   java -cp $out EnhancedHelperGuardSelfTest
 */
public final class EnhancedHelperGuardSelfTest {
    private static int passed = 0;
    private static int failed = 0;
    private static final StringBuilder report = new StringBuilder();

    private static void check(String name, boolean cond) {
        String line = (cond ? "PASS " : "FAIL ") + name;
        if (cond) passed++; else failed++;
        System.out.println(line);
        report.append(line).append('\n');
    }

    private static void checkEq(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        check(name + " (actual=" + actual + ", expected=" + expected + ")", ok);
    }

    private static Builder safe() {
        return EnhancedHelperGuard.config()
                .app(EnhancedHelperGuard.DEFAULT_APP)
                .service(32785).instance(32786)
                .group(32768).addEvent(1004)
                .value("1").reliability("udp")
                .count(1).intervalMs(100).timeoutMs(8000).stopMs(300)
                .hardTimeoutMs(2000);
    }

    private static void expectInvalid(String name, String field, Builder b) {
        try {
            b.build();
            check(name + ": expected ValidationError(" + field + ")", false);
        } catch (ValidationError e) {
            checkEq(name + ": field", e.field, field);
        } catch (Throwable t) {
            check(name + ": unexpected " + t, false);
        }
    }

    private static String join(List<String> argv) {
        StringBuilder sb = new StringBuilder();
        for (String s : argv) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }

    private static final RouteState ROUTE_READY = new RouteState() {
        @Override public int lpSomeipRouteState() { return 1; }
    };

    /** 可控假进程：支持固定退出码、挂起等待、记录 destroy/destroyForcibly 调用。 */
    private static final class FakeProcess implements StartedProcess {
        final int exitCode;
        final long hangMs;
        final String stdout;
        final String stderr;
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile int destroyCalls = 0;
        volatile int forceCalls = 0;
        volatile boolean exited = false;
        volatile boolean throwOnDestroy = false;
        volatile boolean throwOnForce = false;
        volatile boolean throwOnWait = false;
        final Object monitor = new Object();

        FakeProcess(int exitCode, long hangMs, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.hangMs = hangMs;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            started.countDown();
            if (throwOnWait) throw new InterruptedException("fake waitFor interrupted");
            long waitMs = unit.toMillis(timeout);
            long deadline = System.currentTimeMillis() + waitMs;
            synchronized (monitor) {
                while (true) {
                    if (exited) return true;
                    if (destroyCalls > 0) return false; // destroy() 后不再继续等待（模拟 SIGTERM 或杀进程）
                    long now = System.currentTimeMillis();
                    if (hangMs <= 0) { exited = true; return true; }
                    if (now >= deadline) return false;
                    monitor.wait(Math.max(1L, Math.min(20L, deadline - now)));
                }
            }
        }

        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() {
            synchronized (monitor) { destroyCalls++; monitor.notifyAll(); }
            if (throwOnDestroy) throw new IllegalStateException("fake destroy exploded");
        }
        @Override public void destroyForcibly() {
            synchronized (monitor) { forceCalls++; exited = true; monitor.notifyAll(); }
            if (throwOnForce) throw new IllegalStateException("fake destroyForcibly exploded");
        }
        @Override public InputStream stdout() {
            return new ByteArrayInputStream(stdout.getBytes(StandardCharsets.UTF_8));
        }
        @Override public InputStream stderr() {
            return new ByteArrayInputStream(stderr.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static ProcessStarter starterReturning(final FakeProcess... queue) {
        return new ProcessStarter() {
            final AtomicInteger idx = new AtomicInteger(0);
            @Override public StartedProcess start(List<String> argv) {
                int i = Math.min(idx.getAndIncrement(), queue.length - 1);
                return queue[i];
            }
        };
    }

    private static final class MutableClock implements Clock {
        volatile long now = 10000L;
        @Override public long nowMs() { return now; }
    }

    public static void main(String[] args) throws Exception {
        // ===== A. 安全 argv 构造 =====
        Config cfg = safe().build();
        List<String> argv = cfg.argv();
        checkEq("A1 argv[0] helper path", argv.get(0), EnhancedHelperGuard.DEFAULT_HELPER_PATH);
        check("A1 argv has --app c11test_pub", argv.contains("--app")
                && argv.get(argv.indexOf("--app") + 1).equals("c11test_pub"));
        check("A1 argv has --service 32785", argv.contains("--service")
                && argv.get(argv.indexOf("--service") + 1).equals("32785"));
        check("A1 argv has --instance 32786", argv.contains("--instance")
                && argv.get(argv.indexOf("--instance") + 1).equals("32786"));
        check("A1 argv has --group 32768", argv.contains("--group")
                && argv.get(argv.indexOf("--group") + 1).equals("32768"));
        check("A1 argv has --event 1004", argv.contains("--event")
                && argv.get(argv.indexOf("--event") + 1).equals("1004"));
        check("A1 argv has --value 1", argv.contains("--value")
                && argv.get(argv.indexOf("--value") + 1).equals("1"));
        check("A1 argv has --reliability udp", argv.contains("--reliability")
                && argv.get(argv.indexOf("--reliability") + 1).equals("udp"));
        check("A1 argv has --count 1 / --interval-ms 100 / --timeout-ms 8000 / --stop-ms 300",
                argv.contains("--count") && argv.get(argv.indexOf("--count") + 1).equals("1")
                        && argv.contains("--interval-ms")
                        && argv.get(argv.indexOf("--interval-ms") + 1).equals("100")
                        && argv.contains("--timeout-ms")
                        && argv.get(argv.indexOf("--timeout-ms") + 1).equals("8000")
                        && argv.contains("--stop-ms")
                        && argv.get(argv.indexOf("--stop-ms") + 1).equals("300"));
        check("A1 argv no shell metacharacters", !join(argv).matches(".*[;|&$`\\\\'\"<>\\n\\r].*"));
        checkEq("A1 buildArgv matches argv", EnhancedHelperGuard.buildArgv(cfg), argv);
        check("A1 hardTimeoutMs finite & bounded", cfg.hardTimeoutMs >= 500
                && cfg.hardTimeoutMs <= EnhancedHelperGuard.MAX_HARD_TIMEOUT_MS);

        Config multi = EnhancedHelperGuard.config().app("c11test_pub_2").reliability("both")
                .service(32785).instance(32786)
                .group(32768).group(32769).group(32768)
                .addEvent(1004, "tcp").addEvent(1005, "udp")
                .count(1000).intervalMs(60000).timeoutMs(30000).stopMs(5000)
                .hardTimeoutMs(60000).build();
        checkEq("A2 groups deduped", multi.groups.toString(), "[32768, 32769]");
        checkEq("A2 event specs", multi.events.toString(), "[1004:tcp, 1005:udp]");
        check("A2 argv has --event 1004:tcp and 1005:udp",
                multi.argv().contains("1004:tcp") && multi.argv().contains("1005:udp"));
        check("A2 reliability both", multi.argv().contains("both"));
        check("A2 max bounds accepted", multi.count == 1000 && multi.intervalMs == 60000
                && multi.timeoutMs == 30000 && multi.stopMs == 5000);

        Config hex = safe().value("hex:0A00FF").build();
        check("A3 hex emitted as --hex without prefix", hex.argv().contains("--hex")
                && hex.argv().get(hex.argv().indexOf("--hex") + 1).equals("0A00FF")
                && !hex.argv().contains("--value"));
        Config pulse = safe().pulse("1", "hex:00", 100).intervalMs(100).build();
        check("A4 pulse argv", pulse.pulseMode()
                && pulse.argv().contains("--pulse-high")
                && pulse.argv().get(pulse.argv().indexOf("--pulse-high") + 1).equals("1")
                && pulse.argv().contains("--pulse-low")
                && pulse.argv().get(pulse.argv().indexOf("--pulse-low") + 1).equals("hex:00")
                && pulse.argv().contains("--pulse-gap-ms")
                && pulse.argv().get(pulse.argv().indexOf("--pulse-gap-ms") + 1).equals("100")
                && !pulse.argv().contains("--value") && !pulse.argv().contains("--hex"));
        Config checkLib = EnhancedHelperGuard.config().checkLib().build();
        checkEq("A5 check-lib argv", checkLib.argv(),
                java.util.Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--check-lib"));
        check("A5 check-lib never emits --allow-unverified-lib", !checkLib.argv().contains("--allow-unverified-lib"));

        // ===== B. 静态拒绝 =====
        for (String app : EnhancedHelperGuard.OCCUPIED_APPS) {
            expectInvalid("B1 occupied app " + app, "app", safe().app(app));
        }
        check("B1 allowOccupied opt-in works", safe().app("meditation_pub").allowOccupied(true)
                .build().app.equals("meditation_pub"));
        expectInvalid("B2 app uppercase", "app", safe().app("C11TEST_PUB"));
        expectInvalid("B2 app dash", "app", safe().app("c11-test-pub"));
        expectInvalid("B2 app semicolon", "app", safe().app("c11test_pub;id"));
        expectInvalid("B2 app empty", "app", safe().app(""));
        expectInvalid("B2 app null", "app", safe().app(null));
        expectInvalid("B2 app 65 chars", "app", safe().app(repeat("a", 65)));
        check("B2 app 64 chars accepted", safe().app(repeat("a", 64)).build().app.length() == 64);

        expectInvalid("B3 service 0", "service", safe().service(0));
        expectInvalid("B3 service 65536", "service", safe().service(65536));
        expectInvalid("B3 service -1", "service", safe().service(-1));
        expectInvalid("B3 instance 65536", "instance", safe().instance(65536));
        expectInvalid("B3 group 65536", "group", safe().group(65536));
        expectInvalid("B3 event 65536", "event", safe().addEvent(65536));
        expectInvalid("B3 duplicate event", "event", safe().addEvent(1004));
        expectInvalid("B3 no group", "group", EnhancedHelperGuard.config()
                .service(1).instance(1).addEvent(1));
        expectInvalid("B3 no event", "event", EnhancedHelperGuard.config()
                .service(1).instance(1).group(1));
        expectInvalid("B3 missing service", "service", EnhancedHelperGuard.config()
                .instance(1).group(1).addEvent(1));
        expectInvalid("B3 missing instance", "instance", EnhancedHelperGuard.config()
                .service(1).group(1).addEvent(1));
        check("B3 event 0/group 0/instance 0 accepted", safe().instance(0).group(0).addEvent(0).build() != null);

        expectInvalid("B4 reliability tcp,UDP", "reliability", safe().reliability("tcp,UDP"));
        expectInvalid("B4 reliability empty", "reliability", safe().reliability(""));
        expectInvalid("B4 reliability null", "reliability", safe().reliability(null));
        check("B4 reliability tcp accepted", "tcp".equals(safe().reliability("tcp").build().reliability));
        check("B4 reliability both accepted", "both".equals(safe().reliability("both").build().reliability));
        expectInvalid("B4 event bad protocol", "event", safe().addEvent(1006, "sctp"));

        expectInvalid("B5 count 0", "count", safe().count(0));
        expectInvalid("B5 count 1001", "count", safe().count(1001));
        expectInvalid("B5 interval 9", "interval-ms", safe().intervalMs(9));
        expectInvalid("B5 interval 60001", "interval-ms", safe().intervalMs(60001));
        expectInvalid("B5 timeout 499", "timeout-ms", safe().timeoutMs(499));
        expectInvalid("B5 timeout 30001", "timeout-ms", safe().timeoutMs(30001));
        expectInvalid("B5 stop 5001", "stop-ms", safe().stopMs(5001));
        expectInvalid("B5 hard timeout 499", "hard-timeout-ms", safe().hardTimeoutMs(499));
        expectInvalid("B5 hard timeout 60001", "hard-timeout-ms", safe().hardTimeoutMs(60001));
        expectInvalid("B5 pulse gap 49", "pulse-gap-ms", safe().pulse("1", "0", 49));
        expectInvalid("B5 pulse gap 5001", "pulse-gap-ms", safe().pulse("1", "0", 5001));
        expectInvalid("B5 pulse interval < gap", "interval-ms", safe().pulse("1", "0", 200).intervalMs(100));
        expectInvalid("B5 pulse missing low", "pulse", safe().pulse("1", null, 100));
        expectInvalid("B5 pulse with global value", "pulse", safe().value("7").pulse("1", "0", 100));
        check("B5 pulse 100/100 accepted", safe().pulse("1", "0", 100).intervalMs(100).build().pulseMode());

        expectInvalid("B6 value empty", "value", safe().value(""));
        expectInvalid("B6 value null", "value", safe().value(null));
        expectInvalid("B6 value control char", "value", safe().value("1\n;id"));
        expectInvalid("B6 value overlong 65536B", "value", safe().value(repeat("x", 65536)));
        expectInvalid("B6 hex empty", "value", safe().value("hex:"));
        expectInvalid("B6 hex odd", "value", safe().value("hex:ABC"));
        expectInvalid("B6 hex nonhex", "value", safe().value("hex:00GG"));
        expectInvalid("B6 hex injection", "value", safe().value("hex:00;id"));
        expectInvalid("B6 hex overlong 65536B", "value", safe().value("hex:" + repeat("AB", 65536)));
        check("B6 hex exact 65535B accepted", safe()
                .value("hex:" + repeat("AB", 65535)).build().payload.startsWith("hex:"));
        check("B6 literal exact 65535B accepted", safe().value(repeat("x", 65535)).build() != null);
        expectInvalid("B6 pulse-high bad hex", "pulse-high",
                safe().pulse("hex:0G", "0", 100).intervalMs(100));
        expectInvalid("B6 pulse-low empty", "pulse-low",
                safe().pulse("1", "", 100).intervalMs(100));

        expectInvalid("B7 allowUnverifiedLib", "allow-unverified-lib",
                safe().allowUnverifiedLib(true));
        expectInvalid("B7 helper path with ..", "helper-path",
                safe().helperPath("/dev/someip_enh/../pubinit"));
        expectInvalid("B7 helper path with semicolon", "helper-path",
                safe().helperPath("/dev/someip_enh/a;id"));
        expectInvalid("B7 helper path relative", "helper-path",
                safe().helperPath("someip_pub_enhanced"));
        expectInvalid("B7 helper path empty", "helper-path", safe().helperPath(""));
        check("B7 custom safe helper path accepted", safe()
                .helperPath("/dev/someip_enh/someip_pub_enhanced_v2").build() != null);

        // ===== C. 退出码分类 =====
        checkEq("C1 classify 0", EnhancedHelperGuard.classifyExit(0), EnhancedHelperGuard.ST_OK);
        checkEq("C1 classify 2", EnhancedHelperGuard.classifyExit(2), EnhancedHelperGuard.ST_BAD_ARGS);
        checkEq("C1 classify 3", EnhancedHelperGuard.classifyExit(3), EnhancedHelperGuard.ST_LIB_VERIFY_FAILED);
        checkEq("C1 classify 4", EnhancedHelperGuard.classifyExit(4), EnhancedHelperGuard.ST_INIT_FAILED);
        checkEq("C1 classify 5", EnhancedHelperGuard.classifyExit(5), EnhancedHelperGuard.ST_REG_TIMEOUT);
        checkEq("C1 classify 6", EnhancedHelperGuard.classifyExit(6), EnhancedHelperGuard.ST_REG_LOST);
        checkEq("C1 classify 7", EnhancedHelperGuard.classifyExit(7), EnhancedHelperGuard.ST_INTERRUPTED);
        checkEq("C1 classify 8", EnhancedHelperGuard.classifyExit(8), EnhancedHelperGuard.ST_STOP_FAILED);
        checkEq("C1 classify 137", EnhancedHelperGuard.classifyExit(137), EnhancedHelperGuard.ST_UNKNOWN);
        checkEq("C1 classify -1", EnhancedHelperGuard.classifyExit(-1), EnhancedHelperGuard.ST_UNKNOWN);

        int[] codes = {0, 2, 3, 4, 5, 6, 7, 8, 99};
        String[] statuses = {EnhancedHelperGuard.ST_OK, EnhancedHelperGuard.ST_BAD_ARGS,
                EnhancedHelperGuard.ST_LIB_VERIFY_FAILED, EnhancedHelperGuard.ST_INIT_FAILED,
                EnhancedHelperGuard.ST_REG_TIMEOUT, EnhancedHelperGuard.ST_REG_LOST,
                EnhancedHelperGuard.ST_INTERRUPTED, EnhancedHelperGuard.ST_STOP_FAILED,
                EnhancedHelperGuard.ST_UNKNOWN};
        for (int i = 0; i < codes.length; i++) {
            FakeProcess fp = new FakeProcess(codes[i], 0,
                    "info: result: OK exit=" + codes[i], "warn: test");
            Guard g = new Guard(ROUTE_READY, 0L, starterReturning(fp), null);
            Result r = g.run(safe().build());
            checkEq("C2 exit " + codes[i] + " status", r.status, statuses[i]);
            checkEq("C2 exit " + codes[i] + " exitCode", r.exitCode, codes[i]);
            check("C2 exit " + codes[i] + " attempted=true", r.attempted);
            check("C2 exit " + codes[i] + " deliveredKnown=false", !r.deliveredKnown);
            check("C2 exit " + codes[i] + " logTail kept", r.logTail.contains("result: OK"));
            check("C2 exit " + codes[i] + " warnings present", !r.warnings.isEmpty());
        }

        // ===== D. route 前置 / 互斥 / 节流 =====
        FakeProcess fpRoute = new FakeProcess(0, 0, "", "");
        Guard gNoRoute = new Guard(null, 0L, starterReturning(fpRoute), null);
        Result r = gNoRoute.run(safe().build());
        checkEq("D1 no RouteState status", r.status, EnhancedHelperGuard.ST_ROUTE_NOT_READY);
        check("D1 no RouteState attempted=false", !r.attempted);
        check("D1 no RouteState deliveredKnown=false", !r.deliveredKnown);
        RouteState routeZero = new RouteState() {
            @Override public int lpSomeipRouteState() { return 0; }
        };
        Guard gRouteZero = new Guard(routeZero, 0L, starterReturning(fpRoute), null);
        r = gRouteZero.run(safe().build());
        checkEq("D2 route=0 status", r.status, EnhancedHelperGuard.ST_ROUTE_NOT_READY);
        check("D2 route=0 reason mentions 0", r.reason.contains("lp_someip_route_state=0"));
        final AtomicInteger starts = new AtomicInteger(0);
        Guard gRouteZeroCount = new Guard(routeZero, 0L, new ProcessStarter() {
            @Override public StartedProcess start(List<String> argv) {
                starts.incrementAndGet();
                return new FakeProcess(0, 0, "", "");
            }
        }, null);
        r = gRouteZeroCount.run(safe().build());
        checkEq("D2b route=0 starter calls", starts.get(), 0);
        check("D2b route=0 attempted=false", !r.attempted);

        // 并发拒绝：第一进程挂起，第二调用必须 BUSY 不排队
        final FakeProcess blocking = new FakeProcess(0, 60000L, "info: OK", "");
        final AtomicInteger concurrentStarts = new AtomicInteger(0);
        Guard gConcurrent = new Guard(ROUTE_READY, 0L, new ProcessStarter() {
            @Override public StartedProcess start(List<String> argv) {
                concurrentStarts.incrementAndGet();
                return blocking;
            }
        }, null);
        final Config concurrentCfg = safe().build();
        final AtomicReference<Result> firstResult = new AtomicReference<Result>();
        Thread t = new Thread(new Runnable() {
            @Override public void run() { firstResult.set(gConcurrent.run(concurrentCfg)); }
        });
        t.start();
        check("D3 first process started", blocking.started.await(2000, TimeUnit.MILLISECONDS));
        Result busy = gConcurrent.run(safe().build());
        checkEq("D3 concurrent status", busy.status, EnhancedHelperGuard.ST_BUSY);
        check("D3 concurrent attempted=false", !busy.attempted);
        checkEq("D3 concurrent did not start second process", concurrentStarts.get(), 1);
        blocking.destroyForcibly(); // 唤醒挂起进程
        t.join(2000);
        check("D3 first run finished", firstResult.get() != null);

        // 节流拒绝
        MutableClock clock = new MutableClock();
        final AtomicInteger throttleStarts = new AtomicInteger(0);
        Guard gThrottle = new Guard(ROUTE_READY, 2000L, new ProcessStarter() {
            @Override public StartedProcess start(List<String> argv) {
                throttleStarts.incrementAndGet();
                return new FakeProcess(0, 0, "", "");
            }
        }, clock);
        r = gThrottle.run(safe().build());
        checkEq("D4 first run OK", r.status, EnhancedHelperGuard.ST_OK);
        clock.now = 11500L;
        r = gThrottle.run(safe().build());
        checkEq("D4 within minInterval status", r.status, EnhancedHelperGuard.ST_THROTTLED);
        check("D4 throttled attempted=false", !r.attempted);
        checkEq("D4 throttled starter calls", throttleStarts.get(), 1);
        clock.now = 12000L;
        r = gThrottle.run(safe().build());
        checkEq("D4 after minInterval status", r.status, EnhancedHelperGuard.ST_OK);
        checkEq("D4 starter calls after cooldown", throttleStarts.get(), 2);

        // ===== E. 外部硬超时杀进程（fake 进程，无真实系统命令）=====
        final FakeProcess hanging = new FakeProcess(0, 60000L, "info: init: calling lib init(...)", "");
        Guard gTimeout = new Guard(ROUTE_READY, 0L, starterReturning(hanging), null);
        long t0 = System.currentTimeMillis();
        Result timeout = gTimeout.run(safe().hardTimeoutMs(500).build());
        long elapsed = System.currentTimeMillis() - t0;
        checkEq("E1 timeout status", timeout.status, EnhancedHelperGuard.ST_TIMEOUT);
        check("E1 timeout flagged", timeout.timedOut);
        check("E1 timeout attempted=true", timeout.attempted);
        check("E1 timeout exitCode=NO_EXIT_CODE", timeout.exitCode == EnhancedHelperGuard.NO_EXIT_CODE);
        check("E1 timeout deliveredKnown=false", !timeout.deliveredKnown);
        check("E1 destroy called", hanging.destroyCalls >= 1);
        check("E1 destroyForcibly called", hanging.forceCalls >= 1);
        check("E1 bounded by hard timeout", elapsed >= 450 && elapsed < 3000);
        check("E1 logTail captured", timeout.logTail.contains("calling lib init"));
        check("E1 timeout warning mentions残留", timeout.warnings.toString().contains("残留"));

        // ===== E2. [QA] 硬超时清理异常：不抛出、不跳过后续强杀、告警如实 =====
        FakeProcess destroyBoom = new FakeProcess(0, 60000L, "partial-out", "");
        destroyBoom.throwOnDestroy = true;
        Result td = new Guard(ROUTE_READY, 0L, starterReturning(destroyBoom), null)
                .run(safe().hardTimeoutMs(500).build());
        checkEq("E2 destroy throws => still ST_TIMEOUT", td.status, EnhancedHelperGuard.ST_TIMEOUT);
        check("E2 timedOut/attempted true, exit=-1, deliveredKnown=false",
                td.timedOut && td.attempted && td.exitCode == EnhancedHelperGuard.NO_EXIT_CODE && !td.deliveredKnown);
        check("E2 destroy attempted and destroyForcibly still called", destroyBoom.destroyCalls >= 1 && destroyBoom.forceCalls >= 1);
        check("E2 warnings mention残留", td.warnings.toString().contains("残留"));
        check("E2 reason mentions cleanup exception", td.reason.contains("destroy"));
        check("E2 log tail still captured", td.logTail.contains("partial-out"));

        FakeProcess allBoom = new FakeProcess(0, 60000L, "out", "err");
        allBoom.throwOnDestroy = true;
        allBoom.throwOnForce = true;
        Result tb = new Guard(ROUTE_READY, 0L, starterReturning(allBoom), null)
                .run(safe().hardTimeoutMs(500).build());
        checkEq("E3 both cleanup calls throw => still ST_TIMEOUT", tb.status, EnhancedHelperGuard.ST_TIMEOUT);
        check("E3 both destroy and force attempted", allBoom.destroyCalls >= 1 && allBoom.forceCalls >= 1);
        check("E3 timeout flags intact", tb.timedOut && tb.attempted && tb.exitCode == EnhancedHelperGuard.NO_EXIT_CODE && !tb.deliveredKnown);
        check("E3 warnings mention清理异常/残留", tb.warnings.toString().contains("残留") && tb.warnings.toString().contains("异常"));
        check("E3 reason mentions destroyForcibly", tb.reason.contains("destroyForcibly"));

        FakeProcess waitBoom = new FakeProcess(0, 60000L, "out", "");
        waitBoom.throwOnWait = true;
        Result tw = new Guard(ROUTE_READY, 0L, starterReturning(waitBoom), null)
                .run(safe().hardTimeoutMs(500).build());
        checkEq("E4 waitFor interrupted => ST_INTERRUPTED, cleanup does not propagate", tw.status, EnhancedHelperGuard.ST_INTERRUPTED);
        check("E4 interrupt cleanup attempted destroy/destroyForcibly", waitBoom.destroyCalls >= 1 && waitBoom.forceCalls >= 1 && !tw.deliveredKnown);
        check("E4 reason says interrupt and cleanup attempted", tw.reason.contains("中断") && tw.reason.contains("终止进程"));
        // 生产代码按规范保留中断标志；测试主线程需清掉，避免影响后续用例的 join/future.get
        check("E4 interrupt flag preserved by guard", Thread.interrupted());

        // ===== E5. [QA] UTF-8 跨 1024B 边界读取与尾部截断 =====
        String cjkTail = repeat("中", 1500) + "END";
        FakeProcess utf8Proc = new FakeProcess(0, 0, repeat("a", 1019) + cjkTail, "");
        Result utf8r = new Guard(ROUTE_READY, 0L, starterReturning(utf8Proc), null).run(safe().build());
        checkEq("E5 cross-boundary UTF-8 exit 0", utf8r.status, EnhancedHelperGuard.ST_OK);
        check("E5 no U+FFFD replacement character", !utf8r.logTail.contains("\uFFFD"));
        check("E5 tail keeps END and CJK", utf8r.logTail.endsWith("END") && utf8r.logTail.contains("中"));
        check("E5 logTail bounded to 2000 chars", utf8r.logTail.length() <= 2000);

        String bigOut = repeat("x", 5000) + repeat("车", 1200) + "\nEND";
        FakeProcess capProc = new FakeProcess(0, 0, bigOut, "");
        Result capr = new Guard(ROUTE_READY, 0L, starterReturning(capProc), null).run(safe().build());
        check("E5b over-cap stream tail bounded and intact", capr.logTail.length() <= 2000
                && capr.logTail.endsWith("END") && capr.logTail.contains("车")
                && !capr.logTail.contains("\uFFFD"));

        // ===== F. 异步+回调 =====
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final AtomicReference<Result> cbResult = new AtomicReference<Result>();
            final CountDownLatch cbDone = new CountDownLatch(1);
            Guard gAsync = new Guard(ROUTE_READY, 0L,
                    starterReturning(new FakeProcess(0, 0, "info: result: OK exit=0", "")), null);
            Future<Result> fut = gAsync.runAsync(safe().build(), pool, new EnhancedHelperGuard.Callback() {
                @Override public void onResult(Result result) {
                    cbResult.set(result);
                    cbDone.countDown();
                }
            });
            Result ar = fut.get(3000, TimeUnit.MILLISECONDS);
            check("F1 async callback invoked", cbDone.await(1000, TimeUnit.MILLISECONDS));
            checkEq("F1 async status", ar.status, EnhancedHelperGuard.ST_OK);
            checkEq("F1 callback matches future", cbResult.get(), ar);
            check("F1 async deliveredKnown=false", !ar.deliveredKnown);
        } finally {
            pool.shutdownNow();
        }

        // 共享守卫（未接线 RouteState）默认拒绝
        r = EnhancedHelperGuard.run(safe().build());
        checkEq("G1 shared guard rejects unconfigured route", r.status,
                EnhancedHelperGuard.ST_ROUTE_NOT_READY);

        // ===== 输出 =====
        String summary = "==================================================\n"
                + "EnhancedHelperGuardSelfTest: passed=" + passed + " failed=" + failed + "\n";
        System.out.print(summary);
        report.append(summary);
        String outPath = args.length > 0 ? args[0]
                : "D:\\Stu\\Android\\01_项目源码\\C11Suite\\apps\\C11Privilege\\app\\src\\test\\EnhancedHelperGuardSelfTest-result.txt";
        writeResult(outPath, report.toString());
        if (failed > 0) System.exit(1);
    }

    private static void writeResult(String path, String text) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.close();
            System.out.println("result file: " + f.getAbsolutePath());
        } catch (IOException e) {
            System.out.println("WARN write result failed: " + e);
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }
}
