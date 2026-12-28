package com.c11.cartool.api;

import com.c11.cartool.api.ApiWritePolicy.Outcome;
import com.c11.cartool.api.ApiWritePolicy.Status;

/** C11CarTool 纯 JVM 自测：写入演示的可靠回执分级（保留功能，不把未证实当成功）。 */
public final class ApiWritePolicySelfTest {
    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }

    private static Outcome eval(int http, String body) { return ApiWritePolicy.evaluate(http, body); }

    private static void expect(String name, int http, String body, Status status, boolean displayOk) {
        Outcome o = eval(http, body);
        check(name + " -> " + status, o.status == status && o.displayOk() == displayOk);
    }

    public static void main(String[] args) {
        try {
            // 已证实：必须 success=true + 明确回读字段 true + code 为 0 或缺省。
            expect("success+verified+code0 confirmed", 200,
                    "{\"success\":true,\"code\":0,\"verified\":true,\"cmd\":\"ac.fan\"}", Status.CONFIRMED, true);
            expect("success+readback confirmed", 200,
                    "{\"success\":true,\"readback\":true}", Status.CONFIRMED, true);
            expect("success+effectConfirmed confirmed", 200,
                    "{\"success\":true,\"effectConfirmed\":true}", Status.CONFIRMED, true);
            expect("success+writeOk confirmed", 200,
                    "{\"success\":true,\"writeOk\":true}", Status.CONFIRMED, true);
            expect("success+verified without code confirmed", 200,
                    "{\"success\":true,\"verified\":true}", Status.CONFIRMED, true);
            expect("numeric string code0 verified confirmed", 200,
                    "{\"success\":true,\"code\":\"0\",\"verified\":true}", Status.CONFIRMED, true);

            // 已受理但未证实：不能为绿色成功，也不能说底座拒绝。
            expect("success without verification is unverified", 200,
                    "{\"success\":true,\"code\":0}", Status.ACCEPTED_UNVERIFIED, false);
            expect("verified=false is unverified", 200,
                    "{\"success\":true,\"verified\":false}", Status.ACCEPTED_UNVERIFIED, false);
            expect("readback+verified mixed false is unverified", 200,
                    "{\"success\":true,\"verified\":false,\"readback\":true}", Status.ACCEPTED_UNVERIFIED, false);
            expect("verified true with nonzero code unverified", 200,
                    "{\"success\":true,\"code\":1206,\"verified\":true}", Status.ACCEPTED_UNVERIFIED, false);
            expect("only ok=true not confirmation", 200,
                    "{\"success\":true,\"ok\":true,\"accepted\":true}", Status.ACCEPTED_UNVERIFIED, false);

            // 明确拒绝：success=false，保留 code/error 供 UI 分辨。
            Outcome r = eval(200, "{\"success\":false,\"code\":1203,\"error\":\"restricted command\"}");
            check("success=false rejected with code/detail", r.status == Status.REJECTED && !r.displayOk()
                    && r.hasAppCode && r.appCode == 1203 && r.detail.contains("restricted command"));
            Outcome r2 = eval(200, "{\"success\":false,\"verified\":false,\"code\":1207}");
            check("success=false rejected even with verified false", r2.status == Status.REJECTED && r2.appCode == 1207);

            // HTTP/传输/格式失败：4xx 明确拒绝；5xx/408/0/坏JSON/缺success 为未知。
            expect("HTTP 401 rejected", 401, null, Status.REJECTED, false);
            expect("HTTP 403 rejected", 403, null, Status.REJECTED, false);
            expect("HTTP 404 rejected", 404, null, Status.REJECTED, false);
            expect("HTTP 500 unknown", 500, "{\"success\":true,\"verified\":true}", Status.UNKNOWN, false);
            expect("HTTP 408 unknown", 408, null, Status.UNKNOWN, false);
            expect("HTTP 0 transport unknown", 0, null, Status.UNKNOWN, false);
            expect("null body unknown", 200, null, Status.UNKNOWN, false);
            expect("empty body unknown", 200, "", Status.UNKNOWN, false);
            expect("malformed JSON unknown", 200, "{success:true", Status.UNKNOWN, false);
            expect("trailing garbage unknown", 200, "{\"success\":true,\"verified\":true} trailing", Status.UNKNOWN, false);
            expect("array body unknown", 200, "[{\"success\":true,\"verified\":true}]", Status.UNKNOWN, false);
            expect("missing success field unknown", 200, "{\"code\":0,\"verified\":true}", Status.UNKNOWN, false);
            expect("success string not boolean unknown", 200, "{\"success\":\"true\",\"verified\":true}", Status.UNKNOWN, false);

            // 嵌套/字符串里的 verified 不能穿透为顶层证实。
            expect("nested verified ignored", 200,
                    "{\"success\":true,\"data\":{\"verified\":true,\"code\":0}}", Status.ACCEPTED_UNVERIFIED, false);
            expect("string containing verified key ignored", 200,
                    "{\"success\":true,\"error\":\"no \\\"verified\\\":true here\"}", Status.ACCEPTED_UNVERIFIED, false);
            expect("pretty JSON whitespace accepted", 200,
                    "{\n  \"success\" : true,\n  \"code\" : 0,\n  \"verified\" : true,\n  \"data\" : {\"x\":[1,2,{\"y\":\"z\"}]}\n}",
                    Status.CONFIRMED, true);
            expect("unknown extra fields/nested before success", 200,
                    "{\"meta\":{\"a\":[1,2,3]},\"list\":[\"a\",\"b\"],\"success\":true,\"verified\":true,\"code\":0}",
                    Status.CONFIRMED, true);
            Outcome len = eval(200, "{\"success\":false,\"error\":\"" + repeat('x', 500) + "\"}");
            check("long error detail bounded", len.status == Status.REJECTED && len.detail.length() <= 181);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected throwable " + t.getClass().getName() + ": " + t.getMessage());
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) b.append(c);
        return b.toString();
    }
}
