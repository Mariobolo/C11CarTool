package com.c11.cartool.nativepublish.composition;

import com.c11.cartool.Logger;
import com.c11.cartool.nativepublish.compat.Native2PolicyGate;
import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.audit.AuditTrail;
import com.c11.cartool.nativepublish.audit.JsonLinesAuditSink;
import com.c11.cartool.nativepublish.evidence.NoIndependentEvidenceObserver;
import com.c11.cartool.nativepublish.execution.c11d.C11dHelperBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.jobs.JobEngine;
import com.c11.cartool.nativepublish.jobs.SecureJobIdentityGenerator;
import com.c11.cartool.nativepublish.policy.PolicyEngine;
import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.profile.ReadOnlyJsonProfileRepository;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;
import com.c11.cartool.nativepublish.runtime.GovernedHelperBackend;
import com.c11.cartool.nativepublish.runtime.ReadOnlyProviderHealthProbe;
import com.c11.cartool.nativepublish.runtime.RuntimeJobAuditListener;
import com.c11.cartool.nativepublish.selection.ProviderRequirement;
import com.c11.cartool.nativepublish.selection.ProviderSelector;
import com.c11.cartool.someip.C11dChannelTransport;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.Native2Api;
import com.c11.cartool.someip.Native2JobManager;

import java.io.File;
import java.util.EnumSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * native2 生产组合根（P1-5）：唯一负责创建 native2 专用执行器、c11d 显式执行后端与 job 用例/HTTP 门面。
 *
 * <p>上层（PrivilegeWebServer）只持有 {@link Native2Api} 并调用 {@link #shutdown()}，
 * 不再直接创建旧 Factory/Guard/通道；c11d 后端仅经 {@link HelperExecutionBackend} 协议接入，
 * 不改变 c11d 服务、不增加通道/回退/权限。应用层后续可替换为独立 NativePublishService/JobEngine，
 * 届时本组合根仍只做装配。</p>
 */
public final class Native2Module {
    /** 唯一测试 profile 数据（主资源，随 APK 打包）；缺失/非法时初始化失败，不回退硬编码名单。 */
    private static final String TEST_PROFILE_RESOURCE = "/nativepublish/profiles/test-profiles.json";

    private final ExecutorService executor;
    private final Native2JobManager jobs;
    private final Native2Api api;

    private Native2Module(ExecutorService executor, Native2JobManager jobs, Native2Api api) {
        this.executor = executor;
        this.jobs = jobs;
        this.api = api;
    }

    /**
     * 生产装配（ADR-010 + 运行时治理）：真实 route 属性读取 + 只读 c11d 探活 + ProviderSelector 门禁 +
     * 显式 c11d helper 后端 + 证据投影 + {@code <filesDir>/nativepublish/audit.jsonl} 持久脱敏审计 +
     * 只读测试 profile/Policy 准入。native=2 为仅测试入口，显式上下文为 TEST/native2/TEST_BENCH/c11d-helper。
     *
     * <p>治理基础设施初始化失败时仅令 native=2 fail-closed，不影响底座其他路由；无独立观测时证据不升级。</p>
     */
    public static Native2Module create(EnhancedHelperGuard.RouteState routeState, File dataDir) {
        if (routeState == null) throw new IllegalArgumentException("routeState 不能为空");
        if (dataDir == null) throw new IllegalArgumentException("dataDir 不能为空");
        final ExecutorService ex = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "native2-helper");
                t.setDaemon(true);
                return t;
            }
        });
        try {
            C11dHelperBackend backend = new C11dHelperBackend(new C11dChannelTransport(), routeState, null);
            JobClock clock = new JobClock() {
                @Override public long nowMs() { return System.currentTimeMillis(); }
            };
            AuditTrail audit = null;
            try {
                File auditDir = new File(dataDir, "nativepublish");
                File auditFile = new File(auditDir, "audit.jsonl");
                JsonLinesAuditSink sink = new JsonLinesAuditSink(auditFile);
                audit = new AuditTrail(sink, clock);
            } catch (Throwable t) {
                Logger.warn("Native2", "持久审计 sink 初始化失败，native=2 治理 fail-closed");
            }
            Native2PolicyGate policyGate;
            if (audit == null) {
                policyGate = Native2PolicyGate.unavailable();
            } else {
                try {
                    ReadOnlyJsonProfileRepository profiles = ProfileResourceLoader.loadRepository(TEST_PROFILE_RESOURCE);
                    PolicyEngine policyEngine = new PolicyEngine(profiles, clock);
                    policyGate = new Native2PolicyGate(policyEngine, ProfileTier.TEST, "native2",
                            RuntimeEnvironment.TEST_BENCH, C11dHelperBackend.PROVIDER_ID);
                } catch (Exception t) {
                    // fail-closed 收敛在 native=2：profile 资源缺失/非法时只禁用 native=2，不影响底座其他路由。
                    policyGate = Native2PolicyGate.unavailable();
                    Logger.warn("Native2", "profile 资源加载失败，native=2 准入暂不可用");
                }
            }
            HelperExecutionBackend governedBackend = backend;
            RuntimeJobAuditListener jobListener = null;
            if (audit != null) {
                try {
                    ReadOnlyProviderHealthProbe healthProbe = new ReadOnlyProviderHealthProbe(routeState,
                            new ReadOnlyProviderHealthProbe.Availability() {
                                @Override public boolean isAvailable() {
                                    return com.c11.cartool.C11dChannel.isAvailable();
                                }
                            });
                    ProviderSelector selector = new ProviderSelector(C11dHelperBackend.PROVIDER_ID);
                    selector.register(backend, healthProbe);
                    ProviderRequirement requirement = new ProviderRequirement(
                            EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE,
                                    Capability.PERIODIC),
                            C11dHelperBackend.MAX_HARD_TIMEOUT_MS, true);
                    governedBackend = new GovernedHelperBackend(backend, selector, requirement, audit,
                            NoIndependentEvidenceObserver.INSTANCE, clock);
                    jobListener = new RuntimeJobAuditListener(audit);
                } catch (Throwable t) {
                    // 治理装配失败同样只禁用 native=2，不降级为无审计直通。
                    policyGate = Native2PolicyGate.unavailable();
                    governedBackend = backend;
                    jobListener = null;
                    Logger.warn("Native2", "运行时治理装配失败，native=2 准入 fail-closed");
                }
            }
            JobEngine engine = new JobEngine(governedBackend, ex, clock, new SecureJobIdentityGenerator(),
                    Native2JobManager.DEFAULT_MAX_JOBS, Native2JobManager.DEFAULT_JOB_TTL_MS, jobListener);
            Native2JobManager jobs = new Native2JobManager(engine);
            Native2Api api = new Native2Api(jobs, policyGate);
            return new Native2Module(ex, jobs, api);
        } catch (Throwable t) {
            try { ex.shutdownNow(); } catch (Throwable ignored) { }
            if (t instanceof RuntimeException) throw (RuntimeException) t;
            if (t instanceof Error) throw (Error) t;
            throw new IllegalStateException("native2 模块初始化失败", t);
        }
    }

    /** HTTP 语义门面；仍只含纯 Java 校验/查询/JSON 响应，不接触 Android I/O。 */
    public Native2Api api() { return api; }

    /** 幂等关闭：经兼容门面委托 JobEngine.shutdown（拒绝新 job/取消 pending/中断执行器）。 */
    public void shutdown() {
        try { jobs.shutdown(); } catch (Throwable ignored) { }
        try { executor.shutdownNow(); } catch (Throwable ignored) { }
    }
}
