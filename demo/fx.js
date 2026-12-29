'use strict';
/*
 * C11Suite 驾驶动效演示台 · 浏览器近似渲染器
 * 数值、阈值、粒子数、绘制顺序与调色板以自有 DashboardFx.java 为准。
 * Canvas 2D 复现 Android Canvas/Paint/BlurMaskFilter/PorterDuff 的视觉近似；
 * 不是 Android 位图移植，也未做真机逐像素比对。所有时间均由调用者注入，不读取系统时钟。
 */
(function (root) {
  function hash(n) { return Math.abs(Math.sin(n * 127.1 + 311.7) * 43758.5453) % 1.0; }
  function clamp(v, a, b) { return Math.max(a, Math.min(b, v)); }
  function smooth(p) { return p < 0.12 ? p / 0.12 : (p > 0.9 ? (1 - p) / 0.1 : 1); }
  function num(o, def) {
    if (typeof o === 'number' && isFinite(o)) return o;
    try { const n = parseFloat(String(o)); return isFinite(n) ? n : def; } catch (_) { return def; }
  }
  function truthy(o) { return typeof o === 'boolean' ? o : 'true' === String(o).toLowerCase(); }
  function byte(v) { return Math.floor(Math.max(0, Math.min(255, v))); }
  function rgba(rgb, a) { return 'rgba(' + rgb[0] + ',' + rgb[1] + ',' + rgb[2] + ',' + (a / 255) + ')'; }
  function argb(v) { return [(v >>> 16) & 255, (v >>> 8) & 255, v & 255, (v >>> 24) & 255]; }
  function cssArgb(v) { const c = argb(v); return 'rgba(' + c[0] + ',' + c[1] + ',' + c[2] + ',' + (c[3] / 255) + ')'; }
  const W = 2048, H = 768;

  function readInputs(data) {
    const v = (data && data.vehicle) || {}, s = (data && data.sys) || {};
    let thRaw = num(v.throttleFxPct, NaN);
    if (!isFinite(thRaw)) thRaw = num(String(v.throttleText == null ? '' : v.throttleText).replace('%', ''), 0);
    const charging = truthy(v.extCharging);
    const dark = s.darkMode === undefined || s.darkMode === null ? true : truthy(s.darkMode);
    return {
      sp: num(v.speedKmh, 0), pw: num(v.powerValue, 0), thRaw: thRaw,
      th: clamp(thRaw / 100, 0, 1), charging: charging,
      soc: clamp(num(v.chargeSocPct, num(v.socPercent, 0)) / 100, 0, 1), day: !dark
    };
  }

  // Pure parameter report for the UI / tests. It never touches canvas pixels.
  function analyze(data) {
    const p = readInputs(data);
    const blueOn = p.th > 0.01, h = 240 * Math.pow(p.th, 0.9);
    const pInt = clamp((p.pw - 15) / 15, 0, 1);
    const orangeOn = blueOn && pInt > 0.01;
    const rayOn = p.sp > 4, regenOn = p.pw < -0.8;
    const any = p.charging || blueOn || rayOn || regenOn || p.pw > 15;
    const bw = Math.max(2, W * p.soc);
    const rayInt = clamp(0.58 + p.sp / 125, 0.58, 1) * (p.pw < -1 ? 0.7 : 1);
    return {
      active: any, day: p.day, charging: p.charging,
      inputs: { speedKmh: p.sp, powerKw: p.pw, throttlePct: p.thRaw, socPct: p.soc * 100 },
      throttle: p.th,
      blue: { on: !p.charging && blueOn, hLogical: blueOn ? h : 0, hb: blueOn ? Math.max(4, Math.round(h / 4) * 4) : 0 },
      orange: {
        on: !p.charging && orangeOn, hLogical: orangeOn ? h * 0.8 : 0,
        hb: orangeOn ? Math.max(4, Math.round((h * 0.8) / 4) * 4) : 0,
        pInt: p.charging ? 0 : pInt, alpha: p.charging ? 0 : byte(255 * pInt)
      },
      rays: { on: !p.charging && rayOn, total: 20, intensity: p.charging ? 0 : rayInt, blend: p.day ? 'source-over' : 'screen', outerWidth: 6.2, innerWidth: 2.3 },
      regen: {
        on: !p.charging && regenOn, intensity: regenOn ? clamp(-p.pw / 18, 0.18, 1) : 0,
        haze: !p.charging && regenOn, dropsTotal: 26, reflectionsTotal: 9, blend: p.day ? 'source-over' : 'screen'
      },
      chargingFx: {
        on: p.charging, bw: bw, socScale: clamp(bw / W, 0, 1) * 100,
        intensity: p.charging ? clamp(Math.abs(p.pw) / 25, 0.42, 1) : 0,
        glowsTotal: 6, poolDotsTotal: 20, incomingTotal: 32, pathLength: Math.max(84, W - bw) + 30,
        blend: p.day ? 'source-over' : 'screen', poolOverlayAlpha: byte(255 * (0.55 + 0.45 * clamp(Math.abs(p.pw) / 25, 0.42, 1)))
      }
    };
  }

  function createEngine(env) {
    env = env || root;
    const arcCache = new Map(), reservoirCache = new Map();
    const MAX_ARC = 32, MAX_RESERVOIR = 32;
    let reservoirKeyW = 0, reservoirBuiltFrom = 0;

    function spriteCanvas() {
      const c = env.document.createElement('canvas'); c.width = 512; c.height = 192; return c;
    }
    function cachePut(map, key, value, max) {
      if (map.has(key)) map.delete(key);
      map.set(key, value);
      while (map.size > max) map.delete(map.keys().next().value);
    }

    // 油门 / 功率弧精灵：512×192，y0=188，8px 模糊，全屏拉伸；参数逐项对应 DashboardFx.arcBitmap。
    function arcSprite(hLogical, day, power) {
      const hb = Math.max(4, Math.round(hLogical / 4) * 4);
      const key = (power ? 'P' : 'B') + (day ? 'd' : 'n') + hb;
      const hit = arcCache.get(key);
      if (hit) { arcCache.delete(key); arcCache.set(key, hit); return hit; }
      const cv = spriteCanvas(), x = cv.getContext('2d');
      const y0 = 188, lx = power ? 51 : 8, rx = power ? 461 : 504, cx = 256, hs = hb * 0.25;
      // 以下 32 位字面与 Java 源码完全一致（不是旧 JS 的颜色）。
      const c0 = power ? (day ? 0xE6E08A05 : 0xB8FFA82D) : (day ? 0xE60B57E6 : 0xA31269FF);
      const c1 = power ? (day ? 0xBFE55A20 : 0x76FF7037) : (day ? 0xB03B8CFF : 0x6B46B9FF);
      const c2 = power ? (day ? 0x4DD93535 : 0x12FF413C) : (day ? 0x3370B8FF : 0x10E1F5FF);
      const g = x.createLinearGradient(0, y0, 0, y0 - 2 * hs);
      g.addColorStop(0, cssArgb(c0)); g.addColorStop(0.5, cssArgb(c1)); g.addColorStop(1, cssArgb(c2));
      x.fillStyle = g;
      // 浏览器近似：Chromium Canvas 的 CSS px blur（Android 是 BlurMaskFilter(8f, NORMAL)）。
      x.filter = 'blur(8px)';
      x.beginPath(); x.moveTo(lx, y0); x.quadraticCurveTo(cx, y0 - 2 * hs, rx, y0);
      x.lineTo(rx + 20, y0 + 20); x.lineTo(lx - 20, y0 + 20); x.closePath(); x.fill();
      x.filter = 'none';
      const entry = { canvas: cv, hb: hb, key: key };
      cachePut(arcCache, key, entry, MAX_ARC);
      return entry;
    }

    // 蓄能池精灵：纵向渐变 + DST_IN 横向羽化蒙版。夜/日字面取自 reservoirBitmap。
    function reservoirSprite(bwLogical, day) {
      const keyW = Math.round(bwLogical / 8) * 8;
      const key = 'R' + (day ? 'd' : 'n') + keyW;
      const hit = reservoirCache.get(key);
      reservoirKeyW = keyW;
      if (hit) { reservoirCache.delete(key); reservoirCache.set(key, hit); return hit; }
      const cv = spriteCanvas(), x = cv.getContext('2d');
      const g = x.createLinearGradient(0, 0, 0, 192);
      const cols = day ? [0x66007A4F, 0x8C009462, 0xB000B070, 0xCC00C47E] : [0x29B4D073, 0x4DE6A032, 0x7A28FFA5, 0xAD69FFC3];
      [0, 0.35, 0.7, 1].forEach((st, i) => g.addColorStop(st, cssArgb(cols[i])));
      x.fillStyle = g; x.fillRect(0, 0, 512, 192);
      const xr = clamp(bwLogical / W, 0, 1) * 512, fade = Math.max(18, 80 / W * 512);
      const m = x.createLinearGradient(0, 0, 512, 0);
      m.addColorStop(0, 'rgba(255,255,255,1)');
      m.addColorStop(Math.max(0, (xr - fade) / 512), 'rgba(255,255,255,1)');
      m.addColorStop(Math.min(1, Math.max(0.001, (xr + 4) / 512)), 'rgba(255,255,255,0)');
      m.addColorStop(1, 'rgba(255,255,255,0)');
      x.globalCompositeOperation = 'destination-in';
      x.fillStyle = m; x.fillRect(0, 0, 512, 192);
      x.globalCompositeOperation = 'source-over';
      reservoirBuiltFrom = bwLogical;
      const entry = { canvas: cv, key: key, keyW: keyW, builtFrom: bwLogical };
      cachePut(reservoirCache, key, entry, MAX_RESERVOIR);
      return entry;
    }

    function drawSprite(ctx, spr) { ctx.drawImage(spr.canvas, 0, 0, W, H); }

    // 透视射线：n=20，每线独立外层+内芯；夜间逐笔 SCREEN，日间 source-over。
    function drawRays(ctx, now, sp, inten, day, m) {
      m.rays.drawn = 0; m.rays.lit = 0;
      const vx = 1024, vy = 158, n = 20;
      ctx.save();
      ctx.lineCap = 'round';
      ctx.globalCompositeOperation = day ? 'source-over' : 'screen';
      for (let i = 0; i < n; i++) {
        const ai = Math.floor((i + 0.5) * 56 / n);
        const u = (ai + hash(ai + 3) * 0.55) / 56.0, ang = -1.12 + 2.24 * u, rad = 1500;
        const ax = vx + Math.sin(ang) * rad, ay = vy + Math.cos(ang) * rad;
        const a2 = 0.55 + hash(ai + 9) * 0.9, a3 = hash(ai + 17) * 0.25;
        const ph = (now * (0.44 + sp / 78.0) + hash(i + 31) * 0.93 + a3) % 1.0;
        const fade = smooth(ph);
        if (fade <= 0.002) continue;
        const len = (0.17 + 0.14 * a2) * clamp(inten, 0.2, 1), p2 = Math.max(0, ph - len);
        const x1 = vx + (ax - vx) * (1 - ph), y1 = vy + (ay - vy) * (1 - ph);
        const x2 = vx + (ax - vx) * (1 - p2), y2 = vy + (ay - vy) * (1 - p2);
        const al = Math.floor(255 * clamp(inten * fade, 0, 1));
        const rgb = day ? [225, 62, 28] : [255, 70, 48];
        const rgb2 = day ? [170, 32, 16] : [255, 242, 230];
        gradLine(ctx, x2, y2, x1, y1, rgb, Math.floor(al * 0.62), 6.2);
        gradLine(ctx, x2, y2, x1, y1, rgb2, al, 2.3);
        m.rays.drawn++;
        if (al > 0) m.rays.lit++;
      }
      ctx.restore();
      m.rays.blend = day ? 'source-over' : 'screen';
      m.rays.total = n;
    }
    function gradLine(ctx, x1, y1, x2, y2, rgb, alpha, width) {
      const g = ctx.createLinearGradient(x1, y1, x2, y2);
      g.addColorStop(0, rgba(rgb, 0));
      g.addColorStop(0.30, rgba(rgb, Math.floor(alpha * 0.35)));
      g.addColorStop(0.72, rgba(rgb, Math.floor(alpha * 0.9)));
      g.addColorStop(1, rgba(rgb, 0));
      ctx.strokeStyle = g; ctx.lineWidth = width;
      ctx.beginPath(); ctx.moveTo(x1, y1); ctx.lineTo(x2, y2); ctx.stroke();
    }
    function radial(ctx, x, y, r, rgb, alpha) {
      if (alpha <= 0 || r <= 0) return;
      const g = ctx.createRadialGradient(x, y, 0, x, y, r);
      g.addColorStop(0, rgba(rgb, alpha));
      g.addColorStop(0.45, rgba(rgb, byte(alpha * 0.42)));
      g.addColorStop(1, rgba(rgb, 0));
      ctx.fillStyle = g; ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2); ctx.fill();
    }

    function drawRegen(ctx, now, pw, day, m) {
      const inten = clamp(-pw / 18.0, 0.18, 1), base = day ? 0.88 : 0.95;
      const rg = m.regen; rg.intensity = inten; rg.blend = day ? 'source-over' : 'screen'; rg.dropsDrawn = 0; rg.reflectionsDrawn = 0; rg.hazeAlpha = 0;
      // 底雾为 source-over 纵向渐变（不是 SCREEN 整层）。
      const g = ctx.createLinearGradient(0, H - 340, 0, H);
      g.addColorStop(0, 'rgba(30,255,150,0)');
      g.addColorStop(0.28, rgba([35, 255, 155], byte(255 * 0.07 * base * inten)));
      g.addColorStop(0.62, rgba([45, 255, 165], byte(255 * 0.24 * base * inten)));
      g.addColorStop(0.86, rgba([70, 255, 180], byte(255 * 0.50 * base * inten)));
      g.addColorStop(1, rgba([105, 255, 195], byte(255 * 0.78 * base * inten)));
      ctx.fillStyle = g; ctx.fillRect(0, H - 340, W, 340);
      rg.hazeAlpha = byte(255 * 0.78 * base * inten);
      ctx.save();
      ctx.globalCompositeOperation = day ? 'source-over' : 'screen';
      // 4 个底部径向绿雾：中心位于画布下缘之外。
      for (let k = 0; k < 4; k++) {
        const gx = W * (0.12 + 0.19 * k);
        const bg = ctx.createRadialGradient(gx, H + 20, 0, gx, H + 20, 430);
        bg.addColorStop(0, rgba([55, 255, 170], byte(255 * 0.26 * base * inten)));
        bg.addColorStop(0.5, rgba([35, 255, 150], byte(255 * 0.10 * base * inten)));
        bg.addColorStop(1, rgba([30, 255, 150], 0));
        ctx.fillStyle = bg; ctx.fillRect(gx - 430, H - 430, 860, 470);
      }
      // 26 颗回升雨珠 + 每 3 颗中第 1 颗的底部倒影。
      for (let i = 0; i < 26; i++) {
        const x = W * hash(i + 41);
        const ph = (now * (0.36 + 0.36 * inten) + hash(i + 53)) % 1.0;
        const y = H - 230 + ph * 230, a = clamp(Math.sin(Math.PI * Math.min(1, ph * 1.15)), 0, 1) * inten * base;
        const r = 2.0 + hash(i + 71) * 4.2;
        const rgb = i % 3 === 0 ? [245, 255, 250] : [120, 255, 200];
        const alpha = byte(255 * a);
        if (alpha > 0) rg.dropsDrawn++;
        radial(ctx, x, y + Math.sin(now * 1.3 + i) * 4, r * 2.8, rgb, alpha);
        if (i % 3 === 0) {
          const yy = H - 10 - 10 * hash(i + 89);
          const refAlpha = byte(255 * a * 0.55);
          ctx.save(); ctx.translate(x, yy); ctx.scale(1, 0.33);
          if (refAlpha > 0) rg.reflectionsDrawn++;
          radial(ctx, 0, 0, r * 3.4, [220, 255, 238], refAlpha);
          ctx.restore();
        }
      }
      ctx.restore();
    }

    function drawCharging(ctx, now, pw, soc, day, m) {
      const bw = Math.max(2, W * soc), cp = Math.abs(pw), inten = clamp(cp / 25, 0.42, 1), base = day ? 0.92 : 0.98;
      const c = m.chargingFx; c.bw = bw; c.socScale = bw / W * 100; c.intensity = inten; c.blend = day ? 'source-over' : 'screen';
      c.glowsDrawn = 0; c.dotsDrawn = 0; c.rainEmitted = 0; c.rainLit = 0;
      ctx.save();
      try {
        const spr = reservoirSprite(bw, day);
        c.cacheKey = spr.key; c.cacheKeyW = spr.keyW; c.spriteBuiltFrom = spr.builtFrom;
        const pa = byte(255 * (0.55 + 0.45 * inten));
        c.poolOverlayAlpha = pa;
        ctx.globalAlpha = pa / 255;
        drawSprite(ctx, spr);
        ctx.globalAlpha = 1;
        ctx.globalCompositeOperation = day ? 'source-over' : 'screen';
        // 6 个大柔光：绘制圆不额外裁剪至水池宽度（保留源码可能出现的轻微溢出）。
        for (let k = 0; k < 6; k++) {
          const rx = (0.08 + 0.84 * hash(k + 401)) * bw + Math.sin(now * (0.38 + 0.14 * hash(k + 411)) + k) * 26;
          const ry = H * (0.18 + 0.68 * hash(k + 421));
          const rr = Math.min(Math.max(bw * 0.55, 140), 260 + 160 * hash(k + 431));
          const al = byte(255 * (0.06 + 0.10 * hash(k + 441)) * base * inten);
          if (al <= 0) continue;
          const g = ctx.createRadialGradient(rx, ry, 0, rx, ry, rr);
          g.addColorStop(0, rgba([150, 255, 215], al));
          g.addColorStop(0.5, rgba([50, 255, 170], byte(al * 0.55)));
          g.addColorStop(1, rgba([40, 255, 160], 0));
          ctx.fillStyle = g; ctx.beginPath(); ctx.arc(rx, ry, rr, 0, Math.PI * 2); ctx.fill();
          c.glowsDrawn++;
        }
        // 20 个池内缓慢漂流光点（日间用深绿，夜间用浅绿）。
        for (let i = 0; i < 20; i++) {
          const ph = (now * (0.055 + 0.07 * hash(i + 451)) + hash(i + 461)) % 1.0;
          const x = bw - ph * bw * 0.92, y = H * (0.12 + 0.82 * hash(i + 471)) + Math.sin(now * 0.6 + i) * 8;
          const a = clamp(Math.sin(Math.PI * Math.min(1, ph * 1.05)), 0, 1) * inten * base * 0.55, r = 1.8 + hash(i + 481) * 4.6;
          const rgb = day ? (i % 3 === 0 ? [0, 140, 88] : [0, 170, 105]) : (i % 3 === 0 ? [240, 255, 248] : [110, 255, 195]);
          const alpha = byte(255 * a);
          if (alpha > 0) c.dotsDrawn++;
          radial(ctx, x, y, r * 2.8, rgb, alpha);
        }
        // 32 颗外来雨滴：由右向左，头在 x，尾迹向右延伸 x+tl；越过蓄能池右沿 bw-4 后不再绘制。
        const travel = Math.max(84, W - bw) + 30;
        c.pathLength = travel;
        ctx.lineCap = 'round';
        for (let i = 0; i < 32; i++) {
          const ph = (now * (0.44 + 0.40 * inten) + hash(i + 501)) % 1.0;
          const x = W - ph * travel, y = 10 + hash(i + 511) * (H - 20) + Math.sin(now * 1.2 + i) * 3;
          if (x < bw - 4) continue;
          c.rainEmitted++;
          const fi = clamp(ph / 0.10, 0, 1), fo = clamp((1 - ph) / 0.28, 0, 1);
          const a = smooth(clamp(ph, 0, 1)) * fi * fo * inten * (day ? 0.55 : 0.98), r = 2.0 + hash(i + 521) * 4.0;
          const tl = Math.min(70, Math.max(18, r * 11));
          const cr = day ? (i % 3 === 0 ? [0, 125, 80] : [0, 172, 108]) : (i % 3 === 0 ? [240, 255, 248] : [110, 255, 195]);
          const alpha = byte(255 * a);
          if (alpha > 0) c.rainLit++;
          const tg = ctx.createLinearGradient(x, 0, x + tl, 0);
          tg.addColorStop(0, rgba(cr, byte(255 * a * 0.5)));
          tg.addColorStop(1, 'rgba(40,255,160,0)');
          ctx.strokeStyle = tg; ctx.lineWidth = r * 0.9;
          ctx.beginPath(); ctx.moveTo(x, y); ctx.lineTo(x + tl, y); ctx.stroke();
          radial(ctx, x, y, r * 3.0, cr, alpha);
        }
        // 池子右边界 bx=bw 的吸收光带。
        const bx = bw, eg = ctx.createLinearGradient(bx - 36, 0, bx + 26, 0);
        eg.addColorStop(0, 'rgba(40,255,170,0)');
        eg.addColorStop(0.55, rgba([150, 255, 215], byte(255 * 0.16 * base * inten)));
        eg.addColorStop(1, 'rgba(40,255,160,0)');
        ctx.fillStyle = eg; ctx.fillRect(bx - 36, 0, 62, H);
        c.cacheArcCount = arcCache.size; c.cacheReservoirCount = reservoirCache.size;
      } finally { ctx.restore(); }
    }

    /** Render one frame. All FX read only `data` + injected `nowSec`; returns metrics snapshot. */
    function render(ctx, theme, data, nowSec) {
      const m = analyze(data), p = readInputs(data), now = Number(nowSec);
      if (!isFinite(now) || now < 0) throw new RangeError('nowSec must be a finite non-negative number');
      m.blue.on = false; m.orange.on = false; m.rays.on = false; m.regen.on = false; m.chargingFx.on = false;
      if (!m.active) return m;
      ctx.save();
      try {
        ctx.beginPath(); ctx.rect(0, 0, W, H); ctx.clip();
        if (p.charging) { m.chargingFx.on = true; m.mode = 'charging'; drawCharging(ctx, now, p.pw, p.soc, p.day, m); m.cache = { arc: arcCache.size, reservoir: reservoirCache.size }; return m; }
        m.mode = 'driving';
        const h = 240.0 * Math.pow(p.th, 0.9);
        if (p.th > 0.01) {
          drawSprite(ctx, arcSprite(h, p.day, false)); m.blue.on = true;
          const pInt = clamp((p.pw - 15) / 15, 0, 1);
          if (pInt > 0.01) {
            const ap = byte(255 * pInt) / 255;
            ctx.save(); ctx.globalAlpha = ap;
            drawSprite(ctx, arcSprite(h * 0.8, p.day, true));
            ctx.restore();
            m.orange.on = true; m.orange.alpha = byte(255 * pInt); m.orange.spriteH = Math.max(4, Math.round((h * 0.8) / 4) * 4);
          }
        }
        if (p.sp > 4) {
          const sInt = clamp(0.58 + p.sp / 125.0, 0.58, 1.0) * (p.pw < -1 ? 0.7 : 1.0);
          m.rays.on = true; m.rays.intensity = sInt;
          drawRays(ctx, now, p.sp, sInt, p.day, m);
        }
        if (p.pw < -0.8) { m.mode = 'regen'; m.regen.on = true; drawRegen(ctx, now, p.pw, p.day, m); }
        else if (p.pw > 15) m.mode = 'power-drive';
        else if (p.th > 0.01) m.mode = 'throttle';
        else if (p.sp > 4) m.mode = 'coast';
        else m.mode = 'brake-low';
        m.cache = { arc: arcCache.size, reservoir: reservoirCache.size };
      } finally { ctx.restore(); }
      return m;
    }

    function stats() { return { arc: arcCache.size, reservoir: reservoirCache.size, arcKeys: Array.from(arcCache.keys()), reservoirKeys: Array.from(reservoirCache.keys()) }; }
    return { render: render, analyze: analyze, stats: stats, W: W, H: H };
  }

  root.C11Fx = { createEngine: createEngine, analyze: analyze, hash: hash, W: W, H: H };
  if (typeof module !== 'undefined' && module.exports) module.exports = root.C11Fx;
})(typeof window !== 'undefined' ? window : globalThis);
