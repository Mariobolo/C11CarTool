package com.c11.cartool.dashboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 全屏仪表盘主题仓库：内置“默认主题”+ 车友 .cpdash.json 导入（App 私有目录）。
 *
 * <p>只接受规范可解析的主题；所有用户主题路径由 {@link ThemeIdPolicy} 严格校验，内置/保留 ID 与
 * 路径穿越一律拒绝。同名导入默认返回 {@link OverwriteRequiredException}，只有调用方明确确认后
 * 才允许 overwrite=true 原子替换。元数据按文件大小/mtime 缓存并返回副本，写入/删除主动失效，
 * 避免每次 list/find 都在调用线程重新解析所有主题；坏文件与外部改动会自然失效重算。</p>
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

    /**
     * 同名主题冲突：本次未写入任何文件。只有用户明确确认覆盖后才允许调用 overwrite=true。
     */
    public static final class OverwriteRequiredException extends Exception {
        public final String id;
        public final String existingName;
        OverwriteRequiredException(String id, String existingName) {
            super("已存在同名主题（id=" + id + "），需确认后才覆盖");
            this.id = id;
            this.existingName = existingName;
        }
    }

    private static final class CachedInfo {
        final long length;
        final long lastModified;
        final ThemeInfo info;
        CachedInfo(long length, long lastModified, ThemeInfo info) {
            this.length = length;
            this.lastModified = lastModified;
            this.info = info;
        }
    }

    private static final Object CACHE_LOCK = new Object();
    private static final Map<String, CachedInfo> FILE_CACHE = new HashMap<String, CachedInfo>();
    private static final ThemeInfo[] BUILTIN_CACHE = new ThemeInfo[BUILTIN_IDS.length];

    private ThemeStore() { }

    private static ThemeInfo copyInfo(ThemeInfo s) {
        ThemeInfo d = new ThemeInfo();
        d.id = s.id; d.name = s.name; d.author = s.author; d.version = s.version;
        d.minEngineVersion = s.minEngineVersion; d.error = s.error;
        d.builtin = s.builtin; d.valid = s.valid; d.size = s.size; d.file = s.file;
        return d;
    }

    private static File themesDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "themes");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static boolean isBuiltinStoreId(String id) {
        if (id == null) return false;
        for (String b : BUILTIN_IDS) if (b.equals(id)) return true;
        return false;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) {
                if (bos.size() + n > MAX_THEME_BYTES) throw new Exception("内置主题超过 3MB 上限");
                bos.write(b, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally { try { in.close(); } catch (Throwable ignored) { } }
    }

    private static String readFile(File f) throws Exception {
        if (f.length() > MAX_THEME_BYTES) throw new Exception("主题超过 3MB 上限");
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n; int total = 0;
            while ((n = in.read(b)) > 0) {
                total += n;
                if (total > MAX_THEME_BYTES) throw new Exception("主题超过 3MB 上限");
                bos.write(b, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally { try { in.close(); } catch (Throwable ignored) { } }
    }

    private static void fillInfo(ThemeInfo info, String json, boolean builtin) {
        fillInfo(info, json, builtin, builtin ? BUILTIN_ID : info.id);
    }

    private static void fillInfo(ThemeInfo info, String json, boolean builtin, String builtinId) {
        info.builtin = builtin;
        info.id = builtin ? builtinId : info.id;
        info.size = json == null ? 0 : json.getBytes(StandardCharsets.UTF_8).length;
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

    /** 内置主题（简约车速/留空/全量/全量留空）+ filesDir/themes/*.cpdash.json；内置排最前。返回缓存副本。 */
    public static List<ThemeInfo> list(Context ctx) {
        List<ThemeInfo> out = new ArrayList<>();
        for (int bi = 0; bi < BUILTIN_IDS.length; bi++) {
            ThemeInfo cached;
            synchronized (CACHE_LOCK) { cached = BUILTIN_CACHE[bi]; }
            if (cached == null) {
                ThemeInfo def = new ThemeInfo(); def.id = BUILTIN_IDS[bi];
                try { fillInfo(def, readAsset(ctx, BUILTIN_ASSETS[bi]), true, BUILTIN_IDS[bi]); }
                catch (Throwable t) { def.builtin = true; def.valid = false; def.name = bi == 0 ? "简约车速" : BUILTIN_IDS[bi]; def.error = "内置主题缺失: " + t; }
                if (def.name == null || def.name.isEmpty()) def.name = bi == 0 ? "简约车速" : BUILTIN_IDS[bi];
                cached = copyInfo(def);
                synchronized (CACHE_LOCK) { BUILTIN_CACHE[bi] = cached; }
            }
            out.add(copyInfo(cached));
        }
        File[] fs = themesDir(ctx).listFiles();
        Set<String> seen = new HashSet<String>();
        if (fs != null) {
            Arrays.sort(fs, new Comparator<File>() { @Override public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }});
            for (File f : fs) {
                if (!f.isFile()) continue;
                final String name = f.getName();
                final String id = ThemeIdPolicy.idFromFileName(name);
                if (id == null) continue; // 非主题文件、非法 ID、保留/内置同名文件一律不进入可加载列表
                seen.add(name);
                final long length = f.length();
                final long mtime = f.lastModified();
                CachedInfo cached;
                synchronized (CACHE_LOCK) { cached = FILE_CACHE.get(name); }
                if (cached != null && cached.length == length && cached.lastModified == mtime) {
                    out.add(copyInfo(cached.info));
                    continue;
                }
                ThemeInfo ti = new ThemeInfo();
                ti.id = id; ti.file = f;
                try {
                    fillInfo(ti, readFile(f), false);
                    if (ti.valid && !id.equals(ti.id)) {
                        ti.valid = false;
                        ti.error = "meta.id 与文件名不一致";
                    }
                } catch (Throwable t) {
                    ti.valid = false; ti.error = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                    ti.size = length;
                }
                ti.id = id;
                if (ti.name == null || ti.name.isEmpty()) ti.name = id;
                synchronized (CACHE_LOCK) {
                    FILE_CACHE.put(name, new CachedInfo(length, mtime, copyInfo(ti)));
                }
                out.add(ti);
            }
        }
        synchronized (CACHE_LOCK) { pruneCacheLocked(seen); }
        return out;
    }

    private static void pruneCacheLocked(Set<String> seen) {
        Iterator<String> it = FILE_CACHE.keySet().iterator();
        while (it.hasNext()) if (!seen.contains(it.next())) it.remove();
    }

    public static ThemeInfo find(Context ctx, String id) {
        if (!ThemeIdPolicy.isValid(id)) return null;
        for (ThemeInfo i : list(ctx)) if (id.equals(i.id)) return i;
        return null;
    }

    public static ThemeModel load(Context ctx, String id) throws Exception {
        if (id == null || id.isEmpty()) id = BUILTIN_ID;
        for (int bi = 0; bi < BUILTIN_IDS.length; bi++) {
            if (BUILTIN_IDS[bi].equals(id)) return ThemeModel.parse(readAsset(ctx, BUILTIN_ASSETS[bi]));
        }
        if (!ThemeIdPolicy.isStoredId(id)) throw new Exception("主题 id 不合法或为保留 id");
        File f = new File(themesDir(ctx), ThemeIdPolicy.fileNameFor(id));
        if (!f.exists() || !f.isFile()) throw new Exception("主题不存在: " + id);
        return ThemeModel.parse(readFile(f));
    }

    /** 导入车友主题（默认不覆盖已有同名主题）：校验后复制到私有目录，返回 meta.id。 */
    public static ThemeInfo importUri(Context ctx, Uri uri) throws Exception {
        return importUri(ctx, uri, false);
    }

    /**
     * 导入车友主题。overwrite=false 时若目标已存在抛 {@link OverwriteRequiredException} 且不写任何文件；
     * 只有 UI 明确确认后才传 overwrite=true，以同目录临时文件 + 替换移动保存，并主动刷新缓存。
     */
    public static ThemeInfo importUri(Context ctx, Uri uri, boolean overwrite) throws Exception {
        if (ctx == null || uri == null) throw new Exception("无法读取所选文件");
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
        String json = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        ThemeModel m = ThemeModel.parse(json); // throws with Chinese reason
        if (!ThemeIdPolicy.isValid(m.id)) throw new Exception("meta.id 不合法（字母数字开头，仅字母数字_-, ≤64）");
        if (ThemeIdPolicy.isReserved(m.id)) throw new Exception("meta.id 不能使用内置/保留 id: " + m.id);
        if (!ThemeIdPolicy.isStoredId(m.id)) throw new Exception("meta.id 不合法或为保留 id");
        final File dir = themesDir(ctx);
        final File f = new File(dir, ThemeIdPolicy.fileNameFor(m.id));
        if (f.exists() && !overwrite) {
            throw new OverwriteRequiredException(m.id, existingThemeName(f, m.id));
        }
        final File tmp = new File(dir, m.id + ".tmp");
        final FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } finally { try { fos.close(); } catch (Throwable ignored) { } }
        try {
            if (!overwrite && f.exists()) throw new OverwriteRequiredException(m.id, existingThemeName(f, m.id));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (OverwriteRequiredException e) {
            try { tmp.delete(); } catch (Throwable ignored) { }
            throw e;
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) { }
            throw new Exception("保存主题失败");
        }
        ThemeInfo ti = new ThemeInfo(); ti.id = m.id; ti.file = f; ti.name = m.name;
        fillInfo(ti, json, false);
        synchronized (CACHE_LOCK) {
            FILE_CACHE.put(f.getName(), new CachedInfo(f.length(), f.lastModified(), copyInfo(ti)));
        }
        return ti;
    }

    private static String existingThemeName(File f, String id) {
        try {
            ThemeModel old = ThemeModel.parse(readFile(f));
            if (old.name != null && !old.name.isEmpty()) return old.name;
        } catch (Throwable ignored) { }
        return id;
    }

    public static boolean delete(Context ctx, String id) {
        if (!ThemeIdPolicy.isStoredId(id)) return false;
        File f = new File(themesDir(ctx), ThemeIdPolicy.fileNameFor(id));
        if (!f.exists() || !f.isFile()) return false;
        boolean ok = f.delete();
        if (ok) {
            synchronized (CACHE_LOCK) { FILE_CACHE.remove(f.getName()); }
            if (id.equals(rawLastSelected(ctx))) setLastSelected(ctx, BUILTIN_ID);
        }
        return ok;
    }

    private static String rawLastSelected(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_LAST, BUILTIN_ID);
    }

    public static String lastSelected(Context ctx) {
        String id = rawLastSelected(ctx);
        if (!ThemeIdPolicy.isValid(id)) return BUILTIN_ID;
        ThemeInfo ti = find(ctx, id);
        return (ti != null && ti.valid) ? id : BUILTIN_ID;
    }

    public static void setLastSelected(Context ctx, String id) {
        String safe;
        if (isBuiltinStoreId(id)) safe = id;
        else if (ThemeIdPolicy.isStoredId(id)) safe = id;
        else safe = BUILTIN_ID;
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_LAST, safe).apply();
    }

    public static String defaultThemePathHint() { return "assets/dashboards/default.cpdash.json"; }
}
