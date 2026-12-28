package com.c11.cartool.nativepublish.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 不可变 helper 执行计划（ADR-005）：完整 argv + 外部硬超时预算。
 *
 * <p><b>安全语义：</b>argv 必须是已静态校验的规划产物，不是直接来自 HTTP 的原始字符串；
 * 执行后端（如 c11d）仍会再校验固定 helper 路径/白名单选项/引用与边界。本类只负责结构/防篡改，
 * 不承担策略/Profile/能力审批（那是上层领域与应用层职责）。</p>
 */
public final class HelperExecutionPlan {
    private final List<String> argv;
    private final long hardTimeoutMs;

    public HelperExecutionPlan(List<String> argv, long hardTimeoutMs) {
        if (argv == null || argv.isEmpty()) throw new IllegalArgumentException("argv 不能为空");
        List<String> copy = new ArrayList<String>(argv.size());
        for (String token : argv) {
            if (token == null) throw new IllegalArgumentException("argv 不能包含 null");
            if (token.isEmpty()) throw new IllegalArgumentException("argv 不能包含空 token");
            if (token.indexOf('\0') >= 0) throw new IllegalArgumentException("argv 不能包含 NUL");
            copy.add(token);
        }
        if (hardTimeoutMs <= 0L) throw new IllegalArgumentException("hardTimeoutMs 必须 > 0");
        this.argv = Collections.unmodifiableList(copy);
        this.hardTimeoutMs = hardTimeoutMs;
    }

    /** 完整 argv 的只读视图（含 argv[0] helper 路径）。 */
    public List<String> argv() { return argv; }

    /** 外部硬超时（毫秒）；是否在该后端允许范围内由后端按能力决定。 */
    public long hardTimeoutMs() { return hardTimeoutMs; }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof HelperExecutionPlan)) return false;
        HelperExecutionPlan that = (HelperExecutionPlan) o;
        return hardTimeoutMs == that.hardTimeoutMs && argv.equals(that.argv);
    }

    @Override public int hashCode() { return Objects.hash(argv, Long.valueOf(hardTimeoutMs)); }

    @Override public String toString() {
        return "HelperExecutionPlan{argvTokens=" + argv.size() + ", hardTimeoutMs=" + hardTimeoutMs + "}";
    }
}
