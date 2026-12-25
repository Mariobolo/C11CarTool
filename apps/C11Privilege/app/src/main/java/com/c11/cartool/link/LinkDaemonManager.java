package com.c11.cartool.link;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.Sh;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * leap_link 常驻事件源管理器（底座标准启停/部署/状态）。
 *
 * <p>把 assets/someip/leap_link（vsomeip CAN 订阅 + 回环 TCP 推送）与 351 事件列表部署到
 * /dev/leap_link、/sdcard/.c/someip/，通过 pump 以 setsid 启动为独立 root 进程；
 * 事件通过 127.0.0.1:&lt;feedPort&gt; 推给 {@link ActiveLinkFeedServer} → 归一化 → ActiveLink。
 * 首次有应用注册 ActiveLink 时后台自动启动（非开机自动执行 DF，仍受 pump/fuse 约束）；
 * 也可经 /api/link/feed?op=start|stop|status 手动控制。</p>
 */
public final class LinkDaemonManager {
    private static final String TAG = "LinkDaemon";
    private static final String DIR = "/sdcard/.c/someip";
    private static final String TMP = DIR + "/leap_link.bin";
    private static final String EVENTS = DIR + "/events351.txt";
    /** [0.9.0-rc.14] 车友/自定义追加清单：与自带清单并集去重后启动单 daemon（避免自定义覆盖或重复订阅）。 */
    private static final String EVENTS_CUSTOM = DIR + "/events_custom.txt";
    /* PID/日志放 /dev（tmpfs，root 可写可删）；/sdcard 经 FUSE，root/pump 删除他人文件会 Permission denied */
    private static final String LOG = "/dev/null";
    private static final String PIDFILE = "/dev/leap_link.pid";
    private static final String BIN = "/dev/leap_link";
    private static final String ASSET_BIN = "someip/leap_link";
    private static final String ASSET_EVENTS = "someip/events351.txt";
    private static final String APP_NAME = "car_main_sub";
    private static final int CAN_SVC = 36931;
    private static final int CAN_INST = 36932;
    private static final int CAN_GROUP = 17424;
    private static final long RETRY_COOLDOWN_MS = 20_000L;
    private static final Pattern PID_RE = Pattern.compile("__LINK_PID__=(\\d+)");

    private static final Object INSTANCE_LOCK = new Object();
    private static LinkDaemonManager sInstance;

    private final Context appCtx;
    private final Object startLock = new Object();
    private ActiveLinkFeedServer feed;
    private volatile int feedPort = ActiveLinkFeedServer.DEFAULT_PORT;
    private volatile boolean starting;
    private volatile boolean running;
    private volatile int pid;
    private volatile String lastError = "";
    private volatile long lastStartAttemptAt;
    private volatile long lastStartedAt;

    private LinkDaemonManager(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public static LinkDaemonManager getInstance(Context ctx) {
        synchronized (INSTANCE_LOCK) {
            if (sInstance == null) sInstance = new LinkDaemonManager(ctx);
            return sInstance;
        }
    }

    /** PrivilegeWebServer 启动 feed 后绑定，用于获取实际端口与连接健康状态。 */
    public void attachFeed(ActiveLinkFeedServer feed) {
        this.feed = feed;
        if (feed != null) this.feedPort = feed.getPort();
    }

    public int getFeedPort() { return feedPort; }

    /** daemon 是否已连接事件桥或正在启动（用于避免 /api/state 回退采样与 daemon 争用同一 vsomeip app 槽位）。 */
    public boolean isActive() {
        ActiveLinkFeedServer f = feed;
        return starting || (f != null && f.getActiveConnections() > 0);
    }

    /** 异步确保运行：首次注册/显式 start 调用；已连接或正在启动时直接返回。 */
    public void ensureRunningAsync() {
        if (starting) return;
        if (isConnected()) {
            running = true;
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastStartAttemptAt < RETRY_COOLDOWN_MS) return;
        starting = true;
        lastStartAttemptAt = now;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { startSync(); } finally { starting = false; }
            }
        }, "c11-link-daemon-start");
        t.setDaemon(true);
        t.start();
    }

    private boolean isConnected() {
        ActiveLinkFeedServer f = feed;
        return f != null && f.getActiveConnections() > 0;
    }

    /**
     * 同步部署 + 启动（pump 约 20s，调用方应在后台线程或可接受等待）。
     * 返回是否成功拿到 pid；随后由 feed 连接状态判断 daemon 是否真正连通。
     */
    public boolean startSync() {
        synchronized (startLock) {
            if (isConnected()) { running = true; return true; }
            starting = true;
            lastStartAttemptAt = System.currentTimeMillis();
            lastError = "";
            try {
                File dir = new File(DIR);
                if (!dir.exists() && !dir.mkdirs()) {
                    lastError = "cannot create " + DIR;
                    running = false;
                    return false;
                }
                copyAsset(ASSET_BIN, new File(TMP));
                copyAsset(ASSET_EVENTS, new File(EVENTS));
                // [0.9.0-rc.14] 合并自定义追加清单（逗号/空白分隔 ID）到 events351.txt，并集去重；原文 raw.someip.<evt> 已由 ActiveLink 透传
                try {
                    String custom = Sh.readTextFile(EVENTS_CUSTOM);
                    if (custom != null && !custom.trim().isEmpty()) {
                        String baseText = Sh.readTextFile(EVENTS);
                        java.util.TreeSet<Integer> ids = new java.util.TreeSet<Integer>();
                        for (String t : (baseText + "," + custom).split("[,\\s]+")) {
                            if (t == null) continue; t = t.trim(); if (t.isEmpty()) continue;
                            try { ids.add(Integer.parseInt(t)); } catch (Throwable ignored) { }
                        }
                        StringBuilder sb = new StringBuilder(); for (Integer id : ids) { if (sb.length() > 0) sb.append(','); sb.append(id); }
                        java.io.FileOutputStream fo = new java.io.FileOutputStream(EVENTS); fo.write(sb.toString().getBytes("UTF-8")); fo.close();
                        Log.i(TAG, "订阅清单合并: base + custom => " + ids.size() + " events");
                    }
                } catch (Throwable t) { Log.w(TAG, "events_custom merge failed: " + t); }
                String cmd = "mkdir -p /dev/leaplibs ; "
                        + "ln -sf /system/lib64/libc++.so /dev/leaplibs/libc++_shared.so ; "
                        + "cp " + TMP + " " + BIN + " && chmod 755 " + BIN + " ; "
                        + "rm -f " + PIDFILE + " /dev/leap_link.log ; "
                        + "LD_LIBRARY_PATH=/dev/leaplibs:/system/lib64:/vendor/lib64 setsid "
                        + BIN + " " + APP_NAME + " " + LOG + " "
                        + CAN_SVC + " " + CAN_INST + " " + CAN_GROUP + " 0 " + EVENTS
                        + " 127.0.0.1 " + feedPort + " </dev/null >/dev/null 2>&1 & "
                        + "echo __LINK_PID__=$! > " + PIDFILE + " ; sleep 1 ; cat " + PIDFILE;
                Log.i(TAG, "启动 leap_link (feedPort=" + feedPort + ") ...");
                Sh.Result r = Sh.run(cmd, 65000);
                String out = r == null || r.out == null ? "" : r.out;
                String err = r == null || r.err == null ? "" : r.err;
                Matcher m = PID_RE.matcher(out);
                if (m.find()) {
                    try { pid = Integer.parseInt(m.group(1)); } catch (Throwable ignored) { pid = 0; }
                }
                boolean connectedNow = isConnected();
                if (pid > 0 || connectedNow) {
                    running = true;
                    lastStartedAt = System.currentTimeMillis();
                    if (pid <= 0) lastError = "connected but pid missing";
                    Log.i(TAG, "leap_link 已启动 pid=" + pid + " connected=" + connectedNow
                            + " exit=" + (r == null ? -1 : r.exit)
                            + " out=" + limit(out, 200));
                    return true;
                }
                running = false;
                lastError = "start failed exit=" + (r == null ? -1 : r.exit)
                        + " out=" + limit(out, 160) + " err=" + limit(err, 160);
                Log.w(TAG, lastError);
                return false;
            } catch (Throwable t) {
                running = false;
                lastError = String.valueOf(t);
                Log.w(TAG, "启动失败: " + t);
                return false;
            } finally {
                starting = false;
            }
        }
    }

    /** 同步停止 daemon 并清理 /dev/leap_link 与 pid（保留 /sdcard 资产以便下次快速启动）。 */
    public boolean stopSync() {
        synchronized (startLock) {
            try {
                String cmd = "if [ -f " + PIDFILE + " ]; then kill $(cat " + PIDFILE + ") 2>/dev/null ; fi ; "
                        + "sleep 1 ; killall leap_link 2>/dev/null ; "
                        + "rm -f " + BIN + " " + PIDFILE + " " + DIR + "/leap_link.pid " + DIR + "/leap_link_daemon.log 2>/dev/null ; "
                        + "echo __LINK_STOPPED__";
                Sh.Result r = Sh.run(cmd, 60000);
                boolean ok = r != null && r.exit == 0;
                running = false;
                pid = 0;
                if (!ok) lastError = "stop exit=" + (r == null ? -1 : r.exit);
                Log.i(TAG, "stopSync ok=" + ok + " exit=" + (r == null ? -1 : r.exit));
                return ok;
            } catch (Throwable t) {
                lastError = String.valueOf(t);
                return false;
            }
        }
    }

    public String statusJson() {
        ActiveLinkFeedServer f = feed;
        long active = f == null ? 0 : f.getActiveConnections();
        long lines = f == null ? 0 : f.getLines();
        long conns = f == null ? 0 : f.getConnections();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"success\":true")
                .append(",\"running\":").append(running)
                .append(",\"connected\":").append(active > 0)
                .append(",\"starting\":").append(starting)
                .append(",\"pid\":").append(pid)
                .append(",\"feedPort\":").append(feedPort)
                .append(",\"activeConnections\":").append(active)
                .append(",\"connections\":").append(conns)
                .append(",\"lines\":").append(lines)
                .append(",\"lastStartAttemptAt\":").append(lastStartAttemptAt)
                .append(",\"lastStartedAt\":").append(lastStartedAt)
                .append(",\"lastError\":\"").append(esc(lastError)).append("\"}")
                ;
        return sb.toString();
    }

    private void copyAsset(String assetName, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream is = appCtx.getAssets().open(assetName);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
        }
        Log.i(TAG, "asset " + assetName + " -> " + dst.getAbsolutePath() + " (" + dst.length() + " B)");
    }

    private static String limit(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }
}
