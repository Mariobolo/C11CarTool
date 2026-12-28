package com.c11.cartool.nativepublish.audit;

/** 审计事件类别（ADR-008）；不携带自由文本 payload。 */
public enum AuditEvent {
    PROVIDER_SELECTED,
    PROVIDER_SELECTION_REJECTED,
    JOB_ACCEPTED,
    JOB_REJECTED,
    JOB_FINISHED
}
