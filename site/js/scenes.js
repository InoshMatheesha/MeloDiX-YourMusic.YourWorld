// scenes.js - Scroll- and music-driven scenes: hero horizon, one-search, karaoke, cover shapes, coverflow, nav chrome, cursor glow.
import { $, $$, env, scene, progress, range, ease, easeOut, mix, follow, clamp, wake } from './engine.js';
import * as A from './audio.js';
import { horizon, fitCanvas, STYLES } from './viz.js';
import { data } from './player.js';

/* ---------- hero: the sound horizon; the logo's level bars move with the music ---------- */
export function heroScene() {
  const el = $('#top'), inner = $('#hero-in');
  const hz = horizon($('#horizon'));
  const bars = $$('#hero-mark .lb');
  const lv = [0, 0, 0, 0];
  let lastP = -1;
  return scene({
    el,
    update(s, forced) {
      const p = clamp(env.y / Math.max(1, env.vh));
      if (p !== lastP || forced) {
        lastP = p;
        inner.style.transform = `translate3d(0, ${(-p * 90).toFixed(1)}px, 0) scale(${(1 - p * 0.06).toFixed(4)})`;
        inner.style.opacity = String(clamp(1 - p * 1.5));
      }
      if (env.reduce) { hz.draw(data.spec, 4000, 1600, 0, 0, false); return false; }
      hz.draw(data.spec, env.time, env.dt, p, p, data.live);
      const tg = [data.spec[30], data.spec[4], data.spec[6], data.spec[40]];
      bars.forEach((b, i) => {
        lv[i] = follow(lv[i], data.live ? 0.55 + tg[i] * 0.9 : 0.85 + 0.15 * Math.sin(env.time * 0.002 + i * 1.3), 0.3);
        b.style.transform = `scaleY(${lv[i].toFixed(3)})`;
      });
      return true;
    },
  });
}

/* ---------- one search: sources scatter, fly into the search bar, and come back as one list ---------- */
export function searchScene() {
  const el = $('#search');
  if (!el) return;
  const stage = $('#ss-stage'), box = $('.ss-box', el), q = $('#ss-q'), note = $('.ss-note', el);
  const caps = $$('.cap', el), srcs = $$('.src', el), list = $('.ss-res', el), rows = $$('li', list);
  const QUERY = 'late night drive';
  let geo = { cx: 0, by: 0, rx: 300, ry: 140 };
  let lastP = -1, lastCap = -1, lastN = -1;
  return scene({
    el,
    measure() {
      const sr = stage.getBoundingClientRect(), br = box.getBoundingClientRect();
      // the chips float in the space the results will fill, wider than the search bar
      geo = { by: br.top - sr.top + br.height / 2, cy: Math.min(env.vh * 0.14, 120), rx: Math.min(env.vw * 0.36, 540), ry: Math.min(env.vh * 0.18, 150) };
      srcs.forEach((c) => (c.style.top = `${geo.by}px`));
    },
    update(s, forced) {
      if (env.reduce) { q.textContent = QUERY; return false; }
      const p = progress(s);
      const n = Math.round(range(p, 0.2, 0.4) * QUERY.length);
      if (n !== lastN) { lastN = n; q.textContent = QUERY.slice(0, n); }
      const ci = p < 0.3 ? 0 : p < 0.56 ? 1 : 2;
      if (ci !== lastCap) { lastCap = ci; caps.forEach((c, i) => c.classList.toggle('on', i === ci)); note.classList.toggle('on', ci === 2); }

      const fly = ease(range(p, 0.36, 0.56));
      srcs.forEach((c, i) => {
        const bob = Math.sin(env.time * 0.0012 + i * 1.7) * 8 * (1 - fly);
        const x = mix(+c.dataset.x * geo.rx, 0, fly), y = mix(geo.cy + +c.dataset.y * geo.ry, 0, fly) + bob;
        const enter = easeOut(range(p, 0.02 + i * 0.03, 0.14 + i * 0.03));
        c.style.transform = `translate(-50%, -50%) translate3d(${x.toFixed(1)}px, ${(y + (1 - enter) * 30).toFixed(1)}px, 0) scale(${mix(1, 0.35, fly).toFixed(3)})`;
        c.style.opacity = String(Math.min(enter, 1 - range(fly, 0.6, 1)));
      });
      if (p !== lastP || forced) {
        lastP = p;
        const lt = easeOut(range(p, 0.5, 0.58)); // the results panel only appears with its rows
        list.style.opacity = String(lt);
        list.style.transform = `scale(${mix(0.96, 1, lt).toFixed(4)})`;
        rows.forEach((r, i) => {
          const t = easeOut(range(p, 0.55 + i * 0.045, 0.66 + i * 0.045));
          r.style.opacity = String(t);
          r.style.transform = `translate3d(0, ${((1 - t) * 18).toFixed(1)}px, 0)`;
        });
      }
      return p < 0.58 && s.active; // the chips bob while they float
    },
  });
}

/* ---------- karaoke: word-by-word on the music's beat (or its own clock when nothing plays) ---------- */
export function karaokeScene() {
  const sec = $('#lyrics'), ol = $('#ka-lines');
  if (!sec) return;
  const view = document.createElement('div');
  view.className = 'ka-view';
  ol.before(view); view.append(ol);
  const lines = $$('li', ol).map((li) => {
    const words = li.textContent.trim().split(/\s+/);
    li.textContent = '';
    li.setAttribute('aria-label', words.join(' '));
    const spans = words.map((w, i) => {
      const s = document.createElement('span');
      s.className = 'wd'; s.textContent = w; s.setAttribute('aria-hidden', 'true');
      li.append(s, i < words.length - 1 ? ' ' : '');
      return s;
    });
    return { li, spans, mid: 0 };
  });
  const viz = fitCanvas($('#ka-viz'), 1.5);
  const BEATS = 8, own = 60 / 92; // own clock: 92 bpm when the page is silent
  let clock = 0, cur = -1;
  const centre = () => lines.forEach((l) => (l.mid = l.li.offsetTop + l.li.offsetHeight / 2));
  $('#ka-tr')?.addEventListener('click', (e) => {
    const b = e.currentTarget, on = b.getAttribute('aria-pressed') !== 'true';
    b.setAttribute('aria-pressed', String(on));
    sec.classList.toggle('tr', on);
    setTimeout(() => { centre(); cur = -1; wake(true); }, 420);
  });
  if (env.reduce) { lines[0].li.classList.add('on'); lines[0].spans.forEach((s) => s.style.setProperty('--f', 1)); }

  return scene({
    el: sec,
    measure: centre,
    update() {
      if (env.reduce) return false;
      let b;
      if (A.playing()) b = A.beat();
      else { clock += env.dt / 1000 / own; b = clock; }
      const pos = b % (lines.length * BEATS), li = Math.floor(pos / BEATS), f = (pos % BEATS) / (BEATS - 1.2);
      if (li !== cur) {
        cur = li;
        lines.forEach((l, i) => { l.li.classList.toggle('on', i === li); l.li.classList.toggle('done', i < li); if (i !== li) l.spans.forEach((s) => s.style.removeProperty('--f')); });
        ol.style.transform = `translate3d(0, ${-lines[li].mid}px, 0)`;
      }
      const sp = lines[li].spans;
      sp.forEach((s, k) => s.style.setProperty('--f', clamp(f * sp.length - k).toFixed(3)));
      const { ctx, w, h } = viz;
      ctx.clearRect(0, 0, w, h);
      STYLES.aurora(ctx, w, h, data.spec, data.wave, env.time);
      return true;
    },
  });
}

/* ---------- cover shapes: polar outlines with the same point count, so any shape morphs into any other ---------- */
const N = 120;
const SHAPES = {
  circle: () => 1,
  squircle: (a) => Math.pow(Math.pow(Math.abs(Math.cos(a)), 4) + Math.pow(Math.abs(Math.sin(a)), 4), -1 / 4) / 1.19,
  square: (a) => Math.pow(Math.pow(Math.abs(Math.cos(a)), 14) + Math.pow(Math.abs(Math.sin(a)), 14), -1 / 14) / 1.05,
  cookie7: (a) => 0.9 + 0.1 * Math.cos(7 * a),
  cookie9: (a) => 0.92 + 0.08 * Math.cos(9 * a),
  cookie12: (a) => 0.94 + 0.06 * Math.cos(12 * a),
  clover: (a) => 0.56 + 0.44 * Math.pow(Math.abs(Math.cos(2 * a + Math.PI / 2)), 0.55),
  flower: (a) => 0.7 + 0.3 * Math.pow((Math.cos(8 * a) + 1) / 2, 0.75),
  star: (a) => 0.58 + 0.42 * Math.pow((Math.cos(5 * (a + Math.PI / 2)) + 1) / 2, 1.6),
};
function outline(name) {
  if (name === 'heart') {
    return Array.from({ length: N }, (_, i) => {
      const t = (i / N) * Math.PI * 2;
      const x = 16 * Math.pow(Math.sin(t), 3), y = -(13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t));
      return [x / 17, (y - 2.5) / 15]; // y runs -12 (lobes) .. 17 (tip): centre it
    });
  }
  const r = SHAPES[name];
  return Array.from({ length: N }, (_, i) => { const a = (i / N) * Math.PI * 2 - Math.PI / 2; const k = r(a); return [Math.cos(a) * k, Math.sin(a) * k]; });
}
export function shapeScene() {
  const cover = $('#yo-cover'), chips = $('#shape-chips');
  if (!cover) return;
  const ORDER = ['circle', 'cookie9', 'flower', 'squircle', 'cookie12', 'clover', 'star', 'heart', 'cookie7', 'square'];
  let mode = 'morph', target = outline('cookie9'), cur = outline('circle'), mi = 0, next = 0, scale = 1;
  const set = (m) => {
    mode = m;
    for (const b of chips.children) b.setAttribute('aria-checked', String(b.dataset.shape === m));
    if (m !== 'morph') target = outline(m);
    next = 0; wake();
  };
  chips.addEventListener('click', (e) => { const b = e.target.closest('[data-shape]'); if (b) set(b.dataset.shape); });
  chips.addEventListener('keydown', (e) => {
    const d = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
    if (!d) return;
    e.preventDefault();
    const all = [...chips.children], i = all.findIndex((b) => b.dataset.shape === mode);
    const b = all[(i + d + all.length) % all.length]; b.focus(); set(b.dataset.shape);
  });
  const paint = () => (cover.style.clipPath = `polygon(${cur.map(([x, y]) => `${(50 + x * 50).toFixed(2)}% ${(50 + y * 50).toFixed(2)}%`).join(',')})`);
  paint();
  return scene({
    el: $('#yours'),
    update() {
      if (mode === 'morph' && env.time > next) { mi = (mi + 1) % ORDER.length; target = outline(ORDER[mi]); next = env.time + (env.reduce ? 1e9 : 2200); }
      let moving = false;
      for (let i = 0; i < N; i++) for (let j = 0; j < 2; j++) {
        const v = env.reduce ? target[i][j] : follow(cur[i][j], target[i][j], 0.09);
        if (v !== cur[i][j]) moving = true;
        cur[i][j] = v;
      }
      if (moving) paint();
      const sc = A.playing() ? 1 + data.bass * 0.08 : 1;
      if (Math.abs(sc - scale) > 1e-3) { scale = sc; cover.style.transform = `scale(${sc.toFixed(3)})`; }
      return !env.reduce && (moving || mode === 'morph' || A.playing());
    },
  });
}

/* ---------- coverflow gallery (a native swipe carousel on phones) ---------- */
export function coverflow() {
  const cf = $('#cf'), items = $$('.cf-item', cf), cap = $('#cf-cap');
  if (!cf) return;
  const small = matchMedia('(max-width: 820px)');
  let idx = 0;
  const layout = () => {
    items.forEach((it, i) => {
      const off = i - idx, a = Math.abs(off);
      it.classList.toggle('cur', off === 0);
      it.setAttribute('aria-hidden', String(off !== 0 && !small.matches));
      if (small.matches) return;
      it.style.transform = `translateX(${off * 56}%) translateZ(${-a * 280}px) rotateY(${-Math.sign(off) * Math.min(a, 1) * 32}deg) scale(${1 - Math.min(a, 2) * 0.06})`;
      it.style.opacity = a > 1.5 ? '0' : '1';
      it.style.zIndex = String(10 - a);
    });
    cap.textContent = items[idx].dataset.cap;
  };
  const go = (i) => {
    idx = (i + items.length) % items.length;
    if (small.matches) items[idx].scrollIntoView({ behavior: env.reduce ? 'auto' : 'smooth', block: 'nearest', inline: 'center' });
    layout();
  };
  $('#cf-prev').addEventListener('click', () => go(idx - 1));
  $('#cf-next').addEventListener('click', () => go(idx + 1));
  items.forEach((it, i) => it.addEventListener('click', () => i !== idx && go(i)));
  cf.addEventListener('keydown', (e) => { if (e.key === 'ArrowRight') { e.preventDefault(); go(idx + 1); } if (e.key === 'ArrowLeft') { e.preventDefault(); go(idx - 1); } });
  // swipe / drag on desktop
  let sx = null;
  cf.addEventListener('pointerdown', (e) => { if (!small.matches) sx = e.clientX; });
  cf.addEventListener('pointerup', (e) => { if (sx == null) return; const d = e.clientX - sx; sx = null; if (Math.abs(d) > 40) go(idx + (d < 0 ? 1 : -1)); });
  // phones: follow the native scroll position
  cf.addEventListener('scroll', () => {
    if (!small.matches) return;
    const mid = cf.scrollLeft + cf.clientWidth / 2;
    let best = 0, bd = Infinity;
    items.forEach((it, i) => { const d = Math.abs(it.offsetLeft + it.offsetWidth / 2 - mid); if (d < bd) { bd = d; best = i; } });
    if (best !== idx) { idx = best; cap.textContent = items[idx].dataset.cap; }
  }, { passive: true });
  small.addEventListener('change', () => { items.forEach((it) => (it.style.transform = it.style.opacity = '')); layout(); });
  layout();
}

/* ---------- nav chrome: glass deepens on scroll, the island slips away while reading down, current section lit ---------- */
export function chromeScene() {
  const nav = $('#nav');
  let scrolled = false, away = false, acc = 0;
  const links = $$('.links a');
  const io = new IntersectionObserver((es) => es.forEach((e) => {
    if (!e.isIntersecting) return;
    links.forEach((a) => a.classList.toggle('cur', a.getAttribute('href') === '#' + e.target.id));
  }), { rootMargin: '-45% 0px -50% 0px' });
  links.forEach((a) => { const t = $(a.getAttribute('href')); if (t) io.observe(t); });
  scene({
    update() {
      const s = env.y > 20;
      if (s !== scrolled) { scrolled = s; nav.classList.toggle('scrolled', s); }
      acc = env.dy > 0 ? acc + env.dy : 0;
      const a = env.y > env.vh && acc > 140 && !nav.classList.contains('open');
      if (env.dy < -4 || env.y < env.vh) { if (away) { away = false; nav.classList.remove('away'); } }
      else if (a && !away) { away = true; nav.classList.add('away'); }
      return false;
    },
  });
}

/* ---------- a soft light follows the pointer (desktop only) ---------- */
export function cursorScene() {
  if (!env.fine || env.reduce) return;
  const g = $('.cursor-glow');
  let x = innerWidth / 2, y = innerHeight / 3, cx = x, cy = y;
  addEventListener('pointermove', (e) => { x = e.clientX; y = e.clientY; g.classList.add('on'); wake(); }, { passive: true });
  document.addEventListener('pointerleave', () => g.classList.remove('on'));
  scene({
    update() {
      cx = follow(cx, x, 0.16); cy = follow(cy, y, 0.16);
      g.style.transform = `translate3d(${cx.toFixed(1)}px, ${cy.toFixed(1)}px, 0)`;
      return cx !== x || cy !== y;
    },
  });
}
