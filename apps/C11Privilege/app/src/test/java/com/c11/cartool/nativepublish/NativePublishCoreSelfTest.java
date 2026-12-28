package com.c11.cartool.nativepublish;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** P1-2 纯 JVM 自测：领域值对象/不变量，无 Android/进程/通道/网络/时钟依赖。 */
public final class NativePublishCoreSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private NativePublishCoreSelfTest() { }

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

    private static String failureOf(Checked c) {
        try {
            c.run();
            return null;
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        } catch (UnsupportedOperationException e) {
            return "UnsupportedOperationException";
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    private static void reject(String name, Checked c) {
        eq(name + " rejected", failureOf(c), "IllegalArgumentException");
    }

    private static OperationError err(String code, ErrorCategory cat) {
        return new OperationError(code, cat, "detail", false);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: NativePublishCoreSelfTest <report-output-path>");
        report.append("NativePublishCoreSelfTest pure JVM; no Android/process/channel/network\n");
        section("evidence", new Checked() { @Override public void run() { evidenceTests(); } });
        section("states", new Checked() { @Override public void run() { stateTests(); } });
        section("errors", new Checked() { @Override public void run() { errorTests(); } });
        section("results", new Checked() { @Override public void run() { resultTests(); } });
        section("capabilities", new Checked() { @Override public void run() { capabilityTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static void evidenceTests() {
        eq("evidence.NONE provesDelivery=false", EvidenceLevel.NONE.provesDelivery(), false);
        eq("evidence.PROVIDER_REPORTED provesDelivery=false", EvidenceLevel.PROVIDER_REPORTED.provesDelivery(), false);
        eq("evidence.LIFECYCLE_OBSERVED provesDelivery=false", EvidenceLevel.LIFECYCLE_OBSERVED.provesDelivery(), false);
        eq("evidence.PEER_OBSERVED provesDelivery=true", EvidenceLevel.PEER_OBSERVED.provesDelivery(), true);
        eq("evidence.EFFECT_VERIFIED provesDelivery=true", EvidenceLevel.EFFECT_VERIFIED.provesDelivery(), true);
        eq("evidence self atLeast", EvidenceLevel.NONE.atLeast(EvidenceLevel.NONE) && EvidenceLevel.EFFECT_VERIFIED.atLeast(EvidenceLevel.EFFECT_VERIFIED), true);
        eq("evidence stronger atLeast weaker", EvidenceLevel.EFFECT_VERIFIED.atLeast(EvidenceLevel.PEER_OBSERVED) && EvidenceLevel.LIFECYCLE_OBSERVED.atLeast(EvidenceLevel.PROVIDER_REPORTED), true);
        eq("evidence weaker not atLeast stronger", EvidenceLevel.PROVIDER_REPORTED.atLeast(EvidenceLevel.LIFECYCLE_OBSERVED) || EvidenceLevel.LIFECYCLE_OBSERVED.atLeast(EvidenceLevel.PEER_OBSERVED), false);
        eq("evidence null not atLeast", EvidenceLevel.EFFECT_VERIFIED.atLeast(null), false);
        // Rank order must be strict ascending along declaration.
        EvidenceLevel[] all = EvidenceLevel.values();
        boolean ascending = true;
        for (int i = 0; i < all.length; i++) {
            for (int j = 0; j < all.length; j++) {
                boolean expected = i >= j;
                if (all[i].atLeast(all[j]) != expected) ascending = false;
            }
        }
        eq("evidence total order matches declaration", ascending, true);
        eq("evidence enum size", all.length, 5);
    }

    private static void stateTests() {
        eq("state nonterminal flags", OperationState.PENDING.isTerminal() + "/" + OperationState.RUNNING.isTerminal(), "false/false");
        eq("state terminal flags", OperationState.COMPLETED.isTerminal() + "/" + OperationState.FAILED.isTerminal() + "/"
                + OperationState.TIMED_OUT.isTerminal() + "/" + OperationState.CANCELLED.isTerminal() + "/"
                + OperationState.UNKNOWN.isTerminal(), "true/true/true/true/true");
        eq("state enum size", OperationState.values().length, 7);
    }

    private static void errorTests() {
        OperationError e = new OperationError("EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, "c11d unreachable", true);
        eq("error fields", e.code + "/" + e.category + "/" + e.message + "/" + e.retryable, "EXEC_FAILED/EXECUTION_FAILED/c11d unreachable/true");
        OperationError same = new OperationError("EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, "c11d unreachable", true);
        eq("error equality", e.equals(same) && e.hashCode() == same.hashCode(), true);
        eq("error differs retryable", e.equals(new OperationError("EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, "c11d unreachable", false)), false);
        eq("error differs code", e.equals(new OperationError("INTERNAL", ErrorCategory.EXECUTION_FAILED, "c11d unreachable", true)), false);
        eq("error differs category", e.equals(new OperationError("EXEC_FAILED", ErrorCategory.INTERNAL, "c11d unreachable", true)), false);
        eq("error null message normalized", new OperationError("A", ErrorCategory.UNKNOWN, null, false).message, "");
        eq("error single-letter/dot-hyphen code accepted", new OperationError("A", ErrorCategory.UNKNOWN, "", false).code
                + "/" + new OperationError("C11D.TIMEOUT-1", ErrorCategory.TIMED_OUT, "", false).code, "A/C11D.TIMEOUT-1");
        for (String bad : new String[] { null, "", "lowercase", "1ABC", "_ABC", "A B", "A/B", "A" + repeat('B', 64) }) {
            final String code = bad;
            reject("error bad code " + String.valueOf(bad).length(), new Checked() { @Override public void run() {
                new OperationError(code, ErrorCategory.INTERNAL, "", false);
            } });
        }
        reject("error null category", new Checked() { @Override public void run() {
            new OperationError("INTERNAL", null, "", false);
        } });
        check("error toString has no secret fields", e.toString().contains("EXEC_FAILED") && e.toString().contains("EXECUTION_FAILED"));
        eq("error categories count", ErrorCategory.values().length, 9);
    }

    private static void resultTests() {
        OperationResult pending = OperationResult.pending();
        eq("pending shape", pending.state + "/" + pending.attempted + "/" + pending.exitCode + "/" + pending.evidence
                + "/" + pending.error + "/" + pending.durationMs + "/" + pending.deliveredKnown() + "/" + pending.ok() + "/" + pending.isTerminal(),
                "PENDING/false/null/NONE/null/0/false/false/false");
        eq("pending warnings immutable empty", pending.warnings, Collections.emptyList());
        expectUnsupported("pending warnings immutable", new Checked() { @Override public void run() { OperationResult.pending().warnings.add("x"); } });

        OperationResult runningNo = OperationResult.running(false);
        OperationResult runningYes = OperationResult.running(true);
        eq("running false shape", runningNo.state + "/" + runningNo.attempted + "/" + runningNo.exitCode + "/" + runningNo.evidence + "/" + runningNo.error + "/" + runningNo.deliveredKnown(), "RUNNING/false/null/NONE/null/false");
        eq("running true shape", runningYes.state + "/" + runningYes.attempted + "/" + runningYes.evidence + "/" + runningYes.error, "RUNNING/true/NONE/null");
        expectUnsupported("running warnings immutable", new Checked() { @Override public void run() { OperationResult.running(true).warnings.add("x"); } });
        eq("running equality differs attempted", runningNo.equals(runningYes), false);

        final OperationError exec = err("EXEC_FAILED", ErrorCategory.EXECUTION_FAILED);
        final OperationError fail = err("HELPER_FAILED", ErrorCategory.EXECUTION_FAILED);
        List<String> mutableWarnings = new ArrayList<String>(Arrays.asList("w1", "w2"));
        OperationResult completed = OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0),
                EvidenceLevel.PROVIDER_REPORTED, null, mutableWarnings, 538L);
        mutableWarnings.add("mutated");
        eq("completed provider-reported shape", completed.state + "/" + completed.attempted + "/" + completed.exitCode + "/"
                + completed.evidence + "/" + completed.error + "/" + completed.durationMs + "/" + completed.deliveredKnown() + "/" + completed.ok(),
                "COMPLETED/true/0/PROVIDER_REPORTED/null/538/false/true");
        eq("completed warnings defensive copy", completed.warnings, Arrays.asList("w1", "w2"));
        expectUnsupported("completed warnings immutable", new Checked() { @Override public void run() { completed.warnings.add("x"); } });

        OperationResult completedNullExit = OperationResult.terminal(OperationState.COMPLETED, true, null,
                EvidenceLevel.PROVIDER_REPORTED, null, null, 0L);
        eq("completed null exit allowed", completedNullExit.state + "/" + completedNullExit.exitCode + "/" + completedNullExit.warnings.size() + "/" + completedNullExit.ok(), "COMPLETED/null/0/true");

        for (EvidenceLevel ev : new EvidenceLevel[] { EvidenceLevel.PROVIDER_REPORTED, EvidenceLevel.LIFECYCLE_OBSERVED, EvidenceLevel.PEER_OBSERVED, EvidenceLevel.EFFECT_VERIFIED }) {
            OperationResult r = OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), ev, null, Collections.<String>emptyList(), 1L);
            boolean delivered = ev == EvidenceLevel.PEER_OBSERVED || ev == EvidenceLevel.EFFECT_VERIFIED;
            eq("completed evidence " + ev + " deliveredKnown", r.deliveredKnown(), delivered);
            eq("completed evidence " + ev + " ok", r.ok(), true);
        }

        OperationResult failedNoAttempt = OperationResult.terminal(OperationState.FAILED, false, null,
                EvidenceLevel.NONE, exec, Collections.<String>emptyList(), 0L);
        eq("failed not attempted shape", failedNoAttempt.ok() + "/" + failedNoAttempt.deliveredKnown() + "/" + failedNoAttempt.attempted + "/" + failedNoAttempt.error.code,
                "false/false/false/EXEC_FAILED");
        OperationResult failedAttempt = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(5),
                EvidenceLevel.PROVIDER_REPORTED, fail, Arrays.asList("exit5"), 12L);
        eq("failed attempted shape", failedAttempt.state + "/" + failedAttempt.attempted + "/" + failedAttempt.exitCode + "/" + failedAttempt.deliveredKnown() + "/" + failedAttempt.error.code,
                "FAILED/true/5/false/HELPER_FAILED");
        OperationResult timedOut = OperationResult.terminal(OperationState.TIMED_OUT, true, null, EvidenceLevel.NONE,
                err("TIMEOUT", ErrorCategory.TIMED_OUT), Arrays.asList("residual unknown"), 10400L);
        eq("timed_out attempted shape", timedOut.state + "/" + timedOut.exitCode + "/" + timedOut.evidence + "/" + timedOut.deliveredKnown(), "TIMED_OUT/null/NONE/false");
        OperationResult cancelledNoAttempt = OperationResult.terminal(OperationState.CANCELLED, false, null, EvidenceLevel.NONE,
                err("CANCELLED", ErrorCategory.INTERRUPTED), null, 0L);
        eq("cancelled before start", cancelledNoAttempt.state + "/" + cancelledNoAttempt.attempted + "/" + cancelledNoAttempt.deliveredKnown(), "CANCELLED/false/false");
        OperationResult unknown = OperationResult.terminal(OperationState.UNKNOWN, true, null, EvidenceLevel.NONE,
                err("UNKNOWN_OUTCOME", ErrorCategory.UNKNOWN), Arrays.asList("check ps"), 100L);
        eq("unknown attempted shape", unknown.state + "/" + unknown.attempted + "/" + unknown.evidence + "/" + unknown.deliveredKnown(), "UNKNOWN/true/NONE/false");

        OperationResult same = OperationResult.terminal(OperationState.TIMED_OUT, true, null, EvidenceLevel.NONE,
                err("TIMEOUT", ErrorCategory.TIMED_OUT), Arrays.asList("residual unknown"), 10400L);
        eq("result equality/hash", timedOut.equals(same) && timedOut.hashCode() == same.hashCode(), true);
        eq("result unequal state", timedOut.equals(failedAttempt), false);

        reject("terminal null state", new Checked() { @Override public void run() { OperationResult.terminal(null, false, null, EvidenceLevel.NONE, exec, null, 0L); } });
        for (final OperationState non : new OperationState[] { OperationState.PENDING, OperationState.RUNNING }) {
            reject("terminal rejects nonterminal " + non, new Checked() { @Override public void run() {
                OperationResult.terminal(non, false, null, EvidenceLevel.NONE, null, null, 0L);
            } });
        }
        reject("terminal null evidence", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, false, null, null, exec, null, 0L); } });
        reject("terminal null warning item", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE, exec, Arrays.asList("ok", null), 0L); } });
        reject("terminal negative duration", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE, exec, null, -1L); } });
        reject("not attempted cannot have exit", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, false, Integer.valueOf(0), EvidenceLevel.NONE, exec, null, 0L); } });
        reject("not attempted cannot provider evidence", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.PROVIDER_REPORTED, exec, null, 0L); } });
        reject("not attempted cannot completed", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, false, null, EvidenceLevel.NONE, null, null, 0L); } });
        reject("not attempted cannot timed_out", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.TIMED_OUT, false, null, EvidenceLevel.NONE, err("TIMEOUT", ErrorCategory.TIMED_OUT), null, 0L); } });
        reject("completed requires attempted (explicit)", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, false, Integer.valueOf(0), EvidenceLevel.PROVIDER_REPORTED, null, null, 1L); } });
        reject("completed rejects error", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), EvidenceLevel.PROVIDER_REPORTED, exec, null, 1L); } });
        reject("completed rejects nonzero exit", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(1), EvidenceLevel.PROVIDER_REPORTED, null, null, 1L); } });
        reject("completed rejects negative exit", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(-1), EvidenceLevel.PROVIDER_REPORTED, null, null, 1L); } });
        reject("completed requires provider evidence", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0), EvidenceLevel.NONE, null, null, 1L); } });
        for (final OperationState nonSuccess : new OperationState[] { OperationState.FAILED, OperationState.TIMED_OUT, OperationState.CANCELLED, OperationState.UNKNOWN }) {
            reject("terminal non-success requires error " + nonSuccess, new Checked() { @Override public void run() {
                OperationResult.terminal(nonSuccess, true, null, EvidenceLevel.NONE, null, null, 1L);
            } });
        }
        reject("failed rejects peer evidence", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(1), EvidenceLevel.PEER_OBSERVED, exec, null, 1L); } });
        reject("cancelled rejects effect evidence", new Checked() { @Override public void run() { OperationResult.terminal(OperationState.CANCELLED, true, null, EvidenceLevel.EFFECT_VERIFIED, exec, null, 1L); } });
    }

    private static void capabilityTests() {
        EnumSet<Capability> mutable = EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PERIODIC, Capability.PULSE);
        ProviderCapabilities caps = new ProviderCapabilities("c11d", mutable, 28000L, true, true);
        mutable.add(Capability.LIBRARY_CHECK);
        eq("caps defensive copy id", caps.providerId, "c11d");
        eq("caps defensive copy set", caps.capabilities, EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PERIODIC, Capability.PULSE));
        eq("caps supports declared", caps.supports(Capability.SINGLE_PUBLISH) + "/" + caps.supports(Capability.PERIODIC) + "/" + caps.supports(Capability.MULTI_EVENT), "true/true/false");
        eq("caps supports null", caps.supports(null), false);
        eq("caps flags/timeout", caps.maxExecutionTimeoutMs + "/" + caps.requiresPrivilegedDomain + "/" + caps.sharesExecutionResources, "28000/true/true");
        expectUnsupported("caps set immutable", new Checked() { @Override public void run() { caps.capabilities.add(Capability.PEER_OBSERVATION); } });
        ProviderCapabilities same = new ProviderCapabilities("c11d", EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PERIODIC, Capability.PULSE), 28000L, true, true);
        eq("caps equality/hash", caps.equals(same) && caps.hashCode() == same.hashCode(), true);
        eq("caps unequal bool", caps.equals(new ProviderCapabilities("c11d", EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PERIODIC, Capability.PULSE), 28000L, true, false)), false);
        eq("caps unequal id", caps.equals(new ProviderCapabilities("direct", EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PERIODIC, Capability.PULSE), 28000L, true, true)), false);

        final String[] badIds = { null, "", "C11D", "-c11d", "c11 d", "a/b", "a" + repeat('b', 64) };
        for (final String bad : badIds) {
            reject("caps bad id " + String.valueOf(bad).length(), new Checked() { @Override public void run() {
                new ProviderCapabilities(bad, EnumSet.of(Capability.SINGLE_PUBLISH), 100L, false, false);
            } });
        }
        reject("caps null capabilities", new Checked() { @Override public void run() { new ProviderCapabilities("c11d", null, 100L, false, false); } });
        reject("caps empty capabilities", new Checked() { @Override public void run() { new ProviderCapabilities("c11d", EnumSet.noneOf(Capability.class), 100L, false, false); } });
        reject("caps null capability item", new Checked() { @Override public void run() {
            Set<Capability> withNull = Collections.<Capability>singleton(null);
            new ProviderCapabilities("c11d", withNull, 100L, false, false);
        } });
        reject("caps zero timeout", new Checked() { @Override public void run() { new ProviderCapabilities("c11d", EnumSet.of(Capability.SINGLE_PUBLISH), 0L, false, false); } });
        reject("caps negative timeout", new Checked() { @Override public void run() { new ProviderCapabilities("c11d", EnumSet.of(Capability.SINGLE_PUBLISH), -1L, false, false); } });
        eq("capability enum count", Capability.values().length, 7);
    }

    private static void expectUnsupported(String name, Checked c) {
        eq(name + " rejected", failureOf(c), "UnsupportedOperationException");
    }

    private static String repeat(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }
}
