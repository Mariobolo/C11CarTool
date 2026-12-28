package com.c11.cartool.someip;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 有界 UTF-8 日志读取器（纯 Java）。
 *
 * <p>旧 {@code Sh.readTextFile} 对大于 64KiB 的文件只读前缀且不说明截断。pubinit 的
 * logcat 现场捕获可达 100KiB+，正向注册标记位于尾部；截断前缀会让真实成功被误判为
 * unverified。本类循环读满上限并返回 {@code truncated}，调用方必须把截断当作证据不完整，
 * 绝不能把截断前缀当成完整现场。</p>
 */
public final class LogFileReader {
    private LogFileReader() { }

    public static final class Result {
        public final String text;
        public final boolean truncated;
        public final int bytesRead;
        public final long fileBytes;

        Result(String text, boolean truncated, int bytesRead, long fileBytes) {
            this.text = text;
            this.truncated = truncated;
            this.bytesRead = bytesRead;
            this.fileBytes = fileBytes;
        }
    }

    /**
     * 从文件开头读取至多 {@code maxBytes} 字节。文件大于上限或实际未读满（读取途中缩小）时
     * {@code truncated=true}；此时 text 只是前缀，不能用于完整性判定。
     */
    public static Result readUtf8(File file, int maxBytes) throws IOException {
        if (file == null) throw new IOException("file == null");
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be > 0");
        long len = file.length();
        int cap = (int) Math.min(len, (long) maxBytes);
        byte[] buf = new byte[cap];
        int n = 0;
        try (InputStream in = new FileInputStream(file)) {
            while (n < cap) {
                int r = in.read(buf, n, cap - n);
                if (r < 0) break;
                n += r;
            }
        }
        String text = new String(buf, 0, n, StandardCharsets.UTF_8);
        return new Result(text, len > n, n, len);
    }
}
