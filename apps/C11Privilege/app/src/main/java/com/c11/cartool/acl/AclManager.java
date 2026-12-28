package com.c11.cartool.acl;

import com.c11.cartool.link.MiniJson;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 调用方能力观察 / 可配置允许列表（纯 Java，可离线单测）。
 *
 * <p>阶段目标（2026-12-18）：先观察、不默认拒绝。所有调用过的 (client, capability) 自动进入列表；
 * 默认模式 {@link #MODE_OBSERVE}：全部放行，仅记录调用次数/最近时间/token 情况；
 * 模式 {@link #MODE_ENFORCE}：只执行显式 deny（未知/未列出仍默认允许，不做默认拒绝）；
 * 未来正式版再引入白名单默认拒绝、首次弹窗（允许/拒绝一次 + 不显眼的始终允许/始终拒绝，必须手动点击），
 * 弹窗 UI 不在本阶段实现。列表持久化在底座私有目录 acl.json，最多保留 512 条（只淘汰最旧 observed，
 * 不驱逐 allow/deny；全为固定条目且已满时拒绝新增）。</p>
 */
public final class AclManager {
    public static final String MODE_OBSERVE = "observe";
    public static final String MODE_ENFORCE = "enforce";
    public static final String STATE_OBSERVED = "observed";
    public static final String STATE_ALLOW = "allow";
    public static final String STATE_DENY = "deny";
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_LOAD_ITEMS = 4096;
    private static final int MAX_LOAD_BYTES = 4 * 1024 * 1024;
    private static final long SAVE_EVERY_MS = 5000L;
    private static final int SAVE_EVERY_CALLS = 25;

    private static volatile AclManager sInstance;

    private final Object lock = new Object();
    private final File file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private String mode = MODE_OBSERVE;
    private long lastSaveAt = 0L;
    private volatile boolean dirty = false;
    private long totalCalls = 0L;
    private long deniedTotal = 0L;
    private volatile String loadWarning;
    private volatile String saveWarning;

    public static AclManager getInstance(File file) {
        AclManager m = sInstance;
        if (m == null) {
            synchronized (AclManager.class) {
                m = sInstance;
                if (m == null) {
                    m = new AclManager(file);
                    sInstance = m;
                }
            }
        }
        return m;
    }

    public AclManager(File file) {
        this.file = file;
        load();
    }

    public static final class Entry {
        public String client;
        public String capability;
        public String state = STATE_OBSERVED;
        public long calls;
        public long deniedCalls;
        public long firstAt;
        public long lastAt;
        public boolean lastTokenOk;
    }

    /**
     * 记录一次调用并返回是否允许。所有 /api 调用都应调用此方法（/api/info 和 /api/acl 管理接口除外，永远放行）。
     * 列表已满时只淘汰最旧的 observed 条目，不淘汰 allow/deny；若全部为固定条目，新 observed 不保留在表中，
     * 但调用计数仍累计且默认放行。
     */
    public boolean recordAndAllow(String rawClient, String rawCapability, boolean tokenOk) {
        String client = normClient(rawClient);
        String cap = normCap(rawCapability);
        synchronized (lock) {
            long now = System.currentTimeMillis();
            String key = key(client, cap);
            Entry e = entries.get(key);
            boolean isNew = false;
            if (e == null) {
                e = new Entry();
                e.client = client;
                e.capability = cap;
                e.state = STATE_OBSERVED;
                e.firstAt = now;
                entries.put(key, e);
                isNew = true;
                trimLocked();
            }
            e.calls++;
            e.lastAt = now;
            e.lastTokenOk = tokenOk;
            totalCalls++;
            boolean exempt = cap.equals("/api/info") || cap.startsWith("/api/acl");
            boolean allow = true;
            if (!exempt && MODE_ENFORCE.equals(mode) && STATE_DENY.equals(e.state)) {
                allow = false;
                e.deniedCalls++;
                deniedTotal++;
            }
            dirty = true;
            if (isNew || (e.calls % SAVE_EVERY_CALLS) == 0 || now - lastSaveAt >= SAVE_EVERY_MS) {
                saveLocked(now);
            }
            return allow;
        }
    }

    /**
     * 新增/修改条目状态并立即落盘。返回值新增 {@code saved} 字段如实反映落盘结果；
     * 全为固定条目且已达到容量时，新增返回 code=409（不修改内存表）。
     */
    public String setEntry(String rawClient, String rawCapability, String state) {
        String client = normClient(rawClient);
        String cap = normCap(rawCapability);
        if (!STATE_OBSERVED.equals(state) && !STATE_ALLOW.equals(state) && !STATE_DENY.equals(state)) {
            return "{\"success\":false,\"code\":400,\"error\":\"state must be observed|allow|deny\"}";
        }
        synchronized (lock) {
            long now = System.currentTimeMillis();
            String key = key(client, cap);
            Entry e = entries.get(key);
            if (e == null) {
                if (entries.size() >= MAX_ENTRIES && countObservedLocked() == 0) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("success", Boolean.FALSE);
                    err.put("code", Integer.valueOf(409));
                    err.put("error", "ACL capacity reached: remove an allow/deny entry or clear observed first");
                    err.put("maxEntries", Integer.valueOf(MAX_ENTRIES));
                    err.put("saved", Boolean.FALSE);
                    return MiniJson.stringify(err);
                }
                e = new Entry();
                e.client = client;
                e.capability = cap;
                e.firstAt = now;
                e.lastAt = now;
                e.state = state;
                entries.put(key, e);
                trimLocked();
            }
            e.state = state;
            dirty = true;
            boolean saved = saveLocked(now);
            return entryJson(e, true, saved);
        }
    }

    public String removeEntry(String rawClient, String rawCapability) {
        String client = normClient(rawClient);
        String cap = normCap(rawCapability);
        synchronized (lock) {
            Entry e = entries.remove(key(client, cap));
            dirty = true;
            boolean saved = saveLocked(System.currentTimeMillis());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("success", true);
            r.put("removed", e != null);
            r.put("client", client);
            r.put("capability", cap);
            r.put("saved", saved);
            return MiniJson.stringify(r);
        }
    }

    public String clearObserved() {
        synchronized (lock) {
            int n = 0;
            List<String> rm = new ArrayList<>();
            for (Map.Entry<String, Entry> en : entries.entrySet()) {
                if (STATE_OBSERVED.equals(en.getValue().state)) rm.add(en.getKey());
            }
            for (String k : rm) { entries.remove(k); n++; }
            dirty = true;
            boolean saved = saveLocked(System.currentTimeMillis());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("success", true);
            r.put("removedObserved", n);
            r.put("remaining", entries.size());
            r.put("saved", saved);
            return MiniJson.stringify(r);
        }
    }

    public String setMode(String newMode) {
        if (!MODE_OBSERVE.equals(newMode) && !MODE_ENFORCE.equals(newMode)) {
            return "{\"success\":false,\"code\":400,\"error\":\"mode must be observe|enforce\"}";
        }
        synchronized (lock) {
            mode = newMode;
            dirty = true;
            boolean saved = saveLocked(System.currentTimeMillis());
            return statusJson(saved);
        }
    }

    public String statusJson() {
        synchronized (lock) {
            return statusJson(null);
        }
    }

    /** @param saved null 表示普通查询不附加 saved；非 null 表示管理操作的落盘结果 */
    private String statusJson(Boolean saved) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", true);
        r.put("mode", mode);
        r.put("policy", "default-allow"); // 当前阶段：未知/未列出默认允许；不做默认拒绝
        r.put("enforcement", MODE_ENFORCE.equals(mode) ? "explicit-deny-only" : "off");
        r.put("totalCalls", totalCalls);
        r.put("deniedTotal", deniedTotal);
        int obs = 0, allow = 0, deny = 0;
        for (Entry e : entries.values()) {
            if (STATE_DENY.equals(e.state)) deny++;
            else if (STATE_ALLOW.equals(e.state)) allow++;
            else obs++;
        }
        r.put("entries", entries.size());
        r.put("observed", obs);
        r.put("allowed", allow);
        r.put("denied", deny);
        r.put("maxEntries", MAX_ENTRIES);
        r.put("dirty", dirty);
        if (loadWarning != null) r.put("loadWarning", loadWarning);
        if (saveWarning != null) r.put("saveWarning", saveWarning);
        if (saved != null) r.put("saved", saved);
        return MiniJson.stringify(r);
    }

    public String listJson() {
        synchronized (lock) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("success", true);
            r.put("mode", mode);
            r.put("policy", "default-allow");
            List<Object> list = new ArrayList<>();
            List<Entry> copy = new ArrayList<>(entries.values());
            copy.sort(new Comparator<Entry>() {
                @Override public int compare(Entry a, Entry b) {
                    int c = a.client.compareTo(b.client);
                    return c != 0 ? c : a.capability.compareTo(b.capability);
                }
            });
            for (Entry e : copy) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("client", e.client);
                o.put("capability", e.capability);
                o.put("state", e.state);
                o.put("calls", e.calls);
                o.put("deniedCalls", e.deniedCalls);
                o.put("firstAt", e.firstAt);
                o.put("lastAt", e.lastAt);
                o.put("lastTokenOk", e.lastTokenOk);
                list.add(o);
            }
            r.put("entries", list);
            return MiniJson.stringify(r);
        }
    }

    private String entryJson(Entry e, boolean ok, boolean saved) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", ok);
        r.put("client", e.client);
        r.put("capability", e.capability);
        r.put("state", e.state);
        r.put("mode", mode);
        r.put("policy", "default-allow");
        r.put("saved", saved);
        return MiniJson.stringify(r);
    }

    private int countObservedLocked() {
        int n = 0;
        for (Entry e : entries.values()) if (STATE_OBSERVED.equals(e.state)) n++;
        return n;
    }

    /** 只淘汰最旧的 observed 条目；allow/deny 永不因容量被驱逐。返回淘汰条数。 */
    private int trimLocked() {
        int evicted = 0;
        while (entries.size() > MAX_ENTRIES) {
            Entry victim = null;
            for (Entry e : entries.values()) {
                if (STATE_OBSERVED.equals(e.state)
                        && (victim == null || e.lastAt < victim.lastAt)) victim = e;
            }
            if (victim == null) break;
            entries.remove(key(victim.client, victim.capability));
            evicted++;
        }
        return evicted;
    }

    /**
     * 读取 acl.json：先完整解析到临时表，成功后才替换内存态；失败时保留现有内存态并记录 loadWarning。
     * 最多载入 512 条（优先淘汰最旧 observed，不保留超限的固定条目）；重复 key 后者覆盖前者。
     */
    private void load() {
        if (file == null || !file.isFile()) return;
        try {
            long len = file.length();
            if (len > MAX_LOAD_BYTES) throw new IllegalArgumentException("acl.json too large: " + len + " bytes");
            String s = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            Map<String, Object> root = MiniJson.parseObject(s);
            String loadedMode = MODE_ENFORCE.equals(String.valueOf(root.get("mode"))) ? MODE_ENFORCE : MODE_OBSERVE;
            Object listObj = root.get("entries");
            LinkedHashMap<String, Entry> loaded = new LinkedHashMap<>();
            if (listObj instanceof List) {
                List<?> raw = (List<?>) listObj;
                if (raw.size() > MAX_LOAD_ITEMS) {
                    throw new IllegalArgumentException("acl.json entries too many: " + raw.size());
                }
                for (Object o : raw) {
                    if (!(o instanceof Map)) continue;
                    Map<?, ?> mo = (Map<?, ?>) o;
                    Entry e = new Entry();
                    e.client = normClient(String.valueOf(mo.get("client")));
                    e.capability = normCap(String.valueOf(mo.get("capability")));
                    String st = String.valueOf(mo.get("state"));
                    e.state = (STATE_ALLOW.equals(st) || STATE_DENY.equals(st)) ? st : STATE_OBSERVED;
                    e.calls = num(mo.get("calls"));
                    e.deniedCalls = num(mo.get("deniedCalls"));
                    e.firstAt = num(mo.get("firstAt"));
                    e.lastAt = num(mo.get("lastAt"));
                    e.lastTokenOk = Boolean.TRUE.equals(mo.get("lastTokenOk"));
                    loaded.put(key(e.client, e.capability), e);
                }
            } else if (listObj != null) {
                throw new IllegalArgumentException("acl.json entries is not an array");
            }
            int dropped = 0;
            while (loaded.size() > MAX_ENTRIES) {
                Entry victim = null;
                for (Entry e : loaded.values()) {
                    if (STATE_OBSERVED.equals(e.state)
                            && (victim == null || e.lastAt < victim.lastAt)) victim = e;
                }
                if (victim != null) {
                    loaded.remove(key(victim.client, victim.capability));
                } else {
                    // 外部文件本身超过上限且全是固定条目：丢弃末尾项以满足硬上限，并保留告警。
                    String lastKey = null;
                    for (String k : loaded.keySet()) lastKey = k;
                    if (lastKey == null) break;
                    loaded.remove(lastKey);
                }
                dropped++;
            }
            entries.clear();
            entries.putAll(loaded);
            mode = loadedMode;
            dirty = false;
            if (dropped > 0) loadWarning = "capacity limit applied while loading: dropped " + dropped + " entries";
        } catch (Throwable t) {
            loadWarning = "load failed, keeping current in-memory state: " + describe(t);
        }
    }

    /**
     * 原子落盘：同目录临时文件写完并 fsync，再原子替换 acl.json（最后尽力 fsync 目录）。
     * 失败返回 false，保留 dirty 以便后续重试，并记录 saveWarning；不删除已有旧文件。
     */
    private boolean saveLocked(long now) {
        if (file == null) { dirty = false; return false; }
        File parent = file.getAbsoluteFile().getParentFile();
        File tmp = new File(parent, file.getName() + ".tmp");
        try {
            if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                throw new java.io.IOException("cannot create ACL directory");
            }
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            root.put("mode", mode);
            List<Object> list = new ArrayList<>();
            for (Entry e : entries.values()) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("client", e.client);
                o.put("capability", e.capability);
                o.put("state", e.state);
                o.put("calls", e.calls);
                o.put("deniedCalls", e.deniedCalls);
                o.put("firstAt", e.firstAt);
                o.put("lastAt", e.lastAt);
                o.put("lastTokenOk", e.lastTokenOk);
                list.add(o);
            }
            root.put("entries", list);
            byte[] bytes = MiniJson.stringify(root).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
                fos.getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
                // 文件系统不支持原子替换时退回普通替换；写入完整性仍由 tmp + fsync 保证。
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            if (parent != null) {
                try (FileChannel dir = FileChannel.open(parent.toPath(), StandardOpenOption.READ)) {
                    dir.force(true);
                } catch (Throwable ignored) {
                    // Windows/部分文件系统不支持目录 fsync；不影响已完成的原子重命名。
                }
            }
            lastSaveAt = now;
            dirty = false;
            saveWarning = null;
            return true;
        } catch (Throwable t) {
            saveWarning = "save failed (will retry): " + describe(t);
            // 保留 dirty=true，后续写入/定时触发会重试；旧 acl.json 未被替换。
            try { if (tmp.isFile()) tmp.delete(); } catch (Throwable ignored) { }
            return false;
        }
    }

    /** 强制落盘（测试/关闭用）。 */
    public void flush() {
        synchronized (lock) { saveLocked(System.currentTimeMillis()); }
    }

    private static String describe(Throwable t) {
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null || msg.isEmpty() ? "" : ": " + msg);
    }

    private static long num(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (Throwable t) { return 0L; }
    }

    private static String key(String client, String cap) { return client + "|" + cap; }

    private static String normClient(String s) {
        if (s == null) return "unknown";
        s = s.trim();
        if (s.isEmpty()) return "unknown";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 80; i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-' || c == ':') b.append(c);
            else b.append('_');
        }
        return b.length() == 0 ? "unknown" : b.toString();
    }

    private static String normCap(String s) {
        if (s == null) return "/";
        s = s.trim();
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        if (s.length() > 96) s = s.substring(0, 96);
        return s.isEmpty() ? "/" : s;
    }
}
