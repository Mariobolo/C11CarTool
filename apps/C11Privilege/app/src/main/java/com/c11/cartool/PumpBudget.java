package com.c11.cartool;

/**
 * 命令泵（pump）单次执行预算（[2026-12-21 N-14 补丁]）。
 *
 * <p>背景：一次完整泵约 15~25 秒。第四批初版把预算写成
 * {@code timeout <= 0 ? 60000 : timeout}，声明了 30s 下限却未参与计算；
 * 默认 /api/exec（timeout=15000）只给 15 秒，正常泵会在预算处被判超时并降级
 * （预算耗尽会得到 {@code timeout=true, channelFailed=true}，{@code Sh.run} 随后尝试下一通道）。</p>
 *
 * <p>规则（与 {@code Sh.run} 的 timeout 语义一致）：</p>
 * <ul>
 *   <li>{@code timeout <= 0}：按上限 {@link #MAX_MS}（60s）计；</li>
 *   <li>{@code timeout > 0}：夹到 [{@link #MIN_MS}, {@link #MAX_MS}]，即 30~60 秒。</li>
 * </ul>
 *
 * <p>本类不依赖 Android，可直接由离线 JVM 测试覆盖（tests/offline/tests/PumpBudgetTest.java）。</p>
 */
public final class PumpBudget {

    private PumpBudget() { }

    /** 单次泵预算下限：低于此值的调用方 timeout 一律抬到 30 秒（默认 /api/exec 的 15s 即走此分支）。 */
    public static final long MIN_MS = 30000;
    /** 单次泵预算上限：高于此值的调用方 timeout 一律截到 60 秒；timeout<=0 也按此值计。 */
    public static final long MAX_MS = 60000;

    /**
     * 计算单次泵预算（毫秒）。
     *
     * @param timeout 调用方传入的 timeout（毫秒，来源于 Sh.run / /api/exec 的 timeout 参数）
     * @return 落在 [{@link #MIN_MS}, {@link #MAX_MS}] 内的预算
     */
    public static long budgetMs(long timeout) {
        if (timeout <= 0) return MAX_MS;
        if (timeout < MIN_MS) return MIN_MS;
        if (timeout > MAX_MS) return MAX_MS;
        return timeout;
    }
}