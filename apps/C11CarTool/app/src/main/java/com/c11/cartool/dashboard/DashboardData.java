package com.c11.cartool.dashboard;

import android.os.SystemClock;

import com.c11.cartool.CarStateStore;
import com.c11.cartool.adas.AdasDashboardMapper;
import com.c11.cartool.adas.AdasUdpClient;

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

    private static volatile long sTurnLeftUntil = 0L;
    private static volatile long sTurnRightUntil = 0L;

    public static Map<String, Object> build(CarStateStore s) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (s == null) return m;
        Map<String, Object> tel = s.snapshotTelemetry();
        Map<String, Object> sig = s.snapshotSignals();
        Map<String, Object> raw = s.snapshotRawValues();
        boolean monitoring = "监视中".equals(s.monitorState);
        m.put("vehicle.connected", s.online || monitoring);
        // 0.10.19 充电判定：以实车 3102/9135/18100/18116/3158 证据组合，不再硬依赖 AC/DC 输入位。
        boolean extCh = ChargingPolicy.isExternalCharging(tel.get("chargerStatusRaw"), tel.get("chargerAcInputRaw"),
                tel.get("chargerDcInputRaw"), tel.get("chargingGunLockRaw"), tel.get("obcWorkStatusRaw"),
                tel.get("obcCcConnectRaw"), tel.get("remainChargeTimeRaw"));

        // 车速
        Object sv = tel.get("speed");
        boolean hasSpeed = isNum(sv);
        double speed = hasSpeed ? num(sv, 0) : 0;
        m.put("vehicle.speedKmh", hasSpeed ? speed : null);
        m.put("vehicle.speedText", hasSpeed ? i0(speed) : "--");
        m.put("vehicle.speedText1", hasSpeed ? f1(speed) : "--");

        // [0.8.0-rc.10] 实车逐档标定（2026-12-24 晚）：gear raw 1=R、2=N、3=D；
        // P 是独立驻车/自动驻车指示（N/D/R 静止时可同时存在，踩油门才消失），不在 gear raw 中，不在此绑定。
        String gearText = "--";
        Object rawGearObj = tel.get("gear");
        if (isNum(rawGearObj)) {
            double rg = num(rawGearObj, -1);
            if (rg == 1) gearText = "R"; else if (rg == 2) gearText = "N"; else if (rg == 3) gearText = "D";
        }
        m.put("vehicle.gearText", gearText);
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
        m.put("vehicle.powerTitle", !hasPower ? "瞬时功率" : (extCh ? "充电功率" : (power < -0.5 ? "动能回收" : "瞬时功率")));
        m.put("vehicle.powerBarLabel", !hasPower ? "功率 -- kW" : (extCh ? "充电 " + f1(Math.abs(power)) + " kW" : (power < -0.5 ? "回收 " + f1(Math.abs(power)) + " kW" : "功率 " + f1(Math.max(power, 0)) + " kW")));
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

        // 充电：以 ChargingPolicy 的实车证据组合判定；类型仍无法从已失效的 AC/DC 输入位区分，不猜测。
        m.put("vehicle.chargingStatus", extCh ? 1 : -1);
        m.put("vehicle.isCharging", extCh);
        m.put("vehicle.isChargeComplete", false);
        m.put("vehicle.isPluggedIn", false);
        m.put("vehicle.isDcCharge", false);
        m.put("vehicle.isAcCharge", false);
        m.put("vehicle.chargeTypeText", "--");
        m.put("vehicle.chargeStatusText", extCh ? "充电中" : "状态未标定");
        Object rcm = tel.get("remainChargeTimeRaw");
        boolean hasRemain = extCh && isNum(rcm) && num(rcm, 0) > 0 && num(rcm, 0) < 24 * 60 * 30;
        int remainMin = hasRemain ? (int) Math.round(num(rcm, 0)) : -1;
        m.put("vehicle.remainChargeMin", hasRemain ? Integer.valueOf(remainMin) : null);
        m.put("vehicle.remainChargeMinText", hasRemain ? String.valueOf(remainMin) : "--");
        m.put("vehicle.remainChargeTimeText", hasRemain ? String.format(Locale.US, "%02d:%02d", remainMin / 60, remainMin % 60) : "--:--");

        // 转向/双闪/故障（仅语义 signals 已确认字段）
        String turn = String.valueOf(sig.get("signal.turn") == null ? "" : sig.get("signal.turn"));
        boolean leftRaw = "left".equals(turn) || "hazard".equals(turn);
        boolean rightRaw = "right".equals(turn) || "hazard".equals(turn);
        boolean hazard = "hazard".equals(turn) || "on".equals(String.valueOf(sig.get("signal.hazard")));
        // [0.8.0-rc.13] 转向灯动效：短按/闪烁开关也至少保持 1.6s（一次完整点亮），避免短按一闪而过看不到；
        // 闪烁相位约 550ms 亮/灭；主题用 turnBlinkOn 控制两侧底色闪烁。
        long nowUi = SystemClock.uptimeMillis();
        if (leftRaw || hazard) sTurnLeftUntil = nowUi + 1600L;
        if (rightRaw || hazard) sTurnRightUntil = nowUi + 1600L;
        boolean left = nowUi < sTurnLeftUntil;
        boolean right = nowUi < sTurnRightUntil;
        boolean blinkOn = ((nowUi / 380L) % 2L) == 0L; // [0.8.0-rc.20] 闪烁加快：约 1.3Hz
        m.put("vehicle.leftTurnOn", left);
        m.put("vehicle.rightTurnOn", right);
        m.put("vehicle.hazardOn", hazard);
        m.put("vehicle.turnBlinkOn", blinkOn);
        m.put("vehicle.uiPulseOn", ((nowUi / 700L) % 2L) == 0L);
        // 0.10.19 充电时 ESP/ABS/EBD/AVH/ESCI 故障灯位全亮属充电工况，不是确认故障；其余故障源照常计数。
        int faults = FaultPolicy.countFaults(sig, extCh);
        m.put("vehicle.faultCount", faults);
        m.put("vehicle.isReady", false);
        m.put("vehicle.driveModeText", null); m.put("vehicle.hasDriveMode", false);

        // 车灯灯态：C11Cart 直接从底座透传的 raw.someip.<evt> 解码（C11Privilege 保持通用，无需新增归一化）。
        m.put("vehicle.positionLightOn", LightStatePolicy.on(raw, LightStatePolicy.EVT_POSITION_LIGHT));
        m.put("vehicle.lowBeamOn", LightStatePolicy.on(raw, LightStatePolicy.EVT_LOW_BEAM));
        m.put("vehicle.highBeamOn", LightStatePolicy.on(raw, LightStatePolicy.EVT_HIGH_BEAM));
        m.put("vehicle.rearFogOn", LightStatePolicy.on(raw, LightStatePolicy.EVT_REAR_FOG));
        m.put("vehicle.brakeLightOn", LightStatePolicy.on(raw, LightStatePolicy.EVT_BRAKE_LAMP));
        // 巡航/胎压告警/门/温等其余字段仍按“未确认来源”给空值，不凭猜测量亮灯。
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
        // [0.8.0-rc.26] 车门：底座当前只确认收到主驾 9123 raw、无已标定“任一车门开启”汇总量 → 保持未知/不伪造。
        // 若后续底座在遥测里给出 anyDoorOpen（bool），此处透传；可视化只在为真时做“整车门”通用提示，不指定单门。
        Object anyDoorRaw = tel.get("anyDoorOpen");
        boolean anyDoorOpen = anyDoorRaw instanceof Boolean ? ((Boolean) anyDoorRaw) : "true".equalsIgnoreCase(String.valueOf(anyDoorRaw));
        m.put("vehicle.anyDoorOpen", anyDoorOpen); m.put("vehicle.doorAlertLabel", anyDoorOpen ? "车门未关" : "");
        m.put("vehicle.doorLockState", -1);
        m.put("vehicle.outsideTempC", null); m.put("vehicle.outsideTempText", "--°C");
        m.put("vehicle.insideTempC", null); m.put("vehicle.insideTempText", "--°C");
        m.put("vehicle.odoText", "--"); m.put("vehicle.pedestrianAlertState", -1);
        m.put("vehicle.pedestrianAlertKnown", false); m.put("vehicle.pedestrianAlertOff", false);
        m.put("vehicle.energyRecoveryMode", tel.get("energyRecoveryMode"));

        // [0.8.0-rc.8] 行驶识别只读遥测 → 主题可用字段（未标定/未收到保持 "--" 占位）
        String[] kpaKeys = {"tirePressurePos0KpaRaw", "tirePressurePos1KpaRaw", "tirePressurePos2KpaRaw", "tirePressurePos3KpaRaw"};
        String[] tempKeys = {"tireTempPos0CRaw", "tireTempPos1CRaw", "tireTempPos2CRaw", "tireTempPos3CRaw"};
        String[] kpaFields = {"tireFl", "tireFr", "tireRl", "tireRr"};
        String[] wheelNames = {"左前", "右前", "左后", "右后"};
        for (int wi = 0; wi < 4; wi++) {
            Object kv = tel.get(kpaKeys[wi]); boolean hasK = isNum(kv);
            double k = hasK ? num(kv, 0) : 0;
            m.put("vehicle." + kpaFields[wi] + "Kpa", hasK ? k : null);
            m.put("vehicle." + kpaFields[wi] + "KpaText", hasK ? i0(k) : "--");
            m.put("vehicle." + kpaFields[wi] + "BarText", hasK ? String.format(Locale.US, "%.2f", k / 100.0) : "--");
            Object tv = tel.get(tempKeys[wi]); boolean hasT = isNum(tv);
            double tc = hasT ? num(tv, 0) : 0;
            // [0.8.0-rc.25] 22109 胎温是有符号 i32：0xFFFFFFFE/0xFFFFFFFF = -2/-1℃，避免按 u32 显示成 42 亿℃
            if (hasT && tc > 2147483647.0) tc -= 4294967296.0;
            m.put("vehicle." + kpaFields[wi] + "TempText", hasT ? (i0(tc) + "°C") : "--");
            m.put("vehicle." + kpaFields[wi] + "Summary", hasK || hasT ? (wheelNames[wi] + " " + (hasK ? i0(k) + "kPa" : "--") + " · " + (hasT ? i0(tc) + "°C" : "--")) : (wheelNames[wi] + " -- kPa · --°C"));
        }
        Object ot = tel.get("outsideTempC");
        if (isNum(ot)) { double d = num(ot, 0); m.put("vehicle.outsideTempC", d); m.put("vehicle.outsideTempText", String.format(Locale.US, "%.1f°C", d)); }
        Object it = tel.get("insideTempC");
        if (isNum(it)) { double d = num(it, 0); m.put("vehicle.insideTempC", d); m.put("vehicle.insideTempText", String.format(Locale.US, "%.1f°C", d)); }
        Object odo = tel.get("odometerKm");
        if (isNum(odo)) m.put("vehicle.odoText", i0(num(odo, 0)));
        Object thr = tel.get("throttlePositionRaw");
        m.put("vehicle.throttleText", isNum(thr) ? (i0(num(thr, 0)) + "%") : "--");
        m.put("vehicle.throttleFxPct", isNum(thr) ? num(thr, 0) : 0);
        // [0.10.19] 外部充电由文件顶部 ChargingPolicy 统一计算（实车 AC/DC 输入位在充电时为 0）。
        m.put("vehicle.extCharging", extCh);
        m.put("vehicle.chargeSocPct", isNum(tel.get("batterySoeRaw")) ? num(tel.get("batterySoeRaw"), 0) : 0);
        Object ptc = tel.get("ptcOutletTempRaw");
        m.put("vehicle.ptcTempText", isNum(ptc) ? (i0(num(ptc, 0)) + "°C") : "--");
        Object bl = tel.get("brakeLampCtrlRaw");
        m.put("vehicle.brakeLampText", isNum(bl) ? (num(bl, 0) != 0 ? "开" : "关") : "--");
        Object aeb = tel.get("adasAebModeRaw");
        m.put("vehicle.adasAebModeText", isNum(aeb) ? i0(num(aeb, 0)) : "--");
        Object lka = tel.get("adasLkaModeRaw");
        m.put("vehicle.adasLkaModeText", isNum(lka) ? i0(num(lka, 0)) : "--");
        // [A16 2027-01-02] Cart 内 UDP 直订的 ADAS 快照：运行中且有值时覆盖/补充上述字段（纯 Cart 数据流）。
        AdasUdpClient adasUdp = AdasUdpClient.shared();
        Map<Integer, String> adasValues = new LinkedHashMap<>();
        if (adasUdp.isRunning()) {
            for (Map.Entry<Integer, AdasUdpClient.Entry> en : adasUdp.snapshot().entrySet()) {
                if (en.getValue() != null) adasValues.put(en.getKey(), en.getValue().value);
            }
        }
        AdasDashboardMapper.apply(m, adasUdp.isRunning(), adasValues, raw);
        Object lk = tel.get("locked");
        boolean lockKnown = (lk instanceof Boolean) || "true".equalsIgnoreCase(String.valueOf(lk)) || "false".equalsIgnoreCase(String.valueOf(lk));
        boolean locked = lockKnown && (Boolean.TRUE.equals(lk) || "true".equalsIgnoreCase(String.valueOf(lk)));
        m.put("vehicle.locked", lockKnown ? Boolean.valueOf(locked) : null); // [0.8.0-rc.26] 9144 落锁 bool，可空
        m.put("vehicle.lockText", lockKnown ? (locked ? "已锁" : "未锁") : "--");
        // [0.8.0-rc.26] 方向盘转角 6106（单位°，double，已是度）；缺失/非数值给 null，可视化不伪造角度。
        Object steerRaw = tel.get("steeringAngle");
        boolean hasSteer = isNum(steerRaw);
        double steerDeg = hasSteer ? num(steerRaw, 0) : 0;
        m.put("vehicle.steeringAngle", hasSteer ? Double.valueOf(steerDeg) : null);
        m.put("vehicle.steeringAngleText", hasSteer ? (i0(steerDeg) + "°") : "--°");
        m.put("vehicle.steeringAvailable", hasSteer);
        m.put("vehicle.faultSummary", m.get("vehicle.faultCount") + " 项");

        // 导航/媒体：底座不提供
        m.put("navi.active", false); m.put("navi.showCard", false);
        m.put("navi.nextRoadName", ""); m.put("navi.remainDistance", ""); m.put("navi.routeRemainDistance", null);
        m.put("navi.remainTime", ""); m.put("navi.arrivalTimeText", ""); m.put("navi.arrivalTimeShort", "");
        m.put("navi.etaSubText", ""); m.put("navi.hasTrafficLight", false); m.put("navi.hasLanes", false);
        m.put("media.hasTrack", false); m.put("media.playing", false);
        m.put("media.title", ""); m.put("media.artist", ""); m.put("media.lyricPrev", ""); m.put("media.lyricCurrent", ""); m.put("media.lyricNext", "");
        m.put("media.progress", 0);
        // v1.19/v1.21 媒体字段占位：底座当前无媒体数据源；提供稳定默认值，后续接入媒体快照后直接覆盖。
        m.put("media.durationSec", 0); m.put("media.positionSec", 0);
        m.put("media.durationText", "00:00"); m.put("media.positionText", "00:00");
        m.put("media.hasCover", false); m.put("media.cover", null);
        m.put("media.hasCoverColor", false); m.put("media.coverColor", ""); m.put("media.coverColorAlt", "");

        // 系统（本机时间，不是车机数据）
        long now = System.currentTimeMillis();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        SimpleDateFormat ymd = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        m.put("sys.timeHHmm", hm.format(new java.util.Date(now)));
        m.put("sys.dateYmd", ymd.format(new java.util.Date(now)));
        m.put("sys.weekdayText", wd[Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1]);
        m.put("sys.darkMode", s.isNightMode()); m.put("sys.showMap", false); m.put("sys.showNavi", false);
        return m;
    }
}
