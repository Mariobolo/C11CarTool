package com.c11.dvr.remote;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * [0.1.0-rc.18 远程查看准备] H.264 Annex-B → AVCC 组帧工具（纯 Java，无 Android/网络依赖）。
 *
 * <p>背景：车友 LpCam 远程查看链路的车机端为 AIS 取流 → MediaCodec H.264 Annex-B →
 * 转 AVCC 后经 WebSocket 推送（协议为：1+AVCDecoderConfigurationRecord 配置包；
 * 2+flags(bit0=关键帧)+ptsUs(8B 大端)+AVCC access unit）。本类只实现其中可离线验证的
 * <b>标准 H.264 字节层</b>：拆分 Annex-B NAL（兼容 3/4 字节起始码）、生成
 * {@code AVCDecoderConfigurationRecord}（AVCC 配置，含 SPS/PPS）、把带起始码的访问单元
 * 转为 4 字节大端长度前缀的 AVCC access unit，并识别关键帧（IDR NAL type 5）。</p>
 *
 * <p><b>边界</b>：本类不包含 WebSocket/TLS/中转服务器/鉴权/令牌，不采集或编码任何画面，
 * 不改变 DVR 现有录制/发送行为；仅为后续远程查看的自研协议层准备件，需与编码器/推流层
 * 接入并实车验证后才可用。未复制车友源码，按公开 H.264/AVCC 线格式自实现。</p>
 */
public final class AvccFraming {
    private AvccFraming() { }

    /** 一帧的 AVCC 访问单元。 */
    public static final class AccessUnit {
        /** 4 字节大端长度前缀 + NAL 数据（已剔除 SPS/PPS 配置 NAL）；无有效 NAL 时为空数组。 */
        public final byte[] avcc;
        public final boolean keyframe;
        public final int nalCount;

        AccessUnit(byte[] avcc, boolean keyframe, int nalCount) {
            this.avcc = avcc;
            this.keyframe = keyframe;
            this.nalCount = nalCount;
        }
    }

    /** 查找起始码 00 00 01 的起始下标（4 字节起始码会匹配到其第 2 个字节，前导 0 归入前一 NAL 尾部被裁掉）。 */
    private static int findStartCode(byte[] data, int from) {
        for (int i = Math.max(0, from); i + 2 < data.length; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) return i;
        }
        return -1;
    }

    /**
     * 拆分 Annex-B 编码数据为 NAL 单元（不含起始码）。
     * 兼容 3 字节(00 00 01) 与 4 字节(00 00 00 01) 起始码；裁掉 NAL 尾部为下一个 4 字节起始码
     * 预留的 0；无起始码或空数据返回空列表，不抛异常。
     */
    public static List<byte[]> splitNalUnits(byte[] annexB) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (annexB == null || annexB.length < 4) return out;
        int sc = findStartCode(annexB, 0);
        while (sc >= 0) {
            int start = sc + 3;
            int next = findStartCode(annexB, start);
            int end = next < 0 ? annexB.length : next;
            while (end > start && annexB[end - 1] == 0) end--;
            if (end > start) out.add(Arrays.copyOfRange(annexB, start, end));
            sc = next;
        }
        return out;
    }

    /** NAL 类型（header 低 5 bit）：5=IDR 关键帧；7=SPS；8=PPS；9=AUD。 */
    public static int nalType(byte[] nal) {
        if (nal == null || nal.length == 0) return -1;
        return nal[0] & 0x1F;
    }

    /**
     * 转 AVCC access unit：剔除 SPS(7)/PPS(8) 配置 NAL，其余 NAL 每个写成
     * 4 字节大端长度 + 数据；keyframe = 含 IDR(5)。
     */
    public static AccessUnit toAvccAccessUnit(byte[] annexB) {
        List<byte[]> nals = splitNalUnits(annexB);
        List<byte[]> dataNals = new ArrayList<byte[]>();
        int total = 0;
        boolean key = false;
        for (byte[] nal : nals) {
            int type = nalType(nal);
            if (type == 7 || type == 8) continue; // 配置 NAL 由 AVCDecoderConfigurationRecord 携带
            dataNals.add(nal);
            total += 4 + nal.length;
            if (type == 5) key = true;
        }
        byte[] avcc = new byte[total];
        int off = 0;
        for (byte[] nal : dataNals) {
            int len = nal.length;
            avcc[off++] = (byte) ((len >>> 24) & 0xFF);
            avcc[off++] = (byte) ((len >>> 16) & 0xFF);
            avcc[off++] = (byte) ((len >>> 8) & 0xFF);
            avcc[off++] = (byte) (len & 0xFF);
            System.arraycopy(nal, 0, avcc, off, len);
            off += len;
        }
        return new AccessUnit(avcc, key, dataNals.size());
    }

    /**
     * 构建 AVCDecoderConfigurationRecord（ISO/IEC 14496-15）：
     * configurationVersion=1；profile/compat/level 取 SPS[1..3]；lengthSizeMinusOne=3（4 字节长度）；
     * numOfSPS=1；SPS 长度(2B 大端)+SPS；numOfPPS=1；PPS 长度(2B 大端)+PPS。
     */
    public static byte[] buildAvcConfigRecord(byte[] sps, byte[] pps) {
        if (sps == null || pps == null || sps.length < 4 || pps.length < 1) {
            throw new IllegalArgumentException("invalid SPS/PPS");
        }
        int total = 11 + sps.length + pps.length;
        byte[] r = new byte[total];
        r[0] = 0x01;
        r[1] = sps[1];
        r[2] = sps[2];
        r[3] = sps[3];
        r[4] = (byte) 0xFF; // reserved 6 bits + lengthSizeMinusOne=3
        r[5] = (byte) 0xE1; // reserved 3 bits + numOfSPS=1
        r[6] = (byte) ((sps.length >> 8) & 0xFF);
        r[7] = (byte) (sps.length & 0xFF);
        System.arraycopy(sps, 0, r, 8, sps.length);
        int off = 8 + sps.length;
        r[off] = 0x01; // numOfPPS=1
        r[off + 1] = (byte) ((pps.length >> 8) & 0xFF);
        r[off + 2] = (byte) (pps.length & 0xFF);
        System.arraycopy(pps, 0, r, off + 3, pps.length);
        return r;
    }

    /**
     * 从 Annex-B 中提取第一组 SPS/PPS 并生成配置记录；未同时找到返回 null。
     * 便于编码器首帧/配置变更时生成配置包。
     */
    public static byte[] configRecordFromAnnexB(byte[] annexB) {
        byte[] sps = null, pps = null;
        for (byte[] nal : splitNalUnits(annexB)) {
            int t = nalType(nal);
            if (t == 7 && sps == null) sps = nal;
            else if (t == 8 && pps == null) pps = nal;
            if (sps != null && pps != null) break;
        }
        if (sps == null || pps == null) return null;
        try {
            return buildAvcConfigRecord(sps, pps);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
