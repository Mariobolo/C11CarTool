import com.c11.linkclient.ActiveLinkClient;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * 2026-12-19 ActiveLinkClient 断线续传 / 底座重启 epoch 重置离线测试（本地 mock HTTP/SSE）。
 */
public class ActiveLinkClientResumeTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) fails++;
    }
    static void write(HttpExchange ex, String s) throws IOException {
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();
        os.write(s.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }
    static void send(OutputStream os, String json) throws IOException {
        os.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }
    static String regResp(String epoch, String cid, String st) {
        return "{\"success\":true,\"protocol\":\"c11-link/1\",\"epoch\":\"" + epoch + "\",\"clientId\":\"" + cid
                + "\",\"sessionToken\":\"" + st + "\",\"leaseTtlMs\":60000,\"warnBeforeMs\":10000,\"renewAfterMs\":5000,\"expiresAt\":1,"
                + "\"streamUrl\":\"/api/link/stream?t=tok&clientId=" + cid + "&sessionToken=" + st + "\"}";
    }

    public static void main(String[] args) throws Exception {
        testResumeWithLastSeq();
        testEpochResetAfterRestart();
        System.out.println("CHECKS=" + checks + " FAILURES=" + fails);
        System.out.println(fails == 0 ? "ALL CLIENT RESUME TESTS PASSED" : "CLIENT RESUME FAILED");
        if (fails != 0) System.exit(1);
    }

    static void testResumeWithLastSeq() throws Exception {
        System.out.println("--- C1 same-epoch reconnect sends lastSeq ---");
        ExecutorService pool = Executors.newCachedThreadPool();
        AtomicInteger regs = new AtomicInteger(), streams = new AtomicInteger();
        List<String> queries = Collections.synchronizedList(new ArrayList<String>());
        List<String> msgs = Collections.synchronizedList(new ArrayList<String>());
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.setExecutor(pool);
        int port = srv.getAddress().getPort();
        srv.createContext("/api/link/register", ex -> {
            ex.getRequestBody().readAllBytes();
            regs.incrementAndGet();
            byte[] rb = regResp("epochA", "c1", "s1").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, rb.length);
            ex.getResponseBody().write(rb);
            ex.close();
        });
        srv.createContext("/api/link/stream", ex -> {
            String q = ex.getRequestURI().getRawQuery();
            queries.add(q == null ? "" : q);
            int n = streams.incrementAndGet();
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            write(ex, "");
            OutputStream os = ex.getResponseBody();
            try {
                if (n == 1) {
                    send(os, "id: 1\ndata: {\"type\":\"hello\",\"protocol\":\"c11-link/1\",\"epoch\":\"epochA\",\"seq\":1,\"latestSeq\":0}");
                    send(os, "id: 7\ndata: {\"type\":\"event\",\"seq\":7,\"ts\":1,\"topic\":\"signal.turn\",\"value\":\"left\"}");
                    Thread.sleep(120);
                    ex.close();
                } else {
                    send(os, "id: 8\ndata: {\"type\":\"hello\",\"protocol\":\"c11-link/1\",\"epoch\":\"epochA\",\"seq\":8,\"latestSeq\":7}");
                    send(os, "id: 9\ndata: {\"type\":\"telemetry\",\"seq\":9,\"ts\":2,\"topic\":\"telemetry.vehicle\",\"data\":{\"speed\":1}}");
                    for (int k = 0; k < 100; k++) Thread.sleep(50);
                    ex.close();
                }
            } catch (Throwable ignored) { }
        });
        srv.createContext("/api/link/unregister", ex -> { ex.getRequestBody().readAllBytes(); byte[] rb = "{\"success\":true}".getBytes(); ex.sendResponseHeaders(200, rb.length); ex.getResponseBody().write(rb); ex.close(); });
        srv.start();
        ActiveLinkClient c = new ActiveLinkClient("http://127.0.0.1:" + port, "tok", "com.test.resume", "Resume Test", "1.0", msg -> msgs.add(msg));
        c.subscribeEdge("signal.turn").start();
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end && (streams.get() < 2 || msgs.stream().noneMatch(s -> s.contains("\"type\":\"telemetry\"")))) Thread.sleep(50);
        c.stop();
        Thread.sleep(200);
        srv.stop(0); pool.shutdownNow();
        check(regs.get() >= 1, "registered once or more (regs=" + regs.get() + ")");
        check(streams.get() >= 2, "reconnected SSE stream (streams=" + streams.get() + ")");
        check(queries.size() >= 2 && !queries.get(0).contains("lastSeq="), "first stream has no lastSeq: " + (queries.isEmpty() ? "none" : queries.get(0)));
        check(queries.size() >= 2 && queries.get(1).contains("lastSeq=7"), "second stream carries lastSeq=7: " + (queries.size() >= 2 ? queries.get(1) : "none"));
        check(msgs.stream().anyMatch(s -> s.contains("\"value\":\"left\"")), "event before disconnect delivered");
        check(msgs.stream().anyMatch(s -> s.contains("\"type\":\"telemetry\"")), "telemetry after reconnect delivered");
        boolean helloOnce = msgs.stream().filter(s -> s.contains("\"type\":\"hello\"")).count() == 2;
        check(helloOnce, "both hello frames delivered to handler (control seq ignored for cursor)");
    }

    static void testEpochResetAfterRestart() throws Exception {
        System.out.println("--- C2 server restart: epoch change resets cursor and re-registers ---");
        ExecutorService pool = Executors.newCachedThreadPool();
        AtomicInteger epochGen = new AtomicInteger(1);
        AtomicInteger streams = new AtomicInteger();
        List<String> queries = Collections.synchronizedList(new ArrayList<String>());
        List<String> msgs = Collections.synchronizedList(new ArrayList<String>());
        AtomicReference<String> recoveredQuery = new AtomicReference<String>();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.setExecutor(pool);
        int port = srv.getAddress().getPort();
        srv.createContext("/api/link/register", ex -> {
            ex.getRequestBody().readAllBytes();
            int g = epochGen.get();
            byte[] rb = regResp("E" + g, "c" + g, "s" + g).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, rb.length);
            ex.getResponseBody().write(rb);
            ex.close();
        });
        srv.createContext("/api/link/stream", ex -> {
            String q = ex.getRequestURI().getRawQuery();
            if (q == null) q = "";
            queries.add(q);
            int n = streams.incrementAndGet();
            int g = epochGen.get();
            boolean currentSession = q.contains("clientId=c" + g + "&") || q.endsWith("clientId=c" + g);
            try {
                if (!currentSession) {
                    byte[] rb = "{\"success\":false,\"code\":404,\"error\":\"session expired\"}".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(404, rb.length);
                    ex.getResponseBody().write(rb);
                    ex.close();
                    return;
                }
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                write(ex, "");
                OutputStream os = ex.getResponseBody();
                if (g == 1) {
                    send(os, "id: 1\ndata: {\"type\":\"hello\",\"protocol\":\"c11-link/1\",\"epoch\":\"E1\",\"seq\":1,\"latestSeq\":0}");
                    send(os, "id: 50\ndata: {\"type\":\"event\",\"seq\":50,\"ts\":1,\"topic\":\"signal.turn\",\"value\":\"before-restart\"}");
                    Thread.sleep(120);
                    epochGen.set(2); // 模拟底座进程重启：epoch 变化、旧会话失效
                    ex.close();
                } else {
                    recoveredQuery.set(q);
                    send(os, "id: 1\ndata: {\"type\":\"hello\",\"protocol\":\"c11-link/1\",\"epoch\":\"E2\",\"seq\":1,\"latestSeq\":0}");
                    send(os, "id: 2\ndata: {\"type\":\"event\",\"seq\":2,\"ts\":2,\"topic\":\"signal.turn\",\"value\":\"after-restart\"}");
                    for (int k = 0; k < 100; k++) Thread.sleep(50);
                    ex.close();
                }
            } catch (Throwable ignored) { }
        });
        srv.createContext("/api/link/unregister", ex -> { ex.getRequestBody().readAllBytes(); byte[] rb = "{\"success\":true}".getBytes(); ex.sendResponseHeaders(200, rb.length); ex.getResponseBody().write(rb); ex.close(); });
        srv.start();
        ActiveLinkClient c = new ActiveLinkClient("http://127.0.0.1:" + port, "tok", "com.test.restart", "Restart Test", "1.0", msg -> msgs.add(msg));
        c.subscribeEdge("signal.turn").start();
        long end = System.currentTimeMillis() + 7000;
        while (System.currentTimeMillis() < end && (recoveredQuery.get() == null || msgs.stream().noneMatch(s -> s.contains("after-restart")))) Thread.sleep(50);
        c.stop();
        Thread.sleep(250);
        srv.stop(0); pool.shutdownNow();
        check(msgs.stream().anyMatch(s -> s.contains("before-restart")), "old epoch event delivered before restart");
        check(recoveredQuery.get() != null, "client re-registered after restart and opened new stream (queries=" + queries + ")");
        check(recoveredQuery.get() != null && !recoveredQuery.get().contains("lastSeq="), "new-epoch stream carries no stale lastSeq: " + recoveredQuery.get());
        check(msgs.stream().anyMatch(s -> s.contains("after-restart")), "event from new epoch delivered");
        boolean anyOldCursor = false;
        for (String q : queries) {
            int idx = queries.indexOf(q);
            if (recoveredQuery.get() != null && q.equals(recoveredQuery.get())) continue;
            // 重启前的合法重连请求可能仍携带 lastSeq=50；重启后的请求不得携带 50。
            if (q.contains("clientId=c2") && q.contains("lastSeq=50")) anyOldCursor = true;
        }
        check(!anyOldCursor, "no new-epoch stream sent stale lastSeq=50");
    }
}
