package com.c11.cartool.vehicle;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多源信号融合器（[v0.3.34]）。
 *
 * <h3>为什么要融合</h3>
 * 同一信号可能来自多个通道：
 * <ul>
 *   <li>SOC：logcat（变化才上报）+ UDS（按需拉取，更准）</li>
 *   <li>电压/电流：logcat（实时）+ UDS（准确）</li>
 *   <li>SOH：仅 UDS</li>
 * </ul>
 * 若无规则地「后来覆盖先前」，会出现旧数据覆盖新数据、
 * 低精度数据覆盖高精度数据的问题。
 *
 * <h3>融合规则（确定性）</h3>
 * <ol>
 *   <li><b>优先级优先</b>：优先级高的来源胜出（UDS=30 > logcat=20 > settings=10）</li>
 *   <li><b>同级比时效</b>：优先级相同时，时间戳新的胜出</li>
 *   <li><b>过期保护</b>：超过 {@link #STALE_MS} 的读数视为过期，不参与本轮融合</li>
 *   <li><b>缓存降级</b>：本轮无任何有效读数时，返回上次结果并标注「缓存」</li>
 * </ol>
 *
 * <h3>可测试性</h3>
 * 纯 Java，无 Android 依赖，可在 PC 上用 main() 跑逻辑自测。
 */
public final class SignalMerger {

    /** 来源优先级常量 */
    public static final int PRIO_SETTINGS = 10;
    public static final int PRIO_LOGCAT   = 20;
    public static final int PRIO_UDS      = 30;

    /** 读数有效期（毫秒）——超过则视为过期 */
    public static final long STALE_MS = 3 * 60 * 1000L;

    /** 每个 key 当前的最佳读数 */
    private final Map<String, SignalReading> best =
            new LinkedHashMap<String, SignalReading>();

    /** 上一次各 key 的值（用于缓存降级） */
    private final Map<String, Float> lastValues = new HashMap<String, Float>();
    private final Map<String, String> lastSources = new HashMap<String, String>();

    /**
     * 提交一个读数。同一 key 反复提交时，内部按规则保留最佳者。
     *
     * <p>[v0.3.34 修正] 优先级高者胜出，但【过期的高优先级读数】不得压制
     * 新鲜的低优先级读数（例：UDS 30s 前的值 vs logcat 5s 前的值，
     * 若 UDS 已超 STALE_MS 则让位给 logcat）。</p>
     *
     * @return 是否接受了本次读数
     */
    public synchronized boolean submit(SignalReading r) {
        if (r == null || r.key == null) return false;
        if (Float.isNaN(r.value) || Float.isInfinite(r.value)) return false;

        long now = System.currentTimeMillis();
        boolean rFresh = now - r.ts <= STALE_MS;
        if (!rFresh) return false;   // 提交进来的本身就是过期数据，直接拒绝

        SignalReading cur = best.get(r.key);
        if (cur == null) {
            best.put(r.key, r);
            return true;
        }
        boolean curFresh = now - cur.ts <= STALE_MS;

        // 规则0：当前是过期读数 → 任何新鲜读数都可替换
        if (!curFresh) {
            best.put(r.key, r);
            return true;
        }
        // 规则1：优先级高者胜
        if (r.priority > cur.priority) {
            best.put(r.key, r);
            return true;
        }
        // 规则2：同级比时效（新者胜）
        if (r.priority == cur.priority && r.ts > cur.ts) {
            best.put(r.key, r);
            return true;
        }
        return false;
    }

    /** 取某 key 的融合结果（含来源标注），无有效值返回 null */
    public synchronized Merged get(String key, long now) {
        SignalReading r = best.get(key);
        if (r != null && now - r.ts <= STALE_MS) {
            lastValues.put(key, r.value);
            lastSources.put(key, r.source);
            return new Merged(r.value, r.source, false);
        }
        // 过期/无读数 → 缓存降级
        Float v = lastValues.get(key);
        if (v != null) {
            String src = lastSources.get(key);
            return new Merged(v, src == null ? "缓存" : src + "·缓存", true);
        }
        return null;
    }

    /** 取纯数值（无值返回 -1） */
    public float value(String key, long now) {
        Merged m = get(key, now);
        return m == null ? -1 : m.value;
    }

    /** 清空本轮读数（保留缓存）。每轮采集开始时调用。 */
    public synchronized void newRound() {
        best.clear();
    }

    /** 融合结果 */
    public static final class Merged {
        public final float value;
        /** 来源标注（用于 UI 显示） */
        public final String source;
        /** 是否为缓存值 */
        public final boolean cached;

        Merged(float value, String source, boolean cached) {
            this.value = value;
            this.source = source;
            this.cached = cached;
        }

        /** UI 副行文本 */
        public String channelLabel() {
            return cached ? source + "（缓存）" : source;
        }

        @Override
        public String toString() {
            return value + " [" + channelLabel() + "]";
        }
    }

    // ══════════════════════════════════════════════════════════
    // PC 端逻辑自测：java -cp . com.c11.cartool.vehicle.SignalMerger
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        long t0 = System.currentTimeMillis();
        SignalMerger m = new SignalMerger();

        // 场景1：logcat 与 UDS 同时报 SOC → UDS 应胜出
        m.submit(new SignalReading("soc", 60, "logcat", PRIO_LOGCAT, t0));
        m.submit(new SignalReading("soc", 61, "UDS", PRIO_UDS, t0 - 1000));
        check("优先级胜出", m.value("soc", t0) == 61);

        // 场景2：同级新旧 → 新的胜出
        m.submit(new SignalReading("voltage", 340, "logcat", PRIO_LOGCAT, t0 - 5000));
        m.submit(new SignalReading("voltage", 341, "logcat", PRIO_LOGCAT, t0));
        check("时效胜出", m.value("voltage", t0) == 341);

        // 场景3：过期读数 → 缓存降级
        m.newRound();
        check("缓存降级", m.value("voltage", t0 + 10 * 60 * 1000) == 341);
        check("缓存标注", m.get("voltage", t0 + 10 * 60 * 1000).cached);

        // 场景4：无值 → -1
        check("无值返回-1", m.value("never", t0) == -1);

        // 场景5：NaN 被拒
        m.submit(new SignalReading("soc", Float.NaN, "UDS", PRIO_UDS, t0));
        check("NaN拒绝", m.get("soc", t0).value == 61);

        // 场景6：新轮次后旧读数不参与，但缓存可用
        m.newRound();
        m.submit(new SignalReading("soc", 62, "logcat", PRIO_LOGCAT, t0 + 1000));
        check("新轮低优先级生效", m.value("soc", t0 + 1000) == 62);

        // 场景7：过期的高优先级读数被新鲜的低优先级替换
        SignalMerger m2 = new SignalMerger();
        long old = System.currentTimeMillis() - (STALE_MS + 60000);
        long fresh = System.currentTimeMillis();
        m2.submit(new SignalReading("soc", 99, "UDS", PRIO_UDS, old));  // 过期UDS
        m2.submit(new SignalReading("soc", 55, "logcat", PRIO_LOGCAT, fresh));
        check("过期高优先级让位", m2.value("soc", fresh) == 55);

        // 场景8：过期数据提交被直接拒绝
        SignalMerger m3 = new SignalMerger();
        m3.submit(new SignalReading("soc", 88, "UDS", PRIO_UDS, old));  // 提交即过期
        check("过期提交被拒", m3.value("soc", fresh) == -1);

        System.out.println("★ SignalMerger 逻辑自测全部通过（8 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
