package com.c11.cartool;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Shell 命令执行器（增强版）
 *
 * 改进：
 *   - 所有命令返回完整的 exit code / stdout / stderr
 *   - 支持超时（默认 10 秒）
 *   - 详细的执行日志记录
 *   - 命令执行性能统计
 *
 * 注意：
 *   普通 Android 应用通过 Runtime.exec() 获得的 shell 进程，
 *   其 uid 是应用自己的 uid（如 u0_a123），不是 shell uid(2000)，更不是 root。
 *   因此：
 *     - getprop / settings get：大部分可读，敏感属性可能被屏蔽
 *     - settings put：需要 WRITE_SECURE_SETTINGS，普通应用无此权限
 *     - am broadcast：可执行，但接收方可能有签名权限保护而拒绝
 *     - logcat：Android 4.1+ 限制普通应用只能读取自己进程的日志
 * v0.3.7 优化：统一 IO 线程池（替代散落的 new Thread().start()）
 */
public final class Sh {

    private static final String TAG = "Shell";
    private static android.content.Context appContext;

    // [PERF] 统一 IO 线程池（3 线程 daemon）
    private static final java.util.concurrent.ExecutorService IO_EXECUTOR =
        java.util.concurrent.Executors.newFixedThreadPool(3, new java.util.concurrent.ThreadFactory() {
            private int count = 0;
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "c11-io-" + (++count));
                t.setDaemon(true);
                return t;
            }
        });

    /** 异步执行任务（使用统一线程池） */
    public static java.util.concurrent.Future<?> submitAsync(Runnable task) {
        return IO_EXECUTOR.submit(task);
    }

    /** 关闭线程池 */
    public static void shutdownExecutor() {
        IO_EXECUTOR.shutdown();
        try { IO_EXECUTOR.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
    }

    /** 设置应用上下文（用于 ADB 密钥存储） */
    public static void setContext(android.content.Context ctx) {
        appContext = ctx.getApplicationContext();
    }

    /** 默认超时时间（毫秒） */
    public static final long DEFAULT_TIMEOUT_MS = 10000;

    // ═══ 连接状态监听（UI 实时刷新）═══
    public interface StateListener {
        void onAdbStateChanged(boolean connected, int uid);
    }

    private static final List<StateListener> stateListeners = new ArrayList<>();
    private static final Object listenerLock = new Object();

    /** 注册 ADB 状态监听器（主界面实时刷新连接状态） */
    public static void addStateListener(StateListener l) {
        synchronized (listenerLock) {
            if (!stateListeners.contains(l)) stateListeners.add(l);
        }
    }

    /** 注销状态监听器 */
    public static void removeStateListener(StateListener l) {
        synchronized (listenerLock) {
            stateListeners.remove(l);
        }
    }

    /** 通知所有监听器（在状态变化时调用） */
    private static void notifyStateChanged() {
        synchronized (listenerLock) {
            if (stateListeners.isEmpty()) return;
            final boolean conn = isAdbConnected();
            final int uid = adbUid;
            for (StateListener l : stateListeners) {
                try { l.onAdbStateChanged(conn, uid); } catch (Exception ignored) {}
            }
        }
    }

    // ═══ ADB 连接管理（连接+状态内聚）═══
    private static AdbClient adbClient = null;
    private static final Object adbLock = new Object();
    private static int adbUid = -1;          // -1=未知, 2000=shell, 0=root
    private static String adbHost = "127.0.0.1";
    private static int adbPort = 5555;
    private static long lastConnectTime = 0;

    // ═══ 心跳保活（每 20s 一次，断线自动重连）═══
    private static final long KEEPALIVE_INTERVAL_MS = 20000;
    private static final int MAX_RECONNECT_ATTEMPTS = 3;
    /**
     * [v0.3.32] 放弃后的深度退避：每 N 个心跳周期(默认 60s)重试一次。
     * 原实现 3 次失败即置 adbClient=null 永久放弃，只能等用户手动操作；
     * 改为进入慢速重试，车机 ADB 恢复后自动重连，无需用户干预。
     */
    private static final int DEEP_BACKOFF_CYCLES = 3;
    private static int deepBackoffCounter = 0;
    private static Thread keepAliveThread = null;
    private static volatile boolean keepAliveRunning = false;
    private static volatile long lastAdbStateChange = 0;
    /** 最近一次加载的 ADB 公钥指纹（断线后诊断仍可显示） */
    private static volatile String lastKeyFingerprint = "未初始化（连接 ADB 后生成/加载）";

    /**
     * 启动 ADB 心跳保活线程（幂等，重复调用无副作用）。
     * 职责：
     *   - 连接存在但断线时自动重连（带退避与次数上限）
     *   - 周期刷新 uid（shell 权限状态保持准确）
     *   - 状态变化通知监听器（UI 实时刷新）
     */
    public static void startKeepAlive() {
        synchronized (adbLock) {
            if (keepAliveRunning) return;
            keepAliveRunning = true;
        }
        keepAliveThread = new Thread(() -> {
            int failStreak = 0;
            while (keepAliveRunning) {
                try { Thread.sleep(KEEPALIVE_INTERVAL_MS); } catch (InterruptedException e) { break; }
                synchronized (adbLock) {
                    if (adbClient == null) { failStreak = 0; continue; }
                    if (!adbClient.isConnected()) {
                        // 断线：尝试自动重连（带次数上限，避免无意义风暴）
                        if (failStreak >= MAX_RECONNECT_ATTEMPTS) {
                            // [v0.3.32] 不再永久放弃：进入深度退避慢速重试
                            // 保留 adbClient，避免状态彻底丢失；每 60s 试一次
                            deepBackoffCounter++;
                            if (deepBackoffCounter < DEEP_BACKOFF_CYCLES) {
                                continue;
                            }
                            deepBackoffCounter = 0;
                            Logger.warn(TAG, "自动重连连续失败 "
                                    + MAX_RECONNECT_ATTEMPTS
                                    + " 次，转入慢速重试（每 60s 一次）");
                            failStreak = 0;
                            adbUid = -1;
                            notifyStateChanged();
                            // 不置 adbClient=null，继续走下面重连逻辑
                        }
                        failStreak++;
                        Logger.warn(TAG, "心跳检测到断线，自动重连(" + failStreak + "/" + MAX_RECONNECT_ATTEMPTS + ")...");
                        try { adbClient.close(); } catch (Exception ignored) {}
                        adbClient = new AdbClient(adbHost, adbPort);
                        if (appContext != null && adbClient.initKeys(appContext)) {
                            lastKeyFingerprint = adbClient.keyFingerprint();
                        }
                        if (adbClient.connect(15000)) {
                            failStreak = 0;
                            deepBackoffCounter = 0;   // [v0.3.32] 成功后重置退避
                            lastConnectTime = System.currentTimeMillis();
                            Logger.ok(TAG, "自动重连成功");
                            detectUidAfterConnect();
                            notifyStateChanged();
                        } else {
                            Logger.error(TAG, "自动重连失败");
                        }
                        continue;
                    }
                    // 已连接：周期刷新 uid，保持 shell 状态准确
                    int oldUid = adbUid;
                    Result r = adbClient.shell("id -u", 5000);
                    if (r.exit == 0) {
                        try { adbUid = Integer.parseInt(r.out.trim().replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
                    }
                    if (adbUid != oldUid) {
                        Logger.info(TAG, "uid 更新: " + oldUid + " → " + adbUid);
                        notifyStateChanged();
                    }
                }
            }
        }, "AdbKeepAlive");
        keepAliveThread.setDaemon(true);
        keepAliveThread.start();
        Logger.info(TAG, "ADB 心跳保活已启动(间隔 " + KEEPALIVE_INTERVAL_MS / 1000 + "s)");
    }

    /** 停止心跳保活线程 */
    public static void stopKeepAlive() {
        keepAliveRunning = false;
        if (keepAliveThread != null) keepAliveThread.interrupt();
    }

    /** 获取 ADB shell uid（-1=未连接或未知） */
    public static int getAdbUid() { synchronized(adbLock) { return adbUid; } }

    /**
     * 获取本地 ADB 公钥指纹（同一安装应恒定）。
     * 诊断报告用它与车机授权弹窗指纹比对：指纹恒定但车机仍每次重弹，即车机端不保存密钥。
     * 断线后返回最近一次连接缓存的指纹。
     */
    public static String getAdbKeyFingerprint() {
        synchronized (adbLock) {
            if (adbClient != null) {
                try { return adbClient.keyFingerprint(); }
                catch (Exception e) { return "读取失败: " + e.getMessage(); }
            }
            return lastKeyFingerprint;
        }
    }

    /** 获取权限描述文本 */
    public static String getPermissionLabel() {
        synchronized (adbLock) {
            if (adbClient == null || !adbClient.isConnected()) return "普通应用权限";
            if (adbUid == 2000) return "ADB shell (uid=2000)";
            if (adbUid == 0) return "ROOT (uid=0)";
            return "ADB已连接 (uid检测中...)";
        }
    }

    /** 连接后检测 uid（带重试，预热后执行） */
    private static void detectUidAfterConnect() {
        for (int i = 0; i < 3; i++) {
            try { Thread.sleep(i == 0 ? 400 : 300); } catch (Exception ignored) {}
            Result r = adbClient.shell("id -u", 5000);
            String s = r.out != null ? r.out.trim() : "";
            if (r.exit == 0 && !s.isEmpty()) {
                try {
                    adbUid = Integer.parseInt(s.replaceAll("[^0-9]", ""));
                    Logger.ok(TAG, "UID 检测成功: " + adbUid);
                    return;
                } catch (Exception ignored) {}
            }
            Logger.warn(TAG, "UID 检测尝试" + (i+1) + "失败: '" + s + "'");
        }
        adbUid = -1;
        Logger.warn(TAG, "UID 检测3次均失败");
    }

    /**
     * 连接成功后把本端公钥写入车机 {@code /data/misc/adb/adb_keys}，固化授权（免每次重弹）。
     * 仅当 shell 对该文件可写时有效；失败返回真实原因（权限/路径），不影响主连接。
     * 公钥为 base64 + 空格 + comment，不含 shell 元字符，用单引号包裹追加。
     */
    public static String persistKeyToDevice() {
        synchronized (adbLock) {
            if (adbClient == null || !adbClient.isConnected()) return "未连接，无法固化";
            String pub = adbClient.getPublicKeyLine();
            if (pub == null || pub.isEmpty()) return "公钥为空";

            StringBuilder sb = new StringBuilder();
            Result ls = adbClient.shell("ls -ld /data/misc/adb; ls -l /data/misc/adb/adb_keys", 6000);
            sb.append("现状: ").append(ls.out != null ? ls.out.trim() : "(无)");
            if (ls.err != null && !ls.err.isEmpty()) sb.append(" / ").append(ls.err.trim());

            adbClient.shell("mkdir -p /data/misc/adb", 5000);
            adbClient.shell("touch /data/misc/adb/adb_keys", 5000);

            Result cat = adbClient.shell("cat /data/misc/adb/adb_keys", 6000);
            String existing = cat.out != null ? cat.out : "";
            if (existing.contains(pub)) {
                sb.append("\n公钥已在 adb_keys，无需重复写入");
                return sb.toString();
            }

            Result w = adbClient.shell("echo '" + pub + "' >> /data/misc/adb/adb_keys", 6000);
            sb.append("\n写入 exit=").append(w.exit);
            if (w.err != null && !w.err.isEmpty()) sb.append(" err=").append(w.err.trim());
            adbClient.shell("chmod 640 /data/misc/adb/adb_keys", 5000);

            Result verify = adbClient.shell("cat /data/misc/adb/adb_keys", 6000);
            boolean ok = verify.out != null && verify.out.contains(pub);
            sb.append("\n固化").append(ok
                    ? "成功（重连应免授权；若重启被清空则需重做）"
                    : "失败（shell 可能无权写 /data/misc/adb）");
            return sb.toString();
        }
    }

    /**
     * 连接到本地 adbd (127.0.0.1:5555)
     * 连接成功后，所有命令将通过 adb shell 执行，获得 shell uid(2000) 权限
     */
    public static boolean connectAdb(String host, int port, int timeoutMs) {
        synchronized (adbLock) {
            if (adbClient != null && adbClient.isConnected()) {
                Logger.info(TAG, "ADB 已连接，无需重复连接");
                return true;
            }
            adbClient = new AdbClient(host, port);
            if (appContext == null || !adbClient.initKeys(appContext)) {
                Logger.error(TAG, "ADB 密钥初始化失败，终止连接（避免使用临时密钥导致反复弹授权框）");
                adbClient = null;
                adbUid = -1;
                notifyStateChanged();
                return false;
            }
            lastKeyFingerprint = adbClient.keyFingerprint();
            adbHost = host;
            adbPort = port;
            boolean ok = adbClient.connect(timeoutMs);
            if (ok) {
                lastConnectTime = System.currentTimeMillis();
                Logger.ok(TAG, "ADB 连接成功，预热中...");
                // 在后台检测 uid（不阻塞连接返回）
                // [PERF] 使用统一线程池
                submitAsync(() -> {
                    synchronized (adbLock) {
                        if (adbClient != null && adbClient.isConnected()) {
                            detectUidAfterConnect();
                            try {
                                Logger.info(TAG, "授权固化: "
                                        + persistKeyToDevice().replace("\n", " | "));
                            } catch (Exception e) {
                                Logger.warn(TAG, "授权固化异常: " + e.getMessage());
                            }
                            // [v0.3.26] ADB 连接成功即用 ADB 给自己授权无障碍服务
                            // （免去手动去系统设置开启，开机自动化/ADB弹窗自动点即可用）
                            try {
                                Logger.info(TAG, "无障碍自授权: " + grantAssistAccess());
                            } catch (Exception e) {
                                Logger.warn(TAG, "无障碍自授权异常: " + e.getMessage());
                            }
                            // [v0.3.31] 连接成功即静默授予其余系统权限
                            // （WRITE_SECURE_SETTINGS / READ_LOGS / 悬浮窗），用户零打扰
                            try {
                                int n = com.c11.cartool.assist.PermissionCenter
                                        .autoGrant(appContext);
                                Logger.info(TAG, "静默权限授予: " + n + " 项");
                            } catch (Throwable e) {
                                Logger.warn(TAG, "静默权限授予异常: " + e.getMessage());
                            }
                            notifyStateChanged();
                        }
                    }
                });
            } else {
                adbClient = null;
                adbUid = -1;
            }
            notifyStateChanged();
            return ok;
        }
    }

    /**
     * [v0.3.26] 用 ADB（shell uid=2000）为自己授权无障碍服务：
     * pm enable 组件 + 追加写入 enabled_accessibility_services + accessibility_enabled=1。
     * 追加而非覆盖，避免清掉用户已启用的其它无障碍服务。
     */
    public static String grantAssistAccess() {
        synchronized (adbLock) {
            if (adbClient == null || !adbClient.isConnected()) return "未连接，跳过";
            String comp = appContext.getPackageName()
                    + "/com.c11.cartool.assist.C11AssistService";
            StringBuilder sb = new StringBuilder();
            Result en = adbClient.shell("pm enable " + comp, 6000);
            sb.append("pm enable exit=").append(en.exit);
            Result cur = adbClient.shell(
                    "settings get secure enabled_accessibility_services", 6000);
            String existing = cur.out != null ? cur.out.trim() : "";
            sb.append(" | 现有=").append(existing.isEmpty() ? "(空)" : existing);
            if (existing.contains(comp)) {
                sb.append(" | 已在列表，无需追加");
            } else {
                String merged = existing.isEmpty() ? comp : existing + ":" + comp;
                Result put = adbClient.shell(
                        "settings put secure enabled_accessibility_services '" + merged + "'", 6000);
                sb.append(" | 追加 exit=").append(put.exit);
                adbClient.shell("settings put secure accessibility_enabled 1", 5000);
                sb.append(" | accessibility_enabled=1");
            }
            return sb.toString();
        }
    }

    /** 便捷方法：连接本地 adbd */
    public static boolean connectLocalAdb() {
        return connectAdb("127.0.0.1", 5555, 15000);
    }

    // ═══ 启动自动连接（打开 App 即后台重试）═══
    // [v0.3.26] 开机策略：间隔 10s、上限 90s（9 次尝试）
    // [v0.3.41] 减少重复授权弹窗优化（2026-12-09）：
    //   问题：每次 connectAdb 未授权都会弹一次"允许调试"框；实测无障碍服务冷启动
    //         需约 25s 才生效，而原策略 10s 间隔猛冲 9 次 → 前 2~3 次弹窗无人点 → 堆积卡死。
    //   方案：① 首次连接前先等无障碍就绪（最多 30s）；② 指数退避替代固定间隔；
    //         ③ 同一时刻只连一个地址（去掉 127.0.0.1/wlan0 双线并进）。
    private static final int AUTO_CONNECT_MAX_ATTEMPTS = 6;
    private static final long AUTO_CONNECT_INTERVAL_MS = 10000;
    /** 指数退避上限（毫秒）：10s→20s→40s→80s→80s… */
    private static final long AUTO_CONNECT_MAX_BACKOFF_MS = 80000;
    /** 首次连接前等待无障碍就绪的上限（毫秒）。实测冷启动约需 25s。 */
    private static final long A11Y_READY_WAIT_MS = 30000;
    /** 无障碍就绪检查间隔（毫秒） */
    private static final long A11Y_READY_POLL_MS = 2000;

    /**
     * 等待无障碍服务就绪（最多 {@link #A11Y_READY_WAIT_MS}）。
     *
     * <p>为什么需要：无障碍就绪前，ADB 授权弹窗没人自动点，会导致弹窗堆积。
     * 先等它就绪，能显著减少"白弹"的授权框。</p>
     *
     * <p>注意：本方法不依赖 ADB（用本地 settings 读），无障碍未启用时最多等到超时。</p>
     */
    private static void awaitA11yReady() {
        long deadline = System.currentTimeMillis() + A11Y_READY_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            try {
                // 本地读取（不依赖 ADB）：enabled_accessibility_services 含本包即视为就绪
                String pkg = appContext == null ? null : appContext.getPackageName();
                if (pkg != null) {
                    String v = android.provider.Settings.Secure.getString(
                            appContext.getContentResolver(),
                            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    if (v != null && v.contains(pkg)) {
                        Logger.info(TAG, "无障碍服务已就绪，开始自动连接 ADB");
                        return;
                    }
                }
            } catch (Throwable ignored) { }
            try { Thread.sleep(A11Y_READY_POLL_MS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        Logger.warn(TAG, "等待无障碍就绪超时（" + A11Y_READY_WAIT_MS
                + "ms），继续尝试连接（授权框可能无人自动点）");
    }

    /**
     * 启动时自动连接 ADB：先等无障碍就绪，再按【指数退避】尝试。
     *
     * <p>v0.3.41 变更：原固定 10s 间隔 ×9 次会放大重复授权弹窗，改为
     * 10s→20s→40s→80s 退避，总尝试上限降到 6 次，显著减少弹窗次数。</p>
     */
    public static void autoConnect(String host, int port, int timeoutMs) {
        submitAsync(() -> {
            awaitA11yReady();
            long backoff = AUTO_CONNECT_INTERVAL_MS;
            for (int attempt = 1; attempt <= AUTO_CONNECT_MAX_ATTEMPTS; attempt++) {
                Logger.info(TAG, "自动连接 ADB（第" + attempt + "/" + AUTO_CONNECT_MAX_ATTEMPTS + "次）...");
                if (connectAdb(host, port, timeoutMs) && isAdbConnected()) {
                    Logger.ok(TAG, "自动连接成功（第" + attempt + "次尝试）");
                    return;
                }
                if (attempt < AUTO_CONNECT_MAX_ATTEMPTS) {
                    try { Thread.sleep(backoff); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                    backoff = Math.min(backoff * 2, AUTO_CONNECT_MAX_BACKOFF_MS);
                }
            }
            Logger.warn(TAG, "自动连接 " + AUTO_CONNECT_MAX_ATTEMPTS
                    + " 次均失败，停止自动连接（可点状态条手动连接）");
        });
    }

    /**
     * 自动连接本地 adbd（真机/模拟器通用）。
     * [v0.3.41] 改为【单地址优先 + 失败再换】：不再 127.0.0.1/wlan0 双线并进，
     * 避免同一轮里对两个地址各弹一次授权框。
     */
    public static void autoConnectLocal() {
        java.util.List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        String wlan = getWlanIp();
        if (wlan != null && !hosts.contains(wlan)) hosts.add(wlan);
        autoConnectMulti(hosts.toArray(new String[0]), 5555, 10000);
    }

    /**
     * 多地址轮替自动连接。
     * [v0.3.41] 指数退避 + 无障碍就绪等待；地址轮替保持不变（每轮换一个地址试）。
     */
    private static void autoConnectMulti(String[] hosts, int port, int timeoutMs) {
        submitAsync(() -> {
            awaitA11yReady();
            long backoff = AUTO_CONNECT_INTERVAL_MS;
            for (int attempt = 1; attempt <= AUTO_CONNECT_MAX_ATTEMPTS; attempt++) {
                String host = hosts[(attempt - 1) % hosts.length];
                Logger.info(TAG, "自动连接 ADB（第" + attempt + "/" + AUTO_CONNECT_MAX_ATTEMPTS
                        + "次）" + host + ":" + port + " ...");
                if (connectAdb(host, port, timeoutMs) && isAdbConnected()) {
                    Logger.ok(TAG, "自动连接成功（第" + attempt + "次，" + host + ":" + port + "）");
                    return;
                }
                Logger.warn(TAG, "连接失败 " + host + ":" + port
                        + "（adbd 未监听该地址、被 SELinux 拦截或未授权；详见命令日志）");
                if (attempt < AUTO_CONNECT_MAX_ATTEMPTS) {
                    try { Thread.sleep(backoff); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                    backoff = Math.min(backoff * 2, AUTO_CONNECT_MAX_BACKOFF_MS);
                }
            }
            Logger.warn(TAG, "自动连接 " + AUTO_CONNECT_MAX_ATTEMPTS
                    + " 次均失败，停止自动连接（可点状态条手动连接）");
        });
    }

    /** 取 wlan0 的 IPv4 地址（用于自动连接候选；失败返 null，不影响 127.0.0.1 尝试） */
    private static String getWlanIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (ni == null || !"wlan0".equals(ni.getName())) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof java.net.Inet4Address) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            Logger.warn(TAG, "读取 wlan0 IP 失败: " + e.getMessage());
        }
        return null;
    }

    /** 断开 ADB 连接 */
    public static void disconnectAdb() {
        synchronized (adbLock) {
            if (adbClient != null) {
                adbClient.close();
                adbClient = null;
                adbUid = -1;
                Logger.info(TAG, "ADB 已断开，恢复本地 shell 模式");
                notifyStateChanged();
            }
        }
    }

    /** 检查 ADB 是否已连接 */
    public static boolean isAdbConnected() {
        synchronized (adbLock) {
            return adbClient != null && adbClient.isConnected();
        }
    }

    public static class Result {
        public final int exit;
        public final String out;
        public final String err;
        public final long durationMs;
        public final boolean timeout;
        public final String channel;   // "adb"=通过 adb shell(uid2000) | "local"=应用本地 shell

        public Result(int exit, String out, String err, long durationMs, boolean timeout) {
            this(exit, out, err, durationMs, timeout, null);
        }

        public Result(int exit, String out, String err, long durationMs, boolean timeout, String channel) {
            this.exit = exit;
            this.out = out;
            this.err = err;
            this.durationMs = durationMs;
            this.timeout = timeout;
            this.channel = channel;
        }

        public boolean ok() { return exit == 0 && !timeout; }
        public String trim() { return out == null ? "" : out.trim(); }
        public boolean contains(String s) { return out != null && out.contains(s); }

        /** 获取完整的诊断信息（用于日志显示，含通道与执行结果） */
        public String toDiagnosticString() {
            StringBuilder sb = new StringBuilder();
            sb.append("channel=").append(channel == null ? "?" : channel);
            sb.append(", exit=").append(exit);
            sb.append(", duration=").append(durationMs).append("ms");
            if (timeout) sb.append(" [TIMEOUT]");
            if (out != null && !out.isEmpty()) {
                sb.append("\n--- stdout ---\n").append(out);
            }
            if (err != null && !err.isEmpty()) {
                sb.append("\n--- stderr ---\n").append(err);
            }
            return sb.toString();
        }
    }

    /**
     * 执行 shell 命令（默认超时 10 秒）
     */
    public static Result run(String cmd) {
        return run(cmd, DEFAULT_TIMEOUT_MS);
    }

    /**
     * 执行 shell 命令（指定超时）
     *
     * @param cmd 命令字符串
     * @param timeoutMs 超时时间（毫秒），0 表示不超时
     */
    public static Result run(String cmd, long timeoutMs) {
        // 如果 ADB 已连接，通过 adb shell 执行（获得 shell uid=2000 权限）
        if (adbClient != null) {
            synchronized (adbLock) {
                if (adbClient != null && adbClient.isConnected()) {
                    Result r = adbClient.shell(cmd, timeoutMs);
                    // 记录日志（含通道标识，失败不静默）
                    if (!r.ok()) {
                        Logger.warn(TAG, "[adb] 命令失败: " + cmd + "\n" + r.toDiagnosticString());
                    } else {
                        Logger.debug(TAG, "[adb] 命令成功(" + r.durationMs + "ms): " + cmd);
                    }
                    Logger.onPerf(cmd, r.durationMs);
                    return new Result(r.exit, r.out, r.err, r.durationMs, r.timeout, "adb");
                }
                // 连接对象存在但已断开：交给心跳线程自动重连，本次按本地执行并明确标注
                if (adbClient != null) {
                    Logger.warn(TAG, "[adb] 连接已断开，本次命令按本地 shell 执行（心跳线程将自动重连）: " + cmd);
                }
            }
        }

        // 本地 shell 模式（应用 uid）
        long start = System.currentTimeMillis();
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});

            // 读取 stdout 和 stderr（必须在独立线程，否则可能死锁）
            StreamReader outReader = new StreamReader(p.getInputStream());
            StreamReader errReader = new StreamReader(p.getErrorStream());
            outReader.start();
            errReader.start();

            // 等待进程结束或超时
            boolean finished;
            if (timeoutMs > 0) {
                finished = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } else {
                p.waitFor();
                finished = true;
            }

            // 等待输出读取线程完成
            outReader.join(500);
            errReader.join(500);

            long duration = System.currentTimeMillis() - start;

            if (!finished) {
                p.destroyForcibly();
                Logger.warn(TAG, "[local] 命令超时(" + timeoutMs + "ms): " + cmd);
                return new Result(-1, outReader.getResult(), errReader.getResult(), duration, true, "local");
            }

            int exit = p.exitValue();
            Result r = new Result(exit, outReader.getResult(), errReader.getResult(), duration, false, "local");

            // 记录执行日志（失败不静默）
            if (exit != 0) {
                Logger.warn(TAG, "[local] 命令失败: " + cmd + "\n" + r.toDiagnosticString());
            } else {
                Logger.debug(TAG, "[local] 命令成功(" + duration + "ms): " + cmd);
            }

            Logger.onPerf(cmd, duration);
            return r;

        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            Logger.error(TAG, "[local] 命令执行异常: " + cmd + " -> " + e.getMessage());
            if (p != null) {
                try { p.destroyForcibly(); } catch (Exception ignored) {}
            }
            return new Result(-1, "", e.getMessage(), duration, false, "local");
        }
    }

    /**
     * 执行命令并返回 stdout（trim 后）
     */
    public static String out(String cmd) {
        return run(cmd).trim();
    }

    /**
     * 执行命令并返回是否成功
     */
    public static boolean ok(String cmd) {
        return run(cmd).ok();
    }

    /**
     * 获取当前 uid（优先返回 ADB 缓存的 uid，避免重复执行命令）
     */
    public static int uid() {
        synchronized (adbLock) {
            if (adbClient != null && adbClient.isConnected() && adbUid >= 0) {
                return adbUid;
            }
        }
        // ADB 未连接或 uid 未知，实时查询本地 uid
        try {
            return Integer.parseInt(out("id -u").replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 获取当前进程完整 id 信息
     */
    public static String whoami() { return out("id"); }

    /**
     * 报告/采集/日志统一存储目录：下载目录/软件同名目录（如 /sdcard/Download/C11 车控/）。
     * 与 LogStore 双日志同目录，便于用户在文件管理器一次性找到全部日志。
     */
    public static File exportDir() {
        return LogStore.logDir();
    }

    /**
     * 写文件到设备
     */
    public static boolean writeFile(String path, String content) {
        try (FileWriter fw = new FileWriter(new File(path))) {
            fw.write(content);
            return true;
        } catch (Exception e) {
            Result r = run("echo '" + content.replace("'", "'\\''") + "' > " + path);
            return r.ok();
        }
    }

    /**
     * 从设备读文件
     */
    public static String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) return "";
            try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(line);
                }
                return sb.toString();
            }
        } catch (Exception e) {
            return out("cat " + path);
        }
    }

    /**
     * 读取 InputStream 全部内容
     */
    public static String read(InputStream is) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    /**
     * 独立线程读取 InputStream，避免死锁
     */
    private static class StreamReader extends Thread {
        private final InputStream is;
        private volatile String result;

        StreamReader(InputStream is) {
            this.is = is;
        }

        @Override
        public void run() {
            result = read(is);
        }

        String getResult() {
            return result == null ? "" : result;
        }
    }
}
