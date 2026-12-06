/*
 * Melodix liquid glass (desktop), the same feel as the Android app:
 *
 * - Spring physics shared by every water drop (MelodixLiquid.spring).
 * - Liquid tabs: a glass drop behind the selected button of a row of tabs. Moving to
 *   another tab, its front edge springs ahead and its back edge follows, so the drop
 *   stretches toward the new tab, gets thinner (a long drop is a thin drop), then
 *   pulls together with a small wobble.
 * - The search pill tucks into a small glass island while a page scrolls down, and
 *   grows back when it scrolls up (like Home on Android).
 *
 * Built to cost nothing while nothing moves: no timers, no loops. A drop wakes only
 * when a tab's "active" class changes: its whole move is worked out at once
 * (dropPath) and handed to the compositor as a transform animation of under a second,
 * so the page does no work per frame. With reduce motion or performance mode on,
 * drops jump and the search pill just fades between its two sizes.
 */
(function () {
  'use strict';

  const root = document.documentElement;
  const reducedQuery = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;

  /** True when motion should be kept to a minimum (settings or Windows). */
  function calm() {
    const b = document.body;
    return !!(b && (b.classList.contains('perf') || b.classList.contains('reduce-motion'))) ||
      root.classList.contains('force-reduced-motion') ||
      !!(reducedQuery && reducedQuery.matches);
  }

  /**
   * A damped spring going from 0 to 1: where it is after [t] seconds.
   * [w] is how fast it moves (rad/s), [z] the damping (below 1 it overshoots and wobbles).
   */
  function spring(t, w, z) {
    if (t <= 0) return 0;
    if (z >= 1) return 1 - Math.exp(-w * t) * (1 + w * t);
    const wd = w * Math.sqrt(1 - z * z);
    return 1 - Math.exp(-z * w * t) * (Math.cos(wd * t) + (z * w / wd) * Math.sin(wd * t));
  }

  /** Seconds until a spring is within 0.2% of its end (when to stop drawing). */
  function settleTime(w, z) {
    return Math.log(500) / (Math.min(z, 1) * w);
  }

  // The Android drop's springs: the front edge quick with a little overshoot,
  // the back edge slower and softer, so the drop stretches and then wobbles as it lands.
  const FRONT = { w: 23, z: 0.7 };
  const BACK = { w: 14, z: 0.55 };

  /** How much thinner a drop gets at full stretch, and the stretch (in drop lengths) for it. */
  const THIN = 0.2;
  const FULL_STRETCH = 1.5;

  /**
   * When the back edge lands past the front one, the drop squashes: never below
   * this part of its length, and a squashed drop is a little wider (WIDEN at most),
   * like water keeping its volume.
   */
  const SQUASH_MIN = 0.75;
  const WIDEN = 0.08;

  /**
   * Shapes one frame of a moving drop: from its two edges [a] and [b] along the
   * move and its length at rest, gives where it starts, how long it is and how
   * wide it is (1 = as at rest).
   */
  function dropFrame(a, b, rest) {
    let lo = Math.min(a, b); // while it wobbles the edges may cross: it is still one drop
    let len = Math.max(a, b) - lo;
    if (len >= rest) {
      const stretch = Math.min(1, (len - rest) / (rest * FULL_STRETCH));
      return { start: lo, len, wide: 1 - THIN * stretch };
    }
    const min = rest * SQUASH_MIN;
    const squash = Math.min(1, (rest - len) / (rest - min));
    if (len < min) {
      lo -= (min - len) / 2; // stays centred where the two edges are
      len = min;
    }
    return { start: lo, len, wide: 1 + WIDEN * squash };
  }

  /**
   * Long jumps glide instead of zipping: past three drop lengths, both springs get
   * a little softer the further it goes (never below 72% of their speed).
   */
  function pace(dist, rest) {
    const easy = rest * 3;
    return dist <= easy ? 1 : Math.max(0.72, Math.pow(easy / dist, 0.3));
  }

  /**
   * Keeps a drop on its track ({lo, hi}: the outer edges of the first and last
   * button). Where the spring would carry it past an end, it presses against that
   * end and flattens there (a little wider, like water against glass) instead of
   * leaving the row.
   */
  function onTrack(f, rest, track) {
    if (!track || track.hi - track.lo < rest) return f;
    let start = f.start;
    let end = f.start + f.len;
    if (start >= track.lo && end <= track.hi) return f;
    start = Math.max(start, track.lo);
    end = Math.min(end, track.hi);
    const min = rest * SQUASH_MIN;
    if (end - start < min) {
      if (start <= track.lo) end = start + min;
      else start = end - min;
    }
    const len = end - start;
    const wide = len < rest ? 1 + WIDEN * Math.min(1, (rest - len) / (rest - min)) : f.wide;
    return { start, len, wide };
  }

  /**
   * A drop's whole move from [from] to [to] ({a, b}: its two edges along the move;
   * {c, d}: where it is across, and how big), worked out in advance, one step per
   * 1/60 s. Each step: {a, b, c, d, wide, back} (back: how far the slow edge is, 0-1).
   * [track] ({lo, hi}, optional) is the stretch it must stay on (see onTrack).
   * Played with element.animate on transform, the move runs on the compositor: it
   * costs the page nothing per frame and stays smooth while the page is busy (as it
   * is just after a click, drawing the new page).
   */
  function dropPath(from, to, track) {
    const forward = (to.a + to.b) > (from.a + from.b);
    const rest = Math.max(1, to.b - to.a);
    const k = pace(Math.abs((to.a + to.b) - (from.a + from.b)) / 2, rest);
    const fw = FRONT.w * k;
    const bw = BACK.w * k;
    const end = settleTime(bw, BACK.z);
    const n = Math.ceil(end * 60);
    const fc = from.c || 0, fd = from.d || 0, tc = to.c || 0, td = to.d || 0;
    // The track always holds where the drop starts and lands.
    const lane = track ? { lo: Math.min(track.lo, to.a, from.a), hi: Math.max(track.hi, to.b, from.b) } : null;
    const steps = [];
    for (let i = 0; i <= n; i++) {
      const t = (i / n) * end;
      const front = spring(t, fw, FRONT.z);
      const back = spring(t, bw, BACK.z);
      // The edge on the side it moves toward leads; the other one follows.
      const a = from.a + (to.a - from.a) * (forward ? back : front);
      const b = from.b + (to.b - from.b) * (forward ? front : back);
      const f = onTrack(dropFrame(a, b, rest), rest, lane);
      steps.push({ a: f.start, b: f.start + f.len, c: fc + (tc - fc) * front, d: fd + (td - fd) * front, wide: f.wide, back });
    }
    steps[n] = { a: to.a, b: to.b, c: tc, d: td, wide: 1, back: 1 }; // lands exactly
    return { steps, ms: end * 1000 };
  }

  /** The step of [path] shown [ms] into it (where a drop is when a new move cuts in). */
  function pathAt(path, ms) {
    const last = path.steps.length - 1;
    return path.steps[Math.max(0, Math.min(last, Math.round((ms / path.ms) * last)))];
  }

  // ---------------------------------------------------------------- liquid tabs

  /**
   * Puts a glass drop behind the ".active" button of [container]. [item] picks the
   * buttons; [look] is "accent" (accent glass), "soft" (tinted) or "clear". Rows and
   * columns are both handled (told apart by where the buttons sit).
   */
  function liquidTabs(container, item, look) {
    if (!container || container.querySelector(':scope > .liquid-drop')) return;
    const drop = document.createElement('span');
    drop.className = 'liquid-drop is-gone' + (look && look !== 'accent' ? ' is-' + look : '');
    drop.setAttribute('aria-hidden', 'true');
    // The drop is placed inside the row: it must be positioned (sticky ones already are).
    if (getComputedStyle(container).position === 'static') container.style.position = 'relative';
    container.classList.add('has-liquid-drop');
    container.insertBefore(drop, container.firstChild);

    let cur = null; // where the drop is (or lands): { a, b } along the row, { c, d } across it
    let vertical = false;
    let anim = null; // the move being played, and its path
    let path = null;
    let pending = 0;

    /** The button's box in the container, along and across the row. */
    function box(btn) {
      let x = 0;
      let y = 0;
      let n = btn;
      while (n && n !== container) {
        x += n.offsetLeft;
        y += n.offsetTop;
        n = n.offsetParent;
      }
      if (n !== container) {
        // The container is not the offset parent (should not happen: CSS makes it relative).
        const cr = container.getBoundingClientRect();
        const br = btn.getBoundingClientRect();
        x = br.left - cr.left + container.scrollLeft;
        y = br.top - cr.top + container.scrollTop;
      }
      return vertical
        ? { a: y, b: y + btn.offsetHeight, c: x, d: btn.offsetWidth }
        : { a: x, b: x + btn.offsetWidth, c: y, d: btn.offsetHeight };
    }

    /** A column when the first two buttons sit one above the other. */
    function readDirection() {
      const items = container.querySelectorAll(item);
      if (items.length < 2) return false;
      return items[1].offsetTop > items[0].offsetTop + items[0].offsetHeight / 2 &&
        Math.abs(items[1].offsetLeft - items[0].offsetLeft) < 4;
    }

    // The drop's real size (set once per move, to the size it lands at). While it
    // moves only its transform changes: stretching and thinning are a scale, so the
    // graphics card draws every frame and the page is never laid out again.
    let size = { len: 0, d: 0 };

    function setSize(p) {
      size = { len: Math.max(1, p.b - p.a), d: Math.max(1, p.d) };
      drop.style.width = (vertical ? size.d : size.len).toFixed(1) + 'px';
      drop.style.height = (vertical ? size.len : size.d).toFixed(1) + 'px';
    }

    /** The transform that draws the drop at [p] ({a, b} along, {c, d} across); [wide] thins or widens it. */
    function transformFor(p, wide) {
      const along = Math.max(0, p.b - p.a) / size.len;
      const across = (p.d * wide) / size.d;
      const off = p.c + (p.d * (1 - wide)) / 2; // thinner, but still centred
      return vertical
        ? `translate3d(${off.toFixed(1)}px, ${p.a.toFixed(1)}px, 0) scale(${across.toFixed(4)}, ${along.toFixed(4)})`
        : `translate3d(${p.a.toFixed(1)}px, ${off.toFixed(1)}px, 0) scale(${along.toFixed(4)}, ${across.toFixed(4)})`;
    }

    function paint(p, wide) {
      drop.style.transform = transformFor(p, wide);
    }

    /** Ends a running move, leaving [cur] where the drop was at that moment. */
    function stop() {
      if (anim) {
        cur = pathAt(path, anim.currentTime || 0);
        anim.cancel();
        anim = null;
      }
      drop.classList.remove('is-moving');
    }

    /** The stretch the drop may use: from the first button's outer edge to the last one's. */
    function track() {
      let lo = Infinity;
      let hi = -Infinity;
      container.querySelectorAll(item).forEach((b) => {
        if (!b.offsetParent || !b.offsetWidth) return;
        const p = box(b);
        lo = Math.min(lo, p.a);
        hi = Math.max(hi, p.b);
      });
      return lo < hi ? { lo, hi } : null;
    }

    const same = (p, q) => Math.abs(p.a - q.a) < 1 && Math.abs(p.b - q.b) < 1 && Math.abs(p.c - q.c) < 1 && Math.abs(p.d - q.d) < 1;

    /** Moves the drop to the active button: with the spring, or straight there. */
    function sync(animate) {
      pending = 0;
      const btn = container.querySelector(item + '.active');
      // Nothing selected, or the row is not on screen (display: none): no drop.
      if (!btn || !btn.offsetParent || btn.offsetWidth === 0) {
        stop();
        cur = null;
        drop.classList.add('is-gone');
        return;
      }
      vertical = readDirection();
      const to = box(btn);
      // Already on its way there (a re-check or a resize during the move): let it land.
      if (anim && same(to, cur)) return;
      const wasGone = drop.classList.contains('is-gone');
      drop.classList.remove('is-gone');
      stop();
      if (!cur || wasGone || !animate || same(to, cur) || calm()) {
        cur = to;
        setSize(to);
        paint(to, 1);
        return;
      }
      const from = cur;
      cur = to;
      setSize(to);
      paint(to, 1); // where it rests once the move is over
      path = dropPath(from, to, track());
      drop.classList.add('is-moving');
      anim = drop.animate(path.steps.map((p) => ({ transform: transformFor(p, p.wide) })), { duration: path.ms, easing: 'linear' });
      anim.onfinish = () => {
        anim = null;
        drop.classList.remove('is-moving');
        // Landed: if the button moved meanwhile (the page was still settling), go to it.
        sync(true);
      };
    }

    /** Several class changes in a row (old tab off, new tab on) make one move. */
    function schedule(animate) {
      if (pending) return;
      pending = requestAnimationFrame(() => sync(animate));
    }

    // Wakes only when a button's class changes (it becomes active or not).
    new MutationObserver((records) => {
      for (const r of records) {
        if (r.target !== drop && r.target.matches && r.target.matches(item)) {
          schedule(true);
          return;
        }
      }
    }).observe(container, { subtree: true, attributes: true, attributeFilter: ['class'] });

    // A new size (window, panel, the row just shown) or anything in the row changing
    // size (a heading or search box appearing above the buttons, a button hidden):
    // put the drop where its button now is. During a move it is checked on landing.
    const resized = new ResizeObserver(() => { if (!anim) sync(false); });
    resized.observe(container);
    for (const child of container.children) if (child !== drop) resized.observe(child);

    sync(false);
  }

  // ---------------------------------------------------------------- search island

  /**
   * The search pill tucks into a small glass island while the page scrolls down and
   * comes back when it scrolls up, near the top, or when it is used (click, Ctrl+K).
   */
  function searchIsland() {
    const nav = document.querySelector('.top-nav');
    const input = document.getElementById('search-input');
    const scroller = document.getElementById('main-content');
    if (!nav || !input || !scroller) return;

    const fullHint = input.getAttribute('placeholder') || '';
    let tucked = false;
    let lastY = scroller.scrollTop;
    let travel = 0; // how far it has gone in one direction
    let ticking = false;

    function set(on) {
      if (on === tucked) return;
      tucked = on;
      nav.classList.toggle('search-tucked', on);
      input.setAttribute('placeholder', on ? (window.t ? window.t('Search') : 'Search') : fullHint);
    }

    /** Never while the search is in use or showing results. */
    function inUse() {
      return document.activeElement === input || input.value.length > 0 ||
        !!document.querySelector('#search-results-container:not(.hidden)');
    }

    function check() {
      ticking = false;
      const y = scroller.scrollTop;
      const dy = y - lastY;
      lastY = y;
      if (inUse() || y < 48) {
        travel = 0;
        set(false);
        return;
      }
      // Small moves in the other direction are not a change of mind.
      travel = (dy > 0) === (travel > 0) ? travel + dy : dy;
      if (travel > 24) set(true);
      else if (travel < -24) set(false);
    }

    scroller.addEventListener('scroll', () => {
      if (!ticking) {
        ticking = true;
        requestAnimationFrame(check);
      }
    }, { passive: true });

    // Used: grow back at once (Ctrl+K focuses the input). Another page starts at the
    // top, and its scroll event brings the full pill back.
    input.addEventListener('focus', () => set(false));
    const pill = nav.querySelector('.search-box-wrapper');
    if (pill) pill.addEventListener('pointerdown', () => set(false), { passive: true });
  }

  // ---------------------------------------------------------------- glass player bar

  /**
   * The player bar floats above the bottom edge as a glass bar (Settings > Theme >
   * Player bar: "Floating glass", the default, or "Full width"). The song's cover shows
   * through it as a soft wash of colour: the cover drawn into a tiny canvas (a few
   * pixels: shrinking it is what blurs it) and stretched across the bar. That is drawn
   * once per song; there is no live blur, so nothing is worked out again per frame.
   */
  const BAR_KEY = 'moodex_bar_style';

  function glassBar() {
    const bar = document.getElementById('playbar');
    if (!bar) return;
    let style = 'float';
    try { if (localStorage.getItem(BAR_KEY) === 'full') style = 'full'; } catch (_) { }

    const seg = document.getElementById('sb-seg-bar');
    function apply() {
      document.body.classList.toggle('lg-bar-float', style === 'float');
      if (seg) {
        seg.querySelectorAll('button[data-v]').forEach((b) => {
          const on = b.dataset.v === style;
          b.classList.toggle('active', on);
          b.setAttribute('aria-checked', on ? 'true' : 'false');
        });
      }
    }
    apply();
    if (seg) {
      seg.addEventListener('click', (e) => {
        const b = e.target.closest('button[data-v]');
        if (!b || b.dataset.v === style) return;
        style = b.dataset.v;
        try { localStorage.setItem(BAR_KEY, style); } catch (_) { }
        apply();
      });
    }

    // The cover wash, under everything else in the bar.
    const glass = document.createElement('div');
    glass.className = 'lg-bar-glass';
    glass.setAttribute('aria-hidden', 'true');
    const canvas = document.createElement('canvas');
    canvas.width = 40;
    canvas.height = 10;
    glass.appendChild(canvas);
    bar.insertBefore(glass, bar.firstChild);
    const ctx = canvas.getContext('2d');

    const art = document.getElementById('playbar-artwork');
    let token = 0; // a newer song wins over a cover still loading
    function paintCover() {
      const src = art.getAttribute('src');
      const mine = ++token;
      if (!src) {
        glass.classList.remove('has-art');
        return;
      }
      const img = new Image();
      img.decoding = 'async';
      img.onload = () => {
        if (mine !== token || !img.naturalWidth) return;
        // The middle band of the cover, stretched to the bar's long, thin shape.
        const band = img.naturalHeight * 0.45;
        ctx.clearRect(0, 0, canvas.width, canvas.height);
        ctx.filter = 'blur(1.2px) saturate(1.35)';
        ctx.drawImage(img, 0, (img.naturalHeight - band) / 2, img.naturalWidth, band, -2, -2, canvas.width + 4, canvas.height + 4);
        glass.classList.add('has-art');
      };
      img.onerror = () => { if (mine === token) glass.classList.remove('has-art'); };
      img.src = src;
    }
    if (art) {
      // Only when the song (its cover) changes.
      new MutationObserver(paintCover).observe(art, { attributes: true, attributeFilter: ['src'] });
      paintCover();
    }
  }

  // ---------------------------------------------------------------- play button squeeze

  /**
   * The big play button is soft: pressed, it flattens a little under the pointer (it
   * already grows wider, so it squashes like a drop); let go, it springs back with a
   * small jelly wobble. Uses the "scale" property (the stylesheet locks "transform" on
   * this button) and runs on the compositor. Nothing when motion is kept calm.
   */
  const PRESS = 0.86; // how flat it gets while held
  const JELLY = { w: 30, z: 0.32 }; // a quick, bouncy spring back

  function squeezePlay() {
    const btn = document.getElementById('btn-play-pause');
    if (!btn || !btn.animate) return;
    let held = null;

    // The spring back from flat, worked out once: taller than round for a moment,
    // then round. A drop keeps its volume, so it is narrower while it is taller.
    const end = settleTime(JELLY.w, JELLY.z);
    const n = Math.ceil(end * 60);
    const back = [];
    for (let i = 0; i <= n; i++) {
      const y = PRESS + (1 - PRESS) * spring((i / n) * end, JELLY.w, JELLY.z);
      const x = 1 - (y - 1) * 0.5;
      back.push({ scale: `${x.toFixed(4)} ${y.toFixed(4)}` });
    }
    back[n] = { scale: '1 1' };

    btn.addEventListener('pointerdown', (e) => {
      if (e.button !== 0 || calm()) return;
      if (held) held.cancel();
      held = btn.animate([{ scale: '1 1' }, { scale: `1 ${PRESS}` }],
        { duration: 140, easing: 'cubic-bezier(0.2, 0, 0, 1)', fill: 'forwards' });
    });
    const release = () => {
      if (!held) return;
      held.cancel();
      held = null;
      btn.animate(back, { duration: end * 1000, easing: 'linear' });
    };
    btn.addEventListener('pointerup', release);
    btn.addEventListener('pointercancel', release);
    btn.addEventListener('pointerleave', release);
  }

  // ---------------------------------------------------------------- start

  /** The rows of tabs that get a drop: [container, button selector, look]. */
  const ROWS = [
    ['#settings-nav', '.settings-nav-btn', 'accent'],
    ['#audio-tabs', '.audio-tab', 'accent'],
    ['#dl-mode-tabs', '.dl-mode-tab', 'accent'],
    ['#wrapped-periods', '.wrapped-period-tab', 'accent'],
    ['#search-filter-chips', '.search-chip', 'soft'],
    ['#artist-horiz-tabs', '.artist-horiz-tab', 'clear'],
    ['.sb-seg', 'button', 'clear'],
  ];

  function start() {
    for (const [sel, item, look] of ROWS) {
      document.querySelectorAll(sel).forEach((c) => liquidTabs(c, item, look));
    }
    searchIsland();
    glassBar();
    squeezePlay();
  }

  window.MelodixLiquid = { spring, settleTime, calm, dropFrame, dropPath, pathAt, onTrack, FRONT, BACK, THIN, FULL_STRETCH, liquidTabs };

  // Marked now (this script is at the end of the page, so the body is there), before
  // app.js starts drawing the sidebar when the page is ready.
  if (document.body) document.body.classList.add('liquid-glass');
  else document.addEventListener('DOMContentLoaded', () => document.body.classList.add('liquid-glass'));

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
