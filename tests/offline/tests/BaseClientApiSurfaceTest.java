import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 共享 BaseClient 权威 API 回归（纯 JVM，无网络/Android/设备）。
 * 验证从 CarTool 回移的公开方法签名与 ApiResult 只读成功判定，避免 CarTool 私有副本删除后能力回退。
 */
public class BaseClientApiSurfaceTest {
    static int checks = 0, failures = 0;

    interface Responder {
        void handle(HttpExchange ex, String rawQuery) throws IOException;
    }

    static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0) ex.sendResponseHeaders(code, -1);
        else {
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(code, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        }
        ex.close();
    }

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

        // ---------- 真实 localhost HTTP 桩：token 引导、边界拼接、401单次重试、403不重试、carControl路径 ----------
        Field fToken = c.getDeclaredField("sToken"); fToken.setAccessible(true);
        Field fTokenAt = c.getDeclaredField("sTokenAt"); fTokenAt.setAccessible(true);
        Method setBase = c.getDeclaredMethod("setBaseUrlForTest", String.class); setBase.setAccessible(true);
        Method setClientId = c.getMethod("setClientId", String.class);
        Method getApi = c.getMethod("getApi", String.class, long.class);
        Method getApiResult = c.getMethod("getApiResult", String.class, long.class);
        Method carControl = c.getMethod("carControl", String.class, String[].class);
        Method vehicleInfo = c.getMethod("vehicleInfo");
        Method carCatalog = c.getMethod("carCatalog");
        Method wheelInfo = c.getMethod("wheelInfo");
        final List<String> hits = new CopyOnWriteArrayList<String>();
        final List<String> clientIds = new CopyOnWriteArrayList<String>();
        final AtomicReference<Responder> responder = new AtomicReference<Responder>();
        final AtomicReference<String> lastPath = new AtomicReference<String>("");
        final AtomicReference<String> lastQuery = new AtomicReference<String>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getRawQuery();
            String full = query == null ? path : path + "?" + query;
            hits.add(full);
            lastPath.set(path);
            lastQuery.set(query == null ? "" : query);
            clientIds.add(String.valueOf(ex.getRequestHeaders().getFirst("X-C11-Client")));
            Responder r = responder.get();
            if (r == null) reply(ex, 500, "no responder");
            else r.handle(ex, query == null ? "" : query);
        });
        server.start();
        int port = server.getAddress().getPort();
        try {
            setBase.invoke(null, "http://127.0.0.1:" + port);
            fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L));
            setClientId.invoke(null, "com.c11.cartool");

            // 1) 只读通用GET与token边界：缓存token后只在真正参数边界追加 &t=。
            responder.set((ex, q) -> {
                if ("/api/info".equals(ex.getRequestURI().getPath()))
                    reply(ex, 200, "{\"success\":true,\"auth\":{\"token\":\"tok1\"}}");
                else reply(ex, 200, "{\"success\":true,\"readback\":\"ok\"}");
            });
            Object rApi = getApiResult.invoke(null, "/api/info", Long.valueOf(1500L));
            check(((Integer) result.getField("code").get(rApi)).intValue() == 200
                            && ((Boolean) result.getMethod("ok").invoke(rApi)).booleanValue()
                            && result.getField("error").get(rApi) == null,
                    "HTTP getApiResult 200 exposes body and no error");
            check(hits.size() == 2 && hits.get(0).equals("/api/info") && hits.get(1).equals("/api/info?t=tok1"),
                    "HTTP token bootstrap: open info then authorized info with ?t=");
            check("com.c11.cartool".equals(clientIds.get(clientIds.size() - 1)),
                    "HTTP sends explicit CarTool X-C11-Client identity");
            hits.clear();
            Object out = getApi.invoke(null, "/api/someip?native=1&event=1004&value=0", Long.valueOf(1500L));
            check("{\"success\":true,\"readback\":\"ok\"}".equals(out), "HTTP getApi returns 200 body");
            check(hits.size() == 1 && hits.get(0).equals("/api/someip?native=1&event=1004&value=0&t=tok1"),
                    "HTTP event=1004 tail does not suppress token append");
            hits.clear();
            getApiResult.invoke(null, "/api/vehicle?set=location&value=C11", Long.valueOf(1500L));
            check(hits.size() == 1 && hits.get(0).endsWith("?set=location&value=C11&t=tok1"),
                    "HTTP set= tail still appends token");
            hits.clear();
            getApiResult.invoke(null, "/api/foo?x=1&t=manual", Long.valueOf(1500L));
            check(hits.size() == 1 && hits.get(0).equals("/api/foo?x=1&t=manual"), "HTTP existing t= not duplicated");

            // 2) 401：刷新token后仅重试一次；新token成功。
            hits.clear();
            final AtomicInteger infoCount = new AtomicInteger();
            responder.set((ex, q) -> {
                if ("/api/info".equals(ex.getRequestURI().getPath())) {
                    infoCount.incrementAndGet();
                    // 预置 token=old 未过期，因此刷新后的首次 /api/info 引导应直接取得 new。
                    reply(ex, 200, "{\"success\":true,\"auth\":{\"token\":\"new\"}}");
                } else if (q != null && q.contains("t=new")) reply(ex, 200, "{\"success\":true,\"afterRefresh\":true}");
                else reply(ex, 401, "");
            });
            fToken.set(null, "old"); fTokenAt.set(null, Long.valueOf(System.currentTimeMillis()));
            Object refreshed = getApiResult.invoke(null, "/api/protected?event=1004", Long.valueOf(1500L));
            check(((Integer) result.getField("code").get(refreshed)).intValue() == 200
                            && String.valueOf(result.getField("body").get(refreshed)).contains("afterRefresh"),
                    "HTTP 401 refreshes token and retry succeeds");
            List<String> protectedHits = new ArrayList<String>();
            for (String h : hits) if (h.startsWith("/api/protected")) protectedHits.add(h);
            check(infoCount.get() == 1 && protectedHits.size() == 2
                            && protectedHits.get(0).equals("/api/protected?event=1004&t=old")
                            && protectedHits.get(1).equals("/api/protected?event=1004&t=new"),
                    "HTTP 401 path: exactly one original + one refreshed retry");

            // 3) 持续401：恰好重试一次后原样返回401，不无限刷新。
            hits.clear(); infoCount.set(0);
            responder.set((ex, q) -> {
                if ("/api/info".equals(ex.getRequestURI().getPath())) {
                    int n = infoCount.incrementAndGet();
                    reply(ex, 200, "{\"success\":true,\"auth\":{\"token\":\"t" + n + "\"}}");
                } else reply(ex, 401, "");
            });
            fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L));
            Object still401 = getApiResult.invoke(null, "/api/protected", Long.valueOf(1500L));
            check(((Integer) result.getField("code").get(still401)).intValue() == 401
                            && result.getField("body").get(still401) == null
                            && String.valueOf(result.getField("error").get(still401)).contains("401"),
                    "HTTP persistent 401 returns structured 401 error");
            protectedHits.clear();
            for (String h : hits) if (h.startsWith("/api/protected")) protectedHits.add(h);
            check(infoCount.get() == 2 && protectedHits.size() == 2
                            && protectedHits.get(0).equals("/api/protected?t=t1") && protectedHits.get(1).equals("/api/protected?t=t2"),
                    "HTTP persistent 401 retries exactly once (two protected calls)");
            check(getApi.invoke(null, "/api/protected", Long.valueOf(1500L)) == null, "HTTP getApi returns null on 401");

            // 4) 403 不刷新/不重试；结构化错误明确。
            hits.clear(); infoCount.set(0);
            responder.set((ex, q) -> {
                if ("/api/info".equals(ex.getRequestURI().getPath())) {
                    infoCount.incrementAndGet();
                    reply(ex, 200, "{\"success\":true,\"auth\":{\"token\":\"tok\"}}");
                } else reply(ex, 403, "denied");
            });
            fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L));
            Object forbidden = getApiResult.invoke(null, "/api/denied", Long.valueOf(1500L));
            check(((Integer) result.getField("code").get(forbidden)).intValue() == 403
                            && String.valueOf(result.getField("error").get(forbidden)).contains("403")
                            && result.getField("body").get(forbidden) == null,
                    "HTTP 403 returns structured 403 error without body");
            check(infoCount.get() == 1 && hits.size() == 2 && hits.get(1).equals("/api/denied?t=tok"),
                    "HTTP 403 does not refresh or retry");
            check(getApi.invoke(null, "/api/denied", Long.valueOf(1500L)) == null, "HTTP getApi returns null on 403");

            // 5) 只读专用方法与固定车控原语：实际路径、参数编码、客户端标识。
            hits.clear();
            responder.set((ex, q) -> {
                if ("/api/info".equals(ex.getRequestURI().getPath()))
                    reply(ex, 200, "{\"success\":true,\"auth\":{\"token\":\"tok2\"}}");
                else reply(ex, 200, "{\"success\":true}");
            });
            fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L));
            check(String.valueOf(vehicleInfo.invoke(null)).contains("success"), "HTTP vehicleInfo returns JSON");
            carCatalog.invoke(null); wheelInfo.invoke(null);
            hits.clear();
            Object cOut = carControl.invoke(null, new Object[]{"airCondition", new String[]{"mode", "on", "level", "1"}});
            check(cOut != null && String.valueOf(cOut).contains("success"), "HTTP carControl returns JSON");
            check(hits.size() == 1 && hits.get(0).equals("/api/car/control?cmd=airCondition&mode=on&level=1&t=tok2"),
                    "HTTP carControl uses fixed /api/car/control with encoded kv and token");
            check("com.c11.cartool".equals(clientIds.get(clientIds.size() - 1)), "HTTP carControl preserves client id");

            // 6) 传输失败（端口已关闭）：code=0，body=null，错误非空，ok=false；不发请求/不虚构成功。
            hits.clear();
            int deadPort;
            try (ServerSocket ss = new ServerSocket(0)) { deadPort = ss.getLocalPort(); }
            setBase.invoke(null, "http://127.0.0.1:" + deadPort);
            fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L));
            Object dead = getApiResult.invoke(null, "/api/info", Long.valueOf(400L));
            check(((Integer) result.getField("code").get(dead)).intValue() == 0
                            && result.getField("body").get(dead) == null
                            && result.getField("error").get(dead) != null
                            && !String.valueOf(result.getField("error").get(dead)).isEmpty()
                            && !((Boolean) result.getMethod("ok").invoke(dead)).booleanValue(),
                    "HTTP transport failure returns code0/body null/error/not ok");
        } finally {
            try { setBase.invoke(null, "http://127.0.0.1:8092"); } catch (Throwable ignored) { }
            try { fToken.set(null, null); fTokenAt.set(null, Long.valueOf(0L)); } catch (Throwable ignored) { }
            try { setClientId.invoke(null, "c11-shared-client"); } catch (Throwable ignored) { }
            server.stop(0);
        }

        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.out.println(failures == 0 ? "ALL SHARED BASECLIENT API SURFACE TESTS PASSED" : "SHARED BASECLIENT API SURFACE FAILED");
        if (failures != 0) System.exit(1);
    }
}
