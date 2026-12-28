package com.c11.cartool.nativepublish.evidence;

import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

import java.util.List;

/**
 * 独立证据观测端口：在 Provider 返回后，由独立于 Provider 自报的来源产生显式观测。
 *
 * <p>实现不得把 raw.result 的 evidence/exitCode/logTail 复制成 PEER/EFFECT 观测，也不得返回凭据；
 * 只能报告实际独立观察到的生命周期/对端/业务事实。没有观测返回空列表，异常由调用方按空处理。
 * 不改变源结果；提升等级只交给 {@link EvidenceProjector}。</p>
 */
public interface EvidenceObserver {
    List<EvidenceObservation> observe(HelperExecutionPlan plan, OperationResult raw);
}
