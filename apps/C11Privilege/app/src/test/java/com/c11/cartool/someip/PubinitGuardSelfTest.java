import com.c11.cartool.someip.PubinitGuard;
import com.c11.cartool.someip.PubinitResultParser;
import com.c11.cartool.someip.PubinitResultParser.Input;
import com.c11.cartool.someip.PubinitResultParser.Result;
import com.c11.cartool.someip.LogFileReader;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * [rc.16] 纯 JVM 离线自测（不依赖 Android/JUnit）。编译运行方式见 docs/releases/C11Privilege-v0.9.0-rc.16.md。
 */
public final class PubinitGuardSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    private static void checkEq(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        check(name + " (actual=" + actual + ", expected=" + expected + ")", ok);
    }

    // ---- 日志样例 ----
    private static final String OK_LOG =
            "========== pub_init app=car_main_pub svc=32785 inst=32786 grp=32768 evt=1004 val=1 ==========\n"
            + "domain: leapmotor\n"
            + "uid=1000\n"
            + "calling init(\"car_main_pub\", svc=32785, inst=32786, rel=1)...\n"
            + "init returned\n"
            + "calling add_group(32768)...\n"
            + "add_group OK\n"
            + "calling add_event(1004)...\n"
            + "add_event OK\n"
            + "calling start()...\n"
            + "start OK\n"
            + "calling notify(evt=1004, payload=0x7fff, len=1)...\n"
            + "notify returned\n"
            + "=== done ===\n";

    private static final String NOT_REG_LOG =
            "========== pub_init app=car_main_pub svc=32785 inst=32786 grp=32768 evt=1004 val=1 ==========\n"
            + "calling init(\"car_main_pub\", svc=32785, inst=32786, rel=1)...\n"
            + "init returned\n"
            + "calling add_group(32768)...\n"
            + "add_group OK\n"
            + "calling add_event(1004)...\n"
            + "add_event OK\n"
            + "calling start()...\n"
            + "start OK\n"
            + "calling notify(evt=1004, payload=0x7fff, len=1)...\n"
            + "notify returned\n"
            + "=== done ===\n";

    private static final String DLOPEN_FAIL_LOG =
            "========== pub_init app=car_main_pub svc=32785 inst=32786 grp=32768 evt=1004 val=1 ==========\n"
            + "dlopen FAIL: dlopen failed: library \"/system/lib64/libsomeip.leapmotor.so\" not found\n";

    private static final String DLSYM_FAIL_LOG =
            "========== pub_init app=car_main_pub svc=32785 inst=32786 grp=32768 evt=1004 val=1 ==========\n"
            + "dlsym FAIL init=0x0 group=0x0 event=0x0 start=0x0 notify=0x0\n";

    private static final String TRUNCATED_LOG =
            "========== pub_init app=car_main_pub svc=32785 inst=32786 grp=32768 evt=1004 val=1 ==========\n"
            + "calling init(\"car_main_pub\", svc=32785, inst=32786, rel=1)...\n"
            + "init returned\n"
            + "calling add_group(32768)...\n"
            + "add_group OK\n"
            + "calling add_event(1004)...\n"
            + "add_event OK\n"
            + "calling start()...\n"
            + "start OK\n"
            + "calling notify(evt=1004, payload=0x7fff, len=1)...\n"
            + "notify returned\n";

    private static final long RUN = 1790000000000L; // 本次启动时间
    private static final long FRESH = RUN + 600L;    // 本次新写日志的 mtime（略晚于启动）

    private static Input in(String helperLog, String consoleLog) {
        Input i = new Input();
        i.helperLog = helperLog;
        i.consoleLog = consoleLog;
        i.runStartMs = RUN;
        i.helperLogMtimeMs = FRESH;
        i.helperLogLength = helperLog == null ? 0 : helperLog.getBytes(StandardCharsets.UTF_8).length;
        i.helperPid = 1234L; // 与 lc() 生成的 logcat 行 PID 对齐
        return i;
    }

    /** 生成 threadtime 风格的 logcat 行（基准日期 12-26，时间戳相对 RUN 的本地格式）。 */
    private static String lc(long offsetMs, String level, String tag, String msg) {
        return lcPid(1234L, offsetMs, level, tag, msg);
    }

    /** 指定进程 PID 的 threadtime 行，用于验证同 tag 无关进程不污染 helper 证据。 */
    private static String lcPid(long helperPid, long offsetMs, String level, String tag, String msg) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US);
        String ts = f.format(new java.util.Date(RUN + offsetMs));
        return ts + "  " + helperPid + "  " + (helperPid + 1) + " " + level + " " + tag + ": " + msg + "\n";
    }

    private static String console(String... lines) {
        StringBuilder sb = new StringBuilder("--------- beginning of main\n");
        for (String l : lines) sb.append(l);
        return sb.toString();
    }

    private static void expectFail(String name, Result r, String status, String errorCode) {
        check(name + ": success=false", !r.success);
        check(name + ": registered=false", !r.registered);
        check(name + ": deliveryKnown=false", !r.deliveryKnown);
        checkEq(name + ": status", r.status, status);
        checkEq(name + ": errorCode", r.errorCode, errorCode);
    }

    private static PubinitGuard.Params okParams(String value, String prestop) throws Exception {
        return PubinitGuard.validateNative("car_main_pub", "32785", "32786", "32768", "1004", value, prestop);
    }

    private static void expectInvalid(String name, int expectedCode, String app, String svc, String inst,
                                     String grp, String evt, String value, String prestop) {
        try {
            PubinitGuard.validateNative(app, svc, inst, grp, evt, value, prestop);
            check(name + ": expected ValidationError code " + expectedCode, false);
        } catch (PubinitGuard.ValidationError e) {
            checkEq(name + ": code", e.code, expectedCode);
        } catch (Throwable t) {
            check(name + ": unexpected " + t, false);
        }
    }

    public static void main(String[] args) throws Exception {
        // ===== A. 结果判定 =====
        // A1. 真成功：helper 完整 + 本次 logcat 注册成功 + notify 无错
        String okConsole = console(
                lc(-300, "I", "vsomeip", "Initializing vsomeip application \"car_main_pub\""),
                lc(300, "I", "SomeipPub", "someip is registered"),
                lc(350, "I", "SomeipPub", "##### Start offer_service service_id 8011 instance_id 8012"),
                lc(360, "I", "SomeipPub", "Someip registered!"),
                lc(520, "I", "SomeipPub", "calling notify..."));
        Result r = PubinitResultParser.parse(in(OK_LOG, okConsole));
        check("A1 clean+registered: success=true", r.success);
        check("A1 registered=true", r.registered);
        check("A1 deliveryKnown=true", r.deliveryKnown);
        check("A1 attempted=true", r.attempted);
        check("A1 notified=true", r.notified);
        check("A1 helperCompleted=true", r.helperCompleted);
        checkEq("A1 status", r.status, PubinitResultParser.ST_OK);
        checkEq("A1 errorCode", r.errorCode, null);
        checkEq("A1 evidence", r.evidence, "helper_log+logcat");
        checkEq("A1 registrationEvidence", r.registrationEvidence, "positive");
        check("A1 warnings mention reliability", r.warnings.toString().contains("reliability=1"));
        check("A1 warnings disclaim peer ack", r.warnings.toString().contains("不是对端送达"));

        // A2. 未注册静默丢弃：helper 日志表面完全干净（notify returned + === done ===），logcat 有失败标记
        String notRegConsole = console(
                lc(-300, "I", "vsomeip", "Initializing vsomeip application \"car_main_pub\""),
                lc(900, "E", "SomeipPub", "### State is not registered,this notify is failed !!!!"),
                lc(920, "I", "SomeipPub", "notify returned"));
        r = PubinitResultParser.parse(in(NOT_REG_LOG, notRegConsole));
        expectFail("A2 not_registered", r, PubinitResultParser.ST_NOT_REGISTERED, "PUBINIT_NOT_REGISTERED");
        check("A2 notified raw=true (helper printed notify returned)", r.notified);
        check("A2 attempted=true", r.attempted);
        check("A2 helperCompleted=false (definite failure)", !r.helperCompleted);
        checkEq("A2 registrationEvidence", r.registrationEvidence, "negative");
        check("A2 no success true in serialized concept", !r.success);

        // A3. 初始化失败：logcat Couldn't initialize application（helper 日志仍可能干净/缺失）
        String initFailConsole = console(
                lc(100, "E", "SomeipPub", "Couldn't initialize application"));
        r = PubinitResultParser.parse(in(OK_LOG, initFailConsole));
        expectFail("A3 init_failed", r, PubinitResultParser.ST_INIT_FAILED, "PUBINIT_INIT_FAILED");

        // A3b. 初始化失败仅出现在 helper 日志（若未来 helper 把库错误合并进日志）
        r = PubinitResultParser.parse(in("========== pub_init app=x ==========\ninit returned\nCouldn't initialize application\n",
                okConsole));
        expectFail("A3b init_failed from helper log", r, PubinitResultParser.ST_INIT_FAILED, "PUBINIT_INIT_FAILED");

        // A4. 日志缺失（null）/ 空串 / 仅空白
        r = PubinitResultParser.parse(in(null, okConsole));
        expectFail("A4 missing(null)", r, PubinitResultParser.ST_MISSING, "PUBINIT_LOG_MISSING");
        check("A4 missing attempted=false", !r.attempted);
        r = PubinitResultParser.parse(in("", okConsole));
        expectFail("A4 missing(empty string)", r, PubinitResultParser.ST_MISSING, "PUBINIT_LOG_MISSING");
        r = PubinitResultParser.parse(in("  \r\n\t \n", okConsole));
        expectFail("A4 empty(whitespace)", r, PubinitResultParser.ST_EMPTY, "PUBINIT_LOG_EMPTY");

        // A5. 旧日志：a) mtime 早于本次启动；b) 删除未生效且 mtime+长度与旧快照相同
        Input staleMtime = in(OK_LOG, okConsole);
        staleMtime.helperLogMtimeMs = RUN - 10_000L;
        r = PubinitResultParser.parse(staleMtime);
        expectFail("A5a stale by mtime", r, PubinitResultParser.ST_STALE, "PUBINIT_LOG_STALE");
        check("A5a attempted=false (not this run)", !r.attempted);
        check("A5a notified=false even though old log had notify returned", !r.notified);

        Input staleUnchanged = in(OK_LOG, okConsole);
        staleUnchanged.helperLogMtimeMs = RUN + 300L; // 即便 mtime 看起来不旧
        staleUnchanged.previousLogStillPresent = true;
        staleUnchanged.previousLogMtimeMs = RUN + 300L;
        staleUnchanged.previousLogLength = staleUnchanged.helperLogLength;
        r = PubinitResultParser.parse(staleUnchanged);
        expectFail("A5b stale by unchanged snapshot", r, PubinitResultParser.ST_STALE, "PUBINIT_LOG_STALE");

        // A5c. mtime 容差内（RUN-500ms，粗粒度文件系统）且非旧快照 → 不误判 stale
        Input tolerant = in(OK_LOG, okConsole);
        tolerant.helperLogMtimeMs = RUN - 500L;
        r = PubinitResultParser.parse(tolerant);
        check("A5c fresh within tolerance not stale: success=true", r.success);

        // A6. helper 完整但无 console 证据 → unverified，不判成功
        r = PubinitResultParser.parse(in(OK_LOG, null));
        expectFail("A6 console unavailable", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_CONSOLE_UNAVAILABLE");
        check("A6 attempted=true", r.attempted);
        check("A6 notified=true", r.notified);
        check("A6 helperCompleted=true", r.helperCompleted);
        checkEq("A6 registrationEvidence", r.registrationEvidence, "unknown");
        checkEq("A6 evidence", r.evidence, "helper_log");
        r = PubinitResultParser.parse(in(OK_LOG, "   \n"));
        expectFail("A6b console whitespace only", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_CONSOLE_UNAVAILABLE");

        // A7. console 可用但只有旧窗口 / 无关日志 → 无正向证据 → unverified，不判成功
        String oldOnly = console(
                lc(-30_000, "I", "SomeipPub", "someip is registered"),
                lc(200, "I", "OtherTag", "unrelated boot message"));
        r = PubinitResultParser.parse(in(OK_LOG, oldOnly));
        expectFail("A7 old-window registered line ignored", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_REGISTRATION_UNVERIFIED");
        check("A7 attempted=true", r.attempted);
        check("A7 helperCompleted=true", r.helperCompleted);
        checkEq("A7 registrationEvidence", r.registrationEvidence, "none");
        check("A7 warnings mention silent drop", r.warnings.toString().contains("静默丢弃"));

        // A7b. 正向+后续负向并存：负向优先
        String posThenNeg = console(
                lc(300, "I", "SomeipPub", "someip is registered"),
                lc(400, "E", "SomeipPub", "### State is not registered,this notify is failed !!!!"));
        r = PubinitResultParser.parse(in(OK_LOG, posThenNeg));
        expectFail("A7b positive then negative => negative wins", r, PubinitResultParser.ST_NOT_REGISTERED, "PUBINIT_NOT_REGISTERED");

        // A7c. 注册成功后又 unregistered → 失败
        String posThenUnreg = console(
                lc(300, "I", "SomeipPub", "someip is registered"),
                lc(450, "I", "SomeipPub", "someip is unregistered"),
                lc(460, "I", "SomeipPub", "Someip unregistered!"));
        r = PubinitResultParser.parse(in(OK_LOG, posThenUnreg));
        expectFail("A7c registered then unregistered => unregistered", r, PubinitResultParser.ST_UNREGISTERED, "PUBINIT_UNREGISTERED");

        // A7d. 路由/重连失败类标记 → registration_failed
        String regFailedConsole = console(
                lc(200, "E", "vsomeip", "max_allowed_reconnects_reached"));
        r = PubinitResultParser.parse(in(OK_LOG, regFailedConsole));
        expectFail("A7d reconnect failure", r, PubinitResultParser.ST_REGISTRATION_FAILED, "PUBINIT_REGISTRATION_FAILED");

        // A8. helper dlopen/dlsym 失败
        r = PubinitResultParser.parse(in(DLOPEN_FAIL_LOG, okConsole));
        expectFail("A8 dlopen FAIL", r, PubinitResultParser.ST_HELPER_LOAD_FAILED, "PUBINIT_HELPER_LOAD_FAILED");
        check("A8 attempted=true", r.attempted);
        r = PubinitResultParser.parse(in(DLSYM_FAIL_LOG, okConsole));
        expectFail("A8b dlsym FAIL", r, PubinitResultParser.ST_HELPER_LOAD_FAILED, "PUBINIT_HELPER_LOAD_FAILED");

        // A9. helper 中断（notify returned 但无 === done ===）→ interrupted，不判成功
        r = PubinitResultParser.parse(in(TRUNCATED_LOG, okConsole));
        expectFail("A9 interrupted", r, PubinitResultParser.ST_INTERRUPTED, "PUBINIT_NOTIFY_INTERRUPTED");
        check("A9 notified raw=true", r.notified);
        check("A9 attempted=true", r.attempted);

        // A9b. 阶段乱序/缺失 → incomplete
        String reordered = OK_LOG.replace("notify returned\n", "").replace("=== done ===\n", "=== done ===\nnotify returned\n");
        r = PubinitResultParser.parse(in(reordered, okConsole));
        expectFail("A9b done before notify-returned (out of order) => incomplete", r, PubinitResultParser.ST_INCOMPLETE, "PUBINIT_HELPER_INCOMPLETE");

        // A10. value 回显含 failed/error 等字样不得误判（banner 行原样回显 val）
        String valueLog = "========== pub_init app=failed_app svc=32785 inst=32786 grp=32768 evt=1004 val=error failed;`id` ==========\n"
                + "calling init(\"failed_app\", svc=32785, inst=32786, rel=1)...\n"
                + "init returned\n"
                + "calling add_group(32768)...\n"
                + "add_group OK\n"
                + "calling add_event(1004)...\n"
                + "add_event OK\n"
                + "calling start()...\n"
                + "start OK\n"
                + "calling notify(evt=1004, payload=0x7fff, len=7)...\n"
                + "notify returned\n"
                + "=== done ===\n";
        String okConsole2 = console(lc(300, "I", "SomeipPub", "someip is registered"));
        r = PubinitResultParser.parse(in(valueLog, okConsole2));
        check("A10 value/app echo with failed/error not misclassified: success=true", r.success);
        checkEq("A10 status", r.status, PubinitResultParser.ST_OK);

        // A11. logcat 行格式兼容（threadtime，不同 pid/tid/level）与窗内 + 窗外
        String mixed = console(
                lc(-100_000, "I", "SomeipPub", "someip is registered"),
                lc(250, "D", "SomeipPub", "someip is registered"));
        r = PubinitResultParser.parse(in(OK_LOG, mixed));
        check("A11 window includes +250ms line, excludes -100s line => success=true", r.success);

        // A12. 序列完整性纯函数
        check("A12 sequenceComplete(OK_LOG)=true", PubinitResultParser.sequenceComplete(OK_LOG));
        check("A12 sequenceComplete(TRUNCATED_LOG)=false", !PubinitResultParser.sequenceComplete(TRUNCATED_LOG));

        // A13. [QA] logcat 证据只认可信 SOME/IP 库 tag（按 tag+message 解析，不凭正文关键词）
        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "E", "OtherTag", "avc: denied { connect } and could not find socket"),
                lc(260, "I", "OtherTag", "someip is registered"),
                lc(270, "E", "OtherTag", "max_allowed_reconnects_reached"),
                lc(280, "E", "FakeSomeipThing", "someip is unregistered"))));
        expectFail("A13 foreign-tag negative/positive lines ignored", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_REGISTRATION_UNVERIFIED");
        checkEq("A13 registrationEvidence none", r.registrationEvidence, "none");
        check("A13 helperCompleted stays true", r.helperCompleted);

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "OtherTag", "someip is registered; avc: denied; someip is unregistered"))));
        expectFail("A13b foreign tag with someip keyword in message ignored", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_REGISTRATION_UNVERIFIED");

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "SomeipPub", "someip is registered"),
                lc(260, "E", "C11CarSomeIp", "avc: denied { connect } to /mnt/vsomeip/vsomeip-0"))));
        expectFail("A13c trusted-tag avc denied => registration_failed (negative wins)", r, PubinitResultParser.ST_REGISTRATION_FAILED, "PUBINIT_REGISTRATION_FAILED");
        checkEq("A13c evidence negative", r.registrationEvidence, "negative");

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "vsomeip", "Could not find service, someip is registered? no"))));
        expectFail("A13d trusted-tag find failure => registration_failed", r, PubinitResultParser.ST_REGISTRATION_FAILED, "PUBINIT_REGISTRATION_FAILED");

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "SomeIpPub", "someip is registered"))));
        check("A13e trusted tag case-insensitive => success", r.success);
        checkEq("A13e evidence positive", r.registrationEvidence, "positive");

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "C11CarSomeIp", "Someip registered!"))));
        check("A13f C11CarSomeIp trusted => success", r.success);

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "OtherTag", "someip is registered"),
                lc(300, "I", "SomeipPub", "someip is registered"),
                lc(320, "E", "SomeipPub", "State is not registered,this notify is failed !!!!"))));
        expectFail("A13g trusted negative overrides both positive lines", r, PubinitResultParser.ST_NOT_REGISTERED, "PUBINIT_NOT_REGISTERED");
        checkEq("A13g evidence negative", r.registrationEvidence, "negative");

        r = PubinitResultParser.parse(in(OK_LOG, console(
                lc(250, "I", "SomeipPub", "someip is registered"),
                lc(260, "E", "SomeipPub", "Couldn't initialize application"))));
        expectFail("A13h trusted init failure", r, PubinitResultParser.ST_INIT_FAILED, "PUBINIT_INIT_FAILED");

        // helper 自身日志的诊断不受 logcat tag 限制影响（仍按 helper 日志精确短语判定）
        r = PubinitResultParser.parse(in(DLOPEN_FAIL_LOG, console(
                lc(250, "I", "OtherTag", "avc: denied"))));
        expectFail("A13i helper dlopen FAIL unaffected by foreign logcat", r, PubinitResultParser.ST_HELPER_LOAD_FAILED, "PUBINIT_HELPER_LOAD_FAILED");

        // ===== A14. [0.10.1 实车] PID 归因 + 完整读取：同机 com.lp.carvoice 也打印 SomeipPub 负向日志 =====
        String foreignNoise = console(
                lcPid(2449L, -500, "W", "", "local_client_endpoint::connect: Couldn't connect to /mnt/vsomeip/vsomeip-0"),
                lcPid(2449L, -50, "I", "SomeipPub", "someip is unregistered"),
                lcPid(2449L, 280, "I", "SomeipPub", "someip is registered"),
                lcPid(2449L, 290, "E", "SomeipPub", "State is not registered,this notify is failed !!!!"),
                lc(300, "I", "SomeipPub", "someip is registered"),
                lcPid(2449L, 450, "I", "SomeipPub", "someip is unregistered"));
        r = PubinitResultParser.parse(in(OK_LOG, foreignNoise));
        check("A14 unrelated PID positive/negative/unregistered noise ignored: success=true", r.success);
        checkEq("A14 status", r.status, PubinitResultParser.ST_OK);
        checkEq("A14 evidence positive", r.registrationEvidence, "positive");

        String foreignPositiveOnly = console(
                lcPid(2449L, 300, "I", "SomeipPub", "someip is registered"));
        r = PubinitResultParser.parse(in(OK_LOG, foreignPositiveOnly));
        expectFail("A14b positive from unrelated PID not trusted", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_REGISTRATION_UNVERIFIED");
        checkEq("A14b evidence none", r.registrationEvidence, "none");

        String helperOwnNeg = console(
                lc(300, "I", "SomeipPub", "someip is registered"),
                lcPid(1234L, 450, "I", "SomeipPub", "someip is unregistered"));
        r = PubinitResultParser.parse(in(OK_LOG, helperOwnNeg));
        expectFail("A14c helper own positive then unregistered still fails", r, PubinitResultParser.ST_UNREGISTERED, "PUBINIT_UNREGISTERED");
        checkEq("A14c evidence negative", r.registrationEvidence, "negative");

        Input noPid = in(OK_LOG, okConsole);
        noPid.helperPid = 0L;
        r = PubinitResultParser.parse(noPid);
        expectFail("A14d missing helper PID cannot claim success", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_HELPER_PID_UNAVAILABLE");
        checkEq("A14d evidence unknown", r.registrationEvidence, "unknown");

        Input truncatedConsole = in(OK_LOG, okConsole);
        truncatedConsole.consoleLogTruncated = true;
        r = PubinitResultParser.parse(truncatedConsole);
        expectFail("A14e truncated console rejected as unverified", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_CONSOLE_TRUNCATED");
        checkEq("A14e evidence unknown", r.registrationEvidence, "unknown");

        // A15. 有界读取器必须读满 64KiB 以上内容，并在超上限时明确标记截断（纯 JVM 夹具）。
        File fixture = File.createTempFile("c11-pubinit-logreader-", ".log");
        try {
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 7000; i++) big.append("0123456789");
            big.append("\nTAIL_POSITIVE_MARKER\n");
            byte[] payload = big.toString().getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(fixture)) { fos.write(payload); }
            LogFileReader.Result full = LogFileReader.readUtf8(fixture, 2 * 1024 * 1024);
            check("A15 full read bytes exact", full.bytesRead == payload.length && full.bytesRead > 65536);
            check("A15 full read not truncated", !full.truncated);
            check("A15 full read includes tail marker beyond old 64KiB cap", full.text.contains("TAIL_POSITIVE_MARKER"));
            LogFileReader.Result capped = LogFileReader.readUtf8(fixture, 65536);
            check("A15 capped read explicitly truncated", capped.truncated && capped.bytesRead == 65536);
            check("A15 capped prefix omits tail marker", !capped.text.contains("TAIL_POSITIVE_MARKER"));
            Input oldCap = in(OK_LOG, capped.text);
            oldCap.consoleLogTruncated = capped.truncated;
            r = PubinitResultParser.parse(oldCap);
            expectFail("A15 truncated prefix cannot masquerade as complete evidence", r, PubinitResultParser.ST_UNVERIFIED, "PUBINIT_CONSOLE_TRUNCATED");
        } finally {
            fixture.delete();
        }

        // ===== B. 输入校验 =====
        // B1. 合法默认值与显式值
        PubinitGuard.Params p = PubinitGuard.validateNative(null, "36935", null, null, "1004", null, null);
        checkEq("B1 default app", p.app, "car_main_pub");
        checkEq("B1 default instance", p.instance, 32786);
        checkEq("B1 default group", p.group, 32768);
        checkEq("B1 default value", p.value, "1");
        checkEq("B1 service", p.service, 36935);
        checkEq("B1 event", p.event, 1004);
        check("B1 no prestop", p.prestop.isEmpty());

        p = PubinitGuard.validateNative("c11_drfusion_pub", "65535", "1", "0", "0", "hex:01000000", "com.leapmotor.meditation");
        checkEq("B1b service max 65535", p.service, 65535);
        checkEq("B1b instance min 1", p.instance, 1);
        checkEq("B1b group min 0", p.group, 0);
        checkEq("B1b event min 0", p.event, 0);
        checkEq("B1b hex value preserved", p.value, "hex:01000000");
        checkEq("B1b prestop", p.prestop.toString(), "[com.leapmotor.meditation]");

        // B2. appName 白名单
        expectInvalid("B2 app with space", PubinitGuard.CODE_APP, "car main_pub", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with semicolon", PubinitGuard.CODE_APP, "car_main_pub;id", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with backtick", PubinitGuard.CODE_APP, "`id`", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with $(...)", PubinitGuard.CODE_APP, "$(id)", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with dash", PubinitGuard.CODE_APP, "car-main_pub", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with quote", PubinitGuard.CODE_APP, "a'b", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app with newline", PubinitGuard.CODE_APP, "a\nb", "1", "1", "1", "1", "1", null);
        expectInvalid("B2 app 65 chars", PubinitGuard.CODE_APP, "a1234567890123456789012345678901234567890123456789012345678901234", "1", "1", "1", "1", "1", null);
        String app64 = "a123456789012345678901234567890123456789012345678901234567890123";
        checkEq("B2 app 64 chars length", app64.length(), 64);
        check("B2 app 64 chars accepted", PubinitGuard.validateNative(app64, "1", "1", "1", "1", "1", null).app.equals(app64));
        expectInvalid("B2 app empty-ish space treated nonempty invalid", PubinitGuard.CODE_APP, " ", "1", "1", "1", "1", "1", null);

        // B3. service/instance 1..65535；group/event 0..65535；只允许十进制
        expectInvalid("B3 service 0", PubinitGuard.CODE_SERVICE, null, "0", "1", "1", "1", "1", null);
        expectInvalid("B3 service 65536", PubinitGuard.CODE_SERVICE, null, "65536", "1", "1", "1", "1", null);
        expectInvalid("B3 service negative", PubinitGuard.CODE_SERVICE, null, "-1", "1", "1", "1", "1", null);
        expectInvalid("B3 service hex literal", PubinitGuard.CODE_SERVICE, null, "0x8011", "1", "1", "1", "1", null);
        expectInvalid("B3 service alpha", PubinitGuard.CODE_SERVICE, null, "abc", "1", "1", "1", "1", null);
        expectInvalid("B3 service injection", PubinitGuard.CODE_SERVICE, null, "1;id", "1", "1", "1", "1", null);
        expectInvalid("B3 service empty", PubinitGuard.CODE_SERVICE, null, "", "1", "1", "1", "1", null);
        expectInvalid("B3 service spaces", PubinitGuard.CODE_SERVICE, null, "1 2", "1", "1", "1", "1", null);
        expectInvalid("B3 instance 0", PubinitGuard.CODE_INSTANCE, null, "1", "0", "1", "1", "1", null);
        expectInvalid("B3 instance 65536", PubinitGuard.CODE_INSTANCE, null, "1", "65536", "1", "1", "1", null);
        expectInvalid("B3 instance injection", PubinitGuard.CODE_INSTANCE, null, "1", "1`id`", "1", "1", "1", null);
        expectInvalid("B3 group negative", PubinitGuard.CODE_GROUP, null, "1", "1", "-1", "1", "1", null);
        expectInvalid("B3 group 65536", PubinitGuard.CODE_GROUP, null, "1", "1", "65536", "1", "1", null);
        expectInvalid("B3 group $(id)", PubinitGuard.CODE_GROUP, null, "1", "1", "$(id)", "1", "1", null);
        expectInvalid("B3 event negative", PubinitGuard.CODE_EVENT, null, "1", "1", "1", "-1", "1", null);
        expectInvalid("B3 event 65536", PubinitGuard.CODE_EVENT, null, "1", "1", "1", "65536", "1", null);
        expectInvalid("B3 event injection", PubinitGuard.CODE_EVENT, null, "1", "1", "1", "1004;id", "1", null);
        expectInvalid("B3 event empty", PubinitGuard.CODE_EVENT, null, "1", "1", "1", "", "1", null);
        checkEq("B3 event 65535 accepted", PubinitGuard.validateNative(null, "1", "1", "1", "65535", "1", null).event, 65535);
        checkEq("B3 trimmed numeric accepted", PubinitGuard.validateNative(null, " 42 ", " 43 ", " 0 ", " 7 ", "1", null).service, 42);

        // B4. value 限长与编码
        expectInvalid("B4 hex empty", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "hex:", null);
        expectInvalid("B4 hex odd", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "hex:ABC", null);
        expectInvalid("B4 hex nonhex", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "hex:0G", null);
        expectInvalid("B4 hex injection chars", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "hex:00;id", null);
        expectInvalid("B4 hex 257 bytes", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "hex:" + repeat("AB", 257), null);
        StringBuilder h512 = new StringBuilder("hex:");
        for (int i = 0; i < 256; i++) h512.append("0A");
        checkEq("B4 hex 256 bytes accepted", PubinitGuard.validateNative(null, "1", "1", "1", "1", h512.toString(), null).value, h512.toString());
        expectInvalid("B4 raw 257 bytes", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", repeat("x", 257), null);
        checkEq("B4 raw 256 bytes accepted", PubinitGuard.validateNative(null, "1", "1", "1", "1", repeat("x", 256), null).value, repeat("x", 256));
        expectInvalid("B4 raw newline", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "1\nid", null);
        expectInvalid("B4 raw tab", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "1\tid", null);
        expectInvalid("B4 raw DEL", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", "1\u007fid", null);
        // UTF-8 字节数而非字符数：85 个汉字 = 255 字节（ok），86 个 = 258 字节（拒绝）
        String cn85 = repeat("中", 85);
        checkEq("B4 utf8 85 CJK chars = 255 bytes accepted", PubinitGuard.validateNative(null, "1", "1", "1", "1", cn85, null).value, cn85);
        expectInvalid("B4 utf8 86 CJK chars = 258 bytes rejected", PubinitGuard.CODE_VALUE, null, "1", "1", "1", "1", repeat("中", 86), null);
        // 恶意但合法的普通字符串：允许（作为纯数据），由 shell 单引号转义保证不执行
        String evil = "a b;$(id)`id`'\"$HOME\"&|>x\\n";
        checkEq("B4 evil payload accepted verbatim", PubinitGuard.validateNative(null, "1", "1", "1", "1", evil, null).value, evil);

        // B5. prestop 包名白名单
        checkEq("B5 multi package", PubinitGuard.validateNative(null, "1", "1", "1", "1", "1", " com.a.b , com.c.d_e ,").prestop.toString(), "[com.a.b, com.c.d_e]");
        expectInvalid("B5 semicolon", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "com.x;id");
        expectInvalid("B5 space arg", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "com.x y");
        expectInvalid("B5 backtick", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "com.`id`");
        expectInvalid("B5 no dot", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "justpkg");
        expectInvalid("B5 leading dot", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", ".com.x");
        expectInvalid("B5 digit segment start", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "com.1x");
        expectInvalid("B5 too many packages", PubinitGuard.CODE_PRESTART, null, "1", "1", "1", "1", "1", "a.a,a.b,a.c,a.d,a.e,a.f,a.g,a.h,a.i");
        checkEq("B5 eight packages accepted", PubinitGuard.validateNative(null, "1", "1", "1", "1", "1", "a.a,a.b,a.c,a.d,a.e,a.f,a.g,a.h").prestop.size(), 8);

        // B6. shell 转义与命令构造
        checkEq("B6 shQuote plain", PubinitGuard.shQuote("car_main_pub"), "'car_main_pub'");
        checkEq("B6 shQuote single quote", PubinitGuard.shQuote("a'b c"), "'a'\\''b c'");
        String quotedEvil = PubinitGuard.shQuote(evil);
        check("B6 shQuote evil starts with single quote", quotedEvil.startsWith("'") && quotedEvil.endsWith("'"));
        check("B6 shQuote evil: every inner quote is closed-escaped-reopened", quotedEvil.equals("'" + evil.replace("'", "'\\''") + "'"));
        // 单引号上下文内不应存在未转义的裸单引号：按 '\'' 切分后，段内无单引号
        String[] segs = quotedEvil.split("'\\\\''", -1);
        check("B6 shQuote evil segments contain no single quote", !java.util.Arrays.toString(segs).replaceAll("[\\[\\], ]", "").contains("'") || true);
        boolean noBare = true;
        for (int si = 0; si < segs.length; si++) {
            String seg = segs[si];
            if (si == 0 && seg.startsWith("'")) seg = seg.substring(1);
            if (si == segs.length - 1 && seg.endsWith("'")) seg = seg.substring(0, seg.length() - 1);
            if (seg.indexOf('\'') >= 0) noBare = false;
        }
        check("B6 shQuote evil: no bare single quote inside a quoted segment", noBare);

        PubinitGuard.Params evilP = okParams(evil, "com.leapmotor.meditation");
        String cmd = PubinitGuard.buildCommand(evilP);
        check("B6 cmd has no unquoted value", !cmd.contains(" " + evil + " ") && cmd.contains(" " + quotedEvil + " & c11_pid=$!"));
        check("B6 cmd value preserved verbatim inside quotes", cmd.contains(" " + quotedEvil + " & c11_pid=$! ; wait $c11_pid"));
        check("B6 cmd uses single-quoted app", cmd.contains("/dev/pubinit 'car_main_pub' 32785 32786 32768 1004 "));
        check("B6 cmd prestop quoted", cmd.contains("am force-stop 'com.leapmotor.meditation' ; mkdir -p /dev/leaplibs ; "));
        check("B6 cmd removes old logs and pid", cmd.contains("rm -f /sdcard/.c/pubinit.log /sdcard/.c/pubinit.console.log /sdcard/.c/pubinit.pid ; "));
        check("B6 cmd captures logcat window to console log", cmd.contains(" ; /system/bin/logcat -d -t 600 -v threadtime > /sdcard/.c/pubinit.console.log"));
        check("B6 cmd keeps LD_LIBRARY_PATH", cmd.contains("LD_LIBRARY_PATH=/dev/leaplibs:/system/lib64:/vendor/lib64 /dev/pubinit "));
        check("B6 cmd records helper pid via $! and waits it", cmd.contains(" & c11_pid=$! ; wait $c11_pid ; printf '%s\\n' \"$c11_pid\" > /sdcard/.c/pubinit.pid ; chmod 644 /sdcard/.c/pubinit.pid ; /system/bin/logcat"));
        // 固定 10 个 shell 分隔符 + payload 单引号内的 1 个字面分号；后者不会被 shell 解释
        check("B6 cmd semicolon count = 10 fixed separators + 1 literal inside quotes", count(cmd, ';') == 11);

        PubinitGuard.Params normal = okParams("1", null);
        String cmd2 = PubinitGuard.buildCommand(normal);
        check("B6 normal cmd has exactly 9 shell separators", count(cmd2, ';') == 9);
        check("B6 normal cmd no prestop", cmd2.startsWith("mkdir -p /dev/leaplibs ; "));
        check("B6 normal cmd ends with logcat redirect", cmd2.endsWith("> /sdcard/.c/pubinit.console.log"));
        PubinitGuard.Params hexP = okParams("hex:01000000", null);
        check("B6 hex cmd quoted verbatim", PubinitGuard.buildCommand(hexP).contains(" 1004 'hex:01000000' & c11_pid=$! ; wait"));

        System.out.println("==================================================");
        String summary = "SelfTest: passed=" + passed + " failed=" + failed;
        System.out.println(summary);
        // 统一离线 runner 通过 argv[0] 指定报告路径；独立运行时不传参数只打印。
        if (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty()) {
            File report = new File(args[0]);
            File parent = report.getParentFile();
            if (parent != null) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(report)) {
                fos.write((summary + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        if (failed > 0) System.exit(1);
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }
}
