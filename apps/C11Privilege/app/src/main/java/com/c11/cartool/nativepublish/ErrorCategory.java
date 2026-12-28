package com.c11.cartool.nativepublish;

/** 统一失败类别（ADR-003）；与具体 HTTP 错误码/旧 status 字符串的映射在适配层完成。 */
public enum ErrorCategory {
    INVALID_REQUEST,
    NOT_ADMITTED,
    UNAVAILABLE,
    EXECUTION_FAILED,
    TIMED_OUT,
    INTERRUPTED,
    CONFLICT,
    INTERNAL,
    UNKNOWN
}
