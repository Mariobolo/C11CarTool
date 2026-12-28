package com.c11.cartool.nativepublish;

/**
 * Provider 可声明支持的操作/能力（ADR-001/004）；策略层只允许请求使用 Provider 确实支持的能力。
 * 该枚举是领域能力集合，不表示当前设备/策略已批准某个真实 profile。
 */
public enum Capability {
    SINGLE_PUBLISH,
    MULTI_EVENT,
    PULSE,
    PERIODIC,
    LIBRARY_CHECK,
    /** Provider 能提供/关联独立生命周期证据（日志/进程/审计），不保证一定取得。 */
    LIFECYCLE_OBSERVATION,
    /** Provider 能提供独立对端/业务回读证据；能力声明不等于每次都有该证据。 */
    PEER_OBSERVATION
}
