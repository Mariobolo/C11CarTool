package com.c11.cartool.nativepublish.profile;

/** 运行环境/车辆状态策略标签（ADR-004/ADR-009）；UNKNOWN 表示未确认，绝不允许写入 allowedEnvironments。 */
public enum RuntimeEnvironment {
    TEST_BENCH,
    VEHICLE_PARKED,
    VEHICLE_MOVING,
    UNKNOWN
}
