package com.c11.dvr.rec;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 录制存储清理器（[2026-12-16 A]）—— 对应 OverDrive StorageManager 的裁剪策略，纯 Java 可自测。
 *
 * <h3>口径</h3>
 * <ul>
 *   <li>配额上限 {@code limit = totalBytes × quotaPercent / 100}，针对<b>录制目录成品总大小</b>
 *       （旧实现把整卷已用当分子、且只看进程内 history）。</li>
 *   <li>另设卷余量保护 {@code headroom = 256MB + 在录路数 × 单段估算字节}；
 *       整卷可用空间低于 headroom 也触发清理（写入中的临时文件也需要空间）。</li>
 * </ul>
 *
 * <h3>策略（照搬 OverDrive 思路）</h3>
 * <ul>
 *   <li><b>90% 唤醒门</b>：owned ≤ limit×0.9 且 avail ≥ headroom → 本次不做任何删除。</li>
 *   <li><b>bounded trim</b>：每次最多删 {@link #MAX_DELETES_PER_TICK} 个，按 lastModified 升序（最早优先）。</li>
 *   <li>目标：owned ≤ limit×0.8 且 avail ≥ headroom。</li>
 *   <li><b>保护</b>：正在写的成品（active names）不删；最近 5s 内修改的文件不删。</li>
 *   <li>删除成功才计入结果；File.delete 失败用 shell rm 兜底；同 stem 的 sidecar 一并清理。</li>
 *   <li>孤儿（.mp4.tmp/.mp4.broken/.json.tmp/.jpg.tmp/.srt.tmp）超过 10 分钟 grace 清理。</li>
 * </ul>
 */
public final class StorageJanitor {

    private static final String TAG = "StorageJanitor";

    /** 周期清理间隔（毫秒） */
    public static final long CLEANUP_INTERVAL_MS = 30_000L;
    /** 孤儿临时文件保留时长 */
    public static final long ORPHAN_GRACE_MS = 10 * 60 * 1000L;
    /** 最近修改的文件保护窗口 */
    public static final long RECENT_GRACE_MS = 5_000L;
    /** 每次 tick 最多删除的成品数（bounded trim）；外置卷清理时 4→8，保证余量告急时追得上产出 */
    public static final int MAX_DELETES_PER_TICK = 8;
    /** 卷可用空间最低余量 */
    public static final long VOLUME_HEADROOM_BYTES = 256L * 1024 * 1024;
    /** 唤醒门：超过上限的 90% 才动手 */
    public static final double WAKE_RATIO = 0.90;
    /** 清理目标：降到上限的 80% */
    public static final double TARGET_RATIO = 0.80;

    private static final String[] ORPHAN_SUFFIXES = {
            ".mp4.tmp", ".mp4.broken", ".json.tmp", ".jpg.tmp", ".srt.tmp"
    };
    private static final String[] SIDECAR_SUFFIXES = {
            ".json", ".srt", ".jpg", ".png", ".json.tmp", ".jpg.tmp", ".srt.tmp"
    };

    /** 目录内一个成品条目 */
    public static final class Entry {
        public final File file;
        public final String name;
        public final long sizeBytes;
        public final long lastModifiedMs;

        public Entry(File file, String name, long sizeBytes, long lastModifiedMs) {
            this.file = file;
            this.name = name;
            this.sizeBytes = sizeBytes;
            this.lastModifiedMs = lastModifiedMs;
        }
    }

    // ══════════════════════════════════════════════════════════
    // 纯逻辑：选择要删的成品（可单测）
    // ══════════════════════════════════════════════════════════

    /**
     * @param allMp4       目录内全部成品（.mp4）
     * @param limitBytes   配额上限（字节）
     * @param availBytes   当前整卷可用空间（字节）
     * @param headroomBytes 卷余量保护阈值
     * @param activeNames  正在写的成品名（保护）
     * @param nowMs        当前墙上时间（毫秒）
     * @param maxDeletes   本次最多删几个
     * @return 按删除顺序排列的候选（最早优先）；空表示无需清理
     */
    public static List<Entry> planTrim(List<Entry> allMp4, long limitBytes, long availBytes,
                                       long headroomBytes, Set<String> activeNames,
                                       long nowMs, int maxDeletes) {
        List<Entry> result = new ArrayList<Entry>();
        if (allMp4 == null || allMp4.isEmpty() || maxDeletes <= 0) return result;
        long owned = 0;
        for (Entry e : allMp4) owned += e.sizeBytes;

        long wakeAt = (long) (limitBytes * WAKE_RATIO);
        boolean volumeLow = availBytes < headroomBytes;
        if (owned <= wakeAt && !volumeLow) return result;

        long target = (long) (limitBytes * TARGET_RATIO);
        List<Entry> sorted = new ArrayList<Entry>(allMp4);
        Collections.sort(sorted, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                int c = Long.compare(a.lastModifiedMs, b.lastModifiedMs);
                if (c != 0) return c;
                return a.name.compareTo(b.name);
            }
        });

        Set<String> active = activeNames == null ? new HashSet<String>() : activeNames;
        long ownedAfter = owned;
        long availAfter = availBytes;
        for (Entry e : sorted) {
            if (result.size() >= maxDeletes) break;
            if (active.contains(e.name)) continue;
            if (nowMs - e.lastModifiedMs < RECENT_GRACE_MS) continue;
            result.add(e);
            ownedAfter -= e.sizeBytes;
            availAfter += e.sizeBytes;
            if (ownedAfter <= target && availAfter >= headroomBytes) break;
        }
        return result;
    }

    // ══════════════════════════════════════════════════════════
    // 实际执行
    // ══════════════════════════════════════════════════════════

    /** 扫描目录内全部成品 .mp4（排除 .mp4.tmp / .mp4.broken） */
    public static List<Entry> scanMp4(File dir) {
        List<Entry> out = new ArrayList<Entry>();
        if (dir == null || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile()) continue;
            String n = f.getName();
            if (!n.endsWith(SafeMp4Writer.SUFFIX_MP4)) continue;
            out.add(new Entry(f, n, f.length(), f.lastModified()));
        }
        return out;
    }

    /** 录制目录成品总大小 */
    public static long ownedBytes(File dir) {
        long sum = 0;
        for (Entry e : scanMp4(dir)) sum += e.sizeBytes;
        return sum;
    }

    /** 计算卷余量保护阈值：基础 256MB + 在录路数 × 单段估算 */
    public static long headroomFor(int activeCount) {
        return VOLUME_HEADROOM_BYTES + Math.max(0, activeCount) * RecordingConfig.segmentBytesDriving();
    }

    /**
     * 执行一次裁剪。
     * @return 真正删除成功的成品名列表
     */
    public List<String> tick(File dir, long totalBytes, long availBytes, int quotaPercent,
                             Set<String> activeNames, long nowMs) {
        int p = Math.max(RecordingQuotaManager.MIN_PERCENT,
                Math.min(RecordingQuotaManager.MAX_PERCENT, quotaPercent));
        long limit = totalBytes > 0 ? totalBytes * p / 100 : 0;
        // [2026-12-17] 卷余量保护与卷容量挂钩：外置卷目标余量 = StoragePolicy.freeTargetBytes
        // （约 5% 卷容量，512MB~2GB）；同时不低于原 headroom（256MB + 在录路数×单段估算）。
        List<String> deleted = new ArrayList<String>();
        if (dir == null || !dir.isDirectory()) return deleted;
        int activeCount = activeNames == null ? 0 : activeNames.size();
        long headroom = headroomFor(activeCount);
        long policyTarget = StoragePolicy.freeTargetBytes(totalBytes);
        if (policyTarget > headroom) headroom = policyTarget;
        List<Entry> all = scanMp4(dir);
        List<Entry> victims = planTrim(all, limit, availBytes, headroom,
                activeNames, nowMs, MAX_DELETES_PER_TICK);
        for (Entry e : victims) {
            if (deleteWithFallback(e.file)) {
                deleteSidecars(dir, e.name);
                deleted.add(e.name);
                Log.i(TAG, "配额清理删除 " + e.name + " (" + e.sizeBytes + "B, age="
                        + (nowMs - e.lastModifiedMs) + "ms)");
            } else {
                Log.w(TAG, "配额清理删除失败: " + e.name);
            }
        }
        return deleted;
    }

    /**
     * [2026-12-16 A] 指定上限字节数执行一次裁剪（生产路径按卷容量×比例算 limit；
     * 此重载供上机调试/验证配额删除路径，如 Intent extra quotaLimitMb）。
     */
    public List<String> tickWithLimit(File dir, long limitBytes, long availBytes,
                                      Set<String> activeNames, long nowMs) {
        List<String> deleted = new ArrayList<String>();
        if (dir == null || !dir.isDirectory()) return deleted;
        int activeCount = activeNames == null ? 0 : activeNames.size();
        long headroom = headroomFor(activeCount);
        List<Entry> all = scanMp4(dir);
        List<Entry> victims = planTrim(all, limitBytes, availBytes, headroom,
                activeNames, nowMs, MAX_DELETES_PER_TICK);
        for (Entry e : victims) {
            if (deleteWithFallback(e.file)) {
                deleteSidecars(dir, e.name);
                deleted.add(e.name);
                Log.i(TAG, "配额清理删除 " + e.name + " (" + e.sizeBytes + "B, age="
                        + (nowMs - e.lastModifiedMs) + "ms)");
            } else {
                Log.w(TAG, "配额清理删除失败: " + e.name);
            }
        }
        return deleted;
    }

    /** 清理超过 grace 的孤儿临时文件；返回被删文件名 */
    public List<String> sweepOrphans(File dir, long nowMs) {
        List<String> removed = new ArrayList<String>();
        if (dir == null || !dir.isDirectory()) return removed;
        File[] files = dir.listFiles();
        if (files == null) return removed;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (!hasAnySuffix(name, ORPHAN_SUFFIXES)) continue;
            if (nowMs - f.lastModified() < ORPHAN_GRACE_MS) continue;
            if (deleteWithFallback(f)) {
                removed.add(name);
                Log.i(TAG, "孤儿清扫删除 " + name);
            }
        }
        return removed;
    }

    /** 删除成品同名 sidecar（.json/.srt/.jpg 等） */
    private static void deleteSidecars(File dir, String mp4Name) {
        String stem = mp4Name.endsWith(".mp4")
                ? mp4Name.substring(0, mp4Name.length() - 4) : mp4Name;
        for (String suffix : SIDECAR_SUFFIXES) {
            File side = new File(dir, stem + suffix);
            if (side.exists()) deleteWithFallback(side);
        }
    }

    /** 先 File.delete()，失败再 shell rm 兜底 */
    public static boolean deleteWithFallback(File f) {
        if (f == null) return false;
        try {
            if (!f.exists()) return true;
            if (f.delete()) return true;
        } catch (Throwable ignored) { }
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"rm", "-f", f.getAbsolutePath()});
            p.waitFor();
        } catch (Throwable t) {
            Log.w(TAG, "shell rm 兜底失败: " + f.getName() + " " + t);
        }
        return !f.exists();
    }

    private static boolean hasAnySuffix(String name, String[] suffixes) {
        for (String s : suffixes) {
            if (name.endsWith(s)) return true;
        }
        return false;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测（纯 Java，仅需 JVM）
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) throws Exception {
        long MB = 1024L * 1024L;
        long GB = 1024L * MB;
        long now = 1_800_000_000_000L;
        File tmp = File.createTempFile("janitortest", "");
        tmp.delete();
        tmp.mkdirs();
        try {
            // 构造 10 个 180MB 的旧成品 + 1 个当前正在写的
            List<Entry> list = new ArrayList<Entry>();
            byte[] blob = new byte[2000];
            for (int i = 0; i < 10; i++) {
                File f = new File(tmp, "cam0_old" + i + ".mp4");
                java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                fo.write(blob); fo.close();
                f.setLastModified(now - (10 - i) * 60_000L);
                list.add(new Entry(f, f.getName(), 180 * MB, f.lastModified()));
            }
            File activeF = new File(tmp, "cam0_active.mp4");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(activeF);
            fo.write(blob); fo.close();
            activeF.setLastModified(now - 20 * 60_000L);
            list.add(new Entry(activeF, activeF.getName(), 180 * MB, activeF.lastModified()));

            Set<String> active = new HashSet<String>();
            active.add("cam0_active.mp4");

            // 1) 未到 90% 唤醒门：不删
            // limit=1GB → wakeAt=921.6MB；owned=11×180=1980MB 超了；换 limit=3GB: wake=2.76GB > 1980MB
            List<Entry> p1 = planTrim(list, 3 * GB, 10 * GB, 256 * MB, active, now, 4);
            check("90%门未到不删", p1.isEmpty());

            // 2) 超上限：最多删 4 个，最早优先，跳过 active
            // limit=1GB, target=0.8GB；owned=1980MB，available充足
            List<Entry> p2 = planTrim(list, 1 * GB, 10 * GB, 256 * MB, active, now, 4);
            check("bounded最多4个", p2.size() == 4);
            check("最早优先", p2.get(0).name.equals("cam0_old0.mp4"));
            for (Entry e : p2) check("不删active", !e.name.equals("cam0_active.mp4"));

            // 3) 最近 5s 修改的不删
            List<Entry> fresh = new ArrayList<Entry>();
            File nf = new File(tmp, "fresh.mp4");
            nf.createNewFile(); nf.setLastModified(now - 1000);
            fresh.add(new Entry(nf, nf.getName(), 900 * MB, nf.lastModified()));
            List<Entry> p3 = planTrim(fresh, 1 * GB, 10 * GB, 256 * MB, active, now, 4);
            check("最近5s文件不删", p3.isEmpty());

            // 4) 卷余量不足也触发：owned很小但 avail < headroom
            List<Entry> small = new ArrayList<Entry>();
            File sf = new File(tmp, "old.mp4");
            sf.createNewFile(); sf.setLastModified(now - 60_000);
            small.add(new Entry(sf, sf.getName(), 10 * MB, sf.lastModified()));
            List<Entry> p4 = planTrim(small, 100 * GB, 100 * MB, 256 * MB, active, now, 4);
            check("卷余量不足触发删除", p4.size() == 1);

            // 5) 实际 tick 删除 + sidecar 同删 + 孤儿清扫
            File sidecar = new File(tmp, "cam0_old0.json");
            sidecar.createNewFile();
            File orphan = new File(tmp, "cam0_dead.mp4.tmp");
            orphan.createNewFile();
            orphan.setLastModified(now - 20 * 60_000L);
            File orphanNew = new File(tmp, "cam0_new.mp4.tmp");
            orphanNew.createNewFile();
            orphanNew.setLastModified(now);
            StorageJanitor j = new StorageJanitor();
            long realNow = System.currentTimeMillis();
            // 旧成品按时间先后排好；fresh 保持在 5s 保护窗口内；孤儿一旧一新
            for (int i = 0; i < 10; i++) {
                new File(tmp, "cam0_old" + i + ".mp4").setLastModified(realNow - (10 - i) * 60_000L);
            }
            activeF.setLastModified(realNow - 20 * 60_000L);
            nf.setLastModified(realNow - 1000L);
            sf.setLastModified(realNow - 300_000L);
            sidecar.setLastModified(realNow - 20 * 60_000L);
            orphan.setLastModified(realNow - 20 * 60_000L);
            orphanNew.setLastModified(realNow);
            // 真实占用：11 个成品 × 2000B = 22,000B；limit=24,000×80%=19,200B，wakeAt=17,280B → 触发；
            // target=15,360B，删最早 4 个（−8000B）→ 14,000B ≤ target 且 avail 充足 → 停。
            List<String> del = j.tick(tmp, 24_000L, 10 * GB, 80, active, realNow);
            check("tick删到bounded", del.size() <= MAX_DELETES_PER_TICK && del.size() > 0);
            check("最早被真删", !new File(tmp, "cam0_old0.mp4").exists());
            check("sidecar同删", !sidecar.exists());
            check("active保留", activeF.exists());
            List<String> swept = j.sweepOrphans(tmp, realNow);
            check("旧孤儿被清", !orphan.exists());
            check("新孤儿保留", orphanNew.exists());

            // 清理
            for (File f : tmp.listFiles()) f.delete();
            System.out.println("★ StorageJanitor 自测全部通过");
        } finally {
            for (File f : tmp.listFiles()) f.delete();
            tmp.delete();
        }
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
