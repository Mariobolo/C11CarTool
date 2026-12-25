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
}
