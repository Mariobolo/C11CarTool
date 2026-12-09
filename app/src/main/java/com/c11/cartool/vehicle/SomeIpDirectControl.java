package com.c11.cartool.vehicle;

import java.lang.reflect.Method;

/**
 * SOME/IP 车控直控（[v0.3.42]）—— 反射调用车机自带的 VSomeipPubNative。
 *
 * <h3>为什么用反射</h3>
 * {@code com.leapmotor.someip.jni.VSomeipPubNative} 是车机系统类，
 * 我们工程里没有它的编译期依赖。用反射可以在不引入 jar 的情况下调用，
 * 系统没有该类时优雅降级（{@link #isAvailable()} 返回 false）。
 *
 * <h3>实证依据（车友 carvoice，见报告 134/187）</h3>
 * <ul>
 *   <li>untrusted_app 能加载 libsomeip.leapmotor.so（车友已验证）</li>
 *   <li>appName="speech_pub", serviceId=36899, instanceId=36900, groupId=36870</li>
 *   <li>64 个事件 ID（EVENTS 常量）</li>
 *   <li><b>双发机制</b>：publish() 先发真实值，再发 "#" 哨兵 —— 必须照抄</li>
 * </ul>
 *
 * <h3>⚠ 只有一个坑</h3>
 * 车友源码里自动驻车用 event 1600，但 1600 不在 EVENTS 列表里（没 addEvent），
 * 所以那条命令实际可能无效。我们照实保留并标注，待实测确认。
 *
 * <h3>已确认语义（车友源码明确映射，仅 4 个）</h3>
 * <pre>
 *   1505 座椅加热     "1"=开 "0"=关
 *   1506 座椅通风     "1"=开 "0"=关
 *   1703 能量回收     "1"=低 "2"=中 "3"=高
 *   1600 自动驻车     "1"=开 "0"=关  ⚠ 未注册事件，存疑
 * </pre>
 * 其余 60 个事件连车友自己也没映射，不要臆测（见报告 187）。
 */
public final class SomeIpDirectControl {

    private static final String TAG = "SomeIpDirect";
    private static final String CLASS_PUB = "com.leapmotor.someip.jni.VSomeipPubNative";
    private static final String CLASS_INFO = "com.leapmotor.someip.jni.SomeipInfo";

    private static final String APP_NAME = "speech_pub";
    private static final int SERVICE_ID = 36899;
    private static final int INSTANCE_ID = 36900;
    private static final int GROUP_ID = 36870;

    /** carvoice 的 64 个事件 ID（原样保留，含未映射的） */
    public static final int[] EVENTS = {
            1006, 1002, 1003, 1009, 1010, 1011, 1012, 1100, 1101, 1102,
            1103, 1104, 1105, 1120, 1209, 1400, 1401, 1402, 1403, 1404,
            1405, 1407, 1409, 1410, 1412, 1413, 1415, 1417, 1419, 1420,
            1701, 1902, 1307, 1001, 1506, 1518, 1505, 1517, 1216, 1217,
            1406, 1500, 1501, 1502, 1503, 1512, 1513, 1514, 1515, 91300,
            7001, 1214, 1204, 1205, 1423, 1115, 1112, 1614, 1615, 1616,
            1617, 1618, 1619
    };

    // ── 已确认语义的事件 ID ──
    public static final int EV_SEAT_DRIVER_HEAT   = 1505;
    public static final int EV_SEAT_PASS_HEAT     = 1505;  // 车友源码：主副驾都用 1505（待验证）
    public static final int EV_SEAT_DRIVER_VENT   = 1506;
    public static final int EV_SEAT_PASS_VENT     = 1506;  // 同上
    public static final int EV_ENERGY_RECOVERY    = 1703;
    public static final int EV_AUTO_HOLD          = 1600;  // ⚠ 未 addEvent

    /** 哨兵值：车友 publish() 每次发两帧，第二帧固定 "#" */
    private static final byte[] SENTINEL = "#".getBytes();

    private static volatile Object pub = null;
    private static volatile boolean available = false;
    private static volatile String lastError = "";

    private SomeIpDirectControl() { }

    /** 初始化（反射）。线程安全，重复调用幂等。 */
    public static synchronized boolean init() {
        if (available) return true;
        try {
            Class<?> clsPub = Class.forName(CLASS_PUB);
            Class<?> clsInfo = Class.forName(CLASS_INFO);

            pub = clsPub.newInstance();
            Object info = clsInfo.newInstance();
            set(info, "setAppName", String.class, APP_NAME);
            set(info, "setServiceId", int.class, SERVICE_ID);
            set(info, "setInstanceId", int.class, INSTANCE_ID);
            // 车友设置了 reliability=1（setReliability 是 SomeipInfo 的方法）
            try { set(info, "setReliability", int.class, 1); } catch (Throwable ignored) { }

            call(pub, "init", info);
            call(pub, "addGroup", GROUP_ID);
            for (int e : EVENTS) call(pub, "addEvent", e);
            call(pub, "start");

            available = true;
            lastError = "";
            return true;
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            available = false;
            return false;
        }
    }

    public static boolean isAvailable() { return available; }
    public static String lastError() { return lastError; }

    /**
     * 发布事件（双发：真实值 + "#" 哨兵）。
     *
     * <p>车友源码证明必须双发，否则可能只改显示不执行（见报告 187）。</p>
     */
    public static synchronized boolean publish(int eventId, String value) {
        if (!available || pub == null || eventId <= 0 || value == null) return false;
        try {
            byte[] payload = value.getBytes("UTF-8");
            call(pub, "notify", eventId, payload);
            call(pub, "notify", eventId, SENTINEL);   // ★ 双发哨兵
            return true;
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            return false;
        }
    }

    // ── 语义化快捷方法（仅已确认的 4 个事件）──

    /** 座椅加热（on=1/off=0） */
    public static boolean seatHeat(boolean on) {
        return ensure() && publish(EV_SEAT_DRIVER_HEAT, on ? "1" : "0");
    }

    /** 座椅通风（on=1/off=0） */
    public static boolean seatVent(boolean on) {
        return ensure() && publish(EV_SEAT_DRIVER_VENT, on ? "1" : "0");
    }

    /** 能量回收：0=低 1=中 2=高（映射为 1703 的 1/2/3） */
    public static boolean energyRecovery(int level) {
        if (level < 0 || level > 2) return false;
        return ensure() && publish(EV_ENERGY_RECOVERY, String.valueOf(level + 1));
    }

    /** 自动驻车（⚠ 事件 1600 未注册，实测前不保证有效） */
    public static boolean autoHold(boolean on) {
        return ensure() && publish(EV_AUTO_HOLD, on ? "1" : "0");
    }

    /** 事件 1600 是否在注册列表里（供诊断） */
    public static boolean isAutoHoldEventRegistered() {
        for (int e : EVENTS) if (e == EV_AUTO_HOLD) return true;
        return false;
    }

    private static boolean ensure() { return available || init(); }

    // ── 反射工具 ──
    private static void set(Object target, String method, Class<?> paramType, Object value)
            throws Exception {
        Method m = target.getClass().getMethod(method, paramType);
        m.invoke(target, value);
    }

    private static void call(Object target, String method, Object... args)
            throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) types[i] = args[i].getClass();
        // int 参数需要拆箱匹配
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Integer) types[i] = int.class;
            else if (args[i] instanceof Boolean) types[i] = boolean.class;
        }
        Method m = target.getClass().getMethod(method, types);
        m.invoke(target, args);
    }
}
