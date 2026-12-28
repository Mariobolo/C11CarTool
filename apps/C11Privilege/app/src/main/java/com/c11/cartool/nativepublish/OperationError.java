package com.c11.cartool.nativepublish;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 不可变操作错误（ADR-003）。只保存可安全展示/审计的分类与说明，不承载 token、jobKey 等凭据。
 */
public final class OperationError {
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_.-]{0,63}");

    public final String code;
    public final ErrorCategory category;
    public final String message;
    public final boolean retryable;

    public OperationError(String code, ErrorCategory category, String message, boolean retryable) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("code 必须为 1..64 位大写机器码（A-Z0-9_.-）");
        }
        if (category == null) throw new IllegalArgumentException("category 不能为空");
        this.code = code;
        this.category = category;
        this.message = message == null ? "" : message;
        this.retryable = retryable;
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OperationError)) return false;
        OperationError that = (OperationError) o;
        return retryable == that.retryable && code.equals(that.code)
                && category == that.category && message.equals(that.message);
    }

    @Override public int hashCode() {
        return Objects.hash(code, category, message, Boolean.valueOf(retryable));
    }

    @Override public String toString() {
        return "OperationError{code='" + code + "', category=" + category
                + ", retryable=" + retryable + ", message='" + message + "'}";
    }
}
