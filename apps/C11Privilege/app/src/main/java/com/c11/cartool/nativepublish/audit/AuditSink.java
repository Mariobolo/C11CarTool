package com.c11.cartool.nativepublish.audit;

/** 审计 sink 端口（ADR-008）；实现应快速/有界且不阻塞业务，异常由 AuditTrail 隔离。 */
public interface AuditSink {
    void record(AuditRecord record);
}
