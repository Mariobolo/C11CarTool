package com.c11.cartool.nativepublish.evidence;

import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationResult;

import java.util.List;

/**
 * 证据投影（ADR-008）：将 backend 自报与显式独立观测合并为受校验的证据等级。
 * - backend 自带 evidence 最多信任到 PROVIDER_REPORTED，且仅 attempted=true；
 * - PEER/EFFECT 观测只在 COMPLETED 生效；非 COMPLETED 只接受生命周期观测；
 * - 未尝试/非终态不因观测升级；其余结果字段原样保留，纯函数不改入参。
 */
public final class EvidenceProjector {
    private EvidenceProjector() { }

    public static OperationResult project(OperationResult source, List<EvidenceObservation> observations) {
        if (source == null) throw new IllegalArgumentException("source 不能为空");
        if (observations == null) throw new IllegalArgumentException("observations 不能为空");
        for (EvidenceObservation o : observations) {
            if (o == null) throw new IllegalArgumentException("observations 不能包含 null");
        }
        if (!source.state.isTerminal()) return source;

        EvidenceLevel trusted = source.attempted ? cap(source.evidence, EvidenceLevel.PROVIDER_REPORTED)
                : EvidenceLevel.NONE;
        EvidenceLevel observed = EvidenceLevel.NONE;
        if (source.attempted) {
            for (EvidenceObservation o : observations) {
                EvidenceLevel lv = o.kind.level();
                if (lv.atLeast(EvidenceLevel.PEER_OBSERVED) && source.state != com.c11.cartool.nativepublish.OperationState.COMPLETED) {
                    continue; // 非 COMPLETED 不接受 peer/effect 升级
                }
                observed = max(observed, lv);
            }
        }
        EvidenceLevel finalLevel = max(trusted, observed);
        if (finalLevel == source.evidence) return source;
        return OperationResult.terminal(source.state, source.attempted, source.exitCode, finalLevel,
                source.error, source.warnings, source.durationMs, source.summary, source.logTail);
    }

    private static EvidenceLevel cap(EvidenceLevel level, EvidenceLevel cap) {
        return level.atLeast(cap) ? cap : level;
    }

    private static EvidenceLevel max(EvidenceLevel a, EvidenceLevel b) {
        return a.atLeast(b) ? a : b;
    }
}
