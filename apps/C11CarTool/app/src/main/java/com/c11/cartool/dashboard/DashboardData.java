package com.c11.cartool.dashboard;

import com.c11.cartool.CarStateStore;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 把底座 CarStateStore 的真实数据适配成 cpdash v1.16 数据字典（vehicle.* / sys.*）。
 * 原则：只映射能确认语义的字段；拿不到/未标定的值给 null 或 "--"，绝不编造。
 */
public final class DashboardData {
    private DashboardData() { }

    private static double num(Object o, double def) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? def : d;
        }
        if (o != null) {
            try { double d = Double.parseDouble(String.valueOf(o).trim()); return Double.isNaN(d) || Double.isInfinite(d) ? def : d; }
            catch (Throwable ignored) { }
        }
        return def;
    }
    private static boolean isNum(Object o) {
        if (o instanceof Number) { double d = ((Number) o).doubleValue(); return !Double.isNaN(d) && !Double.isInfinite(d); }
        if (o != null) { try { double d = Double.parseDouble(String.valueOf(o).trim()); return !Double.isNaN(d) && !Double.isInfinite(d); } catch (Throwable ignored) { } }
        return false;
    }
    private static String f1(double d) { return String.format(Locale.US, "%.1f", d); }
    private static String i0(double d) { return String.valueOf(Math.round(d)); }

    public static Map<String, Object> build(CarStateStore s) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (s == null) return m;
        Map<String, Object> tel = s.snapshotTelemetry();
        Map<String, Object> sig = s.snapshotSignals();
        boolean monitoring = "监视中".equals(s.monitorState);
        m.put("vehicle.connected", s.online || monitoring);

        // 车速
        Object sv = tel.get("speed");
        boolean hasSpeed = isNum(sv);
        double speed = hasSpeed ? num(sv, 0) : 0;
        m.put("vehicle.speedKmh", hasSpeed ? speed : null);
        m.put("vehicle.speedText", hasSpeed ? i0(speed) : "--");
        m.put("vehicle.speedText1", hasSpeed ? f1(speed) : "--");

        // 档位：底座仅给出原始枚举，PRND 映射未实车确认 → 主题统一显示 "--"
        m.put("vehicle.gearText", "--");
        m.put("vehicle.isGearP", false);
        m.put("vehicle.rawGear", tel.get("gear")); // 扩展字段（非规范，仅供我们引擎调试；默认主题不依赖）

        // 电量/续航（BMS 原始值仅在合理范围时使用，避免错误缩放）
        Object soe = tel.get("batterySoeRaw");
        double soc = num(soe, -1);
        boolean hasSoc = isNum(soe) && soc >= 0 && soc <= 100;
        m.put("vehicle.socPercent", hasSoc ? soc : null);
        m.put("vehicle.socValue", hasSoc ? soc : 0);
        m.put("vehicle.socText", hasSoc ? (i0(soc) + "%") : "--%");
        m.put("vehicle.socLow", hasSoc && soc <= 20);
        m.put("vehicle.socSubLabel", hasSoc ? ("电量 · " + i0(soc) + "%") : "电量 · --");
        Object rr = tel.get("remainingRangeRaw");
        double range = num(rr, -1);
        boolean hasRange = isNum(rr) && range >= 0 && range <= 2000;
        m.put("vehicle.remainRangeKm", hasRange ? range : null);
        m.put("vehicle.rangeText", hasRange ? i0(range) : "--");
        m.put("vehicle.availEnergyWh", null); m.put("vehicle.availEnergyKwh", null);
        m.put("vehicle.hasAvailEnergy", false); m.put("vehicle.availEnergyKwhText", "-- kWh");

        // 功率
        Object pk = tel.get("batteryPowerKw");
        boolean hasPower = isNum(pk);
        double power = hasPower ? num(pk, 0) : 0;
        m.put("vehicle.powerKw", hasPower ? power : null);
        m.put("vehicle.powerValue", hasPower ? power : 0);
        m.put("vehicle.hasPower", hasPower);
        m.put("vehicle.isChargePower", false);
        m.put("vehicle.powerAbsInt", hasPower ? i0(Math.abs(power)) : "--");
        m.put("vehicle.powerAbsText", hasPower ? f1(Math.abs(power)) : "--");
        m.put("vehicle.powerAbsText2", hasPower ? String.format(Locale.US, "%.2f", Math.abs(power)) : "--");
        m.put("vehicle.powerTitle", !hasPower ? "瞬时功率" : (power < -0.5 ? "动能回收" : "瞬时功率"));
        m.put("vehicle.powerBarLabel", !hasPower ? "功率 -- kW" : (power < -0.5 ? "回收 " + f1(Math.abs(power)) + " kW" : "功率 " + f1(Math.max(power, 0)) + " kW"));
        m.put("vehicle.hasMotorPower", hasPower);
        m.put("vehicle.powerFromMotor", false);
        m.put("vehicle.motorPowerKw", null); m.put("vehicle.packPowerKw", hasPower ? power : null);

        // 电池电压/电流
        Object bv = tel.get("batteryVoltage");
        boolean hasV = isNum(bv);
        double volt = hasV ? num(bv, 0) : 0;
        m.put("vehicle.battVoltV", hasV ? volt : null);
        m.put("vehicle.battVoltValue", hasV ? volt : 0);
        m.put("vehicle.battVoltText", hasV ? f1(volt) + " V" : "-- V");
        m.put("vehicle.battVoltInt", hasV ? i0(volt) : "--");
        Object bc = tel.get("batteryCurrent");
        boolean hasI = isNum(bc);
        double curr = hasI ? num(bc, 0) : 0;
        m.put("vehicle.battCurrA", hasI ? curr : null);
        m.put("vehicle.battCurrAbsA", hasI ? Math.abs(curr) : null);
        m.put("vehicle.battCurrAbsText", hasI ? f1(Math.abs(curr)) + " A" : "-- A");
        m.put("vehicle.battCurrAbsInt", hasI ? i0(Math.abs(curr)) : "--");

        // 充电：底座当前没有已标定的充电状态枚举（只透传原始位），不猜测
        m.put("vehicle.chargingStatus", -1);
        m.put("vehicle.isCharging", false);
        m.put("vehicle.isChargeComplete", false);
        m.put("vehicle.isPluggedIn", false);
        m.put("vehicle.isDcCharge", false);
        m.put("vehicle.isAcCharge", false);
        m.put("vehicle.chargeTypeText", "--");
        m.put("vehicle.chargeStatusText", "状态未标定");
        m.put("vehicle.remainChargeMin", null);
        m.put("vehicle.remainChargeTimeText", "--:--");
        m.put("vehicle.remainChargeMinText", "--");

        // 转向/双闪/故障（仅语义 signals 已确认字段）
        String turn = String.valueOf(sig.get("signal.turn") == null ? "" : sig.get("signal.turn"));
        boolean left = "left".equals(turn) || "hazard".equals(turn);
        boolean right = "right".equals(turn) || "hazard".equals(turn);
        boolean hazard = "hazard".equals(turn) || "on".equals(String.valueOf(sig.get("signal.hazard")));
        m.put("vehicle.leftTurnOn", left);
        m.put("vehicle.rightTurnOn", right);
        m.put("vehicle.hazardOn", hazard);
        int faults = 0;
        for (Map.Entry<String, Object> e : sig.entrySet()) {
            if (e.getKey().startsWith("signal.fault.") && "on".equals(String.valueOf(e.getValue()))) faults++;
        }
        m.put("vehicle.faultCount", faults);
        m.put("vehicle.isReady", false);
        m.put("vehicle.driveModeText", null); m.put("vehicle.hasDriveMode", false);

        // 灯光/巡航/胎压/门/温等底座当前无已确认来源 → 全部按“不支持”给空值
        m.put("vehicle.positionLightOn", false); m.put("vehicle.lowBeamOn", false);
        m.put("vehicle.highBeamOn", false); m.put("vehicle.rearFogOn", false); m.put("vehicle.brakeLightOn", false);
        m.put("vehicle.cruiseMode", "none"); m.put("vehicle.cruiseState", "off");
        m.put("vehicle.cruiseVisible", false); m.put("vehicle.cruiseActive", false); m.put("vehicle.cruiseStandby", false);
        m.put("vehicle.ccsAvailable", false); m.put("vehicle.ccsActive", false);
        m.put("vehicle.accAvailable", false); m.put("vehicle.accActive", false); m.put("vehicle.accOverride", false);
        m.put("vehicle.lccAvailable", false); m.put("vehicle.lccActive", false);
        m.put("vehicle.cruiseSetSpeedKmh", null); m.put("vehicle.cruiseSetSpeedText", "");
        m.put("vehicle.tireFlAlert", false); m.put("vehicle.tireFrAlert", false);
        m.put("vehicle.tireRlAlert", false); m.put("vehicle.tireRrAlert", false);
        m.put("vehicle.tirePressAlert", false); m.put("vehicle.tireLeakAlert", false); m.put("vehicle.tireTempAlert", false);
        m.put("vehicle.tireAlertSummary", "");
        m.put("vehicle.tireFlKpa", null); m.put("vehicle.tireFrKpa", null); m.put("vehicle.tireRlKpa", null); m.put("vehicle.tireRrKpa", null);
        m.put("vehicle.tireFlBarText", "--"); m.put("vehicle.tireFrBarText", "--"); m.put("vehicle.tireRlBarText", "--"); m.put("vehicle.tireRrBarText", "--");
        m.put("vehicle.tireMinSummary", "--");
        m.put("vehicle.doorFlState", -1); m.put("vehicle.doorFrState", -1); m.put("vehicle.doorRlState", -1); m.put("vehicle.doorRrState", -1);
        m.put("vehicle.doorTrunkState", -1); m.put("vehicle.doorOpenCount", 0); m.put("vehicle.doorsKnown", false);
        m.put("vehicle.anyDoorOpen", false); m.put("vehicle.doorAlertLabel", "");
        m.put("vehicle.doorLockState", -1);
        m.put("vehicle.outsideTempC", null); m.put("vehicle.outsideTempText", "--°C");
        m.put("vehicle.insideTempC", null); m.put("vehicle.insideTempText", "--°C");
        m.put("vehicle.odoText", "--"); m.put("vehicle.pedestrianAlertState", -1);
        m.put("vehicle.pedestrianAlertKnown", false); m.put("vehicle.pedestrianAlertOff", false);
        m.put("vehicle.energyRecoveryMode", tel.get("energyRecoveryMode"));

        // 导航/媒体：底座不提供
        m.put("navi.active", false); m.put("navi.showCard", false);
        m.put("navi.nextRoadName", ""); m.put("navi.remainDistance", ""); m.put("navi.routeRemainDistance", null);
        m.put("navi.remainTime", ""); m.put("navi.arrivalTimeText", ""); m.put("navi.arrivalTimeShort", "");
        m.put("navi.etaSubText", ""); m.put("navi.hasTrafficLight", false); m.put("navi.hasLanes", false);
        m.put("media.hasTrack", false); m.put("media.playing", false);
        m.put("media.title", ""); m.put("media.artist", ""); m.put("media.lyricPrev", ""); m.put("media.lyricCurrent", ""); m.put("media.lyricNext", "");
        m.put("media.progress", 0);

        // 系统（本机时间，不是车机数据）
        long now = System.currentTimeMillis();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        SimpleDateFormat ymd = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        m.put("sys.timeHHmm", hm.format(new java.util.Date(now)));
        m.put("sys.dateYmd", ymd.format(new java.util.Date(now)));
        m.put("sys.weekdayText", wd[Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1]);
        m.put("sys.darkMode", true); m.put("sys.showMap", false); m.put("sys.showNavi", false);
        return m;
    }
}
