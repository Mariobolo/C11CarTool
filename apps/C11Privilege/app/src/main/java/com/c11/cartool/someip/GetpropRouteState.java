package com.c11.cartool.someip;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * [rc.20] 生产 RouteState：只在后台 helper 工作线程中，以 argv 直传 {@code /system/bin/getprop lp_someip_route_state}，
 * 不使用 shell、不拼接参数、不读系统配置/不写属性。外部等待有界；超时、异常、非零退出或输出不是严格的 1 均返回未就绪。
 */
public final class GetpropRouteState implements EnhancedHelperGuard.RouteState {
    public static final String GETPROP_PATH = "/system/bin/getprop";
    public static final String ROUTE_PROPERTY = "lp_someip_route_state";
    public static final long DEFAULT_TIMEOUT_MS = 800L;
    private static final long STOP_GRACE_MS = 100L;
    /** 接受 "1" / "1\n" / "1\r\n"（getprop 正常换行）；16B 足够并限制异常输出。 */
    private static final int MAX_OUTPUT_BYTES = 16;

    private static final List<String> COMMAND = Collections.unmodifiableList(
            Arrays.asList(GETPROP_PATH, ROUTE_PROPERTY));

    interface PropProcess {
        boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException;
        int exitValue();
        InputStream stdout();
        void destroy();
        void destroyForcibly();
    }

    interface Launcher {
        PropProcess start(List<String> argv) throws IOException;
    }

    private static final Launcher PROCESS_BUILDER_LAUNCHER = new Launcher() {
        @Override public PropProcess start(List<String> argv) throws IOException {
            final Process p = new ProcessBuilder(argv).start();
            return new PropProcess() {
                @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
                    return p.waitFor(timeout, unit);
                }
                @Override public int exitValue() { return p.exitValue(); }
                @Override public InputStream stdout() { return p.getInputStream(); }
                @Override public void destroy() { p.destroy(); }
                @Override public void destroyForcibly() { p.destroyForcibly(); }
            };
        }
    };

    private final Launcher launcher;
    private final long timeoutMs;

    public GetpropRouteState() { this(PROCESS_BUILDER_LAUNCHER, DEFAULT_TIMEOUT_MS); }

    GetpropRouteState(Launcher launcher, long timeoutMs) {
        if (launcher == null) throw new IllegalArgumentException("launcher 不能为空");
        if (timeoutMs < 1L) throw new IllegalArgumentException("timeoutMs 必须 >= 1");
        this.launcher = launcher;
        this.timeoutMs = timeoutMs;
    }

    public static List<String> command() { return COMMAND; }

    @Override public int lpSomeipRouteState() {
        final long startNanos = System.nanoTime();
        final long budgetNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        PropProcess p = null;
        boolean finished = false;
        InputStream in = null;
        boolean readerStarted = false;
        try {
            p = launcher.start(COMMAND);
            if (p == null) return 0;
            try {
                finished = p.waitFor(remainingNanos(startNanos, budgetNanos), TimeUnit.NANOSECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return 0;
            }
            if (!finished) return 0;
            int exit;
            try { exit = p.exitValue(); } catch (Throwable t) { return 0; }
            if (exit != 0) return 0;
            in = p.stdout();
            if (in == null) return 0;
            // 子进程退出不代表管道已关闭：后代若继承 stdout，同步 read 可无限阻塞。
            // 独立守护线程有界读取，读端由该线程关闭；若超时仍阻塞，则中断并异步关闭以解除常见管道阻塞。
            // 若底层流连 close 也不响应，Java 无法强杀线程，只能保留守护线程而不阻塞调用方。
            final byte[] buf = new byte[MAX_OUTPUT_BYTES + 1];
            final int[] count = new int[1];
            final boolean[] readFailed = new boolean[1];
            final CountDownLatch done = new CountDownLatch(1);
            final InputStream stream = in;
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        int n = 0;
                        while (n < buf.length) {
                            int r = stream.read(buf, n, buf.length - n);
                            if (r < 0) break;
                            if (r == 0) {
                                int b = stream.read();
                                if (b < 0) break;
                                buf[n++] = (byte) b;
                            } else {
                                n += r;
                            }
                        }
                        count[0] = n;
                    } catch (Throwable t) {
                        readFailed[0] = true;
                    } finally {
                        closeQuietly(stream);
                        done.countDown();
                    }
                }
            }, "getprop-route-stdout");
            reader.setDaemon(true);
            reader.start();
            readerStarted = true;
            boolean completed;
            try {
                completed = done.await(remainingNanos(startNanos, budgetNanos), TimeUnit.NANOSECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                completed = false;
            }
            if (!completed) {
                cancelReader(reader, stream);
                return 0;
            }
            if (readFailed[0]) return 0;
            int n = count[0];
            if (n > MAX_OUTPUT_BYTES) return 0;
            if (n == 1 && buf[0] == '1') return 1;
            if (n == 2 && buf[0] == '1' && buf[1] == '\n') return 1;
            if (n == 3 && buf[0] == '1' && buf[1] == '\r' && buf[2] == '\n') return 1;
            return 0;
        } catch (Throwable t) {
            return 0;
        } finally {
            if (in != null && !readerStarted) closeQuietly(in);
            if (p != null && !finished) stop(p);
        }
    }

    private static long remainingNanos(long startNanos, long budgetNanos) {
        long elapsed = System.nanoTime() - startNanos;
        return elapsed <= 0L ? budgetNanos : Math.max(0L, budgetNanos - elapsed);
    }

    /** 读线程自身关闭读端；另一守护线程仅负责中断/关闭以解除阻塞，绝不在调用线程无界 close/join。 */
    private static void cancelReader(final Thread reader, final InputStream stream) {
        try { reader.interrupt(); } catch (Throwable ignored) { }
        try {
            Thread closer = new Thread(new Runnable() {
                @Override public void run() { closeQuietly(stream); }
            }, "getprop-route-close");
            closer.setDaemon(true);
            closer.start();
        } catch (Throwable ignored) { }
    }

    private static void closeQuietly(InputStream in) {
        try { in.close(); } catch (Throwable ignored) { }
    }

    private static void stop(PropProcess p) {
        try { p.destroy(); } catch (Throwable ignored) { }
        boolean stopped = false;
        try { stopped = p.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS); }
        catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        catch (Throwable ignored) { }
        if (!stopped) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
    }
}
