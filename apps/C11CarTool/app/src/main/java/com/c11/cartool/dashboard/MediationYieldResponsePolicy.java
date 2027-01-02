package com.c11.cartool.dashboard;

import org.json.JSONObject;

/**
 * A15 让位/恢复的 `/api/someip?native=1` 响应判定（纯 Java，2027-01-02，无调用方、不发请求）。
 *
 * <p>关键安全边界：底座 {@code PubinitResultParser} 的成功只表示“本次 helper 流程完整 +
 * 本机 SOME/IP 已注册且 notify 已执行”，其响应自身也声明这不是对端送达/业务生效回执，
 * 且 helper 的 reliability 固定为 TCP/RELIABLE。因此本类把合格响应判为
 * {@code dispatchAccepted}（允许视为本地登记/发出成功），但 {@link Outcome#peerEffectConfirmed()}
 * 永远为 false：不能仅凭 HTTP 响应调用 {@link MapCoopStateMachine#onStartActionSucceeded()}
 * 把让位记为已确认，更不能据此挖洞。要确认仪表真的让位，必须有独立的对端/画面回读证据来源；
 * 该来源尚未在本项目实现。</p>
 */
final class MediationYieldResponsePolicy {
    static final String EXPECTED_APP = "mediation_pub";
    static final int EXPECTED_SERVICE = 36935;
    static final int EXPECTED_INSTANCE = 36936;
    static final int EXPECTED_GROUP = 37168;
    static final String LOCAL_DISPATCH_ONLY = "LOCAL_DISPATCH_REGISTERED_NOT_PEER_CONFIRMED";

    private MediationYieldResponsePolicy() { }

    /** 响应判定结果；peerEffectConfirmed 固定 false。 */
    static final class Outcome {
        final boolean dispatchAccepted;
        final String reason;
        final String detail;
        final String status;
        final String channel;
        final boolean registered;
        final boolean deliveryKnown;
        final boolean notified;
        final boolean helperCompleted;
        final boolean attempted;

        Outcome(boolean dispatchAccepted, String reason, String detail, String status, String channel,
                boolean registered, boolean deliveryKnown, boolean notified,
                boolean helperCompleted, boolean attempted) {
            this.dispatchAccepted = dispatchAccepted;
            this.reason = reason;
            this.detail = detail == null ? "" : detail;
            this.status = status == null ? "" : status;
            this.channel = channel == null ? "" : channel;
            this.registered = registered;
            this.deliveryKnown = deliveryKnown;
            this.notified = notified;
            this.helperCompleted = helperCompleted;
            this.attempted = attempted;
        }

        /** 无论 HTTP 响应多完整，都不等于仪表对端已让位；永远返回 false。 */
        boolean peerEffectConfirmed() { return false; }
    }

    private static Outcome reject(String reason, String detail) {
        return new Outcome(false, reason, detail, "", "", false, false, false, false, false);
    }

    /**
     * 校验响应。event/value 仅允许 A15 mediation 组合 (1004,0)/(1005,1)/(1005,0)；
     * 其余在解析前直接拒绝。严格检查所有成功标志、身份匹配与执行结果清洁度，缺字段失败关闭。
     */
    static Outcome evaluate(String body, String event, String value) {
        if (MapCoopCommandPolicy.mediationSomeIpPath(event, value) == null) {
            return reject("UNSUPPORTED_REQUEST", "only mediation 1004=0, 1005=1, 1005=0 are recognized");
        }
        if (body == null || body.trim().isEmpty()) return reject("EMPTY_RESPONSE", "empty body");
        final JSONObject o;
        try {
            o = new JSONObject(body);
        } catch (Throwable t) {
            return reject("BAD_JSON", "response is not valid JSON");
        }
        String status = o.optString("status", "");
        String channel = o.optString("channel", "");
        boolean registered = o.optBoolean("registered", false);
        boolean deliveryKnown = o.optBoolean("deliveryKnown", false);
        boolean notified = o.optBoolean("notified", false);
        boolean helperCompleted = o.optBoolean("helperCompleted", false);
        boolean attempted = o.optBoolean("attempted", false);
        if (!o.optBoolean("success", false)) return reject("SUCCESS_FALSE", "success is not true");
        if (!"native".equals(o.optString("mode", ""))) return reject("MODE_NOT_NATIVE", "mode != native");
        if (!"ok".equals(status)) return reject("STATUS_NOT_OK", "status=" + status);
        if (!o.has("errorCode") || !o.isNull("errorCode")) return reject("ERROR_CODE_PRESENT", "errorCode not null");
        if (!attempted) return reject("ATTEMPT_NOT_OBSERVED", "helper not observed");
        if (!helperCompleted) return reject("HELPER_INCOMPLETE", "helper sequence incomplete");
        if (!notified) return reject("NOTIFY_NOT_OBSERVED", "notify not observed");
        if (!registered) return reject("REGISTERED_FALSE", "local registration not confirmed");
        if (!deliveryKnown) return reject("DELIVERY_UNKNOWN", "deliveryKnown is false");
        if (!"positive".equals(o.optString("registrationEvidence", ""))) {
            return reject("REGISTRATION_EVIDENCE_NOT_POSITIVE", "registrationEvidence not positive");
        }
        if (!"helper_log+logcat".equals(o.optString("evidence", ""))) {
            return reject("EVIDENCE_NOT_COMPLETE", "evidence is not helper_log+logcat");
        }
        if (!EXPECTED_APP.equals(o.optString("app", ""))
                || o.optInt("service", -1) != EXPECTED_SERVICE
                || o.optInt("instance", -1) != EXPECTED_INSTANCE
                || o.optInt("group", -1) != EXPECTED_GROUP
                || o.optInt("event", -1) != Integer.parseInt(event)
                || !value.equals(o.optString("value", ""))) {
            return reject("IDENTITY_MISMATCH", "response identity does not match requested mediation event/value");
        }
        if (channel.trim().isEmpty()) return reject("CHANNEL_MISSING", "channel empty");
        int exit = o.optInt("exit", -1);
        boolean timeout = o.optBoolean("timeout", true);
        boolean incomplete = o.optBoolean("incomplete", true);
        boolean channelFailed = o.optBoolean("channelFailed", true);
        if (exit != 0 || timeout || incomplete || channelFailed) {
            return reject("RESULT_NOT_CLEAN", "exit/timeout/incomplete/channelFailed not clean");
        }
        if (!o.has("consoleTruncated") || o.optBoolean("consoleTruncated", true)) {
            return reject("CONSOLE_TRUNCATED", "consoleTruncated missing or true");
        }
        String detail = "local registered+notify observed via " + channel
                + "; no peer receipt/effect readback in HTTP response";
        return new Outcome(true, LOCAL_DISPATCH_ONLY, detail, status, channel,
                registered, deliveryKnown, notified, helperCompleted, attempted);
    }
}
