package com.c11.cartool.dashboard;

import android.content.Context;
import android.net.Uri;

import com.c11.base.BaseClient;

import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 仪表盘让位/清空原生 SOME/IP 指令：
 * <ul>
 *   <li>1004（实验）：原装爱奇艺身份 iqiyi_pub / service=36913 / instance=36914 / group=36897；
 *       原装 Java 走 addPubUdp(reliability=1)，当前 native=1 helper 只有 TCP/RELIABLE，不能等价复现 UDP 路线。</li>
 *   <li>1005（稳定 fallback）：meditation_pub / service=36935 / instance=36936 / group=37168。</li>
 * </ul>
 * 设置对应配置 event=1004|1005 value=1 启动；value=0 恢复原仪表。
 * 退出 DashboardActivity / 停止投屏时自动把 1004=0、1005=0 归零（一次）。
 */
public final class DashHandoff {
    public interface Callback { void done(boolean ok, String detail); }

    private static final AtomicBoolean RESTORING = new AtomicBoolean(false);
    private static volatile String lastDetail = "";

    private DashHandoff() { }

    public static String url(String evt, String value) {
        if ("1004".equals(evt)) {
            return "/api/someip?native=1&service=36913&instance=36914&group=36897&app=iqiyi_pub&prestop="
                    + enc("com.leapmotor.iqiyi") + "&event=1004&value=" + value;
        }
        return "/api/someip?native=1&service=36935&instance=36936&group=37168&app=meditation_pub&prestop="
                + enc("com.leapmotor.meditation") + "&event=" + evt + "&value=" + value;
    }

    private static String enc(String s) {
        try { return Uri.encode(s == null ? "" : s, "UTF-8"); } catch (Throwable t) { return s == null ? "" : s; }
    }

    public static void resetRestoreGate() { RESTORING.set(false); }
    public static String lastDetail() { return lastDetail; }

    /** 发送单条 event=1004/1005 value=1|0（后台线程，回调主线程/调用方自行切）。 */
    public static void sendAsync(final Context ctx, final String evt, final String value, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() { @Override public void run() {
            boolean ok = false; String detail = "";
            try {
                String body = BaseClient.getApi(url(evt, value), 60000);
                if (body == null) detail = "无响应";
                else {
                    try {
                        JSONObject o = new JSONObject(body);
                        ok = o.optBoolean("success", false);
                        detail = "通道=" + o.optString("channel", o.optString("via", o.optString("mode", "?"))) + " · " + squash(body, 140);
                    } catch (Throwable t) { detail = squash(body, 140); }
                }
            } catch (Throwable t) { detail = "异常: " + t; }
            if (cb != null) cb.done(ok, detail);
        }}, "dash-handoff-" + evt + "-" + value).start();
    }

    /** 恢复原仪表：1004=0 且 1005=0；多次调用只真正发一次（直到 resetRestoreGate）。 */
    public static void restoreOnceAsync(final Context ctx, final Callback cb) {
        // 并发重入并不代表本次已确认恢复；绝不能回报成功。归还调用方“未确认”，由正在进行的恢复负责最终结果。
        if (!RESTORING.compareAndSet(false, true)) { if (cb != null) cb.done(false, "恢复已在进行中，本次调用未执行、结果未确认"); return; }
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() { @Override public void run() {
            boolean okAll = true; StringBuilder detail = new StringBuilder();
            try {
                for (String evt : new String[]{"1004", "1005"}) {
                    boolean ok = false; String d = "";
                    try {
                        String body = BaseClient.getApi(url(evt, "0"), 60000);
                        if (body != null) {
                            try { JSONObject o = new JSONObject(body); ok = o.optBoolean("success", false); d = squash(body, 90); }
                            catch (Throwable t) { d = squash(body, 90); }
                        } else d = "无响应";
                    } catch (Throwable t) { d = "异常: " + t; }
                    if (!ok) okAll = false;
                    detail.append(evt).append("=0 ").append(ok ? "✓" : "✕").append("（").append(d).append("） ");
                }
            } finally { RESTORING.set(false); }
            lastDetail = detail.toString().trim();
            if (cb != null) cb.done(okAll, lastDetail);
        }}, "dash-restore-all").start();
    }

    private static String squash(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ");
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
