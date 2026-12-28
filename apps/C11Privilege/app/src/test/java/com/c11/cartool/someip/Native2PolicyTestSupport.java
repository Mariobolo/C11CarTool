package com.c11.cartool.someip;

import com.c11.cartool.nativepublish.compat.Native2PolicyGate;
import com.c11.cartool.nativepublish.composition.ProfileResourceLoader;
import com.c11.cartool.nativepublish.jobs.JobClock;
import com.c11.cartool.nativepublish.policy.PolicyEngine;
import com.c11.cartool.nativepublish.profile.ProfileRepository;
import com.c11.cartool.nativepublish.profile.ProfileSchemaException;
import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.profile.ReadOnlyJsonProfileRepository;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * native2 Policy 接入（ADR-010）的纯 JVM 测试支持：所有 native2 自测共用同一份主资源与组合根显式上下文，
 * 不复制 profile 数据、不接触 Android/设备/c11d/helper。仅测试源使用。
 */
public final class Native2PolicyTestSupport {
    /** 固定策略时钟：2026-12-27T12:00:00Z，位于测试 profile 有效期/审批期内。 */
    public static final long POLICY_NOW_MS = 1798372800000L;
    /** 唯一 profile 数据（主资源，随 APK 打包）；测试 classpath 从同一份文件加载。 */
    public static final String PROFILE_RESOURCE = "/nativepublish/profiles/test-profiles.json";
    public static final String PROFILE_ID = "c11test_pub";
    public static final String CALLER_ID = "native2";
    public static final String PROVIDER_ID = "c11d-helper";

    private Native2PolicyTestSupport() { }

    /** 固定时钟：用于有效期/审批/决策时间断言，不依赖系统时间。 */
    public static JobClock fixedClock(final long nowMs) {
        return new JobClock() {
            @Override public long nowMs() { return nowMs; }
        };
    }

    /** 主资源原文（只读）；测试据此派生收窄 profile，不复制 fixture 文件。 */
    public static String fixtureJson() {
        InputStream in = Native2PolicyTestSupport.class.getResourceAsStream(PROFILE_RESOURCE);
        if (in == null) throw new IllegalStateException("缺少 profile 资源: " + PROFILE_RESOURCE);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取 profile 资源失败: " + PROFILE_RESOURCE, e);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    /** 与组合根 Native2Module 相同的加载路径（ProfileResourceLoader，fail-closed）读取测试 profile。 */
    public static ReadOnlyJsonProfileRepository repository() {
        try {
            return ProfileResourceLoader.loadRepository(PROFILE_RESOURCE);
        } catch (IOException e) {
            throw new IllegalStateException("加载 profile 资源失败: " + PROFILE_RESOURCE, e);
        } catch (ProfileSchemaException e) {
            throw new IllegalStateException("profile 资源 schema 非法: " + PROFILE_RESOURCE, e);
        }
    }

    /** 生产同一 PolicyEngine + 测试 profile + 组合根显式上下文（TEST/native2/TEST_BENCH/c11d-helper）。 */
    public static Native2PolicyGate gate() {
        return gate(fixedClock(POLICY_NOW_MS));
    }

    /** 指定时钟的 gate（固定 profile、显式上下文不变）；用于有效期/审批/时钟故障断言。 */
    public static Native2PolicyGate gate(JobClock clock) {
        return gate(repository(), clock);
    }

    /** 生产同一 PolicyEngine（测试 profile + 指定时钟）；供自建 gate 上下文/故障场景使用。 */
    public static PolicyEngine engine(JobClock clock) {
        return new PolicyEngine(repository(), clock);
    }

    /** 指定只读仓库与时钟的 gate；用于仓库故障等注入场景。 */
    public static Native2PolicyGate gate(ProfileRepository repository, JobClock clock) {
        return new Native2PolicyGate(new PolicyEngine(repository, clock), ProfileTier.TEST,
                CALLER_ID, RuntimeEnvironment.TEST_BENCH, PROVIDER_ID);
    }

    /** 从给定 profile JSON（如收窄后的测试 profile）构造 gate；时钟固定 POLICY_NOW_MS。 */
    public static Native2PolicyGate gateFromJson(String json) {
        return gateFromJson(json, fixedClock(POLICY_NOW_MS));
    }

    /** 从给定 profile JSON 与指定时钟构造 gate；JSON 非法时直接失败（测试自身错误）。 */
    public static Native2PolicyGate gateFromJson(String json, JobClock clock) {
        final ReadOnlyJsonProfileRepository repository;
        try {
            repository = ReadOnlyJsonProfileRepository.fromJson(json);
        } catch (ProfileSchemaException e) {
            throw new IllegalArgumentException("测试 profile JSON 非法: " + e.code + " " + e.field, e);
        }
        return gate(repository, clock);
    }

    /**
     * 测试专用：绕过 Native2Params/Guard 语法层直接构造旧 Request，仅用于覆盖语法层不可达的 Policy 分支
     * （如空 groups/events、脉冲间隔大于 interval）。生产路径不经过本方法。
     */
    public static Native2Params.Request rawRequest(EnhancedHelperGuard.Config config) {
        return new Native2Params.Request(config, config == null ? 0L : config.hardTimeoutMs);
    }

    /**
     * 测试专用：绕过 Guard 校验直接构造 Config（argv 为空、hardTimeoutMs 为 0），仅用于验证 gate 只按
     * config 字段映射、不依赖/不修改 argv 与硬超时。生产路径不经过本方法。
     */
    public static EnhancedHelperGuard.Config rawConfig(String app, int service, int instance,
            List<Integer> groups, List<EnhancedHelperGuard.EventSpec> events, String reliability,
            String payload, String pulseHigh, String pulseLow, int pulseGapMs,
            int count, int intervalMs, int timeoutMs, int stopMs) {
        return new EnhancedHelperGuard.Config(EnhancedHelperGuard.DEFAULT_HELPER_PATH, app, service, instance,
                groups, events, reliability, payload, pulseHigh, pulseLow, pulseGapMs,
                count, intervalMs, timeoutMs, stopMs, 0L, false, Collections.<String>emptyList());
    }
}
