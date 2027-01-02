package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** 纯内存假 Transport/Source + 合成 H.264 Annex-B NAL；不联网、不接相机/编码器/车机。 */
public final class ModelScopeAvcFeederSelfTest {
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
        void pushText(String json) { incoming.add(new Frame(true, RemoteWebSocketFrame.OP_TEXT, json.getBytes(StandardCharsets.UTF_8))); }
        @Override public void sendBinary(byte[] data) throws IOException { sent.add(data.clone()); }
        @Override public void sendText(String text) throws IOException { }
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
        @Override public void startChannel(int channel) { }
        @Override public void stopChannel() { }
    }

    private static byte[] annexB(byte[]... nals) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] n : nals) {
            out.write(0); out.write(0); out.write(0); out.write(1);
            out.write(n, 0, n.length);
        }
        return out.toByteArray();
    }
    private static boolean lastKeyPrecededByConfig(List<byte[]> sent, long pts, byte[] expectedCfg) {
        synchronized (sent) {
            if (sent.size() < 2) return false;
            RemoteStreamPacket.Parsed key = RemoteStreamPacket.parse(sent.get(sent.size() - 1));
            RemoteStreamPacket.Parsed cfg = RemoteStreamPacket.parse(sent.get(sent.size() - 2));
            return key != null && cfg != null && key.type == RemoteStreamPacket.TYPE_FRAME && key.keyframe && key.ptsUs == pts
                    && cfg.type == RemoteStreamPacket.TYPE_CONFIG && Arrays.equals(cfg.configRecord, expectedCfg);
        }
    }
    private static boolean lastIsFrame(List<byte[]> sent, long pts, boolean key, byte[] expectedAvcc) {
        synchronized (sent) {
            if (sent.isEmpty()) return false;
            RemoteStreamPacket.Parsed m = RemoteStreamPacket.parse(sent.get(sent.size() - 1));
            return m != null && m.type == RemoteStreamPacket.TYPE_FRAME && m.keyframe == key && m.ptsUs == pts
                    && Arrays.equals(m.avcc, expectedAvcc);
        }
    }

    public static void main(String[] args) {
        try {
            final byte[] SPS1 = {0x67, 0x42, (byte) 0xC0, 0x1F, 0x11, 0x22};
            final byte[] PPS = {0x68, (byte) 0xCE, 0x3C, (byte) 0x80};
            final byte[] IDR = {0x65, (byte) 0x88, (byte) 0x84, 0x21};
            final byte[] DELTA = {0x41, (byte) 0x9A, 0x22, 0x11};
            final byte[] AUD = {0x09, (byte) 0xF0};
            final byte[] SPS2 = {0x67, 0x42, (byte) 0xC0, 0x1F, 0x11, 0x23};
            final byte[] cfg1 = AvccFraming.buildAvcConfigRecord(SPS1, PPS);
            final byte[] cfg2 = AvccFraming.buildAvcConfigRecord(SPS2, PPS);
            final byte[] expIdrAvcc = {0, 0, 0, 4, 0x65, (byte) 0x88, (byte) 0x84, 0x21};
            final byte[] expDeltaAvcc = {0, 0, 0, 4, 0x41, (byte) 0x9A, 0x22, 0x11};

            FakeTransport tr = new FakeTransport();
            FakeSource src = new FakeSource();
            AtomicLong clock = new AtomicLong(100000L);
            ModelScopeDeviceBridge bridge = new ModelScopeDeviceBridge(tr, src, clock::get, ModelScopeDeviceBridge.ControlMode.RELAY);
            bridge.setUserEnabled(true);
            bridge.start();
            tr.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("bridge active front for feeder test", waitFor(() -> bridge.activeChannel() == 2, 1500));
            ModelScopeAvcFeeder feeder = new ModelScopeAvcFeeder();

            ok("non-key before any SPS/PPS droppedNoConfig",
                    !feeder.feed(bridge, annexB(DELTA), 10L) && feeder.stats().droppedNoConfig == 1
                            && !feeder.hasConfig() && tr.sent.isEmpty());
            ok("config-only AU updates cache but is not forwarded",
                    !feeder.feed(bridge, annexB(SPS1, PPS), 20L) && feeder.stats().configUpdates == 1
                            && feeder.stats().droppedEmpty == 1 && feeder.hasConfig()
                            && Arrays.equals(feeder.configRecordCopy(), cfg1) && tr.sent.isEmpty());
            ok("AUD-only non-VCL AU and bytes without start codes droppedEmpty",
                    !feeder.feed(bridge, annexB(AUD), 30L) && !feeder.feed(bridge, new byte[]{1, 2, 3}, 40L)
                            && feeder.stats().droppedEmpty == 3 && tr.sent.isEmpty());
            ok("non-key before first IDR with config is rejected by queue (droppedByBridge)",
                    !feeder.feed(bridge, annexB(DELTA), 50L) && feeder.stats().droppedByBridge == 1 && tr.sent.isEmpty());
            ok("IDR without embedded SPS/PPS uses cached config and is forwarded",
                    feeder.feed(bridge, annexB(IDR), 1111L) && feeder.stats().configSent == 1
                            && feeder.stats().keyframesForwarded == 1);
            ok("first keyframe transmitted as config then keyframe with stripped AVCC",
                    waitFor(() -> lastKeyPrecededByConfig(tr.sent, 1111L, cfg1), 1500));
            ok("delta after key forwarded with expected AVCC/pts",
                    feeder.feed(bridge, annexB(DELTA), 2222L)
                            && waitFor(() -> lastIsFrame(tr.sent, 2222L, false, expDeltaAvcc), 1500)
                            && feeder.stats().framesForwarded == 1);
            ok("IDR AU with embedded changed SPS/PPS updates config and is forwarded",
                    feeder.feed(bridge, annexB(SPS2, PPS, IDR), 3333L) && feeder.stats().configUpdates == 2
                            && feeder.stats().configSent == 2 && feeder.stats().keyframesForwarded == 2);
            ok("new keyframe preceded by updated config; SPS/PPS stripped from AVCC",
                    waitFor(() -> lastKeyPrecededByConfig(tr.sent, 3333L, cfg2), 1500));

            tr.pushText("{\"type\":\"stop\"}");
            waitFor(() -> bridge.activeChannel() == -1, 1500);
            int sentBeforeInactive = tr.sent.size();
            long droppedByBridgeBefore = feeder.stats().droppedByBridge;
            ok("keyframe rejected while bridge inactive (no channel)",
                    !feeder.feed(bridge, annexB(IDR), 4444L) && feeder.stats().droppedByBridge == droppedByBridgeBefore + 1
                            && tr.sent.size() == sentBeforeInactive);
            tr.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            waitFor(() -> bridge.activeChannel() == 2, 1500);
            ok("after re-watch keyframe re-sends cached config and is forwarded",
                    feeder.feed(bridge, annexB(IDR), 4445L)
                            && waitFor(() -> lastKeyPrecededByConfig(tr.sent, 4445L, cfg2), 1500));

            long droppedEmptyBefore = feeder.stats().droppedEmpty;
            ok("null/empty annex-B rejected as droppedEmpty",
                    !feeder.feed(bridge, null, 1L) && !feeder.feed(bridge, new byte[0], 2L)
                            && feeder.stats().droppedEmpty == droppedEmptyBefore + 2);
            long noTargetBefore = feeder.stats().droppedNoTarget;
            ok("supervisor overload with null supervisor is droppedNoTarget",
                    !feeder.feed((ModelScopeDeviceSupervisor) null, annexB(IDR), 9L)
                            && feeder.stats().droppedNoTarget == noTargetBefore + 1);
            feeder.clearConfig();
            ok("clearConfig requires fresh SPS/PPS before next keyframe",
                    !feeder.feed(bridge, annexB(IDR), 5555L) && feeder.stats().droppedNoConfig >= 2 && !feeder.hasConfig());
            tr.close();
            waitFor(() -> bridge.isClosed(), 2000);
            long noTargetBefore2 = feeder.stats().droppedNoTarget;
            ok("closed bridge and null bridge rejected as droppedNoTarget",
                    !feeder.feed(bridge, annexB(SPS2, PPS, IDR), 6666L)
                            && !feeder.feed((ModelScopeDeviceBridge) null, annexB(SPS2, PPS, IDR), 6667L)
                            && feeder.stats().droppedNoTarget == noTargetBefore2 + 2);
            bridge.close();

            // invalid inputs never throw
            ModelScopeAvcFeeder f2 = new ModelScopeAvcFeeder();
            boolean threw = false;
            try {
                f2.feed((ModelScopeDeviceBridge) null, null, 0L);
                f2.feed((ModelScopeDeviceBridge) null, new byte[]{0, 0, 0, 1}, -1L);
                f2.feed((ModelScopeDeviceBridge) null, annexB(SPS1, PPS), 0L);
                f2.feed((ModelScopeDeviceBridge) null, annexB(IDR), 1L);
            } catch (Throwable t) { threw = true; }
            ok("invalid shapes do not throw and count drops",
                    !threw && f2.stats().droppedEmpty >= 3 && f2.stats().droppedNoTarget == 1);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
