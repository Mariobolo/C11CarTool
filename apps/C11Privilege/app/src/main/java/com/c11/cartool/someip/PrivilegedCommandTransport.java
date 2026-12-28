package com.c11.cartool.someip;

/**
 * [rc.20-hotfix] native=2 特权 helper 执行的传输抽象。
 *
 * <p>只接收 {@link C11dHelperStarter} 基于已校验 argv 构造出的固定命令；不提供任意命令接口。
 * 生产实现走底座既有的 c11d 通道（不回退 pump/ADB）；JVM 自测注入假实现。</p>
 */
public interface PrivilegedCommandTransport {
    /** 一次已提交命令的结果；channelFailed 表示通道层不确定/失败，不是 helper 的退出码。 */
    final class Outcome {
        public final boolean channelOk;
        public final boolean timedOut;
        public final int exit;
        public final long durationMs;
        public final String out;
        public final String err;
        public final String error;

        public Outcome(boolean channelOk, boolean timedOut, int exit, long durationMs,
                       String out, String err, String error) {
            this.channelOk = channelOk;
            this.timedOut = timedOut;
            this.exit = exit;
            this.durationMs = durationMs;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.error = error == null ? "" : error;
        }

        public static Outcome ok(boolean timedOut, int exit, long durationMs, String out, String err) {
            return new Outcome(true, timedOut, exit, durationMs, out, err, "");
        }

        public static Outcome failed(String error) {
            return new Outcome(false, false, -1, 0L, "", "", error);
        }
    }

    Outcome exec(String command, long timeoutMs);
}
