package com.c11.cartool.nativepublish.profile;

import com.c11.cartool.nativepublish.Capability;

/**
 * Profile 允许的受管操作（ADR-004/ADR-009）；与 Provider 观测能力分离，观测能力由证据要求推导。
 * LIBRARY_CHECK 为后续受管库校验保留；P3-1 PolicyEngine 只处理发布意图，测试 profile 不含该操作。
 */
public enum ProfileOperation {
    SINGLE_PUBLISH(Capability.SINGLE_PUBLISH),
    MULTI_EVENT(Capability.MULTI_EVENT),
    PULSE(Capability.PULSE),
    PERIODIC(Capability.PERIODIC),
    LIBRARY_CHECK(Capability.LIBRARY_CHECK);

    private final Capability capability;

    ProfileOperation(Capability capability) { this.capability = capability; }

    public Capability capability() { return capability; }
}
