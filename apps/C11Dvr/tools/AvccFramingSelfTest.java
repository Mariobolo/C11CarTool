import com.c11.dvr.remote.AvccFraming;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;

/** [0.1.0-rc.18] 纯 Java 自测：H.264 Annex-B → AVCC 组帧/配置记录（不依赖 Android/网络）。 */
public final class AvccFramingSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static byte[] nal(int header, int payloadLen, int fill) {
        byte[] n = new byte[1 + payloadLen];
        n[0] = (byte) header;
        for (int i = 1; i < n.length; i++) n[i] = (byte) (fill + i);
        return n;
    }

    private static byte[] annexB4(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) { o.write(0); o.write(0); o.write(0); o.write(1); o.write(n, 0, n.length); }
        return o.toByteArray();
    }

    private static byte[] annexB3(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) { o.write(0); o.write(0); o.write(1); o.write(n, 0, n.length); }
        return o.toByteArray();
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    public static void main(String[] args) {
        byte[] sps = nal(0x67, 7, 0x10);
        byte[] pps = nal(0x68, 3, 0x20);
        byte[] idr = nal(0x65, 9, 0x30);
        byte[] p = nal(0x41, 4, 0x40);

        // split
        List<byte[]> n4 = AvccFraming.splitNalUnits(annexB4(sps, pps, idr));
        ok("split 4-byte start codes -> 3 NALs", n4.size() == 3);
        ok("split preserves NAL bytes & trims 4-byte leading zero",
                Arrays.equals(n4.get(0), sps) && Arrays.equals(n4.get(1), pps)
                        && Arrays.equals(n4.get(2), idr) && (idr[idr.length - 1] != 0));
        List<byte[]> n3 = AvccFraming.splitNalUnits(annexB3(sps, idr));
        ok("split 3-byte start codes", n3.size() == 2 && Arrays.equals(n3.get(0), sps) && Arrays.equals(n3.get(1), idr));
        ok("nalType SPS=7 PPS=8 IDR=5 non-IDR=1",
                AvccFraming.nalType(sps) == 7 && AvccFraming.nalType(pps) == 8
                        && AvccFraming.nalType(idr) == 5 && AvccFraming.nalType(p) == 1);
        ok("null/empty/short/no-startcode safe",
                AvccFraming.splitNalUnits(null).isEmpty() && AvccFraming.splitNalUnits(new byte[0]).isEmpty()
                        && AvccFraming.splitNalUnits(new byte[]{0, 0, 1}).isEmpty()
                        && AvccFraming.splitNalUnits(new byte[]{1, 2, 3, 4, 5}).isEmpty());
        ok("nalType empty -> -1", AvccFraming.nalType(null) == -1 && AvccFraming.nalType(new byte[0]) == -1);

        // access unit
        AvccFraming.AccessUnit u = AvccFraming.toAvccAccessUnit(annexB4(sps, pps, idr, p));
        ok("access unit excludes SPS/PPS -> 2 NALs", u.nalCount == 2);
        ok("access unit marked keyframe due to IDR", u.keyframe);
        ok("avcc length = 4+idr + 4+nonIDR", u.avcc.length == (4 + idr.length) + (4 + p.length));
        ok("first AVCC NAL: 4-byte BE length + IDR bytes",
                be32(u.avcc, 0) == idr.length && Arrays.equals(
                        Arrays.copyOfRange(u.avcc, 4, 4 + idr.length), idr));
        ok("second AVCC NAL: 4-byte BE length + P bytes",
                be32(u.avcc, 4 + idr.length) == p.length && Arrays.equals(
                        Arrays.copyOfRange(u.avcc, 8 + idr.length, u.avcc.length), p));
        ok("3-byte Annex-B also converted", AvccFraming.toAvccAccessUnit(annexB3(idr)).nalCount == 1
                && AvccFraming.toAvccAccessUnit(annexB3(idr)).keyframe);
        AvccFraming.AccessUnit up = AvccFraming.toAvccAccessUnit(annexB4(pps, p));
        ok("non-IDR frame not keyframe", !up.keyframe && up.nalCount == 1);
        AvccFraming.AccessUnit empty = AvccFraming.toAvccAccessUnit(annexB4(sps, pps));
        ok("config-only input -> empty AU, nalCount 0", empty.avcc.length == 0 && empty.nalCount == 0 && !empty.keyframe);
        ok("null/empty toAvccAccessUnit safe", AvccFraming.toAvccAccessUnit(null).avcc.length == 0
                && AvccFraming.toAvccAccessUnit(new byte[0]).nalCount == 0);

        // config record
        byte[] cfg = AvccFraming.buildAvcConfigRecord(sps, pps);
        ok("AVCC config total len 11+sps+pps", cfg.length == 11 + sps.length + pps.length);
        ok("configVersion=1 profile/compat/level from SPS",
                cfg[0] == 1 && cfg[1] == sps[1] && cfg[2] == sps[2] && cfg[3] == sps[3]);
        ok("lengthSizeMinusOne=3 / numSPS=1", (cfg[4] & 0xFF) == 0xFF && (cfg[5] & 0xFF) == 0xE1);
        ok("SPS length BE + bytes", cfg[6] == 0 && (cfg[7] & 0xFF) == sps.length
                && Arrays.equals(Arrays.copyOfRange(cfg, 8, 8 + sps.length), sps));
        int o = 8 + sps.length;
        ok("numPPS=1 + PPS length BE + bytes", cfg[o] == 1 && cfg[o + 1] == 0
                && (cfg[o + 2] & 0xFF) == pps.length
                && Arrays.equals(Arrays.copyOfRange(cfg, o + 3, cfg.length), pps));
        ok("invalid SPS/PPS throws IAE", throwsIAE(new Runnable() { public void run() {
            AvccFraming.buildAvcConfigRecord(new byte[]{0x67}, pps);
        } }) && throwsIAE(new Runnable() { public void run() {
            AvccFraming.buildAvcConfigRecord(sps, null);
        } }));
        ok("configRecordFromAnnexB finds SPS/PPS", Arrays.equals(
                AvccFraming.configRecordFromAnnexB(annexB4(sps, pps, idr)), cfg));
        ok("configRecordFromAnnexB missing PPS -> null", AvccFraming.configRecordFromAnnexB(annexB4(sps, idr)) == null);

        // 双帧边界：两帧拼在一起若直接转换会把两帧 NAL 合并，属调用方需按访问单元切分的边界说明（测试记录）
        byte[] twoFrames = annexB4(idr, p);
        ok("caller must split access units: concatenated IDR+P is one AU of 2 NALs (documented boundary)",
                AvccFraming.toAvccAccessUnit(twoFrames).nalCount == 2 && AvccFraming.toAvccAccessUnit(twoFrames).keyframe);

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }

    private static boolean throwsIAE(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }
}
