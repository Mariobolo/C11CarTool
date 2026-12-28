package com.c11.cartool.nativepublish.execution.c11d;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.compat.LegacyNativeResultMapper;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.someip.C11dHelperStarter;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.PrivilegedCommandTransport;

import java.util.Collections;
import java.util.EnumSet;

/**
 * c11d 特权 helper 执行后端（ADR-005，P1-4 过渡适配器）。
 *
 * <p>只复用既有 {@link EnhancedHelperGuard.Guard} + {@link C11dHelperStarter} 的安全执行链，
 * 再经 {@link LegacyNativeResultMapper} 统一结果；不复制超时/强杀逻辑、不直接调用 c11d 以外的通道、
 * 不 fallback/不重启服务。每个计划新建独立 Guard（携带该计划的 hardTimeoutMs），行为与 rc.20 等价。</p>
 */
public final class C11dHelperBackend implements HelperExecutionBackend {
    public static final String PROVIDER_ID = "c11d-helper";
    public static final long MAX_HARD_TIMEOUT_MS = 28000L;
    /** Starter 的最大内部期限余量 + 1：低于等于该值 Starter 会拒绝，后端先行未尝试拒绝。 */
    public static final long MIN_HARD_TIMEOUT_MS = C11dHelperStarter.CHANNEL_DEADLINE_MARGIN_MS + 1L;

    private static final ProviderCapabilities CAPABILITIES = new ProviderCapabilities(
            PROVIDER_ID,
            EnumSet.of(Capability.SINGLE_PUBLISH, Capability.MULTI_EVENT, Capability.PULSE, Capability.PERIODIC),
            MAX_HARD_TIMEOUT_MS, true, true);

    private final PrivilegedCommandTransport transport;
    private final EnhancedHelperGuard.RouteState routeState;
    private final EnhancedHelperGuard.Clock clock;

    /**
     * @param transport 已存在的特权传输（生产用 C11dChannelTransport，测试用假实现），不能为空
     * @param routeState 路由状态读取器；null 时 Guard 按既有语义返回 ROUTE_NOT_READY（不启动）
     * @param clock 可注入时钟，便于 JVM 测试；null 用 Guard 的系统时钟
     */
    public C11dHelperBackend(PrivilegedCommandTransport transport,
                             EnhancedHelperGuard.RouteState routeState,
                             EnhancedHelperGuard.Clock clock) {
        if (transport == null) throw new IllegalArgumentException("transport 不能为空");
        this.transport = transport;
        this.routeState = routeState;
        this.clock = clock;
    }

    @Override public ProviderCapabilities capabilities() { return CAPABILITIES; }

    @Override public OperationResult execute(HelperExecutionPlan plan) {
        if (plan == null) throw new IllegalArgumentException("plan 不能为空");
        final long hardTimeoutMs = plan.hardTimeoutMs();
        if (hardTimeoutMs < MIN_HARD_TIMEOUT_MS || hardTimeoutMs > MAX_HARD_TIMEOUT_MS) {
            // 未读 route、未触碰传输：计划期限不在 c11d 后端可执行范围内。
            return OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                    new OperationError("HARD_TIMEOUT_OUT_OF_RANGE", ErrorCategory.NOT_ADMITTED,
                            "hardTimeoutMs=" + hardTimeoutMs + " 超出 c11d-helper 允许范围 "
                                    + MIN_HARD_TIMEOUT_MS + ".." + MAX_HARD_TIMEOUT_MS, false),
                    Collections.<String>emptyList(), 0L);
        }
        C11dHelperStarter starter = new C11dHelperStarter(transport, hardTimeoutMs);
        // 与 rc.20 原桥行为等价：每请求独立 Guard、无节流间隔、随后走共享 Guard 核心。
        EnhancedHelperGuard.Guard guard = new EnhancedHelperGuard.Guard(routeState, 0L, starter, clock);
        EnhancedHelperGuard.Result legacy = guard.runPlan(plan);
        return LegacyNativeResultMapper.fromGuardResult(legacy);
    }
}
