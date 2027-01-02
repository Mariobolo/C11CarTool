package com.c11.dvr.rec;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 断电安全的 MP4 文件写入器（[v0.3.41] 借鉴成熟方案）。
 *
 * <h3>背景问题</h3>
 * QNX Hypervisor 架构下，熄火会"拔电式"切断 Android 供电，正在写入的
 * MP4 分片可能只写完 {@code mdat}（数据）而没写 {@code moov}（索引），
 * 导致整个文件无法播放。{@code moov} 只在 {@code MediaMuxer.stop()} 时
 * 才落盘，所以"写到一半断电"的损坏无法靠事后 fsync 挽救。
 *
 * <h3>方案（与参考实现一致）</h3>
 * <ol>
 *   <li>写文件用 {@code <name>.mp4.tmp} 临时名</li>
 *   <li>收尾成功（拿到 moov）后 rename 成 {@code <name>.mp4}</li>
 *   <li>收尾失败/被中断 → rename 成 {@code <name>.mp4.broken} 隔离，
 *       绝不冒充可播放的 .mp4</li>
 *   <li>空文件（&lt;阈值）直接删除</li>
 * </ol>
 *
 * <p>断电后残留的 .tmp/.broken 不进入 .mp4 列表，由
 * {@link #sweepOrphans(File)} 在下次启动时统一清理。</p>
 *
 * <h3>纯 Java，可 PC 自测</h3>
 * 本类不依赖 MediaCodec/Android，用普通 {@link FileOutputStream} 模拟，
 * 断电保护语义（tmp/rename/broken）可在桌面 JVM 上完整验证。
 */
public final class SafeMp4Writer {
    private static final String TAG = "SafeMp4Writer";

    /** 临时文件后缀 */
    public static final String SUFFIX_TMP = ".mp4.tmp";
    /** 损坏文件后缀 */
    public static final String SUFFIX_BROKEN = ".mp4.broken";
    /** 可播放成品后缀 */
    public static final String SUFFIX_MP4 = ".mp4";

    /** 小于该字节数的成品视为无效，直接删除（空文件/仅头） */
    public static final long MIN_VALID_BYTES = 1024L;

    /** 孤儿文件保留时长（毫秒）：超过才清理，避免误删"正在写"的临时文件 */
    public static final long ORPHAN_GRACE_MS = 10 * 60 * 1000L;

    private final File dir;
    private final String baseName;   // 不含 .mp4 后缀
    // [0.1.0-rc.10 SAF] 直写用户选择的 SAF tree（dir==null 时启用）；不写内部缓存
    private final Context ctx;
    private final Uri treeUri;
    private Uri tmpDoc;
    private Uri finalDoc;
    private ParcelFileDescriptor pfd;
    private File tmpFile;
    private FileOutputStream out;
    private long writtenBytes = 0;
    private boolean closed = false;
    /** [2026-12-16 A] 最近一次收尾真正落盘的文件（成品 .mp4 或隔离后的 .broken） */
    private File lastFinalFile = null;
    /** [2026-12-16 A] 最近一次收尾真正落盘的成品大小（字节）；非成品为 0 */
    private long lastFinalSize = 0;

    /**
     * 构造写入器。目标成品为 {@code dir/baseName.mp4}，
     * 实际先写 {@code dir/baseName.mp4.tmp}。
     *
     * @param dir      目标目录（必须已存在）
     * @param baseName 文件名（不含 .mp4，如 "20261209_083000_001"）
     */
    public SafeMp4Writer(File dir, String baseName) {
        this.dir = dir;
        this.baseName = baseName;
        this.ctx = null;
        this.treeUri = null;
    }

    /** [0.1.0-rc.10 SAF] 直接写入用户选择的 SAF tree（临时 Document → rename .mp4；失败隔离 .broken）。 */
    public SafeMp4Writer(Context ctx, Uri treeUri, String baseName) {
        this.dir = null;
        this.baseName = baseName;
        this.ctx = ctx == null ? null : ctx.getApplicationContext();
        this.treeUri = treeUri;
    }

    /** SAF 模式下给 MediaMuxer(FileDescriptor) 用的 fd；File 模式返回 null。 */
    public java.io.FileDescriptor tempFileDescriptor() {
        return pfd == null ? null : pfd.getFileDescriptor();
    }

    /** 目标成品文件（收尾成功后的最终路径） */
    public File targetFile() {
        return new File(dir, baseName + SUFFIX_MP4);
    }

    /** 打开临时文件准备写入 */
    public boolean open() {
        if (treeUri != null) {
            if (ctx == null) return false;
            // [0.1.0-rc.22 SAF-fix] 临时文档用 octet-stream：若用 video/mp4，部分 provider 会给
            // ".mp4.tmp" 再自动追加 ".mp4" 变成 ".mp4.tmp.mp4"，随后 rename/delete 的 docId 与实际文件不一致。
            // 成品仍是 .mp4；临时文件不应伪装成可播放视频 MIME。
            tmpDoc = SafTarget.createDocument(ctx, treeUri, "application/octet-stream", baseName + SUFFIX_TMP);
            if (tmpDoc == null) return false;
            pfd = SafTarget.openRw(ctx, tmpDoc);
            if (pfd == null) { SafTarget.delete(ctx, tmpDoc); tmpDoc = null; return false; }
            writtenBytes = 0; closed = false; return true;
        }
        tmpFile = new File(dir, baseName + SUFFIX_TMP);
        try {
            out = new FileOutputStream(tmpFile, false);
            writtenBytes = 0;
            closed = false;
            return true;
        } catch (IOException e) {
            out = null;
            return false;
        }
    }

    /** 写入一段字节（MP4 分片数据） */
    public boolean write(byte[] data, int off, int len) {
        if (out == null || closed) return false;
        try {
            out.write(data, off, len);
            writtenBytes += len;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 当前已写入字节数 */
    public long currentBytes() {
        return writtenBytes;
    }

    /** [2026-12-16 A] 最近一次收尾真正落盘的文件（可能是重名规避后的 _1 文件）；未落盘为 null */
    public File lastFinalFile() {
        return lastFinalFile;
    }

    /** [2026-12-16 A] 最近一次收尾真正落盘的成品字节数；失败/隔离为 0 */
    public long lastFinalSize() {
        return lastFinalSize;
    }

    /**
     * 收尾：正常结束时调 flush + 关闭流，然后 rename。
     *
     * <p>返回收尾结果。调用方（MediaMuxer 封装）应先 {@code muxer.stop()}
     * 拿到 moov 后再调本方法，把最终字节一次性写出。</p>
     *
     * @return true=成功产出 .mp4；false=已按 broken 隔离或删除
     */
    public boolean finalize(boolean contentValid) {
        if (treeUri != null) return finalizeSaf(contentValid);
        if (closed) return targetFile().exists();
        closed = true;
        // 先关流（冲刷缓冲）
        try {
            if (out != null) {
                out.flush();
                out.getFD().sync();   // 尽力 fsync；QNX 拔电可能仍丢，但无害
                out.close();
            }
        } catch (IOException ignored) {
            // 关流失败：文件可能不完整，走 broken 隔离
        } finally {
            out = null;
        }

        if (tmpFile == null || !tmpFile.exists()) {
            return false;
        }

        long size = tmpFile.length();

        // 1) 空文件/过小 → 直接删（无内容，谈不上损坏）
        if (size < MIN_VALID_BYTES) {
            tmpFile.delete();
            lastFinalFile = null;
            lastFinalSize = 0;
            return false;
        }

        // 2) 内容无效（如 muxer.stop() 失败、没拿到 moov）→ 隔离成 .broken
        if (!contentValid) {
            File broken = avoidCollision(new File(dir, baseName + SUFFIX_BROKEN));
            tmpFile.renameTo(broken);
            lastFinalFile = broken;
            lastFinalSize = 0;
            return false;
        }

        // 3) 正常 rename 成 .mp4
        File target = avoidCollision(targetFile());
        if (tmpFile.renameTo(target)) {
            lastFinalFile = target;
            lastFinalSize = target.length();
            return true;
        }

        // 4) rename 失败 → 隔离成 .broken（不冒充 mp4）
        File broken = avoidCollision(new File(dir, baseName + SUFFIX_BROKEN));
        tmpFile.renameTo(broken);
        lastFinalFile = broken;
        lastFinalSize = 0;
        return false;
    }

    /** SAF 收尾：关闭 PFD，按大小/内容有效性 rename 为 .mp4 或 .broken，失败删除/隔离，不冒充成品。 */
    private boolean finalizeSaf(boolean contentValid) {
        if (closed) return finalDoc != null && SafTarget.exists(ctx, finalDoc);
        closed = true;
        try { if (pfd != null) pfd.close(); } catch (Throwable ignored) { }
        pfd = null;
        if (tmpDoc == null) return false;
        long size = SafTarget.size(ctx, tmpDoc);
        if (size < MIN_VALID_BYTES) { SafTarget.delete(ctx, tmpDoc); tmpDoc = null; lastFinalFile = null; lastFinalSize = 0; return false; }
        if (!contentValid) {
            isolateSafBroken();
            return false;
        }
        String targetName = baseName + SUFFIX_MP4;
        Uri renamed = SafTarget.rename(ctx, tmpDoc, targetName);
        if (renamed == null) {
            // [0.1.0-rc.22 SAF-fix] 部分 ROM 的 renameDocument 实际成功但返回 null；
            // 以子目录实际文件名确认，避免把已落盘的成品误当失败再隔离（进而对失效 tmp URI 报 missing file）。
            SafTarget.Item found = SafTarget.findByName(ctx, treeUri, targetName);
            if (found != null && found.uri != null) renamed = found.uri;
        }
        if (renamed != null) {
            finalDoc = renamed; tmpDoc = null; lastFinalFile = null;
            lastFinalSize = SafTarget.size(ctx, finalDoc);
            Log.i(TAG, "finalizeSaf ok base=" + baseName + " size=" + lastFinalSize);
            return true;
        }
        // rename 失败 → 隔离 broken，绝不冒充 mp4
        Log.w(TAG, "finalizeSaf rename failed base=" + baseName + " valid=" + contentValid + " size=" + size
                + " children=[" + SafTarget.names(ctx, treeUri) + "]");
        isolateSafBroken();
        return false;
    }

    /** [QA] SAF 隔离为唯一 .broken 名；失败时删除 tmp，绝不泄漏或误报。 */
    private void isolateSafBroken() {
        if (tmpDoc == null) return;
        boolean ok = false;
        for (int i = 0; i < 32; i++) {
            String name = baseName + SUFFIX_BROKEN + (i == 0 ? "" : ("_" + i));
            boolean clash = false;
            for (SafTarget.Item it : SafTarget.listChildren(ctx, treeUri)) {
                if (name.equals(it.name)) { clash = true; break; }
            }
            if (clash) continue;
            Uri r = SafTarget.rename(ctx, tmpDoc, name);
            if (r != null || SafTarget.findByName(ctx, treeUri, name) != null) { ok = true; break; }
        }
        if (!ok) {
            Log.w(TAG, "isolateSafBroken failed base=" + baseName + " children=[" + SafTarget.names(ctx, treeUri) + "]");
            SafTarget.delete(ctx, tmpDoc);
        }
        tmpDoc = null; lastFinalFile = null; lastFinalSize = 0;
    }

    private void abortSaf() {
        if (closed) return;
        closed = true;
        try { if (pfd != null) pfd.close(); } catch (Throwable ignored) { }
        pfd = null;
        if (tmpDoc == null) return;
        long size = SafTarget.size(ctx, tmpDoc);
        if (size < MIN_VALID_BYTES) {
            SafTarget.delete(ctx, tmpDoc);
            tmpDoc = null; lastFinalFile = null; lastFinalSize = 0;
        } else {
            // [QA] 复用唯一名隔离：忽略 rename 失败/覆盖同名会丢失旧证据或留下无法清理的 tmp
            isolateSafBroken();
        }
    }

    /**
     * 异常路径收尾（断电/崩溃模拟）：直接把 .tmp 隔离成 .broken 或删除。
     * <p>与 {@link #finalize} 的区别：不做 fsync/rename 成功判定，
     * 只保证残留的 .tmp 不会留在磁盘上冒充成品。</p>
     */
    public void abort() {
        if (treeUri != null) { abortSaf(); return; }
        if (closed) return;
        closed = true;
        try {
            if (out != null) out.close();
        } catch (IOException ignored) {
        } finally {
            out = null;
        }
        if (tmpFile != null && tmpFile.exists()) {
            if (tmpFile.length() < MIN_VALID_BYTES) {
                tmpFile.delete();
                lastFinalFile = null;
                lastFinalSize = 0;
            } else {
                File broken = avoidCollision(new File(dir, baseName + SUFFIX_BROKEN));
                tmpFile.renameTo(broken);
                lastFinalFile = broken;
                lastFinalSize = 0;
            }
        }
    }

    /** 避免重名：若 target 已存在，追加 _1、_2 ... */
    private File avoidCollision(File target) {
        if (!target.exists()) return target;
        String name = target.getName();
        String stem;
        String ext;
        int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            stem = name.substring(0, dot);
            ext = name.substring(dot);
        } else {
            stem = name;
            ext = "";
        }
        int i = 1;
        File candidate;
        do {
            candidate = new File(dir, stem + "_" + i + ext);
            i++;
        } while (candidate.exists());
        return candidate;
    }

    // ══════════════════════════════════════════════════════════
    // 孤儿清扫
    // ══════════════════════════════════════════════════════════

    /**
     * 清扫目录下残留的孤儿临时文件（.tmp/.broken）。
     *
     * <p>只在「文件修改时间早于 grace 且当前无人持有」时删除，
     * 避免误删正在写入的临时文件。用于启动时 / 周期清理。</p>
     *
     * @param dir 录制目录
     * @return 被清理的文件列表（供日志/统计）
     */
    public static List<File> sweepOrphans(File dir) {
        List<File> removed = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return removed;
        File[] files = dir.listFiles();
        if (files == null) return removed;
        long now = System.currentTimeMillis();
        for (File f : files) {
            String name = f.getName();
            if (!name.endsWith(SUFFIX_TMP) && !name.endsWith(SUFFIX_BROKEN)) {
                continue;
            }
            // grace 内跳过（可能是正在写入的临时文件）
            if (now - f.lastModified() < ORPHAN_GRACE_MS) {
                continue;
            }
            if (f.delete()) {
                removed.add(f);
            }
        }
        return removed;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) throws Exception {
        File tmp = File.createTempFile("safemp4test", "");
        tmp.delete();
        tmp.mkdirs();

        try {
            // 1) 正常收尾：写够字节 → finalize(true) → 产出 .mp4
            SafeMp4Writer w1 = new SafeMp4Writer(tmp, "seg_normal");
            check("open", w1.open());
            byte[] buf = new byte[2048];
            w1.write(buf, 0, buf.length);
            check("字节数", w1.currentBytes() == 2048);
            check("finalize 成功", w1.finalize(true));
            check("产出 .mp4", new File(tmp, "seg_normal.mp4").exists());
            check("无 .tmp 残留", !new File(tmp, "seg_normal.mp4.tmp").exists());

            // 2) 空文件：finalize → 删除，不产出 mp4
            SafeMp4Writer w2 = new SafeMp4Writer(tmp, "seg_empty");
            w2.open();
            check("空文件 finalize 返回 false", !w2.finalize(true));
            check("空文件无 .mp4", !new File(tmp, "seg_empty.mp4").exists());
            check("空文件无 .tmp", !new File(tmp, "seg_empty.mp4.tmp").exists());

            // 3) 内容无效：写够字节但 contentValid=false → broken 隔离
            SafeMp4Writer w3 = new SafeMp4Writer(tmp, "seg_invalid");
            w3.open();
            w3.write(buf, 0, buf.length);
            check("无效内容 finalize false", !w3.finalize(false));
            check("无 .mp4", !new File(tmp, "seg_invalid.mp4").exists());
            check("有 .broken", new File(tmp, "seg_invalid.mp4.broken").exists());

            // 4) abort：异常中断 → 隔离成 broken
            SafeMp4Writer w4 = new SafeMp4Writer(tmp, "seg_abort");
            w4.open();
            w4.write(buf, 0, buf.length);
            w4.abort();
            check("abort 无 .tmp", !new File(tmp, "seg_abort.mp4.tmp").exists());
            check("abort 有 .broken", new File(tmp, "seg_abort.mp4.broken").exists());

            // 5) 孤儿清扫：造一个旧 .tmp → 应被清；新 .tmp → 应保留
            File oldTmp = new File(tmp, "seg_old.mp4.tmp");
            oldTmp.createNewFile();
            oldTmp.setLastModified(System.currentTimeMillis() - 11 * 60 * 1000L);
            File newTmp = new File(tmp, "seg_new.mp4.tmp");
            newTmp.createNewFile(); // 现在时间，grace 内
            List<File> swept = sweepOrphans(tmp);
            check("清扫删掉旧 .tmp", !oldTmp.exists());
            check("清扫保留新 .tmp", newTmp.exists());
            check("清扫数正确(含 broken)", swept.size() >= 1);

            // 清理新 .tmp（避免污染）
            newTmp.delete();

            System.out.println("★ SafeMp4Writer 断电保护自测全部通过");
        } finally {
            // 清理测试目录
            for (File f : tmp.listFiles()) f.delete();
            tmp.delete();
        }
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
