package com.c11.cartool;

/**
 * 通道失败后的自动降级策略（[2026-12-21 N-14 补丁]）。
 *
 * <p>背景：第四批引入 {@code Sh.Result.shouldFallback()} 后，任何 {@code channelFailed=true}
 * 的结果都会让 {@code Sh.run} 继续尝试下一通道。pump 是主力提权通道（leapmotor 域 uid=0）：
 * 它「忙 / 预算耗尽 / 内部异常」时若降级，可能落到 bridge、adb，最终落到应用自身 uid 的 local 通道：
 * 超时或异常时命令可能已在后台执行，落到 local 重跑会造成<b>重复执行</b>或<b>权限降级</b>；
 * 「忙」原语义是“立即报忙、不排队”，也不该悄悄换通道执行。</p>
 *
 * <p>因此：仅<b>非 pump</b> 通道的通道层失败才允许自动降级；pump 的失败结果一律直接返回给调用方，
 * 由调用方按 {@code failReason}（{@code channel_busy}/{@code timeout}/{@code exec_error}）决定是否重试。</p>
 *
 * <p>本类不依赖 Android，可直接由离线 JVM 测试覆盖（tests/offline/tests/ChannelFallbackTest.java）。</p>
 */
public final class ChannelFallback {

    private ChannelFallback() { }

    /** 主力提权通道名（对应 ExecChannels.PumpChannel#name()）。 */
    public static final String PUMP = "pump";

    /**
     * 该通道结果是否允许 {@code Sh.run} 自动降级到下一通道重试。
     *
     * @param channel       产生该结果的通道名（可空）
     * @param channelFailed 通道层失败标记（命令可能未执行，也可能已在后台执行）
     * @return 仅当通道层失败且通道不是 pump 时为 true
     */
    public static boolean shouldFallback(String channel, boolean channelFailed) {
        if (!channelFailed) return false;
        return !PUMP.equals(channel);
    }
}