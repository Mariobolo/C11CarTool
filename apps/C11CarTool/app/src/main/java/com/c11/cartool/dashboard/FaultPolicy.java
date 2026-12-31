package com.c11.cartool.dashboard;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 仪表盘故障计数策略（纯 Java，可离线测试）。
 *
 * <p>底座把 ESP/ABS/EBD/AVH/ESCI 的“故障灯位”（raw 11108/11109/11110/11112/11208）直接映射为
 * `signal.fault.esp/abs/ebd/avh/esci`。2026-12-31 08:49 充电实采中这五个灯位同时为 1，
 * 但直接故障源 `vehicle/braking/rmcuWarningLevel/bmsWarningLevel/eps` 全为 off，原厂也没有告警；
 * 旧逻辑把灯位 on 全部计入 `vehicle.faultCount`，导致充电时误报“2 项/5 项故障”。</p>
 *
 * <p>新规则：外部充电工况下，忽略这五个仅由灯位推导的条目；其余确认型故障源照常计数。
 * 非充电工况保持原行为，不删除任何真实灯位告警能力。</p>
 */
final class FaultPolicy {
    static final Set<String> LAMP_DERIVED_DURING_CHARGING = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("esp", "abs", "ebd", "avh", "esci")));
    private static final String PREFIX = "signal.fault.";

    private FaultPolicy() { }

    static int countFaults(Map<String, Object> signals, boolean externalCharging) {
        if (signals == null) return 0;
        int faults = 0;
        for (Map.Entry<String, Object> e : signals.entrySet()) {
            String key = e.getKey();
            if (key == null || !key.startsWith(PREFIX)) continue;
            if (!"on".equals(String.valueOf(e.getValue()))) continue;
            String name = key.substring(PREFIX.length());
            if (externalCharging && LAMP_DERIVED_DURING_CHARGING.contains(name)) continue;
            faults++;
        }
        return faults;
    }
}
