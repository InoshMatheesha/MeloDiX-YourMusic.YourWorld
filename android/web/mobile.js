// Melodix for Android: phone behaviour, loaded after app.js (mobile.css is
// its look).
//
//  - The desktop "mini window" layout (app.js turns it on for windows under
//    520px) never applies: a phone gets its own layout instead.
//  - Now Playing: tapping or swiping up the mini player opens the app's
//    full-screen player; a swipe down, its chevron or Back closes it.
//  - Dynamic Island: grows out of the front camera for a new song or a
//    download in progress; tap to expand it.
//  - Tab bar: Home, up to four tabs the user picks (Settings > Tab bar),
//    More (every other page).
//  - The system Back button walks back through what is open.
//  - System bar icons follow the theme; light haptics on the controls.
(function () {
  'use strict';
  if (!window.__MELODIX_ANDROID__) return;

  var body = document.body;
  var api = window.electronAPI || {};
  var $ = function (id) { return document.getElementById(id); };
  var phoneQuery = window.matchMedia('(max-width: 760px), (max-height: 500px)');
  function isPhone() { return phoneQuery.matches; }
  function haptic(kind) { try { if (api.haptic) api.haptic(kind || 'tap'); } catch (e) {} }

  // ---- no desktop mini-window layout ---------------------------------------
  // body.classList is one object for the page's life: its add/toggle drop the
  // mini classes before they ever reach the DOM (no flash, no extra style
  // pass on every resize).
  var BLOCKED = { 'mini': 1, 'mini-lyrics-on': 1 };
  (function () {
    var cl = body.classList;
    var toggle = cl.toggle, add = cl.add;
    cl.toggle = function (name, force) {
      if (BLOCKED[name]) { if (cl.contains(name)) cl.remove(name); return false; }
      return arguments.length > 1 ? toggle.call(cl, name, force) : toggle.call(cl, name);
    };
    cl.add = function () {
      var names = Array.prototype.filter.call(arguments, function (n) { return !BLOCKED[n]; });
      return add.apply(cl, names);
    };
    cl.remove('mini', 'mini-lyrics-on');
  })();

  // ---- helpers --------------------------------------------------------------
  function svg(paths, size) {
    return '<svg width="' + (size || 24) + '" height="' + (size || 24) + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" ' +
      'stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + paths + '</svg>';
  }
  function pressEscape() {
    var target = document.activeElement && document.activeElement !== body ? document.activeElement : document;
    var ev = new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true });
    target.dispatchEvent(ev);
  }
  function visible(el) { return !!el && !el.classList.contains('hidden') && el.offsetParent !== null; }

  // ---- Now Playing: the app's full-screen player ------------------------------
  // Tapping (or swiping up) the mini player opens the full-screen player of
  // the desktop app (its "TV karaoke" view: cover, controls, queue, lyrics).
  // Its chevron, a swipe down or Back closes it.
  var rightPanel = $('right-panel');
  var playbar = $('playbar');
  var playbarLeft = playbar && playbar.querySelector('.playbar-left');
  var tvk = $('tv-karaoke');

  function isPlayerOpen() {
    return !!tvk && !tvk.classList.contains('hidden') && !tvk.classList.contains('closing');
  }
  function setPlayer(open) {
    if (!tvk || isPlayerOpen() === open) return;
    if (open) {
      if (typeof window.openTvKaraoke !== 'function') return;
      resetPlayerStyles();
      window.openTvKaraoke();
      syncPlayerActions();
      tvk.classList.toggle('mx-paused', paused);
      if (typeof Island !== 'undefined' && Island) Island.onSheet(true);
      haptic('tick');
    } else if (typeof window.closeTvKaraoke === 'function') {
      window.closeTvKaraoke();
      setTimeout(function () { if (!isPlayerOpen()) resetPlayerStyles(); }, 400);
    }
  }
  window.__mxSetNowPlaying = setPlayer;

  // The player hides its chevron after a few still seconds and brings it back
  // on mouse movement, which a finger does not make: a touch does it here.
  function wakePlayer() {
    if (isPlayerOpen()) tvk.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
  }

  function buildPlayerOpeners() {
    if (playbarLeft) {
      // Tap the mini player (not one of its buttons) to open the player.
      playbarLeft.addEventListener('click', function (e) {
        if (!isPhone()) return;
        if (e.target.closest && e.target.closest('button')) return;
        e.preventDefault();
        e.stopPropagation();
        setPlayer(true);
      }, true);
    }
    attachSwipe();
  }

  // Swipe up on the mini player opens the player; on the player (not on its
  // lyrics or queue, which scroll, nor on a control) it follows the finger
  // down and closes past a point, or springs back.
  function attachSwipe() {
    var startY = 0, startX = 0, dy = 0, mode = null, dragging = false, raf = 0;
    function paint() {
      raf = 0;
      tvk.style.transform = 'translate3d(0,' + Math.max(0, dy) + 'px,0)';
    }
    document.addEventListener('touchstart', function (e) {
      mode = null;
      dragging = false;
      if (!isPhone() || e.touches.length !== 1) return;
      var t = e.target;
      if (isPlayerOpen()) {
        wakePlayer();
        if (t.closest('.lyrics-container, .mini-queue, input, button, #tvk-progress-row, .tvk-panel, .modal-backdrop')) return;
        mode = 'close';
      } else {
        if (!t.closest('#playbar') || t.closest('button')) return;
        mode = 'open';
      }
      startY = e.touches[0].clientY;
      startX = e.touches[0].clientX;
      dy = 0;
    }, { passive: true });
    document.addEventListener('touchmove', function (e) {
      if (mode !== 'close') return;
      dy = e.touches[0].clientY - startY;
      if (!dragging) {
        if (Math.abs(e.touches[0].clientX - startX) > Math.abs(dy)) { mode = null; return; }
        if (dy < 8) return;
        dragging = true;
        tvk.style.animation = 'none';
        tvk.style.transition = 'none';
        tvk.style.willChange = 'transform';
      }
      if (!raf) raf = requestAnimationFrame(paint);
    }, { passive: true });
    function end(e) {
      if (!mode) return;
      var m = mode;
      mode = null;
      if (m === 'open') {
        var t = e.changedTouches && e.changedTouches[0];
        if (t && t.clientY - startY < -40 && Math.abs(t.clientX - startX) < Math.abs(t.clientY - startY)) setPlayer(true);
        return;
      }
      if (!dragging) return;
      dragging = false;
      if (raf) { cancelAnimationFrame(raf); raf = 0; }
      if (dy > Math.min(140, window.innerHeight * 0.16)) {
        // Close from where the finger left it.
        tvk.style.setProperty('--mx-drag', Math.max(0, dy) + 'px');
        tvk.style.transform = '';
        tvk.style.willChange = '';
        setPlayer(false);
      } else {
        tvk.style.transition = 'transform 0.38s cubic-bezier(0.32, 0.72, 0, 1)';
        tvk.style.transform = 'translate3d(0,0,0)';
        setTimeout(function () { tvk.style.willChange = ''; }, 400);
      }
    }
    document.addEventListener('touchend', end, { passive: true });
    document.addEventListener('touchcancel', end, { passive: true });
  }
  // A fresh open plays the slide-up again; a drag's leftovers go.
  function resetPlayerStyles() {
    ['animation', 'transition', 'transform', 'will-change', '--mx-drag'].forEach(function (p) { tvk.style.removeProperty(p); });
  }

  // ---- Player actions: like, download, share -----------------------------------
  // The full-screen player has none of these; its buttons work through the
  // playbar's own, so everything (the download dialog, its progress ring,
  // cancel, local tracks without a download) is the desktop behaviour. They
  // copy their source only while the player is open.
  var mirrors = [];
  function buildPlayerActions() {
    var row = $('tvk-volume-row');
    if (!row || !tvk) return;
    buildVolumeChip(row);
    [['btn-toggle-fav', 'Like'], ['btn-playbar-more', 'Download'], ['btn-open-settings', 'Audio effects']].forEach(function (p) {
      var src = $(p[0]);
      if (!src) return;
      var b = document.createElement('button');
      b.type = 'button';
      b.className = 'mx-tvk-act';
      b.dataset.for = p[0];
      b.setAttribute('aria-label', p[1]);
      b.addEventListener('click', function (e) {
        e.stopPropagation();
        haptic('tap');
        src.click();
      });
      row.appendChild(b);
      var last = '', pending = false;
      function sync() {
        pending = false;
        if (!isPlayerOpen()) return;
        var html = src.innerHTML;
        if (html !== last) {
          last = html;
          b.innerHTML = html;
          Array.prototype.forEach.call(b.querySelectorAll('[id]'), function (n) { n.removeAttribute('id'); });
        }
        b.className = 'mx-tvk-act ' + src.className.replace(/\bbtn-icon-pill\b/g, '');
        b.hidden = src.style.display === 'none';
      }
      new MutationObserver(function () {
        if (!pending) { pending = true; requestAnimationFrame(sync); }
      }).observe(src, { attributes: true, childList: true, subtree: true });
      mirrors.push(sync);
    });
  }
  function syncPlayerActions() { mirrors.forEach(function (f) { f(); }); }

  // ---- The player's queue leaves with the player -------------------------------
  // On the desktop a queue open in the full-screen player becomes the floating
  // card above the playbar when the player closes. A phone has no room for
  // that card (it would sit over Home, half see-through), so the queue closes
  // too and rides down inside the player as one sheet.
  function bindQueueToPlayer() {
    var mq = window.MoodexMiniQueue;
    var root = $('mini-queue');
    if (!mq || !root || typeof mq.onFullscreenChange !== 'function') return;
    var orig = mq.onFullscreenChange;
    var rideTimer = 0;
    mq.onFullscreenChange = function () {
      if (isPhone() && root.classList.contains('open') && root.classList.contains('mq-docked')) {
        // Docked and open while the fullscreen state flips: the player is closing.
        clearTimeout(rideTimer);
        root.classList.add('mx-ride');
        mq.close();
        rideTimer = setTimeout(function () { root.classList.remove('mx-ride'); }, 450);
        return;
      }
      return orig.apply(this, arguments);
    };
  }

  // ---- Volume: the phone's own ------------------------------------------------
  // A phone has volume buttons, so the player has no slider: a small gauge
  // shows the media volume they set (live), and a tap opens Android's volume
  // panel. The app's own volume stays at 100%, so the buttons reach full
  // loudness.
  function buildVolumeChip(row) {
    var N = window.MelodixNative;
    if (!N || typeof N.mediaVolume !== 'function') return;
    var vs = $('volume-slider');
    if (vs) { vs.value = '1'; vs.dispatchEvent(new Event('input')); }

    var chip = document.createElement('button');
    chip.type = 'button';
    chip.className = 'mx-vol-chip';
    chip.setAttribute('aria-label', 'Volume');
    chip.innerHTML =
      '<span class="mx-vol-gauge">' +
        svg('<polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5" fill="currentColor" stroke="none"></polygon>' +
            '<path class="mx-vol-w1" d="M15.5 8.5a5 5 0 0 1 0 7"></path><path class="mx-vol-w2" d="M18.8 5.2a9.6 9.6 0 0 1 0 13.6"></path>' +
            '<line class="mx-vol-x" x1="16" y1="9" x2="22" y2="15"></line><line class="mx-vol-x" x1="22" y1="9" x2="16" y2="15"></line>', 15) +
      '</span><span class="mx-vol-pct"></span>';
    row.insertBefore(chip, row.firstChild);
    var pct = chip.querySelector('.mx-vol-pct');
    var last = -1;
    function show(v) {
      v = Math.max(0, Math.min(100, Math.round(+v || 0)));
      if (v === last) return;
      var first = last < 0;
      last = v;
      chip.style.setProperty('--mx-vol', String(v / 100));
      chip.dataset.level = v === 0 ? 'mute' : v < 50 ? 'low' : 'high';
      pct.textContent = v + '%';
      if (first || !isPlayerOpen()) return;
      // A small bump so a change from the buttons is seen.
      chip.classList.remove('mx-bump');
      void chip.offsetWidth;
      chip.classList.add('mx-bump');
    }
    try { show(N.mediaVolume()); } catch (e) {}
    if (window.__mxOn) window.__mxOn('media-volume', show);
    chip.addEventListener('click', function (e) {
      e.stopPropagation();
      haptic('tap');
      try { N.showVolumePanel(); } catch (err) {}
    });
  }

  phoneQuery.addEventListener('change', function () { if (!isPhone()) setPlayer(false); });

  // Nothing loaded yet: no empty mini player.
  var titleEl = $('playbar-title');
  var emptyTitle = titleEl ? titleEl.textContent.trim() : '';
  var lastTitle = '';
  function syncNoTrack() {
    var t = titleEl ? titleEl.textContent.trim() : '';
    var none = !t || t === emptyTitle || t === 'No track playing';
    body.classList.toggle('mx-no-track', none);
    if (none && isPlayerOpen()) setPlayer(false);
    // A different song after one was already loaded: the island may tell.
    if (!none && lastTitle && t !== lastTitle && typeof Island !== 'undefined' && Island) Island.onTrackChange();
    if (!none) lastTitle = t;
  }
  if (titleEl) new MutationObserver(syncNoTrack).observe(titleEl, { childList: true, characterData: true, subtree: true });
  syncNoTrack();

  // ---- Tab bar and More ---------------------------------------------------------
  // Home is always first and More always last; the user picks up to four tabs
  // between them (Settings > Sidebar, on a phone). Every page the bar does not
  // show is in the More sheet, so each one stays a tap or two away.
  var TAB_POOL = ['nav-favorites', 'nav-local', 'btn-toggle-playlists-drawer', 'nav-queue',
    'nav-downloads', 'nav-albums', 'nav-wrapped', 'btn-toggle-presets-drawer', 'nav-settings'];
  var TAB_DEFAULT = ['btn-toggle-playlists-drawer', 'nav-queue', 'nav-wrapped'];
  var TAB_MAX = 4;
  var tabs = loadTabs();
  var moreBtn = null, moreSheet = null;

  function loadTabs() {
    try {
      var v = JSON.parse(localStorage.getItem('mx_tabs') || 'null');
      if (Array.isArray(v)) {
        v = v.filter(function (id, i) { return TAB_POOL.indexOf(id) >= 0 && v.indexOf(id) === i && $(id); }).slice(0, TAB_MAX);
        if (v.length) return v;
      }
    } catch (e) {}
    return TAB_DEFAULT.slice();
  }
  function saveTabs() {
    try { localStorage.setItem('mx_tabs', JSON.stringify(tabs)); } catch (e) {}
  }
  function inMore(id) { return tabs.indexOf(id) < 0; }

  function labelOf(el, fallback) {
    var l = el && el.querySelector('.nav-label');
    var s = (l && l.textContent.trim()) || (el && el.getAttribute('title')) || fallback;
    return s;
  }
  function escapeHtml(s) { return String(s).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function iconOf(el) {
    // A plain copy: the app's ids and classes (some hide the icon out of
    // place) stay on the original.
    var icon = el && el.querySelector('svg');
    if (!icon) return '';
    var c = icon.cloneNode(true);
    ['id', 'class', 'data-orig-svg'].forEach(function (a) { c.removeAttribute(a); });
    Array.prototype.forEach.call(c.querySelectorAll('[id]'), function (n) { n.removeAttribute('id'); });
    return c.outerHTML;
  }

  // The bar shows the chosen tabs in the chosen order (a CSS variable, so the
  // desktop sidebar of a tablet is left as it is).
  function applyTabs() {
    TAB_POOL.forEach(function (id) {
      var n = $(id);
      if (!n) return;
      var i = tabs.indexOf(id);
      n.classList.toggle('mx-tab-off', i < 0);
      if (i < 0) n.style.removeProperty('--mx-order');
      else n.style.setProperty('--mx-order', String(i + 2));
    });
    if (moreSheet) {
      Array.prototype.forEach.call(moreSheet.querySelectorAll('.mx-more-row'), function (row) {
        row.hidden = !inMore(row.dataset.target);
      });
    }
    syncMoreActive();
  }

  function buildMore() {
    var nav = document.querySelector('#sidebar .sidebar-nav');
    if (!nav) return;
    moreBtn = document.createElement('button');
    moreBtn.type = 'button';
    moreBtn.id = 'mx-nav-more';
    moreBtn.title = 'More';
    moreBtn.innerHTML = '<span class="mx-tab-pill">' + svg('<circle cx="5" cy="12" r="1.6" fill="currentColor"></circle><circle cx="12" cy="12" r="1.6" fill="currentColor"></circle><circle cx="19" cy="12" r="1.6" fill="currentColor"></circle>', 22) + '</span><span class="nav-label">More</span>';
    nav.appendChild(moreBtn);

    // The drawer buttons get the same pill as the tabs; Audio presets also
    // needs a label to be one.
    ['btn-toggle-playlists-drawer', 'btn-toggle-presets-drawer'].forEach(function (id) {
      var b = $(id);
      var icon = b && b.querySelector(':scope > svg');
      if (!icon) return;
      var pill = document.createElement('span');
      pill.className = 'mx-tab-pill';
      b.insertBefore(pill, icon);
      pill.appendChild(icon);
      if (!b.querySelector('.nav-label')) {
        var lab = document.createElement('span');
        lab.className = 'nav-label mx-only';
        lab.textContent = 'Presets';
        b.appendChild(lab);
      }
    });

    moreSheet = document.createElement('div');
    moreSheet.className = 'mx-more-sheet hidden';
    moreSheet.innerHTML = '<div class="mx-more-backdrop"></div><div class="mx-more-card" role="menu"><div class="mx-more-grip"></div></div>';
    var card = moreSheet.querySelector('.mx-more-card');
    TAB_POOL.forEach(function (id) {
      var src = $(id);
      if (!src) return;
      var row = document.createElement('button');
      row.type = 'button';
      row.className = 'mx-more-row';
      row.setAttribute('role', 'menuitem');
      row.dataset.target = id;
      row.innerHTML = iconOf(src) + '<span>' + escapeHtml(labelOf(src, id)) + '</span>';
      row.addEventListener('click', function () {
        setMore(false);
        haptic('tick');
        // Let the sheet start closing before the view work starts.
        requestAnimationFrame(function () { src.click(); });
      });
      card.appendChild(row);
    });
    moreSheet.querySelector('.mx-more-backdrop').addEventListener('click', function () { setMore(false); });
    body.appendChild(moreSheet);

    moreBtn.addEventListener('click', function () {
      haptic('tick');
      setMore(!isMoreOpen());
    });

    // More is "active" while one of its pages is.
    var mo = new MutationObserver(syncMoreActive);
    TAB_POOL.forEach(function (id) { var n = $(id); if (n) mo.observe(n, { attributes: true, attributeFilter: ['class'] }); });
    applyTabs();
  }
  function isMoreOpen() { return !!moreSheet && moreSheet.classList.contains('open'); }
  var moreTimer = 0;
  function setMore(open) {
    if (!moreSheet) return;
    clearTimeout(moreTimer);
    if (open) {
      // Close the playlists/presets drawer first; the two never overlap.
      var drawer = $('rail-drawer');
      if (drawer && drawer.classList.contains('open')) pressEscape();
      // Refresh labels (the language may have changed).
      Array.prototype.forEach.call(moreSheet.querySelectorAll('.mx-more-row'), function (row) {
        var src = $(row.dataset.target);
        var span = row.querySelector('span');
        if (src && span) span.textContent = labelOf(src, span.textContent);
        row.classList.toggle('active', !!src && src.classList.contains('active'));
      });
      moreSheet.classList.remove('hidden');
      void moreSheet.offsetWidth;
      moreSheet.classList.add('open');
    } else {
      moreSheet.classList.remove('open');
      moreTimer = setTimeout(function () { moreSheet.classList.add('hidden'); }, 240);
    }
  }
  function syncMoreActive() {
    if (!moreBtn) return;
    var active = TAB_POOL.some(function (id) { var n = $(id); return inMore(id) && n && n.classList.contains('active'); });
    moreBtn.classList.toggle('active', active);
  }
  // Any other tab closes the More sheet.
  document.addEventListener('click', function (e) {
    if (!isMoreOpen()) return;
    if (e.target.closest && (e.target.closest('.mx-more-sheet') || e.target.closest('#mx-nav-more'))) return;
    setMore(false);
  }, true);

  // ---- Settings: choose the tabs -----------------------------------------------
  // On a phone the desktop Sidebar settings (layout, labels, surface) have
  // nothing to act on; this takes their place there (mobile.css swaps them).
  var tabUi = null;
  function buildTabSettings() {
    var layouts = $('sb-layouts');
    if (!layouts) return;
    var head = layouts.previousElementSibling && layouts.previousElementSibling.classList.contains('ts-custom-head')
      ? layouts.previousElementSibling : layouts;
    tabUi = document.createElement('div');
    tabUi.className = 'mx-tabbar-settings';
    tabUi.innerHTML =
      '<div class="ts-custom-head"><div class="ts-custom-text">' +
        '<span class="settings-section-title">Tab bar</span>' +
        '<span class="ts-custom-sub">Pick up to ' + TAB_MAX + ' tabs between Home and More. The rest are in More.</span>' +
      '</div></div>' +
      '<div class="mx-tabbar-preview" aria-hidden="true"></div>' +
      '<div class="m3-group mx-tabbar-list"></div>' +
      '<button type="button" class="mx-tabbar-reset">Reset to default</button>';
    var list = tabUi.querySelector('.mx-tabbar-list');
    TAB_POOL.forEach(function (id) {
      var src = $(id);
      if (!src) return;
      var row = document.createElement('div');
      row.className = 'setting-item mx-tabbar-row';
      row.dataset.target = id;
      row.innerHTML =
        '<div class="setting-item-top" style="align-items: center;">' +
          '<div class="mx-tabbar-name">' + iconOf(src) + '<span class="setting-name">' + escapeHtml(labelOf(src, id)) + '</span>' +
          '<span class="mx-tabbar-pos"></span></div>' +
          '<button type="button" class="effect-switch-btn" aria-label="Show in the tab bar"><span class="thumb"></span></button>' +
        '</div>';
      row.querySelector('.effect-switch-btn').addEventListener('click', function () { toggleTab(id); });
      list.appendChild(row);
    });
    tabUi.querySelector('.mx-tabbar-reset').addEventListener('click', function () {
      tabs = TAB_DEFAULT.filter(function (id) { return $(id); });
      saveTabs();
      applyTabs();
      renderTabSettings();
      haptic('tick');
    });
    head.parentNode.insertBefore(tabUi, head);
    renderTabSettings();
  }
  function toggleTab(id) {
    var i = tabs.indexOf(id);
    if (i >= 0) {
      if (tabs.length === 1) { nudge(); return; }   // the bar keeps one at least
      tabs.splice(i, 1);
    } else {
      if (tabs.length >= TAB_MAX) { nudge(); return; }
      tabs.push(id);
    }
    saveTabs();
    applyTabs();
    renderTabSettings();
    haptic('tick');
  }
  function nudge() {
    haptic('long');
    var p = tabUi && tabUi.querySelector('.mx-tabbar-preview');
    if (!p) return;
    p.classList.remove('mx-nudge');
    void p.offsetWidth;
    p.classList.add('mx-nudge');
  }
  function renderTabSettings() {
    if (!tabUi) return;
    var preview = tabUi.querySelector('.mx-tabbar-preview');
    var items = ['nav-discover'].concat(tabs);
    preview.innerHTML = items.map(function (id) {
      var src = $(id);
      return '<span class="mx-tabbar-chip">' + iconOf(src) + '<span>' + escapeHtml(labelOf(src, '')) + '</span></span>';
    }).join('') + '<span class="mx-tabbar-chip">' + svg('<circle cx="5" cy="12" r="1.6" fill="currentColor"></circle><circle cx="12" cy="12" r="1.6" fill="currentColor"></circle><circle cx="19" cy="12" r="1.6" fill="currentColor"></circle>', 22) + '<span>More</span></span>';
    Array.prototype.forEach.call(tabUi.querySelectorAll('.mx-tabbar-row'), function (row) {
      var i = tabs.indexOf(row.dataset.target);
      row.querySelector('.effect-switch-btn').classList.toggle('active', i >= 0);
      row.querySelector('.mx-tabbar-pos').textContent = i >= 0 ? String(i + 2) : '';
      row.classList.toggle('is-full', i < 0 && tabs.length >= TAB_MAX);
    });
  }

  // ---- Mini player: progress ring and time --------------------------------------
  // The ring around the cover (--mx-p) and "1:23 / 3:05" beside the artist.
  // Written only when they visibly change, and not while the full-screen
  // player covers the mini one.
  (function () {
    var meta = playbar && playbar.querySelector('.track-meta');
    if (!meta) return;
    var timeEl = document.createElement('span');
    timeEl.className = 'mx-mini-time';
    meta.appendChild(timeEl);
    var lastP = -1, lastText = '';
    function fmt(s) {
      s = Math.max(0, Math.floor(s || 0));
      var m = Math.floor(s / 60), r = s % 60;
      return m + ':' + (r < 10 ? '0' : '') + r;
    }
    function update(a) {
      if (!a || !isPhone() || isPlayerOpen() || body.classList.contains('mx-no-track')) return;
      var dur = isFinite(a.duration) && a.duration > 0 ? a.duration : 0;
      var cur = a.currentTime || 0;
      var p = dur ? Math.min(1, cur / dur) : 0;
      p = Math.round(p * 400) / 400;          // a quarter-percent step is a pixel
      if (p !== lastP) { lastP = p; playbar.style.setProperty('--mx-p', String(p)); }
      var text = dur ? fmt(cur) + ' / ' + fmt(dur) : '';
      if (text !== lastText) { lastText = text; timeEl.textContent = text; }
    }
    function onMedia(e) {
      var a = e.target;
      if (!a || a.tagName !== 'AUDIO') return;
      // Crossfades play a second element: follow whichever is playing.
      if (a.paused && e.type === 'timeupdate' && document.querySelectorAll('audio').length > 1) return;
      update(a);
    }
    ['timeupdate', 'durationchange', 'loadedmetadata', 'seeked', 'emptied'].forEach(function (t) {
      document.addEventListener(t, onMedia, true);
    });
    // Back from the full-screen player: catch up at once.
    if (tvk) new MutationObserver(function () { if (!isPlayerOpen()) update(audioEl()); })
      .observe(tvk, { attributes: true, attributeFilter: ['class'] });
  })();

  // ---- Paused state (for the island) -------------------------------------------
  var paused = true;
  function audioEl() { return document.querySelector('audio'); }
  function syncPaused() {
    var a = audioEl();
    paused = !a || a.paused;
    // The player's cover settles back while paused (like iOS Music).
    if (tvk) tvk.classList.toggle('mx-paused', paused);
    Island.onPlayState(paused);
  }
  document.addEventListener('play', syncPaused, true);
  document.addEventListener('pause', syncPaused, true);
  document.addEventListener('ended', syncPaused, true);

  // ---- Dynamic Island ------------------------------------------------------------
  // Drops in under the search bar for live things only: a download in
  // progress (whose progress otherwise sits on a button that a phone only
  // shows inside Now Playing), and a song change the user did not just tap
  // for (the next song starting by itself, or the headset / notification
  // buttons). The app's own toasts already are island capsules; they line up
  // under it (mobile.css).
  var Island = (function () {
    var root = document.documentElement;
    var el = null, compactEl = null, expandedEl = null;
    var state = 'hidden', kind = null;
    var hideTimer = 0, collapseTimer = 0;
    var geo = { h: 34, eh: { track: 158, download: 132 } };
    var hitEl = null;
    var dl = { active: false, done: false, failed: false };
    var lastTap = 0;

    var ICON = {
      prev: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M6 5h2v14H6zM20 5v14L9.5 12z"/></svg>',
      next: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M16 5h2v14h-2zM4 5v14l10.5-7z"/></svg>',
      play: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M7 4.5v15l12.5-7.5z"/></svg>',
      pause: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M6.5 4.5h4v15h-4zM13.5 4.5h4v15h-4z"/></svg>',
      down: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11"/><polyline points="7 10.5 12 15.5 17 10.5"/><path d="M5 20h14"/></svg>',
      check: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.8" stroke-linecap="round" stroke-linejoin="round"><polyline points="5 12.5 10 17.5 19 7.5"/></svg>',
      fail: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.8" stroke-linecap="round"><line x1="7" y1="7" x2="17" y2="17"/><line x1="17" y1="7" x2="7" y2="17"/></svg>'
    };
    function esc(s) { return escapeHtml(s == null ? '' : s); }
    function fmt(sec) {
      sec = Math.max(0, Math.floor(sec || 0));
      return Math.floor(sec / 60) + ':' + ('0' + (sec % 60)).slice(-2);
    }

    // Where it sits: like the update notice, a little under the status bar
    // and the search bar (mobile.css: --mxi-top), clear of the camera and of
    // the status bar's strip, which takes every touch and, on some phones,
    // draws over what sits in it. It grows from a dot at the top centre.
    function layout() {
      var W = window.innerWidth;
      var H = 36;
      geo.h = H;
      var padTop = 14;
      geo.eh = { track: padTop + 112, download: padTop + 98 };
      root.style.setProperty('--mxi-pad-top', padTop + 'px');
      // Compact: room for the cover and the music bars, no wider.
      var w = Math.max(170, Math.min(W * 0.52, 230));
      var ew = Math.min(W - 16, 420);
      root.style.setProperty('--mxi-cx', (W / 2).toFixed(1) + 'px');
      root.style.setProperty('--mxi-h', H + 'px');
      root.style.setProperty('--mxi-cam-w', H + 'px');
      root.style.setProperty('--mxi-w', w.toFixed(1) + 'px');
      root.style.setProperty('--mxi-ew', ew.toFixed(1) + 'px');
      syncShownHeight();
    }

    function build() {
      el = document.createElement('div');
      el.id = 'mx-island';
      el.setAttribute('role', 'status');
      el.setAttribute('aria-live', 'polite');
      el.dataset.state = 'hidden';
      el.innerHTML = '<div class="mxi-compact"><span class="mxi-lead"></span><span class="mxi-trail"></span></div><div class="mxi-expanded"></div>';
      compactEl = el.firstChild;
      expandedEl = el.lastChild;
      body.appendChild(el);
      el.addEventListener('click', onClick);
      hitEl = document.createElement('div');
      hitEl.id = 'mx-island-hit';
      hitEl.setAttribute('aria-hidden', 'true');
      hitEl.addEventListener('click', function (e) { if (state === 'compact') onClick(e); });
      body.appendChild(hitEl);
      document.addEventListener('pointerdown', function (e) {
        lastTap = Date.now();
        if (state === 'expanded' && !el.contains(e.target)) collapse();
      }, true);
      window.addEventListener('mx-insets', layout);
      window.addEventListener('resize', layout);
      layout();
    }

    function syncShownHeight() {
      var h = state === 'expanded' ? (geo.eh[kind] || 150) : geo.h;
      root.style.setProperty('--mxi-eh', (geo.eh[kind] || 150) + 'px');
      root.style.setProperty('--mxi-shown-h', h + 'px');
      root.classList.toggle('mxi-active', state !== 'hidden');
    }

    function setState(s) {
      if (!el) return;
      state = s;
      el.dataset.state = s;
      el.dataset.kind = kind || '';
      if (hitEl) hitEl.classList.toggle('is-on', s === 'compact');
      syncShownHeight();
    }

    function hide() {
      clearTimeout(hideTimer); clearTimeout(collapseTimer);
      setState('hidden');
      kind = null;
      stopProgress();
    }
    function collapse() {
      clearTimeout(collapseTimer);
      if (state !== 'expanded') return;
      stopProgress();
      setState('compact');
      if (kind === 'track') hideTimer = setTimeout(hide, 2200);
    }

    // ---- song --------------------------------------------------------------------
    function trackInfo() {
      var img = $('playbar-artwork');
      return {
        title: (($('playbar-title') || {}).textContent || '').trim(),
        artist: (($('playbar-artist') || {}).textContent || '').trim(),
        art: img && img.getAttribute('src') && img.style.display !== 'none' ? img.getAttribute('src') : ''
      };
    }
    function renderTrackCompact() {
      var t = trackInfo();
      compactEl.firstChild.innerHTML = t.art ? '<img alt="" src="' + esc(t.art) + '">' : ICON.play;
      compactEl.lastChild.innerHTML = '<span class="mxi-bars"><i></i><i></i><i></i><i></i></span>';
      el.classList.toggle('is-paused', paused);
    }
    function renderTrackExpanded() {
      var t = trackInfo();
      expandedEl.innerHTML =
        '<div class="mxi-row">' +
          (t.art ? '<img class="mxi-art" alt="" src="' + esc(t.art) + '">' : '<span class="mxi-art"></span>') +
          '<div class="mxi-meta" data-open="np"><span class="mxi-kicker">Now playing</span><span class="mxi-title">' + esc(t.title) + '</span><span class="mxi-sub">' + esc(t.artist) + '</span></div>' +
          '<div class="mxi-controls">' +
            '<button type="button" class="mxi-btn" data-act="prev" aria-label="Previous">' + ICON.prev + '</button>' +
            '<button type="button" class="mxi-btn mxi-play" data-act="play" aria-label="Play or pause">' + (paused ? ICON.play : ICON.pause) + '</button>' +
            '<button type="button" class="mxi-btn" data-act="next" aria-label="Next">' + ICON.next + '</button>' +
          '</div>' +
        '</div>' +
        '<div class="mxi-progress"><i></i></div>' +
        '<div class="mxi-times"><span class="mxi-cur">0:00</span><span class="mxi-dur">0:00</span></div>';
      startProgress();
    }
    var progressOn = false;
    function onTime() {
      if (state !== 'expanded' || kind !== 'track') return;
      var a = audioEl();
      if (!a) return;
      var d = isFinite(a.duration) ? a.duration : 0;
      var bar = expandedEl.querySelector('.mxi-progress > i');
      if (bar) bar.style.transform = 'scaleX(' + (d ? Math.min(1, a.currentTime / d) : 0) + ')';
      var cur = expandedEl.querySelector('.mxi-cur'), dur = expandedEl.querySelector('.mxi-dur');
      if (cur) cur.textContent = fmt(a.currentTime);
      if (dur) dur.textContent = fmt(d);
    }
    function startProgress() {
      if (!progressOn) { document.addEventListener('timeupdate', onTime, true); progressOn = true; }
      onTime();
    }
    function stopProgress() {
      if (progressOn) { document.removeEventListener('timeupdate', onTime, true); progressOn = false; }
    }

    function showTrack() {
      if (!el || dl.active || isPlayerOpen() || document.visibilityState !== 'visible') return;
      if (body.classList.contains('mx-no-track')) return;
      kind = 'track';
      renderTrackCompact();
      if (state === 'expanded') renderTrackExpanded();
      else setState('compact');
      clearTimeout(hideTimer);
      hideTimer = setTimeout(function () { if (state === 'compact' && kind === 'track') hide(); }, 3600);
    }

    // ---- download ----------------------------------------------------------------
    function chipText(sel) {
      var n = document.querySelector('.dl-chip ' + sel);
      return n ? n.textContent.trim() : '';
    }
    function dlPct() {
      var t = chipText('.dl-chip-pct');
      var n = parseFloat(t);
      return isFinite(n) ? n : null;
    }
    function renderDownload() {
      var pct = dlPct();
      var indet = !!document.querySelector('.dl-chip.is-indeterminate') || pct === null;
      el.classList.toggle('is-done', dl.done);
      el.classList.toggle('is-failed', dl.failed);
      el.classList.toggle('is-indeterminate', dl.active && indet);
      var lead = dl.done ? ICON.check : dl.failed ? ICON.fail : ICON.down;
      if (compactEl.firstChild.dataset.icon !== (dl.done ? 'c' : dl.failed ? 'f' : 'd')) {
        compactEl.firstChild.innerHTML = lead;
        compactEl.firstChild.dataset.icon = dl.done ? 'c' : dl.failed ? 'f' : 'd';
      }
      var off = 56.55 * (1 - (dl.done ? 1 : (pct || 0) / 100));
      if (!compactEl.lastChild.querySelector('.mxi-ring')) {
        compactEl.lastChild.innerHTML = '<svg class="mxi-ring" viewBox="0 0 22 22"><circle class="r-track" cx="11" cy="11" r="9"/><circle class="r-fill" cx="11" cy="11" r="9"/></svg>';
      }
      compactEl.lastChild.querySelector('.r-fill').style.strokeDashoffset = String(off);
      if (state === 'expanded') {
        var label = chipText('.dl-chip-label') || 'Downloading';
        var sub = chipText('.dl-chip-sub') || trackInfo().title;
        if (!expandedEl.querySelector('.mxi-dl')) {
          expandedEl.innerHTML =
            '<div class="mxi-row mxi-dl"><span class="mxi-lead" style="width:34px;height:34px">' + ICON.down + '</span>' +
            '<div class="mxi-meta"><span class="mxi-kicker"></span><span class="mxi-title"></span></div>' +
            '<span class="mxi-trail-text"></span></div>' +
            '<div class="mxi-progress"><i></i></div>' +
            '<div class="mxi-row" style="justify-content:flex-end;margin-top:12px"><button type="button" class="mxi-pill danger" data-act="cancel">Cancel</button></div>';
        }
        expandedEl.querySelector('.mxi-kicker').textContent = label;
        expandedEl.querySelector('.mxi-title').textContent = sub;
        expandedEl.querySelector('.mxi-trail-text').textContent = dl.done ? '' : (pct === null ? '' : Math.round(pct) + '%');
        expandedEl.querySelector('.mxi-lead').innerHTML = lead;
        var bar = expandedEl.querySelector('.mxi-progress > i');
        if (bar && !indet) bar.style.transform = 'scaleX(' + (dl.done ? 1 : (pct || 0) / 100) + ')';
        var cancel = expandedEl.querySelector('[data-act="cancel"]');
        if (cancel) cancel.style.visibility = dl.active ? 'visible' : 'hidden';
      }
    }
    function syncDownload() {
      var b = $('btn-playbar-more');
      if (!b || !el) return;
      var active = b.classList.contains('dl-active');
      var done = b.classList.contains('dl-done');
      var failed = b.classList.contains('dl-failed');
      var was = dl.active;
      dl.active = active; dl.done = done; dl.failed = failed;
      if (active || done || failed) {
        if (kind !== 'download') {
          kind = 'download';
          expandedEl.innerHTML = '';
          compactEl.firstChild.dataset.icon = '';
          compactEl.lastChild.innerHTML = '';
          stopProgress();
        }
        clearTimeout(hideTimer);
        if (state === 'hidden') setState('compact');
        renderDownload();
        if (!active && was) {
          // Finished: show the tick (or cross) a moment, then fold away.
          haptic(done ? 'confirm' : 'long');
          hideTimer = setTimeout(hide, done ? 2600 : 3200);
        }
      } else if (kind === 'download') {
        hide();
      }
    }
    function watchDownloads() {
      var b = $('btn-playbar-more');
      if (b) new MutationObserver(syncDownload).observe(b, { attributes: true, attributeFilter: ['class'] });
      var chipObserved = false;
      function observeChip() {
        var chip = document.querySelector('.dl-chip');
        if (!chip || chipObserved) return;
        chipObserved = true;
        new MutationObserver(function () { if (kind === 'download') renderDownload(); })
          .observe(chip, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ['class'] });
      }
      new MutationObserver(function (list) {
        for (var i = 0; i < list.length; i++) if (list[i].addedNodes.length) { observeChip(); break; }
      }).observe(body, { childList: true });
      observeChip();
    }

    // ---- taps --------------------------------------------------------------------
    function onClick(e) {
      var act = e.target.closest('[data-act]');
      if (act) {
        e.stopPropagation();
        haptic('tick');
        var a = act.dataset.act;
        if (a === 'prev' && $('btn-prev')) $('btn-prev').click();
        if (a === 'next' && $('btn-next')) $('btn-next').click();
        if (a === 'play' && $('btn-play-pause')) $('btn-play-pause').click();
        if (a === 'cancel' && $('btn-playbar-more') && dl.active) $('btn-playbar-more').click();
        armCollapse();
        return;
      }
      if (state === 'compact') {
        haptic('tick');
        clearTimeout(hideTimer);
        if (kind === 'track') renderTrackExpanded();
        setState('expanded');
        if (kind === 'download') renderDownload();
        armCollapse();
        return;
      }
      if (state === 'expanded' && kind === 'track' && e.target.closest('.mxi-art, [data-open="np"]')) {
        hide();
        setPlayer(true);
      }
    }
    function armCollapse() {
      clearTimeout(collapseTimer);
      collapseTimer = setTimeout(collapse, kind === 'download' ? 6000 : 5000);
    }

    return {
      init: function () { build(); watchDownloads(); syncDownload(); },
      relayout: layout,
      isExpanded: function () { return state === 'expanded'; },
      collapse: collapse,
      onSheet: function (open) { if (open && kind === 'track') hide(); },
      onPlayState: function (p) {
        if (!el) return;
        el.classList.toggle('is-paused', p);
        if (state === 'expanded' && kind === 'track') {
          var b = expandedEl.querySelector('[data-act="play"]');
          if (b) b.innerHTML = p ? ICON.play : ICON.pause;
        }
      },
      // A new song: announce it only when the user did not just ask for it.
      onTrackChange: function () {
        if (Date.now() - lastTap < 1500) { if (kind === 'track' && state !== 'hidden') renderTrackCompact(); return; }
        showTrack();
      },
      onHidden: function () { if (kind === 'track') hide(); }
    };
  })();

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState !== 'visible') Island.onHidden();
  });

  // ---- Back -------------------------------------------------------------------
  function activeViewId() {
    var v = document.querySelector('.content-view.active');
    return v ? v.id : '';
  }
  window.__mxBack = function () {
    try {
      var ae = document.activeElement;
      if (ae && ae !== body && /^(INPUT|TEXTAREA)$/.test(ae.tagName)) { ae.blur(); return true; }
      if (Island.isExpanded()) { Island.collapse(); return true; }
      if (isMoreOpen()) { setMore(false); return true; }
      var menu = document.querySelector('.moodex-ctx-menu.open');
      if (menu) { pressEscape(); return true; }
      if (document.querySelector('.modal-backdrop:not(.hidden)')) { pressEscape(); return true; }
      if (isPlayerOpen() && tvk.classList.contains('tvk-queue-open') && $('mq-close')) { $('mq-close').click(); return true; }
      if (isPlayerOpen()) { setPlayer(false); return true; }
      var drawer = $('rail-drawer');
      if (drawer && drawer.classList.contains('open')) { pressEscape(); return true; }
      var bulk = $('bulk-select-bar');
      if (bulk && !bulk.classList.contains('hidden')) { pressEscape(); return true; }

      var view = activeViewId();
      var backBtn = { 'view-album': 'btn-back-album', 'view-artist': 'btn-back-artist', 'view-playlist-detail': 'btn-back-playlists' }[view];
      if (backBtn && $(backBtn)) { $(backBtn).click(); return true; }
      if (view === 'view-discover') {
        var results = $('search-results-container');
        var clear = $('search-clear-btn');
        if (results && !results.classList.contains('hidden') && clear) { clear.click(); return true; }
        return false;
      }
      if (settingsBack()) return true;
      if (view && $('nav-discover')) { $('nav-discover').click(); return true; }
    } catch (e) {
      console.error('[melodix] back', e);
    }
    return false;
  };

  // ---- System bars follow the theme -----------------------------------------
  var lastLight = null;
  function isLightTheme() {
    if (body.classList.contains('theme-light') || body.classList.contains('light')) return true;
    // A custom background colour: judge by its brightness.
    var bg = getComputedStyle(body).getPropertyValue('--md-sys-color-background-solid').trim();
    var m = /^#([0-9a-f]{6})$/i.exec(bg);
    if (!m) return false;
    var n = parseInt(m[1], 16);
    var lum = (0.2126 * ((n >> 16) & 255) + 0.7152 * ((n >> 8) & 255) + 0.0722 * (n & 255)) / 255;
    return lum > 0.6;
  }
  function syncBars() {
    var light = isLightTheme();
    if (light === lastLight) return;
    lastLight = light;
    try { if (api.setSystemBarsLight) api.setSystemBarsLight(light); } catch (e) {}
  }
  new MutationObserver(function () { syncBars(); }).observe(body, { attributes: true, attributeFilter: ['class', 'style'] });

  // ---- Keyboard ------------------------------------------------------------------
  // Enter in a search box runs the search and puts the keyboard away, so the
  // results get the whole screen.
  document.addEventListener('keydown', function (e) {
    if (e.key !== 'Enter' || e.isComposing) return;
    var t = e.target;
    if (!t || t.tagName !== 'INPUT') return;
    if (t.type !== 'search' && !/search/i.test(t.id + ' ' + t.className + ' ' + (t.placeholder || ''))) return;
    setTimeout(function () { t.blur(); }, 0);
  });

  // ---- Haptics on the main controls ------------------------------------------
  document.addEventListener('click', function (e) {
    var t = e.target.closest && e.target.closest('#btn-play-pause, #btn-next, #btn-prev, #btn-shuffle, #btn-repeat, #btn-toggle-fav, .sidebar-nav .nav-item, #btn-toggle-playlists-drawer');
    if (t) haptic('tap');
  }, true);

  // A long press opens the track menu (the desktop right-click); give it a
  // buzz like any Android long press.
  document.addEventListener('contextmenu', function (e) {
    if (e.target.closest && e.target.closest('input, textarea')) return;
    haptic('long');
  }, true);

  // ---- Sliders: scroll past them, move them sideways ---------------------------
  // A range input takes every touch that lands on it, so a swipe through
  // Settings that happened to start on one changed it. Here the inputs take
  // no touches (mobile.css) and the gesture decides:
  //  - up or down: the page scrolls (touch-action lets only that through)
  //  - sideways: the slider follows the finger from its own value, not from
  //    where the finger landed, so grabbing it never makes it jump
  //  - a tap: the value glides there, unless the page was still gliding (that
  //    tap was to stop the scroll)
  //
  // What you see and what the app hears are two separate things:
  //  - the fill is drawn every frame from the finger itself (not from the
  //    stepped value), through a light spring, so it never stutters from
  //    notch to notch. Past either end it stretches a little and springs
  //    back; let go and it settles into the step the value landed on.
  //  - the value goes to the app at most once a frame, and no faster than
  //    the app can take it: some sliders re-tune the whole audio graph and
  //    redraw the presets on every input, so the time each one takes sets
  //    how long the next waits. The finger is never held up by it.
  // The default value (1.00x, 0 st, 100%...) is a soft notch: the fill
  // clicks into it as it passes, so getting back to it is easy.
  // The value rides in a bubble over the grip; ticks are felt at each step
  // (or at the ends and the default, on fine sliders).
  (function touchSliders() {
    var g = null;
    var lastScroll = 0;
    var SLOP = 7;
    var PAD = 10;          // the grip's centre runs from PAD to width - PAD (mobile.css)
    var DETENT = 0.022;    // how close to the default (share of the range) snaps to it
    var STRETCH = 0.035;   // how far the fill may stretch past an end
    var now = function () { return performance.now(); };

    function hostOf(t) {
      var host = t && t.closest ? t.closest('.sl, .hue-seg') : null;
      if (!host) return null;
      var input = host.querySelector('input[type="range"]');
      if (!input || input.disabled || host.closest('.is-disabled')) return null;
      return { host: host, input: input };
    }
    function num(v, d) { var n = parseFloat(v); return isFinite(n) ? n : d; }
    function limits(input) {
      var min = num(input.min, 0), max = num(input.max, 100);
      var step = input.step === 'any' ? 0 : num(input.step, 1);
      return { min: min, max: max > min ? max : min + 1, step: step };
    }
    function padOf(host) { return host.classList.contains('hue-seg') ? 3 : PAD; }
    function snap(input, v) {
      var L = limits(input);
      v = Math.max(L.min, Math.min(L.max, v));
      if (L.step > 0) {
        v = L.min + Math.round((v - L.min) / L.step) * L.step;
        var dec = (String(input.step).split('.')[1] || '').length;
        v = +v.toFixed(Math.min(6, dec));
      }
      return Math.max(L.min, Math.min(L.max, v));
    }
    function ratio(input, v) {
      var L = limits(input);
      return (v - L.min) / (L.max - L.min);
    }
    function setValue(input, v) {
      if (num(input.value, NaN) === v) return false;
      input.value = String(v);
      input.dispatchEvent(new Event('input', { bubbles: true }));
      return true;
    }
    // The default this slider was built with, when it is a real one (inside
    // the range and not an end, where a notch would add nothing).
    function defaultOf(input) {
      var L = limits(input);
      var d = num(input.defaultValue, NaN);
      if (!isFinite(d) || d <= L.min || d >= L.max) return NaN;
      if (L.step > 0 && (L.max - L.min) / L.step < 12) return NaN;
      return d;
    }

    // The value as the setting shows it ("90%", "3px"), or the plain number.
    function label(s) {
      var row = s.host.closest('.setting-item, .viz-cell, .tvk-panel-row, .effect-row') || s.host.parentElement;
      var shown = row && row.querySelector('.setting-value, .setting-val, [id^="val-"]');
      var text = shown && shown.textContent.trim();
      return text && text.length <= 10 ? text : String(num(s.input.value, 0));
    }
    function bubble(s) {
      var b = s.host.querySelector(':scope > .mx-sl-bubble');
      if (!b) {
        b = document.createElement('span');
        b.className = 'mx-sl-bubble';
        b.setAttribute('aria-hidden', 'true');
        s.host.appendChild(b);
      }
      return b;
    }
    function paintBubble(s) {
      var b = bubble(s);
      var t = label(s);
      if (b.textContent !== t) b.textContent = t;
    }

    function feel(s, v) {
      var L = limits(s.input);
      var steps = L.step > 0 ? (L.max - L.min) / L.step : Infinity;
      if (steps <= 26 || v === L.min || v === L.max || v === s.def) haptic('tick');
    }

    // ---- the fill: its own spring, one frame loop for all sliders ----------------
    // Only .sl draws its fill from --v; the hue picker's thumb is the input's
    // own and follows the value.
    var live = [];
    var loopRaf = 0, lastFrame = 0;
    function animated(s) { return s.host.classList.contains('sl') && !s.host.querySelector('#volume-slider'); }
    function animate(s, target, speed) {
      s.target = target;
      s.speed = speed;
      if (live.indexOf(s) < 0) {
        live.push(s);
        if (animated(s)) {
          if (s.shown == null) s.shown = num(s.host.style.getPropertyValue('--v'), ratio(s.input, num(s.input.value, 0)));
          s.host.classList.add('mx-sl-live');
        }
      }
      if (!loopRaf) { lastFrame = now(); loopRaf = requestAnimationFrame(frame); }
    }
    function frame(t) {
      loopRaf = 0;
      var dt = Math.min(0.05, Math.max(0.001, (t - lastFrame) / 1000));
      lastFrame = t;
      for (var i = live.length - 1; i >= 0; i--) {
        var s = live[i];
        if (s === g && s.mode === 'drag') commit(s, t);
        if (animated(s)) {
          var d = s.target - s.shown;
          s.shown = Math.abs(d) < 0.0004 ? s.target : s.shown + d * (1 - Math.exp(-dt * s.speed));
          // After commit(): the app's own handler has just written --v.
          s.host.style.setProperty('--v', s.shown.toFixed(4));
        } else {
          s.shown = s.target;
        }
        if (s.shown === s.target && (s !== g || s.mode !== 'drag')) {
          live.splice(i, 1);
          s.host.classList.remove('mx-sl-live');
          s.shown = null;
        }
      }
      if (live.length) loopRaf = requestAnimationFrame(frame);
    }

    // ---- the value: to the app as fast as it can take it -------------------------
    function commit(s, t) {
      if (s.pending === s.committed || t - s.lastCommit < s.budget) return;
      var t0 = now();
      if (setValue(s.input, s.pending)) {
        s.changed = true;
        // Room for this slider's handler: a cheap one runs every frame, one
        // that rebuilds things gets a frame or two to itself (at most ~7/s).
        var cost = now() - t0;
        s.budget = Math.min(140, Math.max(0, cost * 1.6 - 4));
        paintBubble(s);
      }
      s.committed = s.pending;
      s.lastCommit = t0;
    }

    function begin(s) {
      s.mode = 'drag';
      s.host.classList.add('mx-sl-drag');
      s.def = defaultOf(s.input);
      s.inDetent = s.def === s.startVal;
      paintBubble(s);
      haptic('tick');
    }
    function finish(s) {
      // The last value goes now, whatever the budget said.
      if (s.pending !== s.committed && setValue(s.input, s.pending)) s.changed = true;
      s.committed = s.pending;
      paintBubble(s);
      s.host.classList.remove('mx-sl-drag');
      animate(s, ratio(s.input, num(s.input.value, 0)), 16);
      if (s.changed) s.input.dispatchEvent(new Event('change', { bubbles: true }));
    }

    // Only scrolling of what holds the slider counts (not a carousel or the
    // lyrics moving by themselves elsewhere).
    var lastScroller = null;
    function holds(scroller, host) {
      var n = scroller === document ? document.documentElement : scroller;
      return !!(n && n.contains && n.contains(host));
    }
    // (A scroll during a drag is not the finger's: a gesture that starts
    // sideways never pans the page under touch-action: pan-y. It is the page
    // keeping its place while a scale slider resizes it, so it is ignored.)
    document.addEventListener('scroll', function (e) {
      if (g && g.mode === 'drag') return;
      lastScroll = Date.now();
      lastScroller = e.target;
    }, { capture: true, passive: true });

    document.addEventListener('touchstart', function (e) {
      // A second finger ends a drag where it is.
      if (g && g.mode === 'drag') finish(g);
      g = null;
      if (e.touches.length !== 1) return;
      var s = hostOf(e.target);
      if (!s) return;
      // One gesture state per slider: a slider still settling keeps its spring.
      var prev = s.host._mxSl;
      if (prev) { prev.input = s.input; s = prev; } else s.host._mxSl = s;
      var t = e.touches[0];
      s.x0 = t.clientX;
      s.y0 = t.clientY;
      s.t0 = Date.now();
      s.gliding = s.t0 - lastScroll < 250 && holds(lastScroller, s.host);
      s.rect = s.host.getBoundingClientRect();
      s.startVal = num(s.input.value, 0);
      s.pending = s.committed = s.startVal;
      s.lastCommit = 0;
      s.budget = 0;
      s.mode = 'wait';
      s.changed = false;
      g = s;
    }, { capture: true, passive: true });

    document.addEventListener('touchmove', function (e) {
      if (!g || e.touches.length !== 1) return;
      var t = e.touches[0];
      var dx = t.clientX - g.x0, dy = t.clientY - g.y0;
      if (g.mode === 'wait') {
        if (Math.abs(dx) < SLOP && Math.abs(dy) < SLOP) return;
        if (Math.abs(dx) <= Math.abs(dy)) { g = null; return; }   // a scroll
        // Count from here, so the slop does not jump the value.
        g.x0 = t.clientX;
        dx = 0;
        begin(g);
      }
      var L = limits(g.input);
      var span = Math.max(1, g.rect.width - padOf(g.host) * 2);
      var r = ratio(g.input, g.startVal) + dx / span;          // where the finger says, unstepped
      var raw = L.min + Math.max(0, Math.min(1, r)) * (L.max - L.min);
      var v = snap(g.input, raw);
      var shownR = r;
      // The default's notch.
      if (isFinite(g.def) && Math.abs(raw - g.def) <= DETENT * (L.max - L.min)) {
        v = g.def;
        shownR = ratio(g.input, g.def);
        if (!g.inDetent) { g.inDetent = true; haptic('tick'); }
      } else {
        g.inDetent = false;
      }
      // Past an end: a little stretch that grows ever slower.
      if (shownR > 1) shownR = 1 + STRETCH * (1 - 1 / (1 + (shownR - 1) * 6));
      else if (shownR < 0) shownR = -STRETCH * (1 - 1 / (1 - shownR * 6));
      if (v !== g.pending) {
        g.pending = v;
        if (v !== g.def || !g.inDetent) feel(g, v);
      }
      animate(g, shownR, 38);
    }, { capture: true, passive: true });

    function end(e) {
      var s = g;
      g = null;
      if (!s) return;
      if (s.mode === 'drag') { finish(s); return; }
      // A tap: not a scroll, not the tap that stops a glide, not a long hold.
      if (e.type !== 'touchend' || s.gliding || Date.now() - s.t0 > 600) return;
      var t = e.changedTouches && e.changedTouches[0];
      if (!t || Math.abs(t.clientX - s.x0) >= SLOP || Math.abs(t.clientY - s.y0) >= SLOP) return;
      var L = limits(s.input), pad = padOf(s.host);
      var span = Math.max(1, s.rect.width - pad * 2);
      var v = snap(s.input, L.min + Math.max(0, Math.min(1, (t.clientX - s.rect.left - pad) / span)) * (L.max - L.min));
      if (animated(s) && s.shown == null) s.shown = ratio(s.input, s.startVal);
      if (!setValue(s.input, v)) return;
      haptic('tick');
      // The fill glides to the tap instead of jumping; the bubble shows
      // where it went for a moment.
      animate(s, ratio(s.input, v), 13);
      s.host.classList.add('mx-sl-drag');
      paintBubble(s);
      clearTimeout(s.host._mxTap);
      s.host._mxTap = setTimeout(function () { s.host.classList.remove('mx-sl-drag'); }, 650);
      s.input.dispatchEvent(new Event('change', { bubbles: true }));
    }
    document.addEventListener('touchend', end, { capture: true, passive: true });
    document.addEventListener('touchcancel', end, { capture: true, passive: true });
  })();

  // ---- Settings, in Android's words ----------------------------------------------
  // mobile.css hides what has no meaning on Android (startup, tray, windows,
  // tool downloads, and on a phone the parts of the desktop playbar and
  // sidebar); this words the rest for a phone.
  function tidySettings() {
    var setText = function (el, text) { if (el) el.textContent = text; };
    // (Settings > Startup is hidden: updates are checked from About.)
    Array.prototype.forEach.call(document.querySelectorAll('#settings-section-about p'), function (p) {
      if (p.innerHTML.indexOf('stays on this computer') >= 0) p.innerHTML = p.innerHTML.replace('stays on this computer', 'stays on this phone');
    });
    var more = document.querySelector('.settings-more-link[data-goto-cat="advanced"] > span');
    if (more) more.innerHTML = 'Fine-tuning for opacity, corner radius and the visualizers lives in <strong>Advanced</strong>.';
    if (!isPhone()) return;
    // The audio editor opens as a sheet; docked to the playbar it has no room.
    try { localStorage.setItem('moodex_adv_connected_audio', 'false'); } catch (e) {}
    // The style pickers act on Now Playing here: the desktop playbar they
    // were written for is not on a phone.
    var hint = function (pickerId, text) {
      var p = $(pickerId);
      var name = p && p.closest('.setting-item') && p.closest('.setting-item').querySelector('.setting-name');
      if (name && name.nextElementSibling) name.nextElementSibling.textContent = text;
    };
    hint('progress-style-picker', 'How Now Playing shows where you are in a song');
    hint('viz-style-picker', 'How the visualizer in Now Playing moves');
    hint('cover-shape-picker', 'Shape of the cover in Now Playing');
    // A shape is only drawn in Now Playing with shaped covers on there; picking
    // one turns them on, so the choice is seen (Square turns them off).
    var shapes = $('cover-shape-picker');
    if (shapes) shapes.addEventListener('click', function (e) {
      var opt = e.target.closest('.cover-shape-opt');
      if (!opt) return;
      var hero = $('toggle-m3-hero-covers');
      var want = opt.dataset.cover !== 'square';
      if (hero && hero.classList.contains('active') !== want) hero.click();
    });
    var cust = $('setting-sidebar-home-customizer');
    if (cust) {
      setText(cust.querySelector('.setting-name'), 'Customize home layout');
      var hint = cust.querySelector('.setting-name + span');
      setText(hint, 'Drag and drop to reorder the sections of Home.');
    }
  }

  // ---- Settings: a list of sections, each its own page ---------------------------
  // On a phone Settings opens on a list, like the phone's own Settings app:
  // the app card, then the sections in groups, each with its icon, its name
  // and what it holds. A section opens as its own page with a back link
  // (and Back); searching shows the results under the search box. The
  // section buttons are the desktop's own, moved into the groups, so
  // app.js still opens the sections.
  var SP_GROUPS = [
    { label: 'Look and feel', cats: ['interface', 'theme', 'banners'] },
    { label: 'Listening', cats: ['tracks', 'integrations'] },
    { label: 'Your data', cats: ['storage', 'advanced', 'about'] }
  ];
  var SP_INFO = {
    interface: 'Language, text size and layout',
    theme: 'Colours, dark mode and the tab bar',
    banners: 'Artwork and banners behind the music',
    tracks: 'Playback, sound and player styles',
    integrations: 'Last.fm and playlist imports',
    storage: 'Downloads, cache and music folders',
    advanced: 'Fine-tuning for power users',
    about: 'Version, updates and credits'
  };
  var CHEVRON = '<svg class="mx-sp-chev" viewBox="0 0 24 24" aria-hidden="true"><path d="M9 5l7 7-7 7" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>';
  var settingsView = null, spMode = '';
  function setSettingsPage(mode) {
    if (!settingsView) return;
    var was = spMode;
    spMode = mode;
    settingsView.classList.toggle('mx-sp-list', mode === 'list');
    settingsView.classList.toggle('mx-sp-search', mode === 'search');
    settingsView.classList.toggle('mx-sp-page', mode === 'page');
    if (was && was !== mode && mode !== 'search') {
      var sc = document.querySelector('.main-content');
      if (sc) sc.scrollTop = 0;
      settingsView.classList.remove('mx-sp-in-r', 'mx-sp-in-l');
      void settingsView.offsetWidth;
      settingsView.classList.add(mode === 'page' ? 'mx-sp-in-r' : 'mx-sp-in-l');
    }
    if (mode === 'page') requestAnimationFrame(openAdvanced);
    if (mode !== 'list') requestAnimationFrame(markRows);
  }
  // Advanced is a folded panel on the desktop; as its own page it is open
  // (mobile.css hides its fold header).
  function openAdvanced() {
    var wrap = $('adv-collapsible-wrapper'), head = $('btn-toggle-adv-section');
    if (wrap && head && !wrap.classList.contains('is-open') &&
        document.querySelector('#settings-nav .settings-nav-btn.active[data-cat="advanced"]')) head.click();
  }
  // A group's rows make cards: a hairline above each row but the first, the
  // corners rounded on the first and last. The big pickers (style grids,
  // visualizer tuning, palettes) get a card of their own, so a long section
  // reads as several cards. Marked here: hidden settings and search leave
  // gaps CSS can't see.
  var SOLO_ROW = '.progress-style-item, .viz-tune, .theme-palette-setting';
  function setFlag(el, cls, on) { if (el.classList.contains(cls) !== on) el.classList.toggle(cls, on); }
  function markRows() {
    Array.prototype.forEach.call(document.querySelectorAll('#view-settings .settings-pane :is(.m3-group, .settings-group)'), function (g) {
      var rows = [], c;
      for (c = g.firstElementChild; c; c = c.nextElementSibling) {
        if (c.classList.contains('settings-group-title')) continue;
        if (c.getClientRects().length) rows.push(c);
        else { setFlag(c, 'mx-row-first', false); setFlag(c, 'mx-row-last', false); setFlag(c, 'mx-row-gap', false); }
      }
      var solo = rows.map(function (r) { return r.matches(SOLO_ROW); });
      rows.forEach(function (r, i) {
        var first = i === 0 || solo[i] || solo[i - 1];
        var last = i === rows.length - 1 || solo[i] || solo[i + 1];
        setFlag(r, 'mx-row-first', first);
        setFlag(r, 'mx-row-last', last);
        setFlag(r, 'mx-row-gap', first && i > 0);
      });
    });
  }
  function buildSettingsPages() {
    settingsView = $('view-settings');
    var nav = $('settings-nav');
    var search = nav && nav.querySelector('.settings-search-box');
    var input = $('settings-search-input');
    if (!settingsView || !search || !input || nav.querySelector('.mx-sp-groups')) return;

    var title = document.createElement('h1');
    title.className = 'mx-sp-title';
    title.textContent = 'Settings';
    nav.insertBefore(title, nav.firstChild);

    // The app card: Melodix and its version; opens About.
    var card = document.createElement('button');
    card.type = 'button';
    card.className = 'mx-sp-app';
    card.innerHTML = '<img class="mx-sp-app-icon" alt="" src="../../assets/icon.png">' +
      '<span class="mx-sp-app-text"><span class="mx-sp-app-name">Melodix</span><span class="mx-sp-app-sub"></span></span>' + CHEVRON;
    var ver = $('about-version');
    card.querySelector('.mx-sp-app-sub').textContent = (ver && ver.textContent.trim()) || 'Your music, your world';
    card.addEventListener('click', function () {
      var about = nav.querySelector('.settings-nav-btn[data-cat="about"]');
      if (about) about.click();
    });
    search.after(card);

    var groups = document.createElement('div');
    groups.className = 'mx-sp-groups';
    SP_GROUPS.forEach(function (g) {
      var box = document.createElement('div');
      box.className = 'mx-sp-group';
      g.cats.forEach(function (cat) {
        var btn = nav.querySelector('.settings-nav-btn[data-cat="' + cat + '"]');
        var label = btn && btn.querySelector('span');
        if (!label) return;
        // The name stays the button's first span: app.js titles the page with it.
        var text = document.createElement('div');
        text.className = 'mx-sp-text';
        var sub = document.createElement('span');
        sub.className = 'mx-sp-sub';
        sub.textContent = SP_INFO[cat] || '';
        btn.insertBefore(text, label);
        text.appendChild(label);
        text.appendChild(sub);
        btn.insertAdjacentHTML('beforeend', CHEVRON);
        box.appendChild(btn);
      });
      if (!box.children.length) return;
      var head = document.createElement('div');
      head.className = 'mx-sp-label';
      head.textContent = g.label;
      groups.appendChild(head);
      groups.appendChild(box);
    });
    card.after(groups);

    // The page's way back, above its title.
    var hero = $('settings-hero');
    if (hero) {
      var back = document.createElement('button');
      back.type = 'button';
      back.className = 'mx-sp-back';
      back.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15 5l-7 7 7 7" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"/></svg><span>Settings</span>';
      back.addEventListener('click', function () { setSettingsPage('list'); });
      hero.insertBefore(back, hero.firstChild);
    }

    nav.addEventListener('click', function (e) {
      if (e.target.closest('.settings-nav-btn')) setSettingsPage('page');
    });
    settingsView.addEventListener('click', function (e) {
      if (e.target.closest('.settings-more-link')) requestAnimationFrame(function () { setSettingsPage('page'); markRows(); });
    });
    input.addEventListener('input', function () {
      setSettingsPage(input.value.trim() ? 'search' : 'list');
    });
    // Settings opens on the list; its tab, tapped again, comes back to it.
    var wasOn = settingsView.classList.contains('active');
    new MutationObserver(function () {
      var on = settingsView.classList.contains('active');
      if (on && !wasOn) setSettingsPage(input.value.trim() ? 'search' : 'list');
      wasOn = on;
    }).observe(settingsView, { attributes: true, attributeFilter: ['class'] });
    var tab = $('nav-settings');
    if (tab) tab.addEventListener('click', function () { if (spMode === 'page') setSettingsPage('list'); });
    setSettingsPage(input.value.trim() ? 'search' : 'list');
  }
  // Back on a settings page: to the list; while searching: clear the search.
  function settingsBack() {
    if (activeViewId() !== 'view-settings' || !spMode || spMode === 'list') return false;
    if (spMode === 'search') {
      var input = $('settings-search-input');
      input.value = '';
      input.dispatchEvent(new Event('input', { bubbles: true }));
    } else {
      setSettingsPage('list');
    }
    return true;
  }

  // ---- Settings: On/Off for the visualizer and the cover shape --------------------
  // Each style picker gets a switch on its row. They work through the app's
  // own toggles (Advanced > Visualizer & cover tuning), so everything else
  // stays in step: off remembers what was chosen, on brings it back, and
  // picking a style while off turns it on.
  function masterSwitches() {
    function addSwitch(pickerId, label) {
      var picker = $(pickerId);
      var row = picker && picker.closest('.setting-item');
      if (!row || row.querySelector('.mx-master')) return null;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'effect-switch-btn mx-master';
      btn.setAttribute('role', 'switch');
      btn.setAttribute('aria-label', label);
      btn.innerHTML = '<span class="thumb"></span>';
      row.classList.add('mx-has-master');
      row.insertBefore(btn, picker);
      return { row: row, btn: btn, picker: picker };
    }
    function show(sw, on) {
      sw.btn.classList.toggle('active', on);
      sw.btn.setAttribute('aria-checked', on ? 'true' : 'false');
      sw.row.classList.toggle('mx-off', !on);
    }
    function ls(k) { try { return localStorage.getItem(k); } catch (_) { return null; } }
    function lsSet(k, v) { try { localStorage.setItem(k, v); } catch (_) {} }
    function watch(ids, fn) {
      var mo = new MutationObserver(fn);
      ids.forEach(function (id) { var n = $(id); if (n) mo.observe(n, { attributes: true, attributeFilter: ['class'] }); });
    }

    // The visualizer in Now Playing: with no lyrics, and under lyrics.
    var viz = addSwitch('viz-style-picker', 'Visualizer');
    if (viz) {
      var A = 'btn-tvk-visualizer-setting', B = 'btn-tvk-visualizer-lyrics-setting';
      var isOn = function (id) { var n = $(id); return !!(n && n.classList.contains('active')); };
      var set = function (id, on) { var n = $(id); if (n && n.classList.contains('active') !== on) n.click(); };
      var vizOn = function () { return isOn(A) || isOn(B); };
      var turnViz = function (on) {
        if (on) {
          var prev = (ls('mx_viz_prev') || '11').split('');
          if (prev[0] !== '1' && prev[1] !== '1') prev = ['1', '1'];
          set(A, prev[0] === '1'); set(B, prev[1] === '1');
        } else {
          lsSet('mx_viz_prev', (isOn(A) ? '1' : '0') + (isOn(B) ? '1' : '0'));
          set(A, false); set(B, false);
        }
      };
      viz.btn.addEventListener('click', function () { turnViz(!vizOn()); haptic('tick'); });
      viz.picker.addEventListener('click', function (e) {
        if (e.target.closest('.progress-style-opt') && !vizOn()) turnViz(true);
      });
      watch([A, B], function () { show(viz, vizOn()); });
      show(viz, vizOn());
    }

    // The cover shape: Square is "off".
    var cov = addSwitch('cover-shape-picker', 'Cover shape');
    if (cov) {
      var shape = function () { return ls('moodex_cover_shape') || 'morph'; };
      var covOn = function () {
        var hero = $('toggle-m3-hero-covers'), bar = $('toggle-m3-cover');
        var any = (hero && hero.classList.contains('active')) || (bar && bar.classList.contains('active'));
        return !!any && shape() !== 'square';
      };
      var pick = function (name) {
        var o = cov.picker.querySelector('.cover-shape-opt[data-cover="' + name + '"]');
        if (o) o.click();
      };
      var turnCov = function (on) {
        if (on) {
          var prev = ls('mx_cover_prev');
          pick(prev && prev !== 'square' ? prev : 'morph');
          var bar = $('toggle-m3-cover');
          if (bar && !bar.classList.contains('active')) bar.click();
        } else {
          if (shape() !== 'square') lsSet('mx_cover_prev', shape());
          pick('square');
        }
      };
      cov.btn.addEventListener('click', function () { turnCov(!covOn()); haptic('tick'); });
      var sync = function () { show(cov, covOn()); };
      watch(['toggle-m3-hero-covers', 'toggle-m3-cover'], sync);
      cov.picker.addEventListener('click', function () { setTimeout(sync, 0); });
      sync();
    }
  }

  // ---- Full-screen player: the time ---------------------------------------------
  // The labels are the app's own (#tvk-time-current / -duration, which it
  // keeps up to date and, while scrubbing, sets to the time under the
  // finger); mobile.css shows them under the wave. This adds the time left,
  // a tap on the length switching to it and back (remembered), and the chip
  // that rides over the finger while scrubbing.
  function playerTimes() {
    var row = $('tvk-progress-row');
    var curEl = $('tvk-time-current'), durEl = $('tvk-time-duration');
    if (!row || !curEl || !durEl) return;
    var KEY = 'mx_player_time_left';
    var left = document.createElement('span');
    left.className = 'mx-time-left';
    left.setAttribute('role', 'button');
    left.setAttribute('aria-label', 'Show the length');
    row.appendChild(left);
    var chip = document.createElement('span');
    chip.className = 'mx-scrub-chip';
    chip.setAttribute('aria-hidden', 'true');
    row.appendChild(chip);
    durEl.setAttribute('role', 'button');
    durEl.setAttribute('aria-label', 'Show the time left');

    function secs(text) {
      var parts = String(text || '').replace(/[^0-9:]/g, '').split(':');
      var n = 0;
      for (var i = 0; i < parts.length; i++) n = n * 60 + (parseInt(parts[i], 10) || 0);
      return n;
    }
    function clock(n) {
      n = Math.max(0, Math.round(n));
      var h = Math.floor(n / 3600), m = Math.floor((n % 3600) / 60), sec = n % 60;
      return (h ? h + ':' + ('0' + m).slice(-2) : m) + ':' + ('0' + sec).slice(-2);
    }
    function paint() {
      var cur = curEl.textContent;
      if (row.classList.contains('mx-left')) {
        var t = '-' + clock(secs(durEl.textContent) - secs(cur));
        if (left.textContent !== t) left.textContent = t;
      }
      if (row.classList.contains('mx-scrub') && chip.textContent !== cur) chip.textContent = cur;
    }
    row.classList.toggle('mx-left', localStorage.getItem(KEY) === '1');
    var watch = new MutationObserver(paint);
    watch.observe(curEl, { childList: true, characterData: true, subtree: true });
    watch.observe(durEl, { childList: true, characterData: true, subtree: true });
    paint();

    // A tap on the length: the time left, and back. Kept from the row, which
    // would seek there.
    function flip(e) {
      e.stopPropagation();
      if (e.type !== 'click') return;
      var on = !row.classList.contains('mx-left');
      row.classList.toggle('mx-left', on);
      try { localStorage.setItem(KEY, on ? '1' : '0'); } catch (_) {}
      haptic('tick');
      paint();
    }
    [durEl, left].forEach(function (n) {
      n.addEventListener('pointerdown', flip);
      n.addEventListener('click', flip);
    });

    // Scrubbing: the chip follows the finger.
    var scrubbing = false;
    function place(e) {
      var r = row.getBoundingClientRect();
      var x = Math.max(22, Math.min(r.width - 22, e.clientX - r.left));
      row.style.setProperty('--mx-x', x.toFixed(1) + 'px');
    }
    row.addEventListener('pointerdown', function (e) {
      if (e.target === durEl || e.target === left) return;
      scrubbing = true;
      place(e);
      row.classList.add('mx-scrub');
      // After the app has set the time under the finger.
      requestAnimationFrame(paint);
    });
    row.addEventListener('pointermove', function (e) { if (scrubbing) place(e); });
    function stop() {
      if (!scrubbing) return;
      scrubbing = false;
      row.classList.remove('mx-scrub');
    }
    row.addEventListener('pointerup', stop);
    row.addEventListener('pointercancel', stop);
  }

  // ---- Update island: a few seconds, then away -----------------------------------
  // On the desktop the "Update available" island stays at the top of the
  // window. On a phone it would sit over the page all the time, so it shows
  // for five seconds and leaves; the update waits in Settings > About. While
  // it is being used (release notes open, a finger on it, a download running)
  // it stays, and leaves five seconds after that.
  function watchUpdateIsland() {
    var isl = $('home-update-pill');
    if (!isl) return;
    var SHOW_MS = 5000;
    var timer = 0, hideTimer = 0, wasShown = false;
    function busy() {
      return isl.classList.contains('is-expanded') || isl.dataset.state === 'downloading';
    }
    function away() {
      if (busy()) { arm(); return; }
      isl.classList.remove('is-shown', 'is-open');
      body.classList.remove('has-upd-island');
      clearTimeout(hideTimer);
      hideTimer = setTimeout(function () { if (!isl.classList.contains('is-shown')) isl.hidden = true; }, 450);
    }
    function arm() {
      clearTimeout(timer);
      timer = setTimeout(away, SHOW_MS);
    }
    new MutationObserver(function () {
      var shown = isl.classList.contains('is-shown') && !isl.hidden;
      if (shown && !wasShown) { clearTimeout(hideTimer); arm(); }
      wasShown = shown;
    }).observe(isl, { attributes: true, attributeFilter: ['class', 'hidden'] });
    // A new state (download started, update ready) gets its own five seconds.
    new MutationObserver(function () { if (wasShown) arm(); })
      .observe(isl, { attributes: true, attributeFilter: ['data-state'] });
    isl.addEventListener('pointerdown', arm, true);
    if (isl.classList.contains('is-shown')) { wasShown = true; arm(); }
  }

  // ---- start ---------------------------------------------------------------------
  function start() {
    tidySettings();
    // The System theme follows the phone here (android-shim.js), not Windows.
    var sysDesc = document.querySelector('.tp-card[data-preset="system"] .tp-desc');
    if (sysDesc) sysDesc.textContent = "Follows your phone's light or dark mode.";
    Island.init();
    syncPaused();
    buildPlayerOpeners();
    buildPlayerActions();
    bindQueueToPlayer();
    buildMore();
    buildTabSettings();
    if (isPhone()) buildSettingsPages();
    watchUpdateIsland();
    playerTimes();
    masterSwitches();
    syncBars();
    // The desktop lyrics side panel has no place on a phone (the full-screen
    // player shows the lyrics). app.js wires its buttons after an await or
    // two, so look again later.
    closeSidePanel();
    setTimeout(closeSidePanel, 1500);
  }
  function closeSidePanel() {
    if (!isPhone() || !rightPanel || rightPanel.classList.contains('hidden')) return;
    var closeBtn = $('btn-close-right-panel');
    if (closeBtn) closeBtn.click();
  }
  if (document.readyState === 'loading') {
    // After app.js has wired its own handlers (it starts on DOMContentLoaded).
    document.addEventListener('DOMContentLoaded', function () { setTimeout(start, 0); });
  } else {
    start();
  }
})();
