package com.c11.cartool;

import android.util.Log;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 日志系统（增强版）
 *
 * 功能：
 *   - 日志分级：DEBUG / INFO / OK / WARN / ERROR / STEP / TITLE / CMD
 *   - 时间戳 + 标签
 *   - UI 回调（实时更新日志视图）
 *   - 命令执行日志（含 exit code / stdout / stderr）
 *   - 性能监控
 *   - 日志上限（防止内存溢出，默认 1000 条）
 *   - 导出全部日志
 *
 * v0.3.7 修复：SimpleDateFormat 线程安全（ThreadLocal 隔离）
 */
public final class Logger {
    private static final String TAG = "C11CarTool";

    // [FIX] SimpleDateFormat 非线程安全，多线程并发会输出乱码甚至崩溃
    private static final ThreadLocal<SimpleDateFormat> TS = ThreadLocal.withInitial(
            () -> new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()));

    /** 日志上限（超过自动清空旧的） */
    private static final int MAX_LOG_ENTRIES = 1000;

    public enum Level { DEBUG, INFO, OK, WARN, ERROR, STEP, TITLE, CMD }

    public interface Callback { void onLog(String line, Level level); }
    public interface PerfCallback { void onPerf(String cmd, long durationMs); }

    // [v0.3.11] 回调改 WeakReference：静态字段不再强引用 Activity/页面，销毁后由 GC 自动回收（修复内存泄漏）
    private static volatile java.lang.ref.WeakReference<Callback> cbRef;
    private static volatile java.lang.ref.WeakReference<PerfCallback> perfCbRef;
    private static final List<String> cmdLog = new ArrayList<>();

    public static void setCallback(Callback c) {
        cbRef = c == null ? null : new java.lang.ref.WeakReference<Callback>(c);
    }
    public static void setPerfCallback(PerfCallback c) {
        perfCbRef = c == null ? null : new java.lang.ref.WeakReference<PerfCallback>(c);
    }

    // ═══ 带标签的日志方法（用于模块区分） ═══

    public static void debug(String tag, String msg) { log(Level.DEBUG, tag, msg); }
    public static void info(String tag, String msg)  { log(Level.INFO, tag, msg); }
    public static void ok(String tag, String msg)    { log(Level.OK, tag, msg); }
    public static void warn(String tag, String msg)  { log(Level.WARN, tag, msg); }
    public static void error(String tag, String msg) { log(Level.ERROR, tag, msg); }
    public static void error(String tag, String msg, Throwable t) { log(Level.ERROR, tag, msg + "\n" + Log.getStackTraceString(t)); }
    public static void warn(String tag, String msg, Throwable t) { log(Level.WARN, tag, msg + "\n" + Log.getStackTraceString(t)); }

    // ═══ 不带标签的日志方法（兼容旧代码） ═══

    public static void title(String msg) { log(Level.TITLE, null, msg); }
    public static void step(String msg)  { log(Level.STEP, null, msg); }
    public static void info(String msg)  { log(Level.INFO, null, msg); }
    public static void ok(String msg)    { log(Level.OK, null, msg); }
    public static void warn(String msg)  { log(Level.WARN, null, msg); }
    public static void fail(String msg)  { log(Level.ERROR, null, msg); }
    public static void error(String msg) { log(Level.ERROR, null, msg); }
    public static void debug(String msg) { log(Level.DEBUG, null, msg); }

    // ═══ 命令执行日志 ═══

    public static void cmd(String command, Sh.Result result) {
        String safeErr = LogRedactor.length("err", result.err);
        String entry = TS.get().format(new Date()) + " $ " + LogRedactor.command(command)
                + "\n  exit=" + result.exit
                + " duration=" + result.durationMs + "ms"
                + (result.timeout ? " [TIMEOUT]" : "")
                + "\n  out=" + LogRedactor.length("out", result.out) + " " + LogRedactor.text(result.out)
                + "\n  " + safeErr;
        addCmdLog(entry);
        log(Level.CMD, null, command + " → " + (result.ok() ? "OK" : "exit=" + result.exit));
    }

    public static void cmd(String command, String output) {
        String safeOut = LogRedactor.text(output);
        String entry = TS.get().format(new Date()) + " $ " + LogRedactor.command(command)
                + "\n  → " + safeOut;
        addCmdLog(entry);
        log(Level.CMD, null, command + " → " + (safeOut.length() > 100 ? safeOut.substring(0, 100) + "..." : safeOut));
    }

    public static void onPerf(String cmd, long durationMs) {
        PerfCallback p = perfCbRef == null ? null : perfCbRef.get();
        if (p != null) p.onPerf(LogRedactor.command(cmd), durationMs);
    }

    // ═══ 日志管理 ═══

    private static void addCmdLog(String entry) {
        synchronized (cmdLog) {
            cmdLog.add(entry);
            // 超过上限时清空最旧的一半
            if (cmdLog.size() > MAX_LOG_ENTRIES) {
                int removeCount = MAX_LOG_ENTRIES / 2;
                for (int i = 0; i < removeCount; i++) {
                    cmdLog.remove(0);
                }
            }
        }
    }

    private static String trunc(String s, int max) {
        if (s == null) return "";
        s = s.replace("\n", "\\n");
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }

    public static List<String> getCmdLog() {
        synchronized (cmdLog) { return new ArrayList<>(cmdLog); }
    }

    public static void clearCmdLog() {
        synchronized (cmdLog) { cmdLog.clear(); }
    }

    /**
     * 导出全部日志（含时间戳、设备信息）
     */
    public static String exportAll() {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        sb.append("# C11 车控测试 日志导出\n");
        sb.append("# 导出时间: ").append(sdf.format(new Date())).append("\n");
        sb.append("# APP 版本: ").append(AppInfo.runtimeVersion(Sh.app())).append("\n");
        sb.append("# 日志条数: ").append(cmdLog.size()).append("\n\n");
        synchronized (cmdLog) {
            for (String entry : cmdLog) {
                sb.append(entry).append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * 获取最近 N 条日志
     */
    public static String getRecentLogs(int count) {
        StringBuilder sb = new StringBuilder();
        synchronized (cmdLog) {
            int start = Math.max(0, cmdLog.size() - count);
            for (int i = start; i < cmdLog.size(); i++) {
                sb.append(cmdLog.get(i)).append("\n");
            }
        }
        return sb.toString();
    }

    // ═══ 核心日志方法 ═══

    private static void log(Level lv, String tag, String msg) {
        String ts = TS.get().format(new Date());
        String tagStr = (tag != null && !tag.isEmpty()) ? " [" + tag + "]" : "";
        // 统一出口：所有等级、回调、logcat 与落盘日志都只在这里脱敏一次。
        String safe = LogRedactor.message(msg);
        String line = "[" + ts + "]" + tagStr + " " + safe;

        // 输出到 logcat
        switch (lv) {
            case TITLE: Log.i(TAG, "═══ " + safe); break;
            case STEP:  Log.i(TAG, "  → " + safe); break;
            case OK:    Log.i(TAG, "  ✅ " + safe); break;
            case ERROR: Log.e(TAG, "  ❌ " + safe); break;
            case WARN:  Log.w(TAG, "  ⚠️ " + safe); break;
            case CMD:   Log.d(TAG, "  $ " + safe); break;
            case DEBUG: Log.d(TAG, "  · " + safe); break;
            default:    Log.i(TAG, "  " + safe); break;
        }

        // UI 回调（弱引用，目标已回收则跳过）
        Callback c = cbRef == null ? null : cbRef.get();
        if (c != null) {
            try {
                c.onLog(line, lv);
            } catch (Exception e) {
                Log.e(TAG, "Logger callback error: " + e.getMessage());
            }
        }

        // 始终落盘：软件日志（下载目录/软件同名目录）
        LogStore.appendAppLog(line);
    }
}
