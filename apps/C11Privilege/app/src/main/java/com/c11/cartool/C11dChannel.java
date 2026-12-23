package com.c11.cartool;

import java.io.File;

/**
 * c11d 常驻特权执行通道（2026-12-22 P2 预接入）。
 *
 * <p>优先于一次性 pump：探测 /sdcard/.c/c11d.token + ping 127.0.0.1:45110；
 * 可用时 {@link C11dClient#exec} 直接走常驻服务（毫秒级、worker 并行）；
 * 不可用/通道异常时 {@link Sh#run} 回退到后续通道（pump 等）。</p>
 *
 * <p>c11d 尚未部署/拉起时 available()=false，行为与之前完全一致。</p>
 */
public final class C11dChannel implements ExecChannel {
    public static final String NAME = "c11d";
    public static final String TOKEN_FILE = "/sdcard/.c/c11d.token";
    public static final int PORT = 45110;
    private static final long AVAIL_TTL_MS = 1500L;
    private static volatile boolean cachedAvail = false;
    private static volatile long checkedAt = 0L;
    /** [rc.10] 最近一次 ping 成功时间（毫秒）；用于判断 c11d“刚就绪后失联”与阻止误回退 pump。 */
    private static volatile long lastOkAt = 0L;
    private static volatile long lastLostAt = 0L;
    private static final Object PROBE_LOCK = new Object();

    @Override public String name() { return NAME; }

    @Override public boolean available() {
        // [rc.10 实车修复] 串行化探活 + 不缓存失败结果：c11d 刚启动/并发探活时偶发一次 false
        // 曾导致 /api/info 长期显示 false、/api/exec 误判后触发 bootstrap+pump，反过来把 c11d 杀掉。
        synchronized (PROBE_LOCK) {
            long now = System.currentTimeMillis();
            if (cachedAvail && now - checkedAt < AVAIL_TTL_MS) return true;
            boolean ok = false;
            try {
                String tok = readToken();
                if (tok != null && !tok.isEmpty()) {
                    C11dClient c = new C11dClient("127.0.0.1", PORT, tok, 800);
                    C11dClient.Result r = c.ping();
                    ok = r != null && r.ok && r.pong;
                }
            } catch (Throwable ignored) { }
            if (ok) {
                lastOkAt = System.currentTimeMillis();
                cachedAvail = true;
                checkedAt = lastOkAt;
            } else {
                if (cachedAvail) lastLostAt = System.currentTimeMillis();
                cachedAvail = false;
                checkedAt = 0L; // 不缓存失败：下次调用立即重新 ping
            }
            return ok;
        }
    }

    /** 供部署/健康检查复位缓存（例如刚拉起 c11d 后立即探活）。 */
    public static void invalidateAvailabilityCache() {
        checkedAt = 0L;
        cachedAvail = false;
    }

    /** 静态探活入口（供 logserver/BootAdb 互斥保护使用）。 */
    public static boolean isAvailable() {
        return shared().available();
    }

    private static final C11dChannel SHARED = new C11dChannel();
    private static C11dChannel shared() { return SHARED; }

    /** 最近一次 ping 成功时间；0=从未成功。 */
    public static long lastOkAt() { return lastOkAt; }
    public static long lastLostAt() { return lastLostAt; }
    /** c11d 最近 windowMs 内 ping 成功过（即使此刻瞬时失联）。 */
    public static boolean wasRecentlyAvailable(long windowMs) {
        long t = lastOkAt;
        return t > 0L && System.currentTimeMillis() - t <= Math.max(0L, windowMs);
    }

    private static String readToken() {
        try {
            String t = Sh.readTextFile(TOKEN_FILE);
            return t == null ? "" : t.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    @Override public Sh.Result exec(String cmd, long timeoutMs) {
        long t0 = System.currentTimeMillis();
        String tok = readToken();
        if (tok == null || tok.isEmpty()) {
            return channelFail(1, "c11d token 文件缺失", t0, Sh.Result.FAIL_CHANNEL_UNAVAILABLE);
        }
        int tmo = (int) Math.max(100L, Math.min(timeoutMs > 0 ? timeoutMs : 5000L, 30000L));
        try {
            C11dClient c = new C11dClient("127.0.0.1", PORT, tok, 800);
            C11dClient.Result r = c.exec(cmd == null ? "" : cmd, tmo, 65536);
            if (r == null) return channelFail(1, "c11d null response", t0, Sh.Result.FAIL_EXEC_ERROR);
            long dur = r.durationMs >= 0 ? r.durationMs : (System.currentTimeMillis() - t0);
            if (r.error != null && r.error.startsWith("io:")) {
                return channelFail(1, "c11d " + r.error, t0, Sh.Result.FAIL_EXEC_ERROR);
            }
            if ("unauthorized".equals(r.error) || "queue_full".equals(r.error)
                    || "unknown op".equals(r.error) || "invalid json".equals(r.error)
                    || "empty response".equals(r.error)) {
                return channelFail(1, "c11d " + r.error, t0, Sh.Result.FAIL_EXEC_ERROR);
            }
            // 命令本身结果（exit/out/err/timeout）原样映射；命令失败不触发通道降级。
            return new Sh.Result(r.exit, r.out == null ? "" : r.out, r.err == null ? "" : r.err,
                    dur, r.timeout, NAME, false, false,
                    r.timeout ? Sh.Result.FAIL_TIMEOUT : null);
        } catch (Throwable t) {
            return channelFail(1, "c11d error: " + t, t0, Sh.Result.FAIL_EXEC_ERROR);
        }
    }

    private static Sh.Result channelFail(int exit, String err, long start, String reason) {
        // 通道失败后立刻失效探活缓存，允许 Sh.run 回退 pump（并避免 logserver 互斥保护误拦 pump 恢复）。
        invalidateAvailabilityCache();
        return new Sh.Result(exit, "", err, System.currentTimeMillis() - start, false, NAME,
                true, true, reason);
    }

    @Override public String describe() {
        return "c11d 常驻特权执行服务 (127.0.0.1:45110; 队列+worker并行; 优先; 未拉起时回退pump)";
    }
}
