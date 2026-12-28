package com.c11.cartool.someip;

import com.c11.cartool.link.MiniJson;
import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.compat.LegacyNativeResultMapper;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.jobs.JobEngine;
import com.c11.cartool.nativepublish.jobs.SecureJobIdentityGenerator;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** [rc.20] Pure-JVM self-test. No Android, JUnit, real helper, real getprop process, or network. */
public final class Native2SelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private Native2SelfTest() { }

    private interface Checked { void run() throws Throwable; }

    private static void line(String s) {
        System.out.println(s);
        report.append(s).append('\n');
    }

    private static void check(String name, boolean ok) {
        if (ok) passed++; else failed++;
        line((ok ? "PASS " : "FAIL ") + name);
    }

    private static void eq(String name, Object actual, Object expected) {
        check(name + " (actual=" + actual + ", expected=" + expected + ")", actual == null ? expected == null : actual.equals(expected));
    }

    private static void section(String name, Checked c) {
        try {
            c.run();
        } catch (Throwable t) {
            failed++;
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            line("FAIL UNCAUGHT SECTION " + name + ": " + t);
            report.append(sw);
        }
    }

    private static void expectIae(String name, Checked c) {
        try {
            c.run();
            check(name + " rejects with IllegalArgumentException", false);
        } catch (IllegalArgumentException e) {
            check(name + " rejects with IllegalArgumentException", true);
        } catch (Throwable t) {
            check(name + " wrong rejection " + t, false);
        }
    }

    private static String repeat(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }

    /** 测试专用后端适配：让旧管理器测试继续用注入的 Guard/fake Starter 验证同一核心行为。 */
    private static HelperExecutionBackend guardBackend(final EnhancedHelperGuard.Guard guard) {
        return new HelperExecutionBackend() {
            private final ProviderCapabilities caps = new ProviderCapabilities("test-guard",
                    EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC,
                            Capability.LIBRARY_CHECK), 28000L, false, false);
            @Override public ProviderCapabilities capabilities() { return caps; }
            @Override public OperationResult execute(HelperExecutionPlan plan) {
                return LegacyNativeResultMapper.fromGuardResult(guard.runPlan(plan));
            }
        };
    }

    /** 兼容门面构造：真实 JobEngine + 注入假后端/假时钟/手动执行器（测试专用）。 */
    private static Native2JobManager compatManager(HelperExecutionBackend backend,
                                                    final EnhancedHelperGuard.Clock clock,
                                                    ExecutorService executor, int maxJobs, long ttlMs) {
        JobClock jobClock = new JobClock() {
            @Override public long nowMs() { return clock.nowMs(); }
        };
        JobEngine engine = new JobEngine(backend, executor, jobClock, new SecureJobIdentityGenerator(), maxJobs, ttlMs);
        return new Native2JobManager(engine);
    }

    private static final class ClockX implements EnhancedHelperGuard.Clock {
        volatile long now;
        volatile boolean fail;
        ClockX(long now) { this.now = now; }
        @Override public long nowMs() {
            if (fail) throw new IllegalStateException("fake clock failure");
            return now;
        }
    }

    private static final class RouteX implements EnhancedHelperGuard.RouteState {
        final int result;
        final boolean fail;
        final AtomicInteger calls = new AtomicInteger();
        volatile Thread lastThread;
        RouteX(int result, boolean fail) { this.result = result; this.fail = fail; }
        @Override public int lpSomeipRouteState() {
            calls.incrementAndGet();
            lastThread = Thread.currentThread();
            if (fail) throw new IllegalStateException("fake route failure");
            return result;
        }
    }

    private static final class FakeProcess implements EnhancedHelperGuard.StartedProcess {
        final int exit;
        final String stdout;
        final String stderr;
        boolean throwRuntime;
        boolean throwInterrupted;
        boolean timeoutMode;
        boolean ignoreDestroy;
        boolean throwDestroy;
        boolean throwForce;
        boolean throwExitValue;
        boolean throwGraceRuntime;
        boolean graceInterrupted;
        volatile boolean released;
        int waitCalls;
        int destroyCalls;
        int forceCalls;
        volatile ClockX clock;
        volatile long clockAfterWait = Long.MIN_VALUE;
        final AtomicInteger waitHooks = new AtomicInteger();
        long lastTimeout = -1L;
        long firstTimeout = -1L;
        TimeUnit lastUnit;

        FakeProcess(int exit) { this(exit, "", ""); }
        FakeProcess(int exit, String stdout, String stderr) {
            this.exit = exit;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            waitCalls++;
            if (waitCalls == 1) firstTimeout = timeout;
            lastTimeout = timeout;
            lastUnit = unit;
            if (throwRuntime) throw new IllegalStateException("fake waitFor runtime");
            if (throwInterrupted && waitCalls == 1) throw new InterruptedException("fake waitFor interrupted");
            if (timeoutMode && waitCalls == 1) return false;
            if (timeoutMode) {
                if (throwGraceRuntime) throw new IllegalStateException("fake grace waitFor runtime");
                if (graceInterrupted) throw new InterruptedException("fake grace wait interrupted");
                return released || (destroyCalls > 0 && !ignoreDestroy);
            }
            ClockX c = clock;
            if (c != null && clockAfterWait != Long.MIN_VALUE && waitHooks.incrementAndGet() == 1) c.now = clockAfterWait;
            return true;
        }
        @Override public int exitValue() {
            if (throwExitValue) throw new IllegalStateException("fake exitValue exploded");
            return exit;
        }
        @Override public void destroy() {
            destroyCalls++;
            if (!ignoreDestroy) released = true;
            if (throwDestroy) throw new IllegalStateException("fake destroy exploded");
        }
        @Override public void destroyForcibly() {
            forceCalls++;
            released = true;
            if (throwForce) throw new IllegalStateException("fake force exploded");
        }
        @Override public InputStream stdout() { return new ByteArrayInputStream(stdout.getBytes(StandardCharsets.UTF_8)); }
        @Override public InputStream stderr() { return new ByteArrayInputStream(stderr.getBytes(StandardCharsets.UTF_8)); }
    }

    private static final class FakeStarter implements EnhancedHelperGuard.ProcessStarter {
        volatile EnhancedHelperGuard.StartedProcess proc;
        volatile Throwable throwOnStart;
        volatile boolean returnNull;
        volatile List<String> lastArgv;
        volatile ClockX clock;
        volatile long clockAtStart = Long.MIN_VALUE;
        final AtomicInteger calls = new AtomicInteger();
        FakeStarter(EnhancedHelperGuard.StartedProcess proc) { this.proc = proc; }
        @Override public EnhancedHelperGuard.StartedProcess start(List<String> argv) throws IOException {
            calls.incrementAndGet();
            lastArgv = new ArrayList<String>(argv);
            ClockX c = clock;
            if (c != null && clockAtStart != Long.MIN_VALUE) c.now = clockAtStart;
            Throwable t = throwOnStart;
            if (t != null) {
                if (t instanceof IOException) throw (IOException) t;
                if (t instanceof RuntimeException) throw (RuntimeException) t;
                if (t instanceof Error) throw (Error) t;
                throw new IOException(t);
            }
            if (returnNull) return null;
            return proc;
        }
    }

    private static final class BlockingProcess implements EnhancedHelperGuard.StartedProcess {
        final CountDownLatch release = new CountDownLatch(1);
        @Override public boolean waitFor(long timeout, TimeUnit unit) {
            while (true) {
                try { release.await(); return true; }
                catch (InterruptedException ignored) { /* ignores interrupt until the explicit release */ }
            }
        }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
        @Override public void destroyForcibly() { }
        @Override public InputStream stdout() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream stderr() { return new ByteArrayInputStream(new byte[0]); }
    }

    private static final class BlockingStarter implements EnhancedHelperGuard.ProcessStarter {
        final BlockingProcess proc = new BlockingProcess();
        final CountDownLatch entered = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        @Override public EnhancedHelperGuard.StartedProcess start(List<String> argv) {
            calls.incrementAndGet();
            entered.countDown();
            return proc;
        }
    }

    private static class ManualExecutor extends AbstractExecutorService {
        final ArrayDeque<Runnable> queue = new ArrayDeque<Runnable>();
        int executeCalls;
        int shutdownNowCalls;
        boolean shutdown;
        @Override public void execute(Runnable command) {
            executeCalls++;
            if (shutdown) throw new RejectedExecutionException("fake executor closed");
            queue.add(command);
        }
        void runNext() {
            Runnable r = queue.poll();
            if (r == null) throw new IllegalStateException("fake executor queue is empty");
            r.run();
        }
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            shutdownNowCalls++;
            List<Runnable> left = new ArrayList<Runnable>(queue);
            queue.clear();
            return left;
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }
    }

    private static final class RejectOnceExecutor extends ManualExecutor {
        @Override public void execute(Runnable command) {
            if (executeCalls == 0) {
                executeCalls++;
                throw new RejectedExecutionException("fake rejection once");
            }
            super.execute(command);
        }
    }

    private static String query(String extra) {
        return "native=2&service=32785&instance=32786&group=32768&event=1004&value=1" + (extra == null ? "" : "&" + extra);
    }

    private static String httpPath(String rawQuery) { return "/api/someip?" + rawQuery; }

    /** Explicit IDs without value/reliability/count/timing; isolates the option under test. */
    private static String bare(String tail) {
        return "native=2&service=32785&instance=32786&group=32768&event=1004&" + tail;
    }

    /** Valid required fields except the first named parameter under test, so failures cannot come from a fixed duplicate. */
    private static String invalidParams(String tail) {
        int eq = tail.indexOf('=');
        String key = eq >= 0 ? tail.substring(0, eq) : tail;
        StringBuilder q = new StringBuilder("native=2");
        if (!"service".equals(key)) q.append("&service=32785");
        if (!"instance".equals(key)) q.append("&instance=32786");
        if (!"group".equals(key)) q.append("&group=32768");
        if (!"event".equals(key)) q.append("&event=1004");
        return q.append('&').append(tail).toString();
    }

    private static List<String> textList(Object v) {
        List<String> out = new ArrayList<String>();
        for (Object o : (List<?>) v) out.add((String) o);
        return out;
    }

    private static List<Long> longList(Object v) {
        List<Long> out = new ArrayList<Long>();
        for (Object o : (List<?>) v) out.add((Long) o);
        return out;
    }
    private static final Pattern STRICT_NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    /** Independent strict JSON syntax check; MiniJson separately checks decoded values. */
    private static final class JsonCheck {
        final String s;
        int i;
        JsonCheck(String s) { this.s = s; }
        static String validate(String s) {
            try {
                JsonCheck p = new JsonCheck(s);
                p.val(); p.ws();
                if (p.i != s.length()) throw new IllegalArgumentException("trailing data at " + p.i);
                return null;
            } catch (RuntimeException e) { return String.valueOf(e.getMessage()); }
        }
        void ws() { while (i < s.length() && " \t\n\r".indexOf(s.charAt(i)) >= 0) i++; }
        void val() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("missing value");
            char c = s.charAt(i);
            if (c == '{') obj(); else if (c == '[') arr(); else if (c == '"') str(); else lit();
        }
        void obj() {
            i++; ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return; }
            while (true) {
                ws(); str(); ws();
                if (i >= s.length() || s.charAt(i++) != ':') throw new IllegalArgumentException("expected colon at " + (i - 1));
                val(); ws();
                if (i >= s.length()) throw new IllegalArgumentException("unterminated object");
                char c = s.charAt(i++);
                if (c == '}') return;
                if (c != ',') throw new IllegalArgumentException("expected comma at " + (i - 1));
            }
        }
        void arr() {
            i++; ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return; }
            while (true) {
                val(); ws();
                if (i >= s.length()) throw new IllegalArgumentException("unterminated array");
                char c = s.charAt(i++);
                if (c == ']') return;
                if (c != ',') throw new IllegalArgumentException("expected comma at " + (i - 1));
            }
        }
        void str() {
            if (i >= s.length() || s.charAt(i++) != '"') throw new IllegalArgumentException("expected string at " + (i - 1));
            while (true) {
                if (i >= s.length()) throw new IllegalArgumentException("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return;
                if (c < 0x20) throw new IllegalArgumentException("unescaped control U+" + Integer.toHexString(c));
                if (c != '\\') continue;
                if (i >= s.length()) throw new IllegalArgumentException("unterminated escape");
                char e = s.charAt(i++);
                if ("\"\\/bfnrt".indexOf(e) >= 0) continue;
                if (e != 'u') throw new IllegalArgumentException("bad escape at " + (i - 1));
                for (int k = 0; k < 4; k++) {
                    if (i >= s.length()) throw new IllegalArgumentException("unterminated hex");
                    char h = s.charAt(i++);
                    if (!((h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F'))) throw new IllegalArgumentException("bad hex at " + (i - 1));
                }
            }
        }
        void lit() {
            for (String l : new String[] { "true", "false", "null" }) {
                if (s.startsWith(l, i)) { i += l.length(); return; }
            }
            int st = i;
            while (i < s.length() && "0123456789+-.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (!STRICT_NUMBER.matcher(s.substring(st, i)).matches()) throw new IllegalArgumentException("bad literal at " + st);
        }
    }

    private static String jsonCheck(String s) { return JsonCheck.validate(s); }

    private static void expectApi(String name, Checked c, int code, String field, String status) {
        try {
            c.run();
            check(name + " should fail with " + code + "/" + field, false);
        } catch (Native2Params.ApiException e) {
            eq(name + " fields", e.code + "/" + e.field + "/" + e.status, code + "/" + field + "/" + status);
        } catch (Throwable t) {
            check(name + " wrong exception " + t, false);
        }
    }

    private static Native2Params.Request parsed(String extra) throws Exception {
        return admitted(query(extra));
    }

    /** 测试专用：语法解析 + 生产同一 PolicyGate（测试 profile 固定时钟），等价旧 API 提交前校验。 */
    private static Native2Params.Request admitted(String rawQuery) throws Exception {
        Native2Params.Request r = Native2Params.parse(rawQuery);
        Native2PolicyTestSupport.gate().admit(r);
        return r;
    }

    private static String argvAfter(List<String> a, String opt) {
        int at = a.indexOf(opt);
        if (at < 0 || at + 1 >= a.size()) return null;
        return a.get(at + 1);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: Native2SelfTest <report-output-path>");
        final String reportPath = args[0];
        line("Native2SelfTest pure JVM; no real helper, getprop or Android framework");
        section("route", new Checked() { @Override public void run() throws Throwable { routeTests(); } });
        section("json", new Checked() { @Override public void run() throws Throwable { jsonTests(); } });
        section("query", new Checked() { @Override public void run() throws Throwable { queryTests(); } });
        section("defaults", new Checked() { @Override public void run() throws Throwable { defaultsTests(); } });
        section("badParams", new Checked() { @Override public void run() throws Throwable { badParamsTests(); } });
        section("appGate", new Checked() { @Override public void run() throws Throwable { appGateTests(); } });
        section("payloadAndIds", new Checked() { @Override public void run() throws Throwable { payloadAndIdsTests(); } });
        section("estimate", new Checked() { @Override public void run() throws Throwable { estimateTests(); } });
        section("api", new Checked() { @Override public void run() throws Throwable { apiTests(); } });
        section("guard", new Checked() { @Override public void run() throws Throwable { guardTests(); } });
        section("manager", new Checked() { @Override public void run() throws Throwable { managerTests(); } });
        section("getprop", new Checked() { @Override public void run() throws Throwable { routeReaderTests(); } });
        line("SUMMARY passed=" + passed + " failed=" + failed + " timezone=" + TimeZone.getDefault().getID());
        Files.write(Paths.get(reportPath), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static Map<String, Object> snapshotJson(Native2JobManager m, Native2JobManager.Accepted a) throws Exception {
        Native2JobManager.Snapshot s = m.get(a.jobId, a.jobKey);
        String json = s.toJson();
        eq("snapshot " + s.state + " JSON strict syntax", jsonCheck(json), null);
        check("snapshot JSON excludes jobKey secret", !json.contains(a.jobKey) && !json.contains("\"jobKey\""));
        return MiniJson.parseObject(json);
    }

    private static void expectManagerError(String label, Checked call, int code, String field, String status) {
        try { call.run(); check(label + " should fail", false); }
        catch (Native2Params.ApiException e) { eq(label, e.code + "/" + e.field + "/" + e.status, code + "/" + field + "/" + status); }
        catch (Throwable t) { check(label + " wrong exception " + t, false); }
    }

    private static void managerTests() throws Exception {
        Native2Params.Request req = Native2Params.parse(query(null));
        ClockX clk = new ClockX(5000L);
        ManualExecutor ex = new ManualExecutor();
        RouteX route = new RouteX(1, false);
        FakeStarter starter = new FakeStarter(new FakeProcess(0));
        EnhancedHelperGuard.Guard guard = new EnhancedHelperGuard.Guard(route, 0L, starter, clk);
        Native2JobManager m = compatManager(guardBackend(guard), clk, ex, 64, 600000L);
        expectIae("manager null engine", () -> new Native2JobManager(null));
        expectManagerError("manager null request", () -> m.submit(null), 1725, "request", "INTERNAL");
        clk.fail = true;
        expectManagerError("manager submit clock failure, not registered", () -> m.submit(req), 1725, "service", "INTERNAL");
        eq("manager submit clock failure does not dispatch", ex.executeCalls, 0);
        expectManagerError("manager query clock failure", () -> m.get("x", "y"), 1725, "service", "INTERNAL");
        clk.fail = false;
        Native2JobManager.Accepted a = m.submit(req);
        check("manager submit returns distinct opaque tokens", a.jobId.matches("[A-Za-z0-9_-]{22}") && a.jobKey.matches("[A-Za-z0-9_-]{43}") && !a.jobId.equals(a.jobKey));
        eq("manager accepted JSON syntax", jsonCheck(a.toJson()), null);
        eq("manager posted only queued; no route/starter reads in caller", route.calls.get() + "/" + starter.calls.get() + "/" + ex.executeCalls, "0/0/1");
        Map<String, Object> pending = snapshotJson(m, a);
        eq("manager pending startedAt zero", pending.get("createdAtMs") + "/" + pending.get("startedAtMs") + "/" + pending.get("finishedAtMs"), "5000/0/0");
        expectManagerError("manager missing key", () -> m.get(a.jobId, null), 1740, "job", "JOB_NOT_FOUND");
        expectManagerError("manager missing id", () -> m.get(null, a.jobKey), 1740, "job", "JOB_NOT_FOUND");
        expectManagerError("manager wrong key", () -> m.get(a.jobId, a.jobKey + "x"), 1740, "job", "JOB_NOT_FOUND");
        expectManagerError("manager key from another id", () -> m.get(a.jobId, "x"), 1740, "job", "JOB_NOT_FOUND");
        expectManagerError("manager duplicate while pending BUSY", () -> m.submit(req), 1723, "job", "BUSY");
        eq("manager pending still only one executor task after busy", ex.executeCalls, 1);
        clk.now = 5003L;
        ex.runNext();
        eq("manager dispatched only on worker; route checked once by backend guard", ex.executeCalls + "/" + route.calls.get() + "/" + starter.calls.get(), "1/1/1");
        eq("manager backend route checked on worker", route.lastThread, Thread.currentThread());
        Map<String, Object> done = snapshotJson(m, a);
        eq("manager worker success timestamps", done.get("createdAtMs") + "/" + done.get("startedAtMs") + "/" + done.get("finishedAtMs"), "5000/5003/5003");
        eq("manager worker state/status/ok/attempt/exit/timedout", done.get("state") + "/" + done.get("status") + "/" + done.get("ok") + "/" + done.get("attempted") + "/" + done.get("exitCode") + "/" + done.get("timedOut"), "terminal/OK/true/true/0/false");
        eq("manager worker deliveredKnown false", ((List<?>) done.get("warnings")).size() + "/" + done.get("deliveredKnown"), "2/false");
        // Capacity = terminal + one active. After completion, a new one is accepted and oldest terminal is evicted only when needed.
        ManualExecutor eSmall = new ManualExecutor();
        Native2JobManager small = compatManager(guardBackend(guard), clk, eSmall, 2, 100L);
        Native2JobManager.Accepted first = small.submit(req);
        expectManagerError("manager bounded busy even with free capacity", () -> small.submit(req), 1723, "job", "BUSY");
        List<Runnable> stale = new ArrayList<Runnable>(eSmall.queue);
        eq("manager queued pending worker once", stale.size(), 1);
        small.shutdown();
        small.shutdown();
        check("manager shutdown idempotent and drops queued work", small.isShutdown() && eSmall.queue.isEmpty() && eSmall.shutdownNowCalls == 1);
        expectManagerError("manager submit after shutdown", () -> small.submit(req), 1725, "service", "INTERNAL");
        Native2JobManager.Snapshot cancelled = small.get(first.jobId, first.jobKey);
        eq("manager pending cancelled shape", cancelled.state + "/" + cancelled.status + "/" + cancelled.attempted + "/" + cancelled.exitCode + "/" + cancelled.ok + "/" + cancelled.durationMs + "/" + cancelled.finishedAtMs + "/" + cancelled.reason, "terminal/INTERRUPTED/false/-1/false/0/5003/服务关闭，实验 job 已取消（未启动 helper）");
        eq("manager pending cancelled warning", cancelled.warnings, Arrays.asList("服务关闭，job 尚未启动；deliveredKnown=false"));
        eq("manager cancelled snapshot excludes secret JSON", jsonCheck(cancelled.toJson()) + "/" + cancelled.toJson().contains(first.jobKey), "null/false");
        for (Runnable task : stale) task.run();
        eq("manager stale queued task is harmless no-op", starter.calls.get(), 1);
        // TTL and eviction with a controllable clock. No real sleeping.
        ManualExecutor e2 = new ManualExecutor();
        FakeStarter fs2 = new FakeStarter(new FakeProcess(0));
        ClockX c2 = new ClockX(100L);
        RouteX route2 = new RouteX(1, false);
        EnhancedHelperGuard.Guard g2 = new EnhancedHelperGuard.Guard(route2, 0L, fs2, c2);
        Native2JobManager bounded = compatManager(guardBackend(g2), c2, e2, 2, 1000L);
        Native2JobManager.Accepted old = bounded.submit(req);
        c2.now = 110L;
        e2.runNext();
        Native2JobManager.Accepted mid = bounded.submit(req);
        c2.now = 210L;
        e2.runNext();
        // Two terminal records at capacity; oldest must be evicted to accept a new job.
        Native2JobManager.Accepted newest = bounded.submit(req);
        expectManagerError("manager capacity evicts oldest terminal", () -> bounded.get(old.jobId, old.jobKey), 1740, "job", "JOB_NOT_FOUND");
        eq("manager capacity kept newer terminal", bounded.get(mid.jobId, mid.jobKey).state, "terminal");
        eq("manager new active accepted after eviction", bounded.get(newest.jobId, newest.jobKey).state, "pending");
        // Active is never evicted by capacity or purge: finish it after clock advances.
        c2.now = 5100L;
        e2.runNext();
        Native2JobManager.Snapshot late = bounded.get(newest.jobId, newest.jobKey);
        eq("manager active survives until completion despite huge elapsed", late.state + "/" + late.status + "/" + late.durationMs, "terminal/OK/0");
        e2.shutdownNow();
        bounded.shutdown();
        // Executor rejection is a service error, rolls back the active slot and never reaches route/starter.
        RejectOnceExecutor rej = new RejectOnceExecutor();
        final Native2JobManager rollback = compatManager(guardBackend(g2), c2, rej, 1, 1000L);
        expectManagerError("manager rollback after async dispatch fails", () -> rollback.submit(req), 1725, "service", "INTERNAL");
        eq("manager rejection did not start fake process", fs2.calls.get(), 3);
        Native2JobManager.Accepted afterReject = rollback.submit(req);
        eq("manager rejection rollback releases owner slot", afterReject.jobId.length(), 22);
        eq("manager executor second submit queued", rej.queue.size(), 1);
        rollback.shutdown();
        m.shutdown();
    }

    private static final class TrackedStream extends ByteArrayInputStream {
        final AtomicInteger closes = new AtomicInteger();
        boolean failRead;
        TrackedStream(String s) { super(s.getBytes(StandardCharsets.UTF_8)); }
        @Override public synchronized int read(byte[] b, int off, int len) {
            if (failRead) throw new IllegalStateException("fake stream read failure");
            return super.read(b, off, len);
        }
        @Override public void close() throws IOException { closes.incrementAndGet(); super.close(); }
    }

    private static final class GatedStream extends InputStream {
        final CountDownLatch closed = new CountDownLatch(1);
        final boolean stubborn;
        GatedStream(boolean stubborn) { this.stubborn = stubborn; }
        private int awaitGate() throws IOException {
            while (true) {
                try { closed.await(); return -1; }
                catch (InterruptedException ie) {
                    if (stubborn) continue;
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("fake blocked read interrupted");
                }
            }
        }
        @Override public int read() throws IOException { return awaitGate(); }
        @Override public int read(byte[] b, int off, int len) throws IOException { return awaitGate(); }
        @Override public void close() { closed.countDown(); }
    }

    private static final class FakeProp implements GetpropRouteState.PropProcess {
        final InputStream stream;
        boolean waitFalseFirst;
        int throwInterruptedAt;
        int throwRuntimeAt;
        boolean exitThrows;
        int exit;
        boolean ignoreDestroy;
        boolean destroyThrows;
        boolean forceThrows;
        int waitCalls, destroyCalls, forceCalls;
        long firstTimeout = -1L, lastTimeout = -1L;
        TimeUnit firstUnit, lastUnit;
        FakeProp(InputStream stream) { this.stream = stream; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            waitCalls++;
            lastTimeout = timeout; lastUnit = unit;
            if (waitCalls == 1) { firstTimeout = timeout; firstUnit = unit; }
            if (waitCalls == throwInterruptedAt) throw new InterruptedException("fake prop wait interrupted");
            if (waitCalls == throwRuntimeAt) throw new IllegalStateException("fake prop wait runtime");
            if (waitCalls == 1 && waitFalseFirst) return false;
            if (destroyCalls > 0) return forceCalls > 0 || !ignoreDestroy;
            return true;
        }
        @Override public int exitValue() {
            if (exitThrows) throw new IllegalStateException("fake prop exit unavailable");
            return exit;
        }
        @Override public InputStream stdout() { return stream; }
        @Override public void destroy() {
            destroyCalls++;
            if (destroyThrows) throw new IllegalStateException("fake prop destroy failed");
        }
        @Override public void destroyForcibly() {
            forceCalls++;
            if (forceThrows) throw new IllegalStateException("fake prop force failed");
        }
    }

    private static final class FakeLauncher implements GetpropRouteState.Launcher {
        FakeProp proc;
        boolean returnNull;
        Throwable fail;
        List<String> lastArgv;
        int calls;
        @Override public GetpropRouteState.PropProcess start(List<String> argv) throws IOException {
            calls++;
            lastArgv = new ArrayList<String>(argv);
            if (fail instanceof IOException) throw (IOException) fail;
            if (fail instanceof RuntimeException) throw (RuntimeException) fail;
            if (fail instanceof Error) throw (Error) fail;
            return returnNull ? null : proc;
        }
    }

    private static void routeReaderTests() throws Exception {
        eq("getprop command exact direct argv", GetpropRouteState.command(), Arrays.asList("/system/bin/getprop", "lp_someip_route_state"));
        check("getprop command immutable", throwsUoe(new Checked() { @Override public void run() { GetpropRouteState.command().add("x"); } }));
        eq("getprop default production adapter constructible without executing", new GetpropRouteState() != null, true);
        expectIae("getprop null launcher", () -> new GetpropRouteState(null, 100L));
        expectIae("getprop zero timeout", () -> new GetpropRouteState(new FakeLauncher(), 0L));
        check("getprop one ms timeout constructible", new GetpropRouteState(new FakeLauncher(), 1L) != null);
        for (final String good : new String[] { "1", "1\n", "1\r\n" }) {
            TrackedStream ts = new TrackedStream(good);
            FakeLauncher l = new FakeLauncher(); l.proc = new FakeProp(ts);
            int val = new GetpropRouteState(l, 120L).lpSomeipRouteState();
            eq("getprop accepts exact " + good.replace("\r", "\\r").replace("\n", "\\n"), val, 1);
            eq("getprop argv and bounded wait", l.calls + "|" + l.lastArgv + "|" + l.proc.firstUnit, "1|[/system/bin/getprop, lp_someip_route_state]|NANOSECONDS");
            check("getprop budget positive within limit", l.proc.firstTimeout > 0L && l.proc.firstTimeout <= TimeUnit.MILLISECONDS.toNanos(120L));
            check("getprop successful stream closed by reader", ts.closes.get() >= 1);
            eq("getprop success does not kill finished process", l.proc.destroyCalls + "/" + l.proc.forceCalls + "/" + l.proc.waitCalls, "0/0/1");
        }
        for (String wrong : new String[] { "", "0", "2", " 1", "1 ", "1\n\n", "1\r", "\n1", "true", "1\u0000", "11", "1111111111111111", repeat('1', 17), "１" }) {
            TrackedStream ts = new TrackedStream(wrong);
            FakeLauncher l = new FakeLauncher(); l.proc = new FakeProp(ts);
            eq("getprop not ready malformed " + wrong.replace("\n", "\\n").replace("\r", "\\r").replace("\u0000", "\\0"), new GetpropRouteState(l, 120L).lpSomeipRouteState(), 0);
            check("getprop malformed stream closed", ts.closes.get() >= 1);
        }
        FakeLauncher l = new FakeLauncher(); l.returnNull = true;
        eq("getprop null process fail closed", new GetpropRouteState(l, 3L).lpSomeipRouteState() + "/" + l.calls, "0/1");
        for (Throwable f : new Throwable[] { new IOException("fake exec io"), new IllegalStateException("fake exec runtime"), new AssertionError("fake exec error") }) {
            l = new FakeLauncher(); l.fail = f; final FakeLauncher lf = l;
            eq("getprop launch failure " + f.getClass().getSimpleName(), new GetpropRouteState(lf, 3L).lpSomeipRouteState() + "/" + lf.calls, "0/1");
        }
        TrackedStream notRead = new TrackedStream("1");
        l = new FakeLauncher(); l.proc = new FakeProp(notRead); l.proc.exit = 2;
        eq("getprop nonzero exit not ready; exit known no kill", new GetpropRouteState(l, 120L).lpSomeipRouteState() + "/" + l.proc.destroyCalls + "/" + notRead.closes.get(), "0/0/0");
        notRead = new TrackedStream("1");
        l = new FakeLauncher(); l.proc = new FakeProp(notRead); l.proc.exitThrows = true;
        eq("getprop unavailable exit not ready no stream opened", new GetpropRouteState(l, 120L).lpSomeipRouteState() + "/" + notRead.closes.get(), "0/0");
        l = new FakeLauncher(); l.proc = new FakeProp(null);
        eq("getprop null stdout not ready", new GetpropRouteState(l, 120L).lpSomeipRouteState(), 0);
        // Read failure returns 0; finally closes the open stream in reader itself.
        TrackedStream badRead = new TrackedStream("1"); badRead.failRead = true;
        l = new FakeLauncher(); l.proc = new FakeProp(badRead);
        eq("getprop stream runtime failure not ready", new GetpropRouteState(l, 120L).lpSomeipRouteState() + "/" + (badRead.closes.get() >= 1), "0/true");
        // Child wait timeout: stop(), destroy -> grace wait 100ms -> force only when not stopped.
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.waitFalseFirst = true;
        GetpropRouteState state = new GetpropRouteState(l, 90L);
        eq("getprop child timeout returns not ready", state.lpSomeipRouteState(), 0);
        eq("getprop child timeout destroy then short grace", l.proc.destroyCalls + "/" + l.proc.forceCalls + "/" + l.proc.waitCalls + "/" + l.proc.lastTimeout + "/" + l.proc.lastUnit, "1/0/2/100/MILLISECONDS");
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.waitFalseFirst = true; l.proc.ignoreDestroy = true;
        eq("getprop stubborn child force fallback", new GetpropRouteState(l, 90L).lpSomeipRouteState() + "/" + l.proc.destroyCalls + "/" + l.proc.forceCalls, "0/1/1");
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.waitFalseFirst = true; l.proc.ignoreDestroy = true; l.proc.destroyThrows = true; l.proc.forceThrows = true;
        eq("getprop cleanup exceptions fail closed", new GetpropRouteState(l, 90L).lpSomeipRouteState() + "/" + l.proc.destroyCalls + "/" + l.proc.forceCalls, "0/1/1");
        // Runtime exception from process wait is contained and cleanup still runs.
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.throwRuntimeAt = 1;
        eq("getprop wait runtime contained with cleanup", new GetpropRouteState(l, 90L).lpSomeipRouteState() + "/" + l.proc.destroyCalls + "/" + l.proc.forceCalls + "/" + l.proc.waitCalls, "0/1/0/2");
        // Initial wait interruption restores status, and finally wait sees destroy release.
        final FakeLauncher interrupted = new FakeLauncher(); interrupted.proc = new FakeProp(new TrackedStream("1")); interrupted.proc.throwInterruptedAt = 1;
        try {
            eq("getprop interrupted wait not ready", new GetpropRouteState(interrupted, 90L).lpSomeipRouteState(), 0);
            eq("getprop interrupted wait restores flag and cleans process", Thread.currentThread().isInterrupted() + "/" + interrupted.proc.destroyCalls, "true/1");
        } finally { Thread.interrupted(); }
        // Grace wait interruption must still force kill and restore the flag.
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.waitFalseFirst = true; l.proc.throwInterruptedAt = 2;
        try {
            eq("getprop grace interrupt forces and restores", new GetpropRouteState(l, 90L).lpSomeipRouteState() + "/" + l.proc.forceCalls + "/" + Thread.currentThread().isInterrupted(), "0/1/true");
        } finally { Thread.interrupted(); }
        // Grace wait runtime still force kills.
        l = new FakeLauncher(); l.proc = new FakeProp(new TrackedStream("1")); l.proc.waitFalseFirst = true; l.proc.throwRuntimeAt = 2;
        eq("getprop grace runtime forces", new GetpropRouteState(l, 90L).lpSomeipRouteState() + "/" + l.proc.forceCalls, "0/1");
        // Pipe held open by descendant: route read must return within its own budget even though no EOF arrives.
        GatedStream gated = new GatedStream(false);
        l = new FakeLauncher(); l.proc = new FakeProp(gated);
        final FakeLauncher gatedLauncher = l;
        final int[] gateResult = new int[1];
        final Throwable[] gateFailure = new Throwable[1];
        Thread gateCaller = new Thread(new Runnable() {
            @Override public void run() {
                try { gateResult[0] = new GetpropRouteState(gatedLauncher, 80L).lpSomeipRouteState(); }
                catch (Throwable t) { gateFailure[0] = t; }
            }
        }, "native2-test-gated-getprop");
        gateCaller.setDaemon(true);
        gateCaller.start();
        gateCaller.join(3000L);
        check("getprop blocked pipe does not hang caller", !gateCaller.isAlive() && gateFailure[0] == null);
        eq("getprop blocked pipe returns not ready", gateResult[0], 0);
        check("getprop blocked pipe reader eventually closed", gated.closed.await(3L, TimeUnit.SECONDS));
        // Even an interrupt-ignoring stream is eventually unblocked by the bounded asynchronous closer.
        final GatedStream stubborn = new GatedStream(true);
        l = new FakeLauncher(); l.proc = new FakeProp(stubborn);
        int stub = new GetpropRouteState(l, 80L).lpSomeipRouteState();
        eq("getprop interrupt-ignoring stream still bounded result", stub, 0);
        check("getprop interrupt-ignoring stream closed asynchronously", stubborn.closed.await(3L, TimeUnit.SECONDS));
    }

    private static void routeTests() {
        String[][] cases = {
            { "/api/someip", "LEGACY" }, { "/api/someip?native=1", "LEGACY" },
            { "/api/someip?native=%31", "LEGACY" }, { "/api/someip?native=1&t=123&client=c11car", "LEGACY" },
            { "/api/someip?NATIVE=1", "LEGACY" }, { "/api/someip?native=1&value=env", "LEGACY" },
            { "/api/someip?foo=1&native=1&native%5B%5D=1", "LEGACY" },
            { "/api/someip?native=2", "NATIVE2" }, { "/api/someip?native=2&native=2", "NATIVE2" },
            { "/api/someip?native=1&native=1", "NATIVE2" }, { "/api/someip?native=1&native=2", "NATIVE2" },
            { "/api/someip?native=1&native=0", "NATIVE2" }, { "/api/someip?native=", "NATIVE2" },
            { "/api/someip?native", "NATIVE2" }, { "/api/someip?native=+1", "NATIVE2" },
            { "/api/someip?native=1&%6E%61%74%69%76%65=0", "NATIVE2" }, { "/api/someip?native%00=1", "LEGACY" },
            { "/api/someip?%00native=1", "LEGACY" }, { "/api/someip?foo=1&bar=2", "LEGACY" },
            { "/api/someip?vendor=foo", "LEGACY" }, { "/api/someipp?native=2", "NATIVE2" },
            { "/api/someip/?native=2", "NATIVE2" }, { "/api/someip?action=", "NATIVE2" },
            { "/api/someip?action=submit", "NATIVE2" }, { "/api/someip?action=env", "NATIVE2" },
            { "/api/someip?job=", "NATIVE2" }, { "/api/someip?job=123", "NATIVE2" },
            { "/api/someip?job-key=", "NATIVE2" }, { "/api/someip?job-key=abc", "NATIVE2" },
            { "/api/someip?job-key=1&native=1", "NATIVE2" }, { "/api/someip?%6Aob-key=1&native=1", "NATIVE2" },
            { "/api/someip?job%00=1&native=1", "LEGACY" }, { "/api/someip?native=1&native%00=2", "LEGACY" },
            { "/api/someip?native=1&foo=action%3Djob", "LEGACY" }, { "/api/someip?foo=1?native=2&native=1", "LEGACY" },
            { "/api/someip?foo=1&bar=action=job", "LEGACY" }, { "/api/someip?=native%3D2&native=1", "LEGACY" },
            { "/api/other?native=2&action=job", "LEGACY" }, { "/api/someipX?native=0&action=job", "NATIVE2" },
            { "/api/somei?native=2", "LEGACY" }, { "/API/SOMEIP?native=2", "LEGACY" },
            { "/api/someip%3f?native=1", "LEGACY" }, { "/api/someip%3fnative=2", "LEGACY" },
            { "", "LEGACY" }, { null, "LEGACY" },
        };
        for (int i = 0; i < cases.length; i++) {
            String p = cases[i][0];
            boolean native2 = SomeIpRoute.classify(p) == SomeIpRoute.Kind.NATIVE2;
            eq("route.classify[" + i + "] " + p, native2 ? "NATIVE2" : "LEGACY", cases[i][1]);
        }
        String[][] legacy = {
            { "/api/someip?native=1", "1" }, { "/api/someip?native=%31", "1" },
            { "/api/someip?native=1&t=1&t=2", "1" }, { "/api/someip?native=1&&client=x", "1" },
            { "/api/someip?native=2", null }, { "/api/someip?native=1&native=1", null },
            { "/api/someip?native=1&native=0", null }, { "/api/someip?native=1&native", null },
            { "/api/someip?native=1+", null }, { "/api/someip?native=1%20", null },
            { "/api/someip?native=%2B1", null }, { "/api/someip?native=01", null },
            { "/api/someip", null }, { null, null }, { "", null },
            { "native=1", "1" }, { "native%3d1", null },
            { "/api/someipX?native=1", "1" }, { "/other?%6Eative=1", "1" },
            { "/api/someip?a=1&native=1&b=2", "1" }, { "/api/someip?na%74ive=1", "1" },
            { "/api/someip?native=1%31", null }, { "/api/someip?native=%ZZ", null },
        };
        for (int i = 0; i < legacy.length; i++) {
            eq("route.legacyNativeValue[" + i + "] " + legacy[i][0], SomeIpRoute.legacyNativeValue(legacy[i][0]), legacy[i][1]);
        }
        for (String p : new String[] { "/api/someip", "/api/someip?native=2", "/api/someip?" }) check("route exact " + p, SomeIpRoute.isExactNative2Path(p));
        for (String p : new String[] { null, "", "/api/someip/", "/api/someip/x?native=2", "/api/someipX", "/api/someip%3f", "/API/someip", " /api/someip" }) check("route exact rejects " + p, !SomeIpRoute.isExactNative2Path(p));
        check("route exact query ? is opaque", SomeIpRoute.isExactNative2Path("/api/someip?native=2?action=job"));
    }

    private static void jsonTests() throws Exception {
        eq("json null", Native2Json.quote(null), "null");
        eq("json empty", Native2Json.quote(""), "\"\"");
        eq("json named escapes", Native2Json.quote("\"\\\b\f\n\r\t"), "\"\\\"\\\\\\b\\f\\n\\r\\t\"");
        eq("json slash not escaped", Native2Json.quote("a/b"), "\"a/b\"");
        StringBuilder controls = new StringBuilder();
        for (int c = 0; c <= 0x7f; c++) controls.append((char) c);
        String cq = Native2Json.quote(controls.toString());
        eq("json all U+0000..U+007F decode via MiniJson", MiniJson.parseObject("{\"v\":" + cq + "}").get("v"), controls.toString());
        eq("json DEL escaped", Native2Json.quote("\u007f"), "\"\\u007f\"");
        eq("json U+2028/2029 escaped", Native2Json.quote("\u2028\u2029"), "\"\\u2028\\u2029\"");
        eq("json emoji kept as valid pair", Native2Json.quote("\ud83d\ude00"), "\"\ud83d\ude00\"");
        eq("json BMP unicode kept", Native2Json.quote("\u4e2d\u6587/\u00e9"), "\"\u4e2d\u6587/\u00e9\"");
        eq("json lone high", Native2Json.quote("\ud83d"), "\"\\ud83d\"");
        eq("json lone low", Native2Json.quote("\ude00"), "\"\\ude00\"");
        eq("json reversed surrogates", Native2Json.quote("\ude00\ud83d"), "\"\\ude00\\ud83d\"");
        eq("json lone high then valid emoji", Native2Json.quote("\ud83d\ud83d\ude00"), "\"\\ud83d" + new String(Character.toChars(0x1F600)) + "\"");
        eq("json high after valid emoji", Native2Json.quote("\ud83d\ude00\ud800"), "\"\ud83d\ude00\\ud800\"");
        eq("json high + ASCII", Native2Json.quote("\ud800a"), "\"\\ud800a\"");
        eq("json U+FEFF kept", Native2Json.quote("\ufeff"), "\"\ufeff\"");
        eq("json MiniJson raw emoji decodes", MiniJson.parseObject("{\"v\":" + Native2Json.quote("\ud83d\ude00") + "}").get("v"), "\ud83d\ude00");
        String[] samples = { cq, "control \u0000\u0001\u001f end", "{\"a\":\"x\\ny\",\"b\":[\"\\u0000\",\"\u2028\"]}", "\ud83d\ude00 / \u4e2d\u6587 / \\\" \b\f\n\r\t\ud800" };
        for (int i = 0; i < samples.length; i++) {
            String out = Native2Json.quote(samples[i]);
            eq("json syntax sample " + i, jsonCheck(out), null);
            eq("json MiniJson semantics sample " + i, MiniJson.parseObject("{\"v\":" + out + "}").get("v"), samples[i]);
        }
        eq("json truncated is detected by strict checker", jsonCheck("\"unterminated") != null, true);
        eq("json raw control is detected by strict checker", jsonCheck("\"a\nb\"") != null, true);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 65536; i++) big.append((char) ('\u0100' + (i % 0x2000)));
        eq("json long Unicode round-trip", MiniJson.parseObject("{\"v\":" + Native2Json.quote(big.toString()) + "}").get("v"), big.toString());
        eq("json quote does not truncate", Native2Json.quote(repeat('x', 100000)).length(), 100002);
    }

    private static void queryTests() throws Exception {
        eq("query null", Native2Params.parseQuery(null).size(), 0);
        eq("query empty", Native2Params.parseQuery("").size(), 0);
        Map<String, List<String>> q = Native2Params.parseQuery("?a=1&a=2&b=x=y=z&c&=&native%3D2=&empty&&plus=a+b&bad=%ZZ&bad2=%E4%BD");
        eq("query order", new ArrayList<String>(q.keySet()), Arrays.asList("a", "b", "c", "", "native=2", "empty", "plus", "bad", "bad2"));
        eq("query duplicate accumulate", q.get("a"), Arrays.asList("1", "2"));
        eq("query keeps subsequent equals", q.get("b"), Arrays.asList("x=y=z"));
        eq("query valueless key", q.get("c"), Arrays.asList(""));
        eq("query valueless empty key distinct", q.get(""), Arrays.asList(""));
        eq("query empty segment skipped", q.get("empty"), Arrays.asList(""));
        eq("query percent-decoded key", q.get("native=2"), Arrays.asList(""));
        eq("query plus to space", q.get("plus"), Arrays.asList("a b"));
        eq("query malformed percent literal", q.get("bad"), Arrays.asList("%ZZ"));
        eq("query incomplete utf8 replacement per JDK decoder", q.get("bad2"), Arrays.asList("\ufffd"));
        eq("query UTF-8 decode", Native2Params.parseQuery("k=%E4%B8%AD+e%CC%81").get("k"), Arrays.asList("中 e\u0301"));
        eq("query leading ? still parses following ? in value", Native2Params.parseQuery("?native=1?native=2&x=1").get("native"), Arrays.asList("1?native=2"));
        eq("query prefix before first ? excluded", Native2Params.parseQuery("/api/someip?native=2&x=1").get("native"), Arrays.asList("2"));
        eq("query without ? treated as query", Native2Params.parseQuery("native=2&x=a=b").get("x"), Arrays.asList("a=b"));
        eq("query first absent", Native2Params.first(q, "absent"), null);
        eq("query first duplicate", Native2Params.first(Native2Params.parseQuery("k=&k=2"), "k"), "");
        Map<String, List<String>> nullVal = new java.util.LinkedHashMap<String, List<String>>(); nullVal.put("x", null);
        eq("query first null list", Native2Params.first(nullVal, "x"), null);
        check("query hint service", Native2Params.hasSubmitParams(Native2Params.parseQuery("service=1")));
        check("query hint allowOccupied", Native2Params.hasSubmitParams(Native2Params.parseQuery("allowOccupied=0")));
        check("query no submit hint for job/audit", !Native2Params.hasSubmitParams(Native2Params.parseQuery("native=2&action=job&job=a&job-key=b&t=1&client=c&unknown=1")));
        eq("query empty first is absent sentinel", Native2Params.first(Native2Params.parseQuery("x"), "x"), "");
    }

    private static void defaultsTests() throws Exception {
        Native2Params.Request r = Native2Params.parse("/api/someip?native=2&service=1&instance=0&group=0&event=0");
        eq("params default app", r.config.app, "c11test_pub");
        eq("params default hard estimate", r.hardTimeoutMs, 10400L);
        eq("params guard derived default", r.config.hardTimeoutMs, 8000L + 100L + 300L + 2000L);
        List<String> a = r.config.argv();
        eq("params argv direct binary", a.get(0), EnhancedHelperGuard.DEFAULT_HELPER_PATH);
        eq("params argv app", argvAfter(a, "--app"), "c11test_pub");
        eq("params argv service/instance", argvAfter(a, "--service") + "/" + argvAfter(a, "--instance"), "1/0");
        eq("params argv group", argvAfter(a, "--group"), "0");
        eq("params argv event", argvAfter(a, "--event"), "0");
        eq("params argv value", argvAfter(a, "--value"), "1");
        eq("params argv reliability/count/interval", argvAfter(a, "--reliability") + "/" + argvAfter(a, "--count") + "/" + argvAfter(a, "--interval-ms"), "udp/1/100");
        eq("params argv timeout/stop", argvAfter(a, "--timeout-ms") + "/" + argvAfter(a, "--stop-ms"), "8000/300");
        check("params no --hex in literal mode", !a.contains("--hex"));
        check("params argv immutable", throwsUoe(new Checked() { @Override public void run() { r.config.argv().add("x"); } }));
        Native2Params.Request explicit = Native2Params.parse(query("&t=1&t=2&client=a&client=b&t&action=submit&allowOccupied=0&app=c11test_pub"));
        eq("params audit ignored/action submit/allowed occupancy flag", explicit.config.app, "c11test_pub");
        Native2Params.Request emptyNormals = Native2Params.parse(bare("app=&action=&job=&allowOccupied=&reliability="));
        eq("params empty app falls back", emptyNormals.config.app, "c11test_pub");
        eq("params empty reliability falls back", emptyNormals.config.reliability, "udp");
        eq("params empty optional action/job/allowOccupied normalized", emptyNormals.config.payload + "/" + emptyNormals.config.count, "1/1");
        Native2Params.Request v = Native2Params.parse(bare("value=a=b&reliability=tcp&count=2&interval-ms=150&timeout-ms=500&stop-ms=0"));
        eq("params payload may hold equals", v.config.payload, "a=b");
        eq("params tcp", argvAfter(v.config.argv(), "--reliability"), "tcp");
        eq("params custom estimate", v.hardTimeoutMs, 500L + 300L + 2000L);
        Native2Params.Request ws = Native2Params.parse("native=2&service=%2032785%20&instance=0&group=1&event=1&count=%202%20&interval-ms=%20100%20&t=1&t=two&app=c11test_pub");
        eq("params count digits trimmed", ws.config.count, 2);
        eq("params service trim", ws.config.service, 32785);
        eq("form plus decodes to space before integer trim", Native2Params.parse("native=2&service=+1&instance=0&group=0&event=0").config.service, 1);
        eq("params opaque t ignored and trimmed options used", ws.hardTimeoutMs, 10500L);
        for (String c : new String[] { "service=0", "service=65536" }) {
            expectApi("params out-of-range " + c, () -> Native2Params.parse("native=2&instance=0&group=1&event=1&interval-ms=100&timeout-ms=8000&stop-ms=300&count=1&" + c), 1720, "service", "BAD_ARGS");
        }
        Native2Params.Request leading = Native2Params.parse("native=2&service=0001&instance=0&group=1&event=1&count=0002");
        eq("params decimal nonnegative digits accepted", leading.config.count + "/" + leading.config.service, "2/1");
        Native2Params.Request defmode = Native2Params.parse(bare("app=c11test_pub"));
        eq("params explicit IDs forwarded", defmode.config.groups + "/" + defmode.config.events.get(0), "[32768]/1004");
    }

    private static void badParamsTests() throws Exception {
        String[][] wire = {
            { "unknown=1", "unknown", "1720" }, { "extra=x", "extra", "1720" },
            { "service=32785&service=32786", "service", "1720" }, { "app=c11test_a&app=c11test_b", "app", "1720" },
            { "value=1&value=2", "value", "1720" }, { "count=1&count=2", "count", "1720" },
            { "native=1", "native", "1720" }, { "native=3", "native", "1720" }, { "native=+2", "native", "1720" },
            { "native=02", "native", "1720" }, { "native=&native=2", "native", "1720" },
            { "action=job", "action", "1720" }, { "action=env", "action", "1720" }, { "job=abc", "job", "1720" },
            { "allowOccupied=1", "allowOccupied", "1721" }, { "allowOccupied=yes", "allowOccupied", "1721" },
            { "allowOccupied=false", "allowOccupied", "1721" }, { "allowOccupied=00", "allowOccupied", "1721" },
            // Builder 默认 payload 为字面量 "1"；裸 hex 经 Builder.value("hex:...") 覆盖后按 value 字段报错。
            { "hex=4g", "value", "1720" }, { "hex=0", "value", "1720" },
            { "hex=ABC", "value", "1720" }, { "hex=ellipsis", "value", "1720" }, { "hex=0x", "value", "1720" },
            { "pulse-high=1&pulse-low=0", "pulse", "1720" }, { "pulse-gap-ms=100", "pulse", "1720" },
            { "pulse-high=1&pulse-low=0&value=1", "pulse", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=100&value=1", "pulse", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=100&hex=01", "pulse", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=49", "pulse-gap-ms", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=5001", "pulse-gap-ms", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=100&interval-ms=99", "interval-ms", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=100&interval-ms=60001", "interval-ms", "1720" },
            { "value=", "value", "1720" }, { "value=%01", "value", "1720" }, { "value=%7F", "value", "1720" },
            { "value=" + repeat('a', 65536), "value", "1720" },
            { "reliability=udp+", "reliability", "1720" }, { "reliability=UDP", "reliability", "1720" },
            { "reliability=mqtt", "reliability", "1720" },
            { "service=0", "service", "1720" }, { "service=65536", "service", "1720" },
            { "service=%20", "service", "1720" }, { "service=%2B1", "service", "1720" },
            { "service=999999999999", "service", "1720" }, { "instance=65536", "instance", "1720" },
            { "instance=-1", "instance", "1720" }, { "instance=1e3", "instance", "1720" },
            { "group=65536", "group", "1720" }, { "group=-1", "group", "1720" },
            { "group=1,", "group", "1720" }, { "group=,1", "group", "1720" },
            { "group=1&group=", "group", "1720" }, { "group=1,,2", "group", "1720" },
            { "group=0x10", "group", "1720" }, { "group=%20", "group", "1720" },
            { "event=65536", "event", "1720" }, { "event=-1", "event", "1720" },
            { "event=1,", "event", "1720" }, { "event=,1", "event", "1720" },
            { "event=1&event=", "event", "1720" }, { "event=1&event=1:udp", "event", "1720" },
            { "event=1:udp&event=1:tcp", "event", "1720" }, { "event=1:http", "event", "1720" },
            { "event=1:udp:x", "event", "1720" }, { "event=1:", "event", "1720" },
            { "event=:udp", "event", "1720" }, { "event=1:UDP", "event", "1720" },
            { "event=%20", "event", "1720" }, { "event=abc", "event", "1720" },
            { "count=0", "count", "1720" }, { "count=1001", "count", "1720" },
            { "count=-1", "count", "1720" }, { "count=1.5", "count", "1720" },
            { "count=", "count", "1720" }, { "count=0x10", "count", "1720" },
            { "count=2147483648", "count", "1720" }, { "count=10000000000", "count", "1720" },
            { "interval-ms=60001", "interval-ms", "1720" }, { "interval-ms=9", "interval-ms", "1720" },
            { "interval-ms=-1", "interval-ms", "1720" }, { "interval-ms=", "interval-ms", "1720" },
            { "timeout-ms=30001", "timeout-ms", "1720" }, { "timeout-ms=499", "timeout-ms", "1720" },
            { "timeout-ms=0", "timeout-ms", "1720" }, { "timeout-ms=", "timeout-ms", "1720" },
            { "stop-ms=5001", "stop-ms", "1720" }, { "stop-ms=-1", "stop-ms", "1720" },
            { "stop-ms=1.5", "stop-ms", "1720" }, { "stop-ms=", "stop-ms", "1720" },
            { "timeout-ms=1", "timeout-ms", "1720" },
            { "pulse-high=%01&pulse-low=0&pulse-gap-ms=100", "pulse-high", "1720" },
            { "pulse-high=1&pulse-low=%7F&pulse-gap-ms=100", "pulse-low", "1720" },
            { "pulse-high=&pulse-low=0&pulse-gap-ms=100", "pulse-high", "1720" },
            { "pulse-high=1&pulse-low=0&pulse-gap-ms=100&hex=00", "pulse", "1720" },
            { "value=" + repeat('a', 65535) + "x", "value", "1720" },
        };
        for (final String[] c : wire) {
            final String shown = c[0].length() > 100 ? c[0].substring(0, 100) + "..." : c[0];
            int code = Integer.parseInt(c[2]);
            if (code == 1721) {
                expectApi("params bad " + shown, () -> Native2Params.parse(invalidParams(c[0])), code, c[1], "APP_NOT_ALLOWED");
            } else {
                expectApi("params bad " + shown, () -> Native2Params.parse(invalidParams(c[0])), code, c[1], "BAD_ARGS");
            }
        }
        for (String c : new String[] { "native=1", "native=3", "native=+2", "native=02", "native=", "native" }) {
            expectApi("params single wire native " + c, () -> Native2Params.parse("service=32785&instance=32786&group=32768&event=1004&" + c), 1720, "native", "BAD_ARGS");
        }
        expectApi("params null map", () -> Native2Params.parse((Map<String, List<String>>) null), 1720, "query", "BAD_ARGS");
        Map<String, List<String>> unknownNull = new java.util.LinkedHashMap<String, List<String>>(); unknownNull.put("unknown", null);
        expectApi("params unknown null list", () -> Native2Params.parse(unknownNull), 1720, "unknown", "BAD_ARGS");
        Map<String, List<String>> nullService = new java.util.LinkedHashMap<String, List<String>>(); nullService.put("service", null);
        expectApi("params null required list", () -> Native2Params.parse(nullService), 1720, "service", "BAD_ARGS");
        Map<String, List<String>> multi = new java.util.LinkedHashMap<String, List<String>>(); multi.put("service", Arrays.asList("1", "2"));
        expectApi("params direct map duplicate", () -> Native2Params.parse(multi), 1720, "service", "BAD_ARGS");
        Map<String, List<String>> emptyService = new java.util.LinkedHashMap<String, List<String>>(); emptyService.put("service", new ArrayList<String>());
        expectApi("params empty required list", () -> Native2Params.parse(emptyService), 1720, "service", "BAD_ARGS");
        Map<String, List<String>> nullGroup = new java.util.LinkedHashMap<String, List<String>>(); nullGroup.put("group", new ArrayList<String>());
        expectApi("params empty multi list", () -> Native2Params.parse(nullGroup), 1720, "group", "BAD_ARGS");
        expectApi("params omitted instance rejected before missing native", () -> Native2Params.parse("service=1"), 1720, "instance", "BAD_ARGS");
        expectApi("params blank service", () -> Native2Params.parse(invalidParams("service=%20")), 1720, "service", "BAD_ARGS");
        expectApi("params control in payload after decode", () -> Native2Params.parse(bare("value=a%00b")), 1720, "value", "BAD_ARGS");
        expectApi("params newline in payload after decode", () -> Native2Params.parse(bare("value=a%0Ab")), 1720, "value", "BAD_ARGS");
    }

    private static void appGateTests() throws Exception {
        Native2Params.Request r = parsed("&app=c11test_pub");
        eq("app gate accepts reviewed test name", r.config.app, "c11test_pub");
        for (String unreviewed : new String[] { "c11test_", "c11test_x", "c11test_b", "c11test_missing_config", "c11test_" + repeat('a', 56) }) {
            expectApi("unreviewed app rejected " + unreviewed.length(), () -> parsed("&app=" + unreviewed), 1721, "app", "APP_NOT_ALLOWED");
        }
        expectApi("app 65 chars", () -> parsed("&app=c11test_" + repeat('a', 57)), 1721, "app", "APP_NOT_ALLOWED");
        for (String bad : new String[] { "UPPER", "c11test-A", "c11test.A", "c11test_%C3%A4", "c11test_%00", "c11test_%0A", "C11test_x" }) {
            expectApi("app format " + bad, () -> parsed("&app=" + bad), 1721, "app", "APP_NOT_ALLOWED");
        }
        for (String o : EnhancedHelperGuard.OCCUPIED_APPS) {
            expectApi("occupied " + o, () -> parsed("&app=" + o), 1721, "app", "APP_NOT_ALLOWED");
            expectApi("occupied cannot be released " + o, () -> parsed("&app=" + o + "&allowOccupied=1"), 1721, "allowOccupied", "APP_NOT_ALLOWED");
        }
        expectApi("occupied prefix cannot bypass suffix whitelist", () -> parsed("&app=prefix_c11test_car_main_pub"), 1721, "app", "APP_NOT_ALLOWED");
        Native2Params.Request nameData = Native2Params.parse(bare("app=c11test_pub&value=car_main_pub"));
        eq("system names in payload are just data", nameData.config.payload, "car_main_pub");
    }

    private static void payloadAndIdsTests() throws Exception {
        Native2Params.Request r = Native2Params.parse("/api/someip?native=2&service=65535&instance=65535&group=65535,0,1&group=0&group=2&event=0:udp,65535:both&event=1004:tcp,1:both&value=%E4%B8%AD%E6%96%87&reliability=both&count=1000&interval-ms=10&timeout-ms=500&stop-ms=0");
        eq("groups dedupe first occurrence order", r.config.groups, Arrays.asList(65535, 0, 1, 2));
        List<String> ev = new ArrayList<String>();
        for (EnhancedHelperGuard.EventSpec e : r.config.events) ev.add(e.toString());
        eq("events preserve protocol and order", ev, Arrays.asList("0:udp", "65535:both", "1004:tcp", "1:both"));
        eq("UTF-8 literal survives query parser", r.config.payload, "中文");
        eq("ranges at lower/upper bounds", r.config.count + "/" + r.config.intervalMs + "/" + r.config.timeoutMs + "/" + r.config.stopMs, "1000/10/500/0");
        List<String> argv = r.config.argv();
        List<String> groups = new ArrayList<String>();
        List<String> events = new ArrayList<String>();
        for (int i = 0; i < argv.size(); i++) {
            if ("--group".equals(argv.get(i))) groups.add(argv.get(i + 1));
            if ("--event".equals(argv.get(i))) events.add(argv.get(i + 1));
        }
        eq("argv repeats --group", groups, Arrays.asList("65535", "0", "1", "2"));
        eq("argv repeats --event", events, Arrays.asList("0:udp", "65535:both", "1004:tcp", "1:both"));
        Native2Params.Request hex = Native2Params.parse(bare("hex=0aFF"));
        eq("one-byte hex accepted", Native2Params.parse(bare("hex=41")).config.payload, "hex:41");
        eq("hex config kept with prefix", hex.config.payload, "hex:0aFF");
        eq("hex argv strips prefix", argvAfter(hex.config.argv(), "--hex"), "0aFF");
        check("hex mode has no --value", !hex.config.argv().contains("--value"));
        eq("hex max 65535 bytes", Native2Params.parse(bare("hex=" + repeat('a', 131070))).config.payload.length(), 131074);
        expectApi("hex over max", () -> Native2Params.parse(bare("hex=" + repeat('a', 131072))), 1720, "value", "BAD_ARGS");
        eq("payload boundary 65535 ASCII bytes", Native2Params.parse(bare("value=" + repeat('a', 65535))).config.payload.length(), 65535);
        Native2Params.Request multi = Native2Params.parse(bare("value=%E4%B8%AD"));
        eq("multi-byte literal UTF-8", multi.config.payload, "中");
        expectApi("multi-byte UTF-8 explicitly over byte limit", () -> Native2Params.parse(bare("value=" + String.join("", Collections.nCopies(21846, "中")))), 1720, "value", "BAD_ARGS");
        Native2Params.Request pulse = Native2Params.parse(bare("pulse-high=ff&pulse-low=00&pulse-gap-ms=100&interval-ms=100"));
        eq("pulse fields configured", pulse.config.pulseHigh + "/" + pulse.config.pulseLow + "/" + pulse.config.pulseGapMs, "ff/00/100");
        eq("pulse interval defaults to gap", Native2Params.parse(bare("pulse-high=1&pulse-low=0&pulse-gap-ms=100")).config.intervalMs, 100);
        eq("pulse argv high/low/gap", argvAfter(pulse.config.argv(), "--pulse-high") + "/" + argvAfter(pulse.config.argv(), "--pulse-low") + "/" + argvAfter(pulse.config.argv(), "--pulse-gap-ms"), "ff/00/100");
        check("pulse argv has no value or hex", !pulse.config.argv().contains("--value") && !pulse.config.argv().contains("--hex"));
        Native2Params.Request odd = Native2Params.parse(bare("value=value%20with%20space%26and%3D"));
        eq("payload retains space ampersand equals", odd.config.payload, "value with space&and=");
        check("argv is a direct argument, no shell", odd.config.argv().contains("value with space&and=") && odd.config.argv().get(0).startsWith("/"));
        eq("duplicate group arguments merged", Native2Params.parse("native=2&service=32785&instance=32786&event=1004&group=1,%202%20&group=2,1&interval-ms=100&timeout-ms=8000&stop-ms=300&count=1&value=1&reliability=udp").config.groups, Arrays.asList(1, 2));
        Native2Params.Request fallbackEvent = Native2Params.parse("native=2&service=32785&instance=32786&group=32768&event=65535&interval-ms=100&timeout-ms=8000&stop-ms=300&count=1&value=1&reliability=udp");
        eq("explicit event without protocol remains one event", fallbackEvent.config.events.size(), 1);
        eq("event bare protocol falls back to global", fallbackEvent.config.events.get(0).protocol, null);
        eq("minimum service and zero instance/group/event accepted", Native2Params.parse("native=2&service=1&instance=0&group=0&event=0").config.groups, Arrays.asList(0));
    }

    private static void estimateTests() throws Exception {
        Native2Params.Request exact = Native2Params.parse(query("&timeout-ms=24700&count=10&interval-ms=100&stop-ms=300"));
        eq("estimated hard timeout exactly 28000 accepted", exact.hardTimeoutMs, 28000L);
        eq("exactly 28000 reaches guard config", exact.config.hardTimeoutMs, 28000L);
        eq("28000 preserves original argv limits", argvAfter(exact.config.argv(), "--timeout-ms") + "/" + argvAfter(exact.config.argv(), "--count") + "/" + argvAfter(exact.config.argv(), "--interval-ms") + "/" + argvAfter(exact.config.argv(), "--stop-ms"), "24700/10/100/300");
        expectApi("28001 by count", () -> parsed("&timeout-ms=24700&count=11&interval-ms=100&stop-ms=300"), 1724, "count/interval-ms/timeout-ms", "ESTIMATE_TOO_LONG");
        expectApi("28001 by timeout", () -> parsed("&timeout-ms=24701&count=10&interval-ms=100&stop-ms=300"), 1724, "count/interval-ms/timeout-ms", "ESTIMATE_TOO_LONG");
        expectApi("28001 by stop", () -> parsed("&timeout-ms=24700&count=10&interval-ms=100&stop-ms=301"), 1724, "count/interval-ms/timeout-ms", "ESTIMATE_TOO_LONG");
        expectApi("28001 boundary with interval", () -> parsed("&timeout-ms=24710&count=10&interval-ms=100&stop-ms=291"), 1724, "count/interval-ms/timeout-ms", "ESTIMATE_TOO_LONG");
        Native2Params.Request smallest = Native2Params.parse(bare("timeout-ms=500&count=1&interval-ms=10&stop-ms=0&value=1"));
        eq("smallest estimate uses original timeout/count/interval/stop", smallest.hardTimeoutMs, 2510L);
        eq("smallest estimate passed to guard", smallest.config.hardTimeoutMs, 2510L);
        Native2Params.Request pulseMax = Native2Params.parse(bare("pulse-high=1&pulse-low=0&pulse-gap-ms=5000&timeout-ms=2500&count=4&interval-ms=5000&stop-ms=3500"));
        eq("pulse estimate includes count*interval with max gap", pulseMax.hardTimeoutMs, 28000L);
        expectApi("pulse one ms over limit", () -> admitted(bare("pulse-high=1&pulse-low=0&pulse-gap-ms=5000&timeout-ms=2500&count=4&interval-ms=5000&stop-ms=3501")), 1724, "count/interval-ms/timeout-ms", "ESTIMATE_TOO_LONG");
        expectApi("guard interval range wins over estimate", () -> parsed("&timeout-ms=500&count=1000&interval-ms=60001&stop-ms=5000"), 1720, "interval-ms", "BAD_ARGS");
        expectApi("guard timeout range wins over estimate", () -> parsed("&timeout-ms=499&count=1000&interval-ms=60000&stop-ms=5000"), 1720, "timeout-ms", "BAD_ARGS");
        expectApi("invalid reliability wins before estimate", () -> parsed("&reliability=bad&count=1000&interval-ms=60000&timeout-ms=30000"), 1720, "reliability", "BAD_ARGS");
        expectApi("payload guard validation wins before estimate", () -> Native2Params.parse(bare("value=hex%3Azz&count=1000&interval-ms=60000&timeout-ms=30000")), 1720, "value", "BAD_ARGS");
        expectApi("pulse payload guard validation wins before estimate", () -> Native2Params.parse(bare("pulse-high=%01&pulse-low=0&pulse-gap-ms=100&count=1000&interval-ms=60000&timeout-ms=30000")), 1720, "pulse-high", "BAD_ARGS");
    }

    private static EnhancedHelperGuard.Config config() throws Exception {
        return Native2Params.parse(query(null)).config;
    }

    private static void guardTests() throws Exception {
        // Only injected fakes: no call reaches DEFAULT_STARTER or a real Android property.
        RouteX route = new RouteX(1, false);
        ClockX clock = new ClockX(100L);
        FakeStarter st = new FakeStarter(new FakeProcess(0));
        EnhancedHelperGuard.Guard g = new EnhancedHelperGuard.Guard(route, 0L, st, clock);
        EnhancedHelperGuard.Config c = config();
        EnhancedHelperGuard.Result r = g.run(null);
        eq("guard null config status", r.status, EnhancedHelperGuard.ST_BAD_ARGS);
        eq("guard null config did not read route", route.calls.get(), 0);
        eq("guard null config attempted/exit", r.attempted + "/" + r.exitCode, "false/-1");
        eq("guard null config no dispatch", st.calls.get(), 0);
        eq("guard rejection shape", r.warnings + "|" + r.logTail + "|" + r.durationMs + "|" + r.timedOut + "|" + r.deliveredKnown, "[未启动 helper；deliveredKnown=false]||0|false|false");
        for (boolean present : new boolean[] { false, true }) {
            EnhancedHelperGuard.Guard nr = new EnhancedHelperGuard.Guard(present ? new RouteX(1, true) : null, 0L, st, clock);
            EnhancedHelperGuard.Result nr1 = nr.run(c);
            eq("guard route unavailable " + present, nr1.status + "/" + nr1.attempted + "/" + nr1.exitCode + "/" + nr1.timedOut, "ROUTE_NOT_READY/false/-1/false");
            eq("guard route unavailable warning " + present, nr1.warnings, Arrays.asList("未启动 helper；deliveredKnown=false"));
            eq("guard route unavailable no starter call " + present, st.calls.get(), 0);
            check("guard route unavailable reason " + present, nr1.reason != null && !nr1.reason.isEmpty());
        }
        for (int rv : new int[] { 0, 2, -1 }) {
            RouteX zero = new RouteX(rv, false);
            r = new EnhancedHelperGuard.Guard(zero, 0L, st, clock).run(c);
            eq("guard route value " + rv + " not ready", r.status + "/" + r.attempted + "/" + r.exitCode, "ROUTE_NOT_READY/false/-1");
            eq("guard route value " + rv + " reads once", zero.calls.get(), 1);
            eq("guard route value " + rv + " reason", r.reason, "lp_someip_route_state=" + rv + "（需为 1，否则库内 init 可能永久阻塞）");
        }
        eq("guard rejects negative minInterval", throwsIae(() -> new EnhancedHelperGuard.Guard(route, -1L, st, clock)), true);
        eq("guard rejects minInterval over 60000", throwsIae(() -> new EnhancedHelperGuard.Guard(route, 60001L, st, clock)), true);
        eq("guard default starter is non-null and never called", EnhancedHelperGuard.DEFAULT_STARTER != null && st.calls.get() == 0, true);
        final EnhancedHelperGuard.Result okG = g.run(c);
        r = okG;
        eq("guard OK status/exit/attempt/timeout/delivery", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.timedOut + "/" + r.deliveredKnown, "OK/0/true/false/false");
        eq("guard valid fake dispatches once", st.calls.get(), 1);
        eq("guard valid fake argv exact", st.lastArgv, c.argv());
        eq("guard OK warnings", r.warnings, Arrays.asList("notify 无 ACK：退出码与日志仅说明调用窗口，deliveredKnown 恒为 false，需对端回读确认", "exit=0 仅表示 notify 在 registered=1 窗口发出，不代表对端收到或业务生效"));
        eq("guard OK reason/log/duration", r.reason + "|" + r.logTail + "|" + r.durationMs, "helper 退出码 0||0");
        check("guard result warnings immutable", throwsUoe(() -> okG.warnings.add("x")));
        eq("guard exit classify 0 through 8", Arrays.asList(EnhancedHelperGuard.classifyExit(0), EnhancedHelperGuard.classifyExit(2), EnhancedHelperGuard.classifyExit(3), EnhancedHelperGuard.classifyExit(4), EnhancedHelperGuard.classifyExit(5), EnhancedHelperGuard.classifyExit(6), EnhancedHelperGuard.classifyExit(7), EnhancedHelperGuard.classifyExit(8)), Arrays.asList("OK", "BAD_ARGS", "LIB_VERIFY_FAILED", "INIT_FAILED", "REG_TIMEOUT", "REG_LOST", "INTERRUPTED", "STOP_FAILED"));
        eq("guard classify unknown codes", EnhancedHelperGuard.classifyExit(1) + "/" + EnhancedHelperGuard.classifyExit(-1) + "/" + EnhancedHelperGuard.classifyExit(9) + "/" + EnhancedHelperGuard.classifyExit(127), "UNKNOWN/UNKNOWN/UNKNOWN/UNKNOWN");
        int[] exits = { 0, 2, 3, 4, 5, 6, 7, 8, 1, -1, 127 };
        for (int exit : exits) {
            FakeProcess fp = new FakeProcess(exit);
            clock.now = 200L;
            EnhancedHelperGuard.Result er = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(fp), clock).run(c);
            eq("guard exit " + exit + " classification/attempt", er.status + "/" + er.exitCode + "/" + er.attempted + "/" + er.timedOut + "/" + er.ok(), EnhancedHelperGuard.classifyExit(exit) + "/" + exit + "/true/false/" + (exit == 0));
            eq("guard exit " + exit + " warnings", er.warnings.size(), exit == 0 ? 2 : 1);
            eq("guard exit " + exit + " reason", er.reason, "helper 退出码 " + exit);
            eq("guard exit " + exit + " wait budget/unit", fp.lastTimeout + "/" + fp.lastUnit, "10400/MILLISECONDS");
            eq("guard exit " + exit + " does not destroy", fp.destroyCalls + "/" + fp.forceCalls, "0/0");
        }
        // Starter failures never fabricate a started process; even an Error is contained at this boundary.
        for (Throwable failure : new Throwable[] { new IOException("fake spawn"), new IllegalStateException("fake runtime") }) {
            FakeStarter failing = new FakeStarter(new FakeProcess(0));
            failing.throwOnStart = failure;
            failing.clock = clock;
            failing.clockAtStart = 250L;
            clock.now = 100L;
            // The injected clock advances while start() is in flight; duration is observed before the exception surfaces.
            r = new EnhancedHelperGuard.Guard(new RouteX(1, false), 0L, failing, clock).run(c);
            eq("guard start failure " + failure.getClass().getSimpleName(), r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.durationMs, "EXEC_FAILED/-1/false/150");
            check("guard start failure reason", r.reason.equals("启动 helper 失败: " + failure));
            eq("guard start attempted once", failing.calls.get(), 1);
        }
        FakeStarter nullStarter = new FakeStarter(null); nullStarter.returnNull = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, nullStarter, clock).run(c);
        eq("guard null process EXEC_FAILED", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + nullStarter.calls.get(), "EXEC_FAILED/-1/false/1");
        eq("guard null process reason", r.reason, "ProcessStarter 返回空进程");
        // Normal logs are separate channels; never merge stderr into stdout as one successful line.
        FakeProcess logs = new FakeProcess(3, "out line\n第二行", "error line");
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(logs), clock).run(c);
        eq("guard separate logs merged with labels", r.logTail, "[stdout] out line\n第二行\n[stderr] error line");
        FakeProcess onlyErr = new FakeProcess(0, "", "err only");
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(onlyErr), clock).run(c);
        eq("guard stderr only", r.logTail, "[stderr] err only");
        String longOut = repeat('a', 6000) + "OUT_END";
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(new FakeProcess(0, longOut, "")), clock).run(c);
        eq("guard rolling output retains newest tail", r.logTail, longOut.substring(longOut.length() - 2000));
        String longErr = repeat('b', 6000) + "ERR_END";
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(new FakeProcess(0, "", longErr)), clock).run(c);
        eq("guard rolling stderr retains newest tail", r.logTail, longErr.substring(longErr.length() - 2000));
        String unicode = repeat('汉', 2500) + "终";
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(new FakeProcess(0, unicode, "")), clock).run(c);
        eq("guard multibyte tail not corrupted", r.logTail, unicode.substring(unicode.length() - 2000));
        String bothA = repeat('a', 2500), bothB = repeat('b', 2500);
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(new FakeProcess(0, bothA, bothB)), clock).run(c);
        eq("guard combined tail prefers newest stderr", r.logTail, bothB.substring(bothB.length() - 2000));
        // Hard timeout: destroy first, short grace, force only if not stopped. No exit code is fabricated.
        FakeProcess timeout = new FakeProcess(0, "during", "warn");
        timeout.timeoutMode = true;
        clock.now = 100L;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(timeout), clock).run(c);
        eq("guard timeout shape", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.timedOut + "/" + r.deliveredKnown + "/" + r.ok(), "TIMEOUT/-1/true/true/false/false");
        eq("guard timeout destroy/grace/force counts", timeout.destroyCalls + "/" + timeout.waitCalls + "/" + timeout.forceCalls, "1/2/0");
        eq("guard timeout waits use hardTimeout then grace", timeout.firstTimeout + "/" + timeout.lastTimeout + "/" + timeout.lastUnit, "10400/500/MILLISECONDS");
        eq("guard timeout reason", r.reason, "超过外部硬超时 10400ms，已发起终止并已执行 destroyForcibly 兜底");
        eq("guard timeout warnings", textList(r.warnings), Arrays.asList("notify 无 ACK：退出码与日志仅说明调用窗口，deliveredKnown 恒为 false，需对端回读确认", "外部硬超时已发起终止（destroy，必要时 destroyForcibly）；仍可能未退出或残留 vsomeip 资源，需检查 ps 并按冷却策略处理"));
        eq("guard timeout retains logs", r.logTail, "[stdout] during\n[stderr] warn");
        FakeProcess stubborn = new FakeProcess(0);
        stubborn.timeoutMode = true;
        stubborn.ignoreDestroy = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(stubborn), clock).run(c);
        eq("guard stubborn process force fallback", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.timedOut + "/" + stubborn.destroyCalls + "/" + stubborn.forceCalls + "/" + stubborn.released, "TIMEOUT/-1/true/true/1/1/true");
        eq("guard stubborn timeout clean result", r.warnings.size() + "/" + r.reason, "2/超过外部硬超时 10400ms，已发起终止并已执行 destroyForcibly 兜底");
        // Cleanup exceptions are retained as warnings and do not skip the remaining cleanup attempts.
        FakeProcess badDestroy = new FakeProcess(0);
        badDestroy.timeoutMode = true; badDestroy.throwDestroy = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(badDestroy), clock).run(c);
        eq("guard destroy failure still force kills, reports problem", r.status + "/" + r.timedOut + "/" + r.attempted + "/" + r.exitCode + "/" + badDestroy.destroyCalls + "/" + badDestroy.forceCalls, "TIMEOUT/true/true/-1/1/1");
        check("guard destroy failure reason names exception", r.reason.startsWith("超过外部硬超时 10400ms，清理进程异常: destroy: java.lang.IllegalStateException: fake destroy exploded"));
        eq("guard destroy failure warning count", r.warnings.size(), 3);
        check("guard destroy failure warning describes uncertainty", r.warnings.get(2).contains("可能残留"));
        FakeProcess bothBad = new FakeProcess(0);
        bothBad.timeoutMode = true; bothBad.throwDestroy = true; bothBad.throwForce = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(bothBad), clock).run(c);
        check("guard both kill failures contained in result", r.status.equals("TIMEOUT") && r.timedOut && r.attempted && r.warnings.size() == 3 && r.reason.contains("destroy:") && r.reason.contains("destroyForcibly:"));
        FakeProcess graceBad = new FakeProcess(0);
        graceBad.timeoutMode = true; graceBad.throwGraceRuntime = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(graceBad), clock).run(c);
        eq("guard grace runtime still force kills and reports problem", r.status + "/" + r.warnings.size() + "/" + graceBad.destroyCalls + "/" + graceBad.forceCalls, "TIMEOUT/3/1/1");
        check("guard grace runtime problem retained", r.reason.contains("waitFor: java.lang.IllegalStateException: fake grace waitFor runtime"));
        FakeProcess graceInt = new FakeProcess(0);
        graceInt.timeoutMode = true; graceInt.graceInterrupted = true;
        try {
            r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(graceInt), clock).run(c);
            eq("guard grace interrupt preserves interrupt and force kills", r.status + "/" + Thread.currentThread().isInterrupted() + "/" + graceInt.destroyCalls + "/" + graceInt.forceCalls + "/" + r.warnings.size(), "TIMEOUT/true/1/1/2");
        } finally { Thread.interrupted(); }
        // Interrupted wait: attempt both kills immediately and restore interrupt status; still a Result, not a throw.
        FakeProcess interrupted = new FakeProcess(0, "partial", "err");
        interrupted.throwInterrupted = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(interrupted), clock).run(c);
        eq("guard interrupted wait shape", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.timedOut + "/" + r.warnings.size(), "INTERRUPTED/-1/true/false/1");
        eq("guard interrupted wait kills both ways", interrupted.destroyCalls + "/" + interrupted.forceCalls, "1/1");
        eq("guard interrupted reason", r.reason, "等待 helper 被中断，已尝试终止进程");
        eq("guard interrupted flag restored", Thread.interrupted(), true);
        FakeProcess interruptedBad = new FakeProcess(0);
        interruptedBad.throwInterrupted = true; interruptedBad.throwDestroy = true; interruptedBad.throwForce = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(interruptedBad), clock).run(c);
        eq("guard interrupted cleanup exceptions retained", r.status + "/" + r.attempted + "/" + r.exitCode + "/" + r.warnings.size() + "/destroy=" + interruptedBad.destroyCalls + "/force=" + interruptedBad.forceCalls, "INTERRUPTED/true/-1/2/destroy=1/force=1");
        check("guard interrupted cleanup reason names both", r.reason.startsWith("等待 helper 被中断，已尝试终止进程（清理异常: destroy:") && r.reason.contains("destroyForcibly:"));
        check("guard interrupted cleanup warning", r.warnings.get(1).contains("中断清理进程异常"));
        eq("guard interrupted flag restored with cleanup errors", Thread.interrupted(), true);
        // exitValue unavailable: best-effort force kill and UNKNOWN; never claim success or OK.
        FakeProcess noExit = new FakeProcess(0, "partial out", "");
        noExit.throwExitValue = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(noExit), clock).run(c);
        eq("guard exit read failure shape", r.status + "/" + r.exitCode + "/" + r.attempted + "/" + r.timedOut + "/" + r.ok() + "/" + r.warnings.size(), "UNKNOWN/-1/true/false/false/1");
        eq("guard exit read failure force attempt/log", noExit.forceCalls + "|" + r.logTail, "1|[stdout] partial out");
        check("guard exit read failure reason", r.reason.startsWith("无法读取退出码: java.lang.IllegalStateException: fake exitValue exploded"));
        FakeProcess noExitBad = new FakeProcess(0);
        noExitBad.throwExitValue = true; noExitBad.throwForce = true;
        r = new EnhancedHelperGuard.Guard(route, 0L, new FakeStarter(noExitBad), clock).run(c);
        check("guard exit read and force failure both reported", r.status.equals("UNKNOWN") && r.reason.contains("强杀异常: java.lang.IllegalStateException: fake force exploded") && r.warnings.size() == 2 && noExitBad.forceCalls == 1);
        // A runtime exception from waitFor currently escapes (not caught as InterruptedException). Lock must still release.
        FakeProcess waitRuntime = new FakeProcess(0); waitRuntime.throwRuntime = true;
        FakeStarter fs = new FakeStarter(waitRuntime);
        EnhancedHelperGuard.Guard escaped = new EnhancedHelperGuard.Guard(route, 0L, fs, clock);
        boolean threw = false;
        try { escaped.run(c); } catch (IllegalStateException e) { threw = true; }
        eq("guard wait runtime propagates (documented JVM boundary)", threw, true);
        // Same guard must not stay locked after a runtime exception escapes its contract.
        fs.proc = new FakeProcess(0);
        eq("guard releases semaphore after wait runtime", escaped.run(c).status, "OK");
        // Throttle uses the injected clock, measured from start requests, and never sleeps.
        ClockX tc = new ClockX(1000L);
        FakeStarter ts = new FakeStarter(new FakeProcess(0));
        EnhancedHelperGuard.Guard throttled = new EnhancedHelperGuard.Guard(route, 500L, ts, tc);
        eq("guard throttle first call allowed", throttled.run(c).status, "OK");
        tc.now = 1499L;
        r = throttled.run(c);
        eq("guard throttle boundary blocks at 499ms", r.status + "/" + r.attempted + "/" + r.exitCode + "/" + r.reason, "THROTTLED/false/-1/距上次启动仅 499ms，小于最小间隔 500ms");
        eq("guard throttle no second start", ts.calls.get(), 1);
        tc.now = 1500L;
        eq("guard throttle allows exactly at interval", throttled.run(c).status + "/" + ts.calls.get(), "OK/2");
        // Async entry delegates through the same fail-closed route gate; callback exceptions do not escape Future.
        ManualExecutor mx = new ManualExecutor();
        AtomicReference<EnhancedHelperGuard.Result> cb = new AtomicReference<EnhancedHelperGuard.Result>();
        final EnhancedHelperGuard.Guard asyncGuard = new EnhancedHelperGuard.Guard(new RouteX(0, false), 0L, st, clock);
        java.util.concurrent.Future<EnhancedHelperGuard.Result> fut = asyncGuard.runAsync(c, mx, new EnhancedHelperGuard.Callback() {
            @Override public void onResult(EnhancedHelperGuard.Result value) { cb.set(value); throw new IllegalStateException("callback failure contained"); }
        });
        eq("guard async queued not inline", mx.executeCalls + "/" + cb.get(), "1/null");
        mx.runNext();
        eq("guard async route blocked", fut.get().status + "/" + cb.get().status, "ROUTE_NOT_READY/ROUTE_NOT_READY");
        check("guard async callback failure contained", fut.isDone() && !fut.isCancelled());
    }

    private static boolean throwsIae(Checked c) {
        try { c.run(); return false; }
        catch (IllegalArgumentException e) { return true; }
        catch (Throwable t) { return false; }
    }

    private static boolean throwsUoe(Checked c) {
        try { c.run(); return false; }
        catch (UnsupportedOperationException e) { return true; }
        catch (Throwable t) { return false; }
    }

    private static void apiTests() throws Exception {
        ClockX clock = new ClockX(1000L);
        ManualExecutor ex = new ManualExecutor();
        FakeProcess fakeProcess = new FakeProcess(0);
        fakeProcess.clock = clock;
        fakeProcess.clockAfterWait = 1007L;
        FakeStarter st = new FakeStarter(fakeProcess);
        RouteX route = new RouteX(1, false);
        EnhancedHelperGuard.Guard g = new EnhancedHelperGuard.Guard(route, 0L, st, clock);
        Native2JobManager m = compatManager(guardBackend(g), clock, ex, 64, 600000L);
        Native2Api api = new Native2Api(m, Native2PolicyTestSupport.gate());
        try {
            expectIae("api rejects null manager", () -> new Native2Api(null, Native2PolicyTestSupport.gate()));
            expectIae("api rejects null policy gate", () -> new Native2Api(m, null));
            for (String bad : new String[] { null, "", "/api/someip/", "/api/someip/x?native=2", "/api/someipX?native=2", "/api/someip%3Fnative=2", "/api/other" }) {
                for (String method : new String[] { null, "GET", "PUT", "POST", "garbage" }) {
                    Native2Api.Response rr = api.handle(method, bad);
                    eq("api unknown path 404 " + method + " " + bad, rr.httpCode, 404);
                    eq("api 404 JSON syntax " + bad, jsonCheck(rr.body), null);
                    Map<String, Object> o = MiniJson.parseObject(rr.body);
                    check("api 404 shape " + bad, Boolean.FALSE.equals(o.get("success")) && Long.valueOf(404).equals(o.get("code")) && "path".equals(o.get("field")) && "NOT_FOUND".equals(o.get("status")) && o.get("error") instanceof String);
                }
            }
            for (String method : new String[] { null, "", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD" }) {
                for (String target : new String[] { "/api/someip?native=2&service=bad", "/api/someip?native=1" }) {
                    Native2Api.Response rr = api.handle(method, target);
                    eq("api unsupported submit method 405 " + method + " " + target, rr.httpCode, 405);
                    Map<String, Object> o = MiniJson.parseObject(rr.body);
                    check("api 405 submit shape " + method, Boolean.FALSE.equals(o.get("success")) && Long.valueOf(405).equals(o.get("code")) && "method".equals(o.get("field")) && "METHOD_NOT_ALLOWED".equals(o.get("status")) && o.get("error") instanceof String && o.size() == 5);
                }
            }
            for (String method : new String[] { null, "", "PUT", "DELETE", "PATCH", "OPTIONS", "POST", "HEAD" }) {
                for (String target : new String[] { "/api/someip?native=2&action=job", "/api/someip?action=job&native=bad&unknown=1", "/api/someip?native=2&action=job&service=bad" }) {
                    Native2Api.Response rr = api.handle(method, target);
                    eq("api job unsupported method 405 " + method + " " + target, rr.httpCode, 405);
                    Map<String, Object> o = MiniJson.parseObject(rr.body);
                    check("api 405 job shape " + method, Boolean.FALSE.equals(o.get("success")) && Long.valueOf(405).equals(o.get("code")) && "method".equals(o.get("field")) && "METHOD_NOT_ALLOWED".equals(o.get("status")) && o.get("error") instanceof String && o.size() == 5);
                }
            }
            for (String method : new String[] { "GET", "POST", "get", "post", "Get", "PoSt" }) {
                Native2Api.Response rr = api.handle(method, "/api/someip?native=1&unknown=1");
                eq("api wrong native business 200 " + method, rr.httpCode, 200);
                Map<String, Object> o = MiniJson.parseObject(rr.body);
                check("api error exact fields " + method, o.size() == 5 && Boolean.FALSE.equals(o.get("success")) && Long.valueOf(1720).equals(o.get("code")) && "native".equals(o.get("field")) && "BAD_ARGS".equals(o.get("status")) && o.get("error") instanceof String);
            }
            eq("api rejects unknown method even if GET-like", api.handle("GET ", "/api/someip?native=2").httpCode, 405);
            Native2Api.Response badQueryNative = api.handle("GET", "/api/someip?native=1&action=job");
            eq("api job invalid native HTTP200/1720", badQueryNative.httpCode + "/" + MiniJson.parseObject(badQueryNative.body).get("field"), "200/native");
            Native2Api.Response uppercaseAction = api.handle("GET", "/api/someip?native=2&action=JOB&service=bad");
            eq("api action matching is case-sensitive", uppercaseAction.httpCode + "/" + MiniJson.parseObject(uppercaseAction.body).get("code") + "/" + MiniJson.parseObject(uppercaseAction.body).get("field"), "200/1720/action");
            for (String suffix : new String[] { "", "&job-key=guess", "&%6Aob-key=guess" }) {
                Native2Api.Response rr = api.handle("GET", "/api/someip?native=2&action=job&job=no-such-job" + suffix);
                eq("api unknown id/key pair HTTP200 " + suffix, rr.httpCode, 200);
                Map<String, Object> o = MiniJson.parseObject(rr.body);
                check("api unknown id/key pair unified 1740 " + suffix, Long.valueOf(1740).equals(o.get("code")) && "job".equals(o.get("field")) && "JOB_NOT_FOUND".equals(o.get("status")) && !rr.body.contains("no-such-job") && !rr.body.contains("guess") && Boolean.FALSE.equals(o.get("success")));
                eq("api unknown id/key error exact message " + suffix, o.get("error"), "job 不存在、已过期或凭据不匹配");
            }
            for (String qs : new String[] { "", "&job=", "&job=123&job-key=", "&job=123&job-key=x", "&job=123&job-key=%ZZ", "&job=123&job-key", "&job=%0A&job-key=%00", "&job=123&client=x&client=y&t=1&t=2", "&job&t&client" }) {
                // Structure is valid, but no such job exists: the lookup boundary hides existence, values and credentials.
                Native2Api.Response rr = api.handle("GET", "/api/someip?native=2&action=job" + qs);
                eq("api structurally valid unknown job HTTP200 " + qs, rr.httpCode, 200);
                Map<String, Object> o = MiniJson.parseObject(rr.body);
                check("api structurally valid job uniform 1740 " + qs, Long.valueOf(1740).equals(o.get("code")) && "job".equals(o.get("field")) && "JOB_NOT_FOUND".equals(o.get("status")) && Boolean.FALSE.equals(o.get("success")) && !rr.body.contains("123") && !rr.body.contains("%ZZ"));
                eq("api structurally valid unknown job message " + qs, o.get("error"), "job 不存在、已过期或凭据不匹配");
            }
            for (String qs : new String[] { "job_key=guess", "jobKey=guess", "key=guess" }) {
                String key = qs.substring(0, qs.indexOf('='));
                Native2Api.Response rr = api.handle("GET", "/api/someip?native=2&action=job&job=123&" + qs);
                Map<String, Object> o = MiniJson.parseObject(rr.body);
                eq("api unknown query key 200/1720/" + key, rr.httpCode + "/" + o.get("code") + "/" + o.get("field") + "/" + o.get("status"), "200/1720/" + key + "/BAD_ARGS");
                eq("api unknown query key names exact parameter", o.get("error"), "job 查询不支持参数: " + key);
            }
            String[][] invalidJobQueries = {
                { "&job=123&extra=1", "extra" }, { "&job=123&app=c11test_x", "app" }, { "&job=123&value=1", "value" },
                { "&native=1", "native" }, { "&native=3", "native" }, { "&action=JOB", "action" },
                { "&native=2", "native" }, { "&action=job", "action" }, { "&job=123&job=a", "job" },
                { "&job=123&job-key=a&job-key=b", "job-key" }, { "&job=123&unknown=1", "unknown" }
            };
            for (String[] c : invalidJobQueries) {
                String qs = c[0], field = c[1];
                Native2Api.Response rr = api.handle("GET", "/api/someip?native=2&action=job" + qs);
                Map<String, Object> o = MiniJson.parseObject(rr.body);
                eq("api malformed job query 200/1720/" + field + " " + qs, rr.httpCode + "/" + o.get("code") + "/" + o.get("field") + "/" + o.get("status"), "200/1720/" + field + "/BAD_ARGS");
                check("api malformed query retains exact 5-field error " + qs, o.size() == 5 && Boolean.FALSE.equals(o.get("success")) && o.get("error") instanceof String);
            }
            Native2Api.Response ok = api.handle("GET", "/api/someip?native=2&action=submit&service=32785&instance=32786&group=32768&event=1004&value=1&t=1&t=2&client=");
            eq("api submit accepted HTTP200", ok.httpCode, 200);
            eq("api accepted JSON syntax", jsonCheck(ok.body), null);
            Map<String, Object> accepted = MiniJson.parseObject(ok.body);
            check("api accepted payload", Boolean.TRUE.equals(accepted.get("success")) && Boolean.TRUE.equals(accepted.get("accepted")) && "pending".equals(accepted.get("status")) && Long.valueOf(10400).equals(accepted.get("hardTimeoutMs")));
            String jobId = (String) accepted.get("jobId");
            String jobKey = (String) accepted.get("jobKey");
            check("api jobId/jobKey URL-safe unpadded 16/32 bytes", jobId.matches("[A-Za-z0-9_-]{22}") && jobKey.matches("[A-Za-z0-9_-]{43}"));
            eq("api one dispatch to executor on accept", ex.executeCalls, 1);
            Native2Api.Response busy = api.handle("POST", httpPath(query(null)));
            eq("api second job while active -> BUSY/1723 HTTP200", busy.httpCode + "/" + MiniJson.parseObject(busy.body).get("code") + "/" + MiniJson.parseObject(busy.body).get("status"), "200/1723/BUSY");
            eq("api busy did not dispatch", ex.executeCalls, 1);
            Native2Api.Response poll = api.handle("GET", "/api/someip?native=2&action=job&job=" + jobId + "&job-key=" + jobKey + "&t=1&client=a&t=2");
            eq("api poll HTTP200", poll.httpCode, 200);
            eq("api snapshot JSON syntax", jsonCheck(poll.body), null);
            Map<String, Object> pr = MiniJson.parseObject(poll.body);
            check("api pending snapshot state", Boolean.TRUE.equals(pr.get("success")) && Boolean.TRUE.equals(pr.get("found")) && "pending".equals(pr.get("state")) && Boolean.FALSE.equals(pr.get("terminal")) && Boolean.FALSE.equals(pr.get("ok")) && pr.containsKey("status") && pr.get("status") == null && pr.containsKey("reason") && pr.get("reason") == null);
            eq("api pending exitCode -1", pr.get("exitCode"), -1L);
            eq("api pending started/finished/duration", pr.get("startedAtMs").toString() + "/" + pr.get("finishedAtMs").toString() + "/" + pr.get("durationMs").toString(), "0/0/0");
            eq("api pending attempts/delivery/timeout flags", pr.get("attempted").toString() + "/" + pr.get("deliveredKnown").toString() + "/" + pr.get("timedOut").toString(), "false/false/false");
            check("api poll never echoes jobKey", !poll.body.contains(jobKey) && !poll.body.toLowerCase().contains("jobkey"));
            eq("api pending warnings/logTail", pr.get("warnings"), Collections.emptyList());
            eq("api pending logTail empty", pr.get("logTail"), "");
            Map<String, Object> cfg = (Map<String, Object>) pr.get("config");
            eq("api snapshot config app", cfg.get("app"), "c11test_pub");
            eq("api snapshot groups", longList(cfg.get("groups")), Arrays.asList(32768L));
            eq("api snapshot events", cfg.get("events"), Arrays.asList("1004"));
            eq("api snapshot numeric config", cfg.get("service") + "/" + cfg.get("instance") + "/" + cfg.get("timeoutMs") + "/" + cfg.get("stopMs") + "/" + cfg.get("intervalMs") + "/" + cfg.get("count") + "/" + cfg.get("reliability"), "32785/32786/8000/300/100/1/udp");
            Native2Api.Response wrong = api.handle("GET", "/api/someip?native=2&action=job&job=" + jobId + "&job-key=wrong");
            eq("api wrong key unified JOB_NOT_FOUND", MiniJson.parseObject(wrong.body).get("code"), 1740L);
            Native2Api.Response missing = api.handle("GET", "/api/someip?native=2&action=job&job=" + jobId);
            eq("api missing key 1740", MiniJson.parseObject(missing.body).get("code"), 1740L);
            Native2Api.Response emptyKey = api.handle("GET", "/api/someip?native=2&action=job&job=" + jobId + "&job-key=");
            eq("api empty key 1740", MiniJson.parseObject(emptyKey.body).get("code"), 1740L);
            eq("api action=job with unsupported method wins over unknown/native", api.handle("POST", "/api/someip?action=job&native=bad&unknown=1").httpCode, 405);
            eq("api empty action selects submit", api.handle("GET", "/api/someip?action=&native=2&service=1&instance=0&group=1&event=1").httpCode, 200);
            ex.runNext();
            Native2Api.Response done = api.handle("GET", "/api/someip?action=job&native=2&job=" + jobId + "&job-key=" + jobKey);
            eq("api terminal JSON syntax", jsonCheck(done.body), null);
            Map<String, Object> d = MiniJson.parseObject(done.body);
            check("api terminal snapshot OK but not delivered", "terminal".equals(d.get("state")) && "OK".equals(d.get("status")) && Boolean.TRUE.equals(d.get("ok")) && Boolean.FALSE.equals(d.get("deliveredKnown")) && ((List<?>) d.get("warnings")).size() == 2 && !done.body.contains(jobKey));
            eq("api terminal durations", d.get("durationMs") + "/" + d.get("startedAtMs") + "/" + d.get("finishedAtMs"), "7/1000/1007");
            eq("api terminal attempt/exit/timeout", d.get("attempted") + "/" + d.get("exitCode") + "/" + d.get("timedOut"), "true/0/false");
            eq("api terminal reason", d.get("reason"), "helper 退出码 0");
            eq("api terminal warning contents", textList(d.get("warnings")), Arrays.asList("notify 无 ACK：退出码与日志仅说明调用窗口，deliveredKnown 恒为 false，需对端回读确认", "exit=0 仅表示 notify 在 registered=1 窗口发出，不代表对端收到或业务生效"));
            check("api terminal does not contain credential field or value", !d.containsKey("jobKey") && !d.containsKey("job-key") && !d.containsKey("key") && !done.body.contains(jobKey));
            eq("api terminal no process per poll", ex.executeCalls, 1);
            clock.now = 1007L + 599999L;
            eq("api job still readable before TTL", MiniJson.parseObject(api.handle("GET", "/api/someip?action=job&native=2&job=" + jobId + "&job-key=" + jobKey).body).get("state"), "terminal");
            clock.now = 1007L + 600000L;
            Native2Api.Response expired = api.handle("GET", "/api/someip?action=job&native=2&job=" + jobId + "&job-key=" + jobKey);
            eq("api expired valid creds unified 1740", MiniJson.parseObject(expired.body).get("code"), 1740L);
            check("api expired is not a success snapshot", !expired.body.contains("terminal") && !expired.body.contains("OK"));
            clock.fail = true;
            eq("api clock failure surfaces 1725", MiniJson.parseObject(api.handle("GET", "/api/someip?action=job&native=2&job=x&job-key=y").body).get("code"), 1725L);
        } finally { m.shutdown(); }
    }
}
