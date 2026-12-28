package com.c11.cartool.nativepublish.selection;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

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

/** P2-3 纯 JVM 自测：Provider 能力/健康显式选择，绝不隐式 fallback/执行。 */
public final class ProviderSelectionSelfTest {
    private static int passed;
    private static int failed;
    private static final StringBuilder report = new StringBuilder();

    private interface Checked { void run() throws Throwable; }

    private ProviderSelectionSelfTest() { }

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

    private static final class FakeBackend implements HelperExecutionBackend {
        final ProviderCapabilities caps;
        int executeCalls;
        int capabilitiesCalls;
        FakeBackend(ProviderCapabilities caps) { this.caps = caps; }
        @Override public ProviderCapabilities capabilities() { capabilitiesCalls++; return caps; }
        @Override public com.c11.cartool.nativepublish.OperationResult execute(HelperExecutionPlan plan) {
            executeCalls++;
            throw new AssertionError("ProviderSelector must never execute backend");
        }
    }

    private static final class FakeProbe implements ProviderHealthProbe {
        ProviderHealth health;
        Throwable fail;
        int calls;
        FakeProbe(ProviderHealth health) { this.health = health; }
        @Override public ProviderHealth check() {
            calls++;
            if (fail instanceof RuntimeException) throw (RuntimeException) fail;
            if (fail instanceof Error) throw (Error) fail;
            return health;
        }
    }

    private static ProviderCapabilities caps(String id, long max, boolean privileged, boolean shared, Capability... cs) {
        return new ProviderCapabilities(id, EnumSet.copyOf(Arrays.asList(cs)), max, privileged, shared);
    }

    private static ProviderRequirement req(long timeout, boolean allowShared, Capability... cs) {
        return new ProviderRequirement(EnumSet.copyOf(Arrays.asList(cs)), timeout, allowShared);
    }

    private static void expectSelection(String name, Checked c, ProviderSelectionException.Reason reason,
                                        String providerId, String detail) throws Exception {
        try {
            c.run();
            check(name + " should fail " + reason, false);
        } catch (ProviderSelectionException e) {
            eq(name + " reason/provider/detail", e.reason + "/" + e.providerId + "/" + e.detail,
                    reason + "/" + providerId + "/" + detail);
        } catch (Throwable t) {
            check(name + " wrong exception " + t, false);
        }
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 1) throw new IllegalArgumentException("usage: ProviderSelectionSelfTest <report-output-path>");
        report.append("ProviderSelectionSelfTest pure JVM; fake backends/probes only\n");
        section("valueObjects", new Checked() { @Override public void run() throws Throwable { valueObjectTests(); } });
        section("registry", new Checked() { @Override public void run() throws Throwable { registryTests(); } });
        section("selection", new Checked() { @Override public void run() throws Throwable { selectionTests(); } });
        section("noFallback", new Checked() { @Override public void run() throws Throwable { noFallbackTests(); } });
        String summary = "SUMMARY passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        report.append(summary).append('\n');
        Files.write(Paths.get(args[0]), report.toString().getBytes(StandardCharsets.UTF_8));
        if (failed > 0) System.exit(1);
    }

    private static void valueObjectTests() {
        ProviderHealth ready = ProviderHealth.ready();
        eq("health ready", ready.status + "/" + ready.reasonCode + "/" + ready.isReady(), "READY//true");
        eq("health degraded not ready", ProviderHealth.degraded("C11D_BUSY").isReady(), false);
        eq("health unavailable not ready", ProviderHealth.unavailable("C11D_DOWN").isReady(), false);
        eq("health degraded reason", ProviderHealth.degraded("C11D_BUSY").reasonCode, "C11D_BUSY");
        eq("health unavailable reason", ProviderHealth.unavailable("C11D_DOWN").reasonCode, "C11D_DOWN");
        // degraded/unavailable factories require non-empty uppercase code.
        expectIae("health degraded empty", new Checked() { @Override public void run() { ProviderHealth.degraded(""); } });
        expectIae("health unavailable null", new Checked() { @Override public void run() { ProviderHealth.unavailable(null); } });
        expectIae("health lowercase reason", new Checked() { @Override public void run() { ProviderHealth.degraded("down"); } });
        expectIae("health spaces reason", new Checked() { @Override public void run() { ProviderHealth.unavailable("DOWN NOW"); } });
        expectIae("health overlong reason", new Checked() { @Override public void run() { ProviderHealth.unavailable("A" + repeat('B', 64)); } });

        final Set<Capability> mutable = EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PULSE);
        final ProviderRequirement r = new ProviderRequirement(mutable, 5000L, false);
        mutable.add(Capability.MULTI_EVENT);
        eq("requirement defensive capability copy", r.requiredCapabilities, EnumSet.of(Capability.SINGLE_PUBLISH, Capability.PULSE));
        eq("requirement timeout/shared", r.requiredTimeoutMs + "/" + r.allowSharedExecutionResources, "5000/false");
        eq("requirement requires", r.requires(Capability.PULSE) + "/" + r.requires(Capability.MULTI_EVENT) + "/" + r.requires(null), "true/false/false");
        try { r.requiredCapabilities.add(Capability.MULTI_EVENT); check("requirement capabilities immutable", false); }
        catch (UnsupportedOperationException e) { check("requirement capabilities immutable", true); }
        expectIae("requirement null capabilities", new Checked() { @Override public void run() { new ProviderRequirement(null, 100L, true); } });
        expectIae("requirement null item", new Checked() { @Override public void run() { new ProviderRequirement(Collections.<Capability>singleton(null), 100L, true); } });
        expectIae("requirement zero timeout", new Checked() { @Override public void run() { new ProviderRequirement(EnumSet.of(Capability.SINGLE_PUBLISH), 0L, true); } });
        expectIae("requirement negative timeout", new Checked() { @Override public void run() { new ProviderRequirement(EnumSet.of(Capability.SINGLE_PUBLISH), -1L, true); } });
        eq("requirement allows empty capability set by value", new ProviderRequirement(EnumSet.noneOf(Capability.class), 1L, true).requiredCapabilities.isEmpty(), true);
    }

    private static void registryTests() {
        final ProviderSelector selector = new ProviderSelector("c11d-helper");
        expectIae("selector null default", new Checked() { @Override public void run() { new ProviderSelector(null); } });
        for (final String bad : new String[] { "", "C11D", "-c11d", "c11 d", "c11/d", "a" + repeat('b', 64) }) {
            expectIae("selector invalid default " + bad.length(), new Checked() { @Override public void run() { new ProviderSelector(bad); } });
        }
        final ProviderCapabilities c = caps("c11d-helper", 28000L, true, true, Capability.SINGLE_PUBLISH);
        final FakeBackend b = new FakeBackend(c);
        expectIae("selector null backend", new Checked() { @Override public void run() { selector.register(null, new FakeProbe(ProviderHealth.ready())); } });
        expectIae("selector null probe", new Checked() { @Override public void run() { selector.register(b, null); } });
        selector.register(b, new FakeProbe(ProviderHealth.ready()));
        expectIae("selector duplicate provider", new Checked() { @Override public void run() { selector.register(new FakeBackend(c), new FakeProbe(ProviderHealth.ready())); } });
        eq("selector registered ids", selector.registeredProviderIds(), Collections.singletonList("c11d-helper"));
        eq("registration reads capabilities once but never probe/execute", b.capabilitiesCalls + "/" + b.executeCalls, "1/0");
        try { selector.registeredProviderIds().add("x"); check("registered ids list immutable", false); }
        catch (UnsupportedOperationException e) { check("registered ids list immutable", true); }
        // ProviderCapabilities itself rejects uppercase id, so a broken backend returning null is covered by IAE at register.
        final HelperExecutionBackend nullCaps = new HelperExecutionBackend() {
            @Override public ProviderCapabilities capabilities() { return null; }
            @Override public com.c11.cartool.nativepublish.OperationResult execute(HelperExecutionPlan plan) { return null; }
        };
        expectIae("selector null capabilities backend", new Checked() { @Override public void run() { selector.register(nullCaps, new FakeProbe(ProviderHealth.ready())); } });
    }

    private static void selectionTests() throws Exception {
        final ProviderCapabilities primaryC = caps("primary", 28000L, true, true,
                Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC);
        final ProviderCapabilities secondaryC = caps("secondary", 30000L, false, false,
                Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC, Capability.LIBRARY_CHECK);
        final FakeBackend primary = new FakeBackend(primaryC);
        final FakeBackend secondary = new FakeBackend(secondaryC);
        final FakeProbe primaryProbe = new FakeProbe(ProviderHealth.ready());
        final FakeProbe secondaryProbe = new FakeProbe(ProviderHealth.ready());
        ProviderSelector selector = new ProviderSelector("primary");
        selector.register(primary, primaryProbe);
        selector.register(secondary, secondaryProbe);

        SelectedProvider byDefault = selector.select(null, req(2600L, true, Capability.SINGLE_PUBLISH));
        eq("default selects primary", byDefault.providerId + "/" + (byDefault.backend == primary) + "/" + (byDefault.capabilities == primaryC), "primary/true/true");
        eq("default health/exe/cap calls", byDefault.health.status + "/" + primaryProbe.calls + "/" + secondaryProbe.calls + "/" + primary.executeCalls + "/" + secondary.executeCalls, "READY/1/0/0/0");
        eq("empty requested falls back to explicit default id (not provider fallback)", selector.select("", req(2600L, true, Capability.SINGLE_PUBLISH)).providerId, "primary");
        SelectedProvider explicit = selector.select("secondary", req(2600L, false, Capability.LIBRARY_CHECK));
        eq("explicit selects only secondary", explicit.providerId + "/" + (explicit.backend == secondary), "secondary/true");
        eq("explicit did not probe primary", primaryProbe.calls + "/" + secondaryProbe.calls, "2/1");
        eq("selection never executes backend", primary.executeCalls + "/" + secondary.executeCalls, "0/0");
        eq("explicit classified capabilities flags", explicit.capabilities.requiresPrivilegedDomain + "/" + explicit.capabilities.sharesExecutionResources, "false/false");

        expectSelection("unknown valid id", new Checked() { @Override public void run() throws Throwable {
            selector.select("nonsecret-missing", req(100L, true, Capability.SINGLE_PUBLISH));
        } }, ProviderSelectionException.Reason.UNKNOWN_PROVIDER, "", "NOT_REGISTERED");
        try { selector.select("SECRET/../bad id", req(100L, true, Capability.SINGLE_PUBLISH)); check("invalid id rejected", false); }
        catch (ProviderSelectionException e) {
            eq("invalid id exception hides raw input", e.reason + "/" + e.providerId + "/" + e.detail + "/" + e.getMessage().contains("SECRET"), "UNKNOWN_PROVIDER//INVALID_PROVIDER_ID/false");
        }
        eq("unknown id probes untouched", primaryProbe.calls + "/" + secondaryProbe.calls, "2/1");

        for (ProviderHealth bad : new ProviderHealth[] { ProviderHealth.unavailable("HELPER_DOWN"), ProviderHealth.degraded("QUEUE_SATURATED") }) {
            primaryProbe.health = bad;
            // only the selected primary is consulted; secondary is healthy but must NOT be tried/fallen back to
            final ProviderHealth badHealth = bad;
            try {
                selector.select(null, req(2600L, true, Capability.SINGLE_PUBLISH));
                check("unhealthy primary rejected " + badHealth.status, false);
            } catch (ProviderSelectionException e) {
                eq("unhealthy primary " + badHealth.status + " detail/provider", e.reason + "/" + e.providerId + "/" + e.detail,
                        "PROVIDER_UNAVAILABLE/primary/" + bad.reasonCode);
            }
        }
        eq("unhealthy primary never falls back or executes", secondaryProbe.calls + "/" + primary.executeCalls + "/" + secondary.executeCalls, "1/0/0");
        primaryProbe.health = ProviderHealth.ready();

        for (Throwable failure : new Throwable[] { new IllegalStateException("probe boom"), new AssertionError("probe error") }) {
            primaryProbe.fail = failure;
            try {
                selector.select("primary", req(100L, true, Capability.SINGLE_PUBLISH));
                check("probe throw rejected " + failure.getClass().getSimpleName(), false);
            } catch (ProviderSelectionException e) {
                eq("probe throw -> unavailable " + failure.getClass().getSimpleName(), e.reason + "/" + e.providerId + "/" + e.detail,
                        "PROVIDER_UNAVAILABLE/primary/HEALTH_CHECK_FAILED");
            }
            primaryProbe.fail = null;
        }
        primaryProbe.health = null;
        try {
            selector.select("primary", req(100L, true, Capability.SINGLE_PUBLISH));
            check("null health rejected", false);
        } catch (ProviderSelectionException e) {
            eq("null health -> unavailable", e.reason + "/" + e.providerId + "/" + e.detail, "PROVIDER_UNAVAILABLE/primary/HEALTH_CHECK_NULL");
        }
        primaryProbe.health = ProviderHealth.ready();
        eq("no fallback from null/unhealthy", secondaryProbe.calls + "/" + primary.executeCalls + "/" + secondary.executeCalls, "1/0/0");

        // capability / timeout / shared-resource gates, on both default and explicit providers.
        expectSelection("unsupported capability", new Checked() { @Override public void run() throws Throwable {
            selector.select("primary", req(2600L, true, Capability.SINGLE_PUBLISH, Capability.PEER_OBSERVATION));
        } }, ProviderSelectionException.Reason.UNSUPPORTED_CAPABILITY, "primary", "PEER_OBSERVATION");
        expectSelection("timeout exceeds provider", new Checked() { @Override public void run() throws Throwable {
            selector.select("primary", req(28001L, true, Capability.SINGLE_PUBLISH));
        } }, ProviderSelectionException.Reason.TIMEOUT_EXCEEDS_PROVIDER, "primary", "MAX_28000");
        eq("timeout exact max accepted", selector.select("primary", req(28000L, true, Capability.SINGLE_PUBLISH)).providerId, "primary");
        expectSelection("shared resource not allowed", new Checked() { @Override public void run() throws Throwable {
            selector.select("primary", req(2600L, false, Capability.SINGLE_PUBLISH));
        } }, ProviderSelectionException.Reason.SHARED_RESOURCE_NOT_ALLOWED, "primary", "SHARED_EXECUTION_RESOURCES");
        eq("secondary allows no-shared requirement", selector.select("secondary", req(2600L, false, Capability.SINGLE_PUBLISH)).providerId, "secondary");
        eq("gates never execute backends", primary.executeCalls + "/" + secondary.executeCalls, "0/0");
        expectIae("select null requirement", new Checked() { @Override public void run() throws Throwable { selector.select("primary", null); } });
        check("probe called per selection (no hidden cache)", primaryProbe.calls >= 3);
        check("selected toString contains no credential fields", byDefault.toString().contains("providerId='primary'") && !byDefault.toString().contains("jobKey") && !byDefault.toString().contains("token"));
        eq("health ready toString safe", readyStringSafe(), true);
    }

    private static boolean readyStringSafe() {
        String s = ProviderHealth.ready().toString();
        return s.contains("READY") && !s.contains("token") && !s.contains("jobKey");
    }

    private static void noFallbackTests() throws Exception {
        final ProviderCapabilities badPrimary = caps("alpha", 28000L, true, true, Capability.SINGLE_PUBLISH);
        final ProviderCapabilities goodSecondary = caps("beta", 28000L, false, false,
                Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE);
        final FakeBackend alpha = new FakeBackend(badPrimary);
        final FakeBackend beta = new FakeBackend(goodSecondary);
        final FakeProbe alphaProbe = new FakeProbe(ProviderHealth.ready());
        final FakeProbe betaProbe = new FakeProbe(ProviderHealth.ready());
        final ProviderSelector selector = new ProviderSelector("alpha");
        selector.register(alpha, alphaProbe);
        selector.register(beta, betaProbe);

        // alpha lacks MULTI_EVENT although beta supports it: failure must not auto-try beta.
        expectSelection("unsupported on chosen alpha never tries beta", new Checked() { @Override public void run() throws Throwable {
            selector.select(null, req(1000L, false, Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT));
        } }, ProviderSelectionException.Reason.UNSUPPORTED_CAPABILITY, "alpha", "MULTI_EVENT");
        eq("beta probe/executions untouched on alpha capability failure", betaProbe.calls + "/" + alpha.executeCalls + "/" + beta.executeCalls, "0/0/0");
        // alpha unhealthy, beta ready: default selection fails, no fallback.
        alphaProbe.health = ProviderHealth.unavailable("ALPHA_DOWN");
        expectSelection("unhealthy alpha never tries ready beta", new Checked() { @Override public void run() throws Throwable {
            selector.select(null, req(1000L, true, Capability.SINGLE_PUBLISH));
        } }, ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE, "alpha", "ALPHA_DOWN");
        eq("beta probe untouched when alpha unavailable", betaProbe.calls + "/" + alphaProbe.calls, "0/2");
        // Explicit beta call is allowed and uses beta only.
        SelectedProvider explicitBeta = selector.select("beta", req(1000L, false, Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT));
        eq("explicit beta succeeds without probing alpha again", explicitBeta.providerId + "/" + alphaProbe.calls + "/" + betaProbe.calls, "beta/2/1");
        eq("explicit beta still no execute", alpha.executeCalls + "/" + beta.executeCalls, "0/0");

        // Registration order must not matter for selection (no first-healthy scan).
        final ProviderSelector reverseDefault = new ProviderSelector("beta");
        reverseDefault.register(alpha, alphaProbe);
        reverseDefault.register(beta, betaProbe);
        eq("default beta selected despite alpha registered first", reverseDefault.select(null, req(1000L, true, Capability.SINGLE_PUBLISH)).providerId, "beta");
        eq("reverse default did not probe alpha", alphaProbe.calls, 2);
    }

    private static String repeat(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }
}
