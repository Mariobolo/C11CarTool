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
     * 合并 ADAS 有效值：先解码 raw.someip.&lt;evt&gt;（底座 native 透传），若 UDP 运行且有非空值则覆盖。
     * 返回仅包含有值事件的 map（事件号→显示文本）；供仪表字段与信号中心卡片共用。
     */
    public static Map<Integer, String> collectValues(boolean running, Map<Integer, String> values,
                                                      Map<String, ?> rawSomeIp) {
        Map<Integer, String> merged = new java.util.LinkedHashMap<Integer, String>();
        if (rawSomeIp != null) {
            for (AdasSignalPolicy.Signal s : AdasSignalPolicy.signals()) {
                Object v = rawSomeIp.get("raw.someip." + s.eventId);
                if (v != null) {
                    String d = AdasSignalPolicy.decodeRawHex(String.valueOf(v));
                    if (!d.isEmpty()) merged.put(s.eventId, d);
                }
            }
        }
        if (running && values != null) {
            for (Map.Entry<Integer, String> en : values.entrySet()) {
                if (en.getValue() != null && !en.getValue().isEmpty()) {
                    merged.put(en.getKey(), en.getValue());
                }
            }
        }
        return merged;
    }

    /**
     * @param m         DashboardData 输出字典
     * @param running   UDP 订阅客户端是否在运行
     * @param values    事件号 → 已解码文本；可为 null/空
     */
    public static void apply(Map<String, Object> m, boolean running, Map<Integer, String> values) {
        apply(m, running, values, null);
    }

    /**
     * [B3 实车后回退] 普通 App 的 UDP SD 订阅在本车收不到数据时的 Cart 内回退：
     * 从底座已透传的 {@code raw.someip.<evt>} 十六进制值解码 ADAS 状态；UDP 仅在运行且有值时优先。
     * 两者都没有时新字段为 "--"，既有 AEB/LKA 文本保持调用方原 raw 遥测映射不变。
     */
    public static void apply(Map<String, Object> m, boolean running, Map<Integer, String> values,
                             Map<String, ?> rawSomeIp) {
        if (m == null) return;
        Map<Integer, String> merged = collectValues(running, values, rawSomeIp);
        int udpNonEmpty = 0;
        if (running && values != null) {
            for (String v : values.values()) if (v != null && !v.isEmpty()) udpNonEmpty++;
        }
        boolean udpActive = running && udpNonEmpty > 0;
        boolean any = !merged.isEmpty();
        m.put("vehicle.adasUdpActive", udpActive);
        m.put("vehicle.adasDataKnown", any);
        m.put("vehicle.adasSource", udpActive ? "udp" : (any ? "raw" : "none"));
        putText(m, "vehicle.adasAccModeText", merged, 14102);
        putText(m, "vehicle.adasAccAvailableText", merged, 14105);
        putText(m, "vehicle.adasAccWorkingText", merged, 14113);
        putText(m, "vehicle.adasAlcModeText", merged, 14180);
        putText(m, "vehicle.adasAlcAvailableText", merged, 14321);
        putText(m, "vehicle.adasAebAvailableText", merged, 14302);
        putText(m, "vehicle.adasAebWorkingText", merged, 14300);
        putText(m, "vehicle.adasLccStatusText", merged, 10114);
        putText(m, "vehicle.adas360CalibText", merged, 14141);
        putText(m, "vehicle.adasAccCalibText", merged, 14144);
        // 既有字段：只有运行中且本次确有值才覆盖；否则保留调用方已写入的 raw 遥测结果/--
        putOverride(m, "vehicle.adasAebModeText", merged, 14128);
        putOverride(m, "vehicle.adasLkaModeText", merged, 14130);
    }

    private static void putText(Map<String, Object> m, String field,
                                Map<Integer, String> values, int evt) {
        String v = values != null ? values.get(evt) : null;
        m.put(field, (v == null || v.isEmpty()) ? "--" : v);
    }

    private static void putOverride(Map<String, Object> m, String field,
                                   Map<Integer, String> values, int evt) {
        if (values == null) return;
        String v = values.get(evt);
        if (v != null && !v.isEmpty()) m.put(field, v);
    }
}
