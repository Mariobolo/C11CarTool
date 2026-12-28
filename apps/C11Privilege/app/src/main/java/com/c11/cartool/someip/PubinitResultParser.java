package com.c11.cartool.someip;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [rc.16] `/api/someip?native=1`（pubinit helper）结果判定器。纯 Java，无 Android 依赖，可离线 JVM 自测。
 *
 * <h3>为什么不能只看 "notify returned"</h3>
 * <ul>
 *   <li>{@code /sdcard/.c/pubinit.log} 只包含 helper 自己的 printf：banner / calling init / init returned /
 *       add_group OK / add_event OK / start OK / notify returned / === done === / dlopen FAIL / dlsym FAIL。
 *       库内日志（{@code someip is registered}、{@code State is not registered,this notify is failed !!!!}、
 *       {@code Couldn't initialize application}）经 LpLog→__android_log_write 只进 logcat，<b>不会</b>落进 pubinit.log。</li>
 *   <li>{@code notify()} 未注册时先 sleep(1) 再检查，失败只打日志并静默返回 void；helper 随后仍打印
 *       "notify returned" 与 "=== done ==="。因此干净完整的 pubinit.log 最多证明「helper 本地流程跑完」，
 *       不能证明已注册/已发出。</li>
 * </ul>
 *
 * <h3>判定口径</h3>
 * <ol>
 *   <li>日志缺失/为空/旧文件（mtime 早于本次启动，或删除未生效且 mtime+长度与上一份相同）→ 失败，绝不 success。</li>
 *   <li>helper 日志出现已知诊断错误（精确短语）→ 失败，并给出 errorCode。</li>
 *   <li>helper 本地流程不完整（缺任一阶段；或有 notify returned 但无 === done ===）→ 失败/未知。</li>
 *   <li>helper 流程完整 + 本次 logcat 窗口的可信 SOME/IP 库 tag 行（SomeipPub / C11CarSomeIp / vsomeip）
 *       且属于本次记录的 helper PID，出现注册成功标记（someip is registered / Someip registered!）且无已知失败标记
 *       → success=true，registered=true，deliveryKnown=true。其它 tag 行的正文即使含相同短语也不计证据。</li>
 *   <li>helper 流程完整但 logcat 没有成功标记，或 console 证据不可用 → success=false，status=unverified，
 *       deliveryKnown=false，errorCode 说明原因。</li>
 * </ol>
 *
 * <p>success/deliveryKnown 只表示「本机已确认注册且 notify 已执行（无已知失败）」，<b>不是</b>对端送达/生效回执；
 * 上行 UDP 订阅对端是否收到仍需对端回读验证。</p>
 */
public final class PubinitResultParser {
    private PubinitResultParser() { }

    /** 允许的日志文件 mtime 相对本次启动的提前量（文件系统时间戳粒度/时钟抖动容差）。 */
    public static final long STALE_TOLERANCE_MS = 2000L;

    public static final String ST_OK = "ok";
    public static final String ST_MISSING = "missing";
    public static final String ST_EMPTY = "empty";
    public static final String ST_STALE = "stale";
    public static final String ST_HELPER_LOAD_FAILED = "helper_load_failed";
    public static final String ST_INIT_FAILED = "init_failed";
    public static final String ST_NOT_REGISTERED = "not_registered";
    public static final String ST_UNREGISTERED = "unregistered";
    public static final String ST_REGISTRATION_FAILED = "registration_failed";
    public static final String ST_INCOMPLETE = "incomplete";
    public static final String ST_INTERRUPTED = "interrupted";
    public static final String ST_UNVERIFIED = "unverified";

    /** 判定输入。 */
    public static final class Input {
        /** pubinit.log 内容；文件不存在可传 null。 */
        public String helperLog;
        /** 本次抓取的 logcat 文本（/sdcard/.c/pubinit.console.log）；缺失/不可用可传 null/空。 */
        public String consoleLog;
        /** console 读取被有界读取器截断：只是前缀，必须按证据不可用处理。 */
        public boolean consoleLogTruncated;
        /** 本次 helper 的真实 PID（&gt;0 才可归因）；缺失/非法时不得把其它 SomeipPub 进程当日志主体。 */
        public long helperPid;
        /** 本次运行开始的本机时间（ms）；<=0 表示未知（不过滤 logcat 时间窗，不建议）。 */
        public long runStartMs;
        /** pubinit.log 的 mtime（ms）；<=0 表示未知。 */
        public long helperLogMtimeMs;
        /** pubinit.log 的长度（字节）。 */
        public long helperLogLength;
        /** 运行前旧日志在尝试删除后仍存在（删除未生效）。 */
        public boolean previousLogStillPresent;
        public long previousLogMtimeMs;
        public long previousLogLength;
    }

    /** 判定结果（字段直接对应 HTTP JSON 的 success/attempted/notified/registered/deliveryKnown/warnings 等）。 */
    public static final class Result {
        /** 仅当 helper 完整 + 本次 logcat 有注册成功标记 + 无已知失败时为 true。 */
        public boolean success;
        /** helper 本次确实开始执行（日志含 banner/阶段输出/诊断错误）。旧日志、缺失日志为 false。 */
        public boolean attempted;
        /** helper 打印了 "notify returned"（原始事实；失败时也可能为 true，不代表成功）。 */
        public boolean notified;
        /** init→add_group→add_event→start→notify→=== done === 全部按序出现且无已知失败。 */
        public boolean helperCompleted;
        /** 仅 success=true 时为 true（本机注册已确认）。 */
        public boolean registered;
        /** 仅 success=true 时为 true（本机确认注册且 notify 已执行；非对端送达确认）。 */
        public boolean deliveryKnown;
        public String status = "unknown";
        public String errorCode;
        public String error;
        /** "helper_log+logcat" 或 "helper_log"。 */
        public String evidence = "helper_log";
        public boolean consoleCaptured;
        /** "positive" | "negative" | "none" | "unknown"。 */
        public String registrationEvidence = "unknown";
        public final List<String> warnings = new ArrayList<String>();
    }

    private static final String[] HELPER_SEQUENCE = {
            "calling init(", "init returned", "add_group OK", "add_event OK",
            "start OK", "notify returned", "=== done ==="
    };

    // logcat threadtime: "12-26 11:30:01.123  1234  5678 I SomeipPub: someip is registered"
    private static final Pattern LOGCAT_LINE = Pattern.compile(
            "^(\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+\\d+\\s+[VDIWEF]\\s+(.*)$");
    /** threadtime level 之后为 "Tag: message"（tag 可含空格）；无冒号时整段视为 tag、message 为空。 */
    private static final Pattern TAG_COLON = Pattern.compile("^([^:]*?)\\s*:\\s?(.*)$");

    /**
     * [QA] 可信的 SOME/IP 库日志 tag（小写）。注册/路由证据只认这些 tag，不凭正文关键词：
     * 其它进程即使正文含 someip / avc: denied 也不影响结论。仅列已有实车日志证据的 tag
     * （SomeipPub、C11CarSomeIp，测试 fixture 的 vsomeip）；未知 tag 忽略，待实车校准。
     */
    private static final Set<String> SOMEIP_LIB_TAGS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("someippub", "c11carsomeip", "vsomeip")));

    /** 库/helper 的已知失败短语（小写精确匹配；不做裸 "failed"/"error" 子串匹配，避免 value/appName 回显误伤）。 */
    private static final String[] NEG_NOT_REGISTERED = { "state is not registered", "notify is failed" };
    private static final String[] NEG_INIT = { "couldn't initialize application", "could not initialize application" };
    private static final String[] NEG_UNREGISTERED = { "someip is unregistered", "someip unregistered!" };
    // [QA] 仅保留库/路由层专属短语；"could not find"/"avc: denied" 在全系统 logcat 中
    // 可能来自任意进程，必须限定到 someip/vsomeip 标签行（见 isSomeipLibLine）。
    private static final String[] NEG_REG_FAILED = {
            "max_allowed_reconnects_reached", "could not find", "couldn't find",
            "local_client_endpoint::connect: permission denied", "avc: denied"
    };
    private static final String[] POS_REGISTERED = {
            "someip is registered", "someip registered!", "someip registered end!"
    };
    private static final String[] HELPER_LOAD_FAIL = { "dlopen fail", "dlsym fail" };

    public static Result parse(Input in) {
        Result r = new Result();
        if (in == null) {
            r.status = ST_MISSING;
            r.errorCode = "PUBINIT_RESULT_INPUT_MISSING";
            r.error = "内部错误：缺少判定输入";
            return r;
        }
        String log = in.helperLog;
        if (log == null) {
            r.status = ST_MISSING;
            r.errorCode = "PUBINIT_LOG_MISSING";
            r.error = "pubinit.log 不存在（helper 未运行或无法写日志）；本次未确认发出任何内容";
            r.warnings.add("未找到 /sdcard/.c/pubinit.log：特权通道/部署/helper 可能失败，不能视为成功");
            return r;
        }
        if (log.isEmpty()) {
            r.status = ST_MISSING;
            r.errorCode = "PUBINIT_LOG_MISSING";
            r.error = "pubinit.log 为空/不存在（helper 未产生输出）；本次未确认发出任何内容";
            r.warnings.add("pubinit.log 为空：helper 未运行或日志未落盘，不能视为成功");
            return r;
        }
        if (log.trim().isEmpty()) {
            r.status = ST_EMPTY;
            r.errorCode = "PUBINIT_LOG_EMPTY";
            r.error = "pubinit.log 仅有空白字符；本次未确认 helper 执行";
            r.warnings.add("pubinit.log 为空文件：不能视为成功");
            return r;
        }

        // ---- 旧日志 / 过期日志判定 ----
        boolean unchanged = in.previousLogStillPresent && in.helperLogMtimeMs > 0
                && in.helperLogMtimeMs == in.previousLogMtimeMs
                && in.helperLogLength == in.previousLogLength;
        boolean oldByMtime = in.helperLogMtimeMs > 0 && in.runStartMs > 0
                && in.helperLogMtimeMs < in.runStartMs - STALE_TOLERANCE_MS;
        if (unchanged || oldByMtime) {
            r.status = ST_STALE;
            r.errorCode = "PUBINIT_LOG_STALE";
            r.error = "pubinit.log 是旧文件（" + (unchanged ? "删除未生效且 mtime/长度与上一份相同" : "mtime 早于本次启动")
                    + "），不能作为本次结果；本次是否发出未知";
            r.warnings.add("检测到旧 pubinit.log：可能上次日志未被删除；本次结果未知，不可沿用旧日志判成功");
            return r;
        }

        String lower = log.toLowerCase(Locale.ROOT);
        r.attempted = lower.contains("pub_init app=") || lower.contains("calling init(")
                || lower.contains("init returned") || lower.contains("notify returned")
                || lower.contains("=== done ===") || containsAny(lower, HELPER_LOAD_FAIL)
                || containsAny(lower, NEG_INIT) || containsAny(lower, NEG_NOT_REGISTERED);
        r.notified = log.contains("notify returned");
        r.helperCompleted = sequenceComplete(log);

        // ---- 1) helper 自身日志里的已知诊断错误（精确短语） ----
        if (containsAny(lower, HELPER_LOAD_FAIL)) {
            r.helperCompleted = false;
            fail(r, ST_HELPER_LOAD_FAILED, "PUBINIT_HELPER_LOAD_FAILED",
                    "helper 加载 libsomeip.leapmotor.so 或解析符号失败（dlopen/dlsym FAIL）；未发出");
            return r;
        }
        if (containsAny(lower, NEG_NOT_REGISTERED)) {
            r.helperCompleted = false;
            fail(r, ST_NOT_REGISTERED, "PUBINIT_NOT_REGISTERED",
                    "helper 日志含未注册/notify 失败标记：notify 未被执行（库在未注册时静默丢弃）；本次未发出");
            return r;
        }
        if (containsAny(lower, NEG_INIT) || lower.contains("init failed")) {
            r.helperCompleted = false;
            fail(r, ST_INIT_FAILED, "PUBINIT_INIT_FAILED",
                    "vsomeip application 初始化失败（Couldn't initialize application / init failed）；本次未发出");
            return r;
        }

        // ---- 2) 本次 logcat 窗口证据（库内日志只在这里） ----
        r.consoleCaptured = in.consoleLog != null && !in.consoleLog.trim().isEmpty();
        r.evidence = r.consoleCaptured ? "helper_log+logcat" : "helper_log";
        if (in.consoleLogTruncated) {
            r.registrationEvidence = "unknown";
            fail(r, ST_UNVERIFIED, "PUBINIT_CONSOLE_TRUNCATED",
                    "logcat 现场捕获超过读取上限被截断；前缀不能代表完整窗口，注册结果未知，不判成功");
            r.warnings.add("console 日志被截断：不能依据截断前缀判定注册成功或失败，需扩大捕获上限后重试");
            return r;
        }
        if (in.helperPid <= 0) {
            r.registrationEvidence = "unknown";
            fail(r, ST_UNVERIFIED, "PUBINIT_HELPER_PID_UNAVAILABLE",
                    "未取得本次 helper PID；同机其它进程也可能使用 SomeipPub/vsomeip tag，无法把日志归因到本次 helper，不判成功");
            r.warnings.add("缺少本次 helper PID：为避免把无关进程的注册成功/未注册日志误算给本次操作，本次结果按未知处理");
            return r;
        }
        String expectedPid = String.valueOf(in.helperPid);
        boolean pos = false;
        String negFault = null;
        if (r.consoleCaptured) {
            List<String[]> entries = windowEntries(in.consoleLog, in.runStartMs);
            boolean negReg = false, negInit = false, negUnreg = false, negFailed = false;
            for (String[] entry : entries) {
                // entry[0]=tag 原文, entry[1]=message 小写, entry[2]=整行小写, entry[3]=pid
                // 只采信本次 helper 进程的日志。同机 com.lp.carvoice 也以 SomeipPub tag
                // 打印 "someip is unregistered"，不能把它当成本次 helper 掉线。
                if (!expectedPid.equals(entry[3])) continue;
                String tagLower = entry[0].trim().toLowerCase(Locale.ROOT);
                if (!SOMEIP_LIB_TAGS.contains(tagLower)) continue;
                String msg = entry[1];
                if (containsAny(msg, POS_REGISTERED)) pos = true;
                if (containsAny(msg, NEG_NOT_REGISTERED)) negReg = true;
                if (containsAny(msg, NEG_INIT)) negInit = true;
                if (containsAny(msg, NEG_UNREGISTERED)) negUnreg = true;
                if (containsAny(msg, NEG_REG_FAILED)) negFailed = true;
            }
            // 负向优先于正向：先注册成功、随后掉线/未注册，同样判失败。
            if (negReg) negFault = ST_NOT_REGISTERED;
            else if (negInit) negFault = ST_INIT_FAILED;
            else if (negUnreg) negFault = ST_UNREGISTERED;
            else if (negFailed) negFault = ST_REGISTRATION_FAILED;
            r.registrationEvidence = negFault != null ? "negative" : (pos ? "positive" : "none");
        } else {
            r.registrationEvidence = "unknown";
        }

        if (negFault != null) {
            r.helperCompleted = false;
            if (ST_NOT_REGISTERED.equals(negFault)) {
                fail(r, ST_NOT_REGISTERED, "PUBINIT_NOT_REGISTERED",
                        "logcat 本次窗口出现未注册/notify 失败标记（State is not registered / notify is failed）："
                                + "notify 已被库静默丢弃；本次未发出");
            } else if (ST_INIT_FAILED.equals(negFault)) {
                fail(r, ST_INIT_FAILED, "PUBINIT_INIT_FAILED",
                        "logcat 本次窗口显示 vsomeip application 初始化失败（Couldn't initialize application）；本次未发出");
            } else if (ST_UNREGISTERED.equals(negFault)) {
                fail(r, ST_UNREGISTERED, "PUBINIT_UNREGISTERED",
                        "logcat 本次窗口显示服务已 unregistered（掉线/被顶替）；本次不能判成功");
            } else {
                fail(r, ST_REGISTRATION_FAILED, "PUBINIT_REGISTRATION_FAILED",
                        "logcat 本次窗口出现注册/路由失败标记（如 max_allowed_reconnects_reached / Could not find / "
                                + "Permission denied）；本次未确认注册");
            }
            if (!r.notified) r.attempted = r.attempted && !isBlankLog(log);
            return r;
        }

        // ---- 3) helper 本地流程完整性 ----
        boolean interrupted = r.notified && !lower.contains("=== done ===");
        if (!r.helperCompleted) {
            if (interrupted) {
                fail(r, ST_INTERRUPTED, "PUBINIT_NOTIFY_INTERRUPTED",
                        "helper 已打印 notify returned 但未完成收尾（缺 === done ===）：进程疑似超时/被杀，"
                                + "是否已发出未知，不判成功");
            } else {
                fail(r, ST_INCOMPLETE, "PUBINIT_HELPER_INCOMPLETE",
                        "helper 日志不完整（init→add_group→add_event→start→notify→done 阶段缺失或乱序）："
                                + "可能中途失败/被杀/日志被截断，本次结果未知");
            }
            return r;
        }

        // ---- 4) helper 完整：必须有本次 logcat 的正向注册证据 ----
        if (!r.consoleCaptured) {
            fail(r, ST_UNVERIFIED, "PUBINIT_CONSOLE_UNAVAILABLE",
                    "helper 本地流程完整，但本次无法读取 logcat 注册证据（console 日志缺失/为空）："
                            + "无法区分已注册发出与未注册被静默丢弃，结果未知，不判成功");
            r.warnings.add("pubinit.log 只含 helper 自身输出，不含库内注册/丢包日志；本次 logcat 证据不可用");
            r.warnings.add(RELIABILITY_WARNING);
            return r;
        }
        if (!pos) {
            fail(r, ST_UNVERIFIED, "PUBINIT_REGISTRATION_UNVERIFIED",
                    "helper 本地流程完整，但本次 logcat 窗口未见注册成功标记（someip is registered / Someip registered!）："
                            + "notify 可能已被静默丢弃（启动后仅 0.5s 即 notify）或日志不可见，结果未知，不判成功");
            r.warnings.add("helper 完成不等于已注册：库在 registered=0 时会 sleep(1) 后静默丢弃 notify，但 helper 仍打印 notify returned");
            r.warnings.add(RELIABILITY_WARNING);
            return r;
        }

        // ---- 5) 真成功：helper 完整 + 本次 logcat 注册成功 + 无已知失败 ----
        r.success = true;
        r.registered = true;
        r.deliveryKnown = true;
        r.status = ST_OK;
        r.errorCode = null;
        r.error = null;
        r.warnings.add(RELIABILITY_WARNING);
        r.warnings.add("success/deliveryKnown 仅表示本次本机已注册且 notify 已执行（无已知失败），"
                + "不是对端送达/业务生效回执；请以对端回读为准");
        return r;
    }

    /**
     * [QA] 历史启发式已移除：正文出现 someip/vsomeip/pubinit 等词不代表来自库进程。
     * 现由 {@link #SOMEIP_LIB_TAGS} 按 threadtime tag 精确限定；helper 自身日志的诊断仍走 §1。
     */

    private static final String RELIABILITY_WARNING =
            "pubinit 硬编码 someip_info.reliability=1（库内部 TCP/RELIABLE 分支），不是 Java reliability=1 的 UDP 映射；"
                    + "仅 UDP 订阅的对端可能收不到，需对端回读确认";

    private static void fail(Result r, String status, String code, String error) {
        r.success = false;
        r.registered = false;
        r.deliveryKnown = false;
        r.status = status;
        r.errorCode = code;
        r.error = error;
        r.warnings.add(error);
    }

    private static boolean isBlankLog(String log) {
        return log == null || log.trim().isEmpty();
    }

    private static boolean containsAny(String lower, String[] needles) {
        for (String n : needles) {
            if (lower.contains(n)) return true;
        }
        return false;
    }

    /** 要求各阶段按序出现（逐段向后 indexOf）。 */
    public static boolean sequenceComplete(String log) {
        int from = 0;
        for (String marker : HELPER_SEQUENCE) {
            int at = log.indexOf(marker, from);
            if (at < 0) return false;
            from = at + marker.length();
        }
        return true;
    }

    /**
     * 取本次运行时间窗内的 logcat 行（仅 threadtime 格式、时间 >= runStartMs-1500ms），返回小写文本。
     * runStartMs<=0 时不过滤时间，仅做格式解析。
     */
    public static List<String> windowLines(String consoleLog, long runStartMs) {
        List<String> out = new ArrayList<String>();
        for (String[] e : windowEntries(consoleLog, runStartMs)) out.add(e[2]);
        return out;
    }

    /** 解析 threadtime 窗口行：[tag 原文, message 小写, 整行小写, pid]；非 threadtime / 窗外行忽略。 */
    private static List<String[]> windowEntries(String consoleLog, long runStartMs) {
        List<String[]> out = new ArrayList<String[]>();
        if (consoleLog == null) return out;
        String lowerBound = null;
        if (runStartMs > 0) {
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
            f.setTimeZone(TimeZone.getDefault());
            lowerBound = f.format(new Date(runStartMs - 1500L));
        }
        String[] lines = consoleLog.split("\\r?\\n");
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            Matcher m = LOGCAT_LINE.matcher(line);
            if (!m.matches()) continue;
            String ts = m.group(1) + " " + m.group(2);
            if (lowerBound != null && ts.compareTo(lowerBound) < 0) continue;
            String rest = m.group(4);
            Matcher tm = TAG_COLON.matcher(rest);
            String tag;
            String msg;
            if (tm.matches()) {
                tag = tm.group(1).trim();
                msg = tm.group(2);
            } else {
                tag = rest.trim();
                msg = "";
            }
            out.add(new String[] { tag, msg.toLowerCase(Locale.ROOT), line.toLowerCase(Locale.ROOT), m.group(3) });
        }
        return out;
    }
}
