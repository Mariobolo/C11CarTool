package com.c11.cartool.nativepublish.profile;

import com.c11.cartool.link.MiniJson;
import com.c11.cartool.nativepublish.EvidenceLevel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 严格 Profile JSON codec（ADR-009）：精确字段白名单、整数类型/范围、枚举、条件审批对象；
 * 只解析/校验为不可变领域对象，不读文件/设备、不写状态。
 */
public final class ProfileJsonCodec {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    private static final String[] PROFILE_FIELDS = {
            "schemaVersion", "id", "tier", "appName", "serviceRange", "instanceRange",
            "groupRanges", "eventRanges", "allowedOperations", "allowedProtocols",
            "allowedProviders", "allowedCallers", "allowedEnvironments", "limits",
            "requiredEvidence", "risk", "validFromMs", "validUntilMs", "approval"
    };
    private static final String[] RANGE_FIELDS = {"min", "max"};
    private static final String[] LIMIT_FIELDS = {
            "maxGroups", "maxEvents", "count", "intervalMs", "timeoutMs", "stopMs",
            "pulseGapMs", "maxHardTimeoutMs", "deriveExtraMs", "maxPayloadBytes"
    };
    private static final String[] APPROVAL_FIELDS_APPROVED = {
            "status", "approvedBy", "approvedAtMs", "expiresAtMs"
    };
    private static final String[] APPROVAL_FIELDS_ONLY_STATUS = {"status"};

    private ProfileJsonCodec() { }

    /** 解析单个 profile 对象 JSON（根必须是对象）。 */
    public static NativePublishProfile parseProfile(String json) throws ProfileSchemaException {
        Object raw = parseJson(json);
        if (!(raw instanceof Map)) {
            throw new ProfileSchemaException(ProfileSchemaException.Code.INVALID_ROOT, "profile",
                    "profile JSON 根必须为对象");
        }
        return parseProfileObject(raw, "profile");
    }

    /** 解析 profile 数组 JSON（根必须是数组）；重复 id/冲突 scope 由仓库校验。 */
    public static List<NativePublishProfile> parseProfiles(String json) throws ProfileSchemaException {
        Object raw = parseJson(json);
        if (!(raw instanceof List)) {
            throw new ProfileSchemaException(ProfileSchemaException.Code.INVALID_ROOT, "root",
                    "profiles JSON 根必须为数组");
        }
        List<?> list = (List<?>) raw;
        List<NativePublishProfile> out = new ArrayList<NativePublishProfile>(list.size());
        for (int i = 0; i < list.size(); i++) {
            out.add(parseProfileObject(list.get(i), "profiles[" + i + "]"));
        }
        return out;
    }

    /** 解析已由 JSON 解析器得到的 profile 对象；路径用于安全错误字段定位。 */
    @SuppressWarnings("unchecked")
    public static NativePublishProfile parseProfileObject(Object raw, String path) throws ProfileSchemaException {
        Map<String, Object> m = requireObject(raw, path);
        requireExactKeys(m, path, PROFILE_FIELDS);

        long version = requireLong(m.get("schemaVersion"), path + ".schemaVersion");
        if (version != NativePublishProfile.SCHEMA_VERSION) {
            throw error(ProfileSchemaException.Code.UNKNOWN_SCHEMA_VERSION, path + ".schemaVersion",
                    "仅支持 schemaVersion=" + NativePublishProfile.SCHEMA_VERSION);
        }
        String id = requireString(m.get("id"), path + ".id");
        ProfileTier tier = requireEnum(m.get("tier"), path + ".tier", ProfileTier.class);
        String appName = requireString(m.get("appName"), path + ".appName");
        IntRange serviceRange = parseIntRange(m.get("serviceRange"), path + ".serviceRange", 1, 65535);
        IntRange instanceRange = parseIntRange(m.get("instanceRange"), path + ".instanceRange", 0, 65535);
        List<IntRange> groupRanges = parseIntRangeList(m.get("groupRanges"), path + ".groupRanges", 0, 65535);
        List<IntRange> eventRanges = parseIntRangeList(m.get("eventRanges"), path + ".eventRanges", 0, 65535);
        List<ProfileOperation> operations = parseEnumList(m.get("allowedOperations"),
                path + ".allowedOperations", ProfileOperation.class);
        List<Protocol> protocols = parseProtocolList(m.get("allowedProtocols"), path + ".allowedProtocols");
        List<String> providers = parseIdList(m.get("allowedProviders"), path + ".allowedProviders");
        List<String> callers = parseIdList(m.get("allowedCallers"), path + ".allowedCallers");
        List<RuntimeEnvironment> environments = parseEnumList(m.get("allowedEnvironments"),
                path + ".allowedEnvironments", RuntimeEnvironment.class);
        if (environments.contains(RuntimeEnvironment.UNKNOWN)) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path + ".allowedEnvironments",
                    "allowedEnvironments 禁止包含 UNKNOWN");
        }
        ProfileLimits limits = parseLimits(m.get("limits"), path + ".limits");
        EvidenceLevel requiredEvidence = requireEnum(m.get("requiredEvidence"),
                path + ".requiredEvidence", EvidenceLevel.class);
        ProfileRisk risk = requireEnum(m.get("risk"), path + ".risk", ProfileRisk.class);
        long validFromMs = requireLong(m.get("validFromMs"), path + ".validFromMs");
        long validUntilMs = requireLong(m.get("validUntilMs"), path + ".validUntilMs");
        ProfileApproval approval = parseApproval(m.get("approval"), path + ".approval");

        try {
            return new NativePublishProfile(id, tier, appName, serviceRange, instanceRange,
                    groupRanges, eventRanges, operations, protocols, providers, callers, environments,
                    limits, requiredEvidence, risk, validFromMs, validUntilMs, approval);
        } catch (IllegalArgumentException e) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, e.getMessage());
        }
    }

    private static ProfileLimits parseLimits(Object raw, String path) throws ProfileSchemaException {
        Map<String, Object> m = requireObject(raw, path);
        requireExactKeys(m, path, LIMIT_FIELDS);
        int maxGroups = requireInt(m.get("maxGroups"), path + ".maxGroups", 1, 65535);
        int maxEvents = requireInt(m.get("maxEvents"), path + ".maxEvents", 1, 65535);
        IntRange count = parseIntRange(m.get("count"), path + ".count", 1, ProfileLimits.MAX_COUNT_VALUE);
        IntRange interval = parseIntRange(m.get("intervalMs"), path + ".intervalMs", 1,
                ProfileLimits.MAX_INTERVAL_MS_VALUE);
        IntRange timeout = parseIntRange(m.get("timeoutMs"), path + ".timeoutMs", 1,
                ProfileLimits.MAX_TIMEOUT_MS_VALUE);
        IntRange stop = parseIntRange(m.get("stopMs"), path + ".stopMs", 0, ProfileLimits.MAX_STOP_MS_VALUE);
        IntRange pulseGap = parseIntRange(m.get("pulseGapMs"), path + ".pulseGapMs", 1,
                ProfileLimits.MAX_PULSE_GAP_MS_VALUE);
        long maxHardTimeoutMs = requireLong(m.get("maxHardTimeoutMs"), path + ".maxHardTimeoutMs");
        long deriveExtraMs = requireLong(m.get("deriveExtraMs"), path + ".deriveExtraMs");
        int maxPayloadBytes = requireInt(m.get("maxPayloadBytes"), path + ".maxPayloadBytes", 1,
                ProfileLimits.MAX_PAYLOAD_BYTES_VALUE);
        try {
            return new ProfileLimits(maxGroups, maxEvents, count, interval, timeout, stop, pulseGap,
                    maxHardTimeoutMs, deriveExtraMs, maxPayloadBytes);
        } catch (IllegalArgumentException e) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, e.getMessage());
        }
    }

    private static ProfileApproval parseApproval(Object raw, String path) throws ProfileSchemaException {
        Map<String, Object> m = requireObject(raw, path);
        if (!m.containsKey("status")) {
            throw error(ProfileSchemaException.Code.MISSING_FIELD, path + ".status", "缺少必填字段");
        }
        String status = requireString(m.get("status"), path + ".status");
        if ("APPROVED".equals(status)) {
            requireExactKeys(m, path, APPROVAL_FIELDS_APPROVED);
            String approvedBy = requireString(m.get("approvedBy"), path + ".approvedBy");
            long approvedAtMs = requireLong(m.get("approvedAtMs"), path + ".approvedAtMs");
            long expiresAtMs = requireLong(m.get("expiresAtMs"), path + ".expiresAtMs");
            try {
                return ProfileApproval.approved(approvedBy, approvedAtMs, expiresAtMs);
            } catch (IllegalArgumentException e) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path, e.getMessage());
            }
        }
        if ("PENDING".equals(status) || "REVOKED".equals(status)) {
            requireExactKeys(m, path, APPROVAL_FIELDS_ONLY_STATUS);
            return "PENDING".equals(status) ? ProfileApproval.pending() : ProfileApproval.revoked();
        }
        throw error(ProfileSchemaException.Code.INVALID_VALUE, path + ".status",
                "approval.status 仅允许 PENDING/APPROVED/REVOKED");
    }

    private static IntRange parseIntRange(Object raw, String path, int minAllowed, int maxAllowed)
            throws ProfileSchemaException {
        Map<String, Object> m = requireObject(raw, path);
        requireExactKeys(m, path, RANGE_FIELDS);
        int min = requireInt(m.get("min"), path + ".min", minAllowed, maxAllowed);
        int max = requireInt(m.get("max"), path + ".max", minAllowed, maxAllowed);
        try {
            return new IntRange(min, max);
        } catch (IllegalArgumentException e) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, e.getMessage());
        }
    }

    private static List<IntRange> parseIntRangeList(Object raw, String path, int minAllowed, int maxAllowed)
            throws ProfileSchemaException {
        List<?> list = requireList(raw, path);
        if (list.isEmpty()) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, "范围列表不能为空");
        }
        List<IntRange> out = new ArrayList<IntRange>(list.size());
        for (int i = 0; i < list.size(); i++) {
            out.add(parseIntRange(list.get(i), path + "[" + i + "]", minAllowed, maxAllowed));
        }
        return out;
    }

    private static <E extends Enum<E>> List<E> parseEnumList(Object raw, String path, Class<E> type)
            throws ProfileSchemaException {
        List<?> list = requireList(raw, path);
        if (list.isEmpty()) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, "枚举列表不能为空");
        }
        List<E> out = new ArrayList<E>(list.size());
        EnumSet<E> seen = EnumSet.noneOf(type);
        for (int i = 0; i < list.size(); i++) {
            E value = requireEnum(list.get(i), path + "[" + i + "]", type);
            if (!seen.add(value)) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path + "[" + i + "]",
                        "枚举列表不得包含重复项");
            }
            out.add(value);
        }
        return out;
    }

    private static List<Protocol> parseProtocolList(Object raw, String path) throws ProfileSchemaException {
        List<?> list = requireList(raw, path);
        if (list.isEmpty()) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, "协议列表不能为空");
        }
        List<Protocol> out = new ArrayList<Protocol>(list.size());
        EnumSet<Protocol> seen = EnumSet.noneOf(Protocol.class);
        for (int i = 0; i < list.size(); i++) {
            String s = requireString(list.get(i), path + "[" + i + "]");
            Protocol p;
            try {
                p = Protocol.fromWire(s);
            } catch (IllegalArgumentException e) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path + "[" + i + "]",
                        "协议仅允许 udp/tcp/both");
            }
            if (!seen.add(p)) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path + "[" + i + "]",
                        "协议列表不得包含重复项");
            }
            out.add(p);
        }
        return out;
    }

    private static List<String> parseIdList(Object raw, String path) throws ProfileSchemaException {
        List<?> list = requireList(raw, path);
        if (list.isEmpty()) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, "标识列表不能为空");
        }
        List<String> out = new ArrayList<String>(list.size());
        Set<String> seen = new LinkedHashSet<String>();
        for (int i = 0; i < list.size(); i++) {
            String s = requireString(list.get(i), path + "[" + i + "]");
            if (!SAFE_ID.matcher(s).matches()) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path + "[" + i + "]",
                        "标识必须为小写安全标识（1..64 位 a-z0-9_.-）");
            }
            if (!seen.add(s)) {
                throw error(ProfileSchemaException.Code.INVALID_VALUE, path + "[" + i + "]",
                        "标识列表不得包含重复项");
            }
            out.add(s);
        }
        return out;
    }

    private static Object parseJson(String json) throws ProfileSchemaException {
        if (json == null || json.trim().isEmpty()) {
            throw error(ProfileSchemaException.Code.INVALID_JSON, "json", "JSON 为空");
        }
        try {
            // 安全配置必须拒绝重复 key，避免后值静默覆盖前值（ADR-009/ADR-010）。
            return MiniJson.parse(json, true);
        } catch (RuntimeException e) {
            throw error(ProfileSchemaException.Code.INVALID_JSON, "json", "JSON 语法非法");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Object raw, String path) throws ProfileSchemaException {
        if (!(raw instanceof Map)) {
            throw error(ProfileSchemaException.Code.INVALID_TYPE, path, "必须为对象");
        }
        return (Map<String, Object>) raw;
    }

    private static List<?> requireList(Object raw, String path) throws ProfileSchemaException {
        if (!(raw instanceof List)) {
            throw error(ProfileSchemaException.Code.INVALID_TYPE, path, "必须为数组");
        }
        return (List<?>) raw;
    }

    private static String requireString(Object raw, String path) throws ProfileSchemaException {
        if (!(raw instanceof String)) {
            throw error(ProfileSchemaException.Code.INVALID_TYPE, path, "必须为字符串");
        }
        return (String) raw;
    }

    private static long requireLong(Object raw, String path) throws ProfileSchemaException {
        if (!(raw instanceof Long)) {
            throw error(ProfileSchemaException.Code.INVALID_TYPE, path, "必须为整数");
        }
        return ((Long) raw).longValue();
    }

    private static int requireInt(Object raw, String path, int minAllowed, int maxAllowed)
            throws ProfileSchemaException {
        long value = requireLong(raw, path);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE
                || value < minAllowed || value > maxAllowed) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path,
                    "整数必须在 " + minAllowed + ".." + maxAllowed);
        }
        return (int) value;
    }

    private static <E extends Enum<E>> E requireEnum(Object raw, String path, Class<E> type)
            throws ProfileSchemaException {
        String s = requireString(raw, path);
        try {
            return Enum.valueOf(type, s);
        } catch (IllegalArgumentException e) {
            throw error(ProfileSchemaException.Code.INVALID_VALUE, path, "未知枚举值");
        }
    }

    private static void requireExactKeys(Map<String, Object> m, String path, String[] allowed)
            throws ProfileSchemaException {
        Set<String> allowedSet = new HashSet<String>(Arrays.asList(allowed));
        for (String key : m.keySet()) {
            if (!allowedSet.contains(key)) {
                throw error(ProfileSchemaException.Code.UNKNOWN_FIELD, path + "." + key, "未知字段");
            }
        }
        for (String key : allowed) {
            if (!m.containsKey(key)) {
                throw error(ProfileSchemaException.Code.MISSING_FIELD, path + "." + key, "缺少必填字段");
            }
        }
    }

    private static ProfileSchemaException error(ProfileSchemaException.Code code, String field, String message) {
        return new ProfileSchemaException(code, field, message);
    }
}
