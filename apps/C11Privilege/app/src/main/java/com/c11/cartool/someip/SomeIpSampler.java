package com.c11.cartool.someip;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.Sh;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SOME/IP CAN 信号采样器（[v0.1.2]）。
 *
 * <h2>为什么用"采样"而不是"常驻"</h2>
 * <p>之前尝试用 {@code nohup &} 让原生程序常驻，通过命令泵启动失败——
 * 命令泵执行完 {@code sh -c} 后子进程被一并清理。</p>
 *
 * <p><b>改用采样模式</b>：每次调用启动 {@code c11someip -t N}，
 * 在 N 秒内订阅并收集 CAN 信号，然后自己退出。
 * CAN 信号周期广播（100ms~1s），8 秒足够抓全一轮快照。</p>
 *
 * <h2>为什么必须在 leapmotor 域</h2>
 * <p>{@code untrusted_app} 对 {@code /mnt/vsomeip} 无 search 权限
 * （avc: denied search vendor_leapmotor_data_file），连不上 vsomeip router。
 * 只有 leapmotor 域能订阅。所以本类把命令交给底座的 pump 通道
 * （在 leapmotor 域执行）。</p>
 */
public final class SomeIpSampler {

    private static final String TAG = "SomeIpSample";

    /** 部署目录（/sdcard，leapmotor 域可读） */
    public static final String DIR = "/sdcard/.c/someip";
    /** 事件输出文件 */
    public static final String EVENTS = DIR + "/events.txt";
    /** 运行日志 */
    public static final String RUNLOG = DIR + "/run.log";

    /*
     * ══════════════════════════════════════════════════════════════════════
     * ★★★ 已知服务全表（权威来源：c11carcontrol202008 CarDefineUtils.smali）
     *
     * c11carcontrol202008 是原厂车控中枢（196MB Kanzi 应用），它的定义最权威。
     * 完整清单见 docs/SOMEIP_SERVICES.json
     * ══════════════════════════════════════════════════════════════════════
     */

    /** CAN 总线（车辆全部信号 + 媒体键）  0x9043/0x9044/0x4410 */
    public static final int CAN_SVC = 36931;
    public static final int CAN_INST = 36932;
    public static final int CAN_GROUP = 17424;

    /** 方向盘按键服务（12 个事件）  0x1101/0x5101/0x4700 */
    public static final int WHEEL_SVC = 4353;
    public static final int WHEEL_INST = 20737;
    public static final int WHEEL_GROUP = 18176;
    /**
     * ★ 方向盘全部按键（原厂定义）：
     *   4105 音量滚轮 | 4112 音乐键 | 4114 语音 | 4115 自定义
     *   4116 自动泊车 | 4118 静音 | 4119 低速提示 | 4120 解锁
     *   4128 后视镜 | 4129 静音精简 | 4130 息屏 | 4131 360环视
     */
    public static final int[] WHEEL_EVENTS = {
            4105, 4112, 4114, 4115, 4116,
            4118, 4119, 4120, 4128, 4129, 4130, 4131
    };

    /** 人脸/DMS  0x1102/0x5102/0x4702 */
    public static final int FACE_SVC = 4354;
    public static final int FACE_INST = 20738;
    public static final int FACE_GROUP = 18178;
    /** 4097 注册结果 | 4098 登录 | 4099 删除 | 4101 同步 | 17408 弹窗 */
    public static final int[] FACE_EVENTS = {4097, 4098, 4099, 4101, 4112, 17408};

    /** ★ NAP 辅助驾驶  0x1105/0x8000/0x9000 */
    public static final int NAP_SVC = 4357;
    public static final int NAP_INST = 32768;
    public static final int NAP_GROUP = 36864;
    public static final int[] NAP_EVENTS = {1};

    /** ★ 充电控制  0x1031/0x5031/0x4500 */
    public static final int CHARGE_SVC = 4145;
    public static final int CHARGE_INST = 20529;
    public static final int CHARGE_GROUP = 17664;

    /** ★ 车控（空调/座椅/车窗）  0x7001/0x7002/0x7100 */
    public static final int CARCTRL_SVC = 28673;
    public static final int CARCTRL_INST = 28674;
    public static final int CARCTRL_GROUP = 28928;

    /** 仪表盘  0x1041/0x5041/0x4600 */
    public static final int ICU_SVC = 4161;
    public static final int ICU_INST = 20545;
    public static final int ICU_GROUP = 17920;
    /** 301 续航 | 12310 电池低压 | 25089 交付 | 20481 Android显示 | 28704-28708 续航扩展 */
    public static final int[] ICU_EVENTS = {
            301, 12310, 25089, 20481, 28704, 28705, 28707, 28708
    };

    /** ★ MQTT 远控（App→车）  0x1071/0x5071/0x4071 */
    public static final int REMOTE_SVC = 4209;
    public static final int REMOTE_INST = 20593;
    public static final int REMOTE_GROUP = 16497;
    /** 715 微信 | 716 手机 | 723 流量 | 726 方向盘加热 | 728 蓝牙充电 | 729 遥控泊车 | 738 哨兵 */
    public static final int[] REMOTE_EVENTS = {715, 716, 723, 726, 728, 729, 738};

    /** GPS/网络  0x1063/0x5063/0x4061 */
    public static final int AG35_SVC = 4195;
    public static final int AG35_INST = 20579;
    public static final int AG35_GROUP = 16481;
    public static final int[] AG35_EVENTS = {4134, 501};

    /** 语音服务 */
    public static final int VOICE_SVC = 36899;
    public static final int VOICE_INST = 36900;
    public static final int VOICE_GROUP = 36870;
    public static final int[] VOICE_EVENTS = {91200};

    /** MQTT（旧定义，与 REMOTE 同组） */
    public static final int MQTT_SVC = 4209;
    public static final int MQTT_INST = 20593;
    public static final int MQTT_GROUP = 16497;
    public static final int[] MQTT_EVENTS = {711, 713, 723};

    /**
     * ★★★ 媒体键事件（CAN 服务下，原厂真正的方向盘媒体控制）
     *   45102=上一曲  45103=下一曲  45108=暂停
     *   1110=档位     21400=屏幕不显示
     */
    public static final int[] CAN_MEDIA_EVENTS = {1110, 21400, 45102, 45103, 45108};

    /**
     * 核心 CAN 信号（气囊/安全带）。
     * 完整 2534 个信号见 docs/CAN_SIGNALS.json，可用 ?s_svc=&s_event= 订阅任意。
     */
    public static final int[] CORE_EVENTS = {
            8100, 8101, 8102, 8103, 8104, 8105, 8106, 8107, 8108, 8109, 8110, 8111,
    };

    private SomeIpSampler() { }

    /** 部署资源（首次调用时从 assets 解压到 /sdcard/.c/someip） */
    public static boolean ensureDeployed(Context ctx) {
        try {
            File dir = new File(DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w(TAG, "无法创建目录 " + DIR);
                return false;
            }
            File libDir = new File(DIR + "/lib");
            if (!libDir.exists() && !libDir.mkdirs()) return false;

            copyAsset(ctx, "someip/c11someip", DIR + "/c11someip");
            copyAsset(ctx, "someip/someip.jar", DIR + "/someip.jar");

            String[] libs = {
                    "libsomeip.leapmotor.so", "libvsomeip3-sys.so",
                    "libvsomeip3-sd-sys.so", "libvsomeip3-e2e-sys.so",
                    "libvsomeip3-cfg-sys.so", "liblp-utils-system.so"
            };
            for (String lib : libs) {
                copyAsset(ctx, "someip/lib/" + lib, DIR + "/lib/" + lib);
            }
            // 给执行权限（用 local shell）
            Sh.local("chmod -R 755 " + DIR, 8000);
            Log.i(TAG, "SOME/IP 资源已部署到 " + DIR);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "部署失败: " + t);
            return false;
        }
    }

    private static void copyAsset(Context ctx, String asset, String dest) throws Exception {
        File f = new File(dest);
        if (f.exists() && f.length() > 0) return;   // 已存在，跳过
        InputStream is = ctx.getAssets().open(asset);
        FileOutputStream fos = new FileOutputStream(f);
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
        fos.close();
        is.close();
    }

    /**
     * 采样一次 CAN 信号快照。
     *
     * @param seconds 采样秒数（建议 8-15）
     * @return 解析后的事件 Map（eventId → value），失败返回 null
     */
    /** [engine 重载] sampleCan(..., engine)。 */
    public static Map<Integer, String> sampleCan(Context ctx, int seconds, int engine) {
        return sample(ctx, CAN_SVC, CAN_INST, new int[]{CAN_GROUP},
                CORE_EVENTS, seconds, EVENTS, engine);
    }

    public static Map<Integer, String> sampleCan(Context ctx, int seconds) {
        return sample(ctx, CAN_SVC, CAN_INST, new int[]{CAN_GROUP},
                CORE_EVENTS, seconds, EVENTS);
    }

    /** 采样方向盘/音量事件。 */
    /** [engine 重载] sampleWheel(..., engine)。 */
    public static Map<Integer, String> sampleWheel(Context ctx, int seconds, int engine) {
        return sample(ctx, WHEEL_SVC, WHEEL_INST, new int[]{WHEEL_GROUP},
                WHEEL_EVENTS, seconds, DIR + "/wheel.txt", engine);
    }

    public static Map<Integer, String> sampleWheel(Context ctx, int seconds) {
        return sample(ctx, WHEEL_SVC, WHEEL_INST, new int[]{WHEEL_GROUP},
                WHEEL_EVENTS, seconds, DIR + "/wheel.txt");
    }

    /** ★ 采样方向盘媒体键（上一曲/下一曲/暂停/档位）——车主最常用。 */
    /** [engine 重载] sampleMediaKeys(..., engine)。 */
    public static Map<Integer, String> sampleMediaKeys(Context ctx, int seconds, int engine) {
        return sample(ctx, CAN_SVC, CAN_INST, new int[]{CAN_GROUP},
                CAN_MEDIA_EVENTS, seconds, DIR + "/media.txt", engine);
    }

    public static Map<Integer, String> sampleMediaKeys(Context ctx, int seconds) {
        return sample(ctx, CAN_SVC, CAN_INST, new int[]{CAN_GROUP},
                CAN_MEDIA_EVENTS, seconds, DIR + "/media.txt");
    }

    /** 采样语音服务。 */
    /** [engine 重载] sampleVoice(..., engine)。 */
    public static Map<Integer, String> sampleVoice(Context ctx, int seconds, int engine) {
        return sample(ctx, VOICE_SVC, VOICE_INST, new int[]{VOICE_GROUP},
                VOICE_EVENTS, seconds, DIR + "/voice.txt", engine);
    }

    public static Map<Integer, String> sampleVoice(Context ctx, int seconds) {
        return sample(ctx, VOICE_SVC, VOICE_INST, new int[]{VOICE_GROUP},
                VOICE_EVENTS, seconds, DIR + "/voice.txt");
    }

    /** 采样 MQTT 业务通道。 */
    /** [engine 重载] sampleMqtt(..., engine)。 */
    public static Map<Integer, String> sampleMqtt(Context ctx, int seconds, int engine) {
        return sample(ctx, MQTT_SVC, MQTT_INST, new int[]{MQTT_GROUP},
                MQTT_EVENTS, seconds, DIR + "/mqtt.txt", engine);
    }

    public static Map<Integer, String> sampleMqtt(Context ctx, int seconds) {
        return sample(ctx, MQTT_SVC, MQTT_INST, new int[]{MQTT_GROUP},
                MQTT_EVENTS, seconds, DIR + "/mqtt.txt");
    }

    /** 采样 ICU 仪表。 */
    /** [engine 重载] sampleIcu(..., engine)。 */
    public static Map<Integer, String> sampleIcu(Context ctx, int seconds, int engine) {
        return sample(ctx, ICU_SVC, ICU_INST, new int[]{ICU_GROUP},
                ICU_EVENTS, seconds, DIR + "/icu.txt", engine);
    }

    public static Map<Integer, String> sampleIcu(Context ctx, int seconds) {
        return sample(ctx, ICU_SVC, ICU_INST, new int[]{ICU_GROUP},
                ICU_EVENTS, seconds, DIR + "/icu.txt");
    }

    /** ★ 采样 NAP 辅助驾驶。 */
    /** [engine 重载] sampleNap(..., engine)。 */
    public static Map<Integer, String> sampleNap(Context ctx, int seconds, int engine) {
        return sample(ctx, NAP_SVC, NAP_INST, new int[]{NAP_GROUP},
                NAP_EVENTS, seconds, DIR + "/nap.txt", engine);
    }

    public static Map<Integer, String> sampleNap(Context ctx, int seconds) {
        return sample(ctx, NAP_SVC, NAP_INST, new int[]{NAP_GROUP},
                NAP_EVENTS, seconds, DIR + "/nap.txt");
    }

    /** ★ 采样人脸/DMS。 */
    /** [engine 重载] sampleFace(..., engine)。 */
    public static Map<Integer, String> sampleFace(Context ctx, int seconds, int engine) {
        return sample(ctx, FACE_SVC, FACE_INST, new int[]{FACE_GROUP},
                FACE_EVENTS, seconds, DIR + "/face.txt", engine);
    }

    public static Map<Integer, String> sampleFace(Context ctx, int seconds) {
        return sample(ctx, FACE_SVC, FACE_INST, new int[]{FACE_GROUP},
                FACE_EVENTS, seconds, DIR + "/face.txt");
    }

    /** ★ 采样 MQTT 远控。 */
    /** [engine 重载] sampleRemote(..., engine)。 */
    public static Map<Integer, String> sampleRemote(Context ctx, int seconds, int engine) {
        return sample(ctx, REMOTE_SVC, REMOTE_INST, new int[]{REMOTE_GROUP},
                REMOTE_EVENTS, seconds, DIR + "/remote.txt", engine);
    }

    public static Map<Integer, String> sampleRemote(Context ctx, int seconds) {
        return sample(ctx, REMOTE_SVC, REMOTE_INST, new int[]{REMOTE_GROUP},
                REMOTE_EVENTS, seconds, DIR + "/remote.txt");
    }

    /** 采样 GPS/网络。 */
    /** [engine 重载] sampleGps(..., engine)。 */
    public static Map<Integer, String> sampleGps(Context ctx, int seconds, int engine) {
        return sample(ctx, AG35_SVC, AG35_INST, new int[]{AG35_GROUP},
                AG35_EVENTS, seconds, DIR + "/gps.txt", engine);
    }

    public static Map<Integer, String> sampleGps(Context ctx, int seconds) {
        return sample(ctx, AG35_SVC, AG35_INST, new int[]{AG35_GROUP},
                AG35_EVENTS, seconds, DIR + "/gps.txt");
    }

    /**
     * ★★★ 通用采样：任选 service/instance/group/event。
     * 车友可按 docs/CAN_SIGNALS.json 里的任意 eventId 订阅。
     */
    public static Map<Integer, String> sampleAny(Context ctx, int svc, int inst,
                                                 int[] groups, int[] events, int seconds) {
        return sample(ctx, svc, inst, groups, events, seconds, DIR + "/any.txt");
    }

    /** [engine 重载] 通用采样。 */
    public static Map<Integer, String> sampleAny(Context ctx, int svc, int inst,
                                                 int[] groups, int[] events,
                                                 int seconds, int engine) {
        return sample(ctx, svc, inst, groups, events, seconds, DIR + "/any.txt", engine);
    }

    /**
     * 通用采样。
     *
     * <h3>两种执行方式（优先 app_process）</h3>
     * <ol>
     *   <li><b>app_process</b>（推荐）：由系统 zygote 提供 JVM，稳定性高。
     *       <pre>
     *       CLASSPATH=someip.jar LD_LIBRARY_PATH=lib \
     *         app_process /system/bin com.c11.someip.MainSub -a ... -s ... -o ... -t ...
     *       </pre></li>
     *   <li><b>c11someip</b>（备选）：原生程序，dlopen libart.so 自建 JVM。
     *       失败风险较高。</li>
     * </ol>
     */
    public static Map<Integer, String> sample(Context ctx, int svc, int inst,
                                             int[] groups, int[] events,
                                             int seconds, String outFile) {
        return sample(ctx, svc, inst, groups, events, seconds, outFile, 1);
    }

    /**
     * @param engine 0=自动（先 app_process 后 c11someip）
     *               1=只用 app_process
     *               2=只用 c11someip
     */
    public static Map<Integer, String> sample(Context ctx, int svc, int inst,
                                             int[] groups, int[] events,
                                             int seconds, String outFile, int engine) {
        if (!ensureDeployed(ctx)) return null;

        if (engine == 1 || engine == 0) {
            Map<Integer, String> r = runAppProcess(svc, inst, groups, events, seconds, outFile);
            if (r != null && !r.isEmpty()) return r;
            if (engine == 1) return r;
            Log.w(TAG, "app_process 未取到数据，回退 c11someip");
        }
        return runNative(svc, inst, groups, events, seconds, outFile);
    }

    /** 方式 A：app_process 跑 Java 主类（推荐） */
    private static Map<Integer, String> runAppProcess(int svc, int inst, int[] groups,
                                                      int[] events, int seconds,
                                                      String outFile) {
        Sh.local("rm -f " + outFile, 5000);

        StringBuilder cmd = new StringBuilder();
        cmd.append("export LD_LIBRARY_PATH=").append(DIR).append("/lib:/vendor/lib64:/system/lib64; ");
        cmd.append("export CLASSPATH=").append(DIR).append("/someip.jar; ");
        cmd.append("app_process /system/bin com.c11.someip.MainSub");
        appendArgs(cmd, svc, inst, groups, events, seconds, outFile);

        Log.i(TAG, "[app_process] " + cmd);
        Sh.Result r = Sh.run(cmd.toString(), (seconds + 40) * 1000L);
        Log.i(TAG, "[app_process] exit=" + r.exit + " channel=" + r.channel
                + " err=" + (r.err == null ? "" : textLimit(r.err, 200)));

        String content = Sh.readTextFile(outFile);
        if (content == null || content.isEmpty()) return null;
        return parse(content);
    }

    /** 方式 B：原生 c11someip（dlopen libart.so） */
    private static Map<Integer, String> runNative(int svc, int inst, int[] groups,
                                                   int[] events, int seconds,
                                                   String outFile) {
        Sh.local("rm -f " + outFile, 5000);

        StringBuilder cmd = new StringBuilder();
        cmd.append("export LD_LIBRARY_PATH=").append(DIR).append("/lib:/vendor/lib64:/system/lib64; ");
        cmd.append(DIR).append("/c11someip");
        appendArgs(cmd, svc, inst, groups, events, seconds, outFile);

        Log.i(TAG, "[native] " + cmd);
        Sh.Result r = Sh.run(cmd.toString(), (seconds + 40) * 1000L);
        Log.i(TAG, "[native] exit=" + r.exit + " channel=" + r.channel
                + " err=" + (r.err == null ? "" : textLimit(r.err, 200)));

        String content = Sh.readTextFile(outFile);
        if (content == null || content.isEmpty()) return null;
        return parse(content);
    }

    private static void appendArgs(StringBuilder cmd, int svc, int inst, int[] groups,
                                    int[] events, int seconds, String outFile) {
        cmd.append(" -a c11sub -s ").append(svc).append(" -i ").append(inst);
        cmd.append(" -g ");
        for (int i = 0; i < groups.length; i++) {
            if (i > 0) cmd.append(",");
            cmd.append(groups[i]);
        }
        cmd.append(" -e ");
        for (int i = 0; i < events.length; i++) {
            if (i > 0) cmd.append(",");
            cmd.append(events[i]);
        }
        cmd.append(" -o ").append(outFile);
        cmd.append(" -t ").append(seconds);
    }

    private static String textLimit(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }

    /** 解析事件文件：每行形如 "12:34:56.789 svc=36931 inst=36932 evt=8101 len=3 val=\"0\"" */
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
}
