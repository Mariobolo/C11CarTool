import com.c11.cartool.ChannelFallback;

public class ChannelFallbackTest {
    static int fails = 0;
    static int checks = 0;

    static void check(boolean actual, boolean expected, String msg) {
        checks++;
        boolean ok = actual == expected;
        System.out.println((ok ? "PASS " : "FAIL ") + msg + " => " + actual + (ok ? "" : " (expected " + expected + ")"));
        if (!ok) fails++;
    }

    public static void main(String[] args) {
        // pump 永不自动降级：忙 / 预算耗尽 / 内部异常都直接返回给调用方。
        check(ChannelFallback.shouldFallback("pump", true), false, "pump channelFailed (busy/timeout/exec_error) must NOT auto-fallback");
        check(ChannelFallback.shouldFallback("pump", false), false, "pump success/no-failure does not fallback");
        check(ChannelFallback.PUMP.equals("pump"), true, "pump channel name matches ExecChannels.PumpChannel#name()");

        // 非 pump 通道的原有降级语义保持不变。
        check(ChannelFallback.shouldFallback("bridge", true), true, "bridge channelFailed still falls back");
        check(ChannelFallback.shouldFallback("adb", true), true, "adb channelFailed still falls back");
        check(ChannelFallback.shouldFallback("local", true), true, "local channelFailed policy unchanged");
        check(ChannelFallback.shouldFallback("bridge", false), false, "non-pump without channelFailed does not fallback");
        check(ChannelFallback.shouldFallback(null, true), true, "null channel with channelFailed keeps legacy fallback (non-pump)");
        check(ChannelFallback.shouldFallback("PUMP", true), true, "channel name comparison is exact (exec uses lowercase pump)");

        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        if (fails != 0) System.exit(1);
        System.out.println("ALL CHANNEL FALLBACK TESTS PASSED");
    }
}