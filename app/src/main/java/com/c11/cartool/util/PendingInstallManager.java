package com.c11.cartool.util;

/**
 * 待安装 APK 管理器（[v0.3.35]）。
 *
 * <p>上传 APK 后不立即安装，而是先进入"待确认"队列，
 * 由用户在 Web 页面确认「新装 / 更新 / 取消」后再执行。</p>
 */
public final class PendingInstallManager {

    /** 待安装项 */
    public static final class Pending {
        public final String path;
        public final String fileName;
        public final String pkg;
        public final String versionName;
        public final int versionCode;
        /** 是否已安装（决定默认"更新"还是"安装"） */
        public final boolean installed;
        /** 已安装的版本名（用于对比） */
        public final String installedVersion;

        public Pending(String path, String fileName, String pkg, String versionName,
                       int versionCode, boolean installed, String installedVersion) {
            this.path = path;
            this.fileName = fileName;
            this.pkg = pkg;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.installed = installed;
            this.installedVersion = installedVersion;
        }

        /** 默认动作 */
        public String defaultAction() {
            return installed ? "update" : "install";
        }

        public String toJson() {
            return "{\"fileName\":\"" + esc(fileName)
                    + "\",\"pkg\":\"" + esc(pkg)
                    + "\",\"version\":\"" + esc(versionName)
                    + "\",\"versionCode\":" + versionCode
                    + ",\"installed\":" + installed
                    + ",\"installedVersion\":\"" + esc(installedVersion)
                    + "\",\"defaultAction\":\"" + defaultAction() + "\"}";
        }

        private static String esc(String s) {
            if (s == null) return "";
            return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "");
        }
    }

    private static volatile Pending sPending = null;

    /** 设置一个待安装项 */
    public static void set(Pending p) {
        sPending = p;
    }

    /** 获取当前待安装项，无则 null */
    public static Pending get() {
        return sPending;
    }

    /** 清空 */
    public static void clear() {
        sPending = null;
    }

    /** 有待安装项吗 */
    public static boolean has() {
        return sPending != null;
    }

    /**
     * 从 APK 路径解析包信息（用 PackageManager 解析，不安装）。
     * 解析失败则返回未知信息，不阻断上传。
     */
    public static Pending fromApk(Object ctx, String path, String fileName) {
        String pkg = "unknown";
        String ver = "unknown";
        int code = -1;
        try {
            // [v0.3.35] 反射调用 Android API，保持本类无编译期 Android 依赖（PC 可自测）
            Class<?> pmClass = Class.forName("android.content.pm.PackageManager");
            Object pm = ctx.getClass().getMethod("getPackageManager").invoke(ctx);
            Object pi = pmClass.getMethod("getPackageArchiveInfo", String.class, int.class)
                    .invoke(pm, path, 0);
            if (pi != null) {
                Object pv = pi.getClass().getField("packageName").get(pi);
                Object vv = pi.getClass().getField("versionName").get(pi);
                Object cv = pi.getClass().getField("versionCode").get(pi);
                if (pv != null) pkg = pv.toString();
                if (vv != null) ver = vv.toString();
                if (cv != null) code = Integer.parseInt(cv.toString());
            }
        } catch (Throwable t) {
            // 解析失败不影响上传，用户仍可选择安装
        }

        boolean installed = false;
        String installedVer = "";
        try {
            Class<?> pmClass = Class.forName("android.content.pm.PackageManager");
            Object pm = ctx.getClass().getMethod("getPackageManager").invoke(ctx);
            Object pi = pmClass.getMethod("getPackageInfo", String.class, int.class)
                    .invoke(pm, pkg, 0);
            if (pi != null) {
                installed = true;
                Object vv = pi.getClass().getField("versionName").get(pi);
                if (vv != null) installedVer = vv.toString();
            }
        } catch (Throwable ignored) { }

        return new Pending(path, fileName, pkg, ver, code, installed, installedVer);
    }

    /** PC 自测 */
    public static void main(String[] args) {
        Pending p1 = new Pending("/tmp/x.apk", "x.apk", "com.test", "1.0", 1, false, "");
        Pending p2 = new Pending("/tmp/y.apk", "y.apk", "com.test", "2.0", 2, true, "1.0");
        check("新装默认", "install".equals(p1.defaultAction()));
        check("更新默认", "update".equals(p2.defaultAction()));
        check("JSON含pkg", p1.toJson().contains("com.test"));
        // JSON 转义：构造一个含引号的文件名验证 esc()
        Pending p3 = new Pending("/tmp/z.apk", "a\"b.apk", "com.z", "1.0", 1, false, "");
        check("JSON转义", p3.toJson().contains("a\\\"b.apk"));
        System.out.println("★ PendingInstallManager 逻辑自测全部通过（4 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private PendingInstallManager() { }
}
