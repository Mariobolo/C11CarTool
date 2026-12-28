package com.c11.cartool.someip;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * [rc.16] `/api/someip?native=1`（pubinit helper）的输入校验与命令行构造。
 *
 * <p>纯 Java（不依赖 Android），便于离线 JVM 单测。设计目标：</p>
 * <ul>
 *   <li>所有进入 shell 的 native 参数都先白名单校验，再做 POSIX 单引号转义；</li>
 *   <li>appName 白名单 {@code [A-Za-z0-9_]{1,64}}；service/instance 1..65535；group/event 0..65535；</li>
 *   <li>value：普通字符串 UTF-8 字节数 1..256 且不含控制字符；{@code hex:} 仅十六进制、偶数字节、1..256 字节；</li>
 *   <li>prestop：逗号分隔的 Android 包名白名单（最多 8 个，每个 ≤128 字符），不再静默跳过非法项。</li>
 * </ul>
 *
 * <p>注意：数值仍以十进制字符串传给 helper（helper 用 atoi/strtol 解析）；不做 16-bit 截断。</p>
 */
public final class PubinitGuard {
    private PubinitGuard() { }

    public static final String HELPER_LOG = "/sdcard/.c/pubinit.log";
    public static final String CONSOLE_LOG = "/sdcard/.c/pubinit.console.log";
    /** 本次 helper 的真实进程 PID（由 shell 的 $! 记录），用于把 logcat 证据限定到该进程。 */
    public static final String HELPER_PID_FILE = "/sdcard/.c/pubinit.pid";
    public static final String DEFAULT_APP = "car_main_pub";
    public static final String DEFAULT_INSTANCE = "32786";
    public static final String DEFAULT_GROUP = "32768";
    public static final String DEFAULT_VALUE = "1";

    public static final int MAX_APP_LEN = 64;
    public static final int MAX_VALUE_BYTES = 256;
    public static final int MAX_PRESTART_PACKAGES = 8;
    public static final int MAX_PACKAGE_LEN = 128;

    /** 与既有错误码分段衔接：native 缺参 1710；1711..1717 为各参数非法。 */
    public static final int CODE_APP = 1711;
    public static final int CODE_SERVICE = 1712;
    public static final int CODE_INSTANCE = 1713;
    public static final int CODE_GROUP = 1714;
    public static final int CODE_EVENT = 1715;
    public static final int CODE_VALUE = 1716;
    public static final int CODE_PRESTART = 1717;

    private static final Pattern APP_RE = Pattern.compile("[A-Za-z0-9_]{1," + MAX_APP_LEN + "}");
    private static final Pattern PKG_RE =
            Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");

    /** 校验失败；code 直接进 JSON error 响应（沿用项目 success:false + code 的 HTTP 200 风格）。 */
    public static final class ValidationError extends Exception {
        public final int code;
        public ValidationError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** 已校验、已规范化的 native 参数（不可变）。 */
    public static final class Params {
        public final String app;
        public final int service;
        public final int instance;
        public final int group;
        public final int event;
        /** 原样传给 helper 的 value：普通字符串或 hex:<偶数位十六进制>。 */
        public final String value;
        public final List<String> prestop;

        Params(String app, int service, int instance, int group, int event,
               String value, List<String> prestop) {
            this.app = app;
            this.service = service;
            this.instance = instance;
            this.group = group;
            this.event = event;
            this.value = value;
            this.prestop = prestop;
        }
    }

    /** POSIX shell 单引号转义：单引号内部不做任何展开；字面单引号写成 '\''。 */
    public static String shQuote(String s) {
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
     * 校验 native=1 的全部输入。app/instance/group/value 为空时使用历史默认值；
     * service 与 event 缺失由调用方沿用 1710 报错。
     */
    public static Params validateNative(String app, String svc, String inst, String grp,
                                        String evt, String value, String prestop)
            throws ValidationError {
        String a = (app == null || app.isEmpty()) ? DEFAULT_APP : app;
        if (!APP_RE.matcher(a).matches()) {
            throw new ValidationError(CODE_APP,
                    "app 仅允许 [A-Za-z0-9_]{1,64}（实际长度 " + a.length() + "）");
        }
        int service = parseId(svc, "service", 1, 65535, CODE_SERVICE);
        int instance = parseId((inst == null || inst.isEmpty()) ? DEFAULT_INSTANCE : inst,
                "instance", 1, 65535, CODE_INSTANCE);
        int group = parseId((grp == null || grp.isEmpty()) ? DEFAULT_GROUP : grp,
                "group", 0, 65535, CODE_GROUP);
        int event = parseId(evt, "event", 0, 65535, CODE_EVENT);

        String v = (value == null || value.isEmpty()) ? DEFAULT_VALUE : value;
        validateValue(v);

        List<String> pkgs = new ArrayList<String>();
        if (prestop != null && !prestop.isEmpty()) {
            String[] parts = prestop.split(",", -1);
            for (String raw : parts) {
                String p = raw.trim();
                if (p.isEmpty()) continue; // 容忍首尾/多余逗号
                if (p.length() > MAX_PACKAGE_LEN || !PKG_RE.matcher(p).matches()) {
                    throw new ValidationError(CODE_PRESTART,
                            "prestop 包含非法包名（需为 a.b[.c...] 形式，段仅字母数字下划线，总长≤"
                                    + MAX_PACKAGE_LEN + "）");
                }
                if (pkgs.size() >= MAX_PRESTART_PACKAGES) {
                    throw new ValidationError(CODE_PRESTART,
                            "prestop 最多 " + MAX_PRESTART_PACKAGES + " 个包");
                }
                pkgs.add(p);
            }
        }
        return new Params(a, service, instance, group, event, v, java.util.Collections.unmodifiableList(pkgs));
    }

    private static int parseId(String raw, String name, int min, int max, int code)
            throws ValidationError {
        if (raw == null) {
            throw new ValidationError(code, name + " 缺失（十进制整数 " + min + ".." + max + "）");
        }
        String t = raw.trim();
        if (t.isEmpty() || t.length() > 5) {
            throw new ValidationError(code, name + " 必须是十进制整数 " + min + ".." + max);
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                throw new ValidationError(code, name + " 必须是十进制整数 " + min + ".." + max);
            }
        }
        int n;
        try {
            n = Integer.parseInt(t);
        } catch (Throwable ex) {
            throw new ValidationError(code, name + " 超出范围（" + min + ".." + max + "）");
        }
        if (n < min || n > max) {
            throw new ValidationError(code, name + " 超出范围（" + min + ".." + max + "）");
        }
        return n;
    }

    /** value 校验：helper 只认小写 "hex:" 前缀；普通字符串按 UTF-8 字节数限长。 */
    public static void validateValue(String v) throws ValidationError {
        if (v == null || v.isEmpty()) {
            throw new ValidationError(CODE_VALUE, "value 为空");
        }
        if (v.startsWith("hex:")) {
            String h = v.substring(4);
            if (h.isEmpty() || (h.length() & 1) != 0) {
                throw new ValidationError(CODE_VALUE,
                        "hex: payload 必须是非空偶数位十六进制字符串（最多 " + MAX_VALUE_BYTES + " 字节）");
            }
            if (h.length() > MAX_VALUE_BYTES * 2) {
                throw new ValidationError(CODE_VALUE,
                        "hex: payload 超过 helper 上限 " + MAX_VALUE_BYTES + " 字节");
            }
            for (int i = 0; i < h.length(); i++) {
                char c = h.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if (!hex) {
                    throw new ValidationError(CODE_VALUE, "hex: payload 含非十六进制字符");
                }
            }
            return;
        }
        byte[] bytes = v.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_VALUE_BYTES) {
            throw new ValidationError(CODE_VALUE,
                    "普通 value 的 UTF-8 字节数 " + bytes.length + " 超过上限 " + MAX_VALUE_BYTES
                            + "（二进制请用 hex:，或改用普通 publish 通道）");
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new ValidationError(CODE_VALUE, "普通 value 不允许控制字符（换行/制表等）；二进制请用 hex:");
            }
        }
    }

    /**
     * 构造与旧实现等价的顺序命令：可选 prestop → 部署 helper → 删旧日志 → 运行 pubinit → 抓取本次 logcat 窗口。
     * 所有变量参数都经过白名单校验 + 单引号转义；value 不再被 replace("'", "") / 空格改下划线（原样传给 helper）。
     */
    public static String buildCommand(Params p) {
        StringBuilder cmd = new StringBuilder();
        for (String pkg : p.prestop) {
            cmd.append("am force-stop ").append(shQuote(pkg)).append(" ; ");
        }
        cmd.append("mkdir -p /dev/leaplibs ; ")
                .append("ln -sf /system/lib64/libc++.so /dev/leaplibs/libc++_shared.so ; ")
                .append("cp -f /sdcard/.c/pubinit /dev/pubinit ; ")
                .append("chmod 755 /dev/pubinit ; ")
                .append("rm -f ").append(HELPER_LOG).append(' ').append(CONSOLE_LOG).append(' ')
                .append(HELPER_PID_FILE).append(" ; ")
                .append("LD_LIBRARY_PATH=/dev/leaplibs:/system/lib64:/vendor/lib64 ")
                .append("/dev/pubinit ")
                .append(shQuote(p.app)).append(' ')
                .append(p.service).append(' ')
                .append(p.instance).append(' ')
                .append(p.group).append(' ')
                .append(p.event).append(' ')
                .append(shQuote(p.value))
                // [0.10.1] 同机 com.lp.carvoice 也使用 SomeipPub tag 并持续打印 "someip is unregistered"。
                // 仅按 tag 采信会把无关进程的日志当成本次 helper 结果。后台启动并用 $! 记录本次
                // helper PID、wait 回收后再抓 logcat；解析器只采信该 PID 的正/负向证据。
                .append(" & c11_pid=$! ; wait $c11_pid ; printf '%s\\n' \"$c11_pid\" > ")
                .append(HELPER_PID_FILE).append(" ; chmod 644 ").append(HELPER_PID_FILE)
                // [rc.16] pubinit.log 只含 helper 自身输出；库内 "someip is registered" /
                // "State is not registered" 走 __android_log_write→logcat，必须另抓本次窗口。
                .append(" ; /system/bin/logcat -d -t 600 -v threadtime > ").append(CONSOLE_LOG);
        return cmd.toString();
    }
}
