package com.c11.cartool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 日志脱敏：尽量保留诊断所需的形状/长度，不保留可复用的凭据原值。
 *
 * <p>仅处理日志文本，不改 HTTP/ADB 协议数据。启发式规则不可能识别所有敏感业务数据；
 * 调用方仍应只记录必要的摘要，日志也不能充当完整的合规审计。</p>
 */
public final class LogRedactor {
    private static final String MASK = "***";
    private static final String SECRET_NAME = "(?:token|password|passwd|pwd|secret|authorization|cookie|aes[-_]?key|api[-_]?key|access[-_]?token|refresh[-_]?token|session[-_]?id|credential|priv\\.token)";
    private static final int MAX_INPUT = 8192;
    private static final int MAX_OUTPUT = 512;

    private LogRedactor() { }

    /** 脱敏单行诊断文本；输入限制长度，控制符转义，未知长串只保留长度与少量首尾。 */
    public static String text(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.length() > MAX_INPUT ? raw.substring(0, MAX_INPUT) : raw;
        s = s.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
        // 1) Authorization 头：连方案名（Bearer/Basic/Token）一起吞掉，避免只遮住方案名漏出凭据。
        s = s.replaceAll("(?i)(\\bauthorization\\b\\s*[:=]\\s*)(?:(?:bearer|basic|token)\\s+)?[^\\s,;&\"'<>}\\]]+", "$1" + MASK);
        // 2) JSON 引号键值："token":"…"（含已脱敏值，保持幂等）。
        s = s.replaceAll("(?i)(\"(?:" + SECRET_NAME + "|x-c11-token|x-auth-token|x-api-key)\"\\s*:\\s*\")[^\"]*", "$1" + MASK);
        // 3) key=value / key: value，值可为双引号、单引号、已脱敏星号或不含分隔符的裸串。
        s = s.replaceAll("(?i)(" + SECRET_NAME + "\\s*[=:]\\s*)(?:\"[^\"]*\"|'[^']*'|\\*+|[^\\s,;&\"'<>}\\]]+)", "$1" + MASK);
        // 4) 长选项用空白分隔取值（如 dfx --aes-key <hex>）；只认显式 -/-- 前缀，避免误伤普通文本。
        s = s.replaceAll("(?i)(^|[\\s&?;])(--?(?:aes[-_]?key|api[-_]?key|access[-_]?token|refresh[-_]?token|token|password|passwd|pwd|secret|authorization|credential)\\s+)[^\\s&;\"'<>]+", "$1$2" + MASK);
        // 5) URL 查询参数（单字母 t 只在此上下文脱敏）。
        s = s.replaceAll("(?i)([?&](?:t|token|access_token|auth|key|sig|signature)=)[^\\s&#\"'<>]+", "$1" + MASK);
        // 6) 独立方案前缀与自定义头。
        s = s.replaceAll("(?i)(\\bBearer\\s+)[A-Za-z0-9._~+/-]+=*", "$1" + MASK);
        s = s.replaceAll("(?i)(\\bBasic\\s+)[A-Za-z0-9+/=]+", "$1" + MASK);
        s = s.replaceAll("(?i)((?:X-C11-Token|X-Auth-Token|X-Api-Key|Cookie)\\s*[:=]\\s*)[^\\s,;]+", "$1" + MASK);
        // 7) 已知格式：AuthToken 的 c11+12 位十六进制（15 字符，短于长串阈值，单独识别）。
        s = s.replaceAll("(?i)\\bc11[0-9a-f]{12}\\b", "c11[redacted 15 chars]");
        // 8) 非结构化长串（例如裸凭据、JWT、连续十六进制）：不留下可复用内容。
        s = redactLongRuns(s);
        if (s.length() > MAX_OUTPUT) {
            // 固定后缀：截断结果再脱敏时不变（幂等），且总长不超过 MAX_OUTPUT。
            String suffix = "…[truncated]";
            int keep = Math.max(0, MAX_OUTPUT - suffix.length());
            s = s.substring(0, Math.min(keep, s.length())) + suffix;
        }
        return s;
    }

    private static String redactLongRuns(String s) {
        StringBuilder out = new StringBuilder(Math.min(s.length(), MAX_OUTPUT + 32));
        int i = 0;
        while (i < s.length()) {
            int start = i;
            while (i < s.length() && isSecretChar(s.charAt(i))) i++;
            if (i == start) {
                out.append(s.charAt(i++));
                continue;
            }
            String run = s.substring(start, i);
            if (run.length() >= 24) {
                out.append(run, 0, 4).append('…').append(run, run.length() - 4, run.length())
                        .append(" [redacted ").append(run.length()).append(" chars]");
            } else {
                out.append(run);
            }
        }
        return out.toString();
    }

    private static boolean isSecretChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9') || c == '=' || c == '+' || c == '/' || c == '_'
                || c == '-' || c == '.';
    }

    /** 对结构化命令/查询串按键名脱敏，保留子命令与参数名供诊断。 */
    public static String command(String cmd) {
        if (cmd == null || cmd.isEmpty()) return "";
        String s = cmd.length() > MAX_INPUT ? cmd.substring(0, MAX_INPUT) : cmd;
        // 注意：不含 authorization —— 该头交 text() 处理，连 Bearer/Basic 方案名后的值一起遮住；
        // 若在此先按“键:值”吞掉方案名，真正的凭据会留在 *** 之后而漏出。
        s = s.replaceAll("(?i)(^|[\\s&?;])((?:--?)?(?:token|password|passwd|pwd|secret|aes[-_]?key|api[-_]?key|access[-_]?token|refresh[-_]?token|credential|key|sig|signature)\\s*[=:]\\s*)[^\\s&;\"']+", "$1$2" + MASK);
        return text(s);
    }

    /**
     * 多行日志逐行按键名/长串脱敏并保留换行结构，供 Logger 统一出口使用。
     * 每行独立套用 {@link #command(String)}，避免整段 8192 上限截掉后续诊断行。
     */
    public static String message(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.indexOf('\n') < 0) return command(raw);
        StringBuilder sb = new StringBuilder();
        String[] lines = raw.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(command(lines[i]));
        }
        return sb.toString();
    }

    /** 敏感键名（用于 Map 摘要：这些键的值一律只显示掩码）。 */
    private static final java.util.regex.Pattern SENSITIVE_KEY = java.util.regex.Pattern.compile(
            "(?i)(" + SECRET_NAME + "|access[-_]?token|refresh[-_]?token|x-c11-token|x-auth-token|x-api-key|api[-_]?key|aes[-_]?key|signature)");

    /** 参数键值摘要：敏感键一律掩码；其余值仅保留数字/布尔、集合只给条数，字符串过 text 清洗。调用方只传白名单字段。 */
    public static String fields(Map<String, ?> fields) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (fields != null) {
            for (Map.Entry<String, ?> en : fields.entrySet()) {
                String k = String.valueOf(en.getKey());
                Object v = en.getValue();
                if (v == null) safe.put(k, null);
                else if (SENSITIVE_KEY.matcher(k).matches()) safe.put(k, "***");
                else if (v instanceof Number || v instanceof Boolean) safe.put(k, v);
                else if (v instanceof List || v instanceof Map) safe.put(k, "[" + (v instanceof List ? ((List<?>) v).size() : ((Map<?, ?>) v).size()) + " items]");
                else safe.put(k, text(String.valueOf(v)));
            }
        }
        return com.c11.cartool.link.MiniJson.stringify(safe);
    }

    /** 将多段内容截短为单行长度摘要，不输出原文。 */
    public static String length(String label, String value) {
        return label + "=" + (value == null ? "null" : value.length() + " chars");
    }
}
