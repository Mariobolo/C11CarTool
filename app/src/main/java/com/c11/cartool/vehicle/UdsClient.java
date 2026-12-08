package com.c11.cartool.vehicle;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * UDS 诊断客户端 —— 纯 TCP 只读通道，读取电池/整车诊断数据。
 *
 * <h3>通道说明</h3>
 * 车机内存在诊断网关（QNX 侧），通过 TCP 提供 UDS over CAN 服务。
 * 本通道 <b>不需要 root、不需要 ADB</b>，普通应用即可访问。
 *
 * <h3>协议格式（实测逆向）</h3>
 * 请求 24 字节：
 * <pre>
 *   [0]=0x01 [1]=0xFE [2]=0x01 [3]=0x80 [4]=0x10 [5..7]=0
 *   [8..11] = le32(请求 CAN ID)
 *   [12]    = 8
 *   [13]    = PCI（UDS 数据字节数）
 *   [14..]  = UDS 数据
 *   [余]    = 0xBB 填充
 * </pre>
 * 响应：头 8 字节，[4..7] = le32(payload 长度)；
 * payload：[0..3] = le32(响应 CAN ID)，[4] = 数据长度，[5..] = CAN 数据。
 *
 * <h3>重要约束</h3>
 * <ul>
 *   <li><b>每条请求必须独立建连</b> —— 同一连接连续请求会响应错位</li>
 *   <li><b>请求间隔 ≥ 500ms</b> —— 网关为共享资源，其他系统服务也在用</li>
 *   <li><b>仅发送只读服务</b> —— 见 {@link #isReadOnlyService}</li>
 * </ul>
 *
 * <h3>安全</h3>
 * 严格白名单：只允许 0x22（读数据）、0x10（会话）、0x3E（在线）三类服务。
 * 写类服务（ECUReset / ClearDTC / SecurityAccess / WriteData 等）一律拦截，
 * 避免误改车辆状态或清除故障码。
 */
public final class UdsClient {

    private static final String TAG = "UdsClient";

    /** 诊断网关地址（车机内部网络） */
    private static final String GATEWAY_HOST = "192.168.1.1";
    private static final int GATEWAY_PORT = 30086;

    /** BMS（电池管理）ECU 诊断地址 */
    public static final int ECU_BMS = 0x722;

    /** 连接超时 / 读写超时（毫秒） */
    private static final int CONNECT_TIMEOUT_MS = 1200;
    private static final int READ_TIMEOUT_MS = 700;

    /** 请求最小间隔（毫秒）—— 网关为共享资源，避免压垮 */
    private static final long MIN_REQUEST_INTERVAL_MS = 500L;

    private static volatile long sLastRequestAt = 0L;

    // ══════════════════════════════════════════════════════════
    // 只读服务白名单
    // ══════════════════════════════════════════════════════════

    /** 只读服务：ReadDataByIdentifier */
    private static final int SVC_READ_DATA = 0x22;
    /** 会话控制（仅切会话，不改数据） */
    private static final int SVC_SESSION = 0x10;
    /** TesterPresent 保活 */
    private static final int SVC_TESTER_PRESENT = 0x3E;

    /**
     * 判断服务号是否为允许的只读服务。
     * 任何不在白名单内的服务（尤其是写类）一律拒绝。
     */
    private static boolean isReadOnlyService(int sid) {
        return sid == SVC_READ_DATA || sid == SVC_SESSION || sid == SVC_TESTER_PRESENT;
    }

    // ══════════════════════════════════════════════════════════
    // 电池参数容器
    // ══════════════════════════════════════════════════════════

    /** 一次电池参数快照，全部字段 -1 表示无值 */
    public static final class Battery {
        /** 健康度 SOH（%） */
        public float soh = -1;
        /** 电量 SOC（%） */
        public float soc = -1;
        /** 总电压（V） */
        public float packVoltage = -1;
        /** 单体最低电压（V） */
        public float cellMinV = -1;
        /** 单体最高电压（V） */
        public float cellMaxV = -1;
        /** 单体平均电压（V） */
        public float cellAvgV = -1;
        /** 单体最低温度（℃） */
        public float cellMinT = -1;
        /** 单体最高温度（℃） */
        public float cellMaxT = -1;
        /** 单体平均温度（℃） */
        public float cellAvgT = -1;
        /** 电池电流（A），正=放电，负=充电 */
        public float current = -1;
        /** AC 12V 电压（V） */
        public float ac12v = -1;
        /** DC 12V 电压（V） */
        public float dc12v = -1;

        /** 单体压差（V）= 最高 - 最低 */
        public float getCellDeltaV() {
            if (cellMaxV < 0 || cellMinV < 0) return -1;
            return cellMaxV - cellMinV;
        }

        /** 单体温差（℃） */
        public float getCellDeltaT() {
            if (cellMaxT < 0 || cellMinT < 0) return -1;
            return cellMaxT - cellMinT;
        }

        /** 是否有任一有效值 */
        public boolean hasAny() {
            return soh >= 0 || soc >= 0 || packVoltage >= 0 || current >= 0;
        }

        @Override
        public String toString() {
            return "Battery{SOH=" + soh + "%, SOC=" + soc + "%, V=" + packVoltage
                    + ", cellMin=" + cellMinV + "V, cellMax=" + cellMaxV + "V"
                    + ", T=" + cellMinT + "~" + cellMaxT + "C, I=" + current + "A}";
        }
    }

    // ══════════════════════════════════════════════════════════
    // 单次请求
    // ══════════════════════════════════════════════════════════

    /**
     * 执行一次 UDS 请求（独立连接）。
     *
     * @param ecu       目标 ECU 的诊断 CAN ID（如 {@link #ECU_BMS}）
     * @param uds       UDS 数据（如 {0x22, 0x01, 0xF2} 表示读 DID 0x01F2）
     * @return 响应中的 UDS 数据（已剥离 PCI）；失败返回 null
     */
    public static byte[] request(int ecu, byte[] uds) {
        if (uds == null || uds.length == 0 || uds.length > 7) return null;
        int sid = uds[0] & 0xFF;
        if (!isReadOnlyService(sid)) {
            // 拒绝非只读服务，保护车辆状态
            return null;
        }

        // ── 速率限制：保证两次请求间隔 ≥ MIN_REQUEST_INTERVAL_MS ──
        long now = System.currentTimeMillis();
        long wait = MIN_REQUEST_INTERVAL_MS - (now - sLastRequestAt);
        if (wait > 0) {
            try { Thread.sleep(wait); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
        }
        sLastRequestAt = System.currentTimeMillis();

        Socket sock = null;
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(GATEWAY_HOST, GATEWAY_PORT), CONNECT_TIMEOUT_MS);
            sock.setSoTimeout(READ_TIMEOUT_MS);
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();

            // 构造 8 字节 CAN 帧：PCI + UDS 数据 + 0xBB 填充
            byte[] can8 = new byte[8];
            can8[0] = (byte) uds.length;
            System.arraycopy(uds, 0, can8, 1, uds.length);
            for (int i = uds.length + 1; i < 8; i++) can8[i] = (byte) 0xBB;

            out.write(wire24(ecu, can8));
            out.flush();

            // 读 8 字节响应头
            byte[] hdr = new byte[8];
            int got = 0;
            long deadline = System.currentTimeMillis() + READ_TIMEOUT_MS;
            while (got < 8 && System.currentTimeMillis() < deadline) {
                int n = in.read(hdr, got, 8 - got);
                if (n < 0) return null;
                got += n;
            }
            if (got < 8) return null;

            int plen = (hdr[4] & 0xFF) | ((hdr[5] & 0xFF) << 8)
                     | ((hdr[6] & 0xFF) << 16) | ((hdr[7] & 0xFF) << 24);
            if (plen <= 0 || plen > 4096) return null;

            byte[] p = new byte[plen];
            got = 0;
            deadline = System.currentTimeMillis() + READ_TIMEOUT_MS;
            while (got < plen && System.currentTimeMillis() < deadline) {
                int n = in.read(p, got, plen - got);
                if (n < 0) return null;
                got += n;
            }
            if (got < plen) return null;

            int dlen = Math.min(p[4] & 0xFF, 8);
            if (dlen < 2) return null;

            int pci = p[5] & 0xFF;
            int pciType = (pci >> 4) & 0xF;
            if (pciType != 0) return null;   // 仅支持单帧响应

            int len = pci & 0xF;
            if (len < 1 || dlen < len + 1) return null;

            byte[] resp = new byte[len];
            System.arraycopy(p, 6, resp, 0, len);

            // 否定响应（0x7F）视为失败
            if ((resp[0] & 0xFF) == 0x7F) return null;
            return resp;
        } catch (Throwable t) {
            return null;
        } finally {
            if (sock != null) {
                try { sock.close(); } catch (Throwable ignored) { }
            }
        }
    }

    /** 构造 24 字节 wire 帧（协议头部 + CAN ID + 8 字节数据） */
    private static byte[] wire24(int canId, byte[] can8) {
        byte[] b = new byte[24];
        b[0] = 0x01;
        b[1] = (byte) 0xFE;
        b[2] = 0x01;
        b[3] = (byte) 0x80;
        b[4] = 0x10;
        b[8]  = (byte) canId;
        b[9]  = (byte) (canId >> 8);
        b[10] = (byte) (canId >> 16);
        b[11] = (byte) (canId >> 24);
        b[12] = 8;
        System.arraycopy(can8, 0, b, 13, 8);
        return b;
    }

    // ══════════════════════════════════════════════════════════
    // 高层读取：电池参数
    // ══════════════════════════════════════════════════════════

    /** 读单个 DID，返回原始字节（不含 0x62 回显头），失败返回 null */
    private static byte[] readDidRaw(int ecu, int did) {
        byte[] r = request(ecu, new byte[] {
                0x22, (byte) ((did >> 8) & 0xFF), (byte) (did & 0xFF) });
        if (r == null || r.length < 3) return null;
        if ((r[0] & 0xFF) != 0x62) return null;
        // 校验回显 DID 是否一致
        int echo = ((r[1] & 0xFF) << 8) | (r[2] & 0xFF);
        if (echo != did) return null;
        int n = r.length - 3;
        if (n <= 0) return null;
        byte[] data = new byte[n];
        System.arraycopy(r, 3, data, 0, n);
        return data;
    }

    /** 无符号大端整数解析（取前 n 字节） */
    private static long be(byte[] d, int n) {
        long v = 0;
        for (int i = 0; i < n && i < d.length; i++) {
            v = (v << 8) | (d[i] & 0xFF);
        }
        return v;
    }

    /**
     * 读取电池参数全量（约 10 次请求，含速率限制约 5 秒）。
     * 任一项失败则该字段保持 -1，不影响其他字段。
     */
    public static Battery readBattery() {
        Battery b = new Battery();
        byte[] d;

        // SOH：DID 0x01F2，2 字节，0.1%
        d = readDidRaw(ECU_BMS, 0x01F2);
        if (d != null && d.length >= 2) b.soh = be(d, 2) / 10f;

        // SOC：DID 0x01F0，2 字节，0.1%
        d = readDidRaw(ECU_BMS, 0x01F0);
        if (d != null && d.length >= 2) b.soc = be(d, 2) / 10f;

        // 总压：DID 0x01A0，4 字节，0.001V
        d = readDidRaw(ECU_BMS, 0x01A0);
        if (d != null && d.length >= 4) b.packVoltage = be(d, 4) / 1000f;

        // 单体最低电压：0x01A1，2 字节，0.001V
        d = readDidRaw(ECU_BMS, 0x01A1);
        if (d != null && d.length >= 2) b.cellMinV = be(d, 2) / 1000f;

        // 单体最高电压：0x01A2，2 字节，0.001V
        d = readDidRaw(ECU_BMS, 0x01A2);
        if (d != null && d.length >= 2) b.cellMaxV = be(d, 2) / 1000f;

        // 单体平均电压：0x0200，2 字节，0.001V
        d = readDidRaw(ECU_BMS, 0x0200);
        if (d != null && d.length >= 2) b.cellAvgV = be(d, 2) / 1000f;

        // 单体最低温度：0x01A5，1 字节，有符号，1℃
        d = readDidRaw(ECU_BMS, 0x01A5);
        if (d != null && d.length >= 1) b.cellMinT = (byte) d[0];

        // 单体最高温度：0x01A6，1 字节，有符号，1℃
        d = readDidRaw(ECU_BMS, 0x01A6);
        if (d != null && d.length >= 1) b.cellMaxT = (byte) d[0];

        // 单体平均温度：0x0223，1 字节，有符号，1℃
        d = readDidRaw(ECU_BMS, 0x0223);
        if (d != null && d.length >= 1) b.cellAvgT = (byte) d[0];

        // 电流：0x01B2，4 字节，0.01A，有符号
        d = readDidRaw(ECU_BMS, 0x01B2);
        if (d != null && d.length >= 4) {
            int raw = (int) be(d, 4);
            b.current = raw / 100f;
        }

        // AC 12V：0x01F8，2 字节，0.1V
        d = readDidRaw(ECU_BMS, 0x01F8);
        if (d != null && d.length >= 2) b.ac12v = be(d, 2) / 10f;

        // DC 12V：0x01F9，2 字节，0.1V
        d = readDidRaw(ECU_BMS, 0x01F9);
        if (d != null && d.length >= 2) b.dc12v = be(d, 2) / 10f;

        return b;
    }

    /** 探测网关是否可达（发一次 TesterPresent） */
    public static boolean probe() {
        byte[] r = request(ECU_BMS, new byte[] { 0x3E, 0x00 });
        return r != null && r.length >= 2 && (r[0] & 0xFF) == 0x7E;
    }

    private UdsClient() { }
}
