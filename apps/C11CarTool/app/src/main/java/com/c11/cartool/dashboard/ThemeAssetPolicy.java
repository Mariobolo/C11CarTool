package com.c11.cartool.dashboard;

import java.util.Base64;
import java.util.Locale;

/**
 * 内嵌图片资源策略（纯 Java，可离线 JVM 测试）：Base64 严格解码大小上限 + 位图尺寸/采样上限。
 *
 * <p>压缩后 ≤1MB 的 PNG/WebP/JPEG 仍可能在解码时膨胀为巨大位图；渲染前先读边界并用
 * 2 的幂 inSampleSize 将解码像素降到上限内。源尺寸异常/不支持的数据 URI 直接拒绝，不分配像素内存。</p>
 */
public final class ThemeAssetPolicy {
    public static final int MAX_ASSET_BYTES = 1024 * 1024;
    /** 标准带填充 Base64 解码到约 1MB 所需的最大编码字符数（不含允许剥离的空白）。 */
    public static final int MAX_BASE64_CHARS = ((MAX_ASSET_BYTES + 2) / 3) * 4;
    public static final int MAX_SOURCE_SIDE = 16384;
    public static final int MAX_SAMPLE = 16;
    public static final int MAX_DECODED_SIDE = 4096;
    /** 单张解码像素上限（约 8MB ARGB_8888）；画面 2048x768 约 1.57M 像素仍可原尺寸。 */
    public static final int MAX_DECODED_PIXELS = 2_000_000;
    public static final long MAX_DECODED_BYTES = (long) MAX_DECODED_PIXELS * 4L;

    private ThemeAssetPolicy() { }

    /**
     * 严格校验并解码 data:image/(webp|png|jpeg|jpg);base64。只允许标准 Base64 字母表与末尾填充，
     * 允许 ASCII/Unicode 空白被忽略；超长编码在解码前拒绝，解码结果再核对 1MB 上限。
     */
    public static byte[] decodeDataUri(String uri) {
        if (uri == null) throw new IllegalArgumentException("图片 Data URI 为空");
        String s = uri.trim();
        int comma = s.indexOf(',');
        if (comma < 0) throw new IllegalArgumentException("仅支持内嵌 data:image/...;base64 Data URI");
        String header = s.substring(0, comma).trim().toLowerCase(Locale.ROOT);
        if (!"data:image/webp;base64".equals(header) && !"data:image/png;base64".equals(header)
                && !"data:image/jpeg;base64".equals(header) && !"data:image/jpg;base64".equals(header)) {
            throw new IllegalArgumentException("仅支持 data:image/(webp|png|jpeg|jpg);base64 内嵌图片");
        }
        String payload = s.substring(comma + 1);
        StringBuilder clean = new StringBuilder(payload.length());
        for (int i = 0; i < payload.length(); i++) {
            char c = payload.charAt(i);
            if (!Character.isWhitespace(c)) clean.append(c);
        }
        int len = clean.length();
        if (len == 0) throw new IllegalArgumentException("图片 Base64 内容为空");
        if (len > MAX_BASE64_CHARS) throw new IllegalArgumentException("图片编码超过 1MB 资源上限");
        int pad = 0;
        while (pad < len && clean.charAt(len - 1 - pad) == '=') pad++;
        if (pad > 2) throw new IllegalArgumentException("图片 Base64 填充非法");
        int dataLen = len - pad;
        if (dataLen <= 0) throw new IllegalArgumentException("图片 Base64 内容为空");
        for (int i = 0; i < dataLen; i++) {
            char c = clean.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+' || c == '/';
            if (!ok) throw new IllegalArgumentException("图片 Base64 含非法字符");
        }
        if (pad > 0 && (len & 3) != 0) throw new IllegalArgumentException("图片 Base64 填充长度非法");
        int rem = len & 3;
        if (pad == 0 && rem == 1) throw new IllegalArgumentException("图片 Base64 长度非法");
        int add = pad > 0 ? 0 : (4 - rem) % 4;
        for (int i = 0; i < add; i++) clean.append('=');
        final byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(clean.toString());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("图片 Base64 解码失败");
        }
        if (bytes.length > MAX_ASSET_BYTES) throw new IllegalArgumentException("图片解码后超过 1MB 资源上限");
        return bytes;
    }

    /**
     * 根据源图宽高计算 2 的幂采样率，使宽、高均 ≤MAX_DECODED_SIDE 且总像素 ≤MAX_DECODED_PIXELS。
     * 非法/过大源尺寸或无法在 MAX_SAMPLE 内达到上限时抛 IllegalArgumentException。
     */
    public static int sampleSizeForDimensions(int width, int height) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("图片尺寸无效");
        if (width > MAX_SOURCE_SIDE || height > MAX_SOURCE_SIDE) {
            throw new IllegalArgumentException("图片源尺寸超过 " + MAX_SOURCE_SIDE + " 像素边长安全上限");
        }
        for (int sample = 1; sample <= MAX_SAMPLE; sample <<= 1) {
            long w = ((long) width + sample - 1L) / sample;
            long h = ((long) height + sample - 1L) / sample;
            if (w <= MAX_DECODED_SIDE && h <= MAX_DECODED_SIDE && w * h <= MAX_DECODED_PIXELS) return sample;
        }
        throw new IllegalArgumentException("图片过大，无法在安全采样上限内解码");
    }
}
