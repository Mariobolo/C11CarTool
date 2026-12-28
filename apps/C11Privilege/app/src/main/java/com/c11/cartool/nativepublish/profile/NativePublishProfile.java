package com.c11.cartool.nativepublish.profile;

import com.c11.cartool.nativepublish.EvidenceLevel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 不可变、已校验的版本化 Profile（ADR-004/ADR-009）。仅描述策略数据，不执行发布、不读设备、
 * 不把 appName 当作认证。构造器保证跨字段不变量；JSON codec 另行保证严格结构/字段/类型。
 */
public final class NativePublishProfile {
    public static final int SCHEMA_VERSION = 1;

    private static final Pattern PROFILE_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern APP_NAME = Pattern.compile("[a-z0-9_]{1,64}");
    private static final String TEST_APP_PREFIX = "c11test_";

    public final int schemaVersion = SCHEMA_VERSION;
    public final String id;
    public final ProfileTier tier;
    public final String appName;
    public final IntRange serviceRange;
    public final IntRange instanceRange;
    public final List<IntRange> groupRanges;
    public final List<IntRange> eventRanges;
    public final Set<ProfileOperation> allowedOperations;
    public final Set<Protocol> allowedProtocols;
    public final Set<String> allowedProviders;
    public final Set<String> allowedCallers;
    public final Set<RuntimeEnvironment> allowedEnvironments;
    public final ProfileLimits limits;
    public final EvidenceLevel requiredEvidence;
    public final ProfileRisk risk;
    public final long validFromMs;
    public final long validUntilMs;
    public final ProfileApproval approval;

    public NativePublishProfile(String id, ProfileTier tier, String appName,
                                IntRange serviceRange, IntRange instanceRange,
                                List<IntRange> groupRanges, List<IntRange> eventRanges,
                                List<ProfileOperation> allowedOperations,
                                List<Protocol> allowedProtocols,
                                List<String> allowedProviders,
                                List<String> allowedCallers,
                                List<RuntimeEnvironment> allowedEnvironments,
                                ProfileLimits limits, EvidenceLevel requiredEvidence, ProfileRisk risk,
                                long validFromMs, long validUntilMs, ProfileApproval approval) {
        if (id == null || !PROFILE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("id 必须为小写安全标识（1..64 位 a-z0-9_.-）");
        }
        if (tier == null) throw new IllegalArgumentException("tier 不能为空");
        if (appName == null || !APP_NAME.matcher(appName).matches()) {
            throw new IllegalArgumentException("appName 仅允许小写字母/数字/下划线，1..64");
        }
        boolean testName = appName.startsWith(TEST_APP_PREFIX);
        if (tier == ProfileTier.TEST && !testName) {
            throw new IllegalArgumentException("TEST profile 的 appName 必须以 c11test_ 开头");
        }
        if (tier == ProfileTier.PRODUCTION && testName) {
            throw new IllegalArgumentException("PRODUCTION profile 禁止使用 c11test_ 测试前缀");
        }
        if (serviceRange == null || serviceRange.min < 1 || serviceRange.max > 65535) {
            throw new IllegalArgumentException("serviceRange 必须在 1..65535");
        }
        if (instanceRange == null || instanceRange.min < 0 || instanceRange.max > 65535) {
            throw new IllegalArgumentException("instanceRange 必须在 0..65535");
        }
        this.groupRanges = copyIdRanges("groupRanges", groupRanges);
        this.eventRanges = copyIdRanges("eventRanges", eventRanges);
        this.allowedOperations = copyEnumSet("allowedOperations", allowedOperations, ProfileOperation.class);
        this.allowedProtocols = copyEnumSet("allowedProtocols", allowedProtocols, Protocol.class);
        this.allowedProviders = copyIds("allowedProviders", allowedProviders);
        this.allowedCallers = copyIds("allowedCallers", allowedCallers);
        Set<RuntimeEnvironment> envs = copyEnumSet("allowedEnvironments", allowedEnvironments, RuntimeEnvironment.class);
        if (envs.contains(RuntimeEnvironment.UNKNOWN)) {
            throw new IllegalArgumentException("allowedEnvironments 禁止包含 UNKNOWN");
        }
        if (limits == null) throw new IllegalArgumentException("limits 不能为空");
        if (requiredEvidence == null) throw new IllegalArgumentException("requiredEvidence 不能为空");
        if (risk == null) throw new IllegalArgumentException("risk 不能为空");
        if (validFromMs < 0L) throw new IllegalArgumentException("validFromMs 不能为负");
        if (validUntilMs <= validFromMs) throw new IllegalArgumentException("validUntilMs 必须 > validFromMs");
        if (approval == null) throw new IllegalArgumentException("approval 不能为空");

        this.id = id;
        this.tier = tier;
        this.appName = appName;
        this.serviceRange = serviceRange;
        this.instanceRange = instanceRange;
        this.allowedEnvironments = Collections.unmodifiableSet(envs);
        this.limits = limits;
        this.requiredEvidence = requiredEvidence;
        this.risk = risk;
        this.validFromMs = validFromMs;
        this.validUntilMs = validUntilMs;
        this.approval = approval;
    }

    private static List<IntRange> copyIdRanges(String name, List<IntRange> input) {
        if (input == null || input.isEmpty()) throw new IllegalArgumentException(name + " 不能为空");
        List<IntRange> copy = new ArrayList<IntRange>();
        for (IntRange r : input) {
            if (r == null) throw new IllegalArgumentException(name + " 不能包含 null");
            if (r.min < 0 || r.max > 65535) throw new IllegalArgumentException(name + " 每项必须在 0..65535");
            for (IntRange prev : copy) {
                if (prev.overlaps(r)) throw new IllegalArgumentException(name + " 区间不得重叠");
            }
            copy.add(r);
        }
        return Collections.unmodifiableList(copy);
    }

    private static <E extends Enum<E>> Set<E> copyEnumSet(String name, List<E> input, Class<E> type) {
        if (input == null || input.isEmpty()) throw new IllegalArgumentException(name + " 不能为空");
        EnumSet<E> set = EnumSet.noneOf(type);
        for (E value : input) {
            if (value == null) throw new IllegalArgumentException(name + " 不能包含 null");
            if (!set.add(value)) throw new IllegalArgumentException(name + " 不得包含重复项");
        }
        return Collections.unmodifiableSet(set);
    }

    private static Set<String> copyIds(String name, List<String> input) {
        if (input == null || input.isEmpty()) throw new IllegalArgumentException(name + " 不能为空");
        LinkedHashSet<String> set = new LinkedHashSet<String>();
        for (String value : input) {
            if (value == null || !SAFE_ID.matcher(value).matches()) {
                throw new IllegalArgumentException(name + " 每项必须为小写安全标识（1..64 位 a-z0-9_.-）");
            }
            if (!set.add(value)) throw new IllegalArgumentException(name + " 不得包含重复项");
        }
        return Collections.unmodifiableSet(set);
    }

    public boolean allowsOperation(ProfileOperation operation) {
        return operation != null && allowedOperations.contains(operation);
    }

    public boolean allowsProtocol(Protocol protocol) {
        return protocol != null && allowedProtocols.contains(protocol);
    }

    public boolean allowsCaller(String callerId) {
        return callerId != null && allowedCallers.contains(callerId);
    }

    public boolean allowsProvider(String providerId) {
        return providerId != null && allowedProviders.contains(providerId);
    }

    public boolean allowsEnvironment(RuntimeEnvironment environment) {
        return environment != null && environment != RuntimeEnvironment.UNKNOWN
                && allowedEnvironments.contains(environment);
    }

    public boolean allowsGroup(int group) {
        for (IntRange r : groupRanges) {
            if (r.contains(group)) return true;
        }
        return false;
    }

    public boolean allowsEvent(int event) {
        for (IntRange r : eventRanges) {
            if (r.contains(event)) return true;
        }
        return false;
    }

    @Override public String toString() {
        return "NativePublishProfile{id='" + id + "', tier=" + tier + ", appName='" + appName
                + "', risk=" + risk + ", requiredEvidence=" + requiredEvidence
                + ", approval=" + approval + ", validFromMs=" + validFromMs
                + ", validUntilMs=" + validUntilMs + "}";
    }
}
