package com.c11.cartool.nativepublish.policy;

import com.c11.cartool.nativepublish.profile.ProfileTier;
import com.c11.cartool.nativepublish.profile.Protocol;
import com.c11.cartool.nativepublish.profile.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 一次发布意图（ADR-009）。只描述请求；结构校验在构造时完成，范围/准入由 PolicyEngine 判断。
 * 非脉冲模式要求 pulseGapMs == 0；groups/events 不允许重复，空列表交由 Policy 以类型化原因拒绝。
 */
public final class PolicyRequest {
    public final String profileId;
    /** 请求实际使用的逻辑 appName；必须与 profile.appName 绑定一致（ADR-010 M1）。 */
    public final String appName;
    public final ProfileTier tier;
    public final String callerId;
    public final RuntimeEnvironment environment;
    public final String providerId;
    public final int service;
    public final int instance;
    public final List<Integer> groups;
    public final List<PolicyEvent> events;
    public final Protocol reliability;
    public final boolean pulseMode;
    public final int count;
    public final int intervalMs;
    public final int timeoutMs;
    public final int stopMs;
    public final int pulseGapMs;
    /** 最大单个载荷字节数（脉冲模式取高/低载荷较大者）。 */
    public final int payloadBytes;

    private PolicyRequest(Builder b) {
        this.profileId = b.profileId;
        this.appName = b.appName;
        this.tier = b.tier;
        this.callerId = b.callerId;
        this.environment = b.environment;
        this.providerId = b.providerId;
        this.service = b.service.intValue();
        this.instance = b.instance.intValue();
        this.reliability = b.reliability;
        this.pulseMode = b.pulseMode.booleanValue();
        this.count = b.count.intValue();
        this.intervalMs = b.intervalMs.intValue();
        this.timeoutMs = b.timeoutMs.intValue();
        this.stopMs = b.stopMs.intValue();
        this.pulseGapMs = b.pulseGapMs.intValue();
        this.payloadBytes = b.payloadBytes.intValue();

        List<Integer> gs = new ArrayList<Integer>(b.groups.size());
        Set<Integer> seenGroups = new HashSet<Integer>();
        for (Integer g : b.groups) {
            if (g == null) throw new IllegalArgumentException("groups 不能包含 null");
            if (!seenGroups.add(g)) throw new IllegalArgumentException("groups 不得包含重复项");
            gs.add(g);
        }
        this.groups = Collections.unmodifiableList(gs);

        List<PolicyEvent> es = new ArrayList<PolicyEvent>(b.events.size());
        Set<Integer> seenEvents = new HashSet<Integer>();
        for (PolicyEvent e : b.events) {
            if (e == null) throw new IllegalArgumentException("events 不能包含 null");
            if (!seenEvents.add(Integer.valueOf(e.id))) {
                throw new IllegalArgumentException("events 不得包含重复 id");
            }
            es.add(e);
        }
        this.events = Collections.unmodifiableList(es);
        if (!this.pulseMode && this.pulseGapMs != 0) {
            throw new IllegalArgumentException("非脉冲模式 pulseGapMs 必须为 0");
        }
    }

    /** 可变 Builder；build() 校验必填字段并冻结请求。 */
    public static final class Builder {
        private String profileId;
        private String appName;
        private ProfileTier tier;
        private String callerId;
        private RuntimeEnvironment environment;
        private String providerId;
        private Integer service;
        private Integer instance;
        private List<Integer> groups = new ArrayList<Integer>();
        private List<PolicyEvent> events = new ArrayList<PolicyEvent>();
        private Protocol reliability;
        private Boolean pulseMode;
        private Integer count;
        private Integer intervalMs;
        private Integer timeoutMs;
        private Integer stopMs;
        private Integer pulseGapMs;
        private Integer payloadBytes;

        public Builder profileId(String v) { this.profileId = v; return this; }
        public Builder appName(String v) { this.appName = v; return this; }
        public Builder tier(ProfileTier v) { this.tier = v; return this; }
        public Builder callerId(String v) { this.callerId = v; return this; }
        public Builder environment(RuntimeEnvironment v) { this.environment = v; return this; }
        public Builder providerId(String v) { this.providerId = v; return this; }
        public Builder service(int v) { this.service = Integer.valueOf(v); return this; }
        public Builder instance(int v) { this.instance = Integer.valueOf(v); return this; }
        public Builder groups(List<Integer> v) {
            this.groups = v == null ? null : new ArrayList<Integer>(v);
            return this;
        }
        public Builder group(int v) {
            if (this.groups == null) this.groups = new ArrayList<Integer>();
            this.groups.add(Integer.valueOf(v));
            return this;
        }
        public Builder events(List<PolicyEvent> v) {
            this.events = v == null ? null : new ArrayList<PolicyEvent>(v);
            return this;
        }
        public Builder event(int id, Protocol protocol) {
            if (this.events == null) this.events = new ArrayList<PolicyEvent>();
            this.events.add(new PolicyEvent(id, protocol));
            return this;
        }
        public Builder reliability(Protocol v) { this.reliability = v; return this; }
        public Builder pulseMode(boolean v) { this.pulseMode = Boolean.valueOf(v); return this; }
        public Builder count(int v) { this.count = Integer.valueOf(v); return this; }
        public Builder intervalMs(int v) { this.intervalMs = Integer.valueOf(v); return this; }
        public Builder timeoutMs(int v) { this.timeoutMs = Integer.valueOf(v); return this; }
        public Builder stopMs(int v) { this.stopMs = Integer.valueOf(v); return this; }
        public Builder pulseGapMs(int v) { this.pulseGapMs = Integer.valueOf(v); return this; }
        public Builder payloadBytes(int v) { this.payloadBytes = Integer.valueOf(v); return this; }

        public PolicyRequest build() {
            if (profileId == null || profileId.isEmpty()) throw new IllegalArgumentException("profileId 不能为空");
            if (appName == null || appName.isEmpty()) throw new IllegalArgumentException("appName 不能为空");
            if (tier == null) throw new IllegalArgumentException("tier 不能为空");
            if (callerId == null || callerId.isEmpty()) throw new IllegalArgumentException("callerId 不能为空");
            if (environment == null) throw new IllegalArgumentException("environment 不能为空");
            if (providerId == null || providerId.isEmpty()) throw new IllegalArgumentException("providerId 不能为空");
            if (service == null) throw new IllegalArgumentException("service 必须设置");
            if (instance == null) throw new IllegalArgumentException("instance 必须设置");
            if (reliability == null) throw new IllegalArgumentException("reliability 不能为空");
            if (pulseMode == null) throw new IllegalArgumentException("pulseMode 必须设置");
            if (count == null) throw new IllegalArgumentException("count 必须设置");
            if (intervalMs == null) throw new IllegalArgumentException("intervalMs 必须设置");
            if (timeoutMs == null) throw new IllegalArgumentException("timeoutMs 必须设置");
            if (stopMs == null) throw new IllegalArgumentException("stopMs 必须设置");
            if (pulseGapMs == null) throw new IllegalArgumentException("pulseGapMs 必须设置");
            if (payloadBytes == null) throw new IllegalArgumentException("payloadBytes 必须设置");
            if (groups == null) groups = new ArrayList<Integer>();
            if (events == null) events = new ArrayList<PolicyEvent>();
            return new PolicyRequest(this);
        }
    }
}
