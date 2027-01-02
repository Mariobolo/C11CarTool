package com.c11.cartool.adas;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 纯本机回环自测（127.0.0.1，无外网/无车机/不碰车控）。 */
public final class AdsVisionClientSelfTest {
    private static int pass = 0, fail = 0;

    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }

    private static int u16(byte[] d, int o) { return ((d[o] & 0xFF) << 8) | (d[o + 1] & 0xFF); }
    private static long u32(byte[] d, int o) {
        return ((long) (d[o] & 0xFF) << 24) | ((long) (d[o + 1] & 0xFF) << 16) | ((long) (d[o + 2] & 0xFF) << 8) | (d[o + 3] & 0xFF);
    }
    private static void put16(ByteBuffer b, int o, int v) { b.put(o, (byte) (v >>> 8)); b.put(o + 1, (byte) v); }
    private static void put32(ByteBuffer b, int o, long v) {
        b.put(o, (byte) (v >>> 24)); b.put(o + 1, (byte) (v >>> 16)); b.put(o + 2, (byte) (v >>> 8)); b.put(o + 3, (byte) v);
    }

    private static byte[] someIp(int event, int client, int session, int type, byte[] payload) {
        byte[] out = new byte[16 + payload.length];
        ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
        put16(b, 0, 0xA000);
        put16(b, 2, event);
        put32(b, 4, payload.length + 8L);
        put16(b, 8, client);
        put16(b, 10, session);
        b.put(12, (byte) 1); b.put(13, (byte) 1); b.put(14, (byte) type); b.put(15, (byte) 0);
        System.arraycopy(payload, 0, out, 16, payload.length);
        return out;
    }

    private static byte[] normal(int event, String json) {
        return someIp(event, 0, 1, 0x02, json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendTp(DatagramSocket tx, InetSocketAddress dst, int event, int client, int session, String json) throws Exception {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        int off = 0;
        while (off < data.length) {
            int n = Math.min(16, data.length - off);
            boolean more = off + n < data.length;
            long word = (((long) (off / 16)) << 4) | (more ? 1L : 0L);
            byte[] payload = new byte[4 + n];
            ByteBuffer b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
            put32(b, 0, word);
            System.arraycopy(data, off, payload, 4, n);
            byte[] frame = someIp(event, client, session, 0x22, payload);
            tx.send(new DatagramPacket(frame, frame.length, dst));
            off += n;
        }
    }

    private static int freePort() throws Exception {
        try (DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) { return s.getLocalPort(); }
    }

    private interface Cond { boolean ok(); }
    private static boolean waitFor(Cond c, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) { if (c.ok()) return true; Thread.sleep(20); }
        return c.ok();
    }

    public static void main(String[] args) {
        try {
            // 1) 字节级 SD 订阅报文
            byte[] sub = AdsVisionClient.buildSubscribe(0x1234, 3, true, "192.168.1.3", 31000);
            ok("SD length 56", sub.length == 56);
            ok("SD header service FFFF/method 8100/len48", u16(sub, 0) == 0xFFFF && u16(sub, 2) == 0x8100 && u32(sub, 4) == 48);
            ok("SD session id", u16(sub, 10) == 0x1234);
            ok("SD proto/iface/msgtype", sub[12] == 1 && sub[13] == 1 && sub[14] == 2 && sub[15] == 0);
            ok("SD reboot+unicast flags", (sub[16] & 0xFF) == 0xC0);
            ok("SD entries len16/type6/options1", u32(sub, 20) == 16 && sub[24] == 6 && sub[27] == 1);
            ok("SD service/instance/eventgroup", u16(sub, 28) == 0xA000 && u16(sub, 30) == 0xA100 && u16(sub, 38) == 0xA200);
            ok("SD TTL=3", (sub[33] & 0xFF) == 0 && (sub[34] & 0xFF) == 0 && (sub[35] & 0xFF) == 3);
            ok("SD options len 12 / IPv4 endpoint len9/type4", u32(sub, 40) == 12 && u16(sub, 44) == 9 && sub[46] == 4);
            ok("SD endpoint 192.168.1.3:31000 UDP", (sub[48] & 0xFF) == 192 && (sub[49] & 0xFF) == 168 && (sub[50] & 0xFF) == 1 && (sub[51] & 0xFF) == 3 && sub[53] == 17 && u16(sub, 54) == 31000);
            byte[] sub2 = AdsVisionClient.buildSubscribe(0x1235, 3, false, "192.168.1.3", 31000);
            ok("SD later sub clears reboot flag keeps unicast", (sub2[16] & 0xFF) == 0x40 && u16(sub2, 10) == 0x1235);
            byte[] unsub = AdsVisionClient.buildSubscribe(0x1236, 0, false, "192.168.1.3", 31000);
            ok("SD unsubscribe TTL=0", (unsub[33] & 0xFF) == 0 && (unsub[34] & 0xFF) == 0 && (unsub[35] & 0xFF) == 0);

            // 2) 回环全链路
            int localSd = freePort(), localData = freePort(), adsSd = freePort(), eventSrc = freePort();
            InetAddress loop = InetAddress.getByName("127.0.0.1");
            try (DatagramSocket fakeSd = new DatagramSocket(new InetSocketAddress(loop, adsSd));
                 DatagramSocket fakeEvents = new DatagramSocket(new InetSocketAddress(loop, eventSrc))) {
                fakeSd.setSoTimeout(4000);
                AdsVisionClient c = new AdsVisionClient("127.0.0.1", localSd, localData, "127.0.0.1", adsSd, eventSrc);
                c.start();
                DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
                fakeSd.receive(p);
                byte[] got = java.util.Arrays.copyOf(p.getData(), p.getLength());
                ok("loopback subscribe received from local source port", p.getAddress().equals(loop) && p.getPort() == localSd);
                ok("loopback subscribe equals builder", java.util.Arrays.equals(got, AdsVisionClient.buildSubscribe(1, 3, true, "127.0.0.1", localData)));
                ok("client running and tx counter >=1", c.isRunning() && c.snapshot().txSubscriptions >= 1);

                InetSocketAddress clientData = new InetSocketAddress(loop, localData);
                // 3) 融合目标 JSON：过滤超距/未知类型，检查映射
                String fusion = "{\"method\":\"getFusionObjInfo\",\"params\":{\"info\":["
                        + "{\"FusionObjID\":7,\"FusionObjX\":1.0,\"FusionObjY\":10.0,\"FusionObjType\":2,\"FusionObjAEB\":1,\"FusionObjOrder\":2},"
                        + "{\"FusionObjID\":8,\"FusionObjX\":2.0,\"FusionObjY\":10.0,\"FusionObjType\":1,\"FusionObjACC\":1,\"FusionObjOrder\":1},"
                        + "{\"FusionObjID\":9,\"FusionObjX\":0.0,\"FusionObjY\":200.0,\"FusionObjType\":1},"
                        + "{\"FusionObjID\":10,\"FusionObjX\":0.0,\"FusionObjY\":5.0,\"FusionObjType\":9}]}}";
                byte[] f = normal(AdsVisionClient.EVENT_FUSION_BASIC, fusion);
                fakeEvents.send(new DatagramPacket(f, f.length, clientData));
                ok("fusion parsed within timeout", waitFor(new Cond() { public boolean ok() { return c.snapshot().obstacleCount() == 2; } }, 2000));
                AdsVisionClient.Snapshot s = c.snapshot();
                AdsVisionClient.Obstacle o7 = s.obstacles.get(0), o8 = s.obstacles.get(1);
                ok("fusion obstacle 7 mapping", o7.id == 7 && Math.abs(o7.x - 1f) < 1e-5 && Math.abs(o7.z - 10f) < 1e-5 && o7.sourceType == 2 && o7.carType == 5 && o7.color == 1 && o7.direction == 270);
                ok("fusion obstacle 8 mapping", o8.id == 8 && o8.sourceType == 1 && o8.carType == 2 && o8.color == 3 && o8.direction == 180);
                ok("counters rx frame/notification", s.someIpFrames == 1 && s.notifications == 1 && s.parseErrors == 0 && s.datagrams == 1);

                // 4) 基础车道
                String basic = "{\"method\":\"getLaneInfo\",\"params\":{\"info\":["
                        + "{\"LaneID\":1,\"LaneType\":2,\"LaneCoefA\":0.001,\"LaneCoefB\":0.02,\"LaneCoefC\":-1.5},"
                        + "{\"LaneID\":2,\"LaneType\":2,\"LaneCoefA\":0.0,\"LaneCoefB\":-0.02,\"LaneCoefC\":1.5},"
                        + "{\"LaneID\":3,\"LaneType\":1,\"LaneCoefA\":0.0}]}}";
                byte[] bl = normal(AdsVisionClient.EVENT_LANE_BASIC, basic);
                fakeEvents.send(new DatagramPacket(bl, bl.length, clientData));
                ok("basic lanes parsed", waitFor(new Cond() { public boolean ok() { return c.snapshot().basicLanes.size() == 2; } }, 2000));
                AdsVisionClient.Lane l1 = c.snapshot().basicLanes.get(0);
                ok("basic lane fields", l1.laneId == 1 && l1.laneType == 2 && l1.lineType == 0 && Math.abs(l1.c0 + 1.5f) < 1e-5 && Math.abs(l1.c1 - .02f) < 1e-5 && Math.abs(l1.c2 - .001f) < 1e-5 && l1.nearZ == 1f && l1.farZ == 90f);

                // 5) 扩展车道（拒绝 far<=near+0.5）
                String ext = "{\"method\":\"getLaneInfo\",\"params\":{\"info\":["
                        + "{\"LaneID\":10,\"LaneType\":3,\"LineType\":1,\"LaneNearPy\":2.0,\"LaneFarPy\":60.0,\"LaneCoefA\":0.0001,\"LaneCoefB\":0.01,\"LaneCoefC\":-2.0},"
                        + "{\"LaneID\":11,\"LaneNearPy\":10.0,\"LaneFarPy\":10.2,\"LaneCoefA\":0,\"LaneCoefB\":0,\"LaneCoefC\":0}]}}";
                byte[] el = normal(AdsVisionClient.EVENT_LANE_EXT, ext);
                fakeEvents.send(new DatagramPacket(el, el.length, clientData));
                ok("extended lanes parsed/filtered", waitFor(new Cond() { public boolean ok() { return c.snapshot().extLanes.size() == 1; } }, 2000));
                AdsVisionClient.Lane le = c.snapshot().extLanes.get(0);
                ok("extended lane fields and laneCount chooses ext", le.laneId == 10 && le.laneType == 3 && le.lineType == 1 && le.nearZ == 2f && le.farZ == 60f && Math.abs(le.c0 + 2f) < 1e-5 && c.snapshot().laneCount() == 1);

                // 6) TP 分片重组（多个 SOME/IP-TP 帧）
                String tpJson = "{\"method\":\"getFusionObjInfo\",\"params\":{\"info\":[{\"FusionObjID\":42,\"FusionObjX\":-2.5,\"FusionObjY\":20.0,\"FusionObjType\":1,\"FusionObjFDM\":1,\"FusionObjOrder\":3}]}}";
                sendTp(fakeEvents, clientData, AdsVisionClient.EVENT_FUSION_BASIC, 9, 77, tpJson);
                ok("TP reassembled fusion", waitFor(new Cond() { public boolean ok() { return c.snapshot().tpCompleted == 1 && c.snapshot().obstacles.size() == 1 && c.snapshot().obstacles.get(0).id == 42; } }, 3000));
                AdsVisionClient.Obstacle o42 = c.snapshot().obstacles.get(0);
                ok("TP parsed obstacle mapping", Math.abs(o42.x + 2.5f) < 1e-5 && Math.abs(o42.z - 20f) < 1e-5 && o42.color == 2 && o42.direction == 90 && c.snapshot().tpDropped == 0 && c.snapshot().parseErrors == 0);
                long datagramsBeforeWrong = c.snapshot().datagrams;
                ok("rx datagrams counted (normal+TP segments)", datagramsBeforeWrong >= 6); // 3 normal + >=3 TP UDP datagrams

                // 7) 来源端口不正确必须丢弃
                byte[] wrong = normal(AdsVisionClient.EVENT_FUSION_BASIC, "{\"method\":\"getFusionObjInfo\",\"params\":{\"info\":[]}}");
                fakeSd.send(new DatagramPacket(wrong, wrong.length, clientData)); // source adsSd != eventSrc
                Thread.sleep(350);
                AdsVisionClient.Snapshot sw = c.snapshot();
                ok("wrong source port ignored", sw.foreignDatagrams == 1 && sw.datagrams == datagramsBeforeWrong && sw.obstacles.size() == 1 && sw.obstacles.get(0).id == 42);

                // 8) stop：TTL=0 退订
                c.stop();
                ok("stopped and not running", !c.isRunning());
                int unsubCount = 0;
                fakeSd.setSoTimeout(500);
                long end = System.currentTimeMillis() + 1200;
                while (System.currentTimeMillis() < end) {
                    try {
                        DatagramPacket up = new DatagramPacket(new byte[2048], 2048);
                        fakeSd.receive(up);
                        byte[] ub = java.util.Arrays.copyOf(up.getData(), up.getLength());
                        if (up.getPort() == localSd && ub.length == 56 && (ub[35] & 0xFF) == 0 && (ub[34] & 0xFF) == 0 && (ub[33] & 0xFF) == 0) unsubCount++;
                    } catch (SocketTimeoutException e) { /* keep draining until end */ }
                }
                ok("stop sent TTL=0 unsubscribe twice", unsubCount >= 2);
            }
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
