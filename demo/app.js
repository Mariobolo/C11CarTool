'use strict';
/* C11Suite 驾驶动效演示台 · 交互、统一时钟、导出。无网络请求、无车辆接口。 */
(function () {
  const $ = id => document.getElementById(id);
  const setText = (el, text) => { if (el && el.textContent !== text) el.textContent = text; };
  const setHTML = (el, html) => { if (el && el.innerHTML !== html) el.innerHTML = html; };
  const qp = new URLSearchParams(location.search);
  const clone = window.C11Sim.clone;
  const reduceMotion = !!(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);

  let engine, reqAnimationFrame = window.requestAnimationFrame.bind(window);
  try { engine = window.C11Fx.createEngine(window); }
  catch (e) { showFatal('无法初始化 Canvas 渲染引擎：' + e.message); return; }

  const sim = window.C11Sim.createSim();
  const darkOverride = qp.get('day') === '1' ? false : null;
  if (darkOverride !== null) sim.state.sys.darkMode = false;

  let selected = TMAP[qp.get('theme')] ? qp.get('theme') : 'default';
  let view = qp.get('view') === 'grid' ? 'grid' : 'single';
  let showMap = qp.get('map') === '0' ? false : true;
  let lastMetrics = null;
  let rafId = 0, lastFrameTs = null;
  let framesDrawn = 0;
  const errors = [];
  const chapterColors = ['#88b9ff', '#6ad2ff', '#63e7cb', '#ffd071', '#ffac6d', '#b7a5ff', '#5be3a3', '#4eebd9'];

  function showFatal(message) {
    const box = $('fatal'); if (box) { box.textContent = message; box.classList.remove('hidden'); }
  }
  window.addEventListener('error', e => { errors.push({ message: String(e.message || e.error), line: e.lineno, col: e.colno }); });
  window.addEventListener('unhandledrejection', e => { errors.push({ message: String(e.reason) }); });

  // ---------- Canvas paint (theme static layers + injected-clock FX) ----------
  function paintTo(canvas, theme, state, nowSec, mapEnabled) {
    const ctx = canvas.getContext('2d', { alpha: true });
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalAlpha = 1; ctx.globalCompositeOperation = 'source-over'; ctx.filter = 'none';
    ctx.clearRect(0, 0, 2048, 768);
    const clear = theme.id === 'minimal_clear' || theme.id === 'full_clear';
    let metric = null;
    if (clear) {
      if (mapEnabled) drawMap(ctx);
      else { ctx.fillStyle = state.sys.darkMode === false ? '#d6e0ec' : '#080d14'; ctx.fillRect(0, 0, 2048, 768); }
    } else { ctx.fillStyle = '#05080e'; ctx.fillRect(0, 0, 2048, 768); }
    // 与 Android DashboardOverlay 的主题节点顺序一致：先绘制背景/面板，遇到首个 text 节点前调用 FX，再绘制文本与车模/芯片。
    let fxDone = false;
    for (const layer of theme.layers || []) {
      if (!fxDone && layer.type === 'text') { metric = engine.render(ctx, theme, state, nowSec); fxDone = true; }
      drawLayer(ctx, theme, layer, state, nowSec);
    }
    if (!fxDone) metric = engine.render(ctx, theme, state, nowSec);
    ctx.restore();
    framesDrawn++;
    return metric;
  }

  // ---------- Build dynamic buttons ----------
  function buildChapters() {
    const host = $('chapters');
    sim.chapters.forEach((ch, i) => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'chapter'; b.dataset.chapter = ch.id;
      b.style.setProperty('--c', chapterColors[i % chapterColors.length]);
      b.title = ch.desc;
      const num = document.createElement('span'); num.className = 'cnum'; num.textContent = ch.num + ' / ' + ch.duration.toFixed(1) + 's';
      const name = document.createElement('span'); name.className = 'cname'; name.textContent = ch.name;
      b.append(num, name);
      b.addEventListener('click', () => { sim.selectChapter(ch.id); sim.play(); lastFrameTs = null; renderAll(); });
      host.appendChild(b);
    });
  }
  function buildPresets() {
    const host = $('presets');
    Object.keys(sim.presetLabels).forEach(name => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'preset-btn'; b.dataset.preset = name; b.textContent = sim.presetLabels[name];
      b.title = '手动静态预设：' + name;
      b.addEventListener('click', () => { sim.setPreset(name); syncControls(); renderAll(); });
      host.appendChild(b);
    });
  }

  // ---------- Playback clock ----------
  function tickClock(ts) {
    if (sim.playing) {
      if (lastFrameTs === null) lastFrameTs = ts;
      // 暂停后继续或标签页恢复时，不把后台停留时间一次性补进剧本。
      const dt = Math.min(0.2, Math.max(0, (ts - lastFrameTs) / 1000));
      lastFrameTs = ts;
      const wasPlaying = sim.playing;
      const ended = sim.tick(dt);
      renderAll();
      if (wasPlaying && !sim.playing) { /* 已到终点且未循环：保留最后帧，播放键回到可点击状态 */ }
      void ended;
    } else { lastFrameTs = null; }
    rafId = reqAnimationFrame(tickClock);
  }
  document.addEventListener('visibilitychange', () => { lastFrameTs = null; if (!document.hidden) renderAll(); });

  function fmtTime(t) {
    const safe = Math.max(0, +t || 0);
    const m = Math.floor(safe / 60), s = Math.floor(safe % 60), cs = Math.floor((safe * 100) % 100);
    return String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0') + '.' + String(cs).padStart(2, '0');
  }
  const PLAY_ICON = '<path d="M6 3.6v10.8c0 .8.9 1.3 1.6.9l8.6-5.4c.7-.4.7-1.4 0-1.8L7.6 2.7C6.9 2.3 6 2.8 6 3.6Z"/>';
  const PAUSE_ICON = '<rect x="4.5" y="3" width="3.6" height="12" rx="1"/><rect x="10" y="3" width="3.6" height="12" rx="1"/>';

  // ---------- UI sync ----------
  function syncThemeUI() {
    document.querySelectorAll('.theme-tab').forEach(b => {
      const on = b.dataset.theme === selected;
      b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false');
    });
    $('btnGrid').classList.toggle('on', view === 'grid'); $('btnGrid').setAttribute('aria-pressed', view === 'grid' ? 'true' : 'false');
    $('btnMap').classList.toggle('on', showMap); $('btnMap').setAttribute('aria-pressed', showMap ? 'true' : 'false');
    $('singleWrap').classList.toggle('hidden', view !== 'single');
    $('overview').classList.toggle('hidden', view !== 'grid');
    document.querySelectorAll('.overview figure').forEach(f => f.classList.toggle('selected', f.dataset.theme === selected));
    const isDay = sim.state.sys.darkMode === false;
    setText($('btnDay'), isDay ? '日间' : '夜间');
    $('btnDay').title = '切换昼夜主题调色板（当前' + (isDay ? '日间' : '夜间') + '）';
    $('btnDay').classList.toggle('on', isDay);
  }
  function syncPlayback() {
    const t = sim.currentTime;
    setText($('clockNow'), fmtTime(t));
    setText($('clockTotal'), '/ ' + fmtTime(sim.total));
    if (document.activeElement !== $('seek') || sim.playing) $('seek').value = String(t);
    $('seek').style.setProperty('--fill', (t / sim.total * 100).toFixed(2) + '%');
    $('seek').setAttribute('aria-valuetext', fmtTime(t) + '，' + (sim.playing ? '播放中' : '暂停'));
    const playing = sim.playing;
    const playIcon = $('btnPlay').querySelector('svg');
    if (playIcon) { const icon = playing ? PAUSE_ICON : PLAY_ICON; if (playIcon.dataset.icon !== icon) { playIcon.innerHTML = icon; playIcon.dataset.icon = icon; } } // 只替换 svg 内部图形，保留图标容器
    $('btnPlay').setAttribute('aria-label', playing ? '暂停时间线' : (sim.mode === 'manual' ? '从当前位置恢复播放时间线' : '播放时间线'));
    $('btnPlay').title = playing ? '暂停' : '播放';
    const manualPill = $('manualPill');
    if (sim.mode === 'manual') { setText(manualPill, '手动接管 · 定格'); manualPill.className = 'pill amber'; }
    else if (playing) { setText(manualPill, '自动时间线'); manualPill.className = 'pill green'; }
    else { setText(manualPill, '自动时间线 · 暂停'); manualPill.className = 'pill blue'; }
    $('rateBox').querySelectorAll('[data-rate]').forEach(b => { const on = Math.abs(+b.dataset.rate - sim.rate) < 1e-9; b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false'); });
    $('chkLoop').checked = sim.loop;
    document.querySelectorAll('.chapter').forEach(b => {
      const active = sim.mode !== 'manual' && b.dataset.chapter === sim.chapters[window.C11Sim.chapterAt(t)].id;
      b.classList.toggle('on', active);
      if (active) b.setAttribute('aria-current', 'step'); else b.removeAttribute('aria-current');
    });
    if (sim.mode === 'manual') {
      setText($('sceneTitle'), '手动接管');
      $('sceneTitle').style.setProperty('--note-c', '#ffd071');
      setText($('sceneDesc'), '时间线已暂停并被手动参数替代；当前是静态手动帧，转向灯、故障呼吸与车模呼吸按亮相位显示。再次播放或选择章节即可回到剧本。');
    } else {
      const ch = sim.chapters[window.C11Sim.chapterAt(t)];
      const i = sim.chapters.indexOf(ch);
      setText($('sceneTitle'), ch.num + ' · ' + ch.name + '  ' + fmtTime(t - ch.start) + ' / ' + ch.duration.toFixed(1) + 's');
      $('sceneTitle').style.setProperty('--note-c', chapterColors[i % chapterColors.length]);
      setText($('sceneDesc'), ch.desc);
    }
    $('sceneNote').style.setProperty('--note-c', sim.mode === 'manual' ? '#ffd071' : chapterColors[window.C11Sim.chapterAt(t) % chapterColors.length]);
  }
  const rangeOutText = {
    rSpeed: v => Math.round(v.speedKmh) + '<small>km/h</small>',
    rPower: v => (v.powerValue > 0 ? '+' : '') + v.powerValue.toFixed(1) + '<small>kW</small>',
    rThr: v => Math.round(v.throttleFxPct) + '<small>%</small>',
    rSoc: v => v.socPercent.toFixed(1) + '<small>%</small>',
    rSteer: v => (v.steeringAngle > 0 ? '+' : '') + Math.round(v.steeringAngle) + '<small>°</small>',
    rOut: v => v.outsideTempC.toFixed(1) + '<small>°C</small>'
  };
  const rangeMap = { rSpeed: 'speedKmh', rPower: 'powerValue', rThr: 'throttleFxPct', rSoc: 'socPercent', rSteer: 'steeringAngle', rOut: 'outsideTempC' };
  function syncControls() {
    // 与 syncTelemetry 同理：某些驱动角必须为数字，直接兜底，避免 UI 刷新遮住整帧。
    const raw = sim.state.vehicle;
    const v = Object.assign({}, raw, {
      speedKmh: +raw.speedKmh || 0, powerValue: +raw.powerValue || 0, throttleFxPct: +raw.throttleFxPct || 0,
      socPercent: +raw.socPercent || 0, steeringAngle: +raw.steeringAngle || 0, outsideTempC: +raw.outsideTempC || 0
    });
    for (const id of Object.keys(rangeMap)) {
      const el = $(id), val = v[rangeMap[id]];
      if (el && el.value !== String(val)) el.value = String(val);
      if (el) { const pct = (val - +el.min) / (+el.max - +el.min) * 100; el.style.setProperty('--fill', Math.max(0, Math.min(100, pct)).toFixed(2) + '%'); el.setAttribute('aria-valuetext', el.getAttribute('aria-label') + ' ' + rangeOutText[id](v).replace(/<[^>]+>/g, ' ')); }
      setHTML($('o' + id.slice(1)), rangeOutText[id](v));
    }
    if ($('sGear').value !== v.gearText) $('sGear').value = v.gearText;
    const turn = v.hazardOn ? 'hazard' : (v.leftTurnOn ? 'left' : (v.rightTurnOn ? 'right' : 'off'));
    if ($('sTurn').value !== turn) $('sTurn').value = turn;
    $('sFault').value = String(Math.min(2, v.faultCount));
    $('cLock').checked = !!v.locked; $('cReady').checked = !!v.isReady; $('cBrake').checked = v.brakeLampText === '开'; $('cDoor').checked = !!v.anyDoorOpen;
    if ($('cCharge')) $('cCharge').checked = !!v.extCharging;
  }
  function syncTelemetry(m) {
    if (!m) return;
    const i = m.inputs;
    setText($('tSpeed'), String(Math.round(i.speedKmh)));
    setText($('tPower'), (i.powerKw > 0 ? '+' : '') + i.powerKw.toFixed(1));
    setText($('tThr'), Math.round(i.throttlePct) + '%');
    setText($('tSoc'), i.socPct.toFixed(1) + '%');
    const MODE_NAMES = { charging: '充电独占 · 驾驶通道停用', 'power-drive': '驱动 · 蓝弧 + 功率橙弧', throttle: '驱动 · 蓝白油门弧', coast: '滑行 · 速度透视射线', regen: '动能回收 · 绿色回升雨', 'brake-low': '低速 / 低功率区间' };
    setText($('fxMode'), m.active ? (MODE_NAMES[m.mode] || '驱动动效') : '空闲 · 未进入任何 FX 通道');
    const dk = m.day;
    const b = m.blue, o = m.orange, r = m.rays, g = m.regen, c = m.chargingFx;
    $('fxBlue').classList.toggle('on', !!b.on); setText($('vBlue'), b.on ? 'ON' : 'OFF');
    setHTML($('dBlue'), b.on ? ('弧高 h = 240·th<sup>0.9</sup> = <b>' + b.hLogical.toFixed(1) + ' px</b> → hb = ' + b.hb + '<br>512×192 羽化精灵，全屏拉伸') : '条件：非充电 且 油门 > 1%');
    $('fxOrange').classList.toggle('on', !!o.on); setText($('vOrange'), o.on ? 'ON' : 'OFF');
    setHTML($('dOrange'), o.on ? ('pInt = ' + (o.pInt * 100).toFixed(1) + '% → source-over α ' + o.alpha + '/255<br>高度 = 0.8h → hb = ' + o.hb + ' px') : '条件：油门 > 1% 且 功率 > 15 kW');
    $('fxRays').classList.toggle('on', !!r.on); setText($('vRays'), r.on ? 'ON' : 'OFF');
    setHTML($('dRays'), r.on ? ('本帧 ' + (r.drawn || 0) + ' / 20 条点亮 · 强度 ' + r.intensity.toFixed(3) + '<br>' + (dk ? '日间 source-over · 实线暖橙' : '夜间 SCREEN · 外层 6.2 + 内芯 2.3')) : '条件：速度 > 4 km/h（充电时停用）');
    $('fxRegen').classList.toggle('on', !!g.on); setText($('vRegen'), g.on ? 'ON' : 'OFF');
    setHTML($('dRegen'), g.on ? ('底雾 + 回升雨珠 ' + (g.dropsDrawn || 0) + ' / 26 · 倒影 ' + (g.reflectionsDrawn || 0) + ' / 9<br>强度 ' + g.intensity.toFixed(3) + ' · ' + (dk ? '日间 source-over（雾为正常叠绘）' : '夜间 SCREEN（底雾正常叠绘）')) : '条件：非充电 且 功率 < −0.8 kW');
    $('fxCharge').classList.toggle('on', !!c.on); setText($('vCharge'), c.on ? '独占' : 'OFF');
    setHTML($('dCharge'), c.on ? ('蓄能池宽 <b>' + c.bw.toFixed(1) + ' px</b>（SOC ' + c.socScale.toFixed(1) + '%）· 强度 ' + c.intensity.toFixed(3) + '<br>右→左雨滴：路径内 ' + (c.rainEmitted || 0) + ' / 32 · 点亮 ' + (c.rainLit || 0) + ' · 池内光点 ' + (c.dotsDrawn || 0) + ' / 20 · 柔光 ' + (c.glowsDrawn || 0) + ' / 6') : '条件：extCharging = true（本演示中纯模拟）');
    const stats = engine.stats();
    let cacheText = '精灵缓存（本页全局）：弧 ' + stats.arc + ' / 32 · 蓄能池 ' + stats.reservoir + ' / 32';
    if (c.on) cacheText += ' · 当前池键 ' + c.cacheKey + '（以 8 px 取整）';
    setText($('cacheNote'), cacheText);
  }

  function renderAll() {
    const nowSec = sim.currentTime;
    const current = TMAP[selected];
    lastMetrics = paintTo($('single'), current, sim.state, nowSec, showMap);
    if (view === 'grid') T.forEach(th => paintTo($('cv_' + th.id), th, sim.state, nowSec, showMap));
    syncThemeUI(); syncTelemetry(lastMetrics); syncControls(); syncPlayback(); syncExportAvailability();
  }
  function renderLight() { // manual/day/view changes without resetting playback state
    lastMetrics = paintTo($('single'), TMAP[selected], sim.state, sim.currentTime, showMap);
    if (view === 'grid') T.forEach(th => paintTo($('cv_' + th.id), th, sim.state, sim.currentTime, showMap));
    syncThemeUI(); syncTelemetry(lastMetrics); syncControls(); syncPlayback(); syncExportAvailability();
  }

  // ---------- Theme / view / day ----------
  function setTheme(id) { if (!TMAP[id]) return false; selected = id; view = 'single'; renderLight(); return true; }
  function setOverview(on) { view = on ? 'grid' : 'single'; renderLight(); return true; }
  function setDay(day) {
    sim.state.sys.darkMode = !day;
    if (sim.mode === 'timeline') sim.applyTimeline(sim.currentTime); else window.C11Sim.normalize(sim.state, true);
    renderLight();
  }
  document.querySelectorAll('.theme-tab').forEach(b => b.addEventListener('click', () => setTheme(b.dataset.theme)));
  $('btnGrid').addEventListener('click', () => { setOverview(view !== 'grid'); });
  $('btnMap').addEventListener('click', () => { showMap = !showMap; $('btnMap').textContent = showMap ? '模拟地图' : '纯色衬底'; renderLight(); });
  $('btnDay').addEventListener('click', () => { $('btnDay').blur(); setDay(sim.state.sys.darkMode !== false); }); // 夜间→日间，日间→夜间

  // ---------- Transport events ----------
  $('btnPlay').addEventListener('click', () => {
    if (sim.playing) sim.pause(); else sim.play();
    lastFrameTs = null; renderAll();
  });
  $('seek').addEventListener('input', e => { const wasPlaying = sim.playing; sim.seek(+e.target.value); if (wasPlaying) sim.play(); lastFrameTs = null; renderAll(); }); // 拖动时保持原本的播放/暂停状态；手动接管拖动后仍停表
  $('seek').addEventListener('change', e => { renderAll(); });
  $('btnReset').addEventListener('click', () => { sim.reset(); lastFrameTs = null; renderAll(); });
  $('rateBox').addEventListener('click', e => { const b = e.target.closest('[data-rate]'); if (!b) return; sim.rate = +b.dataset.rate; renderAll(); });
  $('chkLoop').addEventListener('change', e => { sim.loop = !!e.target.checked; renderAll(); });

  // ---------- Manual inputs: first edit pauses timeline, never overwritten ----------
  Object.keys(rangeMap).forEach(id => {
    $(id).addEventListener('input', e => {
      const val = +e.target.value; if (!isFinite(val)) return;
      sim.edit(v => { v[rangeMap[id]] = val; });
      lastFrameTs = null; renderLight();
    });
  });
  $('sGear').addEventListener('change', e => { const value = e.target.value; sim.edit(v => { v.gearText = value; v.extCharging = false; }); renderLight(); });
  $('sTurn').addEventListener('change', e => {
    const tr = e.target.value;
    sim.edit(v => { v.leftTurnOn = tr === 'left' || tr === 'hazard'; v.rightTurnOn = tr === 'right' || tr === 'hazard'; v.hazardOn = tr === 'hazard'; });
    renderLight();
  });
  $('sFault').addEventListener('change', e => { const n = +e.target.value; sim.edit(v => { v.faultCount = n; }); renderLight(); });
  $('cLock').addEventListener('change', e => { const on = e.target.checked; sim.edit(v => { v.locked = on; }); renderLight(); });
  $('cReady').addEventListener('change', e => { const on = e.target.checked; sim.edit(v => { v.isReady = on; }); renderLight(); });
  $('cBrake').addEventListener('change', e => { const on = e.target.checked; sim.edit(v => { v.brakeLampText = on ? '开' : '关'; }); renderLight(); });
  $('cDoor').addEventListener('change', e => { const on = e.target.checked; sim.edit(v => { v.anyDoorOpen = on; }); renderLight(); });
  if ($('cCharge')) $('cCharge').addEventListener('change', e => {
    const on = e.target.checked;
    // 全部为虚构模拟：开启充电时进入驻车充电通道；关闭时回到轻踩油门的城市驱动底态，便于对照蓝弧。
    sim.edit(v => {
      if (on) { v.extCharging = true; v.anyDoorOpen = false; v.powerValue = Math.max(7.2, Math.abs(v.powerValue)); if (v.socPercent < 1) v.socPercent = 30; v.steeringAngle = 0; }
      else { v.extCharging = false; v.gearText = 'D'; v.speedKmh = 12; v.throttleFxPct = 18; v.powerValue = 7.2; }
    });
    renderLight();
  });

  // ---------- Exports (local browser only) ----------
  function downloadBlob(blob, name) {
    const a = document.createElement('a'); const url = URL.createObjectURL(blob);
    a.href = url; a.download = name; a.style.display = 'none';
    document.body.appendChild(a); a.click();
    setTimeout(() => { URL.revokeObjectURL(url); a.remove(); }, 8000);
  }
  let tipTimer = 0;
  function setTip(msg, kind) { const tip = $('exportTip'); tip.textContent = msg; tip.className = 'export-tip' + (kind ? ' ' + kind : ''); clearTimeout(tipTimer); }
  function baseName() {
    const mode = sim.mode === 'manual' ? 'manual' : sim.chapters[window.C11Sim.chapterAt(sim.currentTime)].id;
    return 'c11suite-driving-' + mode + '-t' + Math.round(sim.currentTime * 100) / 100;
  }
  function exportPng(grid) {
    try {
      const cv = document.createElement('canvas');
      if (grid) {
        cv.width = 2048; cv.height = 768; // 2×2 满幅：每格 1024×384，比例与 2048×768 仪表一致，无黑边。
        const c = cv.getContext('2d'); c.fillStyle = '#05080e'; c.fillRect(0, 0, cv.width, cv.height);
        c.imageSmoothingEnabled = true; c.imageSmoothingQuality = 'high';
        T.forEach((th, i) => { const tmp = document.createElement('canvas'); tmp.width = 2048; tmp.height = 768; paintTo(tmp, th, sim.state, sim.currentTime, showMap); c.drawImage(tmp, (i % 2) * 1024, Math.floor(i / 2) * 384, 1024, 384); });
      } else { cv.width = 2048; cv.height = 768; paintTo(cv, TMAP[selected], sim.state, sim.currentTime, showMap); }
      const name = 'c11suite-driving-' + (grid ? 'grid' : selected) + '-' + baseName().replace('c11suite-driving-', '') + '.png';
      const token = ++pngToken;
      cv.toBlob(blob => {
        if (token !== pngToken) return;
        if (!blob) { setTip('PNG 导出失败：浏览器未生成图像数据。', 'err'); return; }
        downloadBlob(blob, name);
        lastPng = { name: name, bytes: blob.size, width: cv.width, height: cv.height };
        setTip('已生成并提交下载 ' + name + '（' + cv.width + '×' + cv.height + '，' + Math.round(blob.size / 1024) + ' KB）。', 'ok');
      }, 'image/png');
    } catch (e) { setTip('PNG 导出失败：' + e.message, 'err'); }
  }
  let pngToken = 0, lastPng = null;
  $('btnPng').addEventListener('click', () => exportPng(false));
  $('btnGridPng').addEventListener('click', () => exportPng(true));

  // MediaRecorder only when the browser advertises a WebM encoder. The canvas is sampled at 30 fps with a dedicated export clock.
  let recordMime = '';
  if (typeof MediaRecorder !== 'undefined' && typeof HTMLCanvasElement.prototype.captureStream === 'function') {
    recordMime = ['video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm'].find(m => { try { return MediaRecorder.isTypeSupported(m); } catch (e) { return false; } }) || '';
  }
  let recorder = null;
  const recordState = { busy: false, chapter: '', mime: recordMime, lastRenderedAt: 0, lastBytes: 0, frames: 0, error: '' };
  function syncExportAvailability() {
    const btn = $('btnWebm'); if (!btn) return;
    const manual = sim.mode === 'manual';
    btn.disabled = !!recorder || !recordMime || manual;
    if (recorder) btn.title = '正在录制，请保持本页在前台'; else if (manual) btn.title = '手动接管时没有剧本可录；请先播放或选择章节'; else if (!recordMime) btn.title = '当前浏览器不支持 MediaRecorder / captureStream WebM'; else btn.title = '录制当前章节的模拟时间线（' + sim.chapters[window.C11Sim.chapterAt(sim.currentTime)].duration.toFixed(1) + ' 秒）';
    btn.classList.toggle('rec', !!recorder);
    const label = $('webmLabel'); if (label) setText(label, recorder ? '录制中 · ' + recordState.chapter + '…' : '录制本章 WebM');
    if (!recorder && !recordMime && !recordState.error) setTip('当前浏览器不支持 WebM 录制；PNG 导出仍可用。', 'err');
  }
  function startWebm() {
    if (recorder) return;
    if (sim.mode === 'manual') { setTip('手动接管状态没有连续剧本，请先播放时间线或点击章节后再录制本章 WebM。', 'err'); return; }
    if (!recordMime) { setTip('当前浏览器不支持 MediaRecorder WebM 导出。', 'err'); return; }
    const ch = sim.chapters[window.C11Sim.chapterAt(sim.currentTime)];
    const theme = TMAP[selected], map = showMap, dayFlag = sim.state.sys.darkMode;
    const ex = window.C11Sim.createSim(); ex.state.sys.darkMode = dayFlag;
    // 独立录制 canvas 与独立剧本时钟；不打断主页面正在播放的时间线。
    const cap = document.createElement('canvas'); cap.width = 2048; cap.height = 768; cap.setAttribute('aria-hidden', 'true');
    cap.style.cssText = 'position:fixed;left:-10000px;top:0;width:2048px;height:768px;pointer-events:none;opacity:0.001;';
    document.body.appendChild(cap);
    ex.currentTime = ch.start; ex.applyTimeline(ch.start);
    paintTo(cap, theme, ex.state, ch.start, map);
    const stream = cap.captureStream(30);
    let rec;
    try { rec = new MediaRecorder(stream, { mimeType: recordMime, videoBitsPerSecond: 8000000 }); }
    catch (e) {
      stream.getTracks().forEach(t => t.stop()); cap.remove();
      recordState.error = e.message; setTip('无法启动 WebM 录制：' + e.message, 'err'); return;
    }
    const chunks = [];
    recorder = rec; recordState.busy = true; recordState.chapter = ch.id; recordState.error = ''; recordState.lastRenderedAt = ch.start; recordState.frames = 0; recordState.lastBytes = 0;
    rec.ondataavailable = e => { if (e.data && e.data.size) chunks.push(e.data); };
    rec.onerror = e => { recordState.error = (e.error && e.error.name) || 'MediaRecorder error'; setTip('WebM 录制错误：' + recordState.error, 'err'); };
    rec.onstop = () => {
      stream.getTracks().forEach(t => t.stop()); cap.remove(); recorder = null; recordState.busy = false;
      const blob = new Blob(chunks, { type: recordMime.split(';')[0] || 'video/webm' });
      recordState.lastBytes = blob.size;
      const name = 'c11suite-driving-' + ch.id + '-' + theme.id + '.webm';
      if (blob.size < 64) { setTip('WebM 录制未产生有效数据（' + blob.size + ' B）；浏览器可能不支持 canvas 视频编码。', 'err'); syncExportAvailability(); return; }
      downloadBlob(blob, name); recordState.lastName = name;
      setTip('已录制 ' + ch.num + ' ' + ch.name + '（' + ch.duration.toFixed(1) + ' 秒 · ' + recordMime + ' · ' + Math.round(blob.size / 1024) + ' KB），已提交下载 ' + name + '。', 'ok');
      syncExportAvailability();
    };
    rec.start(200);
    setTip('正在实时录制本章 ' + ch.name + '：' + ch.duration.toFixed(1) + ' 秒，请保持页面在前台。', '');
    syncExportAvailability();
    const t0 = performance.now();
    function step(now) {
      if (recorder !== rec) return;
      const elapsed = Math.max(0, (now - t0) / 1000);
      const tt = ch.start + Math.min(ch.duration, elapsed);
      ex.currentTime = tt; ex.applyTimeline(tt);
      paintTo(cap, theme, ex.state, tt, map);
      recordState.lastRenderedAt = tt; recordState.frames++;
      if (elapsed >= ch.duration) {
        // 保留末端帧片刻，再请求封装器收尾。
        setTimeout(() => { if (recorder === rec && rec.state === 'recording') { try { rec.requestData(); rec.stop(); } catch (e) { recordState.error = e.message; } } }, 140);
        return;
      }
      requestAnimationFrame(step);
    }
    requestAnimationFrame(step);
  }
  $('btnWebm').addEventListener('click', startWebm);

  // ---------- URL state (new deterministic params + legacy preview compatibility) ----------
  function applyUrl() {
    let manual = false;
    const preset = qp.get('preset');
    const scene = qp.get('scene');
    if (preset && sim.presetDefs[preset]) { sim.setPreset(preset); manual = true; }
    else {
      sim.mode = 'timeline'; if (scene && window.C11Sim.chapterIndex(scene) >= 0) sim.selectChapter(scene); else sim.currentTime = 0;
      if (qp.has('t') && qp.get('t') !== '' && isFinite(+qp.get('t'))) sim.currentTime = window.C11Sim.clamp(+qp.get('t'), 0, sim.total);
      sim.applyTimeline(sim.currentTime);
    }
    sim.forceLit = qp.get('freeze') === '1';
    const edit = fn => { manual = true; sim.edit(fn); };
    // legacy turn= left/right/hazard, steer=deg, door=1, unlock=1
    const tr = qp.get('turn'); if (tr && ['off', 'left', 'right', 'hazard'].includes(tr)) edit(v => { v.leftTurnOn = tr === 'left' || tr === 'hazard'; v.rightTurnOn = tr === 'right' || tr === 'hazard'; v.hazardOn = tr === 'hazard'; });
    if (qp.get('steer') != null && qp.get('steer') !== '' && isFinite(+qp.get('steer'))) { const steer = +qp.get('steer'); edit(v => { v.steeringAngle = steer; }); }
    if (qp.get('unlock') === '1') edit(v => { v.locked = false; });
    if (qp.get('door') === '1') edit(v => { v.anyDoorOpen = true; });
    const lamps = qp.get('lamps'); if (lamps) {
      const ls = lamps.split(',');
      edit(v => {
        if (ls.includes('fault')) { v.faultCount = 2; if (!qp.get('turn')) v.hazardOn = true; }
        if (ls.includes('brake')) v.brakeLampText = '开';
        if (ls.includes('regen')) { v.extCharging = false; v.powerValue = -12; if (v.gearText === 'P' || v.gearText === 'N') { v.gearText = 'D'; v.speedKmh = 36; v.throttleFxPct = 0; } }
        if (ls.includes('charge')) { v.extCharging = true; v.powerValue = 7.2; }
      });
    }
    if (manual) sim.forceLit = true; // manual frames deliberately freeze pulse / blink at lit phase
    if (qp.get('rate') === '0.5' || qp.get('rate') === '1') sim.rate = +qp.get('rate');
    const wantsPlay = qp.get('playing') === '1' ? true : qp.get('paused') === '1' ? false : !sim.forceLit && !manual && !reduceMotion;
    if (sim.forceLit && !manual) sim.applyTimeline(sim.currentTime);
    sim.playing = wantsPlay; lastFrameTs = null;
    if (qp.get('loop') === '0') sim.loop = false; else if (qp.get('loop') === '1') sim.loop = true;
    if (qp.get('bare') === '1') document.body.classList.add('bare');
  }

  buildChapters(); buildPresets(); applyUrl(); syncThemeUI(); $('btnMap').textContent = showMap ? '模拟地图' : '纯色衬底';
  renderAll();
  // rAF drives both the main timeline and DOM updates while playing; paused/manual frames are drawn only on change.
  rafId = reqAnimationFrame(tickClock);
  window.__c11demo = {
    version: '1.0.0',
    getState: () => clone({ vehicle: sim.state.vehicle, sys: sim.state.sys, param: sim.state.param }),
    getUi: () => ({ selected, view, showMap, bare: document.body.classList.contains('bare'), playing: sim.playing, mode: sim.mode, currentTime: sim.currentTime, rate: sim.rate, loop: sim.loop, forceLit: !!sim.forceLit, chapter: sim.mode === 'manual' ? null : sim.chapters[window.C11Sim.chapterAt(sim.currentTime)].id, total: sim.total, framesDrawn, errors: errors.slice(), export: { recordMime, recordBusy: !!recorder, recordChapter: recordState.chapter, recordLastRenderedAt: recordState.lastRenderedAt, recordBytes: recordState.lastBytes, recordError: recordState.error, lastPng }, fonts: { status: document.fonts.status, noto: document.fonts.check('500 20px "Noto Sans SC"'), barlow: document.fonts.check('600 24px "Barlow Condensed"') }, canvas: [$('single').width, $('single').height] }),
    getMetrics: () => ({ metrics: clone(lastMetrics), stats: engine.stats() }),
    // Programmatic controls mirror the actual buttons (used for deterministic verification / local scripting).
    play: () => { sim.play(); lastFrameTs = null; renderLight(); return true; },
    pause: () => { sim.pause(); lastFrameTs = null; renderLight(); return false; },
    seek: t => { sim.pause(); sim.seek(+t); lastFrameTs = null; renderLight(); return sim.currentTime; },
    selectChapter: id => { if (!sim.selectChapter(id)) return false; renderLight(); return true; },
    setTheme: id => setTheme(id),
    setOverview: on => setOverview(!!on),
    setDay: day => setDay(!!day),
    setRate: r => { if (r === 0.5 || r === 1) { sim.rate = r; renderLight(); } return sim.rate; },
    setPreset: name => { if (!sim.setPreset(name)) return false; renderLight(); return true; },
    getChapters: () => clone(sim.chapters)
  };
  // Load local fonts explicitly (canvas text does not always trigger CSS font loading); repaint once ready.
  if (document.fonts && document.fonts.load) {
    Promise.all([document.fonts.load('500 20px "Noto Sans SC"'), document.fonts.load('500 16px "Barlow Condensed"'), document.fonts.load('600 24px "Barlow Condensed"')]).then(() => document.fonts.ready).then(() => { renderLight(); document.documentElement.dataset.fontsReady = '1'; }).catch(e => { errors.push({ message: 'font: ' + e.message }); renderLight(); });
  }
})();
