package com.c11.cartool.dashboard;

import java.util.Map;

/**
 * 车灯状态 raw 直读策略（纯 Java，可离线测试）。
 *
 * <p>底座对收到的 every SOME/IP 事件都会透传 raw.someip.&lt;evt&gt;；这里按已由 CAN 字典
 * (BCM_* 控制键)确认的事件号解码灯态，不要求底座新增语义归一化。payload 为小端十六进制，
 * 灯控制值为 32 位整数；缺失/非 hex 一律按 false，避免误亮。</p>
 */
public final class LightStatePolicy {
    public static final int EVT_POSITION_LIGHT = 9112; // BCM_POSITIONLIGHTSCTRL
    public static final int EVT_LOW_BEAM = 9113;       // BCM_LOWBEAMCTRL
    public static final int EVT_HIGH_BEAM = 9114;      // BCM_HIGHBEAMCTRL
    public static final int EVT_REAR_FOG = 9117;       // BCM_REARFOGCTRL
    public static final int EVT_BRAKE_LAMP = 9121;     // BCM_BRAKE_LAMPCTRL

    private LightStatePolicy() { }

    /** raw map 的 key 为 raw.someip.&lt;evt&gt;；只读 raw 值，缺失/无效时 false。 */
    public static boolean on(Map<String, Object> raw, int evt) {
        if (raw == null) return false;
        Object v = raw.get("raw.someip." + evt);
        if (v == null) return false;
        String h = String.valueOf(v).trim();
        if (h.startsWith("0x") || h.startsWith("0X")) h = h.substring(2);
        if (h.length() < 2 || (h.length() & 1) != 0) return false;
        int bytes = Math.min(8, h.length() / 2);
        long u = 0L;
        try {
            for (int i = 0; i < bytes; i++) {
                int b = Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
                u |= ((long) b) << (8 * i);
            }
        } catch (Throwable t) {
            return false;
        }
        return u != 0L;
    }
}
