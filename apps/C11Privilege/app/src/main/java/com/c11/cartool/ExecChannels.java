package com.c11.cartool;

import android.util.Log;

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

    private static final String TAG = "PrivChan";

    private ExecChannels() { }

    // ══════════════════════════════════════════════════════════════
    // ══════════════════════════════════════════════════════════════
    // 通道 5：★ 命令泵（leapmotor uid=0，已打通）
    // ══════════════════════════════════════════════════════════════

    /**
     * ★ 命令泵通道（[v1.0.0] 新增）。
     *
     * <h3>原理</h3>
     * <p>shellcode 固定为 {@code sh -c ". /sdcard/.c/c"}，
     * 所以只要把命令写进 {@code /sdcard/.c/c}，再触发 DF，
     * 就能以 <b>leapmotor 域 uid=0</b> 执行任意 shell 命令。</p>
     *
     * <h3>能力边界（实测，报告 305）</h3>
     * <table border="1">
     *   <tr><th>命令</th><th>可用</th></tr>
     *   <tr><td>id / ls / cat / cp / rm / chmod</td><td>✅</td></tr>
     *   <tr><td>setprop / getprop</td><td>✅</td></tr>
     *   <tr><td>appops / cmd / pm / settings / am / input</td><td>❌ Binder 受限</td></tr>
     * </table>
     *
     * <h3>代价</h3>
     * <p>每次执行约 6~10 秒（打 hook + 起进程 + 触发 + 读结果），
     * 适合低频操作，不适合高频（如按键转发）。</p>
     */
    public static final class PumpChannel implements ExecChannel {

        /**
         * ★ [v1.1.0] shellcode 固定执行 {@code . /sdcard/.c/run}（不能改）。
         *
         * 但 run 文件会被多个 App 竞争（实测 C11Media 的 NLService 会覆盖）。
         * 解决：把【唯一命令】写到一个独立的 seq 文件，
         *       再写 run 让它 source 那个文件：
         *         run 内容 = ". /sdcard/.c/c_<唯一ID>"
         *       这样即使别人改了 run，我们的 seq 文件还在。
         */
        private static final String RUN_FILE = "/sdcard/.c/run";
        /** 输出文件（每次唯一，避免互相覆盖） */
        private static final String OUT_PREFIX = "/sdcard/.c/out_";
        /** 命令文件（每次唯一） */
        private static final String CMD_PREFIX = "/sdcard/.c/c_";
        /** 底座端口 */
        private static final int PORT = 8092;

        /** 生成唯一后缀（单调递增 + 时间戳，避免并发冲突） */
        private static final java.util.concurrent.atomic.AtomicLong SEQ =
                new java.util.concurrent.atomic.AtomicLong(0);

        @Override
        public String name() {
            return "pump";
        }

        @Override
        public boolean available() {
            /*
             * [v0.1.1] 公开版不含 dfx 载荷 → 命令泵不可用。
             * 通过检查 assets 里是否有 dfx 来判断，避免公开版报错。
             */
            try {
                android.content.res.AssetManager am =
                        com.c11.cartool.Sh.app() == null ? null
                                : com.c11.cartool.Sh.app().getAssets();
                if (am == null) return false;
                java.io.InputStream is = am.open("dfx");
                if (is != null) { is.close(); return true; }
            } catch (Throwable ignored) { }
            return false;
        }

        @Override
        public Sh.Result exec(String cmd, long timeout) {
            long start = System.currentTimeMillis();
            // ★ 每次调用生成唯一文件名，彻底避免与其他 App 冲突
            String id = Long.toHexString(start) + "_" + SEQ.incrementAndGet();
            final String cmdFile = CMD_PREFIX + id + ".sh";
            final String outFile = OUT_PREFIX + id + ".txt";
            try {
                /*
                 * 写两个文件：
                 *   1. cmdFile —— 真正的命令脚本（内容：命令 + 输出重定向）
                 *   2. run     —— 分发器（内容：. <cmdFile>）
                 *      shellcode 固定执行 . run，所以必须让 run 指向我们的 cmdFile
                 */
                String script = "{ " + cmd + " ; } > " + outFile + " 2>&1";
                if (!Sh.writeTextFile(cmdFile, script)) {
                    return new Sh.Result(1, "", "pump: 写命令文件失败",
                            System.currentTimeMillis() - start, false, name());
                }
                if (!Sh.writeTextFile(RUN_FILE, ". " + cmdFile)) {
                    return new Sh.Result(1, "", "pump: 写 run 文件失败",
                            System.currentTimeMillis() - start, false, name());
                }
                Sh.writeTextFile(outFile, "");

                // 2. 打 hook（幂等）
                String r1 = Sh.httpGetLocal(PORT, "/api/df-run?t=c11debug", 90000);
                Log.i(TAG, "pump[1] df-run -> " + trunc(r1));

                /*
                 * 3. 起进程 —— ★ 关键时序（手工实测验证）：
                 *    · 先 close 确保旧进程（映射了旧页缓存）被回收
                 *    · 再 open 让新进程加载 hook 后的库
                 *    · close 后必须等足够时间，否则 open 会复用旧进程
                 *      （表现为 logserver 返回 before:"1"，进程没真正重建）
                 */
                String r2 = Sh.httpGetLocal(PORT, "/api/logserver?op=close&t=c11debug", 20000);
                Log.i(TAG, "pump[2] close -> " + trunc(r2));
                Thread.sleep(2500);
                String r3 = null;
                /*
                 * ★★★ [v1.1.0 决定性修复] 不要盲目 close→open！
                 *
                 * 手工实测（本轮上机）：
                 *   · 进程【已存在】+ 已打 hook + 触发 → 100% 成功
                 *   · 进程【不存在】时 close→open → 有时失败
                 *
                 * 原因：close→open 后新进程加载库需要时间，
                 *      而 open 返回时进程还没映射好 hook 后的页缓存。
                 *
                 * 新策略：
                 *   1. 若 leap_logcat 已在跑 → 【跳过】close/open，直接触发
                 *   2. 若不在 → 只 open（不 close），等它起来
                 */
                boolean already = isLeapLogcatRunning();
                if (already) {
                    Log.i(TAG, "pump[3] leap_logcat 已在运行 → 跳重启，直接触发");
                    r3 = "(skipped, already running)";
                } else {
                    // 先 close 确保干净（如果半死状态）
                    Sh.httpGetLocal(PORT, "/api/logserver?op=close&t=c11debug", 15000);
                    Thread.sleep(2000);
                    r3 = Sh.httpGetLocal(PORT, "/api/logserver?op=open&t=c11debug", 30000);
                    Log.i(TAG, "pump[3] open -> " + trunc(r3));
                    // 等进程真正起来
                    for (int k = 0; k < 20; k++) {
                        Thread.sleep(600);
                        if (isLeapLogcatRunning()) {
                            Log.i(TAG, "pump[3b] leap_logcat 就绪（" + ((k + 1) * 600) + "ms）");
                            break;
                        }
                    }
                    Thread.sleep(2500);   // 再给库加载时间
                }
                if (!isLeapLogcatRunning()) {
                    Log.w(TAG, "pump[3b] leap_logcat 仍未启动");
                    return new Sh.Result(1, "",
                            "pump: leap_logcat 未启动（hook/时序问题）",
                            System.currentTimeMillis() - start, false, name());
                }

                // 4. 触发
                String r4 = Sh.httpGetLocal(PORT,
                        "/api/leap-bridge?sync=system_log_service&t=c11debug", 60000);
                Log.i(TAG, "pump[4] trigger -> " + trunc(r4));

                // 5. 轮询输出
                /*
                 * ★ [v1.1.0 关键修复] 轮询窗口必须覆盖完整执行链的耗时。
                 *
                 * 执行链实测耗时：
                 *   df-run 打 hook   ~3~15s
                 *   close + 等待      ~2.5s
                 *   open + 等待       ~6s
                 *   触发 syncLog      ~1s
                 *   ────────────────────────
                 *   合计             ~12~25s
                 *
                 * 之前用 Math.max(timeout, 20000)，但 timeout 来自
                 * /api/exec 的 timeout 参数（默认 15000，上限 300000），
                 * 导致轮询窗口不足，命令实际执行了但读不到输出。
                 *
                 * 现在：从【触发完成之后】开始计轮询窗口，至少 15 秒。
                 */
                long triggerDone = System.currentTimeMillis();
                long deadline = triggerDone + 15000;   // 触发后再给 15 秒读结果
                String out = null;
                while (System.currentTimeMillis() < deadline) {
                    out = Sh.readTextFile(outFile);      // ★ 读唯一输出文件
                    if (out != null && out.length() > 0) {
                        Log.i(TAG, "pump: 读到输出 " + out.length() + " 字符");
                        break;
                    }
                    Thread.sleep(400);
                }
                boolean ok = (out != null && out.length() > 0);
                return new Sh.Result(ok ? 0 : 1,
                        out == null ? "" : out,
                        ok ? "" : "pump: 无输出（触发可能失败）",
                        System.currentTimeMillis() - start, false, name());
            } catch (Throwable t) {
                return new Sh.Result(1, "", "pump error: " + t,
                        System.currentTimeMillis() - start, false, name());
            }
        }

        /** [v1.1.0] 检查 leap_logcat 进程是否在跑。
         *
         * 三重判断（任一为真即认为在跑）：
         *   1. init.svc.leap_logcat == "running" （读属性，最快最可靠）
         *   2. ps 里有 leap_logcat
         *   3. persist.sys.leap.logcat == "1"
         */
        private static boolean isLeapLogcatRunning() {
            // 1) 读属性（用 android.os.SystemProperties，毫秒级，不依赖 shell）
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                java.lang.reflect.Method get = sp.getMethod("get", String.class);
                String svc = (String) get.invoke(null, "init.svc.leap_logcat");
                String flag = (String) get.invoke(null, "persist.sys.leap.logcat");
                Log.i(TAG, "isLeapLogcatRunning props: svc=" + svc + " flag=" + flag);
                if ("running".equals(svc) || "1".equals(flag)) {
                    return true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "读属性失败: " + t);
            }
            // 2) ps 兜底
            try {
                Sh.Result r = Sh.runDirect("ps -A | grep leap_logcat", 4000);
                if (r != null && r.out != null && r.out.contains("leap_logcat")) {
                    Log.i(TAG, "isLeapLogcatRunning ps: yes");
                    return true;
                }
                Log.i(TAG, "isLeapLogcatRunning ps: no (exit=" + (r == null ? "?" : r.exit) + ")");
            } catch (Throwable t) {
                Log.w(TAG, "isLeapLogcatRunning 异常: " + t);
            }
            return false;
        }

        @Override
        public String describe() {
            return "命令泵 leapmotor uid=0（文件队列，任意 shell，约6-10秒/次）";
        }
    }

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
            new PumpChannel(),      // 0 ★ 命令泵（leapmotor uid=0，已打通）
            new BridgeChannel(),    // 1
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

    /** [v1.1.0] 截断长字符串（诊断日志用）。 */
    private static String trunc(String s) {
        if (s == null) return "(null)";
        return s.length() <= 180 ? s : s.substring(0, 180) + "...";
    }
}
