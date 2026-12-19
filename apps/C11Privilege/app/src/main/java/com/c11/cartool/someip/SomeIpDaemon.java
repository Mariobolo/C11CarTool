package com.c11.cartool.someip;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.LogRedactor;
import com.c11.cartool.Sh;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SOME/IP 常驻订阅服务（[v0.1.5] P4）。
 *
 * <h2>与采样的区别</h2>
 * <ul>
 *   <li><b>采样模式</b>（{@link SomeIpSampler}）：每次执行 N 秒后退出，
 *       适合"看一眼当前值"。</li>
 *   <li><b>常驻模式</b>（本类）：后台持续订阅，事件累积到文件，
 *       适合"跟踪变化 / 触发动作"。</li>
 * </ul>
 *
 * <h2>实现</h2>
 * <p>用 {@code nohup app_process ... -t 0} 启动（-t 0 = 不限时），
 * 进程写日志文件。底座提供 start/stop/status/tail 四个操作。</p>
 *
 * <h2>注意</h2>
 * <p>通过命令泵启动后台进程历史上失败过（子进程被清理）。
 * 本类用 {@code setsid} 脱离进程组，并在启动后校验 pid 是否存活。</p>
 */
public final class SomeIpDaemon {

    private static final String TAG = "SomeIpDaemon";

    /** 常驻进程输出 */
    public static final String OUT_FILE = SomeIpSampler.DIR + "/daemon.txt";
    /** 进程 pid 文件 */
    public static final String PID_FILE = SomeIpSampler.DIR + "/daemon.pid";

    private SomeIpDaemon() { }

    /** 预设订阅组 */
    public static final String[] PRESETS = {
            "media", "wheel", "nap", "face", "remote", "icu", "gps", "voice", "can"
    };

    /**
     * 启动常驻订阅。
     *
     * @param preset 预设组名（media/wheel/nap/...）或 "custom"
     * @param customArgs 当 preset="custom" 时的自定义参数（如 "-s 36931 -i 36932 -g 17424 -e 1110"）
     * @return 启动结果描述
     */
    public static String start(Context ctx, String preset, String customArgs) {
        if (!SomeIpSampler.ensureDeployed(ctx)) {
            return "ERR: 资源部署失败";
        }
        if (isRunning()) {
            return "ALREADY_RUNNING pid=" + readPid();
        }

        String args = buildArgs(preset, customArgs);
        if (args == null) return "ERR: 未知预设 " + preset;

        Sh.local("rm -f " + OUT_FILE + " " + PID_FILE, 5000);

        StringBuilder cmd = new StringBuilder();
        // ★ v0.3.0：改用纯 UDP 的 c11sub（不需 JVM/jar/so）
        // setsid 脱离进程组，避免被命令泵的子进程清理带走
        cmd.append("setsid ").append(SomeIpSampler.BIN).append(" ");
        cmd.append(args);
        cmd.append(" -o ").append(OUT_FILE);
        cmd.append(" -t 0");     // 0 = 不限时
        cmd.append(" >> ").append(SomeIpSampler.DIR).append("/daemon.log 2>&1 & ");
        cmd.append("echo $! > ").append(PID_FILE).append("; ");
        cmd.append("sleep 1; cat ").append(PID_FILE);

        Log.i(TAG, "启动常驻: " + LogRedactor.command(cmd.toString()));
        Sh.Result r = Sh.run(cmd.toString(), 90000);
        Log.i(TAG, "启动结果 exit=" + r.exit + " out=" + LogRedactor.text(r.out) + " err=" + LogRedactor.text(r.err));

        // 校验是否真的活了
        try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
        if (isRunning()) {
            return "OK pid=" + readPid();
        }
        String log = Sh.readTextFile(SomeIpSampler.DIR + "/daemon.log");
        return "FAIL: 进程未存活。日志: " + (log == null ? "" : limit(log, 300));
    }

    /** 停止常驻订阅。 */
    public static String stop() {
        // c11sub 由 pump 以 leapmotor(root) 身份启动，普通 App 的 local 通道无权 kill；
        // 用 pump 按 pid 文件精确终止（不要 pkill -f，可能误杀正在执行的 pump 脚本自身）。
        String cmd = "kill $(cat " + PID_FILE + ") 2>/dev/null ; rm -f " + PID_FILE
                + " ; echo __DAEMON_STOPPED__";
        try {
            Sh.Result r = Sh.run(cmd, 90000);
            Log.i(TAG, "停止常驻: exit=" + r.exit + " out=" + LogRedactor.text(r.out));
        } catch (Throwable t) {
            Log.w(TAG, "停止常驻异常: " + t);
        }
        return isRunning() ? "STILL_RUNNING" : "STOPPED";
    }

    /** 查询状态。 */
    public static boolean isRunning() {
        try {
            Sh.Result r = Sh.local("ps -A | grep c11sub", 5000);
            if (r == null || r.out == null) return false;
            for (String line : r.out.split("\n")) {
                // 过滤 grep 自身与 shell 命令行；真实进程行含可执行名 c11sub 且不是 grep
                if (line.contains("c11sub") && !line.contains("grep") && !line.contains("sh -c")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读 pid。 */
    public static String readPid() {
        String s = Sh.readTextFile(PID_FILE);
        return s == null ? "" : s.trim();
    }

    /** 读最近 N 行事件（解析成 Map，取每个 event 最后值）。 */
    public static Map<Integer, String> snapshot(int maxLines) {
        String content = Sh.readTextFile(OUT_FILE);
        if (content == null || content.isEmpty()) return new LinkedHashMap<>();
        String[] lines = content.split("\n");
        int start = Math.max(0, lines.length - maxLines);
        Map<Integer, String> map = new LinkedHashMap<>();
        for (int i = start; i < lines.length; i++) {
            Integer evt = extractEvt(lines[i]);
            String val = extractVal(lines[i]);
            if (evt != null && val != null) map.put(evt, val);
        }
        return map;
    }

    /** 读原始尾部文本。 */
    public static String tail(int lines) {
        String content = Sh.readTextFile(OUT_FILE);
        if (content == null || content.isEmpty()) return "";
        String[] arr = content.split("\n");
        int start = Math.max(0, arr.length - lines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < arr.length; i++) {
            sb.append(arr[i]).append("\n");
        }
        return sb.toString();
    }

    /** 事件总数。 */
    public static int eventCount() {
        String content = Sh.readTextFile(OUT_FILE);
        if (content == null || content.isEmpty()) return 0;
        int n = 0;
        for (String line : content.split("\n")) {
            if (line.contains("evt=")) n++;
        }
        return n;
    }

    // ── 内部 ──────────────────────────────────────────────

    private static String buildArgs(String preset, String customArgs) {
        if ("custom".equals(preset)) {
            if (customArgs == null || customArgs.trim().isEmpty()) return null;
            return customArgs.trim();
        }
        if ("media".equals(preset)) {
            return "-s " + SomeIpSampler.CAN_SVC + " -i " + SomeIpSampler.CAN_INST
                    + " -g " + SomeIpSampler.CAN_GROUP + " -e "
                    + join(SomeIpSampler.CAN_MEDIA_EVENTS);
        }
        if ("wheel".equals(preset)) {
            return "-s " + SomeIpSampler.WHEEL_SVC + " -i " + SomeIpSampler.WHEEL_INST
                    + " -g " + SomeIpSampler.WHEEL_GROUP + " -e "
                    + join(SomeIpSampler.WHEEL_EVENTS);
        }
        if ("nap".equals(preset)) {
            return "-s " + SomeIpSampler.NAP_SVC + " -i " + SomeIpSampler.NAP_INST
                    + " -g " + SomeIpSampler.NAP_GROUP + " -e "
                    + join(SomeIpSampler.NAP_EVENTS);
        }
        if ("face".equals(preset)) {
            return "-s " + SomeIpSampler.FACE_SVC + " -i " + SomeIpSampler.FACE_INST
                    + " -g " + SomeIpSampler.FACE_GROUP + " -e "
                    + join(SomeIpSampler.FACE_EVENTS);
        }
        if ("remote".equals(preset)) {
            return "-s " + SomeIpSampler.REMOTE_SVC + " -i " + SomeIpSampler.REMOTE_INST
                    + " -g " + SomeIpSampler.REMOTE_GROUP + " -e "
                    + join(SomeIpSampler.REMOTE_EVENTS);
        }
        if ("icu".equals(preset)) {
            return "-s " + SomeIpSampler.ICU_SVC + " -i " + SomeIpSampler.ICU_INST
                    + " -g " + SomeIpSampler.ICU_GROUP + " -e "
                    + join(SomeIpSampler.ICU_EVENTS);
        }
        if ("gps".equals(preset)) {
            return "-s " + SomeIpSampler.AG35_SVC + " -i " + SomeIpSampler.AG35_INST
                    + " -g " + SomeIpSampler.AG35_GROUP + " -e "
                    + join(SomeIpSampler.AG35_EVENTS);
        }
        if ("voice".equals(preset)) {
            return "-s " + SomeIpSampler.VOICE_SVC + " -i " + SomeIpSampler.VOICE_INST
                    + " -g " + SomeIpSampler.VOICE_GROUP + " -e "
                    + join(SomeIpSampler.VOICE_EVENTS);
        }
        if ("can".equals(preset)) {
            return "-s " + SomeIpSampler.CAN_SVC + " -i " + SomeIpSampler.CAN_INST
                    + " -g " + SomeIpSampler.CAN_GROUP + " -e "
                    + join(SomeIpSampler.CORE_EVENTS);
        }
        return null;
    }

    private static String join(int[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(a[i]);
        }
        return sb.toString();
    }

    private static Integer extractEvt(String line) {
        int i = line.indexOf("evt=");
        if (i < 0) return null;
        int e = line.indexOf(' ', i);
        if (e < 0) e = line.length();
        try { return Integer.parseInt(line.substring(i + 4, e).trim()); }
        catch (Throwable t) { return null; }
    }

    private static String extractVal(String line) {
        int i = line.indexOf("val=\"");
        if (i < 0) return null;
        int e = line.indexOf('"', i + 5);
        return e > i ? line.substring(i + 5, e) : null;
    }

    private static String limit(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }
}
