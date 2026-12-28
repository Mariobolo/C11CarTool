package com.c11.cartool.nativepublish.execution;

import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.ProviderCapabilities;

/**
 * helper 进程执行后端契约（ADR-005）。实现只执行给定计划并返回统一结果，
 * 不隐式 fallback/重试、不启动或重启任何服务，也不从 HTTP 直接接收原始命令字符串。
 */
public interface HelperExecutionBackend {
    /** 能力/限制声明；上层只应在能力交集与超时上限内调用。 */
    ProviderCapabilities capabilities();

    /**
     * 同步执行一个计划。普通拒绝/失败/超时/不确定均以 {@link OperationResult} 返回；
     * null 计划属于调用方编程错误，抛 IllegalArgumentException。实现不得伪造送达证据。
     */
    OperationResult execute(HelperExecutionPlan plan);
}
