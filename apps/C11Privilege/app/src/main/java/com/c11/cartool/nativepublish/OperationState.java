package com.c11.cartool.nativepublish;

/**
 * 受管原生发布作业生命周期状态（ADR-003）。{@code COMPLETED} 仅表示 Provider 确认流程完成，
 * 不等于对端收到或业务生效；该判断由 {@link OperationResult#deliveredKnown()} 与证据等级表达。
 */
public enum OperationState {
    PENDING(false),
    RUNNING(false),
    COMPLETED(true),
    FAILED(true),
    TIMED_OUT(true),
    CANCELLED(true),
    /** 结果不确定（可能已执行也可能未执行），必须显式残留/协调处理，不能当成功。 */
    UNKNOWN(true);

    private final boolean terminal;

    OperationState(boolean terminal) { this.terminal = terminal; }

    public boolean isTerminal() { return terminal; }
}
