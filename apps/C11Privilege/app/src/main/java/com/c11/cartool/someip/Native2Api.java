package com.c11.cartool.someip;

import com.c11.cartool.nativepublish.compat.Native2PolicyGate;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * [rc.20] native=2 的纯 Java HTTP 语义层：只做方法检查、静态参数校验、登记/查询与 JSON 响应，不做 Android I/O。
 * 外层 PrivilegeWebServer 已保证 loopback、Host/Origin、ACL 与每日 token；这里不再接触 token。
 */
public final class Native2Api {
    public static final int HTTP_OK = 200;
    public static final int HTTP_METHOD_NOT_ALLOWED = 405;
    private static final Set<String> JOB_QUERY_KEYS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("native", "action", "job", "job-key", "t", "client")));

    public static final class Response {
        public final int httpCode;
        public final String body;

        Response(int httpCode, String body) {
            this.httpCode = httpCode;
            this.body = body;
        }
    }

    private final Native2JobManager jobs;
    private final Native2PolicyGate policyGate;

    /** ADR-010：提交必须经 Policy 准入；不保留绕过 Policy 的构造器。 */
    public Native2Api(Native2JobManager jobs, Native2PolicyGate policyGate) {
        if (jobs == null) throw new IllegalArgumentException("jobs 不能为空");
        if (policyGate == null) throw new IllegalArgumentException("policyGate 不能为空");
        this.jobs = jobs;
        this.policyGate = policyGate;
    }

    /** @param path 原始完整请求目标（含 query）；method 为原始 HTTP 方法名 */
    public Response handle(String method, String path) {
        if (!SomeIpRoute.isExactNative2Path(path)) return pathNotFound();
        // 完整请求目标只按第一个 ? 切分；再交给 Params，禁止先剥离 query 导致值内 ? 被二次识别。
        Map<String, List<String>> q = Native2Params.parseQuery(path);
        String m = method == null ? "" : method.toUpperCase(Locale.US);
        if ("job".equals(Native2Params.first(q, "action"))) {
            if (!"GET".equals(m)) return methodNotAllowed("job 查询仅允许 GET");
            try {
                validateJobQuery(q);
                Native2JobManager.Snapshot s = jobs.get(Native2Params.first(q, "job"), queryJobKey(q));
                return new Response(HTTP_OK, s.toJson());
            } catch (Native2Params.ApiException e) {
                return error(e);
            }
        }
        if (!"GET".equals(m) && !"POST".equals(m)) return methodNotAllowed("native=2 提交仅允许 GET 或 POST");
        try {
            if (!"2".equals(Native2Params.first(q, "native"))) {
                throw bad("native", "native=2 提交必须显式给出");
            }
            Native2Params.Request req = Native2Params.parse(path);
            policyGate.admit(req);
            Native2JobManager.Accepted a = jobs.submit(req);
            return new Response(HTTP_OK, a.toJson());
        } catch (Native2Params.ApiException e) {
            return error(e);
        }
    }

    private static Response pathNotFound() {
        return new Response(404,
                "{\"success\":false,\"code\":404,\"field\":\"path\",\"status\":\"NOT_FOUND\",\"error\":"
                        + Native2Json.quote("native=2 仅支持 /api/someip") + "}");
    }

    private static void validateJobQuery(Map<String, List<String>> q) throws Native2Params.ApiException {
        for (Map.Entry<String, List<String>> e : q.entrySet()) {
            String k = e.getKey();
            if (!JOB_QUERY_KEYS.contains(k)) throw bad(k, "job 查询不支持参数: " + k);
            if ("t".equals(k) || "client".equals(k)) continue;
            if (e.getValue() == null || e.getValue().size() != 1) throw bad(k, "参数 " + k + " 只能出现一次");
        }
        if (!"2".equals(Native2Params.first(q, "native"))) throw bad("native", "native=2 查询必须显式给出");
        if (!"job".equals(Native2Params.first(q, "action"))) throw bad("action", "action 必须为 job");
    }

    /** 单值 job-key 已由 validateJobQuery 确认；缺失或空值由管理器统一按 1740 处理，不泄露存在性。 */
    private static String queryJobKey(Map<String, List<String>> q) {
        if (!q.containsKey("job-key")) return null;
        List<String> l = q.get("job-key");
        return l == null || l.isEmpty() ? null : l.get(0);
    }

    private static Native2Params.ApiException bad(String field, String message) {
        return new Native2Params.ApiException(Native2Params.CODE_BAD_ARGS, field, Native2Params.STATUS_BAD_ARGS, message);
    }

    private static Response methodNotAllowed(String message) {
        return new Response(HTTP_METHOD_NOT_ALLOWED,
                "{\"success\":false,\"code\":405,\"field\":\"method\",\"status\":\"METHOD_NOT_ALLOWED\",\"error\":"
                        + Native2Json.quote(message) + "}");
    }

    private static Response error(Native2Params.ApiException e) {
        return new Response(HTTP_OK, "{\"success\":false,\"code\":" + e.code
                + ",\"field\":" + Native2Json.quote(e.field)
                + ",\"status\":" + Native2Json.quote(e.status)
                + ",\"error\":" + Native2Json.quote(e.getMessage()) + "}");
    }

}
