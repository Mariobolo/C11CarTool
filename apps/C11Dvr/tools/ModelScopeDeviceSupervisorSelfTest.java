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

/** 纯内存假连接器/Sleeper + 可控时钟；不联网、不接触相机/车机、不启动真实线程外的系统组件。 */
public final class ModelScopeDeviceSupervisorSelfTest {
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
        final AtomicBoolean closed = new AtomicBoolean(false);
        void pushText(String json) {
            incoming.add(new Frame(true, RemoteWebSocketFrame.OP_TEXT, json.getBytes(StandardCharsets.UTF_8)));
        }
        @Override public void sendBinary(byte[] data) throws IOException { }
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
        final List<Integer> started = Collections.synchronizedList(new ArrayList<Integer>());
        volatile int stops = 0;
        @Override public void startChannel(int channel) { started.add(channel); }
        @Override public void stopChannel() { stops++; }
    }

    private static final class RecordingSleeper implements ModelScopeDeviceSupervisor.Sleeper {
        final List<Long> sleeps = Collections.synchronizedList(new ArrayList<Long>());
        @Override public void sleep(long ms) throws InterruptedException {
            sleeps.add(ms);
            Thread.sleep(Math.min(ms, 8L));
        }
        List<Long> snapshot() { synchronized (sleeps) { return new ArrayList<Long>(sleeps); } }
    }

    private static final class FakeConnector implements ModelScopeDeviceSupervisor.Connector {
        final AtomicLong clock;
        final List<FakeTransport> transports = Collections.synchronizedList(new ArrayList<FakeTransport>());
        final List<ModelScopeDeviceBridge> bridges = Collections.synchronizedList(new ArrayList<ModelScopeDeviceBridge>());
        final List<FakeSource> sources = Collections.synchronizedList(new ArrayList<FakeSource>());
        volatile int failNext = 0;
        FakeConnector(AtomicLong clock) { this.clock = clock; }
        @Override public ModelScopeDeviceBridge connect() throws Exception {
            if (failNext > 0) {
                failNext--;
                throw new IOException("fake connect failure");
            }
            FakeTransport tr = new FakeTransport();
            FakeSource src = new FakeSource();
            ModelScopeDeviceBridge b = new ModelScopeDeviceBridge(tr, src, clock::get, ModelScopeDeviceBridge.ControlMode.RELAY);
            b.start();
            transports.add(tr); bridges.add(b); sources.add(src);
            return b;
        }
        int count() { return bridges.size(); }
        FakeTransport latestTransport() { synchronized (transports) { return transports.isEmpty() ? null : transports.get(transports.size() - 1); } }
        ModelScopeDeviceBridge latestBridge() { synchronized (bridges) { return bridges.isEmpty() ? null : bridges.get(bridges.size() - 1); } }
        FakeSource latestSource() { synchronized (sources) { return sources.isEmpty() ? null : sources.get(sources.size() - 1); } }
    }

    public static void main(String[] args) {
        try {
            String TOKEN = "0123456789abcdefghijklmnopqrstuvwx";
            // 1) production factory validates before any network/thread
            try {
                ModelScopeDeviceSupervisor.connect(RemoteRelayConfig.create(false, "wss://example.ms.show/ws/device", TOKEN), new FakeSource());
                fail++; System.out.println("FAIL disabled config should be rejected before network");
            } catch (IllegalStateException expected) { pass++; System.out.println("PASS disabled config rejected before network"); }
            try {
                ModelScopeDeviceSupervisor.connect(RemoteRelayConfig.create(true, "wss://example.ms.show/ws/view", TOKEN), new FakeSource());
                fail++; System.out.println("FAIL wrong path should be rejected");
            } catch (IllegalArgumentException expected) { pass++; System.out.println("PASS non-/ws/device path rejected before network"); }

            AtomicLong clock = new AtomicLong(100000L);
            FakeConnector conn = new FakeConnector(clock);
            RecordingSleeper sleeper = new RecordingSleeper();
            ModelScopeDeviceSupervisor sup = new ModelScopeDeviceSupervisor(conn, sleeper, clock::get);
            ok("supervisor idle/disabled by default and does not connect",
                    !sup.isRunning() && !sup.isConnected() && !sup.isUserEnabled() && !sup.isClosed()
                            && sup.current() == null && sup.attempts() == 0 && conn.count() == 0 && sleeper.snapshot().isEmpty());

            // 2) explicit start connects once; remembers user enable for new connections
            sup.setUserEnabled(true);
            sup.start();
            ok("start connects once and publishes enabled bridge",
                    waitFor(() -> sup.isConnected() && sup.attempts() == 1 && sup.connects() == 1 && conn.count() == 1, 2000)
                            && sup.isRunning() && !sup.isClosed() && conn.latestBridge().isUserEnabled()
                            && "".equals(sup.lastError()) && sleeper.snapshot().isEmpty());
            ModelScopeDeviceBridge b1 = conn.latestBridge();
            FakeTransport t1 = conn.latestTransport();
            FakeSource s1 = conn.latestSource();
            t1.pushText("{\"type\":\"watch\",\"channel\":\"front\"}");
            ok("enabled current bridge starts source on real relay watch",
                    waitFor(() -> b1.activeChannel() == 2 && s1.started.size() == 1, 1500));

            // 3) peer disconnect -> automatic reconnect after initial 1000ms; new bridge inherits enabled
            t1.close();
            ok("peer disconnect auto-reconnects after 1000ms with new enabled bridge",
                    waitFor(() -> sup.connects() == 2 && conn.count() == 2 && sup.isConnected(), 3000)
                            && sleeper.snapshot().equals(java.util.Arrays.asList(1000L))
                            && conn.latestBridge() != b1 && conn.latestBridge().isUserEnabled()
                            && sup.attempts() == 2 && !sup.isClosed());
            ModelScopeDeviceBridge b2 = conn.latestBridge();
            FakeTransport t2 = conn.latestTransport();
            FakeSource s2 = conn.latestSource();
            t2.pushText("{\"type\":\"watch\",\"channel\":\"around\"}");
            ok("reconnected bridge keeps userEnabled and starts source again",
                    waitFor(() -> b2.activeChannel() == 1 && s2.started.size() == 1, 1500));

            // 4) quick second disconnect -> exponential 2000ms
            t2.close();
            ok("second quick disconnect backs off to 2000ms",
                    waitFor(() -> sup.connects() == 3 && sup.isConnected(), 3000)
                            && sleeper.snapshot().equals(java.util.Arrays.asList(1000L, 2000L)));
            ModelScopeDeviceBridge b3 = conn.latestBridge();
            FakeTransport t3 = conn.latestTransport();

            // 5) stable >10s connection resets backoff to initial
            clock.set(clock.get() + 10001L);
            t3.close();
            ok("stable >10s connection resets backoff to 1000ms",
                    waitFor(() -> sup.connects() == 4 && sup.isConnected(), 3000)
                            && sleeper.snapshot().equals(java.util.Arrays.asList(1000L, 2000L, 1000L)));
            ModelScopeDeviceBridge b4 = conn.latestBridge();
            FakeTransport t4 = conn.latestTransport();

            // 6) quick disconnect after reset doubles again to 2000ms
            t4.close();
            ok("quick disconnect after stable reset backs off to 2000ms again",
                    waitFor(() -> sup.connects() == 5 && sup.isConnected(), 3000)
                            && sleeper.snapshot().equals(java.util.Arrays.asList(1000L, 2000L, 1000L, 2000L)));
            ModelScopeDeviceBridge b5 = conn.latestBridge();

            // 7) user disable applies to current and future bridges
            sup.setUserEnabled(false);
            ok("setUserEnabled false applied to current bridge", !b5.isUserEnabled());
            sup.setUserEnabled(true);
            ok("setUserEnabled true re-applied to current bridge", b5.isUserEnabled());

            // 8) stop closes current, prevents reconnect; stop is restartable
            int sizeAtStop = conn.count();
            long attemptsAtStop = sup.attempts();
            sup.stop();
            ok("stop closes current bridge and stops supervisor",
                    waitFor(() -> !sup.isRunning() && sup.current() == null && !sup.isConnected(), 2500)
                            && b5.isClosed() && !sup.isClosed());
            Thread.sleep(250L);
            ok("no reconnect attempts after stop", conn.count() == sizeAtStop && sup.attempts() == attemptsAtStop);
            sup.start();
            ok("restart after stop reconnects with remembered enabled state",
                    waitFor(() -> sup.isConnected() && sup.connects() == 6 && conn.count() == sizeAtStop + 1, 3000)
                            && sup.isRunning() && conn.latestBridge().isUserEnabled());

            // 9) close is permanent and idempotent; start after close is no-op
            sup.close();
            ok("close stops and is permanent",
                    waitFor(() -> !sup.isRunning() && sup.current() == null, 2500) && sup.isClosed() && sup.connects() == 6);
            int sizeAfterClose = conn.count();
            sup.start();
            Thread.sleep(200L);
            ok("start after close is no-op", !sup.isRunning() && conn.count() == sizeAfterClose && sup.current() == null);
            sup.close();
            ok("close idempotent", sup.isClosed() && !sup.isRunning());

            // 10) connect exceptions retry with same exponential backoff and clear error on success
            AtomicLong clockF = new AtomicLong(200000L);
            FakeConnector connF = new FakeConnector(clockF);
            connF.failNext = 2;
            RecordingSleeper sleeperF = new RecordingSleeper();
            ModelScopeDeviceSupervisor supF = new ModelScopeDeviceSupervisor(connF, sleeperF, clockF::get);
            supF.setUserEnabled(true);
            supF.start();
            ok("connect failures retry with 1000ms/2000ms backoff then succeed",
                    waitFor(() -> supF.isConnected() && supF.connects() == 1, 4000)
                            && supF.attempts() == 3 && sleeperF.snapshot().equals(java.util.Arrays.asList(1000L, 2000L))
                            && "".equals(supF.lastError()) && connF.latestBridge().isUserEnabled());
            supF.close();

            // 11) backoff capped at max (500 -> 1000 -> 1000 -> 1000)
            AtomicLong clockC = new AtomicLong(300000L);
            FakeConnector connC = new FakeConnector(clockC);
            connC.failNext = 4;
            RecordingSleeper sleeperC = new RecordingSleeper();
            ModelScopeDeviceSupervisor supC = new ModelScopeDeviceSupervisor(connC, sleeperC, clockC::get, 500L, 1000L, 10000L);
            supC.setUserEnabled(true);
            supC.start();
            ok("backoff doubles up to configured max cap",
                    waitFor(() -> supC.isConnected() && supC.connects() == 1, 5000)
                            && supC.attempts() == 5
                            && sleeperC.snapshot().equals(java.util.Arrays.asList(500L, 1000L, 1000L, 1000L))
                            && "".equals(supC.lastError()));
            supC.close();
            supF.close();
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
