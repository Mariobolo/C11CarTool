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

    @Override public String name() { return "adb-tn"; }

    @Override public boolean available() {
        synchronized (lock) {
            return sClient != null && sClient.isConnected();
        }
    }

    @Override public Sh.Result exec(String cmd, long timeout) {
        synchronized (lock) {
            if (sClient == null || !sClient.isConnected()) {
                return new Sh.Result(-1, "", "adb-tn 未连接", 0, false, name());
            }
            return sClient.shell(cmd, timeout);
        }
    }

    @Override public String describe() {
        return "tananaev/adblib（实验通道，与旧 ADB 并行验证）";
    }

    // ══════════════════════════════════════════════════════════
    // 静态管理（供 API 端点调用）
    // ══════════════════════════════════════════════════════════

    /** 连接（走 tananaev 实现） */
    public static String connect(Context ctx, String host, int port, int timeoutMs) {
        synchronized (lock) {
            try {
                if (sClient != null) {
                    sClient.close();
                    sClient = null;
                }
                AdbClientTananaev c = new AdbClientTananaev(host, port);
                if (!c.initKeys(ctx)) {
                    return "initKeys 失败";
                }
                String fp = c.getKeyFingerprint();
                boolean ok = c.connect(timeoutMs);
                if (ok) {
                    sClient = c;
                    return "OK fingerprint=" + fp;
                }
                c.close();
                return "连接失败（可能等待授权或签名被拒）fingerprint=" + fp;
            } catch (Throwable t) {
                return "异常: " + t;
            }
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
            if (sClient == null) return "{\"connected\":false}";
            return "{\"connected\":" + sClient.isConnected()
                    + ",\"fingerprint\":\"" + sClient.getKeyFingerprint() + "\"}";
        }
    }
}
