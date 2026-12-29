// viz.js - Canvas drawing: the eight Melodix visualizer styles and the hero's "sound horizon".
// Every draw function gets live (or idle) data from audio.js; colours come from the ambient palette.
import { BANDS } from './audio.js';

/** The page's current ambient colours (lerped by player.js when the track changes). */
export const amb = { c: [[47, 155, 255], [124, 140, 255], [45, 212, 191]], ink: [236, 238, 243], bg: [7, 9, 15] };
const rgba = (c, a = 1) => `rgba(${c[0] | 0},${c[1] | 0},${c[2] | 0},${a})`;

/** Keep a canvas at device resolution; returns a state object with ctx, w, h. */
export function fitCanvas(cv, maxDpr = 2) {
  const s = { cv, ctx: cv.getContext('2d'), w: 1, h: 1, dpr: 1 };
  const size = () => {
    const r = cv.getBoundingClientRect();
    s.dpr = Math.min(devicePixelRatio || 1, maxDpr);
    s.w = Math.max(1, r.width); s.h = Math.max(1, r.height);
    cv.width = Math.round(s.w * s.dpr); cv.height = Math.round(s.h * s.dpr);
    s.ctx.setTransform(s.dpr, 0, 0, s.dpr, 0, 0);
  };
  new ResizeObserver(size).observe(cv);
  size();
  return s;
}

function grad(ctx, x0, y0, x1, y1, a = 1) {
  const g = ctx.createLinearGradient(x0, y0, x1, y1);
  g.addColorStop(0, rgba(amb.c[0], a)); g.addColorStop(0.55, rgba(amb.c[1], a)); g.addColorStop(1, rgba(amb.c[2], a));
  return g;
}
function smoothPath(ctx, pts) {
  ctx.moveTo(pts[0][0], pts[0][1]);
  for (let i = 1; i < pts.length - 1; i++) {
    const xc = (pts[i][0] + pts[i + 1][0]) / 2, yc = (pts[i][1] + pts[i + 1][1]) / 2;
    ctx.quadraticCurveTo(pts[i][0], pts[i][1], xc, yc);
  }
  const l = pts[pts.length - 1]; ctx.lineTo(l[0], l[1]);
}

const peaks = new Float32Array(BANDS), peakV = new Float32Array(BANDS);

/* Each style: (ctx, w, h, spec[BANDS] 0..1, wave[N] -1..1, t ms) */
export const STYLES = {
  bars(ctx, w, h, sp) {
    const n = 48, gap = Math.max(2, w / n * 0.28), bw = w / n - gap;
    ctx.fillStyle = grad(ctx, 0, 0, w, 0);
    for (let i = 0; i < n; i++) {
      const v = sp[Math.floor(i * BANDS / n)], bh = Math.max(3, v * h * 0.86);
      ctx.beginPath(); ctx.roundRect(i * (bw + gap) + gap / 2, h - bh, bw, bh, [bw / 2, bw / 2, 2, 2]); ctx.fill();
    }
  },
  liquid(ctx, w, h, sp) {
    const pts = [[0, h]];
    for (let i = 0; i <= 32; i++) pts.push([(i / 32) * w, h - sp[Math.min(BANDS - 1, Math.floor(i * BANDS / 33))] * h * 0.8 - 6]);
    pts.push([w, h]);
    ctx.beginPath(); smoothPath(ctx, pts); ctx.closePath();
    ctx.fillStyle = grad(ctx, 0, 0, w, 0, 0.9); ctx.fill();
    ctx.beginPath(); smoothPath(ctx, pts.map(([x, y]) => [x, h - (h - y) * 0.6])); ctx.lineTo(w, h); ctx.lineTo(0, h); ctx.closePath();
    ctx.fillStyle = rgba(amb.ink, 0.12); ctx.fill();
  },
  mirror(ctx, w, h, sp) {
    const n = 56, bw = w / n, mid = h / 2;
    ctx.fillStyle = grad(ctx, 0, 0, w, 0);
    for (let i = 0; i < n; i++) {
      const v = sp[Math.floor(Math.abs(i - n / 2) / (n / 2) * (BANDS - 1))], bh = Math.max(2, v * h * 0.44);
      ctx.beginPath(); ctx.roundRect(i * bw + bw * 0.18, mid - bh, bw * 0.64, bh * 2, bw * 0.32); ctx.fill();
    }
  },
  peaks(ctx, w, h, sp) {
    const n = 40, bw = w / n;
    ctx.fillStyle = grad(ctx, 0, h, 0, 0, 0.75);
    for (let i = 0; i < n; i++) {
      const k = Math.floor(i * BANDS / n), v = sp[k], bh = v * h * 0.82;
      ctx.fillRect(i * bw + bw * 0.15, h - bh, bw * 0.7, bh);
      if (v > peaks[k]) { peaks[k] = v; peakV[k] = 0; } else { peakV[k] += 0.0009; peaks[k] = Math.max(0, peaks[k] - peakV[k]); }
    }
    ctx.fillStyle = rgba(amb.ink, 0.95);
    for (let i = 0; i < n; i++) { const k = Math.floor(i * BANDS / n); ctx.fillRect(i * bw + bw * 0.15, h - peaks[k] * h * 0.82 - 5, bw * 0.7, 3); }
  },
  led(ctx, w, h, sp) {
    const cols = 32, rows = 16, cw = w / cols, rh = h / rows;
    for (let i = 0; i < cols; i++) {
      const lit = Math.round(sp[Math.floor(i * BANDS / cols)] * rows * 1.05);
      for (let r = 0; r < rows; r++) {
        const on = r < lit, c = r > rows * 0.8 ? [255, 92, 120] : r > rows * 0.55 ? amb.c[1] : amb.c[0];
        ctx.fillStyle = on ? rgba(c, 0.95) : rgba(amb.ink, 0.05);
        ctx.beginPath(); ctx.roundRect(i * cw + 2, h - (r + 1) * rh + 2, cw - 4, rh - 4, 2); ctx.fill();
      }
    }
  },
  neon(ctx, w, h, sp, wave) {
    ctx.lineWidth = 3; ctx.lineJoin = 'round';
    for (const [k, a, off] of [[0, 1, 0], [2, 0.5, 0.18]]) {
      const pts = [];
      for (let i = 0; i < wave.length; i++) pts.push([(i / (wave.length - 1)) * w, h / 2 + wave[i] * h * (0.42 - off) * (1 + sp[2])]);
      ctx.beginPath(); smoothPath(ctx, pts);
      ctx.strokeStyle = rgba(amb.c[k], a);
      ctx.shadowColor = rgba(amb.c[k], 0.9); ctx.shadowBlur = 18;
      ctx.stroke();
    }
    ctx.shadowBlur = 0;
  },
  aurora(ctx, w, h, sp, wave, t) {
    ctx.globalCompositeOperation = 'lighter';
    for (let k = 0; k < 3; k++) {
      const pts = [], e = sp[k * 14 + 3];
      for (let i = 0; i <= 24; i++) {
        const x = i / 24;
        pts.push([x * w, h * (0.42 + k * 0.1) + Math.sin(x * 5 + t * 0.0006 * (k + 1) + k) * h * (0.08 + e * 0.22)]);
      }
      ctx.beginPath(); smoothPath(ctx, pts); ctx.lineTo(w, h); ctx.lineTo(0, h); ctx.closePath();
      const g = ctx.createLinearGradient(0, h * 0.2, 0, h);
      g.addColorStop(0, rgba(amb.c[k], 0.55)); g.addColorStop(0.5, rgba(amb.c[k], 0.12)); g.addColorStop(1, rgba(amb.c[k], 0));
      ctx.fillStyle = g; ctx.fill();
    }
    ctx.globalCompositeOperation = 'source-over';
  },
  orbit(ctx, w, h, sp, wave, t) {
    const cx = w / 2, cy = h / 2, r = Math.min(w, h) * 0.22, n = 72, rot = t * 0.00012;
    ctx.lineCap = 'round'; ctx.lineWidth = Math.max(2, r * 0.045);
    for (let i = 0; i < n; i++) {
      const a = rot + (i / n) * Math.PI * 2, v = sp[Math.floor(Math.abs(i - n / 2) / (n / 2) * (BANDS * 0.8))];
      const r2 = r * 1.08 + v * r * 1.1;
      ctx.strokeStyle = rgba(amb.c[i % 3], 0.9);
      ctx.beginPath(); ctx.moveTo(cx + Math.cos(a) * r * 1.08, cy + Math.sin(a) * r * 1.08); ctx.lineTo(cx + Math.cos(a) * r2, cy + Math.sin(a) * r2); ctx.stroke();
    }
    const g = ctx.createRadialGradient(cx, cy, 0, cx, cy, r);
    g.addColorStop(0, rgba(amb.c[1], 0.9)); g.addColorStop(1, rgba(amb.c[0], 0.6));
    ctx.fillStyle = g; ctx.beginPath(); ctx.arc(cx, cy, r * (0.92 + sp[1] * 0.12), 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = rgba(amb.bg, 0.85); ctx.beginPath(); ctx.arc(cx, cy, r * 0.16, 0, Math.PI * 2); ctx.fill();
  },
};

/* ---------- hero: a landscape of ridges that rolls toward you and rises with the music ---------- */
export function horizon(cv) {
  // phones get fewer ridges at a lower resolution: same look at that size, about half the work
  const phone = matchMedia('(pointer: coarse)').matches;
  const s = fitCanvas(cv, phone ? 1.5 : 1.75);
  const ROWS = phone ? 22 : 30, PTS = phone ? 48 : 72;
  const hist = Array.from({ length: ROWS }, () => new Float32Array(PTS));
  const seed = Array.from({ length: ROWS }, () => Math.random() * 100);
  const wob = 0.9 * 72 / PTS; // the same ripple across the width, whatever the point count
  let phase = 0, head = 0, primed = false;
  const stars = Array.from({ length: 90 }, () => [Math.random(), Math.random() * 0.5, Math.random() * 1.2 + 0.3, Math.random() * 6]);

  function push(sp, t) {
    head = (head + 1) % ROWS;
    const row = hist[head], sd = seed[head] = Math.random() * 100;
    for (let i = 0; i < PTS; i++) {
      const u = i / (PTS - 1), d = Math.abs(u - 0.5) * 2; // 0 at the centre, 1 at the edges
      const band = Math.min(BANDS - 1, Math.floor(Math.pow(d, 1.25) * BANDS * 0.75));
      const win = Math.pow(Math.sin(Math.PI * Math.min(1, Math.max(0, (u - 0.04) / 0.92))), 1.6);
      const jitter = 0.75 + 0.25 * Math.sin(i * wob + sd) * Math.sin(i * wob * 0.41 + t * 0.001);
      row[i] = sp[band] * win * jitter;
    }
  }

  /** speed 0..1 extra from scroll; lift 0..1 camera height from scroll. */
  function draw(sp, t, dt, speed = 0, lift = 0, live = false) {
    const { ctx, w, h } = s;
    if (!primed) { primed = true; for (let k = 0; k < ROWS; k++) push(sp, t - k * 400); } // start with land, not a flat floor
    ctx.clearRect(0, 0, w, h);
    const hy = h * (0.6 - lift * 0.16), cx = w / 2;
    // stars above the horizon (dark theme only reads them; light theme draws them faint)
    for (const [x, y, r, p] of stars) {
      ctx.fillStyle = rgba(amb.ink, 0.12 + 0.18 * (0.5 + 0.5 * Math.sin(t * 0.0012 + p)));
      ctx.beginPath(); ctx.arc(x * w, y * hy * 1.6, r, 0, 6.283); ctx.fill();
    }
    // glow on the horizon
    const gl = ctx.createRadialGradient(cx, hy, 0, cx, hy, w * 0.55);
    gl.addColorStop(0, rgba(amb.c[1], 0.38)); gl.addColorStop(0.4, rgba(amb.c[0], 0.12)); gl.addColorStop(1, rgba(amb.c[0], 0));
    ctx.fillStyle = gl; ctx.fillRect(0, 0, w, h);

    phase += (dt / 1000) * (live ? 2.4 : 1.2) * (1 + speed * 3);
    while (phase >= 1) { phase -= 1; push(sp, t); }

    const fov = h * 0.62, spread = w * 0.9;
    const bg = rgba(amb.bg, 1);
    for (let k = ROWS - 1; k >= 0; k--) {
      const row = hist[(head - k + ROWS) % ROWS];
      const z = 1 + (k + phase) * 0.55; // far rows have larger z
      const y0 = hy + fov / z, sc = 1 / z, amp = h * 0.62 * sc;
      const fade = Math.max(0, 1 - k / ROWS);
      const ridge = () => {
        ctx.moveTo(cx - spread * 2 * sc, y0);
        for (let i = 0; i < PTS; i++) ctx.lineTo(cx + (i / (PTS - 1) - 0.5) * spread * 2.6 * sc, y0 - row[i] * amp);
        ctx.lineTo(cx + spread * 2 * sc, y0);
      };
      ctx.beginPath(); ridge();
      ctx.lineTo(cx + spread * 2 * sc, h); ctx.lineTo(cx - spread * 2 * sc, h); ctx.closePath();
      ctx.fillStyle = bg; ctx.fill(); // hides the rows behind, so the ridges read as solid land
      ctx.beginPath(); ridge();
      const g = ctx.createLinearGradient(0, 0, w, 0);
      g.addColorStop(0, rgba(amb.c[0], 0)); g.addColorStop(0.25, rgba(amb.c[0], fade)); g.addColorStop(0.5, rgba(amb.c[1], fade)); g.addColorStop(0.75, rgba(amb.c[2], fade)); g.addColorStop(1, rgba(amb.c[2], 0));
      ctx.strokeStyle = g; ctx.lineWidth = Math.max(0.6, 2.2 * sc * 1.6);
      ctx.stroke();
    }
  }
  return { draw, s };
}
