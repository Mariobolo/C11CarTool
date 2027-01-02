import com.c11.dvr.rec.RecordingRestartPolicy;

/** [0.1.0-rc.17 M2-fix] 纯 Java 自测：录制自动重启预算状态机。 */
public final class RecordingRestartPolicySelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    public static void main(String[] args) {
        RecordingRestartPolicy p = new RecordingRestartPolicy(3);
        ok("initial state idle/count0", !p.hasPending() && !p.isScheduled() && p.count() == 0 && p.maxRestarts() == 3);
        ok("completeStop without request -> no restart", !p.completeStop(false) && !p.isScheduled() && p.count() == 0);
        ok("takeScheduled without schedule -> false", !p.takeScheduled());

        // 正常路径：fault -> stop 完成 -> scheduled -> runnable 取走 -> 启动
        p.requestRestart();
        ok("fault -> pending", p.hasPending() && !p.isScheduled());
        ok("stop complete approves restart #1", p.completeStop(false));
        ok("approved -> scheduled, count1, pending cleared",
                p.isScheduled() && p.count() == 1 && !p.hasPending());
        ok("scheduled approved once (runnable runs)", p.takeScheduled());
        ok("after take: not scheduled", !p.isScheduled() && p.count() == 1);
        ok("take again false (no duplicate start)", !p.takeScheduled());

        // 第 2/3 次
        p.requestRestart();
        ok("restart #2 approved", p.completeStop(false) && p.count() == 2 && p.takeScheduled());
        p.requestRestart();
        ok("restart #3 approved", p.completeStop(false) && p.count() == 3 && p.takeScheduled());
        // 第 4 次超预算
        p.requestRestart();
        ok("restart #4 denied at budget", !p.completeStop(false) && p.count() == 3 && !p.isScheduled());
        ok("no scheduled after denial", !p.takeScheduled());

        // 显式 STOP/ACC OFF/新显式启动：reset 清零全部
        p.reset();
        ok("reset clears count/pending/scheduled", p.count() == 0 && !p.hasPending() && !p.isScheduled());
        p.requestRestart();
        p.reset();
        ok("reset cancels pending before stop complete", !p.completeStop(false) && !p.isScheduled());

        // ACC OFF 在 scheduled 窗口取消：runnable 到点不启动
        p.requestRestart();
        ok("scheduled before ACC off", p.completeStop(false) && p.isScheduled());
        p.reset();
        ok("reset cancels scheduled (ACC off)", !p.takeScheduled() && !p.isScheduled());

        // destroyed 绝不批准
        p.reset();
        p.requestRestart();
        ok("destroyed denies restart even with budget", !p.completeStop(true) && !p.isScheduled() && p.count() == 0);
        // destroyed 但已 scheduled 时由调用方 reset 兜底
        p.requestRestart();
        p.completeStop(false);
        p.reset();
        ok("destroy reset drops scheduled", !p.takeScheduled());

        // 预算 0 / 负数
        RecordingRestartPolicy zero = new RecordingRestartPolicy(0);
        zero.requestRestart();
        ok("max 0 denies", !zero.completeStop(false) && zero.count() == 0);
        RecordingRestartPolicy neg = new RecordingRestartPolicy(-5);
        ok("negative max normalized to 0", neg.maxRestarts() == 0);
        neg.requestRestart();
        ok("negative max denies", !neg.completeStop(false));

        // request 在 scheduled 期间不覆盖
        RecordingRestartPolicy q = new RecordingRestartPolicy(3);
        q.requestRestart();
        q.completeStop(false);
        q.requestRestart();
        ok("request while scheduled keeps scheduled and pending false",
                q.isScheduled() && !q.hasPending() && q.count() == 1);
        ok("takeScheduled consumes", q.takeScheduled() && !q.isScheduled());

        // cancelScheduled 保留已用预算
        q.requestRestart();
        q.completeStop(false);
        q.cancelScheduled();
        ok("cancelScheduled keeps count but drops approval",
                !q.isScheduled() && q.count() == 2 && !q.takeScheduled());

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
