package com.c11.cartool.someip;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * [rc.20-hotfix] 将 native=2 已静态校验的 helper argv 交给底座既有的 c11d 特权执行通道。
 *
 * <p>背景：实测 app UID 无法执行 device 标签的 /dev/someip_enh helper（EACCES，SELinux execute 拒绝）。
 * 本类复用 App 已具备的 c11d 命令通道，在特权域执行<b>固定路径且逐项校验的 argv</b>，不修改系统策略、
 * 不启停服务、不触发 pump/bootstrap、不回退 ADB/local。命令仅由固定环境赋值 + POSIX 单引号转义后的
 * argv 组成，绝不接受调用方传入的 shell 片段。</p>
 *
 * <p>时限：c11d 侧 timeout 比 Guard 的 hardTimeoutMs 提前 300ms，使通道按自身超时结束再由 Guard
 * 明确报告 INTERRUPTED/TIMEOUT；结果中的 attempted/deliveredKnown 仍遵循 Guard 语义。</p>
 */
public final class C11dHelperStarter implements EnhancedHelperGuard.ProcessStarter {
    public static final String LIBRARY_PATH = "/dev/someip_enh:/system/lib64:/vendor/lib64";
    public static final long CHANNEL_DEADLINE_MARGIN_MS = 300L;
    public static final long MAX_CHANNEL_TIMEOUT_MS = 30000L;
    public static final int MAX_ARGV_TOKENS = 128;

    /** 只允许 Guard.Builder 为实验 helper 生成的选项；--check-lib/--allow-unverified-lib 等不可走此通道。 */
    private static final Set<String> ALLOWED_FLAGS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "--app", "--service", "--instance", "--group", "--event", "--value", "--hex",
            "--pulse-high", "--pulse-low", "--pulse-gap-ms", "--reliability", "--count",
            "--interval-ms", "--timeout-ms", "--stop-ms")));

    private final PrivilegedCommandTransport transport;
    private final long hardTimeoutMs;

    public C11dHelperStarter(PrivilegedCommandTransport transport, long hardTimeoutMs) {
        if (transport == null) throw new IllegalArgumentException("transport 不能为空");
        if (hardTimeoutMs <= CHANNEL_DEADLINE_MARGIN_MS || hardTimeoutMs > MAX_CHANNEL_TIMEOUT_MS) {
            throw new IllegalArgumentException("hardTimeoutMs 必须在 " + (CHANNEL_DEADLINE_MARGIN_MS + 1L)
                    + ".." + MAX_CHANNEL_TIMEOUT_MS + " ms");
        }
        this.transport = transport;
        this.hardTimeoutMs = hardTimeoutMs;
    }

    public static long channelTimeoutMs(long hardTimeoutMs) {
        return Math.max(100L, Math.min(MAX_CHANNEL_TIMEOUT_MS, hardTimeoutMs - CHANNEL_DEADLINE_MARGIN_MS));
    }

    /** 以 POSIX 单引号引用任意 token；单引号自身写成 '\''。 */
    public static String shellQuote(String s) {
        if (s == null) return "''";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('\'');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') sb.append("'\\''");
            else sb.append(c);
        }
        sb.append('\'');
        return sb.toString();
    }

    /**
     * 构造特权命令。仅接受 DEFAULT_HELPER_PATH + 成对白名单选项；否则 IOException，不产生命令。
     */
    public static String buildCommand(List<String> argv) throws IOException {
        if (argv == null || argv.isEmpty()) throw new IOException("argv 为空");
        if (argv.size() > MAX_ARGV_TOKENS) throw new IOException("argv token 过多: " + argv.size());
        if (!EnhancedHelperGuard.DEFAULT_HELPER_PATH.equals(argv.get(0))) {
            throw new IOException("拒绝执行固定实验 helper 之外的路径");
        }
        if ((argv.size() & 1) == 0) throw new IOException("argv 选项/值未成对");
        StringBuilder cmd = new StringBuilder(64 + argv.size() * 16);
        cmd.append("LD_LIBRARY_PATH=").append(LIBRARY_PATH).append(' ').append(shellQuote(argv.get(0)));
        for (int i = 1; i < argv.size(); i += 2) {
            String flag = argv.get(i);
            String value = argv.get(i + 1);
            if (flag == null || !ALLOWED_FLAGS.contains(flag)) {
                throw new IOException("特权 helper 不接受选项: " + flag);
            }
            if (value == null || value.indexOf('\0') >= 0 || flag.indexOf('\0') >= 0) {
                throw new IOException("argv 含非法空值或 NUL");
            }
            cmd.append(' ').append(shellQuote(flag)).append(' ').append(shellQuote(value));
        }
        return cmd.toString();
    }

    @Override public EnhancedHelperGuard.StartedProcess start(List<String> argv) throws IOException {
        final String command = buildCommand(argv);
        final PrivilegedCommandTransport.Outcome outcome = transport.exec(command, channelTimeoutMs(hardTimeoutMs));
        if (outcome == null) throw new IOException("c11d 特权通道返回空结果");
        if (!outcome.channelOk) {
            String detail = outcome.error == null || outcome.error.isEmpty() ? "unknown" : outcome.error;
            if (detail.length() > 300) detail = detail.substring(0, 300);
            throw new IOException("c11d 特权通道不可用/结果未知: " + detail);
        }
        return new Completed(outcome);
    }

    /** c11d 已同步返回的结果；stdout/stderr 以有界 UTF-8 字节重新交给 Guard 的流收集器。 */
    private static final class Completed implements EnhancedHelperGuard.StartedProcess,
            EnhancedHelperGuard.RemoteResultProcess {
        private final PrivilegedCommandTransport.Outcome outcome;

        Completed(PrivilegedCommandTransport.Outcome outcome) { this.outcome = outcome; }

        @Override public boolean waitFor(long timeout, TimeUnit unit) {
            // 通道已报告超时：让 Guard 进入自己的 TIMEOUT 分支并保留输出；否则结果已就绪。
            return !outcome.timedOut;
        }

        @Override public int exitValue() { return outcome.exit; }

        @Override public void destroy() { /* c11d 已在自身超时前结束；结果已返回，无本地进程可杀 */ }

        @Override public void destroyForcibly() { }

        @Override public InputStream stdout() {
            return new ByteArrayInputStream(outcome.out.getBytes(StandardCharsets.UTF_8));
        }

        @Override public InputStream stderr() {
            return new ByteArrayInputStream(outcome.err.getBytes(StandardCharsets.UTF_8));
        }
    }
}
