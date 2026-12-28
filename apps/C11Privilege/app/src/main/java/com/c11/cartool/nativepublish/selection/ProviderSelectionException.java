package com.c11.cartool.nativepublish.selection;

/** Provider 选择拒绝；原因与安全 detail 枚举/机器码，不回显未注册的原始输入或任何凭据。 */
public final class ProviderSelectionException extends Exception {
    public enum Reason {
        UNKNOWN_PROVIDER, PROVIDER_UNAVAILABLE, UNSUPPORTED_CAPABILITY,
        TIMEOUT_EXCEEDS_PROVIDER, SHARED_RESOURCE_NOT_ALLOWED
    }

    public final Reason reason;
    /** 已注册 providerId；未知/非法输入为空串，避免回显任意用户输入。 */
    public final String providerId;
    /** 能力名/安全机器码（如 MAX_28000 / HELPER_DOWN），不含自由文本/凭据。 */
    public final String detail;

    ProviderSelectionException(Reason reason, String providerId, String detail) {
        super(reason + (providerId == null || providerId.isEmpty() ? "" : " provider=" + providerId)
                + (detail == null || detail.isEmpty() ? "" : " detail=" + detail));
        if (reason == null) throw new IllegalArgumentException("reason 不能为空");
        this.reason = reason;
        this.providerId = providerId == null ? "" : providerId;
        this.detail = detail == null ? "" : detail;
    }

    @Override public String toString() {
        return "ProviderSelectionException{reason=" + reason + ", providerId='" + providerId
                + "', detail='" + detail + "'}";
    }
}
