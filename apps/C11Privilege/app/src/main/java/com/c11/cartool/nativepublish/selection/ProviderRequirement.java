package com.c11.cartool.nativepublish.selection;

import com.c11.cartool.nativepublish.Capability;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** 一次选择需求：必需能力、所需超时上限、是否允许共享执行资源。 */
public final class ProviderRequirement {
    public final Set<Capability> requiredCapabilities;
    public final long requiredTimeoutMs;
    public final boolean allowSharedExecutionResources;

    public ProviderRequirement(Set<Capability> requiredCapabilities, long requiredTimeoutMs,
                               boolean allowSharedExecutionResources) {
        if (requiredCapabilities == null) throw new IllegalArgumentException("requiredCapabilities 不能为空");
        EnumSet<Capability> copy = EnumSet.noneOf(Capability.class);
        for (Capability c : requiredCapabilities) {
            if (c == null) throw new IllegalArgumentException("requiredCapabilities 不能包含 null");
            copy.add(c);
        }
        if (requiredTimeoutMs <= 0L) throw new IllegalArgumentException("requiredTimeoutMs 必须 > 0");
        this.requiredCapabilities = Collections.unmodifiableSet(copy);
        this.requiredTimeoutMs = requiredTimeoutMs;
        this.allowSharedExecutionResources = allowSharedExecutionResources;
    }

    public boolean requires(Capability capability) {
        return capability != null && requiredCapabilities.contains(capability);
    }
}
