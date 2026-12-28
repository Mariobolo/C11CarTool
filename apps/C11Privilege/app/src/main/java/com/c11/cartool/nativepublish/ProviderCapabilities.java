package com.c11.cartool.nativepublish;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 一个原生发布 Provider 的能力/资源限制声明（ADR-001/002）。只描述事实，不包含如何执行或凭据。
 */
public final class ProviderCapabilities {
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    public final String providerId;
    public final Set<Capability> capabilities;
    public final long maxExecutionTimeoutMs;
    /** 该 Provider 是否需要特权域/常驻服务；领域层不需要知道具体域名称。 */
    public final boolean requiresPrivilegedDomain;
    /** 是否与其他命令共享队列/服务资源（如复用既有 c11d 服务）；调度需计入影响。 */
    public final boolean sharesExecutionResources;

    public ProviderCapabilities(String providerId, Set<Capability> capabilities, long maxExecutionTimeoutMs,
                                boolean requiresPrivilegedDomain, boolean sharesExecutionResources) {
        if (providerId == null || !ID.matcher(providerId).matches()) {
            throw new IllegalArgumentException("providerId 必须为 1..64 位小写标识（a-z0-9_.-）");
        }
        if (capabilities == null || capabilities.isEmpty()) {
            throw new IllegalArgumentException("capabilities 不能为空");
        }
        if (maxExecutionTimeoutMs <= 0L) {
            throw new IllegalArgumentException("maxExecutionTimeoutMs 必须 > 0");
        }
        EnumSet<Capability> copy = EnumSet.noneOf(Capability.class);
        for (Capability c : capabilities) {
            if (c == null) throw new IllegalArgumentException("capabilities 不能包含 null");
            copy.add(c);
        }
        this.providerId = providerId;
        this.capabilities = Collections.unmodifiableSet(copy);
        this.maxExecutionTimeoutMs = maxExecutionTimeoutMs;
        this.requiresPrivilegedDomain = requiresPrivilegedDomain;
        this.sharesExecutionResources = sharesExecutionResources;
    }

    public boolean supports(Capability capability) {
        return capability != null && capabilities.contains(capability);
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ProviderCapabilities)) return false;
        ProviderCapabilities that = (ProviderCapabilities) o;
        return maxExecutionTimeoutMs == that.maxExecutionTimeoutMs
                && requiresPrivilegedDomain == that.requiresPrivilegedDomain
                && sharesExecutionResources == that.sharesExecutionResources
                && providerId.equals(that.providerId) && capabilities.equals(that.capabilities);
    }

    @Override public int hashCode() {
        return Objects.hash(providerId, capabilities, Long.valueOf(maxExecutionTimeoutMs),
                Boolean.valueOf(requiresPrivilegedDomain), Boolean.valueOf(sharesExecutionResources));
    }

    @Override public String toString() {
        return "ProviderCapabilities{providerId='" + providerId + "', capabilities=" + capabilities
                + ", maxExecutionTimeoutMs=" + maxExecutionTimeoutMs
                + ", requiresPrivilegedDomain=" + requiresPrivilegedDomain
                + ", sharesExecutionResources=" + sharesExecutionResources + "}";
    }
}
