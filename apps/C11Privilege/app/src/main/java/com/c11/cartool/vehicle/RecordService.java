package com.c11.cartool.vehicle;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 录像生命周期服务（[v0.2.0]）—— 底座统一提供，应用只消费。
 *
 * <h2>解决什么问题</h2>
 * <p>录像应用需要：自动删旧、标记重要不删、存储水位判断。
 * 这些逻辑如果放在应用里，每个应用各写一套；
 * 放底座统一管理，应用只管"录"，不管"删"。</p>
 *
 * <h2>核心概念</h2>
 * <ul>
 *   <li><b>普通片段</b>：可被自动删除（FIFO）</li>
 *   <li><b>重要片段</b>：标记后永不自动删除，需手动清理</li>
 *   <li><b>水位</b>：占用百分比 = 已用 / 上限</li>
 * </ul>
 *
 * <h2>存储策略</h2>
 * <pre>
 *   水位 &lt; 高水位(默认90%)  → 正常录制
 *   水位 ≥ 高水位            → 删除最早的普通片段
 *   普通片段删完仍不够       → 通知应用停止录制
 * </pre>
 */
public final class RecordService {

    private static final String TAG = "RecordSvc";

    /** 录像目录（应用可自定义，默认 /sdcard/C11Dvr） */
    public static final String DEFAULT_DIR = "/sdcard/C11Dvr";

    /** 默认高水位（百分比） */
    public static final int DEFAULT_HIGH_WATER = 90;
    /** 默认低水位（删到多少为止） */
    public static final int DEFAULT_LOW_WATER = 80;

    private static volatile String dir = DEFAULT_DIR;
    private static volatile int highWater = DEFAULT_HIGH_WATER;
    private static volatile int lowWater = DEFAULT_LOW_WATER;

    private RecordService() { }

    /** 片段信息 */
    public static final class Clip {
        public String path;
        public String name;
        public long size;
        public long modified;
        public boolean important;

        public String toJson() {
            return "{\"name\":\"" + esc(name) + "\""
                    + ",\"size\":" + size
                    + ",\"modified\":" + modified
                    + ",\"important\":" + important + "}";
        }
    }

    // ══════════════════════════════════════════════════════
    // 配置
    // ══════════════════════════════════════════════════════

    public static void setDir(String d) {
        if (d != null && !d.isEmpty()) {
            try {
                String c = new File(d).getCanonicalPath();
                // /api/record 的 dir 是外部输入：仅允许共享存储根下的目录，禁止逃逸到应用私有/系统目录。
                if (!(c.startsWith("/sdcard/") || c.startsWith("/storage/emulated/0/"))) {
                    Log.w(TAG, "拒绝设置录像目录（不在共享存储）: " + c);
                    return;
                }
                dir = c;
                Log.i(TAG, "录像目录 -> " + dir);
            } catch (Throwable t) {
                Log.w(TAG, "录像目录非法: " + t);
            }
        }
    }

    public static String dir() { return dir; }

    public static void setWater(int high, int low) {
        if (high >= 50 && high <= 99) highWater = high;
        if (low >= 30 && low < highWater) lowWater = low;
    }

    public static int highWater() { return highWater; }
    public static int lowWater() { return lowWater; }

    // ══════════════════════════════════════════════════════
    // 片段管理
    // ══════════════════════════════════════════════════════

    /** 列出所有片段（按修改时间升序，最早的在前）。 */
    public static List<Clip> list() {
        List<Clip> out = new ArrayList<>();
        try {
            File d = new File(dir);
            if (!d.exists() || !d.isDirectory()) return out;
            File[] files = d.listFiles();
            if (files == null) return out;
            for (File f : files) {
                String n = f.getName().toLowerCase();
                if (!f.isFile()) continue;
                if (!n.endsWith(".mp4") && !n.endsWith(".ts")) continue;
                Clip c = new Clip();
                c.path = f.getAbsolutePath();
                c.name = f.getName();
                c.size = f.length();
                c.modified = f.lastModified();
                c.important = isImportant(f);
                out.add(c);
            }
            Collections.sort(out, (a, b) -> Long.compare(a.modified, b.modified));
        } catch (Throwable t) {
            Log.w(TAG, "list 失败: " + t);
        }
        return out;
    }

    /**
     * 标记重要（永不自动删除）。
     *
     * <p>实现：在片段同目录创建同名 {@code .keep} 文件作为标记，
     * 不改文件名（避免影响播放）。</p>
     */
    public static boolean markImportant(String clipName, boolean important) {
        try {
            File f = resolveClip(clipName);
            if (f == null) return false;
            File keep = new File(f.getParentFile(), f.getName() + ".keep").getCanonicalFile();
            if (!f.getParentFile().equals(keep.getParentFile())) return false;
            if (important) {
                if (!keep.exists()) keep.createNewFile();
            } else {
                if (keep.exists()) keep.delete();
            }
            Log.i(TAG, (important ? "标记重要: " : "取消标记: ") + f.getName());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "标记失败: " + t);
            return false;
        }
    }

    /** 判断是否重要（有 .keep 文件）。 */
    private static boolean isImportant(File clip) {
        File keep = new File(clip.getParentFile(), clip.getName() + ".keep");
        return keep.exists();
    }

    /** 删除片段（重要片段默认不删，除非 force）。 */
    public static boolean delete(String clipName, boolean force) {
        try {
            File f = resolveClip(clipName);
            if (f == null) return false;
            if (!force && isImportant(f)) {
                Log.w(TAG, "拒绝删除重要片段: " + f.getName());
                return false;
            }
            boolean ok = f.delete();
            // 顺带删标记文件
            File keep = new File(f.getParentFile(), f.getName() + ".keep").getCanonicalFile();
            if (f.getParentFile().equals(keep.getParentFile()) && keep.exists()) keep.delete();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把外部传入的片段名限定为录像目录内已存在的普通 .mp4/.ts 文件：
     * 拒绝路径分隔符、..、空字节、非白名单后缀，并用 canonical 路径确认父目录就是录像根目录。
     */
    private static File resolveClip(String clipName) {
        try {
            if (clipName == null || clipName.isEmpty()) return null;
            if (clipName.indexOf('/') >= 0 || clipName.indexOf('\\') >= 0
                    || clipName.indexOf('\0') >= 0 || clipName.contains("..")) return null;
            String lower = clipName.toLowerCase(Locale.US);
            if (!lower.endsWith(".mp4") && !lower.endsWith(".ts")) return null;
            File base = new File(dir).getCanonicalFile();
            File f = new File(base, clipName).getCanonicalFile();
            if (!base.equals(f.getParentFile())) return null;
            if (!f.exists() || !f.isFile()) return null;
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    // ══════════════════════════════════════════════════════
    // 存储水位与自动清理
    // ══════════════════════════════════════════════════════

    /** 存储用量信息 */
    public static final class Usage {
        public long total = 0;      // 存储总容量
        public long free = 0;       // 剩余
        public long usedByUs = 0;   // 我们的录像占用
        public int percent = 0;     // 我们的占用 / 上限 百分比
        public int clipCount = 0;
        public int importantCount = 0;

        public String toJson() {
            return "{\"success\":true"
                    + ",\"dir\":\"" + esc(RecordService.dir()) + "\""
                    + ",\"total\":" + total
                    + ",\"free\":" + free
                    + ",\"usedByUs\":" + usedByUs
                    + ",\"percent\":" + percent
                    + ",\"highWater\":" + highWater
                    + ",\"lowWater\":" + lowWater
                    + ",\"clipCount\":" + clipCount
                    + ",\"importantCount\":" + importantCount + "}";
        }
    }

    /** 读取当前用量。 */
    public static Usage usage() {
        Usage u = new Usage();
        try {
            File d = new File(dir);
            if (d.exists()) {
                u.total = d.getTotalSpace();
                u.free = d.getUsableSpace();
            }
            List<Clip> clips = list();
            u.clipCount = clips.size();
            for (Clip c : clips) {
                u.usedByUs += c.size;
                if (c.important) u.importantCount++;
            }
            // 百分比 = 我们占用 / 存储总容量
            if (u.total > 0) {
                u.percent = (int) (u.usedByUs * 100L / u.total);
            }
        } catch (Throwable t) {
            Log.w(TAG, "usage 失败: " + t);
        }
        return u;
    }

    /**
     * 自动清理：删到低水位为止，只删普通片段。
     *
     * @return 删除的片段数
     */
    public static int autoClean() {
        Usage u = usage();
        if (u.percent < highWater) return 0;

        Log.i(TAG, "触发清理: 当前 " + u.percent + "% ≥ 高水位 " + highWater + "%");
        List<Clip> clips = list();
        int deleted = 0;
        long target = u.total * lowWater / 100L;   // 目标占用

        for (Clip c : clips) {
            if (u.usedByUs <= target) break;
            if (c.important) continue;              // 跳过重要片段
            if (delete(c.name, false)) {
                u.usedByUs -= c.size;
                deleted++;
            }
        }
        Log.i(TAG, "清理完成，删除 " + deleted + " 个片段，剩余 "
                + (u.usedByUs * 100L / Math.max(1, u.total)) + "%");
        return deleted;
    }

    /**
     * 是否可以继续录制。
     *
     * @return true = 可以，false = 需要停止（普通片段已删完仍不足）
     */
    public static boolean canContinue() {
        Usage u = usage();
        if (u.percent < highWater) return true;
        int deleted = autoClean();
        Usage u2 = usage();
        boolean ok = u2.percent < highWater;
        if (!ok) {
            Log.w(TAG, "存储不足，建议停止录制（普通片段已清空，重要片段 "
                    + u2.importantCount + " 个）");
        }
        return ok;
    }

    /** 完整状态 JSON（含片段列表）。 */
    public static String toJson(int maxClips) {
        Usage u = usage();
        List<Clip> clips = list();
        int n = Math.min(maxClips, clips.size());

        StringBuilder sb = new StringBuilder(u.toJson());
        // 去掉尾部 } 追加 clips
        sb.setLength(sb.length() - 1);
        sb.append(",\"clips\":[");
        // 最新的在前（便于 UI 展示）
        for (int i = 0; i < n; i++) {
            Clip c = clips.get(clips.size() - 1 - i);
            if (i > 0) sb.append(",");
            sb.append(c.toJson());
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\"", "\\\"");
    }
}
