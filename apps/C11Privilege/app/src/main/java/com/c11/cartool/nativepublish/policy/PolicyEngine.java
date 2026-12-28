package com.c11.cartool.nativepublish.policy;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.profile.NativePublishProfile;
import com.c11.cartool.nativepublish.profile.ProfileLimits;
import com.c11.cartool.nativepublish.profile.ProfileOperation;
import com.c11.cartool.nativepublish.profile.ProfileRepository;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;

import java.util.EnumSet;
import java.util.Optional;

/**
 * Profile/Policy 准入引擎（ADR-009）：默认拒绝、确定性检查顺序、无隐式 fallback。
 * 只返回 PolicyDecision 或类型化拒绝；不执行 Provider/helper、不读设备、不写配置。
 * Provider 实际健康/能力交集/超时上限由 ADR-008 ProviderSelector 使用决策中的要求继续校验。
 */
public final class PolicyEngine {
    private final ProfileRepository repository;
    private final JobClock clock;

    public PolicyEngine(ProfileRepository repository, JobClock clock) {
        if (repository == null) throw new IllegalArgumentException("repository 不能为空");
        if (clock == null) throw new IllegalArgumentException("clock 不能为空");
        this.repository = repository;
        this.clock = clock;
    }

    public PolicyDecision admit(PolicyRequest request) throws PolicyRejectionException {
        if (request == null) throw new IllegalArgumentException("request 不能为空");

        long now = readClock();
        NativePublishProfile profile = lookup(request.profileId);

        // profile 授权的是 profile.appName；不能仅凭 profileId 放行一个未声明的 appName（ADR-010 M1）。
        if (!profile.appName.equals(request.appName)) {
            throw reject(PolicyRejectionException.Reason.APP_NAME_MISMATCH, "appName", "MISMATCH");
        }
        if (request.tier != profile.tier) {
            throw reject(PolicyRejectionException.Reason.TIER_MISMATCH, "tier",
                    "PROFILE_" + profile.tier.name());
        }
        if (now < profile.validFromMs) {
            throw reject(PolicyRejectionException.Reason.PROFILE_NOT_YET_VALID, "validFromMs", "");
        }
        if (now >= profile.validUntilMs) {
            throw reject(PolicyRejectionException.Reason.PROFILE_EXPIRED, "validUntilMs", "");
        }
        if (!profile.approval.isApproved()) {
            throw reject(PolicyRejectionException.Reason.APPROVAL_NOT_APPROVED, "approval.status",
                    profile.approval.status.name());
        }
        if (now < profile.approval.approvedAtMs) {
            throw reject(PolicyRejectionException.Reason.APPROVAL_NOT_YET_VALID, "approval.approvedAtMs", "");
        }
        if (now >= profile.approval.expiresAtMs) {
            throw reject(PolicyRejectionException.Reason.APPROVAL_EXPIRED, "approval.expiresAtMs", "");
        }
        if (!profile.allowsCaller(request.callerId)) {
            throw reject(PolicyRejectionException.Reason.CALLER_NOT_ALLOWED, "callerId", "NOT_ALLOWED");
        }
        if (request.environment == RuntimeEnvironment.UNKNOWN || !profile.allowsEnvironment(request.environment)) {
            throw reject(PolicyRejectionException.Reason.ENVIRONMENT_NOT_ALLOWED, "environment",
                    request.environment.name());
        }
        if (!profile.allowsProvider(request.providerId)) {
            throw reject(PolicyRejectionException.Reason.PROVIDER_NOT_ALLOWED, "providerId", "NOT_ALLOWED");
        }

        EnumSet<ProfileOperation> operations = requiredOperations(request);
        for (ProfileOperation op : operations) {
            if (!profile.allowsOperation(op)) {
                throw reject(PolicyRejectionException.Reason.OPERATION_NOT_ALLOWED, "allowedOperations",
                        op.name());
            }
        }

        if (!profile.serviceRange.contains(request.service)) {
            throw reject(PolicyRejectionException.Reason.SERVICE_OUT_OF_RANGE, "service", "OUT_OF_RANGE");
        }
        if (!profile.instanceRange.contains(request.instance)) {
            throw reject(PolicyRejectionException.Reason.INSTANCE_OUT_OF_RANGE, "instance", "OUT_OF_RANGE");
        }

        ProfileLimits limits = profile.limits;
        if (request.groups.isEmpty()) {
            throw reject(PolicyRejectionException.Reason.GROUPS_REQUIRED, "groups", "");
        }
        if (request.groups.size() > limits.maxGroups) {
            throw reject(PolicyRejectionException.Reason.TOO_MANY_GROUPS, "groups",
                    "MAX_" + limits.maxGroups);
        }
        for (Integer g : request.groups) {
            if (!profile.allowsGroup(g.intValue())) {
                throw reject(PolicyRejectionException.Reason.GROUP_OUT_OF_RANGE, "groups", "NOT_IN_RANGES");
            }
        }

        if (request.events.isEmpty()) {
            throw reject(PolicyRejectionException.Reason.EVENTS_REQUIRED, "events", "");
        }
        if (request.events.size() > limits.maxEvents) {
            throw reject(PolicyRejectionException.Reason.TOO_MANY_EVENTS, "events",
                    "MAX_" + limits.maxEvents);
        }
        for (PolicyEvent e : request.events) {
            if (!profile.allowsEvent(e.id)) {
                throw reject(PolicyRejectionException.Reason.EVENT_OUT_OF_RANGE, "events", "NOT_IN_RANGES");
            }
            if (e.protocol != null && !profile.allowsProtocol(e.protocol)) {
                throw reject(PolicyRejectionException.Reason.PROTOCOL_NOT_ALLOWED, "events",
                        e.protocol.wireName());
            }
        }
        if (!profile.allowsProtocol(request.reliability)) {
            throw reject(PolicyRejectionException.Reason.PROTOCOL_NOT_ALLOWED, "reliability",
                    request.reliability.wireName());
        }

        if (!limits.count.contains(request.count)) {
            throw reject(PolicyRejectionException.Reason.COUNT_OUT_OF_RANGE, "count", "OUT_OF_RANGE");
        }
        if (!limits.intervalMs.contains(request.intervalMs)) {
            throw reject(PolicyRejectionException.Reason.INTERVAL_OUT_OF_RANGE, "intervalMs", "OUT_OF_RANGE");
        }
        if (!limits.timeoutMs.contains(request.timeoutMs)) {
            throw reject(PolicyRejectionException.Reason.TIMEOUT_OUT_OF_RANGE, "timeoutMs", "OUT_OF_RANGE");
        }
        if (!limits.stopMs.contains(request.stopMs)) {
            throw reject(PolicyRejectionException.Reason.STOP_OUT_OF_RANGE, "stopMs", "OUT_OF_RANGE");
        }
        if (request.pulseMode) {
            if (!limits.pulseGapMs.contains(request.pulseGapMs)) {
                throw reject(PolicyRejectionException.Reason.PULSE_GAP_OUT_OF_RANGE, "pulseGapMs", "OUT_OF_RANGE");
            }
            if (request.intervalMs < request.pulseGapMs) {
                throw reject(PolicyRejectionException.Reason.PULSE_GAP_EXCEEDS_INTERVAL, "intervalMs",
                        "LESS_THAN_PULSE_GAP");
            }
        }
        if (request.payloadBytes < 1 || request.payloadBytes > limits.maxPayloadBytes) {
            throw reject(PolicyRejectionException.Reason.PAYLOAD_OUT_OF_RANGE, "payloadBytes", "OUT_OF_RANGE");
        }

        long estimatedHardTimeoutMs = (long) request.timeoutMs
                + (long) request.count * (long) request.intervalMs
                + (long) request.stopMs + limits.deriveExtraMs;
        if (estimatedHardTimeoutMs > limits.maxHardTimeoutMs) {
            throw reject(PolicyRejectionException.Reason.HARD_TIMEOUT_EXCEEDED, "hardTimeoutMs",
                    "MAX_" + limits.maxHardTimeoutMs);
        }

        EnumSet<Capability> requiredCapabilities = EnumSet.noneOf(Capability.class);
        for (ProfileOperation op : operations) requiredCapabilities.add(op.capability());
        switch (profile.requiredEvidence) {
            case NONE:
            case PROVIDER_REPORTED:
                break;
            case LIFECYCLE_OBSERVED:
                requiredCapabilities.add(Capability.LIFECYCLE_OBSERVATION);
                break;
            case PEER_OBSERVED:
                requiredCapabilities.add(Capability.PEER_OBSERVATION);
                break;
            case EFFECT_VERIFIED:
                throw reject(PolicyRejectionException.Reason.EVIDENCE_UNSUPPORTED, "requiredEvidence",
                        "EFFECT_VERIFIED");
            default:
                throw reject(PolicyRejectionException.Reason.EVIDENCE_UNSUPPORTED, "requiredEvidence",
                        "UNSUPPORTED");
        }

        return new PolicyDecision(profile.id, profile.tier, request.providerId, operations,
                requiredCapabilities, profile.requiredEvidence, estimatedHardTimeoutMs, now);
    }

    private long readClock() throws PolicyRejectionException {
        long now;
        try {
            now = clock.nowMs();
        } catch (Throwable t) {
            throw reject(PolicyRejectionException.Reason.CLOCK_UNAVAILABLE, "clock", "CLOCK_FAILED");
        }
        if (now < 0L) {
            throw reject(PolicyRejectionException.Reason.CLOCK_UNAVAILABLE, "clock", "CLOCK_NEGATIVE");
        }
        return now;
    }

    private NativePublishProfile lookup(String profileId) throws PolicyRejectionException {
        Optional<NativePublishProfile> found;
        try {
            found = repository.findById(profileId);
        } catch (Throwable t) {
            throw reject(PolicyRejectionException.Reason.PROFILE_REPOSITORY_FAILURE, "profileId", "LOOKUP_FAILED");
        }
        if (found == null) {
            throw reject(PolicyRejectionException.Reason.PROFILE_REPOSITORY_FAILURE, "profileId", "LOOKUP_NULL");
        }
        NativePublishProfile profile = found.orElse(null);
        if (profile == null) {
            throw reject(PolicyRejectionException.Reason.UNKNOWN_PROFILE, "profileId", "NOT_FOUND");
        }
        return profile;
    }

    /** 由请求形状推导必需操作集合（ADR-009）：脉冲→PULSE，count>1→PERIODIC，events>1→MULTI_EVENT；普通单发→SINGLE_PUBLISH。 */
    private static EnumSet<ProfileOperation> requiredOperations(PolicyRequest request) {
        EnumSet<ProfileOperation> ops = EnumSet.noneOf(ProfileOperation.class);
        if (request.pulseMode) ops.add(ProfileOperation.PULSE);
        if (request.count > 1) ops.add(ProfileOperation.PERIODIC);
        if (request.events.size() > 1) ops.add(ProfileOperation.MULTI_EVENT);
        if (ops.isEmpty()) ops.add(ProfileOperation.SINGLE_PUBLISH);
        return ops;
    }

    private static PolicyRejectionException reject(PolicyRejectionException.Reason reason,
                                                   String field, String detail) {
        return new PolicyRejectionException(reason, field, detail);
    }
}
