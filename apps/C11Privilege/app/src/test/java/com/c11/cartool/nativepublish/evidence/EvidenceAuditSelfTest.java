package com.c11.cartool.nativepublish.evidence;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.audit.AuditEvent;
import com.c11.cartool.nativepublish.audit.AuditRecord;
import com.c11.cartool.nativepublish.audit.AuditSink;
import com.c11.cartool.nativepublish.audit.AuditTrail;
import com.c11.cartool.nativepublish.jobs.JobClock;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** P2-3 纯 JVM 自测：证据投影只降不臆测 + 脱敏审计模型/sink 隔离。 */
public final class EvidenceAuditSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private EvidenceAuditSelfTest() { }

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

    public static void main(String[] args) throws Throwable {
        if (args.length != 1) throw new IllegalArgumentException("usage: EvidenceAuditSelfTest <report-output-path>");
        report.append("EvidenceAuditSelfTest pure JVM; no Android/process/channel/network\n");
        section("evidenceModel", new Checked() { @Override public void run() { evidenceModelTests(); } });
        section("projector", new Checked() { @Override public void run() { projectorTests(); } });
        section("auditRecord", new Checked() { @Override public void run() { auditRecordTests(); } });
        section("auditTrail", new Checked() { @Override public void run() { auditTrailTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static OperationError err(String code, ErrorCategory cat) {
        return new OperationError(code, cat, "detail", false);
    }

    private static OperationResult completed(EvidenceLevel evidence) {
        return OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), evidence, null,
                Collections.singletonList("notify no ACK"), 12L, "done", "[stdout] ok");
    }

    private static OperationResult failed(EvidenceLevel evidence, boolean attempted) {
        return OperationResult.terminal(OperationState.FAILED, attempted, attempted ? Integer.valueOf(5) : null,
                evidence, err("INIT_FAILED", ErrorCategory.EXECUTION_FAILED), Collections.singletonList("warn"), 20L,
                "helper failed", partialTail());
    }

    private static String partialTail() { return "[stderr] fail"; }

    private static OperationResult unknown(EvidenceLevel evidence) {
        return OperationResult.terminal(OperationState.UNKNOWN, true, null, evidence,
                err("UNKNOWN", ErrorCategory.UNKNOWN), Collections.singletonList("check ps"), 9L,
                "unknown outcome", partialTail());
    }

    private static void evidenceModelTests() {
        eq("evidence kinds", EvidenceKind.values().length, 4);
        eq("kind PROVIDER_SELF_REPORT level", EvidenceKind.PROVIDER_SELF_REPORT.level(), EvidenceLevel.PROVIDER_REPORTED);
        eq("kind INDEPENDENT_LIFECYCLE level", EvidenceKind.INDEPENDENT_LIFECYCLE.level(), EvidenceLevel.LIFECYCLE_OBSERVED);
        eq("kind PEER_CONFIRMATION level", EvidenceKind.PEER_CONFIRMATION.level(), EvidenceLevel.PEER_OBSERVED);
        eq("kind BUSINESS_EFFECT level", EvidenceKind.BUSINESS_EFFECT.level(), EvidenceLevel.EFFECT_VERIFIED);

        EvidenceObservation o = new EvidenceObservation(EvidenceKind.INDEPENDENT_LIFECYCLE, "logcat:pid10057");
        eq("observation fields", o.kind + "/" + o.reference, "INDEPENDENT_LIFECYCLE/logcat:pid10057");
        eq("observation null reference normalized", new EvidenceObservation(EvidenceKind.PEER_CONFIRMATION, null).reference, "");
        eq("observation empty reference allowed", new EvidenceObservation(EvidenceKind.PEER_CONFIRMATION, "").reference, "");
        expectIae("observation null kind", new Checked() { @Override public void run() { new EvidenceObservation(null, "x"); } });
        for (final String bad : new String[] { "has space", "line\nbreak", "semi;colon", "slash/value", "x".repeat(129) }) {
            expectIae("observation unsafe reference " + bad.length(), new Checked() { @Override public void run() { new EvidenceObservation(EvidenceKind.PEER_CONFIRMATION, bad); } });
        }
        check("observation toString carries kind/reference only", o.toString().contains("INDEPENDENT_LIFECYCLE") && o.toString().contains("logcat:pid10057"));
    }

    private static void expectProjected(String name, OperationResult source, List<EvidenceObservation> obs,
                                        EvidenceLevel expectedEvidence, boolean expectedDelivered) {
        OperationResult p = EvidenceProjector.project(source, obs);
        eq(name + " evidence/delivered", p.evidence + "/" + p.deliveredKnown(), expectedEvidence + "/" + expectedDelivered);
        eq(name + " preserves state/attempt/exit/error/warnings/duration/summary/logTail", p.state + "/" + p.attempted + "/" + p.exitCode
                + "/" + p.error + "/" + p.warnings + "/" + p.durationMs + "/" + p.summary + "/" + p.logTail,
                source.state + "/" + source.attempted + "/" + source.exitCode + "/" + source.error + "/" + source.warnings
                        + "/" + source.durationMs + "/" + source.summary + "/" + source.logTail);
    }

    private static List<EvidenceObservation> obs(EvidenceKind... kinds) {
        List<EvidenceObservation> l = new ArrayList<EvidenceObservation>();
        for (EvidenceKind k : kinds) l.add(new EvidenceObservation(k, "ref-" + k.name()));
        return l;
    }

    private static void projectorTests() {
        OperationResult pending = OperationResult.pending();
        OperationResult running = OperationResult.running(true);
        List<EvidenceObservation> all = obs(EvidenceKind.PROVIDER_SELF_REPORT, EvidenceKind.INDEPENDENT_LIFECYCLE,
                EvidenceKind.PEER_CONFIRMATION, EvidenceKind.BUSINESS_EFFECT);
        check("pending returned unchanged even with observations", EvidenceProjector.project(pending, all) == pending);
        check("running returned unchanged even with observations", EvidenceProjector.project(running, all) == running);

        OperationResult okProvider = completed(EvidenceLevel.PROVIDER_REPORTED);
        check("provider-only completed no obs returns source", EvidenceProjector.project(okProvider, Collections.<EvidenceObservation>emptyList()) == okProvider);
        expectProjected("completed provider no obs", okProvider, Collections.<EvidenceObservation>emptyList(), EvidenceLevel.PROVIDER_REPORTED, false);
        expectProjected("completed provider self-report obs only", okProvider, obs(EvidenceKind.PROVIDER_SELF_REPORT), EvidenceLevel.PROVIDER_REPORTED, false);
        expectProjected("completed provider + lifecycle obs", okProvider, obs(EvidenceKind.INDEPENDENT_LIFECYCLE), EvidenceLevel.LIFECYCLE_OBSERVED, false);
        expectProjected("completed provider + peer obs", okProvider, obs(EvidenceKind.PEER_CONFIRMATION), EvidenceLevel.PEER_OBSERVED, true);
        expectProjected("completed provider + effect obs", okProvider, obs(EvidenceKind.BUSINESS_EFFECT), EvidenceLevel.EFFECT_VERIFIED, true);
        expectProjected("completed provider + all obs", okProvider, all, EvidenceLevel.EFFECT_VERIFIED, true);
        expectProjected("completed provider + reversed obs", okProvider, obs(EvidenceKind.BUSINESS_EFFECT, EvidenceKind.PEER_CONFIRMATION), EvidenceLevel.EFFECT_VERIFIED, true);
        expectProjected("completed provider + duplicate peer obs", okProvider, obs(EvidenceKind.PEER_CONFIRMATION, EvidenceKind.PEER_CONFIRMATION), EvidenceLevel.PEER_OBSERVED, true);

        // Backend over-claims without explicit observation must be downgraded to PROVIDER_REPORTED.
        OperationResult okClaimsEffect = completed(EvidenceLevel.EFFECT_VERIFIED);
        expectProjected("overclaimed EFFECT with no obs downgraded", okClaimsEffect, Collections.<EvidenceObservation>emptyList(), EvidenceLevel.PROVIDER_REPORTED, false);
        expectProjected("overclaimed EFFECT with only provider/lifecycle obs downgraded", okClaimsEffect, obs(EvidenceKind.PROVIDER_SELF_REPORT, EvidenceKind.INDEPENDENT_LIFECYCLE), EvidenceLevel.LIFECYCLE_OBSERVED, false);
        expectProjected("overclaimed effect + peer obs gives peer only", okClaimsEffect, obs(EvidenceKind.PEER_CONFIRMATION), EvidenceLevel.PEER_OBSERVED, true);
        eq("source immutable after downgrade", okClaimsEffect.evidence, EvidenceLevel.EFFECT_VERIFIED);
        OperationResult okClaimsPeer = completed(EvidenceLevel.PEER_OBSERVED);
        expectProjected("overclaimed PEER with lifecycle obs only", okClaimsPeer, obs(EvidenceKind.INDEPENDENT_LIFECYCLE), EvidenceLevel.LIFECYCLE_OBSERVED, false);
        OperationResult okClaimsLifecycle = completed(EvidenceLevel.LIFECYCLE_OBSERVED);
        expectProjected("overclaimed lifecycle no obs", okClaimsLifecycle, Collections.<EvidenceObservation>emptyList(), EvidenceLevel.PROVIDER_REPORTED, false);

        // Non-COMPLETED cannot become delivered via peer/effect observations; only lifecycle may be projected.
        OperationResult failedProvider = failed(EvidenceLevel.PROVIDER_REPORTED, true);
        check("failed provider no obs returns source", EvidenceProjector.project(failedProvider, Collections.<EvidenceObservation>emptyList()) == failedProvider);
        expectProjected("failed provider + lifecycle obs", failedProvider, obs(EvidenceKind.INDEPENDENT_LIFECYCLE), EvidenceLevel.LIFECYCLE_OBSERVED, false);
        check("failed provider + peer/effect obs ignored returns source", EvidenceProjector.project(failedProvider, obs(EvidenceKind.PEER_CONFIRMATION, EvidenceKind.BUSINESS_EFFECT)) == failedProvider);
        expectProjected("failed provider + all obs only lifecycle counts", failedProvider, all, EvidenceLevel.LIFECYCLE_OBSERVED, false);
        OperationResult failedLifecycleClaim = failed(EvidenceLevel.LIFECYCLE_OBSERVED, true);
        expectProjected("failed source lifecycle claim no obs capped", failedLifecycleClaim, Collections.<EvidenceObservation>emptyList(), EvidenceLevel.PROVIDER_REPORTED, false);
        OperationResult unknownNone = unknown(EvidenceLevel.NONE);
        check("unknown NONE no obs returns source", EvidenceProjector.project(unknownNone, Collections.<EvidenceObservation>emptyList()) == unknownNone);
        expectProjected("unknown attempted + lifecycle obs", unknownNone, obs(EvidenceKind.INDEPENDENT_LIFECYCLE), EvidenceLevel.LIFECYCLE_OBSERVED, false);
        check("unknown attempted + peer/effect obs ignored", EvidenceProjector.project(unknownNone, obs(EvidenceKind.PEER_CONFIRMATION, EvidenceKind.BUSINESS_EFFECT)) == unknownNone);
        expectProjected("unknown attempted + self-report obs", unknownNone, obs(EvidenceKind.PROVIDER_SELF_REPORT), EvidenceLevel.PROVIDER_REPORTED, false);

        // Not attempted: observations cannot upgrade or make evidence; provider claims capped to NONE.
        OperationResult failedNoAttempt = failed(EvidenceLevel.NONE, false);
        check("not attempted ignores all observations", EvidenceProjector.project(failedNoAttempt, all) == failedNoAttempt);

        expectIae("projector null source", new Checked() { @Override public void run() { EvidenceProjector.project(null, Collections.<EvidenceObservation>emptyList()); } });
        expectIae("projector null observations", new Checked() { @Override public void run() { EvidenceProjector.project(okProvider, null); } });
        expectIae("projector null observation item", new Checked() { @Override public void run() {
            EvidenceProjector.project(okProvider, Collections.<EvidenceObservation>singletonList(null));
        } });
        List<EvidenceObservation> mutable = new ArrayList<EvidenceObservation>(obs(EvidenceKind.INDEPENDENT_LIFECYCLE));
        EvidenceProjector.project(okProvider, mutable);
        eq("projector does not mutate observations", mutable.size(), 1);
    }

    private static AuditRecord validRecord() {
        return new AuditRecord(1234L, AuditEvent.JOB_FINISHED, "job-abc_1", "c11d-helper", "JOB_FINISHED_OK",
                OperationState.COMPLETED, EvidenceLevel.PROVIDER_REPORTED);
    }

    private static void auditRecordTests() {
        AuditRecord r = validRecord();
        eq("record fields", r.atMs + "/" + r.event + "/" + r.jobId + "/" + r.providerId + "/" + r.code + "/" + r.state + "/" + r.evidence,
                "1234/JOB_FINISHED/job-abc_1/c11d-helper/JOB_FINISHED_OK/COMPLETED/PROVIDER_REPORTED");
        AuditRecord same = validRecord();
        eq("record equality/hash", r.equals(same) && r.hashCode() == same.hashCode(), true);
        eq("record inequality", r.equals(new AuditRecord(1235L, AuditEvent.JOB_FINISHED, "job-abc_1", "c11d-helper", "JOB_FINISHED_OK", OperationState.COMPLETED, EvidenceLevel.PROVIDER_REPORTED)), false);
        check("record toString includes safe structured fields", r.toString().contains("job-abc_1") && r.toString().contains("JOB_FINISHED_OK"));
        AuditRecord optional = new AuditRecord(0L, AuditEvent.PROVIDER_SELECTED, null, null, null, null, null);
        eq("record optional fields null/atMs0 allowed", optional.jobId + "/" + optional.providerId + "/" + optional.code + "/" + optional.state + "/" + optional.evidence, "null/null/null/null/null");
        AuditRecord allStates = new AuditRecord(1L, AuditEvent.JOB_ACCEPTED, "job-1", "direct-helper", "JOB_ACCEPTED", OperationState.PENDING, EvidenceLevel.NONE);
        eq("record allows all enum values without changing schema", allStates.code, "JOB_ACCEPTED");

        // Structural guarantee: no raw message/jobKey/token/argv/log fields exist at all.
        Set<String> fields = new HashSet<String>();
        for (Field f : AuditRecord.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) fields.add(f.getName());
        }
        eq("record declared fields exact whitelist", fields, new HashSet<String>(Arrays.asList("atMs", "event", "jobId", "providerId", "code", "state", "evidence")));
        for (String f : fields) {
            String lower = f.toLowerCase();
            check("record has no raw credential/log field " + f, !(lower.contains("key") || lower.contains("token") || lower.contains("argv")
                    || lower.contains("message") || lower.contains("log") || lower.contains("payload")));
        }

        expectIae("record negative atMs", new Checked() { @Override public void run() { new AuditRecord(-1L, AuditEvent.JOB_REJECTED, null, null, null, null, null); } });
        expectIae("record null event", new Checked() { @Override public void run() { new AuditRecord(1L, null, null, null, null, null, null); } });
        for (final String bad : new String[] { "", "bad id", "job.key", "job/key", "job:key", "a".repeat(65), "x\n" }) {
            expectIae("record invalid jobId " + bad.length(), new Checked() { @Override public void run() { new AuditRecord(1L, AuditEvent.JOB_ACCEPTED, bad, null, null, null, null); } });
        }
        for (final String bad : new String[] { "", "Upper", "-bad", "bad/id", "bad id", "a".repeat(65) }) {
            expectIae("record invalid providerId " + bad.length(), new Checked() { @Override public void run() { new AuditRecord(1L, AuditEvent.PROVIDER_SELECTED, null, bad, null, null, null); } });
        }
        for (final String bad : new String[] { "", "lower", "1CODE", "_CODE", "RAW TOKEN=secret", "eyJhbGciOiJIUzI1NiJ9.payload.sig", "A".repeat(65) }) {
            expectIae("record invalid code " + bad.length(), new Checked() { @Override public void run() { new AuditRecord(1L, AuditEvent.JOB_REJECTED, null, null, bad, null, null); } });
        }
    }

    private static final class FakeClock implements JobClock {
        long now;
        boolean fail;
        FakeClock(long now) { this.now = now; }
        @Override public long nowMs() {
            if (fail) throw new IllegalStateException("fake clock failure");
            return now;
        }
    }

    private static final class RecordingSink implements AuditSink {
        final List<AuditRecord> records = new ArrayList<AuditRecord>();
        Throwable fail;
        int calls;
        @Override public void record(AuditRecord record) {
            calls++;
            if (fail != null) {
                Throwable t = fail;
                fail = null;
                if (t instanceof Error) throw (Error) t;
                throw (RuntimeException) t;
            }
            records.add(record);
        }
    }

    private static void auditTrailTests() {
        final RecordingSink sink = new RecordingSink();
        final FakeClock clock = new FakeClock(5000L);
        AuditTrail trail = new AuditTrail(sink, clock);
        trail.emit(AuditEvent.PROVIDER_SELECTED, null, "c11d-helper", null, null, null);
        eq("audit accepted/selected emits record", sink.records.size() + "/" + sink.records.get(0).atMs + "/" + sink.records.get(0).event
                + "/" + sink.records.get(0).providerId, "1/5000/PROVIDER_SELECTED/c11d-helper");
        trail.emit(AuditEvent.JOB_ACCEPTED, "job-xyz9", "c11d-helper", null, OperationState.PENDING, EvidenceLevel.NONE);
        trail.emit(AuditEvent.JOB_FINISHED, "job-xyz9", "c11d-helper", "TIMEOUT", OperationState.TIMED_OUT, EvidenceLevel.LIFECYCLE_OBSERVED);
        AuditRecord last = sink.records.get(sink.records.size() - 1);
        eq("audit finished record fields", last.jobId + "/" + last.providerId + "/" + last.code + "/" + last.state + "/" + last.evidence,
                "job-xyz9/c11d-helper/TIMEOUT/TIMED_OUT/LIFECYCLE_OBSERVED");
        check("audit records/sink/toString contain no jobKey or argv", !last.toString().contains("jobKey") && !last.toString().contains("argv")
                && !sink.records.toString().contains("jobKey") && !last.toString().contains("helperArgv"));

        // Sink failures (runtime/Error) are swallowed; next emits still reach sink; business unaffected.
        sink.fail = new IllegalStateException("sink disk full with secret-like text");
        clock.now = 5001L;
        trail.emit(AuditEvent.JOB_REJECTED, "job-xyz9", "c11d-helper", "BUSY", null, null);
        check("sink runtime exception isolated", true);
        sink.fail = new AssertionError("sink fatal");
        clock.now = 5002L;
        trail.emit(AuditEvent.PROVIDER_SELECTION_REJECTED, null, "c11d-helper", "UNAVAILABLE", null, null);
        check("sink Error isolated", true);
        clock.now = 5003L;
        trail.emit(AuditEvent.JOB_FINISHED, "job-xyz9", "c11d-helper", "OK", OperationState.COMPLETED, EvidenceLevel.PEER_OBSERVED);
        eq("sink recovers after failures; failed records not appended", sink.records.size() + "/" + sink.calls + "/" + sink.records.get(sink.records.size() - 1).atMs,
                "4/6/5003");

        // Clock failure/negative falls back to real system time, never produces negative atMs.
        sink.fail = null;
        clock.fail = true;
        trail.emit(AuditEvent.PROVIDER_SELECTED, null, "c11d-helper", null, null, null);
        check("clock failure fallback positive timestamp", sink.records.get(sink.records.size() - 1).atMs > 0L);
        clock.fail = false;
        clock.now = -5L;
        trail.emit(AuditEvent.PROVIDER_SELECTED, null, "c11d-helper", null, null, null);
        check("negative clock fallback positive timestamp", sink.records.get(sink.records.size() - 1).atMs > 0L);

        // Invalid fields are programmer errors, thrown before sink and not swallowed.
        final int callsBefore = sink.calls;
        expectIae("audit invalid free-text code not emitted", new Checked() { @Override public void run() {
            trail.emit(AuditEvent.JOB_REJECTED, "job-1", "c11d-helper", "raw secret message", null, null);
        } });
        expectIae("audit invalid jobId not emitted", new Checked() { @Override public void run() {
            trail.emit(AuditEvent.JOB_ACCEPTED, "job key secret", "c11d-helper", null, null, null);
        } });
        expectIae("audit invalid providerId not emitted", new Checked() { @Override public void run() {
            trail.emit(AuditEvent.PROVIDER_SELECTED, null, "BAD PROVIDER", null, null, null);
        } });
        expectIae("audit null event not emitted", new Checked() { @Override public void run() {
            trail.emit(null, "job-1", "c11d-helper", null, null, null);
        } });
        eq("invalid audit records never reach sink", sink.calls, callsBefore);

        expectIae("audit null sink", new Checked() { @Override public void run() { new AuditTrail(null, clock); } });
        expectIae("audit null clock", new Checked() { @Override public void run() { new AuditTrail(new RecordingSink(), null); } });
    }
}
