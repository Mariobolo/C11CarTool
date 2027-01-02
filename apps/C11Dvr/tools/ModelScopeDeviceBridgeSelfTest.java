package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** 纯内存假 Transport/Source + 可控时钟；不联网、不接触相机/车机。 */
public final class ModelScopeDeviceBridgeSelfTest {
    private static int pass = 0, fail = 0;
    private static final String STATE_FRONT = "{\"type\":\"state\",\"state\":\"capturing\",\"channel\":\"front\"}";
    private static final String STATE_AROUND = "{\"type\":\"state\",\"state\":\"capturing\",\"channel\":\"around\"}";
    private static final String STATE_INSIDE = "{\"type\":\"state\",\"state\":\"capturing\",\"channel\":\"inside\"}";
    private static final String STATE_STOPPED = "{\"type\":\"state\",\"state\":\"stopped\"}";
    private static final String STATE_ERROR = "{\"type\":\"state\",\"state\":\"error\",\"message\":\"source start failed\"}";
    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }
    private static boolean waitFor(BooleanSupplier c, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) { if (c.getAsBoolean()) return true; Thread.sleep(15); }
        return c.getAsBoolean();
    }
    private static boolean relayRejected(String json) {
        try { RemoteViewControlCodec.decodeRelay(json); return false; }
        catch (ProtocolException expected) { return true; }
        catch (Throwable other) { return false; }
    }
    private static boolean iae(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException expected) { return true; }
    }
    private static boolean isPacket(byte[] p, int type, Boolean key, Long pts) {
        RemoteStreamPacket.Parsed m = RemoteStreamPacket.parse(p);
        if (m == null || m.type != type) return false;
        if (key != null && m.keyframe != key.booleanValue()) return false;
        if (pts != null && m.ptsUs != pts.longValue()) return false;
        return true;
    }
    /** 允许配置包被发送线程提前单独发一次；只要求存在“配置紧邻关键帧”的可解码序列。 */
    private static boolean hasConfigThenKey(List<byte[]> sent) {
        synchronized (sent) {
            for (int i = 1; i < sent.size(); i++) {
                if (isPacket(sent.get(i - 1), RemoteStreamPacket.TYPE_CONFIG, null, null)
                        && isPacket(sent.get(i), RemoteStreamPacket.TYPE_FRAME, Boolean.TRUE, null)) return true;
            }
        }
        return false;
    }
    private static boolean lastIsNonKeyFrame(List<byte[]> sent) {
        synchronized (sent) {
            if (sent.isEmpty()) return false;
            return isPacket(sent.get(sent.size() - 1), RemoteStreamPacket.TYPE_FRAME, Boolean.FALSE, null);
        }
    }
    private static long totalBytes(List<byte[]> sent) {
        synchronized (sent) {
            long n = 0;
            for (byte[] p : sent) n += p.length;
            return n;
        }
    }
    private static int countState(List<String> texts, String exact) {
        synchronized (texts) {
            int n = 0;
            for (String t : texts) if (exact.equals(t)) n++;
            return n;
        }
    }
    private static byte[][] findConfigKeyPair(List<byte[]> sent) {
        synchronized (sent) {
            for (int i = 1; i < sent.size(); i++) {
                if (isPacket(sent.get(i - 1), RemoteStreamPacket.TYPE_CONFIG, null, null)
                        && isPacket(sent.get(i), RemoteStreamPacket.TYPE_FRAME, Boolean.TRUE, null)) {
                    return new byte[][]{sent.get(i - 1), sent.get(i)};
                }
            }
        }
        return null;
    }

    private static final class FakeTransport implements ModelScopeDeviceBridge.Transport {
        final BlockingQueue<Frame> incoming = new LinkedBlockingQueue<>();
        final List<byte[]> sent = Collections.synchronizedList(new ArrayList<byte[]>());
        final List<String> texts = Collections.synchronizedList(new ArrayList<String>());
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile boolean failSend = false;

        void pushText(String json) { incoming.add(new Frame(true, RemoteWebSocketFrame.OP_TEXT, json.getBytes(StandardCharsets.UTF_8))); }
        void pushBinary(byte[] data) { incoming.add(new Frame(true, RemoteWebSocketFrame.OP_BINARY, data)); }
        @Override public void sendBinary(byte[] data) throws IOException {
            if (failSend) throw new IOException("fake send failure");
            sent.add(data.clone());
        }
        @Override public void sendText(String text) throws IOException {
            if (failSend) throw new IOException("fake send failure");
            texts.add(text);
        }
        @Override public Frame readMessage() throws IOException, ProtocolException {
            while (!closed.get()) {
                try {
                    Frame f = incoming.poll(100, TimeUnit.MILLISECONDS);
                    if (f != null) return f;
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
            return null;
        }
        @Override public boolean isClosed() { return closed.get(); }
        @Override public void close() { closed.set(true); }
    }

    private static final class FakeSource implements ModelScopeDeviceBridge.Source {
        final List<Integer> started = Collections.synchronizedList(new ArrayList<Integer>());
        volatile int stops = 0;
        volatile boolean failStart = false;
        @Override public void startChannel(int channel) throws Exception {
            if (failStart) throw new IOException("camera busy");
            started.add(channel);
        }
        @Override public void stopChannel() { stops++; }
    }

    public static void main(String[] args) {
        try {
            String TOKEN = "0123456789abcdefghijklmnopqrstuvwx";
            // 0) production connect validation before any network
            try {
                ModelScopeDeviceBridge.connect(RemoteRelayConfig.create(false, "wss://example.ms.show/ws/device", TOKEN), new FakeSource());
                fail++; System.out.println("FAIL disabled config should not connect");
            } catch (IllegalStateException expected) { pass++; System.out.println("PASS disabled config rejected before network"); }
            try {
                ModelScopeDeviceBridge.connect(RemoteRelayConfig.create(true, "wss://example.ms.show/ws/view", TOKEN), new FakeSource());
                fail++; System.out.println("FAIL wrong path should be rejected");
            } catch (IllegalArgumentException expected) { pass++; System.out.println("PASS non-/ws/device path rejected before network"); }

            FakeTransport tr = new FakeTransport();
            FakeSource src = new FakeSource();
            AtomicLong clock = new AtomicLong(1000L);
            ModelScopeDeviceBridge b = new ModelScopeDeviceBridge(tr, src, clock::get);
            b.start();
            // default disabled: watch rejected, source not started
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":1}");
            ok("control received but disabled by default", waitFor(() -> b.stats().rxControls == 1, 1500) && b.activeChannel() == -1 && src.started.isEmpty() && b.state() == RemoteViewSession.State.IDLE && !b.isUserEnabled());
            ok("offer config/frame with no active channel rejected", !b.offerConfig(new byte[]{1,2,3,4,5,6}) && !b.offerFrame(true, 1L, new byte[]{0,0,0,1,0x65}) && b.stats().droppedNoChannel == 1);

            b.setUserEnabled(true);
            clock.set(2000L);
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":2}");
            ok("watch starts source channel and becomes active", waitFor(() -> b.activeChannel() == 1, 1500) && b.state() == RemoteViewSession.State.STREAMING && src.started.equals(Collections.singletonList(1)));
            byte[] cfg = new byte[]{1,2,3,4,5,6,7};
            ok("offerConfig accepted when active", b.offerConfig(cfg));
            ok("non-key frame dropped while waiting IDR", !b.offerFrame(false, 100L, new byte[]{0,0,0,1,0x41}));
            byte[] keyAu = new byte[]{0,0,0,2,0x65,(byte)0xAA};
            ok("keyframe accepted after config", b.offerFrame(true, 123456L, keyAu));
            ok("config+keyframe transmitted in order", waitFor(() -> hasConfigThenKey(tr.sent), 1500));
            byte[][] pair = findConfigKeyPair(tr.sent);
            byte[] p0 = pair == null ? new byte[0] : pair[0];
            byte[] p1 = pair == null ? new byte[0] : pair[1];
            RemoteStreamPacket.Parsed m0 = RemoteStreamPacket.parse(p0), m1 = RemoteStreamPacket.parse(p1);
            ok("first packet is type1 config record", m0 != null && m0.type == RemoteStreamPacket.TYPE_CONFIG && java.util.Arrays.equals(m0.configRecord, cfg));
            ok("second packet is type2 keyframe pts/AVCC", m1 != null && m1.type == RemoteStreamPacket.TYPE_FRAME && m1.keyframe && m1.ptsUs == 123456L && java.util.Arrays.equals(m1.avcc, keyAu) && b.stats().txPackets >= 2);
            int sentBeforeDelta = tr.sent.size();
            ok("non-key frame sent after key", b.offerFrame(false, 163456L, new byte[]{0,0,0,1,0x41}) && waitFor(() -> tr.sent.size() > sentBeforeDelta && lastIsNonKeyFrame(tr.sent), 1500));
            long bytesExpected = totalBytes(tr.sent);
            ok("txBytes counts packet bytes", b.stats().txBytes == bytesExpected);
            ok("strict mode sends no device state text", tr.texts.isEmpty() && b.stats().txStateMessages == 0);

            // same-channel refresh: no restart
            clock.set(3000L);
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":3}");
            ok("same channel watch refreshes without restarting source", waitFor(() -> b.stats().rxControls == 3, 1500) && src.started.equals(Collections.singletonList(1)) && b.activeChannel() == 1 && b.state() == RemoteViewSession.State.STREAMING);

            // switch channel 1 -> 2: stop old then start new, queue cleared
            int sentBeforeSwitch = tr.sent.size();
            clock.set(4000L);
            tr.pushText("{\"type\":\"watch\",\"channel\":2,\"seq\":4}");
            ok("switch channel stops old and starts new", waitFor(() -> b.activeChannel() == 2, 1500) && src.started.equals(java.util.Arrays.asList(1,2)) && src.stops >= 1);
            ok("channel switch clears queued outgoing stream", tr.sent.size() == sentBeforeSwitch && b.stats().queueNeedKey);
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":2}"); // stale seq2 < lastSeq4
            ok("stale seq control ignored without changing channel/source", waitFor(() -> b.stats().rxControls == 5, 1500) && b.activeChannel() == 2 && src.started.equals(java.util.Arrays.asList(1,2)));
            // binary from server ignored; malformed control does not disconnect
            tr.pushBinary(new byte[]{9,9});
            tr.pushText("not-json");
            ok("malformed control sets error but keeps active stream", waitFor(() -> "bad control command".equals(b.stats().lastError), 1500) && b.activeChannel() == 2 && !b.isClosed());
            // valid new watch after malformed clears error
            clock.set(4500L);
            tr.pushText("{\"type\":\"watch\",\"channel\":0,\"seq\":5}");
            ok("valid watch after error recovers and starts channel0", waitFor(() -> b.activeChannel() == 0, 1500) && src.started.equals(java.util.Arrays.asList(1,2,0)) && b.stats().lastError.isEmpty());

            // stop control immediately stops source and clears queue
            int stopsBeforeStop = src.stops;
            tr.pushText("{\"type\":\"stop\",\"seq\":6}");
            ok("stop command stops source and clears channel", waitFor(() -> b.activeChannel() == -1, 1500) && src.stops > stopsBeforeStop && b.state() == RemoteViewSession.State.IDLE);
            ok("offerFrame rejected after stop", !b.offerFrame(true, 9L, new byte[]{0,0,0,1,0x65}));

            // source start failure -> fails closed, session IDLE, no active channel
            src.failStart = true;
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":7}");
            ok("source start failure stays IDLE and reports error", waitFor(() -> b.stats().lastError.startsWith("source start failed"), 1500) && b.activeChannel() == -1 && b.state() == RemoteViewSession.State.IDLE);
            src.failStart = false;
            clock.set(5000L);
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":8}");
            ok("recovers with newer seq after source failure", waitFor(() -> b.activeChannel() == 1, 1500) && b.state() == RemoteViewSession.State.STREAMING);

            // idle timeout: ticker thread uses fake clock; 3999 no stop, then 4001 stops
            long lastCtrl = b.stats().lastControlAtMs;
            int stopsBeforeIdle = src.stops;
            clock.set(lastCtrl + 3999L);
            Thread.sleep(250L);
            ok("idle before 4000ms does not stop stream", b.activeChannel() == 1 && src.stops == stopsBeforeIdle);
            clock.set(lastCtrl + 4001L);
            ok("idle beyond 4000ms auto-stops source", waitFor(() -> b.activeChannel() == -1 && src.stops > stopsBeforeIdle, 1500) && b.state() == RemoteViewSession.State.IDLE);
            clock.set(lastCtrl + 5000L);
            tr.pushText("{\"type\":\"watch\",\"channel\":1,\"seq\":9}");
            ok("re-watch after idle starts source again", waitFor(() -> b.activeChannel() == 1, 1500) && b.state() == RemoteViewSession.State.STREAMING);

            // peer disconnect: readMessage null -> close, stop source, lastError peer disconnected
            int stopsBeforePeer = src.stops;
            tr.close();
            ok("peer disconnect stops source and closes bridge", waitFor(() -> b.isClosed() && b.activeChannel() == -1 && src.stops > stopsBeforePeer, 2000) && "peer disconnected".equals(b.stats().lastError));
            b.close(); // idempotent

            // sender failure: closes bridge, stops source, reports send failed
            FakeTransport tr2 = new FakeTransport();
            FakeSource src2 = new FakeSource();
            AtomicLong c2 = new AtomicLong(10000L);
            ModelScopeDeviceBridge b2 = new ModelScopeDeviceBridge(tr2, src2, c2::get);
            b2.setUserEnabled(true);
            b2.start();
            tr2.pushText("{\"type\":\"watch\",\"channel\":0,\"seq\":1}");
            waitFor(() -> b2.activeChannel() == 0, 1500);
            b2.offerConfig(new byte[]{1,2,3});
            tr2.failSend = true;
            b2.offerFrame(true, 1L, new byte[]{0,0,0,1,0x65});
            ok("send failure closes bridge/stops source with error", waitFor(() -> b2.isClosed() && b2.activeChannel() == -1 && b2.stats().lastError.startsWith("send failed"), 2000) && src2.stops >= 1);
            b2.close();

            // local close cleanup
            FakeTransport tr3 = new FakeTransport();
            FakeSource src3 = new FakeSource();
            ModelScopeDeviceBridge b3 = new ModelScopeDeviceBridge(tr3, src3, clock::get);
            b3.setUserEnabled(true);
            b3.start();
            tr3.pushText("{\"type\":\"watch\",\"channel\":0,\"seq\":1}");
            waitFor(() -> b3.activeChannel() == 0, 1500);
            b3.close();
            ok("local close is idempotent and cleans source", b3.isClosed() && b3.activeChannel() == -1 && src3.stops >= 1 && tr3.isClosed());
            ok("local close does not claim disconnect error", "local close".equals(b3.stats().lastError));
            b3.close();

            // ================= rc.33: real LpCam/ModelScope relay control mode =================
            // 1) relay control codec: exact wire strings from LpCam 0.1.0/0.2.0 server
            RemoteViewControlCodec.RelayCommand rf = RemoteViewControlCodec.decodeRelay("{\"type\":\"watch\",\"channel\":\"front\"}");
            RemoteViewControlCodec.RelayCommand ra = RemoteViewControlCodec.decodeRelay("{\"type\":\"watch\",\"channel\":\"around\"}");
            RemoteViewControlCodec.RelayCommand ri = RemoteViewControlCodec.decodeRelay("{\"type\":\"watch\",\"channel\":\"inside\"}");
            ok("relay codec maps front/around/inside to LpCam ids 2/1/0",
                    rf.type == RemoteViewControlCodec.RelayType.WATCH && rf.channel == 2
                            && ra.type == RemoteViewControlCodec.RelayType.WATCH && ra.channel == 1
                            && ri.type == RemoteViewControlCodec.RelayType.WATCH && ri.channel == 0);
            RemoteViewControlCodec.RelayCommand rrev = RemoteViewControlCodec.decodeRelay("{ \"channel\" : \"inside\" , \"type\" : \"watch\" }");
            ok("relay codec accepts channel before type and whitespace", rrev.type == RemoteViewControlCodec.RelayType.WATCH && rrev.channel == 0);
            RemoteViewControlCodec.RelayCommand rs = RemoteViewControlCodec.decodeRelay("{\"type\":\"stop\"}");
            RemoteViewControlCodec.RelayCommand rp = RemoteViewControlCodec.decodeRelay("{\"type\":\"ping\"}");
            RemoteViewControlCodec.RelayCommand ro = RemoteViewControlCodec.decodeRelay("{\"type\":\"pong\"}");
            ok("relay codec parses seq-less stop/ping and ignores unknown type",
                    rs.type == RemoteViewControlCodec.RelayType.STOP && rp.type == RemoteViewControlCodec.RelayType.PING
                            && ro.type == RemoteViewControlCodec.RelayType.IGNORED);
            ok("relay codec rejects numeric channel/missing channel/unknown channel/extra channel/extra field/trailing/non-object/oversize",
                    relayRejected("{\"type\":\"watch\",\"channel\":0}")
                            && relayRejected("{\"type\":\"watch\"}")
                            && relayRejected("{\"type\":\"watch\",\"channel\":\"rear\"}")
                            && relayRejected("{\"type\":\"stop\",\"channel\":\"front\"}")
                            && relayRejected("{\"type\":\"stop\",\"seq\":1}")
                            && relayRejected("{\"type\":\"ping\"} x")
                            && relayRejected("[]")
                            && relayRejected("{\"type\":\"watch\",\"channel\":\"" + new String(new char[600]).replace('\0', 'a') + "\"}"));

            // 2) configurable User-Agent (gateway may reject default/absent UA)
            String rfcKey = "dGhlIHNhbXBsZSBub25jZQ==";
            String reqDefault = RemoteWebSocketHandshake.buildRequest("relay.example.com", "/ws/device", rfcKey, TOKEN);
            String reqCustom = RemoteWebSocketHandshake.buildRequest("relay.example.com", "/ws/device", rfcKey, TOKEN, "CustomAgent/1.0 (test)");
            ok("handshake includes default and custom User-Agent headers",
                    reqDefault.contains("User-Agent: " + RemoteWebSocketHandshake.DEFAULT_USER_AGENT + "\r\n")
                            && reqCustom.contains("User-Agent: CustomAgent/1.0 (test)\r\n")
                            && reqCustom.contains("X-Device-Token: " + TOKEN + "\r\n") && reqCustom.endsWith("\r\n\r\n"));
            ok("handshake rejects CR/LF/control/oversize User-Agent",
                    iae(new Runnable() { public void run() { RemoteWebSocketHandshake.buildRequest("h", "/p", rfcKey, TOKEN, "bad\r\nX: y"); } })
                            && iae(new Runnable() { public void run() { RemoteWebSocketHandshake.buildRequest("h", "/p", rfcKey, TOKEN, "bad\u0001ua"); } })
                            && iae(new Runnable() { public void run() { RemoteWebSocketHandshake.buildRequest("h", "/p", rfcKey, TOKEN, new String(new char[201]).replace('\0', 'a')); } }));
            RemoteRelayConfig cfgDefaultUa = RemoteRelayConfig.create(true, "wss://example.ms.show/ws/device", TOKEN);
            RemoteRelayConfig cfgCustomUa = RemoteRelayConfig.create(true, "wss://example.ms.show/ws/device", TOKEN, "CustomAgent/1.0");
            ok("relay config defaults UA and accepts valid custom UA",
                    RemoteWebSocketHandshake.DEFAULT_USER_AGENT.equals(cfgDefaultUa.userAgent()) && "CustomAgent/1.0".equals(cfgCustomUa.userAgent()));
            ok("relay config rejects invalid UA",
                    iae(new Runnable() { public void run() { RemoteRelayConfig.create(true, "wss://example.ms.show/ws/device", TOKEN, "bad\r\nInjected: 1"); } }));

            // 3) RELAY mode lifecycle against real server text (no seq, string channels, ping)
            FakeTransport trR = new FakeTransport();
            FakeSource srcR = new FakeSource();
            AtomicLong clockR = new AtomicLong(100000L);
            ModelScopeDeviceBridge bR = new ModelScopeDeviceBridge(trR, srcR, clockR::get, ModelScopeDeviceBridge.ControlMode.RELAY);
            bR.start();
            ok("bridge constructed in RELAY control mode", bR.controlMode() == ModelScopeDeviceBridge.ControlMode.RELAY);
            trR.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("relay watch while disabled remembered but does not start source",
                    waitFor(() -> bR.stats().rxControls == 1, 1500) && bR.activeChannel() == -1 && srcR.started.isEmpty()
                            && bR.state() == RemoteViewSession.State.IDLE && !bR.isUserEnabled());
            bR.setUserEnabled(true);
            ok("relay pending watch starts front(id2) only after explicit user enable",
                    waitFor(() -> bR.activeChannel() == 2 && trR.texts.contains(STATE_FRONT), 1500) && srcR.started.equals(Collections.singletonList(2))
                            && bR.state() == RemoteViewSession.State.STREAMING && bR.stats().lastError.isEmpty()
                            && bR.stats().txStateMessages >= 1);
            int statesAfterFront = trR.texts.size();
            trR.pushText("{\"type\":\"ping\"}");
            ok("relay ping ignored without error or stopping stream",
                    waitFor(() -> bR.stats().rxControls == 2, 1500) && bR.activeChannel() == 2
                            && bR.state() == RemoteViewSession.State.STREAMING && bR.stats().lastError.isEmpty()
                            && trR.texts.size() == statesAfterFront);
            clockR.set(clockR.get() + 10000L);
            Thread.sleep(350L);
            ok("relay persistent watch survives >4000ms without server seq renewal and emits 10s capturing heartbeat",
                    waitFor(() -> countState(trR.texts, STATE_FRONT) >= 2, 1500)
                            && bR.activeChannel() == 2 && bR.state() == RemoteViewSession.State.STREAMING && srcR.stops == 0);
            ok("relay mode media still sends 0x01 config then 0x02 keyframe with pts",
                    bR.offerConfig(new byte[]{1,2,3,4,5,6})
                            && bR.offerFrame(true, 555L, new byte[]{0,0,0,1,0x65})
                            && waitFor(() -> hasConfigThenKey(trR.sent), 1500)
                            && isPacket(trR.sent.get(trR.sent.size() - 1), RemoteStreamPacket.TYPE_FRAME, Boolean.TRUE, 555L));
            trR.pushText("{\"type\":\"watch\",\"channel\":\"around\"}");
            ok("relay channel switch to around(id1) without seq stops old and starts new",
                    waitFor(() -> bR.activeChannel() == 1 && trR.texts.contains(STATE_AROUND), 1500) && srcR.started.equals(java.util.Arrays.asList(2, 1))
                            && srcR.stops >= 1 && bR.state() == RemoteViewSession.State.STREAMING);
            trR.pushText("{\"type\":\"watch\",\"channel\":\"inside\"}");
            ok("relay channel switch to inside(id0) without seq works",
                    waitFor(() -> bR.activeChannel() == 0 && trR.texts.contains(STATE_INSIDE), 1500) && srcR.started.equals(java.util.Arrays.asList(2, 1, 0)));
            trR.pushText("{\"type\":\"watch\",\"channel\":\"rear\"}");
            ok("relay invalid channel sets bad control command without dropping active stream",
                    waitFor(() -> "bad control command".equals(bR.stats().lastError), 1500) && bR.activeChannel() == 0
                            && bR.state() == RemoteViewSession.State.STREAMING && !bR.isClosed());
            trR.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("relay valid watch after malformed control recovers and clears error",
                    waitFor(() -> bR.activeChannel() == 2 && bR.stats().lastError.isEmpty() && countState(trR.texts, STATE_FRONT) >= 3, 1500)
                            && srcR.started.equals(java.util.Arrays.asList(2, 1, 0, 2)));
            int stopsBeforeRelayStop = srcR.stops;
            trR.pushText("{\"type\":\"stop\"}");
            ok("relay stop without seq stops source and clears active channel",
                    waitFor(() -> bR.activeChannel() == -1 && trR.texts.contains(STATE_STOPPED), 1500) && srcR.stops > stopsBeforeRelayStop
                            && bR.state() == RemoteViewSession.State.IDLE);
            ok("relay offerFrame rejected after stop", !bR.offerFrame(true, 9L, new byte[]{0,0,0,1,0x65}));
            trR.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("relay new watch after stop restarts same channel",
                    waitFor(() -> bR.activeChannel() == 2 && countState(trR.texts, STATE_FRONT) >= 4, 1500) && srcR.started.equals(java.util.Arrays.asList(2, 1, 0, 2, 2))
                            && bR.state() == RemoteViewSession.State.STREAMING);
            // stop, then source failure, then retry with another seq-less watch
            trR.pushText("{\"type\":\"stop\"}");
            waitFor(() -> bR.activeChannel() == -1, 1500);
            srcR.failStart = true;
            trR.pushText("{\"type\":\"watch\",\"channel\":\"around\"}");
            ok("relay source start failure stays IDLE and reports source error",
                    waitFor(() -> bR.stats().lastError.startsWith("source start failed") && trR.texts.contains(STATE_ERROR), 1500)
                            && bR.activeChannel() == -1 && bR.state() == RemoteViewSession.State.IDLE);
            srcR.failStart = false;
            trR.pushText("{\"type\":\"watch\",\"channel\":\"around\"}");
            ok("relay retries seq-less watch after source failure and starts around(id1)",
                    waitFor(() -> bR.activeChannel() == 1 && countState(trR.texts, STATE_AROUND) >= 2, 1500) && bR.state() == RemoteViewSession.State.STREAMING
                            && bR.stats().lastError.isEmpty());
            int stopsBeforeRelayPeer = srcR.stops;
            trR.close();
            ok("relay peer disconnect stops source and closes bridge",
                    waitFor(() -> bR.isClosed() && bR.activeChannel() == -1 && srcR.stops > stopsBeforeRelayPeer, 2000)
                            && "peer disconnected".equals(bR.stats().lastError));
            bR.close();

            // 4) user toggle off/on in RELAY mode
            FakeTransport trR2 = new FakeTransport();
            FakeSource srcR2 = new FakeSource();
            ModelScopeDeviceBridge bR2 = new ModelScopeDeviceBridge(trR2, srcR2, clock::get, ModelScopeDeviceBridge.ControlMode.RELAY);
            bR2.setUserEnabled(true);
            bR2.start();
            trR2.pushText("{\"type\":\"watch\",\"channel\":\"inside\"}");
            waitFor(() -> bR2.activeChannel() == 0, 1500);
            bR2.setUserEnabled(false);
            ok("relay user disable stops active stream immediately",
                    bR2.activeChannel() == -1 && srcR2.stops >= 1 && bR2.state() == RemoteViewSession.State.IDLE
                            && waitFor(() -> trR2.texts.contains(STATE_STOPPED), 1500));
            int statesAfterDisable = trR2.texts.size();
            bR2.setUserEnabled(true);
            Thread.sleep(150L);
            ok("relay re-enable without new watch stays idle",
                    bR2.activeChannel() == -1 && srcR2.started.equals(Collections.singletonList(0)) && trR2.texts.size() == statesAfterDisable);
            trR2.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("relay watch after re-enable works",
                    waitFor(() -> bR2.activeChannel() == 2 && trR2.texts.contains(STATE_FRONT), 1500) && srcR2.started.equals(java.util.Arrays.asList(0, 2)));
            bR2.close();
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
