package com.c11.cartool.nativepublish.profile;

/** Profile 层级（ADR-004/ADR-009）：测试与生产/业务显式分层，测试成功不能自动升级为生产。 */
public enum ProfileTier {
    TEST,
    PRODUCTION
}
