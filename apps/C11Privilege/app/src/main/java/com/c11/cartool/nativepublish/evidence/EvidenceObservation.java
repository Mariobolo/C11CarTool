package com.c11.cartool.nativepublish.evidence;

/** 一条显式证据观测；reference 为可选、无凭据的关联标签（如独立日志来源/回读项标识）。 */
public final class EvidenceObservation {
    private static final String REF_PATTERN = "[A-Za-z0-9_.:-]{1,128}";

    public final EvidenceKind kind;
    public final String reference;

    public EvidenceObservation(EvidenceKind kind, String reference) {
        if (kind == null) throw new IllegalArgumentException("kind 不能为空");
        if (reference == null) reference = "";
        if (!reference.isEmpty() && !reference.matches(REF_PATTERN)) {
            throw new IllegalArgumentException("reference 仅允许 1..128 位无空白安全标签（不得含凭据）");
        }
        this.kind = kind;
        this.reference = reference;
    }

    @Override public String toString() {
        return "EvidenceObservation{kind=" + kind + ", reference='" + reference + "'}";
    }
}
