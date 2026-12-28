package com.c11.cartool.nativepublish.profile;

import java.util.List;
import java.util.Optional;

/** 只读 Profile 仓库端口（ADR-009）：按显式 id 查询或列出全部；不提供写入/热更新/隐式匹配。 */
public interface ProfileRepository {
    /** 按 profile id 精确查找；未注册返回 empty，不回退到其他 profile。 */
    Optional<NativePublishProfile> findById(String profileId);

    /** 全部已加载 profile 的不可变视图。 */
    List<NativePublishProfile> listAll();
}
