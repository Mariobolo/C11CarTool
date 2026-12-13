package com.c11.cartool.someip;

import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * SOME/IP 事件发布器（[v0.1.3]）。
 *
 * <h2>用途</h2>
 * <p>向车机（QNX / someip_route）发送 SOME/IP NOTIFICATION，用于：
 * <ul>
 *   <li>{@code 1004} = "1"  — 三屏/跨屏控制（撤遮罩）</li>
 *   <li>{@code 1005} = "1"  — 仪表盘清空/全屏（车友实测的替代事件）</li>
 *   <li>任意自定义 service + event + payload</li>
 * </ul>
 *
 * <h2>为什么手搓报文而不是用 JNI</h2>
 * <p>零跑的 {@code libsomeip.leapmotor.so} 需要 JVM + 复杂 JNI，且要在
 * leapmotor 域跑。但实际上 SOME/IP 是标准协议——直接构造 16 字节头
 * 走 UDP 就能发，不需要任何 so，也不需要特权域。</p>
 *
 * <h2>报文格式（标准 SOME/IP）</h2>
 * <pre>
 *   [0..3]   MessageID   = (serviceId << 16) | eventId
 *   [4..7]   Length      = 8 + payload.length
 *   [8..11]  RequestID   = clientId(0) << 16 | session
 *   [12]     Protocol Version = 0x01
 *   [13]     Interface Version = 0x01
 *   [14]     Message Type = 0x02 (NOTIFICATION)
 *   [15]     Return Code = 0x00
 *   [16..]   payload
 * </pre>
 *
 * <h2>目标地址（历史实测）</h2>
 * <ul>
 *   <li>QNX: 192.168.1.25:30515 / 30509 / 30516</li>
 *   <li>someip_route: 192.168.1.3:30490 / 30509</li>
 *   <li>网关: 192.168.1.1:30515</li>
 * </ul>
 */
public final class SomeIpPublisher {

    private static final String TAG = "SomeIpPub";

    /** 爱奇艺/三屏服务（1004/1005 都在这个 service 下） */
    public static final int SVC_THREE_SCREEN = 36913;   // 0x9031
    /** 高德仪表盘服务（1090=渲染完成） */
    public static final int SVC_GAODE = 0x8011;

    public static final int EVT_1004 = 1004;   // 0x03EC  三屏
    public static final int EVT_1005 = 1005;   // 0x03ED  ★ 车友实测：仪表盘清空/全屏
    public static final int EVT_1090 = 1090;   // 0x0442  高德渲染完成

    /** 目标列表（IP, port） */
    private static final String[][] TARGETS = {
            {"192.168.1.25", "30515"},
            {"192.168.1.25", "30509"},
            {"192.168.1.25", "30516"},
            {"192.168.1.3",  "30490"},
            {"192.168.1.3",  "30509"},
            {"192.168.1.1",  "30515"},
    };

    private SomeIpPublisher() { }

    /**
     * 发送一个 SOME/IP NOTIFICATION（通用）。
     *
     * <p><b>完全由调用方决定</b>：serviceId / eventId / payload 全部自由指定，
     * 底座不预设任何"快捷事件"——因为 SOME/IP 信号我们掌握不全，
     * 具体发什么由车友程序按自己的需求决定。</p>
     *
     * @param serviceId 服务 ID
     * @param eventId   事件 ID
     * @param payload   负载（字符串，底层按 UTF-8 转字节；也可传 "hex:0A0B" 发二进制）
     * @param count     重复发送次数（建议 3-5，防止丢包）
     * @return 成功发送的目标数
     */
    public static int publish(int serviceId, int eventId, String payload, int count) {
        return publish(serviceId, eventId, payload, count, null);
    }

    /**
     * 高级版：可指定目标地址列表。
     *
     * @param targets 形如 {@code "192.168.1.25:30515,192.168.1.3:30490"}；
     *                为 null/空 时用内置的 6 个已知目标
     */
    public static int publish(int serviceId, int eventId, String payload,
                              int count, String targets) {
        if (count < 1) count = 1;
        if (count > 50) count = 50;
        byte[] data = decodePayload(payload);

        String[][] tgt = TARGETS;
        if (targets != null && !targets.trim().isEmpty()) {
            java.util.List<String[]> list = new java.util.ArrayList<>();
            for (String one : targets.split(",")) {
                String s = one.trim();
                int c = s.lastIndexOf(':');
                if (c > 0) {
                    try {
                        list.add(new String[]{s.substring(0, c).trim(),
                                s.substring(c + 1).trim()});
                    } catch (Throwable ignored) { }
                }
            }
            if (!list.isEmpty()) tgt = list.toArray(new String[0][]);
        }

        int sent = 0;
        int okFrames = 0;
        for (int i = 0; i < count; i++) {
            long session = (System.currentTimeMillis() + i) & 0xFFFF;
            byte[] frame = buildNotification(serviceId, eventId, data, session);
            boolean any = false;
            for (String[] t : tgt) {
                try {
                    sendUdp(frame, t[0], Integer.parseInt(t[1]));
                    sent++;
                    any = true;
                } catch (Throwable e) {
                    // 目标不可达是常态（网络分段），静默跳过
                }
            }
            if (any) okFrames++;
            if (i < count - 1) {
                try { Thread.sleep(200); } catch (InterruptedException ignored) { }
            }
        }
        Log.i(TAG, "publish svc=" + serviceId + " evt=" + eventId
                + " payloadLen=" + data.length + " x" + count
                + " targets=" + tgt.length + " -> " + sent + " 次");
        return sent;
    }

    /**
     * 解析 payload：
     * <ul>
     *   <li>{@code "1"} / {@code "abc"} → UTF-8 字节</li>
     *   <li>{@code "hex:0A0BFF"} → 二进制字节</li>
     *   <li>null/空 → 单字节 '1'</li>
     * </ul>
     */
    static byte[] decodePayload(String payload) {
        if (payload == null || payload.isEmpty()) return new byte[]{'1'};
        if (payload.startsWith("hex:")) {
            String hex = payload.substring(4).replaceAll("[^0-9a-fA-F]", "");
            if (hex.length() % 2 != 0) hex = hex + "0";
            byte[] out = new byte[hex.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
        return payload.getBytes();
    }

    /** 构造标准 SOME/IP NOTIFICATION 报文。 */
    static byte[] buildNotification(int serviceId, int eventId, byte[] payload, long session) {
        int msgId = (serviceId << 16) | eventId;
        int length = 8 + payload.length;
        byte[] m = new byte[16 + payload.length];
        putU32(m, 0, msgId);
        putU32(m, 4, length);
        putU32(m, 8, (int) (session & 0xFFFF));   // clientId=0
        m[12] = 0x01;   // Protocol Version
        m[13] = 0x01;   // Interface Version
        m[14] = 0x02;   // Message Type = NOTIFICATION
        m[15] = 0x00;   // Return Code
        System.arraycopy(payload, 0, m, 16, payload.length);
        return m;
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off]     = (byte) ((v >> 24) & 0xFF);
        b[off + 1] = (byte) ((v >> 16) & 0xFF);
        b[off + 2] = (byte) ((v >> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    private static void sendUdp(byte[] frame, String ip, int port) throws Exception {
        DatagramSocket sock = new DatagramSocket();
        try {
            DatagramPacket pkt = new DatagramPacket(
                    frame, frame.length, InetAddress.getByName(ip), port);
            sock.send(pkt);
        } finally {
            sock.close();
        }
    }
}
