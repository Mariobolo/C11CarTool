package com.c11.cartool.someip;

import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * `someip_pub_enhanced` 的安全封装（纯 Java，不依赖 Android/JUnit，便于离线 JVM 单测）。
 *
 * <p>设计目标：防止 helper 的 `init()` 无超时死等、`notify` 无 ACK、同名 appName 占用、
 * 并发/残留 vsomeip 资源拖住底座 HTTP 与 c11d/pump 命令通道。</p>
 *
 * <ul>
 *   <li>静态白名单校验 + 直接 argv 列表（{@code ProcessBuilder} 直传，绝不走 shell 拼接）；</li>
 *   <li>默认拒绝系统常驻 appName，仅允许安全测试名（如 {@code c11test_pub}）；</li>
 *   <li>外部硬超时（{@code waitFor(timeout, MILLISECONDS)} → destroy → destroyForcibly），不依赖 helper 自超时；</li>
 *   <li>单实例互斥（tryAcquire，忙即拒绝不排队）+ 可选最小启动间隔节流；</li>
 *   <li>route 状态前置检查由注入的 {@link RouteState} 提供，未接线/非 1 一律拒绝；</li>
 *   <li>无论退出码为何，{@code deliveredKnown} 恒为 false（notify 无 ACK）；</li>
 *   <li>提供 {@link #runAsync(Config, Executor, Callback)}，HTTP 层必须异步+回调，不得在 main/HTTP 线程同步调用 {@link #run(Config)}。</li>
 * </ul>
 *
 * <p>本类<b>不</b>修改系统库/配置、不调用车控、不接 HTTP 路由、不部署 helper。</p>
 */
public final class EnhancedHelperGuard {
    private EnhancedHelperGuard() { }

    public static final String DEFAULT_HELPER_PATH = "/dev/someip_enh/someip_pub_enhanced";
    /** 实验/测试默认使用的安全 appName（不在系统占用名单中）。 */
    public static final String DEFAULT_APP = "c11test_pub";

    /** 已知被系统常驻进程占用的 appName；默认拒绝，显式 allowOccupied 才可放行。 */
    public static final Set<String> OCCUPIED_APPS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "car_maincar_pub", "car_maincar_sub", "car_main_pub",
            "camera_face_pub", "camera_face_sub",
            "meditation_pub", "gaode_pub")));

    /** helper 退出码（见 tools/someip_pub_enhanced/README.md §4）。 */
    public static final int EXIT_OK = 0;
    public static final int EXIT_BAD_ARGS = 2;
    public static final int EXIT_LIB_VERIFY_FAILED = 3;
    public static final int EXIT_INIT_FAILED = 4;
    public static final int EXIT_REG_TIMEOUT = 5;
    public static final int EXIT_REG_LOST = 6;
    public static final int EXIT_INTERRUPTED = 7;
    public static final int EXIT_STOP_FAILED = 8;
    /** guard 自身拒绝/未得到进程退出码时使用的占位值。 */
    public static final int NO_EXIT_CODE = -1;

    /** Result.status 枚举值。 */
    public static final String ST_OK = "OK";
    public static final String ST_BAD_ARGS = "BAD_ARGS";
    public static final String ST_LIB_VERIFY_FAILED = "LIB_VERIFY_FAILED";
    public static final String ST_INIT_FAILED = "INIT_FAILED";
    public static final String ST_REG_TIMEOUT = "REG_TIMEOUT";
    public static final String ST_REG_LOST = "REG_LOST";
    public static final String ST_INTERRUPTED = "INTERRUPTED";
    public static final String ST_STOP_FAILED = "STOP_FAILED";
    public static final String ST_TIMEOUT = "TIMEOUT";
    public static final String ST_UNKNOWN = "UNKNOWN";
    public static final String ST_ROUTE_NOT_READY = "ROUTE_NOT_READY";
    public static final String ST_BUSY = "BUSY";
    public static final String ST_THROTTLED = "THROTTLED";
    public static final String ST_EXEC_FAILED = "EXEC_FAILED";

    public static final int MAX_PAYLOAD_BYTES = 65535;
    public static final int MIN_COUNT = 1;
    public static final int MAX_COUNT = 1000;
    public static final int MIN_INTERVAL_MS = 10;
    public static final int MAX_INTERVAL_MS = 60000;
    public static final int MIN_PULSE_GAP_MS = 50;
    public static final int MAX_PULSE_GAP_MS = 5000;
    public static final int MIN_TIMEOUT_MS = 500;
    public static final int MAX_TIMEOUT_MS = 30000;
    public static final int MAX_STOP_MS = 5000;
    /** 有界实验：限制单次 argv 规模（避免大量 group/event 放大参数与周期内调用）。 */
    public static final int MAX_GROUPS = 8;
    public static final int MAX_EVENTS = 16;
    public static final int MIN_HARD_TIMEOUT_MS = 500;
    public static final int MAX_HARD_TIMEOUT_MS = 60000;
    private static final int MAX_LOG_TAIL_CHARS = 2000;
    private static final long FORCE_KILL_GRACE_MS = 500L;

    private static final Pattern APP_RE = Pattern.compile("[a-z0-9_]{1,64}");
    private static final Pattern HELPER_PATH_RE = Pattern.compile("/[A-Za-z0-9_./-]{1,191}");
    private static final Pattern PROTO_RE = Pattern.compile("udp|tcp|both");
    private static final Pattern DEC_RE = Pattern.compile("[0-9]+");
    private static final Pattern HEX_RE = Pattern.compile("[0-9a-fA-F]+");
    private static final Set<String> RELIABILITIES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("udp", "tcp", "both")));

    public static final Clock SYSTEM_CLOCK = new Clock() {
        @Override public long nowMs() { return System.currentTimeMillis(); }
    };

    /** 进程内共享守卫：保证跨调用互斥与节流。Android 侧接入前需注入 RouteState。 */
    private static final Guard SHARED = new Guard(null, 0L, null, null);

    // ------------------------------------------------------------------
    // 异常与结果
    // ------------------------------------------------------------------

    /** 静态校验失败；携带字段与可读原因，供调用方映射为 HTTP 错误响应。 */
    public static final class ValidationError extends Exception {
        public final String field;
        public final String reason;

        public ValidationError(String field, String reason) {
            super(field + ": " + reason);
            this.field = field;
            this.reason = reason;
        }
    }

    /** 一次受控执行的结构化结果。 */
    public static final class Result {
        public final String status;
        public final int exitCode;
        /** 仅当真实启动了子进程才为 true。 */
        public final boolean attempted;
        /** 恒为 false：vsomeip notify 是 fire-and-forget，无 ACK，退出 0 不等于对端收到。 */
        public final boolean deliveredKnown;
        public final boolean timedOut;
        public final List<String> warnings;
        public final String logTail;
        public final long durationMs;
        public final String reason;

        Result(String status, int exitCode, boolean attempted, boolean timedOut,
               List<String> warnings, String logTail, long durationMs, String reason) {
            this.status = status;
            this.exitCode = exitCode;
            this.attempted = attempted;
            this.deliveredKnown = false;
            this.timedOut = timedOut;
            this.warnings = Collections.unmodifiableList(warnings);
            this.logTail = logTail;
            this.durationMs = durationMs;
            this.reason = reason;
        }

        public boolean ok() { return ST_OK.equals(status); }
    }

    /** 路由属性提供者（Android 侧接线时读 {@code getprop lp_someip_route_state}，须在后台线程读）。 */
    public interface RouteState {
        int lpSomeipRouteState();
    }

    /** 进程时钟注入点，便于纯 JVM 测试节流逻辑。 */
    public interface Clock {
        long nowMs();
    }

    /** 进程启动抽象：真实实现用 ProcessBuilder 直传 argv；测试可注入 fake 进程。 */
    public interface ProcessStarter {
        StartedProcess start(List<String> argv) throws IOException;
    }

    /** 已启动进程的抽象（不依赖 java.lang.Process，便于纯 JVM 超时/杀进程测试）。 */
    public interface StartedProcess {
        boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException;
        int exitValue();
        void destroy();
        void destroyForcibly();
        InputStream stdout();
        InputStream stderr();
    }

    /**
     * 标记：这是 c11d 已同步返回的远端执行结果，本端没有本地 Process 句柄，
     * destroy()/destroyForcibly() 是空操作，不能把本端调用当作已终止远端 helper 的证据。
     */
    public interface RemoteResultProcess { }

    /** 异步执行完成回调（在 Executor 的工作线程中调用）。 */
    public interface Callback {
        void onResult(Result result);
    }

    // ------------------------------------------------------------------
    // 不可变配置与 argv
    // ------------------------------------------------------------------

    /** 事件规格：event id 0..65535，可选单事件协议覆盖 udp|tcp|both。 */
    public static final class EventSpec {
        public final int event;
        public final String protocol; // null = 使用全局 --reliability

        public EventSpec(int event) { this(event, null); }

        public EventSpec(int event, String protocol) {
            this.event = event;
            this.protocol = protocol;
        }

        @Override public String toString() {
            return protocol == null ? String.valueOf(event) : event + ":" + protocol;
        }
    }

    /** 已校验、不可变的 helper 调用配置。 */
    public static final class Config {
        public final String helperPath;
        public final String app;
        public final int service;
        public final int instance;
        public final List<Integer> groups;
        public final List<EventSpec> events;
        public final String reliability;
        public final String payload;      // 普通字面量或 "hex:XXXX"；null 表示 check-lib 模式
        public final String pulseHigh;    // null 表示非脉冲模式
        public final String pulseLow;
        public final int pulseGapMs;
        public final int count;
        public final int intervalMs;
        public final int timeoutMs;
        public final int stopMs;
        public final long hardTimeoutMs;
        public final boolean checkLib;
        private final List<String> argv;

        Config(String helperPath, String app, int service, int instance,
               List<Integer> groups, List<EventSpec> events, String reliability,
               String payload, String pulseHigh, String pulseLow, int pulseGapMs,
               int count, int intervalMs, int timeoutMs, int stopMs,
               long hardTimeoutMs, boolean checkLib, List<String> argv) {
            this.helperPath = helperPath;
            this.app = app;
            this.service = service;
            this.instance = instance;
            this.groups = groups;
            this.events = events;
            this.reliability = reliability;
            this.payload = payload;
            this.pulseHigh = pulseHigh;
            this.pulseLow = pulseLow;
            this.pulseGapMs = pulseGapMs;
            this.count = count;
            this.intervalMs = intervalMs;
            this.timeoutMs = timeoutMs;
            this.stopMs = stopMs;
            this.hardTimeoutMs = hardTimeoutMs;
            this.checkLib = checkLib;
            this.argv = argv;
        }

        /** 直接交给 ProcessBuilder 的 argv（无 shell，无拼接）。 */
        public List<String> argv() { return argv; }

        public boolean pulseMode() { return pulseHigh != null; }
    }

    /** 链式配置构造器；{@link #build()} 执行全量静态校验并生成 argv。 */
    public static final class Builder {
        private String helperPath = DEFAULT_HELPER_PATH;
        private String app = DEFAULT_APP;
        private Integer service = null;
        private Integer instance = null;
        private final Set<Integer> groups = new LinkedHashSet<Integer>();
        private final List<EventSpec> events = new ArrayList<EventSpec>();
        private String reliability = "udp";
        private String payload = "1";
        private String pulseHigh = null;
        private String pulseLow = null;
        private int pulseGapMs = 0;
        private int count = 1;
        private int intervalMs = 100;
        private int timeoutMs = 8000;
        private int stopMs = 300;
        private long hardTimeoutMs = 0L; // 0 = 自动有界推导
        private boolean checkLib = false;
        private boolean allowOccupied = false;
        private boolean allowUnverifiedLib = false;

        public Builder helperPath(String v) { this.helperPath = v; return this; }
        public Builder app(String v) { this.app = v; return this; }
        public Builder service(int v) { this.service = Integer.valueOf(v); return this; }
        public Builder instance(int v) { this.instance = Integer.valueOf(v); return this; }
        public Builder group(int v) { this.groups.add(Integer.valueOf(v)); return this; }
        public Builder addEvent(int id) { this.events.add(new EventSpec(id)); return this; }
        public Builder addEvent(int id, String protocol) {
            this.events.add(new EventSpec(id, protocol));
            return this;
        }
        public Builder reliability(String v) { this.reliability = v; return this; }
        public Builder value(String v) { this.payload = v; return this; }
        public Builder pulse(String high, String low, int gapMs) {
            this.pulseHigh = high;
            this.pulseLow = low;
            this.pulseGapMs = gapMs;
            return this;
        }
        public Builder count(int v) { this.count = v; return this; }
        public Builder intervalMs(int v) { this.intervalMs = v; return this; }
        public Builder timeoutMs(int v) { this.timeoutMs = v; return this; }
        public Builder stopMs(int v) { this.stopMs = v; return this; }
        public Builder hardTimeoutMs(long v) { this.hardTimeoutMs = v; return this; }
        public Builder checkLib() { this.checkLib = true; return this; }
        public Builder allowOccupied(boolean v) { this.allowOccupied = v; return this; }
        /** 显式关闭库指纹校验：本守卫一律拒绝，仅保留入口以暴露危险调用。 */
        public Builder allowUnverifiedLib(boolean v) { this.allowUnverifiedLib = v; return this; }

        public Config build() throws ValidationError {
            return buildConfig(this);
        }
    }

    public static Builder config() { return new Builder(); }

    /** 重新校验并输出 argv（Config 不可变，通常直接调用 cfg.argv() 即可）。 */
    public static List<String> buildArgv(Config cfg) throws ValidationError {
        if (cfg == null) throw new ValidationError("config", "配置为空");
        return buildConfigFromValidated(cfg).argv();
    }

    private static Config buildConfig(Builder b) throws ValidationError {
        if (b.allowUnverifiedLib) {
            throw new ValidationError("allow-unverified-lib",
                    "禁止关闭库指纹校验：必须先 --check-lib 并确认指纹匹配");
        }
        String path = requireHelperPath(b.helperPath);
        if (b.checkLib) {
            List<String> argv = Collections.unmodifiableList(Arrays.asList(path, "--check-lib"));
            return new Config(path, b.app, 0, 0,
                    Collections.<Integer>emptyList(), Collections.<EventSpec>emptyList(),
                    b.reliability, null, null, null, 0, 1, 0, 0, 0,
                    0L, true, argv);
        }

        checkRange("count", b.count, MIN_COUNT, MAX_COUNT);
        checkRange("interval-ms", b.intervalMs, MIN_INTERVAL_MS, MAX_INTERVAL_MS);
        checkRange("timeout-ms", b.timeoutMs, MIN_TIMEOUT_MS, MAX_TIMEOUT_MS);
        checkRange("stop-ms", b.stopMs, 0, MAX_STOP_MS);
        if (b.hardTimeoutMs != 0L) {
            if (b.hardTimeoutMs < MIN_HARD_TIMEOUT_MS || b.hardTimeoutMs > MAX_HARD_TIMEOUT_MS) {
                throw new ValidationError("hard-timeout-ms",
                        "外部硬超时必须在 " + MIN_HARD_TIMEOUT_MS + ".." + MAX_HARD_TIMEOUT_MS + " ms");
            }
        }
        if (b.reliability == null || !RELIABILITIES.contains(b.reliability)) {
            throw new ValidationError("reliability", "仅允许 udp|tcp|both");
        }
        String app = requireApp(b.app, b.allowOccupied);
        int service = requireId("service", b.service, 1, 65535);
        int instance = requireId("instance", b.instance, 0, 65535);
        if (b.groups.isEmpty()) throw new ValidationError("group", "至少指定一个 group");
        if (b.events.isEmpty()) throw new ValidationError("event", "至少指定一个 event");
        if (b.groups.size() > MAX_GROUPS) {
            throw new ValidationError("group", "group 数量最多 " + MAX_GROUPS + "（实际 " + b.groups.size() + "）");
        }
        if (b.events.size() > MAX_EVENTS) {
            throw new ValidationError("event", "event 数量最多 " + MAX_EVENTS + "（实际 " + b.events.size() + "）");
        }
        Set<Integer> eventIds = new HashSet<Integer>();
        List<EventSpec> events = new ArrayList<EventSpec>();
        for (EventSpec e : b.events) {
            if (e == null) throw new ValidationError("event", "event 规格为空");
            requireId("event", Integer.valueOf(e.event), 0, 65535);
            if (!eventIds.add(Integer.valueOf(e.event))) {
                throw new ValidationError("event", "重复 event id: " + e.event);
            }
            if (e.protocol != null && !RELIABILITIES.contains(e.protocol)) {
                throw new ValidationError("event", "event " + e.event + " 协议仅允许 udp|tcp|both");
            }
            events.add(e);
        }
        List<Integer> groups = new ArrayList<Integer>(b.groups);
        for (Integer g : groups) requireId("group", g, 0, 65535);

        boolean pulse = b.pulseHigh != null || b.pulseLow != null || b.pulseGapMs != 0;
        String payload = null;
        String pulseHigh = null;
        String pulseLow = null;
        int gap = 0;
        if (pulse) {
            if (b.pulseHigh == null || b.pulseLow == null || b.pulseGapMs == 0) {
                throw new ValidationError("pulse", "脉冲模式必须同时给 pulse-high、pulse-low、pulse-gap-ms");
            }
            checkRange("pulse-gap-ms", b.pulseGapMs, MIN_PULSE_GAP_MS, MAX_PULSE_GAP_MS);
            if (b.intervalMs < b.pulseGapMs) {
                throw new ValidationError("interval-ms", "脉冲模式要求 interval-ms >= pulse-gap-ms");
            }
            pulseHigh = validatePayload(b.pulseHigh, "pulse-high");
            pulseLow = validatePayload(b.pulseLow, "pulse-low");
            gap = b.pulseGapMs;
            if (b.payload != null && !"1".equals(b.payload)) {
                throw new ValidationError("pulse", "脉冲模式禁止同时设置全局 value/hex");
            }
        } else {
            payload = validatePayload(b.payload, "value");
        }

        long hardTimeout = b.hardTimeoutMs;
        if (hardTimeout == 0L) {
            long estimated = (long) b.timeoutMs + (long) b.count * (long) b.intervalMs
                    + (long) b.stopMs + 2000L;
            hardTimeout = Math.max(MIN_HARD_TIMEOUT_MS,
                    Math.min(MAX_HARD_TIMEOUT_MS, estimated));
        }

        List<String> argv = new ArrayList<String>();
        argv.add(path);
        argv.add("--app"); argv.add(app);
        argv.add("--service"); argv.add(String.valueOf(service));
        argv.add("--instance"); argv.add(String.valueOf(instance));
        for (Integer g : groups) {
            argv.add("--group"); argv.add(String.valueOf(g.intValue()));
        }
        for (EventSpec e : events) {
            argv.add("--event"); argv.add(e.toString());
        }
        if (pulse) {
            argv.add("--pulse-high"); argv.add(pulseHigh);
            argv.add("--pulse-low"); argv.add(pulseLow);
            argv.add("--pulse-gap-ms"); argv.add(String.valueOf(b.pulseGapMs));
        } else if (payload.startsWith("hex:")) {
            argv.add("--hex"); argv.add(payload.substring(4));
        } else {
            argv.add("--value"); argv.add(payload);
        }
        argv.add("--reliability"); argv.add(b.reliability);
        argv.add("--count"); argv.add(String.valueOf(b.count));
        argv.add("--interval-ms"); argv.add(String.valueOf(b.intervalMs));
        argv.add("--timeout-ms"); argv.add(String.valueOf(b.timeoutMs));
        argv.add("--stop-ms"); argv.add(String.valueOf(b.stopMs));

        return new Config(path, app, service, instance,
                Collections.unmodifiableList(groups),
                Collections.unmodifiableList(events),
                b.reliability, payload, pulseHigh, pulseLow, gap,
                b.count, b.intervalMs, b.timeoutMs, b.stopMs,
                hardTimeout, false, Collections.unmodifiableList(argv));
    }

    /** 从已校验 Config 重建 argv（用于 buildArgv 诊断校验）。 */
    private static Config buildConfigFromValidated(Config c) throws ValidationError {
        Builder b = new Builder()
                .helperPath(c.helperPath).app(c.app).service(c.service).instance(c.instance)
                .reliability(c.reliability).count(c.count).intervalMs(c.intervalMs)
                .timeoutMs(c.timeoutMs).stopMs(c.stopMs).hardTimeoutMs(c.hardTimeoutMs)
                .allowOccupied(OCCUPIED_APPS.contains(c.app));
        for (Integer g : c.groups) b.group(g.intValue());
        for (EventSpec e : c.events) b.addEvent(e.event, e.protocol);
        if (c.checkLib) return b.checkLib().build();
        if (c.pulseMode()) b.pulse(c.pulseHigh, c.pulseLow, c.pulseGapMs);
        else b.value(c.payload);
        return b.build();
    }

    private static String requireHelperPath(String raw) throws ValidationError {
        if (raw == null || raw.isEmpty()) throw new ValidationError("helper-path", "helper 路径为空");
        if (raw.contains("..") || !HELPER_PATH_RE.matcher(raw).matches()) {
            throw new ValidationError("helper-path",
                    "helper 路径必须为安全的绝对路径（仅字母数字下划线点斜杠短横，禁止 ..）");
        }
        return raw;
    }

    private static String requireApp(String raw, boolean allowOccupied) throws ValidationError {
        if (raw == null || raw.isEmpty()) throw new ValidationError("app", "appName 为空");
        if (!APP_RE.matcher(raw).matches()) {
            throw new ValidationError("app", "appName 仅允许小写字母/数字/下划线，长度 1..64");
        }
        if (!allowOccupied && OCCUPIED_APPS.contains(raw)) {
            throw new ValidationError("app",
                    "appName=" + raw + " 已被系统常驻进程占用，默认拒绝；"
                            + "测试请使用安全名（如 " + DEFAULT_APP + "）");
        }
        return raw;
    }

    private static int requireId(String field, Integer raw, int min, int max)
            throws ValidationError {
        if (raw == null) throw new ValidationError(field, field + " 缺失（" + min + ".." + max + "）");
        checkRange(field, raw.intValue(), min, max);
        return raw.intValue();
    }

    private static void checkRange(String field, int value, int min, int max)
            throws ValidationError {
        if (value < min || value > max) {
            throw new ValidationError(field, field + " 必须在 " + min + ".." + max + "（实际 " + value + "）");
        }
    }

    /** 校验 payload：字面 UTF-8 1..65535B 且无控制字符，或 hex: + 偶数位十六进制 ≤65535B。 */
    public static String validatePayload(String raw, String field) throws ValidationError {
        if (raw == null || raw.isEmpty()) {
            throw new ValidationError(field, "payload 为空");
        }
        if (raw.startsWith("hex:")) {
            String h = raw.substring(4);
            if (h.isEmpty() || (h.length() & 1) != 0 || h.length() > MAX_PAYLOAD_BYTES * 2
                    || !HEX_RE.matcher(h).matches()) {
                throw new ValidationError(field,
                        "hex: payload 必须是 1.." + MAX_PAYLOAD_BYTES + " 字节的偶数位十六进制串");
            }
            return raw;
        }
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PAYLOAD_BYTES || bytes.length == 0) {
            throw new ValidationError(field, "UTF-8 payload 字节数必须在 1.." + MAX_PAYLOAD_BYTES);
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new ValidationError(field, "字面 payload 不允许控制字符；二进制请使用 hex:");
            }
        }
        return raw;
    }

    // ------------------------------------------------------------------
    // 退出码分类与结果构造
    // ------------------------------------------------------------------

    /** 仅按 helper 退出码分类；未知码一律 UNKNOWN。 */
    public static String classifyExit(int exitCode) {
        switch (exitCode) {
            case EXIT_OK: return ST_OK;
            case EXIT_BAD_ARGS: return ST_BAD_ARGS;
            case EXIT_LIB_VERIFY_FAILED: return ST_LIB_VERIFY_FAILED;
            case EXIT_INIT_FAILED: return ST_INIT_FAILED;
            case EXIT_REG_TIMEOUT: return ST_REG_TIMEOUT;
            case EXIT_REG_LOST: return ST_REG_LOST;
            case EXIT_INTERRUPTED: return ST_INTERRUPTED;
            case EXIT_STOP_FAILED: return ST_STOP_FAILED;
            default: return ST_UNKNOWN;
        }
    }

    private static Result reject(String status, String reason, long durationMs) {
        List<String> w = new ArrayList<String>();
        w.add("未启动 helper；deliveredKnown=false");
        return new Result(status, NO_EXIT_CODE, false, false, w, "", durationMs, reason);
    }

    private static Result finish(String status, int exitCode, boolean timedOut,
                                 String logTail, long durationMs, String reason) {
        return finish(status, exitCode, timedOut, logTail, durationMs, reason, null);
    }

    private static Result finish(String status, int exitCode, boolean timedOut,
                                 String logTail, long durationMs, String reason, String extraWarning) {
        List<String> w = new ArrayList<String>();
        w.add("notify 无 ACK：退出码与日志仅说明调用窗口，deliveredKnown 恒为 false，需对端回读确认");
        if (timedOut) {
            w.add("外部硬超时已发起终止（destroy，必要时 destroyForcibly）；仍可能未退出或残留 vsomeip 资源，需检查 ps 并按冷却策略处理");
        } else if (ST_OK.equals(status)) {
            w.add("exit=0 仅表示 notify 在 registered=1 窗口发出，不代表对端收到或业务生效");
        }
        if (extraWarning != null) w.add(extraWarning);
        return new Result(status, exitCode, true, timedOut, w,
                logTail == null ? "" : logTail, durationMs, reason);
    }

    // ------------------------------------------------------------------
    // 默认进程启动器（ProcessBuilder 直传 argv，无 shell）
    // ------------------------------------------------------------------

    public static final ProcessStarter DEFAULT_STARTER = new ProcessStarter() {
        @Override public StartedProcess start(List<String> argv) throws IOException {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(false);
            final Process p = pb.start();
            return new StartedProcess() {
                @Override public boolean waitFor(long timeout, TimeUnit unit)
                        throws InterruptedException {
                    return p.waitFor(timeout, unit);
                }
                @Override public int exitValue() { return p.exitValue(); }
                @Override public void destroy() { p.destroy(); }
                @Override public void destroyForcibly() { p.destroyForcibly(); }
                @Override public InputStream stdout() { return p.getInputStream(); }
                @Override public InputStream stderr() { return p.getErrorStream(); }
            };
        }
    };

    // ------------------------------------------------------------------
    // 受控执行器
    // ------------------------------------------------------------------

    /** 进程内受控执行器：持有互斥信号量、节流时间戳、route 状态和进程启动器。 */
    public static final class Guard {
        private final Semaphore lock = new Semaphore(1);
        private final Object throttleLock = new Object();
        private final RouteState routeState;
        private final long minIntervalMs;
        private final ProcessStarter starter;
        private final Clock clock;
        private long lastStartMs = Long.MIN_VALUE;

        public Guard() { this(null, 0L, null, null); }

        public Guard(RouteState routeState, long minIntervalMs,
                     ProcessStarter starter, Clock clock) {
            if (minIntervalMs < 0L || minIntervalMs > MAX_INTERVAL_MS) {
                throw new IllegalArgumentException("minIntervalMs 必须在 0.." + MAX_INTERVAL_MS);
            }
            this.routeState = routeState;
            this.minIntervalMs = minIntervalMs;
            this.starter = starter == null ? DEFAULT_STARTER : starter;
            this.clock = clock == null ? SYSTEM_CLOCK : clock;
        }

        /** route 状态前置检查：未注入或 !=1 一律拒绝，绝不进入 init 死等。 */
        public Result run(Config cfg) {
            long startWall = clock.nowMs();
            if (cfg == null) return reject(ST_BAD_ARGS, "配置为空", 0L);
            try {
                buildArgv(cfg);
            } catch (ValidationError e) {
                return reject(ST_BAD_ARGS, e.getMessage(), clock.nowMs() - startWall);
            }
            return runPrepared(cfg.argv(), cfg.hardTimeoutMs, startWall);
        }

        /**
         * 仅供受信任 Provider/执行后端使用的已校验计划入口（ADR-005）。
         * 与 {@link #run(Config)} 共用路由、互斥、节流、硬超时/强杀与日志收集，不复制实现。
         * argv 必须来自静态校验/固定边界，绝不可是未经验证的 HTTP 用户输入。
         */
        public Result runPlan(HelperExecutionPlan plan) {
            long startWall = clock.nowMs();
            if (plan == null) return reject(ST_BAD_ARGS, "配置为空", 0L);
            return runPrepared(plan.argv(), plan.hardTimeoutMs(), startWall);
        }

        private Result runPrepared(List<String> argv, long hardTimeoutMs, long startWall) {
            if (routeState == null) {
                return reject(ST_ROUTE_NOT_READY,
                        "RouteState 未接线（未知 lp_someip_route_state），默认拒绝执行",
                        clock.nowMs() - startWall);
            }
            int route;
            try {
                route = routeState.lpSomeipRouteState();
            } catch (Throwable t) {
                return reject(ST_ROUTE_NOT_READY,
                        "读取 lp_someip_route_state 失败: " + t.getMessage(),
                        clock.nowMs() - startWall);
            }
            if (route != 1) {
                return reject(ST_ROUTE_NOT_READY,
                        "lp_someip_route_state=" + route + "（需为 1，否则库内 init 可能永久阻塞）",
                        clock.nowMs() - startWall);
            }
            if (!lock.tryAcquire()) {
                return reject(ST_BUSY, "已有 helper 正在执行，拒绝排队并发",
                        clock.nowMs() - startWall);
            }
            try {
                long now = clock.nowMs();
                synchronized (throttleLock) {
                    if (minIntervalMs > 0L && lastStartMs != Long.MIN_VALUE
                            && now - lastStartMs < minIntervalMs) {
                        return reject(ST_THROTTLED,
                                "距上次启动仅 " + (now - lastStartMs) + "ms，小于最小间隔 "
                                        + minIntervalMs + "ms",
                                now - startWall);
                    }
                    lastStartMs = now;
                }
                return execute(argv, hardTimeoutMs, startWall);
            } finally {
                lock.release();
            }
        }

        /** 异步+回调入口：HTTP/UI 层应使用此入口，避免同步阻塞命令通道。 */
        public Future<Result> runAsync(final Config cfg, Executor executor,
                                       final Callback callback) {
            FutureTask<Result> task = new FutureTask<Result>(new Callable<Result>() {
                @Override public Result call() {
                    Result r = run(cfg);
                    if (callback != null) {
                        try { callback.onResult(r); } catch (Throwable ignored) { }
                    }
                    return r;
                }
            });
            executor.execute(task);
            return task;
        }

        private Result execute(List<String> argv, long hardTimeoutMs, long startWall) {
            StartedProcess p;
            try {
                p = starter.start(argv);
            } catch (Throwable t) {
                return reject(ST_EXEC_FAILED, "启动 helper 失败: " + t, clock.nowMs() - startWall);
            }
            if (p == null) {
                return reject(ST_EXEC_FAILED, "ProcessStarter 返回空进程", clock.nowMs() - startWall);
            }
            final StreamCollector out = new StreamCollector(p.stdout());
            final StreamCollector err = new StreamCollector(p.stderr());
            out.start();
            err.start();

            boolean finished;
            try {
                finished = p.waitFor(hardTimeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                String killProblem = kill(p);
                out.joinQuietly(200L);
                err.joinQuietly(200L);
                return finish(ST_INTERRUPTED, NO_EXIT_CODE, false,
                        mergeTail(out, err), clock.nowMs() - startWall,
                        "等待 helper 被中断，已尝试终止进程" + (killProblem == null ? "" : "（清理异常: " + killProblem + "）"),
                        killProblem == null ? null
                                : "中断清理进程异常，已尽力 destroy/destroyForcibly；进程/vsomeip 资源可能残留，需检查 ps 并冷却后再试");
            }

            if (!finished) {
                if (p instanceof RemoteResultProcess) {
                    // c11d 只报告了通道侧超时；本端无句柄，无法确认/执行远端终止。
                    // 保持保守结果：不宣称已 destroy/强杀，明确可能残留并提示先 ps 检查。
                    out.joinQuietly(200L);
                    err.joinQuietly(200L);
                    return finish(ST_TIMEOUT, NO_EXIT_CODE, true,
                            mergeTail(out, err), clock.nowMs() - startWall,
                            "超过外部硬超时 " + hardTimeoutMs + "ms；c11d 通道报告超时，本端未执行真实进程终止（无本地句柄，destroy 为空操作）",
                            "c11d 通道已超时返回，但无法确认远端 helper 已退出，可能残留；需立即在设备上检查 ps 并冷却，严禁把本次结果当作强杀成功或已清理");
                }
                // 外部硬超时：先 SIGTERM(destroy)，短暂宽限后 SIGKILL(destroyForcibly)，
                // 绝不依赖 helper 自己的 --timeout-ms（init 死等时它不生效）。
                // [QA] 每步独立 try/catch：任一步抛异常不跳过后续强杀；异常记入 reason/告警，不破坏"返回 Result"契约。
                StringBuilder killProblems = new StringBuilder();
                boolean stopped = false;
                try {
                    p.destroy();
                } catch (Throwable t) {
                    appendProblem(killProblems, "destroy", t);
                }
                if (killProblems.length() == 0) {
                    try {
                        stopped = p.waitFor(FORCE_KILL_GRACE_MS, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    } catch (Throwable t) {
                        appendProblem(killProblems, "waitFor", t);
                    }
                }
                if (!stopped) {
                    try {
                        p.destroyForcibly();
                    } catch (Throwable t) {
                        appendProblem(killProblems, "destroyForcibly", t);
                    }
                }
                out.joinQuietly(200L);
                err.joinQuietly(200L);
                boolean clean = killProblems.length() == 0;
                return finish(ST_TIMEOUT, NO_EXIT_CODE, true,
                        mergeTail(out, err), clock.nowMs() - startWall,
                        "超过外部硬超时 " + hardTimeoutMs + "ms，"
                                + (clean ? "已发起终止并已执行 destroyForcibly 兜底"
                                        : "清理进程异常: " + killProblems),
                        clean ? null
                                : "硬超时清理进程异常，已尽力 destroy/destroyForcibly；进程/vsomeip 资源可能残留，需检查 ps 并冷却后再试");
            }

            int exit;
            try {
                exit = p.exitValue();
            } catch (Throwable t) {
                String cleanupProblem = null;
                try {
                    p.destroyForcibly();
                } catch (Throwable kt) {
                    cleanupProblem = "强杀异常: " + kt;
                }
                out.joinQuietly(200L);
                err.joinQuietly(200L);
                return finish(ST_UNKNOWN, NO_EXIT_CODE, false,
                        mergeTail(out, err), clock.nowMs() - startWall,
                        "无法读取退出码: " + t + (cleanupProblem == null ? "" : "；" + cleanupProblem),
                        cleanupProblem == null ? null : "读取退出码失败后强杀进程异常，进程可能残留，需检查 ps");
            }
            out.joinQuietly(200L);
            err.joinQuietly(200L);
            String status = classifyExit(exit);
            return finish(status, exit, false, mergeTail(out, err),
                    clock.nowMs() - startWall, "helper 退出码 " + exit);
        }

        /** 尽力终止进程；返回清理异常摘要，全部成功或无异常返回 null。 */
        private static String kill(StartedProcess p) {
            StringBuilder problems = new StringBuilder();
            try { p.destroy(); } catch (Throwable t) { appendProblem(problems, "destroy", t); }
            try { p.destroyForcibly(); } catch (Throwable t) { appendProblem(problems, "destroyForcibly", t); }
            return problems.length() == 0 ? null : problems.toString();
        }

        private static void appendProblem(StringBuilder sb, String step, Throwable t) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(step).append(": ").append(t);
        }
    }

    /** 进程内共享守卫的受控执行（未注入 RouteState 时默认拒绝 ROUTE_NOT_READY）。 */
    public static Result run(Config cfg) { return SHARED.run(cfg); }

    /** 进程内共享守卫的异步执行入口。 */
    public static Future<Result> runAsync(Config cfg, Executor executor, Callback callback) {
        return SHARED.runAsync(cfg, executor, callback);
    }

    /** 有界读取子进程输出，避免管道写满导致子进程阻塞。 */
    private static final class StreamCollector extends Thread {
        private static final int CAP = MAX_LOG_TAIL_CHARS * 2;
        private final InputStream in;
        private final StringBuilder sb = new StringBuilder();

        StreamCollector(InputStream in) {
            this.in = in;
            setDaemon(true);
        }

        @Override public void run() {
            if (in == null) return;
            // [QA] 使用 InputStreamReader 累积解码，避免多字节 UTF-8 跨 1024B 边界乱码
            java.io.Reader reader = new java.io.InputStreamReader(in, StandardCharsets.UTF_8);
            char[] buf = new char[1024];
            try {
                int n;
                while ((n = reader.read(buf)) >= 0) {
                    synchronized (sb) {
                        // [QA] 保留最新 CAP 个字符（滚动丢弃头部）；旧实现封顶后直接丢新数据，尾部反而永远看不到失败原因。
                        sb.append(buf, 0, n);
                        int over = sb.length() - CAP;
                        if (over > 0) sb.delete(0, over);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                try { in.close(); } catch (IOException ignored) { }
            }
        }

        String tail() {
            synchronized (sb) {
                String s = sb.toString();
                return s.length() > MAX_LOG_TAIL_CHARS
                        ? s.substring(s.length() - MAX_LOG_TAIL_CHARS) : s;
            }
        }

        void joinQuietly(long ms) {
            try { join(ms); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
    }

    private static String mergeTail(StreamCollector out, StreamCollector err) {
        StringBuilder merged = new StringBuilder();
        String o = out.tail();
        String e = err.tail();
        if (!o.isEmpty()) merged.append("[stdout] ").append(o);
        if (!e.isEmpty()) {
            if (merged.length() > 0) merged.append('\n');
            merged.append("[stderr] ").append(e);
        }
        String s = merged.toString();
        return s.length() > MAX_LOG_TAIL_CHARS
                ? s.substring(s.length() - MAX_LOG_TAIL_CHARS) : s;
    }
}
