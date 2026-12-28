package com.c11.cartool.nativepublish.runtime;

import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.audit.AuditEvent;
import com.c11.cartool.nativepublish.audit.AuditTrail;
import com.c11.cartool.nativepublish.jobs.JobLifecycleListener;

/**
 * 将 JobEngine 生命周期事实转换为固定 schema 的脱敏审计记录；只读 jobId/providerId/终态结构化字段。
 */
public final class RuntimeJobAuditListener implements JobLifecycleListener {
    private final AuditTrail audit;

    public RuntimeJobAuditListener(AuditTrail audit) {
        if (audit == null) throw new IllegalArgumentException("audit 不能为空");
        this.audit = audit;
    }

    @Override public void onAccepted(String jobId, String providerId) {
        audit.emit(AuditEvent.JOB_ACCEPTED, jobId, providerId, "JOB_ACCEPTED", OperationState.PENDING, EvidenceLevel.NONE);
    }

    @Override public void onRejected(String providerId, String code) {
        audit.emit(AuditEvent.JOB_REJECTED, null, providerId, safeCode(code, "JOB_REJECTED"), null, null);
    }

    @Override public void onFinished(String jobId, String providerId, OperationResult result) {
        if (result == null) return;
        String code = result.error == null ? "JOB_OK" : safeCode(result.error.code, "JOB_FINISHED");
        audit.emit(AuditEvent.JOB_FINISHED, jobId, providerId, code, result.state, result.evidence);
    }

    static String safeCode(String raw, String fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 64));
        for (int i = 0; i < raw.length() && sb.length() < 64; i++) {
            char c = Character.toUpperCase(raw.charAt(i));
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
            if (sb.length() == 0 && !(c >= 'A' && c <= 'Z')) sb.append('X');
            sb.append(ok ? c : '_');
        }
        return sb.length() == 0 ? fallback : sb.substring(0, Math.min(sb.length(), 64));
    }
}
