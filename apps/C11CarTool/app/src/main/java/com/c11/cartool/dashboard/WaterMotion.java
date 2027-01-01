package com.c11.cartool.dashboard;

/**
 * 水箱表层流场：视觉近似，不是液位/姿态传感器或车辆物理模型。
 * 驻车/匀速时由多频伪随机分量做轻微流动与摇晃（不是单一正弦，观感更自然）；
 * 转向的倾角建立横向流，带阻尼的二阶响应保留短时余流。
 * 急刹车/急减速时注入一次欠阻尼横向振子，作为窄水槽低阶驻波的模态振幅，使水面波形峰谷明显起伏约 2~3 秒后衰减；
 * 转向只控制水面的平均倾斜/流向，驻波涌动始终叠加在波面上，不再要求方向盘回零、也不与转向倾角抢限幅。
 * 0.10.33：日常轻摇/轻流幅度减半，刹车涌动增强；0.10.35：涌动改为波形模态（驻波峰谷），与转向倾角解耦。
 * 波峰、波带都随同一个位移场前进，持续转弯时整片流向低侧。
 * 纯 Java，时间步长和方向可离线复现；不使用 Math.random，便于回放/测试。
 */
final class WaterMotion {
    static final double FLOW_GAIN_PX_S = 300.0;
    /** 平时轻微流动/摇晃的基准幅度（兼容旧名）；实际由 idleTravelPx 多频叠加。 */
    static final double IDLE_SLOSH_PX = 42.0;
    static final double IDLE_RATE_RAD_S = 1.05;
    static final double MAX_TILT_DEG = 46.0;
    /** 满偏（±46°）时水面在屏幕左右边缘相对中心的升降像素；0.10.36 由 96 增至 120，中央水位不变。 */
    static final double BANK_EDGE_PX = 120.0;
    /** 转向满偏 + 平时轻摇 + 减速涌动叠加后的视觉倾角上限倍数。 */
    static final double MAX_BANK_SCALE = 1.25;
    private static final double STIFFNESS = 120.0;
    private static final double DAMPING = 14.0;
    private static final double MAX_STEP_MS = 80.0;

    // 急减速涌动：欠阻尼横向振子（约 1.5s 周期、2~3s 衰减），只做视觉，不参与任何控制。
    // 0.10.33：刹车脉冲增强（日常轻摇减半后，刹车要明显“剧烈晃动一下”）。
    static final double SURGE_IMPULSE_PX_S = 1100.0;
    private static final double SURGE_K = 17.55;
    private static final double SURGE_D = 1.55;
    private static final double SURGE_MAX_POS_PX = 280.0;
    private static final double SURGE_MAX_VEL_PX_S = 1600.0;
    private static final double SURGE_COOLDOWN_MS = 2000.0;
    private static final double SURGE_LOOKBACK_MS = 800.0;
    private static final int HIST_CAP = 24;
    private static final double STALE_RECORD_MS = 150.0;
    // 0.10.35：窄水槽低阶驻波（简化浅水模态模型，不跑 FFT/网格/粒子；每个采样点只多 2 次 sin）。
    // 矩形水槽浅水驻波 η_n(x,t) ∝ sin(nπx/L)·cos(ω_n t+φ_n)，这里只取 n=1,2 两个最低阶模态；
    // 刹车涌动振子只改变这两个模态的振幅，转向的 mean tilt/flow 单独线性叠加。
    static final double SLOSH_OMEGA1 = 1.25;   // rad/s，模态 n=1 的慢相位（日常峰谷缓慢移动）
    static final double SLOSH_OMEGA2 = 2.35;   // rad/s，模态 n=2（两峰两谷，略去高次模态）
    static final double SLOSH_BASE1_PX = 6.5;  // 日常 n=1 驻波振幅
    static final double SLOSH_BASE2_PX = 3.0;  // 日常 n=2 驻波振幅
    static final double SURGE_WAVE_GAIN1 = 0.30; // 涌动振子位移 → n=1 驻波振幅
    static final double SURGE_WAVE_GAIN2 = 0.16; // 涌动振子位移 → n=2 驻波振幅

    private double current;
    private double velocity;
    private double flowTravel;
    private double elapsedMs;
    private double surgePos;
    private double surgeVel;
    private double surgeCooldownMs;
    /** 制动灯持续亮起期间只允许一次涌动脉冲，松开制动后重新武装。 */
    private boolean brakePulseLatch;
    private int surgeCount;
    private final double[] histT = new double[HIST_CAP];
    private final double[] histV = new double[HIST_CAP];
    private int histNext;
    private int histCount;
    private double lastRecT = Double.NaN;
    private double lastRecSpeed = Double.NaN;

    /** 兼容旧调用：不提供车速时只更新转向与日常流动。 */
    void step(double dtMs, double tiltDeg) {
        step(dtMs, tiltDeg, Double.NaN, false, 0.0);
    }

    /**
     * @param dtMs 距上帧的毫秒数；dtMs=0不推进，超长停顿截到80ms，负值不倒退
     * @param tiltDeg 转向目标倾角（经主题 anim 平滑后的视觉角度）
     * @param speedKmh 只读车速（km/h）；缺失/无效传 NaN 或负数
     * @param braking 制动灯是否点亮（仅辅助触发，不替代减速度判断）
     * @param powerKw 车辆功率（kW，负值为回馈/充电）；强回馈时辅助触发
     */
    void step(double dtMs, double tiltDeg, double speedKmh, boolean braking, double powerKw) {
        double dt = Math.max(0.0, Math.min(MAX_STEP_MS, dtMs)) / 1000.0;
        double target = Math.max(-1.0, Math.min(1.0, tiltDeg / MAX_TILT_DEG));
        if (dt > 0.0) {
            double accel = (target - current) * STIFFNESS - velocity * DAMPING;
            velocity += accel * dt;
            current += velocity * dt;
            flowTravel += current * FLOW_GAIN_PX_S * dt;
            elapsedMs += dt * 1000.0;

            if (surgeCooldownMs > 0.0) surgeCooldownMs = Math.max(0.0, surgeCooldownMs - dt * 1000.0);
            if (surgePos != 0.0 || surgeVel != 0.0) {
                double sa = -SURGE_K * surgePos - SURGE_D * surgeVel;
                surgeVel += sa * dt;
                surgePos += surgeVel * dt;
                if (Math.abs(surgePos) < 0.15 && Math.abs(surgeVel) < 0.5) {
                    surgePos = 0.0;
                    surgeVel = 0.0;
                }
                surgePos = Math.max(-SURGE_MAX_POS_PX, Math.min(SURGE_MAX_POS_PX, surgePos));
                surgeVel = Math.max(-SURGE_MAX_VEL_PX_S, Math.min(SURGE_MAX_VEL_PX_S, surgeVel));
            }
            observeBraking(speedKmh, braking, powerKw);
        }
    }

    /**
     * 用最近 0.8s 的车速滑窗估计减速度，只有“明显变慢”才注入涌动：
     * 硬减速(≥8km/h/s 且掉速≥3km/h)；制动灯亮且减速(≥4km/h/s 且掉速≥1.5km/h)；或强回馈(≤-22kW)且掉速≥2km/h。
     * 只在速度至少 10km/h 时才触发，避免驻车/挪车误动。
     */
    private void observeBraking(double speedKmh, boolean braking, double powerKw) {
        if (Double.isNaN(speedKmh) || speedKmh < 0.0) return;
        boolean changed = Double.isNaN(lastRecSpeed) || Math.abs(speedKmh - lastRecSpeed) >= 0.2;
        boolean stale = Double.isNaN(lastRecT) || elapsedMs - lastRecT >= STALE_RECORD_MS;
        if (changed || stale) {
            histT[histNext] = elapsedMs;
            histV[histNext] = speedKmh;
            histNext = (histNext + 1) % HIST_CAP;
            if (histCount < HIST_CAP) histCount++;
            lastRecT = elapsedMs;
            lastRecSpeed = speedKmh;
        }
        if (!braking) brakePulseLatch = false;
        if (speedKmh < 10.0 || surgeCooldownMs > 0.0 || (braking && brakePulseLatch)) return;
        double maxV = -1.0;
        double maxT = elapsedMs;
        for (int i = 0; i < histCount; i++) {
            int j = (histNext - 1 - i + HIST_CAP) % HIST_CAP;
            if (elapsedMs - histT[j] > SURGE_LOOKBACK_MS) continue;
            if (histV[j] > maxV) {
                maxV = histV[j];
                maxT = histT[j];
            }
        }
        double spanMs = elapsedMs - maxT;
        double drop = maxV - speedKmh;
        if (maxV < 0.0 || spanMs < 150.0 || drop < 1.0) return;
        double decel = drop / (spanMs / 1000.0);
        boolean hardDecel = decel >= 8.0 && drop >= 3.0;
        boolean brakeAssist = braking && decel >= 2.0 && drop >= 1.0;
        boolean regenAssist = powerKw <= -22.0 && drop >= 2.0;
        if (!(hardDecel || brakeAssist || regenAssist)) return;
        double brakeStrength = brakeAssist ? Math.max(0.75, decel / 10.0) : 0.0;
        double strength = Math.max(0.3, Math.min(1.0,
                Math.max(decel / 18.0, Math.max(brakeStrength, powerKw <= -22.0 ? (-powerKw) / 45.0 : 0.0))));
        double sign = hash(elapsedMs * 0.001 + 3.7) < 0.5 ? -1.0 : 1.0;
        surgeVel += sign * SURGE_IMPULSE_PX_S * strength;
        surgeCooldownMs = SURGE_COOLDOWN_MS;
        surgeCount++;
        if (braking) brakePulseLatch = true;
    }

    private static double hash(double n) {
        return Math.abs(Math.sin(n * 127.1 + 311.7) * 43758.5453) % 1.0;
    }

    /** 归一化转向流速：正=向右（低侧），负=向左（低侧）；包含回正时的短暂余流。 */
    double current() { return current; }

    /** 表层水平位移（正=向右）：转向余流 + 多频日常流动；涌动只作用于波形模态，不再整体平移。 */
    double travelPx() { return flowTravel + idleTravelPx(elapsedMs); }

    /** 转向造成的净位移，不含日常流动和减速涌动。 */
    double flowTravelPx() { return flowTravel; }

    /** 水面已走的动画时间；暂停或帧间隔为零时不推进。 */
    double elapsedMs() { return elapsedMs; }

    /** 急减速涌动当前横向位移（像素），供调试/离线测试。 */
    double surgePx() { return surgePos; }

    /** 本实例累计触发的涌动脉冲次数（调试/离线测试）。 */
    int surgeCount() { return surgeCount; }

    /**
     * 经弹簧平滑后的视觉平均倾斜角（度）：正=右转→右侧水位更低（屏幕 y 更大）、左侧更高；负相反。
     * 只包含转向倾角与平时轻微摇摆；涌动改为波面驻波峰谷，不占整体倾角、不与转向抢限幅。
     */
    double bankDeg() {
        return current * MAX_TILT_DEG + idleRockDeg(elapsedMs);
    }

    /**
     * 平时轻微流动：五个不可通约的低频正弦叠加（0.21~2.31 rad/s），避免单一正弦的机械感；
     * 位移是波形的水平平移量，0.10.33 起幅度减半：典型约 ±20px、最大约 ±31px，纯视觉、可复现。
     */
    static double idleTravelPx(double elapsedMs) {
        double t = elapsedMs / 1000.0;
        return 13.0 * Math.sin(t * 0.83 + 0.4)
                + 6.0 * Math.sin(t * 1.47 + 2.1)
                + 2.5 * Math.sin(t * 2.31 + 4.4)
                + 9.0 * Math.sin(t * 0.21 + 1.7)
                + 3.5 * Math.sin(t * 0.37 + 5.0);
    }

    /** 平时轻微摇晃：三个低频分量叠加，0.10.33 起幅度减半，视觉倾角约 ±0.6°（最大约 ±1.1°）。 */
    static double idleRockDeg(double elapsedMs) {
        double t = elapsedMs / 1000.0;
        return 0.625 * Math.sin(t * 0.61 + 0.7)
                + 0.375 * Math.sin(t * 1.13 + 3.1)
                + 0.175 * Math.sin(t * 1.97 + 5.0);
    }

    /** 主水线高度（无涌动、t=0）；兼容纯波形几何测试。 */
    static double surfaceY(double x, double levelY, double travelPx) {
        return surfaceY(x, levelY, travelPx, 0.0);
    }

    /** 带转向倾角的水面高度（无涌动、t=0）；兼容既有水场几何测试。 */
    static double surfaceY(double x, double levelY, double travelPx, double tiltDeg) {
        return surfaceY(x, levelY, travelPx, tiltDeg, 0.0, 0.0);
    }

    /**
     * 完整水线：平均水位 + 转向倾斜（mean slope）+ 两阶驻波（n=1,2）+ 小幅行波。
     *
     * <p>窄槽驻波模型：η(x,t)=Σ A_n(t)·sin(nπx/L+φ_n(t))；只用 n=1,2，A_n 由日常基准 +
     * 涌动振子位移 × 增益得到。刹车时 A_1/A_2 增大形成明显峰谷，振子衰减后回到日常轻微起伏；
     * 转向只改变 Mean slope（tiltDeg）与 travelPx，不再阻止/削弱驻波涌动。</p>
     */
    static double surfaceY(double x, double levelY, double travelPx, double tiltDeg, double elapsedMs, double surgePx) {
        double u = x - travelPx;
        double t = elapsedMs / 1000.0;
        double k1 = Math.PI / WaterLayout.WIDTH;
        double k2 = 2.0 * k1;
        double amp1 = SLOSH_BASE1_PX + surgePx * SURGE_WAVE_GAIN1;
        double amp2 = SLOSH_BASE2_PX + surgePx * SURGE_WAVE_GAIN2;
        return levelY + bankOffsetPx(x, tiltDeg)
                + 2.4 * Math.sin(u * 0.0108 + 0.2)
                + 1.3 * Math.sin(u * 0.0191 + 1.8)
                + amp1 * Math.sin(k1 * x + t * SLOSH_OMEGA1 + 0.6)
                + amp2 * Math.sin(k2 * x + t * SLOSH_OMEGA2 + 2.0);
    }

    /** 倾斜引起的水位偏移（屏幕 y 增量）：中心为 0，正倾斜右缘为正（更低），负倾斜左缘为正（更低）。 */
    static double bankOffsetPx(double x, double tiltDeg) {
        if (Double.isNaN(tiltDeg) || Double.isInfinite(tiltDeg)) tiltDeg = 0.0;
        if (Double.isNaN(x) || Double.isInfinite(x)) return 0.0;
        double t = Math.max(-MAX_BANK_SCALE, Math.min(MAX_BANK_SCALE, tiltDeg / MAX_TILT_DEG));
        double nx = (x - WaterLayout.WIDTH * 0.5) / (WaterLayout.WIDTH * 0.5); // -1..1（越界线性外推，调用方只画屏内）
        return t * BANK_EDGE_PX * nx;
    }

    /** 水下第 layer(0..1) 两条折光带；各层同向、不等速，形成柔和层间错动。越界索引收敛到有效层。 */
    static double innerY(double x, double levelY, double travelPx, int layer) {
        layer = layer < 0 ? 0 : Math.min(1, layer);
        final double[] depths = {22.0, 58.0};
        final double[] follow = {1.08, 0.92};
        final double[] freq = {0.0115, 0.0180};
        final double[] amp = {4.2, 4.8};
        final double[] phase = {0.3, 1.7};
        double u = x - travelPx * follow[layer];
        return levelY + depths[layer]
                + amp[layer] * Math.sin(u * freq[layer] + phase[layer])
                + amp[layer] * 0.22 * Math.sin(u * 0.0052 + phase[layer] * 1.3);
    }
}
