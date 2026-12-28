package com.c11.cartool.nativepublish.evidence;

import com.c11.cartool.nativepublish.EvidenceLevel;

/** 可声明的证据观测种类及其最高证明等级（ADR-008）。 */
public enum EvidenceKind {
    PROVIDER_SELF_REPORT(EvidenceLevel.PROVIDER_REPORTED),
    INDEPENDENT_LIFECYCLE(EvidenceLevel.LIFECYCLE_OBSERVED),
    PEER_CONFIRMATION(EvidenceLevel.PEER_OBSERVED),
    BUSINESS_EFFECT(EvidenceLevel.EFFECT_VERIFIED);

    private final EvidenceLevel level;

    EvidenceKind(EvidenceLevel level) { this.level = level; }

    public EvidenceLevel level() { return level; }
}
