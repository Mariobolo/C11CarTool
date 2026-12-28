package com.c11.cartool.nativepublish.runtime;

import com.c11.cartool.nativepublish.selection.ProviderHealth;
import com.c11.cartool.nativepublish.selection.ProviderHealthProbe;
import com.c11.cartool.someip.EnhancedHelperGuard;

/**
 * 生产只读健康探针：route 属性读取（有界 getprop）+ c11d 最近/当前本地 ping 可用性。
 *
 * <p>只做读取/本地探活，不启动/重启服务、不执行 any helper、不走 pump/ADB、不访问网络、不修改状态。
 * 任何异常/未知都不当作 READY；c11d 探活由组合根注入，核心保持纯 Java 可测试。</p>
 */
public final class ReadOnlyProviderHealthProbe implements ProviderHealthProbe {
    public interface Availability {
        boolean isAvailable();
    }

    private final EnhancedHelperGuard.RouteState routeState;
    private final Availability availability;

    public ReadOnlyProviderHealthProbe(EnhancedHelperGuard.RouteState routeState, Availability availability) {
        if (routeState == null) throw new IllegalArgumentException("routeState 不能为空");
        if (availability == null) throw new IllegalArgumentException("availability 不能为空");
        this.routeState = routeState;
        this.availability = availability;
    }

    @Override public ProviderHealth check() {
        int route;
        try {
            route = routeState.lpSomeipRouteState();
        } catch (Throwable t) {
            return ProviderHealth.degraded("ROUTE_PROBE_EXCEPTION");
        }
        if (route != 1) return ProviderHealth.degraded("ROUTE_NOT_READY");
        boolean available;
        try {
            available = availability.isAvailable();
        } catch (Throwable t) {
            return ProviderHealth.unavailable("C11D_PROBE_EXCEPTION");
        }
        if (!available) return ProviderHealth.unavailable("C11D_UNAVAILABLE");
        return ProviderHealth.ready();
    }
}
