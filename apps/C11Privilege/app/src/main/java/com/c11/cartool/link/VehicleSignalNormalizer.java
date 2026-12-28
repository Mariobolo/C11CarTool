package com.c11.cartool.link;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 底座主动接口的语义归一化层：把 SOME/IP 原始事件（evt + payload）转换为 ActiveLink 的
 * canonical 主题/遥测，并只在离散值变化时发布事件（避免重复触发）。
 *
 * <p>纯 Java，无 Android 依赖；可由 vsomeip daemon 事件桥/后续常驻订阅器直接调用。
 * 首批映射基于已实测收到的事件与 351 释义表；档位 P/R/N/D、转向/双闪组合、故障灯语义
 * 需要上机最终确认，未确认的量不编造：例如 motorVoltage/regenPower/powerKw 当前不输出，
 * 直到找到可靠来源（351/UDS/Binder）再补。</p>
 */
public final class VehicleSignalNormalizer {
    private static final Pattern LINE_RE = Pattern.compile("evt=(\\d+).*?data=([0-9a-fA-F]+)");

    private final ActiveLinkManager manager;
    private boolean left;
    private boolean right;
    private boolean hazardSwitch;
    private String lastTurn = "off";
    private boolean lastHazardOn;
    private String lastGear;
    private boolean lockedKnown;
    private boolean locked;
    private boolean speedKnown;
    private double lastSpeed;
    private boolean steeringKnown;
    private double lastSteering;
    private boolean batteryVoltageKnown;
    private double lastBatteryVoltage;
    private boolean batteryCurrentKnown;
    private double lastBatteryCurrent;
    /** 上一首/下一首共用 evt4112（raw31=上一首、raw32=下一首、raw30=释放），释放帧沿用最近一次按键名。 */
    private String lastWheelKeyName;
    /** [rc.12] TPMS 轮位轮播游标：22100 到达后，紧随的 22107/22109 归到该轮位（0..3）。 */
    private int lastTirePos = -1;
    private final Map<String, Long> lastFault = new LinkedHashMap<>();

    public VehicleSignalNormalizer(ActiveLinkManager manager) {
        this.manager = manager;
    }

    /** 从 daemon 日志行/事件行解析：如 "[MSG] evt=1110 len=4 data=02000000"。 */
    public boolean ingestLine(String line) {
        if (line == null) return false;
        Matcher m = LINE_RE.matcher(line);
        if (!m.find()) return false;
        try {
            int evt = Integer.parseInt(m.group(1));
            ingestHex(evt, m.group(2));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public void ingestHex(int evt, String hex) {
        if (hex == null) return;
        int n = hex.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            try { b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16); }
            catch (Throwable t) { return; }
        }
        ingest(evt, b);
    }

    /** 原始事件入口（payload 为 vsomeip 回调给到的字节数组）。 */
    public synchronized void ingest(int evt, byte[] data) {
        if (data == null) return;
        // [2026-12-22] 全量原始透传：先于语义分支为每个事件发布 raw.someip.<evt>，
        // 未映射的其余 ~301 条也能被订阅 raw.* / raw.someip.* 的客户端拿到（不污染语义通道）。
        publishRaw(evt, data);
        switch (evt) {
            case 9106: // BCM_TURNLEFTSWTSTS
                left = u32(data) != 0;
                updateTurn();
                break;
            case 9107: // BCM_TURNRIGHTSWTSTS
                right = u32(data) != 0;
                updateTurn();
                break;
            case 9108: // BCM_HAZARDSWTSTS
                hazardSwitch = u32(data) != 0;
                updateTurn();
                break;
            case 1110: { // VCU_GEARLEVELPOSSTS (raw enum; P/R/N/D mapping pending on-car confirmation)
                long raw = u32(data);
                String gear = String.valueOf(raw);
                if (!gear.equals(lastGear)) {
                    lastGear = gear;
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("raw", raw);
                    manager.publishSignal("signal.gear", gear, extra);
                }
                manager.updateTelemetry(single("gear", gear));
                manager.updateSignalSnapshot("signal.gear", gear);
                break;
            }
            case 11166: // ESCI_VEHICLESPEED, double km/h physical
                speedKnown = true;
                lastSpeed = round(dbl(data), 1);
                manager.updateTelemetry(single("speed", lastSpeed));
                break;
            case 10105: // ICU_CCSVEHICLESPEEDCTL, double
                manager.updateTelemetry(single("cruiseSpeed", round(dbl(data), 2)));
                break;
            case 10109: // ICU_ENERGYRECOVERYMODE
                manager.updateTelemetry(single("energyRecoveryMode", u32(data)));
                break;
            case 3130: // BMS_BATTVOLT, double physical V
                lastBatteryVoltage = round(dbl(data), 2);
                batteryVoltageKnown = true;
                manager.updateTelemetry(single("batteryVoltage", lastBatteryVoltage));
                updateDerivedBatteryPower();
                break;
            case 3131: // BMS_BATTCURR, double physical A
                lastBatteryCurrent = round(dbl(data), 3);
                batteryCurrentKnown = true;
                manager.updateTelemetry(single("batteryCurrent", lastBatteryCurrent));
                updateDerivedBatteryPower();
                break;
            /* ── 电池/充电/能量相关（351 表已有事件；多数为原始枚举/原始量，单位待唤醒实测标定） ── */
            case 301:  manager.updateTelemetry(single("remainingRangeRaw", u32(data))); break;       // ICU_REMAINRANGE
            case 3102: manager.updateTelemetry(single("chargerStatusRaw", u32(data))); break;       // BMS_BATTCHARGERSTS
            case 3146: manager.updateTelemetry(single("batteryPreheatStateRaw", u32(data))); break; // BMS_PREHEATINGSTATE
            case 3154: manager.updateTelemetry(single("chargerAcInputRaw", u32(data))); break;      // BMS_CHARGERACINPUT
            case 3155: manager.updateTelemetry(single("chargerDcInputRaw", u32(data))); break;      // BMS_CHARGERDCINPUT
            case 3158: manager.updateTelemetry(single("remainChargeTimeRaw", u32(data))); break;    // BMS_REMAINCHARGETIME
            case 3162: manager.updateTelemetry(single("batterySoeRaw", u32(data))); break;          // BMS_BATTSOE
            case 3163: manager.updateTelemetry(single("remainingEnergyRaw", u32(data))); break;     // BMS_REMAINENERGY
            case 5100: manager.updateTelemetry(single("dcdcWorkStatusRaw", u32(data))); break;      // DCDC_WORKSTS
            case 9135: manager.updateTelemetry(single("chargingGunLockRaw", u32(data))); break;     // BCM_ACCHGLOCKSTS
            case 18100: manager.updateTelemetry(single("obcWorkStatusRaw", u32(data))); break;      // OBC_WORKSTS
            case 18116: manager.updateTelemetry(single("obcCcConnectRaw", u32(data))); break;       // OBC_CCCONNECTSTS
            case 6106: // EPS_STEERWHEELANGLE, double physical deg
                steeringKnown = true;
                lastSteering = round(dbl(data), 2);
                manager.updateTelemetry(single("steeringAngle", lastSteering));
                break;
            case 9144: { // BCM_VEHLOCKSTS: 1=locked, 0=unlocked
                boolean lk = u32(data) != 0;
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("raw", lk ? 1 : 0);
                if (!lockedKnown || lk != locked) {
                    lockedKnown = true;
                    locked = lk;
                    manager.publishSignal("signal.locked", lk ? "on" : "off", extra);
                }
                manager.updateSignalSnapshot("signal.locked", lk ? "on" : "off");
                manager.updateTelemetry(single("locked", lk));
                break;
            }
            case 38129: // RMCU_PHASEU_CURRENT_SENSOR (raw uint; not yet scaled)
                manager.updateTelemetry(single("motorCurrentURaw", u32(data)));
                break;
            case 38130: // RMCU_PHASEW_CURRENT_SENSOR (raw uint; not yet scaled)
                manager.updateTelemetry(single("motorCurrentWRaw", u32(data)));
                break;
            /* ── [rc.11 实车行驶识别 · 只读数据，不涉及任何控制] ──
             * 2026-12-23 实车 5 分钟行驶采集（drive_capture/raw_drive_1.jsonl）解码+相关性结果：
             * 带 Raw 后缀的保留原始量/未完全标定单位；TPMS 为轮播单轮值，轮位 0..3 与四轮对应尚未确认，
             * 因此这里只更新遥测，不编造四轮归属、不派生控制量。 */
            case 1108:  // VCU_THROTTLEPOSITION, double 物理百分比；实测 0..63.67（drive_capture5），与功率/车速同步；不套 CAN 换算系数
                manager.updateTelemetry(single("throttlePositionRaw", round(dbl(data), 2))); break;
            case 22100: { // TPMS_TIREPOSITION 0..3 轮播；记录当前轮位，供紧随的 22107/22109 归位
                long pos = u32(data);
                if (pos >= 0 && pos <= 3) lastTirePos = (int) pos;
                manager.updateTelemetry(single("tirePositionRaw", pos));
                break;
            }
            case 22107: { // TPMS_SINGLETIREPRESS 实测 209..228，量级 kPa；按轮位保存稳定值（2026-12-24 手机核对：2=左后、3=右后，0/1=前轴）
                long p = u32(data);
                manager.updateTelemetry(single("tirePressureKpaRaw", p));
                if (lastTirePos >= 0 && lastTirePos <= 3) {
                    manager.updateTelemetry(single("tirePressurePos" + lastTirePos + "KpaRaw", p));
                }
                break;
            }
            case 22109: { // TPMS_SINGLETIRETEMP 实测 0..12，量级 °C；按轮位保存稳定值
                long t = u32(data);
            if (t > 0x7FFFFFFFL) t -= 0x100000000L; // [0.9.0-rc.15] TPMS 22109 signed i32 (0xFFFFFFFE=-2°C)
                manager.updateTelemetry(single("tireTempCRaw", t));
                if (lastTirePos >= 0 && lastTirePos <= 3) {
                    manager.updateTelemetry(single("tireTempPos" + lastTirePos + "CRaw", t));
                }
                break;
            }
            case 28110: manager.updateTelemetry(single("outsideTempC", round(dbl(data), 1))); break; // HVAC_OUTSIDETEMP double 物理℃；实测 -0.5..1.0（capture5）；不套×50
            case 28158: manager.updateTelemetry(single("insideTempC", round(dbl(data), 1))); break;  // HVAC_INSIDETEMP 实测 19.5..20.5
            case 33110: manager.updateTelemetry(single("ptcOutletTempRaw", u32(data))); break;      // PTC_OUTTEMP 实测 34..37
            case 10103: manager.updateTelemetry(single("odometerKm", u32(data))); break;            // ICU_ICU_TOTALODOMETERKM 实测 33044→33046 与行驶里程一致
            case 9121:  manager.updateTelemetry(single("brakeLampCtrlRaw", u32(data))); break;      // BCM_BRAKE_LAMPCTRL 0/1，待肉眼对照
            case 14128: manager.updateTelemetry(single("adasAebModeRaw", u32(data))); break;        // ADAS_AEBMODE 实测 5/6，不等于 AEB 触发
            case 14130: manager.updateTelemetry(single("adasLkaModeRaw", u32(data))); break;        // ADAS_LKAMODE 实测 0/1，不等于 LKA 激活
            /* ── WHEEL 方向盘按键（4353/20737/18176，只读；原始按键事件，按下/抬起语义待实车标定） ── */
            case 4105: wheelKey("volume_wheel", 4105, data); break;
            case 4112: {
                String raw = rawText(data);
                String name;
                if ("31".equals(raw)) name = "prev";
                else if ("32".equals(raw)) name = "next";
                else if ("30".equals(raw)) name = lastWheelKeyName != null ? lastWheelKeyName : "prev";
                else name = "prev_next";
                if (!"30".equals(raw)) lastWheelKeyName = name;
                wheelKey(name, 4112, data);
                break;
            }
            case 4114: wheelKey("speech", 4114, data); break;
            case 4115: wheelKey("custom", 4115, data); break;
            case 4116: wheelKey("auto_parking", 4116, data); break;
            // [2026-12-22 实车标定] 4118 不是独立静音键，而是音量滚轮按下（暂停/播放）；raw31=按下、raw30=释放。
            case 4118: wheelKey("wheel_press", 4118, data); break;
            case 4119: wheelKey("low_speed_warning", 4119, data); break;
            // [2026-12-22 实车标定] 4120 不是独立解锁键，而是低速警示音/行人警示音键；raw31=按下、raw30=释放。
            case 4120: wheelKey("low_speed_warning", 4120, data); break;
            case 4128: wheelKey("rear_mirror", 4128, data); break;
            case 4129: wheelKey("mute_lite", 4129, data); break;
            case 4130: wheelKey("screen_off", 4130, data); break;
            case 4131: wheelKey("view_360", 4131, data); break;
            /* ── CAN 媒体键（45102/45103/45108；原始媒体按键事件，合法值待按键标定） ── */
            case 45102: mediaKey("prev", 45102, data); break;
            case 45103: mediaKey("next", 45103, data); break;
            case 45108: mediaKey("pause", 45108, data); break;
            case 11108: fault("esp", data); break;       // ESP_FAILURELAMP
            case 11109: fault("abs", data); break;       // ABS_FAILURELAMP
            case 11110: fault("ebd", data); break;       // EBD_FAILURELAMP
            case 11112: fault("avh", data); break;       // AVH_FAILURELAMP
            case 11208: fault("esci", data); break;      // ESCI_FAILURELAMP
            case 1166: fault("braking", data); break;    // VCU_BRAKESYSFAULT
            case 1130: fault("vehicle", data); break;    // VCU_VEHICLE_WARNING
            case 6100: fault("eps", data); break;        // EPS_FAULT
            case 2100: fault("rmcuWarningLevel", data); break; // RMCU_WARNING_LEVEL
            case 3100: fault("bmsWarningLevel", data); break;  // BMS_WARNING_LEVEL
            default:
                break;
        }
    }

    private void fault(String name, byte[] data) {
        long raw = u32(data);
        String key = "signal.fault." + name;
        Long prev = lastFault.get(key);
        if (prev != null && prev.longValue() == raw) return;
        lastFault.put(key, raw);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("raw", raw);
        String value;
        if (raw == 0) value = "off";
        else if (raw == 1) value = "on";
        else value = String.valueOf(raw);
        manager.publishSignal(key, value, extra);
    }

    /** WHEEL 原始按键事件 → signal.wheel.key（value=按键名；extra 含 evt/source/raw）。 */
    private void wheelKey(String name, int evt, byte[] data) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("source", "wheel");
        extra.put("evt", evt);
        extra.put("raw", rawText(data));
        manager.publishSignal("signal.wheel.key", name, extra);
    }

    /** CAN 媒体键事件 → signal.media.key（value=prev|next|pause；extra 含 evt/source/raw）。 */
    private void mediaKey(String name, int evt, byte[] data) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("source", "can_media");
        extra.put("evt", evt);
        extra.put("raw", rawText(data));
        manager.publishSignal("signal.media.key", name, extra);
    }

    private static String rawText(byte[] d) {
        if (d == null) return "";
        if (d.length == 4) return String.valueOf(u32(d));
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static String hexOf(byte[] d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static boolean isWheelEvent(int evt) {
        switch (evt) {
            case 4105: case 4112: case 4114: case 4115: case 4116:
            case 4118: case 4119: case 4120: case 4128: case 4129:
            case 4130: case 4131:
                return true;
            default:
                return false;
        }
    }

    /**
     * raw.someip.<evt> 透传帧：
     *  value = payload 原始字节小写 hex；extra = {evt,len,data,bus,service,instance,group[,u32][,i32][,double]}。
     *  非 WHEEL 默认按 leap_link 的 CAN 订阅元组（36931/36932/17424）；WHEEL 12 键为 4353/20737/18176。
     *  extra 中的 u32/i32/double 仅是小端解码提示（原始 hex 始终完整保留），语义未确认的事件不要猜业务含义。
     */
    private void publishRaw(int evt, byte[] data) {
        if (manager == null) return;
        try {
            String hex = hexOf(data);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("evt", evt);
            extra.put("len", data.length);
            extra.put("data", hex);
            boolean wheel = isWheelEvent(evt);
            extra.put("bus", wheel ? "WHEEL" : "CAN");
            extra.put("service", wheel ? 4353 : 36931);
            extra.put("instance", wheel ? 20737 : 36932);
            extra.put("group", wheel ? 18176 : 17424);
            if (data.length >= 4) {
                long u = u32(data);
                extra.put("u32", u);
                if (data.length == 4) extra.put("i32", (int) u);
            }
            if (data.length >= 8) {
                double d = dbl(data);
                if (!Double.isNaN(d) && !Double.isInfinite(d)) extra.put("double", d);
            }
            manager.publishRawSignal("raw.someip." + evt, hex, extra);
        } catch (Throwable ignored) { }
    }

    private void updateTurn() {
        String turn = (hazardSwitch || (left && right)) ? "hazard" : left ? "left" : right ? "right" : "off";
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("left", left);
        extra.put("right", right);
        extra.put("hazardSwitch", hazardSwitch);
        if (!turn.equals(lastTurn)) {
            lastTurn = turn;
            manager.publishSignal("signal.turn", turn, extra);
        }
        manager.updateSignalSnapshot("signal.turn", turn);
        boolean hz = hazardSwitch;
        if (hz != lastHazardOn) {
            lastHazardOn = hz;
            manager.publishSignal("signal.hazard", hz ? "on" : "off", extra);
        }
        manager.updateSignalSnapshot("signal.hazard", hz ? "on" : "off");
    }

    private static Map<String, Object> single(String k, Object v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k, v);
        return m;
    }

    /**
     * 派生电池功率（kW）= 3130 电池电压(V) × 3131 电池电流(A) / 1000。
     * 仅做物理乘法，不猜测充放电/回收符号方向；字段名 batteryPowerKw 表示原始带符号乘积，
     * 方向/正负语义需实车唤醒标定后再解释；更新频率上限 = 源电压/电流事件频率。
     */
    private void updateDerivedBatteryPower() {
        if (!batteryVoltageKnown || !batteryCurrentKnown) return;
        double kw = round(lastBatteryVoltage * lastBatteryCurrent / 1000.0, 2);
        manager.updateTelemetry(single("batteryPowerKw", kw));
    }

    private static long u32(byte[] d) {
        if (d.length < 4) return 0L;
        return (d[0] & 0xFFL) | ((d[1] & 0xFFL) << 8) | ((d[2] & 0xFFL) << 16) | ((d[3] & 0xFFL) << 24);
    }

    private static double dbl(byte[] d) {
        if (d.length < 8) return 0.0;
        return ByteBuffer.wrap(d, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble();
    }

    private static double round(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        double f = Math.pow(10, digits);
        double r = Math.round(v * f) / f;
        return r == 0.0 ? 0.0 : r;
    }
}
