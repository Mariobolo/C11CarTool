package com.c11.dvr.rec;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

/** [0.1.0-rc.10 SAF] DocumentsContract helpers for DVR recording into a user-selected SAF tree. */
public final class SafTarget {
    private SafTarget() { }

    public static Uri treeDocumentUri(Uri treeUri) {
        if (treeUri == null) return null;
        try {
            String id = DocumentsContract.getTreeDocumentId(treeUri);
            return DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
        } catch (Throwable t) { return null; }
    }

    public static Uri createDocument(Context ctx, Uri treeUri, String mime, String displayName) {
        try {
            Uri parent = treeDocumentUri(treeUri);
            if (parent == null) return null;
            return DocumentsContract.createDocument(ctx.getContentResolver(), parent, mime, displayName);
        } catch (Throwable t) { return null; }
    }

    public static Uri rename(Context ctx, Uri docUri, String displayName) {
        try { return DocumentsContract.renameDocument(ctx.getContentResolver(), docUri, displayName); }
        catch (Throwable t) { return null; }
    }

    public static boolean delete(Context ctx, Uri docUri) {
        try { return docUri != null && DocumentsContract.deleteDocument(ctx.getContentResolver(), docUri); }
        catch (Throwable t) { return false; }
    }

    public static boolean exists(Context ctx, Uri docUri) {
        if (docUri == null) return false;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(docUri, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null);
            return c != null && c.moveToFirst();
        } catch (Throwable t) { return false; }
        finally { if (c != null) try { c.close(); } catch (Throwable ignored) { } }
    }

    public static long size(Context ctx, Uri docUri) {
        if (docUri == null) return 0;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(docUri, new String[]{DocumentsContract.Document.COLUMN_SIZE}, null, null, null);
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Throwable ignored) { }
        finally { if (c != null) try { c.close(); } catch (Throwable ignored) { } }
        return 0;
    }

    public static ParcelFileDescriptor openRw(Context ctx, Uri docUri) {
        try { return ctx.getContentResolver().openFileDescriptor(docUri, "rw"); }
        catch (Throwable t) { return null; }
    }

    /** Probe by creating/deleting a tiny document; requires persisted write permission on tree. */
    public static boolean canWrite(Context ctx, Uri treeUri) {
        if (treeUri == null) return false;
        Uri probe = createDocument(ctx, treeUri, "application/octet-stream", ".c11_saf_probe_" + System.currentTimeMillis());
        if (probe == null) return false;
        delete(ctx, probe);
        return true;
    }

    /** 目录条目（SAF）。 */
    public static final class Item {
        public String name; public Uri uri; public long size; public long lastModified;
    }

    /** 列出 SAF tree 直接子文档（仅查询，不创建）。 */
    public static java.util.List<Item> listChildren(Context ctx, Uri treeUri) {
        java.util.List<Item> out = new java.util.ArrayList<Item>();
        if (ctx == null || treeUri == null) return out;
        Cursor c = null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri));
            c = ctx.getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null);
            if (c != null) while (c.moveToNext()) {
                Item it = new Item();
                String id = c.getString(0);
                it.name = c.getString(1);
                it.size = c.isNull(2) ? 0 : c.getLong(2);
                it.lastModified = c.isNull(3) ? 0 : c.getLong(3);
                it.uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                if (it.name != null) out.add(it);
            }
        } catch (Throwable ignored) { }
        finally { if (c != null) try { c.close(); } catch (Throwable ignored) { } }
        return out;
    }

    /** 成品 .mp4（排除 .mp4.tmp/.mp4.broken），按名称倒序（新→旧）。 */
    public static java.util.List<Item> listRecordings(Context ctx, Uri treeUri) {
        java.util.List<Item> all = listChildren(ctx, treeUri), out = new java.util.ArrayList<Item>();
        for (Item it : all) if (it.name != null && it.name.endsWith(".mp4")) out.add(it);
        java.util.Collections.sort(out, new java.util.Comparator<Item>() {
            @Override public int compare(Item a, Item b) { return (b.name == null ? "" : b.name).compareTo(a.name == null ? "" : a.name); }
        });
        return out;
    }

    public static Item findByName(Context ctx, Uri treeUri, String name) {
        if (name == null) return null;
        for (Item it : listChildren(ctx, treeUri)) if (name.equals(it.name)) return it;
        return null;
    }

    /** 诊断用：返回 SAF 目录直接子项名称+大小列表，便于定位 rename/delete 后实际文件名。 */
    public static String names(Context ctx, Uri treeUri) {
        StringBuilder sb = new StringBuilder();
        for (Item it : listChildren(ctx, treeUri)) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(it.name).append("(").append(it.size).append(")");
        }
        return sb.length() == 0 ? "<empty>" : sb.toString();
    }

    /** 清理超过 grace 的 .tmp/.broken 孤儿；不碰正在写的临时文件与成品 .mp4。 */
    public static int deleteOrphans(Context ctx, Uri treeUri, long graceMs) {
        int n = 0; long now = System.currentTimeMillis();
        for (Item it : listChildren(ctx, treeUri)) {
            if (it.name == null) continue;
            boolean orphan = it.name.endsWith(".mp4.tmp") || it.name.endsWith(".mp4.broken");
            if (!orphan) continue;
            if (it.lastModified > 0 && now - it.lastModified < graceMs) continue;
            if (delete(ctx, it.uri)) n++;
        }
        return n;
    }


    /** 查询 SAF tree 所在卷的可用字节（roots 查询；失败返回 -1）。 */
    public static long availableBytes(Context ctx, Uri treeUri) {
        if (ctx == null || treeUri == null) return -1;
        Cursor c = null;
        try {
            String treeId = DocumentsContract.getTreeDocumentId(treeUri);
            String authority = treeUri.getAuthority();
            if (authority == null) return -1;
            Uri roots = DocumentsContract.buildRootsUri(authority);
            c = ctx.getContentResolver().query(roots, new String[]{
                    DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_AVAILABLE_BYTES}, null, null, null);
            long fallback = -1;
            if (c != null) while (c.moveToNext()) {
                String rid = c.getString(0);
                long avail = c.isNull(1) ? -1 : c.getLong(1);
                if (avail < 0) continue;
                if (rid != null && treeId != null && (treeId.equals(rid) || treeId.startsWith(rid))) return avail;
                if (fallback < 0) fallback = avail;
            }
            return fallback;
        } catch (Throwable t) { return -1; }
        finally { if (c != null) try { c.close(); } catch (Throwable ignored) { } }
    }

    /**
     * SAF 配额清理：以“可用空间 + 本应用片段占用”近似卷总容量，按 quotaPercent 计算本应用上限；
     * 超限时从最旧 .mp4 开始删（不碰 .mp4.tmp/.broken/正在写段）。返回删除数量。
     */
    public static int trimToQuota(Context ctx, Uri treeUri, int quotaPercent, String protectName) {
        try {
            java.util.List<Item> recs = listRecordings(ctx, treeUri);
            if (recs.isEmpty()) return 0;
            long used = 0; for (Item it : recs) used += it.size;
            long avail = availableBytes(ctx, treeUri);
            if (avail < 0) return 0; // 无法获知容量时保守不删
            int q = Math.max(50, Math.min(90, quotaPercent));
            long keep = keepBytes(used, avail, q);
            if (keep < 0 || used <= keep) return 0; // 未超限（或无法获知容量/avail<0）保守不删
            // 最旧优先（名称按时间戳前缀；升序）
            java.util.Collections.sort(recs, new java.util.Comparator<Item>() {
                @Override public int compare(Item a, Item b) { return (a.name == null ? "" : a.name).compareTo(b.name == null ? "" : b.name); }
            });
            int deleted = 0;
            for (Item it : recs) {
                if (used <= keep) break;
                if (protectName != null && protectName.equals(it.name)) continue;
                if (delete(ctx, it.uri)) { used -= it.size; deleted++; }
            }
            return deleted;
        } catch (Throwable t) { return 0; }
    }

    /**
     * 纯配额判定：返回允许保留的本应用字节数 = total*q% 。total = 已用(used)+可用(avail)
     * 是本应用片段+卷上空闲的近似：删到 used <= total*q% 后同时留下 total*(1-q%) 的空闲，
     * q>=50 时即至少 50% 的近似总量，不会因 total 低估而过度删除。
     * 返回 -1 表示无法获知容量（avail<0），调用方应保守不删。
     */
    public static long keepBytes(long used, long avail, int quotaPercent) {
        if (avail < 0 || used < 0) return -1;
        long total = used + avail;
        int q = Math.max(50, Math.min(90, quotaPercent));
        return total * q / 100L;
    }

}
