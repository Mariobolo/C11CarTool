package com.c11.dvr.remote;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;

/**
 * [0.1.0-rc.26 远程查看准备] RFC6455 WebSocket 帧编解码与分片消息重组（纯 Java，无网络/TLS）。
 *
 * <p>仅实现远程查看所需的最小子集：客户端发送 masked 数据帧/控制帧，客户端读取服务端
 * 未 masked 帧。不协商任何扩展，因此 RSV1-3 必须为 0。所有长度/控制帧/掩码约束按 RFC6455
 * 第 5 章 fail-closed；解析前先校验载荷上限再分配内存，防止恶意服务端或中间人造成 OOM。</p>
 *
 * <p>边界：本类不含 socket/TLS/HTTP Upgrade 接线、不负责发送/应用层 ping/pong 策略与关闭握手超时，
 * 也不内置任何中转地址/令牌。默认未接入现有录制/远程流程。</p>
 */
public final class RemoteWebSocketFrame {
    public static final int OP_CONTINUATION = 0x0;
    public static final int OP_TEXT = 0x1;
    public static final int OP_BINARY = 0x2;
    public static final int OP_CLOSE = 0x8;
    public static final int OP_PING = 0x9;
    public static final int OP_PONG = 0xA;

    /** 单帧及单条消息默认上限 4 MiB；视频帧通常远小于此值。 */
    public static final int DEFAULT_MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;
    public static final int DEFAULT_MAX_MESSAGE_BYTES = 4 * 1024 * 1024;

    private static final SecureRandom RANDOM = new SecureRandom();

    private RemoteWebSocketFrame() { }

    /** 解析后的单帧（payload 为已去掩码的副本）。 */
    public static final class Frame {
        public final boolean fin;
        public final int opcode;
        public final byte[] payload;

        public Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload == null ? new byte[0] : payload;
        }

        public boolean isControl() { return opcode >= 0x8; }
    }

    /** 协议错误：收到非法帧或编码参数非法（fail-closed）。 */
    public static final class ProtocolException extends Exception {
        public ProtocolException(String message) { super(message); }
    }

    private static boolean isKnownOpcode(int op) {
        return op == OP_CONTINUATION || op == OP_TEXT || op == OP_BINARY
                || op == OP_CLOSE || op == OP_PING || op == OP_PONG;
    }

    private static boolean isControlOpcode(int op) {
        return (op & 0x8) != 0;
    }

    /** 客户端发送单帧：不传 mask 时用 SecureRandom 生成 4 字节掩码；客户端帧始终带掩码。 */
    public static byte[] encodeClient(int opcode, byte[] payload, boolean fin) throws ProtocolException {
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        return encodeClient(opcode, payload, fin, mask);
    }

    /** 客户端发送单帧（测试可注入 4 字节掩码）；恒带 MASK 位。 */
    public static byte[] encodeClient(int opcode, byte[] payload, boolean fin, byte[] mask4)
            throws ProtocolException {
        if (!isKnownOpcode(opcode)) throw new ProtocolException("unknown opcode: " + opcode);
        if (mask4 == null || mask4.length != 4) throw new ProtocolException("mask must be 4 bytes");
        byte[] data = payload == null ? new byte[0] : payload;
        if (isControlOpcode(opcode)) {
            if (!fin) throw new ProtocolException("control frame must not be fragmented");
            if (data.length > 125) throw new ProtocolException("control frame payload > 125");
        }
        int len = data.length;
        int headerLen = 2 + (len <= 125 ? 0 : (len <= 0xFFFF ? 2 : 8)) + 4;
        byte[] out = new byte[headerLen + len];
        int p = 0;
        out[p++] = (byte) ((fin ? 0x80 : 0) | opcode);
        if (len <= 125) {
            out[p++] = (byte) (0x80 | len);
        } else if (len <= 0xFFFF) {
            out[p++] = (byte) (0x80 | 126);
            out[p++] = (byte) ((len >>> 8) & 0xFF);
            out[p++] = (byte) (len & 0xFF);
        } else {
            out[p++] = (byte) (0x80 | 127);
            long l = len;
            for (int shift = 56; shift >= 0; shift -= 8) out[p++] = (byte) ((l >>> shift) & 0xFF);
        }
        System.arraycopy(mask4, 0, out, p, 4);
        p += 4;
        for (int i = 0; i < len; i++) out[p + i] = (byte) (data[i] ^ mask4[i & 3]);
        return out;
    }

    /**
     * 读取一个服务端帧（服务端帧必须不带掩码）。到达流末尾且一个字节都未读时返回 null；
     * 读到一半 EOF、保留位非零、未知 opcode、掩码非法、控制帧非法/过长、非最短长度编码、
     * 载荷超过 maxPayloadBytes 均抛异常。maxPayloadBytes 必须 >0，否则抛 IllegalArgumentException。
     */
    public static Frame decodeServer(InputStream in, int maxPayloadBytes)
            throws IOException, ProtocolException {
        if (in == null) throw new IllegalArgumentException("in == null");
        if (maxPayloadBytes <= 0) throw new IllegalArgumentException("maxPayloadBytes must be > 0");
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = readByte(in, "second header byte");
        if ((b0 & 0x70) != 0) throw new ProtocolException("RSV bits set (no extension negotiated)");
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        if (!isKnownOpcode(opcode)) throw new ProtocolException("unknown opcode: " + opcode);
        boolean masked = (b1 & 0x80) != 0;
        if (masked) throw new ProtocolException("server frame must not be masked");
        long len = b1 & 0x7F;
        if (len == 126) {
            int hi = readByte(in, "extended length");
            int lo = readByte(in, "extended length");
            len = ((hi & 0xFFL) << 8) | (lo & 0xFFL);
            if (len < 126) throw new ProtocolException("non-minimal 16-bit length");
        } else if (len == 127) {
            long v = 0;
            for (int i = 0; i < 8; i++) v = (v << 8) | (readByte(in, "extended length") & 0xFFL);
            if ((v & 0x8000000000000000L) != 0L) throw new ProtocolException("64-bit length MSB set");
            if (v <= 0xFFFFL) throw new ProtocolException("non-minimal 64-bit length");
            len = v;
        }
        if (isControlOpcode(opcode)) {
            if (!fin) throw new ProtocolException("control frame must not be fragmented");
            if (len > 125) throw new ProtocolException("control frame payload > 125");
        }
        if (len > maxPayloadBytes) {
            throw new ProtocolException("payload too large: " + len + " > " + maxPayloadBytes);
        }
        int n = (int) len;
        byte[] payload = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(payload, off, n - off);
            if (r < 0) throw new EOFException("payload truncated: expected " + n + " got " + off);
            off += r;
        }
        return new Frame(fin, opcode, payload);
    }

    private static int readByte(InputStream in, String what) throws IOException {
        int v = in.read();
        if (v < 0) throw new EOFException("truncated frame: missing " + what);
        return v;
    }

    /**
     * 分片消息重组：数据帧 FIN=0 开启消息，后续 CONTINUATION 追加，FIN=1 返回完整消息。
     * 控制帧（ping/pong/close）可穿插在分片之间，本类返回 null，由调用方处理；不得打断重组状态。
     * 未完成分片时收到新的 TEXT/BINARY、未开始分片却收到 CONTINUATION、消息超过 maxMessageBytes 均 fail-closed。
     */
    public static final class MessageAssembler {
        private final int maxMessageBytes;
        private int fragOpcode = -1;
        private ByteArrayOutputStream buf;

        public MessageAssembler(int maxMessageBytes) {
            if (maxMessageBytes <= 0) throw new IllegalArgumentException("maxMessageBytes must be > 0");
            this.maxMessageBytes = maxMessageBytes;
        }

        public MessageAssembler() { this(DEFAULT_MAX_MESSAGE_BYTES); }

        public boolean inProgress() { return fragOpcode != -1; }

        /** 已完成消息返回 FIN=true 的 Frame（opcode 为原始 TEXT/BINARY）；尚未收齐或控制帧返回 null。 */
        public Frame accept(Frame f) throws ProtocolException {
            if (f == null) throw new IllegalArgumentException("frame == null");
            if (f.isControl()) return null;
            if (f.opcode == OP_CONTINUATION) {
                if (fragOpcode == -1) throw new ProtocolException("continuation without started message");
                if ((long) buf.size() + f.payload.length > maxMessageBytes) {
                    reset();
                    throw new ProtocolException("fragmented message exceeds max size");
                }
                buf.write(f.payload, 0, f.payload.length);
                if (!f.fin) return null;
                byte[] full = buf.toByteArray();
                int op = fragOpcode;
                fragOpcode = -1;
                buf = null;
                return new Frame(true, op, full);
            }
            if (f.opcode == OP_TEXT || f.opcode == OP_BINARY) {
                if (fragOpcode != -1) throw new ProtocolException("new data frame while fragmented message active");
                if (f.payload.length > maxMessageBytes) {
                    throw new ProtocolException("message exceeds max size");
                }
                if (f.fin) return new Frame(true, f.opcode, f.payload.clone());
                fragOpcode = f.opcode;
                buf = new ByteArrayOutputStream(Math.max(32, f.payload.length));
                buf.write(f.payload, 0, f.payload.length);
                return null;
            }
            throw new ProtocolException("unexpected opcode in assembler: " + f.opcode);
        }

        public void reset() {
            fragOpcode = -1;
            buf = null;
        }
    }
}
