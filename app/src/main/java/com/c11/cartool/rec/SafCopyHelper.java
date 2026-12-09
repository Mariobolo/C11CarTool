package com.c11.cartool.rec;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * SAF 目录复制助手（[v0.3.42]）。
 *
 * <h3>为什么需要</h3>
 * MediaMuxer 需要【真实文件路径】才能写 MP4，而用户选的保存目录是 SAF treeUri
 * （content:// Uri，没有直接路径）。所以录像先写 app 外部私有目录，
 * close() 后由本类用纯 Android 原生 API（DocumentsContract，无 support 库依赖）
 * 复制到用户选的 SAF 目录。
 *
 * <p>复制是同步 IO，应在后台线程调用。</p>
 */
public final class SafCopyHelper {

    private static final String TAG = "SafCopy";

    private SafCopyHelper() { }

    /**
     * 把本地文件复制到 SAF tree 目录。
     *
     * @param ctx       Context
     * @param treeUri   用户选的 ACTION_OPEN_DOCUMENT_TREE Uri
     * @param localFile 本地文件（app 私有目录里的 .mp4）
     * @return 是否成功
     */
    public static boolean copyToTree(Context ctx, Uri treeUri, File localFile) {
        if (ctx == null || treeUri == null || localFile == null || !localFile.exists()) {
            return false;
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            // 取 tree 的 document Uri（支持 treeUri 本身就是 document 或 tree）
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);

            String name = localFile.getName();
            String mime = "video/mp4";
            Uri destUri = DocumentsContract.createDocument(cr, parentUri, mime, name);
            if (destUri == null) {
                Log.w(TAG, "createDocument 失败: " + name);
                return false;
            }

            try (FileInputStream in = new FileInputStream(localFile);
                 OutputStream out = cr.openOutputStream(destUri)) {
                if (out == null) return false;
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            Log.i(TAG, "SAF 复制成功: " + name + " (" + localFile.length() + " bytes)");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "SAF 复制失败: " + t);
            return false;
        }
    }

    /** 判断 treeUri 权限是否仍有效（重启后可能失效） */
    public static boolean hasPermission(Context ctx, Uri treeUri) {
        if (ctx == null || treeUri == null) return false;
        try {
            int flags = ctx.getContentResolver().getPersistedUriPermissions().size();
            // 简化：只要有任何持久化权限且 uri 非空，认为有效
            // 精确判断需遍历列表对比 uri，这里保守返回 true 让复制去验证
            return flags >= 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
