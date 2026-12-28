import com.c11.cartool.BootAdbManager;
import java.util.*;

/**
 * 2026-12-19 BootAdbManager 纯 JVM 编排测试（虚拟时钟 + FakeDevice，无 Android/车机）：
 * 验证"就绪轮询、无固定长延时、有界重试、初始已开启短路、关闭开关、失败不失控"。
 */
public class BootAdbManagerTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) fails++;
    }

    static final class FakeDevice implements BootAdbManager.Device {
        long now = 0L;
        boolean enabled = true;
        boolean injectOk = true;
        boolean pageCacheHooked = false;
        boolean logRunning = false;
        boolean serviceRegistered = false;
        boolean adbdRunning = false;
        boolean listening = false;
        boolean adbdNeverListens = false;
        int adbdTrueAtCall = -1;
        int adbdListeningCalls = 0;
        boolean neverEnable = false;
        String wifi = "0";

        long storageReadyAt = 0L;
        long injectMs = 0L;
        long stopDelayMs = 0L;
        long serviceReadyDelayMs = 0L;
        long triggerDelayMs = 0L;
        long adbdDelayMs = 0L;

        long logStoppingAt = -1L;
        long serviceReadyAt = -1L;
        long wifiOnAt = -1L;
        long adbdListenAt = -1L;

        int triggerFailuresRemaining = 0;
        int prepareCalls = 0, injectCalls = 0, closeCalls = 0, openCalls = 0, triggerCalls = 0;
        final List<String> logs = new ArrayList<String>();

        void startAlreadyEnabled(long adbdDelay) {
            wifi = "1";
            adbdListenAt = now + adbdDelay;
        }

        void tick() {
            if (logRunning && logStoppingAt >= 0 && now >= logStoppingAt) {
                logRunning = false; serviceRegistered = false; logStoppingAt = -1L;
            }
            if (serviceReadyAt >= 0 && now >= serviceReadyAt) {
                logRunning = true; serviceRegistered = true; serviceReadyAt = -1L;
            }
            if (wifiOnAt >= 0 && now >= wifiOnAt) {
                wifi = "1"; wifiOnAt = -1L;
                if (!adbdNeverListens) adbdListenAt = now + adbdDelayMs;
            }
            if (!adbdNeverListens && adbdListenAt >= 0 && now >= adbdListenAt) {
                adbdRunning = true; listening = true; adbdListenAt = -1L;
            }
        }

        @Override public long elapsedRealtime() { tick(); return now; }
        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean prepareScript() { prepareCalls++; tick(); return now >= storageReadyAt; }
        @Override public String readWifiAdb() { tick(); return wifi; }
        @Override public String readAdbdState() { tick(); return listening ? "running" : ("1".equals(wifi) ? "starting" : "stopped"); }
        @Override public boolean isAdbdListening() {
            tick(); adbdListeningCalls++;
            if (adbdTrueAtCall > 0 && adbdListeningCalls >= adbdTrueAtCall) { listening = true; adbdRunning = true; }
            return listening;
        }
        @Override public boolean isLogServerRunning() { tick(); return logRunning; }
        @Override public boolean closeLogServer() { closeCalls++; tick(); if (logRunning) logStoppingAt = now + stopDelayMs; return true; }
        @Override public boolean openLogServer() { openCalls++; tick(); if (!logRunning) serviceReadyAt = now + serviceReadyDelayMs; return true; }
        @Override public boolean isLogServiceRegistered() { tick(); return serviceRegistered; }
        @Override public boolean injectDf() {
            injectCalls++; tick(); now += injectMs; tick();
            if (injectOk) pageCacheHooked = true;
            return injectOk;
        }
        @Override public boolean triggerSyncLog() {
            triggerCalls++; tick();
            if (!serviceRegistered || !pageCacheHooked) return false;
            if (triggerFailuresRemaining > 0) { triggerFailuresRemaining--; return true; }
            if (!neverEnable) wifiOnAt = now + triggerDelayMs;
            return true;
        }
        @Override public void sleep(long ms) { now += Math.max(0L, ms); tick(); }
        @Override public void log(String msg) { logs.add(msg); }
    }

    static BootAdbManager.Config fastConfig() {
        BootAdbManager.Config c = new BootAdbManager.Config();
        c.storageWaitMs = 500L; c.pollMs = 100L; c.stopWaitMs = 500L;
        c.serviceReadyWaitMs = 1000L; c.triggerWaitMs = 400L; c.adbdWaitMs = 400L;
        c.retryGapMs = 100L; c.maxInjectRounds = 2; c.triggersPerRound = 2;
        return c;
    }

    public static void main(String[] args) {
        testFastHappyPath();
        testLogcatRunningInitially();
        testAlreadyEnabled();
        testTriggerRetrySucceeds();
        testBoundedFailureNoWifi();
        testInjectFailure();
        testDisabled();
        testStorageNotReady();
        testWifiOnButAdbdNeverListens();
        testDfxOutputParser();
        testForceBypassesAlreadyOn();
        testFinishDoesNotFlipFailedResult();
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        System.out.println(fails == 0 ? "ALL BOOT ADB MANAGER TESTS PASSED" : "BOOT ADB MANAGER FAILED");
        if (fails != 0) System.exit(1);
    }

    static void testFastHappyPath() {
        System.out.println("--- B1 cold boot happy path: readiness polling, no fixed 90s/9s sleeps ---");
        FakeDevice d = new FakeDevice();
        d.storageReadyAt = 200L; d.injectMs = 700L; d.serviceReadyDelayMs = 900L;
        d.triggerDelayMs = 800L; d.adbdDelayMs = 300L;
        BootAdbManager.Config c = fastConfig();
        // use realistic defaults for waits so timing is not clipped
        c.storageWaitMs = 5000; c.serviceReadyWaitMs = 9000; c.triggerWaitMs = 7000; c.adbdWaitMs = 5000;
        BootAdbManager.Result r = new BootAdbManager(c).run(d);
        check(r.success && "enabled".equals(r.status), "success status=enabled: " + r.toJson());
        check(!r.alreadyOn && "1".equals(r.wifiAdb) && r.listening && "running".equals(r.adbdState), "wifiadb=1 adbd running/listening");
        check(r.rounds == 1 && r.injections == 1 && r.triggers == 1, "one inject / one trigger only");
        check(d.prepareCalls >= 1 && d.closeCalls == 0 && d.openCalls == 1, "script prepared until ready (calls=" + d.prepareCalls + "), no close when logcat not running, open once");
        check(r.elapsedMs == 2900L, "virtual elapsed exactly readiness-driven 2900ms (storage200+inject700+ready900+trigger800+adbd300), got " + r.elapsedMs);
        check(r.elapsedMs < 5000L && r.elapsedMs < 90000L, "well under old 90s delay / 20s pump");
        boolean hasInject = false, hasSync = false, hasResult = false;
        for (String s : d.logs) {
            if (s.contains("DF inject=true")) hasInject = true;
            if (s.contains("syncLog#1 ok=true")) hasSync = true;
            if (s.contains("result success=true")) hasResult = true;
        }
        check(hasInject && hasSync && hasResult, "audit logs carry inject/sync/result");
        check(r.toJson().contains("\"success\":true") && r.toJson().contains("\"elapsedMs\":2900"), "result JSON serializable");
    }

    static void testLogcatRunningInitially() {
        System.out.println("--- B2 leap_logcat already running: close → poll stop → open → poll binder ---");
        FakeDevice d = new FakeDevice();
        d.logRunning = true; d.serviceRegistered = true;
        d.injectMs = 500L; d.stopDelayMs = 200L; d.serviceReadyDelayMs = 400L; d.triggerDelayMs = 300L; d.adbdDelayMs = 100L;
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(r.success && r.injections == 1 && r.triggers == 1, "success with one round");
        check(d.closeCalls == 1 && d.openCalls == 1 && d.injectCalls == 1, "close/open/inject each once");
        check(r.elapsedMs == 1500L, "virtual elapsed 1500ms = inject500+stop200+ready400+trigger300+adbd100, got " + r.elapsedMs);
        check(r.listening && "1".equals(r.wifiAdb), "adbd listening & wifiadb=1");
    }

    static void testAlreadyEnabled() {
        System.out.println("--- B3 wifiadb already 1: short-circuit, only confirm adbd ---");
        FakeDevice d = new FakeDevice();
        d.startAlreadyEnabled(200L);
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(r.success && r.alreadyOn && "already_enabled".equals(r.status), "already_enabled success");
        check(d.prepareCalls == 0 && d.injectCalls == 0 && d.triggerCalls == 0 && d.openCalls == 0, "no script/inject/trigger/open when already on");
        check(r.elapsedMs == 200L && r.listening, "only waited adbd readiness 200ms, listening=" + r.listening);
    }

    static void testTriggerRetrySucceeds() {
        System.out.println("--- B4 first syncLog produces no wifiadb, second trigger succeeds within same round ---");
        FakeDevice d = new FakeDevice();
        d.triggerFailuresRemaining = 1;
        BootAdbManager.Config c = fastConfig();
        c.triggerWaitMs = 500L;
        d.injectMs = 100L; d.serviceReadyDelayMs = 200L; d.triggerDelayMs = 200L; d.adbdDelayMs = 100L;
        BootAdbManager.Result r = new BootAdbManager(c).run(d);
        check(r.success && r.triggers == 2 && r.injections == 1 && r.rounds == 1, "2 triggers, 1 inject, 1 round: " + r.toJson());
        check(d.openCalls == 1, "no reopen needed for second trigger");
        check(r.elapsedMs == 1100L, "virtual elapsed 1100ms (100+200+500firstwait+200+100), got " + r.elapsedMs);
    }

    static void testBoundedFailureNoWifi() {
        System.out.println("--- B5 never enables: bounded rounds/triggers and finite exit ---");
        FakeDevice d = new FakeDevice();
        d.neverEnable = true;
        BootAdbManager.Config c = fastConfig(); // triggerWait=400, 2 rounds, 2 triggers each, retryGap=100
        BootAdbManager.Result r = new BootAdbManager(c).run(d);
        check(!r.success && "failed".equals(r.status), "failure reported");
        check(r.rounds == 2 && r.injections == 2 && r.triggers == 4, "bounded: rounds=" + r.rounds + " inject=" + r.injections + " triggers=" + r.triggers);
        check(d.closeCalls == 1 && d.openCalls == 2, "second round closes running logcat once, opens twice total");
        check(r.elapsedMs == 1700L, "finite virtual elapsed 1700ms, got " + r.elapsedMs);
        check(!r.listening && !"1".equals(r.wifiAdb), "wifiadb still 0 / adbd not listening");
    }

    static void testInjectFailure() {
        System.out.println("--- B6 DF injection fails: retry bounded, never opens/triggers ---");
        FakeDevice d = new FakeDevice();
        d.injectOk = false;
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(!r.success && r.rounds == 2 && r.injections == 2 && r.triggers == 0, "2 bounded inject attempts, 0 triggers");
        check(d.openCalls == 0 && d.closeCalls == 0, "no logcat restart/trigger when injection fails");
        check(r.elapsedMs == 100L, "only one 100ms retry gap, no long wait; got " + r.elapsedMs);
    }

    static void testDisabled() {
        System.out.println("--- B7 disabled by config: no action ---");
        FakeDevice d = new FakeDevice(); d.enabled = false;
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(!r.success && !r.enabled && "disabled".equals(r.status), "disabled result");
        check(d.prepareCalls == 0 && d.injectCalls == 0 && d.openCalls == 0 && r.elapsedMs == 0L, "zero side effects when disabled");
        check(r.toJson().contains("\"enabled\":false"), "JSON enabled=false");
    }

    static void testStorageNotReady() {
        System.out.println("--- B8 /sdcard/.c not ready yet: bounded storage wait ---");
        FakeDevice d = new FakeDevice(); d.storageReadyAt = 100000L;
        BootAdbManager.Config c = fastConfig(); c.storageWaitMs = 500L;
        BootAdbManager.Result r = new BootAdbManager(c).run(d);
        check(!r.success && r.injections == 0 && r.triggers == 0, "no injection when script can't be written");
        check(r.elapsedMs == 500L, "waited exactly storageWaitMs=500, got " + r.elapsedMs);
        check(r.message.contains("not ready"), "message explains storage not ready: " + r.message);
        check(d.prepareCalls >= 2, "prepareScript retried during wait (calls=" + d.prepareCalls + ")");
    }

    static void testWifiOnButAdbdNeverListens() {
        System.out.println("--- B9 wifiadb=1 already but adbd never listens: report failure, no inject ---");
        FakeDevice d = new FakeDevice(); d.startAlreadyEnabled(999999L); d.adbdNeverListens = true;
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(r.alreadyOn && !r.success && !r.listening && "failed".equals(r.status), "alreadyOn but failed because not listening");
        check(r.elapsedMs == 400L && d.injectCalls == 0, "bounded adbd wait 400ms, no redundant injection");
        check(r.message.contains("not listening"), "message calls out adbd not listening: " + r.message);
    }

    static void testDfxOutputParser() {
        System.out.println("--- B10 dfx native exit-code/output parser (C11 no-KO returns rc=2 when hook armed) ---");
        String realLike = "exit=2\nout=== setup === | encap port: 46127 | spi: 0x12345 | === exploit (patching files) === | patch: crash_dump64 <- splicehelper (1792 bytes) | C11 mode: skipping patch_ko (no-KO path) | savebuf: hook @0xc0a4 shell @0x14400 (system, use_helper=0) | patched 480 bytes to /system/lib64/libleaplogcat.so+0x14400 | patched 16 bytes to /system/lib64/libleaplogcat.so+0xc0a0 | === init === | C11 no-KO: hook armed, returning for Java trigger\n";
        // 注意：真实 dfxOut 保留原始换行；上面用 | 仅便于可读，下面用换行拼出真实形态再测。
        String real = "exit=2\nout=\n=== setup ===\nencap port: 46127\nspi: 0x12345\n=== exploit (patching files) ===\npatch: crash_dump64 <- splicehelper (1792 bytes)\nC11 mode: skipping patch_ko (no-KO path)\nsavebuf: hook @0xc0a4 shell @0x14400 (system, use_helper=0)\npatched 480 bytes to /system/lib64/libleaplogcat.so+0x14400\npatched 16 bytes to /system/lib64/libleaplogcat.so+0xc0a0\n=== init ===\nC11 no-KO: hook armed, returning for Java trigger\n";
        check(BootAdbManager.dfxOutputIndicatesSuccess(realLike), "real DfExecutor flattened dfxOut: exit=2 + hook armed/patched markers counts as success");
        check(BootAdbManager.dfxOutputIndicatesSuccess(real), "raw newline variant: exit=2 + 'hook armed' counts as success (real C11 no-KO behavior)");
        check(BootAdbManager.dfxOutputIndicatesSuccess("exit=0\nout=ok"), "exit=0 counts as success");
        check(!BootAdbManager.dfxOutputIndicatesSuccess("exit=3\nout=patch: ERROR - failed to patch files"), "exit=3/patch ERROR fails");
        check(!BootAdbManager.dfxOutputIndicatesSuccess("exit=134\nout=TLS segment underaligned: 8 needs 64"), "exit=134/TLS underaligned fails");
        check(!BootAdbManager.dfxOutputIndicatesSuccess("exit=-1\nout=timeout"), "exit=-1 timeout fails");
        check(BootAdbManager.dfxOutputIndicatesSuccess("exit=2\nout= err="), "bare exit=2 with empty stdout (built-in dfx_pump2 on-car observed) counts as success");
        check(!BootAdbManager.dfxOutputIndicatesSuccess("exit=1\nout=some error"), "exit=1 fails");
        check(!BootAdbManager.dfxOutputIndicatesSuccess("exit=0\nout=patch: ERROR - failed to patch files"), "fatal marker overrides exit=0");
        check(!BootAdbManager.dfxOutputIndicatesSuccess(null) && !BootAdbManager.dfxOutputIndicatesSuccess(""), "null/empty fails safely");
    }

    static void testForceBypassesAlreadyOn() {
        System.out.println("--- B11 force=1 diagnostic mode bypasses alreadyOn short-circuit and exercises DF path ---");
        FakeDevice d = new FakeDevice();
        d.startAlreadyEnabled(0L); // wifiadb=1, adbd listening
        d.listening = true; d.adbdRunning = true;
        d.injectMs = 120L; d.serviceReadyDelayMs = 0L; d.triggerDelayMs = 0L; d.adbdDelayMs = 0L;
        BootAdbManager.Result normal = new BootAdbManager(fastConfig()).run(d);
        check(normal.success && normal.alreadyOn && !normal.forced && d.injectCalls == 0, "normal run still short-circuits when already enabled");
        BootAdbManager.Result forced = new BootAdbManager(fastConfig()).run(d, true);
        check(forced.success && forced.forced && !forced.alreadyOn, "forced run success, forced=true, alreadyOn=false: " + forced.toJson());
        check(forced.injections == 1 && forced.triggers == 1 && forced.rounds == 1 && d.openCalls == 1, "forced run exercised inject/trigger/open once");
        check(forced.listening && "1".equals(forced.wifiAdb), "forced run still ends with wifiadb=1/adbd listening");
        check(forced.elapsedMs == 120L, "forced run virtual elapsed=inject 120ms, got " + forced.elapsedMs);
        check(forced.toJson().contains("\"forced\":true"), "JSON carries forced=true");
    }

    static void testFinishDoesNotFlipFailedResult() {
        System.out.println("--- B12 finish() must not re-sample adbd after a failed wait (consistency) ---");
        FakeDevice d = new FakeDevice();
        d.wifi = "1"; // alreadyOn path: waitAdbd uses exactly 7 isAdbdListening queries then fails
        d.adbdTrueAtCall = 8; // adbd becomes listening only on the 8th sample (would be finish()'s old re-sample)
        BootAdbManager.Result r = new BootAdbManager(fastConfig()).run(d);
        check(d.adbdListeningCalls == 7, "wait path sampled adbd 7 times, no extra re-sample (got " + d.adbdListeningCalls + ")");
        check(!r.success && !r.listening && "failed".equals(r.status), "failed timeout stays listening=false/success=false (got success=" + r.success + " listening=" + r.listening + " status=" + r.status + ")");
        check(r.message.contains("not listening"), "failure message explains adbd not listening: " + r.message);
    }
}
