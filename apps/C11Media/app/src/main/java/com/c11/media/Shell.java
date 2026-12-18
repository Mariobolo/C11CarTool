package com.c11.media;

import android.content.Context;
import android.util.Log;

/**
 * 命令执行通道 —— 走 C11Privilege 权限底座（[v0.1.0]）
 *
 * <h3>★ 改造说明</h3>
 * <p>原实现（`com.c11.media.Shell`）依赖 Shizuku：</p>
 * <pre>
 *   Shizuku.newProcess(["sh","-c",cmd], null, null)
 * </pre>
 *
 * <p>现在改为调用我们自己的权限底座 HTTP 接口（端口 8092）：</p>
 * <pre>
 *   GET http://127.0.0.1:8092/api/exec?t=&lt;当前每日token&gt;&amp;cmd=&lt;urlencoded&gt;
 * </pre>
 *
 * <h3>为什么不用 Shizuku</h3>
 * <ol>
 *   <li>Shizuku 需要用户额外装 App + 每次授权</li>
 *   <li>我们的底座是自研的，能力更强（leapmotor 域 uid=0）</li>
 *   <li>减少 40 个第三方类，APK 体积显著下降</li>
 * </pre>
 *
 * <h3>降级策略</h3>
 * <p>底座不可用时，退化为本地 shell（能力弱但不会崩溃）。</p>
 *
 * @see <a href="../../../../../docs/PROTOCOL.md">PROTOCOL.md</a>
 */
public final class Shell {

    private static final String TAG = "C11MEDIA";

    /** 权限底座端口（规范固定，见 docs/PROTOCOL.md） */
    private static final int PRIV_PORT = 8092;
    /** 当前每日 token（从 /api/info 引导，经 MediaBase 缓存；敏感接口必须携带）。 */
    private static String privToken() {
        String t = com.c11.media.base.MediaBase.currentToken();
        return t == null ? "" : t;
    }

    private Shell() { }

    /**
     * 底座是否可用。
     *
     * <p>原方法名 {@code shizukuOk()} 保留语义：判断"有没有执行通道"。</p>
     */
    public static boolean shizukuOk() {
        return available(null);
    }

    /**
     * 是否有可用的执行通道。
     *
     * @param ctx 未使用（保留签名兼容原调用方）
     */
    public static boolean available(Context ctx) {
        // 1. 底座可用？
        try {
            String r = httpGet(PRIV_PORT,
                    "/api/info?t=" + privToken(), 1500);
            if (r != null && r.contains("\"success\":true")) {
                return true;
            }
        } catch (Throwable ignored) { }

        // 2. 本地 shell 兜底（能力弱，但至少能跑）
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", "echo ok"});
            int exit = p.waitFor();
            return exit == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 执行命令。
     *
     * <p>★ 返回值语义与原实现一致：返回 stdout 字符串（不含 stderr）。</p>
     *
     * @param ctx 未使用
     * @param cmd 要执行的命令
     * @return 命令输出；失败返回空串
     */
    public static String run(Context ctx, String cmd) {
        // ★ 优先走权限底座
        try {
            String enc = java.net.URLEncoder.encode(cmd, "UTF-8");
            String body = httpGet(PRIV_PORT,
                    "/api/exec?t=" + privToken() + "&cmd=" + enc + "&timeout=15000",
                    20000);
            if (body != null) {
                // 从 JSON 里取 out 字段
                String out = jsonString(body, "out");
                if (out != null) {
                    Log.d(TAG, "exec[priv] " + cmd + " -> " + out.length() + " chars");
                    return out;
                }
            }
            Log.w(TAG, "底座返回异常: " + (body == null ? "null" : truncate(body, 200)));
        } catch (Throwable t) {
            Log.w(TAG, "底座调用失败，降级本地: " + t);
        }

        // 降级：本地 shell
        return localRun(cmd);
    }

    /**
     * 当前通道名称（供 UI 显示）。
     */
    public static String channel(Context ctx) {
        try {
            String r = httpGet(PRIV_PORT, "/api/info?t=" + privToken(), 1500);
            if (r != null && r.contains("\"success\":true")) {
                return "C11Privilege 底座";
            }
        } catch (Throwable ignored) { }
        return "本地 shell（降级）";
    }

    // ══════════════════════════════════════════════════════════════
    // 内部实现
    // ══════════════════════════════════════════════════════════════

    /** 本地 shell 执行（降级路径） */
    private static String localRun(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.InputStream is = p.getInputStream();
            byte[] buf = new byte[4096];
            long deadline = System.currentTimeMillis() + 8000;
            p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
            int n;
            while ((n = is.read(buf)) > 0 && System.currentTimeMillis() < deadline) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Log.w(TAG, "local exec fail: " + t);
            return "";
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
        }
    }

    /** 简易 HTTP GET（不引入额外依赖） */
    private static String httpGet(int port, String path, int timeoutMs) {
        java.net.Socket sock = null;
        try {
            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), timeoutMs);
            sock.setSoTimeout(timeoutMs);

            String req = "GET " + path + " HTTP/1.0\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "X-C11-Client: com.c11.media\r\n"
                    + "Connection: close\r\n\r\n";
            sock.getOutputStream().write(req.getBytes("UTF-8"));
            sock.getOutputStream().flush();

            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.InputStream is = sock.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);

            String resp = new String(bos.toByteArray(), "UTF-8");
            // 去掉 HTTP 头
            int idx = resp.indexOf("\r\n\r\n");
            return idx >= 0 ? resp.substring(idx + 4) : resp;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
        }
    }

    /** 从 JSON 取字符串字段（极简解析，避免引入 JSON 库） */
    private static String jsonString(String json, String key) {
        if (json == null) return null;
        String pat = "\"" + key + "\":\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int start = i + pat.length();
        StringBuilder sb = new StringBuilder();
        for (int j = start; j < json.length(); j++) {
            char c = json.charAt(j);
            if (c == '\\' && j + 1 < json.length()) {
                char n = json.charAt(j + 1);
                if (n == 'n') { sb.append('\n'); j++; }
                else if (n == 't') { sb.append('\t'); j++; }
                else if (n == 'r') { sb.append('\r'); j++; }
                else if (n == '"') { sb.append('"'); j++; }
                else if (n == '\\') { sb.append('\\'); j++; }
                else { sb.append(n); j++; }
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }
}
