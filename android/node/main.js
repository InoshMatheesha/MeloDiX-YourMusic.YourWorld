// Melodix for Android: Node entry point.
//
// Runs the same backend as the desktop sidecar (server/server.js) inside the
// app process. The app sets MOODEX_* variables (folders, tools, token) before
// Node starts, and waits for MELODIX_READY_FILE to learn the listening port.
'use strict';

const fs = require('fs');
const path = require('path');
const Module = require('module');

// Node can only be started once per Android process, so a stray error must
// never take the server down: log it and keep serving.
process.on('uncaughtException', (err) => {
  console.error('[melodix] uncaught exception:', (err && err.stack) || err);
});
process.on('unhandledRejection', (reason) => {
  console.error('[melodix] unhandled rejection:', (reason && reason.stack) || reason);
});

// ---------------------------------------------------------------------------
// nodejs-mobile is built without ICU: no Unicode property escapes (\p{L}) in
// regular expressions, and String.prototype.normalize may do nothing. The
// backend's files are rewritten as they load (\p{X} becomes the explicit
// ranges), and normalize gets table-driven decomposition if it needs it.
// ---------------------------------------------------------------------------
const unicode = require('./unicode-data');

function hasPropertyEscapes() {
  try { return new RegExp('\\p{L}', 'u').test('a'); } catch (e) { return false; }
}

function rewritePropertyEscapes(src) {
  return src.replace(/\\p\{([A-Za-z]+)\}/g, (m, name, offset) => {
    const ranges = unicode.PROPS[name];
    if (!ranges) return m;
    // Inside a character class the ranges go in as they are; outside one
    // they need a class of their own.
    const before = src.lastIndexOf('[', offset);
    const closed = src.lastIndexOf(']', offset);
    const lineStart = src.lastIndexOf('\n', offset);
    const inClass = before > closed && before > lineStart;
    return inClass ? ranges : '[' + ranges + ']';
  });
}

if (!hasPropertyEscapes()) {
  const root = __dirname + path.sep;
  const loadJs = Module._extensions['.js'];
  Module._extensions['.js'] = function (module, filename) {
    if (!filename.startsWith(root) || filename.endsWith('unicode-data.js')) return loadJs(module, filename);
    let src = fs.readFileSync(filename, 'utf8');
    if (src.includes('\\p{')) src = rewritePropertyEscapes(src);
    module._compile(src, filename);
  };
}

(function normalizeFallback() {
  let works = false;
  try { works = 'é'.normalize('NFD') === 'é'; } catch (e) {}
  if (works) return;
  const native = String.prototype.normalize;
  const SBase = 0xac00, LBase = 0x1100, VBase = 0x1161, TBase = 0x11a7, NCount = 588, TCount = 28;
  function decompose(str, table) {
    let out = '';
    for (const ch of String(str)) {
      const c = ch.codePointAt(0);
      if (c >= SBase && c <= 0xd7a3) {
        const s = c - SBase;
        out += String.fromCharCode(LBase + Math.floor(s / NCount), VBase + Math.floor((s % NCount) / TCount));
        if (s % TCount) out += String.fromCharCode(TBase + (s % TCount));
        continue;
      }
      const mapped = c <= 0xffff ? table[c.toString(36)] : undefined;
      out += mapped !== undefined ? mapped : ch;
    }
    return out;
  }
  // eslint-disable-next-line no-extend-native
  Object.defineProperty(String.prototype, 'normalize', {
    configurable: true,
    writable: true,
    value: function normalize(form) {
      const f = form === undefined ? 'NFC' : String(form);
      if (f === 'NFD') return decompose(this, unicode.NFD);
      if (f === 'NFKD') return decompose(this, unicode.NFKD);
      if (f === 'NFC' || f === 'NFKC') {
        try { return native.call(this, f); } catch (e) { return String(this); }
      }
      throw new RangeError('The normalization form should be one of NFC, NFD, NFKC, NFKD.');
    },
  });
})();

// ---------------------------------------------------------------------------

const { startServer } = require('./server/server');

const wanted = Number(process.env.MELODIX_PORT) || 38472;
startServer(wanted).then((port) => {
  const ready = process.env.MELODIX_READY_FILE;
  if (ready) {
    const tmp = ready + '.tmp';
    fs.writeFileSync(tmp, String(port));
    fs.renameSync(tmp, ready);
  }
  console.log('[melodix] backend ready on port ' + port + ' (node ' + process.version +
    ', intl ' + (typeof Intl === 'object') + ')');
}).catch((err) => {
  console.error('[melodix] server failed to start:', (err && err.stack) || err);
});
