package com.c11.cartool.someip;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.LogRedactor;
import com.c11.cartool.Sh;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * VSomeipSampler —— 通过 vsomeip 本地 router(/mnt/vsomeip/vsomeip-0) 订阅 CAN 服务。
 *
 * <p>背景（2026-12-17 上机验证）：leapmotor 域 uid=0 可 connect vsomeip 本地 unix socket；
 * 用 dlopen libsomeip.leapmotor.so + vtable 直调 application API，订阅 CAN 36931/36932/group 17424
 * 已收到真实事件与 payload。本类负责把原生订阅器部署到 /dev/vsomeip_sub 并以 pump 执行，
 * 解析 [MSG] evt=.. len=.. data=<hex> 行。</p>
 *
 * <p>解码规则（实测）：
 * uint32(4B) → 小端 int32；
 * double(8B) → 小端 IEEE754；注意 double 类事件（如 6106 EPS 方向盘角、11166 车速、3130 电压）
 * 已是物理量，不要再套用表里的 raw×系数/偏移。</p>
 */
public final class VSomeipSampler {
    private static final String TAG = "SomeIpVSub";
    private static final String DIR = "/sdcard/.c/someip";
    private static final String EXEC_DIR = "/dev";
    private static final String BIN = EXEC_DIR + "/vsomeip_sub";
    private static final String TMP = DIR + "/vsomeip_sub.bin";
    private static final String EVENTS_FILE = DIR + "/vsomeip_events.txt";
    private static final String OUT_FILE = DIR + "/vsomeip_out.txt";

    private static final int CAN_SVC = 36931;
    private static final int CAN_INST = 36932;
    private static final int CAN_GROUP = 17424;
    /** 当前实测空闲的 vsomeip 应用槽位（原厂 car_main_sub 0x9003）；不可用 demo_sub(0x9002，已被占用) */
    private static final String APP_NAME = "car_main_sub";
    /** 本进程内已成功部署到 /dev 后不再重复走 pump 部署（节省约 20s/次；进程重启/设备重启会重新部署） */
    private static volatile boolean sDeployed = false;

    private VSomeipSampler() { }

    /** 解压资产并用 pump 部署到 /dev/vsomeip_sub（同时准备 /dev/leaplibs/libc++_shared.so）。 */
    public static boolean ensureDeployed(Context ctx) {
        try {
            long assetSize = -1;
            try (InputStream is = ctx.getAssets().open("someip/vsomeip_sub")) {
                assetSize = is.available();
            } catch (Throwable ignored) { }
            File tmp = new File(TMP);
            if (!tmp.exists() || (assetSize > 0 && tmp.length() != assetSize)) {
                try (InputStream is = ctx.getAssets().open("someip/vsomeip_sub");
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                }
                Log.i(TAG, "已解压 vsomeip_sub 到 " + TMP + " (" + tmp.length() + " B)");
            }
            String cmd = "mkdir -p /dev/leaplibs ; "
                    + "ln -sf /system/lib64/libc++.so /dev/leaplibs/libc++_shared.so ; "
                    + "cp " + TMP + " " + BIN
                    + " && chmod 755 " + BIN
                    + " && ls -l " + BIN;
            Sh.Result r = Sh.run(cmd, 60000);
            boolean ok = r != null && r.out != null && r.out.contains(BIN);
            Log.i(TAG, "部署 " + BIN + ": ok=" + ok + " exit=" + (r == null ? -1 : r.exit)
                    + " out=" + (r == null ? "" : textLimit(r.out, 220)));
            if (ok) sDeployed = true;
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "部署 vsomeip_sub 失败: " + t);
            return false;
        }
    }

    /**
     * 订阅 CAN 事件并采样 seconds 秒。
     *
     * @return evt -> 解码后的值字符串（int 或 double 的十进制文本）；失败返回 null
     */
    public static Map<Integer, String> sampleCan(Context ctx, int[] events, int seconds) {
        if (ctx == null || events == null || events.length == 0) return null;
        if (seconds < 1) seconds = 2;
        if (seconds > 30) seconds = 30;
        if (!sDeployed && !ensureDeployed(ctx)) {
            Log.w(TAG, "vsomeip_sub 未就绪");
            return null;
        }
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < events.length; i++) {
            if (i > 0) list.append(',');
            list.append(events[i]);
        }
        if (!Sh.writeTextFile(EVENTS_FILE, list.toString())) {
            Log.w(TAG, "写事件列表失败");
            return null;
        }
        String cmd = "rm -f " + OUT_FILE + " ; "
                + "LD_LIBRARY_PATH=/dev/leaplibs:/system/lib64:/vendor/lib64 "
                + BIN + " " + APP_NAME + " " + OUT_FILE + " "
                + CAN_SVC + " " + CAN_INST + " " + CAN_GROUP + " " + seconds + " " + EVENTS_FILE
                + " ; echo __VSOMEIP_DONE__";
        Log.i(TAG, "执行: " + LogRedactor.command(cmd));
        long t0 = System.currentTimeMillis();
        Sh.Result r = Sh.run(cmd, (seconds + 60) * 1000L);
        Log.i(TAG, "完成: exit=" + r.exit + " channel=" + r.channel + " durationMs=" + r.durationMs
                + " err=" + LogRedactor.text(textLimit(r.err, 300)));

        String content = null;
        long pollUntil = System.currentTimeMillis() + 20000L;
        while (true) {
            content = Sh.readTextFile(OUT_FILE);
            if (content != null && content.contains("=== done count=")) break;
            if (content != null && content.contains("Segmentation fault")) break;
            if (System.currentTimeMillis() >= pollUntil) break;
            try { Thread.sleep(400); } catch (InterruptedException ignored) { break; }
        }
        if (content == null || content.isEmpty()) {
            Log.w(TAG, "vsomeip_sub 无输出 exit=" + r.exit + " err=" + LogRedactor.text(textLimit(r.err, 300)));
            return null;
        }
        if (!content.contains("[MSG]")) {
            Log.w(TAG, "vsomeip_sub 无事件: " + LogRedactor.text(textLimit(content.replace('\n', ' '), 400)));
        }
        Map<Integer, String> m = parse(content);
        Log.i(TAG, "采样完成: 事件数=" + m.size() + " wallMs=" + (System.currentTimeMillis() - t0));
        return m;
    }

    /** 解析 [MSG] evt=1110 len=4 data=02000000 行。 */
    private static Map<Integer, String> parse(String content) {
        Map<Integer, String> map = new LinkedHashMap<>();
        for (String line : content.split("\n")) {
            int idx = line.indexOf("[MSG] evt=");
            if (idx < 0) continue;
            try {
                int p = idx + "[MSG] evt=".length();
                int sp = line.indexOf(' ', p);
                if (sp < 0) continue;
                int evt = Integer.parseInt(line.substring(p, sp).trim());
                int lp = line.indexOf("len=", sp);
                int dp = line.indexOf("data=", sp);
                if (lp < 0 || dp < 0) continue;
                int len = Integer.parseInt(line.substring(lp + 4, dp).trim());
                String hex = line.substring(dp + 5).trim();
                if (hex.length() < len * 2) continue;
                byte[] b = new byte[len];
                for (int i = 0; i < len; i++) {
                    b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                }
                String val;
                if (len == 4) {
                    val = String.valueOf(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt());
                } else if (len == 8) {
                    double d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getDouble();
                    d = Math.round(d * 1000.0) / 1000.0;
                    val = (d == Math.rint(d) && Math.abs(d) < 1e12)
                            ? String.valueOf((long) d) : String.valueOf(d);
                } else {
                    val = "hex:" + hex;
                }
                // 同一事件多次到达时保留最新值
                map.put(evt, val);
            } catch (Throwable ignored) { }
        }
        return map;
    }

    private static String textLimit(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }
}
