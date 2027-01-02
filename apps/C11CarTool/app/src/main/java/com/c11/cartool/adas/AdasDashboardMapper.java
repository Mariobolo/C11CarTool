package com.c11.cartool.adas;

import java.util.Map;

/**
 * A16 后续（2027-01-02）：把 Cart 内 UDP 直订的 ADAS 快照映射到仪表数据字段
 * （供 cpdash 主题表达式消费）。纯 Java、无 Android 依赖，便于单测。
 *
 * <p>仅在订阅运行且确有该事件值时才覆盖既有 raw 遥测映射的
 * {@code vehicle.adasAebModeText / vehicle.adasLkaModeText}；否则保留 DashboardData
 * 原有取值（-- 或底座遥测值），不伪造、不把旧 UDP 快照冒充实时。</p>
 */
public final class AdasDashboardMapper {
    private AdasDashboardMapper() { }

    /**
     * @param m         DashboardData 输出字典
     * @param running   UDP 订阅客户端是否在运行
     * @param values    事件号 → 已解码文本；可为 null/空
     */
    public static void apply(Map<String, Object> m, boolean running, Map<Integer, String> values) {
        if (m == null) return;
        boolean hasAny = running && values != null && !values.isEmpty();
        m.put("vehicle.adasUdpActive", hasAny);
        putText(m, "vehicle.adasAccModeText", running, values, 14102);
        putText(m, "vehicle.adasAccAvailableText", running, values, 14105);
        putText(m, "vehicle.adasAccWorkingText", running, values, 14113);
        putText(m, "vehicle.adasAlcModeText", running, values, 14180);
        putText(m, "vehicle.adasAlcAvailableText", running, values, 14321);
        putText(m, "vehicle.adasAebAvailableText", running, values, 14302);
        putText(m, "vehicle.adasAebWorkingText", running, values, 14300);
        putText(m, "vehicle.adasLccStatusText", running, values, 10114);
        putText(m, "vehicle.adas360CalibText", running, values, 14141);
        putText(m, "vehicle.adasAccCalibText", running, values, 14144);
        // 既有字段：只有运行中且本次确有值才覆盖；否则保留调用方已写入的 raw 遥测结果/--
        putOverride(m, "vehicle.adasAebModeText", running, values, 14128);
        putOverride(m, "vehicle.adasLkaModeText", running, values, 14130);
    }

    private static void putText(Map<String, Object> m, String field, boolean running,
                                Map<Integer, String> values, int evt) {
        String v = (running && values != null) ? values.get(evt) : null;
        m.put(field, (v == null || v.isEmpty()) ? "--" : v);
    }

    private static void putOverride(Map<String, Object> m, String field, boolean running,
                                   Map<Integer, String> values, int evt) {
        if (!running || values == null) return;
        String v = values.get(evt);
        if (v != null && !v.isEmpty()) m.put(field, v);
    }
}
