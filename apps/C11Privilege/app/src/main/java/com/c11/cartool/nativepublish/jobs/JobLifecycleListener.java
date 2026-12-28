package com.c11.cartool.nativepublish.jobs;

import com.c11.cartool.nativepublish.OperationResult;

/**
 * 作业生命周期出站端口（组合根/运行时治理使用）。
 *
 * <p>回调在业务线程同步调用，由 {@link JobEngine} 隔离任意异常；实现必须快速、有界，
 * 且只能使用 jobId/providerId/结果中的结构化安全字段，禁止接收或输出 jobKey/token/argv/log。
 * 所有方法都可能在失败/取消/关闭路径调用，绝不能抛异常影响作业结果。</p>
 */
public interface JobLifecycleListener {
    void onAccepted(String jobId, String providerId);

    void onRejected(String providerId, String code);

    void onFinished(String jobId, String providerId, OperationResult result);
}
