package com.c11.cartool.vehicle;

/**
 * 一条带来源标注的信号读数（[v0.3.34]）。
 *
 * <p>这是多源融合的最小单元：任何通道读到的数据都包装成本对象，
 * 由 {@link SignalMerger} 按「优先级 + 时效」决定最终展示值。</p>
 */
public final class SignalReading {

    /** 规范信号键，如 soc / voltage / current / soh */
    public final String key;
    /** 数值 */
    public final float value;
    /** 来源名（用于 UI 标注与排障），如 UDS / logcat / settings */
    public final String source;
    /** 来源优先级（越大越优先） */
    public final int priority;
    /** 读取时刻（毫秒） */
    public final long ts;

    public SignalReading(String key, float value, String source, int priority, long ts) {
        this.key = key;
        this.value = value;
        this.source = source;
        this.priority = priority;
        this.ts = ts;
    }

    @Override
    public String toString() {
        return key + "=" + value + " [" + source + " p=" + priority + " ts=" + ts + "]";
    }
}
