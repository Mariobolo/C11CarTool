import com.c11.cartool.C11dClient;
import com.c11.cartool.link.MiniJson;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * C11dClient 离线 JVM 测试：本地假 c11d server（127.0.0.1 随机端口）验证协议/字段/错误路径。
 * 不依赖车机与 Android。
 */
public class C11dClientTest {
    static int checks = 0, failures = 0;
    static void check(boolean cond, String msg) {
        checks++;
        if (!cond) { failures++; System.out.println("FAIL " + msg); }
        else System.out.println("PASS " + msg);
    }

    static final String TOKEN = "test-token-abc123";
    static volatile boolean stop = false;

    static String handle(String line) {
        Map<String, Object> req;
        try { req = MiniJson.parseObject(line); } catch (Throwable t) { req = null; }
        Map<String, Object> resp = new LinkedHashMap<>();
        if (req == null) { resp.put("ok", false); resp.put("error", "invalid json"); return MiniJson.stringify(resp); }
        String tok = String.valueOf(req.get("token"));
        if (!TOKEN.equals(tok)) {
            resp.put("ok", false); resp.put("error", "unauthorized"); resp.put("channel", "c11d");
            return MiniJson.stringify(resp);
        }
        String op = String.valueOf(req.get("op"));
        resp.put("id", req.get("id"));
        resp.put("channel", "c11d");
        if ("ping".equals(op)) {
            resp.put("ok", true); resp.put("pong", true); resp.put("version", "0.1.0-test");
        } else if ("status".equals(op)) {
            resp.put("ok", true); resp.put("pid", 12345); resp.put("workers", 4); resp.put("queue", 0);
            resp.put("version", "0.1.0-test");
        } else if ("exec".equals(op)) {
            String cmd = String.valueOf(req.get("cmd"));
            long tmo = req.get("timeoutMs") instanceof Number ? ((Number) req.get("timeoutMs")).longValue() : 5000L;
            long mo = req.get("maxOutput") instanceof Number ? ((Number) req.get("maxOutput")).longValue() : 65536L;
            if (cmd.equals("id")) {
                resp.put("ok", true); resp.put("exit", 0); resp.put("out", "uid=0(root) gid=0(root)\n"); resp.put("err", "");
                resp.put("durationMs", 3); resp.put("timeout", false); resp.put("truncated", false);
            } else if (cmd.startsWith("echo ")) {
                resp.put("ok", true); resp.put("exit", 0); resp.put("out", cmd.substring(5) + "\n"); resp.put("err", "");
                resp.put("durationMs", 2); resp.put("timeout", false); resp.put("truncated", false);
            } else if (cmd.equals("exit 7")) {
                resp.put("ok", false); resp.put("exit", 7); resp.put("out", ""); resp.put("err", "");
                resp.put("durationMs", 2); resp.put("timeout", false); resp.put("truncated", false);
            } else if (cmd.equals("sleep 5") && tmo <= 1000) {
                resp.put("ok", false); resp.put("exit", 124); resp.put("out", ""); resp.put("err", "");
                resp.put("durationMs", 850); resp.put("timeout", true); resp.put("truncated", false);
            } else if (cmd.equals("big")) {
                StringBuilder sb = new StringBuilder(); for (int i = 0; i < 500; i++) sb.append('A');
                resp.put("ok", true); resp.put("exit", 0); resp.put("out", sb.substring(0, (int) Math.min(mo, 500)));
                resp.put("err", ""); resp.put("durationMs", 5); resp.put("timeout", false); resp.put("truncated", mo < 500);
            } else {
                resp.put("ok", true); resp.put("exit", 0); resp.put("out", "ok\n"); resp.put("err", "");
                resp.put("durationMs", 1); resp.put("timeout", false); resp.put("truncated", false);
            }
        } else {
            resp.put("ok", false); resp.put("error", "unknown op");
        }
        return MiniJson.stringify(resp);
    }

    public static void main(String[] args) throws Exception {
        ServerSocket ss = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        int port = ss.getLocalPort();
        Thread srv = new Thread(() -> {
            try {
                while (!stop) {
                    Socket s = ss.accept();
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        String line = br.readLine();
                        if (line != null) {
                            String out = handle(line);
                            OutputStream os = s.getOutputStream();
                            os.write((out + "\n").getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        }
                    } catch (Throwable ignored) { } finally { try { s.close(); } catch (Throwable ignored) { } }
                }
            } catch (Throwable ignored) { }
        });
        srv.setDaemon(true); srv.start();

        C11dClient c = new C11dClient("127.0.0.1", port, TOKEN, 1500);
        C11dClient.Result r;

        r = c.ping();
        check(r.ok && r.pong && "c11d".equals(r.channel), "ping ok+pong+channel: " + r);

        r = c.status();
        check(r.ok && r.pid == 12345 && r.workers == 4 && r.queue == 0, "status fields: " + r);

        r = c.exec("id", 3000);
        check(r.ok && r.exit == 0 && r.out.contains("uid=0") && r.durationMs == 3, "exec id: " + r);

        r = c.exec("echo hello-c11d", 3000);
        check(r.ok && r.exit == 0 && r.out.trim().equals("hello-c11d"), "exec echo: " + r);

        r = c.exec("exit 7", 3000);
        check(!r.ok && r.exit == 7 && !r.timeout, "exit 7: " + r);

        r = c.exec("sleep 5", 800);
        check(!r.ok && r.exit == 124 && r.timeout, "timeout -> 124/timeout: " + r);

        r = c.exec("big", 3000, 256);
        check(r.ok && r.truncated && r.out.length() == 256, "truncated maxOutput=256: " + r + " len=" + r.out.length());

        C11dClient bad = new C11dClient("127.0.0.1", port, "wrong-token", 1500);
        r = bad.ping();
        check(!r.ok && r.error.equals("unauthorized"), "wrong token -> unauthorized: " + r);

        // dead port -> io error
        int deadPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { deadPort = tmp.getLocalPort(); }
        C11dClient dead = new C11dClient("127.0.0.1", deadPort, TOKEN, 500);
        r = dead.ping();
        check(!r.ok && r.error.startsWith("io:"), "dead port -> io error: " + r);

        stop = true;
        try { ss.close(); } catch (Throwable ignored) { }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        if (failures != 0) System.exit(1);
        System.out.println("ALL C11D CLIENT TESTS PASSED");
    }
}
