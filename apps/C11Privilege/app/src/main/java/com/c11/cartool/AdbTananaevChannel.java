package com.c11.cartool;

import android.content.Context;

/**
 * tananaev ADB 测试通道（[v0.8.0]）
 *
 * <p>并行于旧的 {@code AdbClient}，用于上机对比验证。</p>
 *
 * <p>★ 策略：先并行存在，不动现有代码。
 * 上机验证 tananaev 版能稳定连上后，再替换旧实现。</p>
 */
public final class AdbTananaevChannel implements ExecChannel {

    private static final String TAG = "AdbTNCh";

    private static AdbClientTananaev sClient;
    private static final Object lock = new Object();
    /** [2026-12-21 N-02] 最近一次 connect 的失败原因与认证请求标记（失败后仍可查询，供诊断）。 */
    private static volatile String sLastFailure = null;
    private static volatile boolean sLastAuthRequested = false;
    private static volatile String sFingerprint = "";

    @Override public String name() { return "adb-tn"; }

    @Override public boolean available() {
        synchronized (lock) {
            return sClient != null && sClient.isConnected();
        }
    }

    @Override public Sh.Result exec(String cmd, long timeout) {
        // [2026-12-21 N-12] 只在锁内取引用；shell 执行移出锁，避免阻塞 status/connect。
        AdbClientTananaev c;
        synchronized (lock) { c = sClient; }
        if (c == null || !c.isConnected()) {
            return new Sh.Result(-1, "", "adb-tn 未连接", 0, false, name());
        }
        return c.shell(cmd, timeout);
    }

    @Override public String describe() {
        return "tananaev/adblib（实验通道，与旧 ADB 并行验证）";
    }

    // ══════════════════════════════════════════════════════════
    // 静态管理（供 API 端点调用）
    // ══════════════════════════════════════════════════════════

    /** 连接（走 tananaev 实现） */
    public static String connect(Context ctx, String host, int port, int timeoutMs) {
        AdbClientTananaev c = new AdbClientTananaev(host, port);
        if (!c.initKeys(ctx)) {
            sLastFailure = "init_keys_failed";
            return "initKeys 失败";
        }
        String fp = c.getKeyFingerprint();
        synchronized (lock) {
            if (sClient != null) {
                sClient.close();
                sClient = null;
            }
            sFingerprint = fp;
        }
        // [2026-12-21 N-12] 连接/授权链在锁外执行，status 在等待用户授权期间仍可查询。
        try {
            boolean ok = c.connect(timeoutMs);
            if (ok) {
                synchronized (lock) { sClient = c; sLastFailure = null; sLastAuthRequested = false; }
                return "OK fingerprint=" + fp;
            }
            c.close();
            sLastFailure = c.getLastFailure();
            sLastAuthRequested = c.isLastAuthRequested();
            if (c.isLastAuthRequested()) {
                return "连接失败（adbd 已要求认证，等待用户在车机点『允许/一律允许』；"
                        + "未获授权前请勿反复重试）fingerprint=" + fp + " reason=" + sLastFailure;
            }
            return "连接失败（未收到认证请求，adbd 未就绪或被拒）fingerprint=" + fp + " reason=" + sLastFailure;
        } catch (Throwable t) {
            c.close();
            sLastFailure = "exception: " + t;
            return "异常: " + t;
        }
    }

    /** 执行命令（测试用） */
    public static String execOnce(Context ctx, String cmd, long timeoutMs) {
        synchronized (lock) {
            if (sClient == null || !sClient.isConnected()) {
                return "未连接";
            }
            Sh.Result r = sClient.shell(cmd, timeoutMs);
            return "exit=" + r.exit + " out=" + (r.out == null ? "" : r.out.trim())
                    + " err=" + (r.err == null ? "" : r.err.trim());
        }
    }

    /** 断开 */
    public static String disconnect() {
        synchronized (lock) {
            try {
                if (sClient != null) {
                    sClient.close();
                    sClient = null;
                }
                return "已断开";
            } catch (Throwable t) {
                return "异常: " + t;
            }
        }
    }

    /** 状态 */
    public static String status() {
        synchronized (lock) {
            boolean conn = sClient != null && sClient.isConnected();
            String fp = sClient != null ? sClient.getKeyFingerprint() : sFingerprint;
            String failure = sLastFailure;
            StringBuilder sb = new StringBuilder("{\"connected\":").append(conn)
                    .append(",\"fingerprint\":\"").append(fp).append("\"")
                    .append(",\"lastAuthRequested\":").append(sLastAuthRequested)
                    .append(",\"lastFailure\":")
                    .append(failure == null ? "null" : "\"" + failure.replace("\"", "'") + "\"");
            return sb.append("}").toString();
        }
    }
}
