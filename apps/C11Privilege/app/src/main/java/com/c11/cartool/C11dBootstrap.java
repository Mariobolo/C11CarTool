package com.c11.cartool;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;

/**
 * c11d 自动部署/拉起（2026-12-22，重启后 /dev 清空场景）。
 *
 * <p>仅在 c11d 不可用时由 /api/exec 触发（后台线程，不阻塞当前命令）：
 * 1) assets/c11d -> /sdcard/.c/c11d.bin（Java IO，media_rw_data_file 可被 leapmotor 读取）；
 * 2) 读取/必要时生成 /sdcard/.c/c11d.token；
 * 3) 通过一次 pump 执行 cp -> /dev/c11d + chmod 755 + exec c11d（该 pump 调用会因 c11d 常驻而不返回，属预期）；
 * 4) 轮询 ping，成功后失效探活缓存，后续 /api/exec 自动走 c11d。</p>
 *
 * <p>有界重试：最多若干次，失败后停止，保持原有 pump 通道可用；不会无限刷 pump/DF。</p>
 */
public final class C11dBootstrap {
    private static final String TAG = "C11dBootstrap";
    private static final String ASSET = "c11d";
    private static final String DIR = "/sdcard/.c";
    private static final String LOCAL_BIN = DIR + "/c11d.bin";
    private static final String TOKEN_FILE = C11dChannel.TOKEN_FILE;
    private static final String DEV_BIN = "/dev/c11d";
    private static final int PORT = C11dChannel.PORT;

    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private C11dBootstrap() { }

    /** 异步触发（幂等，已有 bootstrap 在跑则忽略）。 */
    public static void requestAsync(final Context ctx) {
        if (ctx == null) return;
        if (C11dChannel.isAvailable()) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { runOnce(ctx.getApplicationContext()); }
                catch (Throwable e) { Log.w(TAG, "bootstrap 异常: " + e); }
                finally { RUNNING.set(false); }
            }
        }, "c11d-bootstrap");
        t.setDaemon(true);
        t.start();
    }

    private static void runOnce(Context ctx) {
        // 1) 解压 assets/c11d 到 /sdcard/.c/c11d.bin
        try {
            File dir = new File(DIR);
            if (!dir.exists()) dir.mkdirs();
            InputStream is = ctx.getAssets().open(ASSET);
            FileOutputStream fos = new FileOutputStream(LOCAL_BIN);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close();
            is.close();
            Log.i(TAG, "已解压 c11d 到 " + LOCAL_BIN + " (" + new File(LOCAL_BIN).length() + " B)");
        } catch (Throwable e) {
            Log.w(TAG, "解压 c11d 失败: " + e);
            return;
        }

        // 2) token：已有非空则用；否则生成 44 字符随机 token 并写入（Java IO，app 自己的文件）
        String tok = readToken();
        if (tok == null || tok.isEmpty()) {
            tok = genToken();
            try {
                FileOutputStream fos = new FileOutputStream(TOKEN_FILE);
                fos.write(tok.getBytes("UTF-8"));
                fos.close();
                Log.i(TAG, "已生成 c11d token (" + tok.length() + " chars) -> " + TOKEN_FILE);
            } catch (Throwable e) {
                Log.w(TAG, "写 token 失败: " + e);
                return;
            }
        }
        C11dChannel.invalidateAvailabilityCache();

        // 3) 有界重试：等待当前 /api/exec 的 pump 锁释放后，用 pump 部署+拉起 c11d。
        //    启动后该 pump 调用会超时（c11d 不退出），属预期；随后 ping 确认真实可用。
        String cmd = "cp " + LOCAL_BIN + " " + DEV_BIN
                + " && chmod 755 " + DEV_BIN
                + " && exec " + DEV_BIN + " --port " + PORT + " --token-file " + TOKEN_FILE;
        for (int attempt = 1; attempt <= 12; attempt++) {
            sleep(2000L);
            if (C11dChannel.isAvailable()) {
                Log.i(TAG, "c11d 已可用，bootstrap 结束");
                return;
            }
            Sh.Result r = null;
            try { r = Sh.run(cmd, 30000L); } catch (Throwable e) { Log.w(TAG, "pump 拉起异常: " + e); }
            if (r != null) {
                Log.i(TAG, "bootstrap attempt " + attempt + " channel=" + r.channel
                        + " exit=" + r.exit + " failReason=" + r.failReason);
            }
            // 无论 pump 返回超时还是其他，都探活几次
            for (int i = 0; i < 8; i++) {
                sleep(500L);
                C11dChannel.invalidateAvailabilityCache();
                if (C11dChannel.isAvailable()) {
                    Log.i(TAG, "c11d 启动成功（attempt " + attempt + "）");
                    return;
                }
            }
        }
        Log.w(TAG, "c11d bootstrap 未成功，保持/回退 pump 通道");
    }

    private static String readToken() {
        try { return Sh.readTextFile(TOKEN_FILE); } catch (Throwable ignored) { return ""; }
    }

    private static String genToken() {
        byte[] b = new byte[22];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder("c11d");
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
