package com.c11.cartool.dashboard;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.content.res.AssetManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 车友自定义仪表主题原生 Canvas 渲染引擎（对齐《车迹助手自定义仪表主题规范》v1.16）。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>固定逻辑画布 2048×768；{@link #draw(Canvas, long)} 会把逻辑画布等比缩放并居中到任意尺寸的 Canvas
 *       （默认 contain：完整显示并居中；{@link #setScaleMode(String)} 可切换 cover/fill 铺满裁切）。</li>
 *   <li>不负责采集车况数据：每次绘制调用 {@link DataSource#snapshot()} 获取 {@code vehicle.* / navi.* / media.* / sys.*} 键值；
 *       缺失键按 null 处理（文本模板输出空串，数值按 0/默认值，微件按「无数据」降级）。</li>
 *   <li>{@code param.*} 由渲染器按 {@link #setParam(String, Object)} 的当前值与参数默认值注入；
 *       选中参数项的 {@code tokens} 覆写会作用于深/浅色板（{@code sys.darkMode} 决定使用 dark 还是 light）。</li>
 *   <li>所有表达式经 {@link Expr} 预编译缓存求值；出错返回 null 并回退默认值，不向调用方抛异常。</li>
 *   <li>动画：{@code anim: spring/lerp} 数值平滑、{@code blink/pulse} 周期透明度、{@code spin} 持续旋转、
 *       {@code transition} 进场/可见性触发进出场、{@code wave_ribbon}、{@code particle_field}、{@code tipLine.pulse}、
 *       {@code glowPulse}、{@code cycle()} 轮显。{@link #needsAnimation(long)} 反映上一帧是否仍在动，
 *       Activity 可据此决定是否继续 invalidate；静态主题在数据不变时无需重绘。</li>
 *   <li>绘制过程对单个图层做异常隔离：未知/损坏的图层只跳过该层并记录一次日志，不影响其它图层。</li>
 * </ul>
 */
public final class ThemeRenderer {
    /** 车况数据源：每次 snapshot 返回当前 data map（key 形如 "vehicle.speedKmh"）。允许缺失键。 */
    public interface DataSource {
        Map<String, Object> snapshot();
    }

    private static final String TAG = "C11Theme";
    private static final float DW = 2048f, DH = 768f;

    /** 随 APK 打包的 OEM 本地资源由宿主注入 AssetManager；未注入时仅跳过本地图片层，不影响内嵌图片主题。 */
    private static volatile AssetManager sAssetManager;
    public static void setAssetManager(AssetManager am) { sAssetManager = am; }

    private static final int SLOT_DX = 0, SLOT_DY = 1, SLOT_SCALE = 2, SLOT_ROT = 3, SLOT_ALPHA = 4, SLOT_VAL = 5;
    private static final double EPS_DX = 0.2, EPS_SCALE = 0.002, EPS_ROT = 0.05, EPS_ALPHA = 0.02, EPS_VAL = 0.02;

    private static final JSONObject EMPTY_OBJ = new JSONObject();
    private static final Node[] NO_NODES = new Node[0];

    // ------------------------------------------------------------------ 编译后的图层节点

    private static final class Node {
        int ord;
        String type;
        String id;
        JSONObject raw;
        Node[] children;
        Path svgPath;       // svg_path / path_gauge 的路径
        Path clipSvgPath;   // clip.type=svg_path 的路径
        float pathLen = -1f;
        FlickerPolicy.Clip flicker;

        // anim spring/lerp 的逐属性平滑状态
        final double[] animCur = new double[6];
        final long[] animT = new long[6];
        int animInit = 0;
        boolean hasSpring;
        double springDurMs = 180;

        // sparkline 历史采样
        double[] spark;
        int sparkLen;
        long sparkLastMs;

        // transition 状态
        boolean hasOwnTr, hasThemeTr;
        boolean visInit, visLast, ownActive, ownExit;
        long ownStart;
        long lastSeenFrame = -1;

        boolean errLogged;
    }

    private static final class Grad {
        Shader shader;
        boolean ellipse;
        float cx, cy, rx, ry;
    }

    // ------------------------------------------------------------------ 成员

    private final ThemeModel model;
    private final DataSource dataSource;
    private final LinkedHashMap<String, Object> paramOverrides = new LinkedHashMap<String, Object>();
    private final LinkedHashMap<String, Object> paramValues = new LinkedHashMap<String, Object>();
    private final LinkedHashMap<String, JSONObject> paramDefs = new LinkedHashMap<String, JSONObject>();
    private final Node[] roots;

    private boolean fillMode = false;
    private int nextOrd = 0;

    // 帧状态
    private long nowMs;
    private long frameSeq = 0;
    private long birthMs = -1;
    public interface FxPainter { void draw(Canvas canvas); }
    private FxPainter fxPainter;
    public void setFxPainter(FxPainter p) { fxPainter = p; }
    private boolean dark = true;
    private boolean flickerEnabled = false, flickerTicker = false, flickerTimer = false;
    private long flickerClockMs = Long.MIN_VALUE, flickerFrameMs = 0;
    private boolean hasFlicker;
    public boolean hasDecorativeFlicker() { return hasFlicker; }
    private final FlickerPolicy.Clock flickerClock = new FlickerPolicy.Clock();
    /** 非告警装饰动效的 opt-in；不修改系统设置、安全提醒或现有帧率。 */
    public void setDecorativeMotion(boolean enabled) { flickerEnabled = enabled; }
    /** 仅原生宿主：通过每秒的样式采样更新有限数量的主题装饰透明度。 */
    public void setFlickerTicker(boolean enabled) { flickerTicker = enabled; }
    /** 是否已启用了当前宿主的低频看门狗；仅在当前 Activity/overlay 存活且可见时生效。 */
    public boolean hasFlickerTimer() { return flickerTimer; }
    public void startFlickerTimer() { flickerTimer = true; }
    public void stopFlickerTimer() { flickerTimer = false; }
    private boolean chargingScene = false;
    private int particleTotal = 0;
    private boolean springActive, animSeen, transitionActive, cycleUsed;
    private final boolean[] cycleFlag = new boolean[1];

    // 表达式求值上下文
    private final HashMap<String, Object> work = new HashMap<String, Object>();
    private final HashMap<String, String> effTokens = new HashMap<String, String>();

    // 复用绘制对象
    private final Paint fillPaint = new Paint();
    private final Paint strokePaint = new Paint();
    private final Paint textPaint = new Paint();
    private final Paint imagePaint = new Paint();
    private final Path scratchA = new Path();
    private final Path scratchB = new Path();
    private final Path scratchClip = new Path();
    private final RectF scratchRect = new RectF();
    private final Rect scratchSrc = new Rect();
    private final Rect scratchDst = new Rect();
    private final float[] pxBuf = new float[136];
    private final float[] pyBuf = new float[136];
    private final float[] pvBuf = new float[136];
    private final HashMap<String, Typeface> typefaceCache = new HashMap<String, Typeface>();
    private final HashMap<String, Bitmap> bitmapCache = new HashMap<String, Bitmap>();
    private final HashMap<String, Bitmap> imageBlurCache = new HashMap<String, Bitmap>();
    private final MediaColorFadePolicy.Smoother mediaCoverColorFade = new MediaColorFadePolicy.Smoother();
    private final MediaColorFadePolicy.Smoother mediaCoverAltFade = new MediaColorFadePolicy.Smoother();

    // 帧内临时量（单线程绘制，避免每帧分配）
    private float pvx, pvy;
    private final double[] trOut = new double[8];
    private boolean trSweepOverride;

    /** 最近一次 onTouch 的逻辑画布坐标（供宿主扩展交互使用；核心主题无强制交互）。 */
    private float lastTouchX = -1f, lastTouchY = -1f;

    // ------------------------------------------------------------------ 构造 / 公共 API

    public ThemeRenderer(ThemeModel model, DataSource dataSource) {
        if (model == null) throw new IllegalArgumentException("model == null");
        this.model = model;
        this.dataSource = dataSource;
        // 参数定义与默认值
        JSONArray defs = model.params;
        if (defs != null) {
            for (int i = 0; i < defs.length(); i++) {
                JSONObject p = defs.optJSONObject(i);
                if (p == null) continue;
                String key = rawStr(p, "key", null);
                if (key == null || key.isEmpty()) continue;
                paramDefs.put(key, p);
                Object def = p.opt("default");
                if (def == JSONObject.NULL) def = null;
                paramValues.put(key, def);
            }
        }
        this.roots = buildNodes(model.layers, 0);
    }

    /** 是否仍在动画中（上一帧仍有弹簧/闪烁/旋转/流光/过渡/cycle 轮显在推进）。 */
    public boolean needsAnimation(long nowMs) {
        return springActive || cycleUsed || animSeen || transitionActive;
    }

    /** 设置参数当前值（会按参数类型做轻度规范化；未知 key 也可写入并注入 param.key）。 */
    public void setParam(String key, Object value) {
        if (key == null || key.isEmpty()) return;
        JSONObject def = paramDefs.get(key);
        Object v = coerceParam(def, value);
        paramOverrides.put(key, v);
        paramValues.put(key, v);
    }

    /** 当前全部参数值（声明过的参数按声明顺序 + 额外写入的 key）。 */
    public Map<String, Object> getParamValues() {
        return new LinkedHashMap<String, Object>(paramValues);
    }

    /** 恢复全部参数为主题声明中的 default。 */
    public void resetParams() {
        paramOverrides.clear();
        paramValues.clear();
        JSONArray defs = model.params;
        if (defs != null) {
            for (int i = 0; i < defs.length(); i++) {
                JSONObject p = defs.optJSONObject(i);
                if (p == null) continue;
                String key = rawStr(p, "key", null);
                if (key == null || key.isEmpty()) continue;
                Object def = p.opt("default");
                if (def == JSONObject.NULL) def = null;
                paramValues.put(key, def);
            }
        }
    }

    /** 主题声明的可调参数定义（即 ThemeModel.params）。 */
    public JSONArray paramDefs() {
        return model.params != null ? model.params : new JSONArray();
    }

    /**
     * 触摸事件（逻辑画布坐标 x/y，已由宿主转换或直接使用）。主题规范没有强制交互热点，
     * 这里仅记录最近一次触摸位置，供宿主做扩展交互。
     */
    public void onTouch(float x, float y) {
        lastTouchX = x;
        lastTouchY = y;
    }

    /** 最近一次 onTouch 的逻辑 x（未触摸过为 -1）。 */
    public float getLastTouchX() { return lastTouchX; }

    /** 最近一次 onTouch 的逻辑 y（未触摸过为 -1）。 */
    public float getLastTouchY() { return lastTouchY; }

    /**
     * 设置缩放模式："contain"（默认，完整显示并居中）| "cover"/"fill"（铺满裁切）。
     */
    public void setScaleMode(String mode) {
        fillMode = "fill".equalsIgnoreCase(mode) || "cover".equalsIgnoreCase(mode);
    }

    // ------------------------------------------------------------------ 节点编译

    private Node[] buildNodes(JSONArray arr, int depth) {
        if (arr == null) return NO_NODES;
        // 解析阶段已拒绝超限 group；渲染器再次防御，避免任何手工构造模型触发深层递归。
        if (depth > ThemeModel.MAX_GROUP_DEPTH) return NO_NODES;
        ArrayList<Node> list = new ArrayList<Node>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject l = arr.optJSONObject(i);
            if (l == null) continue;
            String type = rawStr(l, "type", "").trim().toLowerCase(Locale.US);
            if (!ThemeModel.SUPPORTED_TYPES.contains(type)) continue; // 未知类型已在 ThemeModel 中给出 warning，这里安全忽略
            Node n = new Node();
            n.ord = nextOrd++;
            n.type = type;
            n.id = rawStr(l, "id", "");
            n.raw = l;
            n.flicker = FlickerPolicy.compile(l.optJSONObject("anim"));
            if (n.flicker != null && n.flicker.count > 0) hasFlicker = true;
            JSONObject anim = l.optJSONObject("anim");
            if (anim != null) {
                String at = rawStr(anim, "type", "").trim().toLowerCase(Locale.US);
                if ("spring".equals(at) || "lerp".equals(at)) {
                    n.hasSpring = true;
                    double dur = rawNum(anim, "durationMs", 180);
                    n.springDurMs = dur > 0 ? dur : 180;
                }
            }
            if ("group".equals(type)) {
                JSONArray sub = l.optJSONArray("layers");
                n.children = sub != null ? buildNodes(sub, depth + 1) : NO_NODES;
            }
            if ("svg_path".equals(type) || "path_gauge".equals(type)) {
                String d = rawStr(l, "path", "");
                if (!d.isEmpty()) n.svgPath = SvgPathParser.parse(d);
            }
            JSONObject clip = l.optJSONObject("clip");
            if (clip != null && "svg_path".equalsIgnoreCase(rawStr(clip, "type", "rect").trim())) {
                String d = rawStr(clip, "path", "");
                if (!d.isEmpty()) n.clipSvgPath = SvgPathParser.parse(d);
            }
            JSONObject tr = l.optJSONObject("transition");
            if (tr != null) {
                String trig = rawStr(tr, "trigger", "theme").trim().toLowerCase(Locale.US);
                if (trig.isEmpty()) trig = "theme";
                n.hasOwnTr = "visible".equals(trig) || "both".equals(trig);
                n.hasThemeTr = "theme".equals(trig) || "both".equals(trig);
            }
            list.add(n);
        }
        return list.toArray(new Node[list.size()]);
    }

    // ------------------------------------------------------------------ 参数规范化

    private Object coerceParam(JSONObject def, Object value) {
        if (def == null) return value;
        String type = rawStr(def, "type", "select").trim().toLowerCase(Locale.US);
        Object dflt = def.opt("default");
        if (dflt == JSONObject.NULL) dflt = null;
        if (value == null) return dflt;
        if ("bool".equals(type)) {
            if (value instanceof Boolean) return value;
            if (value instanceof Number) return ((Number) value).doubleValue() != 0;
            String s = String.valueOf(value).trim();
            return "true".equalsIgnoreCase(s) || "1".equals(s);
        }
        if ("number".equals(type)) {
            double d = Expr.num(value, Double.NaN);
            if (Double.isNaN(d)) return dflt;
            if (has(def, "min")) d = Math.max(rawNum(def, "min", d), d);
            if (has(def, "max")) d = Math.min(rawNum(def, "max", d), d);
            return Double.valueOf(d);
        }
        // select / color：尽量保留 options 中声明的原始值类型
        JSONArray options = def.optJSONArray("options");
        if (options != null) {
            String want = String.valueOf(value);
            for (int i = 0; i < options.length(); i++) {
                JSONObject o = options.optJSONObject(i);
                if (o == null) continue;
                Object ov = o.opt("value");
                if (ov != null && String.valueOf(ov).equals(want)) return ov;
            }
        }
        return value instanceof String ? value : String.valueOf(value);
    }

    // ------------------------------------------------------------------ 帧入口

    /**
     * 绘制一帧。canvas 尺寸任意：内部把 2048×768 逻辑画布等比缩放居中绘制。
     *
     * @param canvas 目标画布（不清空画布背景；超出逻辑画布的区域在 contain 模式下用主题底色填充）
     * @param nowMs  单调时间（毫秒，建议 SystemClock.uptimeMillis()），用于动画/轮显/过渡
     */
    public void draw(Canvas canvas, long nowMs) {
        if (canvas == null) return;
        final long t = nowMs > 0 ? nowMs : SystemClock.uptimeMillis();
        this.nowMs = t;
        frameSeq++;
        if (birthMs < 0) birthMs = t;
        springActive = false;
        animSeen = false;
        transitionActive = false;
        cycleFlag[0] = false;
        particleTotal = 0;
        if (flickerEnabled && flickerTicker && t != flickerClockMs) {
            // 低频 sampler 使用相位相对于本渲染实例启动；手动重绘只采样同相位，不会提前切帧。
            if (flickerClockMs == Long.MIN_VALUE) flickerClock.start(t);
            else flickerClock.advance(t);
            flickerFrameMs = flickerClock.localAt(t);
            flickerClockMs = t;
        }

        // 1) 取数据快照并构建求值上下文
        Map<String, Object> snap = null;
        if (dataSource != null) {
            try {
                snap = dataSource.snapshot();
            } catch (RuntimeException e) {
                snap = null;
            }
        }
        work.clear();
        if (snap != null) {
            for (Map.Entry<String, Object> e : snap.entrySet()) {
                if (e.getKey() != null) work.put(e.getKey(), e.getValue());
            }
        }
        // param.* 始终以渲染器当前值为准
        for (Map.Entry<String, Object> e : paramValues.entrySet()) {
            work.put("param." + e.getKey(), e.getValue());
        }
        work.put(Expr.KEY_NOW_MS, Long.valueOf(t));
        applyMediaColorFade(t);
        Object dm = work.get("sys.darkMode");
        dark = dm == null ? true : Expr.isTruthy(dm);
        chargingScene = "charging".equalsIgnoreCase(model.scene)
                || Expr.isTruthy(work.get("vehicle.isPluggedIn"))
                || Expr.isTruthy(work.get("vehicle.isCharging"));
        buildEffectiveTokens();

        // 2) 画布适配
        int save = canvas.save();
        try {
            float cw = canvas.getWidth();
            float ch = canvas.getHeight();
            if (cw <= 0 || ch <= 0) { cw = 1920f; ch = 720f; }
            float sx = cw / DW, sy = ch / DH;
            float s = fillMode ? Math.max(sx, sy) : Math.min(sx, sy);
            if (!(s > 0) || Float.isNaN(s)) s = 1f;
            float ox = (cw - DW * s) * 0.5f;
            float oy = (ch - DH * s) * 0.5f;
            if (Math.abs(ox) > 0.5f || Math.abs(oy) > 0.5f) {
                fillLetterbox(canvas, cw, ch, ox, oy, DW * s, DH * s);
            }
            canvas.translate(ox, oy);
            canvas.scale(s, s);
            canvas.clipRect(0f, 0f, DW, DH);
            Node[] rs = roots;
            boolean fxDone = false;
            for (int i = 0; i < rs.length; i++) {
                if (!fxDone && fxPainter != null && "text".equals(rs[i].type)) {
                    try { fxPainter.draw(canvas); } catch (Throwable ignored) { }
                    fxDone = true;
                }
                drawNode(canvas, rs[i]);
            }
            if (!fxDone && fxPainter != null) { try { fxPainter.draw(canvas); } catch (Throwable ignored) { } }
        } catch (RuntimeException e) {
            try { Log.w(TAG, "主题帧绘制异常: " + e, e); } catch (Throwable ignored) { }
        } finally {
            canvas.restoreToCount(save);
        }
        cycleUsed = cycleFlag[0];
    }

    /**
     * v1.21 媒体封面主/次色自动缓动：在表达式求值前用平滑后的颜色覆盖 media.coverColor/Alt，
     * 切歌 760ms 指数过渡；无歌保留旧色 900ms 后清空；过渡/保留期驱动继续重绘。
     * 当前底座无真实媒体源时 raw 为空/hasTrack=false，不改变主题原有空值表现。
     */
    private void applyMediaColorFade(long nowMs) {
        boolean hasTrack = Expr.isTruthy(work.get("media.hasTrack"));
        Object rc = work.get("media.coverColor");
        Object ra = work.get("media.coverColorAlt");
        String rawC = (rc == null || rc == JSONObject.NULL) ? "" : String.valueOf(rc);
        String rawA = (ra == null || ra == JSONObject.NULL) ? "" : String.valueOf(ra);
        mediaCoverColorFade.accept(nowMs, rawC, hasTrack);
        mediaCoverAltFade.accept(nowMs, rawA, hasTrack);
        String c = mediaCoverColorFade.valueStringAt(nowMs);
        String a = mediaCoverAltFade.valueStringAt(nowMs);
        work.put("media.coverColor", c);
        work.put("media.coverColorAlt", a);
        if (mediaCoverColorFade.activeOrHolding(nowMs) || mediaCoverAltFade.activeOrHolding(nowMs)) {
            springActive = true;
        }
    }

    private void buildEffectiveTokens() {
        effTokens.clear();
        JSONObject toks = model.tokens;
        if (toks != null) {
            JSONObject base = toks.optJSONObject(dark ? "dark" : "light");
            if (base == null) base = toks.optJSONObject(dark ? "light" : "dark");
            if (base != null) {
                JSONArray names = base.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String k = names.optString(i, null);
                        if (k == null) continue;
                        Object v = base.opt(k);
                        if (v instanceof String) effTokens.put(k, (String) v);
                    }
                }
            }
        }
        // 参数选项 tokens 覆写（color / select 均可）
        for (Map.Entry<String, JSONObject> e : paramDefs.entrySet()) {
            JSONObject p = e.getValue();
            JSONArray options = p.optJSONArray("options");
            if (options == null) continue;
            Object cur = paramValues.get(e.getKey());
            if (cur == null) continue;
            String want = String.valueOf(cur);
            for (int i = 0; i < options.length(); i++) {
                JSONObject o = options.optJSONObject(i);
                if (o == null) continue;
                Object ov = o.opt("value");
                if (ov == null || !String.valueOf(ov).equals(want)) continue;
                JSONObject tk = o.optJSONObject("tokens");
                if (tk != null) {
                    JSONArray tn = tk.names();
                    if (tn != null) {
                        for (int k = 0; k < tn.length(); k++) {
                            String name = tn.optString(k, null);
                            Object tv = name != null ? tk.opt(name) : null;
                            if (name != null && tv instanceof String) effTokens.put(name, (String) tv);
                        }
                    }
                }
                break;
            }
        }
    }

    private void fillLetterbox(Canvas c, float cw, float ch, float ox, float oy, float vw, float vh) {
        int bg = 0xFF000000;
        String tk = effTokens.get("bg");
        if (tk == null) tk = effTokens.get("bgBase");
        if (tk == null) tk = effTokens.get("bgMid");
        if (tk != null) bg = parseColor(tk, bg);
        if (Color.alpha(bg) == 0) bg = dark ? 0xFF000000 : 0xFFF2F4F8;
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(false);
        p.setStyle(Paint.Style.FILL);
        p.setColor(bg);
        if (oy > 0.5f) c.drawRect(0f, 0f, cw, oy, p);
        if (oy + vh < ch - 0.5f) c.drawRect(0f, oy + vh, cw, ch, p);
        if (ox > 0.5f) c.drawRect(0f, oy, ox, oy + vh, p);
        if (ox + vw < cw - 0.5f) c.drawRect(ox + vw, oy, cw, oy + vh, p);
    }

    // ------------------------------------------------------------------ 图层通用流程（visible / transition / anim / clip）

    private void drawNode(Canvas c, Node n) {
        final JSONObject l = n.raw;
        final int save = c.save();
        try {
            boolean vis = evalVisible(l);
            final long frame = frameSeq;

            // ---- 1) visible 翻转触发的图层级进出场（v1.13 trigger: visible / both）
            boolean ownActive = false, ownExit = false;
            long ownElapsed = 0;
            if (n.hasOwnTr) {
                if (!n.visInit || n.lastSeenFrame != frame - 1) {
                    n.visInit = true;
                    n.visLast = vis;
                    n.ownActive = false;
                } else if (vis != n.visLast) {
                    n.visLast = vis;
                    n.ownActive = true;
                    n.ownExit = !vis;
                    n.ownStart = nowMs;
                }
                if (n.ownActive) {
                    long el = nowMs - n.ownStart;
                    if (el < 0) el = 0;
                    long total = trTotalMs(l, n.ownExit);
                    if (el >= total) {
                        n.ownActive = false;
                        if (!vis) {
                            n.lastSeenFrame = frame;
                            return;
                        }
                    } else {
                        ownActive = true;
                        ownElapsed = el;
                    }
                }
                n.lastSeenFrame = frame;
            }
            if (!vis && !ownActive) return;

            // ---- 2) 状态驱动的动态 offsetX / offsetY / scale / rotate（v1.11 / v1.12）
            double dynDx = 0, dynDy = 0, dynScale = 1, dynRot = 0;
            if (has(l, "offsetX")) {
                double raw = clamp(evalNum(l, "offsetX", 0), -4096, 4096);
                dynDx = sample(n, SLOT_DX, raw, EPS_DX);
            }
            if (has(l, "offsetY")) {
                double raw = clamp(evalNum(l, "offsetY", 0), -4096, 4096);
                dynDy = sample(n, SLOT_DY, raw, EPS_DX);
            }
            if (has(l, "scale")) {
                double raw = clamp(evalNum(l, "scale", 1), 0.01, 8);
                dynScale = Math.max(0.01, sample(n, SLOT_SCALE, raw, EPS_SCALE));
            }
            if (has(l, "rotate")) {
                double raw = clamp(evalNum(l, "rotate", 0), -360, 360);
                dynRot = sample(n, SLOT_ROT, raw, EPS_ROT);
            }

            // ---- 3) 主题级进场（首次绘制起播；trigger: theme / both）
            long themeElapsed = birthMs >= 0 ? nowMs - birthMs : 0;
            if (themeElapsed < 0) themeElapsed = 0;
            boolean themeActive = false;
            if (n.hasThemeTr && vis && !ownActive) {
                themeActive = themeElapsed < trTotalMs(l, false);
            }

            double trAlpha = 1, trDx = 0, trDy = 0, trScale = 1, trRot = 0;
            trSweepOverride = false;
            boolean hasTr = false;
            if (ownActive || themeActive) {
                // 先标记过渡仍在进行：即使本帧因 delay/fromAlpha=0 被跳过，needsAnimation 也必须继续驱动下一帧
                transitionActive = true;
                boolean isExit = ownActive ? ownExit : false;
                long el = ownActive ? ownElapsed : themeElapsed;
                evalLayerTransition(l, isExit, el, dynRot);
                if (trOut[7] > 0.5) return; // 透明度已为 0：本帧跳过
                trAlpha = trOut[0];
                trDx = trOut[1];
                trDy = trOut[2];
                trScale = trOut[3];
                trRot = trOut[4];
                hasTr = true;
            }

            // ---- 4) 透明度：transition × blink/pulse × alpha
            float alpha = 1f;
            if (hasTr) alpha *= (float) clamp(trAlpha, 0, 1);
            JSONObject anim = l.optJSONObject("anim");
            String animType = anim != null ? rawStr(anim, "type", "").trim().toLowerCase(Locale.US) : "";
            if (n.flicker != null && flickerEnabled && n.flicker.count > 0) {
                // 低频 ticker 精确用本帧局部时钟；否则保持更细粒度的每帧采样。
                long clock = flickerClockMs == Long.MIN_VALUE ? FlickerPolicy.mod(nowMs, 1000L) : flickerFrameMs;
                alpha *= FlickerPolicy.alphaAt(n.flicker, clock);
            } else if ("blink".equals(animType) || "pulse".equals(animType)) {
                animSeen = true;
                long p = Math.max(120L, Math.round(rawNum(anim, "periodMs", 700)));
                long ph = nowMs % p;
                if (ph < 0) ph += p;
                if ("blink".equals(animType)) {
                    alpha *= (ph < p / 2) ? 1f : 0.12f;
                } else {
                    alpha *= (float) (0.55 + 0.45 * Math.sin(ph / (double) p * Math.PI * 2));
                }
            }
            if (has(l, "alpha")) {
                double aRaw = clamp(evalNum(l, "alpha", 1), 0, 1);
                alpha *= (float) clamp(sample(n, SLOT_ALPHA, aRaw, EPS_ALPHA), 0, 1);
            }
            if (n.flicker != null && n.flicker.count == 0) alpha = 0f;
            if (alpha <= 0.003f) return;

            // ---- 5) 变换（与预览器/车机一致的顺序：transition → 动态偏移 → scale/rotate → spin）
            if (hasTr) {
                if (trDx != 0 || trDy != 0) c.translate((float) trDx, (float) trDy);
                if (trScale != 1 || trRot != 0) {
                    c.translate(pvx, pvy);
                    if (trRot != 0) c.rotate((float) trRot);
                    if (trScale != 1) c.scale((float) trScale, (float) trScale);
                    c.translate(-pvx, -pvy);
                }
            }
            if (Math.abs(dynDx) > 0.01 || Math.abs(dynDy) > 0.01) {
                c.translate((float) dynDx, (float) dynDy);
            }
            if (Math.abs(dynScale - 1) > 0.001 || (!trSweepOverride && Math.abs(dynRot) > 0.01)) {
                resolvePivot(l);
                c.translate(pvx, pvy);
                if (Math.abs(dynRot) > 0.01) c.rotate((float) dynRot);
                if (Math.abs(dynScale - 1) > 0.001) c.scale((float) dynScale, (float) dynScale);
                c.translate(-pvx, -pvy);
            }
            if ("spin".equals(animType)) {
                animSeen = true;
                long p = Math.max(200L, Math.round(rawNum(anim, "periodMs", 8000)));
                long ph = nowMs % p;
                if (ph < 0) ph += p;
                double frac = ph / (double) p;
                boolean ccw = "ccw".equalsIgnoreCase(rawStr(anim, "direction", "cw").trim());
                double deg = rawNum(anim, "startAngle", 0) + (ccw ? -frac * 360.0 : frac * 360.0);
                float spx, spy;
                if (has(anim, "pivotX") && has(anim, "pivotY")) {
                    spx = (float) rawNum(anim, "pivotX", 0);
                    spy = (float) rawNum(anim, "pivotY", 0);
                } else {
                    double cxv = rawNum(l, "cx", 0), cyv = rawNum(l, "cy", 0);
                    if (cxv != 0 || cyv != 0) {
                        spx = (float) cxv;
                        spy = (float) cyv;
                    } else {
                        spx = (float) (rawNum(l, "x", 0) + rawNum(l, "w", 0) / 2.0);
                        spy = (float) (rawNum(l, "y", 0) + rawNum(l, "h", 0) / 2.0);
                    }
                }
                c.translate(spx, spy);
                c.rotate((float) deg);
                c.translate(-spx, -spy);
            }

            // ---- 6) 图层整体透明度（saveLayerAlpha 统一作用于填充/描边/文字/子图层）
            if (alpha < 0.999f) {
                int a255 = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
                c.saveLayerAlpha(null, a255);
            }

            // ---- 7) 裁切
            applyClip(c, l, n);

            // ---- 8) 绘制
            if ("group".equals(n.type)) {
                Node[] kids = n.children;
                if (kids != null) {
                    for (int i = 0; i < kids.length; i++) drawNode(c, kids[i]);
                }
            } else {
                drawPrimitive(c, n);
            }
        } catch (RuntimeException e) {
            if (!n.errLogged) {
                n.errLogged = true;
                try {
                    Log.w(TAG, "图层绘制异常已跳过（type=" + n.type + ", id=" + n.id + "）：" + e, e);
                } catch (Throwable ignored) { }
            }
        } finally {
            c.restoreToCount(save);
        }
    }

    private void drawPrimitive(Canvas c, Node n) {
        final JSONObject l = n.raw;
        switch (n.type) {
            case "rect": drawRect(c, l); break;
            case "line": case "linear": drawLine(c, l); break;
            case "circle": drawCircle(c, l); break;
            case "polygon": drawPolygon(c, l); break;
            case "linear_gradient": drawLinearGradientLayer(c, l); break;
            case "radial_gradient": drawRadialGradientLayer(c, l); break;
            case "svg_path": drawSvgPath(c, l, n); break;
            case "image": drawImage(c, l); break;
            case "text": drawTextLayer(c, l); break;
            case "progress_bar": drawProgressBar(c, l, n); break;
            case "arc_gauge": drawArcGauge(c, l, n); break;
            case "tick_ring": drawTickRing(c, l); break;
            case "needle": drawNeedle(c, l, n); break;
            case "sparkline": drawSparkline(c, l, n); break;
            case "path_gauge": drawPathGauge(c, l, n); break;
            case "wave_ribbon": drawWaveRibbon(c, l); break;
            case "particle_field": drawParticleField(c, l); break;
            case "widget_battery_icon": drawBatteryIcon(c, l); break;
            case "widget_light_bar": drawLightBar(c, l); break;
            case "widget_gear_strip": drawGearStrip(c, l); break;
            case "widget_fault_badges": drawFaultBadges(c, l); break;
            case "widget_navi_card": drawNaviCard(c, l); break;
            case "widget_maneuver": drawManeuver(c, l); break;
            case "widget_traffic_light": drawTrafficLight(c, l); break;
            case "widget_lane_bar": drawLaneBar(c, l); break;
            case "widget_tire_car": drawTireCar(c, l); break;
            case "widget_cruise_status": drawCruiseStatus(c, l); break;
            // [0.8.0-rc.26] 只读拟真矢量可视化：方向盘 / 车辆俯视图 / 顶栏状态 chips
            case "vehicle_steering": if (VehicleVisuals.drawSteering(c, l, work, nowMs)) animSeen = true; break;
            case "vehicle_topview": if (VehicleVisuals.drawTopView(c, l, work, nowMs)) animSeen = true; break;
                case "vehicle_water_bg": {
                    // 0.10.34：充电期间只显示充电动效，水池层关闭；充电结束自动恢复。
                    if (chargingScene || !MotionFxPolicy.waterVisible(work.get("vehicle.extCharging"))) break;
                    double target = SteeringHorizonPolicy.pose(work.get("vehicle.steeringAngle"), rawNum(l, "maxAngle", 360)).bankDeg;
                    double tilt = sample(n, SLOT_ROT, target, 0.05);
                    if (VehicleVisuals.drawWaterBackground(c, l, work, (float) tilt, nowMs)) animSeen = true;
                    break;
                }
            case "vehicle_chips": VehicleVisuals.drawChips(c, l, work, nowMs); break;
            default: break;
        }
    }

    private void applyClip(Canvas c, JSONObject l, Node n) {
        JSONObject clip = l.optJSONObject("clip");
        if (clip == null) return;
        String ct = rawStr(clip, "type", "rect").trim().toLowerCase(Locale.US);
        if ("polygon".equals(ct)) {
            JSONArray pts = clip.optJSONArray("points");
            if (pts == null || pts.length() < 3) return;
            Path p = scratchClip;
            p.reset();
            boolean started = false;
            for (int i = 0; i < pts.length(); i++) {
                JSONArray pt = pts.optJSONArray(i);
                if (pt == null || pt.length() < 2) continue;
                float x = (float) Expr.num(pt.opt(0), 0), y = (float) Expr.num(pt.opt(1), 0);
                if (!started) { p.moveTo(x, y); started = true; } else p.lineTo(x, y);
            }
            if (!started) return;
            p.close();
            c.clipPath(p);
        } else if ("rect".equals(ct)) {
            float x = (float) rawNum(clip, "x", 0), y = (float) rawNum(clip, "y", 0);
            float w = (float) rawNum(clip, "w", 0), h = (float) rawNum(clip, "h", 0);
            if (w <= 0 || h <= 0) return;
            float cr = (float) clamp(rawNum(clip, "cornerRadius", 0), 0, Math.min(w, h) / 2.0);
            Path p = scratchClip;
            p.reset();
            p.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
            c.clipPath(p);
        } else if ("svg_path".equals(ct) && n.clipSvgPath != null) {
            int s = c.save();
            try {
                c.translate((float) rawNum(clip, "x", 0), (float) rawNum(clip, "y", 0));
                float w = (float) rawNum(clip, "w", 0), h = (float) rawNum(clip, "h", 0);
                if (w > 0 && h > 0) {
                    float vw = (float) rawNum(clip, "viewBoxW", 24), vh = (float) rawNum(clip, "viewBoxH", 24);
                    if (vw <= 0) vw = 24;
                    if (vh <= 0) vh = 24;
                    c.scale(w / vw, h / vh);
                }
                c.clipPath(n.clipSvgPath);
            } finally {
                c.restoreToCount(s);
            }
        }
    }

    // ------------------------------------------------------------------ anim spring/lerp 采样

    private double sample(Node n, int slot, double target, double eps) {
        if (!n.hasSpring) return target;
        int bit = 1 << slot;
        if ((n.animInit & bit) == 0) {
            n.animInit |= bit;
            n.animCur[slot] = target;
            n.animT[slot] = nowMs;
            return target;
        }
        long dt = nowMs - n.animT[slot];
        if (dt < 0) dt = 0;
        if (dt > 80) dt = 80;
        n.animT[slot] = nowMs;
        double tau = Math.max(20.0, n.springDurMs * 0.38);
        double cur = n.animCur[slot];
        cur += (target - cur) * (1.0 - Math.exp(-dt / tau));
        if (Math.abs(target - cur) < eps) {
            cur = target;
        } else {
            springActive = true;
        }
        n.animCur[slot] = cur;
        return cur;
    }

    // ------------------------------------------------------------------ transition（v1.6 / v1.13）

    private long trTotalMs(JSONObject l, boolean exit) {
        JSONObject tr = l.optJSONObject("transition");
        JSONObject cfg = tr != null ? tr.optJSONObject(exit ? "exit" : "enter") : null;
        if (!exit && cfg != null && TransitionSweepPolicy.sweep(cfg) != null) {
            return TransitionSweepPolicy.totalMs(cfg);
        }
        double dur = cfg != null ? rawNum(cfg, "durationMs", exit ? 360 : 560) : (exit ? 360 : 560);
        if (dur < 1) dur = 1;
        double delay = cfg != null ? Math.max(0, rawNum(cfg, "delayMs", 0)) : 0;
        return Math.round(delay + dur);
    }

    private void resolvePivot(JSONObject l) {
        if (has(l, "pivotX") && has(l, "pivotY")) {
            pvx = (float) rawNum(l, "pivotX", 0);
            pvy = (float) rawNum(l, "pivotY", 0);
        } else {
            double cxv = rawNum(l, "cx", 0), cyv = rawNum(l, "cy", 0);
            if (cxv != 0 || cyv != 0) {
                pvx = (float) cxv;
                pvy = (float) cyv;
            } else if (rawNum(l, "w", 0) != 0 || rawNum(l, "h", 0) != 0) {
                pvx = (float) (rawNum(l, "x", 0) + rawNum(l, "w", 0) / 2.0);
                pvy = (float) (rawNum(l, "y", 0) + rawNum(l, "h", 0) / 2.0);
            } else {
                pvx = DW / 2f;
                pvy = DH / 2f;
            }
        }
    }

    private void resolveTrPivot(JSONObject l, JSONObject tr) {
        if (tr != null && has(tr, "pivotX")) pvx = (float) rawNum(tr, "pivotX", 0);
        else {
            Object cxv = l.opt("cx");
            if (cxv instanceof Number) pvx = ((Number) cxv).floatValue();
            else if (l.has("x") && l.has("w")) pvx = (float) (rawNum(l, "x", 0) + rawNum(l, "w", 0) / 2.0);
            else pvx = DW / 2f;
        }
        if (tr != null && has(tr, "pivotY")) pvy = (float) rawNum(tr, "pivotY", 0);
        else {
            Object cyv = l.opt("cy");
            if (cyv instanceof Number) pvy = ((Number) cyv).floatValue();
            else if (l.has("y") && l.has("h")) pvy = (float) (rawNum(l, "y", 0) + rawNum(l, "h", 0) / 2.0);
            else pvy = DH / 2f;
        }
    }

    /** 计算过渡状态，结果写入 trOut[0..7]：alpha, dx, dy, scale, rotate, px, py, skip(1/0)。 */
    private void evalLayerTransition(JSONObject l, boolean exit, long elapsedMs, double realRotate) {
        JSONObject tr = l.optJSONObject("transition");
        JSONObject ent = tr != null ? tr.optJSONObject("enter") : null;
        JSONObject ext = tr != null ? tr.optJSONObject("exit") : null;
        if (ent == null) ent = EMPTY_OBJ;
        if (ext == null) ext = EMPTY_OBJ;
        resolveTrPivot(l, tr);
        float px = pvx, py = pvy;
        if (!exit) {
            JSONObject sw = TransitionSweepPolicy.sweep(ent);
            boolean sweepOn = sw != null;
            trSweepOverride = sweepOn;
            double delay = Math.max(0, rawNum(ent, "delayMs", 0));
            double dur = Math.max(1, rawNum(ent, "durationMs", 560));
            double fromScale = rawNum(ent, "fromScale", 1);
            double fromAlpha = rawNum(ent, "fromAlpha", 1);
            double fromX = rawNum(ent, "fromX", 0);
            double fromY = rawNum(ent, "fromY", 0);
            double fromRotate = rawNum(ent, "fromRotate", 0);
            if (elapsedMs < delay) {
                trOut[0] = fromAlpha; trOut[1] = fromX; trOut[2] = fromY; trOut[3] = fromScale;
                trOut[4] = sweepOn ? TransitionSweepPolicy.angleAt(ent, elapsedMs, realRotate) : fromRotate;
                trOut[5] = px; trOut[6] = py; trOut[7] = fromAlpha <= 0.005 ? 1 : 0;
                return;
            }
            double u = Math.min(1.0, (elapsedMs - delay) / dur);
            double p = evalEasing(rawStr(ent, "easing", "spring"), u, ent);
            double alphaU = Math.min(1.0, u * 1.8);
            double alphaVal = clamp(lerp(fromAlpha, 1.0, evalEasing("easeOut", alphaU, ent)), 0, 1);
            trOut[0] = alphaVal;
            trOut[1] = lerp(fromX, 0, p);
            trOut[2] = lerp(fromY, 0, p);
            trOut[3] = Math.max(0.02, lerp(fromScale, 1.0, p));
            trOut[4] = sweepOn ? TransitionSweepPolicy.angleAt(ent, elapsedMs, realRotate) : lerp(fromRotate, 0, p);
            trOut[5] = px;
            trOut[6] = py;
            trOut[7] = alphaVal <= 0.005 ? 1 : 0;
        } else {
            trSweepOverride = false;
            double delay = Math.max(0, rawNum(ext, "delayMs", 0));
            double dur = Math.max(1, rawNum(ext, "durationMs", 360));
            double toScale = has(ext, "toScale") ? rawNum(ext, "toScale", 1) : rawNum(ent, "fromScale", 1);
            double toAlpha = has(ext, "toAlpha") ? rawNum(ext, "toAlpha", 1) : rawNum(ent, "fromAlpha", 1);
            double toX = has(ext, "toX") ? rawNum(ext, "toX", 0) : rawNum(ent, "fromX", 0);
            double toY = has(ext, "toY") ? rawNum(ext, "toY", 0) : rawNum(ent, "fromY", 0);
            double toRotate = has(ext, "toRotate") ? rawNum(ext, "toRotate", 0) : rawNum(ent, "fromRotate", 0);
            if (elapsedMs < delay) {
                trOut[0] = 1; trOut[1] = 0; trOut[2] = 0; trOut[3] = 1; trOut[4] = 0;
                trOut[5] = px; trOut[6] = py; trOut[7] = 0;
                return;
            }
            double u = Math.min(1.0, (elapsedMs - delay) / dur);
            double p = evalEasing(rawStr(ext, "easing", "anticipate"), u, ext);
            double alphaVal = clamp(lerp(1.0, toAlpha, u * u), 0, 1);
            trOut[0] = alphaVal;
            trOut[1] = lerp(0, toX, p);
            trOut[2] = lerp(0, toY, p);
            trOut[3] = Math.max(0.02, lerp(1.0, toScale, p));
            trOut[4] = lerp(0, toRotate, p);
            trOut[5] = px;
            trOut[6] = py;
            trOut[7] = (u >= 1.0 && toAlpha <= 0.01) ? 1 : 0;
        }
    }

    private static double evalEasing(String name, double u, JSONObject cfg) {
        if (u <= 0) return 0;
        if (u >= 1) return 1;
        String n = name == null ? "" : name.trim();
        if ("linear".equals(n)) return u;
        if ("easeOut".equals(n)) return 1 - Math.pow(1 - u, 3);
        if ("easeIn".equals(n)) return u * u * u;
        if ("easeInOut".equals(n)) return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2.0;
        if ("overshoot".equals(n)) {
            double t = cfg != null ? rawNum(cfg, "overshoot", 1.7) : 1.7;
            double x = u - 1;
            return x * x * ((t + 1) * x + t) + 1;
        }
        if ("anticipate".equals(n)) {
            double t = cfg != null ? rawNum(cfg, "overshoot", 1.45) : 1.45;
            return u * u * ((t + 1) * u - t);
        }
        // spring / 默认
        double zeta = clamp(cfg != null ? rawNum(cfg, "damping", 0.58) : 0.58, 0.25, 0.99);
        double wn = clamp(cfg != null ? rawNum(cfg, "stiffness", 11.5) : 11.5, 4, 24);
        double wd = wn * Math.sqrt(1 - zeta * zeta);
        double decay = Math.exp(-zeta * wn * u);
        return 1 - decay * (Math.cos(wd * u) + (zeta / Math.sqrt(1 - zeta * zeta)) * Math.sin(wd * u));
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    // ------------------------------------------------------------------ 基础取值 / 颜色

    private static boolean has(JSONObject o, String key) {
        return o != null && o.has(key) && !o.isNull(key);
    }

    private static String rawStr(JSONObject o, String key, String def) {
        if (o == null) return def;
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return def;
        return String.valueOf(v);
    }

    private static double rawNum(JSONObject o, String key, double def) {
        if (o == null) return def;
        Object v = o.opt(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
        }
        if (v instanceof String) {
            try {
                double d = Double.parseDouble(((String) v).trim());
                return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }

    private static boolean rawBool(JSONObject o, String key, boolean def) {
        if (o == null) return def;
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return def;
    }

    private static double clamp(double v, double a, double b) {
        return v < a ? a : (v > b ? b : v);
    }

    /** 数值属性：JSON 数字直接取，字符串按表达式（缓存 AST）求值；失败/缺失返回 def。 */
    private double evalNum(JSONObject o, String key, double def) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return def;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
        }
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.isEmpty()) return def;
            Object r = Expr.evalTracked(s, work, effTokens, cycleFlag);
            if (r instanceof Number) {
                double d = ((Number) r).doubleValue();
                return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
            }
            if (r instanceof Boolean) return ((Boolean) r) ? 1 : 0;
            if (r != null) {
                try {
                    double d = Double.parseDouble(String.valueOf(r).trim());
                    return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
                } catch (NumberFormatException e) {
                    return def;
                }
            }
            return def;
        }
        return def;
    }

    private float fn(JSONObject o, String key, double def) {
        return (float) evalNum(o, key, def);
    }

    private boolean evalVisible(JSONObject l) {
        return evalBoolValue(l.opt("visible"), true);
    }

    private boolean evalBoolValue(Object v, boolean absentDefault) {
        if (v == null || v == JSONObject.NULL) return absentDefault;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return absentDefault;
        if ("true".equalsIgnoreCase(s)) return true;
        if ("false".equalsIgnoreCase(s)) return false;
        return Expr.isTruthy(Expr.evalTracked(s, work, effTokens, cycleFlag));
    }

    /** 解析颜色属性：支持 #RGB/#ARGB/#RRGGBB/#AARRGGBB、@token、以及 {{表达式}} 动态颜色。 */
    private int color(JSONObject o, String key, int fallback) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return fallback;
        if (v instanceof Number) {
            int n = ((Number) v).intValue();
            return Color.alpha(n) == 0 && n != 0 ? (0xFF000000 | n) : n;
        }
        return resolveColorString(String.valueOf(v), fallback);
    }

    private int resolveColorValue(Object v, int fallback) {
        if (v == null || v == JSONObject.NULL) return fallback;
        if (v instanceof Number) return ((Number) v).intValue();
        return resolveColorString(String.valueOf(v), fallback);
    }

    private int resolveColorString(String raw, int fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        if (s.indexOf("{{") >= 0) {
            s = Expr.evalTemplateTracked(s, work, effTokens, cycleFlag).trim();
            if (s.isEmpty()) return fallback;
        }
        return parseColor(s, fallback);
    }

    private int parseColor(String raw, int fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        for (int hop = 0; hop < 6; hop++) {
            if (s.isEmpty()) return fallback;
            if (s.startsWith("@")) {
                String tv = effTokens.get(s.substring(1));
                if (tv == null) return fallback;
                s = tv.trim();
                continue;
            }
            break;
        }
        if (s.startsWith("#")) {
            String h = s.substring(1);
            try {
                if (h.length() == 3) {
                    int r = Integer.parseInt(h.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(h.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(h.substring(2, 3), 16) * 17;
                    return 0xFF000000 | (r << 16) | (g << 8) | b;
                }
                if (h.length() == 4) {
                    int a = Integer.parseInt(h.substring(0, 1), 16) * 17;
                    int r = Integer.parseInt(h.substring(1, 2), 16) * 17;
                    int g = Integer.parseInt(h.substring(2, 3), 16) * 17;
                    int b = Integer.parseInt(h.substring(3, 4), 16) * 17;
                    return (a << 24) | (r << 16) | (g << 8) | b;
                }
                if (h.length() == 6) return 0xFF000000 | Integer.parseInt(h, 16);
                if (h.length() == 8) return (int) Long.parseLong(h, 16);
            } catch (NumberFormatException e) {
                return fallback;
            }
            return fallback;
        }
        String low = s.toLowerCase(Locale.US);
        if ("transparent".equals(low)) return 0;
        if ("white".equals(low)) return 0xFFFFFFFF;
        if ("black".equals(low)) return 0xFF000000;
        if ("red".equals(low)) return 0xFFFF0000;
        if ("green".equals(low)) return 0xFF00FF00;
        if ("blue".equals(low)) return 0xFF0000FF;
        return fallback;
    }

    private static int withAlphaFactor(int color, float factor) {
        int a = Math.round(Color.alpha(color) * factor);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (color & 0x00FFFFFF) | (a << 24);
    }

    // ------------------------------------------------------------------ 画笔效果 / 渐变

    private void applyVectorFx(Paint p, JSONObject l, boolean fillMode, int glowFallback) {
        if (l == null) return;
        JSONObject sh = l.optJSONObject("shadow");
        boolean shadowSet = false;
        if (sh != null) {
            float r = (float) clamp(rawNum(sh, "radius", 10), 0, 64);
            if (r > 0.01f) {
                int sc = resolveColorValue(sh.opt("color"), 0xCC000000);
                p.setShadowLayer(r, (float) rawNum(sh, "dx", 0), (float) rawNum(sh, "dy", 2), sc);
                shadowSet = true;
            }
        }
        if (!shadowSet && fillMode && rawBool(l, "glow", false)) {
            int gc = has(l, "glowColor") ? color(l, "glowColor", glowFallback) : glowFallback;
            float gr = (float) clamp(fn(l, "glowRadius", 14), 1, 48);
            p.setShadowLayer(gr, 0, 0, gc);
        }
        JSONObject bl = l.optJSONObject("blur");
        if (bl != null) {
            float br = (float) clamp(rawNum(bl, "radius", 0), 0, 64);
            if (br > 0.5f) {
                try {
                    p.setMaskFilter(new BlurMaskFilter(br, BlurMaskFilter.Blur.NORMAL));
                } catch (RuntimeException ignored) { }
            }
        }
    }

    private DashPathEffect dashOf(JSONObject l) {
        JSONArray d = l.optJSONArray("dash");
        if (d == null || d.length() < 2) return null;
        int n = d.length();
        float[] iv = new float[n % 2 == 0 ? n : n + 1];
        boolean any = false;
        for (int i = 0; i < n; i++) {
            float v = (float) Expr.num(d.opt(i), 0);
            if (!(v > 0.01f)) v = 0.5f;
            iv[i] = Math.min(v, 4096f);
            any = true;
        }
        if (!any) return null;
        if (iv.length > n) iv[n] = iv[n - 1];
        try {
            return new DashPathEffect(iv, 0f);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Paint.Cap capOf(JSONObject l, Paint.Cap def) {
        String c = rawStr(l, "strokeCap", "").trim().toLowerCase(Locale.US);
        if ("round".equals(c)) return Paint.Cap.ROUND;
        if ("butt".equals(c)) return Paint.Cap.BUTT;
        if ("square".equals(c)) return Paint.Cap.SQUARE;
        return def;
    }

    private float[] parseStops(JSONArray stops, int n) {
        float[] pos = new float[n];
        boolean ok = stops != null && stops.length() == n;
        if (ok) {
            for (int i = 0; i < n; i++) {
                Object v = stops.opt(i);
                if (!(v instanceof Number)) { ok = false; break; }
                double d = ((Number) v).doubleValue();
                if (Double.isNaN(d)) { ok = false; break; }
                pos[i] = (float) clamp(d, 0, 1);
            }
        }
        if (!ok) {
            for (int i = 0; i < n; i++) pos[i] = i / (float) Math.max(1, n - 1);
            return pos;
        }
        // 递增修正，避免 Shader 抛异常
        for (int i = 1; i < n; i++) {
            if (pos[i] < pos[i - 1]) pos[i] = pos[i - 1];
        }
        if (pos[0] == pos[n - 1]) {
            for (int i = 0; i < n; i++) pos[i] = i / (float) Math.max(1, n - 1);
        }
        return pos;
    }

    private int[] gradientColors(JSONArray cols, int n) {
        int[] colors = new int[n];
        for (int i = 0; i < n; i++) colors[i] = resolveColorValue(cols.opt(i), 0);
        return colors;
    }

    private Grad makeLinearGrad(float x1, float y1, float x2, float y2, JSONArray cols, JSONArray stops) {
        if (cols == null) return null;
        int n = cols.length();
        if (n < 2) return null;
        int[] colors = gradientColors(cols, n);
        float[] pos = parseStops(stops, n);
        if (x1 == x2 && y1 == y2) x2 = x1 + 1f;
        try {
            Grad g = new Grad();
            g.shader = new LinearGradient(x1, y1, x2, y2, colors, pos, Shader.TileMode.CLAMP);
            return g;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 构建渐变：forceRadial=null 时按 g.type（linear|radial）；为 TRUE/FALSE 时强制径向/线性。 */
    private Grad makeGrad(JSONObject g, Boolean forceRadial) {
        if (g == null) return null;
        JSONArray cols = g.optJSONArray("colors");
        if (cols == null || cols.length() < 2) return null;
        boolean radial = forceRadial != null ? forceRadial.booleanValue()
                : "radial".equalsIgnoreCase(rawStr(g, "type", "linear").trim());
        if (radial) {
            int n = cols.length();
            int[] colors = gradientColors(cols, n);
            float[] pos = parseStops(g.optJSONArray("stops"), n);
            float cx = (float) rawNum(g, "cx", 0), cy = (float) rawNum(g, "cy", 0);
            float radius = (float) rawNum(g, "radius", 100);
            if (!(radius > 0)) radius = 100;
            float rx = (float) rawNum(g, "rx", 0), ry = (float) rawNum(g, "ry", 0);
            if (!(rx > 0)) rx = radius;
            if (!(ry > 0)) ry = radius;
            try {
                Grad gr = new Grad();
                gr.cx = cx; gr.cy = cy; gr.rx = rx; gr.ry = ry;
                gr.shader = new RadialGradient(cx, cy, Math.max(0.01f, rx), colors, pos, Shader.TileMode.CLAMP);
                gr.ellipse = Math.abs(rx - ry) > 0.01f;
                return gr;
            } catch (RuntimeException e) {
                return null;
            }
        } else {
            float x1 = (float) rawNum(g, "x", 0), y1 = (float) rawNum(g, "y", 0);
            float x2 = has(g, "x2") ? (float) rawNum(g, "x2", 0) : 0f;
            float y2 = has(g, "y2") ? (float) rawNum(g, "y2", 0) : 0f;
            return makeLinearGrad(x1, y1, x2, y2, cols, g.optJSONArray("stops"));
        }
    }

    /** 用着色器填充任意 Path（径向椭圆通过「先裁切形状，再纵向缩放画布」实现）。 */
    private void drawGradOnPath(Canvas c, Path path, Grad gr, JSONObject fx, int glowFallback) {
        if (gr == null || gr.shader == null) return;
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        applyVectorFx(p, fx, true, glowFallback);
        p.setShader(gr.shader);
        p.setColor(0xFFFFFFFF);
        if (gr.ellipse && gr.rx > 0.01f) {
            float sy = gr.ry / gr.rx;
            if (sy < 0.001f) sy = 0.001f;
            int s = c.save();
            try {
                c.clipPath(path);
                RectF b = scratchRect;
                b.setEmpty();
                path.computeBounds(b, true);
                c.scale(1f, sy, gr.cx, gr.cy);
                float top = gr.cy + (b.top - gr.cy) / sy;
                float bot = gr.cy + (b.bottom - gr.cy) / sy;
                c.drawRect(b.left - 1f, top - 1f, b.right + 1f, bot + 1f, p);
            } finally {
                c.restoreToCount(s);
            }
        } else {
            c.drawPath(path, p);
        }
    }

    private void fillSolidPath(Canvas c, Path path, int color, JSONObject fx, int glowFallback) {
        if (Color.alpha(color) == 0) return;
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        applyVectorFx(p, fx, true, glowFallback);
        c.drawPath(path, p);
    }

    /** 优先使用 fillGradient（≥2 色），否则使用 solidColor 填充 path。 */
    private void fillPathAuto(Canvas c, Path path, JSONObject l, int solidColor, JSONObject fx) {
        JSONObject fg = l.optJSONObject("fillGradient");
        if (fg != null) {
            Grad gr = makeGrad(fg, null);
            if (gr != null) {
                drawGradOnPath(c, path, gr, fx, solidColor);
                return;
            }
        }
        // fillGradientY（v1.14）：单通道渲染无法硬件合成 MULTIPLY，按 fillGradient 主渐变近似（已在文档说明）
        if (solidColor != 0) fillSolidPath(c, path, solidColor, fx, solidColor);
    }

    /** 通用描边：支持 dash、shadow、blur、glow（外扩柔光描边近似）、strokeCap。 */
    private void strokePath(Canvas c, Path path, JSONObject l, int color, float width, Paint.Cap cap) {
        if (!(width > 0) || Color.alpha(color) == 0) return;
        float w = Math.min(width, 400f);
        DashPathEffect dash = dashOf(l);
        Paint p = strokePaint;
        if (rawBool(l, "glow", false)) {
            int gc = has(l, "glowColor") ? color(l, "glowColor", color) : color;
            if (Color.alpha(gc) > 0) {
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(cap);
                p.setStrokeJoin(Paint.Join.ROUND);
                applyVectorFx(p, l, false, gc);
                p.setColor(withAlphaFactor(gc, 0.28f));
                p.setStrokeWidth(w * 2.6f);
                if (dash != null) p.setPathEffect(dash);
                c.drawPath(path, p);
            }
        }
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(cap);
        p.setStrokeJoin(Paint.Join.ROUND);
        applyVectorFx(p, l, false, color);
        p.setColor(color);
        p.setStrokeWidth(w);
        if (dash != null) p.setPathEffect(dash);
        c.drawPath(path, p);
    }

    /** 无特效的简单描边（用于小部件内部装饰线）。 */
    private void strokeSimple(Canvas c, Path path, int color, float width, Paint.Cap cap, Paint.Join join) {
        if (Color.alpha(color) == 0 || !(width > 0)) return;
        Paint p = strokePaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(cap);
        p.setStrokeJoin(join);
        p.setColor(color);
        p.setStrokeWidth(width);
        c.drawPath(path, p);
    }

    private void fillSimple(Canvas c, Path path, int color) {
        if (Color.alpha(color) == 0) return;
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawPath(path, p);
    }

    private void fillRoundRect(Canvas c, float l, float t, float r, float b, float cr, int color) {
        if (Color.alpha(color) == 0 || r <= l || b <= t) return;
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        float rad = Math.max(0f, Math.min(cr, Math.min(r - l, b - t) / 2f));
        scratchRect.set(l, t, r, b);
        c.drawRoundRect(scratchRect, rad, rad, p);
    }

    private void strokeRoundRect(Canvas c, float l, float t, float r, float b, float cr, int color, float width) {
        if (Color.alpha(color) == 0 || r <= l || b <= t || !(width > 0)) return;
        Paint p = strokePaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setColor(color);
        float rad = Math.max(0f, Math.min(cr, Math.min(r - l, b - t) / 2f));
        scratchRect.set(l, t, r, b);
        c.drawRoundRect(scratchRect, rad, rad, p);
    }

    // ------------------------------------------------------------------ 基础图元

    private void drawRect(Canvas c, JSONObject l) {
        float x = fn(l, "x", 0), y = fn(l, "y", 0), w = fn(l, "w", 0), h = fn(l, "h", 0);
        if (!(w > 0) || !(h > 0)) return;
        float cr = (float) clamp(fn(l, "cornerRadius", 0), 0, Math.min(w, h) / 2f);
        Path p = scratchA;
        p.reset();
        if (cr > 0.01f) p.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
        else p.addRect(x, y, x + w, y + h, Path.Direction.CW);
        fillPathAuto(c, p, l, color(l, "fill", 0), l);
        if (has(l, "stroke")) {
            float sw = (float) clamp(fn(l, "strokeWidth", 2), 0.01, 200);
            strokePath(c, p, l, color(l, "stroke", 0), sw, capOf(l, Paint.Cap.BUTT));
        }
    }

    private void drawLine(Canvas c, JSONObject l) {
        float x = fn(l, "x", 0), y = fn(l, "y", 0), x2 = fn(l, "x2", 0), y2 = fn(l, "y2", 0);
        int col = has(l, "stroke") ? color(l, "stroke", 0xFFFFFFFF) : color(l, "fill", 0xFFFFFFFF);
        float sw = (float) clamp(fn(l, "strokeWidth", 2), 0.01, 200);
        Path p = scratchA;
        p.reset();
        p.moveTo(x, y);
        p.lineTo(x2, y2);
        strokePath(c, p, l, col, sw, capOf(l, Paint.Cap.ROUND));
    }

    private void drawCircle(Canvas c, JSONObject l) {
        float cx = fn(l, "cx", 0), cy = fn(l, "cy", 0), r = fn(l, "radius", 0);
        if (!(r > 0)) return;
        Path p = scratchA;
        p.reset();
        p.addCircle(cx, cy, r, Path.Direction.CW);
        fillPathAuto(c, p, l, color(l, "fill", 0), l);
        if (has(l, "stroke")) {
            float sw = (float) clamp(fn(l, "strokeWidth", 2), 0.01, 200);
            strokePath(c, p, l, color(l, "stroke", 0), sw, capOf(l, Paint.Cap.BUTT));
        }
    }

    private void drawPolygon(Canvas c, JSONObject l) {
        JSONArray pts = l.optJSONArray("points");
        if (pts == null || pts.length() < 2) return;
        Path p = scratchA;
        p.reset();
        int count = 0;
        for (int i = 0; i < pts.length(); i++) {
            JSONArray pt = pts.optJSONArray(i);
            if (pt == null || pt.length() < 2) continue;
            float x = (float) Expr.num(pt.opt(0), 0), y = (float) Expr.num(pt.opt(1), 0);
            if (count == 0) p.moveTo(x, y); else p.lineTo(x, y);
            count++;
        }
        if (count < 2) return;
        p.close();
        if (count >= 3) fillPathAuto(c, p, l, color(l, "fill", 0), l);
        if (has(l, "stroke")) {
            float sw = (float) clamp(fn(l, "strokeWidth", 2), 0.01, 200);
            strokePath(c, p, l, color(l, "stroke", 0), sw, capOf(l, Paint.Cap.BUTT));
        }
    }

    private void drawLinearGradientLayer(Canvas c, JSONObject l) {
        JSONArray cols = l.optJSONArray("colors");
        if (cols == null || cols.length() < 2) return;
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        float w = fn(l, "w", DW), h = fn(l, "h", DH);
        if (!(w > 0) || !(h > 0)) return;
        float x1 = x, y1 = y;
        float x2 = has(l, "x2") ? fn(l, "x2", 0) : x + w;
        float y2 = has(l, "y2") ? fn(l, "y2", 0) : y;
        Grad gr = makeLinearGrad(x1, y1, x2, y2, cols, l.optJSONArray("stops"));
        if (gr == null) return;
        Path p = scratchA;
        p.reset();
        float cr = (float) clamp(fn(l, "cornerRadius", 0), 0, Math.min(w, h) / 2f);
        if (cr > 0.01f) p.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
        else p.addRect(x, y, x + w, y + h, Path.Direction.CW);
        drawGradOnPath(c, p, gr, l, 0);
    }

    private void drawRadialGradientLayer(Canvas c, JSONObject l) {
        JSONArray cols = l.optJSONArray("colors");
        if (cols == null || cols.length() < 2) return;
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        float w = fn(l, "w", DW), h = fn(l, "h", DH);
        if (!(w > 0) || !(h > 0)) return;
        Grad gr = makeGrad(l, Boolean.TRUE);
        if (gr == null) return;
        Path p = scratchA;
        p.reset();
        float cr = (float) clamp(fn(l, "cornerRadius", 0), 0, Math.min(w, h) / 2f);
        if (cr > 0.01f) p.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
        else p.addRect(x, y, x + w, y + h, Path.Direction.CW);
        drawGradOnPath(c, p, gr, l, 0);
    }

    private void drawSvgPath(Canvas c, JSONObject l, Node n) {
        if (n.svgPath == null) return;
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        float w = fn(l, "w", 0), h = fn(l, "h", 0);
        float vw = fn(l, "viewBoxW", 24), vh = fn(l, "viewBoxH", 24);
        if (!(vw > 0)) vw = 24;
        if (!(vh > 0)) vh = 24;
        int s = c.save();
        try {
            c.translate(x, y);
            if (w > 0 && h > 0) c.scale(w / vw, h / vh);
            fillPathAuto(c, n.svgPath, l, color(l, "fill", 0), l);
            if (has(l, "stroke")) {
                float sw = (float) clamp(fn(l, "strokeWidth", 2), 0.01, 400);
                strokePath(c, n.svgPath, l, color(l, "stroke", 0xFFFFFFFF), sw, capOf(l, Paint.Cap.ROUND));
            }
        } finally {
            c.restoreToCount(s);
        }
    }

    // ------------------------------------------------------------------ 图片（内嵌 Data URI）

    private Bitmap bitmapFor(String key) {
        if (key == null) return null;
        if (bitmapCache.containsKey(key)) return bitmapCache.get(key);
        if (OemAssets.isBuiltin(key)) {
            Bitmap builtin = decodeBuiltin(key);
            if (builtin == null) Log.w(TAG, "OEM 本地资源不可用: " + key);
            bitmapCache.put(key, builtin);
            return builtin;
        }
        Bitmap bmp = null;
        try {
            Object o = model.assets != null ? model.assets.opt(key) : null;
            if (o instanceof String) {
                // 严格 Base64 解码（编码前上限 + 解码后字节上限），随后仅读边界，不分配像素内存。
                byte[] bytes = ThemeAssetPolicy.decodeDataUri((String) o);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                int sample = ThemeAssetPolicy.sampleSizeForDimensions(bounds.outWidth, bounds.outHeight);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                if (bmp != null) {
                    long pixels = (long) bmp.getWidth() * (long) bmp.getHeight();
                    if (pixels <= 0L || pixels > ThemeAssetPolicy.MAX_DECODED_PIXELS) {
                        try { bmp.recycle(); } catch (Throwable ignored) { }
                        bmp = null;
                    } else {
                        // v1.19：主题内全部内嵌图片解码总显存预算16MB；超出则不再缓存该额外图片，不驱逐已绘制资源。
                        long used = 0L;
                        for (Bitmap cached : bitmapCache.values()) {
                            if (cached != null && !cached.isRecycled()) {
                                long cachedBytes = (long) cached.getWidth() * (long) cached.getHeight() * 4L;
                                used += cachedBytes;
                            }
                        }
                        long newBytes = pixels * 4L;
                        if (used + newBytes > ThemeAssetPolicy.MAX_TOTAL_DECODED_BYTES) {
                            try { bmp.recycle(); } catch (Throwable ignored) { }
                            bmp = null;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            bmp = null;
        }
        bitmapCache.put(key, bmp);
        return bmp;
    }

    /**
     * 解码打包的 OEM 本地图片（白名单逻辑名 → assets/oem/...）。单张读取最多 2MB，
     * 像素尺寸不超过 2400×1200；这些本地资源不占用主题内嵌图片的 16MB 预算。
     * 解码失败只让该图层跳过，不影响其它图层。
     */
    private static Bitmap decodeBuiltin(String key) {
        AssetManager am = sAssetManager;
        String path = OemAssets.assetPath(key);
        if (am == null || path == null) return null;
        try (InputStream in = am.open(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int total = 0, n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > OemAssets.MAX_BUNDLED_BYTES) {
                    Log.w(TAG, "OEM 本地资源超过字节上限，已跳过: " + key);
                    return null;
                }
                bos.write(buf, 0, n);
            }
            byte[] bytes = bos.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                    || bounds.outWidth > OemAssets.MAX_BUNDLED_WIDTH || bounds.outHeight > OemAssets.MAX_BUNDLED_HEIGHT) {
                Log.w(TAG, "OEM 本地资源尺寸异常，已跳过: " + key + " " + bounds.outWidth + "x" + bounds.outHeight);
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable t) {
            Log.w(TAG, "OEM 本地资源解码失败: " + key + " " + t);
            return null;
        }
    }

    private void drawImage(Canvas c, JSONObject l) {
        String asset = rawStr(l, "asset", "");
        String source = rawStr(l, "source", "").trim();
        Bitmap bmp = null;
        if ("media.cover".equals(source)) {
            // v1.19 media.cover 动态槽位：数据源在 snapshot 中提供降采样后的 Bitmap（≤256px 由数据层保证）；
            // 无实时封面时回退静态 asset 占位图；仍支持 blur/tint/hueRotate/cornerRadius。
            Object mc = work != null ? work.get("media.cover") : null;
            if (mc instanceof Bitmap && !((Bitmap) mc).isRecycled()) bmp = (Bitmap) mc;
            if (bmp == null) bmp = bitmapFor(asset);
        } else {
            bmp = bitmapFor(asset);
        }
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return;
        // v1.20：image（含 media.cover）支持 blur.radius 0..64，按降采样 3-pass 缓存，每帧零 CPU 模糊。
        float blurR = ImageBlurPolicy.radius(l);
        Bitmap drawBmp = bmp;
        if (blurR > 0.5f) {
            String bkey = ("media.cover".equals(source) ? "cover:" + System.identityHashCode(bmp) : asset)
                    + "|" + Math.round(blurR) + "|" + bmp.getWidth() + "x" + bmp.getHeight();
            Bitmap bb = imageBlurCache.get(bkey);
            if (bb == null || bb.isRecycled()) {
                bb = blurBitmapForCache(bmp, blurR);
                if (bb != null) {
                    if (imageBlurCache.size() >= 4) {
                        for (Bitmap old : imageBlurCache.values()) {
                            try { if (old != null && old != bmp && !old.isRecycled()) old.recycle(); } catch (Throwable ignored) { }
                        }
                        imageBlurCache.clear();
                    }
                    imageBlurCache.put(bkey, bb);
                }
            }
            if (bb != null && !bb.isRecycled()) drawBmp = bb;
        }
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        float w = fn(l, "w", bmp.getWidth()), h = fn(l, "h", bmp.getHeight());
        if (!(w > 0) || !(h > 0)) return;
        String sm = rawStr(l, "scaleMode", "contain").trim().toLowerCase(Locale.US);
        float cr = (float) clamp(fn(l, "cornerRadius", 0), 0, Math.min(w, h) / 2f);
        float dx = x, dy = y, dw = w, dh = h;
        float iw = bmp.getWidth(), ih = bmp.getHeight();
        if ("contain".equals(sm)) {
            float sc = Math.min(w / iw, h / ih);
            dw = iw * sc; dh = ih * sc;
            dx = x + (w - dw) * 0.5f; dy = y + (h - dh) * 0.5f;
        } else if ("cover".equals(sm)) {
            float sc = Math.max(w / iw, h / ih);
            dw = iw * sc; dh = ih * sc;
            dx = x + (w - dw) * 0.5f; dy = y + (h - dh) * 0.5f;
        } // stretch / 其它：直接拉伸到 x,y,w,h

        Paint p = imagePaint;
        p.reset();
        p.setAntiAlias(true);
        p.setFilterBitmap(true);
        p.setDither(true);
        int tintCol = 0;
        boolean tinted = has(l, "tint");
        if (tinted) {
            tintCol = color(l, "tint", 0);
            tinted = Color.alpha(tintCol) > 0;
        }
        float hue = has(l, "hueRotate") ? (float) clamp(fn(l, "hueRotate", 0), -360, 360) : 0f;
        ColorFilter cf = null;
        if (tinted) {
            cf = new PorterDuffColorFilter(tintCol, PorterDuff.Mode.SRC_ATOP);
        } else if (Math.abs(hue) > 0.5f) {
            ColorMatrix cm = new ColorMatrix();
            cm.setRotate(0, hue);
            cm.setRotate(1, hue);
            cm.setRotate(2, hue);
            cf = new ColorMatrixColorFilter(cm);
        }
        if (cf != null) p.setColorFilter(cf);

        int s = c.save();
        try {
            if (cr > 0.01f) {
                Path cp = scratchClip;
                cp.reset();
                cp.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
                c.clipPath(cp);
            } else if ("cover".equals(sm)) {
                c.clipRect(x, y, x + w, y + h);
            }
            scratchSrc.set(0, 0, drawBmp.getWidth(), drawBmp.getHeight());
            scratchDst.set(Math.round(dx), Math.round(dy), Math.round(dx + dw), Math.round(dy + dh));
            c.drawBitmap(drawBmp, scratchSrc, scratchDst, p);
        } finally {
            c.restoreToCount(s);
        }
    }

    /** 图片模糊缓存：降采样到最长边≤512，再对 ARGB 做 3-pass 盒式模糊（只首次计算）。 */
    private static Bitmap blurBitmapForCache(Bitmap src, float radius) {
        if (src == null || src.isRecycled()) return null;
        try {
            int w = src.getWidth(), h = src.getHeight();
            if (w <= 0 || h <= 0) return null;
            int factor = ImageBlurPolicy.downsampleFactor(w, h);
            int bw = Math.max(1, w / factor), bh = Math.max(1, h / factor);
            Bitmap small = (factor == 1 && bw == w && bh == h) ? src : Bitmap.createScaledBitmap(src, bw, bh, true);
            int[] px = new int[bw * bh];
            small.getPixels(px, 0, bw, 0, 0, bw, bh);
            int[] out = ImageBlurPolicy.boxBlur(px, bw, bh, ImageBlurPolicy.scaledRadius(radius, factor), ImageBlurPolicy.PASSES);
            Bitmap result = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            result.setPixels(out, 0, bw, 0, 0, bw, bh);
            if (small != src && small != null) {
                try { small.recycle(); } catch (Throwable ignored) { }
            }
            return result;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 文本

    /** [0.8] 可选自定义 condensed/digital 字体（CarTool 注入开源 Barlow Condensed；缺省回退系统）。 */
    private static volatile Typeface sCondensedOverride;
    public static void setCondensedTypeface(Typeface tf) { sCondensedOverride = tf; }

    private Typeface typefaceFor(String font, String weight) {
        String f = font == null ? "" : font.trim().toLowerCase(Locale.US);
        String w = weight == null ? "" : weight.trim().toLowerCase(Locale.US);
        if (("condensed".equals(f) || "digital".equals(f)) && sCondensedOverride != null) return sCondensedOverride;
        String key = f + "|" + w;
        Typeface tf = typefaceCache.get(key);
        if (tf != null) return tf;
        String family;
        if ("mono".equals(f)) family = "monospace";
        else if ("serif".equals(f)) family = "serif";
        else if ("condensed".equals(f) || "digital".equals(f)) family = "sans-serif-condensed";
        else family = "sans-serif";
        int style = "bold".equals(w) ? Typeface.BOLD : Typeface.NORMAL;
        try {
            // API 28 的 Typeface.create(String, int, boolean) 仅接受 Typeface 族对象；这里用稳健全平台重载
            tf = Typeface.create(family, style);
            if ("medium".equals(w) && tf != null && tf.getStyle() == Typeface.NORMAL) {
                // 系统无独立 medium 字重时保持 regular，避免伪粗体破坏排版
                tf = Typeface.create(family, Typeface.NORMAL);
            }
        } catch (RuntimeException e) {
            tf = null;
        }
        if (tf == null) {
            try {
                tf = Typeface.create(family, style);
            } catch (RuntimeException e) {
                tf = Typeface.DEFAULT;
            }
        }
        typefaceCache.put(key, tf);
        return tf;
    }

    private void configureTextPaint(Paint p, float size, String weight, String font, float letterSpacing) {
        p.reset();
        p.setAntiAlias(true);
        p.setSubpixelText(true);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(typefaceFor(font, weight));
        p.setTextSize(Math.max(1f, Math.min(512f, size)));
        p.setTextAlign(Paint.Align.LEFT);
        try {
            p.setLetterSpacing(Math.abs(letterSpacing) > 0.0001f ? Math.max(-0.1f, Math.min(0.5f, letterSpacing)) : 0f);
        } catch (RuntimeException ignored) { }
    }

    private String ellipsize(Paint p, String s, float maxW) {
        if (s == null || maxW <= 0) return s;
        if (p.measureText(s) <= maxW) return s;
        String ell = "…";
        if (p.measureText(ell) > maxW) return "";
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (p.measureText(s, 0, mid) + p.measureText(ell) <= maxW) lo = mid;
            else hi = mid - 1;
        }
        return s.substring(0, lo) + ell;
    }

    /** 绘制文本（textPaint 已配置好字体/字号/对齐），叠加 shadow / glow / blur。 */
    private void drawStyledText(Canvas c, String txt, float x, float y, int col, JSONObject l) {
        if (txt == null || txt.isEmpty()) return;
        Paint p = textPaint;
        p.setColor(col);
        JSONObject sh = l.optJSONObject("shadow");
        if (sh != null) {
            float r = (float) clamp(rawNum(sh, "radius", 10), 0, 48);
            if (r > 0.01f) {
                int sc = resolveColorValue(sh.opt("color"), 0xCC000000);
                p.setShadowLayer(r, (float) rawNum(sh, "dx", 0), (float) rawNum(sh, "dy", 2), sc);
            }
        }
        if (rawBool(l, "glow", false)) {
            int gc = has(l, "glowColor") ? color(l, "glowColor", col) : (sh != null ? resolveColorValue(sh.opt("color"), col) : col);
            float gr = (float) clamp(fn(l, "glowRadius", 20), 0, 26);
            if (gr > 0.01f) p.setShadowLayer(gr, 0, 0, gc);
        }
        JSONObject bl = l.optJSONObject("blur");
        if (bl != null) {
            float br = (float) clamp(rawNum(bl, "radius", 0), 0, 64);
            if (br > 0.5f) {
                try {
                    p.setMaskFilter(new BlurMaskFilter(br, BlurMaskFilter.Blur.NORMAL));
                } catch (RuntimeException ignored) { }
            }
        }
        c.drawText(txt, x, y, p);
    }

    private static Paint.Align alignOf(String align) {
        if ("center".equals(align)) return Paint.Align.CENTER;
        if ("right".equals(align)) return Paint.Align.RIGHT;
        return Paint.Align.LEFT;
    }

    private void drawTextLayer(Canvas c, JSONObject l) {
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        String align = rawStr(l, "align", "left").trim().toLowerCase(Locale.US);
        float ls = (float) clamp(fn(l, "letterSpacing", 0), -0.1, 0.5);
        String lFont = rawStr(l, "font", "sans");
        String lWeight = rawStr(l, "weight", "regular");
        JSONArray spans = l.optJSONArray("spans");
        if (spans != null && spans.length() > 0) {
            drawSpans(c, l, spans, x, y, align, ls, lFont, lWeight);
            return;
        }
        String tpl = rawStr(l, "text", "");
        if (tpl.isEmpty()) return;
        String txt = Expr.evalTemplateTracked(tpl, work, effTokens, cycleFlag);
        if (txt == null || txt.isEmpty()) return;
        float size = (float) clamp(evalNum(l, "size", 32), 1, 512);
        configureTextPaint(textPaint, size, lWeight, lFont, ls);
        if (has(l, "maxWidth")) {
            float mw = fn(l, "maxWidth", 0);
            if (mw > 0) {
                // v1.19 text.minTextSize：仅在设置了 maxWidth 且 minTextSize>0 时缩字，放不下才省略。
                float minSize = has(l, "minTextSize") ? fn(l, "minTextSize", 0) : 0f;
                final String fitted = txt;
                float chosen = TextFitPolicy.fitSize(size, minSize, mw, new TextFitPolicy.Measure() {
                    @Override public float widthAt(float textSize) {
                        configureTextPaint(textPaint, textSize, lWeight, lFont, ls);
                        return textPaint.measureText(fitted);
                    }
                });
                configureTextPaint(textPaint, chosen, lWeight, lFont, ls);
                txt = ellipsize(textPaint, txt, mw);
            }
        }
        if (txt.isEmpty()) return;
        textPaint.setTextAlign(alignOf(align));
        int col = has(l, "color") ? color(l, "color", 0xFFFFFFFF) : color(l, "fill", 0xFFFFFFFF);
        drawStyledText(c, txt, x, y, col, l);
    }

    private void drawSpans(Canvas c, JSONObject l, JSONArray spans, float x, float y, String align, float ls, String lFont, String lWeight) {
        int cnt = spans.length();
        String[] txts = new String[cnt];
        float[] ws = new float[cnt];
        float total = 0f;
        boolean any = false;
        int layerColor = color(l, "color", 0xFFFFFFFF);
        // pass 1: 文本、可见性、宽度
        for (int i = 0; i < cnt; i++) {
            JSONObject sp = spans.optJSONObject(i);
            if (sp == null) continue;
            if (!evalBoolValue(sp.opt("visible"), true)) continue;
            String st = Expr.evalTemplateTracked(rawStr(sp, "text", ""), work, effTokens, cycleFlag);
            if (st == null || st.isEmpty()) continue;
            float size = (float) clamp(evalNum(sp, "size", evalNum(l, "size", 32)), 1, 512);
            String weight = has(sp, "weight") ? rawStr(sp, "weight", lWeight) : lWeight;
            String font = has(sp, "font") ? rawStr(sp, "font", lFont) : lFont;
            configureTextPaint(textPaint, size, weight, font, ls);
            if (has(sp, "maxWidth")) {
                float mw = fn(sp, "maxWidth", 0);
                if (mw > 0) st = ellipsize(textPaint, st, mw);
            }
            if (st.isEmpty()) continue;
            float w = textPaint.measureText(st);
            if (any) {
                if (rawBool(sp, "pipeBefore", false)) total += 2f * (float) clamp(evalNum(sp, "pipeGap", 20), 0, 400);
                else total += (float) clamp(evalNum(sp, "gap", 0), -400, 400);
            }
            total += w;
            txts[i] = st;
            ws[i] = w;
            any = true;
        }
        if (!any) return;
        float cx = x;
        if ("center".equals(align)) cx -= total / 2f;
        else if ("right".equals(align)) cx -= total;
        boolean first = true;
        for (int i = 0; i < cnt; i++) {
            String st = txts[i];
            if (st == null) continue;
            JSONObject sp = spans.optJSONObject(i);
            if (sp == null) continue;
            if (!first) {
                if (rawBool(sp, "pipeBefore", false)) {
                    float pg = (float) clamp(evalNum(sp, "pipeGap", 20), 0, 400);
                    cx += pg;
                    float ph = (float) clamp(evalNum(sp, "pipeHeight", 30), 0, 400);
                    int pc = has(sp, "pipeColor") ? color(sp, "pipeColor", 0x4D6C8AA3) : 0x4D6C8AA3;
                    Paint p = strokePaint;
                    p.reset();
                    p.setAntiAlias(true);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(2f);
                    p.setStrokeCap(Paint.Cap.BUTT);
                    p.setColor(pc);
                    c.drawLine(cx, y - ph, cx, y + 2f, p);
                    cx += pg;
                } else {
                    cx += (float) clamp(evalNum(sp, "gap", 0), -400, 400);
                }
            }
            first = false;
            float size = (float) clamp(evalNum(sp, "size", evalNum(l, "size", 32)), 1, 512);
            String weight = has(sp, "weight") ? rawStr(sp, "weight", lWeight) : lWeight;
            String font = has(sp, "font") ? rawStr(sp, "font", lFont) : lFont;
            configureTextPaint(textPaint, size, weight, font, ls);
            textPaint.setTextAlign(Paint.Align.LEFT);
            int col = has(sp, "color") ? color(sp, "color", layerColor) : layerColor;
            float dy = (float) evalNum(sp, "dy", 0);
            drawStyledText(c, st, cx, y + dy, col, l);
            cx += ws[i];
        }
    }

    // ------------------------------------------------------------------ 数据驱动图形：progress_bar / arc_gauge / tick_ring / needle

    private void drawProgressBar(Canvas c, JSONObject l, Node n) {
        double val = sample(n, SLOT_VAL, evalNum(l, "value", 0), EPS_VAL);
        float x = fn(l, "x", 0), y = fn(l, "y", 0), w = fn(l, "w", 200), h = fn(l, "h", 12);
        if (!(w > 0) || !(h > 0)) return;
        String dir = rawStr(l, "direction", "right").trim().toLowerCase(Locale.US);
        boolean vert = "up".equals(dir) || "down".equals(dir);
        float cr = has(l, "cornerRadius") ? fn(l, "cornerRadius", 0) : (vert ? 0f : h / 2f);
        cr = (float) clamp(cr, 0, Math.min(w, h) / 2f);

        if (has(l, "trackColor")) {
            int tc = color(l, "trackColor", 0);
            if (Color.alpha(tc) > 0) {
                Path tp = scratchB;
                tp.reset();
                tp.addRoundRect(x, y, x + w, y + h, cr, cr, Path.Direction.CW);
                fillSolidPath(c, tp, tc, null, tc);
            }
        }
        boolean bidi = "bidirectional".equalsIgnoreCase(rawStr(l, "mode", "").trim());
        double ratio;
        int col;
        if (bidi) {
            double minNeg = rawNum(l, "minNeg", 60), maxPos = rawNum(l, "maxPos", 160);
            if (!(maxPos > 0)) maxPos = 160;
            double cl = Math.max(-minNeg, Math.min(maxPos, val));
            ratio = Math.abs(cl) / maxPos;
            col = cl < -0.5 ? color(l, "negColor", 0xFF149E57) : color(l, "posColor", 0xFF0579FD);
        } else {
            double min = rawNum(l, "min", 0), max = rawNum(l, "max", 100);
            if (max <= min) max = min + 1;
            ratio = clamp((val - min) / (max - min), 0, 1);
            col = has(l, "posColor") ? color(l, "posColor", 0) : color(l, "color", 0xFF148446);
        }
        ratio = clamp(ratio, 0, 1);
        float len = (vert ? h : w) * (float) ratio;
        if (len > 0.5f) {
            float fx = x, fy = y, fw = w, fh = h;
            if ("up".equals(dir)) { fy = y + h - len; fh = len; }
            else if ("down".equals(dir)) { fh = len; }
            else if ("left".equals(dir)) { fx = x + w - len; fw = len; }
            else fw = len;
            float fr = Math.min(cr, Math.min(fw, fh) / 2f);
            Path fp = scratchA;
            fp.reset();
            fp.addRoundRect(fx, fy, fx + fw, fy + fh, fr, fr, Path.Direction.CW);
            fillPathAuto(c, fp, l, col, l);
            JSONObject tip = l.optJSONObject("tipLine");
            if (tip != null) drawTipLine(c, tip, dir, x, y, w, h, fx, fy, fw, fh);
        }
    }

    private void drawTipLine(Canvas c, JSONObject tip, String dir, float x, float y, float w, float h,
                             float fx, float fy, float fw, float fh) {
        float tw = (float) rawNum(tip, "width", 4);
        if (!(tw > 0)) tw = 4;
        int tipCol = color(tip, "color", 0xFFFFFFFF);
        long period = Math.max(300L, Math.round(rawNum(tip, "pulsePeriodMs", 1600)));
        boolean pulse = rawBool(tip, "pulse", false);
        if (pulse) animSeen = true;
        long ph = nowMs % period;
        if (ph < 0) ph += period;
        double breath = pulse ? (0.38 + 0.62 * (0.5 + 0.5 * Math.sin(ph / (double) period * Math.PI * 2))) : 1.0;
        float x1, y1, x2, y2;
        if ("up".equals(dir)) { x1 = x; y1 = fy; x2 = x + w; y2 = fy; }
        else if ("down".equals(dir)) { x1 = x; y1 = y + fh; x2 = x + w; y2 = y + fh; }
        else if ("left".equals(dir)) { x1 = fx; y1 = y; x2 = fx; y2 = y + h; }
        else { x1 = x + fw; y1 = y; x2 = x + fw; y2 = y + h; }
        Paint p = strokePaint;
        if (rawBool(tip, "glow", false)) {
            int gCol = has(tip, "glowColor") ? color(tip, "glowColor", tipCol) : tipCol;
            float grow = (float) (0.78 + 0.42 * breath);
            float[] muls = {7.5f, 4.0f, 2.0f};
            float[] alphas = {0.14f, 0.30f, 0.55f};
            for (int k = 0; k < 3; k++) {
                int cc = k < 2 ? gCol : tipCol;
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.BUTT);
                p.setColor(withAlphaFactor(cc, alphas[k] * (float) breath));
                p.setStrokeWidth(tw * muls[k] * grow);
                c.drawLine(x1, y1, x2, y2, p);
            }
        }
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(withAlphaFactor(tipCol, pulse ? (float) (0.6 + 0.4 * breath) : 1f));
        p.setStrokeWidth(tw * (pulse ? (float) (0.85 + 0.3 * breath) : 1f));
        c.drawLine(x1, y1, x2, y2, p);
    }

    private void drawArcSegment(Canvas c, RectF oval, float start, float sweep, JSONObject l, int solidColor,
                                Grad grad, float width, Paint.Cap cap, boolean dash, boolean glow,
                                float glowMul, float glowAlpha) {
        if (sweep <= 0.001f || !(width > 0)) return;
        DashPathEffect de = dash ? dashOf(l) : null;
        Paint p = strokePaint;
        if (glow) {
            int gBase = solidColor;
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(cap);
            p.setStrokeJoin(Paint.Join.ROUND);
            applyVectorFx(p, l, false, 0);
            p.setColor(withAlphaFactor(gBase, 0.14f * glowAlpha));
            p.setStrokeWidth(width * 3.8f * glowMul);
            c.drawArc(oval, start, sweep, false, p);
            p.setColor(withAlphaFactor(gBase, 0.28f * glowAlpha));
            p.setStrokeWidth(width * 2.1f * glowMul);
            c.drawArc(oval, start, sweep, false, p);
        }
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(cap);
        p.setStrokeJoin(Paint.Join.ROUND);
        applyVectorFx(p, l, false, 0);
        p.setStrokeWidth(width);
        if (grad != null && grad.shader != null) {
            p.setShader(grad.shader);
            p.setColor(0xFFFFFFFF);
        } else {
            p.setColor(solidColor);
        }
        if (de != null) p.setPathEffect(de);
        c.drawArc(oval, start, sweep, false, p);
    }

    private void drawArcTipDot(Canvas c, float cx, float cy, float radius, float tipDeg, JSONObject l, int accent) {
        double rad = Math.toRadians(tipDeg);
        float tx = cx + radius * (float) Math.cos(rad);
        float ty = cy + radius * (float) Math.sin(rad);
        int fill = color(l, "tipDotFill", 0xFFFFFFFF);
        float tr = (float) clamp(fn(l, "tipDotRadius", 9), 0.1f, 200f);
        float tw = Math.max(0f, fn(l, "tipDotStrokeWidth", 3.5f));
        Paint p = fillPaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawCircle(tx, ty, tr, p);
        if (tw > 0.01f && Color.alpha(accent) > 0) {
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(tw);
            p.setColor(accent);
            c.drawCircle(tx, ty, tr, p);
        }
    }

    private void drawArcGauge(Canvas c, JSONObject l, Node n) {
        double val = sample(n, SLOT_VAL, evalNum(l, "value", 0), EPS_VAL);
        float cx = fn(l, "cx", 0), cy = fn(l, "cy", 0), radius = fn(l, "radius", 0);
        if (!(radius > 0)) return;
        float sw = (float) clamp(fn(l, "strokeWidth", 15), 0.01, 400);
        Paint.Cap cap = capOf(l, Paint.Cap.ROUND);
        float sa = fn(l, "startAngle", 135), sweep = fn(l, "sweepAngle", 270);
        boolean bidi = "bidirectional".equalsIgnoreCase(rawStr(l, "mode", "").trim());
        boolean glow = rawBool(l, "glow", false);
        float glowMul = 1f, glowAlpha = 1f;
        if (glow) {
            long period = Math.max(300L, Math.round(rawNum(l, "glowPeriodMs", 2200)));
            boolean gp = rawBool(l, "glowPulse", false);
            if (gp) animSeen = true;
            long ph = nowMs % period;
            if (ph < 0) ph += period;
            double breath = gp ? (0.35 + 0.65 * (0.5 + 0.5 * Math.sin(ph / (double) period * Math.PI * 2))) : 1.0;
            glowMul = (float) (gp ? (0.82 + 0.36 * breath) : 1.0);
            glowAlpha = (float) (gp ? breath : 1.0);
        }
        int accentMain = has(l, "posColor") ? color(l, "posColor", 0xFFFF9F0A) : color(l, "color", 0xFFFF9F0A);
        int accentNeg = color(l, "negColor", 0xFF30D158);
        Grad gsh = null;
        JSONObject fg = l.optJSONObject("fillGradient");
        if (fg != null) gsh = makeGrad(fg, null);
        RectF oval = scratchRect;
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius);
        boolean showTip = rawBool(l, "showTipDot", false);
        float tipDeg = sa;
        int tipAccent = accentMain;

        if (!bidi) {
            drawArcSegment(c, oval, sa, sweep, l, color(l, "trackColor", 0x1FFFFFFF), null, sw, cap, true, false, 1f, 1f);
            double min = rawNum(l, "min", 0), max = rawNum(l, "max", 100);
            if (max <= min) max = min + 1;
            double ratio = clamp((val - min) / (max - min), 0, 1);
            tipDeg = sa + (float) (ratio * sweep);
            if (ratio > 0.005) {
                drawArcSegment(c, oval, sa, tipDeg - sa, l, accentMain, gsh, sw, cap, false, glow, glowMul, glowAlpha);
            }
        } else {
            float za = fn(l, "zeroAngle", 215), ga = fn(l, "gapAngle", 4), ea = sa + sweep;
            drawArcSegment(c, oval, sa, (za - ga) - sa, l, color(l, "negTrackColor", 0x3830D158), null, sw, cap, false, false, 1f, 1f);
            drawArcSegment(c, oval, za + ga, ea - (za + ga), l, color(l, "trackColor", 0x1FFFFFFF), null, sw, cap, false, false, 1f, 1f);
            if (val < -0.5) {
                double minNeg = rawNum(l, "minNeg", 60);
                if (!(minNeg > 0)) minNeg = 60;
                double rr = Math.min(1, Math.abs(val) / minNeg);
                float rsw = (float) (rr * (za - sa - ga - 2));
                tipDeg = za - ga - rsw;
                tipAccent = accentNeg;
                drawArcSegment(c, oval, tipDeg, rsw, l, accentNeg, null, sw, cap, false, glow, glowMul, glowAlpha);
            } else {
                double maxPos = rawNum(l, "maxPos", 160);
                if (!(maxPos > 0)) maxPos = 160;
                double pr = Math.min(1, Math.max(0, val) / maxPos);
                float psw = (float) (pr * (ea - za - ga - 2));
                tipDeg = za + ga + psw;
                if (psw > 1f) {
                    drawArcSegment(c, oval, za + ga, psw, l, accentMain, gsh, sw, cap, false, glow, glowMul, glowAlpha);
                }
            }
        }
        if (showTip) drawArcTipDot(c, cx, cy, radius, tipDeg, l, tipAccent);
    }

    private void drawTickRing(Canvas c, JSONObject l) {
        float cx = fn(l, "cx", 0), cy = fn(l, "cy", 0), radius = fn(l, "radius", 0);
        if (!(radius > 0)) return;
        int count = (int) Math.round(clamp(evalNum(l, "count", 40), 1, 360));
        int maj = Math.max(1, (int) Math.round(evalNum(l, "majorEvery", 4)));
        float sa = fn(l, "startAngle", 135), sweep = fn(l, "sweepAngle", 270);
        float majorLen = fn(l, "majorLen", 15), minorLen = fn(l, "minorLen", 8);
        float majorW = (float) clamp(fn(l, "majorWidth", 2.4), 0.05, 40), minorW = (float) clamp(fn(l, "minorWidth", 1.3), 0.05, 40);
        int majorCol = color(l, "majorColor", 0xB3FFFFFF);
        int minorCol = color(l, "minorColor", 0x40FFFFFF);
        boolean negBefore = has(l, "negBeforeAngle");
        float nba = fn(l, "negBeforeAngle", 0);
        int negCol = color(l, "negColor", 0xFF30D158);
        boolean showLabels = rawBool(l, "showLabels", false);
        float labelRadius = radius - 66f;
        if (has(l, "labelRadius")) labelRadius = fn(l, "labelRadius", labelRadius);
        float labelSize = (float) clamp(fn(l, "labelSize", 17), 1, 400);
        int labelCol = color(l, "labelColor", 0xFF8FA8BE);
        float labelStep = (float) rawNum(l, "labelStep", 5);
        if (labelStep == 0) labelStep = 5;

        Paint p = strokePaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        for (int i = 0; i <= count; i++) {
            double deg = sa + (i / (double) count) * sweep;
            double r = Math.toRadians(deg);
            float cos = (float) Math.cos(r), sin = (float) Math.sin(r);
            boolean isM = (i % maj) == 0;
            float inR = radius - (isM ? majorLen : minorLen);
            int col = (negBefore && deg < nba) ? negCol : (isM ? majorCol : minorCol);
            if (Color.alpha(col) == 0) continue;
            p.setColor(col);
            p.setStrokeWidth(isM ? majorW : minorW);
            c.drawLine(cx + inR * cos, cy + inR * sin, cx + radius * cos, cy + radius * sin, p);
            if (isM && showLabels) {
                configureTextPaint(textPaint, labelSize, "medium", "sans", 0);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(labelCol);
                c.drawText(String.valueOf(Math.round(i * labelStep)), cx + labelRadius * cos, cy + labelRadius * sin + 6f, textPaint);
            }
        }
        JSONArray custom = l.optJSONArray("customLabels");
        if (custom != null && custom.length() > 0) {
            for (int i = 0; i < custom.length(); i++) {
                JSONObject cl = custom.optJSONObject(i);
                if (cl == null) continue;
                String txt = Expr.evalTemplateTracked(rawStr(cl, "text", ""), work, effTokens, cycleFlag);
                if (txt == null || txt.isEmpty()) continue;
                double r = Math.toRadians(rawNum(cl, "angle", 0));
                float cos = (float) Math.cos(r), sin = (float) Math.sin(r);
                int col = has(cl, "color") ? color(cl, "color", labelCol) : labelCol;
                configureTextPaint(textPaint, labelSize, "medium", "sans", 0);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(col);
                c.drawText(txt, cx + labelRadius * cos, cy + labelRadius * sin + 6f, textPaint);
            }
        }
    }

    private void drawNeedle(Canvas c, JSONObject l, Node n) {
        double val = sample(n, SLOT_VAL, evalNum(l, "value", 0), EPS_VAL);
        float cx = fn(l, "cx", 0), cy = fn(l, "cy", 0), radius = fn(l, "radius", 0);
        if (!(radius > 0)) return;
        double min = rawNum(l, "min", 0), max = rawNum(l, "max", 200);
        if (max <= min) max = min + 1;
        double ratio = clamp((val - min) / (max - min), 0, 1);
        double rad = Math.toRadians(fn(l, "startAngle", 135) + ratio * fn(l, "sweepAngle", 270));
        int col = has(l, "stroke") ? color(l, "stroke", 0xFFFF3B30) : color(l, "fill", 0xFFFF3B30);
        float w = (float) clamp(fn(l, "strokeWidth", 6), 0.05, 200);
        Path p = scratchA;
        p.reset();
        p.moveTo(cx, cy);
        p.lineTo(cx + radius * (float) Math.cos(rad), cy + radius * (float) Math.sin(rad));
        strokePath(c, p, l, col, w, Paint.Cap.ROUND);
    }

    // ------------------------------------------------------------------ sparkline

    private void drawSparkline(Canvas c, JSONObject l, Node n) {
        int cap = (int) Math.round(clamp(rawNum(l, "sampleCount", 48), 8, 120));
        long iv = Math.round(clamp(rawNum(l, "sampleIntervalMs", 250), 50, 2000));
        if (n.spark == null || n.spark.length != cap) {
            n.spark = new double[cap];
            n.sparkLen = 0;
            n.sparkLastMs = 0;
        }
        double val = evalNum(l, "value", rawNum(l, "zeroValue", 0));
        if (n.sparkLen == 0 || nowMs - n.sparkLastMs >= iv || nowMs < n.sparkLastMs) {
            if (n.sparkLen < cap) {
                n.spark[n.sparkLen++] = val;
            } else {
                System.arraycopy(n.spark, 1, n.spark, 0, cap - 1);
                n.spark[cap - 1] = val;
            }
            n.sparkLastMs = nowMs;
        } else {
            n.spark[n.sparkLen - 1] = val;
        }

        float bx = fn(l, "x", 0), by = fn(l, "y", 0), bw = fn(l, "w", 240), bh = fn(l, "h", 80);
        if (!(bw > 0) || !(bh > 0)) return;
        double minV = rawNum(l, "min", -60), maxV = rawNum(l, "max", 120);
        if (maxV < minV + 1) maxV = minV + 1;
        double zv = rawNum(l, "zeroValue", 0);
        float zeroY = by + bh * (float) (1.0 - (clamp(zv, minV, maxV) - minV) / (maxV - minV));

        if (has(l, "baselineColor")) {
            int bc = color(l, "baselineColor", 0x33FFFFFF);
            if (Color.alpha(bc) > 0) {
                Paint p = strokePaint;
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.5f);
                p.setColor(bc);
                p.setPathEffect(new DashPathEffect(new float[]{5f, 5f}, 0f));
                c.drawLine(bx, zeroY, bx + bw, zeroY, p);
            }
        }
        int len = n.sparkLen;
        if (len < 2) return;
        float stepX = bw / (float) Math.max(1, cap - 1);
        float startX = bx + bw - (len - 1) * stepX;
        for (int i = 0; i < len && i < 136; i++) {
            double v = n.spark[i];
            pxBuf[i] = startX + i * stepX;
            pyBuf[i] = by + bh * (float) (1.0 - (clamp(v, minV, maxV) - minV) / (maxV - minV));
            pvBuf[i] = (float) v;
        }
        Path line = scratchA;
        Path fill = scratchB;
        line.reset();
        fill.reset();
        // 折线（平滑二次曲线，与预览器一致）
        line.moveTo(pxBuf[0], pyBuf[0]);
        for (int i = 1; i < len; i++) {
            float mx = (pxBuf[i - 1] + pxBuf[i]) * 0.5f, my = (pyBuf[i - 1] + pyBuf[i]) * 0.5f;
            line.quadTo(pxBuf[i - 1], pyBuf[i - 1], mx, my);
            if (i == len - 1) line.lineTo(pxBuf[i], pyBuf[i]);
        }
        // 面积（闭合到零基准线）
        fill.moveTo(pxBuf[0], zeroY);
        fill.lineTo(pxBuf[0], pyBuf[0]);
        for (int i = 1; i < len; i++) {
            float mx = (pxBuf[i - 1] + pxBuf[i]) * 0.5f, my = (pyBuf[i - 1] + pyBuf[i]) * 0.5f;
            fill.quadTo(pxBuf[i - 1], pyBuf[i - 1], mx, my);
            if (i == len - 1) fill.lineTo(pxBuf[i], pyBuf[i]);
        }
        fill.lineTo(pxBuf[len - 1], zeroY);
        fill.close();

        int posCol = has(l, "posColor") ? color(l, "posColor", 0xFF5AC8FA) : color(l, "color", 0xFF5AC8FA);
        int negCol = color(l, "negColor", 0xFF30D158);
        float sw = (float) clamp(fn(l, "strokeWidth", 3), 0.1f, 100);
        float fa = (float) clamp(rawNum(l, "fillAlpha", 0.28), 0, 1);
        drawSparkRegion(c, line, fill, bx - sw, by - sw, bx + bw + sw, zeroY + sw, posCol, sw, fa);
        drawSparkRegion(c, line, fill, bx - sw, zeroY, bx + bw + sw, by + bh + sw, negCol, sw, fa);
        if (rawBool(l, "showTipDot", false)) {
            int last = len - 1;
            float tr = (float) clamp(fn(l, "tipDotRadius", 4.5f), 0.1f, 100f);
            Paint p = fillPaint;
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(pxBuf[last], pyBuf[last], tr, p);
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f);
            p.setColor(pvBuf[last] < zv ? negCol : posCol);
            c.drawCircle(pxBuf[last], pyBuf[last], tr, p);
        }
    }

    private void drawSparkRegion(Canvas c, Path line, Path fill, float l, float t, float r, float b,
                                 int col, float sw, float fillAlpha) {
        int s = c.save();
        try {
            c.clipRect(l, t, r, b);
            if (fillAlpha > 0.01f && Color.alpha(col) > 0) {
                Paint p = fillPaint;
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.FILL);
                p.setColor(withAlphaFactor(col, fillAlpha));
                c.drawPath(fill, p);
            }
            if (Color.alpha(col) > 0) {
                Paint p = strokePaint;
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(sw);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setColor(col);
                c.drawPath(line, p);
            }
        } finally {
            c.restoreToCount(s);
        }
    }

    // ------------------------------------------------------------------ path_gauge

    private void drawPathGauge(Canvas c, JSONObject l, Node n) {
        if (n.svgPath == null) return;
        if (n.pathLen < 0) {
            float total = 0;
            try {
                PathMeasure pm = new PathMeasure(n.svgPath, false);
                do {
                    total += pm.getLength();
                } while (pm.nextContour());
            } catch (RuntimeException e) {
                total = 0;
            }
            n.pathLen = total;
        }
        float vw = fn(l, "viewBoxW", 24), vh = fn(l, "viewBoxH", 24);
        if (!(vw > 0)) vw = 24;
        if (!(vh > 0)) vh = 24;
        float w = fn(l, "w", 0), h = fn(l, "h", 0);
        float sw = (float) clamp(fn(l, "strokeWidth", 12), 0.01f, 500f);
        Paint.Cap cap = capOf(l, Paint.Cap.ROUND);
        int s = c.save();
        try {
            c.translate(fn(l, "x", 0), fn(l, "y", 0));
            if (w > 0 && h > 0) c.scale(w / vw, h / vh);
            if (has(l, "trackColor")) {
                int tc = color(l, "trackColor", 0x26FFFFFF);
                if (Color.alpha(tc) > 0) {
                    Paint p = strokePaint;
                    p.reset();
                    p.setAntiAlias(true);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(sw);
                    p.setStrokeCap(cap);
                    p.setStrokeJoin(Paint.Join.ROUND);
                    p.setColor(tc);
                    applyVectorFx(p, l, false, 0);
                    c.drawPath(n.svgPath, p);
                }
            }
            double val = sample(n, SLOT_VAL, evalNum(l, "value", 0), EPS_VAL);
            double min = rawNum(l, "min", 0), max = rawNum(l, "max", 100);
            if (max <= min) max = min + 1;
            double ratio = clamp((val - min) / (max - min), 0, 1);
            if (ratio > 0.002 && n.pathLen > 0) {
                Path seg = scratchA;
                seg.reset();
                if (ratio >= 0.9995) {
                    seg.set(n.svgPath);
                } else {
                    float remain = (float) (n.pathLen * ratio);
                    try {
                        PathMeasure pm = new PathMeasure(n.svgPath, false);
                        do {
                            if (remain <= 0) break;
                            float len = pm.getLength();
                            float take = Math.min(len, remain);
                            if (take > 0) pm.getSegment(0f, take, seg, true);
                            remain -= take;
                        } while (pm.nextContour());
                    } catch (RuntimeException e) {
                        seg.reset();
                    }
                }
                Grad gr = null;
                JSONObject fg = l.optJSONObject("fillGradient");
                if (fg != null) gr = makeGrad(fg, null);
                Paint p = strokePaint;
                p.reset();
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(sw);
                p.setStrokeCap(cap);
                p.setStrokeJoin(Paint.Join.ROUND);
                applyVectorFx(p, l, false, 0);
                if (gr != null && gr.shader != null) {
                    p.setShader(gr.shader);
                    p.setColor(0xFFFFFFFF);
                } else {
                    p.setColor(has(l, "posColor") ? color(l, "posColor", 0xFF0A84FF) : color(l, "color", 0xFF0A84FF));
                }
                c.drawPath(seg, p);
            }
        } finally {
            c.restoreToCount(s);
        }
    }

    // ------------------------------------------------------------------ wave_ribbon / particle_field

    private void drawWaveRibbon(Canvas c, JSONObject l) {
        animSeen = true;
        float bx = fn(l, "x", 0), by = fn(l, "y", 0), bw = fn(l, "w", 300), bh = fn(l, "h", 120);
        if (!(bw > 0) || !(bh > 0)) return;
        double tSec = nowMs / 1000.0;
        double amp = clamp(evalNum(l, "amplitude", 0.65), 0.05, 1.0);
        float midY = by + bh * 0.5f;
        float maxAmpPx = (float) (bh * 0.44 * amp);
        int pCol = has(l, "color") ? color(l, "color", 0xFF32D7FF)
                : (has(l, "fill") ? color(l, "fill", 0xFF32D7FF) : color(l, "stroke", 0xFF32D7FF));
        int sCol = has(l, "secondaryColor") ? color(l, "secondaryColor", pCol) : pCol;
        int count = (int) Math.round(clamp(rawNum(l, "waveCount", 3), 1, 5));
        double freqBase = rawNum(l, "frequency", 2.5);
        double spd = rawNum(l, "speed", 0.8);
        boolean fadeEdges = rawBool(l, "fadeEdges", true);
        boolean glowOn = rawBool(l, "glow", true);
        float swBase = (float) clamp(rawNum(l, "strokeWidth", 2.5), 0.1, 100);
        Paint p = strokePaint;
        for (int wi = 0; wi < count; wi++) {
            int col = (wi % 2 == 0) ? pCol : sCol;
            float wAmp = maxAmpPx * (1f - 0.18f * wi);
            double freq = freqBase * (1.0 + 0.22 * wi);
            double ph = wi * 1.15 - tSec * spd * Math.PI * 2.0 * (1.0 + 0.12 * wi);
            float aFactor = (float) (1.0 - 0.2 * (count == 1 ? 0 : wi / (double) (count - 1)));
            Path path = scratchA;
            path.reset();
            for (int s = 0; s <= 32; s++) {
                double u = s / 32.0;
                float px = bx + (float) u * bw;
                double env = fadeEdges ? Math.sin(u * Math.PI) : 1.0;
                float py = midY + (float) (Math.sin(u * freq * Math.PI * 2.0 + ph) * wAmp * env);
                if (s == 0) path.moveTo(px, py); else path.lineTo(px, py);
            }
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            if (glowOn) {
                if (wi == 0) {
                    p.setColor(withAlphaFactor(col, aFactor * 0.07f)); p.setStrokeWidth(swBase * 16.5f); c.drawPath(path, p);
                    p.setColor(withAlphaFactor(col, aFactor * 0.15f)); p.setStrokeWidth(swBase * 9.8f); c.drawPath(path, p);
                } else {
                    p.setColor(withAlphaFactor(col, aFactor * 0.12f)); p.setStrokeWidth(swBase * 7.5f); c.drawPath(path, p);
                }
                p.setColor(withAlphaFactor(col, aFactor * 0.28f)); p.setStrokeWidth(swBase * 4.8f); c.drawPath(path, p);
                p.setColor(withAlphaFactor(col, aFactor * 0.48f)); p.setStrokeWidth(swBase * 2.3f); c.drawPath(path, p);
            }
            p.setColor(withAlphaFactor(col, aFactor));
            p.setStrokeWidth(Math.max(1f, swBase * (1f - 0.16f * wi)));
            c.drawPath(path, p);
            if (glowOn && wi <= 1) {
                p.setColor(withAlphaFactor(0xFFFFFFFF, aFactor * (wi == 0 ? 0.85f : 0.48f)));
                p.setStrokeWidth(Math.max(1f, swBase * 0.5f));
                c.drawPath(path, p);
            }
        }
        int pCount = (int) Math.round(clamp(rawNum(l, "particles", 16), 0, 60));
        if (pCount > 0) {
            double dirSign = spd >= 0 ? 1 : -1;
            double pSpd = Math.max(0.08, Math.abs(spd) * 0.24);
            Paint fp = fillPaint;
            for (int i = 0; i < pCount; i++) {
                double s1 = ((i * 73 + 19) % 97) / 97.0;
                double s2 = ((i * 41 + 31) % 89) / 89.0;
                double s3 = ((i * 29 + 7) % 53) / 53.0;
                double rawU = s1 + dirSign * tSec * pSpd * (0.65 + 0.7 * s2);
                double u = rawU - Math.floor(rawU);
                double env = fadeEdges ? Math.sin(u * Math.PI) : 1.0;
                if (env <= 0.04) continue;
                float px = bx + (float) u * bw;
                double phase = u * freqBase * Math.PI * 2.0 - tSec * spd * Math.PI * 2.0;
                float py = midY + (float) ((Math.sin(phase + s3 * Math.PI * 2.0) * maxAmpPx * 0.55 + (s2 - 0.5) * 2.0 * maxAmpPx * 0.75) * env);
                float pr = (float) (1.4 + s3 * 2.4);
                int ptCol = (i % 3 == 0) ? sCol : pCol;
                float pAlpha = (float) (env * (0.45 + 0.55 * s3));
                fp.reset();
                fp.setAntiAlias(true);
                fp.setStyle(Paint.Style.FILL);
                if (glowOn) {
                    fp.setColor(withAlphaFactor(ptCol, pAlpha * 0.26f));
                    c.drawCircle(px, py, pr * 3.0f, fp);
                }
                fp.setColor(withAlphaFactor(ptCol, pAlpha));
                c.drawCircle(px, py, pr, fp);
            }
        }
    }

    private void drawParticleField(Canvas c, JSONObject l) {
        animSeen = true;
        boolean chg = chargingScene;
        int maxPerLayer = chg ? 120 : 60;
        int maxTotal = chg ? 180 : 100;
        int remain = Math.max(0, maxTotal - particleTotal);
        int req = (int) Math.round(clamp(rawNum(l, "count", 36), 0, maxPerLayer));
        int drawCount = Math.min(req, remain);
        if (drawCount <= 0) return;
        particleTotal += drawCount;
        double tSec = nowMs / 1000.0;
        double spd = clamp(evalNum(l, "speed", 1.0), -5, 5);
        int pCol = has(l, "color") ? color(l, "color", 0xFF38BDF8) : color(l, "fill", 0xFF38BDF8);
        int sCol = has(l, "secondaryColor") ? color(l, "secondaryColor", pCol) : pCol;
        float sizeMin = (float) clamp(fn(l, "sizeMin", 4), 2, 28);
        float sizeMax = (float) clamp(fn(l, "sizeMax", 10), 2, 28);
        if (sizeMax < sizeMin) sizeMax = sizeMin;
        boolean glowOn = rawBool(l, "glow", true);
        String em = rawStr(l, "emitter", "radial").trim().toLowerCase(Locale.US);
        float bx = fn(l, "x", 0), by = fn(l, "y", 0), bw = fn(l, "w", 400), bh = fn(l, "h", 200);
        if (!(bw > 0)) bw = 400;
        if (!(bh > 0)) bh = 200;
        float cx = has(l, "cx") ? fn(l, "cx", 0) : bx + bw * 0.5f;
        float cy = has(l, "cy") ? fn(l, "cy", 0) : by + bh * 0.5f;
        float inR = Math.max(0, fn(l, "innerRadius", 40));
        float outR = Math.max(inR + 10, fn(l, "outerRadius", 260));
        float rxraw = fn(l, "rx", 0), ryraw = fn(l, "ry", 0);
        float rxScale = rxraw > 0 ? rxraw / outR : 1f;
        float ryScale = ryraw > 0 ? ryraw / outR : 1f;
        double dirRad = Math.toRadians(rawNum(l, "directionDeg", 0));
        double spreadRad = Math.toRadians(rawNum(l, "spreadDeg", 20));
        Paint p = fillPaint;
        for (int i = 0; i < drawCount; i++) {
            double s1 = ((i * 73 + 19) % 97) / 97.0;
            double s2 = ((i * 41 + 31) % 89) / 89.0;
            double s3 = ((i * 29 + 7) % 53) / 53.0;
            double s4 = ((i * 59 + 13) % 83) / 83.0;
            double rawU = s1 + tSec * (0.18 * spd) * (0.65 + 0.7 * s2);
            double u = rawU - Math.floor(rawU);
            double env = Math.sin(u * Math.PI);
            if (env <= 0.03) continue;
            float px, py;
            if ("rect".equals(em)) {
                double ang = dirRad + (s4 - 0.5) * spreadRad;
                double startX = bx + s2 * bw, startY = by + s3 * bh;
                double dist = Math.hypot(bw, bh) * 0.55 * u;
                double vx = startX - bx + Math.cos(ang) * dist;
                double vy = startY - by + Math.sin(ang) * dist;
                vx = ((vx % bw) + bw) % bw;
                vy = ((vy % bh) + bh) % bh;
                px = (float) (bx + vx);
                py = (float) (by + vy);
            } else {
                double ang = s4 * Math.PI * 2.0 + tSec * 0.12 * (s2 - 0.5);
                double r = inR + (outR - inR) * u;
                px = (float) (cx + Math.cos(ang) * r * rxScale);
                py = (float) (cy + Math.sin(ang) * r * ryScale);
            }
            float pr = (float) ((sizeMin + (sizeMax - sizeMin) * s3) * (0.55 + 0.45 * env) * 0.5);
            int col = (i % 3 == 0) ? sCol : pCol;
            float pAlpha = (float) (env * (0.35 + 0.65 * s3));
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.FILL);
            if (glowOn) {
                p.setColor(withAlphaFactor(col, pAlpha * 0.35f));
                c.drawCircle(px, py, pr * 2.4f, p);
            }
            p.setColor(withAlphaFactor(col, pAlpha));
            c.drawCircle(px, py, pr, p);
        }
    }

    // ------------------------------------------------------------------ 数据读取辅助（部件）

    private Object dv(String key) {
        return work.get(key);
    }

    private boolean hasData(String key) {
        return work.get(key) != null;
    }

    /** 读取布尔数据；键缺失返回 null。 */
    private Boolean boolData(String key) {
        Object v = work.get(key);
        if (v == null) return null;
        return Boolean.valueOf(Expr.isTruthy(v));
    }

    private boolean truthyKey(String key) {
        return Expr.isTruthy(work.get(key));
    }

    private String dstr(String key) {
        Object v = work.get(key);
        if (v == null) return null;
        return Expr.display(v);
    }

    private String dstrTrim(String key) {
        String s = dstr(key);
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private double dnum(String key, double def) {
        return Expr.num(work.get(key), def);
    }

    // ------------------------------------------------------------------ 业务微件

    private void drawBatteryIcon(Canvas c, JSONObject l) {
        float x = fn(l, "x", 0), y = fn(l, "y", 0), w = fn(l, "w", 44), h = fn(l, "h", 24);
        if (!(w > 0) || !(h > 0)) return;
        int bc = color(l, "primaryColor", 0xFFFFFFFF);
        int acc = color(l, "accentColor", 0xFF19A95B);
        int low = color(l, "lowColor", 0xFFD93829);
        float bodyR = x + Math.max(1f, w - 8f);
        strokeRoundRect(c, x, y, bodyR, y + h, 8f, bc, 4f);
        float tw = Math.min(8f, Math.max(2f, w * 0.25f));
        fillRoundRect(c, x + w - 8f, y + h * 0.28f, x + w - 8f + tw, y + h * 0.72f, 3f, bc);
        Object socObj = work.get("vehicle.socValue");
        if (socObj == null) socObj = work.get("vehicle.socPercent");
        if (socObj != null) {
            double soc = clamp(Expr.num(socObj, 0), 0, 100);
            int fillCol = soc <= 20 ? low : acc;
            float lvlW = (w - 20f) * (float) (soc / 100.0);
            if (lvlW > 0.3f) {
                fillRoundRect(c, x + 6f, y + 6f, x + 6f + lvlW, y + h - 6f, 4f, fillCol);
            }
        }
    }

    private void drawGearStrip(Canvas c, JSONObject l) {
        String gear = dstr("vehicle.gearText");
        if (gear == null) gear = dstr("vehicle.gear");
        gear = gear == null ? "" : gear.trim().toUpperCase(Locale.US);
        boolean isP;
        if (hasData("vehicle.isGearP")) isP = truthyKey("vehicle.isGearP");
        else isP = "P".equals(gear);
        int acc = color(l, "accentColor", 0xFFFF9F0A);
        int muted = color(l, "mutedColor", 0xFF8FA8BE);
        String variant = rawStr(l, "variant", "bar").trim().toLowerCase(Locale.US);
        if ("pill".equals(variant)) {
            float pw = fn(l, "w", 158), ph = fn(l, "h", 42);
            if (!(pw > 0)) pw = 158;
            if (!(ph > 0)) ph = 42;
            float cx = has(l, "cx") ? fn(l, "cx", 0) : fn(l, "x", 0) + pw * 0.5f;
            float y = fn(l, "y", 0);
            int bg = color(l, "bgColor", 0x17FFFFFF);
            int st = color(l, "stroke", 0x26FFFFFF);
            fillRoundRect(c, cx - pw * 0.5f, y, cx + pw * 0.5f, y + ph, ph * 0.5f, bg);
            strokeRoundRect(c, cx - pw * 0.5f, y, cx + pw * 0.5f, y + ph, ph * 0.5f, st, 1.5f);
            float scaleW = pw / 158f, scaleH = ph / 42f;
            String[] gs = {"P", "R", "N", "D"};
            for (int i = 0; i < 4; i++) {
                String g = gs[i];
                boolean act = "P".equals(g) ? isP : g.equals(gear);
                configureTextPaint(textPaint, 21f * scaleH, act ? "bold" : "medium", "sans", 0);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(act ? acc : muted);
                c.drawText(g, cx - 51f * scaleW + i * 34f * scaleW, y + 28f * scaleH, textPaint);
            }
        } else {
            float bx = fn(l, "x", 0), by = fn(l, "y", 0);
            int activeBg = color(l, "activeBgColor", 0xFF1376C5);
            String[] gs = {"R", "P", "N", "D"};
            for (int i = 0; i < 4; i++) {
                String g = gs[i];
                boolean act = "P".equals(g) ? isP : g.equals(gear);
                float gx = bx + i * 72f;
                if (act) fillRoundRect(c, gx - 8f, by - 34f, gx + 40f, by + 14f, 10f, activeBg);
                configureTextPaint(textPaint, 34f, act ? "bold" : "medium", "sans", 0);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(act ? 0xFFFFFFFF : muted);
                c.drawText(g, gx + 4f, by + 2f, textPaint);
            }
        }
    }

    private void drawLightBar(Canvas c, JSONObject l) {
        String variant = rawStr(l, "variant", "").trim().toLowerCase(Locale.US);
        if ("gb".equals(variant)) {
            boolean pos = truthyKey("vehicle.positionLightOn");
            boolean low = truthyKey("vehicle.lowBeamOn");
            boolean high = truthyKey("vehicle.highBeamOn");
            boolean fog = truthyKey("vehicle.rearFogOn");
            int cnt = (pos ? 1 : 0) + (low ? 1 : 0) + (high ? 1 : 0) + (fog ? 1 : 0);
            if (cnt == 0) return;
            float h = fn(l, "h", 32);
            if (!(h > 0)) h = 32;
            float s = h / 32f;
            float iconW = 34f * s, gap = 12f * s;
            float totalW = cnt * iconW + (cnt - 1) * gap;
            float cy = has(l, "cy") ? fn(l, "cy", 0) : fn(l, "y", 0);
            String align = rawStr(l, "align", "left").trim().toLowerCase(Locale.US);
            float baseX = "center".equals(align) ? (has(l, "cx") ? fn(l, "cx", 0) : fn(l, "x", 0)) : fn(l, "x", 0);
            float curX = "center".equals(align) ? baseX - totalW * 0.5f : ("right".equals(align) ? baseX - totalW : baseX);
            float lw = 2.4f * s;
            int green = 0xFF30D158, blue = 0xFF0A84FF, amber = 0xFFFF9F0A;
            Paint p = strokePaint;
            Path path = scratchA;
            if (pos) {
                float ix = curX + 17f * s;
                p.reset(); p.setAntiAlias(true); p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(lw); p.setColor(green);
                c.drawArc(ix - 2f * s - 6.5f * s, cy - 6.5f * s, ix - 2f * s + 6.5f * s, cy + 6.5f * s, 90f, 180f, false, p);
                c.drawLine(ix - 2f * s, cy - 6.5f * s, ix - 2f * s, cy + 6.5f * s, p);
                c.drawArc(ix + 2f * s - 6.5f * s, cy - 6.5f * s, ix + 2f * s + 6.5f * s, cy + 6.5f * s, -90f, 180f, false, p);
                c.drawLine(ix + 2f * s, cy - 6.5f * s, ix + 2f * s, cy + 6.5f * s, p);
                path.reset();
                path.moveTo(ix - 11f * s, cy - 4.5f * s); path.lineTo(ix - 15.8f * s, cy - 6.8f * s);
                path.moveTo(ix - 11.5f * s, cy); path.lineTo(ix - 16.5f * s, cy);
                path.moveTo(ix - 11f * s, cy + 4.5f * s); path.lineTo(ix - 15.8f * s, cy + 6.8f * s);
                path.moveTo(ix + 11f * s, cy - 4.5f * s); path.lineTo(ix + 15.8f * s, cy - 6.8f * s);
                path.moveTo(ix + 11.5f * s, cy); path.lineTo(ix + 16.5f * s, cy);
                path.moveTo(ix + 11f * s, cy + 4.5f * s); path.lineTo(ix + 15.8f * s, cy + 6.8f * s);
                c.drawPath(path, p);
                curX += iconW + gap;
            }
            if (low) {
                float ex = curX + 18f * s;
                p.reset(); p.setAntiAlias(true); p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(lw); p.setColor(green);
                c.drawArc(ex - 13.5f * s, cy - 9.5f * s, ex + 13.5f * s, cy + 9.5f * s, -90f, 180f, false, p);
                c.drawLine(ex, cy - 9.5f * s, ex, cy + 9.5f * s, p);
                path.reset();
                for (int i = 0; i < 4; i++) {
                    float ry0 = cy - 7.5f * s + i * 5.0f * s;
                    path.moveTo(curX + 13.5f * s, ry0);
                    path.lineTo(curX + 2.5f * s, ry0 + 4.2f * s);
                }
                c.drawPath(path, p);
                curX += iconW + gap;
            }
            if (high) {
                float ex = curX + 18f * s;
                p.reset(); p.setAntiAlias(true); p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(lw); p.setColor(blue);
                c.drawArc(ex - 13.5f * s, cy - 9.5f * s, ex + 13.5f * s, cy + 9.5f * s, -90f, 180f, false, p);
                c.drawLine(ex, cy - 9.5f * s, ex, cy + 9.5f * s, p);
                path.reset();
                for (int i = 0; i < 4; i++) {
                    float ry0 = cy - 7.5f * s + i * 5.0f * s;
                    path.moveTo(curX + 13.5f * s, ry0);
                    path.lineTo(curX + 2.5f * s, ry0);
                }
                c.drawPath(path, p);
                curX += iconW + gap;
            }
            if (fog) {
                float ex = curX + 15.5f * s;
                p.reset(); p.setAntiAlias(true); p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(lw); p.setColor(amber);
                c.drawArc(ex - 13f * s, cy - 9.5f * s, ex + 13f * s, cy + 9.5f * s, 90f, 180f, false, p);
                c.drawLine(ex, cy - 9.5f * s, ex, cy + 9.5f * s, p);
                path.reset();
                path.moveTo(curX + 19.5f * s, cy - 6f * s); path.lineTo(curX + 31.5f * s, cy - 6f * s);
                path.moveTo(curX + 19.5f * s, cy); path.lineTo(curX + 31.5f * s, cy);
                path.moveTo(curX + 19.5f * s, cy + 6f * s); path.lineTo(curX + 31.5f * s, cy + 6f * s);
                c.drawPath(path, p);
                float wx = curX + 25.0f * s;
                path.reset();
                path.moveTo(wx, cy - 10.5f * s);
                path.quadTo(wx + 3.4f * s, cy - 5.2f * s, wx, cy);
                path.quadTo(wx - 3.4f * s, cy + 5.2f * s, wx, cy + 10.5f * s);
                c.drawPath(path, p);
            }
            return;
        }
        // 经典模式（v1.7 之前的内置微件）：灯泡 + ADAS 文案（车速 ≥ 40 琥珀色，否则 muted）+ 转向箭头
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        int muted = color(l, "mutedColor", 0xFF8FA8BE);
        configureTextPaint(textPaint, 26, "bold", "sans", 0);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFF149E57);
        c.drawText("💡", x, y + 8, textPaint);
        double speed = dnum("vehicle.speedKmh", 0);
        textPaint.setColor(speed >= 40 ? 0xFFE68A00 : muted);
        c.drawText("ADAS", x + 56, y + 8, textPaint);
        boolean lt = truthyKey("vehicle.leftTurnOn"), rt = truthyKey("vehicle.rightTurnOn");
        if (lt || rt) {
            textPaint.setColor(0xFF149E57);
            c.drawText((lt ? "◀ " : "") + (rt ? "▶" : ""), x + 168, y + 8, textPaint);
        }
    }

    private void drawFaultBadges(Canvas c, JSONObject l) {
        ArrayList<String> badges = new ArrayList<String>();
        if (truthyKey("vehicle.isReady")) {
            Object fn = work.get("vehicle.faultNames");
            if (fn == null) fn = work.get("vehicle.faultLamps");
            if (fn == null) fn = work.get("vehicle.systemFaults");
            if (fn instanceof JSONArray) {
                JSONArray a = (JSONArray) fn;
                for (int i = 0; i < a.length(); i++) {
                    String s = Expr.display(a.opt(i));
                    if (s != null && !s.trim().isEmpty() && !badges.contains(s.trim())) badges.add(s.trim());
                }
            } else if (fn instanceof Iterable) {
                for (Object o : (Iterable<?>) fn) {
                    String s = Expr.display(o);
                    if (s != null && !s.trim().isEmpty() && !badges.contains(s.trim())) badges.add(s.trim());
                }
            } else if (fn instanceof Object[]) {
                for (Object o : (Object[]) fn) {
                    String s = Expr.display(o);
                    if (s != null && !s.trim().isEmpty() && !badges.contains(s.trim())) badges.add(s.trim());
                }
            } else if (fn instanceof String) {
                String[] parts = ((String) fn).split("[,，;；、|]");
                for (String s : parts) {
                    if (s != null && !s.trim().isEmpty() && !badges.contains(s.trim())) badges.add(s.trim());
                }
            }
            if (badges.isEmpty()) {
                double fc = dnum("vehicle.faultCount", 0);
                if (fc > 0) badges.add(fc > 1 ? ("故障×" + Math.round(fc)) : "故障");
            }
        }
        if (truthyKey("vehicle.tireLeakAlert") && !badges.contains("漏气")) badges.add("漏气");
        if (truthyKey("vehicle.tirePressAlert") && !badges.contains("胎压系")) badges.add("胎压异常");
        if (truthyKey("vehicle.tireTempAlert")) badges.add("胎温高");
        String doorLabel = dstrTrim("vehicle.doorAlertLabel");
        if (doorLabel == null && truthyKey("vehicle.doorsKnown") && truthyKey("vehicle.anyDoorOpen")) doorLabel = "车门未关";
        if (doorLabel != null) badges.add(doorLabel);
        int total = badges.size();
        if (total == 0) return;

        int maxCount = Math.max(1, (int) Math.round(fn(l, "maxCount", 4)));
        ArrayList<String> drawList = new ArrayList<String>();
        if (total > maxCount) {
            int keep = Math.max(0, maxCount - 1);
            for (int i = 0; i < keep && i < total; i++) drawList.add(badges.get(i));
            drawList.add("+" + (total - keep));
        } else {
            drawList.addAll(badges);
        }
        boolean right = "right".equalsIgnoreCase(rawStr(l, "align", "left").trim());
        float bx = fn(l, "x", 0), y = fn(l, "y", 0);
        configureTextPaint(textPaint, 24, "bold", "sans", 0);
        textPaint.setTextAlign(Paint.Align.LEFT);
        for (int i = 0; i < drawList.size(); i++) {
            String txt = drawList.get(i);
            float w = textPaint.measureText(txt) + 22f;
            float drawX = right ? bx - w : bx;
            fillRoundRect(c, drawX, y - 28f, drawX + w, y + 8f, 8f, 0xFFD93829);
            textPaint.setColor(0xFFFFFFFF);
            c.drawText(txt, drawX + 11f, y - 2f, textPaint);
            bx = right ? drawX - 10f : drawX + w + 10f;
        }
    }

    private int trafficStatus() {
        Object v = work.get("navi.trafficLightStatus");
        int s = (int) Math.round(Expr.num(v, 0));
        if (s == 1 || s == 2 || s == 4) return s;
        return 4;
    }

    private static String trafficLabel(int status) {
        if (status == 1) return "红灯";
        if (status == 2) return "黄灯";
        return "绿灯";
    }

    private static int trafficColor(int status) {
        if (status == 1) return 0xFFFF453A;
        if (status == 2) return 0xFFFF9F0A;
        return 0xFF30D158;
    }

    private void drawNaviCard(Canvas c, JSONObject l) {
        boolean hasShow = hasData("navi.showCard");
        boolean hasActive = hasData("navi.active");
        boolean hasLight = hasData("navi.hasTrafficLight");
        boolean naviOn = hasActive ? truthyKey("navi.active")
                : (dstrTrim("navi.nextRoadName") != null || dstrTrim("navi.remainDistance") != null || dstrTrim("navi.routeRemainDistance") != null);
        boolean lightOn = hasLight && truthyKey("navi.hasTrafficLight");
        boolean show = hasShow ? truthyKey("navi.showCard") : (naviOn || lightOn);
        if (!show || (!naviOn && !lightOn)) {
            if (!show) return;
            if (!naviOn && !lightOn) return;
        }
        String road = dstrTrim("navi.nextRoadName");
        String dist = dstrTrim("navi.remainDistance");
        String routeRemain = dstrTrim("navi.routeRemainDistance");
        String remainTime = dstrTrim("navi.remainTime");
        String arrivalShort = dstrTrim("navi.arrivalTimeShort");
        String arrivalText = dstrTrim("navi.arrivalTimeText");
        double secD = dnum("navi.trafficLightSec", -1);
        int tStatus = trafficStatus();
        String tLabel = trafficLabel(tStatus);
        int tColor = trafficColor(tStatus);
        String lightPhrase = "";
        if (lightOn) lightPhrase = "● " + tLabel + (secD >= 0 ? " " + Math.round(secD) + " 秒" : "");
        String subLine = "";
        if (naviOn && lightOn) subLine = "前方" + tLabel + (secD >= 0 ? " " + Math.round(secD) + "秒" : "");
        String title;
        if (naviOn) {
            if (dist != null && road != null) title = "↱ " + dist + " 进入 " + road;
            else if (dist != null) title = "↱ " + dist;
            else if (road != null) title = "↱ " + road;
            else if (routeRemain != null) title = "↱ " + routeRemain;
            else title = "↱ 导航中";
        } else {
            title = lightPhrase;
        }
        String arrival = arrivalShort != null ? (arrivalShort.contains("到达") ? arrivalShort : arrivalShort + " 到达")
                : (arrivalText != null ? arrivalText : (remainTime != null ? remainTime : null));

        int primary = color(l, "primaryColor", 0xFFFFFFFF);
        int secondary = color(l, "secondaryColor", 0xFFA0B4CC);
        int accent = color(l, "accentColor", 0xFF30D158);
        String variant = rawStr(l, "variant", "pill").trim().toLowerCase(Locale.US);
        if ("top_right".equals(variant)) {
            float x = fn(l, "x", 674), y = fn(l, "y", 14);
            configureTextPaint(textPaint, 52, "bold", "sans", 0);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            if (naviOn) {
                textPaint.setColor(primary);
                String big = "↱" + (dist != null ? " " + dist : "");
                c.drawText(big, x, y + 88, textPaint);
                if (road != null) {
                    configureTextPaint(textPaint, 34, "medium", "sans", 0);
                    textPaint.setTextAlign(Paint.Align.RIGHT);
                    textPaint.setColor(secondary);
                    c.drawText(road, x, y + 142, textPaint);
                }
            }
            if (lightOn) {
                configureTextPaint(textPaint, 36, "bold", "sans", 0);
                textPaint.setTextAlign(Paint.Align.RIGHT);
                textPaint.setColor(tColor);
                c.drawText(lightPhrase, x, y + (naviOn ? 210 : 94), textPaint);
            }
            return;
        }
        // pill / slanted
        float x = fn(l, "x", 674), y = fn(l, "y", 14), w = fn(l, "w", 700), h = fn(l, "h", 90);
        if (!(w > 0) || !(h > 0)) return;
        int bg = color(l, "bgColor", 0xCC0A0F18);
        int strokeC = color(l, "stroke", 0x26FFFFFF);
        float cr = Math.min(24f, h * 0.35f);
        fillRoundRect(c, x, y, x + w, y + h, cr, bg);
        strokeRoundRect(c, x, y, x + w, y + h, cr, strokeC, 1.5f);
        float pad = Math.max(16f, Math.min(34f, w * 0.05f));
        float titleSize = (float) clamp(h * 0.355f, 14f, 44f);
        float subSize = (float) clamp(h * 0.244f, 11f, 30f);
        float arrSize = subSize;
        String arrTxt = arrival != null ? (arrival.contains("到达") ? arrival : arrival + " 到达") : null;
        float arrW = 0f;
        if (arrTxt != null) {
            configureTextPaint(textPaint, arrSize, "bold", "sans", 0);
            arrW = textPaint.measureText(arrTxt);
        }
        configureTextPaint(textPaint, titleSize, "bold", "sans", 0);
        float titleMaxW = Math.max(10f, w - pad * 2f - (arrW > 0 ? arrW + pad : 0f));
        String titleDraw = ellipsize(textPaint, title, titleMaxW);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(primary);
        c.drawText(titleDraw, x + pad, y + h * 0.49f, textPaint);
        if (arrTxt != null) {
            configureTextPaint(textPaint, arrSize, "bold", "sans", 0);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(primary);
            c.drawText(arrTxt, x + w - pad * 0.7f, y + h * 0.49f, textPaint);
        }
        if (!subLine.isEmpty()) {
            configureTextPaint(textPaint, subSize, "medium", "sans", 0);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(lightOn ? tColor : accent);
            String sub = ellipsize(textPaint, subLine, Math.max(10f, w - pad * 2f));
            c.drawText(sub, x + pad, y + h * 0.845f, textPaint);
        }
    }

    private void drawManeuver(Canvas c, JSONObject l) {
        boolean naviOn = hasData("navi.active") ? truthyKey("navi.active") : truthyKey("navi.showCard");
        if (!naviOn) return;
        float cx = has(l, "cx") ? fn(l, "cx", 0) : fn(l, "x", 0);
        float cy = has(l, "cy") ? fn(l, "cy", 0) : fn(l, "y", 0);
        int col = has(l, "primaryColor") ? color(l, "primaryColor", 0xFFFFFFFF) : color(l, "fill", 0xFFFFFFFF);
        Path p = scratchA;
        p.reset();
        p.moveTo(cx - 14f, cy + 18f);
        p.lineTo(cx - 14f, cy - 2f);
        p.quadTo(cx - 14f, cy - 16f, cx, cy - 16f);
        p.lineTo(cx + 16f, cy - 16f);
        p.moveTo(cx + 8f, cy - 24f);
        p.lineTo(cx + 16f, cy - 16f);
        p.lineTo(cx + 8f, cy - 8f);
        strokeSimple(c, p, col, 6.5f, Paint.Cap.ROUND, Paint.Join.ROUND);
    }

    private void drawTrafficLight(Canvas c, JSONObject l) {
        boolean hasLight = hasData("navi.hasTrafficLight");
        boolean show = hasLight ? truthyKey("navi.hasTrafficLight") : (dnum("navi.trafficLightSec", -1) >= 0);
        if (!show) return;
        int status = trafficStatus();
        double sec = dnum("navi.trafficLightSec", -1);
        float x = fn(l, "x", 0), y = fn(l, "y", 0);
        String align = rawStr(l, "align", "left").trim().toLowerCase(Locale.US);
        float h = 40f;
        float w = sec >= 0 ? 148f : 104f;
        float left = "center".equals(align) ? x - w * 0.5f : ("right".equals(align) ? x - w : x);
        float top = y;
        fillRoundRect(c, left, top, left + w, top + h, h * 0.5f, dark ? 0xCC101622 : 0xE6FFFFFF);
        int[] cols = {0xFFFF453A, 0xFFFF9F0A, 0xFF30D158};
        int[] sts = {1, 2, 4};
        for (int i = 0; i < 3; i++) {
            float dx = left + 20f + i * 22f, dy = top + h * 0.5f;
            boolean on = sts[i] == status;
            Paint p = fillPaint;
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? cols[i] : (dark ? 0x33FFFFFF : 0x33000000));
            c.drawCircle(dx, dy, on ? 7.5f : 6f, p);
        }
        if (sec >= 0) {
            configureTextPaint(textPaint, 22, "bold", "sans", 0);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(dark ? 0xFFFFFFFF : 0xFF11161F);
            c.drawText(Math.round(sec) + " 秒", left + 82f, top + h * 0.5f + 8f, textPaint);
        }
    }

    private void drawLaneBar(Canvas c, JSONObject l) {
        boolean hasLanes = hasData("navi.hasLanes");
        boolean show = hasLanes ? truthyKey("navi.hasLanes") : (truthyKey("navi.active") || truthyKey("navi.showCard"));
        if (!show) return;
        float cx = has(l, "cx") ? fn(l, "cx", 0) : 1024f;
        float cy = has(l, "cy") ? fn(l, "cy", 0) : 50f;
        float y2 = fn(l, "y2", 0);
        if (y2 > 0 && (truthyKey("navi.active") || truthyKey("navi.showCard") || truthyKey("navi.hasTrafficLight"))) cy = y2;
        String variant = rawStr(l, "variant", "").trim().toLowerCase(Locale.US);
        if ("inline".equals(variant)) {
            configureTextPaint(textPaint, 24, "bold", "sans", 0);
            textPaint.setTextAlign(Paint.Align.CENTER);
            String[] arr = {"↑", "↑", "↱"};
            for (int i = 0; i < 3; i++) {
                int col = i == 2 ? (dark ? 0xFFFFFFFF : 0xFF0A84FF) : (dark ? 0x5CFFFFFF : 0x4D1A2636);
                textPaint.setColor(col);
                c.drawText(arr[i], cx - 38f + i * 38f, cy + 8f, textPaint);
            }
            return;
        }
        fillRoundRect(c, cx - 110f, cy - 28f, cx + 110f, cy + 28f, 16f, dark ? 0xCC101622 : 0xE6FFFFFF);
        configureTextPaint(textPaint, 26, "bold", "sans", 0);
        textPaint.setTextAlign(Paint.Align.CENTER);
        String[] arr = {"↑", "↑", "↱", "↱"};
        for (int i = 0; i < 4; i++) {
            int col = i >= 2 ? (dark ? 0xFFFFFFFF : 0xFF0A84FF) : 0x738CA0B4;
            textPaint.setColor(col);
            c.drawText(arr[i], cx - 75f + i * 50f, cy + 9f, textPaint);
        }
    }

    private void drawTireCar(Canvas c, JSONObject l) {
        float bw = fn(l, "w", 120), bh = fn(l, "h", 285);
        if (!(bw > 0)) bw = 120;
        if (!(bh > 0)) bh = 285;
        float bx = has(l, "x") ? fn(l, "x", 0) : ((has(l, "cx") ? fn(l, "cx", 0) : 1024f) - bw * 0.5f);
        float by = has(l, "y") ? fn(l, "y", 0) : ((has(l, "cy") ? fn(l, "cy", 0) : 350f) - bh * 0.5f);
        float dw = Math.min(bw, bh * (72f / 171f));
        float dh = dw * (171f / 72f);
        float dl = bx + (bw - dw) * 0.5f, dt = by + (bh - dh) * 0.5f;
        int bodyFill = dark ? 0xE63B4659 : 0xD994A3B8;
        int bodyStroke = dark ? 0xFF7FA2CC : 0xFF475569;
        float bodyL = dl + dw * 0.14f, bodyT = dt + dh * 0.04f, bodyR = bodyL + dw * 0.72f, bodyB = bodyT + dh * 0.92f;
        fillRoundRect(c, bodyL, bodyT, bodyR, bodyB, dw * 0.28f, bodyFill);
        strokeRoundRect(c, bodyL, bodyT, bodyR, bodyB, dw * 0.28f, bodyStroke, 1.8f);

        int accent = color(l, "accentColor", 0xFF38BDF8);
        int muted = color(l, "mutedColor", 0xFF64748B);
        String[] alertKeys = {"vehicle.tireFlAlert", "vehicle.tireFrAlert", "vehicle.tireRlAlert", "vehicle.tireRrAlert"};
        String[] kpaKeys = {"vehicle.tireFlKpa", "vehicle.tireFrKpa", "vehicle.tireRlKpa", "vehicle.tireRrKpa"};
        String[] numKeys = {"vehicle.tireFlBarNum", "vehicle.tireFrBarNum", "vehicle.tireRlBarNum", "vehicle.tireRrBarNum"};
        float[] rxs = {0f, 1f, 0f, 1f};
        float[] rys = {0.278f, 0.278f, 0.784f, 0.784f};
        float ww = dw * (16f / 72f), wh = dh * (31f / 171f);
        for (int i = 0; i < 4; i++) {
            float wx = dl + dw * rxs[i] - ww * 0.5f;
            float wy = dt + dh * rys[i] - wh * 0.5f;
            boolean alerted = truthyKey(alertKeys[i]);
            boolean hasVal = dnum(kpaKeys[i], 0) > 0 || dstrTrim(numKeys[i]) != null;
            int fillCol, strokeCol;
            if (alerted) {
                fillCol = 0x55FF3B30;
                strokeCol = 0xFFFF3B30;
            } else if (hasVal) {
                fillCol = withAlphaFactor(accent, 0.27f);
                strokeCol = accent;
            } else {
                fillCol = 0x2264748B;
                strokeCol = muted;
            }
            float r = ww * 0.3f;
            fillRoundRect(c, wx, wy, wx + ww, wy + wh, r, fillCol);
            strokeRoundRect(c, wx, wy, wx + ww, wy + wh, r, strokeCol, 2f);
        }
    }

    private void drawCruiseStatus(Canvas c, JSONObject l) {
        Boolean cv = boolData("vehicle.cruiseVisible");
        String mode = dstrTrim("vehicle.cruiseMode");
        mode = mode == null ? "" : mode.toLowerCase(Locale.US);
        String state = dstrTrim("vehicle.cruiseState");
        state = state == null ? "" : state.toLowerCase(Locale.US);
        boolean ccsAvail = truthyKey("vehicle.ccsAvailable"), ccsAct = truthyKey("vehicle.ccsActive");
        boolean accAvail = truthyKey("vehicle.accAvailable"), accAct = truthyKey("vehicle.accActive");
        boolean lccAvailD = truthyKey("vehicle.lccAvailable"), lccAct = truthyKey("vehicle.lccActive");
        boolean anyAvail = ccsAvail || ccsAct || accAvail || accAct || lccAvailD || lccAct || truthyKey("vehicle.accOverride");
        boolean visible;
        if (cv != null) visible = cv;
        else visible = (!mode.isEmpty() && !"none".equals(mode)) || (!state.isEmpty() && !"none".equals(state) && !"off".equals(state)) || anyAvail;
        if (!visible) return;
        Boolean ca = boolData("vehicle.cruiseActive");
        boolean active;
        if (ca != null) active = ca;
        else active = "active".equals(state) || ccsAct || accAct || lccAct;
        boolean isAcc = "acc".equals(mode) || "acc_lcc".equals(mode) || accAct || accAvail || truthyKey("vehicle.accOverride");
        boolean lccActive = lccAct;
        boolean lccAvail = lccAvailD || "lcc".equals(mode) || "acc_lcc".equals(mode);
        boolean isLcc = lccActive || lccAvail;
        String spdTxt = null;
        if (active) {
            spdTxt = dstrTrim("vehicle.cruiseSetSpeedText");
            if (spdTxt == null) {
                double sv = dnum("vehicle.cruiseSetSpeedKmh", -1);
                if (sv > 0) spdTxt = String.valueOf(Math.round(sv));
            }
            if (spdTxt != null && spdTxt.isEmpty()) spdTxt = null;
        }
        int activeCol = color(l, "accentColor", 0xFF30D158);
        int standbyCol = color(l, "mutedColor", 0xFF8E99A8);
        int col = active ? activeCol : standbyCol;
        float bh = fn(l, "h", 40);
        if (!(bh > 0)) bh = 40;
        float s = bh / 40f;
        float centerX = has(l, "cx") ? fn(l, "cx", 0) : fn(l, "x", 0) + fn(l, "w", 160) * 0.5f;
        float centerY = has(l, "cy") ? fn(l, "cy", 0) : fn(l, "y", 0) + bh * 0.5f;
        float iconW = (isAcc ? 36f : 32f) * s;
        float gap = 8f * s;
        configureTextPaint(textPaint, 28f * s, "bold", "sans", 0);
        float spdW = spdTxt != null ? textPaint.measureText(spdTxt) : 0f;
        boolean wheel = isLcc;
        float wheelW = wheel ? 28f * s : 0f;
        float totalW = iconW + (spdW > 0 ? gap + spdW : 0f) + (wheelW > 0 ? gap + wheelW : 0f);
        float curX = centerX - totalW * 0.5f;

        // 巡航表盘图标
        float dialCx = curX + 15f * s, dialCy = centerY + 1f * s, dialR = 13f * s;
        Paint p = strokePaint;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(2.6f * s);
        p.setColor(col);
        scratchRect.set(dialCx - dialR, dialCy - dialR, dialCx + dialR, dialCy + dialR);
        c.drawArc(scratchRect, 145f, 250f, false, p);
        Path path = scratchA;
        path.reset();
        path.moveTo(dialCx, dialCy);
        path.lineTo(dialCx - 7.5f * s, dialCy - 7.5f * s);
        c.drawPath(path, p);
        Paint fp = fillPaint;
        fp.reset();
        fp.setAntiAlias(true);
        fp.setStyle(Paint.Style.FILL);
        fp.setColor(col);
        c.drawCircle(dialCx, dialCy, 2.4f * s, fp);
        path.reset();
        path.moveTo(dialCx - 11.5f * s, dialCy - 11.5f * s);
        path.lineTo(dialCx - 6.5f * s, dialCy - 14.5f * s);
        path.lineTo(dialCx - 8.5f * s, dialCy - 9.0f * s);
        path.close();
        c.drawPath(path, fp);
        if (isAcc) {
            float carCx = curX + 26f * s, carCy = centerY + 9.5f * s;
            fillRoundRect(c, carCx - 8f * s, carCy - 4.5f * s, carCx + 8f * s, carCy + 3.5f * s, 3f * s, col);
            path.reset();
            path.moveTo(carCx - 5.5f * s, carCy - 4f * s);
            path.lineTo(carCx - 3.5f * s, carCy - 8.2f * s);
            path.lineTo(carCx + 3.5f * s, carCy - 8.2f * s);
            path.lineTo(carCx + 5.5f * s, carCy - 4f * s);
            path.close();
            c.drawPath(path, fp);
            fillRoundRect(c, carCx - 6.5f * s, carCy + 2.5f * s, carCx - 3f * s, carCy + 6f * s, 1.2f * s, col);
            fillRoundRect(c, carCx + 3f * s, carCy + 2.5f * s, carCx + 6.5f * s, carCy + 6f * s, 1.2f * s, col);
        }
        curX += iconW;
        if (spdW > 0f && spdTxt != null) {
            curX += gap;
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(col);
            c.drawText(spdTxt, curX, centerY + 10f * s, textPaint);
            curX += spdW;
        }
        if (wheel) {
            curX += gap;
            float wCx = curX + 14f * s, wCy = centerY, wR = 11.5f * s;
            int wheelCol = lccActive ? activeCol : standbyCol;
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(2.6f * s);
            p.setColor(wheelCol);
            c.drawCircle(wCx, wCy, wR, p);
            c.drawLine(wCx - wR + 2f * s, wCy - 1.5f * s, wCx + wR - 2f * s, wCy - 1.5f * s, p);
            c.drawLine(wCx, wCy - 1.5f * s, wCx, wCy + wR - 1.5f * s, p);
            fp.reset();
            fp.setAntiAlias(true);
            fp.setStyle(Paint.Style.FILL);
            fp.setColor(wheelCol);
            c.drawCircle(wCx, wCy - 0.5f * s, 2.8f * s, fp);
        }
    }
}
