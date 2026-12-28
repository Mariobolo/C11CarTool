package com.c11.cartool.nativepublish.selection;

/**
 * 只读、本地、有界的 Provider 健康探针端口（ADR-008）。实现不得启动/重启服务、执行 helper、走 c11d/pump/ADB、
 * 访问外部网络或修改任何状态；异常/返回 null 在 Selector 中按 UNAVAILABLE 处理，未知不等于 READY。
 */
public interface ProviderHealthProbe {
    ProviderHealth check();
}
