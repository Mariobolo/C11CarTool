package com.c11.dvr.remote;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * [0.1.0-rc.25 远程查看准备] 远端中转配置安全策略（纯 Java，无 Android/网络依赖）。
 *
 * <p>不编译任何默认中转地址或令牌进安装包；由本机用户在运行时显式配置并启用。
 * 约束：</p>
 * <ul>
 *   <li>中转 URL 必须是 {@code wss://}（强制 TLS，拒绝 ws/http/https）；不得带 userInfo（避免凭据进 URL/日志）；
 *       不得带 fragment/控制字符/空白；host 只允许主机名/IPv4 字符；</li>
 *   <li>设备令牌长度 24–512、仅可打印非空白 ASCII（防 CRLF 头注入）；</li>
 *   <li>{@link #toString()}/{@link #redactedSummary()} 永不输出令牌原文或 URL 查询串；</li>
 *   <li>默认 {@code enabled=false}，未启用时 {@link #isUsable()} 为 false，控制面必须拒绝连接。</li>
 * </ul>
 *
 * <p>边界：本类只是配置校验/脱敏策略，不含 TLS/WebSocket 客户端、中转服务端、登录/鉴权实现。</p>
 */
public final class RemoteRelayConfig {
    public static final int MIN_TOKEN_LENGTH = 24;
    public static final int MAX_TOKEN_LENGTH = 512;

    private final boolean enabled;
    private final String relayUrl;
    private final String host;
    private final String path;
    private final String token;
    private final String userAgent;

    private RemoteRelayConfig(boolean enabled, String relayUrl, String host, String path, String token, String userAgent) {
        this.enabled = enabled;
        this.relayUrl = relayUrl;
        this.host = host;
        this.path = path;
        this.token = token;
        this.userAgent = userAgent;
    }

    /**
     * 校验并创建配置；任何非法输入抛 {@link IllegalArgumentException}（不吞错、不静默补全）。
     */
    public static RemoteRelayConfig create(boolean enabled, String relayUrl, String deviceToken) {
        return create(enabled, relayUrl, deviceToken, null);
    }

    /**
     * 校验并创建配置，可指定 WebSocket Upgrade 的 User-Agent（null/空使用默认值）。
     * 魔搭网关可能拒绝默认客户端 UA 的 WebSocket 请求（403），实际部署时可在运行时按实测结果配置兼容 UA。
     */
    public static RemoteRelayConfig create(boolean enabled, String relayUrl, String deviceToken, String userAgent) {
        if (relayUrl == null) throw new IllegalArgumentException("relayUrl required");
        if (deviceToken == null) throw new IllegalArgumentException("deviceToken required");
        for (int i = 0; i < relayUrl.length(); i++) {
            char c = relayUrl.charAt(i);
            if (Character.isWhitespace(c) || c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("relayUrl contains whitespace/control char");
            }
        }
        final URI uri;
        try {
            uri = new URI(relayUrl);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("invalid relayUrl syntax");
        }
        if (!uri.isAbsolute() || uri.isOpaque()) throw new IllegalArgumentException("relayUrl must be absolute");
        if (!"wss".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("relayUrl must use wss:// (TLS required)");
        }
        if (uri.getUserInfo() != null) throw new IllegalArgumentException("userInfo in relayUrl is forbidden");
        if (uri.getFragment() != null) throw new IllegalArgumentException("fragment in relayUrl is forbidden");
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new IllegalArgumentException("relayUrl host required");
        if (!host.matches("[A-Za-z0-9.-]+")) throw new IllegalArgumentException("relayUrl host invalid");
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            throw new IllegalArgumentException("relayUrl host invalid");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) throw new IllegalArgumentException("relayUrl port invalid");
        String p = uri.getPath();
        if (p == null || p.isEmpty()) p = "/";
        if (!p.startsWith("/")) throw new IllegalArgumentException("relayUrl path invalid");

        if (deviceToken.isEmpty()) throw new IllegalArgumentException("deviceToken empty");
        if (deviceToken.length() < MIN_TOKEN_LENGTH || deviceToken.length() > MAX_TOKEN_LENGTH) {
            throw new IllegalArgumentException("deviceToken length must be " + MIN_TOKEN_LENGTH + ".." + MAX_TOKEN_LENGTH);
        }
        for (int i = 0; i < deviceToken.length(); i++) {
            char c = deviceToken.charAt(i);
            if (c <= 0x20 || c >= 0x7F) throw new IllegalArgumentException("deviceToken has invalid char");
        }
        String ua = (userAgent == null || userAgent.isEmpty()) ? RemoteWebSocketHandshake.DEFAULT_USER_AGENT : userAgent;
        if (!RemoteWebSocketHandshake.validUserAgent(ua)) throw new IllegalArgumentException("userAgent invalid");
        return new RemoteRelayConfig(enabled, relayUrl, host.toLowerCase(Locale.US), p, deviceToken, ua);
    }

    public boolean enabled() { return enabled; }
    /** 是否可发起连接：必须由本机用户启用。 */
    public boolean isUsable() { return enabled; }
    public String relayUrl() { return relayUrl; }
    public String relayHost() { return host; }
    public String relayPath() { return path; }
    /** Upgrade 请求使用的 User-Agent（非凭据）。 */
    public String userAgent() { return userAgent; }

    /** 仅供未来 TLS/WS 连接代码取用；不得写入日志/异常文本/UI。 */
    public String deviceTokenForConnect() { return token; }

    /** 可安全输出的摘要（不含令牌、不含 URL 查询串/路径参数）。 */
    public String redactedSummary() {
        return "RemoteRelayConfig{enabled=" + enabled + ", host=" + host + ", path=" + path
                + ", token=***(len=" + token.length() + ")}";
    }

    @Override public String toString() { return redactedSummary(); }
}
