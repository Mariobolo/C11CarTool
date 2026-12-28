import com.c11.dvr.rec.SentrySession;

/** 纯 Java 自测：javac -d out SentrySession.java SentrySessionSelfTest.java && java -cp out SentrySessionSelfTest */
public final class SentrySessionSelfTest {
    static int pass = 0, fail = 0;
    static void check(boolean cond, String msg) {
        if (cond) { pass++; System.out.println("PASS " + msg); }
        else { fail++; System.out.println("FAIL " + msg); }
    }
    static SentrySession s;
    static void inputs(long now, boolean lockedKnown, boolean locked, boolean gearKnown, boolean parkedGear,
                       boolean speedKnown, double speed, boolean accKnown, boolean accOn) {
        s.updateInputs(now, lockedKnown, locked, gearKnown, parkedGear, speedKnown, speed, accKnown, accOn);
    }
    public static void main(String[] args) {
        // 1. 默认 OFF；用户开启 -> IDLE
        s = new SentrySession();
        check(s.state() == SentrySession.State.OFF, "default OFF");
        s.setUserEnabled(true);
        check(s.state() == SentrySession.State.IDLE, "enable -> IDLE");

        // 2. 未知输入 fail-closed：不应布防
        inputs(1000, false, false, true, true, true, 0, true, false);
        s.tick(5000);
        check(s.state() == SentrySession.State.IDLE, "unknown locked -> not ARMED (fail-closed)");

        // 3. 条件满足连续 3s -> ARMED；不足 3s 不布防
        inputs(10000, true, true, true, true, true, 0.0, true, false);
        inputs(12000, true, true, true, true, true, 0.0, true, false);
        s.tick(12500);
        check(s.state() == SentrySession.State.IDLE, "debounce <3s stays IDLE");
        inputs(13000, true, true, true, true, true, 0.0, true, false);
        s.tick(13001);
        check(s.state() == SentrySession.State.ARMED, "debounce 3s -> ARMED");

        // 4. 移动触发 ACTIVE；保持 30s 后回 ARMED
        s.onMotion(14000, 0.5);
        check(s.state() == SentrySession.State.ACTIVE, "motion -> ACTIVE");
        s.onMotion(20000, 0.9); // 续期
        s.tick(45000);
        check(s.state() == SentrySession.State.ACTIVE, "hold renewed -> still ACTIVE");
        s.tick(50001);
        check(s.state() == SentrySession.State.ARMED, "30s after last motion -> ARMED");

        // 5. 解锁 -> 立即撤防 IDLE
        inputs(51000, true, false, true, true, true, 0.0, true, false);
        check(s.state() == SentrySession.State.IDLE, "unlock -> IDLE");
        s.tick(60000);
        check(s.state() == SentrySession.State.IDLE, "unlock stays disarmed");

        // 6. 重新布防后 ACC ON -> 撤防；非驻车档/速度>0.5 不布防
        inputs(61000, true, true, true, true, true, 0.0, true, false);
        s.tick(64001);
        check(s.state() == SentrySession.State.ARMED, "re-arm after 3s");
        inputs(65000, true, true, true, true, true, 0.0, true, true);
        check(s.state() == SentrySession.State.IDLE, "ACC ON -> IDLE");

        // 7. 存储 FAULT 与恢复
        inputs(66000, true, true, true, true, true, 0.0, true, false);
        s.tick(69001);
        check(s.state() == SentrySession.State.ARMED, "armed before storage fault");
        s.onStorage(false, "usb removed");
        check(s.state() == SentrySession.State.FAULT, "storage unavailable -> FAULT");
        inputs(70000, true, true, true, true, true, 0.0, true, false);
        s.tick(73000);
        check(s.state() == SentrySession.State.FAULT, "FAULT holds while storage bad");
        s.onStorage(true, "");
        check(s.state() == SentrySession.State.IDLE, "storage ok -> IDLE");
        // fail-closed：恢复后需重新喂入有效驻车输入并重新防抖 3s
        inputs(70000, true, true, true, true, true, 0.0, true, false);
        s.tick(73001);
        check(s.state() == SentrySession.State.ARMED, "re-arm after storage recovery + inputs + 3s");

        // 8. 用户关闭 -> OFF；低 score 不触发
        s.onMotion(77000, 0.1);
        check(s.state() == SentrySession.State.ARMED, "low motion score ignored");
        s.setUserEnabled(false);
        check(s.state() == SentrySession.State.OFF, "user disable -> OFF");

        // 9. 边界：未知 gear/speed/ACC 都 fail-closed；防抖被打破重置
        s = new SentrySession(); s.setUserEnabled(true);
        inputs(1000, true, true, false, true, true, 0.0, true, false); // gear unknown
        s.tick(6000);
        check(s.state() == SentrySession.State.IDLE, "unknown gear -> not ARMED");
        inputs(7000, true, true, true, true, false, 0.0, true, false); // speed unknown
        s.tick(12000);
        check(s.state() == SentrySession.State.IDLE, "unknown speed -> not ARMED");
        inputs(13000, true, true, true, true, true, 0.0, false, false); // acc unknown
        s.tick(18000);
        check(s.state() == SentrySession.State.IDLE, "unknown acc -> not ARMED");
        // 防抖中途被打断，重新计时
        inputs(20000, true, true, true, true, true, 0.0, true, false);
        inputs(22000, true, false, true, true, true, 0.0, true, false); // 解锁打破
        inputs(23000, true, true, true, true, true, 0.0, true, false); // 重新满足
        s.tick(25500);
        check(s.state() == SentrySession.State.IDLE, "debounce reset after interruption (<3s)");
        s.tick(26001);
        check(s.state() == SentrySession.State.ARMED, "re-armed after fresh 3s");

        // 10. IDLE 中移动不触发；ACTIVE 中解锁立即撤防；存储故障时 ACTIVE 进 FAULT
        s.onMotion(27000, 0.9); // 此时 ARMED，会触发 ACTIVE
        check(s.state() == SentrySession.State.ACTIVE, "motion from ARMED -> ACTIVE");
        inputs(27500, true, false, true, true, true, 0.0, true, false);
        check(s.state() == SentrySession.State.IDLE, "unlock during ACTIVE -> IDLE");
        s.onMotion(28000, 0.99);
        check(s.state() == SentrySession.State.IDLE, "motion in IDLE ignored");
        inputs(29000, true, true, true, true, true, 0.0, true, false);
        s.tick(32001);
        check(s.state() == SentrySession.State.ARMED, "re-arm for storage fault test");
        s.onMotion(33000, 0.9);
        check(s.state() == SentrySession.State.ACTIVE, "ACTIVE before storage fault");
        s.onStorage(false, "disk full");
        check(s.state() == SentrySession.State.FAULT, "storage fault during ACTIVE -> FAULT");

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
