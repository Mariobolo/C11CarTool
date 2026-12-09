package com.c11.cartool.vehicle;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 直接车控入口（[v0.3.42]）—— 收敛所有迂回通道，用最直接的方式控制车机。
 *
 * <h3>为什么要这个类</h3>
 * 之前车控散落在 5 条通道（handMessage 语音 / tocarcontrol 广播 /
 * toairconditioner 广播 / Rightware 服务 / settings via ADB），问题是：
 * <ul>
 *   <li><b>语音通道有副作用</b>：会触发语音播报，且短时间高频触发会拥堵</li>
 *   <li><b>广播要中转 2 层</b>：App→Kanzi→SOME/IP→QNX，链路长</li>
 *   <li><b>ADB shell 有延迟</b>：每条命令都走 adbd 流，高频时拥堵</li>
 * </ul>
 *
 * <h3>本类的策略（借鉴车友 carvoice 的 SomeIpExecutor，见报告 185）</h3>
 * 按"最快、无副作用"排序，逐级降级：
 * <ol>
 *   <li><b>① Settings 直控</b>（本类核心）：{@link Settings.Global#putString} 通过
 *       {@link ContentResolver} 直接读写，<b>不经 ADB、不经语音、无播报、无拥堵</b>。
 *       前提：WRITE_SECURE_SETTINGS 权限（已通过 ADB 自授权拿到）。</li>
 *   <li><b>② 广播</b>：settings 无对应键时用 tocarcontrol（灯光/场景）。</li>
 *   <li><b>③ 语音语义</b>：最后手段，且必须<b>节流</b>（防拥堵+防播报刷屏）。</li>
 * </ol>
 *
 * <h3>关键改进（对比现有 VehicleController.putGlobal）</h3>
 * 现有 putGlobal 走 {@code Sh.run("settings put global ...")}（ADB shell），
 * 本类走 {@code Settings.Global.putString(contentResolver, ...)}（本地 Binder 调用）：
 * <ul>
 *   <li>延迟：ADB 流 ~100-300ms/条 → 本地调用 ~5-20ms</li>
 *   <li>拥堵：ADB 单流串行 → 无（系统 API 并发安全）</li>
 *   <li>副作用：都需要 WRITE_SECURE_SETTINGS，但本类无需 adbd 在线</li>
 * </ul>
 *
 * <h3>权限</h3>
 * 读：无需权限。写：需 WRITE_SECURE_SETTINGS（用 {@link #canWrite(Context)} 检查）。
 * 无权限时 {@link #setInt} 返回 false，调用方应降级到广播/语音。
 *
 * <h3>批量读取</h3>
 * {@link #readKeys(Context, List)} 一次读多个键（对照 ADB 的 settings list global，
 * 但无需 ADB）。车控信号字典见 VoiceEntityCatalog / DashboardRepository 的 73 键。
 */
public final class DirectVehicleControl {

    private static final String TAG = "DirectVC";

    // ── 车控键常量（与 carvoice SettingsChannel 对齐，见报告 185）──
    public static final String AIR_SWITCH      = "strCarAirSwitch";
    public static final String AIR_WIND        = "strCarAirWind";
    public static final String AIR_INNER       = "strCarAirInner";
    public static final String AIR_STATUS      = "strCarAirStatus";
    public static final String TEMP_DRIVER     = "strCar1409";
    public static final String TEMP_PASSENGER  = "strCar1410";
    public static final String FRONT_DEFROST   = "strCarFrontDefrost";
    public static final String REAR_DEFROST    = "strCarRearDefrost";
    public static final String MIRROR_HEAT     = "strCarMirrorHeart";
    public static final String CHILD_LOCK      = "strCarChildLock";
    public static final String WINDOW_FORBIT   = "strCarWindowForbit";
    public static final String SENTINEL        = "strCarSentinelMode";
    public static final String TRUNK_STATE     = "strCarTrunkState";
    public static final String VEHICLE_LOCK    = "strCarVehicleLock";
    public static final String PM25            = "strCarPm25";
    public static final String VOL_MUSIC       = "C11_MUSIC";
    public static final String VOL_NAVI        = "C11_NAVI";
    public static final String VOL_SPEECH      = "C11_SPEECH";
    public static final String VOL_CALL        = "C11_CALL";

    /** 温度编码：每 0.5℃ 一个单位（真机 strCar1409=52 ↔ 26℃） */
    public static final float TEMP_UNIT_C = 0.5f;

    private DirectVehicleControl() { }

    /** 是否有写权限 */
    public static boolean canWrite(Context ctx) {
        try {
            return ctx.checkCallingOrSelfPermission(
                    "android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读字符串（无需权限） */
    public static String get(Context ctx, String key) {
        try {
            return Settings.Global.getString(ctx.getContentResolver(), key);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读整数，失败返回默认值 */
    public static int getInt(Context ctx, String key, int def) {
        String v = get(ctx, key);
        if (v == null || v.trim().isEmpty()) return def;
        try {
            return (int) Double.parseDouble(v.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /**
     * 批量读取（一次遍历读多个键，无需 ADB）。
     *
     * @return key → value 的映射（读不到的键不在 map 中）
     */
    public static Map<String, String> readKeys(Context ctx, List<String> keys) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (ctx == null || keys == null) return out;
        ContentResolver cr = ctx.getContentResolver();
        for (String k : keys) {
            if (k == null) continue;
            try {
                String v = Settings.Global.getString(cr, k);
                if (v != null) out.put(k, v);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /** 写字符串（需 WRITE_SECURE_SETTINGS） */
    public static boolean set(Context ctx, String key, String value) {
        if (!canWrite(ctx)) return false;
        try {
            return Settings.Global.putString(ctx.getContentResolver(), key, value);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 写 + 回读校验（最多 3 次，间隔 250/500ms，与车友 putIntVerified 一致）。
     *
     * <p>车机 settings 落地有延迟，写后立即回读可能不一致，必须重试。</p>
     */
    public static boolean setVerified(Context ctx, String key, String value) {
        if (!set(ctx, key, value)) return false;
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                try { Thread.sleep(250L * i); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            String rb = get(ctx, key);
            if (value.equals(rb)) return true;
        }
        return false;
    }

    /** 写整数 + 回读校验 */
    public static boolean setInt(Context ctx, String key, int value) {
        return setVerified(ctx, key, String.valueOf(value));
    }

    // ── 语义化快捷方法（替代 VehicleController 里散落的 putGlobal 调用）──

    /** 空调开关 */
    public static boolean acPower(Context ctx, boolean on) {
        boolean ok = setInt(ctx, AIR_SWITCH, on ? 1 : 0);
        if (ok && !on) setInt(ctx, AIR_WIND, 0);  // 关空调时顺手关风量
        return ok;
    }

    /** 设定温度（℃），自动编码 ×2 */
    public static boolean setTemperature(Context ctx, boolean driver, int celsius) {
        int c = Math.max(16, Math.min(32, celsius));
        return setInt(ctx, driver ? TEMP_DRIVER : TEMP_PASSENGER, (int) (c / TEMP_UNIT_C));
    }

    /** 读温度（℃） */
    public static int getTemperature(Context ctx, boolean driver, int def) {
        return (int) (getInt(ctx, driver ? TEMP_DRIVER : TEMP_PASSENGER, def * 2) * TEMP_UNIT_C);
    }

    /** 设定风量 0-7 */
    public static boolean setFan(Context ctx, int level) {
        return setInt(ctx, AIR_WIND, Math.max(0, Math.min(7, level)));
    }

    /** 内外循环：0=外 1=内 2=自动 */
    public static boolean setCirculation(Context ctx, int mode) {
        return setInt(ctx, AIR_INNER, Math.max(0, Math.min(2, mode)));
    }

    /** 童锁（settings 直控；若车机无消费者，回退需语音——见报告 185） */
    public static boolean childLock(Context ctx, boolean on) {
        return setInt(ctx, CHILD_LOCK, on ? 1 : 0);
    }

    /** 车窗锁 */
    public static boolean windowLock(Context ctx, boolean on) {
        return setInt(ctx, WINDOW_FORBIT, on ? 1 : 0);
    }

    /** 哨兵模式 */
    public static boolean sentinelMode(Context ctx, boolean on) {
        return setInt(ctx, SENTINEL, on ? 1 : 0);
    }

    /** 后视镜加热 */
    public static boolean mirrorHeat(Context ctx, boolean on) {
        return setInt(ctx, MIRROR_HEAT, on ? 1 : 0);
    }

    /** 除霜 */
    public static boolean defrost(Context ctx, boolean front, boolean on) {
        return setInt(ctx, front ? FRONT_DEFROST : REAR_DEFROST, on ? 1 : 0);
    }

    /** 音量 0-31 */
    public static boolean volume(Context ctx, String which, int level) {
        String key;
        if (VOL_MUSIC.equals(which)) key = VOL_MUSIC;
        else if (VOL_NAVI.equals(which)) key = VOL_NAVI;
        else if (VOL_CALL.equals(which)) key = VOL_CALL;
        else key = VOL_SPEECH;
        return setInt(ctx, key, Math.max(0, Math.min(31, level)));
    }

    /** 常用车控键集（批量读取用） */
    public static List<String> commonKeys() {
        return java.util.Arrays.asList(
                AIR_SWITCH, AIR_WIND, AIR_INNER, AIR_STATUS,
                TEMP_DRIVER, TEMP_PASSENGER,
                FRONT_DEFROST, REAR_DEFROST, MIRROR_HEAT,
                CHILD_LOCK, WINDOW_FORBIT, SENTINEL, TRUNK_STATE, VEHICLE_LOCK, PM25,
                VOL_MUSIC, VOL_NAVI, VOL_SPEECH, VOL_CALL);
    }
}
