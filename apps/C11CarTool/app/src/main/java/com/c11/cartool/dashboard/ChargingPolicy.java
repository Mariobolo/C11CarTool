package com.c11.cartool.dashboard;

/**
 * 外部充电判定（纯 Java，可离线测试）。
 *
 * <p>2026-12-31 08:49 实车充电取证：`3102 chargerStatusRaw=1`、`9135 chargingGunLockRaw=1`、
 * `18100 obcWorkStatusRaw=2`、`18116 obcCcConnectRaw=1`、`3158 remainChargeTimeRaw=390`、
 * `5100 dcdcWorkStatusRaw=1`，电池电流约 -18A、功率约 -6kW、SoE 持续上升；
 * 但 `3154 chargerAcInputRaw=0`、`3155 chargerDcInputRaw=0`。旧条件硬要求 AC 或 DC 输入为 1，
 * 因此真实充电时 `extCharging` 仍为 false，既不切充电特效，也不屏蔽充电工况的回收/故障灯位。</p>
 *
 * <p>新规则：充电状态必须为 1，并且至少有下面一项外部充电连接/充电机证据：
 * AC 输入=1、DC 输入=1、充电枪锁=1、CC 连接=1、OBC 工作状态&gt;0、剩余充电时间&gt;0。
 * 只有状态位 1 而没有任何连接/充电机证据时不判充电，避免把未知状态误当插枪。</p>
 */
final class ChargingPolicy {
    private ChargingPolicy() { }

    private static int intVal(Object o, int def) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return def;
            return (int) Math.round(d);
        }
        if (o instanceof String) {
            try { return (int) Math.round(Double.parseDouble(((String) o).trim())); }
            catch (Throwable t) { return def; }
        }
        return def;
    }

    static boolean isExternalCharging(Object chargerStatusRaw, Object acInputRaw, Object dcInputRaw,
                                      Object gunLockRaw, Object obcWorkStatusRaw, Object ccConnectRaw,
                                      Object remainChargeTimeRaw) {
        if (intVal(chargerStatusRaw, -1) != 1) return false;
        return intVal(acInputRaw, 0) == 1
                || intVal(dcInputRaw, 0) == 1
                || intVal(gunLockRaw, 0) == 1
                || intVal(ccConnectRaw, 0) == 1
                || intVal(obcWorkStatusRaw, 0) > 0
                || intVal(remainChargeTimeRaw, 0) > 0;
    }
}
