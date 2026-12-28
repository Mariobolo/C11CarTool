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
     * <p>每次调用写入唯一的命令脚本 {@code /sdcard/.c/c_<id>.sh} 与输出文件
     * {@code /sdcard/.c/out_<id>.txt}，并把 {@code /sdcard/.c/run} 指向本次脚本；
     * 经 {@code /api/df-run} 落 hook，{@code /api/logserver} close→open，
     * 再 {@code /api/leap-bridge?sync=system_log_service} 触发，轮询读取输出文件。</p>
     *
     * <h3>代价与并发</h3>
     * <p>每次执行约 15~25 秒，适合低频操作，不适合高频（如按键转发）。
     * 进程内用 {@link #EXEC_LOCK} 串行化，避免并发覆盖全局 {@code run} 文件与输出错读；
     * 已有 pump 在跑时立即返回 {@code "pump: 忙（另一条 pump 正在执行）"}，不排队等待。
     * 该锁不能约束其它 App 对 {@code run} 的写入，也不改变 leap_link 与 pump 的底层关系。</p>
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

        /**
         * 进程内互斥：{@code /sdcard/.c/run} 与 {@code out_*} 的写入、触发、轮询必须成串。
         * 可重入、非阻塞：同线程内自调用（如 pump 内经 HTTP 自调用）可重入；
         * 其它线程正在执行时立即报忙，不排队叠加 15~25 秒耗时。
         */
        private static final java.util.concurrent.locks.ReentrantLock EXEC_LOCK =
                new java.util.concurrent.locks.ReentrantLock();

        /**
         * [2026-12-19] 供开机快速 ADB（{@link BootAdbRuntime}）与通用 pump 共用同一把
         * 「DF 注入 + /sdcard/.c/run 指针」互斥锁：/sdcard/.c/run 是全局单文件，两套 DF 流程
         * 同时写会互相覆盖，因此必须二选一。开机快速 ADB 用 tryLock 优先占用；占用期间其它
         * pump 调用仍按既有语义立即返回忙，不排队、不加长延时；不是冷却计时器。
         */
        static java.util.concurrent.locks.ReentrantLock sharedLock() { return EXEC_LOCK; }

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
            boolean locked = EXEC_LOCK.tryLock();
            if (!locked) {
                Log.w(TAG, "pump: 忙，另一条 pump 正在执行");
                return new Sh.Result(1, "", "pump: 忙（另一条 pump 正在执行）",
                        System.currentTimeMillis() - start, false, name(),
                        false, true, Sh.Result.FAIL_CHANNEL_BUSY);
            }
            try {
                return execLocked(cmd, start, timeout);
            } catch (Throwable t) {
                return new Sh.Result(1, "", "pump error: " + t,
                        System.currentTimeMillis() - start, false, name(),
                        false, true, Sh.Result.FAIL_EXEC_ERROR);
            } finally {
                EXEC_LOCK.unlock();
            }
        }

        /*
         * [2026-12-21 N-14 + 补丁] 单次 pump 的预算：一次完整泵约 15~25s，否则锁会被级联超时拖到 ~225s。
         * 调用方 timeout 低于下限时按 PumpBudget.MIN_MS 计（否则默认 15s 会让每次 pump 必超时）；
         * 高于上限时按 PumpBudget.MAX_MS 截断，并严格按预算放弃等待。
         * 计算集中在 PumpBudget.budgetMs()（纯 JVM 可单测）：正值夹到 [30s, 60s]，<=0 取 60s。
         */
        private Sh.Result execLockedInner(String cmd, long start, long timeout, StringBuilder diag) {
            final long budget = PumpBudget.budgetMs(timeout);
            final long deadlineAll = start + budget;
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
                // [2026-12-20 N-01] 捕获命令退出码：输出后向同一结果文件附加唯一标记+$?，
                // 由 execLocked 解析并剥离，禁止再以“有输出=exit 0”掩盖失败。
                final String exitMarker = "__C11PEXIT_" + id + "__";
                /*
                 * [2026-12-21 N-01 ★追加修复] 原实现 `{ cmd ; } ...; echo MARKER$?` 在同一 shell 内执行：
                 * cmd 中的 `exit N` 会直接结束该 shell，尾 echo 永不执行 → 标记丢失、耗时翻倍、exit 压成 1。
                 * 改为：在子 shell 内执行命令，输出先落盘；命令无论 return 还是 exit 都只退出子 shell，
                 * 父 shell 随后用 $? 追加真实退出码；`sh -c "exit 9"` 的退出码也由子 shell 原样带出。
                 */
                String script = "( " + cmd + " ) > " + outFile + " 2>&1; rc=$?; echo "
                        + exitMarker + "$rc" + " >> " + outFile;
                if (!Sh.writeTextFile(cmdFile, script)) {
                    return new Sh.Result(1, "", "pump: 写命令文件失败",
                            System.currentTimeMillis() - start, false, name());
                }
                // 先清空输出文件，再发布 run 指针，避免触发后清空造成竞态。
                Sh.writeTextFile(outFile, "");
                if (!Sh.writeTextFile(RUN_FILE, ". " + cmdFile)) {
                    return new Sh.Result(1, "", "pump: 写 run 文件失败",
                            System.currentTimeMillis() - start, false, name());
                }

                // 2. 打 hook（幂等）
                String r1 = Sh.httpGetLocal(PORT, "/api/df-run?t=" + AuthToken.current(),
                        (int) Math.max(1000L, Math.min(90000L, deadlineAll - System.currentTimeMillis())));
                Log.i(TAG, "pump[1] df-run -> " + trunc(r1));
                diag.append("df-run=").append(trunc(r1)).append("; ");

                /*
                 * 3. 重建 leap_logcat：close → 1.8s → open → 9s，让新进程加载 hook 后的库；
                 *    随后 syncLog 才会落到带 hook 的进程并执行 run 文件。
                 *    （更早的“进程已在就跑”“只 open 不 close”“无条件重建”等策略已废弃，
                 *      当前实现全程在本锁内串行执行。）
                 */
                String r2close = Sh.httpGetLocal(PORT, "/api/logserver?op=close&t=" + AuthToken.current(), 15000);
                diag.append("close=").append(trunc(r2close)).append("; ");
                Thread.sleep(1800);
                if (System.currentTimeMillis() >= deadlineAll) {
                    return incompleteResult(outFile, start, null, false);
                }
                String r3open = Sh.httpGetLocal(PORT, "/api/logserver?op=open&t=" + AuthToken.current(),
                        (int) Math.max(1000L, Math.min(30000L, deadlineAll - System.currentTimeMillis())));
                Log.i(TAG, "pump[3] close+open -> " + trunc(r3open));
                diag.append("open=").append(trunc(r3open)).append("; ");
                Thread.sleep(9000);   // 等进程真正启动并加载 hook 后的库

                // 4. 触发
                if (System.currentTimeMillis() >= deadlineAll) {
                    return incompleteResult(outFile, start, null, false);
                }
                String r4 = Sh.httpGetLocal(PORT,
                        "/api/leap-bridge?sync=system_log_service&t=" + AuthToken.current(),
                        (int) Math.max(1000L, Math.min(60000L, deadlineAll - System.currentTimeMillis())));
                Log.i(TAG, "pump[4] trigger -> " + trunc(r4));
                diag.append("trigger=").append(trunc(r4)).append("; outFile=").append(id).append("; ");

                // 5. 轮询输出：从触发完成起至少等 20 秒。
                long triggerDone = System.currentTimeMillis();
                // [2026-12-21 N-14 + 补丁] 触发后给 20s 读结果，但绝不超过本次预算（不再硬编码出 225s 持锁）。
                long deadline = Math.max(triggerDone, Math.min(triggerDone + 20000, deadlineAll));
                String out = null;
                boolean markerFound = false;
                int exitCode = 1;
                while (System.currentTimeMillis() < deadline) {
                    out = Sh.readTextFile(outFile);      // ★ 读唯一输出文件
                    if (out != null) {
                        int mp = out.lastIndexOf(exitMarker);
                        if (mp >= 0) {
                            int eol = out.indexOf('\n', mp + exitMarker.length());
                            String codeStr = (eol >= 0
                                    ? out.substring(mp + exitMarker.length(), eol)
                                    : out.substring(mp + exitMarker.length())).trim();
                            try {
                                exitCode = Integer.parseInt(codeStr);
                                out = out.substring(0, mp);
                                markerFound = true;
                                Log.i(TAG, "pump: 读到输出 " + out.length() + " 字符, exit=" + exitCode);
                                diag.append("marker=").append(exitCode).append("; ");
                                break;
                            } catch (Throwable bad) {
                                // 标记尚未写完（半行）继续等
                            }
                        }
                    }
                    Thread.sleep(400);
                }
                if (out == null) out = "";
                diag.append("outLen=").append(out.length()).append("; ");
                if (!markerFound) {
                    diag.append("marker=none; ");
                    boolean hasOut = out.length() > 0;
                    boolean budgetSpent = System.currentTimeMillis() >= deadlineAll - 50;
                    if (budgetSpent) {
                        return incompleteResult(outFile, start, out, true);
                    }
                    return new Sh.Result(-1, out,
                            hasOut ? "pump: 未收到退出标记（命令可能尚未完成，退出码未知）"
                                   : "pump: 无输出（触发可能失败或命令尚未执行，退出码未知）",
                            System.currentTimeMillis() - start, false, name(), true, false,
                            Sh.Result.FAIL_EXIT_CODE_UNKNOWN);
                }
                return new Sh.Result(exitCode,
                        out,
                        exitCode == 0 ? "" : "pump: command exit=" + exitCode,
                        System.currentTimeMillis() - start, false, name());
            } catch (Throwable t) {
                return new Sh.Result(1, "", "pump error: " + t,
                        System.currentTimeMillis() - start, false, name(),
                        false, true, Sh.Result.FAIL_EXEC_ERROR);
            }
        }

        /**
         * [2026-12-21 N-14] 预算耗尽：不伪装成命令失败；标记 incomplete + 原因，退出码未知。
         * 属于「通道预算不足」，不是命令本身失败 → channelFailed=true，允许调用方换通道重试。
         */
        private Sh.Result incompleteResult(String outFile, long start, String partial, boolean timedOut) {
            String out = partial;
            if (out == null) {
                try { out = Sh.readTextFile(outFile); } catch (Throwable ignored) { }
            }
            if (out == null) out = "";
            return new Sh.Result(-1, out, "pump: 超出执行预算" + (out.isEmpty() ? "" : "，命令可能仍在后台执行")
                            + "（退出码未知）",
                    System.currentTimeMillis() - start, true, name(), true, true, Sh.Result.FAIL_TIMEOUT);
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

        /** 当前是否有 pump 正在执行（诊断/测试用；不加锁读取）。 */
        public static boolean isBusy() {
            return EXEC_LOCK.isLocked();
        }

        /** [rc.8-hotfix] 最近一次 pump 内部阶段摘要：df-run / logserver close / open / trigger 返回 + out 文件/标记。 */
        private static volatile String LAST_STAGE = "";
        public static String lastStage() { return LAST_STAGE; }

        private Sh.Result execLocked(String cmd, long start, long timeout) {
            StringBuilder diag = new StringBuilder();
            try { return execLockedInner(cmd, start, timeout, diag); }
            finally { LAST_STAGE = diag.toString(); }
        }

        @Override
        public String describe() {
            return "命令泵 leapmotor uid=0（进程内串行，15-25秒/次）";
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
            // [2026-12-21 N-14] bridge 为同步 IPC，无独立取消手段；超时后如实标注 timeout/不完整，不谎报成功。
            if (timeout > 0 && System.currentTimeMillis() - start > timeout) {
                return new Sh.Result(-1, "", "bridge: timeout", 0, true, name(), true, false, Sh.Result.FAIL_TIMEOUT);
            }
            try {
                // BridgeServer 的 EXEC(cmd) → 返回 (exit, out)
                LeapmotorBridge.BytesResult r =
                        LeapmotorBridge.callExec(SERVICE, RELATIVE_DESCRIPTOR, TX_EXEC, cmd);
                long dur = System.currentTimeMillis() - start;
                if (r == null) {
                    return new Sh.Result(-1, "", "bridge 返回 null", dur, false, name(),
                            false, true, Sh.Result.FAIL_CHANNEL_UNAVAILABLE);
                }
                if (timeout > 0 && dur > timeout) {
                    return new Sh.Result(r.exit, r.out, r.err + " (bridge 超出 timeout=" + timeout + "ms)", dur, true, name());
                }
                return new Sh.Result(r.exit, r.out, r.err, dur, false, name());
            } catch (Throwable t) {
                long dur = System.currentTimeMillis() - start;
                return new Sh.Result(-1, "", "bridge 异常: " + t, dur, false, name(),
                        false, true, Sh.Result.FAIL_EXEC_ERROR);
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
                    return new Sh.Result(-1, "", "adb 未连接", 0, false, name(),
                            false, true, Sh.Result.FAIL_CHANNEL_UNAVAILABLE);
                }
                Sh.Result r = c.shell(cmd, timeout);
                // 保留原 channel 标识（统一为 "adb"）；[2026-12-21 N-14] 透传 incomplete/channelFailed/failReason。
                return new Sh.Result(r.exit, r.out, r.err, r.durationMs, r.timeout, name(),
                        r.incomplete, r.channelFailed, r.failReason);
            } catch (Throwable t) {
                return new Sh.Result(-1, "", "adb 异常: " + t, 0, false, name(),
                        false, true, Sh.Result.FAIL_EXEC_ERROR);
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
            final boolean[] timedOut = {false};
            try {
                p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
                final Process fp = p;
                // [2026-12-21 N-14] timeout<=0 表示不超时（与 Sh.run 文档一致），不再误用 Thread.sleep(0)/负数。
                Thread killer = null;
                if (timeout > 0) {
                    killer = new Thread(() -> {
                        try {
                            Thread.sleep(timeout);
                            timedOut[0] = true;
                            fp.destroy();
                        } catch (InterruptedException ignored) { }
                    }, "local-timeout");
                    killer.setDaemon(true);
                    killer.start();
                }

                String out = readAll(p.getInputStream());
                String err = readAll(p.getErrorStream());
                int exit = p.waitFor();
                if (killer != null) killer.interrupt();
                long dur = System.currentTimeMillis() - start;
                if (timedOut[0]) {
                    return new Sh.Result(-1, out, "local: timeout（输出可能不完整）", dur, true, name(),
                            true, false, Sh.Result.FAIL_TIMEOUT);
                }
                return new Sh.Result(exit, out, err, dur, false, name());
            } catch (Throwable t) {
                long dur = System.currentTimeMillis() - start;
                return new Sh.Result(-1, "", "local 异常: " + t, dur, false, name(),
                        false, true, Sh.Result.FAIL_EXEC_ERROR);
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
            new C11dChannel(),      // 0 ★ 常驻特权执行服务（优先；未拉起时自动回退）
            new PumpChannel(),      // 1 ★ 命令泵（leapmotor uid=0，首次拉起/兜底）
            new BridgeChannel(),    // 2
            new AdbChannel(),       // 3
            new LocalChannel()      // 4 兜底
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
        s = s.length() <= 180 ? s : s.substring(0, 180) + "...";
        return LogRedactor.text(s);
    }
}
