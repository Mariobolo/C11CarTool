package com.c11.cartool.nativepublish.compat;

import com.c11.cartool.link.MiniJson;
import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.execution.c11d.C11dHelperBackend;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.policy.PolicyDecision;
import com.c11.cartool.nativepublish.policy.PolicyEngine;
import com.c11.cartool.nativepublish.profile.NativePublishProfile;
import com.c11.cartool.nativepublish.profile.ProfileLimits;
import com.c11.cartool.nativepublish.profile.ProfileOperation;
import com.c11.cartool.nativepublish.profile.ProfileRepository;
import com.c11.cartool.nativepublish.profile.ProfileRisk;
import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.profile.Protocol;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.Native2JobManager;
import com.c11.cartool.someip.Native2Params;
import com.c11.cartool.someip.Native2PolicyTestSupport;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * ADR-010 纯 JVM 自测：Native2PolicyGate 的旧请求→PolicyRequest 映射、Policy 拒绝→旧 code/field/status
 * 全表映射、收窄 profile、M1 appName 绑定（profileId 命中≠appName 授权）、M2 unavailable() 失败域、
 * 时钟/仓库/映射故障、错误消息不回显原始输入、argv 不变，以及 fixture 限额与 Guard/后端常量的一致性。
 *
 * <p>只使用注入的固定时钟、测试 profile 主资源与内存 fake 仓库；不执行 helper、不读设备/getprop、
 * 不接触 Android/HTTP/c11d。报告只写到传入路径。</p>
 */
public final class Native2PolicyGateSelfTest {
    private static final long T0 = Native2PolicyTestSupport.POLICY_NOW_MS;
    private static final long VALID_FROM = 1798329600000L; // 2026-12-27T00:00:00Z
    private static final long VALID_UNTIL = 1829865600000L; // 2027-12-27T00:00:00Z
    /** 合法默认单发请求（service=1, instance=2, group=3, event=4，其余取 native2 默认值）。 */
    private static final String BASE = "native=2&service=1&instance=2&group=3&event=4";
    private static final String ESTIMATE_FIELD = "count/interval-ms/timeout-ms";
    private static final String MSG_EMPTY_REQUEST = "服务内部错误：请求为空";
    private static final String MSG_INTERNAL = "服务内部错误：Policy 准入失败";

    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private Native2PolicyGateSelfTest() { }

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

    private static void line(String s) {
        System.out.println(s);
        report.append(s).append('\n');
    }

    private static void section(String name, Checked body) {
        report.append("SECTION ").append(name).append('\n');
        try {
            body.run();
        } catch (Throwable t) {
            failed++;
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            String line = "FAIL UNCAUGHT SECTION " + name + ": " + t + "\n" + sw;
            System.out.println(line);
            report.append(line).append('\n');
        }
    }

    private static void expectIae(String name, Checked call) {
        try {
            call.run();
            check(name + " should throw IAE", false);
        } catch (IllegalArgumentException e) {
            check(name + " rejects with IAE", true);
        } catch (Throwable t) {
            check(name + " unexpected throwable " + t, false);
        }
    }

    // ------------------------------------------------------------------ 请求/断言辅助

    /** 以默认单发请求为底，追加 extra（以 & 开头，可为空串）。 */
    private static String q(String extra) {
        return BASE + (extra == null ? "" : extra);
    }

    private static Native2Params.Request parse(String query) throws Native2Params.ApiException {
        return Native2Params.parse(query);
    }

    private static PolicyDecision admitted(String name, Native2PolicyGate gate, String query) throws Exception {
        return admitted(name, gate, parse(query));
    }

    private static PolicyDecision admitted(String name, Native2PolicyGate gate, Native2Params.Request request) {
        try {
            PolicyDecision d = gate.admit(request);
            check(name + " admitted", d != null);
            return d;
        } catch (Native2Params.ApiException e) {
            check(name + " admitted but rejected " + e.code + "/" + e.field + "/" + e.status + "/" + e.getMessage(),
                    false);
            throw new AssertionError(e);
        }
    }

    private static Native2Params.ApiException rejected(String name, Native2PolicyGate gate, String query,
                                                       int code, String field, String status) throws Exception {
        return rejected(name, gate, parse(query), code, field, status);
    }

    private static Native2Params.ApiException rejected(String name, Native2PolicyGate gate,
                                                       Native2Params.Request request,
                                                       int code, String field, String status) {
        try {
            PolicyDecision d = gate.admit(request);
            check(name + " should reject but admitted " + d, false);
            return null;
        } catch (Native2Params.ApiException e) {
            eq(name + " code/field/status", e.code + "/" + e.field + "/" + e.status, code + "/" + field + "/" + status);
            return e;
        }
    }

    private static void expectMessage(String name, Native2Params.ApiException e, String expected) {
        eq(name + " message", e == null ? null : e.getMessage(), expected);
    }

    private static void expectNoEcho(String name, Native2Params.ApiException e, String... forbidden) {
        String msg = e == null ? "" : String.valueOf(e.getMessage());
        for (String f : forbidden) {
            check(name + " message must not echo '" + f + "' (actual=" + msg + ")", !msg.contains(f));
        }
    }

    private static String printable(String s) {
        return s == null ? "null" : s.replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }

    // ------------------------------------------------------------------ 收窄 profile 辅助（同一主资源派生）

    @SuppressWarnings("unchecked")
    private static Map<String, Object> baseProfile() throws Exception {
        List<Object> arr = (List<Object>) MiniJson.parse(Native2PolicyTestSupport.fixtureJson());
        return (Map<String, Object>) arr.get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Map<String, Object> parent, String key) {
        return (Map<String, Object>) parent.get(key);
    }

    private static Map<String, Object> range(int min, int max) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("min", Integer.valueOf(min));
        m.put("max", Integer.valueOf(max));
        return m;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** 用（收窄后的）profile 对象构造 gate：与主资源相同的组合根参数、固定时钟 T0。 */
    private static Native2PolicyGate gateWith(Map<String, Object> profile) {
        return Native2PolicyTestSupport.gateFromJson("[" + MiniJson.stringify(profile) + "]");
    }

    private static Native2PolicyGate limited(String limitKey, Object limitValue) throws Exception {
        Map<String, Object> p = baseProfile();
        obj(p, "limits").put(limitKey, limitValue);
        return gateWith(p);
    }

    private static EnhancedHelperGuard.Config baseRaw() {
        return Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
    }

    /** 旧 Config 关键字段快照，用于断言 admit 前后不变。 */
    private static String snapshot(EnhancedHelperGuard.Config c) {
        StringBuilder sb = new StringBuilder();
        sb.append(c.app).append('|').append(c.service).append('|').append(c.instance).append('|')
                .append(c.groups).append('|');
        for (EnhancedHelperGuard.EventSpec e : c.events) sb.append(e.event).append(':').append(e.protocol).append(',');
        sb.append('|').append(c.reliability).append('|').append(c.payload).append('|')
                .append(c.pulseHigh).append('|').append(c.pulseLow).append('|').append(c.pulseGapMs).append('|')
                .append(c.count).append('|').append(c.intervalMs).append('|').append(c.timeoutMs).append('|')
                .append(c.stopMs).append('|').append(c.hardTimeoutMs).append('|').append(c.checkLib).append('|')
                .append(c.pulseMode());
        return sb.toString();
    }

    // ------------------------------------------------------------------ 内存 fake 仓库（仅测试）

    /** 查询抛 RuntimeException 的仓库：模拟只读仓库后端故障（消息含敏感字样，gate 不得回显）。 */
    private static final class ThrowingRepository implements ProfileRepository {
        @Override public Optional<NativePublishProfile> findById(String profileId) {
            throw new IllegalStateException("repository backend secret=db-down");
        }
        @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
    }

    /** findById 违约返回 null 的仓库：PolicyEngine 应视为仓库故障。 */
    private static final class NullRepository implements ProfileRepository {
        @Override public Optional<NativePublishProfile> findById(String profileId) { return null; }
        @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
    }

    /** 空仓库：合法查询未命中 → UNKNOWN_PROFILE。 */
    private static final class EmptyRepository implements ProfileRepository {
        @Override public Optional<NativePublishProfile> findById(String profileId) { return Optional.empty(); }
        @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
    }

    // ------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: Native2PolicyGateSelfTest <report-output-path>");
        final String reportPath = args[0];
        line("Native2PolicyGateSelfTest pure JVM; no Android/HTTP/c11d, no device access, no helper execution");
        section("constructor", new Checked() {
            @Override public void run() throws Throwable { constructorTests(); }
        });
        section("validMapping", new Checked() {
            @Override public void run() throws Throwable { validMappingTests(); }
        });
        section("payloadBytes", new Checked() {
            @Override public void run() throws Throwable { payloadBytesTests(); }
        });
        section("eventProtocol", new Checked() {
            @Override public void run() throws Throwable { eventProtocolTests(); }
        });
        section("appGate", new Checked() {
            @Override public void run() throws Throwable { appGateTests(); }
        });
        section("operationNarrowing", new Checked() {
            @Override public void run() throws Throwable { operationNarrowingTests(); }
        });
        section("rangeMapping", new Checked() {
            @Override public void run() throws Throwable { rangeMappingTests(); }
        });
        section("hardTimeout", new Checked() {
            @Override public void run() throws Throwable { hardTimeoutTests(); }
        });
        section("faultsAndNull", new Checked() {
            @Override public void run() throws Throwable { faultTests(); }
        });
        section("noDeviceNoHelper", new Checked() {
            @Override public void run() throws Throwable { noDeviceNoHelperTests(); }
        });
        section("appNameBinding", new Checked() {
            @Override public void run() throws Throwable { appNameBindingTests(); }
        });
        section("unavailableGate", new Checked() {
            @Override public void run() throws Throwable { unavailableGateTests(); }
        });
        section("fixtureEquivalence", new Checked() {
            @Override public void run() throws Throwable { fixtureEquivalenceTests(); }
        });
        line("SUMMARY passed=" + passed + " failed=" + failed);
        Files.write(Paths.get(reportPath), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ 构造校验

    private static void constructorTests() {
        final PolicyEngine engine = Native2PolicyTestSupport.engine(Native2PolicyTestSupport.fixedClock(T0));
        expectIae("null engine", new Checked() {
            @Override public void run() {
                new Native2PolicyGate(null, ProfileTier.TEST, "native2", RuntimeEnvironment.TEST_BENCH, "c11d-helper");
            }
        });
        expectIae("null tier", new Checked() {
            @Override public void run() {
                new Native2PolicyGate(engine, null, "native2", RuntimeEnvironment.TEST_BENCH, "c11d-helper");
            }
        });
        expectIae("null callerId", new Checked() {
            @Override public void run() {
                new Native2PolicyGate(engine, ProfileTier.TEST, null, RuntimeEnvironment.TEST_BENCH, "c11d-helper");
            }
        });
        expectIae("null environment", new Checked() {
            @Override public void run() {
                new Native2PolicyGate(engine, ProfileTier.TEST, "native2", null, "c11d-helper");
            }
        });
        expectIae("null providerId", new Checked() {
            @Override public void run() {
                new Native2PolicyGate(engine, ProfileTier.TEST, "native2", RuntimeEnvironment.TEST_BENCH, null);
            }
        });

        final String[] badIds = {
                "", "Native2", "-native", "_native", ".native", "native 2", "a/b", "native2!", "native2\n",
                "a" + repeat('b', 64), "A"
        };
        for (final String id : badIds) {
            expectIae("callerId '" + printable(id) + "'", new Checked() {
                @Override public void run() {
                    new Native2PolicyGate(engine, ProfileTier.TEST, id, RuntimeEnvironment.TEST_BENCH, "c11d-helper");
                }
            });
            expectIae("providerId '" + printable(id) + "'", new Checked() {
                @Override public void run() {
                    new Native2PolicyGate(engine, ProfileTier.TEST, "native2", RuntimeEnvironment.TEST_BENCH, id);
                }
            });
        }

        final String[] goodIds = {"a", "0", "a.b", "a-b", "a_b", "c11d-helper", "native2",
                "a" + repeat('b', 63)};
        for (final String id : goodIds) {
            try {
                Native2PolicyGate g = new Native2PolicyGate(engine, ProfileTier.TEST, id,
                        RuntimeEnvironment.TEST_BENCH, id);
                check("valid callerId/providerId accepted: " + printable(id), g != null);
            } catch (RuntimeException e) {
                check("valid callerId/providerId accepted: " + printable(id) + " threw " + e, false);
            }
        }

        // 非空环境标签由构造校验；UNKNOWN 语义由 Policy 拒绝（见 appGate），不在构造期硬编码。
        Native2PolicyGate unknownEnv = new Native2PolicyGate(engine, ProfileTier.TEST, "native2",
                RuntimeEnvironment.UNKNOWN, "c11d-helper");
        check("UNKNOWN environment is a non-null gate field (rejected by Policy)", unknownEnv != null);
    }

    // ------------------------------------------------------------------ 合法映射与决策

    private static void validMappingTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();

        // 默认单发：native2 默认 udp/count=1/interval=100/timeout=8000/stop=300/payload="1"
        Native2Params.Request def = parse(BASE);
        List<String> defArgv = def.config.argv();
        List<String> argvBefore = new ArrayList<String>(defArgv);
        PolicyDecision d = gate.admit(def);
        eq("default profileId from config.app", d.profileId, "c11test_pub");
        eq("default tier from gate", d.tier, ProfileTier.TEST);
        eq("default providerId from gate", d.providerId, "c11d-helper");
        eq("default operations", d.operations, EnumSet.of(ProfileOperation.SINGLE_PUBLISH));
        eq("default requiredCapabilities", d.requiredCapabilities, EnumSet.of(Capability.SINGLE_PUBLISH));
        eq("default requiredEvidence", d.requiredEvidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("default estimatedHardTimeoutMs (8000+1*100+300+2000)", d.estimatedHardTimeoutMs, 10400L);
        eq("default decidedAtMs from injected clock", d.decidedAtMs, T0);
        eq("default argv unchanged after admit", def.config.argv(), argvBefore);
        check("default argv is same list instance", def.config.argv() == defArgv);

        // 周期单事件
        PolicyDecision periodic = admitted("periodic count=2", gate, q("&count=2"));
        eq("periodic operations", periodic.operations, EnumSet.of(ProfileOperation.PERIODIC));
        eq("periodic estimatedHardTimeoutMs (8000+2*100+300+2000)", periodic.estimatedHardTimeoutMs, 10500L);

        // 多事件（含协议覆盖与继承）
        PolicyDecision multi = admitted("multi-event", gate, q("&event=5:tcp&event=6"));
        eq("multi-event operations", multi.operations, EnumSet.of(ProfileOperation.MULTI_EVENT));
        eq("multi-event estimatedHardTimeoutMs", multi.estimatedHardTimeoutMs, 10400L);

        // 脉冲（默认 count=1；interval 默认取 pulse-gap）
        PolicyDecision pulse = admitted("pulse", gate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100"));
        eq("pulse operations", pulse.operations, EnumSet.of(ProfileOperation.PULSE));
        eq("pulse estimatedHardTimeoutMs (8000+1*100+300+2000)", pulse.estimatedHardTimeoutMs, 10400L);

        // 脉冲 + 周期
        PolicyDecision pulsePeriodic = admitted("pulse+periodic", gate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=50&interval-ms=100&count=2"));
        eq("pulse+periodic operations", pulsePeriodic.operations,
                EnumSet.of(ProfileOperation.PULSE, ProfileOperation.PERIODIC));
        eq("pulse+periodic estimatedHardTimeoutMs (8000+2*100+300+2000)",
                pulsePeriodic.estimatedHardTimeoutMs, 10500L);

        // 脉冲 + 周期 + 多事件
        PolicyDecision all = admitted("pulse+periodic+multi", gate,
                q("&event=5&pulse-high=1&pulse-low=0&pulse-gap-ms=100&count=2"));
        eq("pulse+periodic+multi operations", all.operations,
                EnumSet.of(ProfileOperation.PULSE, ProfileOperation.PERIODIC, ProfileOperation.MULTI_EVENT));

        // reliability 三种取值均可映射（测试 profile 允许 udp/tcp/both）
        admitted("reliability=udp", gate, q("&reliability=udp"));
        admitted("reliability=tcp", gate, q("&reliability=tcp"));
        admitted("reliability=both", gate, q("&reliability=both"));
        admitted("event protocol udp/tcp/both", gate, q("&event=5:udp&event=6:tcp&event=7:both"));

        // 等价边界：最大范围/最大组数/最大事件数/最长周期/最小 interval/timeout/stop
        String maxAll = "native=2&service=65535&instance=0&group=0,1,2,3,4,5,6,7"
                + "&event=0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15"
                + "&reliability=both&count=1000&interval-ms=10&timeout-ms=500&stop-ms=0&value=1";
        PolicyDecision max = admitted("max groups=8 events=16 count=1000", gate, maxAll);
        eq("max boundary estimatedHardTimeoutMs (500+1000*10+0+2000)", max.estimatedHardTimeoutMs, 12500L);
        eq("max boundary operations", max.operations,
                EnumSet.of(ProfileOperation.PERIODIC, ProfileOperation.MULTI_EVENT));

        // 载荷字节数边界：65535 ASCII 字节 / 65535 hex 字节均通过
        admitted("payload 65535 ASCII bytes", gate, q("&value=" + repeat('a', 65535)));
        admitted("payload hex 65535 bytes", gate, q("&hex=" + repeat('a', 131070)));

        // 拒绝时 argv/字段同样不变（硬超时 28001：语法层通过，Policy 拒绝）
        Native2Params.Request over = parse(q("&timeout-ms=24701&count=10&interval-ms=100&stop-ms=300"));
        List<String> overArgv = over.config.argv();
        List<String> overCopy = new ArrayList<String>(overArgv);
        String overSnapshot = snapshot(over.config);
        rejected("hard timeout keeps argv", gate, over, 1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        check("rejected request keeps same argv instance", over.config.argv() == overArgv);
        eq("rejected request argv unchanged", over.config.argv(), overCopy);
        eq("rejected request config fields unchanged", snapshot(over.config), overSnapshot);
    }

    // ------------------------------------------------------------------ payloadBytes 映射

    private static void payloadBytesTests() throws Exception {
        Native2PolicyGate gate2 = limited("maxPayloadBytes", Integer.valueOf(2));

        // 普通模式字面量：UTF-8 字节数（非 char 数）
        admitted("literal 2 ASCII bytes", gate2, q("&value=ab"));
        Native2Params.ApiException e = rejected("literal 3 ASCII bytes", gate2, q("&value=abc"),
                1720, "value", "BAD_ARGS");
        expectMessage("literal 3 ASCII bytes", e, "PAYLOAD_OUT_OF_RANGE");
        admitted("literal 2-byte UTF-8 (1 char)", gate2, q("&value=%C3%A9"));
        rejected("literal 3-byte UTF-8 euro (1 char)", gate2, q("&value=%E2%82%AC"),
                1720, "value", "BAD_ARGS");
        rejected("literal 3-byte UTF-8 CJK (1 char)", gate2, q("&value=%E4%B8%AD"),
                1720, "value", "BAD_ARGS");

        // 普通模式 hex: 前缀按 (len-4)/2 字节
        admitted("hex 1 byte", gate2, q("&hex=01"));
        admitted("hex 2 bytes", gate2, q("&hex=0102"));
        rejected("hex 3 bytes", gate2, q("&hex=010203"), 1720, "value", "BAD_ARGS");
        rejected("hex 4 bytes", gate2, q("&hex=01020304"), 1720, "value", "BAD_ARGS");

        // 脉冲模式：取 pulseHigh/pulseLow 较大字节数
        admitted("pulse high larger (2 vs 1)", gate2,
                q("&pulse-high=ab&pulse-low=a&pulse-gap-ms=50&interval-ms=100"));
        admitted("pulse low larger (1 vs 2)", gate2,
                q("&pulse-high=a&pulse-low=ab&pulse-gap-ms=50&interval-ms=100"));
        Native2Params.ApiException ph = rejected("pulse high 3 bytes", gate2,
                q("&pulse-high=abc&pulse-low=a&pulse-gap-ms=50&interval-ms=100"), 1720, "value", "BAD_ARGS");
        expectMessage("pulse high 3 bytes", ph, "PAYLOAD_OUT_OF_RANGE");
        rejected("pulse low 3 bytes", gate2,
                q("&pulse-high=a&pulse-low=abc&pulse-gap-ms=50&interval-ms=100"), 1720, "value", "BAD_ARGS");
        admitted("pulse hex high 2 bytes / low 1 byte", gate2,
                q("&pulse-high=hex:0102&pulse-low=hex:01&pulse-gap-ms=50&interval-ms=100"));
        rejected("pulse hex high 3 bytes", gate2,
                q("&pulse-high=hex:010203&pulse-low=hex:01&pulse-gap-ms=50&interval-ms=100"),
                1720, "value", "BAD_ARGS");
        rejected("pulse hex low 3 bytes", gate2,
                q("&pulse-high=hex:01&pulse-low=hex:010203&pulse-gap-ms=50&interval-ms=100"),
                1720, "value", "BAD_ARGS");
        admitted("pulse UTF-8 high 2 bytes", gate2,
                q("&pulse-high=%C3%A9&pulse-low=a&pulse-gap-ms=50&interval-ms=100"));

        // 1 字节上限：2 字节 UTF-8 必须被拒（证明按字节而非字符）
        Native2PolicyGate gate1 = limited("maxPayloadBytes", Integer.valueOf(1));
        admitted("1-byte limit literal a", gate1, q("&value=a"));
        rejected("1-byte limit rejects 2-byte UTF-8 literal", gate1, q("&value=%C3%A9"),
                1720, "value", "BAD_ARGS");
        admitted("1-byte limit pulse a/b", gate1,
                q("&pulse-high=a&pulse-low=b&pulse-gap-ms=50&interval-ms=100"));
        rejected("1-byte limit pulse 2-byte UTF-8 high", gate1,
                q("&pulse-high=%C3%A9&pulse-low=a&pulse-gap-ms=50&interval-ms=100"), 1720, "value", "BAD_ARGS");

        // 合成 Config（绕过 Guard）：脉冲模式只取 high/low，不看 payload；普通模式只看 payload
        EnhancedHelperGuard.Config pulseRaw = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "0123456789", "a", "b", 50, 1, 100, 8000, 300);
        check("synthetic pulse config reports pulseMode", pulseRaw.pulseMode());
        PolicyDecision pr = admitted("pulse ignores config.payload", gate1,
                Native2PolicyTestSupport.rawRequest(pulseRaw));
        eq("pulse ignores config.payload estimatedHardTimeoutMs", pr.estimatedHardTimeoutMs, 10400L);
        EnhancedHelperGuard.Config normalRaw = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "ab", null, null, 0, 1, 100, 8000, 300);
        check("synthetic normal config reports non-pulse", !normalRaw.pulseMode());
        rejected("normal mode uses config.payload", gate1, Native2PolicyTestSupport.rawRequest(normalRaw),
                1720, "value", "BAD_ARGS");

        // 合成奇数位 hex：gate 按 (len-4)/2 计算（Guard 已保证生产路径为偶数位）
        EnhancedHelperGuard.Config oddHex = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "hex:010", null, null, 0, 1, 100, 8000, 300);
        admitted("hex (len-4)/2 floors odd-length raw payload to 1 byte", gate1,
                Native2PolicyTestSupport.rawRequest(oddHex));
        EnhancedHelperGuard.Config evenHex = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "hex:0102", null, null, 0, 1, 100, 8000, 300);
        rejected("hex (len-4)/2 gives 2 bytes for 4 hex digits", gate1,
                Native2PolicyTestSupport.rawRequest(evenHex), 1720, "value", "BAD_ARGS");
    }

    // ------------------------------------------------------------------ 事件协议继承/覆盖与 reliability 映射

    private static void eventProtocolTests() throws Exception {
        // allowedProtocols 仅 udp：无协议事件继承全局 udp 通过；tcp 覆盖被拒；全局 tcp/both 被拒
        Map<String, Object> udpOnly = baseProfile();
        udpOnly.put("allowedProtocols", Arrays.asList("udp"));
        Native2PolicyGate udpGate = gateWith(udpOnly);
        admitted("udp-only: bare event inherits global udp", udpGate, q(null));
        admitted("udp-only: explicit event udp override", udpGate, q("&event=5:udp"));
        Native2Params.ApiException evTcp = rejected("udp-only: event tcp override", udpGate, q("&event=5:tcp"),
                1720, "event", "BAD_ARGS");
        expectMessage("udp-only: event tcp override", evTcp, "PROTOCOL_NOT_ALLOWED");
        Native2Params.ApiException relTcp = rejected("udp-only: reliability tcp", udpGate, q("&reliability=tcp"),
                1720, "reliability", "BAD_ARGS");
        expectMessage("udp-only: reliability tcp", relTcp, "PROTOCOL_NOT_ALLOWED");
        rejected("udp-only: reliability both", udpGate, q("&reliability=both"), 1720, "reliability", "BAD_ARGS");
        rejected("udp-only: second event tcp override", udpGate, q("&event=5:tcp"), 1720, "event", "BAD_ARGS");

        // allowedProtocols 仅 tcp：裸事件 protocol 必须保持 null（继承全局 tcp）才能通过；
        // 若被错误映射成 udp 默认值则会被拒绝。
        Map<String, Object> tcpOnly = baseProfile();
        tcpOnly.put("allowedProtocols", Arrays.asList("tcp"));
        Native2PolicyGate tcpGate = gateWith(tcpOnly);
        admitted("tcp-only: bare event inherits global tcp (protocol stays null)", tcpGate,
                q("&reliability=tcp"));
        Native2Params.ApiException overrideUdp = rejected("tcp-only: event udp override", tcpGate,
                q("&reliability=tcp&event=5:udp"), 1720, "event", "BAD_ARGS");
        expectMessage("tcp-only: event udp override", overrideUdp, "PROTOCOL_NOT_ALLOWED");
        Native2Params.ApiException relUdp = rejected("tcp-only: reliability udp", tcpGate, q("&reliability=udp"),
                1720, "reliability", "BAD_ARGS");
        expectMessage("tcp-only: reliability udp", relUdp, "PROTOCOL_NOT_ALLOWED");

        // allowedProtocols udp+tcp：混合覆盖与继承均可；both 被拒
        Map<String, Object> udpTcp = baseProfile();
        udpTcp.put("allowedProtocols", Arrays.asList("udp", "tcp"));
        Native2PolicyGate mixedGate = gateWith(udpTcp);
        PolicyDecision mixed = admitted("udp+tcp: mixed override and inherit", mixedGate,
                q("&reliability=udp&event=5:tcp&event=6"));
        eq("udp+tcp mixed operations", mixed.operations, EnumSet.of(ProfileOperation.MULTI_EVENT));
        rejected("udp+tcp: both not allowed", mixedGate, q("&reliability=both"),
                1720, "reliability", "BAD_ARGS");
        rejected("udp+tcp: event both override not allowed", mixedGate, q("&event=5:both"),
                1720, "event", "BAD_ARGS");

        // 默认测试 profile 允许 udp/tcp/both：继承与覆盖均通过
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();
        admitted("default profile: reliability tcp with bare event", gate, q("&reliability=tcp"));
        admitted("default profile: reliability both with tcp override", gate,
                q("&reliability=both&event=5:tcp&event=6:udp"));
    }

    // ------------------------------------------------------------------ 1721/app/APP_NOT_ALLOWED 组（不存在的 profile 与全部授权维度）

    private static void appGateTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();

        // 未注册 app（c11test_ 前缀/格式合法，语法层通过）：UNKNOWN_PROFILE，不回显原始输入
        String unknownApp = "c11test_unregistered_secret_app";
        Native2Params.Request unknown = parse(BASE + "&app=" + unknownApp);
        eq("unknown app reaches gate with app in config", unknown.config.app, unknownApp);
        Native2Params.ApiException e = rejected("unknown app", gate, unknown, 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("unknown app", e, "UNKNOWN_PROFILE");
        expectNoEcho("unknown app", e, unknownApp, "c11test_unregistered", "secret");

        // 空仓库（合法查询未命中）同样映射 UNKNOWN_PROFILE
        Native2PolicyGate emptyRepoGate = Native2PolicyTestSupport.gate(new EmptyRepository(),
                Native2PolicyTestSupport.fixedClock(T0));
        Native2Params.ApiException emptyE = rejected("empty repository", emptyRepoGate, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("empty repository", emptyE, "UNKNOWN_PROFILE");

        // TIER_MISMATCH：组合根显式传入 PRODUCTION 层请求 TEST profile
        PolicyEngine engine = Native2PolicyTestSupport.engine(Native2PolicyTestSupport.fixedClock(T0));
        Native2PolicyGate prodTier = new Native2PolicyGate(engine, ProfileTier.PRODUCTION, "native2",
                RuntimeEnvironment.TEST_BENCH, "c11d-helper");
        Native2Params.ApiException tierE = rejected("tier mismatch", prodTier, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("tier mismatch", tierE, "TIER_MISMATCH");
        expectNoEcho("tier mismatch", tierE, "c11test_pub", "PRODUCTION");

        // 有效期：validFrom 前 1ms → PROFILE_NOT_YET_VALID；validFrom 当刻 → 通过；validUntil 前 1ms → 通过；
        // validUntil 当刻 → PROFILE_EXPIRED
        Native2Params.ApiException notYet = rejected("profile not yet valid", Native2PolicyTestSupport.gate(
                Native2PolicyTestSupport.fixedClock(VALID_FROM - 1L)), parse(BASE), 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("profile not yet valid", notYet, "PROFILE_NOT_YET_VALID");
        PolicyDecision atFrom = admitted("validFrom boundary accepted", Native2PolicyTestSupport.gate(
                Native2PolicyTestSupport.fixedClock(VALID_FROM)), parse(BASE));
        eq("validFrom boundary decidedAtMs", atFrom.decidedAtMs, VALID_FROM);
        admitted("validUntil-1 boundary accepted", Native2PolicyTestSupport.gate(
                Native2PolicyTestSupport.fixedClock(VALID_UNTIL - 1L)), parse(BASE));
        Native2Params.ApiException expired = rejected("profile expired", Native2PolicyTestSupport.gate(
                Native2PolicyTestSupport.fixedClock(VALID_UNTIL)), parse(BASE), 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("profile expired", expired, "PROFILE_EXPIRED");

        // 审批：PENDING / REVOKED → APPROVAL_NOT_APPROVED
        Map<String, Object> pending = baseProfile();
        pending.put("approval", mapOf("status", "PENDING"));
        Native2Params.ApiException pendingE = rejected("approval pending", gateWith(pending), parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("approval pending", pendingE, "APPROVAL_NOT_APPROVED");
        Map<String, Object> revoked = baseProfile();
        revoked.put("approval", mapOf("status", "REVOKED"));
        Native2Params.ApiException revokedE = rejected("approval revoked", gateWith(revoked), parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("approval revoked", revokedE, "APPROVAL_NOT_APPROVED");

        // 审批未生效：approvedAtMs 晚于当前时钟
        Map<String, Object> notYetApproved = baseProfile();
        notYetApproved.put("approval", mapOf("status", "APPROVED", "approvedBy", "test-fixture",
                "approvedAtMs", Long.valueOf(T0 + 1L), "expiresAtMs", Long.valueOf(VALID_UNTIL)));
        Native2Params.ApiException apprNotYet = rejected("approval not yet valid", gateWith(notYetApproved),
                parse(BASE), 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("approval not yet valid", apprNotYet, "APPROVAL_NOT_YET_VALID");

        // 审批过期：expiresAtMs == now（now >= expiresAtMs）
        Map<String, Object> apprExpired = baseProfile();
        apprExpired.put("approval", mapOf("status", "APPROVED", "approvedBy", "test-fixture",
                "approvedAtMs", Long.valueOf(VALID_FROM), "expiresAtMs", Long.valueOf(T0)));
        Native2Params.ApiException apprExpiredE = rejected("approval expired", gateWith(apprExpired), parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("approval expired", apprExpiredE, "APPROVAL_EXPIRED");

        // 调用方/环境/Provider 取自 gate 字段，且消息不回显原始输入
        String evilCaller = "evil-caller-x";
        Native2PolicyGate callerGate = new Native2PolicyGate(engine, ProfileTier.TEST, evilCaller,
                RuntimeEnvironment.TEST_BENCH, "c11d-helper");
        Native2Params.ApiException callerE = rejected("caller not allowed", callerGate, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("caller not allowed", callerE, "CALLER_NOT_ALLOWED");
        expectNoEcho("caller not allowed", callerE, evilCaller, "evil-caller");

        Native2PolicyGate movingGate = new Native2PolicyGate(engine, ProfileTier.TEST, "native2",
                RuntimeEnvironment.VEHICLE_MOVING, "c11d-helper");
        Native2Params.ApiException movingE = rejected("environment moving", movingGate, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("environment moving", movingE, "ENVIRONMENT_NOT_ALLOWED");
        expectNoEcho("environment moving", movingE, "VEHICLE_MOVING");

        Native2PolicyGate unknownEnvGate = new Native2PolicyGate(engine, ProfileTier.TEST, "native2",
                RuntimeEnvironment.UNKNOWN, "c11d-helper");
        Native2Params.ApiException unknownEnvE = rejected("environment unknown", unknownEnvGate, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("environment unknown", unknownEnvE, "ENVIRONMENT_NOT_ALLOWED");
        expectNoEcho("environment unknown", unknownEnvE, "UNKNOWN");

        String evilProvider = "evil-provider-x";
        Native2PolicyGate providerGate = new Native2PolicyGate(engine, ProfileTier.TEST, "native2",
                RuntimeEnvironment.TEST_BENCH, evilProvider);
        Native2Params.ApiException providerE = rejected("provider not allowed", providerGate, parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("provider not allowed", providerE, "PROVIDER_NOT_ALLOWED");
        expectNoEcho("provider not allowed", providerE, evilProvider, "evil-provider");

        // 允许的其它环境（VEHICLE_PARKED）在测试 profile 中允许
        Native2PolicyGate parkedGate = new Native2PolicyGate(engine, ProfileTier.TEST, "native2",
                RuntimeEnvironment.VEHICLE_PARKED, "c11d-helper");
        PolicyDecision parked = admitted("environment parked allowed by profile", parkedGate, parse(BASE));
        eq("parked decision tier", parked.tier, ProfileTier.TEST);

        // EVIDENCE_UNSUPPORTED：requiredEvidence=EFFECT_VERIFIED
        Map<String, Object> effectVerified = baseProfile();
        effectVerified.put("requiredEvidence", "EFFECT_VERIFIED");
        Native2Params.ApiException evidenceE = rejected("evidence unsupported", gateWith(effectVerified), parse(BASE),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("evidence unsupported", evidenceE, "EVIDENCE_UNSUPPORTED");
    }

    // ------------------------------------------------------------------ Policy 收窄 allowedOperations → 1720/action

    private static void operationNarrowingTests() throws Exception {
        Map<String, Object> singleOnly = baseProfile();
        singleOnly.put("allowedOperations", Arrays.asList("SINGLE_PUBLISH"));
        Native2PolicyGate gate = gateWith(singleOnly);

        PolicyDecision ok = admitted("single-only: default single publish", gate, q(null));
        eq("single-only accepted operations", ok.operations, EnumSet.of(ProfileOperation.SINGLE_PUBLISH));

        Native2Params.ApiException periodic = rejected("single-only: count=2 rejected", gate, q("&count=2"),
                1720, "action", "BAD_ARGS");
        expectMessage("single-only: count=2 rejected", periodic, "PERIODIC");

        Native2Params.ApiException multi = rejected("single-only: multi-event rejected", gate, q("&event=5"),
                1720, "action", "BAD_ARGS");
        expectMessage("single-only: multi-event rejected", multi, "MULTI_EVENT");

        Native2Params.ApiException pulse = rejected("single-only: pulse rejected", gate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100"), 1720, "action", "BAD_ARGS");
        expectMessage("single-only: pulse rejected", pulse, "PULSE");

        // 仅 PULSE：默认单发被拒，message 为安全操作名
        Map<String, Object> pulseOnly = baseProfile();
        pulseOnly.put("allowedOperations", Arrays.asList("PULSE"));
        Native2PolicyGate pulseGate = gateWith(pulseOnly);
        Native2Params.ApiException single = rejected("pulse-only: single publish rejected", pulseGate, q(null),
                1720, "action", "BAD_ARGS");
        expectMessage("pulse-only: single publish rejected", single, "SINGLE_PUBLISH");
        admitted("pulse-only: pulse accepted", pulseGate, q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100"));

        // 仅 PERIODIC：count=2 通过，count=1 单发被拒
        Map<String, Object> periodicOnly = baseProfile();
        periodicOnly.put("allowedOperations", Arrays.asList("PERIODIC"));
        Native2PolicyGate periodicGate = gateWith(periodicOnly);
        admitted("periodic-only: count=2 accepted", periodicGate, q("&count=2"));
        Native2Params.ApiException single2 = rejected("periodic-only: single publish rejected", periodicGate, q(null),
                1720, "action", "BAD_ARGS");
        expectMessage("periodic-only: single publish rejected", single2, "SINGLE_PUBLISH");
    }

    // ------------------------------------------------------------------ 范围/数量/时序字段 → 1720 各自旧字段

    private static void rangeMappingTests() throws Exception {
        // service / instance
        Map<String, Object> service = baseProfile();
        service.put("serviceRange", range(5, 10));
        Native2PolicyGate serviceGate = gateWith(service);
        Native2Params.ApiException se = rejected("service out of range", serviceGate, q(null),
                1720, "service", "BAD_ARGS");
        expectMessage("service out of range", se, "SERVICE_OUT_OF_RANGE");
        admitted("service lower bound accepted", serviceGate, "native=2&service=5&instance=2&group=3&event=4");
        admitted("service upper bound accepted", serviceGate, "native=2&service=10&instance=2&group=3&event=4");
        rejected("service above range", serviceGate, "native=2&service=11&instance=2&group=3&event=4",
                1720, "service", "BAD_ARGS");

        Map<String, Object> instance = baseProfile();
        instance.put("instanceRange", range(5, 10));
        Native2PolicyGate instanceGate = gateWith(instance);
        Native2Params.ApiException ie = rejected("instance out of range", instanceGate, q(null),
                1720, "instance", "BAD_ARGS");
        expectMessage("instance out of range", ie, "INSTANCE_OUT_OF_RANGE");
        admitted("instance lower bound accepted", instanceGate, "native=2&service=1&instance=5&group=3&event=4");

        // groups：数量/范围（收窄 maxGroups 与 groupRanges）
        Native2PolicyGate maxGroupsGate = limited("maxGroups", Integer.valueOf(1));
        Native2Params.ApiException mg = rejected("too many groups (maxGroups=1)", maxGroupsGate, q("&group=4"),
                1720, "group", "BAD_ARGS");
        expectMessage("too many groups (maxGroups=1)", mg, "TOO_MANY_GROUPS");
        admitted("groups within maxGroups=1 accepted", maxGroupsGate, q(null));

        Native2PolicyGate maxGroups2Gate = limited("maxGroups", Integer.valueOf(2));
        Native2Params.ApiException mg2 = rejected("too many groups (maxGroups=2)", maxGroups2Gate, q("&group=4,5"),
                1720, "group", "BAD_ARGS");
        expectMessage("too many groups (maxGroups=2)", mg2, "TOO_MANY_GROUPS");
        admitted("2 groups within maxGroups=2 accepted", maxGroups2Gate, q("&group=4"));

        Map<String, Object> groups = baseProfile();
        groups.put("groupRanges", Collections.singletonList(range(10, 20)));
        Native2PolicyGate groupRangeGate = gateWith(groups);
        Native2Params.ApiException gr = rejected("group out of range", groupRangeGate, q(null),
                1720, "group", "BAD_ARGS");
        expectMessage("group out of range", gr, "GROUP_OUT_OF_RANGE");
        admitted("group within narrowed range accepted", groupRangeGate,
                "native=2&service=1&instance=2&group=10&event=4");

        // events：数量/范围（收窄 maxEvents 与 eventRanges）
        Native2PolicyGate maxEventsGate = limited("maxEvents", Integer.valueOf(1));
        Native2Params.ApiException me = rejected("too many events (maxEvents=1)", maxEventsGate, q("&event=5"),
                1720, "event", "BAD_ARGS");
        expectMessage("too many events (maxEvents=1)", me, "TOO_MANY_EVENTS");
        admitted("events within maxEvents=1 accepted", maxEventsGate, q(null));

        Map<String, Object> events = baseProfile();
        events.put("eventRanges", Collections.singletonList(range(10, 20)));
        Native2PolicyGate eventRangeGate = gateWith(events);
        Native2Params.ApiException er = rejected("event out of range", eventRangeGate, q(null),
                1720, "event", "BAD_ARGS");
        expectMessage("event out of range", er, "EVENT_OUT_OF_RANGE");
        admitted("event within narrowed range accepted", eventRangeGate,
                "native=2&service=1&instance=2&group=3&event=10");

        // 合成旧 Config（绕过 Guard 语法层）：空 groups / 空 events 由 Policy 拒绝并映射旧字段
        EnhancedHelperGuard.Config noGroups = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.<Integer>emptyList(),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();
        Native2Params.ApiException grq = rejected("synthetic empty groups", gate,
                Native2PolicyTestSupport.rawRequest(noGroups), 1720, "group", "BAD_ARGS");
        expectMessage("synthetic empty groups", grq, "GROUPS_REQUIRED");

        EnhancedHelperGuard.Config noEvents = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.<EnhancedHelperGuard.EventSpec>emptyList(),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException evr = rejected("synthetic empty events", gate,
                Native2PolicyTestSupport.rawRequest(noEvents), 1720, "event", "BAD_ARGS");
        expectMessage("synthetic empty events", evr, "EVENTS_REQUIRED");

        // count / interval / timeout / stop
        Native2PolicyGate countGate = limited("count", range(1, 2));
        Native2Params.ApiException ce = rejected("count out of range", countGate, q("&count=3"),
                1720, "count", "BAD_ARGS");
        expectMessage("count out of range", ce, "COUNT_OUT_OF_RANGE");
        admitted("count upper bound accepted", countGate, q("&count=2"));

        Native2PolicyGate intervalGate = limited("intervalMs", range(100, 200));
        Native2Params.ApiException inte = rejected("interval out of range", intervalGate, q("&interval-ms=10"),
                1720, "interval-ms", "BAD_ARGS");
        expectMessage("interval out of range", inte, "INTERVAL_OUT_OF_RANGE");
        admitted("interval lower bound accepted", intervalGate, q("&interval-ms=100"));

        Native2PolicyGate timeoutGate = limited("timeoutMs", range(1000, 2000));
        Native2Params.ApiException te = rejected("timeout out of range", timeoutGate, q("&timeout-ms=500"),
                1720, "timeout-ms", "BAD_ARGS");
        expectMessage("timeout out of range", te, "TIMEOUT_OUT_OF_RANGE");
        admitted("timeout lower bound accepted", timeoutGate, q("&timeout-ms=1000"));

        Native2PolicyGate stopGate = limited("stopMs", range(100, 200));
        Native2Params.ApiException stope = rejected("stop out of range", stopGate, q("&stop-ms=0"),
                1720, "stop-ms", "BAD_ARGS");
        expectMessage("stop out of range", stope, "STOP_OUT_OF_RANGE");
        admitted("stop lower bound accepted", stopGate, q("&stop-ms=100"));

        // pulse gap 范围（收窄 pulseGapMs）
        Native2PolicyGate gapGate = limited("pulseGapMs", range(100, 200));
        Native2Params.ApiException pe = rejected("pulse gap out of range", gapGate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=50&interval-ms=100"), 1720, "pulse-gap-ms", "BAD_ARGS");
        expectMessage("pulse gap out of range", pe, "PULSE_GAP_OUT_OF_RANGE");
        admitted("pulse gap lower bound accepted", gapGate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100&interval-ms=100"));

        // pulse gap > interval：Guard 语法层已先拒绝，这里用合成 Config 覆盖 Policy 分支映射
        EnhancedHelperGuard.Config gapOverInterval = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", null, "1", "0", 200, 1, 100, 8000, 300);
        Native2Params.ApiException gei = rejected("pulse gap exceeds interval", gate,
                Native2PolicyTestSupport.rawRequest(gapOverInterval), 1720, "interval-ms", "BAD_ARGS");
        expectMessage("pulse gap exceeds interval", gei, "PULSE_GAP_EXCEEDS_INTERVAL");

        // 语法层先拒绝的非法值不经过 gate，保持原 1720/1721 形状（未注册白名单由 Policy 接管，其余语法护栏仍在）
        try {
            Native2Params.parse(q("&interval-ms=9"));
            check("syntax layer rejects interval-ms=9", false);
        } catch (Native2Params.ApiException e) {
            eq("syntax layer rejects interval-ms=9", e.code + "/" + e.field + "/" + e.status,
                    "1720/interval-ms/BAD_ARGS");
        }
        try {
            Native2Params.parse("native=2&service=1&instance=2&group=3&event=4&app=system_app");
            check("syntax layer rejects non-c11test_ app", false);
        } catch (Native2Params.ApiException e) {
            eq("syntax layer rejects non-c11test_ app", e.code + "/" + e.field + "/" + e.status,
                    "1721/app/APP_NOT_ALLOWED");
        }
    }

    // ------------------------------------------------------------------ 硬超时 → 1724/旧字段/ESTIMATE_TOO_LONG

    private static void hardTimeoutTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();

        // 边界 28000 通过；28001 由 Policy 拒绝并映射旧字段
        PolicyDecision exact = admitted("estimate exactly 28000 accepted", gate,
                q("&timeout-ms=24700&count=10&interval-ms=100&stop-ms=300"));
        eq("exact 28000 decision estimate", exact.estimatedHardTimeoutMs, 28000L);

        Native2Params.ApiException e = rejected("estimate 28001 by timeout", gate,
                q("&timeout-ms=24701&count=10&interval-ms=100&stop-ms=300"),
                1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        expectMessage("estimate 28001 by timeout", e, "MAX_28000");
        expectNoEcho("estimate 28001 by timeout", e, "24701", "c11test_pub");

        Native2Params.ApiException byCount = rejected("estimate 28001 by count", gate,
                q("&timeout-ms=24700&count=11&interval-ms=100&stop-ms=300"),
                1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        expectMessage("estimate 28001 by count", byCount, "MAX_28000");

        Native2Params.ApiException byStop = rejected("estimate 28001 by stop", gate,
                q("&timeout-ms=24700&count=10&interval-ms=100&stop-ms=301"),
                1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        expectMessage("estimate 28001 by stop", byStop, "MAX_28000");

        Native2Params.ApiException pulseOver = rejected("pulse estimate 28001", gate,
                q("&pulse-high=1&pulse-low=0&pulse-gap-ms=5000&timeout-ms=2500&count=4&interval-ms=5000&stop-ms=3501"),
                1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        expectMessage("pulse estimate 28001", pulseOver, "MAX_28000");

        // 收窄 maxHardTimeoutMs：上限来自 profile 数据，而非代码常量
        Native2PolicyGate gate10400 = limited("maxHardTimeoutMs", Long.valueOf(10400L));
        PolicyDecision exactNarrow = admitted("narrowed maxHardTimeoutMs=10400 exact accepted", gate10400, q(null));
        eq("narrowed exact decision estimate", exactNarrow.estimatedHardTimeoutMs, 10400L);

        Native2PolicyGate gate10399 = limited("maxHardTimeoutMs", Long.valueOf(10399L));
        Native2Params.ApiException narrowE = rejected("narrowed maxHardTimeoutMs=10399 rejected", gate10399, q(null),
                1724, ESTIMATE_FIELD, "ESTIMATE_TOO_LONG");
        expectMessage("narrowed maxHardTimeoutMs=10399 rejected", narrowE, "MAX_10399");
    }

    // ------------------------------------------------------------------ 故障与空请求

    private static void faultTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();

        // null request / null config → 1725/request/INTERNAL（与 Native2JobManager 一致的安全消息）
        Native2Params.ApiException nullReq = rejected("null request", gate,
                (Native2Params.Request) null, 1725, "request", "INTERNAL");
        expectMessage("null request", nullReq, MSG_EMPTY_REQUEST);
        eq("null request uses Native2JobManager.ST_INTERNAL", nullReq.status, Native2JobManager.ST_INTERNAL);
        Native2Params.ApiException nullCfg = rejected("null config request", gate,
                Native2PolicyTestSupport.rawRequest(null), 1725, "request", "INTERNAL");
        expectMessage("null config request", nullCfg, MSG_EMPTY_REQUEST);

        // 时钟故障：抛异常 / 负值 → CLOCK_UNAVAILABLE → 1725/service/INTERNAL，不回显时钟异常信息
        JobClock brokenClock = new JobClock() {
            @Override public long nowMs() { throw new IllegalStateException("clock secret=hw-fault"); }
        };
        Native2Params.ApiException clockE = rejected("throwing clock", Native2PolicyTestSupport.gate(brokenClock),
                parse(BASE), 1725, "service", "INTERNAL");
        expectMessage("throwing clock", clockE, "CLOCK_UNAVAILABLE");
        expectNoEcho("throwing clock", clockE, "clock secret", "hw-fault");

        Native2Params.ApiException negClockE = rejected("negative clock",
                Native2PolicyTestSupport.gate(Native2PolicyTestSupport.fixedClock(-1L)), parse(BASE),
                1725, "service", "INTERNAL");
        expectMessage("negative clock", negClockE, "CLOCK_UNAVAILABLE");

        // 仓库故障：findById 抛 RuntimeException / 违约返回 null → PROFILE_REPOSITORY_FAILURE → 1725/service/INTERNAL
        JobClock clock = Native2PolicyTestSupport.fixedClock(T0);
        Native2Params.ApiException repoE = rejected("throwing repository",
                Native2PolicyTestSupport.gate(new ThrowingRepository(), clock), parse(BASE),
                1725, "service", "INTERNAL");
        expectMessage("throwing repository", repoE, "PROFILE_REPOSITORY_FAILURE");
        expectNoEcho("throwing repository", repoE, "repository backend", "secret", "db-down");

        Native2Params.ApiException nullRepoE = rejected("null-returning repository",
                Native2PolicyTestSupport.gate(new NullRepository(), clock), parse(BASE),
                1725, "service", "INTERNAL");
        expectMessage("null-returning repository", nullRepoE, "PROFILE_REPOSITORY_FAILURE");

        // 映射异常（builder/协议映射 IAE）→ 1725/service/INTERNAL，不泄漏原始输入
        EnhancedHelperGuard.Config badReliability = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "bogus-secret-reliability", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException mapRel = rejected("mapping invalid reliability", gate,
                Native2PolicyTestSupport.rawRequest(badReliability), 1725, "service", "INTERNAL");
        expectMessage("mapping invalid reliability", mapRel, MSG_INTERNAL);
        expectNoEcho("mapping invalid reliability", mapRel, "bogus-secret-reliability", "bogus");

        EnhancedHelperGuard.Config badEventProtocol = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4, "quic-secret")),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException mapEv = rejected("mapping invalid event protocol", gate,
                Native2PolicyTestSupport.rawRequest(badEventProtocol), 1725, "service", "INTERNAL");
        expectMessage("mapping invalid event protocol", mapEv, MSG_INTERNAL);
        expectNoEcho("mapping invalid event protocol", mapEv, "quic-secret", "quic");

        EnhancedHelperGuard.Config nullEvents = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)), null,
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException mapNullEvents = rejected("mapping null events", gate,
                Native2PolicyTestSupport.rawRequest(nullEvents), 1725, "service", "INTERNAL");
        expectMessage("mapping null events", mapNullEvents, MSG_INTERNAL);

        // builder IAE：app 为 null/空 → profileId 校验失败 → 1725/service/INTERNAL
        EnhancedHelperGuard.Config nullApp = Native2PolicyTestSupport.rawConfig(null, 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException mapNullApp = rejected("mapping null app (builder IAE)", gate,
                Native2PolicyTestSupport.rawRequest(nullApp), 1725, "service", "INTERNAL");
        expectMessage("mapping null app (builder IAE)", mapNullApp, MSG_INTERNAL);

        EnhancedHelperGuard.Config emptyApp = Native2PolicyTestSupport.rawConfig("", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "udp", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException mapEmptyApp = rejected("mapping empty app (builder IAE)", gate,
                Native2PolicyTestSupport.rawRequest(emptyApp), 1725, "service", "INTERNAL");
        expectMessage("mapping empty app (builder IAE)", mapEmptyApp, MSG_INTERNAL);
    }

    // ------------------------------------------------------------------ 不读设备/不执行 helper/不改 argv

    private static void noDeviceNoHelperTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();

        // 合成 Config：argv 为空、hardTimeoutMs=0，仍被 Policy 接受 → gate 不依赖 argv/hardTimeoutMs 做映射
        EnhancedHelperGuard.Config raw = baseRaw();
        eq("synthetic raw argv is empty", raw.argv().isEmpty(), true);
        eq("synthetic raw hardTimeoutMs is 0", raw.hardTimeoutMs, 0L);
        Native2Params.Request rawReq = Native2PolicyTestSupport.rawRequest(raw);
        eq("synthetic request hardTimeoutMs is 0", rawReq.hardTimeoutMs, 0L);
        PolicyDecision rawDecision = admitted("gate admits raw config with empty argv", gate, rawReq);
        eq("raw decision estimate derived from config timing", rawDecision.estimatedHardTimeoutMs, 10400L);
        eq("raw request argv untouched", raw.argv().isEmpty(), true);
        eq("raw request hardTimeoutMs untouched", rawReq.hardTimeoutMs, 0L);

        // 真实解析请求：admit 前后 argv 同一实例、内容与 config 字段不变
        Native2Params.Request req = parse(q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100&interval-ms=100&count=2"));
        List<String> argv = req.config.argv();
        List<String> copy = new ArrayList<String>(argv);
        String before = snapshot(req.config);
        long hardBefore = req.hardTimeoutMs;
        PolicyDecision d = gate.admit(req);
        eq("pulse+periodic decision estimate", d.estimatedHardTimeoutMs, 10500L);
        check("admitted request keeps same argv instance", req.config.argv() == argv);
        eq("admitted request argv unchanged", req.config.argv(), copy);
        eq("admitted request config fields unchanged", snapshot(req.config), before);
        eq("admitted request hardTimeoutMs unchanged", req.hardTimeoutMs, hardBefore);

        // 多事件 + 协议覆盖：admit 前后 argv 不变
        Native2Params.Request multi = parse(q("&event=5:tcp&event=6&reliability=both&hex=0aFF"));
        List<String> multiArgv = multi.config.argv();
        List<String> multiCopy = new ArrayList<String>(multiArgv);
        String multiBefore = snapshot(multi.config);
        admitted("multi-event hex request", gate, multi);
        check("multi-event keeps same argv instance", multi.config.argv() == multiArgv);
        eq("multi-event argv unchanged", multi.config.argv(), multiCopy);
        eq("multi-event config fields unchanged", snapshot(multi.config), multiBefore);

        // 拒绝路径同样不触碰 argv（收窄 profile 拒绝）
        Map<String, Object> singleOnly = baseProfile();
        singleOnly.put("allowedOperations", Arrays.asList("SINGLE_PUBLISH"));
        Native2PolicyGate narrowed = gateWith(singleOnly);
        Native2Params.Request pulseReq = parse(q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100"));
        List<String> pArgv = pulseReq.config.argv();
        List<String> pCopy = new ArrayList<String>(pArgv);
        String pBefore = snapshot(pulseReq.config);
        rejected("narrowed gate rejects pulse", narrowed, pulseReq, 1720, "action", "BAD_ARGS");
        check("rejected pulse keeps same argv instance", pulseReq.config.argv() == pArgv);
        eq("rejected pulse argv unchanged", pulseReq.config.argv(), pCopy);
        eq("rejected pulse config fields unchanged", snapshot(pulseReq.config), pBefore);
    }

    // ------------------------------------------------------------------ M1：profileId 命中 ≠ appName 授权

    private static void appNameBindingTests() throws Exception {
        // 收窄 profile：id=c11test_lab 但 appName 仍为 c11test_pub；请求 app=c11test_lab 命中 profileId，
        // 但该 profile 授权的 appName 是 c11test_pub → 必须 APP_NAME_MISMATCH，不能仅凭 profileId 放行。
        Map<String, Object> labProfile = baseProfile();
        labProfile.put("id", "c11test_lab");
        Native2PolicyGate labGate = gateWith(labProfile);
        Native2Params.Request labReq = parse(BASE + "&app=c11test_lab");
        eq("lab request reaches gate with app in config", labReq.config.app, "c11test_lab");
        Native2Params.ApiException e = rejected("profileId hit but appName mismatch", labGate, labReq,
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("profileId hit but appName mismatch", e, "APP_NAME_MISMATCH");
        expectNoEcho("profileId hit but appName mismatch", e, "c11test_lab", "c11test_pub");

        // 对照：id 与 appName 同时为 c11test_lab 时同一请求被接受 → 上面拒绝只因 appName 未绑定
        Map<String, Object> labBound = baseProfile();
        labBound.put("id", "c11test_lab");
        labBound.put("appName", "c11test_lab");
        Native2PolicyGate boundGate = gateWith(labBound);
        PolicyDecision bound = admitted("id==appName c11test_lab accepted", boundGate, labReq);
        eq("lab bound decision profileId", bound.profileId, "c11test_lab");

        // 反向：profile id=c11test_pub 但 appName=c11test_other；请求 app=c11test_pub 仍被拒
        Map<String, Object> otherApp = baseProfile();
        otherApp.put("appName", "c11test_other");
        Native2PolicyGate otherGate = gateWith(otherApp);
        Native2Params.ApiException e2 = rejected("profileId matches but profile.appName differs", otherGate,
                parse(BASE), 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("profileId matches but profile.appName differs", e2, "APP_NAME_MISMATCH");
        expectNoEcho("profileId matches but profile.appName differs", e2, "c11test_pub", "c11test_other");

        // 默认 fixture id==appName==c11test_pub：正常用例仍通过；未注册 app（含 c11test_lab）仍为 UNKNOWN_PROFILE
        Native2PolicyGate gate = Native2PolicyTestSupport.gate();
        PolicyDecision def = admitted("fixture id==appName still accepted", gate, parse(BASE));
        eq("fixture decision profileId", def.profileId, "c11test_pub");
        Native2Params.ApiException unknownE = rejected("unregistered app c11test_lab is UNKNOWN_PROFILE", gate,
                labReq, 1721, "app", "APP_NOT_ALLOWED");
        expectMessage("unregistered app c11test_lab is UNKNOWN_PROFILE", unknownE, "UNKNOWN_PROFILE");

        // M1 绑定同时作用于其它请求形状：多事件/脉冲请求 app=c11test_lab 同样被拒
        Native2Params.ApiException pulseE = rejected("appName mismatch on pulse request", labGate,
                parse("native=2&service=1&instance=2&group=3&event=4&app=c11test_lab"
                        + "&pulse-high=1&pulse-low=0&pulse-gap-ms=100"),
                1721, "app", "APP_NOT_ALLOWED");
        expectMessage("appName mismatch on pulse request", pulseE, "APP_NAME_MISMATCH");
    }

    // ------------------------------------------------------------------ M2：unavailable() 失败域

    private static void expectFieldsNonNull(String name, Native2PolicyGate gate) throws Exception {
        int checked = 0;
        for (Field f : Native2PolicyGate.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            Object v = f.get(gate);
            check(name + " field " + f.getName() + " non-null", v != null);
            checked++;
        }
        check(name + " has instance fields checked (" + checked + ")", checked >= 5);
    }

    private static void unavailableGateTests() throws Exception {
        Native2PolicyGate gate = Native2PolicyGate.unavailable();
        check("unavailable() returns non-null gate", gate != null);
        expectFieldsNonNull("unavailable()", gate);

        // 任何请求形状统一 1725/service/INTERNAL，消息为安全机器码，不回显输入
        Native2Params.ApiException valid = rejected("unavailable rejects default request", gate, parse(BASE),
                1725, "service", "INTERNAL");
        expectMessage("unavailable rejects default request", valid, "POLICY_GATE_UNAVAILABLE");
        expectNoEcho("unavailable rejects default request", valid, "c11test_pub", "c11d-helper", "native2");

        Native2Params.ApiException pulse = rejected("unavailable rejects pulse request", gate,
                parse(q("&pulse-high=1&pulse-low=0&pulse-gap-ms=100")), 1725, "service", "INTERNAL");
        expectMessage("unavailable rejects pulse request", pulse, "POLICY_GATE_UNAVAILABLE");

        // 即使请求无法映射（非法 reliability），unavailable 也在映射之前统一拒绝，不泄漏原始输入
        EnhancedHelperGuard.Config badReliability = Native2PolicyTestSupport.rawConfig("c11test_pub", 1, 2,
                Collections.singletonList(Integer.valueOf(3)),
                Collections.singletonList(new EnhancedHelperGuard.EventSpec(4)),
                "bogus-secret", "1", null, null, 0, 1, 100, 8000, 300);
        Native2Params.ApiException bad = rejected("unavailable rejects unmappable raw config", gate,
                Native2PolicyTestSupport.rawRequest(badReliability), 1725, "service", "INTERNAL");
        expectMessage("unavailable rejects unmappable raw config", bad, "POLICY_GATE_UNAVAILABLE");
        expectNoEcho("unavailable rejects unmappable raw config", bad, "bogus-secret", "bogus");

        // null 请求同样 1725/service/INTERNAL（unavailable 短路先于请求空值校验）
        Native2Params.ApiException nullReq = rejected("unavailable rejects null request", gate,
                (Native2Params.Request) null, 1725, "service", "INTERNAL");
        expectMessage("unavailable rejects null request", nullReq, "POLICY_GATE_UNAVAILABLE");

        // 普通实例不受影响：同一默认请求在正常 gate 上仍通过；unavailable 不改变正常 gate 的字段/行为
        Native2PolicyGate normal = Native2PolicyTestSupport.gate();
        expectFieldsNonNull("normal gate", normal);
        PolicyDecision d = admitted("normal gate still admits", normal, parse(BASE));
        eq("normal gate decision profileId", d.profileId, "c11test_pub");
        eq("normal gate decision estimatedHardTimeoutMs", d.estimatedHardTimeoutMs, 10400L);
    }

    // ------------------------------------------------------------------ fixture 限额与 Guard/后端常量一致性（防规则漂移）

    private static void fixtureEquivalenceTests() throws Exception {
        NativePublishProfile p = Native2PolicyTestSupport.repository().findById("c11test_pub").get();
        ProfileLimits l = p.limits;
        eq("fixture id/appName", p.id + "/" + p.appName, "c11test_pub/c11test_pub");
        eq("fixture appName == EnhancedHelperGuard.DEFAULT_APP", p.appName, EnhancedHelperGuard.DEFAULT_APP);
        eq("fixture tier == TEST", p.tier, ProfileTier.TEST);
        eq("fixture serviceRange == 1..65535", p.serviceRange.min + ".." + p.serviceRange.max, "1..65535");
        eq("fixture instanceRange == 0..65535", p.instanceRange.min + ".." + p.instanceRange.max, "0..65535");
        eq("fixture single groupRange == 0..65535", p.groupRanges.size() + ":"
                + p.groupRanges.get(0).min + ".." + p.groupRanges.get(0).max, "1:0..65535");
        eq("fixture single eventRange == 0..65535", p.eventRanges.size() + ":"
                + p.eventRanges.get(0).min + ".." + p.eventRanges.get(0).max, "1:0..65535");

        eq("fixture maxGroups == EnhancedHelperGuard.MAX_GROUPS", l.maxGroups, EnhancedHelperGuard.MAX_GROUPS);
        eq("fixture maxEvents == EnhancedHelperGuard.MAX_EVENTS", l.maxEvents, EnhancedHelperGuard.MAX_EVENTS);
        eq("fixture count.min == EnhancedHelperGuard.MIN_COUNT", l.count.min, EnhancedHelperGuard.MIN_COUNT);
        eq("fixture count.max == EnhancedHelperGuard.MAX_COUNT", l.count.max, EnhancedHelperGuard.MAX_COUNT);
        eq("fixture intervalMs.min == EnhancedHelperGuard.MIN_INTERVAL_MS",
                l.intervalMs.min, EnhancedHelperGuard.MIN_INTERVAL_MS);
        eq("fixture intervalMs.max == EnhancedHelperGuard.MAX_INTERVAL_MS",
                l.intervalMs.max, EnhancedHelperGuard.MAX_INTERVAL_MS);
        eq("fixture timeoutMs.min == EnhancedHelperGuard.MIN_TIMEOUT_MS",
                l.timeoutMs.min, EnhancedHelperGuard.MIN_TIMEOUT_MS);
        eq("fixture timeoutMs.max == EnhancedHelperGuard.MAX_TIMEOUT_MS",
                l.timeoutMs.max, EnhancedHelperGuard.MAX_TIMEOUT_MS);
        eq("fixture stopMs.min == 0", l.stopMs.min, 0);
        eq("fixture stopMs.max == EnhancedHelperGuard.MAX_STOP_MS", l.stopMs.max, EnhancedHelperGuard.MAX_STOP_MS);
        eq("fixture pulseGapMs.min == EnhancedHelperGuard.MIN_PULSE_GAP_MS",
                l.pulseGapMs.min, EnhancedHelperGuard.MIN_PULSE_GAP_MS);
        eq("fixture pulseGapMs.max == EnhancedHelperGuard.MAX_PULSE_GAP_MS",
                l.pulseGapMs.max, EnhancedHelperGuard.MAX_PULSE_GAP_MS);
        eq("fixture maxPayloadBytes == EnhancedHelperGuard.MAX_PAYLOAD_BYTES",
                l.maxPayloadBytes, EnhancedHelperGuard.MAX_PAYLOAD_BYTES);
        eq("fixture deriveExtraMs == Native2Params.DERIVE_EXTRA_MS", l.deriveExtraMs, Native2Params.DERIVE_EXTRA_MS);
        eq("fixture maxHardTimeoutMs == C11dHelperBackend.MAX_HARD_TIMEOUT_MS",
                l.maxHardTimeoutMs, C11dHelperBackend.MAX_HARD_TIMEOUT_MS);
        check("fixture maxHardTimeoutMs <= EnhancedHelperGuard.MAX_HARD_TIMEOUT_MS",
                l.maxHardTimeoutMs <= EnhancedHelperGuard.MAX_HARD_TIMEOUT_MS);

        eq("fixture allowedOperations == SINGLE_PUBLISH/MULTI_EVENT/PULSE/PERIODIC", p.allowedOperations,
                EnumSet.of(ProfileOperation.SINGLE_PUBLISH, ProfileOperation.MULTI_EVENT,
                        ProfileOperation.PULSE, ProfileOperation.PERIODIC));
        eq("fixture allowedProtocols == udp/tcp/both", p.allowedProtocols,
                EnumSet.of(Protocol.UDP, Protocol.TCP, Protocol.BOTH));
        eq("fixture allowedProviders == c11d-helper", p.allowedProviders, Collections.singleton("c11d-helper"));
        eq("fixture allowedProviders == C11dHelperBackend.PROVIDER_ID", p.allowedProviders,
                Collections.singleton(C11dHelperBackend.PROVIDER_ID));
        eq("fixture allowedCallers == native2", p.allowedCallers, Collections.singleton("native2"));
        eq("fixture allowedEnvironments == TEST_BENCH/VEHICLE_PARKED", p.allowedEnvironments,
                EnumSet.of(RuntimeEnvironment.TEST_BENCH, RuntimeEnvironment.VEHICLE_PARKED));
        eq("fixture requiredEvidence == PROVIDER_REPORTED", p.requiredEvidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("fixture risk == LOW (test placeholder)", p.risk, ProfileRisk.LOW);
    }
}
