import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 共享 BaseClient 权威 API 回归（纯 JVM，无网络/Android/设备）。
 * 验证从 CarTool 回移的公开方法签名与 ApiResult 只读成功判定，避免 CarTool 私有副本删除后能力回退。
 */
public class BaseClientApiSurfaceTest {
    static int checks = 0, failures = 0;

    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) failures++;
    }

    static void expectStatic(Class<?> c, String name, Class<?> ret, Class<?>... params) {
        try {
            Method m = c.getMethod(name, params);
            check(Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == ret,
                    "shared BaseClient public static " + name + " -> " + ret.getSimpleName());
        } catch (Throwable t) {
            check(false, "shared BaseClient missing " + name + ": " + t);
        }
    }

    public static void main(String[] args) throws Exception {
        Class<?> c = Class.forName("com.c11.base.BaseClient");
        Class<?> result = Class.forName("com.c11.base.BaseClient$ApiResult");
        expectStatic(c, "getApi", String.class, String.class, long.class);
        expectStatic(c, "getApiResult", result, String.class, long.class);
        expectStatic(c, "carControl", String.class, String.class, String[].class);
        expectStatic(c, "vehicleInfo", String.class);
        expectStatic(c, "carCatalog", String.class);
        expectStatic(c, "wheelInfo", String.class);
        expectStatic(c, "currentToken", String.class);
        expectStatic(c, "setClientId", void.class, String.class);

        for (String f : new String[]{"code", "body", "error", "elapsedMs"}) {
            check(Modifier.isPublic(result.getField(f).getModifiers()) && Modifier.isFinal(result.getField(f).getModifiers()),
                    "ApiResult field public final " + f);
        }
        Constructor<?> ctor = result.getDeclaredConstructor(int.class, String.class, String.class, long.class);
        ctor.setAccessible(true);
        Object ok = ctor.newInstance(200, "{\"success\":true}", null, 12L);
        Object unauthorized = ctor.newInstance(401, null, "HTTP 401", 8L);
        Object unreachable = ctor.newInstance(0, null, "connect failed", 5L);
        Object empty200 = ctor.newInstance(200, null, null, 1L);
        check(((Boolean) result.getMethod("ok").invoke(ok)).booleanValue(), "ApiResult 200+body ok");
        check(!((Boolean) result.getMethod("ok").invoke(unauthorized)).booleanValue(), "ApiResult 401 not ok");
        check(!((Boolean) result.getMethod("ok").invoke(unreachable)).booleanValue(), "ApiResult transport failure not ok");
        check(!((Boolean) result.getMethod("ok").invoke(empty200)).booleanValue(), "ApiResult 200 without body not ok");
        check(((Integer) result.getField("code").get(unauthorized)).intValue() == 401
                        && "HTTP 401".equals(result.getField("error").get(unauthorized))
                        && ((Long) result.getField("elapsedMs").get(unauthorized)).longValue() == 8L,
                "ApiResult preserves structured error/code/elapsed");
        check(!c.getDeclaredMethod("withTokenIfMissing", String.class, String.class).isSynthetic(),
                "package token boundary helper still present for shared regression");

        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.out.println(failures == 0 ? "ALL SHARED BASECLIENT API SURFACE TESTS PASSED" : "SHARED BASECLIENT API SURFACE FAILED");
        if (failures != 0) System.exit(1);
    }
}
