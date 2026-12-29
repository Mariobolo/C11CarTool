'use strict';
/*
 * C11Suite 驾驶动效演示台 · 纯本地模拟状态与时间线
 * 所有车辆数值、灯光/锁/车门/告警均是作品内虚构数据，只驻留内存；不读取传感器、不调用车控。
 * 设计要诀：唯一派生 normalize(v)；人工修改停在 manual，播放/章节/拖动回到 timeline，不会被后台覆写。
 */
(function (root) {
  function clone(o) { return JSON.parse(JSON.stringify(o)); }
  function clamp(v, a, b) { return Math.max(a, Math.min(b, v)); }
  function lerp(a, b, u) { return a + (b - a) * u; }
  function ease(u) { return u * u * (3 - 2 * u); }
  function round1(v) { return Math.round(v * 10) / 10; }
  function round2(v) { return Math.round(v * 100) / 100; }

  // 旧预览台的默认读数 + 原生 DashboardFx 追加的两个输入。
  function baseState() {
    return {
      vehicle: {
        speedKmh: 72, speedText: '72', speedText1: '72.0', gearText: 'D', rawGear: 3, isReady: true,
        socPercent: 68, socValue: 68, chargeSocPct: 68, batterySoeRaw: 68, rangeText: '386', powerValue: 18.6,
        extCharging: false, throttleFxPct: 23, throttleText: '23%',
        battVoltV: 372.4, battCurrAbsA: 49.8, outsideTempC: 18, outsideTempText: '18.0°C', insideTempC: 24, insideTempText: '24.0°C',
        odoText: '33051', ptcTempText: '35°C', brakeLampText: '关', adasAebModeText: '6', adasLkaModeText: '1', lockText: '已锁', faultCount: 0,
        tireFlKpaText: '222', tireFrKpaText: '222', tireRlKpaText: '214', tireRrKpaText: '225',
        tireFlTempText: '6°C', tireFrTempText: '6°C', tireRlTempText: '8°C', tireRrTempText: '7°C',
        tireFlSummary: '左前 222kPa · 6°C', tireFrSummary: '右前 222kPa · 6°C', tireRlSummary: '左后 214kPa · 8°C', tireRrSummary: '右后 225kPa · 7°C',
        leftTurnOn: false, rightTurnOn: false, hazardOn: false, turnBlinkOn: true, uiPulseOn: true,
        chargerStatusRaw: 0, chargerDcInputRaw: 0, chargerAcInputRaw: 0, steeringAngle: 0, locked: true, lockText: '已锁', anyDoorOpen: false
      },
      sys: { timeHHmm: '21:48', dateYmd: '2026-12-24', weekdayText: '周四', darkMode: true },
      param: {}
    };
  }

  /** 唯一状态派生入口。任何人工编辑、预设、时间线采样最后都经过这里。 */
  function normalize(state, clockMillis) {
    const v = state.vehicle;
    v.speedKmh = clamp(Number.isFinite(+v.speedKmh) ? +v.speedKmh : 0, 0, 240);
    v.powerValue = clamp(Number.isFinite(+v.powerValue) ? +v.powerValue : 0, -60, 100);
    v.throttleFxPct = clamp(Number.isFinite(+v.throttleFxPct) ? +v.throttleFxPct : 0, 0, 100);
    v.socPercent = clamp(Number.isFinite(+v.socPercent) ? +v.socPercent : 0, 0, 100);
    v.outsideTempC = clamp(Number.isFinite(+v.outsideTempC) ? +v.outsideTempC : 0, -30, 60);
    v.steeringAngle = clamp(Number.isFinite(+v.steeringAngle) ? +v.steeringAngle : 0, -540, 540);
    v.faultCount = clamp(Math.round(+v.faultCount || 0), 0, 99);
    // 驱动层所有字段先归一到已知类型，避免 NaN/undefined 漏进仅绑定驱动层的 UI。
    v.gearText = ['P', 'R', 'N', 'D'].includes(v.gearText) ? v.gearText : 'P';
    v.extCharging = !!v.extCharging;
    v.brakeLampText = v.brakeLampText === '开' ? '开' : '关';
    if (v.extCharging) {
      // 演示模型中充电为驻车独占；FX 不再叠加驾驶通道。
      v.gearText = 'P'; v.speedKmh = 0; v.throttleFxPct = 0; v.steeringAngle = 0;
      v.leftTurnOn = false; v.rightTurnOn = false; v.hazardOn = false; v.brakeLampText = '关'; v.isReady = true;
      v.powerValue = round2(v.powerValue);
    } else if (v.gearText === 'P' || v.gearText === 'N') {
      v.speedKmh = 0; v.powerValue = 0; v.throttleFxPct = 0;
    } else {
      v.powerValue = round2(v.powerValue);
    }
    v.leftTurnOn = !!v.leftTurnOn; v.rightTurnOn = !!v.rightTurnOn; v.hazardOn = !!v.hazardOn;
    v.locked = !!v.locked; v.lockText = v.locked ? '已锁' : '未锁';
    v.anyDoorOpen = !!v.anyDoorOpen; v.isReady = !!v.isReady;
    v.brakeLampText = v.brakeLampText === '开' ? '开' : '关';
    v.rawGear = ({ P: 1, R: 2, N: 0, D: 3 })[v.gearText];
    v.speedText = String(Math.round(v.speedKmh)); v.speedText1 = v.speedKmh.toFixed(1);
    v.throttleText = Math.round(v.throttleFxPct) + '%';
    v.socValue = v.socPercent; v.chargeSocPct = v.socPercent; v.batterySoeRaw = v.socPercent;
    v.rangeText = String(Math.max(0, Math.round(v.socPercent * 5.7)));
    v.battVoltV = round1(clamp(398 - v.powerValue * 0.55, 280, 420));
    v.battCurrAbsA = round1(Math.abs(v.powerValue * 1000 / v.battVoltV));
    v.outsideTempText = round1(v.outsideTempC).toFixed(1) + '°C';
    v.insideTempC = round1(v.outsideTempC + 6); v.insideTempText = v.insideTempC.toFixed(1) + '°C';
    v.ptcTempText = v.extCharging ? '46°C' : '35°C';
    v.chargerStatusRaw = v.extCharging ? 1 : 0; v.chargerDcInputRaw = v.extCharging ? 1 : 0; v.chargerAcInputRaw = 0;
    const ms = clockMillis == null ? null : clockMillis;
    if (ms != null) {
      if (ms === true) { v.turnBlinkOn = true; v.uiPulseOn = true; }
      else { v.turnBlinkOn = Math.floor(ms / 380) % 2 === 0; v.uiPulseOn = Math.floor(ms / 700) % 2 === 0; }
    }
    return state;
  }

  // 八个短章节，总计 41.5 秒。数值是演示剧本的平滑关键帧，不是实车标定或动力学模型。
  const CHAPTERS = [
    { id: 'park', num: '01', name: '驻车待机', start: 0, duration: 4,
      desc: '车辆静止在 P 挡，转向回正。未进入油门、射线、回收或充电通道，观察不带 FX 的底图。' },
    { id: 'launch', num: '02', name: '城市起步', start: 4, duration: 5,
      desc: 'D 挡轻踩油门：蓝白能量弧随油门升起；功率越过 15 kW 后橙弧按 pInt 渐入，速度越过 4 km/h 时透视射线出现。' },
    { id: 'left', num: '03', name: '左转回正', start: 9, duration: 4.5,
      desc: '正角表示左转（离线符号约定，待实车核对）：方向盘逆时针、前轮左偏；左转灯随统一模拟时钟的 380 ms 相位闪亮。' },
    { id: 'right', num: '04', name: '右转加速', start: 13.5, duration: 4.5,
      desc: '负角表示右转（离线符号约定，待实车核对）：方向盘顺时针、前轮右偏；右转灯闪烁，转向回正后继续加速，橙弧随功率渐强。' },
    { id: 'accel', num: '05', name: '高功率加速', start: 18, duration: 6,
      desc: '油门与功率攀升：蓝弧变高，功率超过 30 kW 后橙弧达满透明度；20 条速度射线朝视点收束。' },
    { id: 'cruise', num: '06', name: '巡航至滑行', start: 24, duration: 4.5,
      desc: '功率与油门逐步回落：橙弧先退、蓝弧渐隐；速度仍高于阈值时，仅保留速度透视射线与高速读数。' },
    { id: 'regen', num: '07', name: '动能回收', start: 28.5, duration: 6,
      desc: '松油门后功率转负：绿色底雾、回升雨珠与车侧回收箭头出现；剧本后半点亮刹车灯。灯光字段为模拟剧情。' },
    { id: 'charge', num: '08', name: '驻车充电', start: 34.5, duration: 7,
      desc: '充电状态独占 FX：驾驶弧线、射线和回收雨全部停用；蓄能池随 SOC 变宽，32 颗雨滴从右向左汇入右边界。' }
  ];
  const TOTAL = 41.5;

  /** 关键帧平滑插值；k 是 [[localSeconds, value], ...]，每段用 cubic smoothstep。 */
  function keys(k, t) {
    if (t <= k[0][0]) return k[0][1];
    for (let i = 1; i < k.length; i++) {
      if (t <= k[i][0]) { const u = (t - k[i - 1][0]) / (k[i][0] - k[i - 1][0]); return lerp(k[i - 1][1], k[i][1], ease(u)); }
    }
    return k[k.length - 1][1];
  }

  const SCRIPTS = {
    park: t => ({ speed: 0, power: 0, thr: 0, soc: 78, steer: 0, gear: 'P', charge: false, ready: true, brake: false, left: false, right: false, hazard: false, fault: 0 }),
    launch: t => {
      const tt = Math.max(0, t); // 从 0 起步，末帧恰好抵达左转章节的起始读数，避免章边界跳变。
      return {
        speed: keys([[0, 0], [.55, 4.8], [1.6, 17.5], [2.8, 31], [4.1, 42.5], [4.65, 44], [5, 46.5]], tt),
        power: keys([[0, 0], [.55, 3.4], [1.5, 9.8], [2.8, 13.8], [3.9, 15.4], [4.35, 16.4], [4.8, 15.2], [5, 14.8]], tt),
        thr: keys([[0, 0], [.5, 6], [1.4, 16.5], [2.8, 19.8], [4, 21.2], [4.5, 23], [5, 22.4]], tt), soc: 78 - t * .018, steer: keys([[0, 0], [2.9, 0], [3.8, 14], [5, 14]], tt), gear: 'D', charge: false, ready: true, brake: false, left: false, right: false, hazard: false, fault: 0
      };
    },
    left: t => ({
      speed: keys([[0, 46.5], [1.2, 43.5], [2.3, 40.2], [3.4, 38.5], [4.5, 42.4]], t),
      power: keys([[0, 14.8], [.6, 12.8], [1.5, 12.4], [2.2, 14.8], [2.9, 17.2], [3.6, 16.1], [4.5, 16.4]], t),
      thr: keys([[0, 22.4], [1.4, 17.6], [2.4, 20.5], [3.1, 24.5], [4.5, 23.2]], t),
      soc: 78 - .09 - t * .019, steer: keys([[0, 14], [.35, 0], [.62, 28], [1.69, 426], [2.43, 430], [3.36, 0], [4.5, 0]], t),
      gear: 'D', charge: false, ready: true, brake: false, left: t >= .35 && t <= 3.42, right: false, hazard: false, fault: 0
    }),
    right: t => ({
      speed: keys([[0, 42.4], [1.2, 45.1], [2.9, 49.2], [4.5, 54.8]], t),
      power: keys([[0, 16.4], [.8, 18.8], [1.6, 21.8], [2.35, 23.5], [3.1, 19.2], [4.5, 22.6]], t),
      thr: keys([[0, 23.2], [1.05, 26.2], [2.35, 30.5], [4.5, 27.5]], t),
      soc: 78 - .175 - t * .019, steer: keys([[0, 0], [.35, 0], [.64, -32], [1.58, -454], [2.42, -460], [3.35, 0], [4.5, 0]], t),
      gear: 'D', charge: false, ready: true, brake: false, left: false, right: t >= .3 && t <= 3.38, hazard: false, fault: 0
    }),
    accel: t => ({
      speed: keys([[0, 54.8], [1, 76.5], [2, 96.4], [3.2, 112.2], [4.5, 120.1], [6, 124.3]], t),
      power: keys([[0, 22.6], [.65, 31.8], [1.6, 39.4], [3.2, 42], [4.25, 36.5], [6, 32.8]], t),
      thr: keys([[0, 27.5], [.7, 44], [1.8, 68], [3.2, 76], [4.25, 59], [6, 46]], t),
      soc: 78 - .26 - t * .028, steer: 0, gear: 'D', charge: false, ready: true, brake: false, left: false, right: false, hazard: false, fault: 0
    }),
    cruise: t => ({
      speed: keys([[0, 124.3], [1.2, 119.4], [3, 113.2], [4.5, 108]], t),
      power: keys([[0, 32.8], [.8, 25], [1.8, 15.4], [2.8, 8.5], [3.6, 4.6], [4.5, 2.2]], t),
      thr: keys([[0, 46], [.8, 30], [1.8, 18], [2.75, 9.6], [3.55, 3.4], [4.35, 0], [4.5, 0]], t),
      soc: 78 - .428 - t * .016, steer: 0, gear: 'D', charge: false, ready: true, brake: false, left: false, right: false, hazard: false, fault: 0
    }),
    regen: t => ({
      speed: keys([[0, 108], [.6, 104], [1.5, 99], [2.5, 91], [3.5, 83], [4.5, 73.4], [6, 62]], t),
      power: keys([[0, 2.2], [.35, .4], [.65, -2], [1.1, -7.4], [1.5, -10.2], [2.4, -18], [3.4, -27.5], [4.6, -29], [6, -24]], t),
      thr: 0, soc: 78 - .50 - t * .024, steer: 0, gear: 'D', charge: false, ready: true,
      brake: t >= 1.95, left: false, right: false, hazard: false, fault: 0
    }),
    charge: t => ({
      speed: 0, power: keys([[0, 7.2], [.8, 7.2], [2.4, 26], [3.6, 33], [5.2, 32], [7, 28.5]], t),
      thr: 0, soc: 42 + 6.5 * clamp(t / 7, 0, 1), steer: 0, gear: 'P', charge: true, ready: true, brake: false, left: false, right: false, hazard: false, fault: 0
    })
  };

  function chapterIndex(id) { return CHAPTERS.findIndex(c => c.id === id); }
  function chapterAt(t) {
    const tt = clamp(+t || 0, 0, TOTAL - 1e-7);
    for (let i = CHAPTERS.length - 1; i >= 0; i--) if (tt >= CHAPTERS[i].start) return i;
    return 0;
  }
  /** 读取剧本采样为全新车辆状态。不修改传入 state 以外的对象。 */
  function sampleAt(t, outState) {
    const tt = clamp(+t || 0, 0, TOTAL);
    const idx = t >= TOTAL ? CHAPTERS.length - 1 : chapterAt(tt);
    const ch = CHAPTERS[idx];
    const local = Math.min(ch.duration, Math.max(0, tt - ch.start));
    const p = SCRIPTS[ch.id](tt >= TOTAL ? ch.duration : local);
    const fresh = baseState();
    const v = fresh.vehicle;
    // 每个章节脚本独立可采样：所有可驱动字段都必须来自该脚本或明确的默认值，不得留 undefined。
    v.speedKmh = p.speed; v.powerValue = p.power; v.throttleFxPct = p.thr; v.socPercent = p.soc; v.steeringAngle = p.steer == null ? 0 : p.steer;
    v.gearText = p.gear; v.extCharging = !!p.charge; v.isReady = !!p.ready; v.brakeLampText = p.brake ? '开' : '关';
    v.leftTurnOn = !!p.left; v.rightTurnOn = !!p.right; v.hazardOn = !!p.hazard; v.faultCount = p.fault || 0;
    v.locked = true; v.anyDoorOpen = false; v.odoText = ch.id === 'accel' || ch.id === 'right' || ch.id === 'left' || ch.id === 'cruise' || ch.id === 'regen' || ch.id === 'charge' ? '33058' : '33051';
    if (ch.id === 'charge') { fresh.sys.timeHHmm = '23:16'; fresh.sys.weekdayText = '周四'; }
    if (outState) { const keepDark = outState.sys && outState.sys.darkMode === false; outState.vehicle = v; outState.sys = fresh.sys; if (keepDark) outState.sys.darkMode = false; outState.param = {}; return outState; }
    return fresh;
  }

  // 手动静态预设（旧 8 个预置的数值映射；全部是可自由编辑的模拟数据）。
  const PRESET_DEFS = {
    park: [0, 'P', 78, 0, 0], city: [38, 'D', 68, 12.8, 16], highway: [108, 'D', 62, 26.4, 28],
    accel: [64, 'D', 63, 82.8, 52], regen: [42, 'D', 71, -26.5, 0], low: [36, 'D', 12, 8.2, 9],
    charge: [0, 'P', 46, 7.2, 0], warn: [0, 'P', 55, 0, 0]
  };
  const PRESET_LABELS = { park: '驻车', city: '城市', highway: '高速', accel: '加速', regen: '回收', low: '轻载', charge: '充电', warn: '告警' };

  function createSim(opts) {
    opts = opts || {};
    const sim = {
      state: baseState(), currentTime: 0, playing: false, mode: 'timeline', rate: 1, loop: true, forceLit: !!opts.freeze, lastError: null,
      chapters: CHAPTERS, total: TOTAL, presetDefs: PRESET_DEFS, presetLabels: PRESET_LABELS
    };
    sim.applyTimeline = function (t, keepLights) {
      if (typeof t === 'number' && isFinite(t)) this.currentTime = clamp(t, 0, TOTAL);
      sampleAt(this.currentTime, this.state);
      const ms = this.mode === 'manual' || this.forceLit ? true : Math.floor(this.currentTime * 1000 + 1e-6);
      normalize(this.state, ms);
      return this.state;
    };
    sim.tick = function (dt) {
      if (!this.playing || this.mode !== 'timeline') return false;
      let t = this.currentTime + Math.max(0, +dt || 0) * this.rate;
      let wrapped = false;
      if (t >= TOTAL) {
        if (this.loop) { t = t % TOTAL; wrapped = true; } else { t = TOTAL; this.playing = false; }
      }
      this.currentTime = clamp(t, 0, TOTAL);
      this.applyTimeline(this.currentTime);
      return wrapped;
    };
    sim.play = function () {
      if (this.mode === 'manual') { this.mode = 'timeline'; this.forceLit = false; this.applyTimeline(this.currentTime); }
      if (this.currentTime >= TOTAL - 1e-6) this.currentTime = 0;
      this.playing = true; this.applyTimeline(this.currentTime); return true;
    };
    sim.pause = function () { this.playing = false; return false; };
    sim.toggle = function () { if (this.playing) { this.pause(); return false; } this.play(); return true; };
    sim.seek = function (t) {
      if (!isFinite(+t)) return false;
      const wasManual = this.mode === 'manual';
      this.mode = 'timeline';
      if (wasManual) this.forceLit = false;
      this.currentTime = clamp(+t, 0, TOTAL);
      if (wasManual) this.playing = false;
      if (this.currentTime >= TOTAL && this.playing) { if (this.loop) this.currentTime = 0; else this.playing = false; }
      this.applyTimeline(this.currentTime);
      return true;
    };
    sim.selectChapter = function (id) {
      const i = chapterIndex(id); if (i < 0) return false;
      if (this.mode === 'manual') this.forceLit = false;
      this.mode = 'timeline'; this.currentTime = CHAPTERS[i].start; this.applyTimeline(this.currentTime); return true;
    };
    /** 人工编辑：先停表并退出剧本，再改值，再由 normalize 单一路径更新所有派生字段。 */
    sim.edit = function (fn) {
      this.mode = 'manual'; this.playing = false; this.forceLit = true;
      fn(this.state.vehicle, this.state);
      normalize(this.state, true);
      return this.state;
    };
    sim.setPreset = function (name) {
      const m = PRESET_DEFS[name] || null; if (!m) return false;
      this.mode = 'manual'; this.playing = false; this.forceLit = true;
      const savedDark = this.state.sys.darkMode;
      const fresh = baseState(); const v = fresh.vehicle;
      v.speedKmh = m[0]; v.gearText = m[1]; v.socPercent = m[2]; v.powerValue = m[3]; v.throttleFxPct = m[4];
      v.outsideTempC = name === 'highway' ? 14 : 18; v.isReady = true; v.brakeLampText = name === 'regen' ? '开' : '关';
      v.faultCount = name === 'warn' ? 2 : 0; v.hazardOn = name === 'warn'; v.leftTurnOn = false; v.rightTurnOn = false;
      v.steeringAngle = 0; v.locked = true; v.lockText = '已锁'; v.anyDoorOpen = false;
      v.extCharging = name === 'charge'; v.ptcTempText = name === 'charge' ? '46°C' : '35°C';
      v.odoText = name === 'highway' ? '33051' : '33058';
      v.speedText = String(m[0]); v.speedText1 = (+m[0]).toFixed(1); v.socValue = m[2]; v.throttleText = m[4] + '%';
      v.tireFlTempText = '7°C'; v.tireFrTempText = '6°C'; v.tireRlTempText = '9°C'; v.tireRrTempText = '8°C';
      v.tireFlSummary = '左前 222kPa · 7°C'; v.tireFrSummary = '右前 222kPa · 6°C'; v.tireRlSummary = '左后 214kPa · 9°C'; v.tireRrSummary = '右后 225kPa · 8°C';
      fresh.sys.darkMode = savedDark;
      this.state = fresh;
      normalize(this.state, true);
      return this.state;
    };
    sim.reset = function () { this.mode = 'timeline'; this.playing = false; this.forceLit = false; this.currentTime = 0; this.rate = 1; this.applyTimeline(0); return this.state; };
    return sim;
  }

  root.C11Sim = { createSim: createSim, baseState: baseState, normalize: normalize, CHAPTERS: CHAPTERS, TOTAL: TOTAL, sampleAt: sampleAt, chapterAt: chapterAt, chapterIndex: chapterIndex, keys: keys, PRESET_DEFS: PRESET_DEFS, PRESET_LABELS: PRESET_LABELS, clone: clone, clamp: clamp };
  if (typeof module !== 'undefined' && module.exports) module.exports = root.C11Sim;
})(typeof window !== 'undefined' ? window : globalThis);
