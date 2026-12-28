package com.c11.cartool.someip;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.LogRedactor;
import com.c11.cartool.Sh;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SOME/IP UDP 订阅器（[v0.3.0 纯 UDP 重构]）。
 *
 * <h2>为什么彻底重写</h2>
 * <p>原方案：JNI + {@code libsomeip.leapmotor.so} + {@code /mnt/vsomeip} unix socket。</p>
 * <p><b>上机实测失败</b>，原因是 sepolicy：</p>
 * <pre>
 *   (allow leapmotor vendor_leapmotor_data_file (sock_file (write)))   ← 只有 write
 *   avc: denied { getattr } for /mnt/vsomeip/vsomeip-9007
 * </pre>
 * <p>缺 {@code getattr/read/open}，连不上 unix socket。
 * 而且 {@code app_process} 会域转换到 {@code untrusted_app}。</p>
 *
 * <h2>新方案：纯 UDP</h2>
 * <p>leapmotor 域的 UDP 权限是完整的：</p>
 * <pre>
 *   (allow leapmotor self (udp_socket (ioctl read write create getattr
 *     bind connect accept getopt setopt shutdown node_bind)))
 * </pre>
 * <p>所以用静态编译的 {@code c11sub}，自己实现 SOME/IP 协议栈：
 * SD 组播发现 + 订阅 + 事件接收，全程 UDP，零依赖。</p>
 *
 * <h2>执行位置</h2>
 * <p>{@code /sdcard} 不能执行（sdcardfs 无 exec），
 * {@code /data/local/tmp} leapmotor 域看不到。
 * <b>必须复制到 {@code /dev}（tmpfs 可写可执行）</b>。</p>
 */
public final class SomeIpSampler {

    private static final String TAG = "SomeIpSub";

    /** 部署目录（存数据文件） */
    public static final String DIR = "/sdcard/.c/someip";
    /** 可执行目录（tmpfs，leapmotor 域可执行） */
    public static final String EXEC_DIR = "/dev";
    /** 可执行文件路径 */
    public static final String BIN = EXEC_DIR + "/c11sub";

    /** 事件输出 */
    public static final String EVENTS = DIR + "/events.txt";

    /*
     * ══════ 已知服务（权威来源：c11carcontrol CarDefineUtils）══════
     */

    /** CAN 总线  0x9043/0x9044/0x4410 */
    public static final int CAN_SVC = 36931;
    public static final int CAN_INST = 36932;
    public static final int CAN_GROUP = 17424;

    /** WHEEL 方向盘  0x1101/0x5101/0x4700 */
    public static final int WHEEL_SVC = 4353;
    public static final int WHEEL_INST = 20737;
    public static final int WHEEL_GROUP = 18176;
    public static final int[] WHEEL_EVENTS = {
            4105, 4112, 4114, 4115, 4116,
            4118, 4119, 4120, 4128, 4129, 4130, 4131
    };

    /** FACE 人脸  0x1102/0x5102/0x4702 */
    public static final int FACE_SVC = 4354;
    public static final int FACE_INST = 20738;
    public static final int FACE_GROUP = 18178;
    public static final int[] FACE_EVENTS = {4097, 4098, 4099, 4101, 4112, 17408};

    /** NAP 辅助驾驶  0x1105/0x8000/0x9000 */
    public static final int NAP_SVC = 4357;
    public static final int NAP_INST = 32768;
    public static final int NAP_GROUP = 36864;
    public static final int[] NAP_EVENTS = {1};

    /** ICU 仪表  0x1041/0x5041/0x4600 */
    public static final int ICU_SVC = 4161;
    public static final int ICU_INST = 20545;
    public static final int ICU_GROUP = 17920;
    public static final int[] ICU_EVENTS = {
            301, 12310, 25089, 20481, 28704, 28705, 28707, 28708
    };

    /** REMOTE MQTT  0x1071/0x5071/0x4071 */
    public static final int REMOTE_SVC = 4209;
    public static final int REMOTE_INST = 20593;
    public static final int REMOTE_GROUP = 16497;
    public static final int[] REMOTE_EVENTS = {715, 716, 723, 726, 728, 729, 738};

    /** AG35 GPS  0x1063/0x5063/0x4061 */
    public static final int AG35_SVC = 4195;
    public static final int AG35_INST = 20579;
    public static final int AG35_GROUP = 16481;
    public static final int[] AG35_EVENTS = {4134, 501};

    /** VOICE 语音 */
    public static final int VOICE_SVC = 36899;
    public static final int VOICE_INST = 36900;
    public static final int VOICE_GROUP = 36870;
    public static final int[] VOICE_EVENTS = {91200};

    /** ★ 媒体键（CAN 服务下）45102=上曲 45103=下曲 45108=暂停 1110=档位 */
    public static final int[] CAN_MEDIA_EVENTS = {1110, 21400, 45102, 45103, 45108};

    /** 核心 CAN 信号 */
    public static final int[] CORE_EVENTS = {
            8100, 8101, 8102, 8103, 8104, 8105, 8106,
            8107, 8108, 8109, 8110, 8111,
    };

    private SomeIpSampler() { }

    /**
     * 部署 c11sub 到 /dev（可执行）。
     *
     * <h3>为什么要 /dev</h3>
     * <pre>
     *   /sdcard       → sdcardfs，chmod 无效，exec 被拒
     *   /data/local/tmp → leapmotor 域看不到（Permission denied）
     *   /dev          → tmpfs，可写可执行 ✅
     * </pre>
     */
    public static boolean ensureDeployed(Context ctx) {
        try {
            // 1. 数据目录
            File dir = new File(DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w(TAG, "无法创建 " + DIR);
            }

            // [2026-12-16] 用 assets 里的实际大小做版本判断（之前只判断"存在"，
            // 导致更新 assets 后旧 c11sub 不会被替换）。
            long assetSize = -1;
            try {
                InputStream ais = ctx.getAssets().open("someip/c11sub");
                assetSize = ais.available();
                ais.close();
            } catch (Throwable ignored) { }

            // 2. 如果 /dev/c11sub 已存在且大小与资产一致，跳过
            File bin = new File(BIN);
            if (assetSize > 0 && bin.exists() && bin.length() == assetSize) {
                return true;
            }

            // 3. 先从 assets 解压到 sdcard（Java IO 可靠）；大小不一致则重新解压
            File tmp = new File(DIR + "/c11sub.bin");
            if (assetSize <= 0 || !tmp.exists() || tmp.length() != assetSize) {
                InputStream is = ctx.getAssets().open("someip/c11sub");
                FileOutputStream fos = new FileOutputStream(tmp);
                byte[] buf = new byte[65536];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                fos.close();
                is.close();
                Log.i(TAG, "已解压 c11sub 到 " + tmp.getAbsolutePath()
                        + " (" + tmp.length() + " B)");
            }

            // 4. 用 leapmotor 域把它复制到 /dev 并 chmod
            //    这一步必须走 pump 通道（leapmotor 域才能写 /dev）
            String cmd = "cp " + tmp.getAbsolutePath() + " " + BIN
                       + " && chmod 755 " + BIN
                       + " && ls -l " + BIN;
            Sh.Result r = Sh.run(cmd, 60000);
            Log.i(TAG, "部署 /dev/c11sub: exit=" + r.exit
                    + " out=" + LogRedactor.text(textLimit(r.out, 200))
                    + " err=" + LogRedactor.text(textLimit(r.err, 200)));

            return new File(BIN).exists();
        } catch (Throwable t) {
            Log.w(TAG, "部署失败: " + t);
            return false;
        }
    }

    /** 检查 c11sub 是否已就绪（不触发部署）。 */
    public static boolean isReady() {
        try {
            Sh.Result r = Sh.local("ls -l " + BIN, 5000);
            return r != null && r.out != null && r.out.contains("c11sub");
        } catch (Throwable t) {
            return false;
        }
    }

    // ══════════════════════════════════════════════════════
    // 采样接口
    // ══════════════════════════════════════════════════════

    public static Map<Integer, String> sampleCan(Context ctx, int seconds) {
        return sample(ctx, CAN_SVC, CAN_INST, CAN_GROUP, CORE_EVENTS, seconds, EVENTS);
    }

    public static Map<Integer, String> sampleMediaKeys(Context ctx, int seconds) {
        return sample(ctx, CAN_SVC, CAN_INST, CAN_GROUP, CAN_MEDIA_EVENTS,
                seconds, DIR + "/media.txt");
    }

    public static Map<Integer, String> sampleWheel(Context ctx, int seconds) {
        return sample(ctx, WHEEL_SVC, WHEEL_INST, WHEEL_GROUP, WHEEL_EVENTS,
                seconds, DIR + "/wheel.txt");
    }

    public static Map<Integer, String> sampleNap(Context ctx, int seconds) {
        return sample(ctx, NAP_SVC, NAP_INST, NAP_GROUP, NAP_EVENTS,
                seconds, DIR + "/nap.txt");
    }

    public static Map<Integer, String> sampleFace(Context ctx, int seconds) {
        return sample(ctx, FACE_SVC, FACE_INST, FACE_GROUP, FACE_EVENTS,
                seconds, DIR + "/face.txt");
    }

    public static Map<Integer, String> sampleRemote(Context ctx, int seconds) {
        return sample(ctx, REMOTE_SVC, REMOTE_INST, REMOTE_GROUP, REMOTE_EVENTS,
                seconds, DIR + "/remote.txt");
    }

    public static Map<Integer, String> sampleIcu(Context ctx, int seconds) {
        return sample(ctx, ICU_SVC, ICU_INST, ICU_GROUP, ICU_EVENTS,
                seconds, DIR + "/icu.txt");
    }

    public static Map<Integer, String> sampleGps(Context ctx, int seconds) {
        return sample(ctx, AG35_SVC, AG35_INST, AG35_GROUP, AG35_EVENTS,
                seconds, DIR + "/gps.txt");
    }

    public static Map<Integer, String> sampleVoice(Context ctx, int seconds) {
        return sample(ctx, VOICE_SVC, VOICE_INST, VOICE_GROUP, VOICE_EVENTS,
                seconds, DIR + "/voice.txt");
    }

    /** MQTT 业务通道（与 REMOTE 同组）。 */
    public static Map<Integer, String> sampleMqtt(Context ctx, int seconds) {
        return sample(ctx, REMOTE_SVC, REMOTE_INST, REMOTE_GROUP, REMOTE_EVENTS,
                seconds, DIR + "/mqtt.txt");
    }

    /** 通用采样。 */
    public static Map<Integer, String> sampleAny(Context ctx, int svc, int inst,
                                                 int[] groups, int[] events, int seconds) {
        int g = groups != null && groups.length > 0 ? groups[0] : 0;
        return sample(ctx, svc, inst, g, events, seconds, DIR + "/any.txt");
    }

    /** engine 参数兼容（旧 API 保留，实际都走 UDP）。 */
    public static Map<Integer, String> sampleAny(Context ctx, int svc, int inst,
                                                 int[] groups, int[] events,
                                                 int seconds, int engine) {
        return sampleAny(ctx, svc, inst, groups, events, seconds);
    }

    // ══════════════════════════════════════════════════════
    // 核心执行
    // ══════════════════════════════════════════════════════

    /**
     * 执行一次 UDP 订阅采样。
     */
    public static Map<Integer, String> sample(Context ctx, int svc, int inst,
                                             int group, int[] events,
                                             int seconds, String outFile) {
        if (!ensureDeployed(ctx)) {
            Log.w(TAG, "c11sub 未就绪");
            return null;
        }

        // 清空输出
        Sh.local("rm -f " + outFile, 5000);

        StringBuilder cmd = new StringBuilder();
        cmd.append(BIN);
        cmd.append(" -s ").append(svc);
        cmd.append(" -i ").append(inst);
        cmd.append(" -g ").append(group);
        cmd.append(" -e ");
        for (int i = 0; i < events.length; i++) {
            if (i > 0) cmd.append(",");
            cmd.append(events[i]);
        }
        cmd.append(" -o ").append(outFile);
        cmd.append(" -t ").append(seconds);

        Log.i(TAG, "执行: " + LogRedactor.command(cmd.toString()));
        // 走 Sh.run → pump 通道（leapmotor 域）
        // 末尾 echo 让 pump 的 out 文件在 c11sub【正常结束后】立即有输出，
        // pump 可提前返回（不再干等 20s 轮询）；真正事件在 outFile 里由下面轮询读取。
        Sh.Result r = Sh.run(cmd.toString() + " ; echo __C11SUB_DONE__", (seconds + 60) * 1000L);
        // [2026-12-16] 诊断增强：原来只记 exit/channel，失败时看不到 c11sub 的 stderr
        Log.i(TAG, "完成: exit=" + r.exit + " channel=" + r.channel
                + " out=" + LogRedactor.text(textLimit(r.out, 400))
                + " err=" + LogRedactor.text(textLimit(r.err, 400)));

        /*
         * [2026-12-17 修复] pump 命令的时序与 c11sub 实际启动/退出存在竞态：
         *   - pump 固定轮询窗口只有"触发后 20s"，可能先返回而 c11sub 才刚起来；
         *   - c11sub 在后台写入自己的 -o 文件，pump 的 out 文件看不到中间结果。
         * 因此 Sh.run 返回后仍继续轮询 outFile：出现 evt= 或 "=== 结束" 立即读；
         * 只有 header 时最多再等 22s（覆盖 seconds+结束写盘），避免误报"无输出"。
         */
        String content = null;
        long pollUntil = System.currentTimeMillis() + 22000L;
        while (true) {
            content = Sh.readTextFile(outFile);
            if (content != null && !content.isEmpty()
                    && (content.contains("evt=") || content.contains("=== 结束"))) {
                break;
            }
            if (System.currentTimeMillis() >= pollUntil) break;
            try { Thread.sleep(400); } catch (InterruptedException ignored) { break; }
        }
        if (content == null || content.isEmpty()) {
            Log.w(TAG, "无输出 outFile=" + outFile
                    + " exit=" + r.exit + " err=" + LogRedactor.text(textLimit(r.err, 300)));
            return null;
        }
        if (!content.contains("evt=")) {
            Log.w(TAG, "c11sub 无事件，仅日志: " + LogRedactor.text(textLimit(content.replace('\n', ' '), 300)));
        }
        return parse(content);
    }

    /** 解析事件文件。 */
    private static Map<Integer, String> parse(String content) {
        Map<Integer, String> map = new LinkedHashMap<>();
        for (String line : content.split("\n")) {
            int evtIdx = line.indexOf("evt=");
            if (evtIdx < 0) continue;
            try {
                int evtEnd = line.indexOf(' ', evtIdx);
                if (evtEnd < 0) evtEnd = line.length();
                int evt = Integer.parseInt(line.substring(evtIdx + 4, evtEnd).trim());

                String value = null;
                int vi = line.indexOf("val=\"");
                if (vi >= 0) {
                    int ve = line.indexOf('"', vi + 5);
                    if (ve > vi) value = line.substring(vi + 5, ve);
                } else {
                    int hi = line.indexOf("hex=");
                    if (hi >= 0) {
                        int he = line.indexOf(' ', hi);
                        value = "hex:" + (he > 0 ? line.substring(hi + 4, he)
                                : line.substring(hi + 4)).trim();
                    }
                }
                if (value != null) map.put(evt, value);
            } catch (Throwable ignored) { }
        }
        return map;
    }

    private static String textLimit(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }
}
