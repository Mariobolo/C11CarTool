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

    /** [v0.1.1] 供通道判断 assets 能力用（如 pump 是否有 dfx 载荷）。 */
    public static android.content.Context app() { return appContext; }

    /** [v0.1.2] 供子包做轻量本地操作（chmod/rm 等，不走通道）。 */
    public static Result local(String cmd, long timeoutMs) {
        return runDirect(cmd, timeoutMs);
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
        // [2026-12-21 N-12] 锁序修正：先在 adbLock 下取快照，再在 listenerLock 下拷监听器，
        // 最后在【两把锁之外】回调；不再 listenerLock→adbLock 嵌套，也不让回调阻塞 adbLock。
        boolean conn;
        int uid;
        synchronized (adbLock) {
            conn = adbClient != null && adbClient.isConnected();
            uid = adbUid;
        }
        java.util.List<StateListener> snapshot;
        synchronized (listenerLock) {
            if (stateListeners.isEmpty()) return;
            snapshot = new java.util.ArrayList<>(stateListeners);
        }
        for (StateListener l : snapshot) {
            try { l.onAdbStateChanged(conn, uid); } catch (Exception ignored) {}
        }
    }

    // ═══ ADB 连接管理（连接+状态内聚）═══
    private static AdbClient adbClient = null;

    /** [v0.6.0 P0-1] 供 ExecChannel 访问 ADB 客户端（通道4） */
    static AdbClient getAdbClient() { synchronized (adbLock) { return adbClient; } }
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
    /** [v0.3.44] 未授权暂停重连的日志去重标志（避免每 20s 刷一条） */
    private static volatile boolean authPausedLogged = false;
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
                /*
                 * [2026-12-21 N-12] 心跳不再整段持 adbLock：旧的 synchronized(adbLock) 包住 connect(15s)、
                 * initKeys、shell 与 detectUidAfterConnect，导致 /api/info、/api/exec 等所有读 adbClient
                 * 的路径被一起阻塞最长 ~20s+。现在锁只保护引用/状态读写，慢操作在锁外进行。
                 */
                AdbClient c;
                synchronized (adbLock) {
                    if (adbClient == null) {
                        // [2026-12-20 N-15] 初始连接失败曾把 adbClient 置 null 导致心跳直接 continue、无自动重连；
                        // 非未授权失败时重建对象进入下面的重连逻辑；未授权仍暂停避免弹窗风暴。
                        if (lastAuthFailed) {
                            failStreak = 0; adbUid = -1;
                            notifyStateChanged();
                            continue;
                        }
                        adbClient = new AdbClient(adbHost, adbPort);
                    }
                    c = adbClient;
                }
                if (!c.isConnected()) {
                    /*
                     * [v0.3.44 ★弹窗风暴根治] 未授权时【绝不】自动重连！
                     * 上次连接因"未授权"失败 → 停止自动重连，等用户手动点连接；
                     * 只有"已授权但断线"（如网络抖动）才自动重连。
                     */
                    if (c.lastAuthRequested() || lastAuthFailed) {
                        if (!authPausedLogged) {
                            Logger.warn(TAG, "ADB 未授权 —— 心跳已暂停自动重连"
                                    + "（继续重连只会反复弹授权框）。"
                                    + "请在车机点'一律允许'后手动连接。");
                            authPausedLogged = true;
                        }
                        failStreak = 0;
                        synchronized (adbLock) { adbUid = -1; }
                        notifyStateChanged();
                        continue;
                    }
                    authPausedLogged = false;
                    // 断线：尝试自动重连（带次数上限，避免无意义风暴）
                    if (failStreak >= MAX_RECONNECT_ATTEMPTS) {
                        // [v0.3.32] 不再永久放弃：进入深度退避慢速重试（每 60s 一次）
                        deepBackoffCounter++;
                        if (deepBackoffCounter < DEEP_BACKOFF_CYCLES) continue;
                        deepBackoffCounter = 0;
                        Logger.warn(TAG, "自动重连连续失败 " + MAX_RECONNECT_ATTEMPTS
                                + " 次，转入慢速重试（每 60s 一次）");
                        failStreak = 0;
                        synchronized (adbLock) { adbUid = -1; }
                        notifyStateChanged();
                    }
                    failStreak++;
                    Logger.warn(TAG, "心跳检测到断线，自动重连(" + failStreak + "/" + MAX_RECONNECT_ATTEMPTS + ")...");
                    try { c.close(); } catch (Exception ignored) { }
                    boolean success = connectAndPublish(c, 15000);
                    if (success) {
                        failStreak = 0;
                        deepBackoffCounter = 0;   // [v0.3.32] 成功后重置退避
                        Logger.ok(TAG, "自动重连成功");
                        notifyStateChanged();
                    } else {
                        Logger.error(TAG, "自动重连失败");
                    }
                    continue;
                }
                // 已连接：周期刷新 uid（锁外执行 shell），保持 shell 状态准确。
                int oldUid = getAdbUid();
                Result r = c.shell("id -u", 5000);
                int newUid = oldUid;
                if (r.exit == 0 && r.out != null) {
                    try { newUid = Integer.parseInt(r.out.trim().replaceAll("[^0-9]", "")); } catch (Exception ignored) { }
                }
                boolean changed;
                synchronized (adbLock) {
                    changed = newUid != adbUid && c == adbClient;
                    if (c == adbClient && r.exit == 0) adbUid = newUid;
                }
                if (changed) {
                    Logger.info(TAG, "uid 更新: " + oldUid + " → " + newUid);
                    notifyStateChanged();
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
        // [2026-12-21 N-12] 只在 adbLock 下取引用，3 次 shell 均在锁外执行；结果按引用一致性回写。
        AdbClient c;
        synchronized (adbLock) { c = adbClient; }
        if (c == null) return;
        for (int i = 0; i < 3; i++) {
            try { Thread.sleep(i == 0 ? 400 : 300); } catch (Exception ignored) {}
            Result r = c.shell("id -u", 5000);
            String s = r.out != null ? r.out.trim() : "";
            if (r.ok() && !s.isEmpty()) {
                try {
                    int uid = Integer.parseInt(s.replaceAll("[^0-9]", ""));
                    synchronized (adbLock) { if (adbClient == c) adbUid = uid; }
                    Logger.ok(TAG, "UID 检测成功: " + uid);
                    return;
                } catch (Exception ignored) {}
            }
            Logger.warn(TAG, "UID 检测尝试" + (i+1) + "失败: '" + s + "'");
        }
        synchronized (adbLock) { if (adbClient == c) adbUid = -1; }
        Logger.warn(TAG, "UID 检测3次均失败");
    }

    /**
     * [v0.3.43 重写] 诊断 adb_keys 授权状态 —— 不再尝试写入。
     *
     * <p><b>为什么不再写</b>：SELinux 策略铁证（报告194）显示：
     * adbd 对 adb_keys_file 只有 search+read，system_server 才有 write。
     * shell 域连 search 都被拒（实测 denied），所以任何 shell 写操作
     * （mkdir/touch/echo >>/chmod）都是徒劳且拖慢连接。</p>
     *
     * <p><b>授权记忆的正确机制</b>：用户点"一律允许"时，由 system_server 的
     * AdbDebuggingManager 把公钥写入 adb_keys —— 与 App 无关。
     * App 唯一要做的就是给出【格式正确的公钥】（见 AdbClient 的修复）：
     * AUTH payload 发 524 字节二进制，adbd 自己 base64 后存盘。</p>
     *
     * <p>本方法仅做只读诊断，供日志确认状态。</p>
     */
    public static String persistKeyToDevice() {
        AdbClient c;
        synchronized (adbLock) { c = adbClient; }
        if (c == null || !c.isConnected()) return "未连接";
        {
            // 只读检查：adb_keys 是否包含我们的公钥行（shell 在锁外执行）
            Result cat = c.shell(
                    "cat /data/misc/adb/adb_keys 2>/dev/null || echo __NO_ACCESS__", 6000);
            String out = cat.out != null ? cat.out : "";
            if (out.contains("__NO_ACCESS__") || out.trim().isEmpty()) {
                return "adb_keys 不可读（shell 无 search 权限，属正常）；"
                        + "授权由 system_server 在用户点'允许'时写入，App 不干预";
            }
            String pub = c.getPublicKeyLine();
            boolean has = pub != null && !pub.isEmpty() && out.contains(pub);
            return has ? "adb_keys 已含本端公钥（授权已记忆）"
                       : "adb_keys 可读但未含本端公钥（需在车机点'一律允许'，"
                         + "由 system_server 写入；确认 AUTH payload 已发二进制公钥）";
        }
    }

    /**
     * 连接到本地 adbd (127.0.0.1:5555)
     * 连接成功后，所有命令将通过 adb shell 执行，获得 shell uid(2000) 权限
     */
    public static boolean connectAdb(String host, int port, int timeoutMs) {
        // [2026-12-21 N-12] 连接/initKeys 不再持 adbLock：只保护引用与状态发布，慢操作锁外执行。
        AdbClient existing;
        synchronized (adbLock) { existing = adbClient; }
        if (existing != null && existing.isConnected()) {
            Logger.info(TAG, "ADB 已连接，无需重复连接");
            return true;
        }
        // [2026-12-20 N-11] 覆盖旧连接前先关闭旧 socket/流，避免重复 connect 泄漏 FD/流。
        if (existing != null) {
            try { existing.close(); } catch (Exception ignored) { }
        }
        AdbClient c = new AdbClient(host, port);
        if (appContext == null || !c.initKeys(appContext)) {
            Logger.error(TAG, "ADB 密钥初始化失败，终止连接（避免使用临时密钥导致反复弹授权框）");
            synchronized (adbLock) {
                if (adbClient == existing) { adbClient = null; adbUid = -1; }
            }
            notifyStateChanged();
            return false;
        }
        synchronized (adbLock) {
            adbClient = c;
            adbHost = host;
            adbPort = port;
            lastKeyFingerprint = c.keyFingerprint();
        }
        return connectAndPublish(c, timeoutMs);
    }

    /**
     * [2026-12-21 N-12] 对一个已发布的客户端执行 connect + 状态发布 + 成功后置（uid 检测/自授权）。
     * 必须在 adbLock 之外调用；仅读写共享状态时短暂加锁。
     */
    private static boolean connectAndPublish(AdbClient c, int timeoutMs) {
        if (c == null) return false;
        boolean ok = c.connect(timeoutMs);
        if (ok) {
            synchronized (adbLock) {
                if (adbClient == c) lastConnectTime = System.currentTimeMillis();
            }
            lastAuthFailed = false;
            Logger.ok(TAG, "ADB 连接成功，预热中...");
            // 在后台检测 uid（不阻塞连接返回）
            // [PERF] 使用统一线程池；[N-12] 后台任务内同样不持 adbLock 做 shell。
            submitAsync(() -> {
                if (!c.isConnected()) return;
                detectUidAfterConnect();
                try {
                    Logger.info(TAG, "授权固化: " + persistKeyToDevice().replace("\n", " | "));
                } catch (Exception e) {
                    Logger.warn(TAG, "授权固化异常: " + e.getMessage());
                }
                try {
                    Logger.info(TAG, "无障碍自授权: " + grantAssistAccess());
                } catch (Exception e) {
                    Logger.warn(TAG, "无障碍自授权异常: " + e.getMessage());
                }
                try {
                    int n = com.c11.cartool.assist.PermissionCenter.autoGrant(appContext);
                    Logger.info(TAG, "静默权限授予: " + n + " 项");
                } catch (Throwable e) {
                    Logger.warn(TAG, "静默权限授予异常: " + e.getMessage());
                }
                notifyStateChanged();
            });
        } else {
            // [v0.3.43] 未连上：若 adbd 要求认证说明是"未授权"，
            // 标记后 autoConnect 不再重试（重试只会再弹授权框）
            boolean authReq = c.lastAuthRequested();
            lastAuthFailed = authReq;
            if (authReq) {
                Logger.warn(TAG, "adbd 要求认证但未获授权 → 停止重试以避免弹窗风暴");
            }
            synchronized (adbLock) {
                if (adbClient == c) { adbClient = null; adbUid = -1; }
            }
        }
        notifyStateChanged();
        return ok;
    }


    /**
     * [v0.3.26] 用 ADB（shell uid=2000）为自己授权无障碍服务：
     * pm enable 组件 + 追加写入 enabled_accessibility_services + accessibility_enabled=1。
     * 追加而非覆盖，避免清掉用户已启用的其它无障碍服务。
     */
    public static String grantAssistAccess() {
        /*
         * [2026-12-21 N-12] 4 次 shell 全部移出 adbLock（旧实现整段持锁且不检查 exit）。
         * 语义收紧：只做「合并追加 + 回读验证」；读失败/返回 "null"（Settings 的“无值”）都按空处理，
         * 不把字面量 null 写进系统设置；写后回读确认本组件确已在列表中，才报成功。
         */
        AdbClient c;
        synchronized (adbLock) { c = adbClient; }
        if (c == null || !c.isConnected()) return "未连接，跳过";
        if (appContext == null) return "上下文为空，跳过";
        String comp = appContext.getPackageName()
                + "/com.c11.cartool.assist.C11AssistService";
        return GrantAccess.mergeAssist(c, comp);
    }

    /** [2026-12-21 N-12] 无障碍授权核心（锁外执行，可被 /api/grant?what=a11y 复用做回读/撤销）。 */
    static final class GrantAccess {
        static String shellSafe(String s) {
            return s == null ? "" : s.replace("'", "'\\''");
        }

        static String readServices(AdbClient c) {
            Result cur = c.shell("settings get secure enabled_accessibility_services", 6000);
            if (!cur.ok()) return null;
            String v = cur.out == null ? "" : cur.out.trim();
            if (v.equals("null") || v.equalsIgnoreCase("__NO_ACCESS__")) return "";
            return v;
        }

        static String mergeAssist(AdbClient c, String comp) {
            StringBuilder sb = new StringBuilder();
            Result en = c.shell("pm enable " + comp, 6000);
            sb.append("pm enable exit=").append(en.exit);
            if (!en.ok()) {
                sb.append("（启用组件失败，放弃写入）");
                return sb.toString();
            }
            String existing = readServices(c);
            if (existing == null) {
                sb.append(" | 读取 enabled_accessibility_services 失败，放弃写入");
                return sb.toString();
            }
            sb.append(" | 现有=").append(existing.isEmpty() ? "(空)" : existing);
            java.util.List<String> list = splitServices(existing);
            if (list.contains(comp)) {
                sb.append(" | 已在列表，无需追加");
            } else {
                list.add(comp);
                String merged = joinServices(list);
                Result put = c.shell(
                        "settings put secure enabled_accessibility_services '" + shellSafe(merged) + "'", 6000);
                sb.append(" | 追加 exit=").append(put.exit);
                if (!put.ok()) {
                    sb.append("（写入失败）");
                    return sb.toString();
                }
                Result ae = c.shell("settings put secure accessibility_enabled 1", 5000);
                sb.append(" | accessibility_enabled exit=").append(ae.exit);
            }
            // 回读验证：只有读回列表里确实含本组件才算成功。
            String after = readServices(c);
            boolean verified = after != null && splitServices(after).contains(comp);
            sb.append(" | verified=").append(verified);
            if (after != null) sb.append(" | 回读=").append(after.isEmpty() ? "(空)" : after);
            return sb.toString();
        }

        static java.util.List<String> splitServices(String v) {
            java.util.List<String> out = new java.util.ArrayList<>();
            if (v == null || v.isEmpty()) return out;
            for (String s : v.split(":")) {
                String t = s.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
            return out;
        }

        static String joinServices(java.util.List<String> list) {
            StringBuilder b = new StringBuilder();
            for (String s : list) {
                if (b.length() > 0) b.append(':');
                b.append(s);
            }
            return b.toString();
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
    /** 首次连接前等待无障碍就绪的上限（毫秒）。实测冷启动约需 25s。 */
    private static final long A11Y_READY_WAIT_MS = 30000;
    /** 无障碍就绪检查间隔（毫秒） */
    private static final long A11Y_READY_POLL_MS = 2000;

    /**
     * 启动时自动连接 ADB。
     *
     * <p><b>[v0.3.43] 弹窗风暴止血</b>：实测每次 {@code connectAdb} 未授权都会让
     * adbd 发一次 {@code send_auth_request} = 车机弹一次"允许 USB 调试"框。
     * 原实现 6 次重试 × 2 个地址 = 最多 12 个弹窗，直接把车机卡死。</p>
     *
     * <p>新策略：<b>未授权只尝试一次</b>，失败后立即停手，改为等用户手动授权。
     * 判断依据：{@link AdbClient#lastAuthFailed()} 为 true 表示 adbd 要求认证
     * 且我们没能通过（说明未授权），此时重试只会再弹窗。</p>
     */
    public static void autoConnect(String host, int port, int timeoutMs) {
        submitAsync(() -> {
            awaitA11yReady();
            Logger.info(TAG, "自动连接 ADB（单次尝试，失败即停以避免重复弹窗）...");
            boolean ok = connectAdb(host, port, timeoutMs) && isAdbConnected();
            if (ok) {
                Logger.ok(TAG, "自动连接成功");
                return;
            }
            if (lastAuthFailed) {
                Logger.warn(TAG, "ADB 未授权 —— 已停止重试（继续重试只会反复弹授权框）。"
                        + "请在车机上点'一律允许'后，从主界面手动连接。");
                return;
            }
            Logger.warn(TAG, "自动连接失败（非授权原因，如 adbd 未就绪）。"
                    + "不再自动重试，可手动连接。");
        });
    }

    /**
     * 自动连接本地 adbd（真机/模拟器通用）。
     * [v0.3.43] 只连首选地址一次；未授权即停，避免弹窗风暴。
     */
    public static void autoConnectLocal() {
        java.util.List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        String wlan = getWlanIp();
        if (wlan != null && !hosts.contains(wlan)) hosts.add(wlan);
        // [v0.3.43] 只取首选地址，不再轮替（轮替会翻倍弹窗）
        autoConnect(hosts.get(0), 5555, 10000);
    }

    /** 上次连接是否因"需要认证但未获授权"失败（用于避免重复弹窗） */
    private static volatile boolean lastAuthFailed = false;

    /**
     * [v0.3.49 ★修复] 手动重连：清零 lastAuthFailed 后立即尝试连接。
     *
     * <p>背景：v0.3.43 为防弹窗风暴加了"未授权即永久停止自动重试"的保护，
     * 但该标记无法复位 —— 用户在车机点完"一律允许"后，App 仍不会再尝试，
     * 导致只能重启 App 才能恢复。本方法提供显式复位 + 重连入口。</p>
     *
     * @return true=连接成功
     */
    public static boolean reconnectNow() {
        lastAuthFailed = false;
        Logger.info(TAG, "手动重连 ADB（已复位未授权标记）...");
        boolean ok = connectAdb("127.0.0.1", 5555, 8000);
        if (ok) Logger.ok(TAG, "手动重连成功");
        else Logger.warn(TAG, "手动重连失败");
        return ok;
    }

    /** 供 UI/诊断查询：最近是否处于未授权状态 */
    public static boolean isAuthPending() { return lastAuthFailed; }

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
        /**
         * [2026-12-21 N-14] 显式结果为未知/不完整（如 pump 未收到退出标记、pump 通道忙）。
         * 此类结果不得当作命令已执行——即使 exit 恰好为 0，也应视作「未完成」。
         */
        public final boolean incomplete;
        /**
         * [2026-12-21 N-14] 通道层失败（如 pump 通道忙、通道内部错误），不是命令本身的退出码。
         * {@link Sh#run} 据此做通用降级到下一通道，而不是把 exit=1 当成命令失败。
         */
        public final boolean channelFailed;
        /** [2026-12-21 N-14] 机器可读的失败原因枚举；成功为 null。 */
        public final String failReason;

        /** 失败原因枚举值（N-14） */
        public static final String FAIL_TIMEOUT = "timeout";
        public static final String FAIL_CHANNEL_BUSY = "channel_busy";
        public static final String FAIL_OUTPUT_INCOMPLETE = "output_incomplete";
        public static final String FAIL_CHANNEL_UNAVAILABLE = "channel_unavailable";
        public static final String FAIL_EXEC_ERROR = "exec_error";
        public static final String FAIL_EXIT_CODE_UNKNOWN = "exit_code_unknown";

        public Result(int exit, String out, String err, long durationMs, boolean timeout) {
            this(exit, out, err, durationMs, timeout, null);
        }

        public Result(int exit, String out, String err, long durationMs, boolean timeout, String channel) {
            this(exit, out, err, durationMs, timeout, channel, false, false, null);
        }

        public Result(int exit, String out, String err, long durationMs, boolean timeout, String channel,
                      boolean incomplete, boolean channelFailed, String failReason) {
            this.exit = exit;
            this.out = out;
            this.err = err;
            this.durationMs = durationMs;
            this.timeout = timeout;
            this.channel = channel;
            this.incomplete = incomplete || timeout;
            this.channelFailed = channelFailed;
            this.failReason = failReason;
        }

        public boolean ok() { return exit == 0 && !timeout && !incomplete && !channelFailed; }
        public String trim() { return out == null ? "" : out.trim(); }
        public boolean contains(String s) { return out != null && out.contains(s); }

        /** [2026-12-21 N-14] 该结果是否允许降级到下一通道重试（仅通道层失败，命令未真正执行）。 */
        public boolean shouldFallback() { return channelFailed; }

        /** 获取完整的诊断信息（用于日志显示，含通道与执行结果）；输出原文已按日志脱敏。 */
        public String toDiagnosticString() {
            StringBuilder sb = new StringBuilder();
            sb.append("channel=").append(channel == null ? "?" : channel);
            sb.append(", exit=").append(exit);
            sb.append(", duration=").append(durationMs).append("ms");
            if (timeout) sb.append(" [TIMEOUT]");
            if (incomplete) sb.append(" [INCOMPLETE]");
            if (channelFailed) sb.append(" [CHANNEL_FAILED]");
            if (failReason != null) sb.append(" reason=").append(failReason);
            if (out != null && !out.isEmpty()) {
                sb.append("\n--- stdout ---\n").append(LogRedactor.text(out));
            }
            if (err != null && !err.isEmpty()) {
                sb.append("\n--- stderr ---\n").append(LogRedactor.text(err));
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
    /**
     * ★ [v0.6.0 P0-1] 命令执行主入口 —— 按通道优先级派发。
     *
     * <h3>改动原因（docs/ARCHITECTURE.md 原则 4「能力自足」）</h3>
     * <p>旧实现默认走 ADB，形成循环依赖：底座要权限 → 要 ADB → 要用户授权。</p>
     *
     * <h3>新逻辑</h3>
     * <pre>
     * for (channel : 按优先级排列的通道) {
     *     if (channel.available()) {
     *         return channel.exec(cmd, timeout);
     *     }
     * }
     * </pre>
     *
     * <p>通道顺序：Bridge(通道3) → ADB(通道4) → Local(兜底)。
     * 通道3打通后，底座完全不依赖 ADB。</p>
     */
    public static Result run(String cmd, long timeoutMs) {
        return run(cmd, timeoutMs, false);
    }

    /**
     * 命令执行（可强制指定通道）。
     *
     * @param forceAdb true = 强制走 ADB（调试用）；false = 按优先级自动选
     */
    public static Result run(String cmd, long timeoutMs, boolean forceAdb) {
        if (forceAdb) {
            Result r = runDirect(cmd, timeoutMs);
            return r;
        }

        // 按优先级尝试各通道
        for (ExecChannel ch : ExecChannels.ordered()) {
            try {
                if (!ch.available()) continue;
                Result r = ch.exec(cmd, timeoutMs);
                // bridge 通道失败时继续尝试下一个（可能通道3刚挂）
                if (r == null) continue;
                // [2026-12-21 N-14] 通用降级：任何通道只要报告「通道层失败」，就尝试下一个通道；
                // 命令本身执行失败（exit!=0）不降级，避免重复执行有副作用的命令。
                if (r.shouldFallback() || (!r.ok() && "bridge".equals(ch.name()) && r.exit < 0)) {
                    Logger.warn(TAG, "[" + ch.name() + "] 通道异常，降级: " + r.err
                            + (r.failReason != null ? " reason=" + r.failReason : ""));
                    continue;
                }
                // 记录日志
                if (!r.ok()) {
                    Logger.warn(TAG, "[" + ch.name() + "] 命令失败: " + LogRedactor.command(cmd)
                            + "\n" + r.toDiagnosticString());
                } else {
                    Logger.debug(TAG, "[" + ch.name() + "] 成功(" + r.durationMs + "ms): " + LogRedactor.command(cmd));
                }
                Logger.onPerf(cmd, r.durationMs);
                return r;
            } catch (Throwable t) {
                Logger.warn(TAG, "[" + ch.name() + "] 异常: " + t);
            }
        }

        // 理论上 LocalChannel.available() 永远 true，不会到这里
        return new Result(-1, "", "无可用通道", 0, false, "none");
    }

    /** [v0.6.0 P0-1] 各通道状态（供 /api/info 展示） */
    public static String channelsJson() {
        return ExecChannels.statusJson();
    }
    /** [v1.0.0] runDirect 的单参数重载（默认 30 秒）。 */
    static Result runDirect(String cmd) {
        return runDirect(cmd, 30000);
    }

    static Result runDirect(String cmd, long timeoutMs) {
        // 如果 ADB 已连接，通过 adb shell 执行（获得 shell uid=2000 权限）
        if (adbClient != null) {
            synchronized (adbLock) {
                if (adbClient != null && adbClient.isConnected()) {
                    Result r = adbClient.shell(cmd, timeoutMs);
                    // 记录日志（含通道标识，失败不静默）
                    if (!r.ok()) {
                        Logger.warn(TAG, "[adb] 命令失败: " + LogRedactor.command(cmd) + "\n" + r.toDiagnosticString());
                    } else {
                        Logger.debug(TAG, "[adb] 命令成功(" + r.durationMs + "ms): " + LogRedactor.command(cmd));
                    }
                    Logger.onPerf(cmd, r.durationMs);
                    // [2026-12-21 N-14] 透传 incomplete/channelFailed/failReason，不再只拷 6 个旧字段。
                    return new Result(r.exit, r.out, r.err, r.durationMs, r.timeout, "adb",
                            r.incomplete, r.channelFailed, r.failReason);
                }
                // 连接对象存在但已断开：交给心跳线程自动重连，本次按本地执行并明确标注
                if (adbClient != null) {
                    Logger.warn(TAG, "[adb] 连接已断开，本次命令按本地 shell 执行（心跳线程将自动重连）: " + LogRedactor.command(cmd));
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
                Logger.warn(TAG, "[local] 命令超时(" + timeoutMs + "ms): " + LogRedactor.command(cmd));
                return new Result(-1, outReader.getResult(), errReader.getResult(), duration, true, "local");
            }

            int exit = p.exitValue();
            Result r = new Result(exit, outReader.getResult(), errReader.getResult(), duration, false, "local");

            // 记录执行日志（失败不静默）
            if (exit != 0) {
                Logger.warn(TAG, "[local] 命令失败: " + LogRedactor.command(cmd) + "\n" + r.toDiagnosticString());
            } else {
                Logger.debug(TAG, "[local] 命令成功(" + duration + "ms): " + LogRedactor.command(cmd));
            }

            Logger.onPerf(cmd, duration);
            return r;

        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            Logger.error(TAG, "[local] 命令执行异常: " + LogRedactor.command(cmd) + " -> " + e.getMessage());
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
    // ══════════════════════════════════════════════════════════════
    // [v1.0.0] 命令泵辅助方法
    // ══════════════════════════════════════════════════════════════

    /**
     * 写文本文件。
     *
     * <p>[v1.0.0] 优先用 Java IO（最可靠，不受 shell 引号影响），
     * 失败再退回 shell 方式。主要用于命令泵写 /sdcard/.c/c。</p>
     */
    public static boolean writeTextFile(String path, String content) {
        // 1) Java IO（首选）
        java.io.FileOutputStream fos = null;
        try {
            fos = new java.io.FileOutputStream(path, false);
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            fos = null;
            return true;
        } catch (Throwable t) {
            Logger.warn(TAG, "writeTextFile(IO) 失败: " + t);
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) { }
            }
        }
        // 2) shell 兜底：用 base64 避开引号问题（runDirect 已包 sh -c，传裸命令）
        try {
            String b64 = android.util.Base64.encodeToString(
                    content.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
            Result r = runDirect("echo " + b64 + " | /system/bin/base64 -d > " + path, 8000);
            return r.exit == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读文本文件：优先 Java IO，失败退回 cat。 */
    public static String readTextFile(String path) {
        // 1) Java IO
        java.io.FileInputStream fis = null;
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) return "";
            fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 65536)];
            int n = fis.read(buf);
            fis.close();
            fis = null;
            return new String(buf, 0, Math.max(n, 0), "UTF-8");
        } catch (Throwable t) {
            // 继续尝试 shell
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Throwable ignored) { }
            }
        }
        // 2) shell 兜底（runDirect 已包 sh -c，传裸命令）
        try {
            Result r = runDirect("cat " + path, 8000);
            return r.out == null ? "" : r.out;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 调本机底座的 HTTP GET（命令泵内部用，不需要走通道）。
     * 返回响应正文，失败返回 null。
     */
    public static String httpGetLocal(int port, String path, int timeoutMs) {
        java.net.HttpURLConnection conn = null;
        try {
            java.net.URL url = new java.net.URL("http://127.0.0.1:" + port + path);
            conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(Math.min(timeoutMs, 5000));
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            java.io.InputStream is = (code >= 200 && code < 300)
                    ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return null;
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) { }
            }
        }
    }


}
