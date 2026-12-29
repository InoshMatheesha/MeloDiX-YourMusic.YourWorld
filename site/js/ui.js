// ui.js - Event-driven pieces: theme, accent, menu, FAQ, reveals, pointer effects, language roll, release info, easter egg.
import { $, $$, env } from './engine.js';

const REPO = 'InoshMatheesha/MeloDiX-YourMusic.YourWorld';
const root = document.documentElement;
const store = (k, v) => { try { v === undefined ? localStorage.removeItem(k) : localStorage.setItem(k, v); } catch {} };
const load = (k) => { try { return localStorage.getItem(k); } catch { return null; } };

/* ---------- theme: saved choice > system; circular reveal from the toggle ---------- */
export function initTheme(onChange) {
  const btns = $$('[data-theme-toggle]');
  const metas = $$('meta[name="theme-color"]');
  const label = () => {
    const light = root.dataset.theme === 'light';
    for (const b of btns) b.setAttribute('aria-label', light ? 'Switch to dark theme' : 'Switch to light theme');
  };
  const apply = (t, save) => {
    root.dataset.theme = t;
    if (save) { metas.forEach((m) => (m.content = t === 'light' ? '#F6F7FB' : '#07090F')); store('melodix-theme', t); }
    label();
    onChange?.(t);
  };
  label();
  for (const btn of btns) btn.addEventListener('click', () => {
    const next = root.dataset.theme === 'light' ? 'dark' : 'light';
    if (!document.startViewTransition || env.reduce) {
      root.classList.add('theme-fade');
      apply(next, true);
      setTimeout(() => root.classList.remove('theme-fade'), 400);
      return;
    }
    const r = btn.getBoundingClientRect();
    const x = r.left + r.width / 2, y = r.top + r.height / 2;
    const end = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
    document.startViewTransition(() => apply(next, true)).ready.then(() => {
      root.animate(
        { clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${end}px at ${x}px ${y}px)`] },
        { duration: 700, easing: 'cubic-bezier(.2,.8,.2,1)', pseudoElement: '::view-transition-new(root)' },
      );
    }).catch(() => {});
  });
  matchMedia('(prefers-color-scheme: light)').addEventListener('change', (e) => { if (!load('melodix-theme')) apply(e.matches ? 'light' : 'dark', false); });
}

/* ---------- accent: one hue drives every accent token; dynamic colour follows the track ---------- */
export function initAccent(onAccent, onDynamic) {
  const sw = $('#swatches'), dyn = $('#dyn-on');
  if (!sw) return;
  const cur = String(load('melodix-hue') || 218);
  const mark = (h) => [...sw.children].forEach((b) => b.setAttribute('aria-checked', String(b.dataset.hue === h)));
  mark(cur);
  const set = (b) => {
    const h = b.dataset.hue;
    root.style.setProperty('--h', h);
    store('melodix-hue', h === '218' ? undefined : h);
    mark(h);
    onAccent?.();
  };
  sw.addEventListener('click', (e) => { const b = e.target.closest('[data-hue]'); if (b) set(b); });
  sw.addEventListener('keydown', (e) => {
    const d = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
    if (!d) return;
    e.preventDefault();
    const all = [...sw.children], i = all.findIndex((b) => b.getAttribute('aria-checked') === 'true');
    const b = all[(i + d + all.length) % all.length]; b.focus(); set(b);
  });
  [...sw.children].forEach((b) => (b.tabIndex = b.getAttribute('aria-checked') === 'true' ? 0 : -1));
  sw.addEventListener('click', () => [...sw.children].forEach((b) => (b.tabIndex = b.getAttribute('aria-checked') === 'true' ? 0 : -1)));
  dyn.addEventListener('change', () => onDynamic?.(dyn.checked));
}

/* ---------- island: the phone menu grows out of it ---------- */
export function initMenu() {
  const island = $('#nav'), btn = $('#menu-btn'), menu = $('#menu');
  const isOpen = () => island.classList.contains('open');
  const set = (open, refocus) => {
    if (open === isOpen()) return;
    island.classList.toggle('open', open);
    btn.setAttribute('aria-expanded', String(open));
    btn.setAttribute('aria-label', open ? 'Close menu' : 'Open menu');
    if (open) menu.querySelector('a').focus({ preventScroll: true });
    else if (refocus) btn.focus();
  };
  btn.addEventListener('click', () => set(!isOpen()));
  menu.addEventListener('click', (e) => { if (e.target.closest('a')) set(false); });
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape') set(false, true); });
  document.addEventListener('pointerdown', (e) => { if (!island.contains(e.target)) set(false); });
  matchMedia('(min-width: 901px)').addEventListener('change', (e) => e.matches && set(false));
}

/* ---------- FAQ accordion (height animates via grid rows) ---------- */
export function initFaq() {
  for (const b of $$('.faq-q')) b.addEventListener('click', () => {
    const item = b.closest('.faq-item'), open = !item.classList.contains('open');
    item.classList.toggle('open', open);
    b.setAttribute('aria-expanded', String(open));
  });
}

/* ---------- reveal on view (one-shot); looping accents only run while on screen ---------- */
export function initReveal() {
  const io = new IntersectionObserver((es) => es.forEach((e) => {
    if (!e.isIntersecting) return;
    e.target.classList.add('in');
    io.unobserve(e.target);
  }), { rootMargin: '0px 0px -8% 0px' });
  $$('.rv, #meters').forEach((el) => io.observe(el));
  const loop = new IntersectionObserver((es) => es.forEach((e) => e.target.classList.toggle('is-on', e.isIntersecting)));
  loop.observe($('#download'));
}

/* ---------- desktop pointer effects: a soft spotlight on feature tiles (buttons stay still) ---------- */
export function initPointerFx() {
  if (!env.fine || env.reduce) return;
  let epoch = 0;
  addEventListener('scroll', () => epoch++, { passive: true });
  const track = (el, onMove, onLeave) => {
    let rect = null, seen = -1, raf = 0, ex = 0, ey = 0;
    el.addEventListener('pointermove', (e) => {
      ex = e.clientX; ey = e.clientY;
      if (raf) return;
      raf = requestAnimationFrame(() => {
        raf = 0;
        if (!rect || seen !== epoch) { rect = el.getBoundingClientRect(); seen = epoch; }
        onMove((ex - rect.left) / rect.width, (ey - rect.top) / rect.height, rect);
      });
    });
    el.addEventListener('pointerleave', () => { cancelAnimationFrame(raf); raf = 0; rect = null; onLeave(); });
  };
  for (const c of $$('.tile')) track(c, (x, y) => { c.style.setProperty('--mx', `${(x * 100).toFixed(1)}%`); c.style.setProperty('--my', `${(y * 100).toFixed(1)}%`); }, () => {});
}

/* ---------- "Your music" in a few of the 132 languages ---------- */
export function initLangRoll() {
  const el = $('#lang-word');
  if (!el || env.reduce) return;
  const WORDS = [['Your music', 'en'], ['Tu música', 'es'], ['Ta musique', 'fr'], ['Deine Musik', 'de'], ['ඔබේ සංගීතය', 'si'], ['あなたの音楽', 'ja'], ['موسيقاك', 'ar'], ['तुम्हारा संगीत', 'hi'], ['Твоя музыка', 'ru'], ['당신의 음악', 'ko'], ['A tua música', 'pt']];
  let i = 0, timer = 0;
  const swap = () => {
    el.classList.add('out');
    setTimeout(() => {
      i = (i + 1) % WORDS.length;
      el.textContent = WORDS[i][0]; el.lang = WORDS[i][1]; el.dir = WORDS[i][1] === 'ar' ? 'rtl' : 'ltr';
      el.classList.remove('out'); el.classList.add('pre');
      requestAnimationFrame(() => requestAnimationFrame(() => el.classList.remove('pre')));
    }, 420);
  };
  new IntersectionObserver(([e]) => { clearInterval(timer); if (e.isIntersecting) timer = setInterval(swap, 2000); }).observe(el);
}

/* ---------- phones: a short changelog, and on an iPhone something better than an .exe to tap ---------- */
export function initPhone() {
  const more = $('#log-more');
  more?.addEventListener('click', () => { $('.log').classList.add('all'); more.remove(); });

  // Neither download runs on an iPhone or iPad, so the main button sends the page to a device where one does.
  const ios = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  if (!ios || !navigator.share) return;
  root.classList.add('on-ios');
  for (const a of $$('[data-download]')) {
    const b = document.createElement('button');
    b.type = 'button'; b.className = a.className; b.textContent = 'Send to my PC';
    const icon = a.querySelector('svg');
    if (icon) { const i = icon.cloneNode(true); i.querySelector('use').setAttribute('href', '#i-share'); b.prepend(i); }
    b.addEventListener('click', () => navigator.share({ title: 'Melodix', url: 'https://getmelodix.vercel.app/#download' }).catch(() => {}));
    a.replaceWith(b);
  }
}

/* ---------- live release info: version, size and a direct installer link ---------- */
export function initRelease() {
  // On an Android phone the Android download is the main button (and comes
  // first); everyone else keeps Windows as the main one.
  if (/Android/i.test(navigator.userAgent)) {
    document.documentElement.classList.add('on-android');
    $$('[data-android]').forEach((a) => {
      a.classList.add('btn-pri');
      const twin = a.parentElement && a.parentElement.querySelector('[data-download]');
      if (twin) { twin.classList.remove('btn-pri'); a.parentElement.insertBefore(a, twin); }
    });
  }
  const mb = (n) => `${(n / 1048576).toFixed(1)} MB`;
  // The version in a tag: "v2.1.13" and "android-v3.0.0" both give the part from the first digit.
  const version = (rel) => String(rel.tag_name || '').replace(/^\D+/, '');
  // Windows and Android are released apart (an Android release is never GitHub's
  // "latest"), so the list is read and the newest of each is picked on its own.
  const run = () => fetch(`https://api.github.com/repos/${REPO}/releases?per_page=30`, { headers: { Accept: 'application/vnd.github+json' } })
    .then((r) => (r.ok ? r.json() : Promise.reject(new Error(String(r.status)))))
    .then((list) => {
      const releases = (Array.isArray(list) ? list : []).filter((rel) => !rel.draft && !rel.prerelease);
      const find = (test) => {
        for (const rel of releases) {
          const asset = (rel.assets || []).find((a) => test(a.name));
          if (asset) return { rel, asset };
        }
        return null;
      };
      const win = find((n) => /-setup\.exe$/i.test(n));
      // The Android app is one APK for every phone; older releases had one per chip.
      const droid = find((n) => /^Melodix-.*universal\.apk$/i.test(n)) || find((n) => /^Melodix-.*\.apk$/i.test(n));
      if (win) {
        $$('[data-version]').forEach((el) => (el.textContent = `v${version(win.rel)}`));
        $$('[data-download]').forEach((a) => (a.href = win.asset.browser_download_url));
        $$('[data-size]').forEach((el) => (el.textContent = mb(win.asset.size)));
      }
      if (droid) {
        $$('[data-apk-version]').forEach((el) => (el.textContent = `v${version(droid.rel)}`));
        $$('[data-android]').forEach((a) => (a.href = droid.asset.browser_download_url));
        $$('[data-apk-size]').forEach((el) => (el.textContent = mb(droid.asset.size)));
        if (document.documentElement.classList.contains('on-android')) {
          $$('a.hide-sm[data-download]').forEach((a) => (a.href = droid.asset.browser_download_url));
        }
      }
    })
    .catch(() => {}); // the static links and text stay as they are
  if ('requestIdleCallback' in window) requestIdleCallback(run, { timeout: 3000 }); else setTimeout(run, 1500);
}

/* ---------- easter egg: type "melodix" for a shower of notes ---------- */
export function initEasterEgg() {
  let buf = '';
  addEventListener('keydown', (e) => {
    if (e.ctrlKey || e.metaKey || e.altKey || e.key.length !== 1) return;
    if (e.target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName)) return;
    buf = (buf + e.key.toLowerCase()).slice(-7);
    if (buf === 'melodix') { buf = ''; notes(); }
  });
}
function notes() {
  if (env.reduce) return;
  const cv = document.createElement('canvas');
  cv.className = 'confetti'; cv.setAttribute('aria-hidden', 'true');
  document.body.append(cv);
  const dpr = Math.min(devicePixelRatio || 1, 2), W = innerWidth, H = innerHeight;
  cv.width = W * dpr; cv.height = H * dpr;
  const ctx = cv.getContext('2d');
  ctx.scale(dpr, dpr);
  const cs = getComputedStyle(document.documentElement);
  const cols = [1, 2, 3].map((i) => cs.getPropertyValue(`--amb-${i}`).trim()).concat(['#FFFFFF']);
  const glyphs = ['♪', '♫', '♬', '♩'];
  const ps = Array.from({ length: W < 700 ? 50 : 100 }, () => ({
    x: W / 2 + (Math.random() - 0.5) * 200, y: H * 0.65, vx: (Math.random() - 0.5) * 16, vy: -(9 + Math.random() * 12),
    r: (Math.random() - 0.5) * 0.6, vr: (Math.random() - 0.5) * 0.12, s: 18 + Math.random() * 22,
    c: cols[(Math.random() * cols.length) | 0], g: glyphs[(Math.random() * glyphs.length) | 0],
  }));
  const t0 = performance.now();
  (function frame(t) {
    const age = t - t0;
    ctx.clearRect(0, 0, W, H);
    ctx.globalAlpha = Math.max(0, 1 - age / 2800);
    for (const p of ps) {
      p.vy += 0.38; p.vx *= 0.99; p.x += p.vx; p.y += p.vy; p.r += p.vr;
      ctx.save(); ctx.translate(p.x, p.y); ctx.rotate(p.r);
      ctx.fillStyle = p.c; ctx.font = `700 ${p.s}px system-ui, sans-serif`; ctx.fillText(p.g, 0, 0);
      ctx.restore();
    }
    if (age < 2800) requestAnimationFrame(frame); else cv.remove();
  })(t0);
}
