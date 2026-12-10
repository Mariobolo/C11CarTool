package com.c11.cartool;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Enumeration;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 轻量级嵌入式 HTTP 服务器（无外部依赖）
 *
 * 提供 Web 远程控制界面，手机扫码即可：
 *   - 查看车辆状态（电量、续航、里程、胎压等）
 *   - 执行车控命令（空调、车窗、车门等）
 *   - 查看实时日志
 *   - 运行一键诊断
 *
 * 基于 Java ServerSocket 实现，无需 NanoHTTPD 等外部库
 * v0.3.7 安全加固：
 *   - /api/control 需要 X-Auth-Token 鉴权（token 在启动时随机生成）
 *   - CORS 收紧（不再 * 全开）
 *   - escapeJson 补全控制字符/换行符
 */
public class WebServer {

    private static final String TAG = "WebServer";
    private static final int DEFAULT_PORT = 8080;

    private ServerSocket serverSocket;
    private Thread serverThread;
    private volatile boolean running = false;
    private int port = DEFAULT_PORT;
    private static volatile int lastStartedPort = -1;

    // [SECURITY] Web 控制鉴权 token（启动时随机生成，二维码 URL 携带）
    private volatile String authToken = null;

    public static int lastStartedPort() { return lastStartedPort; }
    private com.c11.cartool.vehicle.VehicleController vehicleController;

    /** [v0.3.35] 上传文件保存需要 Context */
    private android.content.Context appContext = null;

    public void setVehicleController(com.c11.cartool.vehicle.VehicleController vc) {
        this.vehicleController = vc;
    }

    /** [v0.3.35] 由 Activity 注入 Context（用于上传目录） */
    public void setContext(android.content.Context ctx) {
        this.appContext = ctx == null ? null : ctx.getApplicationContext();
    }

    /** 获取当前鉴权 token（用于生成二维码 URL） */
    public String getAuthToken() { return authToken; }

    /**
     * 启动 Web 服务器
     */
    /** 端口探测上限（preferred..preferred+20） */
    private static final int PORT_SCAN_RANGE = 20;
    /** [SECURITY v0.3.11] 请求体上限 64KB（车控指令很小，超限拒绝，防超大 Content-Length 耗尽内存） */
    private static final int MAX_BODY_BYTES = 64 * 1024;

    public boolean start(int preferredPort) {
        if (running) {
            Logger.warn(TAG, "服务器已在运行中");
            return false;
        }
        // [SECURITY] 每次启动生成新 token
        // [v0.3.44 ★调试体验] debuggable 版用固定 token，避免每次重启都要去 logcat 里捞
        // release 版仍随机（安全）。
        boolean debuggable = false;
        try {
            debuggable = (appContext != null)
                    && ((appContext.getApplicationInfo().flags
                         & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        } catch (Throwable ignored) { }
        if (debuggable) {
            authToken = "c11debug";
            Logger.warn(TAG, "⚠️ debuggable 版使用固定调试 token: " + authToken
                    + "（release 版会随机生成）");
        } else {
            authToken = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            Logger.info(TAG, "Web 控制 token 已生成: " + authToken);
        }
        // 端口自适应：被占用则自动递增，绑定 0.0.0.0（所有网卡可达）
        ServerSocket ss = null;
        int chosen = -1;
        for (int offset = 0; offset <= PORT_SCAN_RANGE; offset++) {
            int tryPort = preferredPort + offset;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress("0.0.0.0", tryPort), 50);
                chosen = tryPort;
                break;
            } catch (IOException e) {
                Logger.warn(TAG, "端口 " + tryPort + " 被占用/不可用，尝试下一个");
                try { if (ss != null) ss.close(); } catch (Exception ignored) {}
                ss = null;
            }
        }
        if (ss == null) {
            Logger.error(TAG, "端口 " + preferredPort + "~" + (preferredPort + PORT_SCAN_RANGE) + " 均不可用");
            return false;
        }
        this.port = chosen;
        lastStartedPort = chosen;
        serverSocket = ss;
        try {
            running = true;
            serverThread = new Thread(this::serverLoop, "web-server");
            serverThread.start();
            Logger.ok(TAG, "Web 服务器已启动，端口: " + chosen
                    + (chosen != preferredPort ? "（首选 " + preferredPort + " 被占用，已自动切换）" : ""));
            Logger.ok(TAG, "访问地址: http://<车机IP>:" + chosen + "/?t=" + authToken);
            return true;
        } catch (Exception e) {
            running = false;
            Logger.error(TAG, "启动 Web 服务器失败: " + e);
            return false;
        }
    }

    /** 本机 HTTP 自检：127.0.0.1:port/api/info 是否返回 200 */
    public boolean selfTest() {
        if (!running) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 1500);
            OutputStream o = s.getOutputStream();
            o.write("GET /api/info HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes("UTF-8"));
            o.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            boolean ok = line != null && line.contains(" 200 ");
            Logger.info(TAG, "Web 自检 127.0.0.1:" + port + " -> " + (ok ? "200 OK" : ("失败: " + line)));
            return ok;
        } catch (Exception e) {
            Logger.warn(TAG, "Web 自检失败: " + e.getMessage());
            return false;
        }
    }

    /**
     * 停止 Web 服务器
     */
    public void stop() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}
        if (serverThread != null) {
            serverThread.interrupt();
        }
        Logger.info(TAG, "Web 服务器已停止");
    }

    public boolean isRunning() { return running; }
    public int getPort() { return port; }

    /**
     * 获取车机全部 IPv4 地址（遍历常见网卡，跳过 loopback）。
     * 车机以太网走 eth0（车内网 192.168.1.x），WiFi 走 wlan0，均需覆盖。
     */
    /**
     * 纯 Java 枚举全部非 loopback IPv4（不依赖 shell/ADB，主线程可安全调用）。
     * 返回 "网卡名 IP" 列表，顺序：eth*、wlan*、其他。
     */
    public static java.util.List<String> getAllIps() {
        java.util.List<String> ips = new java.util.ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception ignored) { continue; }
                String name = ni.getName();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a.isLoopbackAddress()) continue;
                    if (a instanceof Inet4Address) {
                        ips.add(name + " " + a.getHostAddress());
                    }
                }
            }
        } catch (Exception e) {
            Logger.warn(TAG, "枚举网卡失败: " + e.getMessage());
        }
        // 扫码/手机访问走 wlan（手机连同一 WiFi）。eth0 是车内 SOME/IP 网(192.168.1.x)，手机不可路由，排最后
        java.util.Collections.sort(ips, new java.util.Comparator<String>() {
            @Override public int compare(String x, String y) { return rank(x) - rank(y); }
            int rank(String s) {
                if (s.startsWith("wlan")) return 0;
                if (s.startsWith("eth")) return 2;
                return 1;
            }
        });
        if (ips.isEmpty()) ips.add("无IP 127.0.0.1");
        return ips;
    }

    /**
     * 二维码与主访问地址：必须手机可达，故优先 wlan*（手机连同一 WiFi）。
     * eth0(车内 SOME/IP 网 192.168.1.x) 对手机不可路由，仅在没有 wlan 时才回退其它网卡。
     */
    public static String getDeviceIp() {
        java.util.List<String> ips = getAllIps();
        for (String s : ips) { String[] p = s.split(" ");
            if (p.length >= 2 && p[0].startsWith("wlan")) return p[1]; }
        // NPE safe: p[1] accessed after length check
        for (String s : ips) { String[] p = s.split(" ");
            if (p.length >= 2 && !p[0].startsWith("eth") && !p[1].startsWith("127.")) return p[1]; }
        for (String s : ips) { String[] p = s.split(" ");
            if (p.length >= 2 && !p[1].startsWith("127.")) return p[1]; }
        return "127.0.0.1";
    }

    // ═══ 服务器主循环 ═══

    private void serverLoop() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                Socket client = serverSocket.accept();
                new Thread(() -> handleClient(client), "web-client").start();
            } catch (IOException e) {
                if (running) {
                    Logger.error(TAG, "接受连接失败: " + e.getMessage());
                }
            }
        }
    }

    /**
     * [v0.3.35] 从 InputStream 逐字节读一行（CRLF 或 LF）。
     * 不使用 BufferedReader，避免预读破坏二进制上传的字节位置。
     */
    private static String readLineRaw(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            if (baos.size() > 8192) break;   // 防超长行
        }
        if (b < 0 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private void handleClient(Socket client) {
        try {
            // [SECURITY v0.3.11] 连接读超时：恶意/僵死连接连上不发数据，8s 后线程退出，防连接耗尽
            client.setSoTimeout(8000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();

            // ═══ [v0.3.35] 逐字节读请求行与 header（不用 BufferedReader）═══
            // 原因：BufferedReader 会预读缓冲，导致上传时 InputStream 字节位置丢失。
            // 逐字节读取保证 header 之后 in 的位置正好是 body 起点。
            String requestLine = readLineRaw(in);
            if (requestLine == null) {
                client.close();
                return;
            }

            // 解析请求
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendResponse(out, 400, "text/plain", "Bad Request".getBytes());
                client.close();
                return;
            }

            String method = parts[0];
            String path = parts[1];

            // 读取请求头（直到空行）
            Map<String, String> headers = new HashMap<>();
            String line;
            int contentLength = 0;
            while ((line = readLineRaw(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim().toLowerCase();
                    String value = line.substring(colon + 1).trim();
                    headers.put(key, value);
                    if (key.equals("content-length")) {
                        try { contentLength = Integer.parseInt(value); } catch (NumberFormatException ignored) {}
                    }
                }
            }

            // ═══ [v0.3.35] 二进制上传分流 ═══
            // 上传走 InputStream 直接读字节，不能经过 BufferedReader（会破坏二进制）
            // 注意：必须在通用 contentLength 上限检查之前分流，因为上传允许 200MB
            String pure = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
            if (pure.equals("/api/upload") && method.equals("POST")) {
                handleUploadRoute(path, headers, contentLength, in, out);
                client.close();
                return;
            }

            // 读取请求体
            // [SECURITY v0.3.11] 请求体上限：超限直接 413，防超大 Content-Length 触发巨型数组 OOM
            if (contentLength > MAX_BODY_BYTES) {
                sendResponse(out, 413, "application/json; charset=utf-8",
                        "{\"success\":false,\"error\":\"payload too large\"}".getBytes(StandardCharsets.UTF_8));
                client.close();
                return;
            }
            String body = "";
            if (contentLength > 0) {
                byte[] buf = new byte[contentLength];
                int read = in.read(buf, 0, contentLength);
                if (read > 0) body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }

            // 路由
            try {
                route(method, path, body, headers, out);
            } catch (Exception e) {
                Logger.error(TAG, "处理请求异常: " + path + " - " + e.getMessage());
                sendResponse(out, 500, "text/plain", ("Internal Server Error: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
            }

            out.flush();
            client.close();
        } catch (IOException e) {
            Logger.error(TAG, "客户端处理异常: " + e.getMessage());
        }
    }

    // ═══ 路由 ═══

    private void route(String method, String path, String body, java.util.Map<String, String> headers, OutputStream out) throws IOException {
        // 去掉 query string 得到纯 path
        String purePath = path;
        int qIdx = path.indexOf('?');
        if (qIdx > 0) purePath = path.substring(0, qIdx);

        // [SECURITY v0.3.11] 统一鉴权：控制/状态/日志/诊断均需 token（X-Auth-Token 头或 query ?t=），仅 /api/info 公开
        if (purePath.startsWith("/api/") && isProtectedApi(purePath) && !isTokenValid(path, headers)) {
            Logger.warn(TAG, "[SECURITY] " + purePath + " 鉴权失败，拒绝请求");
            sendResponse(out, 401, "application/json; charset=utf-8",
                    "{\"success\":false,\"error\":\"unauthorized: missing or invalid token\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }

        // 静态页面（携带 token 注入到 JS）
        if (purePath.equals("/") || purePath.equals("/index.html")) {
            String html = WebPages.getIndexPage(authToken);
            sendResponse(out, 200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // API: 获取车辆状态
        if (purePath.equals("/api/status") && method.equals("GET")) {
            String json = getVehicleStatusJson();
            sendResponse(out, 200, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // API: 执行车控命令
        if (purePath.equals("/api/control") && method.equals("POST")) {
            String result = executeControl(body);
            sendResponse(out, 200, "application/json; charset=utf-8", result.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // API: 获取日志
        if (purePath.equals("/api/logs") && method.equals("GET")) {
            String json = getLogsJson();
            sendResponse(out, 200, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // ══════════════════════════════════════════════════════════════════
        // [v0.3.44 ★统一调试] /api/selftest —— 一键自检所有子系统
        //
        // 目的：解决"调试费劲"——一条命令看清全部能力状态，不用逐个端点试。
        // 用法：curl "http://127.0.0.1:8081/api/selftest?t=<token>"
        //       curl "...&only=adb"    只测 ADB
        //       curl "...&only=cam"    只测相机
        //       curl "...&only=car"    只测车控
        //       curl "...&only=all"    全测（默认）
        // ══════════════════════════════════════════════════════════════════
        if (purePath.equals("/api/selftest") && method.equals("GET")) {
            String only = extractQueryParam(path, "only");
            if (only == null || only.isEmpty()) only = "all";
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true,\"only\":\"").append(escapeJson(only)).append("\"");
            long t0 = System.currentTimeMillis();
            int pass = 0, fail = 0, skip = 0;
            java.util.List<String> items = new java.util.ArrayList<>();

            // ── 1. 进程/权限基线 ──
            if (only.equals("all") || only.equals("base")) {
                String ctx = "?";
                try {
                    ctx = android.system.Os.getpid() > 0
                            ? ("pid=" + android.system.Os.getpid()) : "?";
                } catch (Throwable ignored) { }
                boolean ok = appContext != null;
                items.add(item("base", "app-context", ok,
                        ok ? ctx : "appContext is null"));
                if (ok) pass++; else fail++;
            }

            // ── 2. ADB 通道 ──
            if (only.equals("all") || only.equals("adb")) {
                boolean conn = Sh.isAdbConnected();
                int uid = Sh.getAdbUid();
                String detail = "connected=" + conn + " uid=" + uid
                        + " fp=" + Sh.getAdbKeyFingerprint()
                        + " authPending=" + Sh.isAuthPending();
                // ADB 已连接且拿到 shell(2000) 才算通过
                boolean ok = conn && uid == 2000;
                items.add(item("adb", "adb-shell", ok, detail));
                if (ok) pass++; else fail++;
            }

            // ── 3. 相机能力（/dev/hab 可打开性 + JNI 加载） ──
            if (only.equals("all") || only.equals("cam")) {
                boolean habOk = false;
                String habErr = "";
                try {
                    java.io.FileDescriptor fd = android.system.Os.open(
                            "/dev/hab", android.system.OsConstants.O_RDWR, 0);
                    habOk = fd != null && fd.valid();
                    if (habOk) { try { android.system.Os.close(fd); } catch (Throwable ignored) { } }
                } catch (Throwable t) { habErr = String.valueOf(t); }
                boolean jniOk = com.c11.cartool.rec.QCarCamJni.isAvailable();
                String detail = "hab=" + habOk + " jni=" + jniOk
                        + (habErr.isEmpty() ? "" : " err=" + habErr);
                items.add(item("cam", "hab-open", habOk, detail));
                if (habOk) pass++; else fail++;
            }

            // ── 4. 车控（settings 读写） ──
            if (only.equals("all") || only.equals("car")) {
                boolean ok = false;
                String detail = "";
                try {
                    String v = android.provider.Settings.Global.getString(
                            appContext.getContentResolver(), "strCarSentinelMode");
                    ok = true;
                    detail = "settings readable, strCarSentinelMode=" + v;
                } catch (Throwable t) {
                    detail = String.valueOf(t);
                }
                items.add(item("car", "settings-read", ok, detail));
                if (ok) pass++; else fail++;
            }

            // ── 5. system_sdk_service（VIN 读取） ──
            if (only.equals("all") || only.equals("sdk")) {
                boolean ok = false;
                String detail = "";
                try {
                    com.c11.cartool.vehicle.SystemSdkBridge.Result r =
                            com.c11.cartool.vehicle.SystemSdkBridge.getVinCode();
                    ok = r != null && r.hasStr();
                    detail = ok ? ("vin=" + r.strVal)
                            : ("vin 读取失败: " + (r == null ? "null" : r.error));
                } catch (Throwable t) { detail = String.valueOf(t); }
                items.add(item("sdk", "system-sdk-vin", ok, detail));
                if (ok) pass++; else fail++;
            }

            // ── 6. 编码器（H265 可用性） ──
            if (only.equals("all") || only.equals("codec")) {
                boolean ok = false;
                String detail = "";
                try {
                    android.media.MediaCodecList list =
                            new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS);
                    for (android.media.MediaCodecInfo ci : list.getCodecInfos()) {
                        if (!ci.isEncoder()) continue;
                        for (String ty : ci.getSupportedTypes()) {
                            if ("video/hevc".equalsIgnoreCase(ty)) {
                                ok = true;
                                detail = "encoder=" + ci.getName();
                                break;
                            }
                        }
                        if (ok) break;
                    }
                    if (!ok) detail = "未找到 H265 硬件编码器";
                } catch (Throwable t) { detail = String.valueOf(t); }
                items.add(item("codec", "hevc-encoder", ok, detail));
                if (ok) pass++; else fail++;
            }

            long ms = System.currentTimeMillis() - t0;
            sb.append(",\"pass\":").append(pass)
              .append(",\"fail\":").append(fail)
              .append(",\"skip\":").append(skip)
              .append(",\"elapsedMs\":").append(ms)
              .append(",\"items\":[").append(String.join(",", items)).append("]");
            sb.append("}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // API: 运行诊断
        if (purePath.equals("/api/diagnostic") && method.equals("GET")) {
            String report = DiagnosticMode.runFullDiagnostic(null);
            String json = "{\"success\":true,\"report\":" + escapeJson(report) + "}";
            sendResponse(out, 200, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.43] QCarCam/HAB 探测：验证 App 能否打开 /dev/hab 并查询相机输入
        // 用法：curl "http://127.0.0.1:8081/api/qccam-probe?t=<token>"
        // 这是验证"录像取帧路是否可行"的关键——untrusted_app 有 /dev/hab 完整权限
        if (purePath.equals("/api/qccam-probe") && method.equals("GET")) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true");
            try {
                // 1) /dev/hab 可打开性（最关键，SELinux 已确认 untrusted_app 有权限）
                boolean habOk = false;
                String habErr = "";
                try {
                    java.io.FileDescriptor fd = android.system.Os.open(
                            "/dev/hab",
                            android.system.OsConstants.O_RDWR,
                            0);
                    habOk = fd != null && fd.valid();
                    sb.append(",\"habFdValid\":").append(habOk);
                    if (habOk) {
                        try { android.system.Os.close(fd); } catch (Throwable ignored) { }
                    }
                } catch (Throwable t) {
                    habErr = String.valueOf(t);
                }
                sb.append(",\"habOpened\":").append(habOk);
                sb.append(",\"habError\":\"").append(escapeJson(habErr)).append("\"");

                // 2) JNI 是否可用（libais_client.so 是否加载成功）
                boolean jni = com.c11.cartool.rec.QCarCamJni.isAvailable();
                sb.append(",\"jniAvailable\":").append(jni);
                sb.append(",\"jniError\":\"")
                  .append(escapeJson(com.c11.cartool.rec.QCarCamJni.loadError())).append("\"");

                // 3) 若 JNI 可用，尝试 initialize + queryInputs（拿真实 input 表！）
                if (jni) {
                    java.io.File libDir = new java.io.File(
                            appContext != null && appContext.getExternalFilesDir(null) != null
                                    ? appContext.getExternalFilesDir(null)
                                    : appContext.getFilesDir(), "qccam/lib");
                    // 若外部目录没库，用 assets 解出的路径
                    String ld = libDir.getAbsolutePath();
                    int init = com.c11.cartool.rec.QCarCamJni.initialize(ld);
                    sb.append(",\"initializeRet\":").append(init);
                    if (init == 0) {
                        int[] inputs = com.c11.cartool.rec.QCarCamJni.queryInputs();
                        sb.append(",\"inputs\":[");
                        if (inputs != null) {
                            for (int i = 0; i < inputs.length; i++) {
                                if (i > 0) sb.append(",");
                                sb.append(inputs[i]);
                            }
                        }
                        sb.append("]");
                        com.c11.cartool.rec.QCarCamJni.uninitialize();
                    } else {
                        sb.append(",\"lastError\":")
                          .append(com.c11.cartool.rec.QCarCamJni.lastError());
                    }
                }
            } catch (Throwable t) {
                sb.append(",\"exception\":\"").append(escapeJson(String.valueOf(t))).append("\"");
            }
            sb.append("}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.43] 录像链路自检：用合成帧验证 H265/H264 编码 + SafeMp4Writer 断电保护
        // 不依赖 QCarCam（相机参数未标定也能测），验证编码器可用性与文件收尾
        // 用法：curl "http://127.0.0.1:8081/api/rec-selftest?t=<token>"
        if (purePath.equals("/api/rec-selftest") && method.equals("GET")) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true");
            java.io.File base = (appContext != null && appContext.getExternalFilesDir(null) != null)
                    ? appContext.getExternalFilesDir(null)
                    : new java.io.File("/data/local/tmp");
            java.io.File dir = new java.io.File(base, "recordings");
            if (!dir.exists()) dir.mkdirs();
            sb.append(",\"dir\":\"").append(escapeJson(dir.getAbsolutePath())).append("\"");
            com.c11.cartool.rec.MediaCodecFrameSink sink =
                    new com.c11.cartool.rec.MediaCodecFrameSink(dir);
            String name = "selftest_" + System.currentTimeMillis();
            boolean opened = sink.open(name, 640, 360, 30);
            sb.append(",\"opened\":").append(opened);
            if (opened) {
                sb.append(",\"codec\":\"").append(escapeJson(sink.activeCodec())).append("\"");
                // 喂 60 帧合成 UYVY（渐变图案，保证编码器有真实数据）
                int w = 640, h = 360;
                byte[] frame = new byte[w * h * 2];
                long ts = 0;
                for (int f = 0; f < 60; f++) {
                    for (int y = 0; y < h; y++) {
                        for (int x = 0; x < w; x += 2) {
                            int p = (y * w + x) * 2;
                            frame[p]     = (byte) (128 + f * 2);      // U
                            frame[p + 1] = (byte) ((x + y + f * 3) & 0xFF); // Y0
                            frame[p + 2] = (byte) (128 - f);          // V
                            frame[p + 3] = (byte) ((x + y + f * 3 + 1) & 0xFF); // Y1
                        }
                    }
                    sink.write(frame, w, h, w * 2, ts);
                    ts += 33_000_000L;
                }
                long size = sink.close();
                sb.append(",\"frames\":60");
                sb.append(",\"bytes\":").append(size);
            } else {
                sb.append(",\"error\":\"").append(escapeJson(sink.lastError())).append("\"");
            }
            sb.append("}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.43] ADB 公钥诊断：确认 app 生成的公钥是 524 字节 RSAPublicKey 格式
        // [v0.3.49] 手动重连 ADB（复位"未授权"标记并立即尝试）
        // 用法：curl "http://127.0.0.1:8082/api/adb-reconnect?t=c11debug"
        if (purePath.equals("/api/adb-reconnect") && method.equals("GET")) {
            boolean ok = false;
            String detail = "";
            try {
                ok = com.c11.cartool.Sh.reconnectNow();
                detail = ok ? "连接成功" : "连接失败（未授权或 adbd 未就绪）";
            } catch (Throwable t) {
                detail = String.valueOf(t);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":").append(ok)
              .append(",\"connected\":").append(com.c11.cartool.Sh.isAdbConnected())
              .append(",\"adbUid\":").append(com.c11.cartool.Sh.getAdbUid())
              .append(",\"authPending\":").append(com.c11.cartool.Sh.isAuthPending())
              .append(",\"detail\":\"").append(escapeJson(detail)).append("\"}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // 用法：curl "http://127.0.0.1:8081/api/adb-debug?t=<token>"
        if (purePath.equals("/api/adb-debug") && method.equals("GET")) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true");
            try {
                com.c11.cartool.AdbClient c = new com.c11.cartool.AdbClient();
                boolean initOk = appContext != null && c.initKeys(appContext);
                String line = c.getPublicKeyLine();
                int b64Len = 0;
                int binLen = 0;
                String head = "";
                if (line != null && !line.isEmpty()) {
                    int sp = line.indexOf(' ');
                    String b64 = sp > 0 ? line.substring(0, sp) : line;
                    b64Len = b64.length();
                    try {
                        binLen = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP).length;
                    } catch (Throwable ignored) { }
                    head = b64.length() > 24 ? b64.substring(0, 24) : b64;
                }
                byte[] raw = c.getPublicKeyRaw();
                sb.append(",\"initOk\":").append(initOk);
                sb.append(",\"fingerprint\":\"").append(escapeJson(c.keyFingerprint())).append("\"");
                sb.append(",\"b64Len\":").append(b64Len);
                sb.append(",\"binLen\":").append(binLen);
                // [v0.3.43] authPayloadLen = 实际发给 A_AUTH 的二进制长度（必须 524）
                sb.append(",\"authPayloadLen\":").append(raw != null ? raw.length : 0);
                sb.append(",\"expectedBinLen\":524");
                sb.append(",\"formatOk\":").append(binLen == 524
                        && raw != null && raw.length == 524);
                // [v0.3.43] payload 首字应是 words=64(小端 40 00 00 00)，不是 base64 'QAAA'
                sb.append(",\"payloadHeadIsBinary\":").append(raw != null && raw.length >= 4
                        && (raw[0] & 0xff) == 0x40 && raw[1] == 0 && raw[2] == 0 && raw[3] == 0);
                sb.append(",\"head\":\"").append(escapeJson(head)).append("\"");

                // [v0.3.44 ★记住授权诊断] 密钥文件元信息（判断是否每次重新生成）
                try {
                    java.io.File kd = new java.io.File(appContext.getFilesDir(), "adb_auth");
                    java.io.File priv = new java.io.File(kd, "adb_private.key");
                    java.io.File pub = new java.io.File(kd, "adb_public.key");
                    sb.append(",\"keyDir\":\"").append(escapeJson(kd.getAbsolutePath())).append("\"");
                    sb.append(",\"privExists\":").append(priv.exists());
                    sb.append(",\"pubExists\":").append(pub.exists());
                    if (priv.exists()) {
                        sb.append(",\"privCreated\":").append(priv.lastModified());
                        sb.append(",\"privSize\":").append(priv.length());
                    }
                } catch (Throwable t2) {
                    sb.append(",\"keyMetaError\":\"").append(escapeJson(String.valueOf(t2))).append("\"");
                }
                // 当前连接状态（区分"签名认证成功"vs"需要用户授权"）
                sb.append(",\"connected\":").append(com.c11.cartool.Sh.isAdbConnected());
                sb.append(",\"adbUid\":").append(com.c11.cartool.Sh.getAdbUid());
                sb.append(",\"authPending\":").append(com.c11.cartool.Sh.isAuthPending());
            } catch (Throwable t) {
                sb.append(",\"error\":\"").append(escapeJson(String.valueOf(t))).append("\"");
            }
            sb.append("}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.43] system_sdk_service 探测（只读 transact，无副作用）
        // 用法：curl "http://127.0.0.1:8081/api/sdk-probe?t=<token>"
        if (purePath.equals("/api/sdk-probe") && method.equals("GET")) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true");
            sb.append(",\"available\":").append(com.c11.cartool.vehicle.SystemSdkBridge.isAvailable());
            com.c11.cartool.vehicle.SystemSdkBridge.Result vin =
                    com.c11.cartool.vehicle.SystemSdkBridge.getVinCode();
            sb.append(",\"vin\":\"").append(escapeJson(vin.ok ? vin.strVal : ("ERR:" + vin.error))).append("\"");
            com.c11.cartool.vehicle.SystemSdkBridge.Result model =
                    com.c11.cartool.vehicle.SystemSdkBridge.getCarModel();
            sb.append(",\"carModel\":").append(model.ok ? model.intVal : -1);
            com.c11.cartool.vehicle.SystemSdkBridge.Result audio =
                    com.c11.cartool.vehicle.SystemSdkBridge.getAudioConfig();
            sb.append(",\"audioConfig\":").append(audio.ok ? audio.intVal : -1);
            com.c11.cartool.vehicle.SystemSdkBridge.Result logEn =
                    com.c11.cartool.vehicle.SystemSdkBridge.isLogEnable();
            sb.append(",\"logEnable\":").append(logEn.ok ? logEn.boolVal : false);
            com.c11.cartool.vehicle.SystemSdkBridge.Result wl =
                    com.c11.cartool.vehicle.SystemSdkBridge.getVmosWhiteAppList();
            String wlStr = wl.ok ? wl.strVal : ("ERR:" + wl.error);
            sb.append(",\"whitelist\":\"").append(escapeJson(
                    wlStr == null ? "" : (wlStr.length() > 300 ? wlStr.substring(0, 300) + "…" : wlStr)))
              .append("\"}");
            sendResponse(out, 200, "application/json; charset=utf-8",
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // API: 服务器信息
        if (purePath.equals("/api/info") && method.equals("GET")) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"success\":true");
            sb.append(",\"ip\":\"").append(getDeviceIp()).append("\"");
            sb.append(",\"ips\":[");
            java.util.List<String> ips = getAllIps();
            for (int i = 0; i < ips.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append("\"").append(escapeJson(ips.get(i))).append("\"");
            }
            sb.append("]");
            sb.append(",\"port\":").append(port);
            sb.append(",\"adbConnected\":").append(Sh.isAdbConnected());
            sb.append(",\"uid\":").append(Sh.getAdbUid());
            sb.append(",\"permission\":\"").append(escapeJson(Sh.getPermissionLabel())).append("\"");
            sb.append(",\"version\":\"").append(AppInfo.VERSION).append("\"");
            sb.append(",\"running\":").append(running);
            sb.append("}");
            sendResponse(out, 200, "application/json; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.35] 查询待安装项
        if (purePath.equals("/api/pending-install") && method.equals("GET")) {
            String json;
            com.c11.cartool.util.PendingInstallManager.Pending p =
                    com.c11.cartool.util.PendingInstallManager.get();
            if (p == null) {
                json = "{\"success\":true,\"pending\":false}";
            } else {
                json = "{\"success\":true,\"pending\":true,\"item\":" + p.toJson() + "}";
            }
            sendResponse(out, 200, "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // [v0.3.35] 确认安装 / 取消
        if (purePath.equals("/api/install-confirm") && method.equals("POST")) {
            String json = confirmInstall(body);
            sendResponse(out, 200, "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8));
            return;
        }

        // 404
        sendResponse(out, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * [v0.3.35] 处理二进制上传请求。
     * 直接从 InputStream 读字节（不经 BufferedReader），支持最大 200MB。
     */
    private void handleUploadRoute(String path, Map<String, String> headers,
                                   int contentLength, InputStream in, OutputStream out) {
        try {
            // 鉴权（与 route() 一致）
            if (!isTokenValid(path, headers)) {
                sendResponse(out, 401, "application/json; charset=utf-8",
                        "{\"success\":false,\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }

            // 解析 type 参数
            String type = "config";
            int q = path.indexOf('?');
            if (q > 0) {
                String qs = path.substring(q + 1);
                for (String kv : qs.split("&")) {
                    if (kv.startsWith("type=")) type = kv.substring(5).trim();
                }
            }

            // 解析 multipart boundary
            String ct = headers.get("content-type");
            String boundary = null;
            if (ct != null && ct.toLowerCase().contains("multipart/form-data")) {
                int i = ct.indexOf("boundary=");
                if (i >= 0) {
                    boundary = ct.substring(i + 9).trim();
                    if (boundary.startsWith("\"") && boundary.endsWith("\"")) {
                        boundary = boundary.substring(1, boundary.length() - 1);
                    }
                }
            }
            if (boundary == null || boundary.isEmpty()) {
                sendResponse(out, 400, "application/json; charset=utf-8",
                        "{\"success\":false,\"error\":\"missing multipart boundary\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }

            com.c11.cartool.util.FileUploadHandler.Result r =
                    com.c11.cartool.util.FileUploadHandler.handle(
                            in, boundary, type, contentLength, appContext);

            if (!r.ok) {
                String json = "{\"success\":false,\"error\":\"" + escapeJson(r.message) + "\"}";
                sendResponse(out, 400, "application/json; charset=utf-8",
                        json.getBytes(StandardCharsets.UTF_8));
                return;
            }

            // APK 上传成功 → 进入待安装确认队列
            if (r.kind == com.c11.cartool.util.UploadFileUtil.Kind.APK) {
                com.c11.cartool.util.PendingInstallManager.set(
                        com.c11.cartool.util.PendingInstallManager.fromApk(
                                appContext, r.savedPath, r.fileName));
            }

            String json = "{\"success\":true,\"file\":\"" + escapeJson(r.fileName)
                    + "\",\"type\":\"" + type + "\",\"path\":\""
                    + escapeJson(r.savedPath) + "\"}";
            sendResponse(out, 200, "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Logger.error(TAG, "upload 异常: " + t);
            try {
                sendResponse(out, 500, "application/json; charset=utf-8",
                        ("{\"success\":false,\"error\":\"" + escapeJson(String.valueOf(t)) + "\"}")
                                .getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
        }
    }

    /** [v0.3.35] 处理安装确认（由用户点击后调用） */
    private String confirmInstall(String body) {
        final com.c11.cartool.util.PendingInstallManager.Pending p =
                com.c11.cartool.util.PendingInstallManager.get();
        if (p == null) return "{\"success\":false,\"error\":\"no pending install\"}";

        // 解析 action
        String action = "cancel";
        try {
            if (body != null && body.contains("action")) {
                int i = body.indexOf("action");
                int c = body.indexOf(':', i);
                if (c > 0) {
                    String v = body.substring(c + 1).trim();
                    if (v.startsWith("\"")) v = v.substring(1);
                    int e = v.indexOf('"');
                    if (e > 0) v = v.substring(0, e);
                    action = v.trim();
                }
            }
        } catch (Throwable ignored) { }

        if ("cancel".equals(action)) {
            com.c11.cartool.util.PendingInstallManager.clear();
            return "{\"success\":true,\"action\":\"cancel\"}";
        }

        // install / update 都走 pm install -r（update 即覆盖安装）
        try {
            Sh.Result r = Sh.run("pm install -r " + p.path, 180000);
            String out = (r.out == null ? "" : r.out).trim();
            boolean ok = r.ok() && (out.contains("Success") || out.isEmpty());
            com.c11.cartool.util.PendingInstallManager.clear();
            return "{\"success\":" + ok + ",\"action\":\"" + action
                    + "\",\"output\":\"" + escapeJson(out) + "\"}";
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + escapeJson(String.valueOf(t)) + "\"}";
        }
    }

    // ═══ API 实现 ═══

    private String getVehicleStatusJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"success\":true,\"adbConnected\":").append(Sh.isAdbConnected());
        sb.append(",\"uid\":").append(Sh.getAdbUid());
        sb.append(",\"permission\":\"").append(Sh.getPermissionLabel()).append("\"");
        sb.append(",\"data\":{");

        // 读取真实零跑 settings global 键（strCar*）；不臆造 battery_soc 等不存在的键。
        // 电量/续航/车速/档位/胎压走 logcat·TPMS，settings 读不到，故不在此列（Web 顶部卡片保持 --，以 App 仪表盘为准）。
        String[][] keys = {
            {"strCarAirSwitch", "acSwitch"},
            {"strCarWind", "fanSpeed"},
            {"strCarAirInner", "innerLoop"},
            {"strCar1409", "driverTempHalf"},
            {"strCar1410", "passTempHalf"},
            {"strCarFrontDefrost", "frontDefrost"},
            {"strCarRearDefrost", "rearDefrost"},
            {"strCarChildLock", "childLock"},
            {"strCarPm25", "pm25"},
            {"strCarMirrorHeart", "mirrorHeat"},
            {"strCarWindowForbit", "windowForbit"}
        };

        boolean first = true;
        for (String[] kv : keys) {
            // [FIX-20260927] 走 getWithResult（内置瞬时失败重试），缓解 Web 端数据"时好时坏"
            Sh.Result r = VehicleControl.getWithResult(kv[0], "setting");
            String val = r.out != null ? r.out.trim() : "";
            if (!first) sb.append(",");
            sb.append("\"").append(kv[1]).append("\":\"").append(escapeJson(val)).append("\"");
            first = false;
        }

        // 基本信息
        sb.append(",\"model\":\"").append(escapeJson(Sh.out("getprop ro.product.model"))).append("\"");
        sb.append(",\"androidVersion\":\"").append(escapeJson(Sh.out("getprop ro.build.version.release"))).append("\"");

        sb.append("}}");
        return sb.toString();
    }

    /** 需鉴权的 API（/api/info 作为发现/自检端点保持公开）。 */
        private static boolean isProtectedApi(String p) {
        return "/api/control".equals(p) || "/api/status".equals(p)
        || "/api/logs".equals(p) || "/api/diagnostic".equals(p)
        || "/api/sdk-probe".equals(p)   // [v0.3.43] system_sdk_service 探测
        || "/api/adb-debug".equals(p)   // [v0.3.43] ADB 公钥诊断
        || "/api/rec-selftest".equals(p) // [v0.3.43] 录像链路自检
        || "/api/qccam-probe".equals(p)  // [v0.3.43] QCarCam/HAB 探测
        || "/api/selftest".equals(p)     // [v0.3.44] 一键自检
        || "/api/adb-reconnect".equals(p) // [v0.3.49] 手动重连 ADB
        // [v0.3.35] 上传与安装确认必须鉴权
        || "/api/upload".equals(p) || "/api/pending-install".equals(p)
        || "/api/install-confirm".equals(p);
    }

    /** 校验 X-Auth-Token 头或 query ?t= 是否匹配。 */
    private boolean isTokenValid(String path, Map<String, String> headers) {
        String token = headers != null ? headers.get("x-auth-token") : null;
        if (token == null) token = extractTokenFromPath(path);
        return authToken == null || authToken.isEmpty() || authToken.equals(token);
    }

    /** 从 URL path 中提取 token 参数 */
    private static String extractTokenFromPath(String path) {
        int q = path.indexOf('?');
        if (q < 0) return null;
        String query = path.substring(q + 1);
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && kv.substring(0, eq).equals("t")) {
                return kv.substring(eq + 1);
            }
        }
        return null;
    }

    private String executeControl(String body) {
        try {
            String action = extractJsonValue(body, "action");
            if (action == null || action.isEmpty()) {
                return "{\"success\":false,\"error\":\"missing action\"}";
            }

            // [SECURITY] action 白名单校验，防止注入
            action = action.trim();
            if (!action.matches("[a-zA-Z0-9_]{1,50}")) {
                Logger.warn(TAG, "[SECURITY] 非法 action: " + action);
                return "{\"success\":false,\"error\":\"invalid action format\"}";
            }

            Logger.info(TAG, "[Web控制] action=" + action);
            boolean ok = false;
            String detail = "";

            // ═══ [v0.3.47] 独立录像程序 / BEV（不依赖 vehicleController）═══
            if ("recordStart".equals(action) || "recordStop".equals(action)
                    || "bevOpen".equals(action)) {
                if (appContext == null) {
                    return "{\"success\":false,\"error\":\"no appContext\"}";
                }
                try {
                    if ("bevOpen".equals(action)) {
                        android.content.Intent bi = new android.content.Intent(
                                appContext, com.c11.cartool.avm.BevActivity.class);
                        bi.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        appContext.startActivity(bi);
                        ok = true; detail = "BEV Activity 已启动";
                    } else {
                        android.content.Intent si = new android.content.Intent(
                                appContext, com.c11.cartool.rec.RecordService.class);
                        si.setAction("recordStart".equals(action)
                                ? com.c11.cartool.rec.RecordService.ACTION_START
                                : com.c11.cartool.rec.RecordService.ACTION_STOP);
                        // [v0.3.49] 支持 {"action":"recordStart","multiCam":true} 走 4 路同时录制
                        if ("recordStart".equals(action)) {
                            String mc = extractJsonValue(body, "multiCam");
                            if ("true".equalsIgnoreCase(mc) || "1".equals(mc)) {
                                si.putExtra("multiCam", true);
                            }
                        }
                        // ★ 只手动启停，绝不设 BOOT_COMPLETED / 自启
                        if ("recordStart".equals(action)) {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                appContext.startForegroundService(si);
                            } else {
                                appContext.startService(si);
                            }
                            ok = true; detail = "录像服务已启动（手动，不自启）";
                        } else {
                            appContext.stopService(si);
                            ok = true; detail = "录像服务已停止（文件已 finalize）";
                        }
                    }
                } catch (Throwable t) {
                    ok = false; detail = String.valueOf(t);
                }
                return "{\"success\":" + ok + ",\"action\":\"" + action
                        + "\",\"detail\":\"" + escapeJson(detail) + "\"}";
            }

            if (vehicleController != null) {
                switch (action) {
                    // 车锁
                    case "lockCar": ok = vehicleController.lockCar(); break;
                    case "unlockCar": ok = vehicleController.unlockCar(); break;
                    // 灯光
                    case "lowBeamOn": ok = vehicleController.lowBeamOn(); break;
                    case "lowBeamOff": ok = vehicleController.lowBeamOff(); break;
                    case "highBeamOn": ok = vehicleController.highBeamOn(); break;
                    case "highBeamOff": ok = vehicleController.highBeamOff(); break;
                    case "autoLights": ok = vehicleController.autoLights(); break;
                    case "closeAllLights": ok = vehicleController.closeAllLights(); break;
                    case "frontFogOn": ok = vehicleController.frontFogOn(); break;
                    case "frontFogOff": ok = vehicleController.frontFogOff(); break;
                    case "fogLightOn": ok = vehicleController.fogLightOn(); break;
                    case "fogLightOff": ok = vehicleController.fogLightOff(); break;
                    case "positionLightOn": ok = vehicleController.positionLightOn(); break;
                    case "positionLightOff": ok = vehicleController.positionLightOff(); break;
                    // 空调
                    case "acMaxOn": ok = vehicleController.acMaxOn(); break;
                    case "acMaxOff": ok = vehicleController.acMaxOff(); break;
                    case "acOn": ok = vehicleController.acOn(); break;
                    case "acOff": ok = vehicleController.acOff(); break;
                    case "acTempUp": ok = vehicleController.setAcTemperature(24); break;
                    case "acTempDown": ok = vehicleController.setAcTemperature(20); break;
                    case "acFanUp": ok = vehicleController.setAcFanSpeed(5); break;
                    case "acFanDown": ok = vehicleController.setAcFanSpeed(2); break;
                    // 除霜
                    case "frontDefrost": ok = vehicleController.frontDefrostOn(); break;
                    case "rearDefrost": ok = vehicleController.rearDefrostOn(); break;
                    // 儿童锁
                    case "leftChildLock": ok = vehicleController.leftChildLockOn(); break;
                    case "rightChildLock": ok = vehicleController.rightChildLockOn(); break;
                    // 后备箱
                    case "openTrunk": ok = vehicleController.openTrunk(); break;
                    case "closeTrunk": ok = vehicleController.closeTrunk(); break;
                    // 车窗
                    case "windowFLUp": ok = vehicleController.setWindow("front_left", 100); break;
                    case "windowFLDown": ok = vehicleController.setWindow("front_left", 0); break;
                    case "windowFRUp": ok = vehicleController.setWindow("front_right", 100); break;
                    case "windowFRDown": ok = vehicleController.setWindow("front_right", 0); break;
                    case "windowRLUp": ok = vehicleController.setWindow("rear_left", 100); break;
                    case "windowRLDown": ok = vehicleController.setWindow("rear_left", 0); break;
                    case "windowRRUp": ok = vehicleController.setWindow("rear_right", 100); break;
                    case "windowRRDown": ok = vehicleController.setWindow("rear_right", 0); break;
                    // 360
                    case "open360": ok = vehicleController.open360View(); break;
                    // 车窗任意开度：{action:"setWindow", window:"front_left", percent:50}
                    case "setWindow": {
                        String win = extractJsonValue(body, "window");
                        String pctStr = extractJsonValue(body, "percent");
                        if (win == null || !win.matches("front_left|front_right|rear_left|rear_right"))
                            return "{\"success\":false,\"error\":\"invalid window\"}";
                        int pct = -1;
                        try { pct = Integer.parseInt(pctStr.trim()); } catch (Exception ignored) {}
                        if (pct < 0 || pct > 100)
                            return "{\"success\":false,\"error\":\"invalid percent\"}";
                        ok = vehicleController.setWindow(win, pct);
                        break;
                    }
                    // 空调运行模式 raw：{action:"airStatus", mode:0-3}
                    case "airStatus": {
                        String modeStr = extractJsonValue(body, "mode");
                        int mode = -1;
                        try { mode = Integer.parseInt(modeStr.trim()); } catch (Exception ignored) {}
                        if (mode < 0 || mode > 3)
                            return "{\"success\":false,\"error\":\"invalid mode\"}";
                        ok = vehicleController.setAirStatusRaw(mode);
                        break;
                    }
                    // [v0.3.43] 断开并重连 ADB（验证"一律允许"是否被记住，诊断用）
                    case "reconnectAdb": {
                        try {
                            Sh.disconnectAdb();
                            Thread.sleep(500);
                            ok = Sh.connectAdb("127.0.0.1", 5555, 15000);
                        } catch (Throwable t) {
                            detail = String.valueOf(t);
                        }
                        break;
                    }
                    // [v0.3.43] 查询 ADB 通道状态（是否已连、uid、公钥指纹）
                    case "adbState": {
                        ok = Sh.isAdbConnected();
                        detail = "uid=" + Sh.getAdbUid()
                                + " fp=" + Sh.getAdbKeyFingerprint()
                                + " connected=" + ok;
                        break;
                    }
                    default:
                        return "{\"success\":false,\"error\":\"unknown action: " + escapeJson(action) + "\"}";
                }
            } else {
                return "{\"success\":false,\"error\":\"VehicleController not initialized\"}";
            }

            return "{\"success\":" + ok + ",\"action\":\"" + escapeJson(action) + "\",\"detail\":\"" + escapeJson(detail) + "\"}";
        } catch (Exception e) {
            return "{\"success\":false,\"error\":\"" + escapeJson(e.getMessage()) + "\"}";
        }
    }
    private String getLogsJson() {
        String logs = Logger.getRecentLogs(200);
        return "{\"success\":true,\"logs\":\"" + escapeJson(logs) + "\"}";
    }

    // ═══ 工具方法 ═══

    private void sendResponse(OutputStream out, int status, String contentType, byte[] body) throws IOException {
        String statusText;
        switch (status) {
            case 200: statusText = "OK"; break;
            case 401: statusText = "Unauthorized"; break;
            case 404: statusText = "Not Found"; break;
            case 413: statusText = "Payload Too Large"; break;
            case 500: statusText = "Internal Server Error"; break;
            default:  statusText = "Error"; break;
        }
        // [SECURITY] CORS 收紧：不再 * 全开
        String header = "HTTP/1.1 " + status + " " + statusText + "\r\n" +
                       "Content-Type: " + contentType + "\r\n" +
                       "Content-Length: " + body.length + "\r\n" +
                       "X-Content-Type-Options: nosniff\r\n" +
                       "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    /**
     * [FIX] JSON 字符串转义（补全控制字符/换行/Unicode）。
     * 此前只处理了 " 和 \，换行符/控制字符会导致 JSON 解析失败。
     */
    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }

    private static String extractJsonValue(String json, String key) {
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx < 0) return null;
        idx = json.indexOf(':', idx + search.length());
        if (idx < 0) return null;
        idx++;
        // 跳过空白
        while (idx < json.length() && Character.isWhitespace(json.charAt(idx))) idx++;
        if (idx >= json.length()) return null;

        if (json.charAt(idx) == '"') {
            // 字符串值
            idx++;
            StringBuilder sb = new StringBuilder();
            while (idx < json.length() && json.charAt(idx) != '"') {
                if (json.charAt(idx) == '\\' && idx + 1 < json.length()) {
                    char next = json.charAt(idx + 1);
                    switch (next) {
                        case 'n': sb.append('\n'); break;
                        case 't': sb.append('\t'); break;
                        case 'r': sb.append('\r'); break;
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        default: sb.append(next);
                    }
                    idx += 2;
                } else {
                    sb.append(json.charAt(idx));
                    idx++;
                }
            }
            return sb.toString();
        } else {
            // 数字/布尔值
            StringBuilder sb = new StringBuilder();
            while (idx < json.length() && json.charAt(idx) != ',' && json.charAt(idx) != '}') {
                sb.append(json.charAt(idx));
                idx++;
            }
            return sb.toString().trim();
        }
    }
    /**
     * [v0.3.44] 从完整 path（含 query）中提取指定参数值。
     * 例：extractQueryParam("/api/selftest?t=abc&only=adb", "only") -> "adb"
     */
    private static String extractQueryParam(String path, String key) {
        if (path == null || key == null) return null;
        int q = path.indexOf('?');
        if (q < 0) return null;
        String qs = path.substring(q + 1);
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq);
            if (!k.equals(key)) continue;
            try {
                return java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
            } catch (Throwable t) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    /**
     * [v0.3.44] 构造 selftest 单项 JSON（不含首尾括号）。
     */
    private static String item(String group, String name, boolean ok, String detail) {
        return "{\"group\":\"" + escapeJson(group)
                + "\",\"name\":\"" + escapeJson(name)
                + "\",\"ok\":" + ok
                + ",\"detail\":\"" + escapeJson(detail == null ? "" : detail)
                + "\"}";
    }
}
