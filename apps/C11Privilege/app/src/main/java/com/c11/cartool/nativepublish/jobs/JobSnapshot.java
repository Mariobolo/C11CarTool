package com.c11.cartool.nativepublish.jobs;

import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;

/** 不可变作业快照：不含 jobKey/argv；终态必有 result 且 result.state 一致，非终态 result=null。 */
public final class JobSnapshot {
    public final String jobId;
    public final OperationState state;
    public final boolean terminal;
    public final OperationResult result;
    public final long createdAtMs;
    public final long startedAtMs;
    public final long finishedAtMs;
    public final long hardTimeoutMs;
    public final boolean cancelRequested;

    JobSnapshot(String jobId, OperationState state, OperationResult result, long createdAtMs,
                long startedAtMs, long finishedAtMs, long hardTimeoutMs, boolean cancelRequested) {
        if (jobId == null || jobId.isEmpty()) throw new IllegalArgumentException("jobId 不能为空");
        if (state == null) throw new IllegalArgumentException("state 不能为空");
        if (state.isTerminal()) {
            if (result == null) throw new IllegalArgumentException("终态快照必须带 result");
            if (result.state != state) throw new IllegalArgumentException("result.state 与作业 state 不一致");
        } else if (result != null) {
            throw new IllegalArgumentException("非终态快照 result 必须为空");
        }
        this.jobId = jobId;
        this.state = state;
        this.terminal = state.isTerminal();
        this.result = result;
        this.createdAtMs = createdAtMs;
        this.startedAtMs = startedAtMs;
        this.finishedAtMs = finishedAtMs;
        this.hardTimeoutMs = hardTimeoutMs;
        this.cancelRequested = cancelRequested;
    }

    /** 仅当终态结果具有独立对端/效果证据时才可能为 true；本引擎自身从不提升证据。 */
    public boolean deliveredKnown() {
        return result != null && result.deliveredKnown();
    }

    @Override public String toString() {
        return "JobSnapshot{jobId='" + jobId + "', state=" + state + ", terminal=" + terminal
                + ", cancelRequested=" + cancelRequested + ", createdAtMs=" + createdAtMs
                + ", startedAtMs=" + startedAtMs + ", finishedAtMs=" + finishedAtMs
                + ", hardTimeoutMs=" + hardTimeoutMs + ", result=" + result + "}";
    }
}
