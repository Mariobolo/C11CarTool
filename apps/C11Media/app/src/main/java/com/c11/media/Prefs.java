package com.c11.media;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public final class Prefs {
    private static final String FILE = "wheelbridge";
    private static final String K_LAST_PKG = "last_pkg";
    private static final String K_LAST_TITLE = "last_title";
    private static final String K_RECENT = "recent_pkgs";

    private Prefs() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, 0);
    }

    public static void setLastPlayer(Context context, String str, String str2) {
        try {
            SharedPreferences.Editor edit = sp(context).edit();
            if (str == null) {
                str = "";
            }
            SharedPreferences.Editor putString = edit.putString(K_LAST_PKG, str);
            if (str2 == null) {
                str2 = "";
            }
            putString.putString(K_LAST_TITLE, str2).apply();
        } catch (Throwable unused) {
        }
    }

    public static String lastPkg(Context context) {
        try {
            String string = sp(context).getString(K_LAST_PKG, "");
            return string == null ? "" : string;
        } catch (Throwable unused) {
            return "";
        }
    }

    public static String lastTitle(Context context) {
        try {
            String string = sp(context).getString(K_LAST_TITLE, "");
            return string == null ? "" : string;
        } catch (Throwable unused) {
            return "";
        }
    }

    public static void remember(Context context, String str) {
        if (str == null || str.isEmpty()) {
            return;
        }
        addRecent(context, str);
        if (str.equals(lastPkg(context))) {
            return;
        }
        setLastPlayer(context, str, "");
    }

    public static void addRecent(Context context, String str) {
        if (str != null && !str.isEmpty()) {
            try {
                LinkedList linkedList = new LinkedList();
                for (String str2 : recent(context)) {
                    if (!str2.equals(str)) {
                        linkedList.add(str2);
                    }
                }
                linkedList.addFirst(str);
                while (linkedList.size() > 4) {
                    linkedList.removeLast();
                }
                StringBuilder sb = new StringBuilder();
                Iterator it = linkedList.iterator();
                while (it.hasNext()) {
                    String str3 = (String) it.next();
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(str3);
                }
                sp(context).edit().putString(K_RECENT, sb.toString()).apply();
            } catch (Throwable unused) {
            }
        }
    }

    public static List<String> recent(Context context) {
        String[] split;
        ArrayList arrayList = new ArrayList();
        try {
            String string = sp(context).getString(K_RECENT, "");
            if (string != null && !string.isEmpty()) {
                for (String str : string.split(",")) {
                    if (!str.trim().isEmpty()) {
                        arrayList.add(str.trim());
                    }
                }
            }
        } catch (Throwable unused) {
        }
        return arrayList;
    }

    public static void setNotifTitle(Context context, String str, String str2) {
        if (str == null || str.isEmpty() || str2 == null || str2.isEmpty()) {
            return;
        }
        sp(context).edit().putString("ntitle:" + str, str2).apply();
    }

    public static String notifTitle(Context context, String str) {
        String string = "";   // [v0.1.0 修复] 初始化
        return (str == null || str.isEmpty() || (string = sp(context).getString(new StringBuilder().append("ntitle:").append(str).toString(), "")) == null) ? "" : string;
    }

    public static void setTitle(Context context, String str, String str2) {
        if (str != null && !str.isEmpty() && str2 != null && !str2.isEmpty()) {
            try {
                sp(context).edit().putString("title:" + str, str2).apply();
            } catch (Throwable unused) {
            }
        }
    }

    public static String title(Context context, String str) {
        String string = "";   // [v0.1.0 修复] 初始化
        if (str != null) {
            if (!str.isEmpty()) {
                try {
                    string = sp(context).getString("title:" + str, "");
                    if (string == null) {
                        return "";
                    }
                } catch (Throwable unused) {
                    return "";
                }
            }
            return string;
        }
        return "";
    }

    public static void markWoke(Context context, String str) {
        if (str != null && !str.isEmpty()) {
            try {
                sp(context).edit().putLong("woke_at:" + str, System.currentTimeMillis()).apply();
            } catch (Throwable unused) {
            }
        }
    }

    /*  JADX ERROR: NullPointerException in pass: RegionMakerVisitor
        java.lang.NullPointerException: Cannot read field "wordsInUse" because "set" is null
        	at java.base/java.util.BitSet.or(BitSet.java:943)
        	at jadx.core.utils.BlockUtils.getPathCross(BlockUtils.java:732)
        	at jadx.core.utils.BlockUtils.getPathCross(BlockUtils.java:811)
        	at jadx.core.dex.visitors.regions.IfMakerHelper.restructureIf(IfMakerHelper.java:88)
        	at jadx.core.dex.visitors.regions.RegionMaker.processIf(RegionMaker.java:706)
        	at jadx.core.dex.visitors.regions.RegionMaker.traverse(RegionMaker.java:155)
        	at jadx.core.dex.visitors.regions.RegionMaker.makeRegion(RegionMaker.java:94)
        	at jadx.core.dex.visitors.regions.RegionMaker.processIf(RegionMaker.java:730)
        	at jadx.core.dex.visitors.regions.RegionMaker.traverse(RegionMaker.java:155)
        	at jadx.core.dex.visitors.regions.RegionMaker.makeRegion(RegionMaker.java:94)
        	at jadx.core.dex.visitors.regions.RegionMakerVisitor.visit(RegionMakerVisitor.java:52)
        */
public static boolean wokeRecently(Context context, String str, long j) {
        /*
         * [v0.2.0 修复] 原 jadx 反编译失败（抛 UnsupportedOperationException）。
         * 从 smali 还原（Prefs.smali wokeRecently）：
         *   读 "woke_at:<pkg>" 时间戳，
         *   若 (now - wokeAt) < j 则返回 true（j 是窗口毫秒数）。
         */
        if (str == null || str.isEmpty()) {
            return false;
        }
        try {
            SharedPreferences sp = sp(context);
            long wokeAt = sp.getLong("woke_at:" + str, 0L);
            if (wokeAt <= 0L) {
                return false;
            }
            return (System.currentTimeMillis() - wokeAt) < j;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void forget(Context context, String str) {
        if (str != null && !str.isEmpty()) {
            try {
                LinkedList linkedList = new LinkedList();
                for (String str2 : recent(context)) {
                    if (!str2.equals(str)) {
                        linkedList.add(str2);
                    }
                }
                StringBuilder sb = new StringBuilder();
                Iterator it = linkedList.iterator();
                while (it.hasNext()) {
                    String str3 = (String) it.next();
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(str3);
                }
                SharedPreferences.Editor putString = sp(context).edit().putString(K_RECENT, sb.toString());
                if (str.equals(lastPkg(context))) {
                    putString.putString(K_LAST_PKG, linkedList.isEmpty() ? "" : (String) linkedList.getFirst());
                    putString.putString(K_LAST_TITLE, "");
                }
                putString.apply();
            } catch (Throwable unused) {
            }
        }
    }

    public static void backupVendorType(Context context, int i) {
        if (i < 0 || i == 65535 || i == 28) {
            return;
        }
        sp(context).edit().putInt("vendor_type_backup", i).apply();
    }

    public static int vendorTypeBackup(Context context) {
        return sp(context).getInt("vendor_type_backup", 12);
    }

    public static boolean enabled(Context context) {
        return sp(context).getBoolean("bridge_enabled", true);
    }

    public static boolean overlayOn(Context context) {
        return sp(context).getBoolean("overlay_on", true);
    }

    public static void setOverlayOn(Context context, boolean z) {
        sp(context).edit().putBoolean("overlay_on", z).apply();
    }
}
