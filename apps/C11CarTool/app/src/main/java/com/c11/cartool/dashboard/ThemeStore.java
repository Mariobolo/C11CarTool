package com.c11.cartool.dashboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 全屏仪表盘主题仓库：内置“默认主题”+ 车友 .cpdash.json 导入（App 私有目录）。
 * 只接受 v1.16 规范可解析的主题；记录上次使用主题。
 */
public final class ThemeStore {
    public static final String BUILTIN_ID = "default";
    /** [0.8.0-rc.8] 内置多主题：默认=简约车速；备选=留空背景/全量信息/全量留空 */
    public static final String[] BUILTIN_IDS = {"default", "minimal_clear", "full", "full_clear"};
    public static final String[] BUILTIN_ASSETS = {"dashboards/default.cpdash.json", "dashboards/minimal_clear.cpdash.json", "dashboards/full.cpdash.json", "dashboards/full_clear.cpdash.json"};
    public static final int MAX_THEME_BYTES = 3 * 1024 * 1024;
    private static final String PREF = "c11_dashboard";
    private static final String KEY_LAST = "last_theme_id";

    public static final class ThemeInfo {
        public String id, name, author, version, minEngineVersion, error;
        public boolean builtin, valid;
        public long size;
        public File file;
        public String displayName() {
            String n = (name == null || name.isEmpty()) ? id : name;
            return builtin ? (n + "（内置）") : n;
        }
        public String summary() {
            if (!valid) return "不可用：" + (error == null ? "主题不兼容或文件损坏" : error);
            return (author == null || author.isEmpty() ? "" : author + " · ") + "v" + (version == null ? "?" : version)
                    + " · 引擎 " + (minEngineVersion == null ? "?" : minEngineVersion) + " · " + (size / 1024) + " KB";
        }
    }

    private ThemeStore() { }

    private static File themesDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "themes");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) bos.write(b, 0, n);
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String readFile(File f) throws Exception {
        if (f.length() > MAX_THEME_BYTES) throw new Exception("主题超过 3MB 上限");
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) bos.write(b, 0, n);
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static void fillInfo(ThemeInfo info, String json, boolean builtin) {
        fillInfo(info, json, builtin, builtin ? BUILTIN_ID : info.id);
    }

    private static void fillInfo(ThemeInfo info, String json, boolean builtin, String builtinId) {
        info.builtin = builtin;
        info.id = builtin ? builtinId : info.id;
        info.size = json == null ? 0 : json.getBytes(java.nio.charset.Charset.forName("UTF-8")).length;
        try {
            ThemeModel m = ThemeModel.parse(json);
            info.name = m.name; info.author = m.author; info.version = m.version; info.minEngineVersion = m.minEngineVersion;
            if (!builtin) info.id = m.id;
            if (builtin && (m.id == null || !m.id.equals(builtinId))) info.id = builtinId;
            info.valid = true; info.error = null;
        } catch (Throwable t) {
            info.valid = false; info.error = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
            if (info.name == null || info.name.isEmpty()) info.name = builtin ? "默认主题" : info.id;
        }
    }

    /** 内置主题（简约车速/留空/全量/全量留空）+ filesDir/themes/*.cpdash.json；内置排最前。 */
    public static List<ThemeInfo> list(Context ctx) {
        List<ThemeInfo> out = new ArrayList<>();
        for (int bi = 0; bi < BUILTIN_IDS.length; bi++) {
            ThemeInfo def = new ThemeInfo(); def.id = BUILTIN_IDS[bi];
            try { fillInfo(def, readAsset(ctx, BUILTIN_ASSETS[bi]), true, BUILTIN_IDS[bi]); }
            catch (Throwable t) { def.builtin = true; def.valid = false; def.name = bi == 0 ? "简约车速" : BUILTIN_IDS[bi]; def.error = "内置主题缺失: " + t; }
            if (def.name == null || def.name.isEmpty()) def.name = bi == 0 ? "简约车速" : BUILTIN_IDS[bi];
            out.add(def);
        }
        File[] fs = themesDir(ctx).listFiles();
        if (fs != null) {
            Arrays.sort(fs, new Comparator<File>() { @Override public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }});
            for (File f : fs) {
                if (!f.isFile() || !f.getName().toLowerCase().endsWith(".cpdash.json")) continue;
                ThemeInfo ti = new ThemeInfo();
                ti.id = f.getName().substring(0, f.getName().length() - ".cpdash.json".length());
                ti.file = f;
                try { fillInfo(ti, readFile(f), false); }
                catch (Throwable t) { ti.valid = false; ti.error = String.valueOf(t.getMessage()); ti.name = ti.id; ti.size = f.length(); }
                if (BUILTIN_ID.equals(ti.id)) ti.id = ti.id + "_" + Integer.toHexString(f.getName().hashCode());
                out.add(ti);
            }
        }
        return out;
    }

    public static ThemeInfo find(Context ctx, String id) {
        for (ThemeInfo i : list(ctx)) if (id != null && id.equals(i.id)) return i;
        return null;
    }

    public static ThemeModel load(Context ctx, String id) throws Exception {
        if (id == null || id.isEmpty()) id = BUILTIN_ID;
        for (int bi = 0; bi < BUILTIN_IDS.length; bi++) {
            if (BUILTIN_IDS[bi].equals(id)) return ThemeModel.parse(readAsset(ctx, BUILTIN_ASSETS[bi]));
        }
        File f = new File(themesDir(ctx), id + ".cpdash.json");
        if (!f.exists()) throw new Exception("主题不存在: " + id);
        return ThemeModel.parse(readFile(f));
    }

    /** 导入车友主题（系统文件选择器 URI）：校验 v1.16 规范后复制到私有目录，返回 meta.id。 */
    public static ThemeInfo importUri(Context ctx, Uri uri) throws Exception {
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("无法读取所选文件");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n; int total = 0;
        try {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_THEME_BYTES) throw new Exception("主题文件超过 3MB 上限");
                bos.write(buf, 0, n);
            }
        } finally { try { in.close(); } catch (Throwable ignored) { } }
        String json = new String(bos.toByteArray(), "UTF-8");
        ThemeModel m = ThemeModel.parse(json); // throws with Chinese reason
        for (String bid : BUILTIN_IDS) if (bid.equals(m.id)) throw new Exception("meta.id 不能使用内置保留 id: " + bid);
        if (m.id == null || !m.id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) throw new Exception("meta.id 不合法（字母数字开头，仅字母数字_-, ≤64）");
        File f = new File(themesDir(ctx), m.id + ".cpdash.json");
        File tmp = new File(themesDir(ctx), m.id + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try { fos.write(json.getBytes("UTF-8")); fos.flush(); } finally { fos.close(); }
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) throw new Exception("保存主题失败");
        ThemeInfo ti = new ThemeInfo(); ti.id = m.id; ti.file = f; ti.name = m.name;
        fillInfo(ti, json, false);
        return ti;
    }

    public static boolean delete(Context ctx, String id) {
        if (id == null || BUILTIN_ID.equals(id)) return false;
        File f = new File(themesDir(ctx), id + ".cpdash.json");
        if (!f.exists()) return false;
        boolean ok = f.delete();
        if (ok && id.equals(lastSelected(ctx))) setLastSelected(ctx, BUILTIN_ID);
        return ok;
    }

    public static String lastSelected(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String id = sp.getString(KEY_LAST, BUILTIN_ID);
        ThemeInfo ti = find(ctx, id);
        return (ti != null && ti.valid) ? id : BUILTIN_ID;
    }

    public static void setLastSelected(Context ctx, String id) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_LAST, id == null ? BUILTIN_ID : id).apply();
    }

    public static String defaultThemePathHint() { return "assets/dashboards/default.cpdash.json"; }
}
