package com.c11.cartool.nativepublish.runtime;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.audit.AuditEvent;
import com.c11.cartool.nativepublish.audit.AuditTrail;
import com.c11.cartool.nativepublish.evidence.EvidenceObservation;
import com.c11.cartool.nativepublish.evidence.EvidenceObserver;
import com.c11.cartool.nativepublish.evidence.EvidenceProjector;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.selection.ProviderRequirement;
import com.c11.cartool.nativepublish.selection.ProviderSelectionException;
import com.c11.cartool.nativepublish.selection.ProviderSelector;
import com.c11.cartool.nativepublish.selection.SelectedProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 运行时受管执行装饰器：每次 execute 先经 ProviderSelector 做只读健康/能力门禁，
 * 在调用真实后端前发出 PROVIDER_SELECTED 审计；健康不通过时不触碰后端、返回未尝试的显式失败。
 *
 * <p>执行后应用 {@link EvidenceProjector}：后端自报最多保留 PROVIDER_REPORTED，只有显式独立观测才可升级；
 * 观察者异常/缺失按无观测处理，不伪造送达。取消/超时等非终态或未尝试结果不会被升级。</p>
 */
public final class GovernedHelperBackend implements HelperExecutionBackend {
    private final HelperExecutionBackend delegate;
    private final ProviderSelector selector;
    private final ProviderRequirement requirement;
    private final AuditTrail audit;
    private final EvidenceObserver observer;
    private final JobClock clock;
    private final String providerId;

    public GovernedHelperBackend(HelperExecutionBackend delegate, ProviderSelector selector,
                                 ProviderRequirement requirement, AuditTrail audit,
                                 EvidenceObserver observer, JobClock clock) {
        if (delegate == null || selector == null || requirement == null || audit == null
                || observer == null || clock == null) {
            throw new IllegalArgumentException("GovernedHelperBackend 依赖不能为空");
        }
        ProviderCapabilities caps = delegate.capabilities();
        if (caps == null || caps.providerId == null || caps.providerId.isEmpty()) {
            throw new IllegalArgumentException("delegate capabilities/providerId 无效");
        }
        this.delegate = delegate;
        this.selector = selector;
        this.requirement = requirement;
        this.audit = audit;
        this.observer = observer;
        this.clock = clock;
        this.providerId = caps.providerId;
    }

    @Override public ProviderCapabilities capabilities() { return delegate.capabilities(); }

    @Override public OperationResult execute(HelperExecutionPlan plan) {
        if (plan == null) throw new IllegalArgumentException("plan 不能为空");
        final long startedAt = safeNow();
        final SelectedProvider selected;
        try {
            selected = selector.select(providerId, requirement);
        } catch (ProviderSelectionException e) {
            String rejectCode = rejectCode(e);
            audit.emit(AuditEvent.PROVIDER_SELECTION_REJECTED, null, providerId, rejectCode, null, null);
            boolean unavailable = "ROUTE_NOT_READY".equals(rejectCode) || "EXEC_FAILED".equals(rejectCode);
            OperationError error = new OperationError(rejectCode,
                    "ROUTE_NOT_READY".equals(rejectCode) ? ErrorCategory.NOT_ADMITTED : ErrorCategory.EXECUTION_FAILED,
                    "Provider 只读健康/选择门禁拒绝：" + e.reason.name()
                            + (e.detail == null || e.detail.isEmpty() ? "" : " / " + e.detail),
                    unavailable);
            return OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE, error,
                    Collections.singletonList("未调用执行后端；不会自动切换其他 Provider"), elapsed(startedAt));
        }
        audit.emit(AuditEvent.PROVIDER_SELECTED, null, providerId, "PROVIDER_SELECTED", null, null);
        OperationResult raw = selected.backend.execute(plan);
        if (raw == null || !raw.state.isTerminal()) return raw; // JobEngine 负责归一化为保守 UNKNOWN
        List<EvidenceObservation> observations = Collections.emptyList();
        try {
            List<EvidenceObservation> observed = observer.observe(plan, raw);
            if (observed != null && !observed.isEmpty()) {
                ArrayList<EvidenceObservation> copy = new ArrayList<EvidenceObservation>(observed.size());
                for (EvidenceObservation o : observed) {
                    if (o == null) throw new IllegalArgumentException("observation null");
                    copy.add(o);
                }
                observations = copy;
            }
        } catch (Throwable t) {
            observations = Collections.emptyList(); // 观察者故障=无独立证据，不能升级
        }
        return EvidenceProjector.project(raw, observations);
    }

    /** 保持旧 native2 终态 status 兼容：route 未就绪为 ROUTE_NOT_READY，其余不可用/门禁失败为未尝试的 EXEC_FAILED。 */
    private static String rejectCode(ProviderSelectionException e) {
        if (e.reason == ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE
                && "ROUTE_NOT_READY".equals(e.detail)) {
            return "ROUTE_NOT_READY";
        }
        return "EXEC_FAILED";
    }

    private long safeNow() {
        try { return clock.nowMs(); } catch (Throwable t) { return System.currentTimeMillis(); }
    }

    private long elapsed(long startedAt) {
        long d = safeNow() - startedAt;
        return d < 0L ? 0L : d;
    }
}
