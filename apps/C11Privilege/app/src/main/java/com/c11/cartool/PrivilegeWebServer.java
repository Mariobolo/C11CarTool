package com.c11.cartool;

import com.c11.cartool.vehicle.SystemSdkBridge;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * C11Privilege 授权底座 —— HTTP 服务（[v0.1.0]）
 *
 * <h3>职责（按 C11Suite/README.md 规划）</h3>
 * <p>本服务是【权限底座的唯一入口】，只暴露权限相关端点：</p>
 * <ul>
 *   <li>{@code /api/logserver?op=open|close|cycle}  —— 启停 leap_logcat (uid0)</li>
 *   <li>{@code /api/leap-bridge?sync=|svc=&desc=&code=&args=} —— leapmotor 域 Binder 调用</li>
 *   <li>{@code /api/df-probe}  —— DF 页缓存写前提验证（SPI/Socket/Transform）</li>
 *   <li>{@code /api/info}      —— 底座自身信息</li>
 * </ul>
 *
 * <h3>★ 设计原则</h3>
 * <ol>
 *   <li>端口固定 <b>8092</b>（规划文档第四节：主 8082 / Dvr 8090 / Media 8091 / Privilege 8092）</li>
 *   <li>与 C11CarTool 完全解耦：功能应用通过 HTTP 调用本底座，不直接嵌权限代码</li>
 *   <li>内部接口（全权限）vs 车友公开接口（只读）用 UID 白名单区分 —— 待实现</li>
 *   <li>★ 不写开机自启（用户红线）</li>
 * </ol>
 */
public final class PrivilegeWebServer {

    private static final String TAG = "PrivWeb";

    /** 规划固定端口 */
    public static final int PORT = 8092;

    // [v0.7.0] token 由 AuthToken 管理（每次启动随机生成）

    private final android.content.Context appCtx;
    private final ServerSocket serverSocket;
    private final Thread serverThread;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public PrivilegeWebServer(android.content.Context ctx) throws Exception {
        this.appCtx = ctx;
        ServerSocket ss = null;
        Exception last = null;
        // 8092 被占用时小幅递增（但优先用规划端口）
        for (int i = 0; i < 8; i++) {
            try {
                ss = new ServerSocket(PORT + i);
                Logger.ok(TAG, "权限底座 HTTP 已启动，端口 " + (PORT + i));
                break;
            } catch (Exception e) {
                last = e;
            }
        }
        if (ss == null) {
            throw last != null ? last : new Exception("无法绑定端口");
        }
        this.serverSocket = ss;
        this.serverThread = new Thread(this::loop, "priv-web");
        this.serverThread.start();
    }

    private void loop() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                Socket c = serverSocket.accept();
                new Thread(() -> handle(c), "priv-client").start();
            } catch (Exception e) {
                if (running.get()) {
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                }
            }
        }
    }

    private void handle(Socket c) {
        try (Socket sock = c;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];

            // ★ [v0.7.0] 不拦截，只记录（用户决策：信任车友，不限制）
            String tk = param(path, "t");
            AuthToken.verify(tk);   // 内部只记日志，始终放行
            long reqStart = System.currentTimeMillis();
            String apiName = apiOf(path);

            String body;
            if (path.startsWith("/api/logserver")) {
                body = handleLogServer(path);
            } else if (path.startsWith("/api/leap-bridge")) {
                body = handleLeapBridge(path);
            } else if (path.startsWith("/api/df-probe")) {
                body = handleDfProbe();
            } else if (path.startsWith("/api/df-run")) {
                body = handleDfRun(path);
            } else if (path.startsWith("/api/fuse")) {
                body = handleFuse(path);
            } else if (path.startsWith("/api/exec")) {
                body = handleExec(path);
            } else if (path.startsWith("/api/adb-tn")) {
                body = handleAdbTn(path);
            } else if (path.startsWith("/api/grant")) {
                body = handleGrant(path);
            } else if (path.startsWith("/api/vehicle")) {
                body = handleVehicle(path);
            } else if (path.startsWith("/api/someip")) {
                body = handleSomeIp(path);
            } else if (path.startsWith("/api/info")) {
                body = "{\"success\":true,\"app\":\"C11Privilege\",\"pid\":"
                        + android.os.Process.myPid() + ",\"port\":"
                        + serverSocket.getLocalPort()
                        + ",\"auth\":" + AuthToken.statusJson(appCtx)
                        + ",\"channels\":" + Sh.channelsJson() + "}";
            } else {
                send(sock, 404, "{\"success\":false,\"error\":\"not found\"}");
                return;
            }
            // ★ 审计日志：记录每次调用
            try {
                Logger.info("Audit", apiName + " " + (System.currentTimeMillis() - reqStart)
                        + "ms " + (tk == null ? "(no-token)" : "(token)")
                        + " -> " + (body != null && body.contains("\"success\":false")
                            ? "FAIL" : "OK"));
            } catch (Throwable ignored) { }

            send(sock, 200, body);
        } catch (Throwable ignored) {
        }
    }

    /**
     * [v0.7.0 P2-1] 鉴权校验。
     *
     * <p>token 由 {@link AuthToken} 管理：每次启动随机生成，写入私有文件。
     * 内部应用读文件获取；debug 版仍接受 {@code c11debug} 便于调试。</p>
     */
    /** 提取接口名（供审计） */
    private static String apiOf(String path) {
        int i = path.indexOf('?');
        return i < 0 ? path : path.substring(0, i);
    }

    private boolean isTokenValid(String path) {
        int i = path.indexOf("t=");
        if (i < 0) return false;
        String v = path.substring(i + 2);
        int amp = v.indexOf('&');
        if (amp >= 0) v = v.substring(0, amp);
        try {
            v = java.net.URLDecoder.decode(v, "UTF-8");
        } catch (Throwable ignored) { }
        return AuthToken.verify(v);
    }

    private static String param(String path, String key) {
        int i = path.indexOf(key + "=");
        if (i < 0) return null;
        String v = path.substring(i + key.length() + 1);
        int amp = v.indexOf('&');
        if (amp >= 0) v = v.substring(0, amp);
        return v;
    }

    private String handleLogServer(String path) {
        String op = param(path, "op");
        if (op == null) op = "cycle";
        StringBuilder sb = new StringBuilder("{\"success\":true,\"op\":\"").append(esc(op)).append("\"");
        try {
            String before = Sh.runDirect("getprop persist.sys.leap.logcat").out.trim();
            sb.append(",\"before\":\"").append(esc(before)).append("\"");
            if ("close".equals(op) || "cycle".equals(op)) {
                sb.append(",\"closeOk\":").append(
                        com.c11.cartool.vehicle.SystemSdkBridge.closeLogServer().ok);
                Thread.sleep(2500);
            }
            if ("open".equals(op) || "cycle".equals(op)) {
                sb.append(",\"openOk\":").append(
                        com.c11.cartool.vehicle.SystemSdkBridge.openLogServer().ok);
                Thread.sleep(2500);
            }
            String after = Sh.runDirect("getprop persist.sys.leap.logcat").out.trim();
            String svc = Sh.runDirect("getprop init.svc.leap_logcat").out.trim();
            String ps = Sh.runDirect("ps -A | grep leap_logcat | head -2").out.trim();
            sb.append(",\"after\":\"").append(esc(after)).append("\"");
            sb.append(",\"svc\":\"").append(esc(svc)).append("\"");
            sb.append(",\"ps\":\"").append(esc(ps)).append("\"");
        } catch (Throwable t) {
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    private String handleLeapBridge(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        try {
            String sync = param(path, "sync");
            if (sync != null && !sync.isEmpty()) {
                sb.append(",\"sync\":\"").append(esc(LeapmotorBridge.callSyncLog(sync))).append("\"");
            }
            String svc = param(path, "svc");
            String desc = param(path, "desc");
            String codeS = param(path, "code");
            if (svc != null && desc != null) {
                int code = 1;
                try { if (codeS != null) code = Integer.parseInt(codeS); } catch (Throwable ignored) { }
                int[] args = null;
                String argsS = param(path, "args");
                if (argsS != null && !argsS.isEmpty()) {
                    String[] ps = argsS.split(",");
                    args = new int[ps.length];
                    for (int k = 0; k < ps.length; k++) {
                        try { args[k] = Integer.parseInt(ps[k].trim()); } catch (Throwable ignored) { }
                    }
                }
                sb.append(",\"tx\":\"")
                  .append(esc(LeapmotorBridge.callTransact(svc, desc, code, args)))
                  .append("\"");
            }
            String[] rel = LeapmotorBridge.listRelatedServices();
            sb.append(",\"services\":[");
            for (int k = 0; k < rel.length; k++) {
                if (k > 0) sb.append(",");
                sb.append("\"").append(esc(rel[k])).append("\"");
            }
            sb.append("]");
        } catch (Throwable t) {
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    /**
     * [v0.4.0] 完整 DF 流程：建 IpSec → 调 dfx。
     *
     * <p>⚠ 当前实现里 transform 建立后即关闭（用于验证参数可用性），
     * 真正利用时需要保持 transform 活跃。此端点先验证参数链路。</p>
     */
    /**
     * 熔断状态查询 / 重置（[v0.5.1]）。
     *
     * <pre>
     *   GET /api/fuse                 查看状态
     *   GET /api/fuse?reset=1         解除熔断（危险，需确认）
     *   GET /api/fuse?canrun=1        检查是否允许开机自动执行
     * </pre>
     */
    /**
     * [v0.9.0] 自动授权端点 —— 功能应用无需用户手工操作即可获得所需权限。
     *
     * <p>用法：
     * <pre>
     *   /api/grant?pkg=com.c11.media&what=nl,overlay,secure
     * </pre>
     * what（逗号分隔，省略=全部）：
     * <ul>
     *   <li><b>nl</b>      —— 通知监听 cmd notification allow_listener</li>
     *   <li><b>overlay</b> —— 悬浮窗 appops set ... SYSTEM_ALERT_WINDOW allow</li>
     *   <li><b>secure</b>  —— WRITE_SECURE_SETTINGS pm grant</li>
     * </ul>
     *
     * <p>这些命令需要 shell(uid=2000)+，local 通道做不到，
     * 因此强制走 ADB 通道；不可用时如实返回失败，不假装成功。
     */
    private String handleGrant(String path) {
        try {
            String pkg = param(path, "pkg");
            if (pkg == null || pkg.isEmpty()) {
                return "{\"success\":false,\"error\":\"缺少 pkg 参数\",\"code\":1101}";
            }
            if (!pkg.matches("[A-Za-z0-9_.]+")) {
                return "{\"success\":false,\"error\":\"pkg 非法\",\"code\":1102}";
            }

            String what = param(path, "what");
            if (what == null || what.isEmpty()) what = "nl,overlay,secure";
            boolean doNl = what.contains("nl");
            boolean doOverlay = what.contains("overlay");
            boolean doSecure = what.contains("secure");

            StringBuilder results = new StringBuilder("[");
            boolean first = true;
            int okCount = 0;
            int total = 0;

            if (doNl) {
                total++;
                String comp = findNlService(pkg);
                if (comp == null) {
                    results.append(first ? "" : ",");
                    first = false;
                    results.append("{\"what\":\"nl\",\"ok\":false,\"err\":\"未找到 NotificationListenerService 组件\"}");
                } else {
                    Sh.Result r = Sh.run("cmd notification allow_listener " + comp, 15000, true);
                    boolean ok = r.exit == 0;
                    if (ok) okCount++;
                    results.append(first ? "" : ",");
                    first = false;
                    results.append("{\"what\":\"nl\",\"ok\":").append(ok)
                           .append(",\"comp\":\"").append(esc(comp)).append("\"")
                           .append(",\"exit\":").append(r.exit)
                           .append(",\"out\":\"").append(esc(r.out)).append("\"")
                           .append(",\"err\":\"").append(esc(r.err)).append("\"}");
                }
            }

            if (doOverlay) {
                total++;
                Sh.Result r = Sh.run("appops set " + pkg + " SYSTEM_ALERT_WINDOW allow", 15000, true);
                boolean ok = r.exit == 0;
                if (ok) okCount++;
                results.append(first ? "" : ",");
                first = false;
                results.append("{\"what\":\"overlay\",\"ok\":").append(ok)
                       .append(",\"exit\":").append(r.exit)
                       .append(",\"err\":\"").append(esc(r.err)).append("\"}");
            }

            if (doSecure) {
                total++;
                Sh.Result r = Sh.run("pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS", 15000, true);
                boolean ok = r.exit == 0;
                if (ok) okCount++;
                results.append(first ? "" : ",");
                first = false;
                results.append("{\"what\":\"secure\",\"ok\":").append(ok)
                       .append(",\"exit\":").append(r.exit)
                       .append(",\"err\":\"").append(esc(r.err)).append("\"}");
            }

            results.append("]");
            Logger.info("PrivWeb", "grant " + pkg + " ok=" + okCount + "/" + total);
            return "{\"success\":true,\"pkg\":\"" + esc(pkg) + "\""
                    + ",\"okCount\":" + okCount
                    + ",\"total\":" + total
                    + ",\"results\":" + results
                    + ",\"channel\":\"adb-forced\"}";
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\",\"code\":1199}";
        }
    }

    /** 查某个包里的 NotificationListenerService 组件名（pkg/类全名），失败返回 null。 */
    private String findNlService(String pkg) {
        try {
            Sh.Result r = Sh.run("dumpsys package " + pkg, 10000, true);
            if (r.exit != 0 || r.out == null) return null;
            String[] ls = r.out.split("\n");
            String cur = null;
            for (String raw : ls) {
                String line = raw.trim();
                int at = line.indexOf(pkg + "/");
                if (at >= 0) {
                    String tail = line.substring(at);
                    int sp = tail.indexOf(' ');
                    String comp = (sp > 0) ? tail.substring(0, sp) : tail;
                    comp = comp.replace("}", "").trim();
                    cur = normalizeComp(pkg, comp);
                } else if (cur != null && line.startsWith("IntentFilter")
                        || line.contains("android.service.notification.NotificationListenerService")) {
                    if (line.contains("android.service.notification.NotificationListenerService")) {
                        return cur;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** com.pkg/.Svc -> com.pkg/com.pkg.Svc */
    private String normalizeComp(String pkg, String comp) {
        if (comp == null) return null;
        int slash = comp.indexOf('/');
        if (slash < 0) return comp;
        String p = comp.substring(0, slash);
        String c = comp.substring(slash + 1);
        if (c.startsWith(".")) c = p + c;
        return p + "/" + c;
    }

    /**
     * [v0.6.0 P0-2] 通用命令执行。
     *
     * <pre>
     *   GET /api/exec?t=&lt;token&gt;&amp;cmd=&lt;urlencoded命令&gt;[&amp;timeout=10000][&amp;adb=1]
     * </pre>
     *
     * <p>★ 设计取舍（用户决定：对车友开放完整权限）：</p>
     * <ul>
     *   <li><b>不做命令白名单</b>（易误伤，且车友是技术用户）</li>
     *   <li>记录审计日志（谁调了什么、耗时、结果）</li>
     *   <li>危险命令（reboot/rm -rf/格式化）标记 {@code dangerous:true} 并记警告</li>
     *   <li>返回 {@code channel} 字段，让调用方知道实际用的哪条通道</li>
     * </ul>
     */
    private String handleExec(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        try {
            String cmd = paramDecoded(path, "cmd");
            if (cmd == null || cmd.isEmpty()) {
                return "{\"success\":false,\"error\":\"缺少 cmd 参数\",\"code\":1005}";
            }

            long timeout = 15000;
            String tS = param(path, "timeout");
            if (tS != null) {
                try { timeout = Long.parseLong(tS); } catch (Throwable ignored) { }
            }
            if (timeout <= 0 || timeout > 300000) timeout = 30000;   // 上限 5 分钟

            boolean forceAdb = "1".equals(param(path, "adb"));

            // ★ 危险命令检测
            boolean dangerous = isDangerous(cmd);
            sb.append(",\"dangerous\":").append(dangerous);
            if (dangerous) {
                Logger.warn("PrivWeb", "★★ 危险命令调用: " + cmd);
            }

            // 执行
            Sh.Result r = Sh.run(cmd, timeout, forceAdb);

            sb.append(",\"exit\":").append(r.exit);
            sb.append(",\"out\":\"").append(esc(r.out)).append("\"");
            sb.append(",\"err\":\"").append(esc(r.err)).append("\"");
            sb.append(",\"durationMs\":").append(r.durationMs);
            sb.append(",\"timeout\":").append(r.timeout);
            sb.append(",\"channel\":\"").append(esc(r.channel)).append("\"");
            sb.append(",\"ok\":").append(r.ok());

            // 审计日志
            Logger.info("Audit", "exec[" + r.channel + "] " + r.exit + " "
                    + (r.durationMs) + "ms | " + truncate(cmd, 200));
        } catch (Throwable t) {
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    /**
     * 危险命令检测（只标记，不拦截）。
     *
     * <p>用户决定对车友开放完整权限，所以不拦截，但要让调用方和日志知道。</p>
     */
    private static boolean isDangerous(String cmd) {
        String l = cmd.toLowerCase();
        String[] danger = {
                "reboot", "recovery", "powerctl", "shutdown",
                "rm -rf", "mkfs", "dd if=", "format",
                "factory", "wipe", "reconvery",
                "setenforce 0", "insmod", "rmmod",
                "mount -o rw", "/dev/block"
        };
        for (String d : danger) {
            if (l.contains(d)) return true;
        }
        return false;
    }

    /** URL 解码的参数读取 */
    private static String paramDecoded(String path, String key) {
        String raw = param(path, key);
        if (raw == null) return null;
        try {
            return java.net.URLDecoder.decode(raw, "UTF-8");
        } catch (Throwable t) {
            return raw;
        }
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }

    /**
     * [v0.8.0] tananaev/adblib 实验通道测试。
     *
     * <pre>
     *   /api/adb-tn              查看状态
     *   /api/adb-tn?op=connect   连接
     *   /api/adb-tn?exec=id      执行命令
     *   /api/adb-tn?op=disconnect
     * </pre>
     */
    private String handleAdbTn(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        try {
            String op = param(path, "op");
            String exec = paramDecoded(path, "exec");

            if (exec != null && !exec.isEmpty()) {
                sb.append(",\"result\":\"").append(esc(
                        AdbTananaevChannel.execOnce(appCtx, exec, 15000))).append("\"");
            } else if ("connect".equals(op)) {
                sb.append(",\"result\":\"").append(esc(
                        AdbTananaevChannel.connect(appCtx, "127.0.0.1", 5555, 20000))).append("\"");
            } else if ("disconnect".equals(op)) {
                sb.append(",\"result\":\"").append(esc(
                        AdbTananaevChannel.disconnect())).append("\"");
            }
            sb.append(",\"status\":").append(AdbTananaevChannel.status());
        } catch (Throwable t) {
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    private String handleFuse(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        try {
            if ("1".equals(param(path, "reset"))) {
                sb.append(",\"reset\":\"").append(
                        esc(com.c11.cartool.SafetyFuse.reset(appCtx))).append("\"");
            }
            sb.append(",\"status\":\"").append(
                    esc(com.c11.cartool.SafetyFuse.status(appCtx))).append("\"");
            String canRun = com.c11.cartool.SafetyFuse.checkCanRun(appCtx);
            sb.append(",\"canRun\":").append(canRun == null);
            if (canRun != null) {
                sb.append(",\"reason\":\"").append(esc(canRun)).append("\"");
            }
        } catch (Throwable t) {
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    /**
     * [v0.1.2] 车辆信息 API —— 把 SystemSdkBridge 已封装的方法暴露给车友。
     *
     * 用法：
     *   /api/vehicle                  → 列出所有可用方法
     *   /api/vehicle?get=vin          → 读 VIN
     *   /api/vehicle?get=model        → 读车型
     *   /api/vehicle?get=location     → 读位置
     *   /api/vehicle?get=address      → 读地址
     *   /api/vehicle?get=audio        → 读音频配置
     *   /api/vehicle?get=hwaudio      → 读硬件音频配置
     *   /api/vehicle?get=vmoslist     → VMOS 白名单
     *   /api/vehicle?get=logenable    → 日志开关状态
     *   /api/vehicle?get=ktvplaying   → KTV 播放状态
     *   /api/vehicle?set=location&value=xxx → 写位置
     *   /api/vehicle?set=address&value=xxx  → 写地址
     *   /api/vehicle?op=logopen|logclose|ktvopen|ktvclose
     */
    private String handleVehicle(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");

        // 无参数 → 列出所有方法（自描述）
        String get = param(path, "get");
        String set = param(path, "set");
        String op  = param(path, "op");
        String val = paramDecoded(path, "value");

        if (get == null && set == null && op == null) {
            sb.append(",\"methods\":[")
              .append("\"vin\",\"model\",\"location\",\"address\",")
              .append("\"audio\",\"hwaudio\",\"vmoslist\",")
              .append("\"logenable\",\"ktvplaying\"]")
              .append(",\"setters\":[\"location\",\"address\"]")
              .append(",\"ops\":[\"logopen\",\"logclose\",\"ktvopen\",\"ktvclose\"]")
              .append(",\"service\":\"system_sdk_service\"");
            return sb.append(",\"hint\":\"用 ?get=<方法名> 或 ?set=<名>&value=<值>\"}").toString();
        }

        com.c11.cartool.vehicle.SystemSdkBridge.Result r = null;
        String name = null;

        try {
            if (get != null) {
                name = get;
                switch (get) {
                    case "vin":        r = SystemSdkBridge.getVinCode(); break;
                    case "model":      r = SystemSdkBridge.getCarModel(); break;
                    case "location":   r = SystemSdkBridge.getLocation(); break;
                    case "address":    r = SystemSdkBridge.getAddress(); break;
                    case "audio":      r = SystemSdkBridge.getAudioConfig(); break;
                    case "hwaudio":    r = SystemSdkBridge.getHardwareAudioConfig(); break;
                    case "vmoslist":   r = SystemSdkBridge.getVmosWhiteAppList(); break;
                    case "logenable":  r = SystemSdkBridge.isLogEnable(); break;
                    case "ktvplaying": r = SystemSdkBridge.isKtvPlaying(); break;
                    default:
                        return "{\"success\":false,\"error\":\"未知 get 方法: "
                                + esc(get) + "\",\"code\":1501}";
                }
            } else if (set != null) {
                name = set;
                if (val == null) {
                    return "{\"success\":false,\"error\":\"set 需要 value 参数\",\"code\":1502}";
                }
                switch (set) {
                    case "location": r = SystemSdkBridge.setLocation(val); break;
                    case "address":  r = SystemSdkBridge.setAddress(val); break;
                    default:
                        return "{\"success\":false,\"error\":\"未知 set 方法: "
                                + esc(set) + "\",\"code\":1503}";
                }
            } else if (op != null) {
                name = op;
                switch (op) {
                    case "logopen":  r = SystemSdkBridge.openLogServer(); break;
                    case "logclose": r = SystemSdkBridge.closeLogServer(); break;
                    case "ktvopen":  r = SystemSdkBridge.openKtvPlay(); break;
                    case "ktvclose": r = SystemSdkBridge.closeKtvPlay(); break;
                    default:
                        return "{\"success\":false,\"error\":\"未知 op: "
                                + esc(op) + "\",\"code\":1504}";
                }
            }
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                    + "\",\"code\":1505}";
        }

        if (r == null) {
            return "{\"success\":false,\"error\":\"无结果\",\"code\":1506}";
        }
        sb.append(",\"method\":\"").append(esc(name)).append("\"");
        sb.append(",\"ok\":").append(r.ok);
        if (r.hasStr()) {
            sb.append(",\"value\":\"").append(esc(r.strVal)).append("\"");
        } else if (r.ok && (get == null || "model".equals(get)
                || "audio".equals(get) || "hwaudio".equals(get))) {
            sb.append(",\"value\":").append(r.intVal);
        } else if (r.ok) {
            sb.append(",\"value\":").append(r.boolVal);
        }
        if (r.error != null) {
            sb.append(",\"error\":\"").append(esc(r.error)).append("\"");
        }
        if (!SystemSdkBridge.isAvailable()) {
            sb.append(",\"warning\":\"system_sdk_service 不可用\"");
        }
        return sb.append("}").toString();
    }

    /**
     * [v0.1.2] SOME/IP CAN 信号采样 API。
     *
     * <h3>为什么是"采样"</h3>
     * 常态常驻需 nohup，通过命令泵启动会失败（子进程被清理）。
     * 采样模式：每次启动 c11someip -t N 秒收集信号后退出，
     * CAN 信号周期广播，8 秒足够抓全一轮。
     *
     * <h3>用法</h3>
     * <pre>
     *   /api/someip                      → 说明 + 已知服务
     *   /api/someip?collect=8            → 采样 CAN 信号 8 秒
     *   /api/someip?wheel=10             → 采样方向盘事件 10 秒
     *   /api/someip?raw=1&collect=8      → 返回原始文本
     *   /api/someip?deploy=1             → 只部署资源不采样
     * </pre>
     *
     * <h3>返回</h3>
     * <pre>
     * {"success":true,"seconds":8,"count":12,
     *  "signals":{"8101":"0","8102":"1",...}}
     * </pre>
     */
    private String handleSomeIp(String path) {
        try {
            String deploy = param(path, "deploy");
            String raw = param(path, "raw");
            String collectS = param(path, "collect");
            String wheelS = param(path, "wheel");

            // ---- 发布（publish）—— 发 SOME/IP 事件给仪表盘 ----
            String pub = param(path, "publish");     // 1004 / 1005 / custom
            String evtS = param(path, "event");      // 自定义 eventId
            String svcS = param(path, "service");    // 自定义 serviceId
            String valueS = param(path, "value");    // payload
            String cntS = param(path, "count");      // 重复次数

            // 无参 → 自描述
            if (deploy == null && collectS == null && wheelS == null
                    && pub == null && evtS == null) {
                return "{\"success\":true,\"endpoint\":\"/api/someip\","
                        + "\"capabilities\":[\"publish（发事件）\",\"collect（采样）\"],"
                        + "\"publish_params\":{"
                        + "\"publish\":\"1004=三屏撤遮罩 | 1005=仪表盘清空/全屏\","
                        + "\"value\":\"payload，默认 1\","
                        + "\"count\":\"重复次数，默认 3\"},"
                        + "\"custom_params\":{"
                        + "\"service\":\"自定义 serviceId\","
                        + "\"event\":\"自定义 eventId\","
                        + "\"value\":\"payload\"},"
                        + "\"collect_params\":{"
                        + "\"collect\":\"采样CAN信号，值=秒数\","
                        + "\"wheel\":\"采样方向盘事件，值=秒数\","
                        + "\"raw\":\"1=返回原始文本\"},"
                        + "\"known_events\":{"
                        + "\"1004\":\"三屏/撤遮罩 (svc 36913)\","
                        + "\"1005\":\"仪表盘清空/全屏 (svc 36913)\","
                        + "\"1090\":\"高德渲染完成 (svc 32785)\"},"
                        + "\"note\":\"publish 不需要 root，直接 UDP 发\"}";
            }

            // 发布
            if (pub != null || evtS != null) {
                int evt, svc;
                if ("1004".equals(pub)) {
                    evt = com.c11.cartool.someip.SomeIpPublisher.EVT_1004;
                    svc = com.c11.cartool.someip.SomeIpPublisher.SVC_THREE_SCREEN;
                } else if ("1005".equals(pub)) {
                    evt = com.c11.cartool.someip.SomeIpPublisher.EVT_1005;
                    svc = com.c11.cartool.someip.SomeIpPublisher.SVC_THREE_SCREEN;
                } else if ("1090".equals(pub)) {
                    evt = com.c11.cartool.someip.SomeIpPublisher.EVT_1090;
                    svc = com.c11.cartool.someip.SomeIpPublisher.SVC_GAODE;
                } else {
                    evt = evtS != null ? Integer.parseInt(evtS.trim()) : 1005;
                    svc = svcS != null ? Integer.parseInt(svcS.trim())
                            : com.c11.cartool.someip.SomeIpPublisher.SVC_THREE_SCREEN;
                }
                String val = (valueS != null && !valueS.isEmpty()) ? valueS : "1";
                int cnt = 3;
                if (cntS != null) {
                    try { cnt = Integer.parseInt(cntS.trim()); } catch (Throwable ignored) { }
                }
                int sent = com.c11.cartool.someip.SomeIpPublisher
                        .publish(svc, evt, val, cnt);
                return "{\"success\":" + (sent > 0) + ",\"action\":\"publish\","
                        + "\"service\":" + svc + ",\"event\":" + evt
                        + ",\"value\":\"" + esc(val) + "\",\"count\":" + cnt
                        + ",\"sentCount\":" + sent + "}";
            }

            // 只部署
            if ("1".equals(deploy)) {
                boolean ok = com.c11.cartool.someip.SomeIpSampler.ensureDeployed(appCtx);
                return "{\"success\":" + ok + ",\"action\":\"deploy\","
                        + "\"dir\":\"" + com.c11.cartool.someip.SomeIpSampler.DIR + "\"}";
            }

            // 采样
            int seconds = 8;
            boolean isWheel = false;
            if (collectS != null) {
                try { seconds = Integer.parseInt(collectS.trim()); } catch (Throwable ignored) { }
            } else if (wheelS != null) {
                isWheel = true;
                try { seconds = Integer.parseInt(wheelS.trim()); } catch (Throwable ignored) { }
            }
            if (seconds < 3) seconds = 3;
            if (seconds > 60) seconds = 60;   // 上限 60 秒（pump 通道慢）

            java.util.Map<Integer, String> result = isWheel
                    ? com.c11.cartool.someip.SomeIpSampler.sampleWheel(appCtx, seconds)
                    : com.c11.cartool.someip.SomeIpSampler.sampleCan(appCtx, seconds);

            StringBuilder sb = new StringBuilder("{\"success\":true");
            sb.append(",\"mode\":\"").append(isWheel ? "wheel" : "can").append("\"");
            sb.append(",\"seconds\":").append(seconds);

            if (result == null) {
                sb.append(",\"count\":0,\"signals\":{}");
                sb.append(",\"error\":\"无数据（检查 leap_logcat 是否在运行、c11someip 是否可执行）\"");
                return sb.append("}").toString();
            }

            sb.append(",\"count\":").append(result.size());
            sb.append(",\"signals\":{");
            boolean first = true;
            for (java.util.Map.Entry<Integer, String> e : result.entrySet()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(e.getKey()).append("\":\"")
                  .append(esc(e.getValue())).append("\"");
            }
            sb.append("}");

            // 原始文本
            if ("1".equals(raw)) {
                String txt = Sh.readTextFile(isWheel
                        ? com.c11.cartool.someip.SomeIpSampler.DIR + "/wheel.txt"
                        : com.c11.cartool.someip.SomeIpSampler.EVENTS);
                sb.append(",\"raw\":\"").append(esc(txt)).append("\"");
            }
            return sb.append("}").toString();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                    + "\",\"code\":1601}";
        }
    }

    private String handleDfRun(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        try {
            String dry = param(path, "dry");
            boolean doRun = !"1".equals(dry);
            com.c11.cartool.DfExecutor.Result r =
                    com.c11.cartool.DfExecutor.execute(appCtx, doRun);
            sb.append(",\"spiOk\":").append(r.spiOk);
            sb.append(",\"spi\":").append(r.spi);
            sb.append(",\"socketOk\":").append(r.socketOk);
            sb.append(",\"encapPort\":").append(r.encapPort);
            sb.append(",\"senderPort\":").append(r.senderPort);
            sb.append(",\"transformOk\":").append(r.transformOk);
            sb.append(",\"aesKeyHex\":\"").append(esc(
                    r.aesKeyHex == null ? "" : r.aesKeyHex)).append("\"");
            sb.append(",\"nativePath\":\"").append(esc(
                    r.nativePath == null ? "" : r.nativePath)).append("\"");
            sb.append(",\"detail\":\"").append(esc(r.detail == null ? "" : r.detail)).append("\"");
            if (r.error != null) sb.append(",\"error\":\"").append(esc(r.error)).append("\"");
            if (r.dfxOut != null) sb.append(",\"out\":\"").append(esc(r.dfxOut)).append("\"");
        } catch (Throwable t) {
            sb.append(",\"exception\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        return sb.append("}").toString();
    }

    private String handleDfProbe() {
        try {
            DfProbe.Result r = DfProbe.probe(appCtx);
            StringBuilder sb = new StringBuilder("{\"success\":true");
            sb.append(",\"spiOk\":").append(r.spiOk);
            sb.append(",\"spiValue\":").append(r.spiValue);
            sb.append(",\"socketOk\":").append(r.socketOk);
            sb.append(",\"socketPort\":").append(r.socketPort);
            sb.append(",\"transformOk\":").append(r.transformOk);
            sb.append(",\"detail\":\"").append(esc(r.detail == null ? "" : r.detail)).append("\"");
            if (r.error != null) sb.append(",\"error\":\"").append(esc(r.error)).append("\"");
            return sb.append("}").toString();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }

    private static void send(Socket sock, int code, String body) {
        try {
            OutputStream out = sock.getOutputStream();
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + " OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + b.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(b);
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    public void stop() {
        running.set(false);
        try { serverSocket.close(); } catch (Throwable ignored) { }
    }
}
