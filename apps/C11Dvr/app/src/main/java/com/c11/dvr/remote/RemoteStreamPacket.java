package com.c11.dvr.remote;

/**
 * [0.1.0-rc.19 远程查看准备] 远程流二进制消息编解码（纯 Java，无 Android/网络依赖）。
 *
 * <p>按车友 LpCam 记录的线格式自行实现（不复制源码）：</p>
 * <pre>
 *   type=1 配置包：1 + AVCDecoderConfigurationRecord
 *   type=2 帧包  ：2 + flags(1B, bit0=关键帧) + ptsUs(8B 大端) + AVCC access unit
 * </pre>
 *
 * <p>边界：本类只做字节打包/解析，不含 WebSocket/TLS/中转/鉴权/令牌；不采集/编码画面；
 * 未接入现有录制流程。</p>
 */
public final class RemoteStreamPacket {
    public static final int TYPE_CONFIG = 1;
    public static final int TYPE_FRAME = 2;
    public static final int FLAG_KEYFRAME = 1;
    /** type1 + AVCC config header(6) + AVCCConfig 内容；最小合法配置包为 1 + 6 + 至少 SPS/PPS 字段。 */
    public static final int MAX_PACKET_BYTES = 16 * 1024 * 1024;

    private RemoteStreamPacket() { }

    /** 解析后的消息（type=1 时 configRecord 非空；type=2 时 avcc 非空、keyframe/ptsUs 有效）。 */
    public static final class Parsed {
        public final int type;
        public final byte[] configRecord;
        public final boolean keyframe;
        public final long ptsUs;
        public final byte[] avcc;

        Parsed(int type, byte[] configRecord, boolean keyframe, long ptsUs, byte[] avcc) {
            this.type = type;
            this.configRecord = configRecord;
            this.keyframe = keyframe;
            this.ptsUs = ptsUs;
            this.avcc = avcc;
        }
    }

    /** 配置包：1 + AVCDecoderConfigurationRecord（record 不能为空）。 */
    public static byte[] config(byte[] configRecord) {
        if (configRecord == null || configRecord.length == 0) throw new IllegalArgumentException("empty config record");
        byte[] out = new byte[1 + configRecord.length];
        out[0] = (byte) TYPE_CONFIG;
        System.arraycopy(configRecord, 0, out, 1, configRecord.length);
        return out;
    }

    /** 帧包：2 + flags + ptsUs(8B 大端) + AVCC access unit（avcc 不能为空）。 */
    public static byte[] frame(boolean keyframe, long ptsUs, byte[] avcc) {
        if (avcc == null || avcc.length == 0) throw new IllegalArgumentException("empty avcc");
        if (10L + avcc.length > MAX_PACKET_BYTES) throw new IllegalArgumentException("packet too large");
        byte[] out = new byte[10 + avcc.length];
        out[0] = (byte) TYPE_FRAME;
        out[1] = (byte) (keyframe ? FLAG_KEYFRAME : 0);
        for (int i = 0; i < 8; i++) out[2 + i] = (byte) ((ptsUs >>> (56 - 8 * i)) & 0xFF);
        System.arraycopy(avcc, 0, out, 10, avcc.length);
        return out;
    }

    /** 解析消息；空/过短/未知类型/内容为空返回 null，不抛异常。 */
    public static Parsed parse(byte[] packet) {
        if (packet == null || packet.length < 1 || packet.length > MAX_PACKET_BYTES) return null;
        int type = packet[0] & 0xFF;
        if (type == TYPE_CONFIG) {
            if (packet.length < 2) return null;
            byte[] rec = new byte[packet.length - 1];
            System.arraycopy(packet, 1, rec, 0, rec.length);
            return new Parsed(TYPE_CONFIG, rec, false, 0L, new byte[0]);
        }
        if (type == TYPE_FRAME) {
            if (packet.length <= 10) return null;
            boolean key = (packet[1] & FLAG_KEYFRAME) != 0;
            long pts = 0L;
            for (int i = 0; i < 8; i++) pts = (pts << 8) | (packet[2 + i] & 0xFFL);
            byte[] avcc = new byte[packet.length - 10];
            System.arraycopy(packet, 10, avcc, 0, avcc.length);
            return new Parsed(TYPE_FRAME, new byte[0], key, pts, avcc);
        }
        return null;
    }
}
