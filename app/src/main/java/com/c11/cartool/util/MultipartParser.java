package com.c11.cartool.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Multipart 数据提取（[v0.3.35]）—— 纯 Java，可在 PC 自测。
 *
 * <p>从已读取的 body 字节中提取文件部分，并正确切掉尾部 boundary。</p>
 */
public final class MultipartParser {

    /** 提取结果 */
    public static final class Part {
        public final String filename;
        public final byte[] data;

        Part(String filename, byte[] data) {
            this.filename = filename;
            this.data = data;
        }
    }

    /**
     * 从 multipart body 中提取第一个文件部分。
     *
     * @param body    完整请求体字节
     * @param boundary multipart 边界
     * @return 提取结果，失败返回 null
     */
    public static Part extract(byte[] body, String boundary) {
        if (body == null || boundary == null) return null;
        String marker = "--" + boundary;
        byte[] delim = marker.getBytes(java.nio.charset.StandardCharsets.US_ASCII);

        // 找第一个 delimiter
        int start = indexOf(body, delim, 0);
        if (start < 0) return null;
        start += delim.length;

        // 跳过 delimiter 后的 CRLF
        if (start + 1 < body.length && body[start] == '\r' && body[start+1] == '\n') {
            start += 2;
        }

        // 找 header 结束 \r\n\r\n
        int headerEnd = indexOfSeq(body, new byte[]{'\r','\n','\r','\n'}, start);
        if (headerEnd < 0) return null;

        String header = new String(body, start, headerEnd - start,
                java.nio.charset.StandardCharsets.ISO_8859_1);
        String filename = null;
        for (String line : header.split("\r\n")) {
            int i = line.indexOf("filename=\"");
            if (i >= 0) {
                int s = i + 10;
                int e = line.indexOf('"', s);
                if (e > s) {
                    filename = line.substring(s, e);
                    break;
                }
            }
        }
        if (filename == null || filename.isEmpty()) return null;

        // 数据起点
        int dataStart = headerEnd + 4;
        // 找尾部 boundary: \r\n--boundary
        byte[] tailDelim = ("\r\n--" + boundary).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int dataEnd = indexOf(body, tailDelim, dataStart);
        if (dataEnd < 0) dataEnd = body.length;

        byte[] data = new byte[dataEnd - dataStart];
        System.arraycopy(body, dataStart, data, 0, data.length);
        return new Part(filename, data);
    }

    /** 字节数组查找 */
    private static int indexOf(byte[] src, byte[] pat, int from) {
        if (pat.length == 0) return from;
        for (int i = from; i + pat.length <= src.length; i++) {
            boolean ok = true;
            for (int j = 0; j < pat.length; j++) {
                if (src[i+j] != pat[j]) { ok = false; break; }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static int indexOfSeq(byte[] src, byte[] pat, int from) {
        return indexOf(src, pat, from);
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) throws Exception {
        String boundary = "----C11Boundary123";
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"app.apk.1\"\r\n"
                + "Content-Type: application/vnd.android.package-archive\r\n"
                + "\r\n";
        byte[] fileBytes = {0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4, 5, 6, 7, 8};
        String tail = "\r\n--" + boundary + "--\r\n";

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        baos.write(header.getBytes("US-ASCII"));
        baos.write(fileBytes);
        baos.write(tail.getBytes("US-ASCII"));
        byte[] body = baos.toByteArray();

        Part p = extract(body, boundary);
        check("提取成功", p != null);
        check("文件名", "app.apk.1".equals(p.filename));
        check("数据完整", p.data.length == fileBytes.length);
        boolean same = true;
        for (int i = 0; i < fileBytes.length; i++) {
            if (p.data[i] != fileBytes[i]) same = false;
        }
        check("数据内容一致", same);
        check("尾部boundary已切掉", p.data.length < body.length);
        check("ZIP魔数保留", p.data[0] == 0x50 && p.data[1] == 0x4B);

        System.out.println("★ MultipartParser 逻辑自测全部通过（6 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private MultipartParser() { }
}
