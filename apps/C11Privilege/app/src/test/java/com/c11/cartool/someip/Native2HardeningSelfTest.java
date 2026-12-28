package com.c11.cartool.someip;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * [rc.20-hotfix] 纯 JVM 回归：native=2 特权通道启动器、argv 转义/白名单、Guard 集成、app 白名单与基数上限。
 * 不连接 c11d、不读取系统属性、不启动真实 helper；全部通过假传输/假时钟运行。
 */
public final class Native2HardeningSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private Native2HardeningSelfTest() { }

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
            System.out.println("FAIL UNCAUGHT SECTION " + name + ": " + t);
            report.append("FAIL UNCAUGHT SECTION ").append(name).append(": ").append(t).append('\n').append(sw);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[64];
        int n;
        while ((n = in.read(b)) >= 0) bos.write(b, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class FixedClock implements EnhancedHelperGuard.Clock {
        long now = 1000L;
        @Override public long nowMs() { return now; }
    }

    private static final class RouteOne implements EnhancedHelperGuard.RouteState {
        int calls;
        @Override public int lpSomeipRouteState() { calls++; return 1; }
    }

    private static final class RecordingTransport implements PrivilegedCommandTransport {
        PrivilegedCommandTransport.Outcome outcome;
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

    private static EnhancedHelperGuard.Config config() throws Exception {
        return EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1).group(1)
                .addEvent(1, "udp").value("1").reliability("udp").count(1).intervalMs(100)
                .timeoutMs(500).stopMs(0).build();
    }

    private static List<String> withFlagAndValue(List<String> base, String flag, String value) {
        List<String> out = new ArrayList<String>(base);
        out.add(flag);
        out.add(value);
        return out;
    }

    public static void main(String[] args) throws Exception {
        final String reportPath = args[0];
        System.out.println("Native2HardeningSelfTest pure JVM; fake transport only, no c11d/helper/Android");
        report.append("Native2HardeningSelfTest pure JVM; fake transport only, no c11d/helper/Android\n");
        section("command", new Checked() { @Override public void run() throws Throwable { commandTests(); } });
        section("startOutcomes", new Checked() { @Override public void run() throws Throwable { startOutcomeTests(); } });
        section("guardIntegration", new Checked() { @Override public void run() throws Throwable { guardIntegrationTests(); } });
        section("bounds", new Checked() { @Override public void run() throws Throwable { boundsTests(); } });
        System.out.println("SUMMARY passed=" + passed + " failed=" + failed);
        report.append("SUMMARY passed=").append(passed).append(" failed=").append(failed).append('\n');
        Files.write(Paths.get(reportPath), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static void commandTests() throws Exception {
        EnhancedHelperGuard.Config c = config();
        String cmd = C11dHelperStarter.buildCommand(c.argv());
        String expectedPrefix = "LD_LIBRARY_PATH=/dev/someip_enh:/system/lib64:/vendor/lib64 "
                + "'/dev/someip_enh/someip_pub_enhanced' ";
        check("command starts with fixed env and fixed quoted helper path", cmd.startsWith(expectedPrefix));
        check("command quotes every option and value", cmd.contains(" '--app' 'c11test_pub' '--service' '1' '--instance' '1' '--group' '1'"));
        check("command uses reliability/count/interval/timeout/stop", cmd.endsWith(" '--reliability' 'udp' '--count' '1' '--interval-ms' '100' '--timeout-ms' '500' '--stop-ms' '0'"));
        check("command has no --allow-unverified-lib", !cmd.contains("--allow-unverified-lib") && !cmd.contains("--check-lib"));

        EnhancedHelperGuard.Config quotes = EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1)
                .group(1).addEvent(1).value("a'b; touch /tmp/pwn # $(id) `x`").build();
        String qcmd = C11dHelperStarter.buildCommand(quotes.argv());
        check("quoted literal payload single-quote escaped", qcmd.contains("'a'\\''b; touch /tmp/pwn # $(id) `x`'"));
        check("quoted payload has no unquoted command separator", !qcmd.contains("; touch") || qcmd.contains("'a'\\''b; touch /tmp/pwn # $(id) `x`'"));

        String[][] badArgv = {
            null, new String[0]
        };
        for (String[] bad : badArgv) {
            try { C11dHelperStarter.buildCommand(bad == null ? null : Arrays.asList(bad)); check("null/empty argv rejected", false); }
            catch (IOException e) { check("null/empty argv rejected", true); }
        }
        for (List<String> bad : Arrays.<List<String>>asList(
                Arrays.asList("/system/bin/sh", "-c", "id"),
                Arrays.asList("/dev/someip_enh/../other", "--value", "1"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--check-lib", "x"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--allow-unverified-lib", "x"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--unknown", "x"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--value", "a\0b"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--value"),
                Arrays.asList(EnhancedHelperGuard.DEFAULT_HELPER_PATH, "--value", null))) {
            try { C11dHelperStarter.buildCommand(bad); check("hostile argv rejected: " + bad, false); }
            catch (IOException e) { check("hostile argv rejected: " + bad.get(0), true); }
        }
        List<String> tooMany = new ArrayList<String>();
        tooMany.add(EnhancedHelperGuard.DEFAULT_HELPER_PATH);
        for (int i = 0; i < C11dHelperStarter.MAX_ARGV_TOKENS; i++) tooMany.add("x");
        try { C11dHelperStarter.buildCommand(tooMany); check("argv token cap rejected", false); }
        catch (IOException e) { check("argv token cap rejected", true); }

        eq("channel timeout default hard 2600ms", C11dHelperStarter.channelTimeoutMs(2600L), 2300L);
        eq("channel timeout hard 10400ms", C11dHelperStarter.channelTimeoutMs(10400L), 10100L);
        eq("channel timeout native2 max 28000ms", C11dHelperStarter.channelTimeoutMs(28000L), 27700L);
        eq("channel timeout hard floor 500ms", C11dHelperStarter.channelTimeoutMs(500L), 200L);
        RecordingTransport dummy = new RecordingTransport();
        for (long bad : new long[] { Long.MIN_VALUE, 0L, 300L, 30001L }) {
            try { new C11dHelperStarter(dummy, bad); check("starter hardTimeout bounds " + bad, false); }
            catch (IllegalArgumentException e) { check("starter hardTimeout bounds " + bad, true); }
        }
        try { new C11dHelperStarter(null, 2600L); check("starter null transport rejected", false); }
        catch (IllegalArgumentException e) { check("starter null transport rejected", true); }
    }

    private static void startOutcomeTests() throws Exception {
        final List<String> argv = config().argv();
        RecordingTransport fake = new RecordingTransport();
        C11dHelperStarter starter = new C11dHelperStarter(fake, 2600L);

        fake.outcome = PrivilegedCommandTransport.Outcome.ok(false, 0, 41L, "hello\n", "oops\n");
        EnhancedHelperGuard.StartedProcess p = starter.start(argv);
        eq("ok waitFor true", p.waitFor(100L, TimeUnit.MILLISECONDS), true);
        eq("ok exit code preserved", p.exitValue(), 0);
        eq("stdout preserved", readAll(p.stdout()), "hello\n");
        eq("stderr preserved", readAll(p.stderr()), "oops\n");
        eq("transport called once", fake.calls, 1);
        eq("transport timeout is hard minus margin", fake.timeoutMs, 2300L);
        eq("transport command starts with env helper", fake.command != null && fake.command.startsWith("LD_LIBRARY_PATH=/dev/someip_enh:/system/lib64:/vendor/lib64 '/dev/someip_enh/someip_pub_enhanced'"), true);
        p.destroy(); p.destroyForcibly();
        check("destroy/force no-op tolerated", true);

        fake.outcome = PrivilegedCommandTransport.Outcome.ok(false, 5, 9L, "", "reg timeout");
        p = starter.start(argv);
        eq("nonzero exit preserved", p.waitFor(100L, TimeUnit.MILLISECONDS) + "/" + p.exitValue(), "true/5");

        fake.outcome = PrivilegedCommandTransport.Outcome.ok(true, 124, 2300L, "partial", "timed");
        p = starter.start(argv);
        eq("timedOut waitFor false", p.waitFor(100L, TimeUnit.MILLISECONDS), false);
        eq("timedOut exit 124 returned", p.exitValue(), 124);
        eq("timedOut stdout preserved", readAll(p.stdout()), "partial");
        eq("timedOut stderr preserved", readAll(p.stderr()), "timed");
        p.destroy(); p.destroyForcibly();
        check("timedOut destroy tolerated", true);

        fake.outcome = PrivilegedCommandTransport.Outcome.failed("c11d token 文件缺失");
        try { starter.start(argv); check("channel failure throws IOException", false); }
        catch (IOException e) { check("channel failure throws IOException with reason", e.getMessage().contains("c11d 特权通道不可用/结果未知") && e.getMessage().contains("token")); }
        fake.outcome = null;
        try { starter.start(argv); check("null outcome throws IOException", false); }
        catch (IOException e) { check("null outcome throws IOException", true); }
    }

    private static void guardIntegrationTests() throws Exception {
        EnhancedHelperGuard.Config cfg = config();
        RecordingTransport fake = new RecordingTransport();
        RouteOne route = new RouteOne();
        FixedClock clock = new FixedClock();

        fake.outcome = PrivilegedCommandTransport.Outcome.ok(false, 0, 30L, "init: returned true\n", "");
        EnhancedHelperGuard.Guard g = new EnhancedHelperGuard.Guard(route, 0L, new C11dHelperStarter(fake, cfg.hardTimeoutMs), clock);
        EnhancedHelperGuard.Result ok = g.run(cfg);
        eq("guard c11d OK shape", ok.status + "/" + ok.exitCode + "/" + ok.attempted + "/" + ok.timedOut + "/" + ok.deliveredKnown + "/" + ok.ok(), "OK/0/true/false/false/true");
        check("guard c11d log tail contains helper stdout", ok.logTail.contains("init: returned true"));
        eq("guard c11d route checked once and transport once", route.calls + "/" + fake.calls, "1/1");
        eq("guard recorded transport timeout below hard deadline", fake.timeoutMs < cfg.hardTimeoutMs, true);

        fake.outcome = PrivilegedCommandTransport.Outcome.ok(true, 124, 2300L, "last stdout\n", "timed out");
        EnhancedHelperGuard.Result to = g.run(cfg);
        eq("guard c11d timeout shape", to.status + "/" + to.exitCode + "/" + to.attempted + "/" + to.timedOut + "/" + to.deliveredKnown + "/" + to.ok(), "TIMEOUT/-1/true/true/false/false");
        check("guard c11d timeout keeps log tail", to.logTail.contains("last stdout") && to.logTail.contains("timed out"));
        check("guard c11d timeout warning about residual", to.warnings.toString().contains("可能残留") || to.warnings.toString().contains("未退出"));
        check("guard c11d timeout admits no real termination/possible residual",
                to.reason != null && to.reason.contains("未执行真实进程终止") && to.reason.contains("destroy 为空操作")
                        && to.warnings.toString().contains("无法确认远端 helper 已退出")
                        && to.warnings.toString().contains("可能残留") && to.warnings.toString().contains("严禁把本次结果当作强杀成功"));
        check("guard c11d timeout does not claim destroyForcibly executed", to.reason != null && !to.reason.contains("已执行 destroyForcibly"));
        eq("guard c11d timedOut did not re-run transport", fake.calls, 2);

        fake.outcome = PrivilegedCommandTransport.Outcome.failed("unauthorized");
        g = new EnhancedHelperGuard.Guard(route, 0L, new C11dHelperStarter(fake, cfg.hardTimeoutMs), clock);
        EnhancedHelperGuard.Result fail = g.run(cfg);
        eq("guard channel failure EXEC_FAILED not started", fail.status + "/" + fail.exitCode + "/" + fail.attempted + "/" + fail.timedOut + "/" + fail.ok(), "EXEC_FAILED/-1/false/false/false");
        check("guard channel failure reason identifies c11d", fail.reason != null && fail.reason.contains("启动 helper 失败") && fail.reason.contains("c11d 特权通道不可用/结果未知"));
        eq("guard channel failure transport called once", fake.calls, 3);
    }

    private static void boundsTests() throws Exception {
        EnhancedHelperGuard.Builder base = EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1)
                .addEvent(1).value("1");
        for (int i = 0; i < EnhancedHelperGuard.MAX_GROUPS; i++) base.group(i);
        EnhancedHelperGuard.Config maxGroups = base.build();
        eq("guard accepts max groups", maxGroups.groups.size(), EnhancedHelperGuard.MAX_GROUPS);

        EnhancedHelperGuard.Builder gOver = EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1).addEvent(1).value("1");
        for (int i = 0; i <= EnhancedHelperGuard.MAX_GROUPS; i++) gOver.group(i);
        try { gOver.build(); check("guard rejects too many groups", false); }
        catch (EnhancedHelperGuard.ValidationError e) { eq("too many groups field", e.field + "/" + e.getMessage().contains("最多 " + EnhancedHelperGuard.MAX_GROUPS), "group/true"); }

        EnhancedHelperGuard.Builder eBase = EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1).group(1).value("1");
        for (int i = 0; i < EnhancedHelperGuard.MAX_EVENTS; i++) eBase.addEvent(i);
        EnhancedHelperGuard.Config maxEvents = eBase.build();
        eq("guard accepts max events", maxEvents.events.size(), EnhancedHelperGuard.MAX_EVENTS);

        EnhancedHelperGuard.Builder eOver = EnhancedHelperGuard.config().app("c11test_pub").service(1).instance(1).group(1).value("1");
        for (int i = 0; i <= EnhancedHelperGuard.MAX_EVENTS; i++) eOver.addEvent(i);
        try { eOver.build(); check("guard rejects too many events", false); }
        catch (EnhancedHelperGuard.ValidationError e) { eq("too many events field", e.field + "/" + e.getMessage().contains("最多 " + EnhancedHelperGuard.MAX_EVENTS), "event/true"); }

        try { Native2Params.parse("native=2&service=1&instance=1&group=0,1,2,3,4,5,6,7,8&event=1"); check("native2 rejects >8 groups", false); }
        catch (Native2Params.ApiException e) { eq("native2 too many groups error", e.code + "/" + e.field + "/" + e.status, "1720/group/BAD_ARGS"); }
        try { Native2Params.parse("native=2&service=1&instance=1&group=1&event=0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16"); check("native2 rejects >16 events", false); }
        catch (Native2Params.ApiException e) { eq("native2 too many events error", e.code + "/" + e.field + "/" + e.status, "1720/event/BAD_ARGS"); }

        Native2Params.Request good = Native2Params.parse("native=2&service=1&instance=1&group=1&event=1");
        eq("native2 default reviewed app accepted", good.config.app, "c11test_pub");
        Native2PolicyTestSupport.gate().admit(good);
        try {
            Native2Params.Request incident = Native2Params.parse("native=2&service=1&instance=1&group=1&event=1&app=c11test_missing_config");
            Native2PolicyTestSupport.gate().admit(incident);
            check("native2 rejects incident app name", false);
        }
        catch (Native2Params.ApiException e) { eq("native2 unknown-style app error", e.code + "/" + e.field + "/" + e.status, "1721/app/APP_NOT_ALLOWED"); }
    }
}
