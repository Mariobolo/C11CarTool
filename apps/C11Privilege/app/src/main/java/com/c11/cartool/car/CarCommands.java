package com.c11.cartool.car;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 固定车控命令注册表（纯数据，纯 Java，可离线单测）。
 *
 * <p>本表是 /api/car/* 唯一允许触达 Settings.Global 的命令/键来源：
 * 只收录旧 CarTool 源码/历史记录里出现过的少数座舱键，每个参数、取值范围与编码都写死；
 * <b>不在本表内的一切命令/键/广播/SOME-IP 写都不属于本接口能力</b>。</p>
 *
 * <p>风险分级：</p>
 * <ul>
 *   <li>{@link #RISK_COMFORT}：低风险座舱舒适项，enabled=true，可按契约尝试下发；仅回读严格相等时才 verified；</li>
 *   <li>{@link #RISK_RESTRICTED}：安全/视野/热管理相关，登记但 enabled=false，
 *       调用一律返回 1203 且不发生任何写入；待实车确认后再单独评审放开。</li>
 * </ul>
 *
 * <p>calibration 固定为 {@link #CALIBRATION_LEGACY}（"legacy-source"）：Settings 键名、取值范围与编码来自旧
 * CarTool 源码/历史标定记录；<b>仍为 legacy-source 未标定</b>（2026-12-18 已上机做受控写入/回读实测，但未做值域与执行器标定），
 * 回读一致不等于执行器物理生效。</p>
 */
public final class CarCommands {

    private CarCommands() { }

    public static final String CALIBRATION_LEGACY = "legacy-source";

    public static final String RISK_COMFORT = "comfort";
    public static final String RISK_RESTRICTED = "restricted";

    public static final String AC_POWER = "ac.power";
    public static final String AC_FAN = "ac.fan";
    public static final String AC_TEMPERATURE = "ac.temperature";
    public static final String AC_CIRCULATION = "ac.circulation";
    public static final String AC_DEFROST = "ac.defrost";
    public static final String MIRROR_HEAT = "mirror.heat";

    public static final String K_AIR_SWITCH = "strCarAirSwitch";
    public static final String K_AIR_WIND = "strCarAirWind";
    public static final String K_AIR_INNER = "strCarAirInner";
    public static final String K_TEMP_DRIVER = "strCar1409";
    public static final String K_TEMP_PASSENGER = "strCar1410";
    public static final String K_FRONT_DEFROST = "strCarFrontDefrost";
    public static final String K_REAR_DEFROST = "strCarRearDefrost";
    public static final String K_MIRROR_HEAT = "strCarMirrorHeart";

    /** 单个固定参数的契约。enum 用 values；integer 用 min/max（闭区间）。 */
    public static final class ParamSpec {
        public final String name;
        public final String type;
        public final String[] values;
        public final int min;
        public final int max;
        public final String unit;
        public final String note;

        private ParamSpec(String name, String type, String[] values, int min, int max, String unit, String note) {
            this.name = name;
            this.type = type;
            this.values = values;
            this.min = min;
            this.max = max;
            this.unit = unit;
            this.note = note;
        }

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("type", type);
            m.put("required", Boolean.TRUE);
            if ("enum".equals(type)) {
                List<String> vs = new ArrayList<>();
                for (String v : values) vs.add(v);
                m.put("values", vs);
            } else {
                m.put("min", min);
                m.put("max", max);
                if (unit != null) m.put("unit", unit);
            }
            if (note != null) m.put("note", note);
            return m;
        }
    }

    /** 一条固定命令：目标键、参数契约与风险/启用状态均不可变。 */
    public static final class CommandDef {
        public final String id;
        public final String title;
        public final String risk;
        public final boolean enabled;
        public final String disabledReason;
        public final String calibration;
        public final String[] settingsKeys;
        public final String encoding;
        public final ParamSpec[] params;

        private CommandDef(String id, String title, String risk, boolean enabled, String disabledReason,
                           String calibration, String[] settingsKeys, String encoding, ParamSpec... params) {
            this.id = id;
            this.title = title;
            this.risk = risk;
            this.enabled = enabled;
            this.disabledReason = disabledReason;
            this.calibration = calibration;
            this.settingsKeys = settingsKeys;
            this.encoding = encoding;
            this.params = params;
        }

        public ParamSpec param(String name) {
            if (name == null) return null;
            for (ParamSpec p : params) if (p.name.equals(name)) return p;
            return null;
        }

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("title", title);
            m.put("risk", risk);
            m.put("enabled", enabled);
            m.put("calibration", calibration);
            if (disabledReason != null) m.put("disabledReason", disabledReason);
            List<String> keys = new ArrayList<>();
            for (String k : settingsKeys) keys.add(k);
            m.put("settingsKeys", keys);
            m.put("encoding", encoding);
            List<Map<String, Object>> ps = new ArrayList<>();
            for (ParamSpec p : params) ps.add(p.toJson());
            m.put("params", ps);
            return m;
        }
    }

    private static ParamSpec enumParam(String name, String note, String... values) {
        return new ParamSpec(name, "enum", values.clone(), 0, 0, null, note);
    }

    private static ParamSpec intParam(String name, int min, int max, String unit, String note) {
        return new ParamSpec(name, "integer", null, min, max, unit, note);
    }

    private static final Map<String, CommandDef> BY_ID;
    private static final List<CommandDef> ALL;

    static {
        List<CommandDef> list = new ArrayList<>();

        // ── 低风险座舱舒适（开放） ──────────────────────────────────────────
        list.add(new CommandDef(AC_POWER, "空调开关", RISK_COMFORT, true, null, CALIBRATION_LEGACY,
                new String[]{K_AIR_SWITCH},
                "state=on→1，off→0；只写空调开关本身，不附带改风量/温度/循环/模式",
                enumParam("state", "on=开，off=关；只接受小写枚举", "on", "off")));

        list.add(new CommandDef(AC_FAN, "空调风量", RISK_COMFORT, true, null, CALIBRATION_LEGACY,
                new String[]{K_AIR_WIND},
                "speed 原样写入（1–7）；越界直接拒绝不裁剪；不自动开启空调开关",
                intParam("speed", 1, 7, "档", "严格十进制整数 1–7（旧 VehicleController.setAcFanSpeed 口径；旧 DirectVehicleControl.setFan 曾接受 0，本接口不开放 0）")));

        list.add(new CommandDef(AC_TEMPERATURE, "空调温度（主驾/副驾分区）", RISK_COMFORT, true, null, CALIBRATION_LEGACY,
                new String[]{K_TEMP_DRIVER, K_TEMP_PASSENGER},
                "zone=driver→strCar1409，passenger→strCar1410；celsius×2（写入 32–64）；只写目标分区，不自动开启空调开关",
                enumParam("zone", "driver=主驾（strCar1409），passenger=副驾（strCar1410）", "driver", "passenger"),
                intParam("celsius", 16, 32, "°C", "整数摄氏度 16–32；越界直接拒绝不裁剪；不接受小数（编码为 ×2 的整数串）")));

        list.add(new CommandDef(AC_CIRCULATION, "空调循环（仅已标定项）", RISK_COMFORT, true, null, CALIBRATION_LEGACY,
                new String[]{K_AIR_INNER},
                "mode=out→0（外循环），in→1（内循环）；自动循环 raw=2 未标定，不开放",
                enumParam("mode", "out=外循环（0），in=内循环（1）；auto/2 未标定不开放", "out", "in")));

        // ── 受限（仅登记，enabled=false，不写入） ──────────────────────────
        list.add(new CommandDef(AC_DEFROST, "前后除霜", RISK_RESTRICTED, false,
                "涉及视野/行车安全，骨架阶段仅登记不开放；调用返回 1203 且不写入", CALIBRATION_LEGACY,
                new String[]{K_FRONT_DEFROST, K_REAR_DEFROST},
                "若未来放开：position=front→strCarFrontDefrost，rear→strCarRearDefrost；state=on→1，off→0（当前不写入）",
                enumParam("position", "front=前挡除霜，rear=后窗除霜", "front", "rear"),
                enumParam("state", "on=开，off=关", "on", "off")));

        list.add(new CommandDef(MIRROR_HEAT, "后视镜加热", RISK_RESTRICTED, false,
                "涉及视野/热管理，骨架阶段仅登记不开放；调用返回 1203 且不写入", CALIBRATION_LEGACY,
                new String[]{K_MIRROR_HEAT},
                "若未来放开：state=on→strCarMirrorHeart=1，off→0（当前不写入）",
                enumParam("state", "on=开，off=关", "on", "off")));

        Map<String, CommandDef> by = new LinkedHashMap<>();
        for (CommandDef c : list) by.put(c.id, c);
        BY_ID = Collections.unmodifiableMap(by);
        ALL = Collections.unmodifiableList(list);
    }

    /** @return 已登记命令；未知返回 null */
    public static CommandDef find(String id) {
        return id == null ? null : BY_ID.get(id);
    }

    /** 固定顺序的全部已登记命令（含 enabled=false 的受限项，供 catalog 展示）。 */
    public static List<CommandDef> all() {
        return ALL;
    }
}
