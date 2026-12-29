// player.js - The site's play bar (Spotify-style), the shared analysis frame, ambient colour and keyboard shortcuts.
import { $, $$, env, scene, follow, wake } from './engine.js';
import * as A from './audio.js';
import { amb, fitCanvas, STYLES } from './viz.js';

const root = document.documentElement;
const fmt = (s) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`;
const hex = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
const cssColor = (v) => {
  v = v.trim();
  if (v.startsWith('#')) return hex(v.length === 4 ? '#' + [...v.slice(1)].map((c) => c + c).join('') : v);
  const m = v.match(/[\d.]+/g); return m ? m.slice(0, 3).map(Number) : [0, 0, 0];
};
function hsl(h, s, l) {
  s /= 100; l /= 100;
  const k = (n) => (n + h / 30) % 12, a = s * Math.min(l, 1 - l);
  const f = (n) => Math.round(255 * (l - a * Math.max(-1, Math.min(k(n) - 3, 9 - k(n), 1))));
  return [f(0), f(8), f(4)];
}
const toHex = (c) => '#' + c.map((x) => x.toString(16).padStart(2, '0')).join('');

/** One analysis frame per animation frame, shared by every canvas on the page. */
export const data = { spec: new Float32Array(A.BANDS), wave: new Float32Array(128), live: false, level: 0, bass: 0 };

/* ---------- ambient colour: from the track (dynamic) or from the accent ---------- */
let dynamic = true;
let target = amb.c.map((c) => c.slice());
export function setDynamic(v) { dynamic = v; applyAmbient(); }
export function applyAmbient() {
  let cols;
  if (dynamic) cols = A.track().colors.map(hex);
  else { const h = +getComputedStyle(root).getPropertyValue('--h') || 218; cols = [hsl(h - 18, 100, 62), hsl(h + 18, 95, 70), hsl(h + 60, 80, 62)]; }
  cols.forEach((c, i) => root.style.setProperty(`--amb-${i + 1}`, toHex(c)));
  target = cols;
  wake();
}
export function readTheme() {
  const cs = getComputedStyle(root);
  amb.bg = cssColor(cs.getPropertyValue('--bg'));
  amb.ink = cssColor(cs.getPropertyValue('--ink'));
  wake(true);
}

export function initPlayer() {
  const bar = $('#player'), seek = $('#pl-seek'), cur = $('#pl-cur'), dur = $('#pl-dur');
  const title = $('#pl-title'), artist = $('#pl-artist'), vol = $('#pl-vol'), mute = $('#pl-mute');
  const playBtns = $$('[data-play]');
  for (const l of $$('[data-play-label]')) l.dataset.idle = l.textContent;

  const sync = () => {
    const on = A.playing();
    root.classList.toggle('is-playing-page', on);
    for (const b of playBtns) {
      b.classList.toggle('is-playing', on);
      if (!b.hasAttribute('data-hint')) b.setAttribute('aria-label', on ? 'Pause' : b.classList.contains('btn-play') ? 'Play the Melodix intro' : 'Play');
    }
    for (const l of $$('[data-play-label]')) l.textContent = on ? 'Pause' : l.dataset.idle;
    $('#st-stage')?.classList.toggle('live', on);
    const s = $('#st-status'); if (s) s.textContent = on ? `Live: ${A.track().title}, through your EQ and effects.` : 'Preview. Press play to drive it with real audio.';
    wake();
  };
  const trackInfo = () => {
    const t = A.track();
    title.textContent = t.title; artist.textContent = t.artist;
    for (const id of ['rp-title', 'yo-title']) { const el = $('#' + id); if (el) el.textContent = t.title; }
    dur.textContent = fmt(A.duration());
    applyAmbient(); sync();
  };
  A.on((type) => (type === 'state' ? sync() : type === 'track' ? trackInfo() : type === 'volume' ? volUi() : null));

  for (const b of playBtns) b.addEventListener('click', () => { A.toggle(); bar.classList.add('show'); });
  $('#pl-next').addEventListener('click', () => A.skip(1));
  $('#pl-prev').addEventListener('click', () => A.skip(-1));
  $('#pl-like').addEventListener('click', (e) => { const b = e.currentTarget; b.setAttribute('aria-pressed', String(b.getAttribute('aria-pressed') !== 'true')); });

  // volume + mute
  const volUi = () => {
    vol.value = A.state.volume;
    vol.style.setProperty('--fill', `${A.state.volume * 100}%`);
    vol.style.setProperty('--f', A.state.volume);
    const m = A.state.muted || A.state.volume === 0;
    mute.classList.toggle('muted', m);
    mute.setAttribute('aria-label', m ? 'Unmute' : 'Mute');
  };
  vol.addEventListener('input', () => { A.setMuted(false); A.setVolume(+vol.value); });
  mute.addEventListener('click', () => A.setMuted(!A.state.muted));
  volUi();

  // seek: drag the wavy bar, or arrow keys on it
  let dragging = false, dragP = 0;
  const at = (e) => { const r = seek.getBoundingClientRect(); return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)); };
  seek.addEventListener('pointerdown', (e) => { dragging = true; seek.setPointerCapture(e.pointerId); seek.classList.add('drag'); dragP = at(e); paintProgress(dragP); });
  seek.addEventListener('pointermove', (e) => { if (dragging) { dragP = at(e); paintProgress(dragP); } });
  const end = () => { if (!dragging) return; dragging = false; seek.classList.remove('drag'); A.seek(dragP); wake(); };
  seek.addEventListener('pointerup', end); seek.addEventListener('pointercancel', end);
  seek.addEventListener('keydown', (e) => {
    const d = e.key === 'ArrowRight' ? 0.05 : e.key === 'ArrowLeft' ? -0.05 : 0;
    if (d) { e.preventDefault(); A.seek(A.position() + d); paintProgress(A.position()); }
  });
  let lastSec = -1;
  function paintProgress(p) {
    seek.style.setProperty('--p', p.toFixed(4));
    const sec = Math.floor(p * A.duration());
    if (sec !== lastSec) { lastSec = sec; cur.textContent = fmt(sec); seek.setAttribute('aria-valuenow', String(Math.round(p * 100))); seek.setAttribute('aria-valuetext', `${fmt(sec)} of ${fmt(A.duration())}`); }
  }

  // shared analysis, ambient lerp, play-bar visibility, progress, the wave above the bar
  const wave = fitCanvas($('#pl-wave'));
  const flat = matchMedia('(max-height: 500px)'); // a phone on its side: the bar only takes room while music plays
  let shown = false, lvl = 0, bass = 0;
  scene({
    update() {
      data.live = A.spectrum(data.spec, env.time);
      A.waveform(data.wave, env.time);
      let sum = 0; for (let i = 0; i < 24; i++) sum += data.spec[i];
      lvl = follow(lvl, sum / 24, 0.3); bass = follow(bass, (data.spec[2] + data.spec[3] + data.spec[4]) / 3, 0.35);
      data.level = lvl; data.bass = bass;

      let moving = false;
      for (let k = 0; k < 3; k++) for (let j = 0; j < 3; j++) {
        const v = follow(amb.c[k][j], target[k][j], 0.05);
        if (v !== amb.c[k][j]) moving = true;
        amb.c[k][j] = v;
      }

      const show = A.playing() || (env.y > env.vh * 0.55 && !flat.matches);
      if (show !== shown) { shown = show; bar.classList.toggle('show', show); }

      if (A.playing() && !dragging) paintProgress(A.position());
      if (A.playing() && shown) {
        const { ctx, w, h } = wave;
        ctx.clearRect(0, 0, w, h);
        ctx.globalAlpha = 0.85;
        STYLES.liquid(ctx, w, h, data.spec);
        ctx.globalAlpha = 1;
      }
      return A.playing() || moving;
    },
  });

  trackInfo();
  paintProgress(0);
  initKeys();
}

/* ---------- keyboard: the app's shortcuts drive this page's music ---------- */
function initKeys() {
  const kb = $('#kb');
  const flash = (k) => {
    const li = kb?.querySelector(`[data-k="${k}"]`);
    if (!li) return;
    li.classList.add('hit');
    clearTimeout(li._t); li._t = setTimeout(() => li.classList.remove('hit'), 420);
  };
  addEventListener('keydown', (e) => {
    const t = e.target;
    if (t.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName)) return;
    const ctrl = e.ctrlKey || e.metaKey;
    if (e.key === ' ' && !ctrl && !e.altKey) {
      if (t.closest('button, a, [role="slider"], [role="tab"], [role="radio"], .cf')) return; // let the control handle it
      e.preventDefault(); A.toggle(); $('#player').classList.add('show'); flash('space');
    } else if (ctrl && e.key === 'ArrowRight') { e.preventDefault(); A.skip(1); flash('next'); }
    else if (ctrl && e.key === 'ArrowLeft') { e.preventDefault(); A.skip(-1); flash('prev'); }
    else if (ctrl && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
      e.preventDefault(); A.setMuted(false); A.setVolume(Math.min(1, Math.max(0, A.state.volume + (e.key === 'ArrowUp' ? 0.05 : -0.05)))); flash('vol');
    } else if (e.shiftKey && (e.key === 'ArrowRight' || e.key === 'ArrowLeft') && A.playing()) {
      e.preventDefault(); A.seek(A.position() + (e.key === 'ArrowRight' ? 5 : -5) / A.duration());
    } else if (!ctrl && !e.altKey && e.key.length === 1) {
      const k = e.key.toLowerCase();
      if (k === 'm') { A.setMuted(!A.state.muted); flash('m'); }
      else if (k === 'l') { $('#lyrics').scrollIntoView({ behavior: env.reduce ? 'auto' : 'smooth' }); flash('l'); }
      else if (k === 'f') flash('f');
      else if (k === 'p') flash('p');
      else if (k === '/') { e.preventDefault(); $('#search').scrollIntoView({ behavior: env.reduce ? 'auto' : 'smooth' }); flash('search'); }
    }
  });
}
