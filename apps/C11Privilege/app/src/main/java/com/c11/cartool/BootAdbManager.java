package com.c11.cartool;

/**
 * 开机秒级 ADB 编排器（2026-12-19，纯 Java，无 Android 依赖，可离线单测）。
 *
 * <p>目标：复用底座内已有的 DF 快速提权原语（{@code assets/dfx} + {@link DfExecutor}）与厂商
 * {@code system_sdk_service}（{@link com.c11.cartool.vehicle.SystemSdkBridge}）在开机后尽快把
 * {@code persist.sys.leap.wifiadb} 置 1，让 adbd 5555 起来；<b>不走通用 {@link ExecChannels.PumpChannel}</b>
 * ——后者为了通用命令输出可靠，每次调用都写死 close 后 sleep 1.8s、open 后 sleep 9s 再触发，是 15–25s 的来源。
 * 本编排器不用固定长延时，全部改为"就绪即进入下一步"的短间隔轮询：</p>
 * <ol>
 *   <li>准备 {@code /sdcard/.c/c_bootadb.sh}（内容 {@code setprop persist.sys.leap.wifiadb 1}）与
 *       {@code /sdcard/.c/run}（指向该脚本）；等外置存储可写，平时首轮即通过；</li>
 *   <li>调用 DF 注入（DfExecutor.execute → native dfx 把 root 载荷写入 libleaplogcat 页缓存）；</li>
 *   <li>若旧 leap_logcat 在跑：close，并轮询 {@code init.svc.leap_logcat} 直到停掉（不是固定 sleep）；</li>
 *   <li>open；轮询 {@code system_log_service} binder 出现即触发 {@code syncLog}（不是固定等 9 秒）；</li>
 *   <li>触发后轮询 {@code persist.sys.leap.wifiadb == 1}，再轮询本地 TCP 5555 是否可连接；</li>
 *   <li>有界重试：默认最多 2 轮注入、每轮最多 2 次触发；失败只记录并退出，不重启/不关机/不写车控。</li>
 * </ol>
 *
 * <p>不触碰车锁、哨兵、车控或 Settings.Global；只写应用自己的 {@code /sdcard/.c} 脚本并让已授权的
 * root 载荷执行 {@code setprop persist.sys.leap.wifiadb 1}。安全影响：这会开启 adbd 的 wifi ADB 监听，
 * 是否需要由用户显式开关控制（默认策略见 {@link #DEFAULT_ENABLED}）。</p>
 */
public final class BootAdbManager {

    public static final String TAG = "C11BootAdb";
    /** 实验版默认：开机启用快速 ADB；可用 /api/boot-adb?op=disable 关闭（持久化）。 */
    public static final boolean DEFAULT_ENABLED = true;

    /** 平台/设备侧钩子。所有时间判断统一用 {@link #elapsedRealtime()}，便于虚拟时钟单测。 */
    public interface Device {
        long elapsedRealtime();
        boolean isEnabled();
        /** 确保 /sdcard/.c 存在并写好 c_bootadb.sh 与 run 指针；就绪返回 true。 */
        boolean prepareScript();
        String readWifiAdb();
        String readAdbdState();
        boolean isAdbdListening();
        boolean isLogServerRunning();
        boolean closeLogServer();
        boolean openLogServer();
        boolean isLogServiceRegistered();
        /** 执行一次 DF 注入（DfExecutor.execute(ctx, true)）；是否成功用 {@link #dfxOutputIndicatesSuccess(String)} 判定。 */
        boolean injectDf();
        boolean triggerSyncLog();
        void sleep(long ms) throws InterruptedException;
        void log(String msg);
    }

    /** 轮询/重试参数（毫秒）。全部是"最多等多久"，条件就绪立即进入下一步，不是固定延时。 */
    public static final class Config {
        public long storageWaitMs = 5_000L;
        public long pollMs = 100L;
        public long stopWaitMs = 2_000L;
        public long serviceReadyWaitMs = 9_000L;
        public long triggerWaitMs = 7_000L;
        public long adbdWaitMs = 5_000L;
        public long retryGapMs = 200L;
        public int maxInjectRounds = 2;
        public int triggersPerRound = 2;
    }

    public static final class Result {
        public boolean enabled;
        public boolean success;
        public boolean alreadyOn;
        public boolean forced;
        public String status = "failed"; // enabled | already_enabled | disabled | failed
        public String wifiAdb = "";
        public String adbdState = "";
        public boolean listening = false;
        public int rounds = 0;
        public int injections = 0;
        public int triggers = 0;
        public long elapsedMs = 0L;
        public String message = "";

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":").append(success)
              .append(",\"enabled\":").append(enabled)
              .append(",\"alreadyOn\":").append(alreadyOn)
              .append(",\"forced\":").append(forced)
              .append(",\"status\":\"").append(esc(status)).append('"')
              .append(",\"wifiadb\":\"").append(esc(wifiAdb)).append('"')
              .append(",\"adbdState\":\"").append(esc(adbdState)).append('"')
              .append(",\"listening\":").append(listening)
              .append(",\"rounds\":").append(rounds)
              .append(",\"injections\":").append(injections)
              .append(",\"triggers\":").append(triggers)
              .append(",\"elapsedMs\":").append(elapsedMs)
              .append(",\"message\":\"").append(esc(message)).append("\"}");
            return sb.toString();
        }

        private static String esc(String s) {
            if (s == null) return "";
            StringBuilder b = new StringBuilder(s.length() + 8);
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"') b.append("\\\"");
                else if (c == '\\') b.append("\\\\");
                else if (c == '\n') b.append("\\n");
                else if (c == '\r') b.append("\\r");
                else if (c < 0x20) b.append(' ');
                else b.append(c);
            }
            return b.toString();
        }
    }

    private final Config cfg;

    public BootAdbManager() { this(new Config()); }

    public BootAdbManager(Config cfg) {
        this.cfg = cfg == null ? new Config() : cfg;
    }

    public Config config() { return cfg; }

    /**
     * 判定 native dfx 输出是否表示"hook 已成功装载"。
     *
     * <p>重要（2026-12-19 核对 exp.c + 实车）：当前 C11 no-KO 路径在 savebuf hook 成功后返回码是 <b>2</b>，不是 0；
     * 旧通用 pump 从不检查该退出码。源码重编版会打印 "C11 no-KO: hook armed" / "savebuf: hook @" / "patched"，
     * 但实车内置 dfx_pump2 在同样 exit=2 时 stdout 为空（App 日志实测 `out=exit=2 out= err=`）。
     * 因此 DfExecutor 以合法固定参数调用时：exit=0 或 exit=2（且无 fatal 标记）均判成功；
     * 出现 patch: ERROR / failed to patch / TLS underaligned 一律判失败，exit=3/134/-1 等失败。</p>
     */
    public static boolean dfxOutputIndicatesSuccess(String dfxOut) {
        if (dfxOut == null) return false;
        String s = dfxOut.trim();
        if (s.isEmpty()) return false;
        if (s.contains("patch: ERROR") || s.contains("failed to patch")
                || s.contains("TLS segment underaligned")) return false;
        int code = Integer.MIN_VALUE;
        if (s.startsWith("exit=")) {
            int nl = s.indexOf('\n');
            String first = nl < 0 ? s : s.substring(0, nl);
            try { code = Integer.parseInt(first.substring(5).trim()); } catch (Throwable ignored) { }
        }
        // 实车（2026-12-19）内置 assets/dfx = dfx_pump2：C11 no-KO 装载 hook 后 exit=2 且 stdout 为空
        // （App 日志：DF inject ... exit=2 out= err=，DfExecutor 记为“命令失败”但旧 pump 从来看退出码，随后触发成功）。
        // 当前维护源码重编版则会打印 savebuf: hook @ / patched / hook armed 并同样 exit=2。
        // 因此 DfExecutor 以固定合法参数调用时，exit=0 或 exit=2（且无 fatal 标记）都算 hook 已装载；不再要求 stdout 标记。
        if (code == 0 || code == 2) return true;
        boolean armed = s.contains("hook armed") || s.contains("C11 no-KO")
                || s.contains("savebuf: hook @") || s.contains("patched ");
        return code == Integer.MIN_VALUE && armed;
    }

    /** 阻塞执行一次开机 ADB 流程（调用方在后台线程；条件就绪即前进，无固定长延时）。 */
    public Result run(Device d) {
        return run(d, false);
    }

    /**
     * @param force true = 诊断/验证模式：即使 wifiadb 已为 1 也强制走一次 DF 注入→触发→验收路径
     *              （不改变 wifiadb 目标值，仍执行脚本里的 setprop wifiadb=1 与 id 记录）；
     *              false = 正常开机语义，已经开启时只确认 adbd。
     */
    public Result run(Device d, boolean force) {
        long start = d.elapsedRealtime();
        Result r = new Result();
        r.enabled = d.isEnabled();
        r.forced = force;
        if (!r.enabled) {
            r.status = "disabled";
            r.message = "boot adb disabled by config";
            return finish(d, r, start);
        }
        try {
            // 已开启（例如服务重启而非整机重启）：只确认 adbd 是否已监听，不重复注入。
            if (!force && isWifiOn(d)) {
                r.alreadyOn = true;
                r.wifiAdb = "1";
                waitAdbd(d, r);
                r.success = r.listening;
                r.status = r.success ? "already_enabled" : "failed";
                r.message = r.success ? "already enabled; adbd listening"
                        : "wifiadb=1 but adbd not listening within " + cfg.adbdWaitMs + "ms";
                return finish(d, r, start);
            }

            // 1) 外置存储/脚本就绪（BOOT_COMPLETED 后通常首轮即通过；未就绪才短轮询）
            if (!waitReady(d, cfg.storageWaitMs, new Check() { public boolean ok() { return d.prepareScript(); } })) {
                r.message = "storage/script not ready within " + cfg.storageWaitMs + "ms";
                return finish(d, r, start);
            }

            // 2) 有界注入轮次
            for (int round = 1; round <= cfg.maxInjectRounds; round++) {
                r.rounds = round;
                long t0 = d.elapsedRealtime();
                // 每轮都重新确认 run 指针指向本次脚本（防止首轮期间被其它写者覆盖）。
                if (!d.prepareScript()) {
                    d.log("round " + round + ": prepareScript failed");
                    if (round < cfg.maxInjectRounds) pause(d, cfg.retryGapMs);
                    continue;
                }
                boolean injected = d.injectDf();
                r.injections++;
                d.log("round " + round + ": DF inject=" + injected + " (" + (d.elapsedRealtime() - t0) + "ms)");
                if (!injected) {
                    if (round < cfg.maxInjectRounds) pause(d, cfg.retryGapMs);
                    continue;
                }

                // 3) 若旧 leap_logcat 在跑，先停掉并等它真正停止（轮询，不固定 sleep）
                if (d.isLogServerRunning()) {
                    d.closeLogServer();
                    boolean stopped = waitReady(d, cfg.stopWaitMs, new Check() { public boolean ok() { return !d.isLogServerRunning(); } });
                    d.log("round " + round + ": stop leap_logcat=" + stopped + " (" + (d.elapsedRealtime() - t0) + "ms total)");
                }

                // 4) open 后等 system_log_service binder 出现即触发（不是固定睡 9 秒）
                d.openLogServer();
                boolean ready = waitReady(d, cfg.serviceReadyWaitMs, new Check() { public boolean ok() { return d.isLogServiceRegistered(); } });
                if (!ready) {
                    d.log("round " + round + ": system_log_service not ready within " + cfg.serviceReadyWaitMs + "ms");
                    if (round < cfg.maxInjectRounds) pause(d, cfg.retryGapMs);
                    continue;
                }
                d.log("round " + round + ": leap_logcat ready (" + (d.elapsedRealtime() - t0) + "ms since round start)");

                // 5) 触发 syncLog，然后轮询 wifiadb 属性；每次触发最多等 triggerWaitMs
                for (int t = 1; t <= cfg.triggersPerRound; t++) {
                    r.triggers++;
                    boolean trig = d.triggerSyncLog();
                    d.log("round " + round + ": syncLog#" + t + " ok=" + trig);
                    if (!trig) { pause(d, cfg.pollMs); continue; }
                    if (waitReady(d, cfg.triggerWaitMs, new Check() { public boolean ok() { return isWifiOn(d); } })) {
                        r.wifiAdb = "1";
                        waitAdbd(d, r);
                        r.success = r.listening;
                        r.status = r.success ? "enabled" : "failed";
                        r.message = r.success ? "enabled via DF fast path; adbd listening"
                                : "wifiadb=1 but adbd not listening within " + cfg.adbdWaitMs + "ms";
                        return finish(d, r, start);
                    }
                }
                if (round < cfg.maxInjectRounds) pause(d, cfg.retryGapMs);
            }

            r.message = "failed after " + r.rounds + " rounds (" + r.injections + " inject, " + r.triggers + " trigger)";
            return finish(d, r, start);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            r.message = "interrupted";
            return finish(d, r, start);
        } catch (Throwable t) {
            r.message = "error: " + t;
            return finish(d, r, start);
        }
    }

    private interface Check { boolean ok(); }

    private static boolean isWifiOn(Device d) {
        String v = d.readWifiAdb();
        return v != null && "1".equals(v.trim());
    }

    /** 等待 adbd 本地 5555 可连接；超时后记录状态但不抛异常。 */
    private void waitAdbd(Device d, Result r) throws InterruptedException {
        waitReady(d, cfg.adbdWaitMs, new Check() { public boolean ok() { return d.isAdbdListening(); } });
        r.adbdState = safe(d.readAdbdState());
        r.listening = d.isAdbdListening();
        if (r.listening && (r.adbdState == null || r.adbdState.isEmpty())) r.adbdState = "running";
    }

    /** 轮询条件直到成功或超过 maxWaitMs；轮询间隔 pollMs；条件一满足立即返回。 */
    private boolean waitReady(Device d, long maxWaitMs, Check c) throws InterruptedException {
        long start = d.elapsedRealtime();
        if (c.ok()) return true;
        long deadline = start + Math.max(0L, maxWaitMs);
        while (true) {
            long now = d.elapsedRealtime();
            if (now >= deadline) return c.ok();
            long rem = deadline - now;
            d.sleep(Math.max(1L, Math.min(cfg.pollMs, rem)));
            if (c.ok()) return true;
            if (d.elapsedRealtime() >= deadline) return c.ok();
        }
    }

    private void pause(Device d, long ms) throws InterruptedException {
        if (ms > 0L) d.sleep(ms);
    }

    private Result finish(Device d, Result r, long start) {
        r.elapsedMs = Math.max(0L, d.elapsedRealtime() - start);
        if (r.wifiAdb == null || r.wifiAdb.isEmpty()) r.wifiAdb = safe(d.readWifiAdb());
        if (r.adbdState == null || r.adbdState.isEmpty()) r.adbdState = safe(d.readAdbdState());
        if (!r.listening) r.listening = d.isAdbdListening();
        if (r.status == null || r.status.isEmpty()) r.status = r.success ? "enabled" : "failed";
        d.log("result success=" + r.success + " status=" + r.status + " wifiadb=" + r.wifiAdb
                + " adbd=" + r.adbdState + " listening=" + r.listening
                + " rounds=" + r.rounds + " inject=" + r.injections + " triggers=" + r.triggers
                + " elapsed=" + r.elapsedMs + "ms msg=" + r.message);
        return r;
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }
}
