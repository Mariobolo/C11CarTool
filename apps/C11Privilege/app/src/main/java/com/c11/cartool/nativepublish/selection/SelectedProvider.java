package com.c11.cartool.nativepublish.selection;

import com.c11.cartool.nativepublish.ProviderCapabilities;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;

/** 显式选择成功的唯一 Provider；Selector 不在此阶段执行后端。 */
public final class SelectedProvider {
    public final String providerId;
    public final HelperExecutionBackend backend;
    public final ProviderCapabilities capabilities;
    public final ProviderHealth health;

    SelectedProvider(String providerId, HelperExecutionBackend backend, ProviderCapabilities capabilities,
                     ProviderHealth health) {
        if (providerId == null || backend == null || capabilities == null || health == null) {
            throw new IllegalArgumentException("SelectedProvider 字段不能为空");
        }
        this.providerId = providerId;
        this.backend = backend;
        this.capabilities = capabilities;
        this.health = health;
    }

    @Override public String toString() {
        return "SelectedProvider{providerId='" + providerId + "', health=" + health
                + ", capabilities=" + capabilities + "}";
    }
}
