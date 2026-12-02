/*
 * Melodix for Android: the page's window.electronAPI, on top of the native
 * bridge (window.MelodixNative, JsBridge.kt). Takes the place of the desktop
 * moodex-shim.js, so app.js runs unchanged. The /api backend is the same
 * server.js, running inside the app on 127.0.0.1 (this page's own origin).
 */
(function () {
  'use strict';

  var N = window.MelodixNative || null;
  var BOOT = {};
  try { BOOT = JSON.parse(N.boot()) || {}; } catch (e) { BOOT = {}; }
  window.__MOODEX_BOOT__ = BOOT;
  window.__MELODIX_ANDROID__ = true;
  document.documentElement.classList.add('mx-android');

  var noop = function () {};
  var resolveTo = function (v) { return function () { return Promise.resolve(v); }; };

  // ---- native events (window.__mxEmit) and async calls (window.__mxResolve) --
  var listeners = {};
  function listen(name, cb) { (listeners[name] = listeners[name] || []).push(cb); }
  window.__mxEmit = function (name, payload) {
    var ls = listeners[name];
    if (!ls) return;
    for (var i = 0; i < ls.length; i++) { try { ls[i](payload); } catch (e) { console.error(e); } }
  };
  window.__mxOn = listen;

  // ---- prefers-color-scheme follows the phone ---------------------------------
  // A WebView answers it from the app's window theme (dark here), not from the
  // phone's dark mode, so the "System" theme could never turn light. Android
  // answers instead (JsBridge.systemDark) and tells the page when it changes.
  (function () {
    if (!N || typeof N.systemDark !== 'function' || !window.matchMedia) return;
    var dark = true;
    try { dark = !!N.systemDark(); } catch (e) {}
    var watched = [];   // only lists with listeners: app.js asks again and again
    var nativeMatch = window.matchMedia.bind(window);
    var SCHEME = /^\s*\(\s*prefers-color-scheme\s*:\s*(dark|light)\s*\)\s*$/i;
    window.matchMedia = function (query) {
      var m = SCHEME.exec(String(query));
      if (!m) return nativeMatch(query);
      var wantDark = m[1].toLowerCase() === 'dark';
      var fns = [];
      var onchange = null;
      function watch() { if (watched.indexOf(mql) < 0) watched.push(mql); }
      function add(f) { if (typeof f === 'function' && fns.indexOf(f) < 0) { fns.push(f); watch(); } }
      function remove(f) { var i = fns.indexOf(f); if (i >= 0) fns.splice(i, 1); }
      var mql = {
        media: String(query),
        get matches() { return dark === wantDark; },
        get onchange() { return onchange; },
        set onchange(f) { onchange = typeof f === 'function' ? f : null; if (onchange) watch(); },
        addEventListener: function (type, f) { if (type === 'change') add(f); },
        removeEventListener: function (type, f) { if (type === 'change') remove(f); },
        addListener: add,
        removeListener: remove,
        dispatchEvent: function () { return true; },
        _fire: function () {
          var ev = { type: 'change', matches: dark === wantDark, media: mql.media };
          if (onchange) { try { onchange.call(mql, ev); } catch (e) { console.error(e); } }
          fns.slice().forEach(function (f) { try { f.call(mql, ev); } catch (e) { console.error(e); } });
        }
      };
      return mql;
    };
    listen('system-dark', function (d) {
      d = !!d;
      if (d === dark) return;
      dark = d;
      watched.forEach(function (l) { l._fire(); });
    });
  })();

  var pending = {};
  var callSeq = 0;
  function call(method) {
    var args = Array.prototype.slice.call(arguments, 1);
    return new Promise(function (resolve) {
      if (!N || typeof N[method] !== 'function') return resolve(null);
      var id = 'c' + (++callSeq);
      pending[id] = resolve;
      try { N[method].apply(N, args.concat([id])); } catch (e) { delete pending[id]; resolve(null); }
    });
  }
  window.__mxResolve = function (id, value) {
    var r = pending[id];
    if (!r) return;
    delete pending[id];
    r(value);
  };
  function parseJson(text) { try { return JSON.parse(text); } catch (e) { return null; } }
  function sync(method, fallback) {
    try { return N[method].apply(N, Array.prototype.slice.call(arguments, 2)); } catch (e) { return fallback; }
  }

  // ---- clipboard ------------------------------------------------------------------
  // The WebView only lets a page write the clipboard straight after a tap;
  // the app often copies after a network wait (share links), so writes go
  // through the system clipboard. Reading stays the WebView's own.
  (function () {
    function writeText(text) {
      try { N.copyText(String(text == null ? '' : text)); return Promise.resolve(); } catch (e) { return Promise.reject(e); }
    }
    try {
      if (navigator.clipboard) {
        Object.defineProperty(navigator.clipboard, 'writeText', { configurable: true, writable: true, value: writeText });
      } else {
        Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: writeText, readText: function () { return Promise.reject(new Error('unavailable')); } } });
      }
    } catch (e) {}
  })();

  // ---- safe area (status bar, gesture bar, cutouts, keyboard) ------------------
  // Insets come in screen dp; the UI scale setting zooms the page, so they
  // are divided by that zoom to stay true to the screen's edges.
  var lastInsets = null;
  function applyInsets(i) {
    if (!i) return;
    lastInsets = i;
    var z = parseFloat(document.documentElement.style.zoom) || 1;
    var px = function (v) { return ((+v || 0) / z).toFixed(2) + 'px'; };
    var s = document.documentElement.style;
    s.setProperty('--mx-safe-top', px(i.top));
    s.setProperty('--mx-safe-bottom', px(i.bottom));
    s.setProperty('--mx-safe-left', px(i.left));
    s.setProperty('--mx-safe-right', px(i.right));
    s.setProperty('--mx-keyboard', px(i.ime));
    document.documentElement.classList.toggle('mx-keyboard-open', (+i.ime || 0) > 0);
    var c = i.cutout;
    window.__mxScreen = {
      zoom: z,
      top: (+i.top || 0) / z,
      cutout: c ? { x: c.x / z, y: c.y / z, w: c.w / z, h: c.h / z } : null
    };
    try { window.dispatchEvent(new CustomEvent('mx-insets', { detail: window.__mxScreen })); } catch (e) {}
  }
  applyInsets(BOOT.insets);
  listen('insets', applyInsets);

  // ---- backend ------------------------------------------------------------------
  var PORT = BOOT.port || 38472;
  var TOKEN = BOOT.token || '';
  var serverWait = null;
  // Resolves once the in-app server listens (the first start unpacks tools).
  function waitServer() {
    if (serverWait) return serverWait;
    serverWait = new Promise(function (resolve) {
      (function poll() {
        var s = null;
        try { s = JSON.parse(N.serverState()); } catch (e) {}
        if (s && s.port) PORT = s.port;
        if (!s || s.state === 'ready' || s.state === 'failed') return resolve(PORT);
        setTimeout(poll, 40);
      })();
    });
    return serverWait;
  }
  waitServer();

  function accountCall(route, body) {
    return waitServer().then(function (port) {
      return fetch('http://127.0.0.1:' + port + route, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Moodex-Token': TOKEN },
        body: JSON.stringify(body)
      });
    }).then(function (r) { return r.json(); });
  }

  // ---- settings store: batched like the desktop shim ----------------------------
  var storeSeq = Date.now() * 1000;
  var storePending = null;
  var storeTimer = null;
  var storeFirstAt = 0;
  function storeWrite(text) {
    storeSeq += 1;
    return call('storageSave', text, storeSeq).then(function (ok) { return ok !== false; });
  }
  function storeFlush() {
    if (storeTimer) { clearTimeout(storeTimer); storeTimer = null; }
    var data = storePending;
    storePending = null;
    storeFirstAt = 0;
    if (!data) return Promise.resolve(true);
    var text;
    try { text = JSON.stringify(data); } catch (e) { return Promise.resolve(false); }
    return storeWrite(text);
  }
  function storeSchedule(data) {
    storePending = data;
    var now = Date.now();
    if (!storeFirstAt) storeFirstAt = now;
    if (storeTimer) clearTimeout(storeTimer);
    storeTimer = setTimeout(storeFlush, Math.max(0, Math.min(300, storeFirstAt + 2000 - now)));
  }
  function storeCancelPending() {
    if (storeTimer) { clearTimeout(storeTimer); storeTimer = null; }
    storePending = null;
    storeFirstAt = 0;
  }
  function afterStoreFlush(fn) { storeFlush().then(fn, fn); }
  // Android may end the app at any time once it is in the background.
  document.addEventListener('visibilitychange', function () { if (document.hidden) storeFlush(); });
  window.addEventListener('pagehide', function () { storeFlush(); });
  listen('window-visibility', function (visible) { if (!visible) storeFlush(); });

  // ---- UI scale -----------------------------------------------------------------
  // The desktop default is a 0.9 window zoom; on a phone 100 % means 1:1.
  var zoom = 0.9;
  function applyZoom(f) {
    zoom = f || 0.9;
    var rel = zoom / 0.9;
    document.documentElement.style.zoom = Math.abs(rel - 1) < 0.01 ? '' : String(rel);
    applyInsets(lastInsets);
  }

  var api = {
    serverToken: TOKEN,
    isWindows: false,
    isAndroid: true,
    getServerPort: function () { return waitServer(); },

    // --- window: "close" and "minimise" send Melodix to the background ---
    minimizeWindow: function () { sync('minimize'); },
    maximizeWindow: noop,
    closeWindow: function () { afterStoreFlush(function () { sync('minimize'); }); },
    restartApp: function () { afterStoreFlush(function () { sync('restart'); }); },

    getAppVersion: function () { return Promise.resolve(sync('appVersion', BOOT.version || '')); },
    getDiagnostics: function () {
      try { return Promise.resolve(JSON.parse(N.diagnostics())); } catch (e) { return Promise.resolve({}); }
    },
    getGpuCompositing: resolveTo(true),
    setAppProxy: resolveTo(true),

    setZoomFactor: function (f) { applyZoom(f); },
    getZoomFactor: function () { return zoom; },
    clearWebFrameCache: noop,

    // --- pickers (system document picker; songs keep their own paths) ---
    // Pictures / videos for covers, banners and backgrounds: returns a URL.
    pickMedia: function () { return call('pick', 'media').then(function (v) { return v || null; }); },
    importAudioFiles: function () { return call('pick', 'audio').then(function (v) { return v || []; }); },
    pickLocalFiles: function () { return call('pick', 'audio').then(function (v) { return v || []; }); },
    pickLocalFolder: function () { return call('pick', 'folder').then(function (v) { return v || ''; }); },
    pickScanFolder: function () { return call('pick', 'folder').then(function (v) { return v || ''; }); },
    rescanLocalMetadata: resolveTo([]),
    // No scanLocalFolders: the desktop's is a stub too, and without it the app
    // hides the "Show music from this device" switch instead of showing a dead one.
    getDefaultMusicDir: function () { return Promise.resolve(sync('defaultMusicDir', '')); },

    // --- folders (the data folder is fixed on Android) ---
    getDataDir: function () { return Promise.resolve(sync('dataDir', '')); },
    pickDataDir: resolveTo(''),
    setDataDir: function () { return Promise.resolve(sync('dataDir', '')); },
    getDownloadDir: function () { return Promise.resolve(sync('downloadDir', '')); },
    pickDownloadDir: function () { return call('pick', 'download-folder').then(function (v) { return v || ''; }); },
    setDownloadDir: function (dir) { return Promise.resolve(sync('setDownloadDir', dir || '', dir || '')); },
    resetDownloadDir: function () { return Promise.resolve(sync('setDownloadDir', '', '')); },

    getCacheSize: function () { return call('cacheSize').then(function (v) { return v || 0; }); },
    clearCache: function () { return call('clearCache').then(function (v) { return !!v; }); },

    openExternal: function (u) { sync('openExternal', null, String(u || '')); },
    openLogsFolder: noop,
    openDownloadsFolder: function () { sync('openFolder', null, 'downloads'); },
    openPluginsFolder: noop,
    logError: function (level, message, stack) {
      try { console[level === 'warn' ? 'warn' : 'error']('[renderer]', message, stack || ''); } catch (e) {}
    },

    // --- settings store ---
    storageInitSync: function () { return BOOT.storage || null; },
    storageSaveBatch: function (data) { storeSchedule(data); },
    storageSaveSync: function (data) { storePending = data; storeFlush(); return true; },
    storageReplace: function (data) {
      storeCancelPending();
      var text;
      try { text = JSON.stringify(data || {}); } catch (e) { return Promise.resolve(false); }
      return storeWrite(text);
    },
    savePlaylistsJson: resolveTo({ ok: true }),
    showPlaylistContextMenu: resolveTo(null),

    onWindowVisibility: function (cb) { listen('window-visibility', cb); },

    // --- account file (.mdacc): the backend encrypts, Android saves/opens it ---
    accountExport: function (payload) {
      return call('pick', 'account-save').then(function (p) {
        if (!p) return { canceled: true };
        return accountCall('/api/account/write', { path: p, payload: payload || {} }).then(function (res) {
          if (res && res.success === false) return res;
          return call('commitSave').then(function (ok) {
            return ok ? res : { success: false, error: 'Could not save the file' };
          });
        });
      }).catch(function (e) { return { success: false, error: String(e && e.message || e) }; });
    },
    accountImport: function () {
      return call('pick', 'account-open').then(function (p) {
        if (!p) return { canceled: true };
        return accountCall('/api/account/read', { path: p });
      }).catch(function (e) { return { success: false, error: String(e && e.message || e) }; });
    },

    // --- updates: GitHub releases with an APK (Updater.kt) ---
    checkForUpdates: function () { sync('checkForUpdates'); return Promise.resolve({ ok: true }); },
    updateAction: function (action) { sync('updateAction', null, String(action || 'now')); },
    installUpdateNow: function () { afterStoreFlush(function () { sync('installUpdate'); }); },
    onUpdateAvailable: function (cb) { listen('update-available', cb); },
    onUpdateDownloaded: noop,
    onUpdateProgress: function (cb) { listen('update-progress', cb); },
    onUpdateReady: function (cb) { listen('update-ready', cb); },
    onUpdateError: function (cb) { listen('update-error', cb); },
    onUpdateNotAvailable: function (cb) { listen('update-not-available', cb); },

    // --- desktop-only (tray, start-up, instances, taskbar, Discord, windows) ---
    // Settings > Startup: only the two update switches mean anything here
    // (mobile.css hides the others).
    getDesktopSettings: function () { return Promise.resolve(parseJson(sync('desktopSettings', null))); },
    setDesktopSetting: function (key, value) { return Promise.resolve(parseJson(sync('setDesktopSetting', null, String(key), !!value))); },
    setTrayOnClose: noop,
    getMultiInstance: resolveTo(false),
    setMultiInstance: noop,
    setMediaKeys: noop,
    mediaKeysActive: noop,
    onMediaCommand: noop,
    onMediaControl: function (cb) { listen('media-control', cb); },
    toggleMiniWindow: resolveTo(false),
    setMiniLyrics: resolveTo(false),
    welcomeFinish: noop,
    onWelcomeResult: noop,
    getLauncherInfo: resolveTo({ installed: false, available: false }),
    installLauncher: resolveTo({ ok: false }),
    listThemes: resolveTo([]),
    importThemes: resolveTo([]),
    setThemeEnabled: noop,
    disableAllThemes: noop,
    removeTheme: noop,
    getAppCss: resolveTo(''),
    listPlugins: resolveTo([]),
    setPluginEnabled: noop,
    disableAllPlugins: noop,
    removePlugin: noop,
    importPlugins: resolveTo([]),
    getAudioOutputInfo: resolveTo({}),
    setTaskbarMedia: noop,
    discordRpcUpdate: noop,
    discordRpcClear: noop,
    discordRpcSetEnabled: noop,
    discordRpcGetEnabled: resolveTo(false),
    discordRpcGetConnected: resolveTo(false),
    discordRpcReconnect: resolveTo(false),
    googleLogin: resolveTo({ ok: false }),
    googleLogout: resolveTo({ ok: true }),
    googleAuthStatus: resolveTo({ loggedIn: false }),
    googleImportLibrary: resolveTo({ ok: false, tracks: [] }),

    // --- Android extras (used by mobile.js) ---
    haptic: function (kind) { sync('haptic', null, String(kind || 'tap')); },
    setSystemBarsLight: function (light) { sync('systemBars', null, !!light); },
    toast: function (text) { sync('toast', null, String(text || '')); }
  };

  window.electronAPI = api;

  // ---- media session: the page's navigator.mediaSession drives Android's ------
  // notification, lock screen and headset buttons (PlaybackService.kt).
  (function mediaSessionBridge() {
    if (typeof window.MediaMetadata !== 'function') {
      window.MediaMetadata = function MediaMetadata(init) {
        init = init || {};
        this.title = init.title || '';
        this.artist = init.artist || '';
        this.album = init.album || '';
        this.artwork = init.artwork || [];
      };
    }
    var native = navigator.mediaSession || null;
    var handlers = {};
    var meta = null;
    var playback = 'none';
    function send(o) { try { N.media(JSON.stringify(o)); } catch (e) {} }
    function artworkOf(m) {
      var list = (m && m.artwork) || [];
      var best = null;
      var bestSize = -1;
      for (var i = 0; i < list.length; i++) {
        var a = list[i];
        if (!a || !a.src) continue;
        var size = parseInt(String(a.sizes || '0').split('x')[0], 10) || 0;
        if (size > bestSize) { best = a.src; bestSize = size; }
      }
      if (!best) return '';
      try { return new URL(best, location.href).href; } catch (e) { return ''; }
    }
    var session = {
      get metadata() { return meta; },
      set metadata(m) {
        meta = m || null;
        send({
          type: 'metadata',
          metadata: meta ? { title: meta.title || '', artist: meta.artist || '', album: meta.album || '', artwork: artworkOf(meta) } : null
        });
      },
      get playbackState() { return playback; },
      set playbackState(s) { playback = s || 'none'; send({ type: 'state', state: playback }); },
      setActionHandler: function (action, handler) {
        handlers[action] = handler || null;
        try { if (native) native.setActionHandler(action, handler); } catch (e) {}
      },
      setPositionState: function (p) {
        if (p && isFinite(p.duration)) {
          send({ type: 'position', duration: +p.duration || 0, position: +p.position || 0, playbackRate: +p.playbackRate || 1 });
        } else {
          send({ type: 'position' });
        }
      },
      setCameraActive: noop,
      setMicrophoneActive: noop
    };
    try {
      Object.defineProperty(navigator, 'mediaSession', { value: session, configurable: true, enumerable: true });
    } catch (e) {}
    listen('media-action', function (d) {
      if (!d || !d.action) return;
      var h = handlers[d.action];
      if (typeof h === 'function') { h({ action: d.action, seekTime: d.seekTime }); return; }
      // The page did not register this action: fall back to the playbar.
      if (d.action === 'play' || d.action === 'pause') window.__mxEmit('media-control', 'play-pause');
      else if (d.action === 'nexttrack') window.__mxEmit('media-control', 'next');
      else if (d.action === 'previoustrack') window.__mxEmit('media-control', 'prev');
    });
  })();

  // The page itself never scrolls; only the panels inside it do.
  try {
    var lock = document.createElement('style');
    lock.textContent = 'html, body { overflow: clip !important; overscroll-behavior: none; } html { background: #0b0b0f; }';
    document.head.appendChild(lock);
  } catch (e) {}
  function unscroll() {
    var roots = [document.documentElement, document.body];
    for (var i = 0; i < roots.length; i++) {
      var r = roots[i];
      if (r && (r.scrollTop || r.scrollLeft)) { r.scrollTop = 0; r.scrollLeft = 0; }
    }
  }
  window.addEventListener('scroll', function (e) {
    var t = e.target;
    if (t === document || t === document.documentElement || t === document.body) unscroll();
  }, { capture: true, passive: true });
  window.addEventListener('resize', unscroll);

  // Default back: nothing to close. mobile.js replaces it.
  if (!window.__mxBack) window.__mxBack = function () { return false; };

  // The page tells Android it has painted (the splash then fades out).
  (function signalReady() {
    var sent = false;
    function send() { if (sent) return; sent = true; sync('appReady'); }
    if (document.readyState === 'complete') setTimeout(send, 250);
    else window.addEventListener('load', function () { setTimeout(send, 250); }, { once: true });
    setTimeout(send, 6000);
  })();
})();
