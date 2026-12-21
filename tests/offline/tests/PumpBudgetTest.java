import com.c11.cartool.PumpBudget;

public class PumpBudgetTest {
    static int fails = 0;
    static int checks = 0;

    static void eq(long actual, long expected, String msg) {
        checks++;
        boolean ok = actual == expected;
        System.out.println((ok ? "PASS " : "FAIL ") + msg + " => " + actual + (ok ? "" : " (expected " + expected + ")"));
        if (!ok) fails++;
    }

    public static void main(String[] args) {
        eq(PumpBudget.MIN_MS, 30000L, "floor constant is 30s");
        eq(PumpBudget.MAX_MS, 60000L, "ceiling constant is 60s");
        eq(PumpBudget.budgetMs(15000), 30000L, "HTTP default timeout 15s is raised to 30s floor");
        eq(PumpBudget.budgetMs(1), 30000L, "tiny timeout raised to floor");
        eq(PumpBudget.budgetMs(29999), 30000L, "just below floor raised");
        eq(PumpBudget.budgetMs(30000), 30000L, "floor boundary kept");
        eq(PumpBudget.budgetMs(45000), 45000L, "in-range timeout kept");
        eq(PumpBudget.budgetMs(60000), 60000L, "ceiling boundary kept");
        eq(PumpBudget.budgetMs(60001), 60000L, "just above ceiling truncated");
        eq(PumpBudget.budgetMs(120000), 60000L, "long timeout (e.g. /api/exec timeout=120000) truncated to 60s");
        eq(PumpBudget.budgetMs(300000), 60000L, "5min timeout truncated to 60s");
        eq(PumpBudget.budgetMs(0), 60000L, "timeout<=0 uses max budget 60s");
        eq(PumpBudget.budgetMs(-5), 60000L, "negative timeout uses max budget 60s");

        // 任意输入下预算都必须落在 [MIN_MS, MAX_MS] 闭区间内。
        long[] samples = {-1, 0, 1, 14999, 15000, 15001, 29999, 30000, 30001, 45000, 59999, 60000, 60001, 120000, 300000, Long.MAX_VALUE};
        for (long t : samples) {
            long b = PumpBudget.budgetMs(t);
            checks++;
            boolean ok = b >= PumpBudget.MIN_MS && b <= PumpBudget.MAX_MS;
            if (!ok) {
                System.out.println("FAIL sample timeout=" + t + " -> " + b + " outside [30000,60000]");
                fails++;
            }
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        if (fails != 0) System.exit(1);
        System.out.println("ALL PUMP BUDGET TESTS PASSED");
    }
}