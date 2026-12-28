package com.c11.cartool.nativepublish.compat;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** P1-3 纯 JVM 自测：旧 Guard/Native2 状态到新 OperationResult 的严格兼容映射。 */
public final class LegacyNativeResultMapperSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private LegacyNativeResultMapperSelfTest() { }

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

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: LegacyNativeResultMapperSelfTest <report-output-path>");
        report.append("LegacyNativeResultMapperSelfTest pure JVM; no Android/process/channel/network\n");
        section("guardValid", new Checked() { @Override public void run() { guardValidTests(); } });
        section("guardInvalid", new Checked() { @Override public void run() { guardInvalidTests(); } });
        section("snapshot", new Checked() { @Override public void run() { snapshotTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static OperationResult guard(String status, int exit, boolean attempted, boolean timedOut,
                                         boolean legacyDelivered, String reason, String logTail,
                                         List<String> warnings, long durationMs) {
        return LegacyNativeResultMapper.fromGuardFields(status, exit, attempted, timedOut, legacyDelivered,
                reason, logTail, warnings, durationMs);
    }

    private static void expect(String name, OperationResult r, OperationState state, boolean attempted, Integer exit,
                               EvidenceLevel evidence, String errorCode, ErrorCategory category, Boolean retryable,
                               List<String> warnings, long durationMs) {
        eq(name + " state", r.state, state);
        eq(name + " attempted", r.attempted, attempted);
        eq(name + " exit", r.exitCode, exit);
        eq(name + " evidence", r.evidence, evidence);
        eq(name + " errorCode", r.error == null ? null : r.error.code, errorCode);
        eq(name + " category", r.error == null ? null : r.error.category, category);
        eq(name + " retryable", r.error == null ? null : Boolean.valueOf(r.error.retryable), retryable);
        eq(name + " deliveredKnown", r.deliveredKnown(), false);
        eq(name + " warnings", r.warnings, warnings);
        eq(name + " duration", r.durationMs, durationMs);
        eq(name + " ok", r.ok(), state == OperationState.COMPLETED);
        eq(name + " terminal", r.isTerminal(), true);
    }

    private static void guardValidTests() {
        List<String> warn = Arrays.asList("notify 无 ACK", "exit=0 仅表示调用窗口");
        List<String> warnSnapshot = new ArrayList<String>(warn);
        OperationResult ok = guard("OK", 0, true, false, false, "helper 退出码 0", "", warnSnapshot, 538L);
        warnSnapshot.add("mutated-source");
        expect("OK exit0", ok, OperationState.COMPLETED, true, Integer.valueOf(0), EvidenceLevel.PROVIDER_REPORTED,
                null, null, null, warn, 538L);
        eq("OK warnings defensive copy from source", ok.warnings.equals(warn), true);
        eq("OK reason not carried into error", ok.error, null);

        OperationResult okLyingDelivered = guard("OK", 0, true, false, true, "helper 退出码 0", "self report", null, 0L);
        expect("OK ignores legacy deliveredKnown=true", okLyingDelivered, OperationState.COMPLETED, true, Integer.valueOf(0),
                EvidenceLevel.PROVIDER_REPORTED, null, null, null, Collections.<String>emptyList(), 0L);
        eq("OK logTail still only PROVIDER_REPORTED (not LIFECYCLE/PEER)", okLyingDelivered.evidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("OK with success-like log deliveredKnown false", okLyingDelivered.deliveredKnown(), false);

        OperationResult timeoutLog = guard("TIMEOUT", -1, true, true, false, "超过外部硬超时 10400ms", "partial stdout", warn, 10405L);
        expect("TIMEOUT with log", timeoutLog, OperationState.TIMED_OUT, true, null, EvidenceLevel.PROVIDER_REPORTED,
                "TIMEOUT", ErrorCategory.TIMED_OUT, Boolean.FALSE, warn, 10405L);
        eq("TIMEOUT error message uses legacy reason", timeoutLog.error.message, "超过外部硬超时 10400ms");
        OperationResult timeoutQuiet = guard("TIMEOUT", -1, true, true, false, "", null, null, 0L);
        expect("TIMEOUT no log", timeoutQuiet, OperationState.TIMED_OUT, true, null, EvidenceLevel.NONE,
                "TIMEOUT", ErrorCategory.TIMED_OUT, Boolean.FALSE, Collections.<String>emptyList(), 0L);
        eq("TIMEOUT blank reason falls back to code", timeoutQuiet.error.message, "TIMEOUT");

        for (final String rejected : new String[] { "ROUTE_NOT_READY", "BUSY", "THROTTLED" }) {
            OperationResult r = guard(rejected, -1, false, false, false, rejected + " reason", "", Arrays.asList("w"), 3L);
            ErrorCategory cat = "ROUTE_NOT_READY".equals(rejected) ? ErrorCategory.NOT_ADMITTED : ErrorCategory.CONFLICT;
            expect("not-attempted rejection " + rejected, r, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                    rejected, cat, Boolean.TRUE, Arrays.asList("w"), 3L);
        }
        OperationResult badArgsRejected = guard("BAD_ARGS", -1, false, false, false, "count 非法", null, null, 0L);
        expect("BAD_ARGS rejected before start", badArgsRejected, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "BAD_ARGS", ErrorCategory.INVALID_REQUEST, Boolean.FALSE, Collections.<String>emptyList(), 0L);

        OperationResult badArgsHelper = guard("BAD_ARGS", 2, true, false, false, "helper 退出码 2", "[stderr] usage error", null, 41L);
        expect("BAD_ARGS helper exit2", badArgsHelper, OperationState.FAILED, true, Integer.valueOf(2), EvidenceLevel.PROVIDER_REPORTED,
                "BAD_ARGS", ErrorCategory.INVALID_REQUEST, Boolean.FALSE, Collections.<String>emptyList(), 41L);
        eq("BAD_ARGS helper log preserved", badArgsHelper.error.message, "helper 退出码 2");

        String[][] helperExits = {
            { "LIB_VERIFY_FAILED", "3", "EXECUTION_FAILED" }, { "INIT_FAILED", "4", "EXECUTION_FAILED" },
            { "REG_TIMEOUT", "5", "TIMED_OUT" }, { "REG_LOST", "6", "EXECUTION_FAILED" }, { "STOP_FAILED", "8", "EXECUTION_FAILED" }
        };
        for (String[] c : helperExits) {
            int exit = Integer.parseInt(c[1]);
            OperationResult r = guard(c[0], exit, true, false, false, "helper 退出码 " + exit, "", Collections.<String>emptyList(), 20L + exit);
            expect("helper exit " + c[0], r,
                    "REG_TIMEOUT".equals(c[0]) ? OperationState.TIMED_OUT : OperationState.FAILED,
                    true, Integer.valueOf(exit), EvidenceLevel.PROVIDER_REPORTED, c[0], ErrorCategory.valueOf(c[2]),
                    Boolean.FALSE, Collections.<String>emptyList(), 20L + exit);
        }

        OperationResult execFailed = guard("EXEC_FAILED", -1, false, false, false, "启动 helper 失败: EACCES", "", null, 105L);
        expect("EXEC_FAILED not started", execFailed, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, Boolean.FALSE, Collections.<String>emptyList(), 105L);
        eq("EXEC_FAILED no evidence", execFailed.evidence, EvidenceLevel.NONE);
        eq("EXEC_FAILED exit is null not -1", execFailed.exitCode, null);

        OperationResult interruptedBefore = guard("INTERRUPTED", -1, false, false, false, "关闭前 pending 取消", "", null, 0L);
        expect("INTERRUPTED before start", interruptedBefore, OperationState.CANCELLED, false, null, EvidenceLevel.NONE,
                "INTERRUPTED", ErrorCategory.INTERRUPTED, Boolean.FALSE, Collections.<String>emptyList(), 0L);
        OperationResult interruptedInWait = guard("INTERRUPTED", -1, true, false, false, "等待被中断", "[stdout] partial", null, 9L);
        expect("INTERRUPTED in wait with output", interruptedInWait, OperationState.CANCELLED, true, null, EvidenceLevel.PROVIDER_REPORTED,
                "INTERRUPTED", ErrorCategory.INTERRUPTED, Boolean.FALSE, Collections.<String>emptyList(), 9L);
        OperationResult interruptedHelper7 = guard("INTERRUPTED", 7, true, false, false, "helper 退出码 7", "", null, 8L);
        expect("INTERRUPTED helper exit7", interruptedHelper7, OperationState.CANCELLED, true, Integer.valueOf(7), EvidenceLevel.PROVIDER_REPORTED,
                "INTERRUPTED", ErrorCategory.INTERRUPTED, Boolean.FALSE, Collections.<String>emptyList(), 8L);

        OperationResult unknownExit = guard("UNKNOWN", 127, true, false, false, "helper 退出码 127", "[stdout] x", null, 12L);
        expect("UNKNOWN exit127", unknownExit, OperationState.UNKNOWN, true, Integer.valueOf(127), EvidenceLevel.PROVIDER_REPORTED,
                "UNKNOWN", ErrorCategory.UNKNOWN, Boolean.FALSE, Collections.<String>emptyList(), 12L);
        OperationResult unknownNoExitLog = guard("UNKNOWN", -1, true, false, false, "退出码不可读", "[stderr] partial", null, 13L);
        expect("UNKNOWN no exit with log", unknownNoExitLog, OperationState.UNKNOWN, true, null, EvidenceLevel.PROVIDER_REPORTED,
                "UNKNOWN", ErrorCategory.UNKNOWN, Boolean.FALSE, Collections.<String>emptyList(), 13L);
        OperationResult unknownNoExitQuiet = guard("UNKNOWN", -1, true, false, false, "退出码不可读", "", null, 14L);
        expect("UNKNOWN no exit no log", unknownNoExitQuiet, OperationState.UNKNOWN, true, null, EvidenceLevel.NONE,
                "UNKNOWN", ErrorCategory.UNKNOWN, Boolean.FALSE, Collections.<String>emptyList(), 14L);

        OperationResult internal = guard("INTERNAL", -1, false, false, false, "guard 执行异常，是否启动进程无法确认", "", Arrays.asList("需检查 ps"), 55L);
        expect("INTERNAL synthetic uncertain", internal, OperationState.UNKNOWN, false, null, EvidenceLevel.NONE,
                "INTERNAL", ErrorCategory.INTERNAL, Boolean.FALSE, Arrays.asList("需检查 ps"), 55L);
        eq("INTERNAL not reported as ordinary FAILED", internal.state == OperationState.UNKNOWN, true);
        eq("INTERNAL never delivered", internal.deliveredKnown(), false);
    }

    private static void guardInvalidTests() {
        expectIae("null status", new Checked() { @Override public void run() { guard(null, 0, true, false, false, null, "", null, 0L); } });
        expectIae("unknown status SUCCESS", new Checked() { @Override public void run() { guard("SUCCESS", 0, true, false, false, "", "", null, 0L); } });
        expectIae("lowercase status ok", new Checked() { @Override public void run() { guard("ok", 0, true, false, false, "", "", null, 0L); } });
        expectIae("blank status", new Checked() { @Override public void run() { guard("", 0, true, false, false, "", "", null, 0L); } });
        expectIae("negative duration", new Checked() { @Override public void run() { guard("OK", 0, true, false, false, "", "", null, -1L); } });
        expectIae("OK not attempted", new Checked() { @Override public void run() { guard("OK", 0, false, false, false, "", "", null, 0L); } });
        expectIae("OK exit1", new Checked() { @Override public void run() { guard("OK", 1, true, false, false, "", "", null, 0L); } });
        expectIae("OK exit-1", new Checked() { @Override public void run() { guard("OK", -1, true, false, false, "", "", null, 0L); } });
        expectIae("OK timedOut true", new Checked() { @Override public void run() { guard("OK", 0, true, true, false, "", "", null, 0L); } });
        expectIae("TIMEOUT not attempted", new Checked() { @Override public void run() { guard("TIMEOUT", -1, false, true, false, "", "", null, 0L); } });
        expectIae("TIMEOUT timedOut false", new Checked() { @Override public void run() { guard("TIMEOUT", -1, true, false, false, "", "", null, 0L); } });
        expectIae("TIMEOUT exit0", new Checked() { @Override public void run() { guard("TIMEOUT", 0, true, true, false, "", "", null, 0L); } });
        expectIae("ROUTE_NOT_READY attempted", new Checked() { @Override public void run() { guard("ROUTE_NOT_READY", -1, true, false, false, "", "", null, 0L); } });
        expectIae("ROUTE_NOT_READY exit0", new Checked() { @Override public void run() { guard("ROUTE_NOT_READY", 0, false, false, false, "", "", null, 0L); } });
        expectIae("BUSY attempted", new Checked() { @Override public void run() { guard("BUSY", -1, true, false, false, "", "", null, 0L); } });
        expectIae("THROTTLED timedOut", new Checked() { @Override public void run() { guard("THROTTLED", -1, false, true, false, "", "", null, 0L); } });
        expectIae("EXEC_FAILED attempted", new Checked() { @Override public void run() { guard("EXEC_FAILED", -1, true, false, false, "", "", null, 0L); } });
        expectIae("EXEC_FAILED exit0", new Checked() { @Override public void run() { guard("EXEC_FAILED", 0, false, false, false, "", "", null, 0L); } });
        expectIae("BAD_ARGS attempted but exit -1", new Checked() { @Override public void run() { guard("BAD_ARGS", -1, true, false, false, "", "", null, 0L); } });
        expectIae("BAD_ARGS attempted wrong exit3", new Checked() { @Override public void run() { guard("BAD_ARGS", 3, true, false, false, "", "", null, 0L); } });
        expectIae("LIB_VERIFY_FAILED not attempted", new Checked() { @Override public void run() { guard("LIB_VERIFY_FAILED", -1, false, false, false, "", "", null, 0L); } });
        expectIae("LIB_VERIFY_FAILED wrong exit4", new Checked() { @Override public void run() { guard("LIB_VERIFY_FAILED", 4, true, false, false, "", "", null, 0L); } });
        expectIae("INIT_FAILED wrong exit5", new Checked() { @Override public void run() { guard("INIT_FAILED", 5, true, false, false, "", "", null, 0L); } });
        expectIae("REG_TIMEOUT not attempted", new Checked() { @Override public void run() { guard("REG_TIMEOUT", -1, false, false, false, "", "", null, 0L); } });
        expectIae("REG_TIMEOUT wrong exit6", new Checked() { @Override public void run() { guard("REG_TIMEOUT", 6, true, false, false, "", "", null, 0L); } });
        expectIae("REG_LOST wrong exit5", new Checked() { @Override public void run() { guard("REG_LOST", 5, true, false, false, "", "", null, 0L); } });
        expectIae("STOP_FAILED not attempted", new Checked() { @Override public void run() { guard("STOP_FAILED", -1, false, false, false, "", "", null, 0L); } });
        expectIae("STOP_FAILED wrong exit7", new Checked() { @Override public void run() { guard("STOP_FAILED", 7, true, false, false, "", "", null, 0L); } });
        expectIae("INTERRUPTED attempted wrong exit3", new Checked() { @Override public void run() { guard("INTERRUPTED", 3, true, false, false, "", "", null, 0L); } });
        expectIae("INTERRUPTED rejected exit7", new Checked() { @Override public void run() { guard("INTERRUPTED", 7, false, false, false, "", "", null, 0L); } });
        expectIae("UNKNOWN not attempted", new Checked() { @Override public void run() { guard("UNKNOWN", 1, false, false, false, "", "", null, 0L); } });
        expectIae("UNKNOWN exit0", new Checked() { @Override public void run() { guard("UNKNOWN", 0, true, false, false, "", "", null, 0L); } });
        expectIae("UNKNOWN timedOut true mismatch", new Checked() { @Override public void run() { guard("UNKNOWN", 1, true, true, false, "", "", null, 0L); } });
        expectIae("INTERNAL attempted", new Checked() { @Override public void run() { guard("INTERNAL", -1, true, false, false, "", "", null, 0L); } });
        expectIae("INTERNAL exit0", new Checked() { @Override public void run() { guard("INTERNAL", 0, false, false, false, "", "", null, 0L); } });
    }

    private static void snapshotTests() {
        OperationResult pending = LegacyNativeResultMapper.fromSnapshotFields("pending", null, false, -1, false,
                false, null, "", null, 0L);
        eq("snapshot pending state/attempt/evidence/error", pending.state + "/" + pending.attempted + "/" + pending.evidence + "/" + pending.error,
                "PENDING/false/NONE/null");
        eq("snapshot pending ok/terminal/delivered", pending.ok() + "/" + pending.isTerminal() + "/" + pending.deliveredKnown(), "false/false/false");
        eq("snapshot pending warnings empty", pending.warnings, Collections.emptyList());

        eq("snapshot running false", LegacyNativeResultMapper.fromSnapshotFields("running", null, false, -1, false, false, null, "", null, 0L).attempted, false);
        eq("snapshot running true", LegacyNativeResultMapper.fromSnapshotFields("running", null, true, -1, false, false, null, "", null, 0L).attempted, true);
        eq("snapshot running evidence NONE", LegacyNativeResultMapper.fromSnapshotFields("running", null, true, -1, false, false, null, "", null, 0L).evidence, EvidenceLevel.NONE);

        List<String> warning = Arrays.asList("notify 无 ACK", "exit=0 ...");
        OperationResult terminalOk = LegacyNativeResultMapper.fromSnapshotFields("terminal", "OK", true, 0, false,
                true, "helper 退出码 0", "[stdout] result: OK ...", warning, 538L);
        expect("snapshot terminal OK ignores deliveredKnown=true", terminalOk, OperationState.COMPLETED, true, Integer.valueOf(0),
                EvidenceLevel.PROVIDER_REPORTED, null, null, null, warning, 538L);
        OperationResult terminalSynthetic = LegacyNativeResultMapper.fromSnapshotFields("terminal", "ROUTE_NOT_READY", false, -1, false,
                false, "route 未就绪，未启动 helper", "", Collections.singletonList("未启动 helper；deliveredKnown=false"), 0L);
        expect("snapshot terminal synthetic route rejection", terminalSynthetic, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "ROUTE_NOT_READY", ErrorCategory.NOT_ADMITTED, Boolean.TRUE,
                Collections.singletonList("未启动 helper；deliveredKnown=false"), 0L);
        OperationResult terminalInternal = LegacyNativeResultMapper.fromSnapshotFields("terminal", "INTERNAL", false, -1, false,
                false, "guard 执行异常，是否启动进程无法由结果确认", "", Collections.singletonList("请检查 ps"), 42L);
        expect("snapshot terminal synthetic INTERNAL UNKNOWN", terminalInternal, OperationState.UNKNOWN, false, null, EvidenceLevel.NONE,
                "INTERNAL", ErrorCategory.INTERNAL, Boolean.FALSE, Collections.singletonList("请检查 ps"), 42L);

        expectIae("snapshot null state", new Checked() { @Override public void run() {
            LegacyNativeResultMapper.fromSnapshotFields(null, null, false, -1, false, false, null, "", null, 0L);
        } });
        expectIae("snapshot unknown state", new Checked() { @Override public void run() {
            LegacyNativeResultMapper.fromSnapshotFields("DONE", "OK", true, 0, false, false, null, "", null, 1L);
        } });
        expectIae("snapshot pending attempted true", new Checked() { @Override public void run() {
            LegacyNativeResultMapper.fromSnapshotFields("pending", null, true, -1, false, false, null, "", null, 0L);
        } });
        expectIae("snapshot terminal missing status", new Checked() { @Override public void run() {
            LegacyNativeResultMapper.fromSnapshotFields("terminal", null, false, -1, false, false, null, "", null, 0L);
        } });
        expectIae("snapshot terminal unknown status", new Checked() { @Override public void run() {
            LegacyNativeResultMapper.fromSnapshotFields("terminal", "WEIRD", true, 0, false, false, null, "", null, 1L);
        } });
    }
}
