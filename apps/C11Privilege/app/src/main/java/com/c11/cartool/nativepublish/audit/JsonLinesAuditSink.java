package com.c11.cartool.nativepublish.audit;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 持久化脱敏审计 sink：每条 {@link AuditRecord} 追加为一行 JSON，固定白名单字段。
 *
 * <p>只序列化 AuditRecord 的 7 个结构化字段，不接收自由文本、jobKey、token、argv、日志或异常消息。
 * 同步写单行通常为亚毫秒级；写失败由 AuditTrail 隔离，不改变业务结果。文件达到上限时滚动为
 * {@code <name>.1}（仅保留一份旧文件），控制磁盘占用。线程安全（synchronized 串行追加）。</p>
 */
public final class JsonLinesAuditSink implements AuditSink {
    public static final long DEFAULT_MAX_BYTES = 4L * 1024L * 1024L;
    private static final int MAX_LINE_CHARS = 1024;

    private final Object lock = new Object();
    private final File file;
    private final long maxBytes;

    public JsonLinesAuditSink(File file, long maxBytes) {
        if (file == null) throw new IllegalArgumentException("file 不能为空");
        if (maxBytes < 256L) throw new IllegalArgumentException("maxBytes 必须 >= 256");
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IllegalArgumentException("无法创建审计目录");
        }
        // 构造时验证可写，避免到首个终态事件才发现持久化不可用。
        try (FileOutputStream probe = new FileOutputStream(file, true)) {
            // 仅打开/关闭以确认当前进程可追加写入；不改变已有内容。
        } catch (IOException e) {
            throw new IllegalArgumentException("无法打开持久审计文件");
        }
        this.file = file;
        this.maxBytes = maxBytes;
    }

    public JsonLinesAuditSink(File file) { this(file, DEFAULT_MAX_BYTES); }

    public File file() { return file; }

    @Override public void record(AuditRecord r) {
        if (r == null) throw new IllegalArgumentException("record 不能为空");
        String line = toJson(r);
        if (line.length() > MAX_LINE_CHARS) throw new IllegalArgumentException("审计记录超过长度上限");
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (lock) {
            try {
                if (file.length() > 0L && file.length() + bytes.length > maxBytes) rotate();
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(bytes);
                }
            } catch (IOException e) {
                throw new IllegalStateException("写入持久审计失败");
            }
        }
    }

    private void rotate() throws IOException {
        File old = new File(file.getPath() + ".1");
        if (old.exists() && !old.delete()) throw new IOException("无法删除旧审计归档");
        if (file.exists() && !file.renameTo(old)) throw new IOException("无法滚动审计文件");
    }

    /** 固定字段顺序和集合；所有字符串仅来自 AuditRecord 已校验的安全字符集。 */
    public static String toJson(AuditRecord r) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"v\":1,\"atMs\":").append(r.atMs)
                .append(",\"event\":\"").append(r.event.name()).append('"')
                .append(",\"jobId\":").append(quote(r.jobId))
                .append(",\"providerId\":").append(quote(r.providerId))
                .append(",\"code\":").append(quote(r.code))
                .append(",\"state\":").append(r.state == null ? "null" : "\"" + r.state.name() + "\"")
                .append(",\"evidence\":").append(r.evidence == null ? "null" : "\"" + r.evidence.name() + "\"")
                .append('}');
        return sb.toString();
    }

    private static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20 || c > 0x7e) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }
}
