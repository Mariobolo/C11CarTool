package com.c11.cartool.dashboard;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * C11CarTool 纯 JVM 组件自测：主题表达式 format 的不可信输入资源边界。
 * 不依赖 Android/org.json/设备；由 tests/offline/run.ps1 的 CarTool 独立阶段编译运行。
 */
public final class ExprHardeningSelfTest {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static Map<String, Object> emptyData() {
        return new HashMap<String, Object>();
    }

    private static Map<String, String> emptyTokens() {
        return new HashMap<String, String>();
    }

    private static Object eval(String expression) {
        return Expr.eval(expression, emptyData(), emptyTokens());
    }

    private static String evalText(String expression) {
        Object v = eval(expression);
        return v == null ? "<null>" : String.valueOf(v);
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) sb.append(c);
        return sb.toString();
    }

    public static void main(String[] args) {
        try {
            // 合法常用格式必须保持原语义。
            check("integer zero-pad %05d", "00042".equals(evalText("format(42, '%05d')")));
            check("fixed decimal %.2f", "3.14".equals(evalText("format(3.14159, '%.2f')")));
            check("width exactly MAX_FORMAT_WIDTH accepted",
                    String.format(Locale.US, "%64d", Long.valueOf(42L)).equals(evalText("format(42, '%64d')")));
            check("float width exactly MAX_FORMAT_WIDTH accepted",
                    String.format(Locale.US, "%064.2f", Double.valueOf(3.5)).equals(evalText("format(3.5, '%064.2f')")));
            check("explicit precision above 8 clamps as before",
                    String.format(Locale.US, "%.8f", Double.valueOf(7.0)).equals(evalText("format(7, '%1.999999999f')")));
            check("empty format falls back to plain display", "42".equals(evalText("format(42, '')")));
            check("template wrapper preserves safe formatted output", "V=00042".equals(Expr.evalTemplate("V={{format(42,'%05d')}}", emptyData(), emptyTokens())));
            check("plain format literal uses original common pattern", "3.1".equals(evalText("format(3.14, '%.1f')")));

            // 超限宽度/长度/小数位必须快速回退为普通数值显示，不分配请求宽度。
            check("huge %d width rejected", "42".equals(evalText("format(42, '%999999999d')")));
            check("huge zero-padded %d width rejected", "42".equals(evalText("format(42, '%0999999999d')")));
            check("huge float width rejected", "3.5".equals(evalText("format(3.5, '%999999999.2f')")));
            check("width just above MAX_FORMAT_WIDTH rejected", "42".equals(evalText("format(42, '%65d')")));
            String longZeroPattern = repeat('0', 100);
            check("template pattern over MAX_FORMAT_PATTERN_CHARS rejected", "5".equals(evalText("format(5, '" + longZeroPattern + "')")));
            String longFractionPattern = "0." + repeat('0', 100);
            check("fraction template over MAX_FORMAT_PATTERN_CHARS rejected", "5".equals(evalText("format(5, '" + longFractionPattern + "')")));
            String tooManyDecimals = "0." + repeat('0', 13);
            check("template decimals over MAX_FORMAT_DECIMALS rejected", "5".equals(evalText("format(5, '" + tooManyDecimals + "')")));
            String tooManyIntegerDigits = repeat('0', 65) + ".0";
            check("template integer width over MAX_FORMAT_WIDTH rejected", "5".equals(evalText("format(5, '" + tooManyIntegerDigits + "')")));
            String manyGroupingChars = "%," + repeat('0', 80) + "d";
            check("overlong pattern rejected before regex", "42".equals(evalText("format(42, '" + manyGroupingChars + "')")));

            // 重复渲染路径的对抗表达式不能膨胀为巨型字符串；2000 次在正常渲染频率下应快速完成。
            long t0 = System.nanoTime();
            boolean allFallback = true;
            for (int i = 0; i < 2000; i++) {
                String out = evalText("format(42, '%999999999d')");
                if (!"42".equals(out)) { allFallback = false; break; }
            }
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            check("2000 hostile formats all fall back safely", allFallback);
            check("2000 hostile formats finish within bounded time (<5000ms)", elapsedMs < 5000L);
            System.out.println("INFO hostileFormatLoopElapsedMs=" + elapsedMs + " maxWidth=" + Expr.MAX_FORMAT_WIDTH
                    + " maxDecimals=" + Expr.MAX_FORMAT_DECIMALS + " maxPatternChars=" + Expr.MAX_FORMAT_PATTERN_CHARS);

            // 合法大数值本身仍可格式化；限制只作用于主题请求的宽度/小数位，不误伤正常数字。
            String hugeNumber = evalText("format(1e308, '%.2f')");
            check("large finite number without huge width still formats", hugeNumber.length() > 300 && hugeNumber.length() < 500);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected throwable " + t.getClass().getName() + ": " + t.getMessage());
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
