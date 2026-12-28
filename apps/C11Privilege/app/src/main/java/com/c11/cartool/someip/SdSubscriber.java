package com.c11.cartool.someip;

import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.Collections;

/**
 * SD（Service Discovery）订阅器 —— 纯 UDP，不需要任何提权。
 *
 * <h2>为什么这条路可行（上机实测依据）</h2>
 * <p>vsomeip 的 unix socket 需要 {@code system_app}/{@code platform_app} 域，普通 App 被 avc 拒绝。</p>
 * <p><b>但 SD 服务发现是纯 UDP 组播</b>（{@code 224.224.244.245:30490}），
 * 而 {@code untrusted_app} 有完整的 UDP 权限（sepolicy 里只有针对特定 ioctl 的 neverallow，
 * 不限制普通 UDP 收发）。</p>
 *
 * <h2>报文格式（从公开资料提取，实测字节级一致）</h2>
 * <pre>
 * FindService（36 字节）:
 *   FFFF 8100 0000001C 00000001 01010000 C0
 *   00000000 00000000 FFFFFFFF FF000003 FFFFFFFF
 *
 * SubscribeEventgroup（52 字节）:
 *   FFFF 8100 0000002C FF900000 01010000 C0 00000010
 *   06 0000 10 ‹svc 2B› ‹inst 2B› 01 000003 ‹grp 2B› 0000
 *   0000000C
 *   0009 04 00 ‹IP 4B› ‹port 2B› 11 000000
 * </pre>
 *
 * <h2>用法</h2>
 * <pre>
 *   SdSubscriber sub = new SdSubscriber(30555, listener);
 *   sub.start(32785, 32786, 32768);   // svc, inst, grp
 *   ...
 *   sub.stop();
 * </pre>
 */
public final class SdSubscriber {

    private static final String TAG = "C11SdSub";

    public static final String SD_MCAST = "224.224.244.245";
    public static final int SD_PORT = 30490;

    /** 收到事件时的回调 */
    public interface Listener {
        /**
         * @param serviceId 服务 ID
         * @param eventId   事件 ID
         * @param msgType   消息类型（0x02 = NOTIFICATION）
         * @param payload   负载（可能为空）
         * @param raw       完整报文
         */
        void onEvent(int serviceId, int eventId, int msgType, byte[] payload, byte[] raw);

        /** SD 层报文（OfferService / SubscribeAck 等） */
        void onSd(int msgType, byte[] raw);
    }

    private final int listenPort;
    private final Listener listener;

    private MulticastSocket recvSock;
    private DatagramSocket sendSock;
    private Thread recvThread;
    private volatile boolean running = false;
    private volatile long eventCount = 0;
    private volatile String localIp = "192.168.1.3";

    public SdSubscriber(int listenPort, Listener listener) {
        this.listenPort = listenPort;
        this.listener = listener;
    }

    // ══════════════════════════════════════════════════════
    // 生命周期
    // ══════════════════════════════════════════════════════

    /**
     * 启动订阅。
     *
     * @param svc  服务 ID（如 32785 = 0x8011）
     * @param inst 实例 ID（如 32786 = 0x8012）
     * @param grp  事件组 ID（如 32768 = 0x8000）
     */
    public boolean start(final int svc, final int inst, final int grp) {
        if (running) return true;
        try {
            // 1. 探测本地 IP（车机内网 192.168.1.3）
            detectLocalIp();

            // 2. 接收 socket：绑定 listenPort 并加入组播
            recvSock = new MulticastSocket(null);
            recvSock.setReuseAddress(true);
            recvSock.bind(new InetSocketAddress(listenPort));

            InetAddress group = InetAddress.getByName(SD_MCAST);
            try {
                // 优先绑定到内网接口
                NetworkInterface nif = NetworkInterface.getByName("eth1");
                if (nif != null) {
                    recvSock.joinGroup(new InetSocketAddress(group, SD_PORT), nif);
                    Log.i(TAG, "加入组播（eth1）: " + SD_MCAST + ":" + SD_PORT);
                } else {
                    recvSock.joinGroup(group);
                    Log.i(TAG, "加入组播（默认）: " + SD_MCAST + ":" + SD_PORT);
                }
            } catch (Throwable t) {
                Log.w(TAG, "加入组播失败（继续，可能仍能收单播）: " + t);
            }

            // 3. 发送 socket
            sendSock = new DatagramSocket();
            sendSock.setReuseAddress(true);

            running = true;

            // 4. 接收线程
            recvThread = new Thread(new Runnable() {
                @Override public void run() { recvLoop(); }
            }, "c11sd-rx");
            recvThread.setDaemon(true);
            recvThread.start();

            // 5. 发送线程：FindService → 等 800ms → Subscribe → 每 2 秒保活
            new Thread(new Runnable() {
                @Override public void run() { sendLoop(svc, inst, grp); }
            }, "c11sd-tx").start();

            Log.i(TAG, "SD 订阅启动: svc=" + svc + " inst=" + inst + " grp=" + grp
                    + " listen=" + listenPort + " localIp=" + localIp);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "启动失败: " + t);
            stop();
            return false;
        }
    }

    public void stop() {
        running = false;
        try { if (recvSock != null) recvSock.close(); } catch (Throwable ignored) { }
        try { if (sendSock != null) sendSock.close(); } catch (Throwable ignored) { }
        recvSock = null;
        sendSock = null;
        Log.i(TAG, "SD 订阅停止，共收 " + eventCount + " 个事件");
    }

    public boolean isRunning() { return running; }

    public long getEventCount() { return eventCount; }

    public String getLocalIp() { return localIp; }

    // ══════════════════════════════════════════════════════
    // 内部
    // ══════════════════════════════════════════════════════

    private void detectLocalIp() {
        /*
         * ★★★ 关键修正：必须用 eth1 的 192.168.1.x，不能用 wlan0 的 192.168.43.x。
         *
         * 上机实测：
         *   eth1 = 192.168.1.3   ← 这是车内内网，SOME/IP 在这里
         *   wlan0 = 192.168.43.1 ← 这是热点，与 SOME/IP 无关
         *
         * 用错 IP 会导致 SD 订阅的 Endpoint 指向错地方，收不到数据。
         */
        try {
            // 第 1 优先：eth1 + 192.168.1.x
            String found = pickIp("eth1", "192.168.1.");
            if (found != null) { localIp = found; Log.i(TAG, "本地 IP: " + found + " (eth1)"); return; }

            // 第 2 优先：任何接口的 192.168.1.x
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (java.net.InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a == null || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip != null && ip.startsWith("192.168.1.")) {
                        localIp = ip;
                        Log.i(TAG, "本地 IP: " + ip + " (" + nif.getName() + ")");
                        return;
                    }
                }
            }

            // 第 3 优先：eth0/eth1 任意
            for (String n : new String[]{"eth1", "eth0"}) {
                String s2 = pickIp(n, "192.168.");
                if (s2 != null) { localIp = s2; Log.i(TAG, "本地 IP: " + s2 + " (" + n + ")"); return; }
            }

            Log.w(TAG, "未找到 192.168.1.x，使用默认 " + localIp);
        } catch (Throwable t) {
            Log.w(TAG, "探测本地 IP 失败: " + t);
        }
    }

    /** 从指定接口取符合前缀的 IP。 */
    private static String pickIp(String ifName, String prefix) {
        try {
            NetworkInterface nif = NetworkInterface.getByName(ifName);
            if (nif == null) return null;
            for (java.net.InterfaceAddress ia : nif.getInterfaceAddresses()) {
                InetAddress a = ia.getAddress();
                if (a == null || a.isLoopbackAddress()) continue;
                String ip = a.getHostAddress();
                if (ip != null && ip.startsWith(prefix)) return ip;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private void sendLoop(int svc, int inst, int grp) {
        try {
            byte[] find = buildFindService(svc, inst);
            byte[] sub = buildSubscribe(svc, inst, grp, localIp, listenPort);
            InetAddress dst = InetAddress.getByName(SD_MCAST);

            // 第 1 轮：先发 3 次 FindService（组播可能丢包）
            for (int i = 0; i < 3; i++) {
                sendSock.send(new DatagramPacket(find, find.length, dst, SD_PORT));
                Log.i(TAG, "FIND sent #" + (i + 1) + " (" + find.length + "B)");
                Thread.sleep(300);
            }

            Thread.sleep(500);

            // 第 2 轮：SubscribeEventgroup（发 2 次）
            for (int i = 0; i < 2; i++) {
                sendSock.send(new DatagramPacket(sub, sub.length, dst, SD_PORT));
                Log.i(TAG, "SUBSCRIBE sent #" + (i + 1) + " (" + sub.length + "B) svc=0x"
                        + Integer.toHexString(svc) + " inst=0x"
                        + Integer.toHexString(inst) + " grp=0x"
                        + Integer.toHexString(grp));
                Log.i(TAG, "  hex=" + hex(sub));
                Thread.sleep(400);
            }

            // 保活：每 2 秒重发订阅
            while (running) {
                Thread.sleep(2000);
                if (!running) break;
                try {
                    byte[] sub2 = buildSubscribe(svc, inst, grp, localIp, listenPort);
                    sendSock.send(new DatagramPacket(sub2, sub2.length, dst, SD_PORT));
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            if (running) Log.w(TAG, "发送失败: " + t);
        }
    }

    private void recvLoop() {
        byte[] buf = new byte[2048];
        while (running) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                recvSock.receive(p);
                int len = p.getLength();
                if (len < 16) continue;

                byte[] raw = new byte[len];
                System.arraycopy(buf, 0, raw, 0, len);

                int svc = ((raw[0] & 0xFF) << 8) | (raw[1] & 0xFF);
                int evt = ((raw[2] & 0xFF) << 8) | (raw[3] & 0xFF);
                int type = raw[14] & 0xFF;

                if (svc == 0xFFFF) {
                    // SD 报文（全部记录，方便分析）
                    if (listener != null) listener.onSd(type, raw);
                    Log.i(TAG, "[SD] type=0x" + Integer.toHexString(type)
                            + " len=" + len + " from=" + p.getAddress().getHostAddress()
                            + ":" + p.getPort() + " hex=" + hex(raw));
                } else {
                    // 事件
                    eventCount++;
                    byte[] payload = new byte[len - 16];
                    System.arraycopy(raw, 16, payload, 0, payload.length);
                    if (listener != null) listener.onEvent(svc, evt, type, payload, raw);
                    Log.i(TAG, "[EVT] svc=0x" + Integer.toHexString(svc)
                            + " evt=" + evt + " type=0x" + Integer.toHexString(type)
                            + " len=" + len + " payload=" + hex(payload));
                }
            } catch (Throwable t) {
                if (!running) break;
                // 超时/关闭后继续
            }
        }
    }

    // ══════════════════════════════════════════════════════
    // 报文构造（字节级参考公开协议实现）
    // ══════════════════════════════════════════════════════

    private static byte[] buildFindService(int svc, int inst) {
        // [2026-12-17 修复] 按 SOME/IP-SD / vsomeip 线格式重新构造 FindService（44 字节）：
        // Header(16) + Flags(1) + Reserved(3) + EntriesLen(4=16) + ServiceEntry(16) + OptionsLen(4=0)
        byte[] p = new byte[44];
        p[0] = (byte) 0xFF; p[1] = (byte) 0xFF; p[2] = (byte) 0x81; p[3] = 0x00;
        p[4] = 0; p[5] = 0; p[6] = 0; p[7] = 36;               // Length = 44-8
        p[8] = (byte) 0x90; p[9] = 0; p[10] = 0; p[11] = 1;     // RequestID 0x90000001
        p[12] = 1; p[13] = 1; p[14] = 2; p[15] = 0;             // Proto/Ifc/Notification/RC
        p[16] = (byte) 0xC0;
        p[17] = 0; p[18] = 0; p[19] = 0;                        // reserved_long(3)
        putU32(p, 20, 16);
        int e = 24;
        p[e + 0] = 0x00;                                         // FindService
        p[e + 1] = 0; p[e + 2] = 0; p[e + 3] = 0;               // indexes / num options
        p[e + 4] = (byte) ((svc >> 8) & 0xFF); p[e + 5] = (byte) (svc & 0xFF);   // ServiceId
        p[e + 6] = (byte) ((inst >> 8) & 0xFF); p[e + 7] = (byte) (inst & 0xFF); // InstanceId
        p[e + 8] = 0x01;                                         // Major 1
        p[e + 9] = 0; p[e + 10] = 0; p[e + 11] = 0x03;           // TTL 3s
        p[e + 12] = (byte) 0xFF; p[e + 13] = (byte) 0xFF; p[e + 14] = (byte) 0xFF; p[e + 15] = (byte) 0xFF;
        putU32(p, 40, 0);
        return p;
    }

    private static byte[] buildSubscribe(int svc, int inst, int grp,
                                         String ip, int port) {
        // [2026-12-17 修复] 原报文漏了 SD Flags 后的 Reserved(3) 及多处错位；
        // 按 vsomeip 线格式重写（56 字节）：Header16 + Flags1 + Reserved3 + EntriesLen4 + EventgroupEntry16
        // + OptionsLen4(=12) + IPv4EndpointOption12。
        byte[] p = new byte[56];
        p[0] = (byte) 0xFF; p[1] = (byte) 0xFF; p[2] = (byte) 0x81; p[3] = 0x00;
        p[4] = 0; p[5] = 0; p[6] = 0; p[7] = 48;               // Length = 56-8
        p[8] = (byte) 0x90; p[9] = 0; p[10] = 0; p[11] = 1;     // RequestID
        p[12] = 1; p[13] = 1; p[14] = 2; p[15] = 0;             // Proto/Ifc/Notification/RC
        p[16] = (byte) 0xC0;
        p[17] = 0; p[18] = 0; p[19] = 0;                        // reserved_long(3)
        putU32(p, 20, 16);
        int e = 24;
        p[e + 0] = 0x06;                                         // SubscribeEventgroup
        p[e + 1] = 0; p[e + 2] = 0; p[e + 3] = 0x10;            // NumOpt1=1
        p[e + 4] = (byte) ((svc >> 8) & 0xFF); p[e + 5] = (byte) (svc & 0xFF);
        p[e + 6] = (byte) ((inst >> 8) & 0xFF); p[e + 7] = (byte) (inst & 0xFF);
        p[e + 8] = 0x01;                                         // Major
        p[e + 9] = 0; p[e + 10] = 0; p[e + 11] = 0x05;          // TTL 5s
        p[e + 12] = 0; p[e + 13] = 0;                           // Reserved word
        p[e + 14] = (byte) ((grp >> 8) & 0xFF); p[e + 15] = (byte) (grp & 0xFF); // EventgroupId
        putU32(p, 40, 12);                                      // OptionsLength=12
        int o = 44;
        p[o + 0] = 0x00; p[o + 1] = 0x09;                       // Length=9
        p[o + 2] = 0x04; p[o + 3] = 0x00;                       // IPv4 Endpoint + reserved
        try {
            byte[] a = InetAddress.getByName(ip).getAddress();
            p[o + 4] = a[0]; p[o + 5] = a[1]; p[o + 6] = a[2]; p[o + 7] = a[3];
        } catch (Throwable t) {
            p[o + 4] = (byte) 192; p[o + 5] = (byte) 168; p[o + 6] = 1; p[o + 7] = 3;
        }
        p[o + 8] = 0x00;                                        // Reserved
        p[o + 9] = 0x11;                                        // UDP
        p[o + 10] = (byte) ((port >> 8) & 0xFF); p[o + 11] = (byte) (port & 0xFF);
        return p;
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 24) & 0xFF);
        b[off + 1] = (byte) ((v >> 16) & 0xFF);
        b[off + 2] = (byte) ((v >> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    private static String hex(byte[] b) {
        if (b == null || b.length == 0) return "";
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02X", x));
        return sb.toString();
    }
}
