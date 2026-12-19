package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 鉴权 token —— 确定性「当日 token」。
 *
 * <h2>为什么改</h2>
 * <p>旧实现用 {@link java.security.SecureRandom} 生成随机 token，
 * 写在 App 私有目录里。<b>问题：外部调用方无法自行推导，只能 adb 读文件，
 * 等于没有可用的低门槛鉴权。</b></p>
 *
 * <p>新实现：<b>用当天日期算哈希，取固定位数</b>。
 * 调用方知道日期和算法就能自己算出当天 token，便于分享和排查；</p>
 *
 * <h2>算法</h2>
 * <pre>
 *   seed = "c11suite|" + yyyyMMdd
 *   h    = FNV-1a 64(seed)  ^  sha256(seed) 前 8 字节
 *   token = 取 h 的 12 位十六进制（大写）
 * </pre>
 * <p>同一天内 token 固定；跨天自动换。不需要网络、不需要读文件。</p>
 *
 * <h2>鉴权策略</h2>
 * <p><b>仍然不拦截</b>（按既定决策）。token 用于：</p>
 * <ul>
 *   <li>工具对调用方做归属标记</li>
 *   <li>{@code /api/info} 里显示今日 token，方便现场核对</li>
 *   <li>审计日志里带上，便于回溯</li>
 * </ul>
 */
public final class AuthToken {

    private static final String TAG = "PrivAuth";

    /** 旧版随机 token 文件名（保留兼容，不再作为主 token） */
    private static final String FILE_NAME = "priv.token";

    /** token 前缀（便于识别来源） */
    private static final String PREFIX = "c11";

    /** 取多少位十六进制 */
    private static final int HEX_LEN = 12;

    private static String sDayKey;      // yyyyMMdd
    private static String sToken;
    private static final Object lock = new Object();

    private AuthToken() { }

    /**
     * 初始化：算出今天的 token。
     */
    public static String init(Context ctx) {
        synchronized (lock) {
            try {
                String day = today();
                sDayKey = day;
                sToken = derive(day);

                // 写到文件，方便 adb 用户直接 cat（可选，不影响算法）
                try {
                    File f = new File(ctx.getFilesDir(), FILE_NAME);
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                    try {
                        fos.write((sToken + "\n#" + day + "\n").getBytes("UTF-8"));
                        fos.flush();
                    } finally {
                        fos.close();
                    }
                } catch (Throwable ignored) { }

                Log.i(TAG, "今日 token(" + day + ") 已生成, " + LogRedactor.length("token", sToken));
                return sToken;
            } catch (Throwable t) {
                Log.w(TAG, "token 生成失败: " + t);
                return null;
            }
        }
    }

    /** 当前 token（跨天会自动重算） */
    public static String current() {
        synchronized (lock) {
            String day = today();
            if (!day.equals(sDayKey) || sToken == null) {
                sDayKey = day;
                sToken = derive(day);
                Log.i(TAG, "跨天，token 已更新, " + LogRedactor.length("token", sToken));
            }
            return sToken;
        }
    }

    /** 今日日期键 yyyyMMdd */
    public static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    /**
     * ★ 核心：日期 → token。
     *
     * <p>FNV-1a 64 位 + SHA-256 前 8 字节异或，取 12 位十六进制大写。</p>
     */
    public static String derive(String day) {
        String seed = "c11suite|" + day;

        // FNV-1a 64
        long h = 0xcbf29ce484222325L;
        byte[] b = seed.getBytes();
        for (byte x : b) {
            h ^= (x & 0xFF);
            h *= 0x100000001b3L;
        }

        // SHA-256 前 8 字节（小端入 long）
        long h2 = 0;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(seed.getBytes("UTF-8"));
            for (int i = 7; i >= 0; i--) h2 = (h2 << 8) | (d[i] & 0xFF);
        } catch (Throwable ignored) { }

        long mix = h ^ h2;
        String hex = String.format(Locale.US, "%016X", mix);
        // 取中间 12 位，避免全是前导 0
        String body = hex.substring(2, 2 + HEX_LEN);
        return PREFIX + body;
    }

    public static String tokenFilePath(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME).getAbsolutePath();
    }

    /**
     * 鉴权校验 —— 不拦截，只审计。
     *
     * @param provided 客户端传的 token（可为 null）
     * @return 始终 true
     */
    public static boolean verify(String provided) {
        if (provided == null || provided.isEmpty()) {
            Log.i(TAG, "调用（无 token）");
        } else if (current().equalsIgnoreCase(provided)) {
            Log.i(TAG, "调用（今日 token ✓）");
        } else {
            Log.i(TAG, "调用（其他 token, " + LogRedactor.length("token", provided) + "）");
        }
        return true;
    }

    /**
     * 严格校验：仅接受当前每日 token（大小写不敏感，忽略首尾空白）。
     * 供敏感 HTTP 接口的统一鉴权门使用；/api/info 保留开放以便调用方获取当日 token。
     */
    public static boolean valid(String provided) {
        if (provided == null) return false;
        String p = provided.trim();
        if (p.isEmpty()) return false;
        String cur = current();
        return cur != null && !cur.isEmpty() && cur.equalsIgnoreCase(p);
    }

    /** 状态（供 /api/info） */
    public static String statusJson(Context ctx) {
        synchronized (lock) {
            String t = current();
            return "{\"mode\":\"open\",\"tokenOptional\":true"
                    + ",\"token\":\"" + (t == null ? "" : t) + "\""
                    + ",\"day\":\"" + today() + "\""
                    + ",\"algo\":\"fnv1a64^sha256,12hex,prefix=c11\""
                    + ",\"tokenFile\":\"" + esc(tokenFilePath(ctx)) + "\"}";
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
