package com.c11.cartool.dashboard;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * 主题持久化写核心（纯 Java，可用真实临时目录做 JVM 集成测试）：
 * 安全 ID 派生文件名、3MB 上限、同名默认不覆盖、明确覆盖时同目录临时文件 + 原子替换、失败清理临时文件。
 */
public final class ThemeImportCore {
    public static final int MAX_THEME_BYTES = 3 * 1024 * 1024;

    public static final class SaveResult {
        public final boolean saved;
        public final boolean conflict;
        public final boolean replacedExisting;

        SaveResult(boolean saved, boolean conflict, boolean replacedExisting) {
            this.saved = saved;
            this.conflict = conflict;
            this.replacedExisting = replacedExisting;
        }
    }

    private ThemeImportCore() { }

    /**
     * 将已通过上层模型校验的 JSON 写入 themes 目录。overwrite=false 且目标存在时返回 conflict 且不动旧文件；
     * overwrite=true 时先写临时文件并 flush/sync，再原子替换目标。任何失败均清理临时文件。
     */
    public static SaveResult saveAtomically(File dir, String id, String json, boolean overwrite) throws Exception {
        if (dir == null) throw new IllegalArgumentException("themes 目录为空");
        if (!ThemeIdPolicy.isStoredId(id)) throw new IllegalArgumentException("主题 id 不合法或为保留 id");
        if (json == null || json.isEmpty()) throw new IllegalArgumentException("主题内容为空");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_THEME_BYTES) throw new IllegalArgumentException("主题超过 3MB 上限");
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) throw new IOException("无法创建 themes 目录");
        if (!dir.isDirectory()) throw new IOException("themes 路径不是目录");
        final File target = new File(dir, ThemeIdPolicy.fileNameFor(id));
        if (target.exists() && !overwrite) return new SaveResult(false, true, false);
        final boolean hadTarget = target.exists();
        final File tmp = new File(dir, "." + id + ".tmp");
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp, false);
            fos.write(bytes);
            fos.flush();
            try { fos.getFD().sync(); } catch (Throwable ignored) { /* 某些文件系统不支持 sync；内容已 flush */ }
            fos.close();
            fos = null;
            if (overwrite) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } else {
                try {
                    Files.move(tmp.toPath(), target.toPath());
                } catch (FileAlreadyExistsException race) {
                    try { tmp.delete(); } catch (Throwable ignored) { }
                    return new SaveResult(false, true, false);
                }
            }
            return new SaveResult(true, false, hadTarget);
        } catch (IOException e) {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (tmp.exists()) tmp.delete(); } catch (Throwable ignored) { }
            throw e;
        } catch (RuntimeException e) {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (tmp.exists()) tmp.delete(); } catch (Throwable ignored) { }
            throw e;
        }
    }
}
