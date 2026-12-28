package com.c11.cartool.nativepublish.runtime;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.audit.AuditEvent;
import com.c11.cartool.nativepublish.audit.AuditRecord;
import com.c11.cartool.nativepublish.audit.AuditTrail;
import com.c11.cartool.nativepublish.audit.JsonLinesAuditSink;
import com.c11.cartool.nativepublish.evidence.EvidenceObservation;
import com.c11.cartool.nativepublish.evidence.EvidenceKind;
import com.c11.cartool.nativepublish.evidence.EvidenceObserver;
import com.c11.cartool.nativepublish.evidence.NoIndependentEvidenceObserver;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.nativepublish.jobs.JobAccepted;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.jobs.JobEngine;
import com.c11.cartool.nativepublish.jobs.JobException;
import com.c11.cartool.nativepublish.jobs.JobIdentity;
import com.c11.cartool.nativepublish.jobs.JobIdentityGenerator;
import com.c11.cartool.nativepublish.jobs.JobLifecycleListener;
import com.c11.cartool.nativepublish.jobs.JobSnapshot;
import com.c11.cartool.nativepublish.selection.ProviderHealth;
import com.c11.cartool.nativepublish.selection.ProviderRequirement;
import com.c11.cartool.nativepublish.selection.ProviderSelector;
import com.c11.cartool.someip.EnhancedHelperGuard;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 运行时治理纵向自测：持久脱敏审计、只读健康门禁、证据投影、JobEngine 生命周期接线（纯 JVM 假实现）。 */
public final class RuntimeGovernanceSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();
    private static final String PROVIDER = "c11d-helper";

    private interface Checked { void run() throws Throwable; }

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
        try { c.run(); } catch (Throwable t) {
            failed++;
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            report.append("FAIL UNCAUGHT ").append(name).append(": ").append(t).append('\n').append(sw);
            System.out.println("FAIL UNCAUGHT " + name + ": " + t);
        }
    }

    private static final class FakeClock implements JobClock {
        long now = 1_790_000_000_000L;
        @Override public long nowMs() { now += 7L; return now; }
    }

    private static final class SeqIds implements JobIdentityGenerator {
        int serial;
        @Override public JobIdentity next() {
            int n = ++serial;
            return new JobIdentity("job-" + n, "SECRET_JOB_KEY_" + n);
        }
    }

    private static final class ManualExecutor extends AbstractExecutorService {
        final Deque<Runnable> queue = new ArrayDeque<Runnable>();
        boolean shutdown;
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() { shutdown = true; List<Runnable> l = new ArrayList<Runnable>(queue); queue.clear(); return l; }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && queue.isEmpty(); }
        @Override public boolean awaitTermination(long t, TimeUnit u) { return isTerminated(); }
        @Override public void execute(Runnable command) { if (shutdown) throw new IllegalStateException("shutdown"); queue.addLast(command); }
        void runNext() { Runnable r = queue.pollFirst(); if (r == null) throw new IllegalStateException("no task"); r.run(); }
    }

    private static final class FakeBackend implements HelperExecutionBackend {
        final ProviderCapabilities caps = new ProviderCapabilities(PROVIDER,
                EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC),
                28000L, true, true);
        final Deque<OperationResult> responses = new LinkedList<OperationResult>();
        int calls;
        @Override public ProviderCapabilities capabilities() { return caps; }
        @Override public OperationResult execute(HelperExecutionPlan plan) { calls++; return responses.poll(); }
    }

    private static final class MutableRoute implements EnhancedHelperGuard.RouteState {
        int route = 1;
        boolean fail;
        @Override public int lpSomeipRouteState() {
            if (fail) throw new IllegalStateException("route fail");
            return route;
        }
    }

    private static final class MutableAvail implements ReadOnlyProviderHealthProbe.Availability {
        boolean available = true;
        boolean fail;
        int calls;
        @Override public boolean isAvailable() {
            calls++;
            if (fail) throw new IllegalStateException("avail fail");
            return available;
        }
    }

    private static ProviderRequirement requirement() {
        return new ProviderRequirement(EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT,
                Capability.PULSE, Capability.PERIODIC), 28000L, true);
    }

    private static HelperExecutionPlan plan() {
        return new HelperExecutionPlan(Arrays.asList("/opt/c11test/helper", "--app", "c11test_pub"), 4000L);
    }

    private static OperationResult completed(EvidenceLevel level) {
        return OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), level, null,
                Collections.singletonList("token=SHOULD_NEVER_BE_AUDITED notify no ACK"), 12L,
                "done jobKey=SHOULD_NEVER_BE_AUDITED", "raw helper log secret argv");
    }

    private static OperationResult failed(EvidenceLevel level) {
        return OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(4), level,
                new OperationError("INIT_FAILED", ErrorCategory.EXECUTION_FAILED, "helper exit4", false),
                Collections.singletonList("warn token=SHOULD_NOT_LEAK"), 20L, "failed", "raw helper log");
    }

    private static List<String> readLines(File f) throws Exception {
        return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 1) throw new IllegalArgumentException("usage: RuntimeGovernanceSelfTest <report-output-path>");
        report.append("RuntimeGovernanceSelfTest pure JVM; fake backend/probe/executor, temp files only\n");
        section("sink", new Checked() { @Override public void run() throws Throwable { sinkTests(); } });
        section("health", new Checked() { @Override public void run() throws Throwable { healthTests(); } });
        section("evidenceWiring", new Checked() { @Override public void run() throws Throwable { evidenceWiringTests(); } });
        section("engineLifecycle", new Checked() { @Override public void run() throws Throwable { engineLifecycleTests(); } });
        section("failures", new Checked() { @Override public void run() throws Throwable { healthFailureAndIsolationTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static void sinkTests() throws Exception {
        File dir = Files.createTempDirectory("c11-runtime-sink-").toFile();
        try {
            File f = new File(dir, "audit.jsonl");
            AuditRecord r = new AuditRecord(1234L, AuditEvent.JOB_FINISHED, "job-abc_1", PROVIDER, "JOB_OK",
                    OperationState.COMPLETED, EvidenceLevel.PROVIDER_REPORTED);
            String expected = "{\"v\":1,\"atMs\":1234,\"event\":\"JOB_FINISHED\",\"jobId\":\"job-abc_1\","
                    + "\"providerId\":\"c11d-helper\",\"code\":\"JOB_OK\",\"state\":\"COMPLETED\","
                    + "\"evidence\":\"PROVIDER_REPORTED\"}";
            eq("sink exact whitelist JSON", JsonLinesAuditSink.toJson(r), expected);
            JsonLinesAuditSink sink = new JsonLinesAuditSink(f);
            sink.record(r);
            List<String> lines = readLines(f);
            eq("sink persisted one line", lines.size(), 1);
            eq("sink roundtrip exact", lines.get(0), expected);
            String all = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            check("sink has no jobKey/token/argv/logTail/free message fields",
                    !all.contains("jobKey") && !all.contains("token") && !all.contains("argv")
                            && !all.contains("logTail") && !all.contains("message"));
            check("sink optional null fields serialize as JSON null",
                    JsonLinesAuditSink.toJson(new AuditRecord(0L, AuditEvent.PROVIDER_SELECTED, null, null, null, null, null))
                            .contains("\"jobId\":null,\"providerId\":null,\"code\":null,\"state\":null,\"evidence\":null"));

            // 轮转：上限恰好只容纳第一条，写第二条前滚动，旧文件保留上一份。
            File rf = new File(dir, "rotate.jsonl");
            // 单条约 190B，上限 256B：第一条写入，第二条到来前必须滚动旧文件。
            JsonLinesAuditSink rotating = new JsonLinesAuditSink(rf, 256L);
            AuditRecord second = new AuditRecord(1235L, AuditEvent.JOB_FINISHED, "job-abc_2", PROVIDER, "JOB_OK",
                    OperationState.COMPLETED, EvidenceLevel.PROVIDER_REPORTED);
            rotating.record(r);
            rotating.record(second);
            check("sink rotation archived first file", new File(rf.getPath() + ".1").exists() && rf.exists());
            List<String> old = readLines(new File(rf.getPath() + ".1"));
            List<String> cur = readLines(rf);
            check("sink rotation keeps one record per generation",
                    old.size() == 1 && cur.size() == 1 && old.get(0).contains("job-abc_1") && cur.get(0).contains("job-abc_2"));

            // 并发追加不交错、不丢记录。
            File cf = new File(dir, "concurrent.jsonl");
            final JsonLinesAuditSink concurrent = new JsonLinesAuditSink(cf);
            final List<Throwable> errors = Collections.synchronizedList(new ArrayList<Throwable>());
            List<Thread> threads = new ArrayList<Thread>();
            for (int t = 0; t < 6; t++) {
                final int tid = t;
                Thread th = new Thread(new Runnable() { @Override public void run() {
                    for (int i = 0; i < 20; i++) {
                        try {
                            concurrent.record(new AuditRecord(2000L + i, AuditEvent.JOB_FINISHED,
                                    "job-" + tid + "-" + i, PROVIDER, "JOB_OK",
                                    OperationState.COMPLETED, EvidenceLevel.PROVIDER_REPORTED));
                        } catch (Throwable e) { errors.add(e); }
                    }
                }}, "audit-test-" + tid);
                threads.add(th); th.start();
            }
            for (Thread th : threads) th.join();
            List<String> cl = readLines(cf);
            boolean allWellFormed = true;
            for (String line : cl) {
                if (!line.startsWith("{\"v\":1,") || !line.endsWith("}") || line.indexOf("{", 1) >= 0) allWellFormed = false;
            }
            check("sink concurrent append no errors", errors.isEmpty());
            eq("sink concurrent append count", cl.size(), 120);
            check("sink concurrent append no interleaved lines", allWellFormed);

            boolean badMax = false;
            try { new JsonLinesAuditSink(f, 10L); } catch (IllegalArgumentException e) { badMax = true; }
            check("sink rejects too-small cap", badMax);
            boolean nullRec = false;
            try { sink.record(null); } catch (IllegalArgumentException e) { nullRec = true; }
            check("sink rejects null record", nullRec);
        } finally { deleteTree(dir); }
    }

    private static void healthTests() {
        MutableRoute route = new MutableRoute();
        MutableAvail avail = new MutableAvail();
        ReadOnlyProviderHealthProbe probe = new ReadOnlyProviderHealthProbe(route, avail);
        ProviderHealth h = probe.check();
        check("health ready when route=1 and c11d ping true", h.status == ProviderHealth.Status.READY && h.reasonCode.isEmpty());
        eq("health successful check pings once", avail.calls, 1);
        route.route = 0; avail.calls = 0;
        h = probe.check();
        check("health route not ready => DEGRADED ROUTE_NOT_READY", h.status == ProviderHealth.Status.DEGRADED && "ROUTE_NOT_READY".equals(h.reasonCode));
        eq("health route not ready does not ping c11d", avail.calls, 0);
        route.route = 1; avail.available = false;
        h = probe.check();
        check("health c11d false => UNAVAILABLE C11D_UNAVAILABLE", h.status == ProviderHealth.Status.UNAVAILABLE && "C11D_UNAVAILABLE".equals(h.reasonCode));
        avail.available = true; avail.fail = true;
        h = probe.check();
        check("health ping exception => UNAVAILABLE C11D_PROBE_EXCEPTION", h.status == ProviderHealth.Status.UNAVAILABLE && "C11D_PROBE_EXCEPTION".equals(h.reasonCode));
        avail.fail = false; route.fail = true;
        h = probe.check();
        check("health route exception => DEGRADED ROUTE_PROBE_EXCEPTION", h.status == ProviderHealth.Status.DEGRADED && "ROUTE_PROBE_EXCEPTION".equals(h.reasonCode));
    }

    private static GovernedHelperBackend governed(FakeBackend backend, AuditTrail audit, EvidenceObserver observer,
                                                   MutableRoute route, MutableAvail avail) {
        ProviderSelector selector = new ProviderSelector(PROVIDER);
        selector.register(backend, new ReadOnlyProviderHealthProbe(route, avail));
        return new GovernedHelperBackend(backend, selector, requirement(), audit, observer, new FakeClock());
    }

    private static void evidenceWiringTests() throws Exception {
        File dir = Files.createTempDirectory("c11-runtime-ev-").toFile();
        try {
            JsonLinesAuditSink sink = new JsonLinesAuditSink(new File(dir, "audit.jsonl"));
            AuditTrail audit = new AuditTrail(sink, new FakeClock());
            MutableRoute route = new MutableRoute();
            MutableAvail avail = new MutableAvail();
            FakeBackend backend = new FakeBackend();
            backend.responses.add(completed(EvidenceLevel.EFFECT_VERIFIED));
            GovernedHelperBackend g = governed(backend, audit, NoIndependentEvidenceObserver.INSTANCE, route, avail);
            OperationResult p = g.execute(plan());
            eq("governed default downgrades backend EFFECT claim", p.evidence, EvidenceLevel.PROVIDER_REPORTED);
            check("governed default deliveredKnown=false", !p.deliveredKnown());
            check("governed preserves backend completion/exit/summary/logTail", p.state == OperationState.COMPLETED
                    && p.exitCode == 0 && p.summary.contains("jobKey=SHOULD_NEVER_BE_AUDITED") && p.logTail.contains("raw helper"));
            eq("governed provider selected audit emitted", readLines(sink.file()).get(0).contains("\"event\":\"PROVIDER_SELECTED\""), true);
            eq("governed calls backend once", backend.calls, 1);

            EvidenceObserver peer = new EvidenceObserver() {
                @Override public List<EvidenceObservation> observe(HelperExecutionPlan plan, OperationResult raw) {
                    return Collections.singletonList(new EvidenceObservation(EvidenceKind.PEER_CONFIRMATION, "peer:readback"));
                }
            };
            FakeBackend b2 = new FakeBackend(); b2.responses.add(completed(EvidenceLevel.EFFECT_VERIFIED));
            OperationResult up = governed(b2, audit, peer, route, avail).execute(plan());
            eq("explicit peer observation upgrades only to PEER_OBSERVED", up.evidence, EvidenceLevel.PEER_OBSERVED);
            check("explicit peer observation makes deliveredKnown true", up.deliveredKnown());

            EvidenceObserver throwing = new EvidenceObserver() {
                @Override public List<EvidenceObservation> observe(HelperExecutionPlan plan, OperationResult raw) {
                    throw new RuntimeException("observer unavailable SECRET");
                }
            };
            FakeBackend b3 = new FakeBackend(); b3.responses.add(completed(EvidenceLevel.EFFECT_VERIFIED));
            OperationResult tf = governed(b3, audit, throwing, route, avail).execute(plan());
            eq("observer exception => no evidence upgrade", tf.evidence, EvidenceLevel.PROVIDER_REPORTED);
            check("observer exception does not fake delivery or alter raw completion", !tf.deliveredKnown() && tf.state == OperationState.COMPLETED);

            EvidenceObserver nullItem = new EvidenceObserver() {
                @Override public List<EvidenceObservation> observe(HelperExecutionPlan plan, OperationResult raw) {
                    return Collections.singletonList(null);
                }
            };
            FakeBackend b4 = new FakeBackend(); b4.responses.add(completed(EvidenceLevel.EFFECT_VERIFIED));
            OperationResult ni = governed(b4, audit, nullItem, route, avail).execute(plan());
            eq("observer null item => no evidence upgrade", ni.evidence, EvidenceLevel.PROVIDER_REPORTED);

            FakeBackend b5 = new FakeBackend(); b5.responses.add(failed(EvidenceLevel.LIFECYCLE_OBSERVED));
            OperationResult ff = governed(b5, audit, peer, route, avail).execute(plan());
            check("failed raw overclaim capped and peer not accepted for non-COMPLETED",
                    ff.state == OperationState.FAILED && ff.evidence == EvidenceLevel.PROVIDER_REPORTED && !ff.deliveredKnown());

            FakeBackend b6 = new FakeBackend();
            OperationResult nullRaw = governed(b6, audit, peer, route, avail).execute(plan());
            check("null backend result passes through for JobEngine conservative UNKNOWN", nullRaw == null);
        } finally { deleteTree(dir); }
    }

    private static JobEngine engine(FakeBackend backend, AuditTrail audit, ManualExecutor ex, SeqIds ids,
                                    MutableRoute route, MutableAvail avail, JobLifecycleListener listener) {
        GovernedHelperBackend g = governed(backend, audit, NoIndependentEvidenceObserver.INSTANCE, route, avail);
        return new JobEngine(g, ex, new FakeClock(), ids, 8, 100000L, listener != null ? listener : new RuntimeJobAuditListener(audit));
    }

    private static JobSnapshot awaitTerminal(JobEngine engine, JobAccepted a) throws Exception {
        return engine.get(a.jobId, a.jobKey);
    }

    private static void engineLifecycleTests() throws Exception {
        File dir = Files.createTempDirectory("c11-runtime-life-").toFile();
        try {
            File auditFile = new File(dir, "audit.jsonl");
            AuditTrail audit = new AuditTrail(new JsonLinesAuditSink(auditFile), new FakeClock());
            MutableRoute route = new MutableRoute();
            MutableAvail avail = new MutableAvail();
            FakeBackend backend = new FakeBackend();
            backend.responses.add(completed(EvidenceLevel.EFFECT_VERIFIED));
            ManualExecutor ex = new ManualExecutor();
            SeqIds ids = new SeqIds();
            JobEngine engine = engine(backend, audit, ex, ids, route, avail, null);
            JobAccepted a = engine.submit(plan());
            check("engine uses injected secure id prefix from SeqIds", a.jobId.equals("job-1"));
            boolean busy = false;
            try { engine.submit(plan()); } catch (JobException e) { busy = e.kind == JobException.Kind.BUSY; }
            check("second submit busy rejection", busy);
            eq("busy rejection did not call backend", backend.calls, 0);
            List<String> beforeRun = readLines(auditFile);
            check("audit persisted accepted and rejected before execution",
                    beforeRun.size() == 2 && beforeRun.get(0).contains("\"event\":\"JOB_ACCEPTED\"")
                            && beforeRun.get(1).contains("\"event\":\"JOB_REJECTED\"") && beforeRun.get(1).contains("\"code\":\"JOB_REJECTED_BUSY\""));
            ex.runNext();
            JobSnapshot snap = awaitTerminal(engine, a);
            check("governed job completes", snap.state == OperationState.COMPLETED && snap.result != null);
            eq("engine snapshot carries projected evidence", snap.result.evidence, EvidenceLevel.PROVIDER_REPORTED);
            check("engine snapshot deliveredKnown remains false", !snap.result.deliveredKnown());
            List<String> after = readLines(auditFile);
            eq("audit has accepted, rejected, selected, finished", after.size(), 4);
            check("audit persisted PROVIDER_SELECTED", after.get(2).contains("\"event\":\"PROVIDER_SELECTED\"") && after.get(2).contains("\"providerId\":\"c11d-helper\""));
            check("audit persisted JOB_FINISHED projected evidence/OK code",
                    after.get(3).contains("\"event\":\"JOB_FINISHED\"") && after.get(3).contains("\"code\":\"JOB_OK\"")
                            && after.get(3).contains("\"state\":\"COMPLETED\"") && after.get(3).contains("\"evidence\":\"PROVIDER_REPORTED\""));
            String joined = new String(Files.readAllBytes(auditFile.toPath()), StandardCharsets.UTF_8);
            check("persistent audit excludes job key/token/argv/raw logs from completed job",
                    !joined.contains("SECRET_JOB_KEY") && !joined.contains("SHOULD_NEVER_BE_AUDITED")
                            && !joined.contains("SHOULD_NOT_LEAK") && !joined.contains("raw helper"));
            eq("completed job called backend once", backend.calls, 1);

            // PENDING 取消立即终态，也必须产生 JOB_FINISHED 审计。
            File cancelFile = new File(dir, "cancel.jsonl");
            AuditTrail cancelAudit = new AuditTrail(new JsonLinesAuditSink(cancelFile), new FakeClock());
            FakeBackend cb = new FakeBackend();
            ManualExecutor cex = new ManualExecutor();
            JobEngine ce = engine(cb, cancelAudit, cex, new SeqIds(), route, avail, null);
            JobAccepted ca = ce.submit(plan());
            JobSnapshot cs = ce.cancel(ca.jobId, ca.jobKey);
            check("pending cancel terminal CANCELLED", cs.terminal && cs.state == OperationState.CANCELLED && !cs.result.attempted);
            List<String> cl = readLines(cancelFile);
            check("cancel audit has accepted + finished CANCELLED/NONE",
                    cl.size() == 2 && cl.get(1).contains("\"event\":\"JOB_FINISHED\"") && cl.get(1).contains("\"state\":\"CANCELLED\"")
                            && cl.get(1).contains("\"evidence\":\"NONE\"") && cl.get(1).contains("\"code\":\"CANCELLED\""));
            cex.runNext(); // 已取消任务不得再执行后端
            eq("cancelled pending job never reaches backend", cb.calls, 0);
            eq("cancelled pending job emits no duplicate terminal audit", readLines(cancelFile).size(), 2);

            // 后端失败审计使用结构化错误码，不带原始日志/异常消息。
            File failFile = new File(dir, "failed.jsonl");
            AuditTrail failAudit = new AuditTrail(new JsonLinesAuditSink(failFile), new FakeClock());
            FakeBackend fb = new FakeBackend(); fb.responses.add(failed(EvidenceLevel.PROVIDER_REPORTED));
            ManualExecutor fex = new ManualExecutor();
            JobEngine fe = engine(fb, failAudit, fex, new SeqIds(), route, avail, null);
            JobAccepted fa = fe.submit(plan()); fex.runNext();
            JobSnapshot fs = awaitTerminal(fe, fa);
            check("failed job terminal FAILED not delivered", fs.state == OperationState.FAILED && !fs.deliveredKnown());
            List<String> fl = readLines(failFile);
            check("failed audit records INIT_FAILED/FAILED/PROVIDER_REPORTED without raw secrets",
                    fl.size() == 3 && fl.get(2).contains("\"code\":\"INIT_FAILED\"") && fl.get(2).contains("\"state\":\"FAILED\"")
                            && !new String(Files.readAllBytes(failFile.toPath()), StandardCharsets.UTF_8).contains("SHOULD_NOT_LEAK"));
        } finally { deleteTree(dir); }
    }

    private static void healthFailureAndIsolationTests() throws Exception {
        File dir = Files.createTempDirectory("c11-runtime-fail-").toFile();
        try {
            File auditFile = new File(dir, "audit.jsonl");
            AuditTrail audit = new AuditTrail(new JsonLinesAuditSink(auditFile), new FakeClock());
            MutableRoute route = new MutableRoute();
            MutableAvail avail = new MutableAvail();
            FakeBackend backend = new FakeBackend();
            ManualExecutor ex = new ManualExecutor();
            JobEngine engine = engine(backend, audit, ex, new SeqIds(), route, avail, null);
            avail.available = false;
            JobAccepted a = engine.submit(plan()); ex.runNext();
            JobSnapshot s = awaitTerminal(engine, a);
            check("c11d unavailable => FAILED not attempted, no exit code, NONE evidence",
                    s.state == OperationState.FAILED && !s.result.attempted && s.result.exitCode == null
                            && s.result.evidence == EvidenceLevel.NONE && s.result.error != null
                            && "EXEC_FAILED".equals(s.result.error.code));
            eq("health rejection never calls delegate", backend.calls, 0);
            List<String> lines = readLines(auditFile);
            eq("health rejection persisted accepted+selection-rejected+finished", lines.size(), 3);
            check("audit marks provider selection rejected and terminal un-attempted",
                    lines.get(1).contains("\"event\":\"PROVIDER_SELECTION_REJECTED\"")
                            && lines.get(1).contains("\"code\":\"EXEC_FAILED\"")
                            && lines.get(2).contains("\"event\":\"JOB_FINISHED\"")
                            && lines.get(2).contains("\"state\":\"FAILED\"")
                            && lines.get(2).contains("\"evidence\":\"NONE\""));
            check("no PROVIDER_SELECTED event on health rejection", !lines.toString().contains("\"event\":\"PROVIDER_SELECTED\""));
            check("health rejection result not deliveredKnown", !s.deliveredKnown());

            // route=0 时保留旧 ROUTE_NOT_READY 状态并停止在门禁，不触碰后端。
            route.route = 0; avail.available = true; avail.calls = 0;
            File routeFile = new File(dir, "route.jsonl");
            AuditTrail routeAudit = new AuditTrail(new JsonLinesAuditSink(routeFile), new FakeClock());
            FakeBackend rb = new FakeBackend();
            ManualExecutor rex = new ManualExecutor();
            JobEngine rend = engine(rb, routeAudit, rex, new SeqIds(), route, avail, null);
            JobAccepted ra = rend.submit(plan()); rex.runNext();
            JobSnapshot rs = awaitTerminal(rend, ra);
            check("route not ready => legacy ROUTE_NOT_READY un-attempted",
                    rs.state == OperationState.FAILED && !rs.result.attempted && rs.result.error != null
                            && "ROUTE_NOT_READY".equals(rs.result.error.code));
            eq("route not ready never pings or calls backend", avail.calls, 0);
            eq("route not ready backend calls zero", rb.calls, 0);

            // 监听器全部抛异常也不得改变作业结果/审计失败不递归。
            File isoFile = new File(dir, "iso.jsonl");
            AuditTrail isoAudit = new AuditTrail(new JsonLinesAuditSink(isoFile), new FakeClock());
            FakeBackend ib = new FakeBackend(); ib.responses.add(completed(EvidenceLevel.PROVIDER_REPORTED));
            ManualExecutor iex = new ManualExecutor();
            JobLifecycleListener boom = new JobLifecycleListener() {
                @Override public void onAccepted(String jobId, String providerId) { throw new RuntimeException("boom accepted"); }
                @Override public void onRejected(String providerId, String code) { throw new Error("boom rejected"); }
                @Override public void onFinished(String jobId, String providerId, OperationResult result) { throw new RuntimeException("boom finished"); }
            };
            JobEngine iso = engine(ib, isoAudit, iex, new SeqIds(), new MutableRoute(), new MutableAvail(), boom);
            JobAccepted ia = iso.submit(plan()); iex.runNext();
            JobSnapshot is = awaitTerminal(iso, ia);
            check("throwing lifecycle listener cannot alter completed job", is.state == OperationState.COMPLETED && is.result != null && is.result.ok());
            List<String> isoLines = readLines(isoFile);
            check("throwing lifecycle listener cannot suppress or fake governed provider-selected audit",
                    isoLines.size() == 1 && isoLines.get(0).contains("\"event\":\"PROVIDER_SELECTED\"")
                            && !isoLines.get(0).contains("\"event\":\"JOB_ACCEPTED\"")
                            && !isoLines.get(0).contains("\"event\":\"JOB_FINISHED\""));

            // 被拒绝提交（BUSY）监听器抛 Error 也不得改变拒绝类型或影响后续客户端。
            ManualExecutor bex = new ManualExecutor();
            FakeBackend bb = new FakeBackend();
            JobEngine beng = engine(bb, isoAudit, bex, new SeqIds(), new MutableRoute(), new MutableAvail(), boom);
            JobAccepted first = beng.submit(plan());
            boolean stillBusy = false;
            try { beng.submit(plan()); } catch (JobException e) { stillBusy = e.kind == JobException.Kind.BUSY; }
            check("throwing listener cannot change BUSY rejection", stillBusy);
            bex.runNext();
            check("remaining queued job still executable after listener Error", awaitTerminal(beng, first).terminal);

            // AuditTrail sink 失败不影响业务（用只读/无效目标目录触发），已由 AuditTrail 模型测试覆盖。
            eq("NoIndependentEvidenceObserver is explicit empty", NoIndependentEvidenceObserver.INSTANCE.observe(plan(),
                    completed(EvidenceLevel.PROVIDER_REPORTED)).isEmpty(), true);
        } finally { deleteTree(dir); }
    }
}
