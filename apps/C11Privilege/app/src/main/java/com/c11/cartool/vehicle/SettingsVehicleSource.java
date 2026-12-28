package com.c11.cartool.vehicle;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import com.c11.cartool.Sh;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Settings.Global 车辆信号读取器。
 *
 * <h2>为什么这条路可行</h2>
 * <p>SOME/IP 需要 {@code system_app} 或 {@code platform_app} 域：</p>
 * <pre>
 *   c11carcontrol202008  → u:r:system_app:s0    (sharedUserId=android.uid.system)
 *   pmotor.autonavi      → u:r:platform_app:s0  (/system/app/AutoNavi_C11)
 *   普通 App              → u:r:untrusted_app:s0 → avc denied，连不上 vsomeip
 * </pre>
 *
 * <p><b>但零跑的 system_app 应用会把 SOME/IP 收到的数据写进 Settings.Global。</b>
 * Settings.Global 是所有 App 都能读的，不需要任何权限。</p>
 *
 * <h2>上机实测（2026-12-14）</h2>
 * <pre>
 *   gear_level                  = 2     档位
 *   redlight_state              = 1     红绿灯状态
 *   redlight_remaining_second   = 61    倒计时
 *   camera_overspeed            = 0     超速
 *   C11CarFault                 = 0     整车故障
 *   C11AdasCarFault             = 0     ADAS 故障
 *   C11NapTireFault             = 0     胎压故障
 *   Car_batteryChangeStatus     = 0     换电状态
 *   strCarSlowChargeLockSts     = 1     慢充锁
 *   C11_MUSIC                   = 5     音乐状态
 *   C11_NAVI                    = 16    导航状态
 *   C11_BT                      = 13    蓝牙
 *   C11_CALL                    = 38    电话
 *   C11_ALARM                   = 13    告警
 *   C11_VOLUME_CONTROL          = -1    音量
 *   C11_MIC_STATE               = seize 麦克风
 *   C11_SPEECH                  = 33    语音
 *   C11_AutoSREENMODE           = 2     屏幕模式
 *   strCarSeat1216/1217/1505/1517 = 0   座椅
 * </pre>
 *
 * <h2>限制</h2>
 * <p>转向灯（9106/9107）<b>不在</b> Settings.Global 里，仍需 SOME/IP。本类不解决转向灯。</p>
 */
public final class SettingsVehicleSource {

    private static final String TAG = "C11Settings";

    /** 键 → 中文名（有值的实测项） */
    private static final String[][] KEYS = {
            // ── 行驶 ──
            {"gear_level",                "档位"},
            {"camera_overspeed",          "超速"},
            {"redlight_state",            "红绿灯状态"},
            {"redlight_remaining_second", "红绿灯倒计时"},

            // ── 故障 ──
            {"C11CarFault",               "整车故障"},
            {"C11AdasCarFault",           "ADAS故障"},
            {"C11NapTireFault",           "胎压故障"},
            {"Car_batteryChangeStatus",   "换电状态"},
            {"strCarSlowChargeLockSts",   "慢充锁"},

            // ── 座椅 ──
            {"strCarSeat1216",            "座椅1216"},
            {"strCarSeat1217",            "座椅1217"},
            {"strCarSeat1505",            "座椅1505"},
            {"strCarSeat1517",            "座椅1517"},

            // ── 娱乐/系统 ──
            {"C11_MUSIC",                 "音乐状态"},
            {"C11_NAVI",                  "导航状态"},
            {"C11_BT",                    "蓝牙"},
            {"C11_CALL",                  "电话"},
            {"C11_ALARM",                 "告警"},
            {"C11_VOLUME_CONTROL",        "音量"},
            {"C11_MIC_STATE",             "麦克风"},
            {"C11_SPEECH",                "语音"},
            {"C11_AutoSREENMODE",         "屏幕模式"},
        // 顶栏/座舱只读状态（rc.17；SystemUI/Kanzi Settings.Global 本地视图，未车端实时验证；不含 VIN/位置）
    {"strCarFace",                "人脸"},
    {"strCarBluetoothStatus",     "蓝牙状态"},
    {"strCarWirelessCharge",      "无线充电"},
    {"strCarCCConectSts",         "充电连接"},
    {"strCarChildLock",           "儿童锁"},
    {"strCarSentinelMode",        "哨兵（本地视图/非实时）"},
    {"strCarWindowForbit",        "车窗禁控"},
    {"strCarMirrorHeart",         "后视镜加热"},
    {"strCarPm25",                "PM2.5"},
    {"strCarWifiStatus",          "WiFi"},
    {"strCar4gLevel",             "4G信号"},
    {"strCarVehicleLock",         "车锁（本地视图）"},
    {"strCarTrunkState",          "后备箱"},
    {"strCarAirSwitch",           "空调开关（本地视图）"},
    {"strCarAirStatus",           "空调状态"},
    {"strCarAirInner",            "内外循环"},
    {"strCarAirWind",             "风量"},
    {"strCarFrontDefrost",        "前除霜"},
    {"strCarRearDefrost",         "后除霜"},
    {"rest_mode",                 "休息模式"},
    {"gps_state",                 "GPS状态"},
    {"leap_screen_state",         "屏幕状态"},
};

    private SettingsVehicleSource() { }

    /** 只允许仓库内登记的固定只读键；用于阻断 /api/state?source=settings&what=任意值 的注入与任意键读取。 */
    public static boolean isAllowedKey(String key) {
        if (key == null) return false;
        for (String[] kv : KEYS) {
            if (kv[0].equals(key)) return true;
        }
        return false;
    }

    /**
     * 读单个键。
     *
     * <p>优先用 {@code Settings.Global.getString}（App 内直读，最快）。
     * 降级到 {@code settings get global <key>} 只允许 {@link #KEYS} 白名单键，
     * 绝不把外部参数拼接进 shell 命令。</p>
     */
    public static String get(Context ctx, String key) {
        if (!isAllowedKey(key)) return null;
        // 1. 直读（App 内，可能有 SELinux 阻挡，但 settings 命令更稳）
        try {
            String v = Settings.Global.getString(ctx.getContentResolver(), key);
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) { }

        // 2. 降级：settings 命令
        try {
            Sh.Result r = Sh.local("settings get global " + key, 4000);
            if (r != null && r.out != null) {
                String v = r.out.trim();
                if (!v.isEmpty() && !"null".equals(v)) return v;
            }
        } catch (Throwable t) {
            Log.w(TAG, "get(" + key + ") 失败: " + t);
        }
        return null;
    }

    /**
     * 一次读全部（返回 JSON）。
     */
    public static String readAll(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            JSONObject vals = new JSONObject();
            int n = 0;
            for (String[] kv : KEYS) {
                String v = get(ctx, kv[0]);
                if (v != null) {
                    vals.put(kv[0], v);
                    n++;
                }
            }
            root.put("success", true);
            root.put("source", "Settings.Global");
            root.put("count", n);
            root.put("values", vals);
            return root.toString();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + t + "\"}";
        }
    }

    /**
     * 读全部，返回键→值映射（含中文名）。
     */
    public static Map<String, String> readAllMap(Context ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] kv : KEYS) {
            String v = get(ctx, kv[0]);
            if (v != null) out.put(kv[0] + " (" + kv[1] + ")", v);
        }
        return out;
    }

    /**
     * 只读行驶相关（给转向弹窗/仪表盘用）。
     */
    public static String readDrive(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            root.put("success", true);
            root.put("gear",           orNull(get(ctx, "gear_level")));
            root.put("overspeed",      orNull(get(ctx, "camera_overspeed")));
            root.put("redlight",       orNull(get(ctx, "redlight_state")));
            root.put("redlightLeft",   orNull(get(ctx, "redlight_remaining_second")));
            root.put("carFault",       orNull(get(ctx, "C11CarFault")));
            root.put("adasFault",      orNull(get(ctx, "C11AdasCarFault")));
            root.put("tireFault",      orNull(get(ctx, "C11NapTireFault")));
            root.put("slowChargeLock", orNull(get(ctx, "strCarSlowChargeLockSts")));
            return root.toString();
        } catch (Throwable t) {
            return "{\"success\":false}";
        }
    }

    private static String orNull(String s) {
        return s == null ? JSONObject.NULL.toString() : s;
    }

    /**
     * 档位数值 → 中文。
     */
    public static String gearText(String raw) {
        if (raw == null) return "未知";
        try {
            switch (Integer.parseInt(raw.trim())) {
                case 0: return "P";
                case 1: return "R";
                case 2: return "N";
                case 3: return "D";
                default: return "?" + raw;
            }
        } catch (Throwable t) {
            return raw;
        }
    }
}
