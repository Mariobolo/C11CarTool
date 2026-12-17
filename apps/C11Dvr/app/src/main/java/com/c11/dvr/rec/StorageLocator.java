package com.c11.dvr.rec;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * [2026-12-17 存储安全修复] 外置存储定位器 —— 只选“外置、可移除、非 emulated 内部共享卷”的目录。
 *
 * <p>为什么不能写内部：车机 /data 是 system_server、所有 App、数据库、日志共用的同一块
 * 共享分区；录像每小时 ~8.5GB，写满会拖垮整机。因此本类的硬规则：
 * <ul>
 *   <li>永远不返回 /storage/emulated/0（内部共享存储）下的目录；</li>
 *   <li>找不到可用外置卷时返回 usable=false，由服务拒绝录制（绝不静默回退内部）；</li>
 *   <li>只写各卷上本 App 专属目录 {@code Android/data/<pkg>/files/recordings}，
 *       不删/不动外置卷上其它任何文件。</li>
 * </ul>
 *
 * <p>探测三种来源并相互印证：{@link Context#getExternalFilesDirs(String)}
 * （系统为每个已挂载卷创建的 App 专属外置目录）、{@link StorageManager#getStorageVolumes()}
 * 列出的可移除卷、以及 /storage 下可见的非 emulated 挂载点。结果写日志便于上机诊断。</p>
 */
public final class StorageLocator {

    private static final String TAG = "StorageLocator";
    public static final String RECORDINGS = "recordings";

    private StorageLocator() { }

    /** 一个候选目录 */
    public static final class Candidate {
        public final File dir;
        public final String source;
        public final boolean writable;
        public final long totalBytes;
        public final long availBytes;
        public final String note;

        Candidate(File dir, String source, boolean writable, long totalBytes, long availBytes, String note) {
            this.dir = dir;
            this.source = source;
            this.writable = writable;
            this.totalBytes = totalBytes;
            this.availBytes = availBytes;
            this.note = note == null ? "" : note;
        }
    }

    /** 一次探测的完整结果 */
    public static final class Report {
        /** 是否找到可写的外置卷目录 */
        public final boolean found;
        /** 是否可立即开始录制（找到 + 当前剩余空间 ≥ 目标余量） */
        public final boolean usable;
        /** 选中的录像目录；不可用时为 null */
        public final File dir;
        public final long totalBytes;
        public final long availBytes;
        public final String source;
        /** 不可用原因（给 UI/日志） */
        public final String reason;
        /** 多行诊断（日志） */
        public final String diag;
        public final List<Candidate> candidates;

        Report(boolean found, boolean usable, File dir, long totalBytes, long availBytes,
               String source, String reason, String diag, List<Candidate> candidates) {
            this.found = found;
            this.usable = usable;
            this.dir = dir;
            this.totalBytes = totalBytes;
            this.availBytes = availBytes;
            this.source = source == null ? "" : source;
            this.reason = reason == null ? "" : reason;
            this.diag = diag == null ? "" : diag;
            this.candidates = candidates;
        }
    }

    public static Report probe(Context ctx) {
        List<String> lines = new ArrayList<String>();
        List<Candidate> candidates = new ArrayList<Candidate>();
        HashSet<String> seen = new HashSet<String>();
        String pkg = ctx.getPackageName();
        File primary = null;
        try { primary = ctx.getExternalFilesDir(null); } catch (Throwable ignored) { }
        String primaryPath = primary != null ? primary.getAbsolutePath() : "/storage/emulated/0";
        lines.add("primaryInternal(ignored)=" + primaryPath);

        // ── 1) App 专属外置目录（Android 9：每个已挂载公共卷都会有一个） ──
        File[] appDirs = null;
        try {
            appDirs = ctx.getExternalFilesDirs(null);
        } catch (Throwable t) {
            lines.add("getExternalFilesDirs error: " + t);
        }
        if (appDirs != null) {
            for (File base : appDirs) {
                if (base == null) continue;
                String bp = base.getAbsolutePath();
                boolean isInternal = bp.startsWith("/storage/emulated/") || bp.equals(primaryPath);
                boolean emulated = false;
                boolean removable = false;
                try { emulated = Environment.isExternalStorageEmulated(base); } catch (Throwable ignored) { }
                try { removable = Environment.isExternalStorageRemovable(base); } catch (Throwable ignored) { }
                if (isInternal || emulated) {
                    lines.add("appFilesDir[internal/skip] " + bp + " emulated=" + emulated + " removable=" + removable);
                    continue;
                }
                File rec = new File(base, RECORDINGS);
                if (!seen.add(rec.getAbsolutePath())) continue;
                candidates.add(checkDir(rec, "appFilesDir(" + removable + ")", lines));
            }
        } else {
            lines.add("getExternalFilesDirs -> null");
        }

        // ── 2) StorageManager 可移除卷 + 3) /storage 下挂载点兜底 ──
        try {
            StorageManager sm = (StorageManager) ctx.getSystemService(Context.STORAGE_SERVICE);
            if (sm != null) {
                List<StorageVolume> vols = sm.getStorageVolumes();
                for (StorageVolume v : vols) {
                    String desc = "";
                    String uuid = "";
                    String state = "";
                    boolean isPrimary = false;
                    boolean removable = false;
                    try { desc = String.valueOf(v.getDescription(ctx)); } catch (Throwable ignored) { }
                    try { uuid = String.valueOf(v.getUuid()); } catch (Throwable ignored) { }
                    try { state = String.valueOf(v.getState()); } catch (Throwable ignored) { }
                    try { isPrimary = v.isPrimary(); } catch (Throwable ignored) { }
                    try { removable = v.isRemovable(); } catch (Throwable ignored) { }
                    lines.add("volume desc=" + desc + " uuid=" + uuid + " state=" + state
                            + " primary=" + isPrimary + " removable=" + removable);
                    if (!isPrimary && removable && "mounted".equals(state)
                            && uuid != null && !uuid.isEmpty() && !"null".equals(uuid)) {
                        String[] roots = { "/storage/" + uuid };
                        for (String root : roots) {
                            File base = new File(root, "Android/data/" + pkg + "/files");
                            File rec = new File(base, RECORDINGS);
                            if (!seen.add(rec.getAbsolutePath())) continue;
                            if (!new File(root).exists()) {
                                lines.add("volumePath[absent] " + root);
                                continue;
                            }
                            candidates.add(checkDir(rec, "volume(" + uuid + ")", lines));
                        }
                    }
                }
            }
        } catch (Throwable t) {
            lines.add("StorageManager error: " + t);
        }
        // USB Host 设备列表（诊断用；有 U 盘接入时这里应出现 UsbDevice，再经 vold 挂成 public 卷）
        try {
            UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (um != null) {
                HashMap<String, UsbDevice> devs = um.getDeviceList();
                lines.add("usbDevices=" + (devs == null ? 0 : devs.size()));
                if (devs != null) {
                    for (UsbDevice d : devs.values()) {
                        lines.add("usbDevice name=" + d.getDeviceName() + " vendor=" + d.getVendorId()
                                + " product=" + d.getProductId() + " class=" + d.getDeviceClass());
                    }
                }
            }
        } catch (Throwable t) {
            lines.add("UsbManager error: " + t);
        }
        try {
            File[] mounts = new File("/storage").listFiles();
            if (mounts != null) {
                for (File m : mounts) {
                    if (m == null || !m.isDirectory()) continue;
                    String n = m.getName();
                    if ("emulated".equals(n) || "self".equals(n) || "sdcard".equals(n) || "usb".equals(n)) continue;
                    if (n.startsWith(".")) continue;
                    File rec = new File(m, "Android/data/" + pkg + "/files/" + RECORDINGS);
                    if (!seen.add(rec.getAbsolutePath())) continue;
                    candidates.add(checkDir(rec, "storageMount(" + n + ")", lines));
                }
            }
        } catch (Throwable t) {
            lines.add("/storage scan error: " + t);
        }

        // ── 选第一个可写外置候选 ──
        Candidate chosen = null;
        for (Candidate c : candidates) {
            if (c.writable && c.totalBytes > 0 && chosen == null) chosen = c;
        }
        String diag = joinLines(lines);
        if (chosen == null) {
            StringBuilder reason = new StringBuilder("未检测到可用的外置存储（U盘/SD）");
            if (candidates.isEmpty()) reason.append("：系统没有暴露任何外置卷目录");
            else reason.append("：").append(candidates.size()).append(" 个候选均不可写");
            return new Report(false, false, null, 0, 0, "", reason.toString(), diag, candidates);
        }
        boolean spaceOk = StoragePolicy.canStart(chosen.totalBytes, chosen.availBytes);
        String reason = "";
        if (!spaceOk) {
            reason = "外置存储剩余空间不足（可用 " + StoragePolicy.fmtBytes(chosen.availBytes)
                    + "，开始录制至少需要 " + StoragePolicy.fmtBytes(
                    StoragePolicy.freeTargetBytes(chosen.totalBytes)) + "）";
        }
        return new Report(true, spaceOk, chosen.dir, chosen.totalBytes, chosen.availBytes,
                chosen.source, reason, diag, candidates);
    }

    /** 检查一个候选目录：mkdirs → canWrite → 实际创建/删除探测文件 → StatFs */
    private static Candidate checkDir(File rec, String source, List<String> lines) {
        String note = "";
        boolean ok = false;
        long total = 0, avail = 0;
        try {
            if (!rec.exists() && !rec.mkdirs()) {
                note = "mkdirs failed";
            } else if (!rec.isDirectory() || !rec.canWrite()) {
                note = "not writable";
            } else {
                File probe = new File(rec, ".c11_store_probe_" + System.currentTimeMillis());
                try {
                    if (!probe.createNewFile()) {
                        note = "create test failed";
                    } else {
                        probe.delete();
                        ok = true;
                    }
                } catch (Throwable t) {
                    note = "write test error: " + t;
                    try { probe.delete(); } catch (Throwable ignored) { }
                }
            }
            if (ok) {
                long[] s = stat(rec);
                if (s != null) { total = s[0]; avail = s[1]; }
                else { ok = false; note = "stat failed"; }
            }
        } catch (Throwable t) {
            note = "error: " + t;
        }
        lines.add("candidate[" + source + "] " + rec.getAbsolutePath() + " -> "
                + (ok ? "WRITABLE total=" + total + " avail=" + avail : "SKIP(" + note + ")"));
        return new Candidate(rec, source, ok, total, avail, note);
    }

    /** @return {totalBytes, availBytes}；失败 null */
    public static long[] stat(File dir) {
        if (dir == null) return null;
        try {
            StatFs sf = new StatFs(dir.getAbsolutePath());
            return new long[]{ sf.getBlockCountLong() * sf.getBlockSizeLong(),
                    sf.getAvailableBlocksLong() * sf.getBlockSizeLong() };
        } catch (Throwable t) {
            return null;
        }
    }

    public static String fmtBytes(long b) { return StoragePolicy.fmtBytes(b); }

    /** 给 UI 的简短状态：路径 + 可用/总量 */
    public static String uiText(Context ctx, Report r) {
        if (r == null) return "";
        if (r.dir != null) {
            return r.dir.getAbsolutePath() + "\n可用 " + fmtBytes(r.availBytes) + " / 共 " + fmtBytes(r.totalBytes)
                    + "（" + r.source + "）";
        }
        return r.reason;
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(lines.get(i));
        }
        return sb.toString();
    }
}
