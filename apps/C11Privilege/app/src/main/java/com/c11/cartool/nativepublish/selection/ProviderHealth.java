package com.c11.cartool.nativepublish.selection;

/** 只读健康快照：只有 READY 可选；DEGRADED/UNAVAILABLE 一律拒绝，原因只允许安全机器码。 */
public final class ProviderHealth {
    public enum Status { READY, DEGRADED, UNAVAILABLE }
    private static final String CODE = "[A-Z][A-Z0-9_.-]{0,63}";

    public final Status status;
    public final String reasonCode;

    private ProviderHealth(Status status, String reasonCode) {
        if (status == null) throw new IllegalArgumentException("status 不能为空");
        if (reasonCode == null) reasonCode = "";
        if (!reasonCode.isEmpty() && !reasonCode.matches(CODE)) {
            throw new IllegalArgumentException("reasonCode 必须为安全大写机器码");
        }
        if (status == Status.READY && !reasonCode.isEmpty()) {
            throw new IllegalArgumentException("READY 不应带失败 reasonCode");
        }
        if (status != Status.READY && reasonCode.isEmpty()) {
            throw new IllegalArgumentException("非 READY 必须带 reasonCode");
        }
        this.status = status;
        this.reasonCode = reasonCode;
    }

    public static ProviderHealth ready() { return new ProviderHealth(Status.READY, ""); }
    public static ProviderHealth degraded(String reasonCode) { return new ProviderHealth(Status.DEGRADED, reasonCode); }
    public static ProviderHealth unavailable(String reasonCode) { return new ProviderHealth(Status.UNAVAILABLE, reasonCode); }

    public boolean isReady() { return status == Status.READY; }

    @Override public String toString() {
        return "ProviderHealth{status=" + status + ", reasonCode='" + reasonCode + "'}";
    }
}
