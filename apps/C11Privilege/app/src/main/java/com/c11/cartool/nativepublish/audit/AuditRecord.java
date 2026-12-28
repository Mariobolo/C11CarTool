package com.c11.cartool.nativepublish.audit;

import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationState;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 不可变审计记录（ADR-008）：字段白名单固定，无 jobKey/token/argv/logTail/任意 message。
 * 安全靠结构保证；自由文本不能进入记录，code/detail 仅安全机器码。
 */
public final class AuditRecord {
    private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern PROVIDER_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_.-]{0,63}");

    public final long atMs;
    public final AuditEvent event;
    public final String jobId;
    public final String providerId;
    public final String code;
    public final OperationState state;
    public final EvidenceLevel evidence;

    public AuditRecord(long atMs, AuditEvent event, String jobId, String providerId, String code,
                       OperationState state, EvidenceLevel evidence) {
        if (atMs < 0L) throw new IllegalArgumentException("atMs 不能为负");
        if (event == null) throw new IllegalArgumentException("event 不能为空");
        if (jobId != null && !JOB_ID.matcher(jobId).matches()) {
            throw new IllegalArgumentException("jobId 必须为不透明安全标识（1..64 位字母数字下划线短横）");
        }
        if (providerId != null && !PROVIDER_ID.matcher(providerId).matches()) {
            throw new IllegalArgumentException("providerId 必须为小写安全标识");
        }
        if (code != null && !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("code 必须为安全大写机器码，禁止自由文本");
        }
        this.atMs = atMs;
        this.event = event;
        this.jobId = jobId;
        this.providerId = providerId;
        this.code = code;
        this.state = state;
        this.evidence = evidence;
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AuditRecord)) return false;
        AuditRecord that = (AuditRecord) o;
        return atMs == that.atMs && event == that.event && Objects.equals(jobId, that.jobId)
                && Objects.equals(providerId, that.providerId) && Objects.equals(code, that.code)
                && state == that.state && evidence == that.evidence;
    }

    @Override public int hashCode() {
        return Objects.hash(Long.valueOf(atMs), event, jobId, providerId, code, state, evidence);
    }

    @Override public String toString() {
        return "AuditRecord{atMs=" + atMs + ", event=" + event + ", jobId='" + jobId
                + "', providerId='" + providerId + "', code='" + code + "', state=" + state
                + ", evidence=" + evidence + "}";
    }
}
