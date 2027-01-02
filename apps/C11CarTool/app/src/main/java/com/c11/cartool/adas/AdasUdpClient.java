package com.c11.cartool.adas;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A16（2027-01-02）：C11CarTool 内自带的 ADAS SOME/IP-SD / UDP 订阅客户端。
 *
 * <p>纯 Java、无 Android 依赖、无底座改动。车友 c11-cockpit v9.8.23 的
 * {@code SomeIpSignalClient} 已证明可以用标准 UDP socket 组 SOME/IP-SD 报文并接收事件；
 * 本类按同一协议参数实现，只订阅 CAN 服务 {@code 36931}/{@code 36932}/事件组 {@code 17424}，
 * 只把 {@link AdasSignalPolicy} 白名单内的 ADAS 状态事件写入内存快照并回调。</p>
 *
 * <p><b>安全边界</b>：本类发出的唯一报文是 SOME/IP-SD 的 FindService / SubscribeEventgroup
 * （只读订阅），不会发送任何 SOME/IP 事件/车控报文；不调用 exec/am/dumpsys，不依赖 root。
 * 已知限制：车友 2027-01-01 实车结论是“本车 SOME/IP 只对 root vsomeip 应答，普通 App 的
 * SD 订阅可能无应答”——因此上层必须把“无数据”显示为等待，而不是假装成功；是否可用以
 * 驻车只读实车验证为准（B3）。</p>
 *
 * <p>协议参数（车友实车标定）：SD 组播 {@code 224.224.244.245:30490}；本地接收端口
 * {@code 30656}（避开底座旧 30555 与车友 App 的 30655）；发送 TTL：Find 3s / Subscribe 5s，
 * 订阅每 2 秒保活。</p>
 */
public final class AdasUdpClient {
    public static final String SD_MCAST = "224.224.244.245";
    public static final int SD_PORT = 30490;
    public static final int SERVICE_CAN = 36931;
    public static final int INSTANCE_CAN = 36932;
    public static final int GROUP_CAN = 17424;
    /** 避开底座 30555 与车友 App 30655。 */
    public static final int LISTEN_PORT = 30656;
    /** 进程内共享实例：Signal Center 启动的订阅可被 DashboardData 直接消费（均在 Cart 内）。 */
    private static final AdasUdpClient SHARED = new AdasUdpClient();
    public static AdasUdpClient shared() { return SHARED; }

    /** 事件回调（可选）；文本/时间戳用于 UI 或日志。 */
    public interface Listener {
        void onAdasEvent(int eventId, String value, byte[] payload, long tsMs);
        void onStatus(String message);
    }

    /** 一条最新事件快照。 */
    public static final class Entry {
        public final int eventId;
        public final String value;
        public final byte[] payload;
        public final long tsMs;
        public final int count;

        Entry(int eventId, String value, byte[] payload, long tsMs, int count) {
            this.eventId = eventId;
            this.value = value;
            this.payload = payload;
            this.tsMs = tsMs;
            this.count = count;
        }
    }

    /** 解析出的 NOTIFICATION 事件（纯内存对象）。 */
    public static final class Event {
        public final int eventId;
        public final String value;
        public final byte[] payload;
        public final long tsMs;

        Event(int eventId, String value, byte[] payload, long tsMs) {
            this.eventId = eventId;
            this.value = value;
            this.payload = payload;
            this.tsMs = tsMs;
        }
    }

    private final Listener listener;
    private final String sdHost;
    private final int sdPort;
    private final int listenPort;
    /** null/空 = 自动选 eth1 / 192.168.1.x；非空 = 测试用显式绑定地址（回环自测）。 */
    private final String bindIp;
    private final Map<Integer, Entry> latest = new ConcurrentHashMap<Integer, Entry>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread worker;
    private volatile DatagramSocket sendSock;
    private volatile MulticastSocket recvSock;
    private volatile String localIp = "192.168.1.3";
    private volatile String lastStatus = "未启动";
    private volatile long lastEventAtMs = 0L;
    private volatile long eventCount = 0L;
    /** [B3 实车诊断] 所有收到的 UDP 包分类计数：SD 报文 / NOTIFICATION / 其它（REQUEST 等）。 */
    private volatile long packetCount = 0L;
    private volatile long sdCount = 0L;
    private volatile long notificationCount = 0L;
    private volatile long otherPacketCount = 0L;

    public AdasUdpClient() { this(null, null, 0, 0, null); }

    public AdasUdpClient(Listener listener) { this(listener, null, 0, 0, null); }

    /**
     * 默认端点（供内部/测试覆写本机回环端点）：sdHost 为空用组播默认值，端口/本地端口 <=0 用默认值。
     * 生产默认始终使用 SD_MCAST:SD_PORT / LISTEN_PORT；回环配置仅用于本机自测。
     */
    public AdasUdpClient(Listener listener, String sdHost, int sdPort, int listenPort, String bindIp) {
        this.listener = listener;
        this.sdHost = (sdHost == null || sdHost.isEmpty()) ? SD_MCAST : sdHost;
        this.sdPort = sdPort > 0 ? sdPort : SD_PORT;
        this.listenPort = listenPort > 0 ? listenPort : LISTEN_PORT;
        this.bindIp = bindIp;
    }

    public boolean isRunning() { return running.get(); }
    public String lastStatus() { return lastStatus; }
    public String localIp() { return localIp; }
    public long eventCount() { return eventCount; }
    public long packetCount() { return packetCount; }
    public long sdCount() { return sdCount; }
    public long notificationCount() { return notificationCount; }
    public long otherPacketCount() { return otherPacketCount; }
    public long lastEventAtMs() { return lastEventAtMs; }
    public int localPort() { return listenPort; }

    public Entry entry(int eventId) { return latest.get(eventId); }

    public Map<Integer, Entry> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<Integer, Entry>(latest));
    }

    public void clearSnapshot() { latest.clear(); }

    /** 幂等启动：已在运行返回 false，表示未重复启动。 */
    public boolean start() {
        if (running.get()) return false;
        if (!running.compareAndSet(false, true)) return false;
        setStatus("启动中…");
        Thread t = new Thread(new Runnable() {
            @Override public void run() { runLoop(); }
        }, "c11-adas-udp");
        t.setDaemon(true);
        worker = t;
        t.start();
        return true;
    }

    public void stop() {
        running.set(false);
        closeSockets();
        Thread t = worker;
        if (t != null && t != Thread.currentThread()) t.interrupt();
        setStatus("已停止");
    }

    private void setStatus(String s) {
        lastStatus = s == null ? "" : s;
        Listener l = listener;
        if (l != null) {
            try { l.onStatus(lastStatus); } catch (Throwable ignored) { }
        }
    }

    private void closeSockets() {
        try { MulticastSocket r = recvSock; if (r != null) r.close(); } catch (Throwable ignored) { }
        try { DatagramSocket s = sendSock; if (s != null) s.close(); } catch (Throwable ignored) { }
        recvSock = null;
        sendSock = null;
    }

    private void runLoop() {
        while (running.get()) {
            try {
                session();
            } catch (Throwable t) {
                if (running.get()) setStatus("会话异常: " + t.getClass().getSimpleName());
            } finally {
                closeSockets();
            }
            if (!running.get()) break;
            try { Thread.sleep(3000L); } catch (InterruptedException e) { break; }
        }
        running.set(false);
        setStatus("已停止");
    }

    private void session() throws Exception {
        NetworkInterface nif = null;
        String ip;
        boolean explicitBind = bindIp != null && !bindIp.isEmpty();
        if (explicitBind) {
            ip = bindIp;
        } else {
            nif = pickInterface();
            ip = pickLocalIp(nif);
        }
        localIp = ip;
        MulticastSocket rs = new MulticastSocket(null);
        rs.setReuseAddress(true);
        rs.bind(new InetSocketAddress(InetAddress.getByName(ip), listenPort));
        rs.setSoTimeout(1000);
        InetAddress group = InetAddress.getByName(sdHost);
        if (!explicitBind) {
            try {
                if (nif != null) rs.joinGroup(new InetSocketAddress(group, sdPort), nif);
                else rs.joinGroup(group);
            } catch (Throwable ignored) { /* 加入组播失败仍可收单播事件 */ }
        }
        recvSock = rs;

        final DatagramSocket ss = new DatagramSocket();
        ss.setReuseAddress(true);
        sendSock = ss;
        Thread tx = new Thread(new Runnable() {
            @Override public void run() { txLoop(ss, localIp); }
        }, "c11-adas-udp-tx");
        tx.setDaemon(true);
        tx.start();

        setStatus("监听 " + ip + ":" + listenPort + " · 订阅 36931/36932/17424");
        byte[] buf = new byte[2048];
        while (running.get()) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                rs.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            } catch (Throwable t) {
                if (!running.get()) break;
                throw t;
            }
            int len = p.getLength();
            if (len < 16) continue;
            byte[] raw = Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + len);
            packetCount++;
            int rsvc = ((raw[0] & 0xFF) << 8) | (raw[1] & 0xFF);
            if (rsvc == 0xFFFF) {
                sdCount++;
                continue;
            }
            if ((raw[14] & 0xFF) == 0x02) notificationCount++;
            else otherPacketCount++;
            Event ev = parseNotification(raw, System.currentTimeMillis());
            if (ev == null) continue;
            Entry prev = latest.get(ev.eventId);
            Entry e = new Entry(ev.eventId, ev.value, ev.payload, ev.tsMs, prev == null ? 1 : prev.count + 1);
            latest.put(ev.eventId, e);
            eventCount++;
            lastEventAtMs = ev.tsMs;
            Listener l = listener;
            if (l != null) {
                try { l.onAdasEvent(ev.eventId, ev.value, ev.payload, ev.tsMs); } catch (Throwable ignored) { }
            }
        }
    }

    private void txLoop(DatagramSocket ss, String ip) {
        try {
            byte[] find = buildFindService();
            byte[] sub = buildSubscribe(ip, listenPort);
            InetAddress group = InetAddress.getByName(sdHost);
            for (int i = 0; i < 3 && running.get(); i++) {
                ss.send(new DatagramPacket(find, find.length, group, sdPort));
                Thread.sleep(300L);
            }
            if (!running.get()) return;
            Thread.sleep(500L);
            for (int n = 0; n < 2 && running.get(); n++) {
                ss.send(new DatagramPacket(sub, sub.length, group, sdPort));
                Thread.sleep(400L);
            }
            while (running.get()) {
                Thread.sleep(2000L);
                if (!running.get()) break;
                ss.send(new DatagramPacket(sub, sub.length, group, sdPort));
            }
        } catch (Throwable t) {
            if (running.get()) setStatus("订阅发送异常: " + t.getClass().getSimpleName());
        }
    }

    /**
     * 解析一条 UDP 报文：仅接受 SOME/IP NOTIFICATION（type=0x02）、service=36931、
     * event 在 {@link AdasSignalPolicy} 白名单内；其它返回 null。
     */
    static Event parseNotification(byte[] raw, long nowMs) {
        if (raw == null || raw.length < 16) return null;
        int svc = ((raw[0] & 0xFF) << 8) | (raw[1] & 0xFF);
        int evt = ((raw[2] & 0xFF) << 8) | (raw[3] & 0xFF);
        int type = raw[14] & 0xFF;
        if (svc != SERVICE_CAN) return null;
        if (type != 0x02) return null;
        if (!AdasSignalPolicy.isAdasEvent(evt)) return null;
        byte[] payload = Arrays.copyOfRange(raw, 16, raw.length);
        return new Event(evt, AdasSignalPolicy.decode(payload), payload, nowMs);
    }

    /** FindService（44B）：Header16 + Flags/Reserved/EntriesLen + FindServiceEntry16 + OptionsLen0。 */
    static byte[] buildFindService() {
        byte[] p = new byte[44];
        put16(p, 0, 0xFFFF);
        put16(p, 2, 0x8100);
        put32(p, 4, 36);
        put32(p, 8, 0x90000001);
        p[12] = 0x01; p[13] = 0x01; p[14] = 0x02; p[15] = 0x00;
        p[16] = (byte) 0xC0;
        put32(p, 20, 16);
        int e = 24;
        p[e] = 0x00; // FindService
        put16(p, e + 4, SERVICE_CAN);
        put16(p, e + 6, INSTANCE_CAN);
        p[e + 8] = 0x01;
        p[e + 9] = 0x00; p[e + 10] = 0x00; p[e + 11] = 0x03; // TTL 3s
        put32(p, e + 12, -1);
        put32(p, 40, 0);
        return p;
    }

    /** SubscribeEventgroup（56B）：Header16 + EventgroupEntry + IPv4EndpointOption。 */
    static byte[] buildSubscribe(String ip, int port) {
        byte[] p = new byte[56];
        put16(p, 0, 0xFFFF);
        put16(p, 2, 0x8100);
        put32(p, 4, 48);
        put32(p, 8, 0x90000001);
        p[12] = 0x01; p[13] = 0x01; p[14] = 0x02; p[15] = 0x00;
        p[16] = (byte) 0xC0;
        put32(p, 20, 16);
        int e = 24;
        p[e] = 0x06; // SubscribeEventgroup
        p[e + 3] = 0x10; // num options = 1
        put16(p, e + 4, SERVICE_CAN);
        put16(p, e + 6, INSTANCE_CAN);
        p[e + 8] = 0x01;
        p[e + 9] = 0x00; p[e + 10] = 0x00; p[e + 11] = 0x05; // TTL 5s
        put16(p, e + 12, 0);
        put16(p, e + 14, GROUP_CAN);
        put32(p, 40, 12);
        int o = 44;
        put16(p, o, 0x0009);
        put16(p, o + 2, 0x0400); // IPv4 Endpoint
        try {
            byte[] a = InetAddress.getByName(ip).getAddress();
            if (a.length == 4) System.arraycopy(a, 0, p, o + 4, 4);
        } catch (Throwable ignored) { }
        p[o + 9] = 0x11; // UDP
        put16(p, o + 10, port);
        return p;
    }

    private static NetworkInterface pickInterface() {
        try {
            NetworkInterface eth1 = NetworkInterface.getByName("eth1");
            if (eth1 != null && eth1.isUp() && ipv4Of(eth1) != null) return eth1;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                String ip = ipv4Of(n);
                if (ip != null && ip.startsWith("192.168.1.")) return n;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static String pickLocalIp(NetworkInterface nif) {
        String s = ipv4Of(nif);
        if (s != null && s.startsWith("192.168.1.")) return s;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                String ip = ipv4Of(n);
                if (ip != null && ip.startsWith("192.168.1.")) return ip;
            }
        } catch (Throwable ignored) { }
        return s != null ? s : "192.168.1.3";
    }

    private static String ipv4Of(NetworkInterface nif) {
        if (nif == null) return null;
        try {
            for (java.net.InterfaceAddress ia : nif.getInterfaceAddresses()) {
                InetAddress a = ia.getAddress();
                if (a == null || a.isLoopbackAddress()) continue;
                String host = a.getHostAddress();
                if (host != null && host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) return host;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static void put32(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 24) & 0xFF);
        b[off + 1] = (byte) ((v >> 16) & 0xFF);
        b[off + 2] = (byte) ((v >> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    /** 仅供诊断/日志：事件的简短描述。 */
    public static String describe(int eventId, String value) {
        AdasSignalPolicy.Signal s = AdasSignalPolicy.find(eventId);
        return (s == null ? ("evt " + eventId) : (s.name + "(" + s.label + ")")) + " = " + (value == null ? "—" : value);
    }
}
