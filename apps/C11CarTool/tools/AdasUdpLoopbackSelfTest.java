package com.c11.cartool.adas;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A16 回环端到端自测（2027-01-02）：真实启动 AdasUdpClient 的后台线程，
 * 在 127.0.0.1 上与测试内置的伪 SOME/IP-SD 服务通信：
 * 验证只有 SD 订阅报文发出、收到 Subscribe 后能接收 NOTIFICATION、事件更新/计数、
 * 非法/控制事件被过滤、stop 能关闭线程与 socket。全程只走本机回环，不访问外网/车机。
 */
public final class AdasUdpLoopbackSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static int freeUdpPort() throws Exception {
        DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        int p = s.getLocalPort();
        s.close();
        return p;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static byte[] notification(int svc, int evt, int type, byte[] payload) {
        byte[] p = new byte[16 + payload.length];
        put16(p, 0, svc);
        put16(p, 2, evt);
        p[4] = 0; p[5] = 0; p[6] = 0; p[7] = (byte) (8 + payload.length);
        p[8] = 0; p[9] = 0; p[10] = 0; p[11] = 1;
        p[12] = 1; p[13] = 1; p[14] = (byte) type; p[15] = 0;
        System.arraycopy(payload, 0, p, 16, payload.length);
        return p;
    }

    private static boolean waitEntry(AdasUdpClient c, int evt, String value, int count, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            AdasUdpClient.Entry e = c.entry(evt);
            if (e != null && (value == null || value.equals(e.value)) && (count <= 0 || e.count == count)) return true;
            Thread.sleep(30L);
        }
        return false;
    }

    private static boolean waitNotRunning(AdasUdpClient c, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!c.isRunning()) return true;
            Thread.sleep(30L);
        }
        return !c.isRunning();
    }

    public static void main(String[] args) throws Exception {
        DatagramSocket server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(3000);
        int sdPort = server.getLocalPort();
        int clientPort = freeUdpPort();
        final List<Integer> callbacks = Collections.synchronizedList(new ArrayList<Integer>());
        final List<String> statuses = Collections.synchronizedList(new ArrayList<String>());
        AdasUdpClient client = new AdasUdpClient(new AdasUdpClient.Listener() {
            @Override public void onAdasEvent(int eventId, String value, byte[] payload, long tsMs) {
                callbacks.add(eventId);
            }
            @Override public void onStatus(String message) {
                statuses.add(message);
            }
        }, "127.0.0.1", sdPort, clientPort, "127.0.0.1");

        ok("client start accepted", client.start());
        ok("second start is idempotent/no duplicate", !client.start());

        byte[] buf = new byte[2048];
        boolean sawFind = false, sawSub = false, allSdHeader = true;
        int packets = 0;
        byte[] subFrame = null;
        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline && !sawSub) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                server.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            packets++;
            byte[] raw = Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + p.getLength());
            if (raw.length < 4 || ((raw[0] & 0xFF) != 0xFF) || ((raw[1] & 0xFF) != 0xFF)) allSdHeader = false;
            if (raw.length == 44 && raw[24] == 0x00) sawFind = true;
            if (raw.length == 56 && raw[24] == 0x06) { sawSub = true; subFrame = raw; }
        }
        ok("server received FindService from real client tx thread", sawFind);
        ok("server received SubscribeEventgroup from real client tx thread", sawSub);
        ok("all client-sent packets are SD (0xFFFF header) - no event/control frame", packets > 0 && allSdHeader);
        if (subFrame != null) {
            ok("Subscribe targets svc 36931 / inst 36932 / group 17424", u16(subFrame, 28) == 36931
                    && u16(subFrame, 30) == 36932 && u16(subFrame, 38) == 17424);
            ok("Subscribe advertises endpoint 127.0.0.1:clientPort", (subFrame[48] & 0xFF) == 127
                    && (subFrame[49] & 0xFF) == 0 && (subFrame[50] & 0xFF) == 0 && (subFrame[51] & 0xFF) == 1
                    && u16(subFrame, 54) == clientPort && subFrame[53] == 0x11);
        } else {
            ok("Subscribe targets svc 36931 / inst 36932 / group 17424", false);
            ok("Subscribe advertises endpoint 127.0.0.1:clientPort", false);
        }

        InetAddress loop = InetAddress.getByName("127.0.0.1");
        byte[] one = new byte[]{1, 0, 0, 0};
        server.send(new DatagramPacket(notification(36931, 14102, 0x02, one), 20, loop, clientPort));
        ok("real UDP receive -> 14102=1 count 1", waitEntry(client, 14102, "1", 1, 3000));
        ok("listener callback delivered for 14102", callbacks.contains(14102));
        ok("snapshot Entry present with len 4", client.entry(14102) != null
                && client.entry(14102).payload.length == 4 && client.localPort() == clientPort);

        byte[] two = new byte[]{2, 0, 0, 0};
        server.send(new DatagramPacket(notification(36931, 14102, 0x02, two), 20, loop, clientPort));
        ok("second event updates value=2 count=2", waitEntry(client, 14102, "2", 2, 3000));

        // 过滤：控制请求事件（type=02）、合法事件但 REQUEST type=00、其它服务
        server.send(new DatagramPacket(notification(36931, 14200, 0x02, one), 20, loop, clientPort));
        server.send(new DatagramPacket(notification(36931, 14113, 0x00, one), 20, loop, clientPort));
        server.send(new DatagramPacket(notification(32785, 14102, 0x02, one), 20, loop, clientPort));
        Thread.sleep(450L);
        ok("control event 14200/REQUEST type/other service all filtered",
                client.entry(14200) == null && client.entry(14113) == null
                        && client.entry(14102) != null && client.entry(14102).count == 2
                        && client.eventCount() == 2);

        byte[] five = new byte[]{5, 0, 0, 0};
        server.send(new DatagramPacket(notification(36931, 14113, 0x02, five), 20, loop, clientPort));
        ok("second allowlisted event 14113=5 accepted", waitEntry(client, 14113, "5", 1, 3000));
        ok("snapshot now has two event ids", client.snapshot().size() == 2 && client.eventCount() == 3);
        ok("no event callback for filtered ids", !callbacks.contains(14200) && callbacks.contains(14113));
        ok("diagnostic counters: 6 packets = 0 SD + 5 notifications + 1 other",
                client.packetCount() == 6 && client.sdCount() == 0
                        && client.notificationCount() == 5 && client.otherPacketCount() == 1);

        ok("statuses captured start/listen", statuses.size() >= 1 && statuses.get(0).contains("启动"));
        client.stop();
        ok("stop -> not running within 2s", waitNotRunning(client, 2000));
        Thread.sleep(200L);
        ok("stop sets status 已停止", client.lastStatus().contains("已停止"));
        server.close();
        ok("entries kept after stop (no fake new data)", client.entry(14102) != null
                && "2".equals(client.entry(14102).value));

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
