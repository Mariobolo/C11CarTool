package com.c11.cartool;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 纯 Java ADB 客户端（无外部依赖）
 *
 * 用于连接车机本地 adbd (127.0.0.1:5555)，
 * 通过 adb shell 执行命令，获得 shell uid(2000) 权限。
 *
 * 特性：
 * - 稳定 RSA 密钥对（持久化存储，避免每次弹新指纹）
 * - 标准 ADB 认证流程（token → signature → public key）
 * - 命令间隔防流冲突
 * - 自动重试
 *
 * ADB 协议参考: https://android.googlesource.com/platform/system/adb/+/master/protocol.txt
 */
public final class AdbClient {

    private static final String TAG = "AdbClient";

    // ADB 命令常量（小端序）
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int A_VERSION = 0x01000000;
    private static final int A_MAX_DATA = 4096;

    private static final int AUTH_TYPE_TOKEN = 1;
    private static final int AUTH_TYPE_SIGNATURE = 2;
    private static final int AUTH_TYPE_RSA_PUBLIC = 3;

    // 命令之间的最小间隔（毫秒），防止 adbd 流冲突
    private static final long MIN_COMMAND_INTERVAL_MS = 100;
    private static final long WARMUP_MS = 300;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private boolean connected = false;
    private long connectedAt = 0;
    private int consecutiveFailures = 0;
    private String host = "127.0.0.1";
    private int port = 5555;

    private final AtomicInteger nextLocalId = new AtomicInteger(1);
    private long lastCommandTime = 0;

    // RSA 密钥
    private PrivateKey privateKey;
    private PublicKey publicKey;
    /**
     * [v0.3.45 ★纠正] ADB 公钥两种格式的用途（以 cgutman/AdbLib 为准）：
     * <ul>
     *   <li>{@link #adbPublicKeyRaw}: 524 字节二进制 RSAPublicKey 结构 ——
     *       仅用于内部计算 base64，【不直接发给 adbd】。</li>
     *   <li>{@link #adbPublicKeyLine}: base64(raw) + " user@host" + NUL ——
     *       ★ 这才是 AUTH_TYPE_RSA_PUBLIC 要发的内容（AdbLib 原注释：
     *       "base64 encoded with a user@host suffix and terminated with a NUL"）。</li>
     * </ul>
     * 历史误判：报告184/v0.3.43 认为 AUTH 要发裸二进制，方向错误。
     * v0.3.45 纠正为发 base64+注释+NUL（与 AdbLib 一致）。
     */
    private byte[] adbPublicKeyRaw;   // 524 字节二进制，AUTH payload
    private byte[] adbPublicKeyLine;  // base64+comment，adb_keys 格式

    public AdbClient() {}

    public AdbClient(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public boolean isConnected() { return connected; }

    /**
     * [v0.3.43] 上次连接是否收到过 adbd 的认证请求（A_AUTH）。
     *
     * <p>用途：判断失败原因是"未授权"还是"adbd 未就绪"。
     * 未授权时重试只会让 adbd 反复弹"允许 USB 调试"框，必须停止重试。</p>
     */
    public boolean lastAuthRequested() { return authRequested; }

    /** 本次连接是否收到过 A_AUTH（adbd 要求认证） */
    private boolean authRequested = false;

    /**
     * 初始化 RSA 密钥对（从文件加载或生成新的）
     * 必须在 connect 之前调用
     */
    public synchronized boolean initKeys(Context ctx) {
        try {
            File keyDir = new File(ctx.getFilesDir(), "adb_auth");
            if (!keyDir.exists()) keyDir.mkdirs();
            File privFile = new File(keyDir, "adb_private.key");
            File pubFile = new File(keyDir, "adb_public.key");

            if (privFile.exists() && pubFile.exists()) {
                // 加载已有密钥
                byte[] privBytes = readFile(privFile);
                byte[] pubBytes = readFile(pubFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                privateKey = kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes));
                publicKey = kf.generatePublic(new X509EncodedKeySpec(pubBytes));
                Logger.info(TAG, "已加载 ADB 密钥");
            } else {
                // 生成新密钥
                Logger.info(TAG, "生成新的 ADB RSA 密钥对...");
                KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
                kpg.initialize(2048);
                KeyPair kp = kpg.generateKeyPair();
                privateKey = kp.getPrivate();
                publicKey = kp.getPublic();
                // 保存
                writeFile(privFile, privateKey.getEncoded());
                writeFile(pubFile, publicKey.getEncoded());
                Logger.ok(TAG, "ADB 密钥对已生成并保存");
            }

            // [v0.3.43 修复] 分别构造两种格式：二进制 AUTH payload + base64 行
            adbPublicKeyRaw = buildAdbPublicKeyRaw((RSAPublicKey) publicKey);
            adbPublicKeyLine = buildAdbPublicKeyLine(adbPublicKeyRaw);
            Logger.ok(TAG, "ADB 公钥指纹 " + keyFingerprint()
                    + "（同一安装应恒定；若每次重连变化，说明密钥未被持久化复用）"
                    + " 二进制长度=" + adbPublicKeyRaw.length);
            return true;
        } catch (Exception e) {
            Logger.error(TAG, "密钥初始化失败: " + e.getMessage());
            return false;
        }
    }

    /** 返回 ADB 公钥行文本（base64 + comment，去尾 \0），adb_keys 文件格式 */
    public String getPublicKeyLine() {
        if (adbPublicKeyLine == null) return "";
        int n = adbPublicKeyLine.length;
        if (n > 0 && adbPublicKeyLine[n - 1] == 0) n--;
        return new String(adbPublicKeyLine, 0, n);
    }

    /** [v0.3.43] 返回 524 字节二进制公钥（AUTH_TYPE_RSA_PUBLIC payload），诊断用 */
    public byte[] getPublicKeyRaw() { return adbPublicKeyRaw; }

    /**
     * 构造 524 字节二进制 RSAPublicKey 结构（AUTH_TYPE_RSA_PUBLIC 的 payload）。
     *
     * <h3>[v0.3.43] 重大修复：AUTH payload 必须是二进制，不是 base64 文本</h3>
     *
     * <p><b>根因</b>：v0.3.41 虽然修对了 adb_keys 文件格式（base64+comment），
     * 但错误地把同一份 base64 文本当 AUTH payload 发给 adbd。
     * ADB 协议中 AUTH_TYPE_RSA_PUBLIC 要求的是 <b>524 字节二进制结构</b>：
     * <pre>
     *   uint32 words         词数 = (bitlen+31)/32，2048 位 = 64
     *   uint32 n0inv         = -1 / n[0] mod 2^32
     *   uint32 modulus[words]   小端
     *   uint32 rr[words]        小端，= 2^(2*words*32) mod n
     *   uint32 exponent        通常 65537
     * </pre>
     * 发 base64 文本（"QAAA..."）→ adbd 解析 words=0x41414151 → 公钥无效
     * → 弹窗；点"允许"后 system_server 存入双重编码垃圾 → Invalid base64 key
     * → 下次又弹窗，"一律允许"永远失效。</p>
     *
     * <p>本方法只产出二进制。base64+comment 由 {@link #buildAdbPublicKeyLine} 生成。</p>
     */
    private byte[] buildAdbPublicKeyRaw(RSAPublicKey rsaPub) throws Exception {
        BigInteger n = rsaPub.getModulus();
        BigInteger e = rsaPub.getPublicExponent();

        int words = (n.bitLength() + 31) / 32;
        BigInteger MASK32 = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);

        BigInteger n0 = n.and(MASK32);
        BigInteger n0inv = n0.modInverse(BigInteger.ONE.shiftLeft(32));
        n0inv = BigInteger.ONE.shiftLeft(32).subtract(n0inv).and(MASK32);

        BigInteger rr = BigInteger.ONE.shiftLeft(2 * words * 32).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + 4 * words + 4 * words + 4);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(words);
        buf.putInt(n0inv.intValue());
        putLittleEndian(buf, n, words);
        putLittleEndian(buf, rr, words);
        buf.putInt(e.intValue());

        return buf.array();   // 524 字节二进制
    }

    /** 构造 adb_keys 格式的公钥行：base64(二进制) + " user@host\0" */
    private byte[] buildAdbPublicKeyLine(byte[] raw) {
        String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
        return (b64 + " c11cartool@android\0").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * [v0.3.44 ★关键] ADB token 签名：原始 PKCS#1 v1.5 填充 + RSA NoPadding 加密。
     *
     * <p>参考：cgutman/AdbLib {@code AdbCrypto.signAdbTokenPayload}：
     * <pre>
     *   Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
     *   c.init(Cipher.ENCRYPT_MODE, privateKey);
     *   c.update(SIGNATURE_PADDING);   // 00 01 FF FF ... FF 00
     *   return c.doFinal(payload);
     * </pre>
     *
     * <p>ADB 要求对 20 字节 token 做<b>原始 RSA 加密</b>（不做哈希），
     * 填充为 {@code 0x00 || 0x01 || 0xFF×(k-3-len) || 0x00 || token}。
     * 用 {@code SHA1withRSA} 会先哈希 token，adbd 验签必然失败。</p>
     */
    /**
     * ADB token 签名 —— 完全采用 tananaev/adblib 的标准实现。
     *
     * <h3>★ 关键修正（2026-12-11）</h3>
     * <p>之前我们用的是「纯 0x00 0x01 0xFF... 0x00 + token」，
     * <b>缺少 SHA1 DigestInfo 的 ASN.1 头</b>。</p>
     *
     * <p>tananaev/adblib（305 stars，生产验证）的 SIGNATURE_PADDING 是：</p>
     * <pre>
     *   0x00, 0x01, 0xFF×(k-3-35), 0x00,
     *   0x30, 0x21,              // SEQUENCE, 33 bytes
     *   0x30, 0x09,              // SEQUENCE, 9 bytes
     *     0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a,  // OID: SHA1
     *     0x05, 0x00,            // NULL
     *   0x04, 0x14,              // OCTET STRING, 20 bytes (= SHA1 摘要长度)
     *   [20 字节 token]
     * </pre>
     *
     * <p>这就是标准 PKCS#1 v1.5 的 SHA1 签名结构。adbd 验签时会按此格式解析，
     * 缺少 ASN.1 头会被判定为无效签名 → 认证失败 → 重复弹窗。</p>
     *
     * <p>源码参考：https://github.com/tananaev/adblib/blob/master/src/main/java/com/tananaev/adblib/AdbCrypto.java</p>
     */
    private byte[] signAdbToken(byte[] token) throws Exception {
        // ★ SHA1 DigestInfo ASN.1 头（tananaev/adblib 原样照抄）
        final byte[] SIGNATURE_PADDING_TAIL = {
                0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
                0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        };

        // 密钥字节数（2048 位 = 256 字节）
        int keyBytes = 256;
        try {
            if (publicKey instanceof java.security.interfaces.RSAPublicKey) {
                int bits = ((java.security.interfaces.RSAPublicKey) publicKey)
                        .getModulus().bitLength();
                if (bits > 0) keyBytes = (bits + 7) / 8;
            }
        } catch (Throwable ignored) { }

        // 组装 PKCS#1 v1.5 块：
        //   0x00 || 0x01 || 0xFF×(k - 3 - 15 - 20) || 0x00 || ASN1头(15) || token(20)
        byte[] block = new byte[keyBytes];
        block[0] = 0x00;
        block[1] = 0x01;
        int psLen = keyBytes - 3 - SIGNATURE_PADDING_TAIL.length - token.length;
        if (psLen < 8) throw new IllegalStateException("key too small");
        for (int i = 0; i < psLen; i++) {
            block[2 + i] = (byte) 0xFF;
        }
        int pos = 2 + psLen;
        block[pos++] = 0x00;
        System.arraycopy(SIGNATURE_PADDING_TAIL, 0, block, pos, SIGNATURE_PADDING_TAIL.length);
        pos += SIGNATURE_PADDING_TAIL.length;
        System.arraycopy(token, 0, block, pos, token.length);

        // RSA/ECB/NoPadding 原始加密
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding");
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, privateKey);
        return c.doFinal(block);
    }

    /** 把 BigInteger 按 words 个 32 位小端字写入缓冲 */
    private static void putLittleEndian(ByteBuffer buf, BigInteger v, int words) {
        BigInteger MASK32 = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < words; i++) {
            BigInteger w = v.shiftRight(i * 32).and(MASK32);
            buf.putInt(w.intValue());
        }
    }

    /**
     * ADB 公钥指纹（对 524 字节二进制结构算 SHA-256 前 8 字节，冒号分隔）。
     * [v0.3.43] 基准从 base64 文本改为二进制结构 —— 与 ADB 官方/车机弹窗一致。
     */
    public synchronized String keyFingerprint() {
        try {
            byte[] src = (adbPublicKeyRaw != null) ? adbPublicKeyRaw
                    : (adbPublicKeyLine != null ? adbPublicKeyLine : new byte[0]);
            byte[] dg = java.security.MessageDigest.getInstance("SHA-256").digest(src);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                if (i > 0) sb.append(':');
                sb.append(Character.forDigit((dg[i] >> 4) & 0xf, 16));
                sb.append(Character.forDigit(dg[i] & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return "(指纹计算失败)";
        }
    }

    /**
     * 连接到 adbd 并完成握手和认证
     */
    public synchronized boolean connect(int timeoutMs) {
        // [v0.3.43] 每次连接重置认证标志，避免上次失败的脏状态污染本次判断
        authRequested = false;
        try {
            Logger.info(TAG, "正在连接 " + host + ":" + port + "...");
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            socket.setReceiveBufferSize(65536);
            socket.setSendBufferSize(65536);
            in = socket.getInputStream();
            out = socket.getOutputStream();

            // 发送 CNXN 握手
            String identity = "host::";
            byte[] identityBytes = (identity + "\0").getBytes("UTF-8");
            sendMessage(A_CNXN, A_VERSION, A_MAX_DATA, identityBytes);

            /*
             * [v0.3.46 ★★认证状态机重构] 完全对齐 cgutman/AdbLib AdbConnection：
             *
             * 参考实现是【异步循环】：while 持续读消息，每收到 AUTH(token) 就根据
             * sentSignature 决定发「签名」还是「公钥」，直到收到 CNXN 才标记连接成功。
             *
             * 旧实现是【同步单步】：读一次→发签名→读一次→发公钥→读一次→失败关闭。
             * ★ 致命问题：用户点"一律允许"需要时间（弹窗→点击→system_server写key），
             *   期间 adbd 会【重发 AUTH(token)】。参考实现会持续回公钥等待用户确认，
             *   而旧实现只读一次就关闭连接 → 用户点允许时连接早断了
             *   → 授权无法写入 adb_keys → "记住允许"永远失效！
             *
             * 新实现：循环处理所有 AUTH，直到 CNXN 或超时。
             */
            boolean sentSignature = false;
            /*
             * [v0.3.51] 认证等待时长权衡：
             * · 太短（4s）：用户在车机上根本来不及点"一律允许" → 认证必然超时
             * · 太长（20s）：connectAdb 持有 adbLock，会卡住 WebServer 的 adb API
             *
             * 折中 12s：足够用户点授权；且实测 WebServer 每个请求独立线程，
             * 12s 内只有 adb 类 API 等待，其它 API（/api/info）不受影响。
             */
            final long AUTH_WAIT_MS = Math.min(Math.max(timeoutMs, 12000), 15000);
            try { socket.setSoTimeout((int) AUTH_WAIT_MS); } catch (Exception ignored) {}
            long authDeadline = System.currentTimeMillis() + AUTH_WAIT_MS;
            int authRounds = 0;
            final int MAX_AUTH_ROUNDS = 32;

            while (System.currentTimeMillis() < authDeadline && authRounds++ < MAX_AUTH_ROUNDS) {
                int remain = (int) Math.max(1000, authDeadline - System.currentTimeMillis());
                try { socket.setSoTimeout(remain); } catch (Exception ignored) {}
                AdbMessage msg;
                try {
                    msg = readMessage();
                } catch (java.net.SocketTimeoutException te) {
                    // 等用户点允许期间的读超时是正常的，继续等下一轮
                    Logger.info(TAG, "等待车机授权确认中... (轮次=" + authRounds + ")");
                    continue;
                }
                if (msg == null) {
                    Logger.error(TAG, "握手失败: 无响应");
                    close();
                    return false;
                }

                if (msg.command == A_CNXN) {
                    // [2026-12-20 N-02] 认证已成功：清除“曾收到 AUTH 请求”标志，
                    // 否则后续已授权断线会被心跳误判为未授权而永久暂停自动重连。
                    authRequested = false;
                    connected = true;
                    connectedAt = System.currentTimeMillis();
                    try { socket.setSoTimeout(30000); } catch (Exception ignored) {}
                    Logger.ok(TAG, "ADB 连接成功 (认证轮次=" + authRounds + ")");
                    try { Thread.sleep(300); } catch (Exception ignored) {}
                    return true;
                }

                if (msg.command == A_AUTH && msg.arg0 == AUTH_TYPE_TOKEN) {
                    authRequested = true;
                    byte[] token = msg.data;
                    if (!sentSignature && privateKey != null && token != null) {
                        // 第一轮：签名 token（PKCS#1 原始填充）
                        try {
                            sendMessage(A_AUTH, AUTH_TYPE_SIGNATURE, 0, signAdbToken(token));
                            sentSignature = true;
                            Logger.info(TAG, "已发送签名认证 (轮次=" + authRounds + ")");
                        } catch (Exception e) {
                            Logger.warn(TAG, "签名失败: " + e.getMessage());
                            sentSignature = true;   // 签名失败也转发公钥
                        }
                    } else {
                        // 后续轮次：发公钥（base64 + user@host + NUL），等用户在车机点允许
                        byte[] keyPayload = (adbPublicKeyLine != null && adbPublicKeyLine.length > 0)
                                ? adbPublicKeyLine : new byte[]{0};
                        sendMessage(A_AUTH, AUTH_TYPE_RSA_PUBLIC, 0, keyPayload);
                        Logger.info(TAG, "已发送公钥，等待车机授权 (轮次=" + authRounds + ")");
                    }
                    // 继续循环等待下一条 AUTH(token) 或 CNXN —— 这是关键！
                    continue;
                }

                Logger.warn(TAG, "认证期间收到未知消息 cmd=0x"
                        + Integer.toHexString(msg.command) + "，继续等待");
            }

            Logger.error(TAG, "ADB 认证超时/轮次耗尽，请在车机点'一律允许'");
            close();
            return false;
        } catch (Exception e) {
            Logger.error(TAG, "连接异常: " + e.getMessage());
            close();
            return false;
        }
    }

    /**
     * 执行 shell 命令，返回完整结果（带自动重试）。
     * 仅 IO 级错误（连接断开）才放弃；命令级失败有限重试，不误判断连。
     */
    public synchronized Sh.Result shell(String cmd, long timeoutMs) {
        long sinceConnect = System.currentTimeMillis() - connectedAt;
        if (connectedAt > 0 && sinceConnect < WARMUP_MS) {
            try { Thread.sleep(WARMUP_MS - sinceConnect); } catch (Exception ignored) {}
        }

        Sh.Result result = shellInternal(cmd, timeoutMs);
        if (result.exit != -1) {
            consecutiveFailures = 0;
            return result;
        }
        if (!connected) {
            Logger.warn(TAG, "连接已断开，放弃命令: " + cmd);
            return result;
        }

        // 命令级失败（上一流残留消息/瞬时错误）：有限重试
        for (int attempt = 1; attempt <= 2; attempt++) {
            consecutiveFailures++;
            Logger.warn(TAG, "命令失败，重试" + attempt + ": " + cmd);
            try { Thread.sleep(300 + attempt * 200L); } catch (Exception ignored) {}
            result = shellInternal(cmd, timeoutMs);
            if (result.exit != -1) {
                consecutiveFailures = 0;
                return result;
            }
            if (!connected) {
                Logger.warn(TAG, "重试中断开连接，放弃: " + cmd);
                return result;
            }
        }
        return result;
    }

    /**
     * [v0.3.43] ADB shell 真实退出码解析。
     *
     * <p>ADB 的 {@code shell:} 协议【不传退出码】—— 只有 stdout/stderr 混合流和 CLSE，
     * 所以历史实现恒返回 exit=0，日志里的"追加 exit=0"永远失真（B15 遗留问题）。</p>
     *
     * <p>解法：在命令末尾追加一个带唯一标记的 {@code echo $?}，从输出尾部解析。
     * 用换行分隔（比 {@code ;} 对复合命令/引号更安全），标记含随机 token 避免
     * 与命令自身输出碰撞。</p>
     */
    private static final String EXIT_MARK_PREFIX = "__C11EXIT_";
    private static final String EXIT_MARK_SUFFIX = "__";

    /** 构造带退出码探针的命令 */
    private static String withExitProbe(String cmd, String token) {
        // 换行分隔：即使 cmd 以注释/未闭合引号外的任何形式结尾也能正确执行
        return cmd + "\n echo " + EXIT_MARK_PREFIX + token + EXIT_MARK_SUFFIX + "$?";
    }

    /**
     * 从 stdout 尾部剥离退出码探针，返回 [真实输出, 退出码]。
     * [2026-12-21 N-10] 找不到/解析失败标记时不再伪装 exit=0：返回 exit="-1"（退出码未知），
     * 由上层按不完整结果处理，绝不把缺标记当作成功。
     */
    private static String[] parseExitProbe(String raw, String token) {
        String mark = EXIT_MARK_PREFIX + token + EXIT_MARK_SUFFIX;
        try {
            int idx = raw.lastIndexOf(mark);
            if (idx >= 0) {
                String tail = raw.substring(idx + mark.length());
                // 标记后是退出码数字 + 可选换行
                int nl = tail.indexOf('\n');
                String num = (nl >= 0 ? tail.substring(0, nl) : tail).trim();
                if (num.matches("\\d+")) {
                    int code = Integer.parseInt(num);
                    String out = raw.substring(0, idx);
                    // 去掉探针命令前的换行
                    if (out.endsWith("\n")) out = out.substring(0, out.length() - 1);
                    return new String[]{out, String.valueOf(code)};
                }
            }
        } catch (Throwable ignored) { }
        return new String[]{raw, "-1"};
    }

    private Sh.Result shellInternal(String cmd, long timeoutMs) {
        if (!connected) {
            return new Sh.Result(-1, "", "ADB 未连接", 0, false, "adb",
                    false, true, Sh.Result.FAIL_CHANNEL_UNAVAILABLE);
        }

        long now0 = System.currentTimeMillis();
        long waitMs = MIN_COMMAND_INTERVAL_MS - (now0 - lastCommandTime);
        if (waitMs > 0) {
            try { Thread.sleep(waitMs); } catch (Exception ignored) {}
        }
        lastCommandTime = System.currentTimeMillis();

        long start = System.currentTimeMillis();
        /*
         * [2026-12-21 N-10] localId 必须是【未完成的流】之间唯一，而不是简单回绕复用。
         * 旧实现到 1000000 后 set(1)，可能撞上仍未结束的旧流 → 消息错配到旧流。
         * 改为：跳过当前已发出的 activeLocalIds；2^31 级溢出才回绕，回绕后也跳过在用 id。
         */
        int localId = allocLocalId();

        StringBuilder stdout = new StringBuilder();
        int remoteId = 0;
        boolean receivedOkay = false;
        // [v0.3.43] 退出码探针 token（避免与命令输出碰撞）
        final String exitToken = Integer.toHexString(localId) + Long.toHexString(start & 0xFFFF);
        final String probeCmd = withExitProbe(cmd, exitToken);

        try {
            byte[] shellCmd = ("shell:" + probeCmd + "\0").getBytes("UTF-8");
            sendMessage(A_OPEN, localId, 0, shellCmd);

            // 握手阶段：只处理属于本流(arg1==localId)的消息，忽略上一流残留
            long handshakeDeadline = System.currentTimeMillis() + 8000;
            try { socket.setSoTimeout(3000); } catch (Exception ignored) {} // 单条握手消息不应久等，避免持锁卡死
            while (System.currentTimeMillis() < handshakeDeadline) {
                AdbMessage msg;
                try {
                    msg = readMessage();
                } catch (java.net.SocketTimeoutException te) {
                    if (System.currentTimeMillis() >= handshakeDeadline) break;
                    continue;   // [2026-12-21 N-10] 单条读超时不等于流失败：在握手窗口内继续等
                }
                if (msg == null) {
                    return streamFail(start, stdout, "握手阶段连接关闭/帧错误(Eof)");
                }
                if (msg.arg1 != localId) {
                    Logger.info(TAG, "忽略非本流消息 cmd=0x" + Integer.toHexString(msg.command)
                            + " arg0=" + msg.arg0 + " arg1=" + msg.arg1 + " 本流=" + localId);
                    continue;
                }
                if (msg.command == A_OKAY) {
                    remoteId = msg.arg0;
                    receivedOkay = true;
                    break;
                } else if (msg.command == A_WRTE) {
                    if (msg.data != null) stdout.append(new String(msg.data, "UTF-8"));
                    sendMessage(A_OKAY, localId, msg.arg0, null);
                } else if (msg.command == A_CLSE) {
                    sendMessage(A_CLSE, localId, msg.arg0, null);
                    return streamFail(start, stdout, "流被关闭(立即)");
                }
            }

            if (!receivedOkay) {
                return streamFail(start, stdout, "握手超时");
            }

            // 数据阶段：读到本流 CLSE 干净结束
            long deadline = System.currentTimeMillis() + timeoutMs;
            boolean cleanClose = false;
            while (System.currentTimeMillis() < deadline) {
                // 关键：read 阻塞上限对齐剩余时间（连接后 soTimeout 曾固定 30s，导致命令超时后仍持锁卡死）
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                try { socket.setSoTimeout((int) Math.max(200, Math.min(remain, 5000))); }
                catch (Exception ignored) {}
                AdbMessage msg;
                try {
                    msg = readMessage();
                } catch (java.net.SocketTimeoutException te) {
                    // [2026-12-21 N-10] 读超时：窗口内继续等本流数据，不是 IO 断连，也不能直接判成功。
                    if (System.currentTimeMillis() >= deadline) break;
                    continue;
                }
                if (msg == null) {
                    // [2026-12-21 N-10] EOF/帧校验失败：流被截断，按不完整失败返回，不当作正常 CLSE。
                    return streamFail(start, stdout, "数据阶段连接关闭或帧错误(Eof)，输出可能被截断");
                }
                if (msg.arg1 != localId) {
                    continue; // 忽略其他流残留，不回 ACK，避免污染 adbd 流状态
                }
                if (msg.command == A_WRTE) {
                    if (msg.data != null && msg.data.length > 0) {
                        stdout.append(new String(msg.data, "UTF-8"));
                    }
                    sendMessage(A_OKAY, localId, remoteId, null);
                } else if (msg.command == A_CLSE) {
                    sendMessage(A_CLSE, localId, remoteId, null);
                    cleanClose = true;
                    break;
                } else if (msg.command == A_OKAY) {
                    continue;
                }
            }

            long duration = System.currentTimeMillis() - start;
            if (!cleanClose) {
                Logger.warn(TAG, "命令未在 " + timeoutMs + "ms 内结束(按超时处理): " + cmd);
                try { sendMessage(A_CLSE, localId, remoteId, null); } catch (Exception ignored) {}
                // 超时：输出可能不完整，不解析退出码，按流级失败处理
                return new Sh.Result(-1, stdout.toString(), "TIMEOUT", duration, true, "adb",
                        true, false, Sh.Result.FAIL_TIMEOUT);
            }
            // [v0.3.43] 解析真实退出码
            String[] parsed = parseExitProbe(stdout.toString(), exitToken);
            int realExit = -1;
            try { realExit = Integer.parseInt(parsed[1]); } catch (Throwable ignored) { }
            if (realExit < 0) {
                // [2026-12-21 N-10] 缺退出标记：结果不完整，退出码未知；不当成 0/成功。
                return new Sh.Result(-1, parsed[0], "缺少退出码标记（结果不完整，退出码未知）", duration,
                        false, "adb", true, false, Sh.Result.FAIL_EXIT_CODE_UNKNOWN);
            }
            return new Sh.Result(realExit, parsed[0], "", duration, false, "adb");

        } catch (java.io.IOException e) {
            long duration = System.currentTimeMillis() - start;
            // [2026-12-21 N-10] 区分「读超时」与真正的 IO/EOF：前者只是本次命令失败，不断连。
            if (e instanceof java.net.SocketTimeoutException) {
                Logger.warn(TAG, "shell 读超时(不断连): " + cmd);
                return new Sh.Result(-1, stdout.toString(), "读超时", duration, true, "adb",
                        true, false, Sh.Result.FAIL_TIMEOUT);
            }
            Logger.error(TAG, "shell IO异常(判定连接断开): " + cmd + " -> " + e, e);
            connected = false;
            return new Sh.Result(-1, stdout.toString(), "IO:" + e.getMessage(), duration, false, "adb",
                    true, true, Sh.Result.FAIL_EXEC_ERROR);
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            Logger.error(TAG, "shell 命令异常(不判定断连): " + cmd + " -> " + e, e);
            return new Sh.Result(-1, stdout.toString(), String.valueOf(e.getMessage()), duration, false, "adb",
                    true, false, Sh.Result.FAIL_EXEC_ERROR);
        } finally {
            // [2026-12-21 N-10] 流无论成功、失败、超时、断连，都要释放 localId，防泄漏并允许复用。
            releaseLocalId(localId);
        }
    }

    /** [2026-12-21 N-10] 活跃流 id 集合：只用于分配时跳过在用 id，避免回绕后撞旧流。 */
    private final java.util.Set<Integer> activeLocalIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Integer>());

    private int allocLocalId() {
        synchronized (activeLocalIds) {
            for (int i = 0; i < 1024; i++) {
                int id = nextLocalId.getAndIncrement();
                if (id <= 0) { nextLocalId.set(1); id = 1; }
                if (activeLocalIds.add(id)) return id;
            }
            // 极端情况（并发 1024 条未完成流）：回绕到最小可用正整数并线性探测。
            int id = 1;
            while (!activeLocalIds.add(id)) id++;
            nextLocalId.set(id + 1);
            return id;
        }
    }

    /** [2026-12-21 N-10] 释放流 id。 */
    private void releaseLocalId(int id) {
        activeLocalIds.remove(id);
    }

    /** 流级失败出口（不断连，交给重试） */
    private Sh.Result streamFail(long start, StringBuilder stdout, String reason) {
        long duration = System.currentTimeMillis() - start;
        Logger.warn(TAG, "shell 流失败: " + reason + " (" + duration + "ms)");
        return new Sh.Result(-1, stdout.toString(), reason, duration, false, "adb",
                true, false, Sh.Result.FAIL_OUTPUT_INCOMPLETE);
    }

    public String shellOut(String cmd) {
        return shell(cmd, 10000).out.trim();
    }

    public synchronized void close() {
        connected = false;
        try { if (out != null) out.close(); } catch (Exception ignored) {}
        try { if (in != null) in.close(); } catch (Exception ignored) {}
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null;
        in = null;
        out = null;
        Logger.info(TAG, "连接已关闭");
    }

    // ═══════════════════════════════════════
    //  ADB 协议底层
    // ═══════════════════════════════════════

    private static class AdbMessage {
        int command;
        int arg0;
        int arg1;
        byte[] data;
    }

    private void sendMessage(int command, int arg0, int arg1, byte[] data) throws Exception {
        int dataLen = (data == null) ? 0 : data.length;
        // [2026-12-21 N-10] 协议边界：单条消息 dataLen 不得超过本端声明的 A_MAX_DATA(4096)。
        if (dataLen > A_MAX_DATA) {
            throw new IllegalArgumentException("ADB message too large: " + dataLen + " > " + A_MAX_DATA);
        }
        int dataCheck = 0;
        if (data != null) {
            for (byte b : data) dataCheck += (b & 0xff);
        }
        int magic = command ^ 0xffffffff;

        ByteBuffer buf = ByteBuffer.allocate(24 + dataLen);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(command);
        buf.putInt(arg0);
        buf.putInt(arg1);
        buf.putInt(dataLen);
        buf.putInt(dataCheck);
        buf.putInt(magic);
        if (data != null) buf.put(data);

        out.write(buf.array());
        out.flush();
    }

    private AdbMessage readMessage() throws Exception {
        byte[] header = new byte[24];
        int read = readFully(in, header);
        if (read < 24) return null;

        ByteBuffer buf = ByteBuffer.wrap(header);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        int command = buf.getInt();
        int arg0 = buf.getInt();
        int arg1 = buf.getInt();
        int dataLen = buf.getInt();
        int dataCheck = buf.getInt();
        int magic = buf.getInt();

        if (magic != (command ^ 0xffffffff)) {
            Logger.error(TAG, "magic 校验失败");
            return null;
        }
        // [2026-12-21 N-10] 与 A_MAX_DATA 对齐：对端消息长度超过 4096 视为协议错误，不预分配大缓冲。
        if (dataLen < 0 || dataLen > A_MAX_DATA) {
            Logger.error(TAG, "数据长度异常(>A_MAX_DATA): " + dataLen);
            return null;
        }

        byte[] data = null;
        if (dataLen > 0) {
            data = new byte[dataLen];
            // [2026-12-21 N-10] readFully 不足即失败：绝不能把半截帧当完整消息。
            int got = readFully(in, data);
            if (got != dataLen) {
                Logger.error(TAG, "payload 截断: 期望 " + dataLen + " 实收 " + got);
                return null;
            }
        }

        AdbMessage msg = new AdbMessage();
        msg.command = command;
        msg.arg0 = arg0;
        msg.arg1 = arg1;
        msg.data = data;
        return msg;
    }

    private static int readFully(InputStream in, byte[] buffer) throws Exception {
        int total = 0;
        while (total < buffer.length) {
            int n = in.read(buffer, total, buffer.length - total);
            if (n < 0) throw new java.io.EOFException("stream closed after " + total + "/" + buffer.length + " bytes");
            if (n == 0) continue;
            total += n;
        }
        return total;
    }

    private static byte[] readFile(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            readFully(fis, data);
            return data;
        }
    }

    private static void writeFile(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
