package com.c11.cartool.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CarTool 演示写请求的结果分级（纯 Java，无 Android 依赖）。
 *
 * <p>目标：完整保留车辆数据/车控/交互演示，但不把“有 HTTP 响应”误显示为“已生效”。
 * 只有响应明确 success=true 且 verified/readback/effectConfirmed/writeOk 等回读字段为 true
 * 且 code 未给出或为 0，才可标为已证实；仅 success=true 无回读字段时为“已受理/未证实”；
 * 明确 success=false 为拒绝；传输失败、5xx 或不可解析响应为“结果未知”。</p>
 */
public final class ApiWritePolicy {
    private ApiWritePolicy() { }

    public enum Status {
        /** 底座明确成功且有回读/生效证实。 */
        CONFIRMED,
        /** 底座已受理，但没有回读证实或明确回报未证实；不可当成功，也不要盲目重发。 */
        ACCEPTED_UNVERIFIED,
        /** 明确未接受/参数拒绝/鉴权失败等，可据原因修正后再决定。 */
        REJECTED,
        /** 没有可靠结果（无 HTTP 响应、5xx、坏 JSON、缺少明确 success 等）。 */
        UNKNOWN
    }

    public static final class Outcome {
        public final Status status;
        public final int httpCode;
        public final int appCode;
        public final boolean hasAppCode;
        public final String detail;

        Outcome(Status status, int httpCode, int appCode, boolean hasAppCode, String detail) {
            this.status = status;
            this.httpCode = httpCode;
            this.appCode = appCode;
            this.hasAppCode = hasAppCode;
            this.detail = detail == null ? "" : detail;
        }

        /** 仅已证实才可显示为成功/绿色；其余各态由调用方显示为未证实或失败。 */
        public boolean displayOk() { return status == Status.CONFIRMED; }

        public String shortLabel() {
            switch (status) {
                case CONFIRMED: return "已回读证实";
                case ACCEPTED_UNVERIFIED: return "已受理/未证实";
                case REJECTED: return "底座拒绝";
                default: return "结果未知";
            }
        }

        public String summary() {
            String codeText = hasAppCode ? (" code=" + appCode) : "";
            switch (status) {
                case CONFIRMED:
                    return "✓ 已证实（HTTP 200" + codeText + "）：" + detail;
                case ACCEPTED_UNVERIFIED:
                    return "◐ 已受理但未证实（HTTP 200" + codeText + "）：" + detail
                            + "\n\n注意：未证实不等于成功，也不要连续重复发送；请检查设备实际状态或底座回读。";
                case REJECTED:
                    return "✕ 底座拒绝（HTTP " + httpCode + codeText + "）：" + detail;
                default:
                    return "? 结果未知（HTTP " + httpCode + "）：" + detail
                            + "\n\n写入可能已到达也可能未执行；请先检查设备实际状态，不要盲目重复写。";
            }
        }
    }

    public static Outcome evaluate(int httpCode, String body) {
        if (httpCode == 0) {
            return unknown(0, "未收到底座 HTTP 响应（连接失败/超时）；写入是否执行未知，请先检查设备状态，不要盲目重发。");
        }
        if (httpCode != 200) {
            if (httpCode >= 500 || httpCode == 408) {
                return unknown(httpCode, "底座/传输层异常；写入结果未知，请先检查设备状态，不要盲目重发。");
            }
            return new Outcome(Status.REJECTED, httpCode, 0, false,
                    "请求未被底座接受（HTTP " + httpCode + "）；请检查底座状态、鉴权/ACL 或参数。");
        }
        Map<String, Object> fields = parseTopLevel(body);
        if (fields == null) {
            return unknown(200, "HTTP 200 但响应不是有效 JSON 对象；写入结果未知，请检查设备状态，不要当作成功。");
        }
        Object sv = fields.get("success");
        Boolean success = asBoolean(sv);
        int appCode = intValue(fields.get("code"));
        boolean hasCode = appCode != Integer.MIN_VALUE;
        String err = firstText(fields, "error", "message", "failReason", "reason", "err");
        if (success == null) {
            return unknown(200, "响应缺少明确的布尔 success 字段" + (err.isEmpty() ? "" : "（" + err + "）")
                    + "；无法确认写入结果。");
        }
        if (!success.booleanValue()) {
            return new Outcome(Status.REJECTED, 200, hasCode ? appCode : 0, hasCode,
                    (err.isEmpty() ? "底座 success=false" : err));
        }

        boolean anyVerification = false;
        boolean anyFalse = false;
        String trueFields = "";
        String falseFields = "";
        String[] verifyKeys = {"verified", "readback", "readbackOk", "effectConfirmed", "effect_verified", "writeOk"};
        for (String k : verifyKeys) {
            Object v = fields.get(k);
            Boolean b = asBoolean(v);
            if (b == null) continue;
            anyVerification = true;
            if (b.booleanValue()) {
                trueFields += (trueFields.isEmpty() ? "" : ",") + k + "=true";
            } else {
                anyFalse = true;
                falseFields += (falseFields.isEmpty() ? "" : ",") + k + "=false";
            }
        }
        if (anyVerification && !anyFalse && !trueFields.isEmpty() && (!hasCode || appCode == 0)) {
            return new Outcome(Status.CONFIRMED, 200, hasCode ? appCode : 0, hasCode,
                    "success=true 且 " + trueFields + "，底座已回读确认。");
        }
        if (anyVerification) {
            StringBuilder why = new StringBuilder();
            if (!trueFields.isEmpty()) why.append(trueFields);
            if (!falseFields.isEmpty()) why.append(why.length() > 0 ? "；" : "").append(falseFields);
            if (hasCode && appCode != 0) why.append(why.length() > 0 ? "；" : "").append("code=").append(appCode);
            if (!err.isEmpty()) why.append(why.length() > 0 ? "；" : "").append(err);
            return new Outcome(Status.ACCEPTED_UNVERIFIED, 200, hasCode ? appCode : 0, hasCode,
                    "success=true 但回读未证实/不一致（" + why + "）。");
        }
        if (hasCode && appCode != 0) {
            return new Outcome(Status.ACCEPTED_UNVERIFIED, 200, appCode, true,
                    "success=true 但 code=" + appCode + (err.isEmpty() ? "" : "（" + err + "）") + "；结果未证实。");
        }
        return new Outcome(Status.ACCEPTED_UNVERIFIED, 200, hasCode ? appCode : 0, hasCode,
                "success=true，但响应未提供 verified/readback/effectConfirmed/writeOk 等回读字段；仅表示底座受理/尝试，不能当作已生效。");
    }

    private static Outcome unknown(int httpCode, String detail) {
        return new Outcome(Status.UNKNOWN, httpCode, 0, false, detail);
    }

    private static Boolean asBoolean(Object v) {
        return v instanceof Boolean ? (Boolean) v : null;
    }

    /** Integer.MIN_VALUE 表示缺失或不可解析。 */
    private static int intValue(Object v) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Throwable ignored) { }
        }
        return Integer.MIN_VALUE;
    }

    private static String firstText(Map<String, Object> fields, String... keys) {
        for (String k : keys) {
            Object v = fields.get(k);
            if (v instanceof String && !((String) v).trim().isEmpty()) return snippet((String) v);
        }
        return "";
    }

    private static String snippet(String s) {
        if (s == null) return "";
        String x = s.replace('\n', ' ').replace('\r', ' ').trim();
        return x.length() <= 180 ? x : x.substring(0, 180) + "…";
    }

    // ------------------------------------------------------------------ minimal top-level JSON fields

    private static final Object NESTED = new Object();

    private static final class Str {
        final String value;
        final int next;
        Str(String value, int next) { this.value = value; this.next = next; }
    }

    /**
     * 仅提取 JSON 顶层对象的标量字段；嵌套对象/数组整体跳过（因此嵌套里的 verified 不会误判），
     * 遇到任何结构错误返回 null（调用方按未知处理）。无需引入 org.json/第三方库。
     */
    private static Map<String, Object> parseTopLevel(String body) {
        if (body == null) return null;
        int n = body.length();
        int i = skipWs(body, 0);
        if (i >= n || body.charAt(i) != '{') return null;
        i = skipWs(body, i + 1);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (i < n && body.charAt(i) == '}') {
            i = skipWs(body, i + 1);
            return i == n ? out : null;
        }
        try {
            while (i < n) {
                i = skipWs(body, i);
                if (i >= n || body.charAt(i) != '"') return null;
                Str key = parseString(body, i);
                i = skipWs(body, key.next);
                if (i >= n || body.charAt(i) != ':') return null;
                i = skipWs(body, i + 1);
                if (i >= n) return null;
                Object val;
                char c = body.charAt(i);
                if (c == '"') {
                    Str sv = parseString(body, i);
                    val = sv.value;
                    i = sv.next;
                } else if (c == '{' || c == '[') {
                    i = skipComposite(body, i);
                    if (i < 0) return null;
                    val = NESTED;
                } else {
                    int start = i;
                    while (i < n) {
                        char d = body.charAt(i);
                        if (d == ',' || d == '}' || Character.isWhitespace(d)) break;
                        i++;
                    }
                    if (i == start) return null;
                    String lit = body.substring(start, i);
                    if ("true".equals(lit)) val = Boolean.TRUE;
                    else if ("false".equals(lit)) val = Boolean.FALSE;
                    else if ("null".equals(lit)) val = null;
                    else {
                        try {
                            if (lit.indexOf('.') >= 0 || lit.indexOf('e') >= 0 || lit.indexOf('E') >= 0) val = Double.valueOf(lit);
                            else {
                                try { val = Integer.valueOf(lit); } catch (NumberFormatException e) { val = Long.valueOf(lit); }
                            }
                        } catch (Throwable t) { val = lit; }
                    }
                }
                out.put(key.value, val);
                i = skipWs(body, i);
                if (i >= n) return null;
                char term = body.charAt(i);
                if (term == ',') { i++; continue; }
                if (term == '}') {
                    i = skipWs(body, i + 1);
                    return i == n ? out : null;
                }
                return null;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static int skipWs(String s, int i) {
        int n = s.length();
        while (i < n && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int skipComposite(String s, int i) {
        int depth = 0;
        boolean inStr = false, esc = false;
        int n = s.length();
        for (; i < n; i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
            } else {
                if (c == '"') inStr = true;
                else if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') {
                    depth--;
                    if (depth == 0) return i + 1;
                    if (depth < 0) return -1;
                }
            }
        }
        return -1;
    }

    private static Str parseString(String s, int quote) {
        StringBuilder b = new StringBuilder();
        int n = s.length();
        for (int i = quote + 1; i < n; i++) {
            char c = s.charAt(i);
            if (c == '"') return new Str(b.toString(), i + 1);
            if (c == '\\') {
                if (++i >= n) throw new IllegalArgumentException("bad escape");
                char e = s.charAt(i);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 >= n) throw new IllegalArgumentException("bad unicode escape");
                        b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                        i += 4;
                        break;
                    default: throw new IllegalArgumentException("bad escape");
                }
            } else {
                b.append(c);
            }
        }
        throw new IllegalArgumentException("unterminated string");
    }
}
