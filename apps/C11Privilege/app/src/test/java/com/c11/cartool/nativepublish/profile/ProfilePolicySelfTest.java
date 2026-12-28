package com.c11.cartool.nativepublish.profile;

import com.c11.cartool.link.MiniJson;
import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.policy.PolicyDecision;
import com.c11.cartool.nativepublish.policy.PolicyEngine;
import com.c11.cartool.nativepublish.policy.PolicyEvent;
import com.c11.cartool.nativepublish.policy.PolicyRejectionException;
import com.c11.cartool.nativepublish.policy.PolicyRejectionException.Reason;
import com.c11.cartool.nativepublish.policy.PolicyRequest;
import com.c11.cartool.nativepublish.selection.ProviderRequirement;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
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

/** P3-1 纯 JVM 自测：版本化 Profile schema/只读仓库 + Policy 准入（ADR-009）。 */
public final class ProfilePolicySelfTest {
    private static final long T0 = 1798372800000L; // 2026-12-27T12:00:00Z（fixture 有效期内）
    private static final long VALID_FROM = 1798329600000L; // 2026-12-27T00:00:00Z
    private static final long VALID_UNTIL = 1829865600000L; // 2027-12-27T00:00:00Z
    private static final String FIXTURE_RESOURCE = "/nativepublish/profiles/test-profiles.json";

    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private ProfilePolicySelfTest() { }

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

    private static void expectSchema(String name, String json, ProfileSchemaException.Code expected) {
        try {
            ReadOnlyJsonProfileRepository.fromJson(json);
            check(name + " should reject schema", false);
        } catch (ProfileSchemaException e) {
            eq(name + " schema code", e.code, expected);
        }
    }

    private static void expectSchemaField(String name, String json, ProfileSchemaException.Code expected,
                                          String fieldSuffix) {
        try {
            ReadOnlyJsonProfileRepository.fromJson(json);
            check(name + " should reject schema", false);
        } catch (ProfileSchemaException e) {
            eq(name + " schema code", e.code, expected);
            check(name + " field endsWith " + fieldSuffix + " (actual=" + e.field + ")",
                    e.field.equals(fieldSuffix) || e.field.endsWith("." + fieldSuffix));
        }
    }

    private static PolicyDecision admitted(String name, PolicyEngine engine, PolicyRequest request) throws Exception {
        try {
            PolicyDecision d = engine.admit(request);
            check(name + " admitted", d != null);
            return d;
        } catch (PolicyRejectionException e) {
            check(name + " admitted (unexpected rejection " + e + ")", false);
            throw new AssertionError(e);
        }
    }

    private static PolicyRejectionException rejected(String name, PolicyEngine engine, PolicyRequest request,
                                                      Reason expected) {
        try {
            PolicyDecision d = engine.admit(request);
            check(name + " should reject but admitted " + d, false);
            return null;
        } catch (PolicyRejectionException e) {
            eq(name + " rejection", e.reason, expected);
            return e;
        }
    }

    private static String readFixture() throws Exception {
        InputStream in = ProfilePolicySelfTest.class.getResourceAsStream(FIXTURE_RESOURCE);
        if (in == null) throw new IllegalStateException("缺少测试 fixture 资源: " + FIXTURE_RESOURCE);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> baseMap() throws Exception {
        List<Object> arr = (List<Object>) MiniJson.parse(readFixture());
        return (Map<String, Object>) arr.get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object o) {
        return (Map<String, Object>) o;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static String jsonFor(Map<String, Object> profile) {
        return "[" + MiniJson.stringify(profile) + "]";
    }

    private static ReadOnlyJsonProfileRepository repo(Map<String, Object> profile) throws Exception {
        return ReadOnlyJsonProfileRepository.fromJson(jsonFor(profile));
    }

    private static PolicyEngine engine(Map<String, Object> profile) throws Exception {
        return new PolicyEngine(repo(profile), fixedClock(T0));
    }

    private static JobClock fixedClock(final long now) {
        return new JobClock() {
            @Override public long nowMs() { return now; }
        };
    }

    private static PolicyRequest.Builder baseBuilder() {
        return new PolicyRequest.Builder()
                .profileId("c11test_pub").appName("c11test_pub").tier(ProfileTier.TEST).callerId("native2")
                .environment(RuntimeEnvironment.TEST_BENCH).providerId("c11d-helper")
                .service(1).instance(1).group(1).event(1, null)
                .reliability(Protocol.UDP).pulseMode(false)
                .count(1).intervalMs(100).timeoutMs(8000).stopMs(300)
                .pulseGapMs(0).payloadBytes(1);
    }

    private static PolicyRequest baseRequest() {
        return baseBuilder().build();
    }

    private static Map<String, Object> productionMap(boolean approved) throws Exception {
        Map<String, Object> p = baseMap();
        p.put("id", "example_business");
        p.put("appName", "example_business");
        p.put("tier", "PRODUCTION");
        p.put("risk", "MEDIUM");
        if (approved) {
            p.put("approval", mapOf("status", "APPROVED", "approvedBy", "fixture-owner",
                    "approvedAtMs", Long.valueOf(VALID_FROM), "expiresAtMs", Long.valueOf(VALID_UNTIL)));
        } else {
            p.put("approval", mapOf("status", "PENDING"));
        }
        return p;
    }

    private static Map<String, Object> restrictedOps(String... ops) throws Exception {
        Map<String, Object> p = baseMap();
        p.put("allowedOperations", Arrays.asList(ops));
        return p;
    }

    private static Map<String, Object> withEvidence(String evidence) throws Exception {
        Map<String, Object> p = baseMap();
        p.put("requiredEvidence", evidence);
        return p;
    }

    private static List<Integer> ints(int... values) {
        List<Integer> out = new ArrayList<Integer>();
        for (int v : values) out.add(Integer.valueOf(v));
        return out;
    }

    public static void main(String[] args) throws Exception {
        section("schemaAndRepository", new Checked() {
            @Override public void run() throws Throwable { schemaAndRepositoryTests(); }
        });
        section("policyPositive", new Checked() {
            @Override public void run() throws Throwable { policyPositiveTests(); }
        });
        section("policyRejections", new Checked() {
            @Override public void run() throws Throwable { policyRejectionTests(); }
        });
        section("boundariesAndEquivalence", new Checked() {
            @Override public void run() throws Throwable { boundaryAndEquivalenceTests(); }
        });
        line("SUMMARY passed=" + passed + " failed=" + failed + " timezone=" + java.util.TimeZone.getDefault().getID());
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static void line(String s) {
        System.out.println(s);
        report.append(s).append('\n');
    }

    // ------------------------------------------------------------------ schema/repository

    private static void schemaAndRepositoryTests() throws Exception {
        ReadOnlyJsonProfileRepository repo = ReadOnlyJsonProfileRepository.fromJson(readFixture());
        eq("fixture repository size", repo.listAll().size(), 1);
        Optional<NativePublishProfile> found = repo.findById("c11test_pub");
        check("fixture profile found", found.isPresent());
        NativePublishProfile p = found.get();
        eq("schemaVersion", p.schemaVersion, 1);
        eq("id", p.id, "c11test_pub");
        eq("tier", p.tier, ProfileTier.TEST);
        eq("appName", p.appName, "c11test_pub");
        eq("risk", p.risk, ProfileRisk.LOW);
        eq("requiredEvidence", p.requiredEvidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("approval status", p.approval.status, ProfileApproval.Status.APPROVED);
        eq("approvedBy", p.approval.approvedBy, "test-fixture");
        eq("approvedAtMs", p.approval.approvedAtMs, VALID_FROM);
        eq("approval expiresAtMs", p.approval.expiresAtMs, VALID_UNTIL);
        eq("validFromMs", p.validFromMs, VALID_FROM);
        eq("validUntilMs", p.validUntilMs, VALID_UNTIL);
        eq("serviceRange", p.serviceRange, new IntRange(1, 65535));
        eq("instanceRange", p.instanceRange, new IntRange(0, 65535));
        eq("groupRanges", p.groupRanges, Collections.singletonList(new IntRange(0, 65535)));
        eq("eventRanges", p.eventRanges, Collections.singletonList(new IntRange(0, 65535)));
        eq("allowedOperations", p.allowedOperations, EnumSet.of(ProfileOperation.SINGLE_PUBLISH,
                ProfileOperation.MULTI_EVENT, ProfileOperation.PULSE, ProfileOperation.PERIODIC));
        check("LIBRARY_CHECK not in test profile", !p.allowsOperation(ProfileOperation.LIBRARY_CHECK));
        eq("allowedProtocols", p.allowedProtocols, EnumSet.of(Protocol.UDP, Protocol.TCP, Protocol.BOTH));
        eq("allowedProviders", p.allowedProviders, new java.util.LinkedHashSet<String>(Arrays.asList("c11d-helper")));
        eq("allowedCallers", p.allowedCallers, new java.util.LinkedHashSet<String>(Arrays.asList("native2")));
        eq("allowedEnvironments", p.allowedEnvironments,
                EnumSet.of(RuntimeEnvironment.TEST_BENCH, RuntimeEnvironment.VEHICLE_PARKED));
        eq("limits maxGroups", p.limits.maxGroups, 8);
        eq("limits maxEvents", p.limits.maxEvents, 16);
        eq("limits count", p.limits.count, new IntRange(1, 1000));
        eq("limits intervalMs", p.limits.intervalMs, new IntRange(10, 60000));
        eq("limits timeoutMs", p.limits.timeoutMs, new IntRange(500, 30000));
        eq("limits stopMs", p.limits.stopMs, new IntRange(0, 5000));
        eq("limits pulseGapMs", p.limits.pulseGapMs, new IntRange(50, 5000));
        eq("limits maxHardTimeoutMs", p.limits.maxHardTimeoutMs, 28000L);
        eq("limits deriveExtraMs", p.limits.deriveExtraMs, 2000L);
        eq("limits maxPayloadBytes", p.limits.maxPayloadBytes, 65535);
        check("allows group 0/65535", p.allowsGroup(0) && p.allowsGroup(65535));
        check("allows event 0/65535", p.allowsEvent(0) && p.allowsEvent(65535));
        check("allows protocols", p.allowsProtocol(Protocol.UDP) && p.allowsProtocol(Protocol.TCP)
                && p.allowsProtocol(Protocol.BOTH));
        check("allows caller/provider", p.allowsCaller("native2") && p.allowsProvider("c11d-helper"));
        check("allows env bench/parked", p.allowsEnvironment(RuntimeEnvironment.TEST_BENCH)
                && p.allowsEnvironment(RuntimeEnvironment.VEHICLE_PARKED));
        check("denies env moving/unknown", !p.allowsEnvironment(RuntimeEnvironment.VEHICLE_MOVING)
                && !p.allowsEnvironment(RuntimeEnvironment.UNKNOWN));

        check("unknown id empty", !repo.findById("missing").isPresent());
        check("null id empty", !repo.findById(null).isPresent());
        check("id lookup case-sensitive", !repo.findById("C11TEST_PUB").isPresent());
        try {
            repo.listAll().add(p);
            check("repository list immutable", false);
        } catch (UnsupportedOperationException e) {
            check("repository list immutable", true);
        }
        try {
            p.allowedOperations.add(ProfileOperation.LIBRARY_CHECK);
            check("profile allowedOperations immutable", false);
        } catch (UnsupportedOperationException e) {
            check("profile allowedOperations immutable", true);
        }
        try {
            p.groupRanges.add(new IntRange(0, 0));
            check("profile groupRanges immutable", false);
        } catch (UnsupportedOperationException e) {
            check("profile groupRanges immutable", true);
        }

        // Empty repository is valid; every lookup is unknown (fail-closed in PolicyEngine).
        ReadOnlyJsonProfileRepository empty = ReadOnlyJsonProfileRepository.fromJson("[]");
        eq("empty repository list size", empty.listAll().size(), 0);
        check("empty repository lookup empty", !empty.findById("c11test_pub").isPresent());

        // JSON syntax/root.
        expectSchema("null json", null, ProfileSchemaException.Code.INVALID_JSON);
        expectSchema("empty json", "", ProfileSchemaException.Code.INVALID_JSON);
        expectSchema("blank json", "  \n ", ProfileSchemaException.Code.INVALID_JSON);
        expectSchema("broken json", "[{", ProfileSchemaException.Code.INVALID_JSON);
        expectSchema("garbage json", "not json", ProfileSchemaException.Code.INVALID_JSON);
        String duplicateKeyJson = readFixture().replace("\"risk\": \"LOW\",",
                "\"risk\": \"LOW\",\n    \"risk\": \"HIGH\",");
        check("duplicate-key fixture actually mutated", duplicateKeyJson.contains("\"risk\": \"HIGH\""));
        expectSchema("duplicate json key rejected", duplicateKeyJson, ProfileSchemaException.Code.INVALID_JSON);
        expectSchema("object root", "{}", ProfileSchemaException.Code.INVALID_ROOT);
        expectSchema("string root", "\"x\"", ProfileSchemaException.Code.INVALID_ROOT);
        expectSchema("null element", "[null]", ProfileSchemaException.Code.INVALID_TYPE);
        expectSchema("number element", "[1]", ProfileSchemaException.Code.INVALID_TYPE);

        // Unknown version.
        Map<String, Object> v = baseMap();
        v.put("schemaVersion", Long.valueOf(2));
        expectSchemaField("schemaVersion 2", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_SCHEMA_VERSION,
                "schemaVersion");
        v = baseMap();
        v.put("schemaVersion", Long.valueOf(0));
        expectSchema("schemaVersion 0", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_SCHEMA_VERSION);
        v = baseMap();
        v.put("schemaVersion", "-1");
        expectSchema("schemaVersion string", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE);
        v = baseMap();
        v.put("schemaVersion", Double.valueOf(1.0));
        expectSchema("schemaVersion double", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE);

        // Missing top-level fields.
        String[] fields = {"schemaVersion", "id", "tier", "appName", "serviceRange", "instanceRange",
                "groupRanges", "eventRanges", "allowedOperations", "allowedProtocols", "allowedProviders",
                "allowedCallers", "allowedEnvironments", "limits", "requiredEvidence", "risk",
                "validFromMs", "validUntilMs", "approval"};
        for (String field : fields) {
            Map<String, Object> m = baseMap();
            m.remove(field);
            expectSchemaField("missing " + field, jsonFor(m), ProfileSchemaException.Code.MISSING_FIELD, field);
        }
        v = baseMap();
        obj(v.get("limits")).remove("count");
        expectSchemaField("missing limits.count", jsonFor(v), ProfileSchemaException.Code.MISSING_FIELD, "count");
        v = baseMap();
        obj(v.get("limits")).remove("deriveExtraMs");
        expectSchemaField("missing limits.deriveExtraMs", jsonFor(v), ProfileSchemaException.Code.MISSING_FIELD,
                "deriveExtraMs");
        v = baseMap();
        obj(v.get("approval")).remove("approvedBy");
        expectSchemaField("missing approval.approvedBy", jsonFor(v), ProfileSchemaException.Code.MISSING_FIELD,
                "approvedBy");
        v = baseMap();
        obj(v.get("approval")).remove("status");
        expectSchemaField("missing approval.status", jsonFor(v), ProfileSchemaException.Code.MISSING_FIELD,
                "status");
        v = baseMap();
        obj(v.get("serviceRange")).remove("max");
        expectSchemaField("missing serviceRange.max", jsonFor(v), ProfileSchemaException.Code.MISSING_FIELD, "max");

        // Unknown fields.
        v = baseMap();
        v.put("unexpected", Long.valueOf(1));
        expectSchemaField("unknown top field", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_FIELD, "unexpected");
        v = baseMap();
        obj(v.get("limits")).put("unexpected", Long.valueOf(1));
        expectSchemaField("unknown limits field", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_FIELD, "unexpected");
        v = baseMap();
        v.put("approval", mapOf("status", "PENDING", "approvedBy", "x"));
        expectSchemaField("pending approval with approver", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_FIELD,
                "approvedBy");
        v = baseMap();
        obj(v.get("approval")).put("note", "free text");
        expectSchemaField("approved approval extra field", jsonFor(v), ProfileSchemaException.Code.UNKNOWN_FIELD,
                "note");

        // Type errors.
        v = baseMap();
        v.put("serviceRange", Arrays.asList(Long.valueOf(1), Long.valueOf(2)));
        expectSchemaField("serviceRange array", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "serviceRange");
        v = baseMap();
        obj(v.get("limits")).put("maxGroups", "8");
        expectSchemaField("maxGroups string", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "maxGroups");
        v = baseMap();
        obj(v.get("limits")).put("maxGroups", Double.valueOf(8.0));
        expectSchemaField("maxGroups double", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "maxGroups");
        v = baseMap();
        obj(obj(v.get("limits")).get("count")).put("min", "1");
        expectSchemaField("count.min string", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "min");
        v = baseMap();
        v.put("allowedOperations", "SINGLE_PUBLISH");
        expectSchemaField("allowedOperations string", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE,
                "allowedOperations");
        v = baseMap();
        v.put("groupRanges", mapOf("min", Long.valueOf(0), "max", Long.valueOf(1)));
        expectSchemaField("groupRanges object", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "groupRanges");
        v = baseMap();
        obj(v.get("approval")).put("approvedAtMs", "1798329600000");
        expectSchemaField("approvedAtMs string", jsonFor(v), ProfileSchemaException.Code.INVALID_TYPE, "approvedAtMs");

        // Enum/pattern/value errors.
        v = baseMap();
        v.put("id", "Bad_ID");
        expectSchema("bad id", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("appName", "Bad-App");
        expectSchema("bad appName", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("appName", "example_business");
        expectSchema("TEST profile non-test appName", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("tier", "PRODUCTION");
        expectSchema("PRODUCTION profile test appName", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("tier", "STAGING");
        expectSchema("unknown tier", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("risk", "UNKNOWN");
        expectSchema("unknown risk", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("requiredEvidence", "VERIFIED");
        expectSchema("unknown evidence", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("serviceRange")).put("min", Long.valueOf(0));
        expectSchema("serviceRange min 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("serviceRange")).put("max", Long.valueOf(65536));
        expectSchema("serviceRange max 65536", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("instanceRange")).put("max", Long.valueOf(65536));
        expectSchema("instanceRange max 65536", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("groupRanges", Arrays.asList(mapOf("min", Long.valueOf(0), "max", Long.valueOf(10)),
                mapOf("min", Long.valueOf(10), "max", Long.valueOf(20))));
        expectSchema("overlapping groupRanges", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("eventRanges", Collections.emptyList());
        expectSchema("empty eventRanges", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("eventRanges", Arrays.asList(mapOf("min", Long.valueOf(10), "max", Long.valueOf(5))));
        expectSchema("reversed eventRange", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("groupRanges", Arrays.asList(mapOf("min", Long.valueOf(0), "max", Long.valueOf(10)),
                mapOf("min", Long.valueOf(11), "max", Long.valueOf(20))));
        check("adjacent groupRanges allowed", ReadOnlyJsonProfileRepository.fromJson(jsonFor(v)).listAll().size() == 1);

        v = baseMap();
        v.put("allowedOperations", Collections.emptyList());
        expectSchema("empty allowedOperations", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedOperations", Arrays.asList("SINGLE_PUBLISH", "SINGLE_PUBLISH"));
        expectSchema("duplicate allowedOperations", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedOperations", Arrays.asList("BOGUS"));
        expectSchema("unknown operation", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedOperations", Arrays.asList("SINGLE_PUBLISH", "LIBRARY_CHECK"));
        check("LIBRARY_CHECK schema value accepted", ReadOnlyJsonProfileRepository.fromJson(jsonFor(v))
                .findById("c11test_pub").get().allowsOperation(ProfileOperation.LIBRARY_CHECK));

        v = baseMap();
        v.put("allowedProtocols", Collections.emptyList());
        expectSchema("empty allowedProtocols", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedProtocols", Arrays.asList("udp", "udp"));
        expectSchema("duplicate allowedProtocols", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedProtocols", Arrays.asList("sctp"));
        expectSchema("unknown protocol", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedProviders", Collections.emptyList());
        expectSchema("empty allowedProviders", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedProviders", Arrays.asList("Bad Provider"));
        expectSchema("bad provider id", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedProviders", Arrays.asList("c11d-helper", "c11d-helper"));
        expectSchema("duplicate allowedProviders", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedCallers", Collections.emptyList());
        expectSchema("empty allowedCallers", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedCallers", Arrays.asList("Bad Caller"));
        expectSchema("bad caller id", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedEnvironments", Collections.emptyList());
        expectSchema("empty allowedEnvironments", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedEnvironments", Arrays.asList("TEST_BENCH", "TEST_BENCH"));
        expectSchema("duplicate allowedEnvironments", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedEnvironments", Arrays.asList("UNKNOWN"));
        expectSchema("UNKNOWN environment in profile", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("allowedEnvironments", Arrays.asList("SPACE"));
        expectSchema("unknown environment", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);

        // Limits invariants.
        v = baseMap();
        obj(v.get("limits")).put("maxGroups", Long.valueOf(0));
        expectSchema("maxGroups 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxGroups", Long.valueOf(65536));
        expectSchema("maxGroups 65536", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxEvents", Long.valueOf(0));
        expectSchema("maxEvents 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("count")).put("min", Long.valueOf(0));
        expectSchema("count min 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("count")).put("max", Long.valueOf(1_000_001L));
        expectSchema("count max over bound", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("intervalMs")).put("min", Long.valueOf(0));
        expectSchema("interval min 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("timeoutMs")).put("min", Long.valueOf(0));
        expectSchema("timeout min 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("stopMs")).put("min", Long.valueOf(-1));
        expectSchema("stop min -1", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(obj(v.get("limits")).get("pulseGapMs")).put("min", Long.valueOf(0));
        expectSchema("pulseGap min 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxHardTimeoutMs", Long.valueOf(0));
        expectSchema("maxHardTimeoutMs 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxHardTimeoutMs", Long.valueOf(86_400_001L));
        expectSchema("maxHardTimeoutMs over bound", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("deriveExtraMs", Long.valueOf(-1));
        expectSchema("deriveExtraMs -1", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxHardTimeoutMs", Long.valueOf(1000));
        expectSchema("maxHardTimeout below deriveExtra", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxPayloadBytes", Long.valueOf(0));
        expectSchema("maxPayloadBytes 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("limits")).put("maxPayloadBytes", Long.valueOf(1_048_577L));
        expectSchema("maxPayloadBytes over bound", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);

        // Validity/approval.
        v = baseMap();
        v.put("validFromMs", Long.valueOf(-1));
        expectSchema("validFromMs negative", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("validUntilMs", Long.valueOf(VALID_FROM));
        expectSchema("validUntilMs equals validFromMs", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("approval")).put("approvedBy", "Bad Approver!");
        expectSchema("bad approvedBy", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("approval")).put("approvedAtMs", Long.valueOf(0));
        expectSchema("approvedAtMs 0", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        obj(v.get("approval")).put("expiresAtMs", Long.valueOf(VALID_FROM));
        expectSchema("approval expiry equals approvedAt", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("approval", mapOf("status", "BOGUS"));
        expectSchema("bad approval status", jsonFor(v), ProfileSchemaException.Code.INVALID_VALUE);
        v = baseMap();
        v.put("approval", mapOf("status", "PENDING"));
        check("PENDING approval schema valid", ReadOnlyJsonProfileRepository.fromJson(jsonFor(v)).listAll().size() == 1);
        v = baseMap();
        v.put("approval", mapOf("status", "REVOKED"));
        check("REVOKED approval schema valid", ReadOnlyJsonProfileRepository.fromJson(jsonFor(v)).listAll().size() == 1);

        // Single-profile codec paths.
        NativePublishProfile single = ProfileJsonCodec.parseProfile(MiniJson.stringify(baseMap()));
        eq("parseProfile single id", single.id, "c11test_pub");
        try {
            ProfileJsonCodec.parseProfile("[]");
            check("parseProfile rejects array root", false);
        } catch (ProfileSchemaException e) {
            eq("parseProfile array root code", e.code, ProfileSchemaException.Code.INVALID_ROOT);
        }

        // Duplicate id and conflicting scope.
        Map<String, Object> a = baseMap();
        Map<String, Object> b = baseMap();
        b.put("id", "c11test_pub_alt");
        expectSchema("duplicate id", "[" + MiniJson.stringify(a) + "," + MiniJson.stringify(baseMap()) + "]",
                ProfileSchemaException.Code.DUPLICATE_ID);
        expectSchema("conflicting scope", "[" + MiniJson.stringify(a) + "," + MiniJson.stringify(b) + "]",
                ProfileSchemaException.Code.CONFLICTING_SCOPE);
        Map<String, Object> disjoint1 = baseMap();
        obj(disjoint1.get("serviceRange")).put("max", Long.valueOf(100));
        Map<String, Object> disjoint2 = baseMap();
        disjoint2.put("id", "c11test_pub_alt");
        obj(disjoint2.get("serviceRange")).put("min", Long.valueOf(101));
        ReadOnlyJsonProfileRepository multi = ReadOnlyJsonProfileRepository.fromJson(
                "[" + MiniJson.stringify(disjoint1) + "," + MiniJson.stringify(disjoint2) + "]");
        eq("disjoint service ranges allowed", multi.listAll().size(), 2);
        check("both disjoint profiles queryable", multi.findById("c11test_pub").isPresent()
                && multi.findById("c11test_pub_alt").isPresent());

        // ReadOnlyJsonProfileRepository.of validation.
        try {
            ReadOnlyJsonProfileRepository.of(null);
            check("of null rejects", false);
        } catch (ProfileSchemaException e) {
            eq("of null code", e.code, ProfileSchemaException.Code.INVALID_ROOT);
        }
        try {
            ReadOnlyJsonProfileRepository.of(Arrays.asList(single, null));
            check("of null element rejects", false);
        } catch (ProfileSchemaException e) {
            eq("of null element code", e.code, ProfileSchemaException.Code.INVALID_VALUE);
        }
        try {
            ReadOnlyJsonProfileRepository.of(Arrays.asList(single, single));
            check("of duplicate rejects", false);
        } catch (ProfileSchemaException e) {
            eq("of duplicate code", e.code, ProfileSchemaException.Code.DUPLICATE_ID);
        }
        NativePublishProfile disjointProfile1 = ProfileJsonCodec.parseProfile(MiniJson.stringify(disjoint1));
        NativePublishProfile disjointProfile2 = ProfileJsonCodec.parseProfile(MiniJson.stringify(disjoint2));
        try {
            ReadOnlyJsonProfileRepository.of(Arrays.asList(disjointProfile1, disjointProfile2));
            check("of disjoint allowed", true);
        } catch (ProfileSchemaException e) {
            check("of disjoint allowed unexpected " + e, false);
        }
    }

    // ------------------------------------------------------------------ policy positive

    private static void policyPositiveTests() throws Exception {
        expectIae("engine null repository", new Checked() {
            @Override public void run() { new PolicyEngine(null, fixedClock(T0)); }
        });
        expectIae("engine null clock", new Checked() {
            @Override public void run() throws Throwable { new PolicyEngine(repo(baseMap()), null); }
        });
        expectIae("request null profileId", new Checked() {
            @Override public void run() { baseBuilder().profileId(null).build(); }
        });
        expectIae("request empty caller", new Checked() {
            @Override public void run() { baseBuilder().callerId("").build(); }
        });
        expectIae("request null tier", new Checked() {
            @Override public void run() { baseBuilder().tier(null).build(); }
        });
        expectIae("request null environment", new Checked() {
            @Override public void run() { baseBuilder().environment(null).build(); }
        });
        expectIae("request null reliability", new Checked() {
            @Override public void run() { baseBuilder().reliability(null).build(); }
        });
        expectIae("request missing service", new Checked() {
            @Override public void run() {
                new PolicyRequest.Builder().profileId("p").tier(ProfileTier.TEST).callerId("native2")
                        .environment(RuntimeEnvironment.TEST_BENCH).providerId("c11d-helper")
                        .instance(1).event(1, null).reliability(Protocol.UDP).pulseMode(false)
                        .count(1).intervalMs(100).timeoutMs(8000).stopMs(300).pulseGapMs(0).payloadBytes(1).build();
            }
        });
        expectIae("request missing pulseMode", new Checked() {
            @Override public void run() {
                new PolicyRequest.Builder().profileId("p").tier(ProfileTier.TEST).callerId("native2")
                        .environment(RuntimeEnvironment.TEST_BENCH).providerId("c11d-helper")
                        .service(1).instance(1).event(1, null).reliability(Protocol.UDP)
                        .count(1).intervalMs(100).timeoutMs(8000).stopMs(300).pulseGapMs(0).payloadBytes(1).build();
            }
        });
        expectIae("request duplicate group", new Checked() {
            @Override public void run() { baseBuilder().group(1).build(); }
        });
        expectIae("request duplicate event", new Checked() {
            @Override public void run() { baseBuilder().event(1, Protocol.TCP).build(); }
        });
        expectIae("request null group", new Checked() {
            @Override public void run() { baseBuilder().groups(Arrays.asList(Integer.valueOf(1), null)).build(); }
        });
        expectIae("request null event", new Checked() {
            @Override public void run() { baseBuilder().events(Arrays.asList(new PolicyEvent(1, null), null)).build(); }
        });
        expectIae("non-pulse nonzero pulseGap", new Checked() {
            @Override public void run() { baseBuilder().pulseGapMs(50).build(); }
        });
        expectIae("engine null request", new Checked() {
            @Override public void run() throws Throwable { engine(baseMap()).admit(null); }
        });

        PolicyRequest.Builder mutable = baseBuilder();
        PolicyRequest frozen = mutable.build();
        mutable.count(2);
        eq("builder mutation does not affect built request", frozen.count, 1);

        PolicyEngine e = engine(baseMap());
        PolicyDecision d = admitted("base request", e, baseRequest());
        eq("decision profileId", d.profileId, "c11test_pub");
        eq("decision tier", d.tier, ProfileTier.TEST);
        eq("decision providerId", d.providerId, "c11d-helper");
        eq("decision operations", d.operations, EnumSet.of(ProfileOperation.SINGLE_PUBLISH));
        eq("decision requiredCapabilities", d.requiredCapabilities, EnumSet.of(Capability.SINGLE_PUBLISH));
        eq("decision requiredEvidence", d.requiredEvidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("decision estimatedHardTimeoutMs", d.estimatedHardTimeoutMs, 10400L);
        eq("decision decidedAtMs", d.decidedAtMs, T0);
        ProviderRequirement req = d.toProviderRequirement(true);
        eq("provider requirement capabilities", req.requiredCapabilities, EnumSet.of(Capability.SINGLE_PUBLISH));
        eq("provider requirement timeout", req.requiredTimeoutMs, 10400L);
        check("provider requirement shared allowed", req.allowSharedExecutionResources);
        check("provider requirement shared denied", !d.toProviderRequirement(false).allowSharedExecutionResources);

        // Full parameter boundary.
        PolicyRequest wide = baseBuilder()
                .service(65535).instance(65535)
                .groups(ints(0, 1, 2, 3, 4, 5, 6, 65535))
                .events(Arrays.asList(new PolicyEvent(0, Protocol.TCP), new PolicyEvent(1, null),
                        new PolicyEvent(2, null), new PolicyEvent(3, null), new PolicyEvent(4, null),
                        new PolicyEvent(5, null), new PolicyEvent(6, null), new PolicyEvent(7, null),
                        new PolicyEvent(8, null), new PolicyEvent(9, null), new PolicyEvent(10, null),
                        new PolicyEvent(11, null), new PolicyEvent(12, null), new PolicyEvent(13, null),
                        new PolicyEvent(14, null), new PolicyEvent(65535, null)))
                .reliability(Protocol.BOTH).count(1).intervalMs(10).timeoutMs(500).stopMs(0)
                .payloadBytes(65535).build();
        PolicyDecision wd = admitted("wide boundary request", e, wide);
        eq("wide boundary operations", wd.operations, EnumSet.of(ProfileOperation.MULTI_EVENT));
        eq("wide boundary requiredCapabilities", wd.requiredCapabilities, EnumSet.of(Capability.MULTI_EVENT));
        eq("wide boundary hard timeout", wd.estimatedHardTimeoutMs, 2510L);

        // Protocol choices and inherited event protocol.
        admitted("reliability tcp", e, baseBuilder().reliability(Protocol.TCP).build());
        admitted("reliability both", e, baseBuilder().reliability(Protocol.BOTH).build());
        admitted("event protocol udp", e, baseBuilder().events(Collections.singletonList(
                new PolicyEvent(1, Protocol.UDP))).build());
        admitted("event protocol tcp", e, baseBuilder().events(Collections.singletonList(
                new PolicyEvent(1, Protocol.TCP))).build());
        admitted("event protocol both", e, baseBuilder().events(Collections.singletonList(
                new PolicyEvent(1, Protocol.BOTH))).build());
        admitted("environment parked", e, baseBuilder().environment(RuntimeEnvironment.VEHICLE_PARKED).build());

        // Pulse/periodic/multi-event combinations.
        PolicyDecision pulse = admitted("pulse request", e, baseBuilder().pulseMode(true).pulseGapMs(50)
                .intervalMs(50).count(1).timeoutMs(500).stopMs(0).build());
        eq("pulse operations", pulse.operations, EnumSet.of(ProfileOperation.PULSE));
        eq("pulse capabilities", pulse.requiredCapabilities, EnumSet.of(Capability.PULSE));
        eq("pulse hard timeout", pulse.estimatedHardTimeoutMs, 2550L);
        PolicyDecision pulsePeriodic = admitted("pulse periodic request", e, baseBuilder().pulseMode(true)
                .pulseGapMs(50).intervalMs(50).count(2).timeoutMs(500).stopMs(0).build());
        eq("pulse periodic operations", pulsePeriodic.operations,
                EnumSet.of(ProfileOperation.PULSE, ProfileOperation.PERIODIC));
        eq("pulse periodic capabilities", pulsePeriodic.requiredCapabilities,
                EnumSet.of(Capability.PULSE, Capability.PERIODIC));
        PolicyDecision pulseMulti = admitted("pulse multi event request", e, baseBuilder().pulseMode(true)
                .pulseGapMs(50).intervalMs(50).count(1).timeoutMs(500).stopMs(0).event(2, null).build());
        eq("pulse multi operations", pulseMulti.operations,
                EnumSet.of(ProfileOperation.PULSE, ProfileOperation.MULTI_EVENT));
        PolicyDecision periodicMulti = admitted("periodic multi event request", e, baseBuilder()
                .count(2).intervalMs(100).timeoutMs(500).stopMs(0).event(2, null).build());
        eq("periodic multi operations", periodicMulti.operations,
                EnumSet.of(ProfileOperation.PERIODIC, ProfileOperation.MULTI_EVENT));
        eq("periodic multi hard timeout", periodicMulti.estimatedHardTimeoutMs, 2700L);
        PolicyDecision periodicSingle = admitted("periodic single event request", e, baseBuilder()
                .count(2).intervalMs(100).timeoutMs(500).stopMs(0).build());
        eq("periodic single operations", periodicSingle.operations, EnumSet.of(ProfileOperation.PERIODIC));

        // Evidence requirement -> capability handoff.
        PolicyEngine lifecycle = engine(withEvidence("LIFECYCLE_OBSERVED"));
        PolicyDecision ld = admitted("lifecycle evidence profile", lifecycle, baseRequest());
        eq("lifecycle capabilities", ld.requiredCapabilities,
                EnumSet.of(Capability.SINGLE_PUBLISH, Capability.LIFECYCLE_OBSERVATION));
        PolicyEngine peer = engine(withEvidence("PEER_OBSERVED"));
        PolicyDecision pd = admitted("peer evidence profile", peer, baseRequest());
        eq("peer capabilities", pd.requiredCapabilities,
                EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PEER_OBSERVATION));
        PolicyDecision nd = admitted("NONE evidence profile", engine(withEvidence("NONE")), baseRequest());
        eq("NONE capabilities", nd.requiredCapabilities, EnumSet.of(Capability.SINGLE_PUBLISH));

        // Synthetic PRODUCTION profile proves tier/approval flow without any real appName.
        PolicyEngine prod = engine(productionMap(true));
        PolicyDecision prodDecision = admitted("synthetic production approved", prod,
                baseBuilder().profileId("example_business").appName("example_business")
                        .tier(ProfileTier.PRODUCTION).build());
        eq("production decision tier", prodDecision.tier, ProfileTier.PRODUCTION);
        eq("production decision profile", prodDecision.profileId, "example_business");
    }

    // ------------------------------------------------------------------ policy rejections

    private static void policyRejectionTests() throws Exception {
        PolicyEngine e = engine(baseMap());

        PolicyRejectionException unknown = rejected("unknown profile", e,
                baseBuilder().profileId("SECRET_PROFILE_TOKEN").build(), Reason.UNKNOWN_PROFILE);
        check("unknown profile hides raw input", unknown != null && !unknown.getMessage().contains("SECRET_PROFILE_TOKEN")
                && "NOT_FOUND".equals(unknown.detail));
        rejected("appName mismatch for profile", e, baseBuilder().appName("other_app").build(),
                Reason.APP_NAME_MISMATCH);
        rejected("tier mismatch test->production", e, baseBuilder().tier(ProfileTier.PRODUCTION).build(),
                Reason.TIER_MISMATCH);

        // Profile validity.
        Map<String, Object> p = baseMap();
        p.put("validFromMs", Long.valueOf(T0 + 1));
        rejected("profile not yet valid", engine(p), baseRequest(), Reason.PROFILE_NOT_YET_VALID);
        p = baseMap();
        p.put("validUntilMs", Long.valueOf(T0));
        rejected("profile expired at validUntil boundary", engine(p), baseRequest(), Reason.PROFILE_EXPIRED);
        p = baseMap();
        p.put("validUntilMs", Long.valueOf(VALID_UNTIL));
        p.put("approval", mapOf("status", "APPROVED", "approvedBy", "test-fixture",
                "approvedAtMs", Long.valueOf(VALID_FROM), "expiresAtMs", Long.valueOf(T0)));
        rejected("approval expired at expiry boundary", engine(p), baseRequest(), Reason.APPROVAL_EXPIRED);
        p = baseMap();
        p.put("approval", mapOf("status", "APPROVED", "approvedBy", "test-fixture",
                "approvedAtMs", Long.valueOf(T0 + 1), "expiresAtMs", Long.valueOf(VALID_UNTIL)));
        rejected("approval not yet valid", engine(p), baseRequest(), Reason.APPROVAL_NOT_YET_VALID);
        p = baseMap();
        p.put("approval", mapOf("status", "PENDING"));
        PolicyRejectionException pending = rejected("pending approval", engine(p), baseRequest(),
                Reason.APPROVAL_NOT_APPROVED);
        eq("pending approval detail", pending == null ? null : pending.detail, "PENDING");
        p = baseMap();
        p.put("approval", mapOf("status", "REVOKED"));
        PolicyRejectionException revoked = rejected("revoked approval", engine(p), baseRequest(),
                Reason.APPROVAL_NOT_APPROVED);
        eq("revoked approval detail", revoked == null ? null : revoked.detail, "REVOKED");

        // Caller/environment/provider.
        PolicyRejectionException caller = rejected("caller not allowed", e,
                baseBuilder().callerId("SECRET_CALLER_TOKEN").build(), Reason.CALLER_NOT_ALLOWED);
        check("caller rejection hides raw input", caller != null && !caller.getMessage().contains("SECRET_CALLER_TOKEN"));
        rejected("environment moving", e, baseBuilder().environment(RuntimeEnvironment.VEHICLE_MOVING).build(),
                Reason.ENVIRONMENT_NOT_ALLOWED);
        rejected("environment unknown", e, baseBuilder().environment(RuntimeEnvironment.UNKNOWN).build(),
                Reason.ENVIRONMENT_NOT_ALLOWED);
        PolicyRejectionException provider = rejected("provider not allowed", e,
                baseBuilder().providerId("SECRET_PROVIDER_TOKEN").build(), Reason.PROVIDER_NOT_ALLOWED);
        check("provider rejection hides raw input", provider != null && !provider.getMessage().contains("SECRET_PROVIDER_TOKEN"));

        // Operation matrix.
        PolicyEngine onlySingle = engine(restrictedOps("SINGLE_PUBLISH"));
        admitted("only single profile accepts single", onlySingle, baseRequest());
        PolicyRejectionException multiDenied = rejected("only single rejects multi", onlySingle,
                baseBuilder().event(2, null).build(), Reason.OPERATION_NOT_ALLOWED);
        eq("multi denied detail", multiDenied == null ? null : multiDenied.detail, "MULTI_EVENT");
        PolicyRejectionException pulseDenied = rejected("only single rejects pulse", onlySingle,
                baseBuilder().pulseMode(true).pulseGapMs(50).intervalMs(50).build(), Reason.OPERATION_NOT_ALLOWED);
        eq("pulse denied detail", pulseDenied == null ? null : pulseDenied.detail, "PULSE");
        PolicyRejectionException periodicDenied = rejected("only single rejects periodic", onlySingle,
                baseBuilder().count(2).build(), Reason.OPERATION_NOT_ALLOWED);
        eq("periodic denied detail", periodicDenied == null ? null : periodicDenied.detail, "PERIODIC");
        PolicyEngine onlyPulse = engine(restrictedOps("PULSE"));
        rejected("only pulse rejects single", onlyPulse, baseRequest(), Reason.OPERATION_NOT_ALLOWED);
        admitted("only pulse accepts pulse", onlyPulse, baseBuilder().pulseMode(true).pulseGapMs(50)
                .intervalMs(50).build());
        PolicyRejectionException pulsePeriodicDenied = rejected("only pulse rejects pulse+periodic", onlyPulse,
                baseBuilder().pulseMode(true).pulseGapMs(50).intervalMs(50).count(2).build(),
                Reason.OPERATION_NOT_ALLOWED);
        eq("pulse+periodic denied detail", pulsePeriodicDenied == null ? null : pulsePeriodicDenied.detail,
                "PERIODIC");

        // Service/instance.
        rejected("service 0", e, baseBuilder().service(0).build(), Reason.SERVICE_OUT_OF_RANGE);
        rejected("service 65536", e, baseBuilder().service(65536).build(), Reason.SERVICE_OUT_OF_RANGE);
        rejected("instance -1", e, baseBuilder().instance(-1).build(), Reason.INSTANCE_OUT_OF_RANGE);
        rejected("instance 65536", e, baseBuilder().instance(65536).build(), Reason.INSTANCE_OUT_OF_RANGE);

        // Groups/events.
        rejected("groups empty", e, baseBuilder().groups(Collections.<Integer>emptyList()).build(),
                Reason.GROUPS_REQUIRED);
        rejected("groups too many", e, baseBuilder().groups(ints(0, 1, 2, 3, 4, 5, 6, 7, 8)).build(),
                Reason.TOO_MANY_GROUPS);
        rejected("group -1", e, baseBuilder().groups(ints(-1)).build(), Reason.GROUP_OUT_OF_RANGE);
        rejected("group 65536", e, baseBuilder().groups(ints(65536)).build(), Reason.GROUP_OUT_OF_RANGE);
        rejected("events empty", e, baseBuilder().events(Collections.<PolicyEvent>emptyList()).build(),
                Reason.EVENTS_REQUIRED);
        List<PolicyEvent> tooManyEvents = new ArrayList<PolicyEvent>();
        for (int i = 0; i < 17; i++) tooManyEvents.add(new PolicyEvent(i, null));
        rejected("events too many", e, baseBuilder().events(tooManyEvents).build(), Reason.TOO_MANY_EVENTS);
        rejected("event -1", e, baseBuilder().event(-1, null).build(), Reason.EVENT_OUT_OF_RANGE);
        rejected("event 65536", e, baseBuilder().event(65536, null).build(), Reason.EVENT_OUT_OF_RANGE);

        // Protocols.
        Map<String, Object> udpOnly = baseMap();
        udpOnly.put("allowedProtocols", Arrays.asList("udp"));
        PolicyEngine udpEngine = engine(udpOnly);
        admitted("udp-only profile accepts udp", udpEngine, baseRequest());
        PolicyRejectionException reliabilityDenied = rejected("udp-only rejects tcp reliability", udpEngine,
                baseBuilder().reliability(Protocol.TCP).build(), Reason.PROTOCOL_NOT_ALLOWED);
        eq("reliability denied field", reliabilityDenied == null ? null : reliabilityDenied.field, "reliability");
        PolicyRejectionException eventProtoDenied = rejected("udp-only rejects tcp event protocol", udpEngine,
                baseBuilder().events(Collections.singletonList(new PolicyEvent(1, Protocol.TCP))).build(),
                Reason.PROTOCOL_NOT_ALLOWED);
        eq("event protocol denied field", eventProtoDenied == null ? null : eventProtoDenied.field, "events");
        admitted("udp-only accepts inherited event protocol", udpEngine, baseBuilder().events(
                Collections.singletonList(new PolicyEvent(1, null))).build());

        // Limits.
        rejected("count 0", e, baseBuilder().count(0).build(), Reason.COUNT_OUT_OF_RANGE);
        rejected("count 1001", e, baseBuilder().count(1001).build(), Reason.COUNT_OUT_OF_RANGE);
        rejected("interval 9", e, baseBuilder().intervalMs(9).build(), Reason.INTERVAL_OUT_OF_RANGE);
        rejected("interval 60001", e, baseBuilder().intervalMs(60001).build(), Reason.INTERVAL_OUT_OF_RANGE);
        rejected("timeout 499", e, baseBuilder().timeoutMs(499).build(), Reason.TIMEOUT_OUT_OF_RANGE);
        rejected("timeout 30001", e, baseBuilder().timeoutMs(30001).build(), Reason.TIMEOUT_OUT_OF_RANGE);
        rejected("stop -1", e, baseBuilder().stopMs(-1).build(), Reason.STOP_OUT_OF_RANGE);
        rejected("stop 5001", e, baseBuilder().stopMs(5001).build(), Reason.STOP_OUT_OF_RANGE);
        rejected("pulse gap 49", e, baseBuilder().pulseMode(true).pulseGapMs(49).intervalMs(100).build(),
                Reason.PULSE_GAP_OUT_OF_RANGE);
        rejected("pulse gap 5001", e, baseBuilder().pulseMode(true).pulseGapMs(5001).intervalMs(60000).build(),
                Reason.PULSE_GAP_OUT_OF_RANGE);
        rejected("pulse gap exceeds interval", e, baseBuilder().pulseMode(true).pulseGapMs(100).intervalMs(50).build(),
                Reason.PULSE_GAP_EXCEEDS_INTERVAL);
        rejected("payload 0", e, baseBuilder().payloadBytes(0).build(), Reason.PAYLOAD_OUT_OF_RANGE);
        rejected("payload 65536", e, baseBuilder().payloadBytes(65536).build(), Reason.PAYLOAD_OUT_OF_RANGE);
        rejected("hard timeout exceeded", e, baseBuilder().count(1000).intervalMs(30).timeoutMs(500).stopMs(0).build(),
                Reason.HARD_TIMEOUT_EXCEEDED);
        rejected("EFFECT_VERIFIED unsupported", engine(withEvidence("EFFECT_VERIFIED")), baseRequest(),
                Reason.EVIDENCE_UNSUPPORTED);

        // Clock and repository failures fail closed.
        PolicyRejectionException clockFail = rejected("clock throws", new PolicyEngine(repo(baseMap()), new JobClock() {
            @Override public long nowMs() { throw new IllegalStateException("clock down"); }
        }), baseRequest(), Reason.CLOCK_UNAVAILABLE);
        eq("clock failure detail", clockFail == null ? null : clockFail.detail, "CLOCK_FAILED");
        PolicyRejectionException clockNeg = rejected("clock negative", new PolicyEngine(repo(baseMap()),
                fixedClock(-1L)), baseRequest(), Reason.CLOCK_UNAVAILABLE);
        eq("clock negative detail", clockNeg == null ? null : clockNeg.detail, "CLOCK_NEGATIVE");
        ProfileRepository throwingRepo = new ProfileRepository() {
            @Override public Optional<NativePublishProfile> findById(String profileId) {
                throw new IllegalStateException("repo down");
            }
            @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
        };
        rejected("repository throws", new PolicyEngine(throwingRepo, fixedClock(T0)), baseRequest(),
                Reason.PROFILE_REPOSITORY_FAILURE);
        ProfileRepository nullRepo = new ProfileRepository() {
            @Override public Optional<NativePublishProfile> findById(String profileId) { return null; }
            @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
        };
        rejected("repository returns null optional", new PolicyEngine(nullRepo, fixedClock(T0)), baseRequest(),
                Reason.PROFILE_REPOSITORY_FAILURE);
        ProfileRepository emptyRepo = new ProfileRepository() {
            @Override public Optional<NativePublishProfile> findById(String profileId) { return Optional.empty(); }
            @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
        };
        rejected("repository empty optional", new PolicyEngine(emptyRepo, fixedClock(T0)), baseRequest(),
                Reason.UNKNOWN_PROFILE);

        // Synthetic production pending/revoked/tier mismatch.
        PolicyEngine pendingProd = engine(productionMap(false));
        PolicyRequest prodReq = baseBuilder().profileId("example_business").appName("example_business")
                .tier(ProfileTier.PRODUCTION).build();
        PolicyRejectionException pendingProdEx = rejected("production pending approval", pendingProd, prodReq,
                Reason.APPROVAL_NOT_APPROVED);
        eq("production pending detail", pendingProdEx == null ? null : pendingProdEx.detail, "PENDING");
        rejected("production profile rejects test tier", engine(productionMap(true)),
                baseBuilder().profileId("example_business").appName("example_business")
                        .tier(ProfileTier.TEST).build(),
                Reason.TIER_MISMATCH);
    }

    // ------------------------------------------------------------------ boundaries/equivalence

    private static void boundaryAndEquivalenceTests() throws Exception {
        PolicyEngine e = engine(baseMap());

        // Exact validFrom boundary is admitted; exact validUntil boundary is expired.
        admitted("validFrom exact boundary", new PolicyEngine(repo(baseMap()), fixedClock(VALID_FROM)), baseRequest());
        rejected("validUntil exact boundary", new PolicyEngine(repo(baseMap()), fixedClock(VALID_UNTIL)),
                baseRequest(), Reason.PROFILE_EXPIRED);

        // Hard timeout exact boundary: 500 + 51*500 + 0 + 2000 == 28000.
        PolicyDecision exact = admitted("hard timeout exact 28000", e, baseBuilder().count(51)
                .intervalMs(500).timeoutMs(500).stopMs(0).build());
        eq("exact hard timeout estimate", exact.estimatedHardTimeoutMs, 28000L);
        rejected("hard timeout 28001", e, baseBuilder().count(52).intervalMs(500).timeoutMs(500).stopMs(0).build(),
                Reason.HARD_TIMEOUT_EXCEEDED);

        // Current native2 gate equivalence: literal bounds (must stay aligned with Native2Params/Guard).
        NativePublishProfile p = repo(baseMap()).findById("c11test_pub").get();
        eq("equiv appName", p.appName, "c11test_pub");
        eq("equiv service min", p.serviceRange.min, 1);
        eq("equiv service max", p.serviceRange.max, 65535);
        eq("equiv instance min", p.instanceRange.min, 0);
        eq("equiv instance max", p.instanceRange.max, 65535);
        eq("equiv group min", p.groupRanges.get(0).min, 0);
        eq("equiv group max", p.groupRanges.get(0).max, 65535);
        eq("equiv event min", p.eventRanges.get(0).min, 0);
        eq("equiv event max", p.eventRanges.get(0).max, 65535);
        eq("equiv maxGroups", p.limits.maxGroups, 8);
        eq("equiv maxEvents", p.limits.maxEvents, 16);
        eq("equiv count min", p.limits.count.min, 1);
        eq("equiv count max", p.limits.count.max, 1000);
        eq("equiv interval min", p.limits.intervalMs.min, 10);
        eq("equiv interval max", p.limits.intervalMs.max, 60000);
        eq("equiv timeout min", p.limits.timeoutMs.min, 500);
        eq("equiv timeout max", p.limits.timeoutMs.max, 30000);
        eq("equiv stop min", p.limits.stopMs.min, 0);
        eq("equiv stop max", p.limits.stopMs.max, 5000);
        eq("equiv pulseGap min", p.limits.pulseGapMs.min, 50);
        eq("equiv pulseGap max", p.limits.pulseGapMs.max, 5000);
        eq("equiv maxHardTimeoutMs", p.limits.maxHardTimeoutMs, 28000L);
        eq("equiv deriveExtraMs", p.limits.deriveExtraMs, 2000L);
        eq("equiv maxPayloadBytes", p.limits.maxPayloadBytes, 65535);
        eq("equiv requiredEvidence", p.requiredEvidence, EvidenceLevel.PROVIDER_REPORTED);
        eq("equiv allowedProviders", p.allowedProviders, new java.util.LinkedHashSet<String>(Arrays.asList("c11d-helper")));
        eq("equiv allowedCallers", p.allowedCallers, new java.util.LinkedHashSet<String>(Arrays.asList("native2")));
        eq("equiv allowedOperations", p.allowedOperations, EnumSet.of(ProfileOperation.SINGLE_PUBLISH,
                ProfileOperation.MULTI_EVENT, ProfileOperation.PULSE, ProfileOperation.PERIODIC));
        eq("equiv allowedProtocols", p.allowedProtocols, EnumSet.of(Protocol.UDP, Protocol.TCP, Protocol.BOTH));
        eq("equiv allowedEnvironments", p.allowedEnvironments,
                EnumSet.of(RuntimeEnvironment.TEST_BENCH, RuntimeEnvironment.VEHICLE_PARKED));

        // A few additional positive bounds to prove inclusive ranges.
        admitted("service 1 instance 0", e, baseBuilder().service(1).instance(0).build());
        admitted("service 65535 instance 65535", e, baseBuilder().service(65535).instance(65535).build());
        admitted("group 0 event 0", e, baseBuilder().groups(ints(0)).event(0, null).build());
        admitted("group 65535 event 65535", e, baseBuilder().groups(ints(65535)).event(65535, null).build());
        admitted("count 1000 interval 10 timeout 500", e, baseBuilder().count(1000).intervalMs(10)
                .timeoutMs(500).stopMs(0).build());
        rejected("timeout 30000 exceeds hard cap", e, baseBuilder().count(1).intervalMs(10).timeoutMs(30000)
                .stopMs(0).build(), Reason.HARD_TIMEOUT_EXCEEDED);
        admitted("timeout 25000 under hard cap", e, baseBuilder().count(1).intervalMs(10).timeoutMs(25000)
                .stopMs(0).build());
        admitted("stop 5000", e, baseBuilder().stopMs(5000).build());
        admitted("pulse gap 5000 interval 5000 timeout 500", e, baseBuilder().pulseMode(true)
                .pulseGapMs(5000).intervalMs(5000).timeoutMs(500).stopMs(0).build());
        admitted("payload 65535", e, baseBuilder().payloadBytes(65535).build());
    }
}
