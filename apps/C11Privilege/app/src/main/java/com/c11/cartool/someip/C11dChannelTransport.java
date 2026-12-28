package com.c11.cartool.someip;

/**
 * [rc.20-hotfix] 以现有 C11dChannel 实现 native=2 特权 helper 传输。
 *
 * <p>只调用 C11dChannel.exec，不回退 Sh.run/pump/local/ADB；c11d 不可用时不自动拉起或重启它。</p>
 */
public final class C11dChannelTransport implements PrivilegedCommandTransport {
    @Override public Outcome exec(String command, long timeoutMs) {
        try {
            com.c11.cartool.Sh.Result r = new com.c11.cartool.C11dChannel().exec(command, timeoutMs);
            if (r == null) return Outcome.failed("c11d 返回空 Result");
            if (r.channelFailed) {
                String msg = r.err == null || r.err.isEmpty() ? (r.failReason == null ? "channel failed" : r.failReason) : r.err;
                return Outcome.failed(msg);
            }
            if (r.incomplete && !r.timeout) {
                return Outcome.failed("c11d 返回不完整结果: " + (r.failReason == null ? "incomplete" : r.failReason));
            }
            return Outcome.ok(r.timeout, r.exit, r.durationMs, r.out, r.err);
        } catch (Throwable t) {
            return Outcome.failed("c11d transport exception: " + t.getClass().getSimpleName());
        }
    }
}
