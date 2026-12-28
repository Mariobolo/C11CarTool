package com.c11.cartool.dashboard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 车迹助手仪表主题表达式引擎（对齐主题规范 v1.16「表达式能力」小节）。
 *
 * <p>纯 Java 的小型递归下降解析器 + AST 求值器，不使用任何动态脚本执行。
 * 支持：三元 {@code ?:}、逻辑 {@code && || !}、比较 {@code == != === !== < <= > >=}、
 * 算术 {@code + - * / %}、括号、数字、字符串、布尔、null、字段路径
 * （{@code vehicle.* / navi.* / sys.* / media.* / param.*}）与 {@code @token} 颜色字面量。</p>
 *
 * <p>内置函数：round floor ceil abs clamp min max format empty notEmpty if cycle lerpColor withAlpha。</p>
 *
 * <p>本类线程安全：AST 编译结果缓存在静态 LRU 中（节点只读），每次求值使用局部上下文。
 * 任何解析/求值错误都不会抛出，统一返回 {@code null}。</p>
 */
public final class Expr {
    private Expr() { }

    /** 供渲染器注入的“当前时间”键（毫秒）；不注入时回退到墙上时钟。 */
    public static final String KEY_NOW_MS = "__nowMs";

    /**
     * 不可信主题的 format 资源上限：主题文件/表达式长度虽有上限，但单个宽度参数
     * 曾可直接驱动 {@code new StringBuilder(width)}。超限时回退为普通数值显示，
     * 不尝试分配请求的宽度，也不把 OOM/巨型字符串带到每帧绘制路径。
     */
    public static final int MAX_FORMAT_WIDTH = 64;
    public static final int MAX_FORMAT_DECIMALS = 12;
    public static final int MAX_FORMAT_PATTERN_CHARS = 64;

    // ------------------------------------------------------------------ public API

    /**
     * 对表达式求值。expr 可以是裸表达式（{@code vehicle.speedKmh > 0 ? 'a' : 'b'}），
     * 也可以整体被 {@code {{ }}} 包裹，或包含多个 {@code {{ }}} 的模板字符串（此时返回拼接后的 String）。
     * 出错/无法解析时返回 null，不抛异常。
     */
    public static Object eval(String expr, Map<String, Object> data, Map<String, String> tokens) {
        return evalTracked(expr, data, tokens, null);
    }

    /**
     * 与 {@link #eval} 相同；当表达式中实际调用了 {@code cycle(...)} 时置 {@code cycleFlag[0] = true}，
     * 供渲染器决定是否需要继续刷帧。cycleFlag 可为 null。
     */
    public static Object evalTracked(String expr, Map<String, Object> data, Map<String, String> tokens, boolean[] cycleFlag) {
        if (expr == null) return null;
        String s = expr.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("{{")) {
            int close = s.indexOf("}}");
            if (close == s.length() - 2) {
                s = s.substring(2, close).trim();
                if (s.isEmpty()) return null;
            } else if (close >= 0) {
                // 混合模板（含多段 {{}} 或前后缀文本）
                return evalTemplateTracked(s, data, tokens, cycleFlag);
            }
        }
        // 整段字段名直接命中 data（避免无意义的 AST）
        if (data != null && isPlainVarName(s)) {
            return data.get(s);
        }
        Compiled c = compile(s);
        if (c == null || c.root == null) return null;
        try {
            Ctx ctx = new Ctx(data, tokens, cycleFlag);
            Object v = evalNode(c.root, ctx);
            return v == NULL_SENTINEL ? null : v;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 模板求值：把 {@code {{表达式}}} 替换为结果文本；null 结果输出为空串。 */
    public static String evalTemplate(String tpl, Map<String, Object> data, Map<String, String> tokens) {
        return evalTemplateTracked(tpl, data, tokens, null);
    }

    /** 同 {@link #evalTemplate}，并回传是否调用了 cycle。 */
    public static String evalTemplateTracked(String tpl, Map<String, Object> data, Map<String, String> tokens, boolean[] cycleFlag) {
        if (tpl == null) return "";
        int first = tpl.indexOf("{{");
        if (first < 0) return tpl;
        StringBuilder sb = new StringBuilder(tpl.length() + 24);
        int i = 0, n = tpl.length();
        while (i < n) {
            int a = tpl.indexOf("{{", i);
            if (a < 0) {
                sb.append(tpl, i, n);
                break;
            }
            sb.append(tpl, i, a);
            int b = tpl.indexOf("}}", a + 2);
            if (b < 0) {
                sb.append(tpl, a, n);
                break;
            }
            String ex = tpl.substring(a + 2, b).trim();
            if (!ex.isEmpty()) {
                Object v = evalTracked(ex, data, tokens, cycleFlag);
                if (v != null) sb.append(display(v));
            }
            i = b + 2;
        }
        return sb.toString();
    }

    /** JS 风格真值判断：null/false/0/NaN/空串 为假，其余为真。 */
    public static boolean isTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return d != 0 && !Double.isNaN(d);
        }
        if (v instanceof CharSequence) return ((CharSequence) v).length() > 0;
        return true;
    }

    /** 把求值结果转为展示文本（null → 空串；整数型 double 不带 ".0"；布尔为 true/false）。 */
    public static String display(Object v) {
        if (v == null) return "";
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d)) return "";
            if (Double.isInfinite(d)) return d > 0 ? "Infinity" : "-Infinity";
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
            return Double.toString(d);
        }
        return String.valueOf(v);
    }

    /** 把求值结果转为数值；无法转换时返回 def。 */
    public static double num(Object v, double def) {
        if (v == null) return def;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
        }
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof CharSequence) {
            String s = v.toString().trim();
            if (s.isEmpty()) return def;
            try {
                double d = Double.parseDouble(s);
                return (Double.isNaN(d) || Double.isInfinite(d)) ? def : d;
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }

    // ------------------------------------------------------------------ lexer

    private static final int T_NUM = 1, T_STR = 2, T_VAR = 3, T_FN = 4, T_COLOR = 5, T_OP = 6;

    private static final class Tok {
        final int t;
        final Object v;
        final int fn;
        Tok(int t, Object v, int fn) { this.t = t; this.v = v; this.fn = fn; }
    }

    private static final class ExprError extends RuntimeException {
        ExprError(String m) { super(m); }
    }

    private static final Pattern VAR_RE = Pattern.compile("^(vehicle|navi|sys|media|param)\\.[A-Za-z0-9_]+$");
    private static final Pattern TOKEN_RE = Pattern.compile("^[A-Za-z0-9_]+$");

    private static List<Tok> lex(String src) {
        java.util.ArrayList<Tok> toks = new java.util.ArrayList<Tok>();
        int i = 0, len = src.length();
        while (i < len) {
            char ch = src.charAt(i);
            if (ch <= ' ') { i++; continue; }
            if (ch == '\'' || ch == '"') {
                char q = ch; i++;
                StringBuilder buf = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char c = src.charAt(i);
                    if (c == '\\' && i + 1 < len) {
                        char nx = src.charAt(i + 1);
                        if (nx == 'n') buf.append('\n');
                        else if (nx == 'r') buf.append('\r');
                        else if (nx == 't') buf.append('\t');
                        else buf.append(nx);
                        i += 2;
                    } else if (c == q) {
                        closed = true; i++; break;
                    } else {
                        buf.append(c); i++;
                    }
                }
                if (!closed) throw new ExprError("unterminated string");
                toks.add(new Tok(T_STR, buf.toString(), 0));
                continue;
            }
            if ((ch >= '0' && ch <= '9') || (ch == '.' && i + 1 < len && src.charAt(i + 1) >= '0' && src.charAt(i + 1) <= '9')) {
                int j = i;
                while (j < len && src.charAt(j) >= '0' && src.charAt(j) <= '9') j++;
                if (j < len && src.charAt(j) == '.') {
                    j++;
                    while (j < len && src.charAt(j) >= '0' && src.charAt(j) <= '9') j++;
                }
                if (j < len && (src.charAt(j) == 'e' || src.charAt(j) == 'E')) {
                    int save = j; j++;
                    if (j < len && (src.charAt(j) == '+' || src.charAt(j) == '-')) j++;
                    int ds = j;
                    while (j < len && src.charAt(j) >= '0' && src.charAt(j) <= '9') j++;
                    if (j == ds) j = save;
                }
                try {
                    toks.add(new Tok(T_NUM, Double.valueOf(src.substring(i, j)), 0));
                } catch (NumberFormatException e) {
                    throw new ExprError("bad number");
                }
                i = j;
                continue;
            }
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || ch == '_') {
                int j = i;
                while (j < len) {
                    char c = src.charAt(j);
                    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.') j++;
                    else break;
                }
                String id = src.substring(i, j);
                if ("true".equals(id)) toks.add(new Tok(T_NUM, Boolean.TRUE, 0));
                else if ("false".equals(id)) toks.add(new Tok(T_NUM, Boolean.FALSE, 0));
                else if ("null".equals(id)) toks.add(new Tok(T_NUM, null, 0));
                else {
                    int fn = fnId(id);
                    if (fn > 0) toks.add(new Tok(T_FN, id, fn));
                    else if (VAR_RE.matcher(id).matches()) toks.add(new Tok(T_VAR, id, 0));
                    else throw new ExprError("disallowed identifier: " + id);
                }
                i = j;
                continue;
            }
            if (ch == '@') {
                int j = i + 1;
                while (j < len) {
                    char c = src.charAt(j);
                    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') j++;
                    else break;
                }
                if (j == i + 1) throw new ExprError("bad token literal");
                toks.add(new Tok(T_COLOR, src.substring(i + 1, j), 0));
                i = j;
                continue;
            }
            String tri = (i + 3 <= len) ? src.substring(i, i + 3) : "";
            if ("===".equals(tri) || "!==".equals(tri)) {
                toks.add(new Tok(T_OP, tri, 0));
                i += 3;
                continue;
            }
            if (i + 2 <= len) {
                String two = src.substring(i, i + 2);
                if ("==".equals(two) || "!=".equals(two) || "<=".equals(two) || ">=".equals(two)
                        || "&&".equals(two) || "||".equals(two)) {
                    toks.add(new Tok(T_OP, two, 0));
                    i += 2;
                    continue;
                }
            }
            if ("+-*/%!<>?:(),".indexOf(ch) >= 0) {
                toks.add(new Tok(T_OP, String.valueOf(ch), 0));
                i++;
                continue;
            }
            throw new ExprError("unexpected char: " + ch);
        }
        return toks;
    }

    // ------------------------------------------------------------------ function ids

    private static final int FN_ROUND = 1, FN_FLOOR = 2, FN_CEIL = 3, FN_ABS = 4, FN_CLAMP = 5,
            FN_MIN = 6, FN_MAX = 7, FN_FORMAT = 8, FN_EMPTY = 9, FN_NOTEMPTY = 10, FN_IF = 11,
            FN_CYCLE = 12, FN_LERPC = 13, FN_WITHALPHA = 14;

    private static int fnId(String name) {
        if ("round".equals(name)) return FN_ROUND;
        if ("floor".equals(name)) return FN_FLOOR;
        if ("ceil".equals(name)) return FN_CEIL;
        if ("abs".equals(name)) return FN_ABS;
        if ("clamp".equals(name)) return FN_CLAMP;
        if ("min".equals(name)) return FN_MIN;
        if ("max".equals(name)) return FN_MAX;
        if ("format".equals(name)) return FN_FORMAT;
        if ("empty".equals(name)) return FN_EMPTY;
        if ("notEmpty".equals(name)) return FN_NOTEMPTY;
        if ("if".equals(name)) return FN_IF;
        if ("cycle".equals(name)) return FN_CYCLE;
        if ("lerpColor".equals(name)) return FN_LERPC;
        if ("withAlpha".equals(name)) return FN_WITHALPHA;
        return 0;
    }

    // ------------------------------------------------------------------ AST

    private static final int K_LIT = 1, K_VAR = 2, K_COLOR = 3, K_UN = 4, K_BIN = 5, K_TERN = 6, K_CALL = 7;

    private static final class Node {
        int k;
        Object lit;
        boolean isBoolLit;
        String name;
        String op;
        int fn;
        Node a, b, c;
        Node[] args;
    }

    private static final class Compiled {
        final Node root;
        Compiled(Node r) { this.root = r; }
    }

    private static final Object NULL_SENTINEL = new Object();

    private static final Map<String, Compiled> CACHE = new LinkedHashMap<String, Compiled>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Compiled> eldest) {
            return size() > 768;
        }
    };
    private static final Compiled FAILED = new Compiled(null);

    /** 表达式最大长度，防止异常输入拖慢 UI。 */
    private static final int MAX_EXPR_LEN = 4096;

    private static synchronized Compiled compile(String src) {
        if (src.length() > MAX_EXPR_LEN) return FAILED;
        Compiled c = CACHE.get(src);
        if (c != null) return c;
        try {
            Parser p = new Parser(src);
            Node root = p.parse();
            c = new Compiled(root);
        } catch (RuntimeException e) {
            c = FAILED;
        } catch (StackOverflowError e) {
            c = FAILED;
        }
        CACHE.put(src, c);
        return c;
    }

    private static final class Parser {
        final List<Tok> toks;
        int pos = 0;
        int depth = 0;

        Parser(String src) {
            this.toks = lex(src);
        }

        Node parse() {
            if (toks.isEmpty()) throw new ExprError("empty");
            Node n = parseTernary();
            if (pos != toks.size()) throw new ExprError("trailing tokens");
            return n;
        }

        Tok peek() { return pos < toks.size() ? toks.get(pos) : null; }

        boolean eatOp(String v) {
            Tok t = peek();
            if (t != null && t.t == T_OP && v.equals(t.v)) { pos++; return true; }
            return false;
        }

        void enter() {
            if (++depth > 64) throw new ExprError("too deep");
        }

        void leave() { depth--; }

        Node parseTernary() {
            enter();
            try {
                Node c = parseOr();
                if (eatOp("?")) {
                    Node a = parseTernary();
                    if (!eatOp(":")) throw new ExprError("expected :");
                    Node b = parseTernary();
                    Node n = new Node();
                    n.k = K_TERN; n.a = c; n.b = a; n.c = b;
                    return n;
                }
                return c;
            } finally { leave(); }
        }

        Node parseOr() {
            enter();
            try {
                Node n = parseAnd();
                while (eatOp("||")) {
                    Node r = parseAnd();
                    Node x = new Node(); x.k = K_BIN; x.op = "||"; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseAnd() {
            enter();
            try {
                Node n = parseEq();
                while (eatOp("&&")) {
                    Node r = parseEq();
                    Node x = new Node(); x.k = K_BIN; x.op = "&&"; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseEq() {
            enter();
            try {
                Node n = parseCmp();
                while (true) {
                    Tok t = peek();
                    if (t == null || t.t != T_OP) break;
                    String op = (String) t.v;
                    if (!"==".equals(op) && !"!=".equals(op) && !"===".equals(op) && !"!==".equals(op)) break;
                    pos++;
                    Node r = parseCmp();
                    Node x = new Node(); x.k = K_BIN; x.op = op; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseCmp() {
            enter();
            try {
                Node n = parseAdd();
                while (true) {
                    Tok t = peek();
                    if (t == null || t.t != T_OP) break;
                    String op = (String) t.v;
                    if (!"<".equals(op) && !"<=".equals(op) && !">".equals(op) && !">=".equals(op)) break;
                    pos++;
                    Node r = parseAdd();
                    Node x = new Node(); x.k = K_BIN; x.op = op; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseAdd() {
            enter();
            try {
                Node n = parseMul();
                while (true) {
                    Tok t = peek();
                    if (t == null || t.t != T_OP) break;
                    String op = (String) t.v;
                    if (!"+".equals(op) && !"-".equals(op)) break;
                    pos++;
                    Node r = parseMul();
                    Node x = new Node(); x.k = K_BIN; x.op = op; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseMul() {
            enter();
            try {
                Node n = parseUnary();
                while (true) {
                    Tok t = peek();
                    if (t == null || t.t != T_OP) break;
                    String op = (String) t.v;
                    if (!"*".equals(op) && !"/".equals(op) && !"%".equals(op)) break;
                    pos++;
                    Node r = parseUnary();
                    Node x = new Node(); x.k = K_BIN; x.op = op; x.a = n; x.b = r; n = x;
                }
                return n;
            } finally { leave(); }
        }

        Node parseUnary() {
            enter();
            try {
                if (eatOp("!")) {
                    Node a = parseUnary();
                    Node n = new Node(); n.k = K_UN; n.op = "!"; n.a = a; return n;
                }
                if (eatOp("-")) {
                    Node a = parseUnary();
                    Node n = new Node(); n.k = K_UN; n.op = "-"; n.a = a; return n;
                }
                if (eatOp("+")) {
                    Node a = parseUnary();
                    Node n = new Node(); n.k = K_UN; n.op = "+"; n.a = a; return n;
                }
                return parsePrimary();
            } finally { leave(); }
        }

        Node parsePrimary() {
            enter();
            try {
                Tok tk = peek();
                if (tk == null) throw new ExprError("unexpected end");
                if (tk.t == T_NUM) {
                    pos++;
                    Node n = new Node();
                    n.k = K_LIT;
                    n.lit = tk.v;
                    n.isBoolLit = tk.v instanceof Boolean;
                    return n;
                }
                if (tk.t == T_STR) {
                    pos++;
                    Node n = new Node(); n.k = K_LIT; n.lit = tk.v; return n;
                }
                if (tk.t == T_VAR) {
                    pos++;
                    Node n = new Node(); n.k = K_VAR; n.name = (String) tk.v; return n;
                }
                if (tk.t == T_COLOR) {
                    pos++;
                    Node n = new Node(); n.k = K_COLOR; n.name = (String) tk.v; return n;
                }
                if (tk.t == T_FN) {
                    pos++;
                    if (!eatOp("(")) throw new ExprError("expected (");
                    java.util.ArrayList<Node> args = new java.util.ArrayList<Node>();
                    if (!eatOp(")")) {
                        do {
                            args.add(parseTernary());
                        } while (eatOp(","));
                        if (!eatOp(")")) throw new ExprError("expected )");
                    }
                    Node n = new Node();
                    n.k = K_CALL; n.fn = tk.fn; n.name = (String) tk.v;
                    n.args = args.toArray(new Node[args.size()]);
                    return n;
                }
                if (eatOp("(")) {
                    Node n = parseTernary();
                    if (!eatOp(")")) throw new ExprError("expected )");
                    return n;
                }
                throw new ExprError("unexpected token");
            } finally { leave(); }
        }
    }

    // ------------------------------------------------------------------ evaluation

    private static final class Ctx {
        final Map<String, Object> data;
        final Map<String, String> tokens;
        final boolean[] cycleFlag;
        final long nowMs;
        Ctx(Map<String, Object> data, Map<String, String> tokens, boolean[] cycleFlag) {
            this.data = data;
            this.tokens = tokens;
            this.cycleFlag = cycleFlag;
            long now = System.currentTimeMillis();
            if (data != null) {
                Object o = data.get(KEY_NOW_MS);
                if (o instanceof Number) now = ((Number) o).longValue();
            }
            this.nowMs = now;
        }
    }

    private static Object evalNode(Node n, Ctx ctx) {
        switch (n.k) {
            case K_LIT:
                return n.lit == null ? NULL_SENTINEL : n.lit;
            case K_VAR: {
                if (ctx.data == null) return NULL_SENTINEL;
                Object v = ctx.data.get(n.name);
                return v == null ? NULL_SENTINEL : v;
            }
            case K_COLOR: {
                if (ctx.tokens == null) return NULL_SENTINEL;
                String key = n.name;
                for (int i = 0; i < 6 && key != null; i++) {
                    Object v = ctx.tokens.get(key);
                    if (v == null) return NULL_SENTINEL;
                    if (v instanceof String && ((String) v).startsWith("@")) {
                        key = ((String) v).substring(1);
                        continue;
                    }
                    return v;
                }
                return NULL_SENTINEL;
            }
            case K_UN: {
                Object a = unwrap(evalNode(n.a, ctx));
                if ("!".equals(n.op)) return Boolean.valueOf(!isTruthy(a));
                double d = num(a, 0);
                return "-".equals(n.op) ? Double.valueOf(-d) : Double.valueOf(d);
            }
            case K_TERN: {
                Object c = unwrap(evalNode(n.a, ctx));
                return isTruthy(c) ? evalNode(n.b, ctx) : evalNode(n.c, ctx);
            }
            case K_BIN:
                return evalBin(n, ctx);
            case K_CALL:
                return evalCall(n, ctx);
            default:
                return NULL_SENTINEL;
        }
    }

    private static Object unwrap(Object v) {
        return v == NULL_SENTINEL ? null : v;
    }

    private static Object evalBin(Node n, Ctx ctx) {
        String op = n.op;
        if ("&&".equals(op)) {
            Object l = unwrap(evalNode(n.a, ctx));
            if (!isTruthy(l)) return l == null ? NULL_SENTINEL : l;
            return evalNode(n.b, ctx);
        }
        if ("||".equals(op)) {
            Object l = unwrap(evalNode(n.a, ctx));
            if (isTruthy(l)) return l;
            return evalNode(n.b, ctx);
        }
        Object l = unwrap(evalNode(n.a, ctx));
        Object r = unwrap(evalNode(n.b, ctx));
        if ("==".equals(op) || "===".equals(op)) return Boolean.valueOf(looseEq(l, r));
        if ("!=".equals(op) || "!==".equals(op)) return Boolean.valueOf(!looseEq(l, r));
        if ("<".equals(op) || "<=".equals(op) || ">".equals(op) || ">=".equals(op)) {
            double a = relNum(l), b = relNum(r);
            if (Double.isNaN(a) || Double.isNaN(b)) return Boolean.FALSE;
            if ("<".equals(op)) return Boolean.valueOf(a < b);
            if ("<=".equals(op)) return Boolean.valueOf(a <= b);
            if (">".equals(op)) return Boolean.valueOf(a > b);
            return Boolean.valueOf(a >= b);
        }
        if ("+".equals(op)) {
            if (l instanceof CharSequence || r instanceof CharSequence) {
                return display(l) + display(r);
            }
            return Double.valueOf(num(l, 0) + num(r, 0));
        }
        double a = num(l, 0), b = num(r, 0);
        if ("-".equals(op)) return Double.valueOf(a - b);
        if ("*".equals(op)) return Double.valueOf(a * b);
        if ("/".equals(op)) return Double.valueOf(b == 0 ? 0 : a / b);
        if ("%".equals(op)) return Double.valueOf(b == 0 ? 0 : a % b);
        return NULL_SENTINEL;
    }

    private static Object evalCall(Node n, Ctx ctx) {
        Node[] args = n.args;
        switch (n.fn) {
            case FN_ROUND: return Double.valueOf(Math.round(argNum(args, 0, ctx)));
            case FN_FLOOR: return Double.valueOf(Math.floor(argNum(args, 0, ctx)));
            case FN_CEIL: return Double.valueOf(Math.ceil(argNum(args, 0, ctx)));
            case FN_ABS: return Double.valueOf(Math.abs(argNum(args, 0, ctx)));
            case FN_CLAMP: {
                double x = argNum(args, 0, ctx);
                double a = args.length > 1 ? argNum(args, 1, ctx) : 0;
                double b = args.length > 2 ? argNum(args, 2, ctx) : 0;
                return Double.valueOf(Math.max(a, Math.min(b, x)));
            }
            case FN_MIN: {
                if (args.length == 0) return Double.valueOf(0);
                double m = argNum(args, 0, ctx);
                for (int i = 1; i < args.length; i++) {
                    double v = argNum(args, i, ctx);
                    if (v < m) m = v;
                }
                return Double.valueOf(m);
            }
            case FN_MAX: {
                if (args.length == 0) return Double.valueOf(0);
                double m = argNum(args, 0, ctx);
                for (int i = 1; i < args.length; i++) {
                    double v = argNum(args, i, ctx);
                    if (v > m) m = v;
                }
                return Double.valueOf(m);
            }
            case FN_FORMAT: {
                Object x = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                String pat = args.length > 1 ? display(unwrap(evalNode(args[1], ctx))) : "";
                double d = num(x, Double.NaN);
                if (Double.isNaN(d) || Double.isInfinite(d)) return "--";
                return formatNumber(d, pat);
            }
            case FN_EMPTY: {
                Object v = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                return Boolean.valueOf(isEmptyValue(v));
            }
            case FN_NOTEMPTY: {
                Object v = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                return Boolean.valueOf(!isEmptyValue(v));
            }
            case FN_IF: {
                Object c = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                if (isTruthy(c)) return args.length > 1 ? evalNode(args[1], ctx) : NULL_SENTINEL;
                return args.length > 2 ? evalNode(args[2], ctx) : NULL_SENTINEL;
            }
            case FN_CYCLE: {
                double sec = args.length > 0 ? argNum(args, 0, ctx) : 3;
                double cnt = args.length > 1 ? argNum(args, 1, ctx) : 4;
                int c = (int) Math.round(cnt);
                if (ctx.cycleFlag != null) ctx.cycleFlag[0] = true;
                if (c <= 1) return Double.valueOf(0);
                long ms = Math.max(500L, Math.round(Math.max(0.1, sec) * 1000.0));
                long now = Math.max(0L, ctx.nowMs);
                long idx = (now / ms) % c;
                return Double.valueOf((double) idx);
            }
            case FN_LERPC:
            case FN_WITHALPHA: {
                if (n.fn == FN_LERPC) {
                    Object c1 = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                    Object c2 = args.length > 1 ? unwrap(evalNode(args[1], ctx)) : null;
                    double t = args.length > 2 ? argNum(args, 2, ctx) : 0;
                    Integer ca = parseColorValue(c1, ctx.tokens);
                    Integer cb = parseColorValue(c2, ctx.tokens);
                    if (ca == null || cb == null) return NULL_SENTINEL;
                    int a = ca.intValue(), b = cb.intValue();
                    double u = clamp01(t);
                    int r = (int) Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * u);
                    int g = (int) Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * u);
                    int bl = (int) Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * u);
                    int al = (int) Math.round(((a >>> 24) & 0xFF) + (((b >>> 24) & 0xFF) - ((a >>> 24) & 0xFF)) * u);
                    return argbHex((al << 24) | (r << 16) | (g << 8) | bl);
                }
                Object c = args.length > 0 ? unwrap(evalNode(args[0], ctx)) : null;
                double alpha = args.length > 1 ? argNum(args, 1, ctx) : 0;
                Integer ca = parseColorValue(c, ctx.tokens);
                if (ca == null) return NULL_SENTINEL;
                int a = ca.intValue();
                int al = (int) Math.round(clamp01(alpha) * 255.0);
                return argbHex((al << 24) | (a & 0x00FFFFFF));
            }
            default:
                return NULL_SENTINEL;
        }
    }

    private static double argNum(Node[] args, int idx, Ctx ctx) {
        if (idx >= args.length) return 0;
        return num(unwrap(evalNode(args[idx], ctx)), 0);
    }

    private static boolean isEmptyValue(Object v) {
        if (v == null) return true;
        if (v instanceof CharSequence) return v.toString().trim().isEmpty();
        return false;
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v)) return 0;
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    private static double relNum(Object v) {
        if (v == null) return 0;
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof CharSequence) {
            String s = v.toString().trim();
            if (s.isEmpty()) return 0;
            try {
                double d = Double.parseDouble(s);
                return d;
            } catch (NumberFormatException e) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }

    private static boolean looseEq(Object l, Object r) {
        if (l == null || r == null) return l == null && r == null;
        if (l instanceof Boolean && r instanceof Boolean) return l.equals(r);
        if (l instanceof Boolean || r instanceof Boolean) return isTruthy(l) == isTruthy(r);
        Double dl = tryNum(l), dr = tryNum(r);
        if (dl != null && dr != null) return dl.doubleValue() == dr.doubleValue();
        if (dl != null || dr != null) return false;
        return String.valueOf(l).equals(String.valueOf(r));
    }

    private static Double tryNum(Object v) {
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return Double.isNaN(d) ? null : Double.valueOf(d);
        }
        if (v instanceof CharSequence) {
            String s = v.toString().trim();
            if (s.isEmpty()) return null;
            try {
                double d = Double.parseDouble(s);
                return Double.isNaN(d) ? null : Double.valueOf(d);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ format / color helpers

    private static String padLeft(String s, int width, char pad) {
        if (width <= s.length()) return s;
        if (width > MAX_FORMAT_WIDTH) throw new IllegalArgumentException("format width exceeds limit");
        StringBuilder sb = new StringBuilder(width);
        for (int i = s.length(); i < width; i++) sb.append(pad);
        sb.append(s);
        return sb.toString();
    }

    private static String formatNumber(double n, String pat) {
        String p = pat == null ? "" : pat.trim();
        if (p.isEmpty()) return display(Double.valueOf(n));
        if (p.length() > MAX_FORMAT_PATTERN_CHARS) return display(Double.valueOf(n));
        try {
            Matcher m = Pattern.compile("^%(0?)(\\d*)(?:\\.(\\d+))?f$").matcher(p);
            if (m.matches()) {
                int dec = m.group(3) != null ? Math.min(8, Integer.parseInt(m.group(3))) : 0;
                int w = m.group(2) != null && !m.group(2).isEmpty() ? Integer.parseInt(m.group(2)) : 0;
                if (w > MAX_FORMAT_WIDTH || dec > MAX_FORMAT_DECIMALS) return display(Double.valueOf(n));
                String out = String.format(Locale.US, "%." + dec + "f", n);
                return padLeft(out, w, "0".equals(m.group(1)) ? '0' : ' ');
            }
            m = Pattern.compile("^%(0?)(\\d*)d$").matcher(p);
            if (m.matches()) {
                String out = Long.toString((long) n);
                int w = m.group(2) != null && !m.group(2).isEmpty() ? Integer.parseInt(m.group(2)) : 0;
                if (w > MAX_FORMAT_WIDTH) return display(Double.valueOf(n));
                return padLeft(out, w, "0".equals(m.group(1)) ? '0' : ' ');
            }
            // 兼容常见模板写法：0 / 0.0 / 0.00 / #,##0 / #,##0.0 / 000
            Matcher sm = Pattern.compile("^([#0,]*)(?:\\.([0#]+))?$").matcher(p);
            if (sm.matches() && (p.indexOf('0') >= 0 || p.indexOf('#') >= 0)) {
                String intPart = sm.group(1) == null ? "" : sm.group(1);
                String decPart = sm.group(2) == null ? "" : sm.group(2);
                boolean grouping = intPart.indexOf(',') >= 0;
                int intDigits = 0;
                for (int i = 0; i < intPart.length(); i++) if (intPart.charAt(i) == '0') intDigits++;
                int dec = decPart.length();
                if (intDigits > MAX_FORMAT_WIDTH || dec > MAX_FORMAT_DECIMALS) return display(Double.valueOf(n));
                StringBuilder fmt = new StringBuilder("%");
                if (grouping) fmt.append(',');
                if (intDigits > 0) fmt.append('0').append(intDigits);
                if (dec > 0) fmt.append('.').append(dec);
                fmt.append('f');
                if (dec == 0 && intDigits == 0) return String.format(Locale.US, "%,.0f", n).replace(",", "");
                return String.format(Locale.US, fmt.toString(), n);
            }
        } catch (RuntimeException ignored) {
            // fallthrough
        }
        return display(Double.valueOf(n));
    }

    private static String argbHex(int argb) {
        return String.format(Locale.US, "#%08X", argb & 0xFFFFFFFFL);
    }

    /** 解析颜色值为 ARGB（Integer，允许高位 alpha 为 1）；失败返回 null。支持 #RGB/#ARGB/#RRGGBB/#AARRGGBB/@token/transparent。 */
    private static Integer parseColorValue(Object raw, Map<String, String> tokens) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        for (int hop = 0; hop < 6; hop++) {
            if (s.isEmpty()) return null;
            if (s.startsWith("@")) {
                String key = s.substring(1);
                if (tokens == null) return null;
                String tv = tokens.get(key);
                if (tv == null) return null;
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
                    return Integer.valueOf(0xFF000000 | (r << 16) | (g << 8) | b);
                }
                if (h.length() == 4) {
                    int a = Integer.parseInt(h.substring(0, 1), 16) * 17;
                    int r = Integer.parseInt(h.substring(1, 2), 16) * 17;
                    int g = Integer.parseInt(h.substring(2, 3), 16) * 17;
                    int b = Integer.parseInt(h.substring(3, 4), 16) * 17;
                    return Integer.valueOf((a << 24) | (r << 16) | (g << 8) | b);
                }
                if (h.length() == 6) {
                    return Integer.valueOf(0xFF000000 | Integer.parseInt(h, 16));
                }
                if (h.length() == 8) {
                    return Integer.valueOf((int) Long.parseLong(h, 16));
                }
            } catch (NumberFormatException e) {
                return null;
            }
            return null;
        }
        String low = s.toLowerCase(Locale.US);
        if ("transparent".equals(low)) return Integer.valueOf(0);
        if ("white".equals(low)) return Integer.valueOf(0xFFFFFFFF);
        if ("black".equals(low)) return Integer.valueOf(0xFF000000);
        if ("red".equals(low)) return Integer.valueOf(0xFFFF0000);
        if ("green".equals(low)) return Integer.valueOf(0xFF00FF00);
        if ("blue".equals(low)) return Integer.valueOf(0xFF0000FF);
        return null;
    }

    private static boolean isPlainVarName(String s) {
        if (s == null || s.isEmpty()) return false;
        return VAR_RE.matcher(s).matches() || TOKEN_RE.matcher(s).matches() && s.startsWith("__");
    }
}
