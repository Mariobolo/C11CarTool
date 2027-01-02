package com.c11.cartool.adas;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * [P0 AdsVision 2027-01-02] ADS621 SOME/IP-SD 只读视觉订阅客户端（纯 Java 核心，自研）。
 *
 * <p>依据车友文档《C11车机ADAS数据订阅》与 C11AdasDemo 静态分析整理出的协议事实实现，不复制源码：</p>
 * <ul>
 *   <li>SD socket 绑定本机 192.168.1.3:30490（Android 用 SO_REUSEADDR+SO_REUSEPORT），并<b>从源端口 30490</b>
 *       向 192.168.1.25:30490 单播 SubscribeEventgroup：service 0xA000 / instance 0xA100 / eventgroup 0xA200，
 *       TTL=3s 每 1500ms 续订，IPv4 endpoint option 指向 192.168.1.3:31000/udp；退出 TTL=0；</li>
 *   <li>数据 UDP socket 绑定 192.168.1.3:31000，只接受源地址 192.168.1.25、源端口 30509 的报文；</li>
 *   <li>只解析 service 0xA000 的 SOME/IP NOTIFICATION(type 0x02) 及 SOME/IP-TP(type 0x20|0x02)，
 *       支持单 UDP 多帧、TP 重组(4MiB/5s)，UTF-8 JSON；只处理 getFusionObjInfo/getLaneInfo(基础+扩展)；</li>
 *   <li>出站只有 SD 订阅/退订，不发送任何车控/控制请求事件；默认不启动，必须用户显式 start。</li>
 * </ul>
 *
 * <p>线程模型：单工作线程；SD 发送与数据接收同线程，数据 socket SO_TIMEOUT=150ms 以便到点续订；
 * 状态通过 volatile 字段/不可变快照暴露给 UI，不在本类触碰任何 UI/Android API（除子类注入的 SdSender）。</p>
 */
public class AdsVisionClient {
    public static final String DEFAULT_LOCAL_IP = "192.168.1.3";
    public static final String DEFAULT_ADS_IP = "192.168.1.25";
    public static final int SD_PORT = 30490;
    public static final int DATA_PORT = 31000;
    public static final int EVENT_SOURCE_PORT = 30509;
    public static final int SERVICE_ID = 0xA000;
    public static final int INSTANCE_ID = 0xA100;
    public static final int EVENTGROUP_ID = 0xA200;
    public static final int EVENT_FUSION_BASIC = 41476; // 0xA204 getFusionObjInfo
    public static final int EVENT_LANE_BASIC = 41477;   // 0xA205 getLaneInfo
    public static final int EVENT_LANE_EXT = 41489;     // 0xA211 getLaneInfo extended
    public static final long SUB_INTERVAL_MS = 1500L;
    public static final int SUB_TTL_SECONDS = 3;
    public static final int TP_TIMEOUT_MS = 5000;
    public static final int MAX_TP_BUFFER = 4 * 1024 * 1024;
    public static final int MAX_OBSTACLES = 10;
    public static final int MAX_OBSTACLE_READ = 32;
    public static final int MAX_LISTEN_DATAGRAM = 65535;

    /** SD 发送端口抽象：生产由 AndroidSdSender 用原生 fd + SO_REUSEPORT；纯 JVM 回环用普通 UDP socket。 */
    public interface SdSender extends Closeable {
        void send(byte[] data, InetAddress dst, int port) throws IOException;
    }

    public static final class Obstacle {
        public final int id;
        public final float x;
        public final float z;
        public final int sourceType;
        public final int carType;
        public final int color;      // 0 普通 / 1 FCW或AEB / 2 FDM / 3 ACC
        public final int direction;  // 0/90/180/270
        public final long receivedAtMs;

        Obstacle(int id, float x, float z, int sourceType, int carType, int color, int direction, long receivedAtMs) {
            this.id = id; this.x = x; this.z = z; this.sourceType = sourceType; this.carType = carType;
            this.color = color; this.direction = direction; this.receivedAtMs = receivedAtMs;
        }
    }

    public static final class Lane {
        public final int laneId;
        public final int laneType;
        public final int lineType;
        public final float c0;
        public final float c1;
        public final float c2;
        public final float nearZ;
        public final float farZ;
        public final long receivedAtMs;

        Lane(int laneId, int laneType, int lineType, float c0, float c1, float c2, float nearZ, float farZ, long receivedAtMs) {
            this.laneId = laneId; this.laneType = laneType; this.lineType = lineType;
            this.c0 = c0; this.c1 = c1; this.c2 = c2; this.nearZ = nearZ; this.farZ = farZ;
            this.receivedAtMs = receivedAtMs;
        }
    }

    public static final class Snapshot {
        public final long txSubscriptions;
        public final long datagrams;
        public final long foreignDatagrams;
        public final long someIpFrames;
        public final long notifications;
        public final long parseErrors;
        public final long tpCompleted;
        public final long tpDropped;
        public final long lastRxAtMs;
        public final List<Obstacle> obstacles;
        public final List<Lane> basicLanes;
        public final List<Lane> extLanes;

        Snapshot(AdsVisionClient c) {
            this.txSubscriptions = c.txSubscriptions;
            this.datagrams = c.datagrams;
            this.foreignDatagrams = c.foreignDatagrams;
            this.someIpFrames = c.someIpFrames;
            this.notifications = c.notifications;
            this.parseErrors = c.parseErrors;
            this.tpCompleted = c.tpCompleted;
            this.tpDropped = c.tpDropped;
            this.lastRxAtMs = c.lastRxAtMs;
            this.obstacles = c.obstacles;
            this.basicLanes = c.basicLanes;
            this.extLanes = c.extLanes;
        }

        public int obstacleCount() { return obstacles.size(); }
        public int laneCount() { return !extLanes.isEmpty() ? extLanes.size() : basicLanes.size(); }
    }

    private static final class TpGroup {
        byte[] buf = new byte[65536];
        int len;
        long lastMonoMs;
        int segments;
    }

    private final String localIp;
    private final int localSdPort;
    private final int localDataPort;
    private final String adsIp;
    private final int adsSdPort;
    private final int eventSourcePort;

    private final Map<Long, TpGroup> tpGroups = new HashMap<>();
    private volatile boolean running = false;
    private volatile String lastError = "";
    private volatile long txSubscriptions = 0;
    private volatile long datagrams = 0;
    private volatile long foreignDatagrams = 0;
    private volatile long someIpFrames = 0;
    private volatile long notifications = 0;
    private volatile long parseErrors = 0;
    private volatile long tpCompleted = 0;
    private volatile long tpDropped = 0;
    private volatile long lastRxAtMs = 0;
    private volatile List<Obstacle> obstacles = Collections.emptyList();
    private volatile List<Lane> basicLanes = Collections.emptyList();
    private volatile List<Lane> extLanes = Collections.emptyList();
    private Thread worker;

    /** 回环/测试可指定全部地址端口；生产用 AndroidAdsVisionClient 默认构造（192.168.1.3/192.168.1.25 等）。 */
    public AdsVisionClient(String localIp, int localSdPort, int localDataPort,
                           String adsIp, int adsSdPort, int eventSourcePort) {
        parseIpv4(localIp);
        parseIpv4(adsIp);
        checkPort(localSdPort, "localSdPort");
        checkPort(localDataPort, "localDataPort");
        checkPort(adsSdPort, "adsSdPort");
        checkPort(eventSourcePort, "eventSourcePort");
        this.localIp = localIp; this.localSdPort = localSdPort; this.localDataPort = localDataPort;
        this.adsIp = adsIp; this.adsSdPort = adsSdPort; this.eventSourcePort = eventSourcePort;
    }

    private static void checkPort(int p, String name) {
        if (p <= 0 || p > 65535) throw new IllegalArgumentException(name + " invalid");
    }

    /** 纯 Java 源端口绑定发送（回环测试/无 SO_REUSEPORT 需求环境）；Android 生产由子类替换为原生 fd。 */
    protected SdSender openSdSender(InetSocketAddress local) throws Exception {
        final DatagramSocket raw = new DatagramSocket(null);
        raw.setReuseAddress(true);
        try {
            raw.bind(local);
        } catch (Exception e) {
            try { raw.close(); } catch (Throwable ignored) { }
            throw e;
        }
        return new SdSender() {
            private boolean closed = false;
            @Override public void send(byte[] data, InetAddress dst, int port) throws IOException {
                if (closed) throw new IOException("SD socket closed");
                raw.send(new DatagramPacket(data, data.length, dst, port));
            }
            @Override public void close() {
                if (closed) return;
                closed = true;
                try { raw.close(); } catch (Throwable ignored) { }
            }
        };
    }

    public synchronized void start() {
        if (running) return;
        resetState();
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() { runLoop(); }
        }, "AdsVision");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    public synchronized void stop() {
        if (!running && worker == null) return;
        running = false;
        Thread t = worker;
        if (t != null) {
            t.interrupt();
            try { t.join(2500L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        worker = null;
    }

    private void resetState() {
        txSubscriptions = 0; datagrams = 0; foreignDatagrams = 0; someIpFrames = 0; notifications = 0;
        parseErrors = 0; tpCompleted = 0; tpDropped = 0; lastRxAtMs = 0; lastError = "";
        obstacles = Collections.emptyList(); basicLanes = Collections.emptyList(); extLanes = Collections.emptyList();
        tpGroups.clear();
    }

    public boolean isRunning() { return running; }
    public String lastError() { return lastError; }
    public String localIp() { return localIp; }
    public int localDataPort() { return localDataPort; }
    public int localSdPort() { return localSdPort; }
    public int adsSdPort() { return adsSdPort; }
    public Snapshot snapshot() { return new Snapshot(this); }

    private static long monoMs() { return System.nanoTime() / 1_000_000L; }

    private void runLoop() {
        SdSender sd = null;
        DatagramSocket data = null;
        try {
            sd = openSdSender(new InetSocketAddress(InetAddress.getByName(localIp), localSdPort));
            data = new DatagramSocket(null);
            data.setReuseAddress(true);
            data.bind(new InetSocketAddress(InetAddress.getByName(localIp), localDataPort));
            data.setSoTimeout(150);
            InetAddress adsAddr = InetAddress.getByName(adsIp);
            InetAddress expectedSrc = InetAddress.getByName(adsIp);
            byte[] buf = new byte[MAX_LISTEN_DATAGRAM];
            long nextSub = 0L;
            int session = 1;
            boolean reboot = true;
            while (running) {
                long mono = monoMs();
                if (mono >= nextSub) {
                    sd.send(buildSubscribe(session++, SUB_TTL_SECONDS, reboot, localIp, localDataPort), adsAddr, adsSdPort);
                    txSubscriptions++;
                    reboot = false;
                    lastError = "";
                    nextSub = mono + SUB_INTERVAL_MS;
                }
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    data.receive(p);
                    if (p.getAddress() != null && expectedSrc.equals(p.getAddress()) && p.getPort() == eventSourcePort) {
                        datagrams++;
                        lastRxAtMs = System.currentTimeMillis();
                        processDatagram(buf, p.getLength(), mono);
                    } else {
                        foreignDatagrams++;
                    }
                } catch (SocketTimeoutException ignored) {
                }
                expireTp(monoMs());
            }
            // 退出退订两次 TTL=0（仍从同一 SD 源端口发出）。
            // stop() 会 interrupt 本线程，因此两次发送分开 catch，且 sleep 抛中断后仍必须发第二包。
            try {
                sd.send(buildSubscribe(session++, 0, false, localIp, localDataPort), adsAddr, adsSdPort);
            } catch (Throwable ignored) { }
            try { Thread.sleep(25L); } catch (InterruptedException ignored) { Thread.interrupted(); }
            try {
                sd.send(buildSubscribe(session++, 0, false, localIp, localDataPort), adsAddr, adsSdPort);
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            if (running) lastError = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        } finally {
            if (data != null) { try { data.close(); } catch (Throwable ignored) { } }
            if (sd != null) { try { sd.close(); } catch (Throwable ignored) { } }
            running = false;
        }
    }

    /** 56B SOME/IP-SD SubscribeEventgroup（或 TTL=0 退订）报文字节；字段偏移与车友文档/静态分析一致。 */
    static byte[] buildSubscribe(int session, int ttl, boolean reboot, String endpointIp, int endpointPort) {
        byte[] ip = parseIpv4(endpointIp);
        checkPort(endpointPort, "endpointPort");
        if (ttl < 0) ttl = 0;
        if (ttl > 0xFFFFFF) ttl = 0xFFFFFF;
        byte[] b = new byte[56];
        ByteBuffer w = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN);
        putU16(w, 0, 0xFFFF);                       // SOME/IP-SD service
        putU16(w, 2, 0x8100);                       // SD method
        putU32(w, 4, 48);                           // length after this field
        putU16(w, 8, 0);                            // client id
        putU16(w, 10, session & 0xFFFF);            // session id
        b[12] = 1;                                  // protocol version
        b[13] = 1;                                  // interface version
        b[14] = 2;                                  // message type NOTIFICATION
        b[15] = 0;                                  // return code
        b[16] = (byte) ((reboot ? 0x80 : 0) | 0x40); // reboot flag + unicast flag
        putU32(w, 20, 16);                          // entries length
        b[24] = 6;                                  // SubscribeEventgroup entry
        b[25] = 0; b[26] = 0; b[27] = 1;            // index1/index2/numOptions
        putU16(w, 28, SERVICE_ID);
        putU16(w, 30, INSTANCE_ID);
        b[32] = 0;                                  // major version
        b[33] = (byte) ((ttl >>> 16) & 0xFF);       // TTL 24-bit
        b[34] = (byte) ((ttl >>> 8) & 0xFF);
        b[35] = (byte) (ttl & 0xFF);
        putU16(w, 38, EVENTGROUP_ID);
        putU32(w, 40, 12);                          // options length
        putU16(w, 44, 9);                           // IPv4 endpoint option length
        b[46] = 4;                                  // IPv4 endpoint option type
        b[47] = 0;
        System.arraycopy(ip, 0, b, 48, 4);
        b[52] = 0;                                  // reserved
        b[53] = 17;                                 // UDP
        putU16(w, 54, endpointPort);
        return b;
    }

    private static void putU16(ByteBuffer b, int off, int v) { b.put(off, (byte) ((v >>> 8) & 0xFF)); b.put(off + 1, (byte) (v & 0xFF)); }
    private static void putU32(ByteBuffer b, int off, int v) {
        b.put(off, (byte) ((v >>> 24) & 0xFF)); b.put(off + 1, (byte) ((v >>> 16) & 0xFF));
        b.put(off + 2, (byte) ((v >>> 8) & 0xFF)); b.put(off + 3, (byte) (v & 0xFF));
    }
    private static int u16(byte[] d, int off) { return ((d[off] & 0xFF) << 8) | (d[off + 1] & 0xFF); }
    private static long u32(byte[] d, int off) {
        return ((long) (d[off] & 0xFF) << 24) | ((long) (d[off + 1] & 0xFF) << 16)
                | ((long) (d[off + 2] & 0xFF) << 8) | (long) (d[off + 3] & 0xFF);
    }

    private static byte[] parseIpv4(String ip) {
        if (ip == null) throw new IllegalArgumentException("ip required");
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) throw new IllegalArgumentException("IPv4 required: " + ip);
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) throw new IllegalArgumentException("invalid IPv4: " + ip);
            int v;
            try { v = Integer.parseInt(parts[i]); } catch (NumberFormatException e) { throw new IllegalArgumentException("invalid IPv4: " + ip); }
            if (v < 0 || v > 255) throw new IllegalArgumentException("invalid IPv4: " + ip);
            out[i] = (byte) v;
        }
        return out;
    }

    private void processDatagram(byte[] d, int len, long monoMs) {
        int i = 0;
        while (i + 16 <= len) {
            int service = u16(d, i);
            int event = u16(d, i + 2);
            long l = u32(d, i + 4);
            if (l < 8 || l > Integer.MAX_VALUE - 8) return;
            long frameLen = l + 8;
            if (frameLen < 16 || frameLen > len - i) return;
            int client = u16(d, i + 8);
            int session = u16(d, i + 10);
            int type = d[i + 14] & 0xFF;
            int payloadOff = i + 16;
            int payloadLen = (int) frameLen - 16;
            if (service == SERVICE_ID) {
                someIpFrames++;
                if (type == 0x02) {
                    notifications++;
                    dispatch(event, d, payloadOff, payloadLen);
                } else if ((type & 0x20) != 0 && (type & 0x1F) == 0x02) {
                    notifications++;
                    handleTp(event, client, session, d, payloadOff, payloadLen, monoMs);
                }
            }
            i += (int) frameLen;
        }
    }

    private void handleTp(int event, int client, int session, byte[] d, int off, int len, long monoMs) {
        if (len < 4) { tpDropped++; return; }
        long w = u32(d, off);
        long byteOff = (w >>> 4) * 16L;
        boolean more = (w & 1L) != 0L;
        int dataLen = len - 4;
        long endLong = byteOff + dataLen;
        if (byteOff < 0 || byteOff > MAX_TP_BUFFER || endLong > MAX_TP_BUFFER) { tpDropped++; return; }
        int start = (int) byteOff;
        int end = (int) endLong;
        long key = ((long) (event & 0xFFFF) << 48) | ((long) (client & 0xFFFF) << 32) | (session & 0xFFFFL);
        TpGroup g = tpGroups.get(key);
        if (g == null) {
            g = new TpGroup();
            g.lastMonoMs = monoMs;
            tpGroups.put(key, g);
        }
        if (start == 0) g.len = 0;
        if (end > g.buf.length) {
            int cap = g.buf.length;
            while (cap < end && cap < MAX_TP_BUFFER) cap *= 2;
            if (cap > MAX_TP_BUFFER) cap = MAX_TP_BUFFER;
            if (cap < end) { tpGroups.remove(key); tpDropped++; return; }
            byte[] nb = new byte[cap];
            System.arraycopy(g.buf, 0, nb, 0, Math.min(g.len, cap));
            g.buf = nb;
        }
        System.arraycopy(d, off + 4, g.buf, start, dataLen);
        if (end > g.len) g.len = end;
        g.lastMonoMs = monoMs;
        g.segments++;
        if (!more) {
            tpGroups.remove(key);
            tpCompleted++;
            dispatch(event, g.buf, 0, g.len);
        }
    }

    private void expireTp(long nowMonoMs) {
        if (tpGroups.isEmpty()) return;
        Iterator<Map.Entry<Long, TpGroup>> it = tpGroups.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, TpGroup> e = it.next();
            if (nowMonoMs - e.getValue().lastMonoMs > TP_TIMEOUT_MS) { it.remove(); tpDropped++; }
        }
    }

    private void dispatch(int event, byte[] data, int off, int len) {
        try {
            JSONObject root = new JSONObject(new String(data, off, len, StandardCharsets.UTF_8));
            String method = root.optString("method", "");
            if (event == EVENT_FUSION_BASIC && "getFusionObjInfo".equals(method)) {
                parseFusion(root);
            } else if (event == EVENT_LANE_BASIC && "getLaneInfo".equals(method)) {
                parseBasicLanes(root);
            } else if (event == EVENT_LANE_EXT && "getLaneInfo".equals(method)) {
                parseExtendedLanes(root);
            }
        } catch (Throwable t) {
            parseErrors++;
        }
    }

    private void parseFusion(JSONObject root) {
        try {
            long now = System.currentTimeMillis();
            JSONObject params = root.optJSONObject("params");
            if (params == null) return;
            JSONArray info = params.optJSONArray("info");
            List<Obstacle> out = new ArrayList<>();
            if (info != null) {
                int max = Math.min(info.length(), MAX_OBSTACLE_READ);
                for (int i = 0; i < max && out.size() < MAX_OBSTACLES; i++) {
                    JSONObject o = info.optJSONObject(i);
                    if (o == null || !o.has("FusionObjX") || !o.has("FusionObjY") || !o.has("FusionObjType")) continue;
                    double x = o.optDouble("FusionObjX", Double.NaN);
                    double z = o.optDouble("FusionObjY", Double.NaN);
                    if (!Double.isFinite(x) || !Double.isFinite(z)) continue;
                    if (!(z >= 0.0d && z < 150.0d)) continue;
                    if (Math.abs(x) >= (z * 23.0d / 154.5d + 5.0d) + 0.6699029126213593d) continue;
                    int rawType = o.optInt("FusionObjType", -1);
                    int carType = rawType == 1 ? 2 : rawType == 2 ? 5 : rawType;
                    if (carType < 1 || carType > 7) continue;
                    int color = 0;
                    if (o.optInt("FusionObjFCW", 0) == 1 || o.optInt("FusionObjAEB", 0) == 1) color = 1;
                    else if (o.optInt("FusionObjFDM", 0) == 1) color = 2;
                    else if (o.optInt("FusionObjACC", 0) == 1) color = 3;
                    int order = o.optInt("FusionObjOrder", 0);
                    int dir = order == 1 ? 180 : order == 2 ? 270 : order == 3 ? 90 : 0;
                    out.add(new Obstacle(o.optInt("FusionObjID", i), (float) x, (float) z, rawType, carType, color, dir, now));
                }
            }
            obstacles = Collections.unmodifiableList(out);
        } catch (Throwable t) {
            parseErrors++;
        }
    }

    private void parseBasicLanes(JSONObject root) {
        try {
            long now = System.currentTimeMillis();
            JSONObject params = root.optJSONObject("params");
            if (params == null) return;
            JSONArray info = params.optJSONArray("info");
            List<Lane> out = new ArrayList<>();
            if (info != null) {
                for (int i = 0; i < info.length(); i++) {
                    JSONObject o = info.optJSONObject(i);
                    if (o == null) continue;
                    double a = o.optDouble("LaneCoefA", Double.NaN);
                    double b = o.optDouble("LaneCoefB", Double.NaN);
                    double c = o.optDouble("LaneCoefC", Double.NaN);
                    if (!Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(c)) continue;
                    out.add(new Lane(o.optInt("LaneID", i), o.optInt("LaneType", 0), 0,
                            (float) c, (float) b, (float) a, 1.0f, 90.0f, now));
                }
            }
            basicLanes = Collections.unmodifiableList(out);
        } catch (Throwable t) {
            parseErrors++;
        }
    }

    private void parseExtendedLanes(JSONObject root) {
        try {
            long now = System.currentTimeMillis();
            JSONObject params = root.optJSONObject("params");
            if (params == null) return;
            JSONArray info = params.optJSONArray("info");
            List<Lane> out = new ArrayList<>();
            if (info != null) {
                for (int i = 0; i < info.length(); i++) {
                    JSONObject o = info.optJSONObject(i);
                    if (o == null) continue;
                    double near = o.optDouble("LaneNearPy", Double.NaN);
                    double far = o.optDouble("LaneFarPy", Double.NaN);
                    double a = o.optDouble("LaneCoefA", Double.NaN);
                    double b = o.optDouble("LaneCoefB", Double.NaN);
                    double c = o.optDouble("LaneCoefC", Double.NaN);
                    if (!Double.isFinite(near) || !Double.isFinite(far) || !Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(c)) continue;
                    if (!(far > near + 0.5d)) continue;
                    out.add(new Lane(o.optInt("LaneID", i), o.optInt("LaneType", 0), o.optInt("LineType", 0),
                            (float) c, (float) b, (float) a, (float) near, (float) far, now));
                }
            }
            extLanes = Collections.unmodifiableList(out);
        } catch (Throwable t) {
            parseErrors++;
        }
    }
}
