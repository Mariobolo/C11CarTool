package com.c11.dvr.remote;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * [0.1.0-rc.25 远程查看准备] RFC 6455 客户端握手纯函数（无 socket/TLS/网络实现）。
 *
 * <p>提供：16 字节随机 Sec-WebSocket-Key、客户端 HTTP Upgrade 请求构造（可带 X-Device-Token 头，
 * 拒绝 CRLF 注入）、Sec-WebSocket-Accept 计算（RFC 示例向量校验）与 101 响应严格校验。
 * 未接入真实 WSS 客户端；不发送任何网络数据。</p>
 */
public final class RemoteWebSocketHandshake {
    public static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    public static final String DEFAULT_USER_AGENT = "C11Dvr-Remote/0.1";
    public static final int MAX_USER_AGENT_LENGTH = 200;

    private RemoteWebSocketHandshake() { }

    private static boolean hasCrlf(String s) {
        return s != null && (s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\0') >= 0);
    }

    private static boolean validTokenHeaderValue(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7F) return false;
        }
        return true;
    }

    /** User-Agent 可含空格/斜杠/点号等可见 ASCII，但不得含 CR/LF/NUL/其他控制或非 ASCII 字符。 */
    static boolean validUserAgent(String s) {
        if (s == null || s.isEmpty() || s.length() > MAX_USER_AGENT_LENGTH) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    /** RFC 6455：Base64(SHA-1(key + GUID))。 */
    public static String accept(String key) {
        if (key == null || key.isEmpty() || hasCrlf(key)) throw new IllegalArgumentException("invalid key");
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] d = sha1.digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 生成 16 字节随机 Sec-WebSocket-Key（Base64，24 字符）。 */
    public static String newKey() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    public static String buildRequest(String host, String path, String key) {
        return buildRequest(host, path, key, null);
    }

    /**
     * 构造客户端 Upgrade 请求。host/path/key/deviceToken 均拒绝 CR/LF/NUL；deviceToken 为空时不加头。
     */
    public static String buildRequest(String host, String path, String key, String deviceToken) {
        return buildRequest(host, path, key, deviceToken, DEFAULT_USER_AGENT);
    }

    /**
     * 构造带可配置 User-Agent 的客户端 Upgrade 请求。userAgent 为空时使用 DEFAULT_USER_AGENT；
     * 非法字符（CR/LF/NUL、控制字符、非 ASCII、超长）抛 IllegalArgumentException。
     */
    public static String buildRequest(String host, String path, String key, String deviceToken, String userAgent) {
        if (host == null || host.isEmpty() || hasCrlf(host) || host.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("invalid host");
        }
        if (path == null || !path.startsWith("/") || hasCrlf(path) || path.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("invalid path");
        }
        if (key == null || key.isEmpty() || hasCrlf(key) || key.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("invalid key");
        }
        if (deviceToken != null && !deviceToken.isEmpty() && !validTokenHeaderValue(deviceToken)) {
            throw new IllegalArgumentException("invalid device token header value");
        }
        String ua = (userAgent == null || userAgent.isEmpty()) ? DEFAULT_USER_AGENT : userAgent;
        if (!validUserAgent(ua)) throw new IllegalArgumentException("invalid user agent header value");
        StringBuilder sb = new StringBuilder();
        sb.append("GET ").append(path).append(" HTTP/1.1\r\n");
        sb.append("Host: ").append(host).append("\r\n");
        sb.append("Upgrade: websocket\r\n");
        sb.append("Connection: Upgrade\r\n");
        sb.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        sb.append("Sec-WebSocket-Version: 13\r\n");
        if (deviceToken != null && !deviceToken.isEmpty()) {
            sb.append("X-Device-Token: ").append(deviceToken).append("\r\n");
        }
        sb.append("User-Agent: ").append(ua).append("\r\n");
        sb.append("\r\n");
        return sb.toString();
    }

    /**
     * 严格校验服务端 101 响应：状态 101；Upgrade: websocket；Connection 含 upgrade；Sec-WebSocket-Accept == accept(key)。
     * 任何缺失/不匹配返回 false（不抛异常）。
     */
    public static boolean verifyResponse(String rawResponse, String key) {
        if (rawResponse == null || key == null || key.isEmpty()) return false;
        try {
            String[] lines = rawResponse.replace("\r\n", "\n").split("\n");
            if (lines.length < 2) return false;
            String statusLine = lines[0].trim();
            if (!statusLine.startsWith("HTTP/1.1 101") && !statusLine.startsWith("HTTP/1.0 101")) return false;
            boolean upgradeOk = false, connOk = false;
            String acceptVal = null;
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.isEmpty()) break;
                int idx = line.indexOf(':');
                if (idx <= 0) continue;
                String name = line.substring(0, idx).trim().toLowerCase(Locale.US);
                String val = line.substring(idx + 1).trim();
                if ("upgrade".equals(name)) upgradeOk = "websocket".equalsIgnoreCase(val);
                else if ("connection".equals(name)) connOk = val.toLowerCase(Locale.US).contains("upgrade");
                else if ("sec-websocket-accept".equals(name)) acceptVal = val;
            }
            return upgradeOk && connOk && accept(key).equals(acceptVal);
        } catch (Throwable t) {
            return false;
        }
    }
}
