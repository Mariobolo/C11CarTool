package com.c11.cartool.vehicle;

import android.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 车辆动态状态服务（[v0.2.0]）—— 底座统一提供，应用只消费。
 *
 * <h2>为什么要放底座</h2>
 * <p>转向灯、方向盘、车速这些状态，应用自己去订阅 SOME/IP 会各有各的实现，
 * 一旦底座升级（比如发现更准的信号），所有应用都要改。
 * 统一放底座，应用只调 API，底座升级自动生效。</p>
 *
 * <h2>提供的状态</h2>
 * <ul>
 *   <li>{@code turn} —— 转向灯（left/right/off）</li>
 *   <li>{@code speed} —— 车速</li>
 *   <li>{@code gear} —— 档位</li>
 *   <li>{@code steering} —— 方向盘角度/扭矩</li>
 * </ul>
 *
 * <h2>信号来源（从 2534 个 CAN 信号里筛出）</h2>
 * <pre>
 *   转向灯开关：
 *     BCM_TURNLEFTSWTSTS  = 9106   ← 最可靠（用户意图）
 *     BCM_TURNRIGHTSWTSTS = 9107
 *   转向灯控制：
 *     BCM_TURNLEFTCTRL    = 9109
 *     BCM_TURNRIGHTCTRL   = 9111
 *   方向盘：
 *     ADAS_LKA_STEERINGWHEELANGLE = 14134
 *     EPS_STEERINGTORQUE          = 6108
 *   档位：1110
 * </pre>
 *
 * <h2>实现方式</h2>
 * <p>通过 {@link com.c11.cartool.someip.SomeIpSampler} 采样 CAN 服务，
 * 解析出这些状态。采样有成本（每次 3-10 秒），所以本类做短时缓存。</p>
 */
public final class VehicleState {

    private static final String TAG = "VehState";

    // ── 信号 ID（从 CAN_SIGNALS.json 筛选）──

    /** 左转向灯开关状态（用户打左转向灯）*/
    public static final int EVT_TURN_LEFT_SW  = 9106;
    /** 右转向灯开关状态 */
    public static final int EVT_TURN_RIGHT_SW = 9107;
    /** 左转向灯控制 */
    public static final int EVT_TURN_LEFT_CTRL  = 9109;
    /** 右转向灯控制 */
    public static final int EVT_TURN_RIGHT_CTRL = 9111;

    /** 方向盘角度（EPS，double 8B；payload 已是物理角度，实测 -2.8 度） */
    public static final int EVT_STEERING_ANGLE = 6106;
    /** 旧文档的 6108 未在车友 351 表/实收事件中出现，保留常量仅兼容 */
    public static final int EVT_STEERING_TORQUE = 6108;
    /** 车速（ESC，double 8B；payload 已是物理 km/h，实测 0） */
    public static final int EVT_SPEED = 11166;
    /** 车辆落锁状态 9144 BCM_VEHLOCKSTS（1=locked） */
    public static final int EVT_LOCK = 9144;
    public static final int EVT_KEY1 = 9101, EVT_KEY2 = 9102, EVT_KEY3 = 9103;

    /** 档位 */
    public static final int EVT_GEAR = 1110;

    /** 转向灯状态枚举 */
    public static final String TURN_OFF = "off";
    public static final String TURN_LEFT = "left";
    public static final String TURN_RIGHT = "right";
    public static final String TURN_HAZARD = "hazard";
    public static final String TURN_UNKNOWN = "unknown";

    /** 采样超时（秒）—— 太短可能抓不到周期信号 */
    private static final int SAMPLE_SECONDS = 3;

    /** 缓存（避免每次调用都采样） */
    private static volatile Snapshot cache = null;
    private static volatile long cacheAt = 0;
    /**
     * 快照发布代次：每次写入 cache/cacheAt 后自增。等待者据此判断「进入本次请求后是否真有新发布」，
     * 不依赖毫秒时间戳（同毫秒内的顺序请求会被 cacheAt >= requestAt 误判为等待者）。
     */
    private static final java.util.concurrent.atomic.AtomicLong publishSeq =
            new java.util.concurrent.atomic.AtomicLong();
    /** 缓存有效期 */
    /** vsomeip 采样走一次 pump 约 20s，缓存放宽到 15s；?refresh=1 可强制重采 */
    private static final long CACHE_TTL_MS = 15000;
    /**
     * 采样单飞锁：多个应用并发请求 /api/state 且需要回退 pump 采样时，只让一个线程真正采样，
     * 其余线程等待并共享同一次结果；避免后到请求各自撞上 pump 互斥而返回“忙”/空快照。
     */
    private static final Object SAMPLE_LOCK = new Object();

    private VehicleState() { }

    /**
     * 状态快照。
     */
    public static final class Snapshot {
        public String turn = TURN_UNKNOWN;
        public int speed = -1;
        public String gear = "";
        /** 落锁状态：locked / unlocked / unknown（9144 BCM_VEHLOCKSTS） */
        public String lock = "unknown";
        public double steeringAngle = Double.NaN;
        public double steeringTorque = Double.NaN;
        public long ts = 0;
        /** 原始信号值（调试用） */
        public Map<Integer, String> raw = new LinkedHashMap<>();

        public boolean hasTurn() { return !TURN_UNKNOWN.equals(turn); }

        public String toJson() {
            StringBuilder sb = new StringBuilder("{\"success\":true");
            sb.append(",\"turn\":\"").append(turn).append("\"");
            sb.append(",\"speed\":").append(speed);
            sb.append(",\"gear\":\"").append(gear == null ? "" : gear).append("\"");
            sb.append(",\"locked\":");
            if ("locked".equals(lock)) sb.append("true");
            else if ("unlocked".equals(lock)) sb.append("false");
            else sb.append("null");
            sb.append(",\"steeringAngle\":")
              .append(Double.isNaN(steeringAngle) ? "null" : steeringAngle);
            sb.append(",\"steeringTorque\":")
              .append(Double.isNaN(steeringTorque) ? "null" : steeringTorque);
            sb.append(",\"ts\":").append(ts);
            sb.append(",\"raw\":{");
            boolean first = true;
            for (Map.Entry<Integer, String> e : raw.entrySet()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(e.getKey()).append("\":\"")
                  .append(esc(e.getValue())).append("\"");
            }
            sb.append("}}");
            return sb.toString();
        }
    }

    /**
     * 读取当前车辆状态（带 2 秒缓存）。
     *
     * @param force 忽略缓存强制重新采样
     */
    public static Snapshot read(boolean force) {
        long requestAt = System.currentTimeMillis();
        // [2026-12-21] 发布代次须在请求入口读取：只有本请求之后确有新快照发布，等待者才复用。
        long seenSeq = publishSeq.get();
        // [2026-12-18] 快路径：若常驻 leap_link → ActiveLinkFeedServer → SignalNormalizer 已给出
        // 完整且新鲜的实时快照，直接返回（毫秒级，无需 pump）。任一核心字段缺失/过旧则回退原采样。
        Snapshot live = liveSnapshot(requestAt);
        if (live != null) {
            cache = live;
            cacheAt = requestAt;
            publishSeq.incrementAndGet();
            return live;
        }
        Snapshot c = cache;
        if (!force && c != null && (requestAt - cacheAt) < CACHE_TTL_MS) {
            return c;
        }
        // [2026-12-19 多应用优化] 采样单飞：并发回退采样只执行一次，等待者共享结果。
        synchronized (SAMPLE_LOCK) {
            long now = System.currentTimeMillis();
            Snapshot c2 = cache;
            if (c2 != null && publishSeq.get() != seenSeq && (now - cacheAt) < CACHE_TTL_MS) {
                // 等锁期间另一个请求（含 ?refresh=1）刚完成采样：直接复用，不重复起泵。
                return c2;
            }
            if (!force && c2 != null && (now - cacheAt) < CACHE_TTL_MS) return c2;
            Snapshot liveNow = liveSnapshot(now);
            if (liveNow != null) {
                cache = liveNow;
                cacheAt = now;
                publishSeq.incrementAndGet();
                return liveNow;
            }
            Snapshot s = sample();
            if (s != null) {
                cache = s;
                // 采样本身约 20s；缓存时间必须从采样【完成】后算，否则返回时已过期
                cacheAt = System.currentTimeMillis();
                publishSeq.incrementAndGet();
            }
            return s != null ? s : (c2 != null ? c2 : new Snapshot());
        }
    }

    private static final long LIVE_MAX_AGE_MS = 10_000L;

    /**
     * 从 ActiveLink 常驻事件流构造动态状态快照。
     * 仅在 turn/gear/speed/steeringAngle/locked 全部存在且各自更新时间在 10s 内时返回；
     * 否则返回 null（调用方回退原 vsomeip 采样）。原始值 raw 仅由已知字段重建（调试用）。
     */
    private static Snapshot liveSnapshot(long now) {
        try {
            com.c11.cartool.link.ActiveLinkManager mgr =
                    com.c11.cartool.link.ActiveLinkManager.getInstance();
            android.content.Context ctx = com.c11.cartool.Sh.app();
            boolean daemonActive = false;
            if (ctx != null) {
                try {
                    daemonActive = com.c11.cartool.link.LinkDaemonManager
                            .getInstance(ctx).isActive();
                } catch (Throwable ignored) { }
            }
            boolean turnFresh = fresh(mgr.signalUpdatedAt("signal.turn"), now);
            boolean gearFresh = fresh(mgr.telemetryFieldUpdatedAt("gear"), now)
                    || fresh(mgr.signalUpdatedAt("signal.gear"), now);
            boolean speedFresh = fresh(mgr.telemetryFieldUpdatedAt("speed"), now);
            boolean steerFresh = fresh(mgr.telemetryFieldUpdatedAt("steeringAngle"), now);
            boolean lockFresh = fresh(mgr.telemetryFieldUpdatedAt("locked"), now);
            boolean completeFresh = turnFresh && gearFresh && speedFresh && steerFresh && lockFresh;
            // daemon 未运行/未连接时：只有完整新鲜的 live 快照才走快路径，否则回退原 pump 采样。
            // daemon 活跃时：绝不回退 pump（会争用 car_main_sub 槽位并干扰 daemon），返回部分快照 +
            // Settings.Global 兜底（档位/落锁），缺失字段保持 unknown/-1/null，不编造。
            if (!daemonActive && !completeFresh) return null;
            Map<String, Object> sig = mgr.snapshotSignals();
            Map<String, Object> tel = mgr.snapshotTelemetry();
            Object turnObj = sig.get("signal.turn");
            Object gearObj = tel.get("gear");
            if (gearObj == null) gearObj = sig.get("signal.gear");
            Object speedObj = tel.get("speed");
            Object steerObj = tel.get("steeringAngle");
            Object lockObj = tel.get("locked");
            Snapshot s = new Snapshot();
            s.ts = now;
            s.turn = turnFresh && turnObj != null ? String.valueOf(turnObj) : TURN_UNKNOWN;
            s.gear = gearFresh && gearObj != null ? String.valueOf(gearObj) : "";
            s.speed = speedFresh && speedObj instanceof Number
                    ? (int) Math.round(((Number) speedObj).doubleValue()) : -1;
            s.steeringAngle = steerFresh && steerObj instanceof Number
                    ? ((Number) steerObj).doubleValue() : Double.NaN;
            boolean lkKnown = false;
            boolean lk = false;
            if (lockFresh && lockObj instanceof Boolean) {
                lk = ((Boolean) lockObj).booleanValue();
                lkKnown = true;
            } else if (lockFresh && sig.get("signal.locked") != null) {
                lk = "on".equals(String.valueOf(sig.get("signal.locked")));
                lkKnown = true;
            }
            if (!lkKnown && ctx != null) {
                try {
                    String v = android.provider.Settings.Global.getString(
                            ctx.getContentResolver(), "strCarVehicleLock");
                    if ("1".equals(v)) { lk = true; lkKnown = true; }
                    else if ("0".equals(v)) { lk = false; lkKnown = true; }
                } catch (Throwable ignored) { }
            }
            s.lock = lkKnown ? (lk ? "locked" : "unlocked") : "unknown";
            if (s.gear.isEmpty() && ctx != null) {
                try {
                    String g = android.provider.Settings.Global.getString(
                            ctx.getContentResolver(), "gear_level");
                    if (g != null) s.gear = g;
                } catch (Throwable ignored) { }
            }
            if (!TURN_UNKNOWN.equals(s.turn)) {
                if ("left".equals(s.turn)) { s.raw.put(9106, "1"); s.raw.put(9107, "0"); }
                else if ("right".equals(s.turn)) { s.raw.put(9106, "0"); s.raw.put(9107, "1"); }
                else if ("hazard".equals(s.turn)) { s.raw.put(9108, "1"); }
                else { s.raw.put(9106, "0"); s.raw.put(9107, "0"); s.raw.put(9108, "0"); }
            }
            if (!s.gear.isEmpty()) s.raw.put(1110, s.gear);
            if (s.speed >= 0) s.raw.put(11166, String.valueOf(s.speed));
            if (!Double.isNaN(s.steeringAngle)) s.raw.put(6106, String.valueOf(s.steeringAngle));
            if (lkKnown) s.raw.put(9144, lk ? "1" : "0");
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean fresh(long at, long now) {
        return at > 0 && now - at <= LIVE_MAX_AGE_MS;
    }

    /** 只读转向灯状态（最常用，可能走缓存）。 */
    public static String turnState(boolean force) {
        Snapshot s = read(force);
        return s.turn;
    }

    /**
     * 实际采样。
     *
     * <p>订阅 CAN 服务下这几个事件，取回值后解析。</p>
     */
    private static Snapshot sample() {
        try {
            android.content.Context ctx = com.c11.cartool.Sh.app();
            if (ctx == null) {
                Log.w(TAG, "context 未初始化");
                return null;
            }
            // 2026-12-17：改走 vsomeip 本地 router 客户端（已实测收到 351 表中的真实事件/payload）
            int[] events = {
                    EVT_TURN_LEFT_SW, EVT_TURN_RIGHT_SW,
                    EVT_GEAR, EVT_STEERING_ANGLE, EVT_SPEED, EVT_LOCK,
                    EVT_KEY1, EVT_KEY2, EVT_KEY3,
                    21400, 45102, 45103, 45108, 10105
            };
            Map<Integer, String> m = com.c11.cartool.someip.VSomeipSampler
                    .sampleCan(ctx, events, SAMPLE_SECONDS);

            Snapshot s = new Snapshot();
            s.ts = System.currentTimeMillis();
            if (m == null) {
                Log.w(TAG, "采样无数据");
                return s;
            }
            s.raw.putAll(m);

            // 转向灯：9106/9107 开关状态（旧 9109/9111/14134/6108 不在 351 表也收不到）
            String lsw = m.get(EVT_TURN_LEFT_SW);
            String rsw = m.get(EVT_TURN_RIGHT_SW);
            boolean left = on(lsw);
            boolean right = on(rsw);
            if (left && right) s.turn = TURN_HAZARD;
            else if (left) s.turn = TURN_LEFT;
            else if (right) s.turn = TURN_RIGHT;
            else if (lsw != null || rsw != null) {
                s.turn = TURN_OFF;
            }

            // 档位
            String gear = m.get(EVT_GEAR);
            if (gear != null) s.gear = gear;

            // 车速与方向盘角度：double 事件 payload 已是物理量（实测 6106=-2.8 度、11166=0 km/h）
            Double sp = num(m.get(EVT_SPEED));
            if (sp != null) s.speed = (int) Math.round(sp);
            Double ang = num(m.get(EVT_STEERING_ANGLE));
            if (ang != null) s.steeringAngle = ang;
            // 落锁状态 9144（1=locked）
            String lockV = m.get(EVT_LOCK);
            if ("1".equals(lockV)) s.lock = "locked";
            else if ("0".equals(lockV)) s.lock = "unlocked";

            Log.i(TAG, "状态(vsomeip): turn=" + s.turn + " gear=" + s.gear
                    + " speed=" + s.speed + " angle=" + s.steeringAngle
                    + " lock=" + s.lock + " 信号数=" + m.size());
            return s;
        } catch (Throwable t) {
            Log.w(TAG, "采样异常: " + t);
            return null;
        }
    }

    /** 判断信号值是否为"开"。 */
    private static boolean on(String v) {
        if (v == null) return false;
        String s = v.trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s);
    }

    private static Double num(String v) {
        if (v == null) return null;
        try { return Double.parseDouble(v.trim()); }
        catch (Throwable t) { return null; }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\"", "\\\"");
    }
}
