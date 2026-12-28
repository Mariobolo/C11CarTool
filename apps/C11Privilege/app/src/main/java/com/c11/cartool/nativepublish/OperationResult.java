package com.c11.cartool.nativepublish;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 一次原生发布操作的不可变结果（ADR-003）。成功/证据/错误分离：
 * {@code COMPLETED} 只表示 Provider 确认流程完成，{@code deliveredKnown()} 仅在独立对端/效果证据下为真。
 */
public final class OperationResult {
    public final OperationState state;
    public final boolean attempted;
    public final Integer exitCode;
    public final EvidenceLevel evidence;
    public final OperationError error;
    public final List<String> warnings;
    public final long durationMs;
    /** 人类可读的简要结果摘要（兼容旧 reason；不得含凭据）。 */
    public final String summary;
    /** 有界诊断尾部（provider/helper 输出或错误摘要；不得含凭据）。 */
    public final String logTail;

    private OperationResult(OperationState state, boolean attempted, Integer exitCode, EvidenceLevel evidence,
                            OperationError error, List<String> warnings, long durationMs,
                            String summary, String logTail) {
        this.state = state;
        this.attempted = attempted;
        this.exitCode = exitCode;
        this.evidence = evidence;
        this.error = error;
        this.warnings = Collections.unmodifiableList(new ArrayList<String>(warnings));
        this.durationMs = durationMs;
        this.summary = summary == null ? "" : summary;
        this.logTail = logTail == null ? "" : logTail;
    }

    /** 尚未开始：未尝试、无退出码、无证据、无错误。 */
    public static OperationResult pending() {
        return new OperationResult(OperationState.PENDING, false, null, EvidenceLevel.NONE, null,
                Collections.<String>emptyList(), 0L, "", "");
    }

    /** 运行中快照：尚无结果/错误/退出码；attempted 表示 Provider 是否已确认开始执行。 */
    public static OperationResult running(boolean attempted) {
        return new OperationResult(OperationState.RUNNING, attempted, null, EvidenceLevel.NONE, null,
                Collections.<String>emptyList(), 0L, "", "");
    }

    /**
     * 构造终态结果并校验不变量。适配层必须如实给出 attempted/evidence；无法确认时用 UNKNOWN。
     */
    public static OperationResult terminal(OperationState state, boolean attempted, Integer exitCode,
                                           EvidenceLevel evidence, OperationError error,
                                           List<String> warnings, long durationMs) {
        return terminal(state, attempted, exitCode, evidence, error, warnings, durationMs, "", "");
    }

    /**
     * 完整终态工厂：在保留全部结果/证据不变量的同时携带可展示摘要与有界诊断尾部。
     * {@code summary}/{@code logTail} 不得承载 token/jobKey 等凭据；null 归一为空串。
     */
    public static OperationResult terminal(OperationState state, boolean attempted, Integer exitCode,
                                           EvidenceLevel evidence, OperationError error,
                                           List<String> warnings, long durationMs,
                                           String summary, String logTail) {
        if (state == null || !state.isTerminal()) {
            throw new IllegalArgumentException("terminal 需要终态 state");
        }
        if (evidence == null) throw new IllegalArgumentException("evidence 不能为空");
        if (warnings == null) warnings = Collections.emptyList();
        List<String> copied = new ArrayList<String>(warnings.size());
        for (String w : warnings) {
            if (w == null) throw new IllegalArgumentException("warnings 不能包含 null");
            copied.add(w);
        }
        if (durationMs < 0L) throw new IllegalArgumentException("durationMs 不能为负");

        if (!attempted) {
            if (exitCode != null) throw new IllegalArgumentException("未尝试执行不能有 exitCode");
            if (evidence != EvidenceLevel.NONE) throw new IllegalArgumentException("未尝试执行证据只能为 NONE");
            if (state == OperationState.COMPLETED || state == OperationState.TIMED_OUT) {
                throw new IllegalArgumentException("未尝试执行不能是 COMPLETED/TIMED_OUT");
            }
        }
        if (state == OperationState.COMPLETED) {
            if (!attempted) throw new IllegalArgumentException("COMPLETED 必须 attempted=true");
            if (error != null) throw new IllegalArgumentException("COMPLETED 不能携带 error");
            if (exitCode != null && exitCode.intValue() != 0) {
                throw new IllegalArgumentException("COMPLETED 的退出码只能为 0 或未知(null)");
            }
            if (!evidence.atLeast(EvidenceLevel.PROVIDER_REPORTED)) {
                throw new IllegalArgumentException("COMPLETED 至少需要 PROVIDER_REPORTED 证据");
            }
        } else {
            if (error == null) throw new IllegalArgumentException(state + " 必须携带 error");
        }
        if (evidence.atLeast(EvidenceLevel.PROVIDER_REPORTED) && !attempted) {
            throw new IllegalArgumentException("PROVIDER_REPORTED 及以上证据需要 attempted=true");
        }
        if (evidence.atLeast(EvidenceLevel.PEER_OBSERVED) && state != OperationState.COMPLETED) {
            throw new IllegalArgumentException("PEER_OBSERVED/EFFECT_VERIFIED 只能属于 COMPLETED 结果");
        }
        return new OperationResult(state, attempted, exitCode, evidence, error, copied, durationMs,
                summary, logTail);
    }

    /** 返回仅补充摘要/诊断尾部的新结果，其他字段与不变量保持不变。 */
    public OperationResult withDiagnostics(String newSummary, String newLogTail) {
        return new OperationResult(state, attempted, exitCode, evidence, error, warnings, durationMs,
                newSummary, newLogTail);
    }

    /** 只有独立对端或业务效果证据才为 true；Provider 自报/lifecycle/退出 0 都不算送达。 */
    public boolean deliveredKnown() {
        return evidence.provesDelivery();
    }

    public boolean ok() {
        return state == OperationState.COMPLETED;
    }

    public boolean isTerminal() { return state.isTerminal(); }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OperationResult)) return false;
        OperationResult that = (OperationResult) o;
        return attempted == that.attempted && durationMs == that.durationMs
                && state == that.state && Objects.equals(exitCode, that.exitCode)
                && evidence == that.evidence && Objects.equals(error, that.error)
                && warnings.equals(that.warnings) && summary.equals(that.summary)
                && logTail.equals(that.logTail);
    }

    @Override public int hashCode() {
        return Objects.hash(state, Boolean.valueOf(attempted), exitCode, evidence, error, warnings,
                Long.valueOf(durationMs), summary, logTail);
    }

    @Override public String toString() {
        return "OperationResult{state=" + state + ", attempted=" + attempted + ", exitCode=" + exitCode
                + ", evidence=" + evidence + ", error=" + error + ", warnings=" + warnings
                + ", durationMs=" + durationMs + ", summary='" + summary + "', logTailLength=" + logTail.length()
                + ", deliveredKnown=" + deliveredKnown() + "}";
    }
}
