package com.c11.cartool;

/**
 * 通道实现集合（[v0.6.0] P0-1）
 *
 * <p>四个通道按优先级排列，{@link Sh#run} 会依次尝试。</p>
 *
 * <h2>★ 设计要点</h2>
 * <ul>
 *   <li>BRIDGE 和 LEAP_BINDER 当前未打通 → {@code available()} 返回 false</li>
 *   <li>ADB 可用但<b>不再是唯一路径</b></li>
 *   <li>LOCAL 永远可用（兜底，但能力弱）</li>
 * </ul>
 */
public final class ExecChannels {

    private ExecChannels() { }

    // ══════════════════════════════════════════════════════════════
    // 通道 3：BridgeServer（leapmotor 域 uid=0）—— 最强，但待打通
    // ══════════════════════════════════════════════════════════════

    /**
     * 通过 leapmotor_service 的 EXEC 事务执行命令。
     *
     * <p>前提：页缓存写 → shellcode → BridgeServer 注册成功。</p>
     *
     * <p>★ 当前状态：未打通（BACKLOG P0-3）。打通后本通道可用。</p>
     */
    public static final class BridgeChannel implements ExecChannel {

        /** BridgeServer 的服务名 */
        private static final String SERVICE = "leapmotor_service";
        /** 事务码 1 = EXEC */
        private static final int TX_EXEC = 1;
        private static final String RELATIVE_DESCRIPTOR = "df.c11.IBridge";

        @Override public String name() { return "bridge"; }

        @Override public boolean available() {
            // 检测 leapmotor_service 是否存在
            try {
                return LeapmotorBridge.serviceExists(SERVICE);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override public Sh.Result exec(String cmd, long timeout) {
            long start = System.currentTimeMillis();
            try {
                // BridgeServer 的 EXEC(cmd) → 返回 (exit, out)
                LeapmotorBridge.BytesResult r =
                        LeapmotorBridge.callExec(SERVICE, RELATIVE_DESCRIPTOR, TX_EXEC, cmd);
                long dur = System.currentTimeMillis() - start;
                if (r == null) {
                    return new Sh.Result(-1, "", "bridge 返回 null", dur, false, name());
                }
                return new Sh.Result(r.exit, r.out, r.err, dur, false, name());
            } catch (Throwable t) {
                long dur = System.currentTimeMillis() - start;
                return new Sh.Result(-1, "", "bridge 异常: " + t, dur, false, name());
            }
        }

        @Override public String describe() {
            return "leapmotor 域 uid=0（通道3，待打通）";
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 通道 4：ADB shell（uid=2000）—— 可选，非主力
    // ══════════════════════════════════════════════════════════════

    /**
     * 通过自实现 ADB 客户端执行命令。
     *
     * <p>★ 重要：本通道<b>不是底座主力</b>。它需要用户点授权，
     * 若底座依赖它，就形成"底座向 ADB 讨权限"的循环依赖。</p>
     *
     * <p>用途：调试、PC 工具、通道3未打通时的临时方案。</p>
     */
    public static final class AdbChannel implements ExecChannel {

        @Override public String name() { return "adb"; }

        @Override public boolean available() {
            try {
                AdbClient c = Sh.getAdbClient();
                return c != null && c.isConnected();
            } catch (Throwable t) {
                return false;
            }
        }

        @Override public Sh.Result exec(String cmd, long timeout) {
            try {
                AdbClient c = Sh.getAdbClient();
                if (c == null || !c.isConnected()) {
                    return new Sh.Result(-1, "", "adb 未连接", 0, false, name());
                }
                Sh.Result r = c.shell(cmd, timeout);
                // 保留原 channel 标识（统一为 "adb"）
                return new Sh.Result(r.exit, r.out, r.err, r.durationMs, r.timeout, name());
            } catch (Throwable t) {
                return new Sh.Result(-1, "", "adb 异常: " + t, 0, false, name());
            }
        }

        @Override public String describe() {
            return "ADB shell uid=2000（通道4，需授权，非主力）";
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 通道 5：本地 shell（兜底，能力极弱）
    // ══════════════════════════════════════════════════════════════

    /**
     * 以应用自身身份（u0_aXXX）执行命令。
     *
     * <p>能力极弱：只能读应用自己有权访问的东西。
     * 用于 ADB 和 Bridge 都不可用时，给出"可执行但可能失败"的兜底。</p>
     */
    public static final class LocalChannel implements ExecChannel {

        @Override public String name() { return "local"; }

        @Override public boolean available() { return true; }   // 永远可用

        @Override public Sh.Result exec(String cmd, long timeout) {
            long start = System.currentTimeMillis();
            Process p = null;
            try {
                p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
                final Process fp = p;
                // 超时守护
                final boolean[] timedOut = {false};
                Thread killer = new Thread(() -> {
                    try {
                        Thread.sleep(timeout);
                        timedOut[0] = true;
                        fp.destroy();
                    } catch (InterruptedException ignored) { }
                }, "local-timeout");
                killer.setDaemon(true);
                killer.start();

                String out = readAll(p.getInputStream());
                String err = readAll(p.getErrorStream());
                int exit = p.waitFor();
                killer.interrupt();
                long dur = System.currentTimeMillis() - start;
                return new Sh.Result(exit, out, err, dur, timedOut[0], name());
            } catch (Throwable t) {
                long dur = System.currentTimeMillis() - start;
                return new Sh.Result(-1, "", "local 异常: " + t, dur, false, name());
            } finally {
                try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
            }
        }

        @Override public String describe() {
            return "应用本地 shell u0_aXXX（兜底，能力弱）";
        }

        private static String readAll(java.io.InputStream is) {
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), "UTF-8");
            } catch (Throwable t) {
                return "";
            }
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 通道注册表（按优先级排列）
    // ══════════════════════════════════════════════════════════════

    private static final ExecChannel[] ORDER = {
            new BridgeChannel(),    // 1 最高
            new AdbChannel(),       // 2
            new LocalChannel()      // 3 兜底
    };

    /** 获取按优先级排列的通道列表 */
    public static ExecChannel[] ordered() {
        return ORDER;
    }

    /** 查询各通道状态（供 /api/info） */
    public static String statusJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ORDER.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("{\"name\":\"").append(ORDER[i].name())
              .append("\",\"available\":").append(ORDER[i].available())
              .append(",\"desc\":\"").append(esc(ORDER[i].describe())).append("\"}");
        }
        return sb.append("]").toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\"", "\\\"");
    }
}
