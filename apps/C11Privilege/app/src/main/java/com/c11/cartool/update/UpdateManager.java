package com.c11.cartool.update;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [2026-12-17 更新中心 v1] GitHub + Gitee 双平台 Release 检查 / 下载 / 校验 / 用户确认安装。
 *
 * <p>参考的成熟开源做法（不直接引入依赖，按底座零依赖/compileSdk28 约束用纯 Java 实现）：
 * azhon/AppUpdate（下载+安装+通知）、xuexiangjys/XUpdate（可插拔 parser/checker）、
 * ImranR98/Obtainium（直接从 release 源发现更新）。</p>
 *
 * <p>安全约束：只读固定的 GitHub/Gitee 仓库 release API；只下载允许域名下的资产；
 * 必须校验 SHA-256、包名、versionCode、签名证书；不自动安装，必须用户在系统安装器确认。</p>
 */
public final class UpdateManager {

    private static final String TAG = "C11Update";
    private static final int CONNECT_TIMEOUT_MS = 7000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int MAX_JSON_BYTES = 4 * 1024 * 1024;
    private static final int MAX_APK_BYTES = 256 * 1024 * 1024;

    private static final Pattern VER_CODE_RE = Pattern.compile("(?i)versionCode[^0-9]{0,24}(\\d+)");
    private static final Pattern TAG_VER_RE = Pattern.compile("^(\\d+(?:\\.\\d+){1,3})(?:-exp\\.(\\d+))?.*$");

    public interface Progress {
        void onProgress(String phase, int percent, String message);
    }

    private UpdateManager() { }

    // ══════════════════════════════════════════════════════════
    // 数据模型
    // ══════════════════════════════════════════════════════════

    private static final class Release {
        String platform;
        String moduleId;
        String tag;
        String versionName;
        int versionCode;
        int expNo;
        boolean prerelease;
        String publishedAt;
        long publishedMs;
        String apkUrl;
        String apkName;
        long apkSize;
        String shaUrl;
        String sha256; // GitHub asset digest 可提供；Gitee 为空，下载时读 SHA256SUMS.txt
        String body;
    }

    private static final class SourceResult {
        String platform;
        boolean ok;
        String error = "";
        List<Release> releases = new ArrayList<Release>();
        int rawCount = 0;
    }

    private static final class InstalledInfo {
        boolean installed;
        int versionCode;
        String versionName = "";
        String signer = "";
    }

    // ══════════════════════════════════════════════════════════
    // 检查更新
    // ══════════════════════════════════════════════════════════

    /** 同步检查（调用方必须在工作线程调用；HTTP 超时约 15~22s）。 */
    public static JSONObject check(Context ctx) {
        JSONObject root = new JSONObject();
        SourceResult gh = fetchReleases(ctx, UpdateRegistry.PLATFORM_GITHUB);
        SourceResult gitee = fetchReleases(ctx, UpdateRegistry.PLATFORM_GITEE);
        try {
            root.put("success", gh.ok || gitee.ok);
            root.put("ts", System.currentTimeMillis());
            root.put("github", sourceSummary(gh));
            root.put("gitee", sourceSummary(gitee));
            if (!gh.ok && !gitee.ok) {
                root.put("error", "GitHub: " + gh.error + "；Gitee: " + gitee.error);
            }
            JSONArray arr = new JSONArray();
            for (UpdateRegistry.Module m : UpdateRegistry.MODULES) {
                arr.put(buildModule(ctx, m, gh, gitee));
            }
            root.put("modules", arr);
        } catch (Throwable t) {
            try {
                root.put("success", false);
                root.put("error", "检查异常: " + t);
            } catch (Throwable ignored) { }
        }
        return root;
    }

    private static JSONObject sourceSummary(SourceResult s) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", s.ok);
        o.put("error", s.error == null ? "" : s.error);
        o.put("rawCount", s.rawCount);
        o.put("matched", s.releases.size());
        return o;
    }

    private static JSONObject buildModule(Context ctx, UpdateRegistry.Module m,
                                          SourceResult gh, SourceResult gitee) throws Exception {
        InstalledInfo ins = installedInfo(ctx, m.pkg);
        Release bestGh = pickBest(gh.releases, m);
        Release bestGitee = pickBest(gitee.releases, m);
        Release best = better(bestGh, bestGitee);

        JSONObject o = new JSONObject();
        o.put("id", m.id);
        o.put("name", m.name);
        o.put("packageName", m.pkg);
        o.put("installed", ins.installed);
        o.put("installedVersionCode", ins.versionCode);
        o.put("installedVersionName", ins.versionName);
        o.put("installedSignerSha256", ins.signer);

        String status;
        JSONObject latest = null;
        if (best != null) {
            latest = new JSONObject();
            latest.put("versionCode", best.versionCode);
            latest.put("versionName", best.versionName);
            latest.put("tag", best.tag);
            latest.put("prerelease", best.prerelease);
            latest.put("channel", best.prerelease ? "experimental" : "stable");
            latest.put("publishedAt", best.publishedAt == null ? "" : best.publishedAt);
            latest.put("apkName", best.apkName == null ? "" : best.apkName);
            latest.put("size", best.apkSize);
            latest.put("sha256", best.sha256 == null ? "" : best.sha256);
            // 合并两平台同版本 release，优先 Gitee（国内车机网络通常更稳），再 GitHub 兜底
            JSONArray downloads = new JSONArray();
            addDownload(downloads, bestGitee, best);
            addDownload(downloads, bestGh, best);
            if (downloads.length() == 0) addDownload(downloads, best, best);
            latest.put("downloads", downloads);
            o.put("latest", latest);
        } else {
            o.put("latest", JSONObject.NULL);
        }

        if (best == null) {
            status = "NO_RELEASE";
        } else if (!ins.installed) {
            status = "NOT_INSTALLED";
        } else if (best.versionCode > ins.versionCode) {
            status = "UPDATE_AVAILABLE";
        } else if (best.versionCode < ins.versionCode) {
            status = "LOCAL_NEWER";
        } else {
            status = "UP_TO_DATE";
        }
        o.put("status", status);
        o.put("updateAvailable", "UPDATE_AVAILABLE".equals(status) || "NOT_INSTALLED".equals(status));
        o.put("sources", sourcesFor(gh, gitee));
        return o;
    }

    private static JSONObject sourcesFor(SourceResult gh, SourceResult gitee) throws Exception {
        JSONObject s = new JSONObject();
        s.put("github", gh.ok ? "ok" : ("error: " + gh.error));
        s.put("gitee", gitee.ok ? "ok" : ("error: " + gitee.error));
        return s;
    }

    private static void addDownload(JSONArray arr, Release r, Release best) throws Exception {
        if (r == null || r.apkUrl == null || r.apkUrl.isEmpty()) return;
        // 只合并同版本（versionCode + versionName）的 release
        if (r.versionCode != best.versionCode || !r.versionName.equals(best.versionName)) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject d = arr.getJSONObject(i);
            if (r.platform.equals(d.optString("platform"))) return;
        }
        JSONObject d = new JSONObject();
        d.put("platform", r.platform);
        d.put("url", r.apkUrl);
        d.put("shaUrl", r.shaUrl == null ? "" : r.shaUrl);
        d.put("sha256", r.sha256 == null ? "" : r.sha256);
        d.put("apkName", r.apkName == null ? "" : r.apkName);
        d.put("size", r.apkSize);
        arr.put(d);
    }

    private static Release pickBest(List<Release> list, UpdateRegistry.Module m) {
        Release best = null;
        for (Release r : list) {
            if (!m.id.equals(r.moduleId)) continue;
            if (r.apkUrl == null || r.apkUrl.isEmpty()) continue;
            if (best == null || compareRelease(r, best) > 0) best = r;
        }
        return best;
    }

    private static Release better(Release a, Release b) {
        if (a == null) return b;
        if (b == null) return a;
        return compareRelease(a, b) >= 0 ? a : b;
    }

    private static int compareRelease(Release a, Release b) {
        if (a.versionCode != b.versionCode) return Integer.compare(a.versionCode, b.versionCode);
        if (a.expNo != b.expNo) return Integer.compare(a.expNo, b.expNo);
        boolean ar = a.apkSize > 0 || (a.sha256 != null && !a.sha256.isEmpty());
        boolean br = b.apkSize > 0 || (b.sha256 != null && !b.sha256.isEmpty());
        if (ar != br) return ar ? 1 : -1;
        return Long.compare(a.publishedMs, b.publishedMs);
    }

    private static InstalledInfo installedInfo(Context ctx, String pkg) {
        InstalledInfo info = new InstalledInfo();
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            info.installed = true;
            info.versionCode = (int) (Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
            info.versionName = pi.versionName == null ? "" : pi.versionName;
            if (pi.signatures != null && pi.signatures.length > 0) {
                info.signer = sha256Hex(pi.signatures[0].toByteArray());
            }
        } catch (Throwable ignored) {
            info.installed = false;
        }
        return info;
    }

    // ══════════════════════════════════════════════════════════
    // 远端抓取与解析
    // ══════════════════════════════════════════════════════════

    private static SourceResult fetchReleases(Context ctx, String platform) {
        SourceResult res = new SourceResult();
        res.platform = platform;
        String url;
        if (UpdateRegistry.PLATFORM_GITHUB.equals(platform)) {
            url = "https://api.github.com/repos/" + UpdateRegistry.GITHUB_OWNER + "/"
                    + UpdateRegistry.GITHUB_REPO + "/releases?per_page=30";
        } else {
            url = "https://gitee.com/api/v5/repos/" + UpdateRegistry.GITEE_OWNER + "/"
                    + UpdateRegistry.GITEE_REPO + "/releases?per_page=30";
        }
        try {
            String json = httpGetString(url, MAX_JSON_BYTES);
            JSONArray arr = new JSONArray(json);
            res.rawCount = arr.length();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                Release rel = parseRelease(platform, r);
                if (rel != null) res.releases.add(rel);
            }
            res.ok = true;
        } catch (Throwable t) {
            res.ok = false;
            res.error = String.valueOf(t);
            Log.w(TAG, "fetch " + platform + " failed: " + t);
        }
        return res;
    }

    private static Release parseRelease(String platform, JSONObject r) {
        String tag = r.optString("tag_name", "");
        UpdateRegistry.Module mod = moduleForTag(tag);
        if (mod == null) return null;
        if (r.optBoolean("draft", false)) return null;

        String rest = tag.substring(mod.tagPrefix.length());
        Matcher vm = TAG_VER_RE.matcher(rest);
        if (!vm.matches()) return null;
        String versionName = vm.group(1);
        int expNo = 0;
        try { if (vm.group(2) != null) expNo = Integer.parseInt(vm.group(2)); } catch (Throwable ignored) { }
        String body = r.optString("body", "");
        int versionCode = parseVersionCode(body, versionName, expNo);

        Release rel = new Release();
        rel.platform = platform;
        rel.moduleId = mod.id;
        rel.tag = tag;
        rel.versionName = versionName;
        rel.versionCode = versionCode;
        rel.expNo = expNo;
        rel.prerelease = r.optBoolean("prerelease", false) || rest.contains("-exp.");
        rel.publishedAt = r.optString("published_at", r.optString("created_at", ""));
        rel.publishedMs = parseTimeMs(rel.publishedAt);
        rel.body = body;

        JSONArray assets = r.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                String lower = name.toLowerCase(Locale.US);
                String url = a.optString("browser_download_url", "");
                if (lower.endsWith(".apk") && name.startsWith(mod.assetPrefix)) {
                    rel.apkUrl = url;
                    rel.apkName = name;
                    rel.apkSize = a.optLong("size", 0);
                    String digest = a.optString("digest", "");
                    if (digest.startsWith("sha256:")) rel.sha256 = digest.substring(7);
                } else if (name.equals("SHA256SUMS.txt")) {
                    rel.shaUrl = url;
                }
            }
        }
        return rel;
    }

    private static UpdateRegistry.Module moduleForTag(String tag) {
        for (UpdateRegistry.Module m : UpdateRegistry.MODULES) {
            if (tag.startsWith(m.tagPrefix)) return m;
        }
        return null;
    }

    /** 优先从 release body 的 c11-release JSON 或 versionCode 表格读；缺失时按版本号推导。 */
    static int parseVersionCode(String body, String versionName, int expNo) {
        if (body != null) {
            Matcher m = Pattern.compile("(?s)c11-release\\s*(\\{.*?\\})").matcher(body);
            if (m.find()) {
                try {
                    JSONObject o = new JSONObject(m.group(1));
                    if (o.has("versionCode")) return o.optInt("versionCode", 0);
                } catch (Throwable ignored) { }
            }
            Matcher cm = VER_CODE_RE.matcher(body);
            if (cm.find()) {
                try {
                    int v = Integer.parseInt(cm.group(1));
                    if (v > 0) return v;
                } catch (Throwable ignored) { }
            }
        }
        // 兜底：major*1_000_000 + minor*1000 + patch；实验号不再叠加（仅用于没有 metadata 的旧 release）
        try {
            String[] p = versionName.split("\\.");
            int major = Integer.parseInt(p[0]);
            int minor = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            int patch = p.length > 2 ? Integer.parseInt(p[2]) : 0;
            return major * 1000000 + minor * 1000 + patch;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long parseTimeMs(String s) {
        if (s == null || s.isEmpty()) return 0L;
        try {
            // API 26+：2026-12-17T04:18:12Z / 2026-12-17T12:18:12+08:00
            return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    // ══════════════════════════════════════════════════════════
    // 下载 / 校验 / 提交系统安装器
    // ══════════════════════════════════════════════════════════

    /**
     * 下载并提交系统安装器（用户必须在车机屏幕确认安装；本方法不会静默安装）。
     * @param module check() 返回的某个模块 JSONObject
     */
    public static JSONObject downloadAndInstall(Context ctx, JSONObject module, Progress progress) {
        JSONObject out = new JSONObject();
        File part = null;
        try {
            String id = module.optString("id", "");
            UpdateRegistry.Module mod = UpdateRegistry.byId(id);
            if (mod == null) throw new Exception("未知模块: " + id);
            JSONObject latest = module.optJSONObject("latest");
            if (latest == null) throw new Exception("该模块暂无发布");
            JSONArray downloads = latest.optJSONArray("downloads");
            if (downloads == null || downloads.length() == 0) throw new Exception("发布中没有 APK 资产");
            String apkName = latest.optString("apkName", mod.assetPrefix + "update.apk");
            int wantCode = latest.optInt("versionCode", 0);
            String wantVer = latest.optString("versionName", "");
            String relSha = latest.optString("sha256", "");

            InstalledInfo ins = installedInfo(ctx, mod.pkg);
            if (ins.installed && wantCode > 0 && wantCode <= ins.versionCode) {
                throw new Exception("已安装相同或更新版本，无需更新");
            }
            if (ins.installed && wantCode > 0 && wantCode == ins.versionCode && !wantVer.isEmpty()
                    && wantVer.equals(ins.versionName)) {
                throw new Exception("已是最新版本");
            }

            File dir = new File(ctx.getCacheDir(), "updates/" + id);
            if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建更新缓存目录");
            File apkFile = new File(dir, sanitize(apkName));
            String lastErr = "";
            for (int i = 0; i < downloads.length(); i++) {
                JSONObject d = downloads.optJSONObject(i);
                if (d == null) continue;
                String plat = d.optString("platform", "?");
                String url = d.optString("url", "");
                String shaUrl = d.optString("shaUrl", "");
                String dsha = d.optString("sha256", "");
                part = new File(dir, sanitize(apkName) + ".part");
                try {
                    if (part.exists()) part.delete();
                    if (!isAllowedDownloadUrl(url)) throw new Exception("下载地址不在允许域名: " + url);
                    progress.onProgress("meta", 0, "从 " + plat + " 获取校验信息…");
                    String expected = "";
                    if (shaUrl != null && !shaUrl.isEmpty() && isAllowedDownloadUrl(shaUrl)) {
                        try {
                            String sums = httpGetString(shaUrl, 256 * 1024);
                            expected = parseShaSums(sums, apkName);
                        } catch (Throwable t) {
                            Log.w(TAG, "fetch " + plat + " SHA256SUMS failed: " + t);
                        }
                    }
                    if ((expected == null || expected.isEmpty()) && dsha != null && !dsha.isEmpty()) expected = dsha;
                    if ((expected == null || expected.isEmpty()) && relSha != null && !relSha.isEmpty()) expected = relSha;
                    if (expected == null || expected.length() != 64) throw new Exception("发布未提供 SHA-256 校验值");
                    expected = expected.toLowerCase(Locale.US);

                    progress.onProgress("download", 0, "从 " + plat + " 下载 " + apkName + "…");
                    downloadFile(url, part, expected, progress);
                    if (apkFile.exists()) apkFile.delete();
                    part.renameTo(apkFile);
                    if (!apkFile.exists() || apkFile.length() == 0) throw new Exception("保存 APK 失败");

                    progress.onProgress("verify", 90, "校验 APK 包名/版本/签名…");
                    verifyApk(ctx, apkFile, mod, ins, wantCode, wantVer);

                    progress.onProgress("install", 95, "开始一键安装（静默优先，失败回退系统安装器）…");
                    com.c11.cartool.install.InstallEngine.Progress ip =
                            new com.c11.cartool.install.InstallEngine.Progress() {
                                @Override public void onProgress(String phase, int percent, String msg) {
                                    progress.onProgress(phase, percent, msg);
                                }
                            };
                    com.c11.cartool.install.InstallEngine.Result ir =
                            com.c11.cartool.install.InstallEngine.installBlocking(
                                    ctx, apkFile.getAbsolutePath(), "auto", ip);
                    out.put("success", ir.ok);
                    out.put("status", ir.status);
                    out.put("message", ir.message);
                    out.put("modeUsed", ir.modeUsed);
                    out.put("attempts", ir.attempts);
                    out.put("jobId", ir.jobId);
                    out.put("platform", plat);
                    if (ir.ok) return out;
                    throw new Exception(ir.message);
                } catch (Throwable t) {
                    lastErr = plat + ": " + t.getMessage();
                    Log.w(TAG, "download/install attempt via " + plat + " failed: " + t);
                    try { if (part != null && part.exists()) part.delete(); } catch (Throwable ignored) { }
                }
            }
            throw new Exception("所有下载源均失败（" + lastErr + "）");
        } catch (Throwable t) {
            try {
                out.put("success", false);
                out.put("status", "FAILED");
                out.put("message", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) { }
            return out;
        }
    }

    private static void verifyApk(Context ctx, File apkFile, UpdateRegistry.Module mod,
                                  InstalledInfo ins, int wantCode, String wantVer) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo ai = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (ai == null) throw new Exception("APK 解析失败（文件损坏或不是有效安装包）");
        if (!mod.pkg.equals(ai.packageName)) throw new Exception("包名不符: " + ai.packageName + " != " + mod.pkg);
        int acode = (int) (Build.VERSION.SDK_INT >= 28 ? ai.getLongVersionCode() : ai.versionCode);
        if (wantCode > 0 && acode != wantCode) throw new Exception("versionCode 不符: APK=" + acode + " 发布=" + wantCode);
        if (ins.installed && wantCode > 0 && acode <= ins.versionCode) throw new Exception("APK 版本不高于已安装版本");
        if (ai.signatures == null || ai.signatures.length == 0) throw new Exception("APK 无签名信息");
        String signer = sha256Hex(ai.signatures[0].toByteArray());
        String expect = ins.installed ? ins.signer : mod.expectedCertSha256;
        if (expect != null && !expect.isEmpty() && !expect.equalsIgnoreCase(signer)) {
            throw new Exception("签名证书不匹配，拒绝安装（期望 " + expect.substring(0, 12) + "…，实际 "
                    + signer.substring(0, 12) + "…）");
        }
    }

    /** [2026-12-22] 公开给 InstallEngine 作为系统安装器确认兜底（PackageInstaller 会话 + 用户确认）。 */
    public static void commitInstall(Context ctx, File apkFile) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apkFile.length());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = null;
        try {
            session = installer.openSession(sessionId);
            try (InputStream in = new FileInputStream(apkFile);
                 OutputStream out = session.openWrite("base.apk", 0, apkFile.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent status = new Intent(UpdateInstallReceiver.ACTION_STATUS).setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, status, PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pi.getIntentSender());
        } catch (Throwable t) {
            try { if (session != null) session.abandon(); } catch (Throwable ignored) { }
            throw t;
        } finally {
            try { if (session != null) session.close(); } catch (Throwable ignored) { }
        }
    }

    // ══════════════════════════════════════════════════════════
    // HTTP / 校验工具
    // ══════════════════════════════════════════════════════════

    private static boolean isAllowedDownloadUrl(String url) {
        if (url == null) return false;
        try {
            URL u = new URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(Locale.US);
            return h.equals("gitee.com") || h.equals("github.com")
                    || h.equals("objects.githubusercontent.com")
                    || h.equals("release-assets.githubusercontent.com")
                    || h.endsWith(".githubusercontent.com");
        } catch (Throwable t) {
            return false;
        }
    }

    private static String httpGetString(String urlStr, int maxBytes) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "C11Privilege-UpdateCenter/0.1");
            conn.setRequestProperty("Accept", "application/json, application/vnd.github+json, text/plain, */*");
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) throw new Exception("HTTP " + code);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) throw new Exception("响应过大");
                bos.write(buf, 0, n);
            }
            String text = bos.toString("UTF-8");
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code + ": " + trim(text, 120));
            return text;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            if (conn != null) conn.disconnect();
        }
    }

    private static void downloadFile(String urlStr, File part, String expectedSha, Progress progress) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream fos = null;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "C11Privilege-UpdateCenter/0.1");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            long total = conn.getContentLengthLong();
            if (total > MAX_APK_BYTES) throw new Exception("APK 过大: " + total);
            in = conn.getInputStream();
            fos = new FileOutputStream(part);
            byte[] buf = new byte[64 * 1024];
            long got = 0;
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                got += n;
                if (got > MAX_APK_BYTES) throw new Exception("下载超过大小上限");
                fos.write(buf, 0, n);
                md.update(buf, 0, n);
                if (total > 0) {
                    int pct = (int) Math.min(88, got * 88 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        progress.onProgress("download", pct, "下载中 " + pct + "%（" + fmtBytes(got) + " / " + fmtBytes(total) + "）");
                    }
                }
            }
            fos.flush();
            fos.close();
            fos = null;
            String actual = hex(md.digest());
            if (!actual.equalsIgnoreCase(expectedSha)) {
                throw new Exception("SHA-256 校验失败（期望 " + expectedSha.substring(0, 12) + "…，实际 "
                        + actual.substring(0, 12) + "…）");
            }
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            if (conn != null) conn.disconnect();
        }
    }

    static String parseShaSums(String text, String apkName) {
        if (text == null) return "";
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            String[] p = t.split("\\s+");
            if (p.length < 2) continue;
            String hash = p[0];
            String name = p[1];
            if (name.startsWith("*")) name = name.substring(1);
            if (name.equals(apkName) && hash.matches("[0-9a-fA-F]{64}")) return hash.toLowerCase(Locale.US);
        }
        return "";
    }

    private static String sha256Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Throwable t) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String sanitize(String name) {
        if (name == null) return "update.apk";
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public static String fmtBytes(long b) {
        if (b <= 0) return "?";
        if (b >= 1024L * 1024L) return String.format(Locale.US, "%.2fMB", b / (1024.0 * 1024.0));
        if (b >= 1024L) return String.format(Locale.US, "%.1fKB", b / 1024.0);
        return b + "B";
    }
}
