package com.c11.cartool.util;

import android.content.Context;

import com.c11.cartool.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 二进制文件上传处理（[v0.3.35]）。
 *
 * <p>专用于 WebServer 的 multipart/form-data 上传。与 WebServer 的文本请求不同，
 * 上传必须直接从 InputStream 读字节，不能经过 BufferedReader（会破坏二进制）。</p>
 */
public final class FileUploadHandler {

    private static final String TAG = "Upload";

    /** 上传结果 */
    public static final class Result {
        public boolean ok;
        public String message = "";
        public String savedPath = "";
        public String fileName = "";
        public UploadFileUtil.Kind kind = UploadFileUtil.Kind.UNKNOWN;

        public static Result fail(String msg) {
            Result r = new Result();
            r.ok = false;
            r.message = msg;
            return r;
        }
        public static Result success(String path, String name, UploadFileUtil.Kind kind) {
            Result r = new Result();
            r.ok = true;
            r.savedPath = path;
            r.fileName = name;
            r.kind = kind;
            r.message = "上传成功";
            return r;
        }
    }

    /**
     * 处理 multipart 上传。
     *
     * @param in         请求体输入流（二进制，位置在 header 之后）
     * @param boundary   multipart 边界（从 Content-Type 解析）
     * @param type       上传类型 apk/config/wallpaper
     * @param contentLen Content-Length（用于体积校验）
     * @param ctx        Context
     */
    public static Result handle(InputStream in, String boundary, String type,
                                long contentLen, Context ctx) {
        // 1) 体积校验
        if (contentLen <= 0) return Result.fail("空请求体");
        if (contentLen > UploadFileUtil.MAX_UPLOAD_BYTES) {
            return Result.fail("文件过大（上限 200MB）");
        }

        UploadFileUtil.Kind kind = UploadFileUtil.kindOf(type);
        if (kind == UploadFileUtil.Kind.UNKNOWN) {
            return Result.fail("未知上传类型");
        }

        try {
            // 2) [v0.3.35] 读取完整 body，用 MultipartParser 提取（正确切掉尾部 boundary）
            byte[] body = new byte[(int) contentLen];
            int got = 0;
            while (got < body.length) {
                int n = in.read(body, got, body.length - got);
                if (n < 0) break;
                got += n;
            }
            if (got < body.length) return Result.fail("请求体不完整");

            MultipartParser.Part part = MultipartParser.extract(body, boundary);
            if (part == null) return Result.fail("未找到有效的文件数据");

            String rawName = part.filename;
            String name = UploadFileUtil.safeName(rawName);
            byte[] data = part.data;

            // 3) 类型校验
            if (kind == UploadFileUtil.Kind.APK) {
                if (!UploadFileUtil.looksLikeApkName(name)) {
                    return Result.fail("不是有效的安装包文件名");
                }
                if (data.length < 4 || data[0] != 0x50 || data[1] != 0x4B
                        || data[2] != 0x03 || data[3] != 0x04) {
                    return Result.fail("安装包内容无效（非 ZIP/APK 格式）");
                }
            } else if (kind == UploadFileUtil.Kind.CONFIG) {
                if (!UploadFileUtil.isConfigName(name)) return Result.fail("配置文件类型不支持");
            } else if (kind == UploadFileUtil.Kind.WALLPAPER) {
                if (!UploadFileUtil.isWallpaperName(name)) return Result.fail("壁纸类型不支持");
            }

            // 4) 保存到 filesDir/uploads/<type>/
            File dir = new File(ctx.getFilesDir(), "uploads/" + type);
            if (!dir.exists() && !dir.mkdirs()) {
                return Result.fail("无法创建上传目录");
            }
            File out = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(data);
            fos.close();

            Logger.info(TAG, "上传成功: " + name + " (" + data.length + "B)");
            return Result.success(out.getAbsolutePath(), name, kind);
        } catch (Throwable t) {
            Logger.warn(TAG, "上传失败: " + t);
            return Result.fail("上传失败: " + t.getMessage());
        }
    }

    private FileUploadHandler() { }
}
