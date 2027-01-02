package com.c11.cartool.dashboard;

import org.json.JSONArray;
import org.json.JSONObject;

/** A15 mediation SOME/IP native=1 响应严格判定自测：只承认本地登记/发出，绝不冒充对端让位确认。 */
public final class MediationYieldResponsePolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean cond) {
        if (cond) pass++; else fail++;
        System.out.println((cond ? "PASS " : "FAIL ") + name);
    }
    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    private static JSONObject valid(String event, String value) throws Exception {
        JSONObject o = new JSONObject();
        o.put("success", true);
        o.put("mode", "native");
        o.put("status", "ok");
        o.put("app", "mediation_pub");
        o.put("service", 36935);
        o.put("instance", 36936);
        o.put("group", 37168);
        o.put("event", Integer.parseInt(event));
        o.put("value", value);
        o.put("registered", true);
        o.put("notified", true);
        o.put("attempted", true);
        o.put("deliveryKnown", true);
        o.put("helperCompleted", true);
        o.put("evidence", "helper_log+logcat");
        o.put("registrationEvidence", "positive");
        JSONArray warnings = new JSONArray();
        warnings.put("success/deliveryKnown 仅表示本次本机已注册且 notify 已执行，不是对端回执");
        o.put("warnings", warnings);
        o.put("errorCode", JSONObject.NULL);
        o.put("channel", "c11d");
        o.put("helperPid", 12345);
        o.put("consoleTruncated", false);
        o.put("exit", 0);
        o.put("timeout", false);
        o.put("incomplete", false);
        o.put("channelFailed", false);
        o.put("log", "notify returned\n=== done ===");
        o.put("consoleTail", "SomeipPub: someip is registered");
        return o;
    }
    private static String of(String event, String value) throws Exception { return valid(event, value).toString(); }
    private static MediationYieldResponsePolicy.Outcome eval(String event, String value, JSONObject o) {
        return MediationYieldResponsePolicy.evaluate(o.toString(), event, value);
    }

    public static void main(String[] args) throws Exception {
        MediationYieldResponsePolicy.Outcome a = MediationYieldResponsePolicy.evaluate(of("1004", "0"), "1004", "0");
        ok("1004=0 perfect native response accepted as local dispatch only",
                a.dispatchAccepted && eq(a.reason, MediationYieldResponsePolicy.LOCAL_DISPATCH_ONLY)
                        && eq(a.status, "ok") && eq(a.channel, "c11d") && a.registered && a.deliveryKnown
                        && a.notified && a.helperCompleted && a.attempted && !a.peerEffectConfirmed()
                        && a.detail.contains("no peer receipt/effect readback"));
        MediationYieldResponsePolicy.Outcome b = MediationYieldResponsePolicy.evaluate(of("1005", "1"), "1005", "1");
        MediationYieldResponsePolicy.Outcome c = MediationYieldResponsePolicy.evaluate(of("1005", "0"), "1005", "0");
        ok("1005=1 and 1005=0 perfect responses accepted as local dispatch only, never peer confirmation",
                b.dispatchAccepted && !b.peerEffectConfirmed()
                        && c.dispatchAccepted && !c.peerEffectConfirmed()
                        && eq(b.reason, MediationYieldResponsePolicy.LOCAL_DISPATCH_ONLY)
                        && eq(c.reason, MediationYieldResponsePolicy.LOCAL_DISPATCH_ONLY));
        ok("unsupported request pairs rejected before parsing even with otherwise valid body",
                eq(MediationYieldResponsePolicy.evaluate(of("1004", "0"), "1004", "1").reason, "UNSUPPORTED_REQUEST")
                        && eq(MediationYieldResponsePolicy.evaluate(of("1004", "0"), "1004", "00").reason, "UNSUPPORTED_REQUEST")
                        && eq(MediationYieldResponsePolicy.evaluate(of("1005", "1"), "1005", "2").reason, "UNSUPPORTED_REQUEST")
                        && eq(MediationYieldResponsePolicy.evaluate(of("1005", "1"), "1006", "1").reason, "UNSUPPORTED_REQUEST")
                        && eq(MediationYieldResponsePolicy.evaluate(of("1005", "1"), null, "1").reason, "UNSUPPORTED_REQUEST")
                        && eq(MediationYieldResponsePolicy.evaluate(of("1005", "1"), "1005", null).reason, "UNSUPPORTED_REQUEST"));
        ok("null/empty/malformed bodies rejected",
                eq(MediationYieldResponsePolicy.evaluate(null, "1004", "0").reason, "EMPTY_RESPONSE")
                        && eq(MediationYieldResponsePolicy.evaluate("  ", "1004", "0").reason, "EMPTY_RESPONSE")
                        && eq(MediationYieldResponsePolicy.evaluate("not-json", "1004", "0").reason, "BAD_JSON")
                        && eq(MediationYieldResponsePolicy.evaluate("{bad", "1004", "0").reason, "BAD_JSON"));

        JSONObject o;
        o = valid("1004", "0"); o.put("success", false);
        ok("success=false rejected", eq(eval("1004", "0", o).reason, "SUCCESS_FALSE") && !eval("1004", "0", o).dispatchAccepted);
        o = valid("1004", "0"); o.put("mode", "legacy");
        ok("mode!=native rejected", eq(eval("1004", "0", o).reason, "MODE_NOT_NATIVE"));
        o = valid("1004", "0"); o.put("status", "unverified");
        ok("status unverified rejected", eq(eval("1004", "0", o).reason, "STATUS_NOT_OK"));
        o = valid("1004", "0"); o.put("errorCode", "PUBINIT_REGISTRATION_UNVERIFIED");
        ok("non-null errorCode rejected even if success field true", eq(eval("1004", "0", o).reason, "ERROR_CODE_PRESENT"));
        o = valid("1004", "0"); o.remove("errorCode");
        ok("missing errorCode rejected fail-closed", eq(eval("1004", "0", o).reason, "ERROR_CODE_PRESENT"));
        o = valid("1004", "0"); o.put("attempted", false);
        ok("attempted=false rejected", eq(eval("1004", "0", o).reason, "ATTEMPT_NOT_OBSERVED"));
        o = valid("1004", "0"); o.put("helperCompleted", false);
        ok("helperCompleted=false rejected", eq(eval("1004", "0", o).reason, "HELPER_INCOMPLETE"));
        o = valid("1004", "0"); o.put("notified", false);
        ok("notified=false rejected", eq(eval("1004", "0", o).reason, "NOTIFY_NOT_OBSERVED"));
        o = valid("1004", "0"); o.put("registered", false);
        ok("registered=false rejected", eq(eval("1004", "0", o).reason, "REGISTERED_FALSE"));
        o = valid("1004", "0"); o.put("deliveryKnown", false);
        ok("deliveryKnown=false rejected", eq(eval("1004", "0", o).reason, "DELIVERY_UNKNOWN"));
        o = valid("1004", "0"); o.put("registrationEvidence", "none");
        ok("registrationEvidence non-positive rejected", eq(eval("1004", "0", o).reason, "REGISTRATION_EVIDENCE_NOT_POSITIVE"));
        o = valid("1004", "0"); o.put("evidence", "helper_log");
        ok("evidence without logcat rejected", eq(eval("1004", "0", o).reason, "EVIDENCE_NOT_COMPLETE"));

        String[] fields = {"app", "service", "instance", "group", "event", "value"};
        Object[] wrong = {"other_app", 36913, 36936 + 1, 37168 + 1, 1005, "1"};
        boolean identityAll = true;
        for (int i = 0; i < fields.length; i++) {
            o = valid("1004", "0");
            o.put(fields[i], wrong[i]);
            MediationYieldResponsePolicy.Outcome r = eval("1004", "0", o);
            if (r.dispatchAccepted || !"IDENTITY_MISMATCH".equals(r.reason)) identityAll = false;
        }
        ok("mismatched app/service/instance/group/event/value all rejected (iqiyi 36913 not accepted)", identityAll);
        o = valid("1005", "1"); o.put("event", 1004);
        ok("valid response for different event rejected", eq(eval("1005", "1", o).reason, "IDENTITY_MISMATCH"));
        o = valid("1005", "1"); o.put("channel", "  ");
        ok("empty channel rejected", eq(eval("1005", "1", o).reason, "CHANNEL_MISSING"));

        o = valid("1005", "1"); o.put("exit", 1);
        ok("nonzero exit rejected", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.put("timeout", true);
        ok("timeout=true rejected", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.put("incomplete", true);
        ok("incomplete=true rejected", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.put("channelFailed", true);
        ok("channelFailed=true rejected", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.remove("timeout");
        ok("missing timeout rejected fail-closed", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.remove("incomplete");
        ok("missing incomplete rejected fail-closed", eq(eval("1005", "1", o).reason, "RESULT_NOT_CLEAN"));
        o = valid("1005", "1"); o.put("consoleTruncated", true);
        ok("truncated console rejected", eq(eval("1005", "1", o).reason, "CONSOLE_TRUNCATED"));
        o = valid("1005", "1"); o.remove("consoleTruncated");
        ok("missing consoleTruncated rejected fail-closed", eq(eval("1005", "1", o).reason, "CONSOLE_TRUNCATED"));

        JSONObject minimal = new JSONObject();
        minimal.put("success", true);
        MediationYieldResponsePolicy.Outcome m = MediationYieldResponsePolicy.evaluate(minimal.toString(), "1004", "0");
        ok("minimal success=true alone rejected", !m.dispatchAccepted && !m.peerEffectConfirmed());
        ok("even perfect local dispatch never authorizes peer-effect/yield confirmation",
                a.dispatchAccepted && !a.peerEffectConfirmed() && !b.peerEffectConfirmed()
                        && eq(a.reason, "LOCAL_DISPATCH_REGISTERED_NOT_PEER_CONFIRMED"));

        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
