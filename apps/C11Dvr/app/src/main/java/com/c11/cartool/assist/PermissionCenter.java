package com.c11.cartool.assist;

import android.content.Context;

/**
 * PermissionCenter 桩（C11Privilege 独立工程专用）
 *
 * <p>原主 App 的 PermissionCenter 依赖无障碍 UI 等大量主 App 代码。
 * C11Privilege 只需要 Sh.java 里的一句 autoGrant(Context)。
 * 这里先做桩保证编译，后续如需自授权再移植真实逻辑。</p>
 */
public final class PermissionCenter {
    private PermissionCenter() { }

    /** 桩：不做任何事，返回 0 项。 */
    public static int autoGrant(Context ctx) {
        return 0;
    }
}
