package com.c11.cartool.nativepublish.evidence;

import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

import java.util.Collections;
import java.util.List;

/**
 * 明确的无独立观测实现：当前 c11d 执行链尚无独立对端/业务回读来源，不臆造观测。
 * 接线后后端自报最多保留 PROVIDER_REPORTED，deliveredKnown 始终为 false；后续可由真实观察者替换。
 */
public final class NoIndependentEvidenceObserver implements EvidenceObserver {
    public static final NoIndependentEvidenceObserver INSTANCE = new NoIndependentEvidenceObserver();
    private NoIndependentEvidenceObserver() { }

    @Override public List<EvidenceObservation> observe(HelperExecutionPlan plan, OperationResult raw) {
        return Collections.emptyList();
    }
}
