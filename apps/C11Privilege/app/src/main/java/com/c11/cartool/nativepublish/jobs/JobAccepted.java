package com.c11.cartool.nativepublish.jobs;

/** 成功受理响应：jobKey 只在受理时返回一次；后续查询需 jobId+jobKey。 */
public final class JobAccepted {
    public final String jobId;
    public final String jobKey;
    public final long hardTimeoutMs;
    public final long submittedAtMs;

    public JobAccepted(String jobId, String jobKey, long hardTimeoutMs, long submittedAtMs) {
        this.jobId = jobId;
        this.jobKey = jobKey;
        this.hardTimeoutMs = hardTimeoutMs;
        this.submittedAtMs = submittedAtMs;
    }

    /** 日志/调试用，永不包含 jobKey。 */
    @Override public String toString() {
        return "JobAccepted{jobId='" + jobId + "', jobKey=<redacted>, hardTimeoutMs=" + hardTimeoutMs
                + ", submittedAtMs=" + submittedAtMs + "}";
    }
}
