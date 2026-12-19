package com.c11.cartool;

import com.c11.cartool.grant.GrantManager;

/**
 * 把“当前真实已连接的 ADB 客户端”适配为 {@link GrantManager.Shell}。
 *
 * <p>只返回已连接的客户端实例；都不在连接态时返回 null（调用方据此如实返回 ADB 不可用），
 * 绝不经过 {@code Sh.run(..., true)} / {@code runDirect} 的本地 shell 回退路径。</p>
 *
 * <p>优先级：tananaev 通道（/api/adb-tn 连接的 sClient）→ 旧 AdbClient（若心跳已连接）。
 * 两者共用同一个 adbd（127.0.0.1:5555），但各自有独立连接与密钥。</p>
 */
public final class GrantChannel {

    private GrantChannel() { }

    /** @return 已连接的 Shell 适配器；无连接返回 null */
    public static GrantManager.Shell current() {
        final AdbTananaevChannel tn = new AdbTananaevChannel();
        if (tn.available()) {
            return new GrantManager.Shell() {
                @Override
                public GrantManager.Outcome exec(String command, long timeoutMs) {
                    Sh.Result r = tn.exec(command, timeoutMs);
                    if (r == null) return new GrantManager.Outcome(-1, "", "adb-tn 返回空", "adb-tn");
                    // 注意：tananaev shell: 流无真实退出码，r.exit 恒为 0；GrantManager 以回读结果为准。
                    // timeout=true 或 exit=-1 表示流中断/异常，输出可能不完整，不能当作回读依据。
                    return new GrantManager.Outcome(r.exit, r.out, r.err, "adb-tn",
                            !r.timeout && r.exit != -1);
                }
            };
        }
        final AdbClient legacy = Sh.getAdbClient();
        if (legacy != null && legacy.isConnected()) {
            return new GrantManager.Shell() {
                @Override
                public GrantManager.Outcome exec(String command, long timeoutMs) {
                    Sh.Result r = legacy.shell(command, timeoutMs);
                    if (r == null) return new GrantManager.Outcome(-1, "", "adb 返回空", "adb", false);
                    return new GrantManager.Outcome(r.exit, r.out, r.err, "adb",
                            !r.timeout && r.exit != -1);
                }
            };
        }
        return null;
    }
}