package com.c11.cartool.nativepublish.jobs;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** P2-1 纯 JVM 自测：JobEngine 生命周期、认证、取消/关闭、时钟故障、并发单槽、协作式中断。 */
public final class JobEngineSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private JobEngineSelfTest() { }

    private static void check(String name, boolean ok) {
        if (ok) passed++; else failed++;
        String line = (ok ? "PASS " : "FAIL ") + name;
        System.out.println(line);
        report.append(line).append('\n');
    }

    private static void eq(String name, Object actual, Object expected) {
        check(name + " (actual=" + actual + ", expected=" + expected + ")",
                actual == null ? expected == null : actual.equals(expected));
    }

    private static void section(String name, Checked c) {
        try {
            c.run();
        } catch (Throwable t) {
            failed++;
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            report.append("FAIL UNCAUGHT SECTION ").append(name).append(": ").append(t).append('\n').append(sw);
            System.out.println("FAIL UNCAUGHT SECTION " + name + ": " + t);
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

    private static void expectJobError(String name, Checked c, JobException.Kind kind) throws Exception {
        try {
            c.run();
            check(name + " should fail " + kind, false);
        } catch (JobException e) {
            eq(name + " kind", e.kind, kind);
        } catch (Throwable t) {
            check(name + " wrong exception " + t, false);
        }
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 1) throw new IllegalArgumentException("usage: JobEngineSelfTest <report-output-path>");
        report.append("JobEngineSelfTest pure JVM; fake backend/clock/executor, latches for cooperative cancel only\n");
        section("contracts", new Checked() { @Override public void run() throws Throwable { contractTests(); } });
        section("lifecycle", new Checked() { @Override public void run() throws Throwable { lifecycleTests(); } });
        section("authExpiry", new Checked() { @Override public void run() throws Throwable { authAndExpiryTests(); } });
        section("cancelShutdown", new Checked() { @Override public void run() throws Throwable { cancelAndShutdownTests(); } });
        section("clockIdentity", new Checked() { @Override public void run() throws Throwable { clockAndIdentityTests(); } });
        section("cooperativeCancel", new Checked() { @Override public void run() throws Throwable { cooperativeCancelTests(); } });
        section("concurrentSubmit", new Checked() { @Override public void run() throws Throwable { concurrentSubmitTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static final class FakeClock implements JobClock {
        long now = 1000L;
        boolean fail;
        @Override public long nowMs() {
            if (fail) throw new IllegalStateException("fake clock failure");
            return now;
        }
    }

    private static final class SeqIds implements JobIdentityGenerator {
        final Deque<String> ids = new ArrayDeque<String>();
        final Deque<String> keys = new ArrayDeque<String>();
        int serial;
        boolean throwNext;
        int calls;
        @Override public JobIdentity next() {
            calls++;
            if (throwNext) { throwNext = false; throw new IllegalStateException("fake identity failure"); }
            String id = ids.isEmpty() ? "job-" + (++serial) : ids.removeFirst();
            String key = keys.isEmpty() ? "key-" + id : keys.removeFirst();
            return new JobIdentity(id, key);
        }
    }

    private static final class FakeBackend implements HelperExecutionBackend {
        final ProviderCapabilities caps = new ProviderCapabilities("fake",
                EnumSet.of(Capability.SINGLE_PUBLISH), 28000L, false, false);
        final Deque<Object> responses = new LinkedList<Object>();
        Throwable throwNext;
        int calls;
        HelperExecutionPlan lastPlan;
        @Override public ProviderCapabilities capabilities() { return caps; }
        @Override public OperationResult execute(HelperExecutionPlan plan) {
            calls++;
            lastPlan = plan;
            if (throwNext != null) {
                Throwable t = throwNext;
                throwNext = null;
                if (t instanceof Error) throw (Error) t;
                if (t instanceof RuntimeException) throw (RuntimeException) t;
                throw new IllegalStateException("unexpected checked throwable");
            }
            Object response = responses.poll();
            return response == null ? null : (OperationResult) response;
        }
    }

    private static class ManualExecutor extends AbstractExecutorService {
        final Deque<Runnable> queue = new ArrayDeque<Runnable>();
        int executeCalls;
        int shutdownNowCalls;
        boolean shutdown;
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            shutdownNowCalls++;
            List<Runnable> left = new ArrayList<Runnable>(queue);
            queue.clear();
            return left;
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && queue.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
        @Override public void execute(Runnable command) {
            executeCalls++;
            if (shutdown) throw new java.util.concurrent.RejectedExecutionException("manual executor shut down");
            queue.addLast(command);
        }
        void runNext() {
            Runnable r = queue.pollFirst();
            if (r == null) throw new IllegalStateException("no queued task");
            r.run();
        }
    }

    private static final class RejectingExecutor extends ManualExecutor {
        @Override public void execute(Runnable command) {
            executeCalls++;
            throw new java.util.concurrent.RejectedExecutionException("fake rejection");
        }
    }

    private static HelperExecutionPlan plan(long hardTimeoutMs) {
        return new HelperExecutionPlan(Arrays.asList("/opt/c11test/helper", "--app", "c11test_pub"), hardTimeoutMs);
    }

    private static OperationResult completed() {
        return OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), EvidenceLevel.PROVIDER_REPORTED,
                null, Collections.singletonList("notify no ACK"), 12L, "done", "[stdout] ok");
    }

    private static OperationResult failed() {
        return OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(4), EvidenceLevel.PROVIDER_REPORTED,
                new OperationError("INIT_FAILED", ErrorCategory.EXECUTION_FAILED, "helper exit4", false),
                Collections.singletonList("warn"), 20L, "helper exit4", "[stderr] fail");
    }

    private static OperationResult timedOut() {
        return OperationResult.terminal(OperationState.TIMED_OUT, true, null, EvidenceLevel.PROVIDER_REPORTED,
                new OperationError("TIMEOUT", ErrorCategory.TIMED_OUT, "hard timeout", false),
                Collections.singletonList("may remain"), 2600L, "hard timeout", "partial");
    }

    private static OperationResult cancelled() {
        return OperationResult.terminal(OperationState.CANCELLED, true, null, EvidenceLevel.NONE,
                new OperationError("INTERRUPTED", ErrorCategory.INTERRUPTED, "cancelled cooperatively", false),
                Collections.singletonList("interrupted"), 7L, "cancelled cooperatively", "");
    }

    private static OperationResult unknown() {
        return OperationResult.terminal(OperationState.UNKNOWN, true, null, EvidenceLevel.NONE,
                new OperationError("UNKNOWN", ErrorCategory.UNKNOWN, "unknown outcome", false),
                Collections.singletonList("check ps"), 9L, "unknown outcome", "partial");
    }

    private static void contractTests() {
        expectIae("JobIdentity null id", new Checked() { @Override public void run() throws Throwable { new JobIdentity(null, "k"); } });
        expectIae("JobIdentity empty id", new Checked() { @Override public void run() throws Throwable { new JobIdentity("", "k"); } });
        expectIae("JobIdentity null key", new Checked() { @Override public void run() throws Throwable { new JobIdentity("i", null); } });
        expectIae("JobIdentity empty key", new Checked() { @Override public void run() throws Throwable { new JobIdentity("i", ""); } });
        JobIdentity id = new JobIdentity("job-1", "secret-key-1");
        eq("JobIdentity id", id.jobId, "job-1");
        eq("JobIdentity toString redacts key", id.toString().contains("secret-key-1"), false);
        JobAccepted acc = new JobAccepted("job-1", "secret-key-1", 2600L, 1000L);
        eq("JobAccepted toString redacts key", acc.toString().contains("secret-key-1"), false);
        check("JobAccepted toString names job", acc.toString().contains("job-1") && acc.toString().contains("2600"));

        SecureJobIdentityGenerator gen = new SecureJobIdentityGenerator();
        JobIdentity a = gen.next();
        JobIdentity b = gen.next();
        check("secure ids unpadded URL-safe 22/43 chars", a.jobId.matches("[A-Za-z0-9_-]{22}") && a.jobKey.matches("[A-Za-z0-9_-]{43}"));
        check("secure ids distinct", !a.jobId.equals(b.jobId) && !a.jobKey.equals(b.jobKey));

        final FakeBackend backend = new FakeBackend();
        final ManualExecutor ex = new ManualExecutor();
        final FakeClock clock = new FakeClock();
        final SeqIds ids = new SeqIds();
        expectIae("engine null backend", new Checked() { @Override public void run() throws Throwable { new JobEngine(null, ex, clock, ids); } });
        expectIae("engine null executor", new Checked() { @Override public void run() throws Throwable { new JobEngine(backend, null, clock, ids); } });
        expectIae("engine null clock", new Checked() { @Override public void run() throws Throwable { new JobEngine(backend, ex, null, ids); } });
        expectIae("engine null identities", new Checked() { @Override public void run() throws Throwable { new JobEngine(backend, ex, clock, null); } });
        expectIae("engine maxJobs zero", new Checked() { @Override public void run() throws Throwable { new JobEngine(backend, ex, clock, ids, 0, 1L); } });
        expectIae("engine ttl zero", new Checked() { @Override public void run() throws Throwable { new JobEngine(backend, ex, clock, ids, 1, 0L); } });
        try { new JobEngine(backend, ex, clock, ids).submit(null); check("engine null plan rejected", false); }
        catch (IllegalArgumentException e) { check("engine null plan rejected", true); }
        catch (Throwable t) { check("engine null plan wrong rejection", false); }

        expectIae("snapshot terminal requires result", new Checked() { @Override public void run() throws Throwable {
            new JobSnapshot("j", OperationState.COMPLETED, null, 1L, 1L, 1L, 1L, false);
        } });
        expectIae("snapshot nonterminal rejects result", new Checked() { @Override public void run() throws Throwable {
            new JobSnapshot("j", OperationState.PENDING, completed(), 1L, 0L, 0L, 2600L, false);
        } });
        expectIae("snapshot terminal result state mismatch", new Checked() { @Override public void run() throws Throwable {
            new JobSnapshot("j", OperationState.FAILED, completed(), 1L, 1L, 1L, 2600L, false);
        } });
    }

    private static void lifecycleTests() throws Exception {
        FakeBackend backend = new FakeBackend();
        ManualExecutor ex = new ManualExecutor();
        FakeClock clock = new FakeClock();
        SeqIds ids = new SeqIds();
        JobEngine engine = new JobEngine(backend, ex, clock, ids, 8, 1000L);
        HelperExecutionPlan plan = plan(2600L);
        clock.now = 1000L;
        JobAccepted accepted = engine.submit(plan);
        eq("accepted job id/key/timeout/submittedAt", accepted.jobId + "/" + accepted.jobKey + "/" + accepted.hardTimeoutMs + "/" + accepted.submittedAtMs,
                "job-1/key-job-1/2600/1000");
        eq("submit queues exactly one task", ex.executeCalls, 1);
        eq("submit never calls backend on caller", backend.calls, 0);
        JobSnapshot pending = engine.get(accepted.jobId, accepted.jobKey);
        eq("pending state/terminal/result/cancelRequested", pending.state + "/" + pending.terminal + "/" + pending.result + "/" + pending.cancelRequested,
                "PENDING/false/null/false");
        eq("pending timing fields", pending.createdAtMs + "/" + pending.startedAtMs + "/" + pending.finishedAtMs + "/" + pending.hardTimeoutMs,
                "1000/0/0/2600");
        check("pending snapshot/result no jobKey or argv", !(pending.toString().contains(accepted.jobKey) || pending.toString().contains("argv")));
        check("snapshot jobId is public identity only", pending.jobId.equals(accepted.jobId));

        expectJobError("busy while pending", new Checked() { @Override public void run() throws Throwable { engine.submit(plan); } }, JobException.Kind.BUSY);
        eq("busy does not enqueue/backend", ex.executeCalls + "/" + backend.calls, "1/0");

        backend.responses.add(completed());
        clock.now = 1005L;
        ex.runNext();
        eq("worker executes backend once with exact plan", backend.calls, 1);
        eq("backend sees same plan reference/value", backend.lastPlan, plan);
        JobSnapshot done = engine.get(accepted.jobId, accepted.jobKey);
        eq("completed state/terminal/result state", done.state + "/" + done.terminal + "/" + done.result.state, "COMPLETED/true/COMPLETED");
        eq("completed timing", done.startedAtMs + "/" + done.finishedAtMs + "/" + done.result.durationMs + "/" + done.result.summary + "/" + done.result.logTail,
                "1005/1005/12/done/[stdout] ok");
        eq("completed preserves backend result exactly", done.result, completed());
        eq("completed deliveredKnown false (provider evidence only)", done.deliveredKnown() + "/" + done.result.evidence, "false/PROVIDER_REPORTED");
        eq("completed cancelRequested false", done.cancelRequested, false);

        // Subsequent submit allowed after terminal; each terminal result state recorded as-is.
        OperationResult[] terminals = { failed(), timedOut(), cancelled(), unknown() };
        for (int i = 0; i < terminals.length; i++) {
            backend.responses.add(terminals[i]);
            clock.now = 1100L + i;
            JobAccepted next = engine.submit(plan);
            clock.now = 1200L + i;
            ex.runNext();
            JobSnapshot snap = engine.get(next.jobId, next.jobKey);
            eq("backend terminal propagated " + terminals[i].state, snap.state + "/" + snap.terminal + "/" + snap.result.state, terminals[i].state + "/true/" + terminals[i].state);
            eq("backend terminal result identity " + terminals[i].state, snap.result, terminals[i]);
        }

        // Backend null / nonterminal / runtime exception / Error -> terminal UNKNOWN, BACKEND_*; active freed; no retry.
        OperationResult nonTerminal = OperationResult.running(false);
        Object[] badResponses = { null, nonTerminal };
        String[] badCodes = { "BACKEND_PROTOCOL", "BACKEND_PROTOCOL" };
        for (int i = 0; i < badResponses.length; i++) {
            if (badResponses[i] == null) backend.responses.add(null);
            else backend.responses.add(badResponses[i]);
            JobAccepted a = engine.submit(plan);
            int before = backend.calls;
            ex.runNext();
            JobSnapshot s = engine.get(a.jobId, a.jobKey);
            eq("backend bad result " + i + " -> UNKNOWN " + badCodes[i], s.state + "/" + s.result.state + "/" + s.result.error.code + "/" + s.result.error.category + "/" + s.result.attempted + "/" + s.result.evidence + "/" + s.result.exitCode,
                    "UNKNOWN/UNKNOWN/" + badCodes[i] + "/INTERNAL/false/NONE/null");
            eq("backend bad result " + i + " no retry", backend.calls, before + 1);
            eq("backend bad result " + i + " delivered false", s.deliveredKnown(), false);
        }
        Throwable[] badThrows = { new IllegalStateException("fake runtime"), new AssertionError("fake error") };
        for (Throwable tx : badThrows) {
            backend.throwNext = tx;
            JobAccepted a = engine.submit(plan);
            int before = backend.calls;
            ex.runNext();
            JobSnapshot s = engine.get(a.jobId, a.jobKey);
            eq("backend throw " + tx.getClass().getSimpleName() + " -> UNKNOWN BACKEND_EXCEPTION",
                    s.state + "/" + s.result.error.code + "/" + s.result.error.category + "/" + s.result.attempted + "/" + s.result.evidence,
                    "UNKNOWN/BACKEND_EXCEPTION/INTERNAL/false/NONE");
            check("backend throw " + tx.getClass().getSimpleName() + " summary mentions residual", s.result.summary.contains("请检查残留") && s.result.summary.contains(tx.getClass().getSimpleName()));
            check("backend throw " + tx.getClass().getSimpleName() + " no delivery", !s.deliveredKnown() && s.result.exitCode == null);
            eq("backend throw " + tx.getClass().getSimpleName() + " single attempt", backend.calls, before + 1);
        }
        backend.responses.add(completed());
        JobAccepted afterFailures = engine.submit(plan);
        ex.runNext();
        eq("active slot recovered after failures", engine.get(afterFailures.jobId, afterFailures.jobKey).state, OperationState.COMPLETED);

        // Executor rejection rolls back registration and active slot.
        RejectingExecutor rej = new RejectingExecutor();
        JobEngine rejectedEngine = new JobEngine(backend, rej, clock, new SeqIds(), 4, 1000L);
        final JobEngine rejRef = rejectedEngine;
        expectJobError("executor rejection -> INTERNAL", new Checked() { @Override public void run() throws Throwable { rejRef.submit(plan(2500L)); } }, JobException.Kind.INTERNAL);
        eq("rejection called executor once/no backend", rej.executeCalls, 1);
        // Rejected executor rejects again until normal executor used; create engine with normal manual after verifying first fails.
        expectJobError("rejection leaves no persisted active job", new Checked() { @Override public void run() throws Throwable { rejRef.submit(plan(2500L)); } }, JobException.Kind.INTERNAL);
        engine.shutdown();
    }

    private static void authAndExpiryTests() throws Exception {
        FakeBackend backend = new FakeBackend();
        ManualExecutor ex = new ManualExecutor();
        FakeClock clock = new FakeClock();
        SeqIds ids = new SeqIds();
        final JobEngine engine = new JobEngine(backend, ex, clock, ids, 2, 1000L);
        clock.now = 100L;
        final JobAccepted first = engine.submit(plan(2600L));
        backend.responses.add(completed());
        ex.runNext(); // finished at 100
        expectJobError("get missing key", new Checked() { @Override public void run() throws Throwable { engine.get(first.jobId, null); } }, JobException.Kind.NOT_FOUND);
        expectJobError("get null id", new Checked() { @Override public void run() throws Throwable { engine.get(null, first.jobKey); } }, JobException.Kind.NOT_FOUND);
        expectJobError("get wrong key", new Checked() { @Override public void run() throws Throwable { engine.get(first.jobId, first.jobKey + "x"); } }, JobException.Kind.NOT_FOUND);
        expectJobError("get nonexistent", new Checked() { @Override public void run() throws Throwable { engine.get("missing", "missing-key"); } }, JobException.Kind.NOT_FOUND);
        expectJobError("get key from other id", new Checked() { @Override public void run() throws Throwable { engine.get("other", first.jobKey); } }, JobException.Kind.NOT_FOUND);
        expectJobError("cancel wrong key", new Checked() { @Override public void run() throws Throwable { engine.cancel(first.jobId, "wrong"); } }, JobException.Kind.NOT_FOUND);

        clock.now = 200L;
        JobAccepted second = engine.submit(plan(2700L));
        backend.responses.add(failed());
        ex.runNext(); // finished at 200
        clock.now = 1500L; // first expired (>=100+1000), second still valid (>=200+1000 -> expired at 1200? 1500-200=1300 >=1000 so both expired!) use 1100 for second.
        clock.now = 1100L; // first age 1000 expired, second age 900 alive
        expectJobError("expired first -> NOT_FOUND", new Checked() { @Override public void run() throws Throwable { engine.get(first.jobId, first.jobKey); } }, JobException.Kind.NOT_FOUND);
        eq("second still readable before TTL", engine.get(second.jobId, second.jobKey).state, OperationState.FAILED);

        // capacity: two jobs total, first still terminal? first expired removed; second alive. Add third at 1150 -> stores second + third =2; add fourth after completing third -> capacity? evict oldest terminal (second finished200 vs third finished 1200) -> second evicted.
        clock.now = 1150L;
        JobAccepted third = engine.submit(plan(2600L)); // jobs: second terminal, third pending => size2
        backend.responses.add(completed());
        clock.now = 1200L;
        ex.runNext(); // third finished 1200 terminal
        clock.now = 1300L;
        // second expired at 1200 already -> submit purges it; still test oldest eviction by making second fresh: instead separate engine below.
        engine.shutdown();

        // Dedicated capacity/active-survival engine with ttl long enough.
        FakeBackend b2 = new FakeBackend();
        ManualExecutor e2 = new ManualExecutor();
        FakeClock c2 = new FakeClock();
        JobEngine bounded = new JobEngine(b2, e2, c2, new SeqIds(), 2, 100000L);
        c2.now = 10L;
        JobAccepted old = bounded.submit(plan(2600L));
        b2.responses.add(completed()); e2.runNext(); // old terminal at10
        c2.now = 20L;
        JobAccepted mid = bounded.submit(plan(2600L));
        b2.responses.add(completed()); e2.runNext(); // mid terminal at20
        c2.now = 30L;
        JobAccepted newest = bounded.submit(plan(2600L)); // capacity full -> evict oldest terminal old
        expectJobError("capacity evicts oldest terminal", new Checked() { @Override public void run() throws Throwable { bounded.get(old.jobId, old.jobKey); } }, JobException.Kind.NOT_FOUND);
        eq("capacity keeps newer terminal", bounded.get(mid.jobId, mid.jobKey).state, OperationState.COMPLETED);
        eq("new active accepted after eviction", bounded.get(newest.jobId, newest.jobKey).state, OperationState.PENDING);
        c2.now = 500000L; // active survives huge elapsed (nonterminal never purged/evicted)
        expectJobError("busy while active survives", new Checked() { @Override public void run() throws Throwable { bounded.submit(plan(2600L)); } }, JobException.Kind.BUSY);
        b2.responses.add(completed());
        e2.runNext();
        JobSnapshot newestSnap = bounded.get(newest.jobId, newest.jobKey);
        eq("active survives huge elapsed to terminal", newestSnap.state + "/" + newestSnap.result.summary, "COMPLETED/done");
        c2.now = 500000L + 100000L;
        expectJobError("terminal expires at exact TTL", new Checked() { @Override public void run() throws Throwable { bounded.get(newest.jobId, newest.jobKey); } }, JobException.Kind.NOT_FOUND);
        bounded.shutdown();
    }

    private static void cancelAndShutdownTests() throws Exception {
        final FakeBackend backend = new FakeBackend();
        final ManualExecutor ex = new ManualExecutor();
        final FakeClock clock = new FakeClock();
        final JobEngine engine = new JobEngine(backend, ex, clock, new SeqIds(), 4, 1000L);
        clock.now = 100L;
        final JobAccepted pending = engine.submit(plan(2600L));
        clock.now = 150L;
        JobSnapshot cancelled = engine.cancel(pending.jobId, pending.jobKey);
        eq("cancel pending state/terminal/cancelRequested", cancelled.state + "/" + cancelled.terminal + "/" + cancelled.cancelRequested, "CANCELLED/true/true");
        eq("cancel pending result shape", cancelled.result.state + "/" + cancelled.result.error.code + "/" + cancelled.result.error.category + "/" + cancelled.result.attempted + "/" + cancelled.result.exitCode + "/" + cancelled.result.evidence + "/" + cancelled.result.durationMs + "/" + cancelled.result.deliveredKnown(),
                "CANCELLED/CANCELLED/INTERRUPTED/false/null/NONE/0/false");
        eq("cancel pending final timing", cancelled.finishedAtMs + "/" + cancelled.startedAtMs + "/" + cancelled.createdAtMs, "150/0/100");
        ex.runNext(); // stale queued task must be harmless no-op
        eq("stale queued task never invokes backend", backend.calls, 0);
        JobSnapshot again = engine.cancel(pending.jobId, pending.jobKey);
        eq("cancel terminal idempotent snapshot", again.state + "/" + again.result.error.code + "/" + again.cancelRequested, "CANCELLED/CANCELLED/true");
        clock.now = 150L + 1000L;
        expectJobError("cancelled job TTL expiry", new Checked() { @Override public void run() throws Throwable { engine.get(pending.jobId, pending.jobKey); } }, JobException.Kind.NOT_FOUND);
        // after TTL advance, engine should accept new job (active slot was cleared)
        clock.now = 2000L;
        final JobAccepted second = engine.submit(plan(2600L));
        clock.now = 2050L;
        engine.shutdown();
        JobSnapshot shut = engine.get(second.jobId, second.jobKey);
        eq("shutdown cancels pending", shut.state + "/" + shut.cancelRequested + "/" + shut.result.error.code + "/" + shut.result.error.category + "/" + shut.result.attempted + "/" + shut.result.durationMs,
                "CANCELLED/false/SHUTDOWN/INTERRUPTED/false/0");
        eq("shutdown calls executor.shutdownNow", ex.shutdownNowCalls, 1);
        eq("engine isShutdown", engine.isShutdown(), true);
        final JobEngine engRef = engine;
        expectJobError("submit after shutdown -> CLOSED", new Checked() { @Override public void run() throws Throwable { engRef.submit(plan(2600L)); } }, JobException.Kind.CLOSED);
        engine.shutdown();
        eq("shutdown idempotent", ex.shutdownNowCalls, 1);
        eq("terminal readable after shutdown", engine.get(second.jobId, second.jobKey).state, OperationState.CANCELLED);
        eq("cancel terminal after shutdown idempotent", engine.cancel(second.jobId, second.jobKey).result.error.code, "SHUTDOWN");
        // Queue was cleared by shutdownNow before stale task could run; backend never invoked.
        eq("no backend call from cancelled pending jobs", backend.calls, 0);
    }

    private static void clockAndIdentityTests() throws Exception {
        final FakeBackend backend = new FakeBackend();
        final ManualExecutor ex = new ManualExecutor();
        final FakeClock clock = new FakeClock();
        final SeqIds ids = new SeqIds();
        final JobEngine engine = new JobEngine(backend, ex, clock, ids, 4, 1000L);
        clock.fail = true;
        expectJobError("submit clock failure -> CLOCK", new Checked() { @Override public void run() throws Throwable { engine.submit(plan(2600L)); } }, JobException.Kind.CLOCK);
        eq("clock failure does not enqueue/identity", ex.executeCalls + "/" + ids.calls, "0/0");
        clock.fail = false;
        clock.now = 100L;
        final JobAccepted j1 = engine.submit(plan(2600L));
        eq("normal submit after clock recovery", engine.get(j1.jobId, j1.jobKey).state, OperationState.PENDING);

        clock.fail = true;
        expectJobError("get clock failure -> CLOCK", new Checked() { @Override public void run() throws Throwable { engine.get(j1.jobId, j1.jobKey); } }, JobException.Kind.CLOCK);
        expectJobError("cancel clock failure -> CLOCK", new Checked() { @Override public void run() throws Throwable { engine.cancel(j1.jobId, j1.jobKey); } }, JobException.Kind.CLOCK);

        // Worker finalization must not leave active slot stuck when clock fails.
        backend.responses.add(completed());
        ex.runNext();
        clock.fail = false;
        JobSnapshot done = engine.get(j1.jobId, j1.jobKey);
        eq("worker finishes despite clock failure fallback", done.state + "/" + done.terminal, "COMPLETED/true");
        check("fallback finishedAt positive", done.finishedAtMs > 0L);
        clock.now = 200L;
        final JobAccepted j2 = engine.submit(plan(2600L));
        eq("slot released after clock-fallback finalization", engine.get(j2.jobId, j2.jobKey).state, OperationState.PENDING);
        engine.cancel(j2.jobId, j2.jobKey);

        // Identity collision: retry duplicate once, then accept unique; guaranteed duplicates/throw/null exhaust bounded attempts.
        final FakeBackend b2 = new FakeBackend();
        final ManualExecutor e2 = new ManualExecutor();
        final FakeClock c2 = new FakeClock();
        c2.now = 100L;
        SeqIds collide = new SeqIds();
        collide.ids.add("same"); collide.keys.add("k1");
        collide.ids.add("same"); collide.keys.add("k2");
        collide.ids.add("fresh"); collide.keys.add("k3");
        JobEngine retry = new JobEngine(b2, e2, c2, collide, 4, 1000L);
        final JobAccepted one = retry.submit(plan(2600L));
        eq("first identity accepted", one.jobId + "/" + one.jobKey, "same/k1");
        b2.responses.add(completed());
        e2.runNext(); // terminal; duplicate id still exists in map (TTL not elapsed)
        JobAccepted two = retry.submit(plan(2600L));
        eq("duplicate jobId retried until unique", two.jobId + "/" + two.jobKey, "fresh/k3");
        eq("duplicate retry identity calls", collide.calls, 3);
        retry.shutdown();

        final SeqIds alwaysDup = new SeqIds();
        alwaysDup.ids.add("dup"); alwaysDup.keys.add("k");
        final JobEngine dupEngine = new JobEngine(new FakeBackend(), new ManualExecutor(), new FakeClock(), alwaysDup, 4, 1000L);
        // First accepted, then cancel to free active; second sees duplicate every attempt.
        JobAccepted dup1 = dupEngine.submit(plan(2600L));
        dupEngine.cancel(dup1.jobId, dup1.jobKey);
        for (int i = 0; i < JobEngine.MAX_IDENTITY_ATTEMPTS; i++) alwaysDup.ids.add("dup");
        for (int i = 0; i < JobEngine.MAX_IDENTITY_ATTEMPTS; i++) alwaysDup.keys.add("k" + i);
        final JobEngine dupRef = dupEngine;
        int beforeCalls = alwaysDup.calls;
        expectJobError("duplicate identity exhaustion -> INTERNAL", new Checked() { @Override public void run() throws Throwable { dupRef.submit(plan(2600L)); } }, JobException.Kind.INTERNAL);
        eq("duplicate identity bounded attempts", alwaysDup.calls - beforeCalls, JobEngine.MAX_IDENTITY_ATTEMPTS);
        dupEngine.shutdown();

        SeqIds throwing = new SeqIds(); throwing.throwNext = true;
        final JobEngine throwEngine = new JobEngine(new FakeBackend(), new ManualExecutor(), new FakeClock(), throwing, 4, 1000L);
        expectJobError("identity generator exception -> INTERNAL", new Checked() { @Override public void run() throws Throwable { throwEngine.submit(plan(2600L)); } }, JobException.Kind.INTERNAL);
        throwEngine.shutdown();
        SeqIds empty = new SeqIds();
        for (int i = 0; i < JobEngine.MAX_IDENTITY_ATTEMPTS; i++) { empty.ids.add(""); empty.keys.add(""); }
        final JobEngine emptyEngine = new JobEngine(new FakeBackend(), new ManualExecutor(), new FakeClock(), empty, 4, 1000L);
        expectJobError("identity empty exhausted -> INTERNAL", new Checked() { @Override public void run() throws Throwable { emptyEngine.submit(plan(2600L)); } }, JobException.Kind.INTERNAL);
        emptyEngine.shutdown();
        engine.shutdown();
    }

    private static final class BlockingBackend implements HelperExecutionBackend {
        final ProviderCapabilities caps = new ProviderCapabilities("blocking", EnumSet.of(Capability.SINGLE_PUBLISH), 28000L, false, false);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch sawInterrupt = new CountDownLatch(1);
        final boolean honourInterrupt;
        BlockingBackend(boolean honourInterrupt) { this.honourInterrupt = honourInterrupt; }
        @Override public ProviderCapabilities capabilities() { return caps; }
        @Override public OperationResult execute(HelperExecutionPlan plan) {
            entered.countDown();
            try {
                if (honourInterrupt) {
                    release.await();
                } else {
                    while (true) {
                        try {
                            release.await();
                            break;
                        } catch (InterruptedException ie) {
                            sawInterrupt.countDown();
                            // ignore interrupt; continue waiting for release (simulates backend that does not stop promptly)
                        }
                    }
                }
            } catch (InterruptedException ie) {
                sawInterrupt.countDown();
                return OperationResult.terminal(OperationState.CANCELLED, true, null, EvidenceLevel.NONE,
                        new OperationError("INTERRUPTED", ErrorCategory.INTERRUPTED, "cancelled cooperatively", false),
                        Collections.singletonList("interrupted"), 5L, "cancelled cooperatively", "");
            }
            // clear interrupt flag before returning result if sticky; not necessary for test but avoid contaminating pool.
            Thread.interrupted();
            return completed();
        }
    }

    private static JobSnapshot awaitTerminal(JobEngine engine, String jobId, String key, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        JobSnapshot last = null;
        while (System.nanoTime() < deadline) {
            last = engine.get(jobId, key);
            if (last.terminal) return last;
            Thread.sleep(5L);
        }
        return last;
    }

    private static void cooperativeCancelTests() throws Exception {
        // Backend honours interrupt: cancel running is cooperative -> terminal CANCELLED with cancelRequested=true.
        ExecutorService pool1 = Executors.newSingleThreadExecutor();
        BlockingBackend b1 = new BlockingBackend(true);
        FakeClock clock1 = new FakeClock(); clock1.now = 100L;
        final JobEngine e1 = new JobEngine(b1, pool1, clock1, new SeqIds(), 4, 1000L);
        try {
            JobAccepted a = e1.submit(plan(5000L));
            check("cooperative backend entered", b1.entered.await(2, TimeUnit.SECONDS));
            JobSnapshot running = e1.get(a.jobId, a.jobKey);
            eq("running snapshot before cancel", running.state + "/" + running.terminal + "/" + running.cancelRequested, "RUNNING/false/false");
            JobSnapshot requested = e1.cancel(a.jobId, a.jobKey);
            eq("cancel running returns RUNNING cancelRequested true (no fabricated terminal)", requested.state + "/" + requested.terminal + "/" + requested.cancelRequested,
                    "RUNNING/false/true");
            check("running worker saw interrupt", b1.sawInterrupt.await(2, TimeUnit.SECONDS));
            JobSnapshot terminal = awaitTerminal(e1, a.jobId, a.jobKey, 3000L);
            eq("honouring backend yields CANCELLED", terminal.state + "/" + terminal.terminal + "/" + terminal.cancelRequested + "/" + terminal.result.error.code + "/" + terminal.deliveredKnown(),
                    "CANCELLED/true/true/INTERRUPTED/false");
            b1.release.countDown();
            JobAccepted next = e1.submit(plan(2600L));
            check("slot freed after cooperative cancel", next != null && next.jobId.length() > 0);
            e1.cancel(next.jobId, next.jobKey);
        } finally {
            b1.release.countDown();
            e1.shutdown();
            pool1.shutdownNow();
            pool1.awaitTermination(2, TimeUnit.SECONDS);
        }

        // Backend ignores interrupt and completes: engine must not fabricate CANCELLED; final COMPLETED with cancelRequested=true.
        ExecutorService pool2 = Executors.newSingleThreadExecutor();
        BlockingBackend b2 = new BlockingBackend(false);
        FakeClock clock2 = new FakeClock(); clock2.now = 100L;
        final JobEngine e2 = new JobEngine(b2, pool2, clock2, new SeqIds(), 4, 1000L);
        try {
            JobAccepted a = e2.submit(plan(5000L));
            check("non-honouring backend entered", b2.entered.await(2, TimeUnit.SECONDS));
            JobSnapshot req = e2.cancel(a.jobId, a.jobKey);
            eq("cancel non-honouring still cooperative RUNNING", req.state + "/" + req.cancelRequested + "/" + req.terminal, "RUNNING/true/false");
            check("non-honouring worker received interrupt hint", b2.sawInterrupt.await(2, TimeUnit.SECONDS));
            JobSnapshot still = e2.get(a.jobId, a.jobKey);
            eq("no fabricated terminal while backend blocked", still.state + "/" + still.terminal, "RUNNING/false");
            b2.release.countDown();
            JobSnapshot terminal = awaitTerminal(e2, a.jobId, a.jobKey, 3000L);
            eq("backend completed despite cancel request -> COMPLETED/cancelRequested true", terminal.state + "/" + terminal.terminal + "/" + terminal.cancelRequested + "/" + terminal.result.state,
                    "COMPLETED/true/true/COMPLETED");
            eq("completed still never claims delivery", terminal.deliveredKnown(), false);
        } finally {
            b2.release.countDown();
            e2.shutdown();
            pool2.shutdownNow();
            pool2.awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    private static void concurrentSubmitTests() throws Exception {
        final FakeBackend backend = new FakeBackend();
        ManualExecutor ex = new ManualExecutor();
        final JobEngine engine = new JobEngine(backend, ex, new FakeClock(), new JobIdentityGenerator() {
            private final AtomicInteger n = new AtomicInteger();
            @Override public synchronized JobIdentity next() {
                int i = n.incrementAndGet();
                return new JobIdentity("conc-" + i, "key-" + i);
            }
        }, 4, 60000L);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        final CountDownLatch ready = new CountDownLatch(2);
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicInteger acceptedCount = new AtomicInteger();
        final AtomicInteger busyCount = new AtomicInteger();
        final AtomicReference<Throwable> unexpected = new AtomicReference<Throwable>();
        final JobEngine engineRef = engine;
        final HelperExecutionPlan planRef = plan(2600L);
        List<Future<?>> futures = new ArrayList<Future<?>>();
        for (int i = 0; i < 2; i++) {
            futures.add(callers.submit(new Callable<Void>() {
                @Override public Void call() throws Exception {
                    ready.countDown();
                    go.await();
                    try {
                        engineRef.submit(planRef);
                        acceptedCount.incrementAndGet();
                    } catch (JobException je) {
                        if (je.kind == JobException.Kind.BUSY) busyCount.incrementAndGet();
                        else unexpected.compareAndSet(null, je);
                    } catch (Throwable t) {
                        unexpected.compareAndSet(null, t);
                    }
                    return null;
                }
            }));
        }
        check("two submitter threads ready", ready.await(2, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) f.get(3, TimeUnit.SECONDS);
        callers.shutdownNow();
        eq("concurrent submit exactly one accepted", acceptedCount.get(), 1);
        eq("concurrent submit other BUSY", busyCount.get(), 1);
        eq("concurrent submit no unexpected exception", unexpected.get(), null);
        eq("concurrent submit only one queued task", ex.queue.size(), 1);
        ex.runNext();
        eq("concurrent single active executes backend once", backend.calls, 1);
        engine.shutdown();
    }
}
