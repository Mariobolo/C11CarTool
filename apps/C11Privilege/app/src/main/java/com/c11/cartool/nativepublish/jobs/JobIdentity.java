package com.c11.cartool.nativepublish.jobs;

/** 一次成功受理生成的不透明作业身份；jobKey 仅受理响应返回一次，不进入快照/日志。 */
public final class JobIdentity {
    public final String jobId;
    public final String jobKey;

    public JobIdentity(String jobId, String jobKey) {
        if (jobId == null || jobId.isEmpty()) throw new IllegalArgumentException("jobId 不能为空");
        if (jobKey == null || jobKey.isEmpty()) throw new IllegalArgumentException("jobKey 不能为空");
        this.jobId = jobId;
        this.jobKey = jobKey;
    }

    @Override public String toString() {
        return "JobIdentity{jobId='" + jobId + "', jobKey=<redacted>}";
    }
}
