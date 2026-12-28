package com.c11.cartool.nativepublish.policy;

/** Policy 拒绝原因（ADR-009）；field/detail 只含安全字段路径/机器码，不回显原始输入或凭据。 */
public final class PolicyRejectionException extends Exception {
    public enum Reason {
        CLOCK_UNAVAILABLE,
        PROFILE_REPOSITORY_FAILURE,
        UNKNOWN_PROFILE,
        APP_NAME_MISMATCH,
        TIER_MISMATCH,
        PROFILE_NOT_YET_VALID,
        PROFILE_EXPIRED,
        APPROVAL_NOT_APPROVED,
        APPROVAL_NOT_YET_VALID,
        APPROVAL_EXPIRED,
        CALLER_NOT_ALLOWED,
        ENVIRONMENT_NOT_ALLOWED,
        PROVIDER_NOT_ALLOWED,
        OPERATION_NOT_ALLOWED,
        SERVICE_OUT_OF_RANGE,
        INSTANCE_OUT_OF_RANGE,
        GROUPS_REQUIRED,
        TOO_MANY_GROUPS,
        GROUP_OUT_OF_RANGE,
        EVENTS_REQUIRED,
        TOO_MANY_EVENTS,
        EVENT_OUT_OF_RANGE,
        PROTOCOL_NOT_ALLOWED,
        COUNT_OUT_OF_RANGE,
        INTERVAL_OUT_OF_RANGE,
        TIMEOUT_OUT_OF_RANGE,
        STOP_OUT_OF_RANGE,
        PULSE_GAP_OUT_OF_RANGE,
        PULSE_GAP_EXCEEDS_INTERVAL,
        PAYLOAD_OUT_OF_RANGE,
        HARD_TIMEOUT_EXCEEDED,
        EVIDENCE_UNSUPPORTED
    }

    public final Reason reason;
    public final String field;
    public final String detail;

    public PolicyRejectionException(Reason reason, String field, String detail) {
        super((reason == null ? "UNKNOWN" : reason.name())
                + (field == null || field.isEmpty() ? "" : " [" + field + "]")
                + (detail == null || detail.isEmpty() ? "" : " " + detail));
        if (reason == null) throw new IllegalArgumentException("reason 不能为空");
        this.reason = reason;
        this.field = field == null ? "" : field;
        this.detail = detail == null ? "" : detail;
    }

    @Override public String toString() {
        return "PolicyRejectionException{reason=" + reason + ", field='" + field
                + "', detail='" + detail + "'}";
    }
}
