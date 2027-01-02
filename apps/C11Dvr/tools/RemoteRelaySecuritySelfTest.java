import com.c11.dvr.remote.RemoteRelayConfig;
import com.c11.dvr.remote.RemoteWebSocketHandshake;

/** [0.1.0-rc.25] 远程查看安全配置 + RFC6455 握手纯函数自测（无网络/TLS）。 */
public final class RemoteRelaySecuritySelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static boolean iae(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }

    public static void main(String[] args) {
        final String tok = "abcdefghijklmnopqrstuvwxyz0123456789_-TOKEN";
        // ---- RemoteRelayConfig ----
        RemoteRelayConfig c = RemoteRelayConfig.create(true, "wss://relay.example.com/ws/device", tok);
        ok("valid wss config enabled/usable/host/path",
                c.enabled() && c.isUsable() && "relay.example.com".equals(c.relayHost())
                        && "/ws/device".equals(c.relayPath()) && c.relayUrl().startsWith("wss://"));
        ok("token accessible for connect only exact", tok.equals(c.deviceTokenForConnect()));
        ok("redacted summary/toString hide token", !c.redactedSummary().contains(tok)
                && !c.toString().contains(tok) && c.toString().contains("token=***")
                && c.toString().contains("host=relay.example.com"));
        RemoteRelayConfig off = RemoteRelayConfig.create(false, "wss://relay.example.com/ws/device", tok);
        ok("disabled config not usable", !off.enabled() && !off.isUsable());
        ok("wss custom port accepted", RemoteRelayConfig.create(true, "wss://relay.example.com:8443/ws/device", tok).relayHost().equals("relay.example.com"));
        ok("wss uppercase scheme accepted + host lowercased",
                "relay.example.com".equals(RemoteRelayConfig.create(true, "WSS://Relay.Example.COM/ws", tok).relayHost()));
        ok("empty path normalized to /", "/".equals(RemoteRelayConfig.create(true, "wss://relay.example.com", tok).relayPath()));

        ok("ws:// rejected (TLS required)", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "ws://relay.example.com/ws/device", tok); } }));
        ok("http:// / https:// rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "https://relay.example.com/ws", tok); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "http://relay.example.com/ws", tok); } }));
        ok("userInfo in URL rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://user:pass@relay.example.com/ws", tok); } }));
        ok("fragment rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws#frag", tok); } }));
        ok("whitespace/CRLF in URL rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws device", tok); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws\r\nX: y", tok); } }));
        ok("missing/relative URL rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, null, tok); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "/ws/device", tok); } }));
        ok("invalid host/port rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://bad_host!/ws", tok); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com:0/ws", tok); } }));
        ok("short token rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws", "short"); } }));
        ok("too long token rejected", iae(new Runnable() { public void run() {
            StringBuilder sb = new StringBuilder(); for (int i = 0; i < 600; i++) sb.append('a');
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws", sb.toString()); } }));
        ok("token newline/space/control rejected", iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws", "abcdefghijklmnopqrstuvwx\r\n"); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws", "abcdefghijklmnopqrstuvw xyz"); } })
                && iae(new Runnable() { public void run() {
            RemoteRelayConfig.create(true, "wss://relay.example.com/ws", null); } }));
        ok("24-char token boundary accepted", RemoteRelayConfig.create(true,
                "wss://relay.example.com/ws", "abcdefghijklmnopqrstuvwx").isUsable());

        // ---- RFC6455 handshake ----
        String rfcKey = "dGhlIHNhbXBsZSBub25jZQ==";
        ok("RFC6455 accept vector", "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=".equals(RemoteWebSocketHandshake.accept(rfcKey)));
        String k1 = RemoteWebSocketHandshake.newKey(), k2 = RemoteWebSocketHandshake.newKey();
        ok("generated key 24 chars base64 and distinct", k1.length() == 24 && k2.length() == 24 && !k1.equals(k2));
        String req = RemoteWebSocketHandshake.buildRequest("relay.example.com", "/ws/device", rfcKey, "tok_ABC-1234567890");
        ok("request line + required headers",
                req.startsWith("GET /ws/device HTTP/1.1\r\nHost: relay.example.com\r\n")
                        && req.contains("Upgrade: websocket\r\n") && req.contains("Connection: Upgrade\r\n")
                        && req.contains("Sec-WebSocket-Key: " + rfcKey + "\r\n")
                        && req.contains("Sec-WebSocket-Version: 13\r\n")
                        && req.contains("X-Device-Token: tok_ABC-1234567890\r\n") && req.endsWith("\r\n\r\n"));
        ok("request without token omits header", !RemoteWebSocketHandshake.buildRequest("h", "/p", rfcKey).contains("X-Device-Token"));
        ok("request CRLF injection rejected in host/path/token",
                iae(new Runnable() { public void run() {
            RemoteWebSocketHandshake.buildRequest("h\r\nX: y", "/p", rfcKey); } })
                && iae(new Runnable() { public void run() {
            RemoteWebSocketHandshake.buildRequest("h", "/p\r\nX: y", rfcKey); } })
                && iae(new Runnable() { public void run() {
            RemoteWebSocketHandshake.buildRequest("h", "/p", rfcKey, "tok\r\nX: y"); } })
                && iae(new Runnable() { public void run() {
            RemoteWebSocketHandshake.buildRequest("h", "no-slash", rfcKey); } }));

        final String acceptVal = RemoteWebSocketHandshake.accept(rfcKey);
        String goodResp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptVal + "\r\n\r\n";
        ok("valid 101 response accepted", RemoteWebSocketHandshake.verifyResponse(goodResp, rfcKey));
        ok("case-insensitive Connection: keep-alive, Upgrade accepted",
                RemoteWebSocketHandshake.verifyResponse(goodResp.replace("Connection: Upgrade", "Connection: keep-alive, upgrade"), rfcKey));
        ok("wrong accept rejected", !RemoteWebSocketHandshake.verifyResponse(
                goodResp.replace(acceptVal, "AAAAAAAAAAAAAAAAAAAAAAAAAAA="), rfcKey));
        ok("non-101 status rejected (200/403/400)",
                !RemoteWebSocketHandshake.verifyResponse(goodResp.replace("101 Switching Protocols", "200 OK"), rfcKey)
                        && !RemoteWebSocketHandshake.verifyResponse(goodResp.replace("101 Switching Protocols", "403 Forbidden"), rfcKey));
        ok("missing Upgrade/Connection/Accept rejected",
                !RemoteWebSocketHandshake.verifyResponse(goodResp.replace("Upgrade: websocket\r\n", ""), rfcKey)
                        && !RemoteWebSocketHandshake.verifyResponse(goodResp.replace("Connection: Upgrade\r\n", ""), rfcKey)
                        && !RemoteWebSocketHandshake.verifyResponse("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n", rfcKey));
        ok("null/garbage response rejected safely", !RemoteWebSocketHandshake.verifyResponse(null, rfcKey)
                && !RemoteWebSocketHandshake.verifyResponse("garbage", rfcKey)
                && !RemoteWebSocketHandshake.verifyResponse(goodResp, null));
        boolean badKey = false;
        try { RemoteWebSocketHandshake.accept("bad\r\nkey"); } catch (IllegalArgumentException e) { badKey = true; }
        ok("accept rejects CRLF key", badKey);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
