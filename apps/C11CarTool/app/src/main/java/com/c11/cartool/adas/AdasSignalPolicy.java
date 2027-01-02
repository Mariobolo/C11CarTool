package com.c11.cartool.adas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A16（2027-01-02）：零跑 ADAS 只读 SOME/IP 事件白名单与负载解码。
 *
 * <p>本类完全放在 C11CarTool 内（解析/数据/使用都在 cart），底座 C11Privilege 不新增任何 ADAS 专用接口。
 * 数据来源：CAN 服务 {@code 36931}/{@code 36932}/事件组 {@code 17424}（与底座 {@code events351.txt}
 * 同一订阅组）。只列出**状态/模式类**事件用于被动展示；不包含任何 ADAS 控制请求
 * （如 APS 泊车请求、车速/转向控制）事件，也不存在任何发送车控报文的能力。</p>
 *
 * <p>解码约定沿用原厂 {@code XmlUtils} 观察到的规则：4 字节按小端 int32；8 字节按小端 double；
 * 1/2 字节按无符号小端整数；其余长度可打印 ASCII 按文本，否则输出大写十六进制。
 * 不推断“ACC 已激活”等业务结论，只展示原始数值。</p>
 */
public final class AdasSignalPolicy {
    /** 单个 ADAS 只读信号的元数据。 */
    public static final class Signal {
        public final int eventId;
        public final String name;
        public final String label;

        Signal(int eventId, String name, String label) {
            this.eventId = eventId;
            this.name = name;
            this.label = label;
        }
    }

    private static final Map<Integer, Signal> SIGNALS;

    static {
        LinkedHashMap<Integer, Signal> m = new LinkedHashMap<Integer, Signal>();
        // 只收状态/模式/可用性类；不含任何 REQUEST/CTL 控制请求事件。
        add(m, 14102, "ADAS_ACCMODE", "ACC 模式");
        add(m, 14105, "ADAS_ACCAVAILABLE", "ACC 可用");
        add(m, 14113, "ADAS_ACC_WorkingSts", "ACC 工作状态");
        add(m, 14130, "ADAS_LKAMODE", "车道保持 LKA");
        add(m, 14180, "ADAS_ALC_MODE", "辅助驾驶 ALC");
        add(m, 14321, "ADAS_ALC_Available", "ALC 可用");
        add(m, 14128, "ADAS_AEBMODE", "AEB 模式");
        add(m, 14302, "ADAS_AEBAvailable", "AEB 可用");
        add(m, 14300, "ADAS_AEBWorkingSts", "AEB 工作状态");
        add(m, 10114, "ICU_LCCFuncionStatus", "车道居中 LCC");
        add(m, 14141, "ADAS_360VIDOECALIBSTS", "360 全景标定");
        add(m, 14144, "ADAS_ACCCALIBSTS", "ACC 标定状态");
        SIGNALS = Collections.unmodifiableMap(m);
    }

    private AdasSignalPolicy() { }

    private static void add(Map<Integer, Signal> m, int id, String name, String label) {
        m.put(id, new Signal(id, name, label));
    }

    public static boolean isAdasEvent(int eventId) {
        return SIGNALS.containsKey(eventId);
    }

    public static Signal find(int eventId) {
        return SIGNALS.get(eventId);
    }

    public static List<Signal> signals() {
        return Collections.unmodifiableList(new ArrayList<Signal>(SIGNALS.values()));
    }

    public static int[] eventIds() {
        int[] out = new int[SIGNALS.size()];
        int i = 0;
        for (Integer k : SIGNALS.keySet()) out[i++] = k;
        return out;
    }

    /** 把 raw.someip.&lt;evt&gt; 的十六进制负载（小端）解码为显示文本；非法/空返回空串。 */
    public static String decodeRawHex(String hex) {
        if (hex == null) return "";
        String s = hex.trim();
        if (s.isEmpty() || (s.length() & 1) != 0) return "";
        try {
            byte[] b = new byte[s.length() / 2];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
            }
            return decode(b);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 解码 ADAS 事件负载为显示文本。空/异常负载返回空串/十六进制，不抛异常。 */
    public static String decode(byte[] p) {
        if (p == null || p.length == 0) return "";
        try {
            if (p.length == 1) return String.valueOf(p[0] & 0xFF);
            if (p.length == 2) return String.valueOf((p[0] & 0xFF) | ((p[1] & 0xFF) << 8));
            if (p.length == 4) {
                int v = (p[3] & 0xFF) << 24 | (p[2] & 0xFF) << 16
                        | (p[1] & 0xFF) << 8 | (p[0] & 0xFF);
                return String.valueOf(v);
            }
            if (p.length == 8) {
                long bits = 0;
                for (int i = 7; i >= 0; i--) bits = (bits << 8) | (p[i] & 0xFF);
                double d = Double.longBitsToDouble(bits);
                if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(bits);
                return String.format(Locale.US, "%.2f", d);
            }
            boolean printable = true;
            for (byte b : p) {
                if (b < 0x20 || b > 0x7E) { printable = false; break; }
            }
            if (printable) return new String(p, "US-ASCII");
            StringBuilder sb = new StringBuilder(p.length * 2);
            for (byte b : p) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
