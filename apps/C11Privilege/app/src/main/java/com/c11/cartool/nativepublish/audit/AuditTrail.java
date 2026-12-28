package com.c11.cartool.nativepublish.audit;

import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.jobs.JobClock;

/**
 * 审计发射器（ADR-008）：生成结构化白名单记录并交给 sink；sink 抛任意 Throwable 一律吞掉不影响业务；
 * 时钟故障使用系统时间兜底；非法字段是编程错误抛 IllegalArgumentException。
 * 调用方只能提供保存在作业中的不透明 jobId，绝不能传 jobKey/token/argv/log。
 */
public final class AuditTrail {
    private final AuditSink sink;
    private final JobClock clock;

    public AuditTrail(AuditSink sink, JobClock clock) {
        if (sink == null) throw new IllegalArgumentException("sink 不能为空");
        if (clock == null) throw new IllegalArgumentException("clock 不能为空");
        this.sink = sink;
        this.clock = clock;
    }

    public void emit(AuditEvent event, String jobId, String providerId, String code,
                     OperationState state, EvidenceLevel evidence) {
        AuditRecord record = new AuditRecord(safeNow(), event, jobId, providerId, code, state, evidence);
        try {
            sink.record(record);
        } catch (Throwable ignored) {
            // 审计失败不能改变作业结果/阻塞业务；记录责任由 sink 自身监控，不在此处递归或泄漏原始异常。
        }
    }

    private long safeNow() {
        try {
            long now = clock.nowMs();
            if (now >= 0L) return now;
        } catch (Throwable ignored) { }
        return System.currentTimeMillis();
    }
}
