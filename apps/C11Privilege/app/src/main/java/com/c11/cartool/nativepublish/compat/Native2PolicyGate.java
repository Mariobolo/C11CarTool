package com.c11.cartool.nativepublish.compat;

import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.policy.PolicyDecision;
import com.c11.cartool.nativepublish.policy.PolicyEngine;
import com.c11.cartool.nativepublish.policy.PolicyRejectionException;
import com.c11.cartool.nativepublish.policy.PolicyRequest;
import com.c11.cartool.nativepublish.profile.NativePublishProfile;
import com.c11.cartool.nativepublish.profile.ProfileRepository;
import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.profile.Protocol;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.Native2JobManager;
import com.c11.cartool.someip.Native2Params;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * native=2 旧请求到 Profile/Policy 准入的兼容适配器（ADR-010）。
 *
 * <p>只做两件事：把已通过 {@link Native2Params}/{@link EnhancedHelperGuard} 语法与安全包络校验的
 * 旧 {@link Native2Params.Request} 映射为 {@link PolicyRequest}，调用 {@link PolicyEngine#admit}；
 * 把 {@link PolicyRejectionException} 按 ADR-010 固定表翻译为既有 {@link Native2Params.ApiException}
 * 形状（code/field/status/error 不变）。</p>
 *
 * <p>纯 Java：不依赖 Android/HTTP/c11d，不读设备或通道，不生成/修改 argv，不执行 Provider/helper，
 * 不承担调度。准入通过只代表 Policy 允许，不代表 Provider 可用、作业已执行或对端送达。</p>
 *
 * <p>M1：{@code profileId} 与 {@code appName} 都取自 {@code config.app}；由 PolicyEngine 校验
 * {@code request.appName == profile.appName}，仅凭 profileId 命中不能放行未声明的 appName。</p>
 *
 * <p>M2：{@link #unavailable()} 供组合根在 profile 资源加载/校验失败时使用：native=2 入口 fail-closed，
 * 但不拖垮其余底座 HTTP 路由。</p>
 */
public final class Native2PolicyGate {
    /** callerId/providerId 安全标识：与 ADR-009 的 profile id 规则一致。 */
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    /** 旧 native2 硬超时错误沿用的字段名（保持既有 HTTP 形状）。 */
    private static final String FIELD_ESTIMATE = "count/interval-ms/timeout-ms";
    private static final String MSG_EMPTY_REQUEST = "服务内部错误：请求为空";
    private static final String MSG_INTERNAL = "服务内部错误：Policy 准入失败";
    /** unavailable() 的安全机器码消息（不暴露加载失败细节/原始输入）。 */
    private static final String MSG_UNAVAILABLE = "POLICY_GATE_UNAVAILABLE";

    /**
     * unavailable() 专用占位引擎：空仓库 + 零时钟，字段非空的哨兵；admit 在调用它之前即返回 1725，
     * 因此它从不读取 profile/时钟，也不会执行任何 Provider。
     */
    private static final PolicyEngine UNAVAILABLE_ENGINE = new PolicyEngine(new ProfileRepository() {
        @Override public Optional<NativePublishProfile> findById(String profileId) { return Optional.empty(); }
        @Override public List<NativePublishProfile> listAll() { return Collections.emptyList(); }
    }, new JobClock() {
        @Override public long nowMs() { return 0L; }
    });

    private final PolicyEngine engine;
    private final ProfileTier tier;
    private final String callerId;
    private final RuntimeEnvironment environment;
    private final String providerId;
    private final boolean unavailable;

    /**
     * @param engine      Policy 准入引擎（非空）
     * @param tier        请求层级别（非空；由组合根显式传入，不在 Handler 写死）
     * @param callerId    调用方策略标签，匹配 {@code [a-z0-9][a-z0-9_.-]{0,63}}
     * @param environment 部署环境标签（非空；由组合根显式传入）
     * @param providerId  Provider 安全标识，匹配 {@code [a-z0-9][a-z0-9_.-]{0,63}}
     */
    public Native2PolicyGate(PolicyEngine engine, ProfileTier tier, String callerId,
                             RuntimeEnvironment environment, String providerId) {
        this(engine, tier, callerId, environment, providerId, false);
    }

    private Native2PolicyGate(PolicyEngine engine, ProfileTier tier, String callerId,
                              RuntimeEnvironment environment, String providerId, boolean unavailable) {
        if (engine == null) throw new IllegalArgumentException("engine 不能为空");
        if (tier == null) throw new IllegalArgumentException("tier 不能为空");
        if (callerId == null || !SAFE_ID.matcher(callerId).matches()) {
            throw new IllegalArgumentException("callerId 必须为安全标识");
        }
        if (environment == null) throw new IllegalArgumentException("environment 不能为空");
        if (providerId == null || !SAFE_ID.matcher(providerId).matches()) {
            throw new IllegalArgumentException("providerId 必须为安全标识");
        }
        this.engine = engine;
        this.tier = tier;
        this.callerId = callerId;
        this.environment = environment;
        this.providerId = providerId;
        this.unavailable = unavailable;
    }

    /**
     * 不可用门禁（M2）：组合根在 profile 资源缺失/schema 非法时使用，native=2 入口 fail-closed 而不再抛出
     * 初始化异常拖垮底座 HTTP。该实例对任何请求（含 null）只返回 1725/service/INTERNAL，消息为安全机器码；
     * 不读取 profile/时钟/设备，不执行 Provider。所有字段仍非空，构造不变量与普通实例一致。
     */
    public static Native2PolicyGate unavailable() {
        // 显式上下文与组合根一致；unavailable 实例不会到达 Policy，字段仅用于保持非空不变量。
        return new Native2PolicyGate(UNAVAILABLE_ENGINE, ProfileTier.TEST, "native2",
                RuntimeEnvironment.TEST_BENCH, "c11d-helper", true);
    }

    /**
     * 对旧请求做 Policy 准入。通过返回决策；拒绝或无法映射时抛出旧形状的 {@link Native2Params.ApiException}。
     *
     * <p>映射只读取 {@link EnhancedHelperGuard.Config} 的字段：不调用 {@code argv()}、不重新构建 argv、
     * 不读设备/通道。错误消息只含安全原因码/机器码，不回显原始 app/caller/provider/环境输入。</p>
     */
    public PolicyDecision admit(Native2Params.Request request) throws Native2Params.ApiException {
        if (unavailable) {
            // M2：profile 加载失败时 native=2 入口整体不可用；不读取请求/profile/时钟/设备。
            throw internal(MSG_UNAVAILABLE);
        }
        if (request == null || request.config == null) {
            throw new Native2Params.ApiException(Native2Params.CODE_INTERNAL, "request",
                    Native2JobManager.ST_INTERNAL, MSG_EMPTY_REQUEST);
        }
        final PolicyRequest policyRequest;
        try {
            policyRequest = map(request.config);
        } catch (RuntimeException e) {
            // 映射异常（如 builder IAE/未知协议）：fail-closed 为安全内部错误，不泄漏原始输入。
            throw internal(MSG_INTERNAL);
        }
        try {
            return engine.admit(policyRequest);
        } catch (PolicyRejectionException e) {
            throw translate(e);
        } catch (RuntimeException e) {
            // PolicyEngine 的未预期运行时故障同样 fail-closed；不捕获 Error。
            throw internal(MSG_INTERNAL);
        }
    }

    /** 旧 Config → PolicyRequest：字段原样映射（ADR-010 §3），仅载荷字节数需要换算。 */
    private PolicyRequest map(EnhancedHelperGuard.Config config) {
        PolicyRequest.Builder b = new PolicyRequest.Builder()
                .profileId(config.app)
                .appName(config.app)
                .tier(tier)
                .callerId(callerId)
                .environment(environment)
                .providerId(providerId)
                .service(config.service)
                .instance(config.instance)
                .groups(config.groups)
                .reliability(Protocol.fromWire(config.reliability))
                .pulseMode(config.pulseMode())
                .count(config.count)
                .intervalMs(config.intervalMs)
                .timeoutMs(config.timeoutMs)
                .stopMs(config.stopMs)
                .pulseGapMs(config.pulseGapMs)
                .payloadBytes(payloadBytes(config));
        for (EnhancedHelperGuard.EventSpec e : config.events) {
            // protocol == null 保持 null（继承全局 reliability）；否则按 wire 名映射。
            b.event(e.event, e.protocol == null ? null : Protocol.fromWire(e.protocol));
        }
        return b.build();
    }

    /** 单个最大载荷字节数：脉冲模式取高/低载荷较大者；普通模式取 payload。 */
    private static int payloadBytes(EnhancedHelperGuard.Config config) {
        if (config.pulseMode()) {
            return Math.max(payloadBytes(config.pulseHigh), payloadBytes(config.pulseLow));
        }
        return payloadBytes(config.payload);
    }

    /** {@code hex:} 前缀按 (len-4)/2 字节；其余字面量按 UTF-8 字节数。null 视为 0 字节。 */
    private static int payloadBytes(String raw) {
        if (raw == null) return 0;
        if (raw.startsWith("hex:")) return (raw.length() - 4) / 2;
        return raw.getBytes(StandardCharsets.UTF_8).length;
    }

    /** ADR-010 §4 固定映射：Policy 原因 → 旧 code/field/status，消息只含安全原因码/机器码。 */
    private static Native2Params.ApiException translate(PolicyRejectionException e) {
        switch (e.reason) {
            case UNKNOWN_PROFILE:
            case APP_NAME_MISMATCH:
            case TIER_MISMATCH:
            case PROFILE_NOT_YET_VALID:
            case PROFILE_EXPIRED:
            case APPROVAL_NOT_APPROVED:
            case APPROVAL_NOT_YET_VALID:
            case APPROVAL_EXPIRED:
            case CALLER_NOT_ALLOWED:
            case ENVIRONMENT_NOT_ALLOWED:
            case PROVIDER_NOT_ALLOWED:
            case EVIDENCE_UNSUPPORTED:
                // 只回安全原因码；绝不回显原始 app/caller/provider/环境输入。
                return new Native2Params.ApiException(Native2Params.CODE_APP_NOT_ALLOWED, "app",
                        Native2Params.STATUS_APP_NOT_ALLOWED, e.reason.name());
            case OPERATION_NOT_ALLOWED:
                // detail 为 ProfileOperation 名（如 PULSE/PERIODIC/MULTI_EVENT）。
                return bad("action", safeDetail(e));
            case SERVICE_OUT_OF_RANGE:
                return bad("service", e.reason.name());
            case INSTANCE_OUT_OF_RANGE:
                return bad("instance", e.reason.name());
            case GROUPS_REQUIRED:
            case TOO_MANY_GROUPS:
            case GROUP_OUT_OF_RANGE:
                return bad("group", e.reason.name());
            case EVENTS_REQUIRED:
            case TOO_MANY_EVENTS:
            case EVENT_OUT_OF_RANGE:
                return bad("event", e.reason.name());
            case PROTOCOL_NOT_ALLOWED:
                return bad("reliability".equals(e.field) ? "reliability" : "event", e.reason.name());
            case COUNT_OUT_OF_RANGE:
                return bad("count", e.reason.name());
            case INTERVAL_OUT_OF_RANGE:
            case PULSE_GAP_EXCEEDS_INTERVAL:
                return bad("interval-ms", e.reason.name());
            case TIMEOUT_OUT_OF_RANGE:
                return bad("timeout-ms", e.reason.name());
            case STOP_OUT_OF_RANGE:
                return bad("stop-ms", e.reason.name());
            case PULSE_GAP_OUT_OF_RANGE:
                return bad("pulse-gap-ms", e.reason.name());
            case PAYLOAD_OUT_OF_RANGE:
                return bad("value", e.reason.name());
            case HARD_TIMEOUT_EXCEEDED:
                // detail 为安全上限机器码（如 MAX_28000）。
                return new Native2Params.ApiException(Native2Params.CODE_ESTIMATE_TOO_LONG, FIELD_ESTIMATE,
                        Native2Params.STATUS_ESTIMATE_TOO_LONG, safeDetail(e));
            case CLOCK_UNAVAILABLE:
            case PROFILE_REPOSITORY_FAILURE:
                return internal(e.reason.name());
            default:
                // 未知/未来原因码：fail-closed 为内部错误，不泄漏细节。
                return internal(MSG_INTERNAL);
        }
    }

    /** Policy 生成的 detail 只含安全机器码（操作名/协议 wire 名/上限值/OUT_OF_RANGE 等）；空则退回原因码。 */
    private static String safeDetail(PolicyRejectionException e) {
        return e.detail.isEmpty() ? e.reason.name() : e.detail;
    }

    private static Native2Params.ApiException bad(String field, String message) {
        return new Native2Params.ApiException(Native2Params.CODE_BAD_ARGS, field,
                Native2Params.STATUS_BAD_ARGS, message);
    }

    private static Native2Params.ApiException internal(String message) {
        return new Native2Params.ApiException(Native2Params.CODE_INTERNAL, "service",
                Native2JobManager.ST_INTERNAL, message);
    }
}
