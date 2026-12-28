package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import com.c11.cartool.adblib.AdbConnection;
import com.c11.cartool.adblib.AdbCrypto;
import com.c11.cartool.adblib.AdbStream;
import com.c11.cartool.adblib.AndroidBase64;

import java.io.File;
import java.net.Socket;

/**
 * ADB 客户端 —— 基于 tananaev/adblib（[v0.8.0 完全照抄开源]）
 *
 * <h2>★ 为什么重写</h2>
 * <p>之前 {@code AdbClient} 是我们<b>自己实现</b>的（753 行），
 * 参考 cgutman/AdbLib 修了 4 个 bug，但"记住授权"始终有问题。</p>
 *
 * <p>用户指出："ADB 方面不是照抄开源项目了吗，怎么还有问题"</p>
 * <p>⇒ 真相：我们只是<b>参考片段</b>，不是照抄。</p>
 *
 * <h2>★ 现在真正照抄</h2>
 * <p>直接使用 <a href="https://github.com/tananaev/adblib">tananaev/adblib</a>
 * （305 stars, BSD-3）的完整实现：</p>
 * <ul>
 *   <li>{@code AdbProtocol} — 协议常量与消息构造</li>
 *   <li>{@code AdbConnection} — 连接与认证状态机</li>
 *   <li>{@code AdbCrypto} — 密钥与签名</li>
 *   <li>{@code AdbStream} — 流操作</li>
 * </ul>
 *
 * <p>本类只做<b>封装适配</b>：把 tananaev 的 API 包成我们需要的
 * {@code shell(cmd, timeout)} 形态，不改其内部逻辑。</p>
 *
 * <h2>定位</h2>
 * <p>ADB 是【通道4】可选通道，不是底座主力（见 docs/SPEC-PRIVILEGE.md）。
 * 底座主力是通道3（BridgeServer, leapmotor 域 uid=0）。</p>
 */
public final class AdbClientTananaev {

    private static final String TAG = "AdbTN";

    private final String host;
    private final int port;
    private Socket socket;
    private AdbConnection connection;
    private AdbCrypto crypto;
    private volatile boolean connected = false;
    private long connectedAt = 0;
    /** [2026-12-21 N-02] 最近一次 connect 失败的结构化原因；成功后清空。 */
    private volatile String lastFailure = null;
    /** [2026-12-21 N-02] 最近一次 connect 是否收到过对端 AUTH_TOKEN（即等待/需要授权）。 */
    private volatile boolean lastAuthRequested = false;

    public AdbClientTananaev(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public boolean isConnected() {
        // [2026-12-20 N-06/B-F6] 底层读线程退出时 AdbConnection.connected 会清 false；
        // 不再只信本类缓存的 connected，避免死连接持续报告 connected:true。
        return connected && connection != null && connection.isConnected()
                && socket != null && !socket.isClosed();
    }

    /**
     * 加载或生成 RSA 密钥对（持久化，避免每次弹新指纹）。
     *
     * <p>★ 关键：必须持久化。否则每次启动都是新指纹，
     * 用户必须重新授权 —— 这正是"重复弹窗"的一个原因。</p>
     */
    public boolean initKeys(Context ctx) {
        try {
            File dir = new File(ctx.getFilesDir(), "adb_auth_tn");
            if (!dir.exists()) dir.mkdirs();
            File priv = new File(dir, "adbkey");
            File pub = new File(dir, "adbkey.pub");

            Adb cryptoHelper = new Adb();
            if (priv.exists() && pub.exists()) {
                crypto = AdbCrypto.loadAdbKeyPair(
                        new AndroidBase64(), priv, pub);
                Log.i(TAG, "已加载已有密钥对");
            } else {
                crypto = AdbCrypto.generateAdbKeyPair(new AndroidBase64());
                crypto.saveAdbKeyPair(priv, pub);
                Log.i(TAG, "★ 已生成新密钥对（首次）");
            }
            return crypto != null;
        } catch (Throwable t) {
            Log.e(TAG, "initKeys 失败: " + t);
            return false;
        }
    }

    /** 公钥指纹（供 UI 显示） */
    public String getKeyFingerprint() {
        try {
            if (crypto == null) return "";
            String line = new String(crypto.getAdbPublicKeyPayload(), "UTF-8");
            int sp = line.indexOf(' ');
            String b64 = sp > 0 ? line.substring(0, sp) : line;
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(b64.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                if (sb.length() > 0) sb.append(':');
                sb.append(String.format("%02X", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** [2026-12-21 N-02] 最近一次 connect 失败原因：timeout / connect_exception / auth_rejected / io / 其他；成功为 null。 */
    public String getLastFailure() { return lastFailure; }

    /** [2026-12-21 N-02] 最近一次 connect 是否收到过 AUTH_TOKEN。 */
    public boolean isLastAuthRequested() { return lastAuthRequested; }

    /**
     * 建立连接（含认证）。
     *
     * <p>★ 认证完全交给 tananaev 的 AdbConnection，我们不动。</p>
     */
    public boolean connect(int timeoutMs) {
        close();
        lastFailure = null;
        lastAuthRequested = false;
        try {
            socket = new Socket();
            socket.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(0);
            socket.setTcpNoDelay(true);

            connection = AdbConnection.create(socket, crypto);
            /*
             * [2026-12-21 N-02 ★根因修复] 第三参必须为 false（不因首次 AUTH 被拒而中止）。
             * tananaev 原意：throwOnUnauthorised=true 只适用于「已确认设备不再信任本端」的场景；
             * 首次配对时 adbd 必然先用 AUTH_TOKEN 挑战，本端必须先回 SIGNATURE、再回 RSA_PUBLIC
             * 公钥，车机才会弹授权框。旧代码传 true → 第二次 AUTH_TOKEN 立即抛
             * AdbAuthenticationFailedException 并关流，公钥从未发出，授权框永不出现。
             */
            boolean ok = connection.connect(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS, false);
            lastAuthRequested = connection.isAuthRequested();
            if (!ok) {
                // [2026-12-20 N-08] 超时返回 false 时不得置 connected=true。
                lastFailure = lastAuthRequested ? "auth_timeout" : "timeout";
                Log.w(TAG, "连接超时（tananaev connect=false, authRequested=" + lastAuthRequested + "）");
                close();
                return false;
            }

            connected = true;
            connectedAt = System.currentTimeMillis();
            Log.i(TAG, "★ ADB 连接成功（tananaev）");
            return true;
        } catch (com.c11.cartool.adblib.AdbAuthenticationFailedException e) {
            lastFailure = "auth_rejected";
            lastAuthRequested = true;
            Log.w(TAG, "★ 认证失败（未授权或签名被拒）: " + e.getMessage());
            close();
            return false;
        } catch (java.io.IOException e) {
            lastFailure = "io: " + e;
            if (connection != null) lastAuthRequested = connection.isAuthRequested();
            Log.w(TAG, "连接 IO 失败: " + e);
            close();
            return false;
        } catch (Throwable t) {
            lastFailure = "connect_exception: " + t;
            Log.w(TAG, "连接失败: " + t);
            close();
            return false;
        }
    }

    /**
     * 执行 shell 命令。
     *
     * <p>★ 返回结构与项目其他部分一致（{@link Sh.Result}）。</p>
     */
    public Sh.Result shell(String cmd, long timeoutMs) {
        if (!isConnected()) {
            return new Sh.Result(-1, "", "adb 未连接", 0, false, "adb-tn");
        }
        long start = System.currentTimeMillis();
        AdbStream stream = null;
        try {
            long deadline = start + Math.max(1L, timeoutMs);
            stream = connection.open("shell:" + cmd, Math.max(1L, deadline - System.currentTimeMillis()));
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            String readError = null;
            boolean timedOut = false;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0L) { timedOut = true; break; }
                try {
                    byte[] chunk = stream.read(remain);
                    if (chunk == null) continue;
                    if (chunk.length > 0) bos.write(chunk, 0, chunk.length);
                } catch (Throwable e) {
                    // [2026-12-20 N-09] 带剩余超时读：超时单独识别为 TIMEOUT，不再等无限阻塞。
                    String em = e.getMessage();
                    if (em != null && em.contains("read timeout")) {
                        timedOut = true;
                        break;
                    }
                    // 对端正常关闭时 read() 抛 "Stream closed" 且 isClosed()==true；其余异常属中断，输出不完整。
                    if (!stream.isClosed()) {
                        readError = String.valueOf(e);
                        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                    }
                    break;
                }
            }
            long dur = System.currentTimeMillis() - start;
            String partial = new String(bos.toByteArray(), "UTF-8");
            if (readError != null) {
                return new Sh.Result(-1, partial, "流异常: " + readError, dur, false, "adb-tn");
            }
            if (timedOut || !stream.isClosed()) {
                // 超时仍未收到对端关闭：输出可能被截断，不能伪装成完整 exit=0。
                try { stream.close(); } catch (Throwable ignored) { }
                return new Sh.Result(-1, partial, "TIMEOUT", dur, true, "adb-tn");
            }
            return new Sh.Result(0, partial, "", dur, false, "adb-tn");
        } catch (Throwable t) {
            long dur = System.currentTimeMillis() - start;
            return new Sh.Result(-1, "", String.valueOf(t), dur, false, "adb-tn");
        } finally {
            try { if (stream != null) stream.close(); } catch (Throwable ignored) { }
        }
    }

    public void close() {
        connected = false;
        try { if (connection != null) connection.close(); } catch (Throwable ignored) { }
        try { if (socket != null) socket.close(); } catch (Throwable ignored) { }
        connection = null;
        socket = null;
    }

    /** 占位类（避免与旧 AdbClient 命名冲突） */
    private static final class Adb { }
}
