import java.lang.reflect.Method;

/**
 * 共享 BaseClient token 边界回归：必须识别真正的查询参数 t=，不能把 set=/event=/test= 尾部误判为已有 token。
 * 纯 JVM，无网络/Android/设备；通过反射调用包内纯字符串拼接助手，不改变客户端对外 API。
 */
public class BaseClientTokenBoundaryTest {
    static int checks = 0, failures = 0;
    static Method helper;

    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) failures++;
    }

    static String append(String path, String token) throws Exception {
        return (String) helper.invoke(null, path, token);
    }

    static void expect(String path, String token, String expected, String label) throws Exception {
        String actual = append(path, token);
        check(expected.equals(actual), label + " actual=[" + actual + "]");
    }

    public static void main(String[] args) throws Exception {
        Class<?> c = Class.forName("com.c11.base.BaseClient");
        helper = c.getDeclaredMethod("withTokenIfMissing", String.class, String.class);
        helper.setAccessible(true);

        expect("/api/vehicle?set=location&value=C11", "abc",
                "/api/vehicle?set=location&value=C11&t=abc", "set= tail contains t= must still append");
        expect("/api/someip?event=1004&value=1", "abc",
                "/api/someip?event=1004&value=1&t=abc", "event=1004 tail contains t= must still append");
        expect("/api/someip?test=abc&event=1005", "abc",
                "/api/someip?test=abc&event=1005&t=abc", "test= tail contains t= must still append");
        expect("/api/state?what=test", "abc",
                "/api/state?what=test&t=abc", "what=test tail contains t= must still append");
        expect("/api/info", "abc", "/api/info?t=abc", "no query appends ?t=");
        expect("/api/info?t=already", "abc", "/api/info?t=already", "existing ?t= preserved");
        expect("/api/info?x=1&t=already", "abc", "/api/info?x=1&t=already", "existing &t= preserved");
        expect("/api/info?xt=1", "abc", "/api/info?xt=1&t=abc", "xt= not treated as t=");
        expect("/api/info?at=1", "abc", "/api/info?at=1&t=abc", "at= not treated as t=");
        expect("/api/info?x=1", "abc", "/api/info?x=1&t=abc", "other query appends &t=");
        expect("/api/info?x=1", "", "/api/info?x=1", "empty token unchanged");
        expect("/api/info?x=1", null, "/api/info?x=1", "null token unchanged");
        expect("/api/info?x=1", "a b&c", "/api/info?x=1&t=a+b%26c", "token URL-encoded once");
        expect("/api/info?x=a%20b&event=8", "z9", "/api/info?x=a%20b&event=8&t=z9", "encoded query preserved");

        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.out.println(failures == 0 ? "ALL BASECLIENT TOKEN BOUNDARY TESTS PASSED" : "BASECLIENT TOKEN BOUNDARY FAILED");
        if (failures != 0) System.exit(1);
    }
}
