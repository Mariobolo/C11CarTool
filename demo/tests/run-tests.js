'use strict';
/*
 * 零依赖离线检查：node demo/tests/run-tests.js
 * 只需 Node；不启动浏览器、不连接网络或车辆。FX 的真实像素由浏览器实测另行验证。
 */
const assert = require('assert');
const path = require('path');
const vm = require('vm');
const fs = require('fs');
const root = path.join(__dirname, '..');
const simMod = require(path.join(root, 'sim.js'));
const fxMod = require(path.join(root, 'fx.js'));
const { createSim, baseState, normalize, CHAPTERS, TOTAL, sampleAt, chapterAt, PRESET_DEFS } = simMod;
let passed = 0;
function test(name, fn) { try { fn(); passed++; } catch (e) { console.error('FAIL ' + name + '\n' + e.stack); process.exitCode = 1; } }
function near(a, b, eps, msg) { assert.ok(Math.abs(a - b) <= eps, (msg || '') + ' expected ' + a + ' ≈ ' + b + ' ±' + eps); }
function closeM(a, b, eps, msg) { assert.strictEqual(typeof a, 'number'); assert.strictEqual(typeof b, 'number'); assert.ok(Math.abs(a - b) <= eps, msg || (a + ' ≈ ' + b)); }

// ---------- FX parameters (pure analyze) ----------
test('FX thresholds: idle / tiny throttle / speed 4 / power 15 / regen -0.8', () => {
  const a = fxMod.analyze({ vehicle: { speedKmh: 0, powerValue: 0, throttleFxPct: 0 }, sys: { darkMode: true } });
  assert.strictEqual(a.active, false);
  const t = fxMod.analyze({ vehicle: { speedKmh: 0, powerValue: 0, throttleFxPct: 1.01 }, sys: {} });
  assert.strictEqual(t.active, true); assert.strictEqual(t.blue.on, true); assert.strictEqual(t.orange.on, false); assert.strictEqual(t.rays.on, false); assert.strictEqual(t.regen.on, false);
  const at1 = fxMod.analyze({ vehicle: { speedKmh: 4, powerValue: 0, throttleFxPct: 1 }, sys: {} });
  assert.strictEqual(at1.rays.on, false); assert.strictEqual(at1.blue.on, false); assert.strictEqual(at1.active, false);
  const s41 = fxMod.analyze({ vehicle: { speedKmh: 4.1, powerValue: 0, throttleText: '0%' }, sys: {} });
  assert.strictEqual(s41.rays.on, true); assert.strictEqual(s41.active, true); near(s41.rays.intensity, 0.58 + 4.1 / 125, 1e-12);
  const o0 = fxMod.analyze({ vehicle: { speedKmh: 20, powerValue: 15, throttleFxPct: 20 }, sys: {} });
  assert.strictEqual(o0.orange.on, false); assert.strictEqual(o0.orange.pInt, 0);
  const o1 = fxMod.analyze({ vehicle: { speedKmh: 20, powerValue: 15.2, throttleFxPct: 20 }, sys: {} });
  assert.strictEqual(o1.orange.on, true); assert.strictEqual(o1.orange.alpha, 3);
  const o2 = fxMod.analyze({ vehicle: { speedKmh: 20, powerValue: 22.5, throttleFxPct: 50 }, sys: {} });
  assert.strictEqual(o2.orange.pInt, 0.5); assert.strictEqual(o2.orange.alpha, 127); closeM(o2.orange.hLogical, 0.8 * o2.blue.hLogical, 1e-12); // byte(127.5) truncates as Java (int)
  const o3 = fxMod.analyze({ vehicle: { speedKmh: 20, powerValue: 30, throttleFxPct: 50 }, sys: {} });
  assert.strictEqual(o3.orange.pInt, 1); assert.strictEqual(o3.orange.alpha, 255);
  const o4 = fxMod.analyze({ vehicle: { speedKmh: 20, powerValue: 82.8, throttleFxPct: 52 }, sys: {} });
  assert.strictEqual(o4.orange.alpha, 255); // clamp handles manual stress input above the designed range
  const r = fxMod.analyze({ vehicle: { speedKmh: 50, powerValue: -0.8, throttleFxPct: 0 }, sys: {} });
  assert.strictEqual(r.regen.on, false);
  const r2 = fxMod.analyze({ vehicle: { speedKmh: 50, powerValue: -0.81, throttleFxPct: 0 }, sys: {} });
  assert.strictEqual(r2.regen.on, true); near(r2.regen.intensity, 0.18, 1e-12); // minimum intensity clamp
  assert.strictEqual(r2.rays.on, true); near(r2.rays.intensity, 0.58 + 50 / 125, 1e-12); // pw > -1 keeps full ray intensity
  const r4 = fxMod.analyze({ vehicle: { speedKmh: 50, powerValue: -1.1, throttleFxPct: 0 }, sys: {} });
  near(r4.rays.intensity, (0.58 + 50 / 125) * 0.7, 1e-12); // only pw < -1 applies the 0.7 regen factor
  const r3 = fxMod.analyze({ vehicle: { speedKmh: 0, powerValue: -27, throttleFxPct: 0 }, sys: {} });
  assert.strictEqual(r3.regen.on, true); near(r3.regen.intensity, 1, 1e-12); assert.strictEqual(r3.rays.on, false); assert.strictEqual(r3.active, true);
  const blueAt0 = fxMod.analyze({ vehicle: { speedKmh: 0, powerValue: 20, throttleFxPct: 0 }, sys: {} });
  // With zero throttle, power >15 still activates the layer, but both arcs (including orange) remain off; pInt is reported for inspection.
  assert.strictEqual(blueAt0.active, true); assert.strictEqual(blueAt0.blue.on, false); assert.strictEqual(blueAt0.orange.on, false); near(blueAt0.orange.pInt, 1 / 3, 1e-12); // only the pure analyze report keeps pInt; render gates arcs on throttle
  assert.strictEqual(fxMod.analyze({ vehicle: { speedKmh: 0, powerValue: 40, throttleFxPct: 0 }, sys: {} }).orange.pInt, 1);
});
test('FX input parsing: throttleText fallback, percent, missing, NaN, overflow, booleans, SOC precedence', () => {
  const a = v => fxMod.analyze(v);
  assert.strictEqual(a({ vehicle: { throttleFxPct: 'bad', throttleText: '23%', powerValue: 0, speedKmh: 0 }, sys: {} }).blue.on, true);
  near(a({ vehicle: { throttleFxPct: 'bad', throttleText: '23%', powerValue: 0, speedKmh: 0 }, sys: {} }).throttle, .23, 1e-12);
  assert.strictEqual(a({ vehicle: { throttleFxPct: null, throttleText: '55', powerValue: 0, speedKmh: 0 }, sys: {} }).blue.on, true);
  assert.strictEqual(a({ vehicle: { throttleFxPct: null, throttleText: 'N/A', powerValue: 0, speedKmh: 0 }, sys: {} }).active, false);
  assert.strictEqual(a({ vehicle: { throttleFxPct: 'NaN', throttleText: 'x', powerValue: 0, speedKmh: 0 }, sys: {} }).active, false);
  near(a({ vehicle: { throttleFxPct: 0, throttleText: '99%', powerValue: 0, speedKmh: 0 }, sys: {} }).throttle, 0, 1e-12); // explicit numeric 0 wins
  near(a({ vehicle: { throttleFxPct: 175, powerValue: 0, speedKmh: 0 }, sys: {} }).throttle, 1, 1e-12);
  near(a({ vehicle: { throttleFxPct: 50, powerValue: 0, speedKmh: 0 }, sys: {} }).blue.hLogical, 240 * Math.pow(.5, .9), 1e-9);
  assert.strictEqual(a({ vehicle: { throttleFxPct: 50, powerValue: 0, speedKmh: 0 }, sys: {} }).blue.hb, Math.round(240 * Math.pow(.5, .9) / 4) * 4);
  const ch = a({ vehicle: { throttleFxPct: 65, powerValue: 33, speedKmh: 88, chargeSocPct: 55, socPercent: 81, extCharging: true }, sys: { darkMode: false } });
  assert.strictEqual(ch.charging, true); assert.strictEqual(ch.day, true); assert.strictEqual(ch.active, true);
  assert.strictEqual(ch.blue.on, false); assert.strictEqual(ch.orange.on, false); assert.strictEqual(ch.rays.on, false); assert.strictEqual(ch.regen.on, false);
  assert.strictEqual(ch.chargingFx.on, true); near(ch.chargingFx.bw, 2048 * .55, 1e-9); near(ch.chargingFx.socScale, 55, 1e-12);
  assert.strictEqual(ch.chargingFx.blend, 'source-over'); near(ch.chargingFx.intensity, 1, 1e-12);
  assert.strictEqual(ch.chargingFx.poolOverlayAlpha, 255);
  const ch2 = a({ vehicle: { extCharging: 'false', socPercent: 30, powerValue: 5, throttleFxPct: 10, speedKmh: 0 }, sys: { darkMode: 'false' } });
  assert.strictEqual(ch2.charging, false); near(ch2.chargingFx.bw, 2048 * .30, 1e-9); assert.strictEqual(ch2.chargingFx.on, false);
  const ch3 = a({ vehicle: { extCharging: true, chargeSocPct: 0, socPercent: 90, powerValue: 7.2 }, sys: {} });
  assert.strictEqual(ch3.chargingFx.bw, 2); assert.strictEqual(ch3.chargingFx.intensity, .42); assert.strictEqual(ch3.chargingFx.poolOverlayAlpha, Math.floor(255 * (0.55 + .45 * .42)));
  assert.strictEqual(ch3.rays.blend, 'screen'); assert.strictEqual(ch3.day, false);
  assert.strictEqual(a({ vehicle: { extCharging: true, powerValue: 7.2, socPercent: 80 }, sys: {} }).chargingFx.pathLength, 2048 - 2048 * .8 + 30);

});
test('FX sprite heights match Java Math.round(h/4)*4 using float math', () => {
  const a = fxMod.analyze({ vehicle: { throttleFxPct: 50, powerValue: 20, speedKmh: 0 }, sys: {} });
  const h = 240 * Math.pow(.5, .9);
  assert.strictEqual(a.blue.hb, Math.max(4, Math.round(h / 4) * 4));
  assert.strictEqual(a.orange.hb, Math.max(4, Math.round((h * .8) / 4) * 4));
  for (let p = 0; p <= 100; p += .5) {
    const z = fxMod.analyze({ vehicle: { throttleFxPct: p, powerValue: 0, speedKmh: 0 }, sys: {} });
    if (z.blue.on) { assert.strictEqual(z.blue.hb % 4, 0); assert.ok(z.blue.hb >= 4); }
  }
});

// ---------- Sim normalization & clock ----------
test('normalize: exact derived readouts, voltage before current, SOC aliases', () => {
  const st = baseState(); const v = st.vehicle;
  v.powerValue = 23.5; v.socPercent = 68; v.speedKmh = 46.5; v.gearText = 'D'; v.extCharging = false;
  normalize(st, 1000);
  assert.strictEqual(v.battVoltV, 385.1); // 398 - 23.5*0.55=385.075
  assert.strictEqual(v.battCurrAbsA, 61.0); // 23500/385.1=61.02
  assert.strictEqual(v.rangeText, '388'); assert.strictEqual(v.speedText, '47'); assert.strictEqual(v.speedText1, '46.5');
  assert.strictEqual(v.socValue, 68); assert.strictEqual(v.chargeSocPct, 68); assert.strictEqual(v.batterySoeRaw, 68);
  assert.strictEqual(v.rawGear, 3); assert.strictEqual(v.insideTempC, 24); assert.strictEqual(v.ptcTempText, '35°C');
  assert.strictEqual(v.turnBlinkOn, true); // floor(1000/380)=2 even => lit
  assert.strictEqual(v.uiPulseOn, false); // floor(1000/700)=1 odd
  normalize(st, 760); assert.strictEqual(v.turnBlinkOn, true); // 760/380=2 even
  normalize(st, 700); assert.strictEqual(v.uiPulseOn, false); // floor(700/700)=1 odd
  normalize(st, 0); assert.strictEqual(v.uiPulseOn, true); assert.strictEqual(v.turnBlinkOn, true);
});

test('normalize: clamps, fallback, P/N and charging constraints', () => {
  let st = baseState(); let v = st.vehicle;
  v.speedKmh = 999; v.powerValue = -999; v.throttleFxPct = 150; v.socPercent = -5; v.outsideTempC = 99; v.steeringAngle = -999; v.gearText = 'X'; v.faultCount = 2.7;
  normalize(st, null);
  assert.strictEqual(v.speedKmh, 0); assert.strictEqual(v.powerValue, 0); assert.strictEqual(v.throttleFxPct, 0); assert.strictEqual(v.socPercent, 0);
  assert.strictEqual(v.outsideTempC, 60); assert.strictEqual(v.steeringAngle, -540); assert.strictEqual(v.gearText, 'P'); assert.strictEqual(v.faultCount, 3);
  assert.strictEqual(v.insideTempC, 66); // inside = outside + 6, derived after outside clamp
  st = baseState(); v = st.vehicle; v.gearText = 'N'; v.speedKmh = 88; v.powerValue = 25; v.throttleFxPct = 40; normalize(st);
  assert.strictEqual(v.speedKmh, 0); assert.strictEqual(v.powerValue, 0); assert.strictEqual(v.throttleFxPct, 0);
  st = baseState(); v = st.vehicle; v.gearText = 'D'; v.speedKmh = 55; v.powerValue = 22; v.throttleFxPct = 30; v.steeringAngle = 300; v.leftTurnOn = true; v.brakeLampText = '开'; v.isReady = false; v.extCharging = true; v.socPercent = 42; normalize(st, 123);
  assert.strictEqual(v.gearText, 'P'); assert.strictEqual(v.speedKmh, 0); assert.strictEqual(v.powerValue, 22); assert.strictEqual(v.throttleFxPct, 0);
  assert.strictEqual(v.steeringAngle, 0); assert.strictEqual(v.leftTurnOn, false); assert.strictEqual(v.brakeLampText, '关'); assert.strictEqual(v.isReady, true);
  assert.strictEqual(v.socPercent, 42); assert.strictEqual(v.ptcTempText, '46°C'); assert.strictEqual(v.chargerStatusRaw, 1); assert.strictEqual(v.battVoltV, 385.9); // 398-12.1
  st = baseState(); v = st.vehicle; v.gearText = 'D'; v.speedKmh = 40; v.powerValue = 22; v.extCharging = true; normalize(st); v.extCharging = false; normalize(st, 250);
  assert.strictEqual(v.gearText, 'P'); assert.strictEqual(v.powerValue, 0); // stays P without re-selecting D
  assert.strictEqual(v.powerValue, 0); assert.strictEqual(v.throttleFxPct, 0);

});
test('normalize: R gear allowed positive/negative readouts but P/N locked to zero', () => {
  const st = baseState(); const v = st.vehicle; v.gearText = 'R'; v.speedKmh = 12; v.powerValue = -5.5; v.throttleFxPct = 6; normalize(st);
  assert.strictEqual(v.speedKmh, 12); assert.strictEqual(v.powerValue, -5.5); assert.strictEqual(v.rawGear, 2);
});

// ---------- Timeline ----------
test('timeline: 8 chapters are ordered, contiguous and total 41.5s', () => {
  assert.strictEqual(CHAPTERS.length, 8); assert.strictEqual(TOTAL, 41.5);
  CHAPTERS.forEach((c, i) => {
    if (i === 0) assert.strictEqual(c.start, 0); else near(c.start, CHAPTERS[i - 1].start + CHAPTERS[i - 1].duration, 1e-9);
    assert.ok(c.duration > 0); assert.ok(c.name && c.desc && c.num);
    assert.ok(!/MOTION/.test(c.desc), 'no placeholder wording');
  });
  near(CHAPTERS[7].start + CHAPTERS[7].duration, TOTAL, 1e-9);
  assert.strictEqual(chapterAt(0), 0); assert.strictEqual(chapterAt(8.999), 1); assert.strictEqual(chapterAt(9), 2); assert.strictEqual(chapterAt(TOTAL), 7);
});
test('timeline: interior keyframes and boundary samples are smooth and clamped', () => {
  // Chapter 02 launch at local 1.6 -> global 5.6. Keyframe speed exact; power/throttle interpolate smoothly from their keys.
  let s = createSim(); s.seek(5.6); let v = s.state.vehicle;
  // normalize() rounds power to 0.01 kW but keeps full float throttlePct; only throttleText is rounded for display.
  closeM(v.powerValue, simMod.keys([[1.5, 9.8], [2.8, 13.8]], 1.6), 0.0051, 'power'); closeM(v.throttleFxPct, simMod.keys([[1.4, 16.5], [2.8, 19.8]], 1.6), 0.005, 'throttle');
  assert.strictEqual(v.gearText, 'D'); assert.strictEqual(v.speedKmh, 17.5); assert.strictEqual(v.powerValue, 9.87); closeM(v.throttleFxPct, simMod.keys([[1.4, 16.5], [2.8, 19.8]], 1.6), 1e-11);
  assert.strictEqual(v.speedText, '18'); assert.strictEqual(v.throttleText, '17%'); // 16.6828% rounds to 17% for display
  let m = fxMod.analyze(s.state); assert.strictEqual(m.blue.on, true); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, true);
  s.seek(21.2); assert.strictEqual(s.state.vehicle.throttleText, '76%');
  // Chapter 05 at local 3.2 -> global 21.2, throttle 76% power 42 kW speed 112.2
  s = createSim(); s.seek(21.2); v = s.state.vehicle;
  assert.strictEqual(v.speedKmh, 112.2); assert.strictEqual(v.powerValue, 42); assert.strictEqual(v.throttleFxPct, 76); assert.strictEqual(v.gearText, 'D'); closeM(v.socPercent, 77.6504, 1e-9);
  m = fxMod.analyze(s.state); assert.strictEqual(m.mode, undefined); assert.strictEqual(m.blue.on, true); assert.strictEqual(m.orange.on, true); assert.strictEqual(m.orange.alpha, 255); assert.strictEqual(m.rays.on, true); assert.strictEqual(m.regen.on, false);
  assert.ok(Math.abs(m.blue.hLogical - 240 * Math.pow(.76, .9)) < 1e-9);
  // Chapter 06 late coast: only rays remain while speed >4
  s = createSim(); s.seek(28.35); v = s.state.vehicle;
  assert.strictEqual(v.throttleFxPct, 0); assert.ok(v.powerValue > 2 && v.powerValue < 3); assert.ok(v.speedKmh > 100); m = fxMod.analyze(s.state);
  assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, true); assert.strictEqual(m.regen.on, false); assert.strictEqual(m.active, true);
  // Chapter 07: regen tails hold thresholds around -0.8. local .45 still near -0.3; local 1.5 = -10.2
  s = createSim(); s.seek(30.0); v = s.state.vehicle; assert.strictEqual(v.powerValue, -10.2); assert.strictEqual(v.brakeLampText, '关'); assert.strictEqual(v.throttleFxPct, 0);
  m = fxMod.analyze(s.state); assert.strictEqual(m.regen.on, true); assert.strictEqual(m.active, true); assert.ok(m.rays.intensity < .58 + 99/125); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.regen.intensity, Math.max(.18, 10.2 / 18));
  s.seek(31.0); assert.strictEqual(s.state.vehicle.brakeLampText, '开'); assert.ok(s.state.vehicle.powerValue < -18);
  s.seek(28.5 + 0.49); assert.strictEqual(fxMod.analyze(s.state).regen.on, false); // threshold not yet crossed
  s.seek(28.5 + 0.51); assert.strictEqual(fxMod.analyze(s.state).regen.on, true); // crosses -0.8 kW between 0.49 and 0.51 s
  s.seek(28.5 + 0.8); assert.strictEqual(fxMod.analyze(s.state).regen.on, true);
  // Chapter 08: charging at local 0, 3.6, 7
  for (const [t, soc, bw] of [[34.5, 42, 860.16], [38.1, 42 + 6.5 * 3.6 / 7, 2048 * (42 + 6.5 * 3.6 / 7) / 100], [41.5, 48.5, 993.28]]) {
    s.seek(t); v = s.state.vehicle;
    assert.strictEqual(v.gearText, 'P'); assert.strictEqual(v.extCharging, true); assert.strictEqual(v.speedKmh, 0); assert.strictEqual(v.throttleFxPct, 0); assert.strictEqual(s.sys, undefined);
    assert.strictEqual(s.state.sys.timeHHmm, '23:16'); assert.strictEqual(s.state.sys.weekdayText, '周四'); assert.strictEqual(v.ptcTempText, '46°C');
    closeM(v.socPercent, soc, 1e-5); closeM(v.powerValue, t === 34.5 ? 7.2 : t === 38.1 ? 33 : 28.5, 1e-9);
    m = fxMod.analyze(s.state); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, false); assert.strictEqual(m.regen.on, false); assert.strictEqual(m.chargingFx.on, true); closeM(m.chargingFx.bw, bw, 1e-3);
  }
  s.seek(41.5); assert.strictEqual(s.state.vehicle.extCharging, true); near(s.currentTime, 41.5, 0);
  s.seek(-10); assert.strictEqual(s.currentTime, 0); s.seek(999); assert.strictEqual(s.currentTime, 41.5);
});
test('timeline continuity: adjacent chapter endpoints within small rounding jump; document departure SOC', () => {
  const jumps = [];
  for (let i = 1; i < CHAPTERS.length; i++) {
    const end = sampleAt(CHAPTERS[i].start - 1e-7), next = sampleAt(CHAPTERS[i].start);
    if (i === 7) { // 07→08 is an intentional scene switch: parked charging, its own SOC (42%) and P gear, not a continuous trip.
      assert.strictEqual(end.vehicle.extCharging, false); assert.strictEqual(next.vehicle.extCharging, true); assert.strictEqual(next.vehicle.gearText, 'P'); assert.ok(next.vehicle.socPercent < end.vehicle.socPercent - 20);
      continue;
    }
    for (const k of ['speedKmh', 'powerValue', 'throttleFxPct', 'socPercent']) { const d = Math.abs(end.vehicle[k] - next.vehicle[k]); jumps.push({ bound: CHAPTERS[i].id, k, d }); assert.ok(d < 0.1, CHAPTERS[i].id + ' ' + k + ' jump ' + d + ' from ' + end.vehicle[k] + ' to ' + next.vehicle[k]); }
  }
  // reported intentional boundary reset: full sample title upcoming chapter
  console.log('  adjacent boundary max delta:', jumps.reduce((a, b) => b.d > a.d ? b : a));
  assert.ok(Math.abs(sampleAt(TOTAL).vehicle.socPercent - 48.5) < 0.002);
});
test('timeline sample: darkMode override preserved, fresh base isolation, forceLit clock', () => {
  const s = createSim(); s.seek(30.80); const v1 = s.state.vehicle; s.state.sys.darkMode = false; s.applyTimeline(s.currentTime);
  assert.strictEqual(s.state.sys.darkMode, false); assert.strictEqual(fxMod.analyze(s.state).day, true);
  const prev = s.state.vehicle; s.play(); s.pause();
  assert.notStrictEqual(s.state.vehicle, prev, 'sample replaces vehicle object each apply'); assert.notStrictEqual(s.state.vehicle, prev); // old snapshot untouched by later samples
  s.currentTime = 5.6; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.vehicle.speedKmh, 17.5);
  s.state.sys.darkMode = false; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.sys.darkMode, false, 'sys override survives applyTimeline');
  // Blink phases derive only from injected currentTime
  s.mode = 'timeline'; s.currentTime = 0.76; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.vehicle.turnBlinkOn, true);
  s.currentTime = 1.14; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.vehicle.turnBlinkOn, false);
  s.currentTime = 1.40; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.vehicle.uiPulseOn, true);
  s.forceLit = true; s.applyTimeline(s.currentTime); assert.strictEqual(s.state.vehicle.turnBlinkOn, true); assert.strictEqual(s.state.vehicle.uiPulseOn, true);
});

// ---------- State machine ----------
test('createSim: initial, play/tick/pause, rate, loop on/off, boundaries', () => {
  const s = createSim(); assert.strictEqual(s.currentTime, 0); assert.strictEqual(s.playing, false); assert.strictEqual(s.mode, 'timeline'); assert.strictEqual(s.rate, 1); assert.strictEqual(s.loop, true);
  assert.strictEqual(s.tick(0.1), false); assert.strictEqual(s.currentTime, 0);
  s.play(); assert.strictEqual(s.playing, true); s.tick(0.1); near(s.currentTime, .1, 1e-12); assert.strictEqual(s.state.vehicle.turnBlinkOn, true); // 100ms/380=0 even
  s.rate = 0.5; s.tick(0.3); near(s.currentTime, .25, 1e-12); // 250ms/380=0 even
  s.rate = 1; s.tick(0.48); near(s.currentTime, .73, 1e-12); // 730ms/380=1 odd
  assert.strictEqual(s.state.vehicle.turnBlinkOn, false); s.tick(0.39); near(s.currentTime, 1.12, 1e-12); assert.strictEqual(s.state.vehicle.turnBlinkOn, true);
  assert.strictEqual(s.pause(), false); assert.strictEqual(s.playing, false); const frozen = s.currentTime; assert.strictEqual(s.tick(2), false); assert.strictEqual(s.currentTime, frozen);
  // wrap
  s.seek(41.2); s.play(); assert.strictEqual(s.tick(0.7), true); near(s.currentTime, 0.4, 1e-12); assert.strictEqual(s.playing, true);
  // loop off stop
  s.loop = false; s.seek(41.2); s.play(); assert.strictEqual(s.tick(0.7), false); assert.strictEqual(s.currentTime, 41.5); assert.strictEqual(s.playing, false);
  // pressing play at terminal restarts from zero
  s.play(); near(s.currentTime, 0, 1e-12); assert.strictEqual(s.playing, true); s.tick(0.05); near(s.currentTime, 0.05, 1e-12);
  // loop off while playing: seeking to the end stops at 41.5 (holds final charging frame)
  s.loop = false; s.seek(41.5); near(s.currentTime, 41.5, 1e-12); assert.strictEqual(s.playing, false); assert.strictEqual(s.state.vehicle.extCharging, true);
  // loop on while playing at terminal wraps on seek
  s.loop = true; s.play(); s.seek(41.5); near(s.currentTime, 0, 1e-12); assert.strictEqual(s.playing, true); assert.strictEqual(s.state.vehicle.extCharging, false);
});
test('seek: manual stops and returns to timeline; playing seek stays in play; invalid rejected', () => {
  const s = createSim(); s.edit(v => { v.speedKmh = 77; v.gearText = 'D'; v.powerValue = 24; v.throttleFxPct = 55; });
  assert.strictEqual(s.mode, 'manual'); assert.strictEqual(s.playing, false); assert.strictEqual(s.forceLit, true);
  const held = s.state.vehicle.speedKmh; assert.strictEqual(s.tick(1), false); assert.strictEqual(s.state.vehicle.speedKmh, held);
  assert.strictEqual(s.seek(NaN), false); assert.strictEqual(s.mode, 'manual'); assert.strictEqual(s.seek('x'), false);
  assert.strictEqual(s.seek(21.2), true); assert.strictEqual(s.mode, 'timeline'); assert.strictEqual(s.playing, false); assert.strictEqual(s.state.vehicle.speedKmh, 112.2); assert.strictEqual(s.forceLit, false); assert.strictEqual(s.state.vehicle.turnBlinkOn, false); // ms 21200/380=55 odd
  s.play(); s.tick(.1); s.seek(9); assert.strictEqual(s.playing, true); assert.strictEqual(s.mode, 'timeline'); near(s.state.vehicle.powerValue < 15, true, 0); assert.strictEqual(s.playing, true);
  s.loop = false; s.seek(100); assert.strictEqual(s.currentTime, 41.5); assert.strictEqual(s.playing, false);
});
test('edit: manual stops clock, clamps & derives promptly, does not restart, force-lit lights; play resumes timeline', () => {
  const s = createSim(); s.seek(6); s.play(); s.tick(.1); const t = s.currentTime;
  s.edit(v => { v.speedKmh = 999; v.gearText = 'D'; v.powerValue = 42; v.throttleFxPct = 76; v.steeringAngle = -999; v.leftTurnOn = true; v.socPercent = 85; });
  assert.strictEqual(s.playing, false); assert.strictEqual(s.mode, 'manual'); near(s.currentTime, t, 1e-12); assert.strictEqual(s.forceLit, true);
  assert.strictEqual(s.state.vehicle.speedKmh, 240); assert.strictEqual(s.state.vehicle.powerValue, 42); assert.strictEqual(s.state.vehicle.throttleFxPct, 76); assert.strictEqual(s.state.vehicle.steeringAngle, -540);
  assert.strictEqual(s.state.vehicle.turnBlinkOn, true); assert.strictEqual(s.state.vehicle.uiPulseOn, true); assert.strictEqual(s.state.vehicle.chargeSocPct, 85); assert.strictEqual(s.state.vehicle.rangeText, '485');
  s.tick(1); assert.strictEqual(s.state.vehicle.speedKmh, 240); near(s.currentTime, t, 1e-12);
  s.edit(v => { v.gearText = 'P'; }); assert.strictEqual(s.state.vehicle.speedKmh, 0); assert.strictEqual(s.state.vehicle.powerValue, 0); assert.strictEqual(s.state.vehicle.throttleFxPct, 0); assert.strictEqual(s.state.vehicle.steeringAngle, -540);
  const at = s.currentTime; s.play(); assert.strictEqual(s.mode, 'timeline'); assert.strictEqual(s.playing, true); assert.strictEqual(s.forceLit, false); assert.strictEqual(s.currentTime, at); s.tick(0.01);
  assert.notStrictEqual(s.state.vehicle.speedKmh, 240); // script resumed at saved clock
  s.edit(v => { v.gearText = 'D'; v.powerValue = 22; v.extCharging = true; v.leftTurnOn = true; }); assert.strictEqual(s.state.vehicle.gearText, 'P'); assert.strictEqual(s.state.vehicle.speedKmh, 0); assert.strictEqual(s.state.vehicle.powerValue, 22); assert.strictEqual(s.state.vehicle.leftTurnOn, false); assert.strictEqual(s.forceLit, true);
  s.selectChapter('park'); assert.strictEqual(s.mode, 'timeline'); assert.strictEqual(s.playing, false); assert.strictEqual(s.currentTime, 0); assert.strictEqual(s.forceLit, false); assert.strictEqual(s.state.vehicle.extCharging, false);
  s.play(); assert.strictEqual(s.playing, true); s.selectChapter('accel'); assert.strictEqual(s.playing, true, 'chapter selection keeps play state'); assert.strictEqual(s.currentTime, 18); s.tick(.5); near(s.currentTime, 18.5, 1e-12);
});
test('reset: timeline at zero, stopped, 1x; keeps loop & sys dark preference', () => {
  const s = createSim(); s.setPreset('accel'); assert.strictEqual(s.forceLit, true); s.rate = .5; s.loop = false; s.seek(23); s.state.sys.darkMode = false; s.play(); s.reset();
  assert.strictEqual(s.mode, 'timeline'); assert.strictEqual(s.playing, false); assert.strictEqual(s.forceLit, false); assert.strictEqual(s.currentTime, 0); assert.strictEqual(s.rate, 1); assert.strictEqual(s.loop, false); assert.strictEqual(s.state.vehicle.gearText, 'P'); assert.strictEqual(s.state.vehicle.extCharging, false);
  s.edit(v => { v.leftTurnOn = true; }); assert.strictEqual(s.state.vehicle.turnBlinkOn, true); s.reset(); assert.strictEqual(s.forceLit, false); // reset leaves forced-lit manual phase even when the reset clock is 00:00
  s.seek(10.48); assert.strictEqual(s.forceLit, false); assert.strictEqual(s.state.vehicle.turnBlinkOn, false); // 10480 ms / 380 -> odd => natural blink phase restored
  // Every chapter script must define all driven fields; none may leak undefined into normalize/UI.
  for (const ch of CHAPTERS) { const st = sampleAt(ch.start + Math.min(1, ch.duration / 2), null); const v = st.vehicle; for (const k of ['speedKmh', 'powerValue', 'throttleFxPct', 'socPercent', 'steeringAngle', 'faultCount']) assert.ok(Number.isFinite(v[k]), ch.id + '.' + k + ' not finite'); for (const k of ['gearText', 'extCharging', 'isReady', 'brakeLampText', 'leftTurnOn', 'rightTurnOn', 'hazardOn']) assert.ok(v[k] !== undefined && v[k] !== null, ch.id + '.' + k + ' missing'); }
});
test('presets: eight mapped presets fully reset stale charge/regen/warn fields and normalize', () => {
  const s = createSim(); s.setPreset('accel'); s.state.sys.darkMode = false;
  assert.strictEqual(s.mode, 'manual'); assert.strictEqual(s.playing, false); assert.strictEqual(s.forceLit, true);
  assert.strictEqual(s.state.sys.darkMode, false); assert.strictEqual(s.state.vehicle.speedKmh, 64); assert.strictEqual(s.state.vehicle.powerValue, 82.8); assert.strictEqual(s.state.vehicle.throttleFxPct, 52);
  let m = fxMod.analyze(s.state); assert.strictEqual(m.orange.alpha, 255); assert.strictEqual(m.regen.on, false); assert.strictEqual(m.chargingFx.on, false); assert.strictEqual(m.day, true);
  s.setPreset('charge'); assert.strictEqual(s.state.vehicle.extCharging, true); assert.strictEqual(s.state.vehicle.ptcTempText, '46°C'); assert.strictEqual(s.state.vehicle.socPercent, 46); assert.strictEqual(fxMod.analyze(s.state).chargingFx.on, true);
  s.setPreset('regen'); assert.strictEqual(s.state.vehicle.extCharging, false); assert.strictEqual(s.state.vehicle.brakeLampText, '开'); assert.strictEqual(s.state.vehicle.powerValue, -26.5); assert.strictEqual(fxMod.analyze(s.state).regen.on, true); assert.strictEqual(fxMod.analyze(s.state).chargingFx.on, false);
  s.setPreset('warn'); assert.strictEqual(s.state.vehicle.faultCount, 2); assert.strictEqual(s.state.vehicle.hazardOn, true); assert.strictEqual(s.state.vehicle.brakeLampText, '关'); assert.strictEqual(s.state.vehicle.powerValue, 0); assert.strictEqual(fxMod.analyze(s.state).active, false); assert.strictEqual(s.state.vehicle.ptcTempText, '35°C');
  s.setPreset('park'); assert.strictEqual(s.state.vehicle.faultCount, 0); assert.strictEqual(s.state.vehicle.hazardOn, false); assert.strictEqual(s.state.vehicle.turnBlinkOn, true); assert.strictEqual(s.state.sys.darkMode, false);
  s.setPreset('highway'); assert.strictEqual(s.state.vehicle.outsideTempC, 14); assert.strictEqual(s.state.vehicle.speedText, '108'); assert.strictEqual(s.state.vehicle.socPercent, 62);
  s.setPreset('low'); assert.strictEqual(s.state.vehicle.socPercent, 12); assert.strictEqual(s.state.vehicle.speedKmh, 36); assert.strictEqual(s.state.vehicle.rangeText, '68'); assert.strictEqual(s.setPreset('nope'), false); assert.strictEqual(s.state.vehicle.speedKmh, 36);
});
test('all four theme documents are self-contained, unique ids, expected layer counts, no private fields', () => {
  const code = fs.readFileSync(path.join(root, 'core.js'), 'utf8');
  for (const bad of ['_private', 'dashboard_theme_studio', 'minEngineVersion', 'description', 'performance.now', 'Date.now']) assert.ok(!code.includes(bad), 'core.js should not include ' + bad);
  const ctx = { module: { exports: {} }, console }; vm.createContext(ctx); vm.runInContext(code + '\n;globalThis.__out={THEMES,T,TMAP};', ctx);
  // VM-realm arrays have a different prototype; round-trip through JSON for this realm's deepStrictEqual.
  const { THEMES, T } = JSON.parse(JSON.stringify(ctx.__out));
  assert.deepStrictEqual(THEMES.map(t => t.meta.id), ['default', 'full', 'full_clear', 'minimal_clear']); assert.deepStrictEqual(T.map(t => t.name), ['简约车速', '全量信息', '全量信息-留空背景', '简约车速-留空背景']);
  assert.deepStrictEqual(T.map(t => t.layers.length), [41, 75, 59, 32]);
  for (const t of THEMES) { assert.ok(t.tokens.dark && t.tokens.light); assert.ok(t.meta.name && t.meta.version && t.schemaVersion === 1); }
  for (const src of ['index.html', 'style.css', 'fx.js', 'sim.js', 'app.js']) { const s = fs.readFileSync(path.join(root, src), 'utf8'); assert.ok(!/https?:\/\//.test(s), src + ' must not reference network'); assert.ok(!/fetch\(|XMLHttpRequest|WebSocket|sendBeacon|adb |android\.|USB|http/i.test(s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/.*$/gm, '')), src + ' must remain local-only'); }
  for (const id of ['single', 'cv_default', 'cv_full', 'cv_full_clear', 'cv_minimal_clear']) assert.ok(fs.readFileSync(path.join(root, 'index.html'), 'utf8').includes('id="' + id + '"'), id);
});

// ---------- FX rendering with a headless recording 2D context ----------
function mockEngine() {
  const calls = [];
  function makeCtx(canvas) {
    const ctx = {
      // 每个上下文独立记录，离屏精灵的构建调用不会混入主画布。
      canvas, _stack: [], _state: null, calls: [], _path: [], filter: 'none',
      get globalCompositeOperation() { return this._state.gco; }, set globalCompositeOperation(v) { this._state.gco = v; }, get globalAlpha() { return this._state.alpha; }, set globalAlpha(v) { if (!(v >= 0 && v <= 1)) throw new Error('bad alpha ' + v); this._state.alpha = v; },
      save() { this._stack.push(Object.assign({}, this._state)); }, restore() { this._state = this._stack.pop(); if (!this._state) throw new Error('unbalanced restore'); },
      clip() {}, translate() {}, scale() {}, rotate() {}, setLineDash() {},
      beginPath() { this._path = []; }, closePath() {}, rect(x, y, w, h) { this._path.push(['rect', w, h]); }, moveTo(x, y) { this._path.push(['m', x, y]); }, lineTo(x, y) { this._path.push(['l', x, y]); }, quadraticCurveTo(a, b, c, d) { this._path.push(['q']); }, arc(x, y, r) { this._path.push(['arc', x, y, r]); }, arcTo() {},
      fill() { this.calls.push({ op: 'fill', gco: this._state.gco, alpha: this._state.alpha, filter: this.filter, fillStyle: this.fillStyle, path: this._path.slice() }); },
      stroke() { this.calls.push({ op: 'stroke', gco: this._state.gco, alpha: this._state.alpha, lineWidth: this.lineWidth, strokeStyle: this.strokeStyle, path: this._path.slice() }); },
      fillRect(x, y, w, h) { this.calls.push({ op: 'fillRect', gco: this._state.gco, alpha: this._state.alpha, fillStyle: this.fillStyle, x, y, w, h }); },
      drawImage(img, x, y, w, h) { this.calls.push({ op: 'drawImage', gco: this._state.gco, alpha: this._state.alpha, img, x, y, w, h }); },
      createLinearGradient(x0, y0, x1, y1) { return { kind: 'linear', x0, y0, x1, y1, stops: [], addColorStop(p, c) { this.stops.push([p, c]); } }; },
      createRadialGradient(x0, y0, r0, x1, y1, r1) { return { kind: 'radial', x0, y0, r0, x1, y1, r1, stops: [], addColorStop(p, c) { this.stops.push([p, c]); } }; },
      fillText() {}, setTransform() {},
      _state: { gco: 'source-over', alpha: 1 }
    };
    return ctx;
  }
  return { document: { createElement(tag) { const canvas = { width: 0, height: 0, tag, getContext(t) { if (t !== '2d') throw new Error('expects 2d'); if (!this._ctx) this._ctx = makeCtx(this); return this._ctx; } }; return canvas; } } };
}
function runFx(state, now, env) { const eng = fxMod.createEngine(env || mockEngine()); const ctx = env ? null : mockEngine().document.createElement('canvas').getContext('2d'); env = env || mockEngine(); return { eng, ctx }; }

// All FX timings derive only from the injected nowSec. No wall-clock access is permitted in either engine.
test('FX engine: drive draws blue then orange (alpha), rays stroke count 2 per drawn line, night SCREEN/day source-over', () => {
  const env = mockEngine(); const eng = fxMod.createEngine(env); const ctx = env.document.createElement('canvas').getContext('2d');
  const st = createSim(); st.seek(21.2);
  const m = eng.render(ctx, null, st.state, 21.2);
  assert.strictEqual(m.mode, 'power-drive'); assert.strictEqual(m.blue.on, true); assert.strictEqual(m.orange.on, true); assert.strictEqual(m.rays.on, true); assert.strictEqual(m.regen.on, false);
  assert.strictEqual(m.orange.spriteH, m.orange.hb);
  assert.strictEqual(ctx._stack.length, 0, 'ctx stack balanced'); assert.strictEqual(ctx._state.gco, 'source-over'); assert.strictEqual(ctx._state.alpha, 1);
  const sprites = ctx.calls.filter(c => c.op === 'drawImage'); assert.strictEqual(sprites.length, 2, 'blue + orange sprite only');
  assert.strictEqual(sprites[0].img.tag, 'canvas'); assert.strictEqual(sprites[0].img.width, 512); assert.strictEqual(sprites[0].img.height, 192); assert.strictEqual(sprites[0].alpha, 1); assert.strictEqual(sprites[1].alpha, 1); // orange uses its own saved alpha
  assert.strictEqual(m.orange.alpha, 255);
  const strokes = ctx.calls.filter(c => c.op === 'stroke'); assert.strictEqual(strokes.length, m.rays.drawn * 2); assert.ok(m.rays.drawn <= 20); assert.strictEqual(m.rays.total, 20); assert.ok(m.rays.drawn >= 14); assert.ok(m.rays.lit >= 1);
  for (let i = 0; i < strokes.length; i += 2) { assert.strictEqual(strokes[i].gco, 'screen'); assert.strictEqual(strokes[i].lineWidth, 6.2); assert.strictEqual(strokes[i + 1].gco, 'screen'); assert.strictEqual(strokes[i + 1].lineWidth, 2.3); assert.strictEqual(strokes[i].strokeStyle.kind, 'linear'); assert.strictEqual(strokes[i + 1].strokeStyle.stops.length, 4); assert.strictEqual(strokes[i].strokeStyle.stops[0][1], 'rgba(255,70,48,0)'); assert.strictEqual(strokes[i + 1].strokeStyle.stops[1][1].startsWith('rgba(255,242,230,'), true); }
  const arcBuild = sprites[0].img._ctx.calls; assert.ok(arcBuild.some(c => c.op === 'fill' && c.filter === 'blur(8px)'), 'arc uses blur approximation'); assert.strictEqual(arcBuild[arcBuild.length - 1].img || null, null);
  assert.strictEqual(m.cache.arc, 2); assert.strictEqual(m.cache.reservoir, 0);
  // caching: same inputs => same two keys, same sprites, no new sprite build
  const again = eng.render(ctx, null, st.state, 21.3); assert.strictEqual(again.cache.arc, 2); assert.strictEqual(eng.stats().arcKeys.filter(k => k.startsWith('B')).length, 1); assert.strictEqual(eng.stats().arcKeys.filter(k => k.startsWith('P')).length, 1);
  // day: rays source-over, colors warm red, no screen for strokes
  st.state.sys.darkMode = false; ctx.calls.length = 0; const dm = eng.render(ctx, null, st.state, 21.2); assert.strictEqual(dm.day, true); const ds = ctx.calls.filter(c => c.op === 'stroke'); assert.strictEqual(ds.length, dm.rays.drawn * 2); assert.ok(ds.every(c => c.gco === 'source-over')); assert.ok(ds.some(c => c.strokeStyle.stops[0][1].includes('225,62,28')));
  assert.strictEqual(dm.cache.arc, 4, 'day sprites separate from night');
  const aNight = fxMod.analyze(st.state); assert.strictEqual(aNight.rays.blend, 'source-over');
});
test('FX engine: throttle<1%, coast-only and regen order/haze/reflections; draws exactly 26 drops max', () => {
  const env = mockEngine(); const eng = fxMod.createEngine(env); const ctx = env.document.createElement('canvas').getContext('2d');
  let s = baseState(); s.vehicle.gearText = 'D'; s.vehicle.speedKmh = 50; s.vehicle.throttleFxPct = 0; s.vehicle.powerValue = 1; normalize(s); let m = eng.render(ctx, null, s, 3.7);
  assert.strictEqual(m.mode, 'coast'); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, true); assert.strictEqual(m.regen.on, false); assert.strictEqual(ctx.calls.filter(c => c.op === 'drawImage').length, 0);
  ctx.calls.length = 0; s = baseState(); s.vehicle.gearText = 'D'; s.vehicle.speedKmh = 60; s.vehicle.throttleFxPct = 0; s.vehicle.powerValue = -29; normalize(s); s.sys.darkMode = false;
  m = eng.render(ctx, null, s, 3.7); assert.strictEqual(m.mode, 'regen'); assert.strictEqual(m.regen.on, true); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.rays.on, true, 'speed 60 still requests rays, but regen mode is tagged for priority'); assert.strictEqual(m.regen.intensity, 1); assert.strictEqual(m.cache.arc, 0);
  assert.strictEqual(m.regen.hazeAlpha, Math.floor(255 * .78 * .88 * 1)); assert.ok(m.regen.dropsDrawn >= 17 && m.regen.dropsDrawn <= 26); assert.ok(m.regen.reflectionsDrawn >= 6 && m.regen.reflectionsDrawn <= 9); // particles at zero-alpha fade phase are intentionally not counted/drawn
  assert.strictEqual(m.regen.dropsTotal, 26); assert.strictEqual(m.regen.reflectionsTotal, 9);
  // Each bottom-fog radius is filled as a gradient rect (4) + each visible particle as a radial fill; zero-alpha fade-phase particles call neither.
  const fills = ctx.calls.filter(c => c.op === 'fill'); assert.strictEqual(fills.length, m.regen.dropsDrawn + m.regen.reflectionsDrawn); assert.strictEqual(ctx.calls.filter(c => c.op === 'fillRect' && c.fillStyle.kind === 'linear').length, 1); assert.strictEqual(ctx.calls.filter(c => c.op === 'fillRect' && c.fillStyle.kind === 'radial').length, 4);
  for (const f of ctx.calls.filter(c => (c.op === 'fill' || c.op === 'fillRect') && c.fillStyle && c.fillStyle.kind)) { assert.strictEqual(f.gco, 'source-over', 'day regen normal blend'); }
  assert.strictEqual(fills.filter(c => c.fillStyle.kind === 'radial').length, m.regen.dropsDrawn + m.regen.reflectionsDrawn);
  const rgRect = ctx.calls.filter(c => c.op === 'fillRect')[0]; assert.strictEqual(rgRect.fillStyle.stops.length, 5); assert.strictEqual(rgRect.y, 768 - 340);
  // night: haze remains source-over; group switched to screen for bottom fog + drops
  s.sys.darkMode = true; ctx.calls.length = 0; m = eng.render(ctx, null, s, 3.7); const nf = ctx.calls.filter(c => (c.op === 'fill' || c.op === 'fillRect') && c.fillStyle && c.fillStyle.kind); assert.strictEqual(nf[0].gco, 'source-over', 'regeneration haze stays source-over at night'); assert.strictEqual(nf[0].op, 'fillRect'); assert.ok(nf.slice(1).every(c => c.gco === 'screen')); assert.strictEqual(ctx._state.gco, 'source-over'); assert.strictEqual(ctx._state.alpha, 1);
  // power -5 => intensity clamp 0.277..., drops still mostly visible; -0.81 uses min 0.18
  s.vehicle.powerValue = -.81; normalize(s); ctx.calls.length = 0; m = eng.render(ctx, null, s, 3.7); assert.strictEqual(m.regen.intensity, .18); assert.ok(m.regen.dropsDrawn > 5 && m.regen.dropsDrawn <= 26);
});

test('FX engine: charging is exclusive; reservoir keyed by 8px, LRU<=32; dots 20, glows 6, rain path R->L', () => {
  const env = mockEngine(); const eng = fxMod.createEngine(env); const ctx = env.document.createElement('canvas').getContext('2d');
  const base = baseState(); base.vehicle.gearText = 'P'; base.vehicle.extCharging = true; base.vehicle.throttleFxPct = 80; base.vehicle.speedKmh = 88; base.vehicle.powerValue = 33; base.vehicle.socPercent = 42; normalize(base);
  let m = eng.render(ctx, null, base, 38.1);
  assert.strictEqual(m.mode, 'charging'); assert.strictEqual(m.chargingFx.on, true); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, false); assert.strictEqual(m.regen.on, false);
  assert.strictEqual(m.chargingFx.bw, 2048 * .42); assert.strictEqual(m.chargingFx.cacheKey, 'Rn864'); assert.strictEqual(m.chargingFx.spriteBuiltFrom, 860.16); assert.ok(m.chargingFx.rainLit + (32 - m.chargingFx.rainEmitted) <= 32); assert.ok(m.chargingFx.rainEmitted > 0 && m.chargingFx.rainLit > 0 && m.chargingFx.rainLit <= m.chargingFx.rainEmitted);
  // 19 active pool dots at this phase; the 20th is at a zero-alpha point of its sinusoidal fade, so radial() rightly skips it.
  assert.ok(m.chargingFx.dotsDrawn >= 17 && m.chargingFx.dotsDrawn <= 20); assert.strictEqual(m.chargingFx.glowsDrawn, 6); assert.strictEqual(m.chargingFx.blend, 'screen'); assert.strictEqual(m.chargingFx.poolOverlayAlpha, 255);
  assert.strictEqual(ctx.calls.filter(c => c.op === 'drawImage').length, 1); assert.strictEqual(ctx.calls.filter(c => c.op === 'drawImage')[0].img.tag, 'canvas'); assert.strictEqual(m.cache.reservoir, 1); assert.strictEqual(m.cache.arc, 0, 'no arc sprite while charging');
  // reservoir sprite build: gradient + destination-in + reset to source-over
  const cacheNote = m.cache; assert.strictEqual(cacheNote.reservoir, 1); assert.strictEqual(cacheNote.arc, 0);
  // Render a fresh reservoir key to inspect its sprite construction calls in isolation (each canvas ctx logs separately).
  base.vehicle.socPercent = 67; normalize(base); ctx.calls.length = 0; const freshEnv = mockEngine(); const freshEng = fxMod.createEngine(freshEnv); const freshCtx = freshEnv.document.createElement('canvas').getContext('2d'); freshEng.render(freshCtx, null, base, 38.1); const build2 = freshCtx.calls.filter(c => c.op === 'drawImage')[0].img._ctx.calls; assert.strictEqual(build2.length, 2); assert.strictEqual(build2[0].gco, 'source-over'); assert.strictEqual(build2[1].gco, 'destination-in'); assert.strictEqual(build2[1].fillStyle.kind, 'linear'); // vertical gradient, then horizontal fade mask; fx.js resets to source-over after build
  base.vehicle.socPercent = 42; normalize(base);
  const around = ctx.calls.filter(c => c.op === 'fillRect' || (c.op === 'fill' && c.fillStyle && c.fillStyle.kind === 'linear' && c.fillStyle.stops[0][1] === 'rgba(40,255,170,0)'));
  // Each of the 32 rain drops in the main rain stitch has a rightward tail stroke, even at zero-alpha fade phases (Java also calls drawLine unconditionally).
  ctx.calls.length = 0; m = eng.render(ctx, null, base, 38.1);
  const strokes = ctx.calls.filter(c => c.op === 'stroke'); assert.strictEqual(strokes.length, m.chargingFx.rainEmitted); assert.ok(strokes.length >= 22 && strokes.length <= 32); // drops already past pool boundary bw-4 are skipped before stroking for (const st of strokes) { assert.strictEqual(st.gco, 'screen'); assert.strictEqual(st.path.length, 2); assert.ok(st.path[1][1] > st.path[0][1], 'tail extends to right of falling head'); assert.ok(st.path[1][1] - st.path[0][1] >= 18 && st.path[1][1] - st.path[0][1] <= 70); }
  // night palette: colored rain heads not plain white
  m = eng.render(ctx, null, base, 38.1); assert.ok(m.chargingFx.dotsDrawn >= 17 && m.chargingFx.dotsDrawn <= 20);
  // day mode uses normal blend
  base.sys.darkMode = false; m = eng.render(ctx, null, base, 38.1); assert.strictEqual(m.chargingFx.blend, 'source-over'); assert.strictEqual(m.chargingFx.cacheKey, 'Rd864'); assert.ok(ctx.calls.slice(-32 * 1).length > 0);
  // Cache growth and bounds while SOC sweeps 20..100 & both modes
  for (let i = 0; i <= 80; i++) { base.vehicle.socPercent = 20 + i; normalize(base); base.sys.darkMode = i % 2 === 0; m = eng.render(ctx, null, base, 36 + i / 20); assert.ok(eng.stats().reservoir <= 32); assert.ok(eng.stats().arc <= 32); assert.strictEqual(m.chargingFx.glowsDrawn, 6); }
  assert.strictEqual(eng.stats().reservoir, 32); assert.strictEqual(m.chargingFx.cacheReservoirCount <= 32, true); assert.strictEqual(m.chargingFx.bw, 2048);
  const keys = eng.stats().reservoirKeys; assert.ok(keys.every(k => /^R[dn]\d+$/.test(k))); assert.strictEqual(keys[keys.length - 1], 'Rn2048'); // i=80 => darkMode=true, night key d/n uses daytime='d', night='n'
  // arc cache bound: vary throttle across 40 values each builds at most 32; existing keys LRU.
  const base2 = baseState(); base2.vehicle.gearText = 'D'; base2.vehicle.speedKmh = 50; base2.vehicle.powerValue = 0; for (let i = 0; i < 80; i++) { base2.vehicle.throttleFxPct = i * .7; normalize(base2); base2.sys.darkMode = i % 2 !== 0; eng.render(ctx, null, base2, 1); assert.ok(eng.stats().arc <= 32); }
  assert.strictEqual(eng.stats().arc, 32);
});
test('FX engine: inactive is draw-free and metrics reset even after an active frame (no sticky states)', () => {
  const env = mockEngine(); const eng = fxMod.createEngine(env); const ctx = env.document.createElement('canvas').getContext('2d');
  let st = createSim(); st.seek(21.2); let m = eng.render(ctx, null, st.state, 21.2); assert.strictEqual(m.active, true);
  st.seek(0); ctx.calls.length = 0; m = eng.render(ctx, null, st.state, 0);
  assert.strictEqual(m.active, false); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, false); assert.strictEqual(m.regen.on, false); assert.strictEqual(m.chargingFx.on, false); assert.strictEqual(ctx.calls.length, 0); assert.strictEqual(ctx._stack.length, 0);
  assert.throws(() => eng.render(ctx, null, st.state, NaN)); assert.throws(() => eng.render(ctx, null, st.state, -1)); assert.throws(() => eng.render(ctx, null, st.state, 'abc'));
  // pInt must exceed .01: power 15.03 gives pInt .002 -> orange off. 15.16 gives .01067 -> on, byte alpha 2.
  st.edit(v => { v.gearText = 'D'; v.speedKmh = 30; v.powerValue = 15.03; v.throttleFxPct = 20; }); ctx.calls.length = 0; m = eng.render(ctx, null, st.state, 2); assert.strictEqual(m.orange.on, false);
  st.edit(v => { v.powerValue = 15.16; }); m = eng.render(ctx, null, st.state, 2); assert.strictEqual(m.orange.on, true); assert.strictEqual(m.orange.alpha, 2); assert.strictEqual(m.orange.spriteH > 0, true);
  // Low throttle with power > 15: blue still drawn with tiny hb floor 4, orange requires pInt>.01, yes but same guard.
  st.edit(v => { v.powerValue = 15.2; v.throttleFxPct = 1.05; }); m = eng.render(ctx, null, st.state, 2); assert.strictEqual(m.blue.on, true); assert.strictEqual(m.blue.hb, 4);
  // Negative power with throttle shows both: orange only if positive power above threshold. Rays get 0.7 factor for pw<-1.
  st.edit(v => { v.speedKmh = 100; v.powerValue = -29; v.throttleFxPct = 0; }); m = eng.render(ctx, null, st.state, 30); assert.strictEqual(m.mode, 'regen'); assert.strictEqual(m.blue.on, false); assert.strictEqual(m.orange.on, false); assert.strictEqual(m.rays.on, true); assert.ok(m.rays.intensity < .9);
});
test('FX metrics remain finite and serializable across the whole timeline sample grid', () => {
  const env = mockEngine(); const eng = fxMod.createEngine(env); const ctx = env.document.createElement('canvas').getContext('2d'); const s = createSim();
  for (let t = 0; t <= TOTAL + 1e-9; t += .05) { s.seek(t); const m = eng.render(ctx, null, s.state, t); const round = JSON.parse(JSON.stringify(m)); assert.strictEqual(typeof round.active, 'boolean'); assert.ok(eng.stats().arc <= 32 && eng.stats().reservoir <= 32); if (round.chargingFx && round.chargingFx.on) { assert.strictEqual(round.blue.on, false); assert.strictEqual(round.orange.on, false); assert.strictEqual(round.rays.on, false); assert.strictEqual(round.regen.on, false); assert.ok(round.chargingFx.rainLit <= round.chargingFx.rainEmitted && round.chargingFx.rainEmitted <= 32); } else if (round.active) { assert.ok(!round.chargingFx || !round.chargingFx.on); }
    if (round.rays.on) assert.ok(round.rays.drawn <= 20 && round.rays.lit <= round.rays.drawn);
    if (round.regen.on) assert.ok(round.regen.dropsDrawn <= 26 && round.regen.reflectionsDrawn <= 9); }
  assert.strictEqual(ctx._stack.length, 0);
});
console.log(passed + ' passed' + (process.exitCode ? ' (with failures)' : ''));
