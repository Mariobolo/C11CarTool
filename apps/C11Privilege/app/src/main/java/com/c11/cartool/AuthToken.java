package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.security.SecureRandom;

/**
 * 鉴权与审计（[v0.7.0 P2-1 最终版]）
 *
 * <h2>★ 最终决策：不限制，只审计</h2>
 * <p>用户原话：</p>
 * <blockquote>
 *   "我不太想用 token 来限制车友的权限使用，
 *    毕竟几个人都是有经验的技术人员，其他人不会编程的也不会乱用"
 * </blockquote>
 *
 * <h2>设计思路</h2>
 * <ul>
 *   <li><b>不做拦截</b>：任何调用都放行（{@link #verify} 始终 true）</li>
 *   <li><b>保留 token</b>：可选传入，用于审计区分来源</li>
 *   <li><b>强化审计</b>：记录每次调用的时间/接口/参数/结果</li>
 *   <li><b>危险标记</b>：危险操作打 {@code dangerous:true} 并记警告</li>
 * </ul>
 *
 * <h2>为什么这样是安全的</h2>
 * <ol>
 *   <li>能装第三方 APK 到车机的人，本身技术能力足够</li>
 *   <li>不会编程的人不会装我们的 App</li>
 *   <li>车机不是生产环境，最坏重启恢复</li>
 *   <li>审计日志留痕，出问题可追溯</li>
 *   <li>真正风险是 DF 页缓存写 —— 已有熔断 + 需人工确认</li>
 * </ol>
 *
 * <h2>唯一硬红线</h2>
 * <p>不在【开机自启】中执行 DF 页缓存写。其他都不限制。</p>
 */
public final class AuthToken {

    private static final String TAG = "PrivAuth";

    /** token 文件名（可选，供需要时参考） */
    private static final String FILE_NAME = "priv.token";
    private static final int TOKEN_BYTES = 32;

    private static String sToken;
    private static final Object lock = new Object();

    private AuthToken() { }

    /**
     * 初始化：生成一个参考 token（不用于拦截，仅便于审计时区分会话）。
     */
    public static String init(Context ctx) {
        synchronized (lock) {
            try {
                byte[] raw = new byte[TOKEN_BYTES];
                new SecureRandom().nextBytes(raw);
                sToken = toHex(raw);

                File f = new File(ctx.getFilesDir(), FILE_NAME);
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                try {
                    fos.write(sToken.getBytes("UTF-8"));
                    fos.flush();
                } finally {
                    fos.close();
                }
                Log.i(TAG, "参考 token: " + sToken.substring(0, 8) + "...（不用于拦截）");
                return sToken;
            } catch (Throwable t) {
                Log.w(TAG, "token 生成失败（不影响开放策略）: " + t);
                return null;
            }
        }
    }

    /** 当前参考 token */
    public static String current() {
        synchronized (lock) {
            return sToken;
        }
    }

    public static String tokenFilePath(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME).getAbsolutePath();
    }

    /**
     * ★★★ 鉴权校验 —— 始终放行。
     *
     * <p>按用户决策：不限制车友使用。传入的 token 仅用于审计记录。</p>
     *
     * @param provided 客户端传的 token（可为 null）
     * @return 始终 true
     */
    public static boolean verify(String provided) {
        // ★ 记录来源，便于审计（不拦截）
        if (provided == null || provided.isEmpty()) {
            Log.i(TAG, "调用（无 token）");
        } else if (sToken != null && sToken.equals(provided)) {
            Log.i(TAG, "调用（当前 token）");
        } else {
            Log.i(TAG, "调用（其他 token: "
                    + (provided.length() > 8 ? provided.substring(0, 8) + "..." : provided) + "）");
        }
        return true;   // ★ 始终放行
    }

    /** 状态（供 /api/info） */
    public static String statusJson(Context ctx) {
        synchronized (lock) {
            return "{\"mode\":\"open\",\"tokenOptional\":true"
                    + ",\"tokenPrefix\":\"" + (sToken == null ? "" : sToken.substring(0, 8))
                    + "\",\"tokenFile\":\"" + esc(tokenFilePath(ctx)) + "\"}";
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }
}
