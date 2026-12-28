package com.c11.cartool.nativepublish.profile;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 审批元数据（ADR-004/ADR-009）。PENDING/REVOKED 不携带审批人/时间，避免伪造批准信息；
 * APPROVED 必须有安全审批标签、批准时间与晚于批准时间的到期时间。
 */
public final class ProfileApproval {
    public enum Status { PENDING, APPROVED, REVOKED }

    private static final Pattern APPROVER = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    public final Status status;
    /** 审批角色/工单/fixture 的安全标签；仅 APPROVED 非空。 */
    public final String approvedBy;
    public final long approvedAtMs;
    public final long expiresAtMs;

    private ProfileApproval(Status status, String approvedBy, long approvedAtMs, long expiresAtMs) {
        if (status == null) throw new IllegalArgumentException("approval status 不能为空");
        if (approvedBy == null || approvedBy.isEmpty()) throw new IllegalArgumentException("approvedBy 不能为空");
        if (approvedAtMs <= 0L) throw new IllegalArgumentException("approvedAtMs 必须 > 0");
        if (expiresAtMs <= approvedAtMs) throw new IllegalArgumentException("expiresAtMs 必须 > approvedAtMs");
        this.status = status;
        this.approvedBy = approvedBy;
        this.approvedAtMs = approvedAtMs;
        this.expiresAtMs = expiresAtMs;
    }

    private ProfileApproval(Status status) {
        if (status == null) throw new IllegalArgumentException("approval status 不能为空");
        this.status = status;
        this.approvedBy = "";
        this.approvedAtMs = 0L;
        this.expiresAtMs = 0L;
    }

    public static ProfileApproval pending() { return new ProfileApproval(Status.PENDING); }

    public static ProfileApproval revoked() { return new ProfileApproval(Status.REVOKED); }

    public static ProfileApproval approved(String approvedBy, long approvedAtMs, long expiresAtMs) {
        if (approvedBy == null || !APPROVER.matcher(approvedBy).matches()) {
            throw new IllegalArgumentException("approvedBy 必须为安全标签（小写字母数字及 _.-，1..64）");
        }
        if (approvedAtMs <= 0L) throw new IllegalArgumentException("approvedAtMs 必须 > 0");
        if (expiresAtMs <= approvedAtMs) throw new IllegalArgumentException("expiresAtMs 必须 > approvedAtMs");
        return new ProfileApproval(Status.APPROVED, approvedBy, approvedAtMs, expiresAtMs);
    }

    public boolean isApproved() { return status == Status.APPROVED; }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ProfileApproval)) return false;
        ProfileApproval that = (ProfileApproval) o;
        return status == that.status && approvedAtMs == that.approvedAtMs
                && expiresAtMs == that.expiresAtMs && approvedBy.equals(that.approvedBy);
    }

    @Override public int hashCode() {
        return Objects.hash(status, approvedBy, Long.valueOf(approvedAtMs), Long.valueOf(expiresAtMs));
    }

    @Override public String toString() {
        return "ProfileApproval{status=" + status + ", approvedBy='" + approvedBy
                + "', approvedAtMs=" + approvedAtMs + ", expiresAtMs=" + expiresAtMs + "}";
    }
}
