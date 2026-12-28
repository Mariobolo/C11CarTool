package com.c11.cartool.nativepublish.execution.c11d;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.someip.C11dHelperStarter;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.PrivilegedCommandTransport;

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
import java.util.concurrent.TimeUnit;

/** P1-4 纯 JVM 自测：HelperExecutionPlan/HelperExecutionBackend 契约与 c11d 适配器等价回归。 */
public final class C11dHelperBackendSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private C11dHelperBackendSelfTest() { }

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
        if (args.length != 1) throw new IllegalArgumentException("usage: C11dHelperBackendSelfTest <report-output-path>");
        report.append("C11dHelperBackendSelfTest pure JVM; fake transport/route/clock only, no c11d/helper/Android\n");
        section("plan", new Checked() { @Override public void run() { planTests(); } });
        section("capabilities", new Checked() { @Override public void run() { capabilityTests(); } });
        section("rejections", new Checked() { @Override public void run() { rejectionTests(); } });
        section("outcomes", new Checked() { @Override public void run() { outcomeTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static final class RecordingTransport implements PrivilegedCommandTransport {
        Outcome outcome;
        String command;
        long timeoutMs;
        int calls;

        @Override public Outcome exec(String command, long timeoutMs) {
            calls++;
            this.command = command;
            this.timeoutMs = timeoutMs;
            return outcome;
        }
    }

    private static final class RouteX implements EnhancedHelperGuard.RouteState {
        int value;
        int calls;
        boolean fail;
        RouteX(int value) { this.value = value; }
        @Override public int lpSomeipRouteState() {
            calls++;
            if (fail) throw new IllegalStateException("fake route failure");
            return value;
        }
    }

    private static final class ClockX implements EnhancedHelperGuard.Clock {
        long now = 1000L;
        @Override public long nowMs() { return now; }
    }

    private static EnhancedHelperGuard.Config config() {
        try {
            return EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1).group(1)
                    .addEvent(1, "udp").value("1").reliability("udp").count(1).intervalMs(100)
                    .timeoutMs(500).stopMs(0).build();
        } catch (EnhancedHelperGuard.ValidationError e) {
            throw new IllegalStateException("test fixture config invalid", e);
        }
    }

    private static HelperExecutionPlan plan(EnhancedHelperGuard.Config c) {
        return new HelperExecutionPlan(c.argv(), c.hardTimeoutMs);
    }

    private static C11dHelperBackend backend(RecordingTransport t, EnhancedHelperGuard.RouteState r) {
        return new C11dHelperBackend(t, r, new ClockX());
    }

    private static void expectResult(String name, OperationResult r, OperationState state, boolean attempted,
                                     Integer exit, EvidenceLevel evidence, String code, ErrorCategory cat,
                                     Boolean retryable) {
        eq(name + " state", r.state, state);
        eq(name + " attempted", r.attempted, attempted);
        eq(name + " exit", r.exitCode, exit);
        eq(name + " evidence", r.evidence, evidence);
        eq(name + " errorCode", r.error == null ? null : r.error.code, code);
        eq(name + " category", r.error == null ? null : r.error.category, cat);
        eq(name + " retryable", r.error == null ? null : Boolean.valueOf(r.error.retryable), retryable);
        eq(name + " deliveredKnown", r.deliveredKnown(), false);
        eq(name + " ok", r.ok(), state == OperationState.COMPLETED);
    }

    private static void planTests() {
        List<String> src = new ArrayList<String>(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "--app", "c11test_pub"));
        HelperExecutionPlan p = new HelperExecutionPlan(src, 2600L);
        src.add("--mutated");
        eq("plan defensive argv copy", p.argv(), Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "--app", "c11test_pub"));
        eq("plan timeout", p.hardTimeoutMs(), 2600L);
        eq("plan equals", p.equals(new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "--app", "c11test_pub"), 2600L)), true);
        eq("plan hash", p.hashCode(), new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "--app", "c11test_pub"), 2600L).hashCode());
        eq("plan unequal timeout", p.equals(new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "--app", "c11test_pub"), 2601L)), false);
        eq("plan toString hides argv values", p.toString().contains("c11test_pub") || p.toString().contains("someip_pub_enhanced"), false);
        try { p.argv().add("x"); check("plan argv immutable", false); }
        catch (UnsupportedOperationException e) { check("plan argv immutable", true); }

        expectIae("plan null argv", new Checked() { @Override public void run() { new HelperExecutionPlan(null, 100L); } });
        expectIae("plan empty argv", new Checked() { @Override public void run() { new HelperExecutionPlan(Collections.<String>emptyList(), 100L); } });
        expectIae("plan null token", new Checked() { @Override public void run() { new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", null), 100L); } });
        expectIae("plan empty token", new Checked() { @Override public void run() { new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", ""), 100L); } });
        expectIae("plan NUL token", new Checked() { @Override public void run() { new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced", "a\0b"), 100L); } });
        expectIae("plan zero timeout", new Checked() { @Override public void run() { new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced"), 0L); } });
        expectIae("plan negative timeout", new Checked() { @Override public void run() { new HelperExecutionPlan(Arrays.asList("/dev/someip_enh/someip_pub_enhanced"), -1L); } });
    }

    private static void capabilityTests() {
        RecordingTransport t = new RecordingTransport();
        C11dHelperBackend b = backend(t, new RouteX(1));
        ProviderCapabilities c = b.capabilities();
        eq("capability provider id", c.providerId, "c11d-helper");
        eq("capability backend constants", C11dHelperBackend.PROVIDER_ID + "/" + C11dHelperBackend.MAX_HARD_TIMEOUT_MS + "/" + C11dHelperBackend.MIN_HARD_TIMEOUT_MS, "c11d-helper/28000/301");
        eq("capability set", c.capabilities, EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC));
        eq("capability no unverified claims", c.supports(Capability.LIBRARY_CHECK) || c.supports(Capability.LIFECYCLE_OBSERVATION) || c.supports(Capability.PEER_OBSERVATION), false);
        eq("capability timeout/domain/shared", c.maxExecutionTimeoutMs + "/" + c.requiresPrivilegedDomain + "/" + c.sharesExecutionResources, "28000/true/true");
        eq("capability declaration stable across instances", b.capabilities(), backend(new RecordingTransport(), new RouteX(1)).capabilities());
        expectIae("backend null transport", new Checked() { @Override public void run() { new C11dHelperBackend(null, new RouteX(1), new ClockX()); } });
        expectIae("backend null plan", new Checked() { @Override public void run() { new C11dHelperBackend(new RecordingTransport(), new RouteX(1), new ClockX()).execute(null); } });
    }

    private static void rejectionTests() {
        EnhancedHelperGuard.Config cfg = config();
        RecordingTransport t = new RecordingTransport();
        RouteX route = new RouteX(1);
        C11dHelperBackend b = backend(t, route);
        final HelperExecutionPlan valid = plan(cfg);

        // 超限/过小超时：在读取 route/传输前未尝试拒绝。
        for (long bad : new long[] { 1L, C11dHelperStarter.CHANNEL_DEADLINE_MARGIN_MS, C11dHelperBackend.MAX_HARD_TIMEOUT_MS + 1L }) {
            HelperExecutionPlan badPlan = new HelperExecutionPlan(valid.argv(), bad);
            OperationResult r = b.execute(badPlan);
            expectResult("timeout out of range " + bad, r, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                    "HARD_TIMEOUT_OUT_OF_RANGE", ErrorCategory.NOT_ADMITTED, Boolean.FALSE);
        }
        eq("timeout rejection never reads route or transport", route.calls + "/" + t.calls, "0/0");

        RouteX routeZero = new RouteX(0);
        OperationResult routeRejected = backend(t, routeZero).execute(valid);
        expectResult("route zero rejection", routeRejected, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "ROUTE_NOT_READY", ErrorCategory.NOT_ADMITTED, Boolean.TRUE);
        eq("route zero no transport and one route read", routeZero.calls + "/" + t.calls, "1/0");

        RouteX routeFail = new RouteX(1); routeFail.fail = true;
        OperationResult routeError = backend(t, routeFail).execute(valid);
        expectResult("route exception rejection", routeError, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "ROUTE_NOT_READY", ErrorCategory.NOT_ADMITTED, Boolean.TRUE);
        eq("route exception no transport", t.calls, 0);

        RouteX routeNull = null;
        OperationResult noRoute = backend(t, routeNull).execute(valid);
        expectResult("null route rejection", noRoute, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "ROUTE_NOT_READY", ErrorCategory.NOT_ADMITTED, Boolean.TRUE);
        eq("null route no transport", t.calls, 0);

        // 固定 helper 路径/白名单仍由 C11dHelperStarter 在执行前再校验：非法计划不触发传输。
        for (List<String> badArgv : Arrays.<List<String>>asList(
                Arrays.asList("/system/bin/sh", "-c", "id"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--allow-unverified-lib", "1"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--check-lib", "1"))) {
            OperationResult r = backend(t, new RouteX(1)).execute(new HelperExecutionPlan(badArgv, valid.hardTimeoutMs()));
            expectResult("starter rejects hostile argv " + badArgv.get(0), r, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                    "EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, Boolean.FALSE);
        }
        eq("hostile argv never calls transport", t.calls, 0);
    }

    private static void outcomeTests() {
        EnhancedHelperGuard.Config cfg = config();
        final HelperExecutionPlan valid = plan(cfg);
        eq("fixture default hardTimeout", valid.hardTimeoutMs(), 2600L);

        // 正常退出 0：最多 PROVIDER_REPORTED，Guard 的告警保留，永不 delivered。
        RecordingTransport okT = new RecordingTransport();
        okT.outcome = PrivilegedCommandTransport.Outcome.ok(false, 0, 321L, "init: returned true\n", "");
        RouteX okRoute = new RouteX(1);
        OperationResult ok = backend(okT, okRoute).execute(valid);
        expectResult("OK exit0", ok, OperationState.COMPLETED, true, Integer.valueOf(0), EvidenceLevel.PROVIDER_REPORTED, null, null, null);
        eq("OK transport/route calls", okT.calls + "/" + okRoute.calls, "1/1");
        eq("OK c11d timeout = hard - 300", okT.timeoutMs, 2300L);
        check("OK command fixed helper quoted", okT.command.startsWith("LD_LIBRARY_PATH=/dev/someip_enh:/system/lib64:/vendor/lib64 '/dev/someip_enh/someip_pub_enhanced' '--app' 'c11test_pub'"));
        check("OK Guard warnings preserved (ACK + exit0)", ok.warnings.size() == 2 && ok.warnings.toString().contains("notify 无 ACK") && ok.warnings.toString().contains("exit=0 仅表示"));
        eq("OK cannot claim delivery/lifecycle", ok.evidence + "/" + ok.deliveredKnown(), "PROVIDER_REPORTED/false");

        // helper exit5 REG_TIMEOUT -> TIMED_OUT 但保留实际退出码/Provider 自报证据。
        RecordingTransport regTimeoutT = new RecordingTransport();
        regTimeoutT.outcome = PrivilegedCommandTransport.Outcome.ok(false, EnhancedHelperGuard.EXIT_REG_TIMEOUT, 9L, "", "reg timeout");
        OperationResult regTimeout = backend(regTimeoutT, new RouteX(1)).execute(valid);
        expectResult("helper exit5 REG_TIMEOUT", regTimeout, OperationState.TIMED_OUT, true, Integer.valueOf(5), EvidenceLevel.PROVIDER_REPORTED,
                "REG_TIMEOUT", ErrorCategory.TIMED_OUT, Boolean.FALSE);
        eq("REG_TIMEOUT helper code mapped and not delivered", regTimeout.error.message, "helper 退出码 5");

        // 未知退出码 -> UNKNOWN + PROVIDER_REPORTED（仅退出报告，非业务不确定? 状态不确定）。
        RecordingTransport unknownT = new RecordingTransport();
        unknownT.outcome = PrivilegedCommandTransport.Outcome.ok(false, 127, 11L, "", "unknown exit");
        OperationResult unknown = backend(unknownT, new RouteX(1)).execute(valid);
        expectResult("helper exit127 UNKNOWN", unknown, OperationState.UNKNOWN, true, Integer.valueOf(127), EvidenceLevel.PROVIDER_REPORTED,
                "UNKNOWN", ErrorCategory.UNKNOWN, Boolean.FALSE);

        // c11d 报告 timedOut：Starter 转成 Guard 外部超时分支；保留 partial 输出证据/残留告警，不重试。
        RecordingTransport timeoutT = new RecordingTransport();
        timeoutT.outcome = PrivilegedCommandTransport.Outcome.ok(true, 124, 2300L, "partial stdout\n", "timed out");
        OperationResult timedOut = backend(timeoutT, new RouteX(1)).execute(valid);
        expectResult("c11d timeout", timedOut, OperationState.TIMED_OUT, true, null, EvidenceLevel.PROVIDER_REPORTED,
                "TIMEOUT", ErrorCategory.TIMED_OUT, Boolean.FALSE);
        check("c11d timeout warnings include residual warning", timedOut.warnings.toString().contains("残留") && timedOut.warnings.toString().contains("需检查 ps"));
        eq("c11d timeout no retry transport once", timeoutT.calls, 1);
        eq("c11d timeout still hard-300", timeoutT.timeoutMs, 2300L);

        // c11d 通道失败 -> Starter IOException -> Guard EXEC_FAILED（未确认 helper 启动，无退出码/证据）。
        RecordingTransport failT = new RecordingTransport();
        failT.outcome = PrivilegedCommandTransport.Outcome.failed("c11d token 文件缺失");
        OperationResult execFailed = backend(failT, new RouteX(1)).execute(valid);
        expectResult("channel failure EXEC_FAILED", execFailed, OperationState.FAILED, false, null, EvidenceLevel.NONE,
                "EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, Boolean.FALSE);
        check("channel failure reason names c11d", execFailed.error.message.contains("c11d 特权通道不可用/结果未知"));
        eq("channel failure transport once", failT.calls, 1);

        // 边界 hardTimeout=301 / 28000 允许（fake 成功），声明之外的 300/28001 已在上组拒绝。
        for (long edge : new long[] { C11dHelperBackend.MIN_HARD_TIMEOUT_MS, C11dHelperBackend.MAX_HARD_TIMEOUT_MS }) {
            RecordingTransport edgeT = new RecordingTransport();
            edgeT.outcome = PrivilegedCommandTransport.Outcome.ok(false, 0, 1L, "", "");
            HelperExecutionPlan edgePlan = new HelperExecutionPlan(valid.argv(), edge);
            OperationResult edgeResult = backend(edgeT, new RouteX(1)).execute(edgePlan);
            eq("edge hardTimeout accepted " + edge, edgeResult.state + "/" + edgeResult.exitCode + "/" + edgeT.timeoutMs,
                    "COMPLETED/0/" + Math.max(100L, edge - C11dHelperStarter.CHANNEL_DEADLINE_MARGIN_MS));
        }

        // Guard.runPlan 直接入口行为：null -> 未尝试 BAD_ARGS；非空计划与旧 run 相同核心。
        EnhancedHelperGuard.Guard direct = new EnhancedHelperGuard.Guard(new RouteX(1), 0L, new C11dHelperStarter(new RecordingTransport(), 2600L), new ClockX());
        EnhancedHelperGuard.Result nullPlan = direct.runPlan(null);
        eq("Guard.runPlan null -> BAD_ARGS not attempted", nullPlan.status + "/" + nullPlan.attempted + "/" + nullPlan.exitCode, "BAD_ARGS/false/-1");
    }
}
