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
    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }
    private static boolean waitFor(BooleanSupplier c, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) { if (c.getAsBoolean()) return true; Thread.sleep(15); }
        return c.getAsBoolean();
    }

    private static final class FakeTransport implements ModelScopeDeviceBridge.Transport {
        final BlockingQueue<Frame> incoming = new LinkedBlockingQueue<>();
        final List<byte[]> sent = Collections.synchronizedList(new ArrayList<byte[]>());
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile boolean failSend = false;

        void pushText(String json) { incoming.add(new Frame(true, RemoteWebSocketFrame.OP_TEXT, json.getBytes(StandardCharsets.UTF_8))); }
        void pushBinary(byte[] data) { incoming.add(new Frame(true, RemoteWebSocketFrame.OP_BINARY, data)); }
        @Override public void sendBinary(byte[] data) throws IOException {
            if (failSend) throw new IOException("fake send failure");
            sent.add(data.clone());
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
            ok("config+keyframe transmitted in order", waitFor(() -> tr.sent.size() == 2, 1500));
            byte[] p0 = tr.sent.get(0), p1 = tr.sent.get(1);
            RemoteStreamPacket.Parsed m0 = RemoteStreamPacket.parse(p0), m1 = RemoteStreamPacket.parse(p1);
            ok("first packet is type1 config record", m0 != null && m0.type == RemoteStreamPacket.TYPE_CONFIG && java.util.Arrays.equals(m0.configRecord, cfg));
            ok("second packet is type2 keyframe pts/AVCC", m1 != null && m1.type == RemoteStreamPacket.TYPE_FRAME && m1.keyframe && m1.ptsUs == 123456L && java.util.Arrays.equals(m1.avcc, keyAu) && b.stats().txPackets == 2);
            ok("non-key frame sent after key", b.offerFrame(false, 163456L, new byte[]{0,0,0,1,0x41}) && waitFor(() -> tr.sent.size() == 3, 1500) && RemoteStreamPacket.parse(tr.sent.get(2)).keyframe == false);
            long bytesExpected = p0.length + p1.length + tr.sent.get(2).length;
            ok("txBytes counts packet bytes", b.stats().txBytes == bytesExpected);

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
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
