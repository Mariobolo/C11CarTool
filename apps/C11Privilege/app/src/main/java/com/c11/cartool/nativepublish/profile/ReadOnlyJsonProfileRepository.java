package com.c11.cartool.nativepublish.profile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 只读 JSON Profile 仓库（ADR-009）：加载时严格校验 schema、重复 id 与 scope 冲突，之后不可变；
 * 纯 Java，不读文件/网络/设备，不热更新。文件/资产加载留给后续组合根适配器。
 */
public final class ReadOnlyJsonProfileRepository implements ProfileRepository {
    private final Map<String, NativePublishProfile> byId;
    private final List<NativePublishProfile> all;

    private ReadOnlyJsonProfileRepository(List<NativePublishProfile> profiles) throws ProfileSchemaException {
        Map<String, NativePublishProfile> map = new LinkedHashMap<String, NativePublishProfile>();
        List<NativePublishProfile> list = new ArrayList<NativePublishProfile>(profiles.size());
        for (int i = 0; i < profiles.size(); i++) {
            NativePublishProfile p = profiles.get(i);
            if (p == null) {
                throw new ProfileSchemaException(ProfileSchemaException.Code.INVALID_VALUE,
                        "profiles[" + i + "]", "profile 不能为空");
            }
            if (map.containsKey(p.id)) {
                throw new ProfileSchemaException(ProfileSchemaException.Code.DUPLICATE_ID,
                        "profiles[" + i + "].id", "重复 profile id");
            }
            for (int j = 0; j < list.size(); j++) {
                NativePublishProfile prev = list.get(j);
                if (conflicts(prev, p)) {
                    throw new ProfileSchemaException(ProfileSchemaException.Code.CONFLICTING_SCOPE,
                            "profiles[" + i + "].serviceRange",
                            "scope 与已加载 profile 冲突（同 tier/appName 且 service/instance 范围重叠）");
                }
            }
            map.put(p.id, p);
            list.add(p);
        }
        this.byId = Collections.unmodifiableMap(map);
        this.all = Collections.unmodifiableList(list);
    }

    /** 从严格 JSON 数组加载全部 profile；重复 id/冲突 scope 在加载时拒绝。 */
    public static ReadOnlyJsonProfileRepository fromJson(String json) throws ProfileSchemaException {
        return new ReadOnlyJsonProfileRepository(ProfileJsonCodec.parseProfiles(json));
    }

    /** 从已构造 profile 列表加载（用于组合/测试）；同样执行非空/重复 id/冲突 scope 校验。 */
    public static ReadOnlyJsonProfileRepository of(List<NativePublishProfile> profiles)
            throws ProfileSchemaException {
        if (profiles == null) {
            throw new ProfileSchemaException(ProfileSchemaException.Code.INVALID_ROOT, "profiles",
                    "profiles 列表不能为空");
        }
        return new ReadOnlyJsonProfileRepository(profiles);
    }

    private static boolean conflicts(NativePublishProfile a, NativePublishProfile b) {
        return a.tier == b.tier && a.appName.equals(b.appName)
                && a.serviceRange.overlaps(b.serviceRange)
                && a.instanceRange.overlaps(b.instanceRange);
    }

    @Override public Optional<NativePublishProfile> findById(String profileId) {
        if (profileId == null) return Optional.empty();
        return Optional.ofNullable(byId.get(profileId));
    }

    @Override public List<NativePublishProfile> listAll() {
        return all;
    }
}
