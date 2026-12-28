package com.c11.cartool.nativepublish.profile;

/** 风险分级（ADR-004/ADR-009）；真实生产 profile 的风险等级须由负责人/OEM 确认，本模型不替真实配置定级。 */
public enum ProfileRisk {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL
}
