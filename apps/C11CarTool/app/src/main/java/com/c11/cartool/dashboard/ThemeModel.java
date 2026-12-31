package com.c11.cartool.dashboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自定义仪表主题（.cpdash.json）的模型与校验（对齐车迹助手主题规范 v1.16）。
 *
 * <p>{@link #parse(String)} 解析并校验主题；任何不合法之处抛出带中文原因的 {@link Exception}。
 * 对于「当前引擎不认识的图层类型」等可安全降级的问题只记录到 {@link #warnings}，不拒绝加载，
 * 渲染器会忽略这些图层而不是崩溃。</p>
 */
public final class ThemeModel {
    /** 当前支持的引擎版本。 */
    public static final String ENGINE_VERSION = "1.19";
    public static final int ENGINE_VERSION_CODE = 119;

    /** 固定逻辑画布尺寸（8:3）。 */
    public static final double CANVAS_W = 2048, CANVAS_H = 768;

    public static final int MAX_FILE_BYTES = 3 * 1024 * 1024;
    public static final int MAX_ASSETS = 8;
    public static final int MAX_ASSET_BYTES = ThemeAssetPolicy.MAX_ASSET_BYTES;
    public static final int MAX_SINGLE_SCENE_LAYERS = 500;
    public static final int MAX_DUAL_TOTAL_LAYERS = 1000;
    public static final int MAX_GROUP_DEPTH = 4;
    public static final int MAX_SVG_PATH_CHARS = 8192;

    // ---- 公共字段（供 DashboardActivity / ThemeRenderer 直接读取） ----
    public JSONObject raw;
    public String id, name, author, version, minEngineVersion;
    public String scene = "driving";
    public double designW = CANVAS_W, designH = CANVAS_H;
    public JSONObject tokens, paramsDefaults;
    public JSONArray params, layers;
    public JSONObject assets;
    /** 可选的地图投屏窗口定义（引擎不负责绘制地图，仅保留给宿主使用）。 */
    public JSONObject mirror;

    /** 主题中不致命但被降级/忽略的问题（未知图层类型、数值越界等）。 */
    public final List<String> warnings = new ArrayList<String>();

    private ThemeModel() { }

    // ------------------------------------------------------------------ 入口

    /**
     * 解析并校验主题 JSON 文本。
     *
     * @throws Exception 带中文原因；消息可直接展示给用户
     */
    public static ThemeModel parse(String json) throws Exception {
        if (json == null) throw new Exception("主题内容为空");
        String text = json.trim();
        if (text.isEmpty()) throw new Exception("主题内容为空");
        int byteLen = text.getBytes(StandardCharsets.UTF_8).length;
        if (byteLen > MAX_FILE_BYTES) {
            throw new Exception("主题文件超过 3 MB 体积上限（当前约 " + ((byteLen + 512 * 1024) / (1024 * 1024)) + " MB）");
        }
        JSONObject obj;
        try {
            obj = new JSONObject(text);
        } catch (JSONException e) {
            throw new Exception("主题 JSON 语法错误：" + e.getMessage());
        } catch (RuntimeException e) {
            throw new Exception("主题 JSON 语法错误：" + e.getMessage());
        }
        return fromJson(obj);
    }

    /** 从已解析的 JSONObject 构建并校验主题。 */
    public static ThemeModel parse(JSONObject obj) throws Exception {
        return fromJson(obj);
    }

    /** 同 {@link #parse(JSONObject)}。 */
    public static ThemeModel fromJson(JSONObject obj) throws Exception {
        if (obj == null) throw new Exception("主题内容为空");
        ThemeModel m = new ThemeModel();
        m.raw = obj;
        m.warnings.clear();

        // 1) schemaVersion
        Object sv = obj.opt("schemaVersion");
        if (!(sv instanceof Number) || ((Number) sv).doubleValue() != 1.0) {
            throw new Exception("schemaVersion 必须为 1（当前引擎 v" + ENGINE_VERSION + "）");
        }

        // 2) minEngineVersion
        Object mv = obj.opt("minEngineVersion");
        String minVer;
        if (mv == null || mv == JSONObject.NULL || String.valueOf(mv).trim().isEmpty()) {
            minVer = "1.0";
        } else {
            minVer = String.valueOf(mv).trim();
            int code = parseEngineVersionCode(minVer);
            if (code < 0) {
                throw new Exception("minEngineVersion 格式无效：" + minVer + "（须为主.次 格式，如 1.2）");
            }
            if (code > ENGINE_VERSION_CODE) {
                throw new Exception("该主题需要引擎 v" + minVer + " 及以上（当前引擎 v" + ENGINE_VERSION + "）");
            }
            if (code < 100) {
                throw new Exception("minEngineVersion 不受支持：" + minVer + "（最低为 1.0，当前引擎 v" + ENGINE_VERSION + "）");
            }
        }
        m.minEngineVersion = minVer;

        // 3) meta
        Object mo = obj.opt("meta");
        if (!(mo instanceof JSONObject)) throw new Exception("缺少 meta 对象");
        JSONObject meta = (JSONObject) mo;
        Object idv = meta.opt("id");
        if (!(idv instanceof String)) {
            throw new Exception("meta.id 必须以字母或数字开头，且仅含 1~64 位字母/数字/下划线/短横线");
        }
        String id = (String) idv;
        if (!ID_RE.matcher(id).matches()) {
            throw new Exception("meta.id 必须以字母或数字开头，且仅含 1~64 位字母/数字/下划线/短横线");
        }
        if (RESERVED_ID_RE.matcher(id).matches()) {
            throw new Exception("meta.id 不得与内置保留标识重名：" + id);
        }
        m.id = id;
        Object nv = meta.opt("name");
        if (!(nv instanceof String) || ((String) nv).trim().isEmpty()) {
            throw new Exception("meta.name 不能为空");
        }
        String name = (String) nv;
        if (name.length() > 48) {
            throw new Exception("meta.name 不能超过 48 字（当前 " + name.length() + " 字）");
        }
        m.name = name;
        m.author = safeString(meta.opt("author"), "");
        m.version = safeString(meta.opt("version"), "1.0");

        // 4) scene
        String sc = safeString(meta.opt("scene"), "driving").trim().toLowerCase(Locale.US);
        if (sc.isEmpty()) sc = "driving";
        if (!"driving".equals(sc) && !"charging".equals(sc) && !"dual".equals(sc)) {
            throw new Exception("meta.scene 必须是 driving、charging 或 dual（当前 " + sc + "）");
        }
        m.scene = sc;

        // 5) tokens
        JSONObject toks = new JSONObject();
        Object to = obj.opt("tokens");
        if (to != null && to != JSONObject.NULL) {
            if (!(to instanceof JSONObject)) {
                m.warnings.add("tokens 不是对象，已忽略");
            } else {
                toks = (JSONObject) to;
                checkTokenGroup(m, toks, "dark");
                checkTokenGroup(m, toks, "light");
            }
        }
        m.tokens = toks;

        // 6) params
        m.paramsDefaults = new JSONObject();
        m.params = new JSONArray();
        Object po = obj.opt("params");
        if (po != null && po != JSONObject.NULL) {
            if (!(po instanceof JSONArray)) throw new Exception("params 必须是数组");
            m.params = validateParams(m, (JSONArray) po);
        }

        // 7) assets（先于图层校验，image 图层会引用）
        m.assets = new JSONObject();
        Object ao = obj.opt("assets");
        if (ao != null && ao != JSONObject.NULL) {
            if (!(ao instanceof JSONObject)) throw new Exception("assets 必须是对象");
            JSONObject assets = (JSONObject) ao;
            validateAssets(assets);
            m.assets = assets;
        }

        // 8) mirror（可选，仅保存）
        Object mi = obj.opt("mirror");
        if (mi instanceof JSONObject) m.mirror = (JSONObject) mi;

        // 9) layers
        Object lo = obj.opt("layers");
        if (!(lo instanceof JSONArray)) throw new Exception("layers 不能为空");
        JSONArray layers = (JSONArray) lo;
        if (layers.length() == 0) throw new Exception("layers 不能为空");
        m.layers = layers;
        boolean isDual = "dual".equals(m.scene);
        Stats stats = new Stats();
        checkLayers(m, layers, 0, "", isDual, stats, "layers");
        if (isDual) {
            int drivingTotal = stats.shared + stats.drivingOnly;
            int chargingTotal = stats.shared + stats.chargingOnly;
            if (drivingTotal > MAX_SINGLE_SCENE_LAYERS) {
                throw new Exception("dual 场景行车视图层数超过单场景上限（最多 " + MAX_SINGLE_SCENE_LAYERS + " 层，当前 行车 "
                        + stats.drivingOnly + (stats.shared > 0 ? " + 公共 " + stats.shared + " = " + drivingTotal : "") + " 层）");
            }
            if (chargingTotal > MAX_SINGLE_SCENE_LAYERS) {
                throw new Exception("dual 场景充电视图层数超过单场景上限（最多 " + MAX_SINGLE_SCENE_LAYERS + " 层，当前 充电 "
                        + stats.chargingOnly + (stats.shared > 0 ? " + 公共 " + stats.shared + " = " + chargingTotal : "") + " 层）");
            }
        }
        return m;
    }

    // ------------------------------------------------------------------ 版本

    /** 解析 "主.次" 版本号为整数编码（1.16 → 116）；格式无效返回 -1。 */
    public static int parseEngineVersionCode(String v) {
        if (v == null) return -1;
        Matcher mat = VERSION_RE.matcher(v.trim());
        if (!mat.matches()) return -1;
        try {
            int major = Integer.parseInt(mat.group(1));
            int minor = Integer.parseInt(mat.group(2));
            if (minor >= 100) return -1;
            return major * 100 + minor;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 当前引擎（v1.16）是否支持该 minEngineVersion。 */
    public static boolean isSupportedVersion(String v) {
        int code = parseEngineVersionCode(v);
        return code >= 100 && code <= ENGINE_VERSION_CODE;
    }

    // ------------------------------------------------------------------ 校验实现

    private static final Pattern ID_RE = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$");
    private static final Pattern RESERVED_ID_RE = Pattern.compile("^builtin_style_[1-4]$");
    private static final Pattern VERSION_RE = Pattern.compile("^(\\d+)\\.(\\d+)$");
    private static final Pattern PARAM_KEY_RE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,63}$");

    /** 引擎认识的图层类型（v1.16）。 */
    public static final Set<String> SUPPORTED_TYPES = new HashSet<String>(java.util.Arrays.asList(
            "group",
            "rect", "line", "linear", "circle", "polygon", "linear_gradient", "radial_gradient", "text", "svg_path", "image",
            "progress_bar", "arc_gauge", "tick_ring", "needle", "path_gauge", "sparkline", "wave_ribbon", "particle_field",
            "widget_battery_icon", "widget_light_bar", "widget_gear_strip", "widget_fault_badges",
            "widget_navi_card", "widget_maneuver", "widget_traffic_light", "widget_lane_bar", "widget_tire_car",
            "widget_cruise_status",
            // [0.8.0-rc.26] 原生只读矢量可视化（Canvas 自绘，无外部图片依赖）
            "vehicle_steering", "vehicle_topview", "vehicle_chips", "vehicle_water_bg"
    ));

    private static final class Stats {
        int total, drivingOnly, chargingOnly, shared;
    }

    private static String safeString(Object v, String def) {
        if (v == null || v == JSONObject.NULL) return def;
        if (v instanceof String) return (String) v;
        return String.valueOf(v);
    }

    private static double numOf(JSONObject o, String key, double def) {
        if (o == null) return def;
        Object v = o.opt(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
        }
        if (v instanceof String) {
            try {
                return Double.parseDouble(((String) v).trim());
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }

    private static boolean has(JSONObject o, String key) {
        return o != null && o.has(key) && !o.isNull(key);
    }

    private static void checkTokenGroup(ThemeModel m, JSONObject toks, String group) {
        Object g = toks.opt(group);
        if (g == null || g == JSONObject.NULL) return;
        if (!(g instanceof JSONObject)) {
            m.warnings.add("tokens." + group + " 不是对象，已忽略");
            return;
        }
        JSONObject jo = (JSONObject) g;
        Iterator<String> it = jo.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = jo.opt(k);
            if (!(v instanceof String)) {
                m.warnings.add("tokens." + group + "." + k + " 不是颜色字符串，已忽略");
            }
        }
    }

    private static JSONArray validateParams(ThemeModel m, JSONArray arr) throws Exception {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<String>();
        if (arr.length() > 64) throw new Exception("params 数量不能超过 64 个（当前 " + arr.length() + " 个）");
        for (int i = 0; i < arr.length(); i++) {
            Object o = arr.opt(i);
            if (!(o instanceof JSONObject)) throw new Exception("params[" + i + "] 必须是 JSON 对象");
            JSONObject p = (JSONObject) o;
            Object kv = p.opt("key");
            if (!(kv instanceof String) || !PARAM_KEY_RE.matcher((String) kv).matches()) {
                throw new Exception("params[" + i + "].key 必须以字母或下划线开头，且仅含字母/数字/下划线");
            }
            String key = (String) kv;
            if (!seen.add(key)) throw new Exception("params 中存在重复的参数 key：" + key);
            String type = safeString(p.opt("type"), "select").trim().toLowerCase(Locale.US);
            if (!"select".equals(type) && !"color".equals(type) && !"bool".equals(type) && !"number".equals(type)) {
                throw new Exception("params[" + key + "].type 不受支持：" + type + "（仅支持 select/color/bool/number）");
            }
            if (!p.has("default") || p.isNull("default")) {
                throw new Exception("params[" + key + "] 缺少 default 默认值");
            }
            Object def = p.opt("default");
            JSONArray options = p.optJSONArray("options");
            if (options != null) {
                for (int k = 0; k < options.length(); k++) {
                    Object oo = options.opt(k);
                    if (!(oo instanceof JSONObject)) throw new Exception("params[" + key + "].options[" + k + "] 必须是对象");
                    JSONObject opt = (JSONObject) oo;
                    if (!opt.has("value") || opt.isNull("value")) {
                        throw new Exception("params[" + key + "].options[" + k + "] 缺少 value");
                    }
                    Object ot = opt.opt("tokens");
                    if (ot != null && ot != JSONObject.NULL && !(ot instanceof JSONObject)) {
                        throw new Exception("params[" + key + "].options[" + k + "].tokens 必须是对象");
                    }
                }
            }
            if ("bool".equals(type)) {
                if (!(def instanceof Boolean)) throw new Exception("params[" + key + "].default 必须为布尔值（bool 类型）");
            } else if ("number".equals(type)) {
                if (!(def instanceof Number)) throw new Exception("params[" + key + "].default 必须为数值（number 类型）");
                double d = ((Number) def).doubleValue();
                if (has(p, "min") && d < numOf(p, "min", Double.NEGATIVE_INFINITY)) {
                    throw new Exception("params[" + key + "].default 小于 min");
                }
                if (has(p, "max") && d > numOf(p, "max", Double.POSITIVE_INFINITY)) {
                    throw new Exception("params[" + key + "].default 大于 max");
                }
                if (has(p, "min") && has(p, "max") && numOf(p, "min", 0) > numOf(p, "max", 0)) {
                    throw new Exception("params[" + key + "].min 不能大于 max");
                }
            } else {
                // select / color：default 必须为字符串或数值；若声明了 options 则必须命中其中一项
                if (!(def instanceof String) && !(def instanceof Number)) {
                    throw new Exception("params[" + key + "].default 必须为字符串或数值（" + type + " 类型）");
                }
                if (options != null && options.length() > 0) {
                    boolean hit = false;
                    for (int k = 0; k < options.length(); k++) {
                        JSONObject opt = options.optJSONObject(k);
                        if (opt != null && String.valueOf(opt.opt("value")).equals(String.valueOf(def))) {
                            hit = true;
                            break;
                        }
                    }
                    if (!hit) throw new Exception("params[" + key + "].default 不在 options 中：" + def);
                } else if ("select".equals(type)) {
                    throw new Exception("params[" + key + "]（select 类型）缺少 options");
                }
            }
            Object label = p.opt("label");
            if (label != null && label != JSONObject.NULL && !(label instanceof String)) {
                m.warnings.add("params[" + key + "].label 不是字符串，已忽略");
            }
            out.put(p);
            m.paramsDefaults.put(key, def);
        }
        return out;
    }

    private static void validateAssets(JSONObject assets) throws Exception {
        int count = assets.length();
        if (count > MAX_ASSETS) throw new Exception("assets 最多支持 " + MAX_ASSETS + " 张图片（当前 " + count + " 张）");
        Iterator<String> it = assets.keys();
        while (it.hasNext()) {
            String key = it.next();
            Object v = assets.opt(key);
            if (!(v instanceof String)) throw new Exception("assets." + key + " 必须是 Data URI 字符串");
            String uri = ((String) v).trim();
            String low = uri.toLowerCase(Locale.US);
            if (low.startsWith("http://") || low.startsWith("https://") || low.startsWith("file://")) {
                throw new Exception("assets." + key + " 禁止使用外链 URL，请内嵌 Base64 Data URI");
            }
            try {
                // 统一严格策略：校验 MIME/Base64 字符与填充、编码长度上限，并核对解码后 ≤1MB。
                ThemeAssetPolicy.decodeDataUri(uri);
            } catch (IllegalArgumentException e) {
                throw new Exception("assets." + key + " " + e.getMessage());
            }
        }
    }

    private static String inferDualScenarioFromVisible(Object visObj) {
        if (!(visObj instanceof String)) return "";
        String vis = (String) visObj;
        if (vis.trim().isEmpty()) return "";
        String compact = vis.replaceAll("\\s+", "");
        if ("!vehicle.isPluggedIn".equals(compact)
                || "(!vehicle.isPluggedIn)".equals(compact)
                || "vehicle.isPluggedIn==false".equals(compact)
                || "false==vehicle.isPluggedIn".equals(compact)
                || "vehicle.isPluggedIn!=true".equals(compact)
                || "true!=vehicle.isPluggedIn".equals(compact)
                || compact.startsWith("!vehicle.isPluggedIn&&")
                || compact.startsWith("(!vehicle.isPluggedIn)&&")
                || compact.startsWith("vehicle.isPluggedIn==false&&")
                || compact.startsWith("(vehicle.isPluggedIn==false)&&")) {
            return "driving";
        }
        if ("vehicle.isPluggedIn".equals(compact)
                || "(vehicle.isPluggedIn)".equals(compact)
                || "vehicle.isPluggedIn==true".equals(compact)
                || "true==vehicle.isPluggedIn".equals(compact)
                || "vehicle.isPluggedIn!=false".equals(compact)
                || "false!=vehicle.isPluggedIn".equals(compact)
                || compact.startsWith("vehicle.isPluggedIn&&")
                || compact.startsWith("(vehicle.isPluggedIn)&&")
                || compact.startsWith("vehicle.isPluggedIn==true&&")
                || compact.startsWith("(vehicle.isPluggedIn==true)&&")) {
            return "charging";
        }
        return "";
    }

    private static void checkLayers(ThemeModel m, JSONArray arr, int depth, String inheritedScenario,
                                    boolean isDual, Stats stats, String path) throws Exception {
        if (depth > MAX_GROUP_DEPTH) {
            // 防御性上限：正常入口在创建更深 group 时已拒绝；不允许任何超过规范的递归继续。
            throw new Exception(path + " 嵌套超过 " + MAX_GROUP_DEPTH + " 层上限，已拒绝加载");
        }
        int maxTotal = isDual ? MAX_DUAL_TOTAL_LAYERS : MAX_SINGLE_SCENE_LAYERS;
        for (int i = 0; i < arr.length(); i++) {
            String lp = path + "[" + i + "]";
            Object o = arr.opt(i);
            if (!(o instanceof JSONObject)) throw new Exception(lp + " 必须是 JSON 对象");
            JSONObject l = (JSONObject) o;
            String explicit = "";
            Object scv = l.opt("scenario");
            if (scv instanceof String) explicit = ((String) scv).trim().toLowerCase(Locale.US);
            if (!explicit.isEmpty() && !"driving".equals(explicit) && !"charging".equals(explicit)) {
                throw new Exception(lp + ".scenario 仅支持 driving 或 charging");
            }
            if (!inheritedScenario.isEmpty() && !explicit.isEmpty() && !inheritedScenario.equals(explicit)) {
                throw new Exception(lp + ".scenario 与父级 group 冲突（父级 " + inheritedScenario + "，当前 " + explicit + "）");
            }
            String eff = !explicit.isEmpty() ? explicit : inheritedScenario;
            if (eff.isEmpty() && isDual && depth == 0) {
                eff = inferDualScenarioFromVisible(l.opt("visible"));
            }
            stats.total++;
            if (stats.total > maxTotal) {
                if (isDual) throw new Exception("dual 场景 layers 总数超过上限（最多 " + maxTotal + " 层）");
                throw new Exception("layers 总数超过 " + maxTotal + " 层上限");
            }
            if ("driving".equals(eff)) stats.drivingOnly++;
            else if ("charging".equals(eff)) stats.chargingOnly++;
            else stats.shared++;

            String rawType = safeString(l.opt("type"), "").trim().toLowerCase(Locale.US);
            if (rawType.isEmpty()) {
                m.warnings.add("图层 " + lp + " 缺少 type，已忽略");
                continue;
            }
            if (!SUPPORTED_TYPES.contains(rawType)) {
                m.warnings.add("图层 " + lp + "（id=" + safeString(l.opt("id"), "?") + "）类型 \"" + rawType + "\" 当前引擎 v"
                        + ENGINE_VERSION + " 不支持，已忽略");
                continue;
            }
            if ("group".equals(rawType)) {
                if (depth + 1 > MAX_GROUP_DEPTH) {
                    throw new Exception(lp + "（id=" + safeString(l.opt("id"), "?") + "）group 嵌套超过 "
                            + MAX_GROUP_DEPTH + " 层上限，已拒绝加载");
                }
                Object sub = l.opt("layers");
                if (sub instanceof JSONArray) {
                    checkLayers(m, (JSONArray) sub, depth + 1, eff, isDual, stats, lp + ".layers");
                } else if (sub != null && sub != JSONObject.NULL) {
                    m.warnings.add(lp + ".layers 不是数组，已按空组处理");
                }
                validateTransition(m, l, lp);
                validateFlicker(m, l, lp);
                validateClip(m, l, lp);
                validateRanges(m, l, lp, false);
                continue;
            }
            // --- 非 group 图层 ---
            if ("linear_gradient".equals(rawType) || "radial_gradient".equals(rawType)) {
                Object cols = l.opt("colors");
                if (!(cols instanceof JSONArray) || ((JSONArray) cols).length() < 2) {
                    throw new Exception(lp + "（" + rawType + "）渐变至少需要 2 个 colors");
                }
            }
            if ("svg_path".equals(rawType) || "path_gauge".equals(rawType)) {
                Object p = l.opt("path");
                if (!(p instanceof String) || ((String) p).trim().isEmpty()) {
                    throw new Exception(lp + "（" + rawType + "）缺少 path");
                }
                checkPathLength(m, (String) p, lp + ".path", true);
            }
            if ("svg_path".equals(rawType)) {
                Object fs = l.opt("fillGradient");
                if (fs != null && fs != JSONObject.NULL) {
                    if (!(fs instanceof JSONObject)) throw new Exception(lp + ".fillGradient 必须是对象");
                    JSONObject fg = (JSONObject) fs;
                    Object fc = fg.opt("colors");
                    if (!(fc instanceof JSONArray) || ((JSONArray) fc).length() < 2) {
                        throw new Exception(lp + ".fillGradient 至少需要 2 个 colors");
                    }
                }
            }
            if ("image".equals(rawType)) {
                Object asset = l.opt("asset");
                // assets.* 仍只允许内嵌 Data URI；image 图层另可引用随 APK 打包的 OEM 本地资源白名单，
                // 不接受任意路径、外链或未登记文件。
                if (!(asset instanceof String) || (!has(m.assets, (String) asset) && !OemAssets.isBuiltin((String) asset))) {
                    throw new Exception(lp + "（image）引用的 asset 不存在：" + (asset == null ? "(空)" : asset));
                }
            }
            if ("particle_field".equals(rawType)) {
                String em = safeString(l.opt("emitter"), "radial").toLowerCase(Locale.US);
                if (!"radial".equals(em) && !"rect".equals(em)) {
                    m.warnings.add(lp + ".emitter 仅支持 radial 或 rect（当前 " + em + "），已按 radial 处理");
                }
            }
            validateFlicker(m, l, lp);
            validateGradObject(m, l, "fillGradient", lp, true);
            validateGradObject(m, l, "fillGradientY", lp, true);
            validateClip(m, l, lp);
            validateTransition(m, l, lp);
            validateRanges(m, l, lp, "text".equals(rawType));
            if ("text".equals(rawType)) {
                Object spans = l.opt("spans");
                if (spans instanceof JSONArray) {
                    JSONArray sa = (JSONArray) spans;
                    for (int k = 0; k < sa.length(); k++) {
                        Object so = sa.opt(k);
                        if (!(so instanceof JSONObject)) {
                            m.warnings.add(lp + ".spans[" + k + "] 不是对象，已忽略");
                            continue;
                        }
                        JSONObject sp = (JSONObject) so;
                        checkNumericRange(m, sp, "size", 8, 400, lp + ".spans[" + k + "]", "文字字号");
                    }
                } else if (spans != null && spans != JSONObject.NULL) {
                    m.warnings.add(lp + ".spans 不是数组，已忽略");
                }
            }
            if ("tick_ring".equals(rawType)) {
                Object c = l.opt("count");
                if (!(c instanceof Number) || ((Number) c).intValue() <= 0) {
                    m.warnings.add(lp + ".count 缺失或非法，已按 40 处理");
                }
            }
        }
    }

    private static void validateGradObject(ThemeModel m, JSONObject l, String key, String lp, boolean strict) throws Exception {
        Object o = l.opt(key);
        if (o == null || o == JSONObject.NULL) return;
        if (!(o instanceof JSONObject)) {
            if (strict) throw new Exception(lp + "." + key + " 必须是对象");
            m.warnings.add(lp + "." + key + " 必须是对象，已忽略");
            return;
        }
        JSONObject g = (JSONObject) o;
        Object cols = g.opt("colors");
        if (!(cols instanceof JSONArray) || ((JSONArray) cols).length() < 2) {
            if (strict) throw new Exception(lp + "." + key + " 至少需要 2 个 colors");
            m.warnings.add(lp + "." + key + " 至少需要 2 个 colors，已忽略");
        }
    }

    private static void checkPathLength(ThemeModel m, String path, String where, boolean strict) throws Exception {
        if (path.length() > MAX_SVG_PATH_CHARS) {
            if (strict) throw new Exception(where + " 超过单条 " + MAX_SVG_PATH_CHARS + " 字符上限（当前 " + path.length() + " 字符）");
            m.warnings.add(where + " 超过 " + MAX_SVG_PATH_CHARS + " 字符上限，已忽略");
        }
    }

    private static void validateClip(ThemeModel m, JSONObject l, String lp) throws Exception {
        Object co = l.opt("clip");
        if (co == null || co == JSONObject.NULL) return;
        if (!(co instanceof JSONObject)) {
            m.warnings.add(lp + ".clip 不是对象，已忽略");
            return;
        }
        JSONObject clip = (JSONObject) co;
        String type = safeString(clip.opt("type"), "rect").trim().toLowerCase(Locale.US);
        if ("polygon".equals(type)) {
            Object pts = clip.opt("points");
            if (!(pts instanceof JSONArray) || ((JSONArray) pts).length() < 3) {
                throw new Exception(lp + ".clip.points 至少需要 3 个顶点");
            }
        } else if ("svg_path".equals(type)) {
            Object p = clip.opt("path");
            if (!(p instanceof String) || ((String) p).trim().isEmpty()) {
                throw new Exception(lp + ".clip（svg_path）缺少 path");
            }
            checkPathLength(m, (String) p, lp + ".clip.path", true);
        } else if (!"rect".equals(type)) {
            m.warnings.add(lp + ".clip.type 仅支持 rect/polygon/svg_path（当前 " + type + "），已忽略裁切");
        }
    }

    /** v1.17 丛发列表；shape / finite guards, out-of-range numeric values clamp instead of silently falling back to blink. */
    private static void validateFlicker(ThemeModel m, JSONObject l, String lp) throws Exception {
        JSONObject a = l.optJSONObject("anim");
        if (a == null) return;
        Object type = a.opt("type");
        if (!(type instanceof String) || !"flicker".equals(((String) type).trim().toLowerCase(Locale.US))) return;
        Object frames = a.opt("frames");
        if (!(frames instanceof JSONArray) || ((JSONArray) frames).length() < 1 || ((JSONArray) frames).length() > 32)
            throw new Exception(lp + ".anim.frames 必须是 1..32 组数组");
        JSONArray fs = (JSONArray) frames;
        for (int i = 0; i < fs.length(); i++) {
            Object raw = fs.opt(i);
            if (!(raw instanceof JSONArray) || ((JSONArray) raw).length() != 2) throw new Exception(lp + ".anim.frames[" + i + "] 必须是 [durationMs, alpha]");
            JSONArray pair = (JSONArray) raw;
            for (int j = 0; j < 2; j++) {
                Object v = pair.opt(j);
                if (!(v instanceof Number) || !Double.isFinite(((Number) v).doubleValue())) throw new Exception(lp + ".anim.frames[" + i + "][" + j + "] 必须为有限数值");
            }
        }
        for (String[] bounds : new String[][]{{"periodMs", "200", "60000"}, {"atMs", "-60000", "60000"}, {"base", "0", "1"}}) {
            Object v = a.opt(bounds[0]);
            if (v == null) continue;
            if (!(v instanceof Number) || !Double.isFinite(((Number) v).doubleValue())) throw new Exception(lp + ".anim." + bounds[0] + " 必须为有限数值");
            double value = ((Number) v).doubleValue();
            if (value < Double.parseDouble(bounds[1]) || value > Double.parseDouble(bounds[2])) m.warnings.add(lp + ".anim." + bounds[0] + " 将钳制到 " + bounds[1] + ".." + bounds[2]);
        }
    }

    private static void validateTransition(ThemeModel m, JSONObject l, String lp) throws Exception {
        Object to = l.opt("transition");
        if (to == null || to == JSONObject.NULL) return;
        if (!(to instanceof JSONObject)) {
            m.warnings.add(lp + ".transition 不是对象，已忽略");
            return;
        }
        JSONObject tr = (JSONObject) to;
        String trig = safeString(tr.opt("trigger"), "theme").trim().toLowerCase(Locale.US);
        if (!"theme".equals(trig) && !"visible".equals(trig) && !"both".equals(trig)) {
            throw new Exception(lp + ".transition.trigger 仅支持 theme | visible | both");
        }
        checkPhase(m, tr, "enter", lp);
        checkPhase(m, tr, "exit", lp);
    }

    private static void checkPhase(ThemeModel m, JSONObject tr, String name, String lp) throws Exception {
        Object po = tr.opt(name);
        if (po == null || po == JSONObject.NULL) return;
        if (!(po instanceof JSONObject)) {
            m.warnings.add(lp + ".transition." + name + " 不是对象，已忽略");
            return;
        }
        JSONObject cfg = (JSONObject) po;
        if (has(cfg, "durationMs")) {
            double d = numOf(cfg, "durationMs", 0);
            if (d < 0 || d > 5000) throw new Exception(lp + ".transition." + name + ".durationMs 超出 0..5000 范围（当前 " + d + "）");
        }
        if (has(cfg, "delayMs")) {
            double d = numOf(cfg, "delayMs", 0);
            if (d < 0 || d > 3000) throw new Exception(lp + ".transition." + name + ".delayMs 超出 0..3000 范围（当前 " + d + "）");
        }
    }

    private static void validateRanges(ThemeModel m, JSONObject l, String lp, boolean isText) {
        String id = safeString(l.opt("id"), "?");
        if (isText) checkNumericRange(m, l, "size", 8, 400, lp + "（" + id + "）", "text.size");
        checkNumericRange(m, l, "strokeWidth", 0, 80, lp + "（" + id + "）", "strokeWidth");
        checkNumericRange(m, l, "radius", 0, 2048, lp + "（" + id + "）", "radius");
        Object so = l.opt("shadow");
        if (so instanceof JSONObject) {
            checkNumericRange(m, (JSONObject) so, "radius", 0, 48, lp + "（" + id + "）.shadow", "shadow.radius");
        }
    }

    private static void checkNumericRange(ThemeModel m, JSONObject o, String key, double min, double max, String where, String label) {
        Object v = o.opt(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d < min || d > max) {
                m.warnings.add(where + "." + label + " = " + d + " 超出建议范围 " + (int) min + ".." + (int) max + "，渲染时将按边界处理");
            }
        }
    }
}
