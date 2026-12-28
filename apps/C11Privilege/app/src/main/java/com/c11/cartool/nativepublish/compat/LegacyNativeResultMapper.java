package com.c11.cartool.nativepublish.compat;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.someip.EnhancedHelperGuard;
import com.c11.cartool.someip.Native2JobManager;

import java.util.Collections;
import java.util.List;

/**
 * P1-3 兼容映射：把既有 {@link EnhancedHelperGuard.Result} / {@link Native2JobManager.Snapshot}
 * 的字段映射为新 {@code OperationResult}，以便旧路径逐步接入统一结果模型；不修改任何旧字段/HTTP 响应/通道行为。
 *
 * <p>证据口径：旧 Guard/Native2 的 logTail 仅是 helper/stdout 自报或 Guard 输出，最多归类为
 * {@link EvidenceLevel#PROVIDER_REPORTED}；旧 {@code deliveredKnown} 布尔不参与升级（即使畸形为 true，
 * 新结果也不会因此变为已送达）。独立 logcat/对端/业务证据只能由后续 EvidenceObserver/上层契约写入。</p>
 *
 * <p>静态校验严格：未知或自相矛盾的旧状态直接抛 IllegalArgumentException，避免把坏数据猜成成功。</p>
 */
public final class LegacyNativeResultMapper {
    private LegacyNativeResultMapper() { }

    /** 映射旧 Guard.Result。传入的 deliveredKnown 仅为兼容签名，不用于提升新证据等级。 */
    public static OperationResult fromGuardResult(EnhancedHelperGuard.Result r) {
        if (r == null) throw new IllegalArgumentException("Guard.Result 不能为空");
        return fromGuardFields(r.status, r.exitCode, r.attempted, r.timedOut, r.deliveredKnown,
                r.reason, r.logTail, r.warnings, r.durationMs);
    }

    /** 兼容映射的纯字段入口，便于表驱动测试与后续 Provider 适配器复用。 */
    public static OperationResult fromGuardFields(String status, int exitCode, boolean attempted, boolean timedOut,
                                                  boolean legacyDeliveredKnown, String reason, String logTail,
                                                  List<String> warnings, long durationMs) {
        if (status == null) throw new IllegalArgumentException("status 不能为空");
        if (durationMs < 0L) throw new IllegalArgumentException("durationMs 不能为负");
        if (timedOut != "TIMEOUT".equals(status)) {
            throw new IllegalArgumentException("timedOut 与旧 status 不一致: status=" + status + " timedOut=" + timedOut);
        }
        EvidenceLevel evidence = evidenceFor(attempted, exitCode, logTail);
        OperationResult result;
        switch (status) {
            case "OK":
                require(attempted, "OK 必须 attempted=true");
                require(exitCode == 0, "OK 的退出码必须为 0");
                result = OperationResult.terminal(OperationState.COMPLETED, true, Integer.valueOf(0),
                        evidence, null, warnings, durationMs);
                break;
            case "TIMEOUT":
                require(attempted, "TIMEOUT 必须 attempted=true");
                require(exitCode == -1, "TIMEOUT 旧退出码必须为 -1（无有效退出码）");
                result = OperationResult.terminal(OperationState.TIMED_OUT, true, null, evidence,
                        error("TIMEOUT", ErrorCategory.TIMED_OUT, reason, false), warnings, durationMs);
                break;
            case "ROUTE_NOT_READY":
                requireRejected(attempted, exitCode, timedOut, status);
                result = OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                        error("ROUTE_NOT_READY", ErrorCategory.NOT_ADMITTED, reason, true), warnings, durationMs);
                break;
            case "BUSY":
                requireRejected(attempted, exitCode, timedOut, status);
                result = OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                        error("BUSY", ErrorCategory.CONFLICT, reason, true), warnings, durationMs);
                break;
            case "THROTTLED":
                requireRejected(attempted, exitCode, timedOut, status);
                result = OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                        error("THROTTLED", ErrorCategory.CONFLICT, reason, true), warnings, durationMs);
                break;
            case "BAD_ARGS":
                if (attempted) {
                    require(exitCode == 2, "attempted BAD_ARGS 的 helper 退出码必须为 2");
                    result = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(2), evidence,
                            error("BAD_ARGS", ErrorCategory.INVALID_REQUEST, reason, false), warnings, durationMs);
                } else {
                    requireRejected(attempted, exitCode, timedOut, status);
                    result = OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                            error("BAD_ARGS", ErrorCategory.INVALID_REQUEST, reason, false), warnings, durationMs);
                }
                break;
            case "LIB_VERIFY_FAILED":
                requireHelperExit(attempted, exitCode, 3, status);
                result = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(3), evidence,
                        error("LIB_VERIFY_FAILED", ErrorCategory.EXECUTION_FAILED, reason, false), warnings, durationMs);
                break;
            case "INIT_FAILED":
                requireHelperExit(attempted, exitCode, 4, status);
                result = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(4), evidence,
                        error("INIT_FAILED", ErrorCategory.EXECUTION_FAILED, reason, false), warnings, durationMs);
                break;
            case "REG_TIMEOUT":
                requireHelperExit(attempted, exitCode, 5, status);
                result = OperationResult.terminal(OperationState.TIMED_OUT, true, Integer.valueOf(5), evidence,
                        error("REG_TIMEOUT", ErrorCategory.TIMED_OUT, reason, false), warnings, durationMs);
                break;
            case "REG_LOST":
                requireHelperExit(attempted, exitCode, 6, status);
                result = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(6), evidence,
                        error("REG_LOST", ErrorCategory.EXECUTION_FAILED, reason, false), warnings, durationMs);
                break;
            case "STOP_FAILED":
                requireHelperExit(attempted, exitCode, 8, status);
                result = OperationResult.terminal(OperationState.FAILED, true, Integer.valueOf(8), evidence,
                        error("STOP_FAILED", ErrorCategory.EXECUTION_FAILED, reason, false), warnings, durationMs);
                break;
            case "EXEC_FAILED":
                requireRejected(attempted, exitCode, timedOut, status);
                result = OperationResult.terminal(OperationState.FAILED, false, null, EvidenceLevel.NONE,
                        error("EXEC_FAILED", ErrorCategory.EXECUTION_FAILED, reason, false), warnings, durationMs);
                break;
            case "INTERRUPTED":
                if (attempted) {
                    require(exitCode == -1 || exitCode == 7, "attempted INTERRUPTED 的退出码只能为 -1 或 7");
                    result = OperationResult.terminal(OperationState.CANCELLED, true, mappedExit(true, exitCode), evidence,
                            error("INTERRUPTED", ErrorCategory.INTERRUPTED, reason, false), warnings, durationMs);
                } else {
                    requireRejected(attempted, exitCode, timedOut, status);
                    result = OperationResult.terminal(OperationState.CANCELLED, false, null, EvidenceLevel.NONE,
                            error("INTERRUPTED", ErrorCategory.INTERRUPTED, reason, false), warnings, durationMs);
                }
                break;
            case "UNKNOWN":
                require(attempted, "UNKNOWN 必须 attempted=true（未尝试的未知由 INTERNAL/拒绝状态表达）");
                require(exitCode != 0, "UNKNOWN 不可能是退出码 0");
                result = OperationResult.terminal(OperationState.UNKNOWN, true, mappedExit(true, exitCode), evidence,
                        error("UNKNOWN", ErrorCategory.UNKNOWN, reason, false), warnings, durationMs);
                break;
            case "INTERNAL":
                // Native2JobManager 对 guard 异常等生成的 synthetic INTERNAL：结果不确定，必须保留 UNKNOWN，不能当普通失败或成功。
                requireRejected(attempted, exitCode, timedOut, status);
                result = OperationResult.terminal(OperationState.UNKNOWN, false, null, EvidenceLevel.NONE,
                        error("INTERNAL", ErrorCategory.INTERNAL, reason, false), warnings, durationMs);
                break;
            default:
                throw new IllegalArgumentException("未知旧 status: " + status);
        }
        String summary = reason == null || reason.trim().isEmpty()
                ? (result.error == null ? "" : result.error.message) : reason;
        result = result.withDiagnostics(summary, logTail);
        // 安全断言：旧 deliveredKnown 永远不能把新模型升级为送达；PROVIDER_REPORTED 及以下均应为 false。
        if (result.deliveredKnown()) {
            throw new IllegalStateException("legacy mapper 不应产生 deliveredKnown=true");
        }
        return result;
    }

    /** 映射 Native2JobManager.Snapshot：pending/running 保留非终态，terminal 复用严格字段映射。 */
    public static OperationResult fromSnapshot(Native2JobManager.Snapshot s) {
        if (s == null) throw new IllegalArgumentException("Snapshot 不能为空");
        return fromSnapshotFields(s.state, s.status, s.attempted, s.exitCode, s.timedOut,
                s.deliveredKnown, s.reason, s.logTail, s.warnings, s.durationMs);
    }

    /** Snapshot 纯字段入口；pending/running 只依赖 state/attempted，终态规则与 Guard.Result 相同。 */
    public static OperationResult fromSnapshotFields(String state, String status, boolean attempted, int exitCode,
                                                     boolean timedOut, boolean legacyDeliveredKnown,
                                                     String reason, String logTail, List<String> warnings,
                                                     long durationMs) {
        if (state == null) throw new IllegalArgumentException("Snapshot state 不能为空");
        switch (state) {
            case "pending":
                require(!attempted, "pending 快照 attempted 必须为 false");
                return OperationResult.pending();
            case "running":
                return OperationResult.running(attempted);
            case "terminal":
                if (status == null) throw new IllegalArgumentException("terminal 快照缺少旧 status");
                return fromGuardFields(status, exitCode, attempted, timedOut, legacyDeliveredKnown,
                        reason, logTail, warnings, durationMs);
            default:
                throw new IllegalArgumentException("未知 Snapshot state: " + state);
        }
    }

    /**
     * 反向兼容视图：为仍未迁移的旧 HTTP 快照恢复旧 status 字面量。
     * 非终态返回 null；COMPLETED→OK；其余终态的错误码按本 mapper 契约即旧 status（如 TIMEOUT/REG_TIMEOUT/
     * ROUTE_NOT_READY/INTERNAL/INTERRUPTED 等）。这不是新领域接口的一部分，仅用于过渡快照。
     */
    public static String toLegacyStatus(OperationResult r) {
        if (r == null) throw new IllegalArgumentException("result 不能为空");
        if (r.state == OperationState.PENDING || r.state == OperationState.RUNNING) return null;
        if (r.state == OperationState.COMPLETED) return "OK";
        if (r.error == null) throw new IllegalArgumentException("非 COMPLETED 终态缺少 error，无法恢复旧 status");
        return r.error.code;
    }

    /** 恢复旧模型的无有效退出码哨兵 -1（新模型用 null 表示未知）。 */
    public static int toLegacyExitCode(OperationResult r) {
        if (r == null) throw new IllegalArgumentException("result 不能为空");
        return r.exitCode == null ? -1 : r.exitCode.intValue();
    }

    private static OperationResult requireRejected(boolean attempted, int exitCode, boolean timedOut, String status) {
        require(!attempted, status + " 作为未尝试拒绝时 attempted 必须为 false");
        require(exitCode == -1, status + " 作为未尝试拒绝时退出码必须为 -1");
        require(!timedOut, status + " 未尝试拒绝不能 timedOut=true");
        return null;
    }

    private static void requireHelperExit(boolean attempted, int exitCode, int expected, String status) {
        require(attempted, status + " 必须 attempted=true");
        require(exitCode == expected, status + " 的 helper 退出码必须为 " + expected);
    }

    private static Integer mappedExit(boolean attempted, int legacyExitCode) {
        // 旧模型用 -1 表示无有效退出码；新模型用 null 表达，避免伪造负退出码。
        return attempted && legacyExitCode >= 0 ? Integer.valueOf(legacyExitCode) : null;
    }

    private static EvidenceLevel evidenceFor(boolean attempted, int legacyExitCode, String logTail) {
        if (!attempted) return EvidenceLevel.NONE;
        // 实际退出码或任何非空 logTail 仅是 Provider/helper 自报，不足以证明独立生命周期或送达。
        boolean hasExit = legacyExitCode >= 0;
        boolean hasLog = logTail != null && !logTail.isEmpty();
        return hasExit || hasLog ? EvidenceLevel.PROVIDER_REPORTED : EvidenceLevel.NONE;
    }

    private static OperationError error(String code, ErrorCategory category, String reason, boolean retryable) {
        String msg = reason == null || reason.trim().isEmpty() ? code : reason;
        return new OperationError(code, category, msg, retryable);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
