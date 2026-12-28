package com.c11.cartool;

import com.c11.cartool.vehicle.SystemSdkBridge;
import com.c11.cartool.link.ActiveLinkManager;
import com.c11.cartool.link.ActiveLinkFeedServer;
import com.c11.cartool.link.VehicleSignalNormalizer;
import com.c11.cartool.link.LinkDaemonManager;
import com.c11.cartool.link.MiniJson;
import com.c11.cartool.acl.AclManager;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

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
 *   <li>内部接口（全权限）vs 公开接口（只读）用 UID 白名单区分 —— 待实现</li>
 *   <li>★ 不写开机自启（用户红线）</li>
 * </ol>
 */
public final class PrivilegeWebServer {

    private static final String TAG = "PrivWeb";

    /** 规划固定端口 */
    public static final int PORT = 8092;

    // [2026-12-22] 通用写通道：与 /api/car/control 共享同一把公平串行锁（CarControlManager.writeLock()），
    // 并做同签名成功后 250ms 防抖缓存；避免多 App/重复调用同时控制同一执行器。
    private static final long GENERIC_WRITE_DEBOUNCE_MS = 250L;
    private static String lastGenericWriteSig;
    private static long lastGenericWriteAt;
    private static String lastGenericWriteBody;

    // [v0.7.0] token 由 AuthToken 管理（每次启动随机生成）

    private final android.content.Context appCtx;
    private final ServerSocket serverSocket;
    private final Thread serverThread;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private ActiveLinkFeedServer feedServer;
    private final AclManager acl;
    // [P1-5] native2 组合根：装配执行器/显式后端/用例；HTTP 仅持有语义门面，不直接接通道或 Guard。
    private final com.c11.cartool.nativepublish.composition.Native2Module native2Module;
    private final com.c11.cartool.someip.Native2Api native2Api;

    public PrivilegeWebServer(android.content.Context ctx) throws Exception {
        this.appCtx = ctx;
        AclManager am;
        try { am = AclManager.getInstance(new File(appCtx.getFilesDir(), "acl.json")); }
        catch (Throwable t) { am = AclManager.getInstance(null); }
        this.acl = am;
        ServerSocket ss = null;
        Exception last = null;
        // 8092 被占用时小幅递增（但优先用规划端口）
        for (int i = 0; i < 8; i++) {
            try {
                // 仅绑定本机回环：/api/info 开放返回当日 token，且 /api/exec、/api/boot-adb、
                // /api/grant、/api/car/* 权力极大；绝不能监听 WiFi/热点等外部网卡。
                // 外部 PC 通过 adb forward 访问时仍可从 adbd 本机连接 127.0.0.1:<port>。
                ss = new ServerSocket(PORT + i, 50, InetAddress.getByName("127.0.0.1"));
                Logger.ok(TAG, "权限底座 HTTP 已启动，127.0.0.1:" + (PORT + i));
                break;
            } catch (Exception e) {
                last = e;
            }
        }
        if (ss == null) {
            throw last != null ? last : new Exception("无法绑定端口");
        }
        this.serverSocket = ss;
        try {
            // 组合根负责创建专用执行器 + c11d 显式后端 + 用例/API；失败时其内部已清理执行器。
            this.native2Module = com.c11.cartool.nativepublish.composition.Native2Module.create(
                    new com.c11.cartool.someip.GetpropRouteState(), appCtx.getFilesDir());
            this.native2Api = this.native2Module.api();
        } catch (Throwable t) {
            // 构造中途失败时模块自行回收；这里只关闭已绑定的回环端口。
            try { ss.close(); } catch (Throwable ignored) { }
            throw t instanceof Exception ? (Exception) t : new Exception("native=2 初始化失败", t);
        }
        this.serverThread = new Thread(this::loop, "priv-web");
        this.serverThread.start();
        // [ActiveLink v1] 事件输入桥：native vsomeip daemon → loopback TCP → 语义归一化 → 主动接口
        try {
            ActiveLinkManager.getInstance().setLogSink(new ActiveLinkManager.Sink() {
                @Override public void log(String msg) { Logger.info("ActiveLink", msg); }
            });
            VehicleSignalNormalizer normalizer = new VehicleSignalNormalizer(ActiveLinkManager.getInstance());
            ActiveLinkFeedServer fs = new ActiveLinkFeedServer(ActiveLinkFeedServer.DEFAULT_PORT, normalizer);
            fs.setLogSink(new ActiveLinkFeedServer.LogSink() {
                @Override public void log(String msg) { Logger.info("LinkFeed", msg); }
            });
            this.feedServer = fs;
            LinkDaemonManager.getInstance(appCtx).attachFeed(fs);
            Logger.ok(TAG, "ActiveLink feed 已启动，端口 " + fs.getPort());
        } catch (Throwable t) {
            Logger.info(TAG, "ActiveLink feed 启动失败: " + t);
        }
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
        Socket sock = c;
        try {
            HttpRequest req = readHttpRequest(sock.getInputStream());
            if (req == null) return;
            // [2026-12-20 N-05] 防 DNS rebinding / 跨站浏览器请求：Host 必须是回环主机名；
            // 浏览器带来的 Origin/Referer 若存在也必须是回环来源（普通本机客户端通常不带这两个头）。
            String originErr = loopbackPolicyError(req);
            if (originErr != null) {
                Logger.info("Audit", "403 origin-policy " + originErr + " host=" + req.header("host"));
                send(sock, 403, "{\"success\":false,\"code\":403,\"error\":\"origin policy: " + originErr + "\"}");
                return;
            }
            String path = req.path;

            // ★ [v0.7.0] 不拦截，只记录（开放模式：仅记录不拦截）
            String tk = req.queryToken();
            AuthToken.verify(tk);   // 内部只记日志，始终放行
            long reqStart = System.currentTimeMillis();
            String apiName = apiOf(path);
            // [2026-12-18 ACL v0] 记录所有 /api 调用（默认全放行；列表用于后续白名单/授权弹窗）。
            if (path.startsWith("/api/")) {
                String aclClient = req.clientId();
                if ((aclClient == null || aclClient.isEmpty())
                        && path.startsWith("/api/link/register") && req.body != null) {
                    try {
                        Object v = MiniJson.parseObject(req.body).get("appId");
                        if (v != null) aclClient = String.valueOf(v);
                    } catch (Throwable ignored) { }
                }
                if (aclClient == null || aclClient.isEmpty()) aclClient = "unknown";
                boolean aclOk = true;
                try { aclOk = acl.recordAndAllow(aclClient, apiName, AuthToken.valid(tk)); }
                catch (Throwable ignored) { }
                if (!aclOk) {
                    Logger.info("Audit", apiName + " 403 acl-denied client=" + aclClient);
                    send(sock, 403, "{\"success\":false,\"code\":403,\"error\":\"denied by ACL\","
                            + "\"client\":\"" + esc(aclClient) + "\",\"capability\":\"" + esc(apiName) + "\"}");
                    return;
                }
            }
            // [ActiveLink v1] 主动接口：流式 SSE / 注册管理 / 状态
            if (path.startsWith("/api/link/stream")) {
                handleLinkStream(sock, req);
                return;
            }
            if (path.startsWith("/api/link/")) {
                handleActiveLink(sock, req);
                return;
            }
            // [2026-12-23 rc.7] H5 调试台仅内部调试：直接打开 /debug 显示“正在开发中”占位页；
            // 仅带 embed=c11cartool 且持有当前每日 token 时返回真实调试页（不新增协议/不直连 c11d）。
            if (path.equals("/debug") || path.startsWith("/debug?")) {
                boolean embed = "c11cartool".equals(param(path, "embed")) && AuthToken.valid(tk);
                sendWithType(sock, 200, embed ? debugHtml() : debugPlaceholderHtml(), "text/html; charset=utf-8");
                return;
            }
            // [2026-12-18 安全收口] 敏感/写入/执行接口统一强制当前每日 token；
            // 只读查询与 /api/info（token 引导）暂保持开放；白名单/调用方校验后续再加。
            boolean carPath = path.equals("/api/car") || path.startsWith("/api/car/");
            if (carPath) {
                // 车控只认精确的 t= 段或 X-C11-Token 头，避免 client= 等参数中 "t=" 的误匹配。
                if (!AuthToken.valid(req.carToken())) {
                    Logger.info("Audit", apiName + " 401 unauthorized ("
                            + (req.carToken() == null ? "no-token" : "bad-token") + ")");
                    send(sock, 401, "{\"success\":false,\"code\":401,"
                            + "\"error\":\"invalid token: pass current daily token as ?t=<token> (see /api/info)\"}");
                    return;
                }
            } else if (tokenRequired(path) && !AuthToken.valid(tk)) {
                Logger.info("Audit", apiName + " 401 unauthorized ("
                        + (tk == null ? "no-token" : "bad-token") + ")");
                send(sock, 401, "{\"success\":false,\"code\":401,"
                        + "\"error\":\"invalid token: pass current daily token as ?t=<token> (see /api/info)\"}");
                return;
            }

            String body;
            if (path.startsWith("/api/logserver")) {
                body = handleLogServer(path);
            } else if (path.startsWith("/api/leap-bridge")) {
                body = genericWrite(path, () -> handleLeapBridge(path));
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
            } else if (path.startsWith("/api/boot-adb")) {
                body = handleBootAdb(req);
            } else if (path.startsWith("/api/grant")) {
                body = handleGrant(path);
            } else if (carPath) {
                // [2026-12-18 固定车控骨架] 仅两个固定 GET 端点；未知子路径不进入车控核心。
                if (!"/api/car/catalog".equals(apiName) && !"/api/car/control".equals(apiName)) {
                    send(sock, 404, "{\"success\":false,\"error\":\"not found\"}");
                    return;
                }
                body = handleCar(req, apiName);
            } else if (path.startsWith("/api/vehicle")) {
                body = genericWrite(path, () -> handleVehicle(path));
            } else if (path.startsWith("/api/someip")) {
                // [2026-12-26 rc.20] native=2 原生实验入口：鉴权/ACL 后直接走独立异步管理器，不进入车控通用写锁/防抖。
                com.c11.cartool.someip.Native2Api.Response nr =
                        com.c11.cartool.someip.SomeIpRoute.classify(path)
                                == com.c11.cartool.someip.SomeIpRoute.Kind.NATIVE2
                                ? native2Api.handle(req.method, path) : null;
                if (nr != null) {
                    Logger.info("Audit", apiName + " " + (System.currentTimeMillis() - reqStart)
                            + "ms " + (tk == null ? "(no-token)" : "(token)")
                            + " -> " + (nr.httpCode == 200 && nr.body.contains("\"success\":true") ? "OK" : "FAIL"));
                    send(sock, nr.httpCode, nr.body);
                    return;
                }
                // [2026-12-21 负责人决定] 恢复通用底层 SOME/IP 发布/采样通道（仍强制 token + ACL + 审计）；
                // 底座只做底层通道，具体功能/信号由 App 按字典自行组装。
                body = genericWrite(path, () -> handleSomeIp(path));
            } else if (path.startsWith("/api/state")) {
                body = genericWrite(path, () -> handleState(path));
            } else if (path.startsWith("/api/wheel")) {
                body = genericWrite(path, () -> handleWheel(path));
            } else if (path.startsWith("/api/record")) {
                body = handleRecord(path);
            } else if (path.startsWith("/api/update")) {
                // [2026-12-17 更新中心 v1] 同步查询 GitHub+Gitee 最新 Release 与已安装模块状态
                body = com.c11.cartool.update.UpdateManager.check(appCtx).toString();
            } else if (path.startsWith("/api/install")) {
                // [2026-12-22] 一键安装：文件关联/更新中心共用 InstallEngine（双模式 + 系统确认兜底）
                body = handleInstall(path);
            } else if (path.startsWith("/api/acl")) {
                // [2026-12-18 ACL v0] 调用方/能力观察列表（默认全放行；管理接口需 token）
                body = handleAcl(req);
            } else if (path.startsWith("/api/info")) {
                body = "{\"success\":true,\"app\":\"C11Privilege\",\"pid\":"
                        + android.os.Process.myPid() + ",\"port\":"
                        + serverSocket.getLocalPort()
                        + ",\"linkFeedPort\":" + (feedServer == null ? 0 : feedServer.getPort())
                        + ",\"auth\":" + AuthToken.statusJson(appCtx)
                        + ",\"channels\":" + Sh.channelsJson()
                        + ",\"endpoints\":{"
                        + "\"info\":\"状态查询\","
                        + "\"vehicle\":\"车辆信息读写(15方法)\","
                        + "\"state\":\"车辆动态状态(转向灯/车速/档位/方向盘)\","
                        + "\"wheel\":\"方控接管(12键/三种模式)\","
                        + "\"record\":\"录像生命周期(存储/清理/标记)\","
                        + "\"someip\":\"SOME/IP发布/采样/常驻\","
                        + "\"exec\":\"命令执行\","
                        + "\"logserver\":\"日志服务\","
                        + "\"leap-bridge\":\"跨域Binder\","
                        + "\"grant\":\"能力授权\","
                        + "\"car\":\"固定车控目录/控制(仅GET,需token; 6条固定Settings单键,4开2受限)\","
                        + "\"df-probe\":\"注入探测(实验)\","
                        + "\"df-run\":\"注入执行(实验)\","
                        + "\"fuse\":\"熔断状态\","
                        + "\"adb-tn\":\"ADB客户端(实验)\","
                        + "\"boot-adb\":\"开机快速ADB(默认开启;status/enable/disable/run;需token)\","
                        + "\"link\":\"ActiveLink主动接口(注册/SSE/租约)\","
                        + "\"linkFeed\":\"ActiveLink事件源(leap_link)启停/状态\","
                        + "\"acl\":\"调用方能力观察/允许列表(observe/enforce)\","
                        + "\"update\":\"检查更新(GitHub+Gitee)\"}"
                        + "}";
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
        } catch (Throwable t) {
            // [2026-12-20 N-07] 不再吞异常：记录日志并尽量返回 500，便于排障/审计。
            try { Logger.warn(TAG, "HTTP handler exception: " + t); } catch (Throwable ignored) { }
            try {
                send(sock, 500, "{\"success\":false,\"code\":500,\"error\":\"internal error\"}");
            } catch (Throwable ignored) { }
        } finally {
            try { c.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * [v0.7.0 P2-1] 鉴权校验。
     *
     * <p>token 由 {@link AuthToken} 管理：按日期确定性派生（非随机）的每日 token，写入私有文件；
     * 开放的 /api/info 会返回当日 token 供本机客户端引导，因此 token 不构成对同机 App 的强访问控制（后续需 UDS/调用方身份校验）。
     * 仅接受当前每日 token；旧硬编码 {@code c11debug} 不是有效 token。</p>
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

    // ══════════════════ ActiveLink v1（注册/续租/SSE 推送） ══════════════════

    private static final class HttpRequest {
        String method = "GET";
        String path = "";
        final Map<String, String> headers = new HashMap<>();
        String body = "";

        String header(String name) {
            return headers.get(name.toLowerCase());
        }

        String queryToken() {
            String t = param(path, "t");
            if (t == null || t.isEmpty()) t = header("x-c11-token");
            return t;
        }

        String clientId() {
            String c = param(path, "client");
            if (c == null || c.isEmpty()) c = header("x-c11-client");
            return c;
        }

        /** 车控鉴权专用：只认原始 query 中精确的 t= 段，否则回落到 X-C11-Token 头；不做 URL 解码。 */
        String carToken() {
            String raw = rawQueryOf(path);
            if (!raw.isEmpty()) {
                for (String seg : raw.split("&", -1)) {
                    if (seg.startsWith("t=")) return seg.substring(2);
                }
            }
            return header("x-c11-token");
        }
    }

    private static String rawQueryOf(String path) {
        int i = path == null ? -1 : path.indexOf('?');
        return i < 0 ? "" : path.substring(i + 1);
    }

    /** [2026-12-20 N-05] 回环 Host / Origin / Referer 校验（防 DNS rebinding、跨站读取/CSRF）。 */
    private static String loopbackPolicyError(HttpRequest req) {
        String host = req.header("host");
        if (host == null || host.isEmpty()) return "missing Host";
        if (!isLoopbackAuthority(host)) return "non-loopback Host";
        String origin = req.header("origin");
        if (origin != null && !origin.isEmpty() && !isLoopbackOriginUrl(origin)) return "non-loopback Origin";
        String referer = req.header("referer");
        if (referer != null && !referer.isEmpty() && !isLoopbackOriginUrl(referer)) return "non-loopback Referer";
        return null;
    }

    private static boolean isLoopbackAuthority(String authority) {
        if (authority == null) return false;
        String a = authority.trim().toLowerCase(Locale.US);
        if (a.isEmpty()) return false;
        if (a.startsWith("[")) {
            int end = a.indexOf(']');
            if (end < 0) return false;
            String h6 = a.substring(1, end);
            if (!"::1".equals(h6)) return false;
            String rest = a.substring(end + 1);
            return rest.isEmpty() || (rest.startsWith(":") && rest.substring(1).matches("[0-9]{1,5}"));
        }
        if (a.indexOf('@') >= 0) return false;
        String hostPart = a;
        int colon = a.indexOf(':');
        if (colon >= 0) {
            hostPart = a.substring(0, colon);
            String port = a.substring(colon + 1);
            if (!port.matches("[0-9]{1,5}")) return false;
        }
        return "127.0.0.1".equals(hostPart) || "localhost".equals(hostPart);
    }

    private static boolean isLoopbackOriginUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.US);
        String rest;
        if (u.startsWith("http://")) rest = u.substring(7);
        else if (u.startsWith("https://")) rest = u.substring(8);
        else return false;
        int cut = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') { cut = i; break; }
        }
        return isLoopbackAuthority(rest.substring(0, cut));
    }

    /** 固定车控路由：只把原始 query 交给纯 Java 核心；token 不进入核心或结构化审计。 */
    private String handleCar(HttpRequest req, String carApi) {
        String rawQuery = rawQueryOf(req.path);
        String client = req.clientId();
        if ("/api/car/catalog".equals(carApi)) {
            return com.c11.cartool.car.CarControlManager.handleCatalog(
                    req.method, rawQuery, client, CarSettingsChannel.auditSink());
        }
        return com.c11.cartool.car.CarControlManager.handleControl(
                req.method, rawQuery, client, new CarSettingsChannel(appCtx), null,
                CarSettingsChannel.auditSink());
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static HttpRequest readHttpRequest(InputStream in) throws IOException {
        String line = readHttpLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) return null;
        HttpRequest r = new HttpRequest();
        r.method = parts[0];
        r.path = parts[1];
        while (true) {
            String h = readHttpLine(in);
            if (h == null || h.isEmpty()) break;
            int colon = h.indexOf(':');
            if (colon > 0) {
                r.headers.put(h.substring(0, colon).trim().toLowerCase(), h.substring(colon + 1).trim());
            }
        }
        String cl = r.header("content-length");
        if (cl != null) {
            try {
                int len = Integer.parseInt(cl);
                if (len > 0) {
                    int want = Math.min(len, 262144);
                    byte[] b = new byte[want];
                    int got = 0;
                    while (got < want) {
                        int n = in.read(b, got, want - got);
                        if (n < 0) break;
                        got += n;
                    }
                    r.body = new String(b, 0, got, StandardCharsets.UTF_8);
                }
            } catch (Throwable ignored) { }
        }
        return r;
    }

    private boolean linkTokenValid(HttpRequest req, String jsonToken) {
        String tk = jsonToken;
        if (tk == null || tk.isEmpty()) tk = req.queryToken();
        return AuthToken.valid(tk);
    }

    /**
     * 敏感/写入/执行接口清单：这些接口必须带当前每日 token；
     * 只读查询（/api/info、/api/state 无 light、/api/vehicle?get、/api/record 纯读、
     * /api/wheel 纯读、/api/update、/api/fuse 纯读）保持开放，白名单/调用方校验待后续。
     */
    private static boolean tokenRequired(String path) {
        String p = apiOf(path);
        if (p.startsWith("/api/exec") || p.startsWith("/api/someip")
                || p.startsWith("/api/adb-tn") || p.startsWith("/api/grant")
                || p.startsWith("/api/boot-adb")
                || p.equals("/api/car") || p.startsWith("/api/car/")
                || p.startsWith("/api/df-run") || p.startsWith("/api/df-probe")
                || p.startsWith("/api/leap-bridge") || p.startsWith("/api/logserver")
                || p.startsWith("/api/acl") || p.startsWith("/api/install")) {
            return true;
        }
        if (p.startsWith("/api/wheel")) {
            return param(path, "mode") != null || param(path, "target") != null
                    || param(path, "key") != null || param(path, "action") != null
                    || param(path, "clear") != null || param(path, "test") != null;
        }
        if (p.startsWith("/api/state")) {
            return param(path, "light") != null;
        }
        if (p.startsWith("/api/vehicle")) {
            return param(path, "set") != null || param(path, "op") != null;
        }
        if (p.startsWith("/api/record")) {
            return param(path, "dir") != null || param(path, "high") != null
                    || param(path, "low") != null || param(path, "clean") != null
                    || param(path, "canrecord") != null || param(path, "mark") != null
                    || param(path, "del") != null || param(path, "force") != null;
        }
        if (p.startsWith("/api/fuse")) {
            return param(path, "reset") != null;
        }
        return false;
    }

    private static long ageOf(long at, long now) {
        return at <= 0L ? -1L : Math.max(0L, now - at);
    }

    /**
     * [2026-12-22] 通用写通道统一门禁：与固定车控共享同一把公平锁串行；同签名成功后 250ms 内防抖。
     * 只包裹实际写入动作（SOME/IP publish/native、state?light、vehicle set/op、leap-bridge sync/tx、wheel 动作）；
     * 只读/自描述/采样请求不进入锁与防抖，避免长采样阻塞控制通道。
     */
    private String genericWrite(String path, Supplier<String> action) {
        if (!isGenericWrite(path)) return action.get();
        final String sig = genericWriteSignature(path);
        final ReentrantLock lock = com.c11.cartool.car.CarControlManager.writeLock();
        lock.lock();
        try {
            long now = System.currentTimeMillis();
            if (sig != null && sig.equals(lastGenericWriteSig) && lastGenericWriteBody != null
                    && now >= lastGenericWriteAt && now - lastGenericWriteAt < GENERIC_WRITE_DEBOUNCE_MS) {
                String cached = lastGenericWriteBody;
                if (cached.startsWith("{")) cached = "{\"debounced\":true," + cached.substring(1);
                return cached;
            }
            String body = action.get();
            boolean ok = body != null && body.contains("\"success\":true") && !body.contains("\"success\":false");
            if (ok) {
                lastGenericWriteSig = sig;
                lastGenericWriteAt = System.currentTimeMillis();
                lastGenericWriteBody = body;
            } else if (sig != null && sig.equals(lastGenericWriteSig)) {
                lastGenericWriteSig = null;
                lastGenericWriteBody = null;
            }
            return body;
        } finally {
            lock.unlock();
        }
    }

    private static boolean isGenericWrite(String path) {
        if (path == null) return false;
        if (path.startsWith("/api/state")) {
            String v = param(path, "light");
            return v != null && !v.isEmpty();
        }
        if (path.startsWith("/api/vehicle")) {
            return param(path, "set") != null || param(path, "op") != null;
        }
        if (path.startsWith("/api/leap-bridge")) {
            String sync = param(path, "sync");
            if (sync != null && !sync.isEmpty()) return true;
            return param(path, "svc") != null && param(path, "desc") != null;
        }
        if (path.startsWith("/api/someip")) {
            // native=2/畸形形态只走 native2 分流，不进入旧链接口或通用车控锁。
            if (com.c11.cartool.someip.SomeIpRoute.classify(path)
                    != com.c11.cartool.someip.SomeIpRoute.Kind.LEGACY_SOMEIP) return false;
            if ("1".equals(com.c11.cartool.someip.SomeIpRoute.legacyNativeValue(path))) return true;
            return param(path, "event") != null;
        }
        if (path.startsWith("/api/wheel")) {
            return param(path, "mode") != null || param(path, "target") != null
                    || param(path, "key") != null || param(path, "action") != null
                    || param(path, "clear") != null || param(path, "test") != null;
        }
        return false;
    }

    private static String genericWriteSignature(String path) {
        int q = path == null ? -1 : path.indexOf('?');
        if (q < 0) return path;
        String base = path.substring(0, q);
        String[] parts = path.substring(q + 1).split("&", -1);
        java.util.List<String> keep = new java.util.ArrayList<>();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            int eq = p.indexOf('=');
            String k = eq >= 0 ? p.substring(0, eq) : p;
            if ("t".equals(k) || "client".equals(k)) continue;
            keep.add(p);
        }
        if (keep.isEmpty()) return null;
        java.util.Collections.sort(keep);
        StringBuilder sb = new StringBuilder(base).append('?');
        for (int i = 0; i < keep.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(keep.get(i));
        }
        return sb.toString();
    }

    private static String linkError(int code, String error) {
        return "{\"success\":false,\"code\":" + code + ",\"error\":\"" + esc(error) + "\"}";
    }

    private static String pick(Map<String, Object> o, String key, String fallback) {
        if (o != null && o.get(key) != null) return String.valueOf(o.get(key));
        return fallback;
    }

    /**
     * ACL v0：调用方能力观察/可配置允许列表。
     * GET/POST /api/acl/status | list | set(client,capability,state) | remove | mode(value|mode) | clear(observed=1)
     * 管理接口必须带当前每日 token；默认 observe（全放行仅记录），enforce 只执行显式 deny，未知仍默认允许。
     */
    private String handleAcl(HttpRequest req) {
        try {
            String p = apiOf(req.path);
            Map<String, Object> body = null;
            if ("POST".equalsIgnoreCase(req.method) && req.body != null && !req.body.isEmpty()) {
                try { body = MiniJson.parseObject(req.body); }
                catch (Throwable t) { return linkError(400, "invalid json"); }
            }
            String client = pick(body, "client", paramDecoded(req.path, "client"));
            String cap = pick(body, "capability", paramDecoded(req.path, "capability"));
            String state = pick(body, "state", paramDecoded(req.path, "state"));
            String value = pick(body, "value", paramDecoded(req.path, "value"));
            String mode = pick(body, "mode", paramDecoded(req.path, "mode"));
            if (p.equals("/api/acl/status")) return acl.statusJson();
            if (p.equals("/api/acl/list")) return acl.listJson();
            if (p.equals("/api/acl/set")) {
                if (client == null || cap == null || state == null) {
                    return linkError(400, "client, capability, state required");
                }
                return acl.setEntry(client, cap, state);
            }
            if (p.equals("/api/acl/remove")) {
                if (client == null || cap == null) return linkError(400, "client, capability required");
                return acl.removeEntry(client, cap);
            }
            if (p.equals("/api/acl/mode")) {
                String m = value != null ? value : mode;
                if (m == null) return linkError(400, "mode or value required");
                return acl.setMode(m);
            }
            if (p.equals("/api/acl/clear")) {
                if ("1".equals(param(req.path, "observed")) || "observed".equals(value)) {
                    return acl.clearObserved();
                }
                return linkError(400, "observed=1 required");
            }
            return linkError(404, "unknown acl api");
        } catch (Throwable t) {
            return linkError(500, String.valueOf(t));
        }
    }

    private void handleActiveLink(Socket sock, HttpRequest req) {
        try {
            String p = req.path;
            if (p.startsWith("/api/link/feed")) {
                Map<String, Object> fobj = null;
                if ("POST".equalsIgnoreCase(req.method) && req.body != null && !req.body.isEmpty()) {
                    try { fobj = MiniJson.parseObject(req.body); }
                    catch (Throwable t) { send(sock, 400, linkError(400, "invalid json")); return; }
                }
                String jt = fobj != null && fobj.get("token") != null ? String.valueOf(fobj.get("token")) : null;
                if (!linkTokenValid(req, jt)) { send(sock, 401, linkError(401, "invalid token")); return; }
                String op = param(p, "op");
                if ((op == null || op.isEmpty()) && fobj != null && fobj.get("op") != null) {
                    op = String.valueOf(fobj.get("op"));
                }
                LinkDaemonManager dm = LinkDaemonManager.getInstance(appCtx);
                if ("start".equalsIgnoreCase(op)) {
                    if ("1".equals(param(p, "wait"))) dm.startSync();
                    else dm.ensureRunningAsync();
                } else if ("stop".equalsIgnoreCase(op)) {
                    dm.stopSync();
                }
                Logger.info(TAG, "ActiveLink feed op=" + (op == null ? "status" : op));
                send(sock, 200, dm.statusJson());
                return;
            }
            if (p.startsWith("/api/link/register")) {
                if (!"POST".equalsIgnoreCase(req.method)) {
                    send(sock, 405, linkError(405, "POST required"));
                    return;
                }
                Map<String, Object> obj;
                try { obj = MiniJson.parseObject(req.body); }
                catch (Throwable t) { send(sock, 400, linkError(400, "invalid json")); return; }
                String jt = obj.get("token") == null ? null : String.valueOf(obj.get("token"));
                if (!linkTokenValid(req, jt)) { send(sock, 401, linkError(401, "invalid token")); return; }
                String resp = ActiveLinkManager.getInstance().register(req.body,
                        jt != null && !jt.isEmpty() ? jt : AuthToken.current());
                Logger.info(TAG, "ActiveLink register via=" + (jt != null ? "body" : "query"));
                if (resp != null && resp.contains("\"success\":true")) {
                    // 有应用使用主动接口时，后台确保事件源运行（首次可能 pump 约 20s；不阻塞注册响应）
                    try { LinkDaemonManager.getInstance(appCtx).ensureRunningAsync(); } catch (Throwable ignored) { }
                }
                send(sock, 200, resp);
            } else if (p.startsWith("/api/link/unregister")) {
                if (!"POST".equalsIgnoreCase(req.method)) {
                    send(sock, 405, linkError(405, "POST required"));
                    return;
                }
                Map<String, Object> obj;
                try { obj = MiniJson.parseObject(req.body); }
                catch (Throwable t) { send(sock, 400, linkError(400, "invalid json")); return; }
                String jt = obj.get("token") == null ? null : String.valueOf(obj.get("token"));
                if (!linkTokenValid(req, jt)) { send(sock, 401, linkError(401, "invalid token")); return; }
                send(sock, 200, ActiveLinkManager.getInstance().unregister(req.body));
            } else if (p.startsWith("/api/link/reply")) {
                if (!"POST".equalsIgnoreCase(req.method)) {
                    send(sock, 405, linkError(405, "POST required"));
                    return;
                }
                Map<String, Object> obj;
                try { obj = MiniJson.parseObject(req.body); }
                catch (Throwable t) { send(sock, 400, linkError(400, "invalid json")); return; }
                String jt = obj.get("token") == null ? null : String.valueOf(obj.get("token"));
                if (!linkTokenValid(req, jt)) { send(sock, 401, linkError(401, "invalid token")); return; }
                send(sock, 200, ActiveLinkManager.getInstance().reply(req.body));
            } else if (p.startsWith("/api/link/status")) {
                if (!linkTokenValid(req, null)) { send(sock, 401, linkError(401, "invalid token")); return; }
                send(sock, 200, ActiveLinkManager.getInstance().statusJson());
            } else {
                send(sock, 404, linkError(404, "unknown link api"));
            }
        } catch (Throwable t) {
            send(sock, 500, linkError(500, String.valueOf(t)));
        }
    }

    private void handleLinkStream(Socket sock, HttpRequest req) {
        if (!"GET".equalsIgnoreCase(req.method)) {
            send(sock, 405, linkError(405, "GET required"));
            return;
        }
        if (!linkTokenValid(req, null)) {
            send(sock, 401, linkError(401, "invalid token"));
            return;
        }
        String clientId = param(req.path, "clientId");
        String sessionToken = param(req.path, "sessionToken");
        // 可选续传游标：?lastSeq=<n>（ActiveLinkClient 用）或标准 SSE Last-Event-ID 头（浏览器 EventSource 等）。
        // 都未提供时不重放，保持旧客户端行为。非法/负数忽略。
        Long resumeAfter = parseCursor(param(req.path, "lastSeq"));
        // 仅当 lastSeq 缺失/非法/负数时才回退 Last-Event-ID（合法 lastSeq 优先）。
        if (resumeAfter == null) resumeAfter = parseCursor(req.header("last-event-id"));
        ActiveLinkManager.StreamHandle handle = ActiveLinkManager.getInstance()
                .attachStream(clientId, sessionToken, resumeAfter);
        if (handle == null) {
            send(sock, 404, linkError(404, "session expired or invalid; re-register"));
            return;
        }
        try {
            sock.setTcpNoDelay(true);
            OutputStream out = sock.getOutputStream();
            String head = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: text/event-stream; charset=utf-8\r\n"
                    + "Cache-Control: no-cache\r\n"
                    + "X-Accel-Buffering: no\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.flush();
            long lastPing = System.currentTimeMillis();
            while (!Thread.currentThread().isInterrupted()) {
                String msg = handle.poll(500L);
                if (msg != null) {
                    if (ActiveLinkManager.CLOSE_SENTINEL.equals(msg)) break;
                    writeSse(out, msg);
                    lastPing = System.currentTimeMillis();
                } else {
                    if (handle.isClosed()) break;
                    long now = System.currentTimeMillis();
                    if (now - lastPing >= 10000L) {
                        out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        lastPing = now;
                    }
                }
            }
        } catch (Throwable t) {
            // 客户端断开/网络错误：finally detach 触发 5s 宽限
        } finally {
            handle.detach();
            Logger.info(TAG, "ActiveLink stream closed client=" + clientId);
        }
    }

    private static void writeSse(OutputStream out, String msg) throws IOException {
        if (msg == null) return;
        String safe = msg.replace('\n', ' ').replace('\r', ' ');
        // 带 seq 的数据帧同时写标准 SSE id 行；旧客户端只读 data: 行，不受影响。
        String id = sseIdOf(safe);
        String frame = (id != null ? "id: " + id + "\n" : "") + "data: " + safe + "\n\n";
        out.write(frame.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** 解析续传游标：只接受非负十进制整数；缺失/非法/负数返回 null（调用方再回退 Last-Event-ID）。 */
    private static Long parseCursor(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            long v = Long.parseLong(raw.trim());
            if (v >= 0L) return Long.valueOf(v);
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 提取 SSE id：仅对可重放的 event 帧输出顶层 seq；telemetry/invoke/hello/租约/控制帧不输出 id，
     * 避免浏览器 EventSource 的 Last-Event-ID 被非重放帧推进导致事件游标越过丢失事件。
     */
    private static String sseIdOf(String msg) {
        if (!msg.contains("\"type\":\"event\"")) return null;
        int i = msg.indexOf("\"seq\":");
        if (i < 0) return null;
        int p = i + 6;
        int start = p;
        while (p < msg.length()) {
            char c = msg.charAt(p);
            if (c >= '0' && c <= '9') p++;
            else break;
        }
        if (p == start || p - start > 19) return null;
        return msg.substring(start, p);
    }

    // ══════════════════ end ActiveLink helpers ══════════════════

    private static String param(String path, String key) {
        // [2026-12-22] 参数名必须位于 ?/& 之后，避免 s_event= 被 event= 误匹配。
        String needle = key + "=";
        int i = path.indexOf(needle);
        while (i >= 0 && i > 0 && path.charAt(i - 1) != '?' && path.charAt(i - 1) != '&') {
            i = path.indexOf(needle, i + 1);
        }
        if (i < 0) return null;
        String v = path.substring(i + key.length() + 1);
        int amp = v.indexOf('&');
        if (amp >= 0) v = v.substring(0, amp);
        return v;
    }

    private String handleLogServer(String path) {
        String op = param(path, "op");
        if (op == null) op = "cycle";
        // [2026-12-22] c11d 常驻服务依赖 leap_logcat 父进程存活；c11d 可用时禁止 close/open/cycle 以免误杀 c11d。
        if (com.c11.cartool.C11dChannel.isAvailable()) {
            return "{\"success\":false,\"code\":1630,\"error\":\"c11d 常驻服务正在运行，已阻止 logserver " + esc(op)
                    + " 以保护 c11d；待 c11d 停止或重启后再使用 pump\"}";
        }
        StringBuilder sb = new StringBuilder("{\"success\":true,\"op\":\"").append(esc(op)).append("\"");
        boolean txOk = true;
        String verifiedWhy = "";
        try {
            String before = Sh.runDirect("getprop persist.sys.leap.logcat").out.trim();
            sb.append(",\"before\":\"").append(esc(before)).append("\"");
            /*
             * closeOk/openOk 只是 transact 被 Binder 接受（SystemSdkBridge 的布尔值恒为 true），
             * 不代表属性已改、服务已重启；以回读 persist.sys.leap.logcat / init.svc.leap_logcat 为准。
             */
            if ("close".equals(op) || "cycle".equals(op)) {
                boolean closeOk = com.c11.cartool.vehicle.SystemSdkBridge.closeLogServer().ok;
                txOk &= closeOk;
                sb.append(",\"closeOk\":").append(closeOk);
                Thread.sleep(2500);
            }
            if ("open".equals(op) || "cycle".equals(op)) {
                boolean openOk = com.c11.cartool.vehicle.SystemSdkBridge.openLogServer().ok;
                txOk &= openOk;
                sb.append(",\"openOk\":").append(openOk);
                Thread.sleep(2500);
            }
            String after = Sh.runDirect("getprop persist.sys.leap.logcat").out.trim();
            String svc = Sh.runDirect("getprop init.svc.leap_logcat").out.trim();
            String ps = Sh.runDirect("ps -A | grep leap_logcat | head -2").out.trim();
            sb.append(",\"after\":\"").append(esc(after)).append("\"");
            sb.append(",\"svc\":\"").append(esc(svc)).append("\"");
            sb.append(",\"ps\":\"").append(esc(ps)).append("\"");
            verifiedWhy = logServerMismatch(op, after, svc);
            if (verifiedWhy.isEmpty() && !txOk) verifiedWhy = "transact 未接受";
        } catch (Throwable t) {
            txOk = false;
            verifiedWhy = "异常: " + t;
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        boolean verified = txOk && verifiedWhy.isEmpty();
        if (!verified) {
            sb.replace(0, "{\"success\":true".length(), "{\"success\":false");
        }
        sb.append(",\"verified\":").append(verified);
        if (!verified) sb.append(",\"verifiedWhy\":\"").append(esc(verifiedWhy)).append("\"");
        return sb.append("}").toString();
    }

    /**
     * 回读判据：close 要求 persist 为 "0"；open/cycle 要求 persist 为 "1" 且服务为 "running"。
     * 返回空串表示符合，否则为不符原因（测试可直接调用）。
     */
    static String logServerMismatch(String op, String after, String svc) {
        String a = after == null ? "" : after.trim();
        String s = svc == null ? "" : svc.trim();
        if ("close".equals(op)) {
            return "0".equals(a) ? "" : "persist.sys.leap.logcat=" + a + "（期望 0）";
        }
        if ("open".equals(op) || "cycle".equals(op)) {
            if (!"1".equals(a)) return "persist.sys.leap.logcat=" + a + "（期望 1）";
            if (!"running".equals(s)) return "init.svc.leap_logcat=" + s + "（期望 running）";
            return "";
        }
        return "未知 op=" + op;
    }

    private String handleLeapBridge(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        boolean ok = true;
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
            ok = false;
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        if (!ok) sb.replace(0, "{\"success\":true".length(), "{\"success\":false");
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
     * [v0.9.0 / 2026-12-18 修复] 自动授权端点 —— 通过已连接的 ADB shell(uid=2000) 执行授权并回读校验。
     *
     * <pre>
     *   /api/grant?pkg=com.c11.media&what=nl,overlay,secure&t=&lt;token&gt;
     * </pre>
     * what（逗号分隔，省略=全部；未知项报错不再静默忽略）：
     * <ul>
     *   <li><b>nl</b>      —— 从 dumpsys package 找 NotificationListenerService 组件
     *                          → {@code cmd notification allow_listener <comp>}
     *                          → 回读 settings 的 enabled_notification_listeners 确认；</li>
     *   <li><b>overlay</b> —— {@code appops set pkg SYSTEM_ALERT_WINDOW allow}
     *                          → 回读 {@code appops get} 确认为 allow；</li>
     *   <li><b>secure</b>  —— {@code pm grant pkg android.permission.WRITE_SECURE_SETTINGS}
     *                          → 回读 dumpsys package 确认为 granted=true。</li>
     * </ul>
     *
     * <p>核心逻辑在 {@link com.c11.cartool.grant.GrantManager}（纯 Java，可离线单测）：
     * 只使用真实已连接的 ADB（tananaev / 旧 AdbClient），未连接直接返回 code=1104，
     * <b>不再经 Sh.run(..., true) 回退到应用自身 shell，也不再拿退出码冒充授权成功</b>。
     * 每项 {@code ok} 仅当回读确认目标状态时为 true；{@code exit} 仅作诊断。</p>
     */
    private String handleGrant(String path) {
        try {
            String pkg = param(path, "pkg");
            String what = param(path, "what");
            com.c11.cartool.grant.GrantManager.Shell shell = GrantChannel.current();
            String json = com.c11.cartool.grant.GrantManager.handle(shell, pkg, what);
            Logger.info("PrivWeb", "grant " + grantLogSummary(pkg, what, shell != null, json));
            return json;
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\",\"code\":1199}";
        }
    }

    /** 仅记录白名单摘要字段与错误文本长度；不落整段 grant JSON（含设备回读原文与请求参数）。 */
    private static String grantLogSummary(String pkg, String what, boolean adbConnected, String json) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("pkg", pkg);
        out.put("what", what);
        out.put("adbConnected", adbConnected);
        try {
            Map<String, Object> root = MiniJson.parseObject(json);
            for (String k : new String[]{"success", "code", "okCount", "total", "allVerified", "channel"}) {
                if (root.containsKey(k)) out.put(k, root.get(k));
            }
            Object err = root.get("error");
            if (err != null) out.put("errorChars", String.valueOf(err).length());
            Object results = root.get("results");
            if (results instanceof java.util.List) {
                StringBuilder items = new StringBuilder();
                for (Object o : (java.util.List<?>) results) {
                    if (!(o instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) o;
                    if (items.length() > 0) items.append("; ");
                    items.append(m.get("what")).append(":ok=").append(m.get("ok"))
                            .append(",verified=").append(m.get("verified"))
                            .append(",readbackComplete=").append(m.get("readbackComplete"))
                            .append(",exit=").append(m.get("exit"));
                    Object em = m.get("err");
                    if (em != null) items.append(",errChars=").append(String.valueOf(em).length());
                }
                out.put("items", items.toString());
            }
        } catch (Throwable t) {
            out.put("parse", "failed:" + t.getClass().getSimpleName());
            out.put("jsonChars", json == null ? 0 : json.length());
        }
        return LogRedactor.fields(out);
    }

    /**
     * [v0.6.0 P0-2] 通用命令执行。
     *
     * <pre>
     *   GET /api/exec?t=&lt;token&gt;&amp;cmd=&lt;urlencoded命令&gt;[&amp;timeout=10000][&amp;adb=1]
     * </pre>
     *
     * <p>★ 设计取舍（设计取舍：开放完整权限）：</p>
     * <ul>
     *   <li><b>不做命令白名单</b>（易误伤，且调用方是技术用户）</li>
     *   <li>记录审计日志（谁调了什么、耗时、结果）</li>
     *   <li>危险命令（reboot/rm -rf/格式化）标记 {@code dangerous:true} 并记警告</li>
     *   <li>返回 {@code channel} 字段，让调用方知道实际用的哪条通道</li>
     * </ul>
     */
    private String handleExec(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        boolean ok = true;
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

            // [2026-12-22] c11d 不可用（如重启后 /dev 清空）时，后台自动部署并拉起；当前命令仍走 pump，不阻塞。
            if (!forceAdb && !com.c11.cartool.C11dChannel.isAvailable()
                        && !com.c11.cartool.C11dBootstrap.isRunning()
                        && !com.c11.cartool.C11dBootstrap.wasReadyWithin(90000L)) {
                    // [rc.10] 刚就绪 90s 内不再自动 bootstrap，避免一次瞬时误判叠出第二轮 pump 杀掉 c11d
                    try { com.c11.cartool.C11dBootstrap.requestAsync(appCtx); } catch (Throwable ignored) { }
                }

            // ★ 危险命令检测
            boolean dangerous = isDangerous(cmd);
            sb.append(",\"dangerous\":").append(dangerous);
            if (dangerous) {
                Logger.warn("PrivWeb", "★★ 危险命令调用: " + LogRedactor.command(cmd));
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
            // [2026-12-21 N-14] 显式暴露完整性/通道失败/原因，调用方与日志不再只能靠 exit 猜。
            sb.append(",\"incomplete\":").append(r.incomplete);
            sb.append(",\"channelFailed\":").append(r.channelFailed);
            sb.append(",\"failReason\":").append(r.failReason == null ? "null" : "\"" + esc(r.failReason) + "\"");
            // [2026-12-20 N-06] success 反映真实结果（exit==0、未超时且结果完整），不再恒 true。
            ok = r.ok();

            // 审计日志
            Logger.info("Audit", "exec[" + r.channel + "] " + r.exit + " "
                    + (r.durationMs) + "ms | " + LogRedactor.command(cmd));
        } catch (Throwable t) {
            ok = false;
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        if (!ok) sb.replace(0, "{\"success\":true".length(), "{\"success\":false");
        return sb.append("}").toString();
    }

    /**
     * [2026-12-22] 一键安装 HTTP 接口（强制 token）：
     *   GET /api/install?op=status
     *   GET /api/install?path=/sdcard/.../x.apk[.1[.1]]&mode=auto|upgrade|first|pm|adb|shell|system
     *   GET /api/install?uri=content://...&mode=auto
     * 默认异步入队立即返回 jobId，进度用 Toast + 通知栏 1002；查询 op=status。
     */
    private String handleInstall(String path) {
        try {
            String op = param(path, "op");
            if (op == null || op.isEmpty()) op = "start";
            if ("status".equalsIgnoreCase(op)) {
                return com.c11.cartool.install.InstallEngine.statusJson(appCtx).toString();
            }
            if ("preflight".equalsIgnoreCase(op)) {
                return com.c11.cartool.SelfCheck.checkAll(appCtx).toString();
            }
            if ("modes".equalsIgnoreCase(op)) {
                return "{\"success\":true,\"modes\":" + com.c11.cartool.install.InstallEngine.modesJson() + "}";
            }
            if (!"start".equalsIgnoreCase(op) && !"install".equalsIgnoreCase(op)) {
                return linkError(400, "op must be status|preflight|start|modes");
            }
            String src = paramDecoded(path, "path");
            if (src == null || src.isEmpty()) src = paramDecoded(path, "uri");
            if (src == null || src.isEmpty()) {
                return linkError(400, "path required (.apk / .apk.1 / .apk.1.1 or content:// URI)");
            }
            String mode = param(path, "mode");
            if (mode == null || mode.isEmpty()) mode = "auto";
            org.json.JSONObject r = com.c11.cartool.install.InstallEngine.startAsync(appCtx, src, mode);
            return r.toString();
        } catch (Throwable t) {
            return linkError(500, String.valueOf(t));
        }
    }

    /**
     * 危险命令检测（只标记，不拦截）。
     *
     * <p>用户决定开放完整权限，所以不拦截，但要让调用方和日志知道。</p>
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
                // [2026-12-21 N-02] exec 超时可指定，默认/上限 15000ms。
                long tnTimeout = parseTimeout(path, 15000, 1000, 15000);
                sb.append(",\"result\":\"").append(esc(
                        AdbTananaevChannel.execOnce(appCtx, exec, tnTimeout))).append("\"");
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

    /** [2026-12-21 N-02] 解析 timeout（毫秒），非法值回退默认值并夹到 [min,max]。 */
    private static long parseTimeout(String path, long def, long min, long max) {
        String ts = param(path, "timeout");
        if (ts == null || ts.trim().isEmpty()) return def;
        try {
            long v = Long.parseLong(ts.trim());
            if (v < min) return min;
            if (v > max) return max;
            return v;
        } catch (Throwable ignored) {
            return def;
        }
    }

    /**
     * 2026-12-19 开机快速 ADB（需当前每日 token；仅本机回环）：
     * GET /api/boot-adb?t=&op=status|enable|disable|run
     * status 返回开关与最近一次执行结果；enable/disable 持久切换下次开机是否自动开启；run 立即同步执行一次快速流程。
     * 只走 DF 快速原语，不调用通用慢 pump；不触碰车锁/哨兵/车控。
     */
    private String handleBootAdb(HttpRequest req) {
        try {
            String op = param(req.path, "op");
            if (op == null || op.isEmpty()) op = "status";
            if ("status".equalsIgnoreCase(op)) {
                return BootAdbRuntime.statusJson(appCtx);
            }
            if ("enable".equalsIgnoreCase(op) || "disable".equalsIgnoreCase(op)) {
                boolean on = "enable".equalsIgnoreCase(op);
                if (!BootAdbRuntime.setEnabled(appCtx, on)) return linkError(500, "save boot-adb config failed");
                return BootAdbRuntime.statusJson(appCtx);
            }
            if ("run".equalsIgnoreCase(op)) {
                // [2026-12-22] c11d 运行时 BootAdb 的 pump 路径会 kill c11d；直接拒绝，待重启/停止 c11d 后再用。
                if (com.c11.cartool.C11dChannel.isAvailable()) {
                    return linkError(1631, "c11d 常驻服务正在运行，已阻止 BootAdb run（会杀 c11d）；待 c11d 停止或重启后再用");
                }
                boolean force = "1".equals(param(req.path, "force"));
                BootAdbManager.Result r = BootAdbRuntime.runBlocking(appCtx, force);
                return r.toJson();
            }
            return linkError(400, "op must be status|enable|disable|run");
        } catch (Throwable t) {
            return linkError(500, String.valueOf(t));
        }
    }

    private String handleFuse(String path) {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        boolean ok = true;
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
            ok = false;
            sb.append(",\"error\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        if (!ok) sb.replace(0, "{\"success\":true".length(), "{\"success\":false");
        return sb.append("}").toString();
    }

    /**
     * [v0.1.2] 车辆信息 API —— 把 SystemSdkBridge 已封装的方法通过 HTTP 暴露。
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
    /** [v0.1.3] 解析逗号分隔的整数列表。 */
    private static int[] parseIntList(String s, int[] fallback) {
        if (s == null || s.trim().isEmpty()) return fallback;
        String[] parts = s.split(",");
        int[] out = new int[parts.length];
        int n = 0;
        for (String p : parts) {
            try { out[n++] = Integer.parseInt(p.trim()); } catch (Throwable ignored) { }
        }
        if (n == 0) return fallback;
        int[] r = new int[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }

    /** [v0.1.3] 采样秒数限幅（pump 通道慢，上限 60）。 */
    private static int clampSec(int s) {
        if (s < 3) return 3;
        if (s > 60) return 60;
        return s;
    }

    /**
     * [v0.2.0] 车辆动态状态 API —— 转向灯/车速/档位/方向盘。
     *
     * <h3>为什么在底座</h3>
     * 应用自己去订阅 SOME/IP 会各写各的；放底座统一提供，
     * 底座升级（发现更准的信号）后所有应用自动受益。
     *
     * <h3>用法</h3>
     * <pre>
     *   /api/state                     全部状态
     *   /api/state?what=turn           只读转向灯（最快）
     *   /api/state?what=speed          只读车速
     *   /api/state?what=gear           只读档位
     *   /api/state?what=steering       方向盘
     *   /api/state?refresh=1           忽略 2 秒缓存强制重采
     * </pre>
     *
     * <h3>返回</h3>
     * <pre>
     * {"success":true,"turn":"left|right|off|hazard|unknown",
     *  "speed":-1,"gear":"1","steeringAngle":12.5,"steeringTorque":0.3,
     *  "ts":1700000000000,"raw":{"9106":"1",...}}
     * </pre>
     */
    private String handleState(String path) {
        try {
            /*
             * ★★★ [v0.3.0] 迂回接口：Settings.Global 读取
             *
             * 上机实测（报告 2026-12-14）：SOME/IP 需要 system_app/platform_app 域，
             * 普通 App 连不上 vsomeip（avc denied）。
             * 但零跑的 system_app 应用会把数据写进 Settings.Global，
             * 而 Settings.Global 任何 App 都能读 → 不需要提权。
             *
             * 实测可读：gear_level / redlight_state / redlight_remaining_second /
             *   camera_overspeed / C11CarFault / C11AdasCarFault / C11NapTireFault 等 22 个信号。
             * 局限：转向灯（9106/9107）不在 Settings.Global 里。
             */
            /*
             * ★★★ [v0.6.0] 氛围灯控制（远程可验证的动作）
             *
             * 用法：
             *   /api/state?light=255,0,0     → 红色
             *   /api/state?light=0,255,0     → 绿色
             *   /api/state?light=0,0,255     → 蓝色
             *   /api/state?light=0,0,0       → 关闭
             *   /api/state?light=255,0,0,100 → 带亮度
             *
             * 成功返回 status=112（服务端成功码）
             */
            String lightStr = param(path, "light");
            if (lightStr != null && !lightStr.isEmpty()) {
                // [2026-12-21 负责人决定] 恢复通用底层动作通道（氛围灯）；token 校验由 tokenRequired 保证。
                try {
                    String[] p = lightStr.split(",");
                    int r = Integer.parseInt(p[0].trim());
                    int g = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
                    int b = p.length > 2 ? Integer.parseInt(p[2].trim()) : 0;
                    int a = p.length > 3 ? Integer.parseInt(p[3].trim()) : 0;
                    String res = com.c11.cartool.LeapmotorBridge.setAmbientLight(r, g, b, a);
                    Logger.info(TAG, "氛围灯 setRgb(" + r + "," + g + "," + b + "," + a + ") = " + res);
                    return res;
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\"}";
                }
            }

            String src = param(path, "source");

            /*
             * ★★★ [v0.3.0] SOME/IP 订阅缓存（App 层 SD 订阅器写入）
             *
             * 不需提权、不需命令泵，App 常驻 Service 里做纯 UDP SD 订阅。
             */
            if ("someip".equals(src)) {
                String what = param(path, "what");
                if (what != null) {
                    try {
                        int evt = Integer.parseInt(what.trim());
                        String v = com.c11.cartool.someip.SdCache.get(0x8011, evt);
                        if (v == null) v = com.c11.cartool.someip.SdCache.get(0x1062, evt);
                        return "{\"success\":" + (v != null) + ",\"source\":\"someip\",\"event\":"
                                + evt + ",\"value\":" + (v == null ? "null" : "\"" + esc(v) + "\"") + "}";
                    } catch (Throwable ignored) { }
                }
                String json = com.c11.cartool.someip.SdCache.toJson();
                com.c11.cartool.someip.SdSubscriber sub =
                        com.c11.cartool.PrivilegeService.getSdSubscriber();
                String status = "{\"running\":" + (sub != null && sub.isRunning())
                        + ",\"received\":" + (sub == null ? 0 : sub.getEventCount())
                        + ",\"localIp\":\"" + (sub == null ? "?" : sub.getLocalIp()) + "\"}";
                return json.substring(0, json.length() - 1) + ",\"sub\":" + status + "}";
            }

            if ("settings".equals(src) || "all".equals(src)) {
                String what = param(path, "what");
                if (what != null) {
                    String v = com.c11.cartool.vehicle.SettingsVehicleSource
                            .get(appCtx, what);
                    return "{\"success\":" + (v != null) + ",\"source\":\"settings\",\"key\":\""
                            + esc(what) + "\",\"value\":" + (v == null ? "null" : "\"" + esc(v) + "\"") + "}";
                }
                return com.c11.cartool.vehicle.SettingsVehicleSource.readAll(appCtx);
            }
            if ("raw".equals(src)) {
                // [2026-12-22] 全量 SOME/IP 原始事件最新值快照（raw.someip.<evt> → payload hex 等）
                try {
                    ActiveLinkManager am = ActiveLinkManager.getInstance();
                    Map<String, Object> r = new java.util.LinkedHashMap<>();
                    r.put("success", true);
                    r.put("source", "raw-snapshot");
                    r.put("ts", System.currentTimeMillis());
                    r.put("count", am.rawEventCount());
                    r.put("updatedAt", am.rawUpdatedAt());
                    r.put("raw", am.snapshotRaw());
                    return MiniJson.stringify(r);
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\"}";
                }
            }
            if ("live".equals(src)) {
                // [2026-12-18] 只读调试：ActiveLink 常驻事件流的内存快照（不采样、不 pump）
                try {
                    ActiveLinkManager am = ActiveLinkManager.getInstance();
                    Map<String, Object> r = new java.util.LinkedHashMap<>();
                    r.put("success", true);
                    r.put("source", "live-snapshot");
                    r.put("ts", System.currentTimeMillis());
                    r.put("daemonActive", LinkDaemonManager.getInstance(appCtx).isActive());
                    Map<String, Object> sig = am.snapshotSignals();
                    Map<String, Object> tel = am.snapshotTelemetry();
                    long nowMs = System.currentTimeMillis();
                    Map<String, Object> ages = new java.util.LinkedHashMap<>();
                    ages.put("turnMs", ageOf(am.signalUpdatedAt("signal.turn"), nowMs));
                    ages.put("gearMs", ageOf(Math.max(am.telemetryFieldUpdatedAt("gear"),
                            am.signalUpdatedAt("signal.gear")), nowMs));
                    ages.put("speedMs", ageOf(am.telemetryFieldUpdatedAt("speed"), nowMs));
                    ages.put("steeringMs", ageOf(am.telemetryFieldUpdatedAt("steeringAngle"), nowMs));
                    ages.put("lockedMs", ageOf(am.telemetryFieldUpdatedAt("locked"), nowMs));
                    r.put("fieldAgeMs", ages);
                    r.put("signals", sig);
                    r.put("telemetry", tel);
                    return MiniJson.stringify(r);
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t)) + "\"}";
                }
            }

            String what = param(path, "what");
            String refresh = param(path, "refresh");
            boolean force = "1".equals(refresh);

            com.c11.cartool.vehicle.VehicleState.Snapshot s =
                    com.c11.cartool.vehicle.VehicleState.read(force);

            // 只读单项（快速路径）
            if (what != null) {
                StringBuilder sb = new StringBuilder("{\"success\":true");
                sb.append(",\"what\":\"").append(esc(what)).append("\"");
                if ("turn".equals(what)) {
                    sb.append(",\"turn\":\"").append(s.turn).append("\"");
                } else if ("speed".equals(what)) {
                    sb.append(",\"speed\":").append(s.speed);
                } else if ("gear".equals(what)) {
                    sb.append(",\"gear\":\"").append(esc(s.gear)).append("\"");
                } else if ("lock".equals(what) || "locked".equals(what)) {
                    sb.append(",\"locked\":");
                    if ("locked".equals(s.lock)) sb.append("true");
                    else if ("unlocked".equals(s.lock)) sb.append("false");
                    else sb.append("null");
                } else if ("steering".equals(what)) {
                    sb.append(",\"steeringAngle\":")
                      .append(Double.isNaN(s.steeringAngle) ? "null" : s.steeringAngle);
                    sb.append(",\"steeringTorque\":")
                      .append(Double.isNaN(s.steeringTorque) ? "null" : s.steeringTorque);
                } else {
                    return "{\"success\":false,\"error\":\"未知 what: "
                            + esc(what) + "\",\"code\":1701}";
                }
                sb.append(",\"ts\":").append(s.ts).append("}");
                return sb.toString();
            }

            return s.toJson();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                    + "\",\"code\":1702}";
        }
    }

    /**
     * [v0.2.0] 方控接管 API —— 12 个方向盘按键的三种接管模式。
     *
     * <h3>用法</h3>
     * <pre>
     *   /api/wheel                                   状态 + 全部按键 + 映射
     *   /api/wheel?mode=pass                         只旁听，不干预原厂
     *   /api/wheel?mode=forward&target=com.xxx       按键转发给指定 App
     *   /api/wheel?mode=custom                       自定义动作模式
     *   /api/wheel?key=4112&action=launch:com.xxx    注册按键动作
     *   /api/wheel?key=4112&action=media:playpause   媒体键
     *   /api/wheel?key=4112&action=publish:36931,45102,1   SOME/IP
     *   /api/wheel?key=4112&action=exec:input%20keyevent%20126
     *   /api/wheel?test=4112                         模拟按一次（调试）
     *   /api/wheel?clear=1                           清除所有映射
     * </pre>
     *
     * <h3>动作语法</h3>
     * <pre>
     *   launch:com.pkg          唤起 App
     *   media:play|pause|playpause|next|prev|stop   标准媒体键
     *   publish:service,event,value                 发 SOME/IP
     *   exec:任意shell命令                           执行命令
     * </pre>
     */
    private String handleWheel(String path) {
        try {
            String modeS = param(path, "mode");
            String target = paramDecoded(path, "target");
            String keyS = param(path, "key");
            String action = paramDecoded(path, "action");
            String clearS = param(path, "clear");
            String testS = param(path, "test");

            // 清除
            if ("1".equals(clearS)) {
                com.c11.cartool.vehicle.WheelService.clearActions();
                return "{\"success\":true,\"action\":\"clear\"," +
                        "\"detail\":" + com.c11.cartool.vehicle.WheelService.toJson() + "}";
            }

            // 设模式
            if (modeS != null) {
                boolean ok = com.c11.cartool.vehicle.WheelService.setMode(modeS);
                if (target != null) {
                    com.c11.cartool.vehicle.WheelService.setForwardTarget(target);
                }
                return "{\"success\":" + ok + ",\"action\":\"set_mode\"," +
                        "\"detail\":" + com.c11.cartool.vehicle.WheelService.toJson() + "}";
            }

            // 只设转发目标
            if (target != null && keyS == null) {
                com.c11.cartool.vehicle.WheelService.setForwardTarget(target);
                return "{\"success\":true,\"action\":\"set_target\"," +
                        "\"detail\":" + com.c11.cartool.vehicle.WheelService.toJson() + "}";
            }

            // 注册按键动作
            if (keyS != null) {
                int evt;
                try { evt = Integer.parseInt(keyS.trim()); }
                catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"key 必须是整数\",\"code\":1711}";
                }
                com.c11.cartool.vehicle.WheelService.setKeyAction(evt, action);
                return "{\"success\":true,\"action\":\"set_key\"," +
                        "\"detail\":" + com.c11.cartool.vehicle.WheelService.toJson() + "}";
            }

            // 模拟触发（调试用）
            if (testS != null) {
                int evt = Integer.parseInt(testS.trim());
                String r = com.c11.cartool.vehicle.WheelService.handle(evt);
                return "{\"success\":true,\"action\":\"test\",\"evt\":" + evt
                        + ",\"result\":\"" + esc(r) + "\"}";
            }

            // 默认：返回状态
            return com.c11.cartool.vehicle.WheelService.toJson();
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                    + "\",\"code\":1712}";
        }
    }

    /**
     * [v0.2.0] 录像生命周期 API —— 存储管理、自动清理、重要标记。
     *
     * <h3>为什么在底座</h3>
     * 录像应用只管"录"，"存不下怎么办"统一由底座管理，
     * 应用换了也不用重写清理逻辑。
     *
     * <h3>用法</h3>
     * <pre>
     *   /api/record                          用量 + 片段列表
     *   /api/record?dir=/sdcard/C11Dvr       设置录像目录
     *   /api/record?high=90&low=80           设置水位
     *   /api/record?clean=1                  手动清理
     *   /api/record?canrecord=1              能否继续录（自动清理后判断）
     *   /api/record?mark=clip.mp4&keep=1     标记重要（永不自动删）
     *   /api/record?mark=clip.mp4&keep=0     取消标记
     *   /api/record?del=clip.mp4&force=1     删除片段
     *   /api/record?clips=50                 只列片段（默认20）
     * </pre>
     */
    private String handleRecord(String path) {
        try {
            String dirS = paramDecoded(path, "dir");
            String highS = param(path, "high");
            String lowS = param(path, "low");
            String cleanS = param(path, "clean");
            String canS = param(path, "canrecord");
            String markS = paramDecoded(path, "mark");
            String keepS = param(path, "keep");
            String delS = paramDecoded(path, "del");
            String forceS = param(path, "force");
            String clipsS = param(path, "clips");

            if (dirS != null) {
                com.c11.cartool.vehicle.RecordService.setDir(dirS);
            }
            if (highS != null) {
                int h = Integer.parseInt(highS.trim());
                int l = lowS != null ? Integer.parseInt(lowS.trim())
                        : com.c11.cartool.vehicle.RecordService.lowWater();
                com.c11.cartool.vehicle.RecordService.setWater(h, l);
            }

            // 手动清理
            if ("1".equals(cleanS)) {
                int n = com.c11.cartool.vehicle.RecordService.autoClean();
                return "{\"success\":true,\"action\":\"clean\",\"deleted\":" + n
                        + ",\"usage\":" + com.c11.cartool.vehicle.RecordService.usage().toJson()
                        + "}";
            }

            // 能否继续录
            if ("1".equals(canS)) {
                boolean ok = com.c11.cartool.vehicle.RecordService.canContinue();
                return "{\"success\":true,\"canRecord\":" + ok
                        + ",\"usage\":" + com.c11.cartool.vehicle.RecordService.usage().toJson()
                        + "}";
            }

            // 标记重要
            if (markS != null) {
                boolean keep = !"0".equals(keepS);
                boolean ok = com.c11.cartool.vehicle.RecordService
                        .markImportant(markS, keep);
                return "{\"success\":" + ok + ",\"action\":\"mark\",\"clip\":\""
                        + esc(markS) + "\",\"important\":" + keep + "}";
            }

            // 删除
            if (delS != null) {
                boolean force = "1".equals(forceS);
                boolean ok = com.c11.cartool.vehicle.RecordService.delete(delS, force);
                return "{\"success\":" + ok + ",\"action\":\"delete\",\"clip\":\""
                        + esc(delS) + "\"}";
            }

            // 默认：用量 + 片段
            int maxClips = 20;
            if (clipsS != null) {
                try { maxClips = Integer.parseInt(clipsS.trim()); }
                catch (Throwable ignored) { }
            }
            if (maxClips > 200) maxClips = 200;
            return com.c11.cartool.vehicle.RecordService.toJson(maxClips);
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                    + "\",\"code\":1721}";
        }
    }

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
        // 防御性隔离：即使将来调用点变化，native=2/畸形 native/实验操作键也绝不落入旧发布或采样。
        if (com.c11.cartool.someip.SomeIpRoute.classify(path)
                != com.c11.cartool.someip.SomeIpRoute.Kind.LEGACY_SOMEIP) {
            return "{\"success\":false,\"code\":1720,\"field\":\"native\",\"status\":\"BAD_ARGS\","
                    + "\"error\":\"该请求须由 native=2 实验入口校验，旧发布/采样拒绝执行\"}";
        }
        try {
            String deploy = param(path, "deploy");
            String raw = param(path, "raw");
            String collectS = param(path, "collect");
            String wheelS = param(path, "wheel");

            /*
             * ★★★ [v0.7.0] 原生发布（已上机验证）
             *
             * 用 leap_someip_pub（零跑封装）真正注册到 vsomeip 并 notify。
             * 必须在 leapmotor 域执行（命令泵）。
             *
             * 上机实测日志（logcat）：
             *   Initializing vsomeip application "car_main_pub"
             *   Client [9004] is connecting to [0] at /mnt/vsomeip/vsomeip-0
             *   SomeipPub: someip is registered          ← 关键成功标志
             *
             * 参数：
             *   ?native=1&event=1004&service=32785&instance=32786&group=32768&app=car_main_pub&value=1
             */
            // [rc.20] 仅单值 native=1 走旧发布链；缺失 native 的历史 publish/采样/help 继续原逻辑。
            String nativeS = com.c11.cartool.someip.SomeIpRoute.legacyNativeValue(path);
            if ("1".equals(nativeS)) {
                String nApp  = param(path, "app");
                String nSvc  = param(path, "service");
                String nInst = param(path, "instance");
                String nGrp  = param(path, "group");
                String nEvt  = param(path, "event");
                String nVal  = paramDecoded(path, "value");
                /*
                 * ★ [v1.1.0] 可选：发送前先 force-stop 这些包（逗号分隔）。
                 *   有些 app 会长期占着某个 appName 的 vsomeip 注册（例如系统场景应用
                 *   占着 meditation_pub），不先停掉的话，我们 offer 会被 vsomeip
                 *   或对端拒绝。这是通用预处理，不绑定任何具体服务。
                 *   例：&prestop=com.leapmotor.meditation
                 */
                String nPre  = param(path, "prestop");
                if (nEvt == null || nSvc == null) {
                    return "{\"success\":false,\"error\":\"native 模式需要 service 和 event\",\"code\":1710}";
                }
                /*
                 * ★★★ [rc.16] 通用性总线底座加固（native 发布）：
                 *   1) 所有参数先白名单校验（appName/十进制 16-bit ID/value 字节数/prestop 包名），
                 *      非法输入直接 JSON error（success:false + code 1711..1717），不再拼进 shell；
                 *   2) 通过校验的参数仍统一做 POSIX 单引号转义（PubinitGuard.shQuote），
                 *      value 原样传给 helper（旧实现会删引号、把空格改成下划线，破坏 payload）；
                 *   3) 结果不再用 "notify returned" 直接判 success：pubinit.log 只含 helper 自身输出，
                 *      库内 "someip is registered" / "State is not registered..." 只进 logcat；
                 *      因此同一条特权命令末尾追加抓取本次 logcat 窗口，由 PubinitResultParser 综合判定；
                 *      success=true 仅当 helper 流程完整 + 本次 logcat 确认注册成功 + 无已知失败。
                 *   详见 docs/reference/reverse/REV_LIBSOMEIP_REPORT.md 与 docs/releases/C11Privilege-v0.9.0-rc.16.md。
                 */
                com.c11.cartool.someip.PubinitGuard.Params np;
                try {
                    np = com.c11.cartool.someip.PubinitGuard.validateNative(
                            nApp, nSvc, nInst, nGrp, nEvt, nVal, nPre);
                } catch (com.c11.cartool.someip.PubinitGuard.ValidationError ve) {
                    return "{\"success\":false,\"error\":\"" + esc(ve.getMessage())
                            + "\",\"code\":" + ve.code + "}";
                }
                String a = np.app;
                String v = np.value;
                String cmd = com.c11.cartool.someip.PubinitGuard.buildCommand(np);

                // [2026-12-22] native 发布需要特权通道；c11d 不在时后台拉起 c11d（本次仍走 pump，后续 native 走 c11d 毫秒级），
                // 同时避免每次 native 发布都被 pump 的 15–25s 延迟拖慢。
                if (!com.c11.cartool.C11dChannel.isAvailable()
                && !com.c11.cartool.C11dBootstrap.isRunning()
                && !com.c11.cartool.C11dBootstrap.wasReadyWithin(90000L)) {
                    // [rc.10] 刚就绪 90s 内不触发 bootstrap
                    try { com.c11.cartool.C11dBootstrap.requestAsync(appCtx); } catch (Throwable ignored) { }
                }

                /*
                 * [rc.16] 旧日志防护：删除前记录旧文件 mtime/长度；删除后若仍存在则把旧快照交给 parser，
                 * 与运行后的 mtime+长度比对（相同→stale）。另以本次 runStartMs 为界校验 mtime 与 logcat 行时间窗。
                 */
                java.io.File logFile = new java.io.File(com.c11.cartool.someip.PubinitGuard.HELPER_LOG);
                java.io.File consoleFile = new java.io.File(com.c11.cartool.someip.PubinitGuard.CONSOLE_LOG);
                boolean prevExists = logFile.exists();
                long prevMtime = prevExists ? logFile.lastModified() : 0L;
                long prevLen = prevExists ? logFile.length() : 0L;
                try { logFile.delete(); } catch (Throwable ignored) { }
                try { consoleFile.delete(); } catch (Throwable ignored) { }
                boolean prevStill = prevExists && logFile.exists();
                long runStartMs = System.currentTimeMillis();
                Sh.Result sr = Sh.run(cmd, 120000);
                /* ★ pubinit 自己写 /sdcard/.c/pubinit.log（不是 stdout）；库内日志只进 logcat（同命令末尾抓取） */
                /*
                 * [0.10.1 实车根因] Sh.readTextFile 只读前 64KiB：本次 console 实际 103260B，
                 * 注册成功行位于第 101121 字节，旧前缀只到 helper 启动前，导致真实成功被误判 unverified。
                 * 改为完整有界读取；截断显式标记并拒绝当作完整证据；同时读取本次 helper PID，
                 * 供解析器排除同机 com.lp.carvoice（也打印 SomeipPub unregistered）的日志污染。
                 */
                final int maxHelperLogBytes = 512 * 1024;
                final int maxConsoleLogBytes = 2 * 1024 * 1024;
                com.c11.cartool.someip.LogFileReader.Result helperRead = null;
                try {
                    helperRead = com.c11.cartool.someip.LogFileReader.readUtf8(logFile, maxHelperLogBytes);
                } catch (Throwable ignored) { }
                String log = helperRead == null ? null : helperRead.text;
                if ((log == null || log.isEmpty()) && !logFile.exists()) log = null;
                com.c11.cartool.someip.LogFileReader.Result consoleRead = null;
                try {
                    if (consoleFile.exists()) {
                        consoleRead = com.c11.cartool.someip.LogFileReader.readUtf8(consoleFile, maxConsoleLogBytes);
                    }
                } catch (Throwable ignored) { }
                String consoleLog = consoleRead == null ? null : consoleRead.text;
                long helperPid = 0L;
                try {
                    java.io.File pidFile = new java.io.File(com.c11.cartool.someip.PubinitGuard.HELPER_PID_FILE);
                    if (pidFile.exists()) {
                        com.c11.cartool.someip.LogFileReader.Result pidRead =
                                com.c11.cartool.someip.LogFileReader.readUtf8(pidFile, 64);
                        if (!pidRead.truncated) {
                            long parsed = Long.parseLong(pidRead.text.trim());
                            if (parsed > 0L) helperPid = parsed;
                        }
                    }
                } catch (Throwable ignored) { helperPid = 0L; }
                com.c11.cartool.someip.PubinitResultParser.Input pin =
                        new com.c11.cartool.someip.PubinitResultParser.Input();
                pin.helperLog = log;
                pin.consoleLog = consoleLog;
                pin.consoleLogTruncated = consoleRead != null && consoleRead.truncated;
                pin.helperPid = helperPid;
                pin.runStartMs = runStartMs;
                pin.helperLogMtimeMs = log != null ? logFile.lastModified() : 0L;
                pin.helperLogLength = log != null ? logFile.length() : 0L;
                pin.previousLogStillPresent = prevStill;
                pin.previousLogMtimeMs = prevMtime;
                pin.previousLogLength = prevLen;
                com.c11.cartool.someip.PubinitResultParser.Result pr =
                        com.c11.cartool.someip.PubinitResultParser.parse(pin);

                StringBuilder sb = new StringBuilder();
                sb.append("{\"success\":").append(pr.success);
                sb.append(",\"mode\":\"native\"");
                sb.append(",\"status\":\"").append(esc(pr.status)).append("\"");
                sb.append(",\"app\":\"").append(esc(a)).append("\"");
                sb.append(",\"service\":").append(np.service);
                sb.append(",\"instance\":").append(np.instance);
                sb.append(",\"group\":").append(np.group);
                sb.append(",\"event\":").append(np.event);
                sb.append(",\"value\":\"").append(esc(v)).append("\"");
                /* 兼容旧字段：notified=helper 打印了 notify returned（原始事实）；registered 仅在真成功时为 true */
                sb.append(",\"registered\":").append(pr.registered);
                sb.append(",\"notified\":").append(pr.notified);
                /* [rc.16] 新增可观测字段：attempted/deliveryKnown/helperCompleted/evidence/registrationEvidence/warnings */
                sb.append(",\"attempted\":").append(pr.attempted);
                sb.append(",\"deliveryKnown\":").append(pr.deliveryKnown);
                sb.append(",\"helperCompleted\":").append(pr.helperCompleted);
                sb.append(",\"evidence\":\"").append(esc(pr.evidence)).append("\"");
                sb.append(",\"registrationEvidence\":\"").append(esc(pr.registrationEvidence)).append("\"");
                sb.append(",\"warnings\":[");
                for (int wi = 0; wi < pr.warnings.size(); wi++) {
                    if (wi > 0) sb.append(",");
                    sb.append("\"").append(esc(pr.warnings.get(wi))).append("\"");
                }
                sb.append("]");
                if (pr.errorCode != null) {
                    sb.append(",\"errorCode\":\"").append(esc(pr.errorCode)).append("\"");
                    sb.append(",\"error\":\"").append(esc(pr.error == null ? pr.errorCode : pr.error)).append("\"");
                } else {
                    sb.append(",\"errorCode\":null");
                }
                sb.append(",\"channel\":\"").append(esc(sr.channel == null ? "" : sr.channel)).append("\"");
                sb.append(",\"helperPid\":").append(helperPid);
                sb.append(",\"consoleTruncated\":").append(consoleRead != null && consoleRead.truncated);
                sb.append(",\"exit\":").append(sr.exit);
                sb.append(",\"timeout\":").append(sr.timeout);
                sb.append(",\"incomplete\":").append(sr.incomplete);
                sb.append(",\"channelFailed\":").append(sr.channelFailed);
                sb.append(",\"log\":\"").append(esc(log == null ? "" : (log.length() > 800 ? log.substring(log.length() - 800) : log))).append("\"");
                sb.append(",\"consoleTail\":\"").append(esc(pr.consoleCaptured
                        ? (consoleLog.length() > 800 ? consoleLog.substring(consoleLog.length() - 800) : consoleLog)
                        : "")).append("\"");
                sb.append("}");
                return sb.toString();
            }

            // ---- 发布（publish）—— 完全通用的 SOME/IP 发送 ----
            String evtS = param(path, "event");        // eventId（必填）
            String svcS = param(path, "service");      // serviceId（必填）
            String valueS = paramDecoded(path, "value");  // payload
            String cntS = param(path, "count");        // 重复次数
            String tgtS = paramDecoded(path, "targets"); // 自定义目标

            // 无参 → 自描述（不含任何预设事件，只说明怎么用）
            String daemonOpSelf = param(path, "daemon");
            if (deploy == null && collectS == null && wheelS == null
                    && evtS == null && daemonOpSelf == null
                    && param(path, "s_svc") == null && param(path, "s_event") == null) {
                return "{\"success\":true,\"endpoint\":\"/api/someip\","
                        + "\"about\":\"通用 SOME/IP 发布/采样。发什么由调用方决定。\","
                        + "\"publish\":{"
                        + "\"required\":[\"service\",\"event\"],"
                        + "\"optional\":[\"value\",\"count\",\"targets\"],"
                        + "\"example\":\"?service=36913&event=1005&value=1\","
                        + "\"value_formats\":\"普通字符串 | hex:0A0B (二进制)\","
                        + "\"count\":\"1-50，默认1\","
                        + "\"targets\":\"ip:port,ip:port（默认用内置6个已知地址）\"},"
                        + "\"collect\":{"
                        + "\"media\":\"★媒体键（上一曲/下一曲/暂停/档位）\","
                        + "\"wheel\":\"方向盘12个按键\","
                        + "\"nap\":\"辅助驾驶\","
                        + "\"face\":\"人脸/DMS\","
                        + "\"remote\":\"MQTT远控（哨兵/遥控泊车）\","
                        + "\"icu\":\"仪表盘（续航/电池）\","
                        + "\"gps\":\"GPS/流量\","
                        + "\"voice\":\"语音服务\","
                        + "\"collect\":\"核心CAN信号\","
                        + "\"s_svc&s_inst&s_group&s_event&seconds\":\"通用采样\"},"
                        + "\"services\":{"
                        + "\"CAN\":{\"id\":\"36931/36932/17424\",\"hex\":\"0x9043/0x9044/0x4410\"},"
                        + "\"WHEEL\":{\"id\":\"4353/20737/18176\",\"hex\":\"0x1101/0x5101/0x4700\"},"
                        + "\"FACE\":{\"id\":\"4354/20738/18178\",\"hex\":\"0x1102/0x5102/0x4702\"},"
                        + "\"NAP\":{\"id\":\"4357/32768/36864\",\"hex\":\"0x1105/0x8000/0x9000\"},"
                        + "\"CHARGE\":{\"id\":\"4145/20529/17664\",\"hex\":\"0x1031/0x5031/0x4500\"},"
                        + "\"CARCTRL\":{\"id\":\"28673/28674/28928\",\"hex\":\"0x7001/0x7002/0x7100\"},"
                        + "\"ICU\":{\"id\":\"4161/20545/17920\",\"hex\":\"0x1041/0x5041/0x4600\"},"
                        + "\"REMOTE\":{\"id\":\"4209/20593/16497\",\"hex\":\"0x1071/0x5071/0x4071\"},"
                        + "\"AG35\":{\"id\":\"4195/20579/16481\",\"hex\":\"0x1063/0x5063/0x4061\"}},"
                        + "\"media_keys\":{\"45102\":\"上一曲\",\"45103\":\"下一曲\","
                        + "\"45108\":\"暂停\",\"1110\":\"档位\"},"
                        + "\"wheel_keys\":{\"4105\":\"音量滚轮\",\"4112\":\"音乐键\","
                        + "\"4114\":\"语音\",\"4115\":\"自定义\",\"4116\":\"自动泊车\","
                        + "\"4118\":\"静音\",\"4119\":\"低速提示\",\"4120\":\"解锁\","
                        + "\"4128\":\"后视镜\",\"4129\":\"静音精简\",\"4130\":\"息屏\",\"4131\":\"360环视\"},"
                        + "\"docs\":\"docs/CAN_SIGNALS.json (2534个信号) + SOMEIP_SERVICES.json (12服务/47事件)\","
                        + "\"daemon\":{"
                        + "\"desc\":\"★常驻订阅（持续累积，非快照）\","
                        + "\"start\":\"?daemon=start&preset=media|wheel|nap|face|remote|icu|gps|voice|can\","
                        + "\"custom\":\"?daemon=start&preset=custom&args=-s 36931 -i 36932 -g 17424 -e 1110\","
                        + "\"stop\":\"?daemon=stop\","
                        + "\"status\":\"?daemon=status\","
                        + "\"snapshot\":\"?daemon=snapshot&lines=500  取每个事件最后值\","
                        + "\"tail\":\"?daemon=tail&lines=30  取原始尾部\"},"
                        + "\"engine\":\"?engine=1 强制 app_process（推荐）| 2 强制原生\","
                        + "\"need_root\":false}";
            }

            // 发布（必须同时给 service 和 event）
            if (evtS != null) {
                if (svcS == null) {
                    return "{\"success\":false,\"error\":\"publish 需要 service 参数\","
                            + "\"code\":1602}";
                }
                int evt, svc;
                try {
                    evt = Integer.parseInt(evtS.trim());
                    svc = Integer.parseInt(svcS.trim());
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"service/event 必须是整数\","
                            + "\"code\":1603}";
                }
                String val = (valueS != null && !valueS.isEmpty()) ? valueS : "1";
                int cnt = 1;
                if (cntS != null) {
                    try { cnt = Integer.parseInt(cntS.trim()); } catch (Throwable ignored) { }
                }
                int sent = com.c11.cartool.someip.SomeIpPublisher
                        .publish(svc, evt, val, cnt, tgtS);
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

            // ---- 常驻订阅（P4）----
            String daemonOp = param(path, "daemon");   // start/stop/status/snapshot/tail
            if (daemonOp != null) {
                try {
                    if ("start".equals(daemonOp)) {
                        String preset = param(path, "preset");
                        String custom = paramDecoded(path, "args");
                        if (preset == null) preset = "media";
                        String r = com.c11.cartool.someip.SomeIpDaemon
                                .start(appCtx, preset, custom);
                        return "{\"success\":" + r.startsWith("OK")
                                + ",\"action\":\"daemon_start\",\"preset\":\""
                                + esc(preset) + "\",\"result\":\"" + esc(r) + "\"}";
                    } else if ("stop".equals(daemonOp)) {
                        String r = com.c11.cartool.someip.SomeIpDaemon.stop();
                        return "{\"success\":true,\"action\":\"daemon_stop\",\"result\":\""
                                + esc(r) + "\"}";
                    } else if ("status".equals(daemonOp)) {
                        boolean run = com.c11.cartool.someip.SomeIpDaemon.isRunning();
                        int cnt = com.c11.cartool.someip.SomeIpDaemon.eventCount();
                        String pid = com.c11.cartool.someip.SomeIpDaemon.readPid();
                        return "{\"success\":true,\"action\":\"daemon_status\","
                                + "\"running\":" + run + ",\"pid\":\"" + esc(pid)
                                + "\",\"events\":" + cnt
                                + ",\"presets\":[\"media\",\"wheel\",\"nap\",\"face\","
                                + "\"remote\",\"icu\",\"gps\",\"voice\",\"can\",\"custom\"]"
                                + "}";
                    } else if ("snapshot".equals(daemonOp)) {
                        String n = param(path, "lines");
                        int lines = 500;
                        if (n != null) {
                            try { lines = Integer.parseInt(n.trim()); } catch (Throwable ignored) { }
                        }
                        java.util.Map<Integer, String> m = com.c11.cartool.someip.SomeIpDaemon
                                .snapshot(lines);
                        StringBuilder sb2 = new StringBuilder("{\"success\":true");
                        sb2.append(",\"action\":\"daemon_snapshot\",\"count\":").append(m.size());
                        sb2.append(",\"signals\":{");
                        boolean first2 = true;
                        for (java.util.Map.Entry<Integer, String> e : m.entrySet()) {
                            if (!first2) sb2.append(",");
                            first2 = false;
                            sb2.append("\"").append(e.getKey()).append("\":\"")
                               .append(esc(e.getValue())).append("\"");
                        }
                        sb2.append("}}");
                        return sb2.toString();
                    } else if ("tail".equals(daemonOp)) {
                        String n = param(path, "lines");
                        int lines = 30;
                        if (n != null) {
                            try { lines = Integer.parseInt(n.trim()); } catch (Throwable ignored) { }
                        }
                        String t = com.c11.cartool.someip.SomeIpDaemon.tail(lines);
                        return "{\"success\":true,\"action\":\"daemon_tail\",\"raw\":\""
                                + esc(t) + "\"}";
                    } else {
                        return "{\"success\":false,\"error\":\"未知 daemon 操作\",\"code\":1605}";
                    }
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"" + esc(String.valueOf(t))
                            + "\",\"code\":1606}";
                }
            }

            // ---- 采样 ----
            String mediaS = param(path, "media");   // 媒体键（上一/下一/暂停/档位）
            String voiceS = param(path, "voice");   // 语音
            String mqttS  = param(path, "mqtt");    // MQTT
            String icuS   = param(path, "icu");     // 仪表
            String napS   = param(path, "nap");     // 辅助驾驶
            String faceS  = param(path, "face");    // 人脸
            String remS   = param(path, "remote");  // MQTT 远控
            String gpsS   = param(path, "gps");     // GPS/网络
            String gSvc = param(path, "s_svc");     // 通用采样 service
            String gInst = param(path, "s_inst");
            String gGroup = param(path, "s_group");
            String gEvent = param(path, "s_event");
            String engS = param(path, "engine");    // 执行方式: 0自动 1app_process 2native

            int seconds = 8;
            String mode = "can";
            java.util.Map<Integer, String> result = null;

            int engine = 0;   // 0=自动(先app_process) 1=只app_process 2=只native
            if (engS != null) {
                try { engine = Integer.parseInt(engS.trim()); } catch (Throwable ignored) { }
            }

            if (gSvc != null && gEvent != null) {
                // 通用采样
                mode = "custom";
                try {
                    int svc = Integer.parseInt(gSvc.trim());
                    int inst = gInst != null ? Integer.parseInt(gInst.trim()) : 0;
                    int[] groups = parseIntList(gGroup, new int[]{0});
                    int[] events = parseIntList(gEvent, new int[]{});
                    String secS = param(path, "seconds");
                    if (secS != null) seconds = Integer.parseInt(secS.trim());
                    seconds = clampSec(seconds);
                    result = com.c11.cartool.someip.SomeIpSampler
                            .sampleAny(appCtx, svc, inst, groups, events, seconds);
                } catch (Throwable t) {
                    return "{\"success\":false,\"error\":\"参数错误: " + esc(String.valueOf(t))
                            + "\",\"code\":1604}";
                }
            } else {
                if (collectS != null) {
                    try { seconds = Integer.parseInt(collectS.trim()); } catch (Throwable ignored) { }
                } else if (wheelS != null) {
                    mode = "wheel";
                    try { seconds = Integer.parseInt(wheelS.trim()); } catch (Throwable ignored) { }
                } else if (mediaS != null) {
                    mode = "media";
                    try { seconds = Integer.parseInt(mediaS.trim()); } catch (Throwable ignored) { }
                } else if (voiceS != null) {
                    mode = "voice";
                    try { seconds = Integer.parseInt(voiceS.trim()); } catch (Throwable ignored) { }
                } else if (mqttS != null) {
                    mode = "mqtt";
                    try { seconds = Integer.parseInt(mqttS.trim()); } catch (Throwable ignored) { }
                } else if (icuS != null) {
                    mode = "icu";
                    try { seconds = Integer.parseInt(icuS.trim()); } catch (Throwable ignored) { }
                } else if (napS != null) {
                    mode = "nap";
                    try { seconds = Integer.parseInt(napS.trim()); } catch (Throwable ignored) { }
                } else if (faceS != null) {
                    mode = "face";
                    try { seconds = Integer.parseInt(faceS.trim()); } catch (Throwable ignored) { }
                } else if (remS != null) {
                    mode = "remote";
                    try { seconds = Integer.parseInt(remS.trim()); } catch (Throwable ignored) { }
                } else if (gpsS != null) {
                    mode = "gps";
                    try { seconds = Integer.parseInt(gpsS.trim()); } catch (Throwable ignored) { }
                }
                seconds = clampSec(seconds);

                if ("media".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleMediaKeys(appCtx, seconds);
                } else if ("wheel".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleWheel(appCtx, seconds);
                } else if ("voice".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleVoice(appCtx, seconds);
                } else if ("mqtt".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleMqtt(appCtx, seconds);
                } else if ("icu".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleIcu(appCtx, seconds);
                } else if ("nap".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleNap(appCtx, seconds);
                } else if ("face".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleFace(appCtx, seconds);
                } else if ("remote".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleRemote(appCtx, seconds);
                } else if ("gps".equals(mode)) {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleGps(appCtx, seconds);
                } else {
                    result = com.c11.cartool.someip.SomeIpSampler.sampleCan(appCtx, seconds);
                }
            }

            StringBuilder sb = new StringBuilder("{\"success\":true");
            sb.append(",\"mode\":\"").append(mode).append("\"");
            sb.append(",\"seconds\":").append(seconds);
            sb.append(",\"engine\":").append(engine);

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

            // 原始文本（按模式选文件）
            if ("1".equals(raw)) {
                String file;
                if ("wheel".equals(mode))      file = com.c11.cartool.someip.SomeIpSampler.DIR + "/wheel.txt";
                else if ("media".equals(mode)) file = com.c11.cartool.someip.SomeIpSampler.DIR + "/media.txt";
                else if ("voice".equals(mode)) file = com.c11.cartool.someip.SomeIpSampler.DIR + "/voice.txt";
                else if ("mqtt".equals(mode))  file = com.c11.cartool.someip.SomeIpSampler.DIR + "/mqtt.txt";
                else if ("icu".equals(mode))   file = com.c11.cartool.someip.SomeIpSampler.DIR + "/icu.txt";
                else if ("nap".equals(mode))   file = com.c11.cartool.someip.SomeIpSampler.DIR + "/nap.txt";
                else if ("face".equals(mode))  file = com.c11.cartool.someip.SomeIpSampler.DIR + "/face.txt";
                else if ("remote".equals(mode)) file = com.c11.cartool.someip.SomeIpSampler.DIR + "/remote.txt";
                else if ("gps".equals(mode))   file = com.c11.cartool.someip.SomeIpSampler.DIR + "/gps.txt";
                else if ("custom".equals(mode)) file = com.c11.cartool.someip.SomeIpSampler.DIR + "/any.txt";
                else file = com.c11.cartool.someip.SomeIpSampler.EVENTS;
                String txt = Sh.readTextFile(file);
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
        boolean ok = false;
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
            // [2026-12-20 N-06] 成功语义：原语/注入链路成功或（dry 只验环境时）基础环境就绪；
            // 有 error 一律 false，避免失败仍报 success:true。
            ok = (r.error == null) && r.transformOk && r.nativePath != null;
        } catch (Throwable t) {
            ok = false;
            sb.append(",\"exception\":\"").append(esc(String.valueOf(t))).append("\"");
        }
        // dry=1 时 native 不执行，仅要求 env 建立成功（error==null && transformOk）
        if (!ok) sb.replace(0, "{\"success\":true".length(), "{\"success\":false");
        return sb.append("}").toString();
    }

    private String handleDfProbe() {
        try {
            DfProbe.Result r = DfProbe.probe(appCtx);
            StringBuilder sb = new StringBuilder("{\"success\":").append(r.error == null);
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
        sendWithType(sock, code, body, "application/json; charset=utf-8");
    }

    /** [2026-12-22] 通用 HTTP 响应发送（JSON / HTML）。 */
    private static void sendWithType(Socket sock, int code, String body, String contentType) {
        try {
            OutputStream out = sock.getOutputStream();
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            String reason = "OK";
            if (code == 400) reason = "Bad Request";
            else if (code == 401) reason = "Unauthorized";
            else if (code == 403) reason = "Forbidden";
            else if (code == 404) reason = "Not Found";
            else if (code == 405) reason = "Method Not Allowed";
            else if (code == 429) reason = "Too Many Requests";
            else if (code >= 500) reason = "Internal Server Error";
            String head = "HTTP/1.1 " + code + " " + reason + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + b.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(b);
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    /** [2026-12-22] 读取同源 H5 调试台页面（assets/debug.html）；失败返回最小错误页。 */
    private String debugPlaceholderHtml() {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>C11Privilege 调试台 · 正在开发中</title><style>"
                + "html,body{height:100%;margin:0;background:#070b14;color:#e8eef9;"
                + "font-family:'Noto Sans SC','Microsoft YaHei',system-ui,sans-serif}"
                + "body{display:flex;align-items:center;justify-content:center}"
                + ".card{max-width:560px;margin:24px;padding:44px 40px;border-radius:22px;"
                + "background:linear-gradient(145deg,#111a2c,#0c1322);border:1px solid #24324a;"
                + "box-shadow:0 24px 80px rgba(0,0,0,.55);text-align:center}"
                + ".badge{display:inline-flex;align-items:center;gap:8px;padding:6px 14px;border-radius:999px;"
                + "background:rgba(51,84,255,.14);border:1px solid rgba(51,84,255,.5);color:#8fa8ff;"
                + "font-size:12px;letter-spacing:.12em}"
                + ".dot{width:8px;height:8px;border-radius:50%;background:#fc6408;box-shadow:0 0 12px #fc6408}"
                + "h1{margin:24px 0 12px;font-size:40px;letter-spacing:.06em;font-weight:700;color:#fff}"
                + "p{margin:0;color:#8fa0b8;font-size:15px;line-height:1.9}"
                + ".bar{height:4px;border-radius:4px;background:#172033;margin:28px auto 0;max-width:280px;overflow:hidden}"
                + ".bar i{display:block;width:40%;height:100%;border-radius:4px;background:linear-gradient(90deg,#3354ff,#38bdf8)}"
                + ".foot{margin-top:18px;font-size:12px;color:#52627a;letter-spacing:.08em}"
                + "</style></head><body><main class=\"card\"><div class=\"badge\"><span class=\"dot\"></span>C11PRIVILEGE · H5 CONSOLE</div>"
                + "<h1>正在开发中</h1><p>H5 调试台暂留作内部调试使用，当前版本未对外开放。<br>请通过 CarTool / ActiveLink / HTTP API 接入底座。</p>"
                + "<div class=\"bar\"><i></i></div><div class=\"foot\">BUILDING · STAY TUNED</div></main></body></html>";
    }

    private String debugHtml() {
        try {
            java.io.InputStream in = appCtx.getAssets().open("debug.html");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "<!doctype html><meta charset=utf-8><body style='background:#0c101c;color:#e6ecf8;font-family:sans-serif;padding:20px'><h3>C11Privilege 调试台不可用</h3><p>assets/debug.html 读取失败: " + esc(String.valueOf(t)) + "</p></body>";
        }
    }

    public void stop() {
        running.set(false);
        try { if (native2Module != null) native2Module.shutdown(); } catch (Throwable ignored) { }
        try { serverSocket.close(); } catch (Throwable ignored) { }
        try { if (feedServer != null) feedServer.stop(); } catch (Throwable ignored) { }
        try { ActiveLinkManager.getInstance().shutdown(); } catch (Throwable ignored) { }
    }
}
