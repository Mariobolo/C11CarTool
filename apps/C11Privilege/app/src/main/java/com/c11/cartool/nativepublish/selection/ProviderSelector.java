package com.c11.cartool.nativepublish.selection;

import com.c11.cartool.nativepublish.Capability;
import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 显式 Provider 选择器（ADR-008）：只考察唯一指定或默认 provider，检查只读健康+能力/超时/共享资源约束；
 * 绝不自动尝试其他 provider、绝不调用 backend.execute、绝不把未知/异常健康当成 READY。
 */
public final class ProviderSelector {
    private static final String ID_PATTERN = "[a-z0-9][a-z0-9_.-]{0,63}";

    private static final class Entry {
        final HelperExecutionBackend backend;
        final ProviderHealthProbe probe;
        Entry(HelperExecutionBackend backend, ProviderHealthProbe probe) {
            this.backend = backend;
            this.probe = probe;
        }
    }

    private final Object lock = new Object();
    private final Map<String, Entry> providers = new LinkedHashMap<String, Entry>();
    private final String defaultProviderId;

    public ProviderSelector(String defaultProviderId) {
        if (defaultProviderId == null || !defaultProviderId.matches(ID_PATTERN)) {
            throw new IllegalArgumentException("defaultProviderId 必须为小写合法标识");
        }
        this.defaultProviderId = defaultProviderId;
    }

    /** 显式注册 provider；id 取自 backend.capabilities().providerId；重复/空探针/能力声明不一致拒绝。 */
    public void register(HelperExecutionBackend backend, ProviderHealthProbe probe) {
        if (backend == null) throw new IllegalArgumentException("backend 不能为空");
        if (probe == null) throw new IllegalArgumentException("healthProbe 不能为空（未提供健康检查不得视为可用）");
        ProviderCapabilities caps = backend.capabilities();
        if (caps == null || caps.providerId == null || !caps.providerId.matches(ID_PATTERN)) {
            throw new IllegalArgumentException("backend capabilities/providerId 非法");
        }
        synchronized (lock) {
            if (providers.containsKey(caps.providerId)) {
                throw new IllegalArgumentException("provider 已注册: " + caps.providerId);
            }
            providers.put(caps.providerId, new Entry(backend, probe));
        }
    }

    public List<String> registeredProviderIds() {
        synchronized (lock) { return Collections.unmodifiableList(new ArrayList<String>(providers.keySet())); }
    }

    /**
     * 选择唯一 provider 并返回显式结果；失败抛类型化异常，不切到其他 provider。
     * 只调用探针与 backend.capabilities()，不执行 backend。
     */
    public SelectedProvider select(String requestedProviderId, ProviderRequirement requirement)
            throws ProviderSelectionException {
        if (requirement == null) throw new IllegalArgumentException("requirement 不能为空");
        final String effective = requestedProviderId == null || requestedProviderId.isEmpty()
                ? defaultProviderId : requestedProviderId;
        if (!effective.matches(ID_PATTERN)) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.UNKNOWN_PROVIDER, "",
                    "INVALID_PROVIDER_ID");
        }
        final Entry entry;
        synchronized (lock) { entry = providers.get(effective); }
        if (entry == null) {
            // 未注册输入不回显（详情只给安全机器码）。
            throw new ProviderSelectionException(ProviderSelectionException.Reason.UNKNOWN_PROVIDER, "",
                    "NOT_REGISTERED");
        }
        ProviderHealth health;
        try {
            health = entry.probe.check();
        } catch (Throwable t) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE,
                    effective, "HEALTH_CHECK_FAILED");
        }
        if (health == null) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE,
                    effective, "HEALTH_CHECK_NULL");
        }
        if (!health.isReady()) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE,
                    effective, health.reasonCode);
        }
        ProviderCapabilities caps = entry.backend.capabilities();
        if (caps == null) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.PROVIDER_UNAVAILABLE,
                    effective, "CAPABILITIES_MISSING");
        }
        for (Capability required : requirement.requiredCapabilities) {
            if (!caps.supports(required)) {
                throw new ProviderSelectionException(ProviderSelectionException.Reason.UNSUPPORTED_CAPABILITY,
                        effective, required.name());
            }
        }
        if (requirement.requiredTimeoutMs > caps.maxExecutionTimeoutMs) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.TIMEOUT_EXCEEDS_PROVIDER,
                    effective, "MAX_" + caps.maxExecutionTimeoutMs);
        }
        if (!requirement.allowSharedExecutionResources && caps.sharesExecutionResources) {
            throw new ProviderSelectionException(ProviderSelectionException.Reason.SHARED_RESOURCE_NOT_ALLOWED,
                    effective, "SHARED_EXECUTION_RESOURCES");
        }
        return new SelectedProvider(effective, entry.backend, caps, health);
    }
}
