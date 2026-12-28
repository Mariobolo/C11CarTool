package com.c11.cartool.nativepublish.profile;

import java.util.Objects;

/**
 * Profile 的限额/时序/硬超时/载荷边界（ADR-009）。所有区间为闭区间；非法/过大的值在 schema 阶段拒绝，
 * 防止 Policy 计算溢出，也不允许 profile 用超大上限绕过有界执行。
 */
public final class ProfileLimits {
    public static final int MAX_GROUP_COUNT = 65535;
    public static final int MAX_EVENT_COUNT = 65535;
    public static final int MAX_COUNT_VALUE = 1_000_000;
    public static final int MAX_INTERVAL_MS_VALUE = 3_600_000;
    public static final int MAX_TIMEOUT_MS_VALUE = 3_600_000;
    public static final int MAX_STOP_MS_VALUE = 3_600_000;
    public static final int MAX_PULSE_GAP_MS_VALUE = 3_600_000;
    public static final long MAX_HARD_TIMEOUT_MS_VALUE = 86_400_000L;
    public static final long MAX_DERIVE_EXTRA_MS = 3_600_000L;
    public static final int MAX_PAYLOAD_BYTES_VALUE = 1_048_576;

    public final int maxGroups;
    public final int maxEvents;
    public final IntRange count;
    public final IntRange intervalMs;
    public final IntRange timeoutMs;
    public final IntRange stopMs;
    public final IntRange pulseGapMs;
    public final long maxHardTimeoutMs;
    public final long deriveExtraMs;
    public final int maxPayloadBytes;

    public ProfileLimits(int maxGroups, int maxEvents,
                         IntRange count, IntRange intervalMs, IntRange timeoutMs,
                         IntRange stopMs, IntRange pulseGapMs,
                         long maxHardTimeoutMs, long deriveExtraMs, int maxPayloadBytes) {
        if (maxGroups < 1 || maxGroups > MAX_GROUP_COUNT) {
            throw new IllegalArgumentException("maxGroups 必须在 1.." + MAX_GROUP_COUNT);
        }
        if (maxEvents < 1 || maxEvents > MAX_EVENT_COUNT) {
            throw new IllegalArgumentException("maxEvents 必须在 1.." + MAX_EVENT_COUNT);
        }
        requireRange("count", count, 1, MAX_COUNT_VALUE);
        requireRange("intervalMs", intervalMs, 1, MAX_INTERVAL_MS_VALUE);
        requireRange("timeoutMs", timeoutMs, 1, MAX_TIMEOUT_MS_VALUE);
        requireRange("stopMs", stopMs, 0, MAX_STOP_MS_VALUE);
        requireRange("pulseGapMs", pulseGapMs, 1, MAX_PULSE_GAP_MS_VALUE);
        if (maxHardTimeoutMs <= 0L || maxHardTimeoutMs > MAX_HARD_TIMEOUT_MS_VALUE) {
            throw new IllegalArgumentException("maxHardTimeoutMs 必须在 1.." + MAX_HARD_TIMEOUT_MS_VALUE);
        }
        if (deriveExtraMs < 0L || deriveExtraMs > MAX_DERIVE_EXTRA_MS) {
            throw new IllegalArgumentException("deriveExtraMs 必须在 0.." + MAX_DERIVE_EXTRA_MS);
        }
        if (maxHardTimeoutMs < deriveExtraMs) {
            throw new IllegalArgumentException("maxHardTimeoutMs 不得小于 deriveExtraMs");
        }
        if (maxPayloadBytes < 1 || maxPayloadBytes > MAX_PAYLOAD_BYTES_VALUE) {
            throw new IllegalArgumentException("maxPayloadBytes 必须在 1.." + MAX_PAYLOAD_BYTES_VALUE);
        }
        this.maxGroups = maxGroups;
        this.maxEvents = maxEvents;
        this.count = count;
        this.intervalMs = intervalMs;
        this.timeoutMs = timeoutMs;
        this.stopMs = stopMs;
        this.pulseGapMs = pulseGapMs;
        this.maxHardTimeoutMs = maxHardTimeoutMs;
        this.deriveExtraMs = deriveExtraMs;
        this.maxPayloadBytes = maxPayloadBytes;
    }

    private static void requireRange(String name, IntRange range, int minAllowed, int maxAllowed) {
        if (range == null) throw new IllegalArgumentException(name + " 不能为空");
        if (range.min < minAllowed || range.max > maxAllowed) {
            throw new IllegalArgumentException(name + " 必须在 " + minAllowed + ".." + maxAllowed + " 内");
        }
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ProfileLimits)) return false;
        ProfileLimits that = (ProfileLimits) o;
        return maxGroups == that.maxGroups && maxEvents == that.maxEvents
                && maxHardTimeoutMs == that.maxHardTimeoutMs && deriveExtraMs == that.deriveExtraMs
                && maxPayloadBytes == that.maxPayloadBytes && count.equals(that.count)
                && intervalMs.equals(that.intervalMs) && timeoutMs.equals(that.timeoutMs)
                && stopMs.equals(that.stopMs) && pulseGapMs.equals(that.pulseGapMs);
    }

    @Override public int hashCode() {
        return Objects.hash(maxGroups, maxEvents, count, intervalMs, timeoutMs, stopMs, pulseGapMs,
                Long.valueOf(maxHardTimeoutMs), Long.valueOf(deriveExtraMs), Integer.valueOf(maxPayloadBytes));
    }

    @Override public String toString() {
        return "ProfileLimits{maxGroups=" + maxGroups + ", maxEvents=" + maxEvents
                + ", count=" + count + ", intervalMs=" + intervalMs + ", timeoutMs=" + timeoutMs
                + ", stopMs=" + stopMs + ", pulseGapMs=" + pulseGapMs
                + ", maxHardTimeoutMs=" + maxHardTimeoutMs + ", deriveExtraMs=" + deriveExtraMs
                + ", maxPayloadBytes=" + maxPayloadBytes + "}";
    }
}
