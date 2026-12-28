package com.c11.cartool.nativepublish.policy;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.profile.ProfileOperation;
import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.selection.ProviderRequirement;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 准入通过后的决策（ADR-009）：只描述 profile/provider/必需操作与能力/证据要求/估算硬超时；
 * 不表示 Provider 可用、作业已执行或对端送达。能力/健康/超时由 ProviderSelector 继续校验。
 */
public final class PolicyDecision {
    public final String profileId;
    public final ProfileTier tier;
    public final String providerId;
    public final Set<ProfileOperation> operations;
    public final Set<Capability> requiredCapabilities;
    public final EvidenceLevel requiredEvidence;
    public final long estimatedHardTimeoutMs;
    public final long decidedAtMs;

    PolicyDecision(String profileId, ProfileTier tier, String providerId,
                   Set<ProfileOperation> operations, Set<Capability> requiredCapabilities,
                   EvidenceLevel requiredEvidence, long estimatedHardTimeoutMs, long decidedAtMs) {
        if (profileId == null || tier == null || providerId == null || requiredEvidence == null) {
            throw new IllegalArgumentException("PolicyDecision 字段不能为空");
        }
        if (operations == null || operations.isEmpty()) {
            throw new IllegalArgumentException("operations 不能为空");
        }
        if (requiredCapabilities == null || requiredCapabilities.isEmpty()) {
            throw new IllegalArgumentException("requiredCapabilities 不能为空");
        }
        if (estimatedHardTimeoutMs <= 0L) throw new IllegalArgumentException("estimatedHardTimeoutMs 必须 > 0");
        if (decidedAtMs < 0L) throw new IllegalArgumentException("decidedAtMs 不能为负");
        EnumSet<ProfileOperation> ops = EnumSet.noneOf(ProfileOperation.class);
        for (ProfileOperation op : operations) {
            if (op == null) throw new IllegalArgumentException("operations 不能包含 null");
            ops.add(op);
        }
        EnumSet<Capability> caps = EnumSet.noneOf(Capability.class);
        for (Capability c : requiredCapabilities) {
            if (c == null) throw new IllegalArgumentException("requiredCapabilities 不能包含 null");
            caps.add(c);
        }
        this.profileId = profileId;
        this.tier = tier;
        this.providerId = providerId;
        this.operations = Collections.unmodifiableSet(ops);
        this.requiredCapabilities = Collections.unmodifiableSet(caps);
        this.requiredEvidence = requiredEvidence;
        this.estimatedHardTimeoutMs = estimatedHardTimeoutMs;
        this.decidedAtMs = decidedAtMs;
    }

    /**
     * 交给 ADR-008 ProviderSelector 的显式需求；共享资源是否允许由 Application/Policy 调用方给出，
     * 本类不隐式放宽或切换 Provider。
     */
    public ProviderRequirement toProviderRequirement(boolean allowSharedExecutionResources) {
        return new ProviderRequirement(requiredCapabilities, estimatedHardTimeoutMs,
                allowSharedExecutionResources);
    }

    @Override public String toString() {
        return "PolicyDecision{profileId='" + profileId + "', tier=" + tier + ", providerId='" + providerId
                + "', operations=" + operations + ", requiredCapabilities=" + requiredCapabilities
                + ", requiredEvidence=" + requiredEvidence + ", estimatedHardTimeoutMs="
                + estimatedHardTimeoutMs + ", decidedAtMs=" + decidedAtMs + "}";
    }
}
