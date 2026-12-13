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

    /** 已知服务（从零听 APK 反编译提取） */
    public static final int CAN_SVC = 36931;
    public static final int CAN_INST = 36932;
    public static final int CAN_GROUP = 17424;

    public static final int WHEEL_SVC = 4353;
    public static final int WHEEL_INST = 20737;
    public static final int WHEEL_GROUP = 18176;
    public static final int[] WHEEL_EVENTS = {4105, 4114};

    /** 核心 CAN 信号（气囊/安全带/充电/空调/门窗等） */
    public static final int[] CORE_EVENTS = {
            8100, 8101, 8102, 8103, 8104, 8105, 8106, 8107, 8108, 8109, 8110, 8111,
            // 后续可扩展（零听 CanHeadUtils 里有 800+ 个）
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
    public static Map<Integer, String> sampleCan(Context ctx, int seconds) {
        return sample(ctx, CAN_SVC, CAN_INST, new int[]{CAN_GROUP},
                CORE_EVENTS, seconds, EVENTS);
    }

    /** 采样方向盘/语音事件。 */
    public static Map<Integer, String> sampleWheel(Context ctx, int seconds) {
        return sample(ctx, WHEEL_SVC, WHEEL_INST, new int[]{WHEEL_GROUP},
                WHEEL_EVENTS, seconds, DIR + "/wheel.txt");
    }

    /**
     * 通用采样。
     */
    public static Map<Integer, String> sample(Context ctx, int svc, int inst,
                                             int[] groups, int[] events,
                                             int seconds, String outFile) {
        if (!ensureDeployed(ctx)) return null;

        // 清空输出
        Sh.local("rm -f " + outFile, 5000);

        StringBuilder cmd = new StringBuilder();
        cmd.append("export LD_LIBRARY_PATH=").append(DIR).append("/lib:/vendor/lib64:/system/lib64; ");
        cmd.append(DIR).append("/c11someip");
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

        Log.i(TAG, "采样命令: " + cmd);
        // 走 Sh.run → pump 通道（leapmotor 域）
        Sh.Result r = Sh.run(cmd.toString(), (seconds + 30) * 1000L);
        Log.i(TAG, "采样结果: exit=" + r.exit + " channel=" + r.channel);

        // 读输出
        String content = Sh.readTextFile(outFile);
        if (content == null || content.isEmpty()) {
            Log.w(TAG, "无输出，run.log 可能有用");
            return null;
        }
        return parse(content);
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
