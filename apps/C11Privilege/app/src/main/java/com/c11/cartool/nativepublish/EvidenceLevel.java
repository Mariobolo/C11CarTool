package com.c11.cartool.nativepublish;

/**
 * 一次操作获得的证据等级（ADR-003）。只按已取得的独立证据向上归类，不能从退出码或单方自报推断。
 */
public enum EvidenceLevel {
    /** 没有有效执行证据（未启动/未知/拒绝；不等于失败或成功）。 */
    NONE(0),
    /** 仅执行后端/helper 自报结果（stdout/退出码等）；不等于独立观测或送达。 */
    PROVIDER_REPORTED(1),
    /** 独立日志/进程/审计确认了生命周期（如 vsomeip 注册/注销）。 */
    LIFECYCLE_OBSERVED(2),
    /** 独立接收方确认（经约定格式/序号/回读等可验证证据）。 */
    PEER_OBSERVED(3),
    /** 业务/物理效果已按明确契约回读验证；不代表超出契约范围的效果。 */
    EFFECT_VERIFIED(4);

    private final int rank;

    EvidenceLevel(int rank) { this.rank = rank; }

    /** 是否达到至少 {@code other} 等级；null 视为不满足。 */
    public boolean atLeast(EvidenceLevel other) {
        return other != null && rank >= other.rank;
    }

    /** 只有独立对端或业务效果证据才能把 deliveredKnown 置真。 */
    public boolean provesDelivery() {
        return atLeast(PEER_OBSERVED);
    }
}
