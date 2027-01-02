package com.c11.cartool.adas;

/**
 * A16 纯 JVM 自测：ADAS UDP 直订的 allowlist/解码、SOME/IP-SD 组包、NOTIFICATION 过滤。
 * 只调用纯函数，不创建 socket、不发送/接收网络数据。
 */
public final class AdasUdpClientSelfTest {
    private static int pass, fail;

    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static byte[] pkt(int svc, int evt, int type, byte[] payload) {
        byte[] p = new byte[16 + payload.length];
        put16(p, 0, svc);
        put16(p, 2, evt);
        p[4] = 0; p[5] = 0; p[6] = 0; p[7] = (byte) (8 + payload.length);
        p[8] = 0; p[9] = 0; p[10] = 0; p[11] = 1;
        p[12] = 1; p[13] = 1; p[14] = (byte) type; p[15] = 0;
        System.arraycopy(payload, 0, p, 16, payload.length);
        return p;
    }

    public static void main(String[] args) {
        // ---- policy allowlist / decode ----
        ok("protocol constants", AdasUdpClient.SERVICE_CAN == 36931 && AdasUdpClient.INSTANCE_CAN == 36932
                && AdasUdpClient.GROUP_CAN == 17424 && AdasUdpClient.LISTEN_PORT == 30656
                && "224.224.244.245".equals(AdasUdpClient.SD_MCAST) && AdasUdpClient.SD_PORT == 30490);
        ok("12 allowlisted ADAS status signals", AdasSignalPolicy.signals().size() == 12);
        ok("14102/14113/14130/10114 allowlisted",
                AdasSignalPolicy.isAdasEvent(14102) && AdasSignalPolicy.isAdasEvent(14113)
                        && AdasSignalPolicy.isAdasEvent(14130) && AdasSignalPolicy.isAdasEvent(10114));
        ok("control/request events NOT allowlisted",
                !AdasSignalPolicy.isAdasEvent(14200) && !AdasSignalPolicy.isAdasEvent(14206)
                        && !AdasSignalPolicy.isAdasEvent(14183) && !AdasSignalPolicy.isAdasEvent(14208));
        ok("unknown event rejected", !AdasSignalPolicy.isAdasEvent(99999));
        ok("metadata name/label", AdasSignalPolicy.find(14102).name.equals("ADAS_ACCMODE")
                && AdasSignalPolicy.find(14113).name.equals("ADAS_ACC_WorkingSts"));
        ok("decode 4B LE", "1".equals(AdasSignalPolicy.decode(new byte[]{1, 0, 0, 0}))
                && "32".equals(AdasSignalPolicy.decode(new byte[]{0x20, 0, 0, 0})));
        ok("decode 1B/2B unsigned", "255".equals(AdasSignalPolicy.decode(new byte[]{(byte) 0xFF}))
                && "4660".equals(AdasSignalPolicy.decode(new byte[]{0x34, 0x12})));
        ok("decode 8B double", "1.00".equals(AdasSignalPolicy.decode(
                new byte[]{0, 0, 0, 0, 0, 0, (byte) 0xF0, 0x3F})));
        ok("decode ASCII/hex/empty", "ADAS!".equals(AdasSignalPolicy.decode(
                new byte[]{'A', 'D', 'A', 'S', '!'}))
                && "000000".equals(AdasSignalPolicy.decode(new byte[]{0, 0, 0}))
                && "".equals(AdasSignalPolicy.decode(null)));

        // ---- SOME/IP-SD frame bytes ----
        byte[] find = AdasUdpClient.buildFindService();
        ok("FindService 44B", find.length == 44);
        ok("FindService header FFFF8100 len=36", (find[0] & 0xFF) == 0xFF && (find[1] & 0xFF) == 0xFF
                && (find[2] & 0xFF) == 0x81 && find[3] == 0 && find[7] == 36);
        ok("FindService entry type 0x00", find[24] == 0x00);
        ok("FindService svc/inst 36931/36932", u16(find, 28) == 36931 && u16(find, 30) == 36932);
        ok("FindService TTL 3s + options 0", find[32] == 0x01 && find[33] == 0 && find[34] == 0
                && find[35] == 0x03 && find[40] == 0 && find[43] == 0);

        byte[] sub = AdasUdpClient.buildSubscribe("192.168.1.3", AdasUdpClient.LISTEN_PORT);
        ok("Subscribe 56B", sub.length == 56);
        ok("Subscribe header len=48 + entry 0x06", (sub[2] & 0xFF) == 0x81 && sub[7] == 48
                && sub[24] == 0x06 && sub[27] == 0x10);
        ok("Subscribe svc/inst/grp", u16(sub, 28) == 36931 && u16(sub, 30) == 36932
                && u16(sub, 38) == 17424);
        ok("Subscribe TTL 5s", sub[32] == 0x01 && sub[33] == 0 && sub[34] == 0 && sub[35] == 0x05);
        ok("Subscribe options 12 + IPv4 endpoint", sub[43] == 12 && sub[44] == 0x00 && sub[45] == 0x09
                && sub[46] == 0x04 && sub[47] == 0x00
                && (sub[48] & 0xFF) == 192 && (sub[49] & 0xFF) == 168
                && (sub[50] & 0xFF) == 1 && (sub[51] & 0xFF) == 3);
        ok("Subscribe UDP + listen port 30656", sub[53] == 0x11 && u16(sub, 54) == 30656);
        ok("Subscribe payload contains no SOME/IP event body",
                sub[24] == 0x06 && sub.length == 56); // only SD entry + endpoint option

        // ---- notification parsing ----
        byte[] v = new byte[]{1, 0, 0, 0};
        AdasUdpClient.Event e = AdasUdpClient.parseNotification(pkt(36931, 14102, 0x02, v), 12345L);
        ok("valid ADAS NOTIFICATION accepted", e != null && e.eventId == 14102
                && "1".equals(e.value) && e.payload.length == 4 && e.tsMs == 12345L);
        ok("REQUEST type 0x00 ignored", AdasUdpClient.parseNotification(
                pkt(36931, 14102, 0x00, v), 1L) == null);
        ok("SD packet 0xFFFF ignored", AdasUdpClient.parseNotification(
                pkt(0xFFFF, 0x8100, 0x02, v), 1L) == null);
        ok("other service ignored", AdasUdpClient.parseNotification(
                pkt(32785, 14102, 0x02, v), 1L) == null);
        ok("control request event filtered", AdasUdpClient.parseNotification(
                pkt(36931, 14200, 0x02, v), 1L) == null);
        ok("unknown event filtered", AdasUdpClient.parseNotification(
                pkt(36931, 99999, 0x02, v), 1L) == null);
        ok("LCC 10114 accepted", AdasUdpClient.parseNotification(
                pkt(36931, 10114, 0x02, new byte[]{2, 0, 0, 0}), 7L) != null);
        ok("truncated/null packet safe", AdasUdpClient.parseNotification(new byte[15], 1L) == null
                && AdasUdpClient.parseNotification(null, 1L) == null);
        ok("empty payload yields empty text but accepted", AdasUdpClient.parseNotification(
                pkt(36931, 14113, 0x02, new byte[0]), 1L) != null);
        ok("describe contains name", AdasUdpClient.describe(14102, "1").contains("ADAS_ACCMODE"));

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
