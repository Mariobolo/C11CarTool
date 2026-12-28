package com.c11.cartool.nativepublish.jobs;

/** JobEngine 的类型化拒绝/失败（ADR-006）。消息不含 token/jobKey 等凭据。 */
public final class JobException extends Exception {
    public enum Kind { BUSY, CLOSED, CAPACITY, NOT_FOUND, CLOCK, INTERNAL }

    public final Kind kind;

    public JobException(Kind kind, String message) {
        super(message);
        if (kind == null) throw new IllegalArgumentException("kind 不能为空");
        this.kind = kind;
    }

    @Override public String toString() {
        return "JobException{kind=" + kind + ", message='" + getMessage() + "'}";
    }
}
