const http = require('http');
const https = require('https');
const keepAliveHttpsAgent = new https.Agent({
  keepAlive: true,
  keepAliveMsecs: 30000,
  maxSockets: 32,
  maxFreeSockets: 10,
  family: 4
});
const url = require('url');
const fs = require('fs');
const path = require('path');
const os = require('os');
const { spawn } = require("child_process");
const { StringDecoder } = require("string_decoder");
const dns = require('dns');
const net = require('net');

// Tauri sidecar: quit as soon as the Melodix window process is gone (crash,
// Task Manager, self-restart), so no orphaned node.exe keeps holding RAM and
// the port. Melodix passes its own PID in MELODIX_PARENT_PID.
(function watchParentProcess() {
  const parentPid = parseInt(process.env.MELODIX_PARENT_PID || '', 10);
  if (process.env.MOODEX_SIDECAR !== '1' || !parentPid) return;
  const timer = setInterval(() => {
    try { process.kill(parentPid, 0); } catch (e) { if (e && e.code !== 'EPERM') process.exit(0); }
  }, 3000);
  timer.unref();
})();

// ---------------------------------------------------------------------------
// Force IPv4 for every outbound connection this process makes.
//
// Google binds a googlevideo stream URL to the IP address that requested it.
// The audio proxy already pins itself to IPv4 (`family: 4`), and yt-dlp is run
// with --force-ipv4, but plain `fetch()` (undici) does Happy Eyeballs and will
// happily resolve over IPv6 on a dual-stack machine. When extraction went out
// over IPv6 and playback came back over IPv4, Google answered the stream
// request with 403 - which the proxy then piped straight to <audio>, so the
// renderer reported "Format error" and the UI said
// "Could not play this track, trying next...".
//
// Pinning the whole process to IPv4 keeps extraction and playback on the same
// egress address, which is the thing the URL is actually bound to.
try { dns.setDefaultResultOrder('ipv4first'); } catch (e) {}

const PORT = 38472;
const { DATA_DIR, CACHE_DIR, CUSTOM_LYRICS_DIR, LYRICS_DIR, THUMBNAILS_DIR, METADATA_PATH, LIBRARY_DIR, LIBRARY_PATH, ytDlpCommand, resolveDownloadDir, resolveBinary, readStartupConfig, writeStartupConfig, IS_ANDROID } = require('../shared/platform');

// ---------------------------------------------------------------------------
// Auto-caching
//
// Every played track used to be written to disk 45 seconds in, with no way to
// turn it off - a few hours of listening quietly consumed gigabytes. Playback
// streams fine without it, so this now defaults to OFF and is opt-in.
// Explicit downloads (the download button) are unaffected.
// ---------------------------------------------------------------------------
// Web mode: the same server runs as a Vercel function behind the browser
// build (see api/index.js). There is no local disk worth caching to, no yt-dlp
// and many users share one instance, so anything that writes per-user state
// to disk is switched off (see WEB_ROUTE_OVERRIDES).
const WEB_MODE = process.env.MOODEX_WEB === '1';
// Largest byte range one web audio-proxy request relays (see handleAudioProxy).
const WEB_PROXY_SLICE_BYTES = 3 * 1024 * 1024;

let autoCacheEnabled = !WEB_MODE && readStartupConfig().autoCachePlayedTracks === true;

function setAutoCacheEnabled(on) {
  autoCacheEnabled = !!on;
  writeStartupConfig({ autoCachePlayedTracks: autoCacheEnabled });
  return autoCacheEnabled;
}

// Wraps the deferred disk-cache so the three call sites share one policy.
function scheduleAutoCache(trackUrl, cleanId, platform, meta) {
  if (!autoCacheEnabled || !cleanId) return;
  setTimeout(() => downloadTrackToDisk(trackUrl, cleanId, platform, meta), 45000);
}
const I18N_DIR = path.join(DATA_DIR, 'i18n');
try { fs.mkdirSync(I18N_DIR, { recursive: true }); } catch (_) {}

const I18N_FIX = {
  ru: {
    'About': 'О приложении',
    'About the artist': 'Об исполнителе',
    'Follow': 'Подписаться',
    'Following': 'Вы подписаны',
    'Word': 'Слово',
    'Line': 'Строка',
    'Default output': 'Устройство по умолчанию',
    'No local tracks in library yet.': 'В библиотеке пока нет локальных треков.',
    'Add files': 'Добавить файлы'
  }
};

function i18nValueBroken(v) {
  return typeof v !== 'string' || !v || v.indexOf('') !== -1;
}
const logger = require('../shared/logger');
const { getSystemAudioOutputInfo } = require('../shared/audio-output');

let serverActiveProxy = '';

const _nativeFetch = typeof globalThis.fetch === 'function' ? globalThis.fetch.bind(globalThis) : null;
function moodexFetch(...args) {
  if (serverActiveProxy && typeof global.moodexSessionFetch === 'function') {
    return global.moodexSessionFetch(...args);
  }
  return _nativeFetch ? _nativeFetch(...args) : Promise.reject(new Error('fetch not available'));
}
globalThis.fetch = moodexFetch;
const fetch = moodexFetch;

function stripYoutubeTopic(artist) {
  if (!artist || typeof artist !== 'string') return artist || '';
  return artist.endsWith(' - Topic') ? artist.slice(0, -8).trim() : artist;
}

function boundMap(map, maxSize = 35) {
  if (!map) return;
  if (map instanceof Map) {
    while (map.size > maxSize) {
      const firstKey = map.keys().next().value;
      map.delete(firstKey);
    }
  } else if (typeof map === 'object') {
    const keys = Object.keys(map);
    if (keys.length > maxSize) {
      for (let i = 0; i < keys.length - maxSize; i++) {
        delete map[keys[i]];
      }
    }
  }
}

const MAX_BODY_BYTES = 2 * 1024 * 1024;
const SAFE_MEDIA_URL = /^https?:\/\//i;

function isSafeMediaUrl(value) {
  return typeof value === 'string' && SAFE_MEDIA_URL.test(value);
}

function ipv4IsPrivate(a, b) {
  if (a === 0 || a === 10 || a === 127) return true;
  if (a === 169 && b === 254) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  if (a === 192 && b === 168) return true;
  if (a === 192 && b === 0) return true;
  if (a === 198 && (b === 18 || b === 19)) return true;
  if (a === 100 && b >= 64 && b <= 127) return true;
  if (a >= 224) return true;
  return false;
}

function isPrivateIp(address) {
  const kind = net.isIP(address);
  if (kind === 4) {
    const p = address.split('.').map(Number);
    return ipv4IsPrivate(p[0], p[1]);
  }
  if (kind === 6) {
    const h = address.toLowerCase();
    if (h === '::' || h === '::1') return true;
    if (h.startsWith('fe8') || h.startsWith('fe9') || h.startsWith('fea') || h.startsWith('feb')) return true;
    if (h.startsWith('fc') || h.startsWith('fd')) return true;
    const mapped = h.match(/^::ffff:(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (mapped) return ipv4IsPrivate(Number(mapped[1]), Number(mapped[2]));
    return false;
  }
  return true;
}

function normalizeNumericHost(h) {
  if (/^\d+$/.test(h) && h.length < 11) {
    const n = Number(h);
    if (n >= 0 && n <= 0xffffffff) {
      return [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255].join('.');
    }
  }
  const hex = h.match(/^0x([0-9a-f]+)$/);
  if (hex) {
    const n = parseInt(hex[1], 16);
    if (n >= 0 && n <= 0xffffffff) {
      return [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255].join('.');
    }
  }
  return null;
}

async function isPrivateHost(hostname) {
  let host = (hostname || '').toLowerCase().replace(/^\[|\]$/g, '');
  if (!host) return true;
  if (host === 'localhost' || host.endsWith('.localhost') || host.endsWith('.local') || host.endsWith('.internal')) return true;
  const numeric = normalizeNumericHost(host);
  if (numeric) host = numeric;
  if (net.isIP(host)) return isPrivateIp(host);
  try {
    const addrs = await dns.promises.lookup(host, { all: true });
    if (!addrs.length) return true;
    return addrs.some((a) => isPrivateIp(a.address));
  } catch (e) {
    return true;
  }
}

function streamFileToResponse(stream, res) {
  stream.on('error', () => {
    if (!res.headersSent) {
      try { res.writeHead(500); } catch (e) {}
    }
    try { res.end('Error reading file'); } catch (e) {}
    try { stream.destroy(); } catch (e) {}
  });
  res.on('close', () => { try { stream.destroy(); } catch (e) {} });
  stream.pipe(res);
}

const DOWNLOAD_TIMEOUT_MS = 10 * 60 * 1000;

function parseByteRange(rangeHeader, fileSize) {
  const match = /^bytes=(\d*)-(\d*)$/.exec(String(rangeHeader).trim());
  if (!match) return null;
  const startRaw = match[1];
  const endRaw = match[2];
  if (startRaw === '' && endRaw === '') return null;
  let start;
  let end;
  if (startRaw === '') {
    const suffix = parseInt(endRaw, 10);
    if (!Number.isFinite(suffix) || suffix <= 0) return null;
    start = Math.max(0, fileSize - suffix);
    end = fileSize - 1;
  } else {
    start = parseInt(startRaw, 10);
    end = endRaw === '' ? fileSize - 1 : parseInt(endRaw, 10);
  }
  if (!Number.isFinite(start) || !Number.isFinite(end) || start > end || start >= fileSize) return null;
  if (end >= fileSize) end = fileSize - 1;
  return { start, end };
}

if (!fs.existsSync(CACHE_DIR)) fs.mkdirSync(CACHE_DIR, { recursive: true });
if (!fs.existsSync(CUSTOM_LYRICS_DIR)) fs.mkdirSync(CUSTOM_LYRICS_DIR, { recursive: true });
if (!fs.existsSync(LYRICS_DIR)) fs.mkdirSync(LYRICS_DIR, { recursive: true });
if (!fs.existsSync(THUMBNAILS_DIR)) fs.mkdirSync(THUMBNAILS_DIR, { recursive: true });
if (!fs.existsSync(LIBRARY_DIR)) fs.mkdirSync(LIBRARY_DIR, { recursive: true });

let trackMetadataIndex = {};
try {
  if (fs.existsSync(METADATA_PATH)) {
    trackMetadataIndex = JSON.parse(fs.readFileSync(METADATA_PATH, 'utf-8'));
  }
} catch (e) {
  trackMetadataIndex = {};
}

function saveTrackMetadata(cleanId, meta) {
  if (!cleanId) return;
  trackMetadataIndex[cleanId] = {
    ...(trackMetadataIndex[cleanId] || {}),
    ...meta,
    lastPlayed: Date.now()
  };
  try {
    fs.writeFileSync(METADATA_PATH, JSON.stringify(trackMetadataIndex, null, 2), 'utf-8');
  } catch (e) {}
}

let libraryIndex = {};
try {
  if (fs.existsSync(LIBRARY_PATH)) {
    libraryIndex = JSON.parse(fs.readFileSync(LIBRARY_PATH, 'utf-8'));
  }
} catch (e) {
  libraryIndex = {};
}

function saveLibraryIndex() {
  try {
    fs.writeFileSync(LIBRARY_PATH, JSON.stringify(libraryIndex, null, 2), 'utf-8');
  } catch (e) {}
}

const searchCache = new Map();
const streamUrlCache = new Map();
const streamCache = streamUrlCache;
const urlCache = streamUrlCache;
const streamInfoInflight = new Map();
const lyricsCache = new Map();
const artistCache = new Map();
const vibeCache = new Map();
const ytArtistCache = new Map();
const scClientCache = new Map();
const downloadingSet = new Set();
const prefetchingSet = new Set();
const downloadInFlight = new Map();

// Every cache keyed by song/artist/mix gets a size limit; the ones that had
// none grew for as long as the app stayed open.
function capCache(m, max) {
  const origSet = m.set.bind(m);
  m.set = function(k, v) {
    const res = origSet(k, v);
    boundMap(m, max);
    return res;
  };
  return m;
}
[
  [lyricsCache, 35], [searchCache, 35], [streamUrlCache, 35], [artistCache, 35], [scClientCache, 35],
  [vibeCache, 30], [ytArtistCache, 2000],
].forEach(([m, max]) => capCache(m, max));

// unref: housekeeping alone must not keep the process alive (tests, CLI).
setInterval(() => {
  boundMap(searchCache, 20);
  boundMap(lyricsCache, 30);
  if (global.gc) { try { global.gc(); } catch (_) {} }
}, 300000).unref();

const MAX_CACHE_ENTRIES = 500;
function cacheSet(map, key, value, max = MAX_CACHE_ENTRIES) {
  if (!map.has(key) && map.size >= max) {
    map.delete(map.keys().next().value);
  }
  map.set(key, value);
  boundMap(map, 35);
}

let currentAppState = {};
const sseClients = new Set();
const YT_PLAYER_CLIENTS = [null];
let lastGoodYtClient = null;

let _bgYtDlpActive = 0;
const _bgYtDlpQueue = [];
function bgYtDlp(fn) {
  return new Promise((resolve, reject) => {
    const run = () => {
      _bgYtDlpActive++;
      Promise.resolve().then(fn).then(resolve, reject).finally(() => {
        _bgYtDlpActive--;
        if (_bgYtDlpQueue.length > 0) _bgYtDlpQueue.shift()();
      });
    };
    if (_bgYtDlpActive < 1) { run(); } else { _bgYtDlpQueue.push(run); }
  });
}

function broadcastSSE(data) {
  const msg = `data: ${JSON.stringify(data)}\n\n`;
  for (const client of sseClients) {
    try {
      client.write(msg);
    } catch (e) {
      sseClients.delete(client);
    }
  }
}

function cleanTrackId(id) {
  return (id || '').replace(/[^a-zA-Z0-9_-]/g, '_');
}

async function findCachedFile(trackId) {
  const cleanId = cleanTrackId(trackId);
  const extensions = ['.opus', '.webm', '.m4a', '.mp3'];
  for (const ext of extensions) {
    const filePath = path.join(CACHE_DIR, `${cleanId}${ext}`);
    try {
      const stat = await fs.promises.stat(filePath);
      if (stat.size > 60000) {
        const now = new Date();
        try {
          await fs.promises.utimes(filePath, now, now);
        } catch (e) {}
        return filePath;
      }
    } catch (e) {}
  }
  return null;
}

async function pruneDiskCache() {
  try {
    const files = await fs.promises.readdir(CACHE_DIR);
    const now = Date.now();
    for (const file of files) {
      const fullPath = path.join(CACHE_DIR, file);
      try {
        const stat = await fs.promises.stat(fullPath);
        if (file.includes('.temp.')) {
          if (now - stat.mtimeMs > 10 * 60 * 1000) {
            await fs.promises.unlink(fullPath);
          }
          continue;
        }
        if (stat.size < 1000) {
          await fs.promises.unlink(fullPath);
          continue;
        }
      } catch (e) {}
    }
  } catch (e) {
    console.warn('Prune cache error:', e);
  }
}

pruneDiskCache();

function parseDurationSeconds(str) {
  if (!str) return 0;
  const parts = str.split(':').map(Number);
  if (parts.length === 2) return parts[0] * 60 + parts[1];
  if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
  return 0;
}

function isSpamOrUnofficial(title, duration, channelName = '') {
  if (duration && (duration < 90 || duration > 420)) return true;

  const t = (title || '').toLowerCase();
  const c = (channelName || '').toLowerCase();
  const combined = `${t} ${c}`;

  const nonMusicWordPatterns = [
    /\blecture\b/i,
    /\btalk\b/i,
    /\bconversation\b/i,
    /\bin conversation\b/i,
    /\bacademy\b/i,
    /\bmasterclass\b/i,
    /\bdocumentary\b/i,
    /\bbehind the scenes\b/i,
    /\bmaking of\b/i,
    /\bexplained\b/i,
    /\bhistory of\b/i,
    /\bhow to\b/i,
    /\bnews\b/i,
    /\blive stream\b/i,
    /\blivestream\b/i,
    /\bfull concert\b/i,
    /\bfull set\b/i,
    /\blive at\b/i,
    /\bofficial video essay\b/i
  ];
  if (nonMusicWordPatterns.some(pat => pat.test(combined))) return true;

  const nonMusicPatterns = [
    /\bepisode\s*\d+/i,
    /\bseason\s*\d+/i,
    /\bs\d+e\d+\b/i,
    /\bep\s*\.?\s*\d+\b/i,
    /\bseries\b/i,
    /\btrailer\b/i,
    /\bteaser\b/i,
    /\bfull movie\b/i,
    /\bshort film\b/i,
    /\bpodcast\b/i,
    /\bgameplay\b/i,
    /\bwalkthrough\b/i,
    /\bplaythrough\b/i,
    /\breview\b/i,
    /\breaction\b/i,
    /\binterview\b/i,
    /\baudiobook\b/i,
    /\bvlog\b/i,
    /\bunboxing\b/i,
    /\btutorial\b/i,
    /\bparody\b/i
  ];
  if (nonMusicPatterns.some(pat => pat.test(combined))) return true;

  const badKeywords = [
    '1 hour', '2 hours', '10 hours', 'hour loop', 'hours loop',
    'full album', 'discography', 'ost compilation', 'soundtrack compilation',
    'playlist mix', 'dj set', 'type beat', 'slowed + reverb', 'slowed down',
    'sped up', 'bass boosted', 'nightcore', 'reaction to', 'reacting to'
  ];
  if (badKeywords.some(bad => combined.includes(bad))) return true;

  return false;
}

function safeJsonParse(value, fallback) {
  try {
    const parsed = JSON.parse(value);
    return parsed ?? fallback;
  } catch (error) {
    return fallback;
  }
}

function getTrackNormalizedKey(artist, title) {
  let a = String(artist || '').toLowerCase();
  let t = String(title || '').toLowerCase();
  t = t.replace(/\s*\([^)]*official[^)]*\)/gi, '')
       .replace(/\s*\[[^\]]*\]/gi, '')
       .replace(/\s*\([^)]*(video|audio|remaster(ed)?|lyrics?|visualizer)[^)]*\)/gi, '');
  t = t.replace(/\s*(feat\.?|ft\.?)\s+[^(\[-]+/gi, '')
       .replace(/\s*\((feat\.?|ft\.?)[^)]*\)/gi, '');
  a = a.replace(/\s*(feat\.?|ft\.?)\s+.*$/gi, '');
  a = a.replace(/[^\p{L}\p{N}\s]/gu, ' ').replace(/\s+/g, ' ').trim();
  t = t.replace(/[^\p{L}\p{N}\s]/gu, ' ').replace(/\s+/g, ' ').trim();
  return `${a}::${t}`;
}

function normalizeTrack(track) {
  if (!track || typeof track !== 'object') return null;
  const title = String(track.title || '').trim();
  const artist = String(track.artist || '').trim();
  const id = String(track.id || track.url || `${artist.toLowerCase()}:${title.toLowerCase()}`).trim();
  if (!id && !title) return null;
  return {
    id,
    title: title || 'untitled',
    artist: artist || 'unknown artist',
    duration: Number(track.duration) || 0,
    thumbnail: track.thumbnail || '',
    url: track.url || '',
    platform: track.platform || 'soundcloud',
    searchQuery: track.searchQuery || ''
  };
}

function normalizeArtistName(name) {
  return String(name || '')
    .replace(/\b(official|vevo|records|topic)\b/gi, '')
    .replace(/[^\w\s&-]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .toLowerCase();
}

function trackFingerprint(track) {
  const clean = normalizeTrack(track);
  if (!clean) return '';
  return getTrackNormalizedKey(clean.artist, clean.title);
}

const recentlyRecommendedTrackIds = new Set();
const recentlyRecommendedKeys = new Set();

function normalizeSoundCloudUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== 'string') return rawUrl;
  try {
    const dec = decodeURIComponent(rawUrl);
    const m = dec.match(/soundcloud:tracks:(\d+)/i);
    if (m && m[1]) return 'https://api.soundcloud.com/tracks/' + m[1];
  } catch (_) {}
  return rawUrl;
}

function extractYtIdFromAny(urlOrId) {
  const s = String(urlOrId || '').trim();
  if (/^[a-zA-Z0-9_-]{11}$/.test(s)) return s;
  const m = s.match(/(?:v=|youtu\.be\/|\/embed\/|\/v\/)([a-zA-Z0-9_-]{11})/);
  return m ? m[1] : '';
}

async function fetchDirectYoutubeStreamServer(videoId, quality = 'medium') {
  const vid = extractYtIdFromAny(videoId);
  if (!vid) return null;
  const clients = [
    {
      clientName: 'ANDROID_VR',
      clientVersion: '1.60.19',
      androidSdkVersion: 34,
      userAgent: 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 14; eureka-user Build/SQ3A.220605.009.A1) gzip',
      osName: 'Android',
      osVersion: '14'
    },
    {
      clientName: 'ANDROID_TESTSUITE',
      clientVersion: '1.9',
      androidSdkVersion: 34,
      userAgent: 'com.google.android.youtube/1.9 (Linux; U; Android 14; en_US) gzip',
      osName: 'Android',
      osVersion: '14'
    },
    {
      clientName: 'IOS',
      clientVersion: '20.03.02',
      deviceMake: 'Apple',
      deviceModel: 'iPhone16,2',
      userAgent: 'com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)',
      osName: 'iOS',
      osVersion: '18.2.1.22C161'
    }
  ];

  const queryClient = (c) => new Promise((resolve, reject) => {
    const clientPayload = {
      clientName: c.clientName,
      clientVersion: c.clientVersion,
      hl: 'en',
      gl: 'US'
    };
    if (c.androidSdkVersion) clientPayload.androidSdkVersion = c.androidSdkVersion;
    if (c.deviceMake) clientPayload.deviceMake = c.deviceMake;
    if (c.deviceModel) clientPayload.deviceModel = c.deviceModel;
    if (c.osName) clientPayload.osName = c.osName;
    if (c.osVersion) clientPayload.osVersion = c.osVersion;

    const bodyPayload = JSON.stringify({
      videoId: vid,
      context: { client: clientPayload },
      contentCheckOk: true,
      racyCheckOk: true
    });

    const req = https.request({
      hostname: 'www.youtube.com',
      path: '/youtubei/v1/player?prettyPrint=false',
      method: 'POST',
      agent: keepAliveHttpsAgent,
      family: 4,
      timeout: 2800,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(bodyPayload),
        'User-Agent': c.userAgent
      }
    }, (res) => {
      let raw = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { raw += chunk; });
      res.on('end', () => {
        if (res.statusCode !== 200) return reject(new Error('status ' + res.statusCode));
        try {
          const data = JSON.parse(raw);
          const formats = [
            ...((data.streamingData && data.streamingData.adaptiveFormats) || []),
            ...((data.streamingData && data.streamingData.formats) || [])
          ];
          const audioFormats = formats.filter(f => f && f.url && typeof f.mimeType === 'string' && f.mimeType.startsWith('audio/'));
          if (audioFormats.length > 0) {
            if (quality === 'low') {
              audioFormats.sort((a, b) => (a.bitrate || 0) - (b.bitrate || 0));
              return resolve(audioFormats[0].url);
            }
            const m4a = audioFormats.filter(f => f.mimeType.includes('mp4') || f.mimeType.includes('m4a'));
            const pool = m4a.length > 0 ? m4a : audioFormats;
            pool.sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
            return resolve(pool[0].url);
          }
          reject(new Error('no audio formats'));
        } catch (e) {
          reject(e);
        }
      });
    });
    req.on('timeout', () => { req.destroy(); reject(new Error('timeout')); });
    req.on('error', reject);
    req.write(bodyPayload);
    req.end();
  });

  // The IOS client's audio URLs now need a PO token: without one, googlevideo
  // serves the first ~1MB and then answers 403, so a track stops a minute in.
  // The desktop app rarely lands here (it prefers yt-dlp); the web build has
  // no yt-dlp, so it skips IOS and lets the caller fall back to SoundCloud.
  const usableClients = WEB_MODE ? clients.filter((c) => c.clientName !== 'IOS') : clients;

  let candidate = null;
  try {
    candidate = await Promise.any(usableClients.map(queryClient));
  } catch (_) {
    return null;
  }

  // NOTE: do not "validate" this URL by reading a byte from it. These clients
  // return a URL whose `n` parameter has not been deciphered, and such a URL
  // is effectively single-use - probing it consumes the one good read and the
  // real playback request then gets 403. Reachability is decided by the
  // caller, which prefers yt-dlp precisely because its URLs are reusable.
  return candidate;
}

// Cheap liveness check: ask for the first couple of KB and confirm we get a
// success status with an audio/video body rather than an error page.
async function isPlayableStreamUrl(streamUrl) {
  if (!streamUrl || typeof streamUrl !== 'string') return false;
  if (streamUrl.includes('.m3u8')) return true; // HLS is validated by the player
  let parsed;
  try { parsed = new URL(streamUrl); } catch (e) { return false; }

  const headers = {
    Range: 'bytes=0-1',
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36'
  };
  // Match the UA the audio proxy will use, or the probe can pass where real
  // playback would fail.
  const cParam = parsed.searchParams.get('c') || '';
  if (cParam === 'IOS') headers['User-Agent'] = 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)';
  else if (cParam === 'ANDROID_VR') headers['User-Agent'] = 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 14; eureka-user Build/SQ3A.220605.009.A1) gzip';
  else if (cParam.startsWith('ANDROID')) headers['User-Agent'] = 'com.google.android.youtube/19.44.38 (Linux; U; Android 14) gzip';

  return await new Promise((resolve) => {
    let settled = false;
    const done = (v) => { if (!settled) { settled = true; resolve(v); } };
    try {
      const probe = https.request(streamUrl, { method: 'GET', family: 4, headers, timeout: 2500 }, (r) => {
        const ct = String(r.headers['content-type'] || '');
        const ok = r.statusCode >= 200 && r.statusCode < 300 && /^(audio|video)\//i.test(ct);
        r.destroy();
        done(ok);
      });
      probe.on('timeout', () => { probe.destroy(); done(false); });
      probe.on('error', () => done(false));
      probe.end();
    } catch (e) {
      done(false);
    }
  });
}

// allowPreview: accept the 30s preview of a Go+ track (web last resort only).
async function resolveScTranscodingServer(trackObj, cid, allowPreview = false) {
  if (!trackObj || !trackObj.media || !Array.isArray(trackObj.media.transcodings)) return null;
  // DRM streams ("encrypted-hls", "cbc-encrypted-hls", "ctr-encrypted-hls";
  // SoundCloud serves these to some regions) need a licence server and will
  // not play, so they never count as a usable transcoding.
  const isEncrypted = (t) => /encrypted|cbcs|cenc/i.test(`${(t.format && t.format.protocol) || ''} ${(t.format && t.format.mime_type) || ''} ${t.preset || ''} ${t.url || ''}`);
  const list = trackObj.media.transcodings.filter(t => (allowPreview || !t.snipped) && !isEncrypted(t));
  const prog = list.find(t => t.format && t.format.protocol === 'progressive');
  const hls = list.find(t => t.format && t.format.protocol === 'hls');
  const chosen = prog || hls || list[0];
  if (!chosen || !chosen.url || (chosen.snipped === true && !allowPreview)) return null;
  const sep = chosen.url.includes('?') ? '&' : '?';
  const auth = trackObj.track_authorization ? `&track_authorization=${encodeURIComponent(trackObj.track_authorization)}` : '';
  const res = await fetch(`${chosen.url}${sep}client_id=${cid}${auth}`, { headers: { 'User-Agent': 'Mozilla/5.0' } });
  if (!res.ok) return null;
  const j = await res.json();
  const u = (j && j.url) ? j.url : null;
  if (!u || (!allowPreview && (u.includes('/preview/') || u.includes('cf-preview-media')))) return null;
  return u;
}

let serverScClientId = 'tHVbSbDP4TaoMbPppngv6Tdry83vNbMQ';
let serverScClientIdTs = 0;
scClientCache.set('clientId', serverScClientId);
boundMap(scClientCache, 35);

async function refreshSoundCloudClientId(force = false) {
  if (!force && serverScClientId && (Date.now() - serverScClientIdTs < 30 * 60 * 1000)) {
    return serverScClientId;
  }
  try {
    const html = await fetch('https://soundcloud.com', {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36' }
    }).then(r => r.text());
    const scripts = [...html.matchAll(/src="(https:\/\/a-v2\.sndcdn\.com\/assets\/[^"]+\.js)"/g)].map(m => m[1]);
    for (let i = scripts.length - 1; i >= Math.max(0, scripts.length - 5); i--) {
      try {
        const js = await fetch(scripts[i]).then(r => r.text());
        const m = js.match(/client_id\s*[:=]\s*["']([a-zA-Z0-9]{32})["']/);
        if (m && m[1]) {
          serverScClientId = m[1];
          serverScClientIdTs = Date.now();
          scClientCache.set('clientId', serverScClientId);
          boundMap(scClientCache, 35);
          return serverScClientId;
        }
      } catch (_) {}
    }
  } catch (_) {}
  return serverScClientId;
}

const refreshServerScClientId = () => refreshSoundCloudClientId(true);

// ---------------------------------------------------------------------------
// SoundCloud as a stand-in source for a known track (title, artist, length).
// Used by the web build, where YouTube audio is out of reach. It must find
// the original recording - not a cover, remix or sped-up edit - so a hit only
// counts when its title matches and its length matches the original.
// ---------------------------------------------------------------------------
const SC_EDIT_RE = /\b(nightcore|slowed|sped[\s-]?up|reverb|8d|remix|rmx|cover|covered|karaoke|instrumental|acoustic|extended|mashup|mash[\s-]?up|bootleg|edit|loop|1[\s-]?hour|bass[\s-]?boosted|live|trance mix|dj mix|flip|vip|tribute|piano|guitar)\b/i;

function scNormalize(s) {
  return String(s || '')
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, ' ')
    .trim();
}

// "Artist - Song (Official Video) ft. X [Lyrics]" -> "song"
function scCoreTitle(title, artist) {
  let t = String(title || '');
  t = t.replace(/\([^)]*\)|\[[^\]]*\]|\{[^}]*\}/g, ' ');
  t = t.replace(/\s(?:ft|feat|featuring)\.?\s.*$/i, ' ');
  t = t.replace(/\b(official|music|lyric|lyrics|audio|video|visualizer|hd|4k|mv)\b/gi, ' ');
  const parts = t.split(/\s[-–—|]\s/);
  if (parts.length > 1) {
    const a = scNormalize(artist);
    const nonArtist = parts.filter((p) => { const n = scNormalize(p); return n && !(a && (a.includes(n) || n.includes(a))); });
    t = (nonArtist.length ? nonArtist : parts).sort((x, y) => scNormalize(y).length - scNormalize(x).length)[0];
  }
  return scNormalize(t);
}

function scMainArtist(artist) {
  return scNormalize(String(artist || '').split(/\s*(?:&|,|\bx\b|\bfeat\.?|\bft\.?|\bwith\b|\band\b)\s*/i)[0]);
}

function rankSoundCloudSearchHits(col, meta) {
  const core = meta.core;
  const coreTokens = core.split(' ').filter(Boolean);
  const mainArtist = meta.mainArtist;
  const wantsEdit = SC_EDIT_RE.test(meta.query || '');
  const exp = Number(meta.expectedSec) || 0;
  const ranked = [];
  col.forEach((t, i) => {
    if (!t || t.policy === 'SNIP' || t.snipped || !(t.duration > 30000)) return;
    const title = scNormalize(t.title);
    const titleWords = title.split(' ');
    const uploader = scNormalize((t.user && t.user.username) || '');
    // Title must carry the song name (all of its words, in any order).
    if (core && !(title.includes(core) || coreTokens.every((w) => titleWords.includes(w)))) return;
    // Covers, remixes and edits are a different recording.
    if (!wantsEdit && SC_EDIT_RE.test(`${t.title || ''} ${(t.user && t.user.username) || ''}`)) return;
    // Mashups ("song x other song") and medleys ("a / b / c") are not the song.
    if (!wantsEdit && (/\s(?:x|vs\.?)\s/i.test(t.title || '') || /\s\/\s|medley/i.test(t.title || ''))) return;
    const artistMatch = !!mainArtist && (uploader.includes(mainArtist) || title.includes(mainArtist));
    let score = -i * 0.5;
    if (exp > 0) {
      // A re-upload of the original has the original's length to within a few
      // seconds. Allow a little more slack only when the artist is named.
      const diff = Math.abs(t.duration / 1000 - exp);
      if (diff <= Math.max(4, exp * 0.025)) score += 30;
      else if (artistMatch && diff <= Math.max(12, exp * 0.07)) score += 8;
      else return; // a different length is a different recording
    } else if (!artistMatch || t.duration < 60000) {
      return; // nothing to check the length against: insist on the artist
    }
    if (artistMatch) score += 15;
    // Extra words beyond "artist + song" hint at a variant; prefer clean titles.
    const artistWords = mainArtist ? mainArtist.split(' ') : [];
    const extra = titleWords.filter((w) => w && !coreTokens.includes(w) && !artistWords.includes(w)).length;
    score -= Math.min(extra, 8);
    ranked.push({ t, score });
  });
  return ranked.sort((a, b) => b.score - a.score).map((x) => x.t);
}

// When no original recording exists on SoundCloud, the web build still plays
// something rather than failing: the closest version of the same song. Same
// title first, then the least-altered kind of version, closest in length.
const SC_KIND_PENALTY = [
  [/\b(mashup|mash[\s-]?up|medley)\b|\s(?:x|vs\.?)\s|\s\/\s/i, 40],
  [/\b(instrumental|karaoke|8d|1[\s-]?hour|loop)\b/i, 30],
  [/\b(nightcore|slowed|sped[\s-]?up|reverb|bass[\s-]?boosted)\b/i, 22],
  [/\b(remix|rmx|remake|rework|reprise|bootleg|flip|vip|edit|trance mix|dj mix)\b/i, 16],
  [/\b(cover|covered|tribute|acoustic|piano|guitar)\b/i, 10],
  [/\b(live|extended)\b/i, 6]
];

function rankSoundCloudFallbackHits(col, meta) {
  const coreTokens = meta.core.split(' ').filter(Boolean);
  const mainArtist = meta.mainArtist;
  const exp = Number(meta.expectedSec) || 0;
  const ranked = [];
  col.forEach((t, i) => {
    if (!t || t.policy === 'SNIP' || t.snipped || !(t.duration > 60000)) return;
    const name = `${t.title || ''} ${(t.user && t.user.username) || ''}`;
    const titleWords = scNormalize(t.title).split(' ');
    const shared = coreTokens.filter((w) => titleWords.includes(w)).length;
    if (coreTokens.length && shared === 0) return; // not the same song at all
    let score = (shared / Math.max(1, coreTokens.length)) * 100 - i * 0.5;
    for (const [re, penalty] of SC_KIND_PENALTY) if (re.test(name)) score -= penalty;
    if (mainArtist && scNormalize(name).includes(mainArtist)) score += 15;
    if (exp > 0) score -= Math.min(Math.abs(t.duration / 1000 - exp) / 4, 40);
    ranked.push({ t, score });
  });
  return ranked.sort((a, b) => b.score - a.score).map((x) => x.t);
}

// Stream URL -> note for the player, for URLs that are a stand-in version.
const scFallbackNotes = new Map();
function rememberFallbackNote(url, note, scId = '') {
  scFallbackNotes.set(url, { note, scId: String(scId || '') });
  while (scFallbackNotes.size > 500) scFallbackNotes.delete(scFallbackNotes.keys().next().value);
}

async function scSearchTracks(query, cid, limit = 15) {
  const sr = await fetch(`https://api-v2.soundcloud.com/search/tracks?q=${encodeURIComponent(query)}&limit=${limit}&client_id=${cid}`, { headers: { 'User-Agent': 'Mozilla/5.0' } });
  if (sr.status === 401 || sr.status === 403) return { authFailed: true, col: [] };
  if (!sr.ok) return { col: [] };
  const sj = await sr.json();
  return { col: (sj && Array.isArray(sj.collection)) ? sj.collection : [] };
}

// meta: { title, artist, expectedSec } of the track being stood in for.
async function fetchDirectSoundCloudStreamServer(scUrlOrId, queryFallback, meta = {}) {
  if (typeof meta === 'number') meta = { expectedSec: meta };
  let cid = await refreshSoundCloudClientId(false);
  const norm = normalizeSoundCloudUrl(scUrlOrId || '');
  const idMatch = String(norm).match(/(?:tracks\/|^)(\d{6,})/i);
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      if (idMatch && idMatch[1]) {
        const r = await fetch(`https://api-v2.soundcloud.com/tracks/${idMatch[1]}?client_id=${cid}`, { headers: { 'User-Agent': 'Mozilla/5.0' } });
        if (r.status === 401 || r.status === 403) { cid = await refreshServerScClientId(); continue; }
        if (r.ok) {
          const tObj = await r.json();
          const u = await resolveScTranscodingServer(tObj, cid);
          if (u && !u.includes('/preview/') && !u.includes('cf-preview-media')) return u;
        }
      }
      if (queryFallback) {
        // Without separate title/artist, read them from "Artist - Title".
        let title = meta.title || '';
        let artist = meta.artist || '';
        if (!title) {
          const m = String(queryFallback).split(/\s[-–—]\s/);
          title = m.length > 1 ? m.slice(1).join(' - ') : queryFallback;
          artist = artist || (m.length > 1 ? m[0] : '');
        }
        const info = {
          core: scCoreTitle(title, artist),
          mainArtist: scMainArtist(artist),
          expectedSec: meta.expectedSec,
          query: `${title} ${queryFallback}`
        };
        // The full "Artist & Artist - Title" query often returns only the
        // official 30s preview; looser queries find full uploads.
        const queries = [...new Set([queryFallback, `${info.core} ${info.mainArtist}`.trim(), info.core].filter(Boolean))];
        const seen = new Set();
        const pool = [];
        let authFailed = false;
        for (const q of queries) {
          const { col, authFailed: af } = await scSearchTracks(q, cid);
          if (af) { authFailed = true; break; }
          for (const t of col) if (t && !seen.has(t.id)) { seen.add(t.id); pool.push(t); }
          if (rankSoundCloudSearchHits(pool, info).length >= 2) break;
        }
        if (authFailed) { cid = await refreshServerScClientId(); continue; }
        // The best match may only exist as a DRM stream; try the next ones.
        for (const pick of rankSoundCloudSearchHits(pool, info).slice(0, 4)) {
          const u = await resolveScTranscodingServer(pick, cid);
          if (u && !u.includes('/preview/') && !u.includes('cf-preview-media')) return u;
        }
        // The desktop app plays the original recording or nothing: a "closest
        // version" or a 30-second preview made an imported song play a
        // different song (or a cover) under its title. The web build, which
        // cannot reach YouTube, keeps its stand-ins.
        const originalOnly = meta.originalOnly !== undefined ? !!meta.originalOnly : !WEB_MODE;
        if (originalOnly) break;
        // No original: play the closest version and tell the listener.
        for (const pick of rankSoundCloudFallbackHits(pool, info).slice(0, 4)) {
          const u = await resolveScTranscodingServer(pick, cid);
          if (u && !u.includes('/preview/') && !u.includes('cf-preview-media')) {
            rememberFallbackNote(u, 'Original unavailable \u2014 playing the closest version', pick.id);
            return u;
          }
        }
        // Nothing full-length at all: the official 30s preview is still the
        // original recording, so play that rather than fail.
        const official = pool.find((t) => t && (t.policy === 'SNIP' || t.snipped)
          && scNormalize(t.title).includes(info.core)
          && (!info.mainArtist || scNormalize((t.user && t.user.username) || '').includes(info.mainArtist)));
        if (official) {
          const u = await resolveScTranscodingServer(official, cid, true);
          if (u) {
            rememberFallbackNote(u, 'Only a 30-second preview is available', official.id);
            return u;
          }
        }
        // SoundCloud shows some regions (e.g. Vercel's US servers) only a DRM
        // copy of the official track, with no preview. The store previews on
        // iTunes and Deezer work everywhere.
        const storePreview = await fetchStorePreview(info);
        if (storePreview) {
          rememberFallbackNote(storePreview, 'Only a 30-second preview is available');
          return storePreview;
        }
      }
      break;
    } catch (_) {}
  }
  return null;
}

// Every playable SoundCloud upload of a song, best first: the original
// recording(s) before other versions. Powers both the automatic choice and
// the "other versions" picker in the web app.
async function collectScVersions(title, artist, expectedSec) {
  const info = {
    core: scCoreTitle(title, artist),
    mainArtist: scMainArtist(artist),
    expectedSec: Number(expectedSec) || 0,
    query: `${title || ''} ${artist || ''}`
  };
  if (!info.core) return [];
  const cid = await refreshSoundCloudClientId(false);
  const queries = [...new Set([
    `${artist || ''} - ${title || ''}`.trim(),
    `${info.core} ${info.mainArtist}`.trim(),
    info.core
  ].filter(Boolean))];
  // In parallel, but merged in query order so the ranking tie-breaker still
  // follows SoundCloud's own relevance for the most specific query.
  const results = await Promise.all(queries.map((q) => scSearchTracks(q, cid).catch(() => ({ col: [] }))));
  const seen = new Set();
  const pool = [];
  for (const { col } of results) {
    for (const t of col) if (t && !seen.has(t.id)) { seen.add(t.id); pool.push(t); }
  }
  const originals = rankSoundCloudSearchHits(pool, info);
  const originalIds = new Set(originals.map((t) => t.id));
  const others = rankSoundCloudFallbackHits(pool, info).filter((t) => !originalIds.has(t.id));
  const ranked = originals.concat(others).slice(0, 14);

  // Only offer versions that really play from here: in some regions
  // SoundCloud serves a DRM-only copy, which would fail after the tap.
  const checked = await Promise.all(ranked.map(async (t) => {
    try {
      const u = await resolveScTranscodingServer(t, cid, true);
      return u ? t : null;
    } catch (e) {
      return null;
    }
  }));

  return checked.filter(Boolean).map((t) => ({
    scId: String(t.id),
    title: String(t.title || '').slice(0, 120),
    uploader: String((t.user && t.user.username) || '').slice(0, 60),
    duration: Math.round((t.duration || 0) / 1000),
    original: originalIds.has(t.id)
  }));
}

// Official 30s preview from iTunes, then Deezer, for the same song and artist.
async function fetchStorePreview(info) {
  if (!info || !info.core) return null;
  const term = `${info.mainArtist} ${info.core}`.trim();
  const sameSong = (title, artist) => {
    const t = scNormalize(title);
    const a = scNormalize(artist);
    return t.includes(info.core) && (!info.mainArtist || a.includes(info.mainArtist)) && !SC_EDIT_RE.test(title || '');
  };
  try {
    const r = await fetch(`https://itunes.apple.com/search?term=${encodeURIComponent(term)}&entity=song&limit=10`, { signal: AbortSignal.timeout(6000) });
    if (r.ok) {
      const j = await r.json();
      const hit = (j.results || []).find((x) => x.previewUrl && sameSong(x.trackName, x.artistName));
      if (hit) return hit.previewUrl;
    }
  } catch (_) {}
  try {
    const r = await fetch(`https://api.deezer.com/search?q=${encodeURIComponent(term)}&limit=10`, { signal: AbortSignal.timeout(6000) });
    if (r.ok) {
      const j = await r.json();
      const hit = (j.data || []).find((x) => x.preview && sameSong(x.title, x.artist && x.artist.name));
      if (hit) return hit.preview;
    }
  } catch (_) {}
  return null;
}

async function searchSoundcloud(query, limit = 14) {
  const cacheKey = `sc:${limit}:${String(query || '').trim().toLowerCase()}`;
  if (searchCache.has(cacheKey)) {
    return searchCache.get(cacheKey);
  }

  const searchPromise = (async () => {
    const args = [
      `scsearch${limit}:${query}`,
      '--dump-single-json',
      '--flat-playlist',
      '--skip-download',
      '--no-warnings',
      '--no-check-certificates'
    ];
    try {
      const raw = await executeYtDlp(args, 18000);
      const data = JSON.parse(raw);
      const entries = (data.entries || []).map((item) => {
        let thumbnail = '';
        if (item.thumbnails && item.thumbnails.length > 0) {
          thumbnail = item.thumbnails[item.thumbnails.length - 1].url;
        } else if (item.thumbnail) {
          thumbnail = item.thumbnail;
        }

        const cleanTitle = (item.title || 'untitled');
        const cleanArtist = (item.uploader || item.channel || item.artist || 'unknown artist');
        const trackUrl = normalizeSoundCloudUrl(item.webpage_url || item.url || '');

        return {
          id: String(item.id || Math.random().toString(36).substring(2)),
          title: cleanTitle,
          artist: cleanArtist,
          duration: item.duration || 0,
          thumbnail: thumbnail,
          url: trackUrl,
          platform: 'soundcloud'
        };
      });

      if (entries.length > 0) {
        searchCache.set(cacheKey, entries);
        setTimeout(() => { searchCache.delete(cacheKey); }, 300000);
      } else if (searchCache.get(cacheKey) === searchPromise) {
        searchCache.delete(cacheKey);
      }
      return entries;
    } catch (err) {
      if (searchCache.get(cacheKey) === searchPromise) {
        searchCache.delete(cacheKey);
      }
      return [];
    }
  })();
  searchCache.set(cacheKey, searchPromise);
  return searchPromise;
}

function buildDiscoveryQueries(profile) {
  const artists = (profile.topArtists || []).map(a => typeof a === 'string' ? a : a.name).filter(Boolean);
  const shuffled = [...artists].sort(() => Math.random() - 0.5);
  const queries = [];

  if (shuffled.length > 0) {
    queries.push(shuffled[0]);
    if (shuffled.length > 1) {
      queries.push(shuffled[1]);
    }
  }

  if (profile.dominantScript === 'Cyrillic' && shuffled.length > 0) {
    queries.push(`${shuffled[0]} похожие песни`);
  }

  if (queries.length === 0) {
    queries.push('synthwave chill', 'indie electronic');
  }

  return queries;
}

function scoreDiscoveryCandidate(track, profile, heardKeys, heardIds) {
  const normalized = normalizeTrack(track);
  if (!normalized) return null;
  const key = getTrackNormalizedKey(normalized.artist, normalized.title);
  if (!normalized.url || !normalized.id) return null;

  if (heardIds.has(normalized.id) || (key && heardKeys.has(key))) return null;
  if (recentlyRecommendedTrackIds.has(normalized.id) || (key && recentlyRecommendedKeys.has(key))) return null;
  if (isSpamOrUnofficial(normalized.title, normalized.duration, normalized.artist)) return null;

  let score = 1.0;

  if (/-\s*topic$/i.test(normalized.artist || '')) {
    score += 1.5;
  }

  if (/^.+?\s+-\s+.+$/.test(normalized.title || '')) {
    score += 1.0;
  }

  const candArtist = normalizeArtistName(normalized.artist);
  const artistNames = (profile.topArtists || []).map(a => typeof a === 'string' ? a : a.name);
  if (artistNames.some(a => candArtist.includes(a) || a.includes(candArtist))) {
    score += 3.0;
  }

  const isCyrillic = /[\u0400-\u04FF]/.test(normalized.title);
  if (profile.dominantScript === 'Cyrillic' && isCyrillic) {
    score += 2.0;
  } else if (profile.dominantScript !== 'Cyrillic' && !isCyrillic) {
    score += 1.0;
  }

  if (normalized.duration > 0 && profile.typicalDuration > 0) {
    const delta = Math.abs(normalized.duration - profile.typicalDuration);
    score += Math.max(0, 2.0 - (delta / 60));
  }

  score += Math.random() * 1.5;

  return {
    ...normalized,
    score
  };
}

async function httpGetJson(url, timeoutMs = 6000) {
  return new Promise((resolve) => {
    try {
      const parsed = new URL(url);
      const mod = parsed.protocol === 'http:' ? http : https;
      const req = mod.get(url, { family: 4, headers: { 'User-Agent': 'Moodex' }, timeout: timeoutMs }, (res) => {
        if (res.statusCode < 200 || res.statusCode >= 300) {
          res.resume();
          return resolve(null);
        }
        let data = '';
        let bytesRead = 0;
        res.on('data', chunk => {
          bytesRead += chunk.length;
          if (bytesRead > 1024 * 1024) {
            res.destroy();
            return resolve(null);
          }
          data += chunk;
        });
        res.on('end', () => {
          try {
            resolve(JSON.parse(data));
          } catch (_) {
            resolve(null);
          }
        });
      });
      req.on('timeout', () => {
        req.destroy();
        resolve(null);
      });
      req.on('error', () => {
        resolve(null);
      });
    } catch (_) {
      resolve(null);
    }
  });
}

const dzArtistIdCache = capCache(new Map(), 200);

async function dzArtistId(name) {
  if (!name || typeof name !== 'string') return null;
  const clean = normalizeArtistName(name);
  if (!clean) return null;
  const cached = dzArtistIdCache.get(clean);
  if (cached && Date.now() < cached.expires) {
    return cached.id;
  }
  if (cached?.promise) {
    return cached.promise;
  }

  const lookupPromise = (async () => {
    try {
      const url = `https://api.deezer.com/search/artist?q=${encodeURIComponent(name.trim())}&limit=1`;
      const data = await httpGetJson(url, 6000);
      const id = data?.data?.[0]?.id ? String(data.data[0].id) : null;
      dzArtistIdCache.set(clean, { id, expires: Date.now() + 24 * 3600 * 1000 });
      return id;
    } catch (_) {
      if (dzArtistIdCache.get(clean)?.promise === lookupPromise) {
        dzArtistIdCache.delete(clean);
      }
      return null;
    }
  })();
  dzArtistIdCache.set(clean, { promise: lookupPromise, expires: 0 });
  return lookupPromise;
}

async function dzRelatedTracks(artist) {
  try {
    const id = await dzArtistId(artist);
    if (!id) return [];
    const relUrl = `https://api.deezer.com/artist/${encodeURIComponent(id)}/related?limit=25`;
    const relData = await httpGetJson(relUrl, 6000);
    const relatedList = (relData?.data || []).slice().sort(() => Math.random() - 0.5).slice(0, 6);
    if (relatedList.length === 0) return [];

    const tracksNested = await Promise.all(relatedList.map(async (relArtist, relatedIndex) => {
      try {
        if (!relArtist?.id) return [];
        const topUrl = `https://api.deezer.com/artist/${encodeURIComponent(relArtist.id)}/top?limit=15`;
        const topData = await httpGetJson(topUrl, 6000);
        const topTracks = (topData?.data || []).slice().sort(() => Math.random() - 0.5).slice(0, 4);
        const match = 1 - (relatedIndex / 12) * 0.6;
        return topTracks.map(item => ({
          artist: item.artist?.name || relArtist.name || 'unknown artist',
          title: item.title || 'untitled',
          match,
          source: 'deezer'
        }));
      } catch (_) {
        return [];
      }
    }));
    return tracksNested.flat();
  } catch (_) {
    return [];
  }
}

async function dzRadioTracks(artist) {
  try {
    const id = await dzArtistId(artist);
    if (!id) return [];
    const radUrl = `https://api.deezer.com/artist/${encodeURIComponent(id)}/radio?limit=40`;
    const radData = await httpGetJson(radUrl, 6000);
    const items = (radData?.data || []).slice().sort(() => Math.random() - 0.5).slice(0, 25);
    return items.map(item => ({
      artist: item.artist?.name || 'unknown artist',
      title: item.title || 'untitled',
      match: 0.7,
      source: 'deezer'
    }));
  } catch (_) {
    return [];
  }
}

const ytMixCache = capCache(new Map(), 40);

async function ytMixTracks(seed) {
  if (!seed || seed.platform !== 'youtube') return [];
  let id = cleanTrackId(seed.id || '');
  if (id.length > 11 && (id.startsWith('yt_') || id.startsWith('youtube_'))) {
    id = id.replace(/^(yt_|youtube_)/, '');
  }
  if (!/^[A-Za-z0-9_-]{11}$/.test(id)) return [];

  const cached = ytMixCache.get(id);
  if (cached && Date.now() < cached.expires) {
    return cached.tracks;
  }
  if (cached?.promise) {
    return cached.promise;
  }

  const lookupPromise = (async () => {
    try {
      const args = [
        '--flat-playlist',
        '--dump-single-json',
        '--no-warnings',
        '--no-check-certificates',
        '--playlist-end',
        '25',
        '--extractor-args',
        'youtube:player_client=android',
        `https://www.youtube.com/watch?v=${id}&list=RD${id}`
      ];
      const raw = await executeYtDlp(args, 25000);
      const data = JSON.parse(raw);
      const entries = Array.isArray(data?.entries) ? data.entries : [];
      const results = [];

      entries.forEach((entry, index) => {
        if (!entry || !entry.id || entry.id === id) return;
        const duration = Number(entry.duration) || 0;
        if (duration > 480) return;
        const artist = stripYoutubeTopic(entry.uploader || entry.channel || 'unknown artist');
        const title = entry.title || 'untitled';
        if (isSpamOrUnofficial(title, duration, artist)) return;

        let thumbnail = '';
        if (Array.isArray(entry.thumbnails) && entry.thumbnails.length > 0) {
          thumbnail = entry.thumbnails[entry.thumbnails.length - 1].url || '';
        } else if (entry.thumbnail) {
          thumbnail = entry.thumbnail;
        }

        results.push({
          id: entry.id,
          title,
          artist,
          duration,
          thumbnail,
          url: `https://www.youtube.com/watch?v=${entry.id}`,
          platform: 'youtube',
          isCached: false,
          match: 1 - (index / 25) * 0.5,
          source: 'ytmix',
          playable: true
        });
      });

      ytMixCache.set(id, { expires: Date.now() + 30 * 60 * 1000, tracks: results });
      return results;
    } catch (_) {
      if (ytMixCache.get(id)?.promise === lookupPromise) {
        ytMixCache.delete(id);
      }
      return [];
    }
  })();
  ytMixCache.set(id, { expires: 0, promise: lookupPromise });
  return lookupPromise;
}

async function gatherCandidates(seeds) {
  const seedList = (Array.isArray(seeds) ? seeds : []).slice(0, 4);
  const perSeed = await Promise.all(seedList.map(async (seed) => {
    const weight = Number(seed?.weight) || 1;
    const [ytmix, dzRel, dzRad] = await Promise.all([
      ytMixTracks(seed).catch(() => []),
      dzRelatedTracks(seed?.artist).catch(() => []),
      dzRadioTracks(seed?.artist).catch(() => [])
    ]);
    const list = [];
    (ytmix || []).forEach(t => {
      list.push({ ...t, match: (Number(t.match) || 0.7) * 1.3, seedWeight: weight });
    });
    (dzRel || []).forEach(t => {
      list.push({ ...t, seedWeight: weight });
    });
    (dzRad || []).forEach(t => {
      list.push({ ...t, seedWeight: weight });
    });
    return list;
  }));
  return perSeed.flat();
}

function rankCandidates(cands, profile, heardKeys, avoid, limit = 10) {
  const avoidKeys = avoid?.keys instanceof Set ? avoid.keys : new Set();
  const avoidArtists = avoid?.artists instanceof Set ? avoid.artists : new Set();
  const heardKeySet = heardKeys instanceof Set ? heardKeys : new Set();

  const grouped = new Map();
  for (const c of (cands || [])) {
    if (c && (c.platform === 'youtube' || c.source === 'ytmix' || !c.platform)) {
      c.artist = stripYoutubeTopic(c.artist);
    }
    const artist = c.artist || '';
    const title = c.title || '';
    const key = getTrackNormalizedKey(artist, title);
    if (!key) continue;
    if (heardKeySet.has(key)) continue;
    if (recentlyRecommendedKeys && recentlyRecommendedKeys.has(key)) continue;
    if (avoidKeys.has(key)) continue;

    const normArtist = normalizeArtistName(artist);
    if (avoidArtists.has(normArtist)) continue;

    const weight = Number(c.seedWeight) || 1;
    const match = Number(c.match) || 0.5;
    const scoreVal = match * weight;

    if (!grouped.has(key)) {
      grouped.set(key, {
        key,
        title,
        artist,
        normArtist,
        scoreSum: scoreVal,
        sources: new Set([c.source]),
        bestCand: c
      });
    } else {
      const g = grouped.get(key);
      g.scoreSum += scoreVal;
      g.sources.add(c.source);
      if (c.playable && !g.bestCand.playable) {
        g.bestCand = c;
      }
    }
  }

  const topArtistNames = new Set(
    (profile?.topArtists || [])
      .map(a => typeof a === 'string' ? a : a?.name)
      .filter(Boolean)
      .map(normalizeArtistName)
  );
  const isCyrillicProfile = profile?.dominantScript === 'Cyrillic';

  const scoredList = [];
  for (const entry of grouped.values()) {
    let score = entry.scoreSum;
    const isTop = topArtistNames.has(entry.normArtist) || Array.from(topArtistNames).some(a => entry.normArtist.includes(a) || a.includes(entry.normArtist));
    score += isTop ? -0.4 : 0.6;
    if (isCyrillicProfile && /[\u0400-\u04FF]/.test(entry.title)) {
      score += 0.3;
    }
    score += Math.random() * 0.15;

    scoredList.push({
      ...entry.bestCand,
      key: entry.key,
      normArtist: entry.normArtist,
      isTop,
      rankScore: score
    });
  }

  scoredList.sort((a, b) => b.rankScore - a.rankScore);

  const targetCount = (limit || 10) * 2;
  const maxTopCount = Math.max(1, Math.floor(targetCount * 0.3));
  const artistCounts = {};
  let topCount = 0;
  const result = [];

  for (const item of scoredList) {
    const aCount = artistCounts[item.normArtist] || 0;
    if (aCount >= 2) continue;
    if (item.isTop && topCount >= maxTopCount) continue;

    artistCounts[item.normArtist] = aCount + 1;
    if (item.isTop) topCount++;
    result.push(item);
    if (result.length >= targetCount) break;
  }

  return result;
}

const resolvedCache = new Map();

async function resolveCandidate(c) {
  if (!c) return null;
  const { match, source, seedWeight, playable, key, normArtist, isTop, rankScore, ...clean } = c;
  return {
    ...clean,
    id: clean.id || ('cand_' + Math.random().toString(36).slice(2, 10)),
    platform: clean.platform || 'youtube',
    searchQuery: `${clean.artist} - ${clean.title}`.trim()
  };
}

function pickWeightedSeeds(seeds, count = 4) {
  const pool = [...seeds];
  const picked = [];
  while (picked.length < count && pool.length > 0) {
    const totalWeight = pool.reduce((acc, s) => acc + (Number(s.weight) || 1), 0);
    let r = Math.random() * totalWeight;
    let selectedIdx = 0;
    for (let i = 0; i < pool.length; i++) {
      r -= (Number(pool[i].weight) || 1);
      if (r <= 0) {
        selectedIdx = i;
        break;
      }
    }
    picked.push(pool[selectedIdx]);
    pool.splice(selectedIdx, 1);
  }
  return picked;
}

async function recommendVibeTracks(historyTracks, favoriteTracks, platform = 'youtube', limit = 10, clientProfile = null, extra = {}) {
  const normalizedHistory = (historyTracks || []).map(normalizeTrack).filter(Boolean);
  const normalizedFavorites = (favoriteTracks || []).map(normalizeTrack).filter(Boolean);
  const totalUserTracks = normalizedFavorites.length + normalizedHistory.length;
  const hasExtraSeeds = Array.isArray(extra?.seeds) && extra.seeds.length > 0;

  const heardIds = new Set();
  const heardKeys = new Set();
  [...normalizedHistory, ...normalizedFavorites].forEach(track => {
    if (track.id) heardIds.add(track.id);
    const key = getTrackNormalizedKey(track.artist, track.title);
    if (key) heardKeys.add(key);
  });

  const artistCounts = {};
  let cyrillicCount = 0;
  const durations = [];

  [...normalizedFavorites, ...normalizedHistory].forEach(t => {
    if (t.artist && t.artist.trim()) {
      const a = normalizeArtistName(t.artist);
      artistCounts[a] = (artistCounts[a] || 0) + 1;
    }
    if (t.title && /[\u0400-\u04FF]/.test(t.title)) cyrillicCount++;
    if (t.duration > 0) durations.push(t.duration);
  });

  const sortedArtists = Object.entries(artistCounts)
    .sort((a, b) => b[1] - a[1])
    .map(e => e[0]);

  const profile = {
    topArtists: (clientProfile?.topArtists && clientProfile.topArtists.length > 0) ? clientProfile.topArtists : sortedArtists.slice(0, 5),
    dominantScript: clientProfile?.dominantScript || (cyrillicCount > (normalizedFavorites.length + normalizedHistory.length) * 0.35 ? 'Cyrillic' : 'Latin'),
    typicalDuration: clientProfile?.avgDuration || (durations.length > 0 ? Math.round(durations.reduce((a, b) => a + b, 0) / durations.length) : 210),
    trackCount: totalUserTracks
  };

  if (totalUserTracks < 5 && !hasExtraSeeds) {
    return {
      profile,
      tracks: []
    };
  }

  let candidateSeeds = [];
  if (hasExtraSeeds) {
    candidateSeeds = extra.seeds.map(s => ({
      artist: s.artist || '',
      title: s.title || '',
      id: s.id || '',
      platform: s.platform || 'youtube',
      weight: Number(s.weight) || 1
    }));
  } else {
    const seedMap = new Map();
    normalizedFavorites.forEach(t => {
      const k = getTrackNormalizedKey(t.artist, t.title);
      if (k && !seedMap.has(k)) {
        seedMap.set(k, { artist: t.artist, title: t.title, id: t.id, platform: t.platform || 'youtube', weight: 3 });
      }
    });
    normalizedHistory.forEach(t => {
      const k = getTrackNormalizedKey(t.artist, t.title);
      if (k && !seedMap.has(k)) {
        seedMap.set(k, { artist: t.artist, title: t.title, id: t.id, platform: t.platform || 'youtube', weight: 1 });
      }
    });
    candidateSeeds = Array.from(seedMap.values()).slice(0, 8);
  }

  const chosenSeeds = pickWeightedSeeds(candidateSeeds, 4);

  const avoidKeys = new Set(Array.isArray(extra?.avoid?.keys) ? extra.avoid.keys : []);
  const avoidArtists = new Set(
    (Array.isArray(extra?.avoid?.artists) ? extra.avoid.artists : [])
      .map(normalizeArtistName)
      .filter(Boolean)
  );
  const avoid = { keys: avoidKeys, artists: avoidArtists };
  avoid.keys.length = (extra?.avoid?.keys && typeof extra.avoid.keys.length === 'number') ? extra.avoid.keys.length : avoidKeys.size;
  avoid.artists.length = (extra?.avoid?.artists && typeof extra.avoid.artists.length === 'number') ? extra.avoid.artists.length : avoidArtists.size;
  const avoidHash = `${avoid.keys.length}:${avoid.artists.length}`;

  const sortedSeedKeys = chosenSeeds.map(s => getTrackNormalizedKey(s.artist, s.title) || s.id).sort().join('|');
  const cacheKey = sortedSeedKeys ? `${sortedSeedKeys}#avoid:${avoidHash}` : '';
  if (!extra?.refresh && cacheKey && vibeCache.has(cacheKey)) {
    const cached = vibeCache.get(cacheKey);
    if (cached && Date.now() < cached.expires) {
      const filtered = (cached.tracks || []).filter(t => {
        const k = getTrackNormalizedKey(t.artist, t.title);
        return !recentlyRecommendedTrackIds.has(t.id) && (!k || !recentlyRecommendedKeys.has(k));
      });
      if (filtered.length >= limit) {
        return { profile, tracks: filtered.slice(0, limit) };
      }
    }
  }

  let finalTracks = [];
  try {
    const cands = await gatherCandidates(chosenSeeds);
    (cands || []).forEach(c => {
      if (c && (c.platform === 'youtube' || c.source === 'ytmix' || !c.platform)) {
        c.artist = stripYoutubeTopic(c.artist);
      }
    });
    const ranked = rankCandidates(cands, profile, heardKeys, avoid, limit);
    let rIdx = 0;
    const resolveWorker = async () => {
      while (rIdx < ranked.length && finalTracks.length < limit) {
        const c = ranked[rIdx++];
        try {
          const track = await resolveCandidate(c);
          if (track && !finalTracks.some(t => t.id === track.id)) {
            const k = getTrackNormalizedKey(track.artist, track.title);
            if (!heardIds.has(track.id) && (!k || !heardKeys.has(k)) &&
                !recentlyRecommendedTrackIds.has(track.id) && (!k || !recentlyRecommendedKeys.has(k))) {
              if (finalTracks.length < limit) {
                finalTracks.push(track);
              }
            }
          }
        } catch (_) {}
      }
    };
    const concurrency = Math.min(4, ranked.length);
    if (concurrency > 0) {
      await Promise.all(Array.from({ length: concurrency }, () => resolveWorker()));
    }
  } catch (_) {}

  if (finalTracks.length > 0) {
    finalTracks.forEach(track => {
      recentlyRecommendedTrackIds.add(track.id);
      const nKey = getTrackNormalizedKey(track.artist, track.title);
      if (nKey) recentlyRecommendedKeys.add(nKey);
      if (recentlyRecommendedTrackIds.size > 100) {
        const first = recentlyRecommendedTrackIds.values().next().value;
        recentlyRecommendedTrackIds.delete(first);
      }
      if (recentlyRecommendedKeys.size > 100) {
        const firstK = recentlyRecommendedKeys.values().next().value;
        recentlyRecommendedKeys.delete(firstK);
      }
    });

    if (cacheKey) {
      vibeCache.set(cacheKey, {
        expires: Date.now() + 20 * 60 * 1000,
        tracks: finalTracks
      });
    }

    return {
      profile,
      tracks: finalTracks
    };
  }

  const queries = [];
  if (profile.topArtists && profile.topArtists.length > 0) {
    queries.push(...buildDiscoveryQueries(profile));
  }
  if (queries.length === 0) {
    queries.push('Top Hits 2025', 'Trending Music', 'Pop Hits');
  }

  const resultsArr = await Promise.all(queries.slice(0, 3).map(q => searchYtmTracks(q, 16)));
  const candidateMap = new Map();
  const allFound = [];

  for (const results of resultsArr) {
    if (Array.isArray(results)) {
      for (const track of results) {
        allFound.push(track);
        const scored = scoreDiscoveryCandidate(track, profile, heardKeys, heardIds);
        if (scored) {
          if (!candidateMap.has(scored.id) || candidateMap.get(scored.id).score < scored.score) {
            candidateMap.set(scored.id, scored);
          }
        }
      }
    }
  }

  if (candidateMap.size < limit) {
    for (const track of allFound) {
      if (!candidateMap.has(track.id)) {
        candidateMap.set(track.id, { ...track, score: 50 });
      }
      if (candidateMap.size >= limit * 2) break;
    }
  }

  let ranked = Array.from(candidateMap.values()).sort((a, b) => b.score - a.score);

  const unshown = ranked.filter(t => !recentlyRecommendedTrackIds.has(t.id));
  if (unshown.length >= limit) {
    ranked = unshown;
  }

  const artistTrackCount = {};
  const fallbackTracks = [];
  for (const track of ranked) {
    const a = normalizeArtistName(track.artist);
    if ((artistTrackCount[a] || 0) < 3) {
      artistTrackCount[a] = (artistTrackCount[a] || 0) + 1;
      fallbackTracks.push(track);
      recentlyRecommendedTrackIds.add(track.id);
      const nKey = getTrackNormalizedKey(track.artist, track.title);
      if (nKey) recentlyRecommendedKeys.add(nKey);
      if (recentlyRecommendedTrackIds.size > 100) {
        const first = recentlyRecommendedTrackIds.values().next().value;
        recentlyRecommendedTrackIds.delete(first);
      }
      if (recentlyRecommendedKeys.size > 100) {
        const firstK = recentlyRecommendedKeys.values().next().value;
        recentlyRecommendedKeys.delete(firstK);
      }
      if (fallbackTracks.length >= limit) break;
    }
  }

  if (fallbackTracks.length < limit) {
    for (const track of allFound) {
      if (!fallbackTracks.some(t => t.id === track.id)) {
        fallbackTracks.push(track);
        if (fallbackTracks.length >= limit) break;
      }
    }
  }

  return {
    profile,
    tracks: fallbackTracks
  };
}

function isTextExplicit(text) {
  if (!text) return false;
  return /\bexplicit\b|\[e\]|\(e\)|\[explicit\]|\(explicit\)|\b18\+\b|\[18\+\]|\(18\+\)|\b\+18\b|\[\+18\]|\(\+18\)|\buncensored\b|\[uncensored\]|\(uncensored\)|\bdirty\b|\[dirty\]|\(dirty\)|без\s+цензуры|нецензурн|\bмат\b/i.test(text) || (typeof isLyricsExplicit === 'function' && isLyricsExplicit(text));
}

function directYoutubeSearch(query, isMusic = false, limit = 40) {
  const filterSpam = !!isMusic;
  return new Promise((resolve) => {
    const bodyPayload = JSON.stringify({
      context: { client: { clientName: 'WEB', clientVersion: '2.20250101.00.00', hl: 'en', gl: 'US' } },
      query
    });

    const req = https.request({
      hostname: 'www.youtube.com',
      path: '/youtubei/v1/search?prettyPrint=false',
      method: 'POST',
      agent: keepAliveHttpsAgent,
      family: 4,
      timeout: 5000,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(bodyPayload),
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
      }
    }, (res) => {
      let raw = '';
      const dec = new StringDecoder('utf8');
      res.on('data', chunk => { raw += dec.write(chunk); });
      res.on('end', async () => {
        try {
          const json = JSON.parse(raw);
          const contents = json.contents?.twoColumnSearchResultsRenderer?.primaryContents?.sectionListRenderer?.contents ||
                           json.contents?.sectionListRenderer?.contents || [];
          const tracks = [];

          searchLoop:
          for (const section of contents) {
            const items = section.itemSectionRenderer?.contents || [];
            for (const item of items) {
              if (tracks.length >= limit) break searchLoop;
              const v = item.videoRenderer;
              if (v && v.videoId) {
                const vidId = v.videoId;
                const title = (v.title?.runs?.[0]?.text || 'untitled');
                if (!item.uploader && !item.channel && !item.artist && v.ownerText?.runs?.[0]?.text) {
                  item.artist = v.ownerText.runs[0].text;
                }
                const artist = stripYoutubeTopic(item.uploader || item.channel || item.artist || 'Unknown Artist');
                const durStr = v.lengthText?.simpleText || '0:00';
                const durSec = parseDurationSeconds(durStr);
                const thumbs = v.thumbnail?.thumbnails || [];
                const thumbnail = thumbs.length > 0 ? thumbs[thumbs.length - 1].url : '';

                if (filterSpam && isSpamOrUnofficial(title, durSec, artist)) {
                  continue;
                }

                const isCached = await findCachedFile(vidId);
                const isExplicit = Boolean(
                  (v.badges && v.badges.some(b => {
                    const mb = b.metadataBadgeRenderer;
                    return mb && (/explicit|18\+/i.test(mb.label || '') || /explicit/i.test(mb.style || '') || /explicit/i.test(mb.accessibilityData?.label || ''));
                  })) || isTextExplicit(title)
                );

                tracks.push({
                  id: vidId,
                  title: title,
                  artist: artist,
                  duration: durSec,
                  thumbnail: thumbnail,
                  url: `https://www.youtube.com/watch?v=${vidId}`,
                  platform: 'youtube',
                  isCached: !!isCached,
                  isExplicit: isExplicit
                });
              }
            }
          }
          resolve(tracks);
        } catch (e) {
          resolve([]);
        }
      });
    });

    req.on('error', () => resolve([]));
    req.on('timeout', () => { req.destroy(); resolve([]); });
    req.write(bodyPayload);
    req.end();
  });
}

// Is a usable yt-dlp present? Cached because resolveBinary touches the disk.
let _hasYtDlp = null;
function hasYtDlp() {
  if (_hasYtDlp === null) {
    try { _hasYtDlp = !!resolveBinary('yt-dlp'); } catch (e) { _hasYtDlp = false; }
  }
  return _hasYtDlp;
}

// On Android yt-dlp runs as a Python script on a phone CPU: a cold start
// takes a few seconds more than the desktop's packed binary.
const YTDLP_TIME_SCALE = IS_ANDROID ? 2 : 1;

function executeYtDlp(args, timeoutMs = 15000, opts = {}) {
  if (timeoutMs > 0) timeoutMs = Math.round(timeoutMs * YTDLP_TIME_SCALE);
  return new Promise((resolve, reject) => {
    const cleanEnv = Object.assign({}, process.env);
    let finalArgs = Array.isArray(args) ? [...args] : [];
    const prependFlags = [];
    if (!finalArgs.includes('--force-ipv4')) prependFlags.push('--force-ipv4');
    if (!finalArgs.includes('--geo-bypass')) prependFlags.push('--geo-bypass');
    if (prependFlags.length > 0) {
      finalArgs.unshift(...prependFlags);
    }
    const hasProxy = finalArgs.some(a => typeof a === 'string' && (a === '--proxy' || a.startsWith('--proxy=')));
    if (!hasProxy) {
      if (serverActiveProxy) {
        finalArgs.unshift('--proxy', serverActiveProxy);
      } else {
        delete cleanEnv.HTTP_PROXY;
        delete cleanEnv.HTTPS_PROXY;
        delete cleanEnv.ALL_PROXY;
        delete cleanEnv.http_proxy;
        delete cleanEnv.https_proxy;
        delete cleanEnv.all_proxy;
        finalArgs.unshift('--proxy', '');
      }
    }
    const cmd = ytDlpCommand(finalArgs);
    const YTDLP_PATH = cmd.bin;
    const proc = spawn(YTDLP_PATH, cmd.args, { windowsHide: true, env: cleanEnv });
    if (opts && typeof opts.onChild === 'function') {
      try { opts.onChild(proc); } catch (_) {}
    }
    let stdout = '';
    let stderr = '';
    const outDecoder = new StringDecoder('utf8');
    const errDecoder = new StringDecoder('utf8');
    let timer = null;

    if (timeoutMs > 0) {
      timer = setTimeout(() => {
        try { proc.kill('SIGKILL'); } catch (e) {}
        reject(new Error(`yt-dlp timed out after ${timeoutMs}ms`));
      }, timeoutMs);
    }

    proc.stdout.on('data', (d) => { stdout += outDecoder.write(d); });
    proc.stderr.on('data', (d) => { stderr += errDecoder.write(d); });

    proc.on('close', (code) => {
      if (timer) clearTimeout(timer);
      if (code === 0) {
        resolve(stdout);
      } else {
        const firstArgs = (args || []).slice(0, 3).join(' ');
        const errSnippet = String(stderr || `code ${code}`).slice(0, 300);
        try { logger.log('error', `yt-dlp failed: ${firstArgs} - ${errSnippet}`); } catch (_) {}
        reject(new Error(stderr || `yt-dlp exited with code ${code}`));
      }
    });

    proc.on('error', (err) => {
      if (timer) clearTimeout(timer);
      const firstArgs = (args || []).slice(0, 3).join(' ');
      const errSnippet = String(err && err.message ? err.message : err).slice(0, 300);
      try { logger.log('error', `yt-dlp spawn error: ${firstArgs} - ${errSnippet}`); } catch (_) {}
      reject(err);
    });
  });
}

const thumbHostFails = capCache(new Map(), 100);

// ---------------------------------------------------------------------------
// Thumbnail proxy cache
//
// Three tiers: a bounded in-memory LRU (hot), the on-disk cache in
// THUMBNAILS_DIR (warm), and the origin CDN (cold). Requests for the same key
// are coalesced so a screen full of identical covers costs one network fetch.
// ---------------------------------------------------------------------------
const THUMB_MEM_CACHE_MAX_BYTES = 20 * 1024 * 1024; // ~20 MB ceiling; the on-disk cache absorbs the rest
const THUMB_MEM_CACHE_MAX_ENTRIES = 250;
const thumbMemCache = new Map(); // key -> { buffer, type, bytes }; insertion order = LRU order
const thumbInflight = new Map(); // key -> Promise
let thumbMemCacheBytes = 0;

function thumbMemCacheGet(key) {
  const hit = thumbMemCache.get(key);
  if (!hit) return null;
  // Re-insert to mark as most-recently-used.
  thumbMemCache.delete(key);
  thumbMemCache.set(key, hit);
  return hit;
}

function thumbMemCacheSet(key, buffer, type) {
  // Don't let one oversized art blob evict the whole working set.
  if (!buffer || buffer.length > 4 * 1024 * 1024) return;
  const prev = thumbMemCache.get(key);
  if (prev) {
    thumbMemCacheBytes -= prev.bytes;
    thumbMemCache.delete(key);
  }
  const entry = { buffer, type, bytes: buffer.length };
  thumbMemCache.set(key, entry);
  thumbMemCacheBytes += entry.bytes;
  while (
    thumbMemCache.size > THUMB_MEM_CACHE_MAX_ENTRIES ||
    thumbMemCacheBytes > THUMB_MEM_CACHE_MAX_BYTES
  ) {
    const oldestKey = thumbMemCache.keys().next().value;
    if (oldestKey === undefined) break;
    const oldest = thumbMemCache.get(oldestKey);
    thumbMemCache.delete(oldestKey);
    thumbMemCacheBytes -= oldest ? oldest.bytes : 0;
  }
  if (thumbMemCacheBytes < 0) thumbMemCacheBytes = 0;
}

function thumbMemCacheClear() {
  thumbMemCache.clear();
  thumbMemCacheBytes = 0;
}

// Immutable + ETag: after the first paint the renderer either skips the request
// entirely (immutable) or revalidates with a conditional we answer as a 304.
function sendProxiedImage(req, res, buffer, type, key) {
  const etag = '"' + key + '"';
  // The renderer loads covers with crossOrigin="Anonymous" so it can sample
  // dominant colours from a canvas. Without these headers the image would fail
  // to load outright, so they are required, not cosmetic.
  const cors = {
    'Access-Control-Allow-Origin': '*',
    'Cross-Origin-Resource-Policy': 'cross-origin',
    'Timing-Allow-Origin': '*'
  };
  // On Vercel, let the CDN keep artwork so repeat views skip the function.
  if (WEB_MODE) cors['Vercel-CDN-Cache-Control'] = 'public, max-age=2592000';
  if (req.headers['if-none-match'] === etag) {
    res.writeHead(304, Object.assign({ ETag: etag, 'Cache-Control': 'public, max-age=31536000, immutable' }, cors));
    return res.end();
  }
  res.writeHead(200, Object.assign({
    'Content-Type': type || 'image/jpeg',
    'Content-Length': buffer.length,
    'Cache-Control': 'public, max-age=31536000, immutable',
    ETag: etag
  }, cors));
  if (req.method === 'HEAD') return res.end();
  return res.end(buffer);
}

async function lookupCoverArt(artist, title) {
  const key = crypto.createHash('sha1').update(`${artist}\u0000${title}`.toLowerCase()).digest('hex').slice(0, 16);
  const dest = path.join(THUMBNAILS_DIR, `cover-${key}.jpg`);
  if (fs.existsSync(dest)) return dest;
  try {
    const res = await fetch(`https://itunes.apple.com/search?term=${encodeURIComponent(`${artist} ${title}`)}&entity=song&limit=5`, { signal: AbortSignal.timeout(8000) });
    if (!res.ok) return null;
    const data = await res.json();
    const item = (data.results || [])[0];
    if (!item || !item.artworkUrl100) return null;
    const art = await fetch(item.artworkUrl100.replace('100x100', '600x600'), { signal: AbortSignal.timeout(8000) });
    if (!art.ok) return null;
    const buf = Buffer.from(await art.arrayBuffer());
    if (buf.length < 500) return null;
    await fs.promises.writeFile(dest, buf);
    return dest;
  } catch (e) {
    return null;
  }
}

async function fetchTrackCoverUrl(artist, title) {
  if (!artist && !title) return '';
  const term = `${artist || ''} ${title || ''}`.trim();
  try {
    const res = await fetch(`https://itunes.apple.com/search?term=${encodeURIComponent(term)}&entity=song&limit=1`, { signal: AbortSignal.timeout(6000) });
    if (res.ok) {
      const data = await res.json();
      const item = data?.results?.[0];
      if (item?.artworkUrl100) {
        return item.artworkUrl100.replace('100x100', '600x600');
      }
    }
  } catch (_) {}
  try {
    const dzRes = await fetch(`https://api.deezer.com/search?q=${encodeURIComponent(term)}&limit=1`, { signal: AbortSignal.timeout(6000) });
    if (dzRes.ok) {
      const dzData = await dzRes.json();
      const dzItem = dzData?.data?.[0];
      const c = dzItem?.album?.cover_xl || dzItem?.album?.cover_big || dzItem?.album?.cover_medium;
      if (c) return c;
    }
  } catch (_) {}
  return '';
}

// NOTE: intentionally synchronous. This used to be declared `async`, which meant
// every caller that did `{ 'Content-Type': imageContentType(buf) }` wrote the
// literal header value "[object Promise]" instead of a real MIME type.
function imageContentType(buf) {
  if (!buf || buf.length < 4) return 'application/octet-stream';
  if (buf[0] === 0xff && buf[1] === 0xd8) return 'image/jpeg';
  if (buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47) return 'image/png';
  // RIFF....WEBP - the previous check compared a 4-byte read against 'MOODEX',
  // which could never match, so every WebP was mislabelled as JPEG.
  if (buf.length > 12 && buf.toString('ascii', 0, 4) === 'RIFF' && buf.toString('ascii', 8, 12) === 'WEBP') return 'image/webp';
  if (buf.length > 6 && buf.toString('ascii', 0, 3) === 'GIF') return 'image/gif';
  if (buf.length > 12 && buf.toString('ascii', 4, 12) === 'ftypavif') return 'image/avif';
  return 'image/jpeg';
}

async function cacheThumbnailToDisk(cleanId, thumbnailUrl) {
  if (!cleanId || !thumbnailUrl || !thumbnailUrl.startsWith('http')) return null;
  const destPath = path.join(THUMBNAILS_DIR, `${cleanId}.jpg`);
  if (fs.existsSync(destPath)) return destPath;
  try {
    const res = await fetch(thumbnailUrl);
    if (!res.ok) return null;
    const buffer = Buffer.from(await res.arrayBuffer());
    if (buffer.length > 500) {
      await fs.promises.writeFile(destPath, buffer);
      return destPath;
    }
  } catch (e) {}
  return null;
}

async function downloadTrackToDisk(trackUrl, trackId, platform, meta = {}) {
  const cleanId = cleanTrackId(trackId);
  if (downloadingSet.has(cleanId) || await findCachedFile(cleanId)) return;
  downloadingSet.add(cleanId);

  const tempBase = path.join(CACHE_DIR, `${cleanId}.temp`);

  const args = [
    '--no-config',
    '--no-playlist',
    '--no-check-certificates',
    '--no-warnings',
    '-x',
    '--audio-format', 'best',
    '-o', `${tempBase}.%(ext)s`
  ];

  if (platform === 'youtube') {
    args.push('--extractor-args', 'youtube:player_client=android');
  }

  args.push(trackUrl);

  if (meta.thumbnail) {
    cacheThumbnailToDisk(cleanId, meta.thumbnail).catch(() => {});
  }

  let cmd;
  try { cmd = ytDlpCommand(args); } catch (e) { downloadingSet.delete(cleanId); try { logger.error('Download command error: ' + (meta.title || trackId), e); } catch (_) {} return; }

  bgYtDlp(() => new Promise((done) => {
    const proc = spawn(cmd.bin, cmd.args, { windowsHide: true });
    let downloadTimer = null;
    if (DOWNLOAD_TIMEOUT_MS > 0) {
      downloadTimer = setTimeout(() => {
        try { proc.kill('SIGKILL'); } catch (e) {}
      }, DOWNLOAD_TIMEOUT_MS);
    }
    let downloadStderr = '';
    if (proc.stdout) proc.stdout.resume();
    if (proc.stderr) proc.stderr.on('data', (d) => { downloadStderr += d.toString(); });
    proc.on('close', async (code) => {
      if (downloadTimer) clearTimeout(downloadTimer);
      downloadingSet.delete(cleanId);
      if (code !== 0 && downloadStderr) console.error('download failed:', downloadStderr.slice(0, 500));
      if (code === 0) {
        try {
          const files = await fs.promises.readdir(CACHE_DIR);
          const tempFile = files.map(f => path.join(CACHE_DIR, f)).find(f => f.startsWith(tempBase + '.') && !f.endsWith('.part'));
          if (tempFile) {
            const stat = await fs.promises.stat(tempFile);
            if (stat.size > 60000) {
              const ext = path.extname(tempFile);
              const outputPath = path.join(CACHE_DIR, `${cleanId}${ext}`);
              await fs.promises.rename(tempFile, outputPath);
              saveTrackMetadata(cleanId, {
                id: trackId,
                title: meta.title || '',
                artist: meta.artist || '',
                duration: meta.duration || 0,
                thumbnail: meta.thumbnail || '',
                platform: platform || 'youtube',
                fileSize: stat.size
              });
            } else {
              try { await fs.promises.unlink(tempFile); } catch (e) {}
            }
          }
        } catch (e) {}
      } else {
        try { logger.error('Download failure: ' + (meta.title || trackId) + ' (exit code ' + code + ')'); } catch (_) {}
        try {
          const files = await fs.promises.readdir(CACHE_DIR);
          for (const f of files) {
            if (f.startsWith(`${cleanId}.temp`)) {
              try { await fs.promises.unlink(path.join(CACHE_DIR, f)); } catch (e) {}
            }
          }
        } catch (e) {}
      }
      done();
    });
    proc.on('error', (err) => {
      if (downloadTimer) clearTimeout(downloadTimer);
      downloadingSet.delete(cleanId);
      try { logger.error('Download spawn error: ' + (meta.title || trackId), err); } catch (_) {}
      done();
    });
  })).catch(() => { downloadingSet.delete(cleanId); });
}

async function prefetchTrack(trackUrl, trackId, platform) {
  trackUrl = normalizeSoundCloudUrl(trackUrl);
  let cleanId = cleanTrackId(trackId);
  if (!cleanId && trackUrl && trackUrl.includes('v=')) {
    cleanId = cleanTrackId(trackUrl.split('v=')[1].split('&')[0]);
  }
  const quality = 'medium';
  const cacheKey = (cleanId || trackUrl).toLowerCase() + '_' + quality;
  if (!cacheKey || prefetchingSet.size > 2) return;
  if (streamUrlCache.has(cacheKey) || prefetchingSet.has(cacheKey) || streamInfoInflight.has(cacheKey)) return;
  prefetchingSet.add(cacheKey);
  try {
    let streamUrl = null;
    if (platform === 'soundcloud' || (trackUrl && trackUrl.includes('soundcloud.com'))) {
      streamUrl = await fetchDirectSoundCloudStreamServer(trackUrl || cleanId, '');
    } else if (cleanId && /^[a-zA-Z0-9_-]{11}$/.test(cleanId) && !/^(?:cand|dz|it|sp|ym)[_-]/i.test(cleanId)) {
      // (An imported id such as "dz_12345678" is also 11 characters; it is not a video.)
      // Must follow the same policy as handleStreamInfo. Prefetching via the
      // InnerTube path would fill the cache with a single-use URL, and the
      // click that follows would read it back already spent - which is exactly
      // the stall this prefetch is meant to remove.
      if (hasYtDlp()) {
        try {
          const out = await executeYtDlp(
            ['-f', 'ba[abr<=160]/bestaudio[ext=m4a]/bestaudio/best', '--get-url', '--no-warnings',
             `https://www.youtube.com/watch?v=${cleanId}`],
            20000
          );
          streamUrl = String(out || '').trim().split('\n').map(x => x.trim()).filter(x => x.startsWith('http'))[0] || null;
        } catch (e) { streamUrl = null; }
      } else {
        streamUrl = await fetchDirectYoutubeStreamServer(cleanId, quality);
      }
    }
    if (streamUrl) {
      const isHls = streamUrl.includes('.m3u8');
      const data = {
        success: true,
        isLocal: false,
        streamUrl,
        isHls,
        proxyUrl: `http://127.0.0.1:${PORT}/api/audio-proxy?url=${encodeURIComponent(streamUrl)}${cleanId ? '&vid=' + encodeURIComponent(cleanId) : ''}`
      };
      cacheSet(streamUrlCache, cacheKey, { timestamp: Date.now(), data });
      if (cleanId) cacheSet(streamUrlCache, cleanId + '_' + quality, { timestamp: Date.now(), data });
    }
  } catch (_) {
  } finally {
    prefetchingSet.delete(cacheKey);
  }
}

const YTM_SONGS_PARAMS = 'EgWKAQIIAWoMEA4QChADEAQQCRAF';
const YTM_CLIENT_VERSION = '1.20250101.01.00';
let ytmFailUntil = 0;
let ytmFailCount = 0;

async function ytmSearchRequest(query, params = YTM_SONGS_PARAMS) {
  const reqBody = {
    context: { client: { clientName: 'WEB_REMIX', clientVersion: YTM_CLIENT_VERSION, hl: 'en', gl: 'US' } },
    query
  };
  if (params) reqBody.params = params;
  const body = JSON.stringify(reqBody);

  return new Promise((resolve, reject) => {
    const req = https.request({
      hostname: 'music.youtube.com',
      path: '/youtubei/v1/search?prettyPrint=false',
      method: 'POST',
      agent: keepAliveHttpsAgent,
      family: 4,
      timeout: 7000,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(body),
        'Origin': 'https://music.youtube.com',
        'Referer': 'https://music.youtube.com/',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36'
      }
    }, (res) => {
      if (res.statusCode < 200 || res.statusCode >= 300) {
        try { logger.log('warn', `ytmusic search status ${res.statusCode}`); } catch (_) {}
        res.resume();
        return reject(new Error(`ytmusic status ${res.statusCode}`));
      }
      let raw = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { raw += chunk; });
      res.on('end', () => {
        try {
          resolve(JSON.parse(raw));
        } catch (err) {
          try { logger.log('warn', `ytmusic search parse error: ${err.message}`); } catch (_) {}
          reject(err);
        }
      });
    });
    req.on('timeout', () => {
      req.destroy();
      const timeoutErr = new Error('The operation was aborted due to timeout');
      try { logger.log('warn', `ytmusic search error: ${timeoutErr.message}`); } catch (_) {}
      reject(timeoutErr);
    });
    req.on('error', (err) => {
      try { logger.log('warn', `ytmusic search error: ${err.message}`); } catch (_) {}
      reject(err);
    });
    req.write(body);
    req.end();
  });
}

function parseYtmDuration(text) {
  if (!text || !/^\d+(:\d{1,2}){1,2}$/.test(text.trim())) return 0;
  return text.trim().split(':').map(Number).reduce((acc, n) => acc * 60 + n, 0);
}

function parseYtmSongs(json) {
  const out = [];
  const tabs = (json && json.contents && json.contents.tabbedSearchResultsRenderer && json.contents.tabbedSearchResultsRenderer.tabs) || [];
  const sections = (tabs[0] && tabs[0].tabRenderer && tabs[0].tabRenderer.content && tabs[0].tabRenderer.content.sectionListRenderer && tabs[0].tabRenderer.content.sectionListRenderer.contents) || [];
  for (const section of sections) {
    const items = [];
    if (section && section.musicShelfRenderer && Array.isArray(section.musicShelfRenderer.contents)) {
      items.push(...section.musicShelfRenderer.contents);
    }
    if (section && section.itemSectionRenderer && Array.isArray(section.itemSectionRenderer.contents)) {
      items.push(...section.itemSectionRenderer.contents);
    }
    if (section && section.musicCardShelfRenderer && Array.isArray(section.musicCardShelfRenderer.contents)) {
      items.push(...section.musicCardShelfRenderer.contents);
    }
    for (const wrap of items) {
      const r = wrap && wrap.musicResponsiveListItemRenderer;
      if (!r) continue;
      const cols = r.flexColumns || [];
      const runsOf = (i) => (cols[i] && cols[i].musicResponsiveListItemFlexColumnRenderer && cols[i].musicResponsiveListItemFlexColumnRenderer.text && cols[i].musicResponsiveListItemFlexColumnRenderer.text.runs) || [];
      const overlay = r.overlay && r.overlay.musicItemThumbnailOverlayRenderer && r.overlay.musicItemThumbnailOverlayRenderer.content && r.overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer;
      const videoId = (r.playlistItemData && r.playlistItemData.videoId) || (overlay && overlay.playNavigationEndpoint && overlay.playNavigationEndpoint.watchEndpoint && overlay.playNavigationEndpoint.watchEndpoint.videoId);
      if (!videoId || !/^[\w-]{11}$/.test(videoId)) continue;

      const title = runsOf(0).map((x) => x.text).join('').trim();
      const segments = [];
      let cur = [];
      for (const run of runsOf(1)) {
        if (run.text === ' • ') { segments.push(cur.join('').trim()); cur = []; } else cur.push(run.text);
      }
      segments.push(cur.join('').trim());
      const clean = segments.filter((s) => s && !/^(song|video)$/i.test(s));
      let duration = 0;
      if (clean.length && parseYtmDuration(clean[clean.length - 1])) duration = parseYtmDuration(clean.pop());
      const artist = (clean[0] || '').replace(/\s*-\s*Topic$/i, '').trim();
      const album = clean[1] || '';

      const thumbs = (r.thumbnail && r.thumbnail.musicThumbnailRenderer && r.thumbnail.musicThumbnailRenderer.thumbnail && r.thumbnail.musicThumbnailRenderer.thumbnail.thumbnails) || [];
      let thumbnail = thumbs.length ? thumbs[thumbs.length - 1].url : `https://i.ytimg.com/vi/${videoId}/hqdefault.jpg`;
      thumbnail = thumbnail.replace(/=w\d+-h\d+[^&]*$/, '=w544-h544');

      const isExplicit = Boolean(
        (r.badges && r.badges.some((b) => {
          const badge = b.musicInlineBadgeRenderer;
          return badge && (
            badge.icon?.iconType === 'MUSIC_EXPLICIT_BADGE' ||
            /explicit|нецензурн|18\+/i.test(badge.accessibilityData?.accessibilityData?.label || '')
          );
        })) ||
        isTextExplicit(title) ||
        isTextExplicit(album)
      );

      if (!title || (duration && duration < 30)) continue;
      out.push({ id: videoId, title, artist: artist || 'Unknown Artist', album, duration, thumbnail, isExplicit });
    }
  }
  return out;
}

async function searchYtmTracks(query, limit = 16) {
  const cacheKey = `ytm_vibe:${limit}:${String(query || '').trim().toLowerCase()}`;
  if (searchCache.has(cacheKey)) {
    return searchCache.get(cacheKey);
  }
  try {
    const json = await ytmSearchRequest(query);
    const songs = parseYtmSongs(json).slice(0, limit);
    const tracks = songs.map(s => {
      ytArtistCache.set(s.id, s.artist);
      return {
        id: s.id,
        title: s.title,
        artist: s.artist,
        duration: s.duration || 180,
        thumbnail: s.thumbnail || `https://i.ytimg.com/vi/${s.id}/hqdefault.jpg`,
        url: `https://www.youtube.com/watch?v=${s.id}`,
        platform: 'youtube',
        isExplicit: !!s.isExplicit
      };
    });
    if (tracks.length > 0) {
      searchCache.set(cacheKey, tracks);
      setTimeout(() => { searchCache.delete(cacheKey); }, 300000);
    }
    return tracks;
  } catch (e) {
    try {
      const dy = await directYoutubeSearch(query, true);
      return (dy || []).slice(0, limit).map(t => ({
        ...t,
        platform: 'youtube'
      }));
    } catch (_) {
      return [];
    }
  }
}

function cleanTitleForMatching(t) {
  return (t || '')
    .toLowerCase()
    .replace(/\s*[\(\[][^\)\]]*(?:official|audio|video|lyrics|клип|трек|prod|feat|ft|slowed|reverb|remix)[^\)\]]*[\)\]]/gi, '')
    .replace(/[\(\)\[\]\{\}\-–—_\/\\\"\'ᐸ><,.:;!?]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function fetchDeezerExplicitTitles(query) {
  return new Promise((resolve) => {
    const cleanQ = (query || '').replace(/\s*(official|audio|video|lyrics|клип|трек|slowed|reverb)\b/gi, '').trim();
    if (!cleanQ) return resolve([]);
    const url = `https://api.deezer.com/search?q=${encodeURIComponent(cleanQ)}&limit=50`;
    https.get(url, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 4000 }, (res) => {
      let d = '';
      res.on('data', c => d += c);
      res.on('end', () => {
        try {
          const json = JSON.parse(d);
          const list = [];
          if (json && Array.isArray(json.data)) {
            for (const t of json.data) {
              if (t && (t.explicit_lyrics || t.explicit_content_lyrics === 1 || t.explicit_content_lyrics)) {
                list.push({
                  title: t.title || '',
                  clean: cleanTitleForMatching(t.title),
                  artist: (t.artist && t.artist.name) || ''
                });
              }
            }
          }
          resolve(list);
        } catch (_) {
          resolve([]);
        }
      });
    }).on('error', () => resolve([]));
  });
}

async function fetchSoundCloudSearch(query, limit = 20) {
  try {
    let cid = await refreshSoundCloudClientId(false);
    for (let attempt = 0; attempt < 2; attempt++) {
      try {
        const sr = await fetch(`https://api-v2.soundcloud.com/search/tracks?q=${encodeURIComponent(query)}&limit=${limit}&client_id=${cid}`, {
          headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
        });
        if (sr.status === 401 || sr.status === 403) {
          cid = await refreshServerScClientId();
          continue;
        }
        if (sr.ok) {
          const sj = await sr.json();
          const col = (sj && Array.isArray(sj.collection)) ? sj.collection : [];
          const tracks = col.filter(t => t && t.id && t.title).map(t => {
            const rawThumb = t.artwork_url || (t.user && t.user.avatar_url) || '';
            const thumbnail = rawThumb ? rawThumb.replace('-large', '-t500x500') : '';
            return {
              id: String(t.id),
              title: t.title || 'untitled',
              artist: (t.user && (t.user.username || t.user.name)) || (t.publisher_metadata && t.publisher_metadata.artist) || 'unknown artist',
              duration: Math.round((t.duration || t.full_duration || 0) / 1000),
              thumbnail: thumbnail || rawThumb,
              url: normalizeSoundCloudUrl(t.permalink_url || ''),
              platform: 'soundcloud',
              isCached: false
            };
          });
          if (tracks.length > 0) return tracks;
        }
      } catch (_) {}
    }
  } catch (_) {}
  return [];
}

async function ytmusicSearch(query) {
  try {
    const json = await ytmSearchRequest(query);
    const songs = parseYtmSongs(json);
    if (songs && songs.length > 0) {
      return songs.map(s => {
        const artist = stripYoutubeTopic(s.artist);
        ytArtistCache.set(s.id, artist);
        return {
          id: s.id,
          title: s.title,
          artist: stripYoutubeTopic(artist),
          album: s.album,
          duration: s.duration || 180,
          thumbnail: s.thumbnail || `https://i.ytimg.com/vi/${s.id}/hqdefault.jpg`,
          url: `https://www.youtube.com/watch?v=${s.id}`,
          platform: 'youtube',
          isExplicit: !!s.isExplicit
        };
      });
    }
  } catch (_) {}
  return [];
}

// ---------------------------------------------------------------------------
// Song radio
//
// Clicking a search result used to make the whole result list the queue, so a
// search for one song queued five uploads of that same song (lyric video,
// slowed, reverb, re-upload...). The queue now comes from YouTube Music's own
// per-song mix (the RDAMVM<id> playlist behind "Start radio"), which is a list
// of *different* songs in the same style, and every remaining version of the
// seed song - or of any song already in the list - is removed.
// ---------------------------------------------------------------------------
const SONG_RADIO_TTL_MS = 30 * 60 * 1000;
const songRadioCache = new Map();

// Words that mark a version of a song rather than a different song.
const VERSION_NOISE_RE = /\b(official|music|video|audio|lyrics?|lyrical|visuali[sz]er|slowed|slow|reverb|reverbed|sped|speed|up|nightcore|8d|remix|remastered|remaster|cover|karaoke|instrumental|live|version|ver|hd|hq|4k|full|song|new|feat|ft|prod|by|x|and|the|sinhala|lofi|lo-fi|mashup|edit)\b/g;

function songCoreTitle(title, artist) {
  let t = String(title || '').toLowerCase();
  t = t.replace(/[([{][^)\]}]*[)\]}]/g, ' ');           // drop (...) [...] {...}
  const artists = String(artist || '').toLowerCase()
    .split(/[,&;\/]|\bfeat\.?|\bft\.?|\bx\b/).map(s => s.trim()).filter(s => s.length > 1);
  artists.forEach(a => { t = t.split(a).join(' '); });
  t = t.replace(/[^\p{L}\p{N}\s]/gu, ' ').replace(VERSION_NOISE_RE, ' ');
  return t.replace(/\s+/g, ' ').trim();
}

function fullTitleNorm(title) {
  return ' ' + String(title || '').toLowerCase().replace(/[^\p{L}\p{N}\s]/gu, ' ').replace(/\s+/g, ' ').trim() + ' ';
}

// True when `cand` is just another upload of a song whose core title is `core`.
function isVersionOf(core, cand) {
  if (!core || core.length < 3 || !cand) return false;
  const candCore = songCoreTitle(cand.title, cand.artist);
  if (candCore && candCore === core) return true;
  // Matching on whole words inside the full title catches titles like
  // "<Sinhala script> | Nura Ananthe | slow & reverb".
  if (fullTitleNorm(cand.title).includes(' ' + core + ' ')) return true;
  return !!(candCore && candCore.length >= 4 && (' ' + core + ' ').includes(' ' + candCore + ' '));
}

function ytmNextRequest(videoId) {
  const body = JSON.stringify({
    context: { client: { clientName: 'WEB_REMIX', clientVersion: YTM_CLIENT_VERSION, hl: 'en', gl: 'US' } },
    videoId,
    playlistId: 'RDAMVM' + videoId,
    isAudioOnly: true
  });
  return new Promise((resolve, reject) => {
    const req = https.request({
      hostname: 'music.youtube.com',
      path: '/youtubei/v1/next?prettyPrint=false',
      method: 'POST',
      agent: keepAliveHttpsAgent,
      family: 4,
      timeout: 7000,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(body),
        'Origin': 'https://music.youtube.com',
        'Referer': 'https://music.youtube.com/',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36'
      }
    }, (res) => {
      if (res.statusCode < 200 || res.statusCode >= 300) { res.resume(); return reject(new Error('ytmusic next status ' + res.statusCode)); }
      let raw = '';
      res.setEncoding('utf8');
      res.on('data', c => { raw += c; });
      res.on('end', () => { try { resolve(JSON.parse(raw)); } catch (e) { reject(e); } });
    });
    req.on('timeout', () => { req.destroy(); reject(new Error('ytmusic next timeout')); });
    req.on('error', reject);
    req.end(body);
  });
}

function parseYtmRadio(json) {
  const out = [];
  (function walk(o) {
    if (!o || typeof o !== 'object') return;
    const p = o.playlistPanelVideoRenderer;
    if (p && p.videoId) {
      const title = ((p.title && p.title.runs) || []).map(r => r.text).join('').trim();
      // longBylineText is "Artist • Album • Year" (or "Artist • 1.2B views").
      const runs = (p.longBylineText && p.longBylineText.runs) || [];
      const artistRuns = [];
      for (const r of runs) { if (/^\s*•\s*$/.test(r.text)) break; artistRuns.push(r.text); }
      const lenText = (p.lengthText && p.lengthText.runs && p.lengthText.runs[0] && p.lengthText.runs[0].text) || '';
      const duration = lenText.split(':').reduce((acc, n) => acc * 60 + (parseInt(n, 10) || 0), 0);
      if (title) {
        out.push({
          id: p.videoId,
          title,
          artist: stripYoutubeTopic(artistRuns.join('').trim() || 'Unknown artist'),
          duration: duration || 180,
          thumbnail: ((p.thumbnail && p.thumbnail.thumbnails) || []).slice(-1).map(x => x.url)[0] || `https://i.ytimg.com/vi/${p.videoId}/hqdefault.jpg`,
          url: `https://www.youtube.com/watch?v=${p.videoId}`,
          platform: 'youtube'
        });
      }
      return;
    }
    for (const k in o) walk(o[k]);
  })(json);
  return out;
}

async function getSongRadio({ id, title, artist, exclude = [], queued = [], limit = 25 }) {
  let videoId = (/^[A-Za-z0-9_-]{11}$/.test(String(id || '')) && !/^(?:cand|dz|it|sp|ym)[_-]/i.test(String(id))) ? String(id) : '';
  // SoundCloud / local seeds have no YouTube id: map them to the closest
  // YouTube Music song first, then take its mix.
  if (!videoId && (title || artist)) {
    const hits = await ytmusicSearch(`${artist || ''} ${title || ''}`.trim()).catch(() => []);
    if (hits && hits[0] && hits[0].id) videoId = hits[0].id;
  }
  if (!videoId) return [];

  let items;
  const cached = songRadioCache.get(videoId);
  if (cached && Date.now() - cached.ts < SONG_RADIO_TTL_MS) {
    items = cached.items;
  } else {
    items = parseYtmRadio(await ytmNextRequest(videoId));
    songRadioCache.set(videoId, { ts: Date.now(), items });
    if (songRadioCache.size > 40) songRadioCache.delete(songRadioCache.keys().next().value);
  }

  const excludeIds = new Set(exclude.map(String));
  excludeIds.add(videoId);
  if (id) excludeIds.add(String(id));
  // Seed core titles: the seed itself plus anything the caller already queued,
  // so a later refill cannot bring back a version of an earlier song.
  const cores = [songCoreTitle(title, artist)]
    .concat(queued.map(q => songCoreTitle(q && q.title, q && q.artist)))
    .filter(c => c && c.length >= 3);
  const result = [];
  for (const t of items) {
    if (!t || excludeIds.has(t.id)) continue;
    if (cores.some(c => isVersionOf(c, t))) continue;
    excludeIds.add(t.id);
    const c = songCoreTitle(t.title, t.artist);
    if (c && c.length >= 3) cores.push(c);
    result.push(t);
    if (result.length >= limit) break;
  }
  return result;
}

async function handleSearch(req, res, query, platform = 'ytmusic', limit = 12, offset = 0) {
  limit = Math.max(1, parseInt(limit, 10) || 12);
  offset = Math.max(0, parseInt(offset, 10) || 0);
  const qStr = String(query || '').trim();
  if (!qStr) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, tracks: [], hasMore: false }));
  }

  const poolCacheKey = `pool:${platform}:${qStr.toLowerCase()}`;
  let pool = searchCache.get(poolCacheKey);

  // ---------------------------------------------------------------------
  // Unified search
  //
  // The UI no longer asks the user to pick a provider up front. 'all' queries
  // YouTube Music, YouTube and SoundCloud at once, then merges them into a
  // single relevance-ordered list with duplicates collapsed, so the same song
  // found on two services appears once (keeping the better-tagged copy).
  // ---------------------------------------------------------------------
  if (platform === 'all') {
    if (!pool || !Array.isArray(pool)) {
      const [ytm, yt, sc] = await Promise.all([
        ytmusicSearch(qStr).catch(() => []),
        directYoutubeSearch(qStr, false, 40).catch(() => []),
        fetchSoundCloudSearch(qStr, 25).catch(() => [])
      ]);

      // Lower weight wins. YouTube Music has the cleanest metadata, so it
      // leads; SoundCloud mostly adds things the other two do not carry.
      const sources = [
        { items: ytm || [], weight: 0 },
        { items: yt || [], weight: 1 },
        { items: sc || [], weight: 2 }
      ];

      // Originals first: covers, remixes, slowed/live versions sink below the
      // original unless the search asks for one. The same song from YouTube
      // Music (the audio track) and YouTube (often the music video, with its
      // intro) is one result, and the YouTube Music copy is what plays.
      const wantsVariant = VARIANT_RE.test(qStr);
      const seen = new Map();
      for (const { items, weight } of sources) {
        items.forEach((t, i) => {
          if (!t || (!t.title && !t.id)) return;
          const core = candidateCoreTitle(t.title, t.artist);
          const artistKey = compactName(mainArtistOf(stripYoutubeTopic(t.artist || '')));
          const key = core ? `${core}|${artistKey}` : (getTrackNormalizedKey(t.artist, t.title) || ('id:' + (t.id || '')));
          let score = i + weight * 0.5; // rank within source, nudged by source quality
          if (!wantsVariant && VARIANT_RE.test(`${t.title || ''} ${t.artist || ''}`)) score += 25;
          const prev = seen.get(key);
          if (!prev) {
            seen.set(key, { track: t, score, fromYtm: weight === 0, core, artistKey });
          } else {
            if (prev.fromYtm) {
              // Keep the audio track; only borrow what it is missing.
              prev.track = Object.assign({}, prev.track, {
                thumbnail: prev.track.thumbnail || t.thumbnail,
                duration: prev.track.duration || t.duration
              });
            } else if (score < prev.score) {
              prev.track = Object.assign({}, prev.track, t, {
                thumbnail: t.thumbnail || prev.track.thumbnail,
                duration: t.duration || prev.track.duration
              });
            }
            prev.score = Math.min(prev.score, score);
          }
        });
      }

      let ranked = [...seen.values()].sort((a, b) => a.score - b.score);
      if (!wantsVariant) {
        // The best-ranked upload of a title is taken as the original. Another
        // artist's same-titled upload is then most likely a cover (they are
        // often not labelled as one) and goes below; an upload that names the
        // original artist and has the original's length is the same recording
        // (lyric channels, re-uploads) and is folded into it.
        const qCompact = compactName(qStr);
        const originals = new Map(); // core -> entry
        const kept = [];
        // "The Weeknd - Blinding Lights (Lyrics)" from a lyrics channel has the
        // core "weeknd blinding lights"; it still belongs to "blinding lights".
        const findOriginal = (core) => {
          if (!core) return null;
          if (originals.has(core)) return originals.get(core);
          for (const [oc, oe] of originals) {
            if (oc.length >= 4 && (' ' + core + ' ').includes(' ' + oc + ' ')) return oe;
          }
          return null;
        };
        for (const e of ranked) {
          const orig = findOriginal(e.core);
          if (!orig) {
            if (e.core) originals.set(e.core, e);
            kept.push(e);
            continue;
          }
          const namesOriginal = orig.artistKey && compactName(e.track.title).includes(orig.artistKey);
          const sameLength = Math.abs((Number(e.track.duration) || 0) - (Number(orig.track.duration) || 0)) <= 5;
          if (namesOriginal && sameLength) continue; // same recording again
          // The artist's music video of the song: longer (story intro), so the
          // length test misses it. The song version above is the one to play.
          const origLen = Number(orig.track.duration) || 0;
          const eLen = Number(e.track.duration) || 0;
          if (namesOriginal && looksLikeMusicVideo(e.track.title) && (eLen >= origLen - 3 || Math.abs(eLen - origLen) <= 10)) continue;
          const askedFor = e.artistKey && e.artistKey.length >= 3 && qCompact.includes(e.artistKey);
          if (!askedFor && e.artistKey !== orig.artistKey && e.core === orig.core) e.score += 20;
          kept.push(e);
        }
        ranked = kept.sort((a, b) => a.score - b.score);
      }
      pool = ranked.map(e => e.track);
      searchCache.set(poolCacheKey, pool);
      setTimeout(() => { searchCache.delete(poolCacheKey); }, 300000);
    }

    const sliced = pool.slice(offset, offset + limit);
    await Promise.all(sliced.map(async t => {
      if (t.isCached === undefined && t.id) t.isCached = !!(await findCachedFile(t.id));
    }));
    if (offset === 0 && sliced[0] && sliced[0].url) {
      prefetchTrack(sliced[0].url, sliced[0].id, sliced[0].platform || 'youtube').catch(() => {});
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({
      success: true,
      tracks: sliced,
      hasMore: offset + limit < pool.length
    }));
  }

  if (offset === 0 && (!pool || !Array.isArray(pool))) {
    if (platform === 'soundcloud') {
      pool = (await fetchSoundCloudSearch(qStr, 40).catch(() => [])) || [];
      searchCache.set(poolCacheKey, pool);
      setTimeout(() => { searchCache.delete(poolCacheKey); }, 300000);
      const sliced = pool.slice(0, limit);
      await Promise.all(sliced.map(async t => {
        if (t.isCached === undefined && t.id) {
          t.isCached = !!(await findCachedFile(t.id));
        }
      }));
      if (sliced[0] && sliced[0].url) {
        prefetchTrack(sliced[0].url, sliced[0].id, sliced[0].platform || 'soundcloud').catch(() => {});
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({
        success: true,
        tracks: sliced,
        hasMore: limit < pool.length
      }));
    }

    if (platform === 'youtube') {
      pool = (await directYoutubeSearch(qStr, false, 40).catch(() => [])) || [];
      searchCache.set(poolCacheKey, pool);
      setTimeout(() => { searchCache.delete(poolCacheKey); }, 300000);
      const sliced = pool.slice(0, limit);
      await Promise.all(sliced.map(async t => {
        if (t.isCached === undefined && t.id) {
          t.isCached = !!(await findCachedFile(t.id));
        }
      }));
      if (sliced[0] && sliced[0].url) {
        prefetchTrack(sliced[0].url, sliced[0].id, sliced[0].platform || 'youtube').catch(() => {});
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({
        success: true,
        tracks: sliced,
        hasMore: limit < pool.length
      }));
    }

    if (platform === 'ytmusic') {
      const ytmTracks = (await ytmusicSearch(qStr).catch(() => [])) || [];
      if (ytmTracks.length > 0) {
        pool = [...ytmTracks];
      } else {
        pool = (await directYoutubeSearch(qStr, false, 40).catch(() => [])) || [];
      }
      searchCache.set(poolCacheKey, pool);
      setTimeout(() => { searchCache.delete(poolCacheKey); }, 300000);
      const sliced = pool.slice(0, limit);
      await Promise.all(sliced.map(async t => {
        if (t.isCached === undefined && t.id) {
          t.isCached = !!(await findCachedFile(t.id));
        }
      }));
      if (sliced[0] && sliced[0].url) {
        prefetchTrack(sliced[0].url, sliced[0].id, sliced[0].platform || 'youtube').catch(() => {});
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({
        success: true,
        tracks: sliced,
        hasMore: limit < pool.length
      }));
    }
  }

  if (!pool || !Array.isArray(pool)) {
    if (platform === 'soundcloud') {
      pool = (await fetchSoundCloudSearch(qStr, 40).catch(() => [])) || [];
    } else if (platform === 'youtube') {
      pool = (await directYoutubeSearch(qStr, false, 40).catch(() => [])) || [];
    } else {
      const ytmTracks = (await ytmusicSearch(qStr).catch(() => [])) || [];
      if (ytmTracks.length > 0) {
        pool = [...ytmTracks];
      } else {
        pool = (await directYoutubeSearch(qStr, false, 40).catch(() => [])) || [];
      }
    }
    searchCache.set(poolCacheKey, pool);
    setTimeout(() => { searchCache.delete(poolCacheKey); }, 300000);
  }

  const sliced = pool.slice(offset, offset + limit);
  await Promise.all(sliced.map(async t => {
    if (t.isCached === undefined && t.id) {
      t.isCached = !!(await findCachedFile(t.id));
    }
  }));

  if (offset === 0 && sliced[0] && sliced[0].url) {
    prefetchTrack(sliced[0].url, sliced[0].id, sliced[0].platform || 'youtube').catch(() => {});
  }

  const result = {
    success: true,
    tracks: sliced,
    hasMore: (offset + limit) < pool.length
  };
  res.writeHead(200, { 'Content-Type': 'application/json' });
  return res.end(JSON.stringify(result));
}

async function handleVibeRecommendations(req, res, payload) {
  const historyTracks = Array.isArray(payload?.history) ? payload.history : [];
  const favoriteTracks = Array.isArray(payload?.favorites) ? payload.favorites : [];
  const platform = 'youtube';
  const limit = Math.max(4, Math.min(parseInt(payload?.limit || '10', 10) || 10, 16));
  const clientProfile = payload?.clientProfile || null;
  const extra = {
    seeds: payload?.seeds,
    avoid: payload?.avoid,
    refresh: payload?.refresh
  };

  try {
    const result = await recommendVibeTracks(historyTracks, favoriteTracks, platform, limit, clientProfile, extra);
    if (result && Array.isArray(result.tracks)) {
      result.tracks.forEach(c => {
        if (c && (c.platform === 'youtube' || !c.platform)) {
          c.artist = stripYoutubeTopic(c.artist);
        }
      });
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: true, ...result }));
  } catch (error) {
    res.writeHead(500, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: false, error: error.message }));
  }
}

let serverTrendingCache = { ts: 0, tracks: [] };

// Sri Lanka storefront by default so trending reflects local charts
function fetchItunesTopSongs(limit = 24, region = 'lk') {
  return new Promise((resolve) => {
    const req = https.get('https://itunes.apple.com/' + region + '/rss/topsongs/limit=' + limit + '/json', {
      headers: { 'User-Agent': 'Mozilla/5.0', 'Accept': 'application/json' },
      timeout: 6000
    }, (res) => {
      let body = '';
      res.on('data', chunk => { body += chunk; });
      res.on('end', () => {
        try {
          const json = JSON.parse(body);
          const entries = Array.isArray(json?.feed?.entry) ? json.feed.entry : [];
          const tracks = entries.map((e, idx) => {
            const imgs = Array.isArray(e['im:image']) ? e['im:image'] : [];
            const rawImg = imgs.length ? (imgs[imgs.length - 1].label || '') : '';
            const hiImg = rawImg.replace(new RegExp('\\/\\d+x\\d+bb\\.', 'i'), '/600x600bb.');
            const idAttr = e?.id?.attributes?.['im:id'] || String(idx);
            return {
              id: 'it-' + idAttr,
              title: e?.['im:name']?.label || 'Untitled',
              artist: e?.['im:artist']?.label || 'Unknown artist',
              thumbnail: hiImg,
              cover: hiImg,
              duration: 0,
              platform: 'ytmusic',
              url: ''
            };
          }).filter(t => t.title && t.title !== 'Untitled');
          resolve(tracks);
        } catch (_) { resolve([]); }
      });
    });
    req.on('error', () => resolve([]));
    req.on('timeout', () => { req.destroy(); resolve([]); });
  });
}

// Top albums from the iTunes storefront chart. Albums carry their iTunes
// collection id, so the renderer can open them with /api/album directly.
function fetchItunesTopAlbums(limit = 25, region = 'us') {
  return new Promise((resolve) => {
    const req = https.get('https://itunes.apple.com/' + region + '/rss/topalbums/limit=' + limit + '/json', {
      headers: { 'User-Agent': 'Mozilla/5.0', 'Accept': 'application/json' },
      timeout: 6000
    }, (res) => {
      let body = '';
      res.on('data', chunk => { body += chunk; });
      res.on('end', () => {
        try {
          const json = JSON.parse(body);
          const entries = Array.isArray(json?.feed?.entry) ? json.feed.entry : [];
          resolve(entries.map(e => {
            const imgs = Array.isArray(e['im:image']) ? e['im:image'] : [];
            const rawImg = imgs.length ? (imgs[imgs.length - 1].label || '') : '';
            const cover = rawImg.replace(/\/\d+x\d+bb\./i, '/600x600bb.');
            return {
              id: String(e?.id?.attributes?.['im:id'] || ''),
              title: e?.['im:name']?.label || '',
              artist: e?.['im:artist']?.label || '',
              cover,
              trackCount: Number(e?.['im:itemCount']?.label) || 0,
              releaseDate: e?.['im:releaseDate']?.label || '',
              type: 'Album'
            };
          }).filter(a => a.id && a.title));
        } catch (_) { resolve([]); }
      });
    });
    req.on('error', () => resolve([]));
    req.on('timeout', () => { req.destroy(); resolve([]); });
  });
}

// Home page shelves: regional song charts, album charts / new releases and
// search-backed genre shelves. Cached for a few hours per shelf.
const homeShelfCache = new Map();
const HOME_SHELF_TTL = 3 * 3600 * 1000;
const HOME_SHELF_REGIONS = new Set(['lk', 'in', 'us', 'gb', 'ae', 'au', 'ca', 'kr', 'jp', 'br', 'fr', 'de']);

async function handleHomeShelf(req, res, parsedUrl) {
  const kind = String(parsedUrl.query.kind || 'songs');
  const region = String(parsedUrl.query.region || 'us').toLowerCase();
  const q = String(parsedUrl.query.q || '').trim().slice(0, 120);
  const send = (body) => {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(body));
  };
  const key = `${kind}|${region}|${q.toLowerCase()}`;
  const hit = homeShelfCache.get(key);
  if (hit && Date.now() - hit.ts < HOME_SHELF_TTL) return send(hit.body);

  let body = { success: false, tracks: [], albums: [] };
  try {
    if (kind === 'songs') {
      if (!HOME_SHELF_REGIONS.has(region)) return send(body);
      const tracks = await fetchItunesTopSongs(25, region);
      body = { success: tracks.length > 0, tracks, albums: [] };
    } else if (kind === 'albums' || kind === 'new-releases') {
      const regions = String(region).split(',').map(r => r.trim()).filter(r => HOME_SHELF_REGIONS.has(r)).slice(0, 4);
      const lists = await Promise.all(regions.map(r => fetchItunesTopAlbums(40, r)));
      const seen = new Set();
      let albums = [];
      // Interleave regions so one storefront doesn't fill the whole shelf.
      for (let i = 0; i < 40; i++) {
        for (const list of lists) {
          const a = list[i];
          if (!a) continue;
          const k = (a.title + '|' + a.artist).toLowerCase();
          if (seen.has(k)) continue;
          seen.add(k);
          albums.push(a);
        }
      }
      if (kind === 'new-releases') {
        const cutoff = Date.now() - 120 * 24 * 3600 * 1000;
        const fresh = albums
          .filter(a => { const t = Date.parse(a.releaseDate); return t && t >= cutoff; })
          .sort((a, b) => Date.parse(b.releaseDate) - Date.parse(a.releaseDate));
        // Never pass old catalog albums off as "new": if a storefront
        // failed and too few recent ones came back, report failure so the
        // client keeps its cache / retries later instead.
        albums = fresh.length >= 6 ? fresh : [];
      }
      albums = albums.slice(0, 24);
      body = { success: albums.length > 0, tracks: [], albums };
    } else if (kind === 'search' && q) {
      const found = await ytmusicSearch(q);
      const tracks = (Array.isArray(found) ? found : []).slice(0, 20);
      body = { success: tracks.length > 0, tracks, albums: [] };
    }
  } catch (_) { }

  if (body.success) {
    homeShelfCache.set(key, { ts: Date.now(), body });
    if (homeShelfCache.size > 40) homeShelfCache.delete(homeShelfCache.keys().next().value);
  }
  send(body);
}

// "Trending in Sri Lanka": built from Sinhala YouTube searches. The iTunes LK
// storefront chart is mostly English / Hindi, so it is not used here.
const SL_SINHALA = /[඀-෿]/;
const SL_TAMIL = /[஀-௿]/;
const SL_DEVANAGARI = /[ऀ-ॿ]/;
const SL_NOT_A_SONG = /collection|non\s*-?stop|playlist|mashup|jukebox|medley|\bvol\.?\s*\d|\bep\s*\d|episode|teledrama|karaoke|without voice|8d audio|slowed|reverb|\bshorts?\b|#shorts|පැයක්|එක\s*දිගට|tiktok|reaction|live show|full show|interview|පාඩම|lesson|tutorial|chords|guitar|cover version/i;
const SL_HINT = /sinhala|sri\s*lanka|lankan|\bsl\b|sindu|sinduwa|manoparakata/i;
const SL_FOREIGN = /hindi|bollywood|punjabi|tamil nadu|kollywood|telugu|malayalam|bhojpuri|arijit|k-?pop/i;

function slCleanTitle(raw, channel) {
  let t = String(raw || '').replace(/\s+/g, ' ').trim();
  let artist = String(channel || '').replace(/\s+and \d+ more$/i, '').replace(/\s+and\s+.+$/i, '').replace(/\s*-\s*Topic$/i, '').trim();
  const chKey = artist.toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 6);
  const isChannel = (x) => !!chKey && x.toLowerCase().replace(/[^a-z0-9]/g, '').includes(chKey);
  const songish = (x) => SL_SINHALA.test(x) || SL_TAMIL.test(x) || /\((?!\s*\d{4}\s*\))[^)]+\)/.test(x);
  const personish = (x) => /\b(?:ft|feat)\.?\s|\s[x&]\s|,/i.test(x);
  // "Song | Artist | Official Music Video": keep the part that is the song.
  const bar = t.split('|').map(x => x.trim()).filter(x => x && !/^(?:official|lyric|music video|audio|video|new song|hd)\b/i.test(x));
  let others = [];
  if (bar.length > 1) t = bar.find(x => /\s[-–]\s/.test(x)) || bar.find(songish) || bar.find(x => !isChannel(x)) || bar[0];
  others = bar.filter(x => x !== t).map(x => x.toLowerCase());
  t = t.replace(/\((?:official|lyric|music|audio|video)[^)]*\)/gi, '')
    .replace(/\[(?:official|lyric|music|audio|video)[^\]]*\]/gi, '')
    .replace(/\bofficial\s+(?:music\s+)?(?:video|audio|lyric(?:s)?\s*video)\b/gi, '')
    .replace(/\blyric(?:s)?\s*video\b/gi, '').replace(/\bnew\s+(?:sinhala\s+)?(?:rap\s+)?song\s*\d{0,4}\b/gi, '').replace(/\s*\[[^\]]*\]\s*/g, ' ').replace(/\(\s*\d{4}\s*\)|\b20\d\d\b/g, '')
    .replace(/\s+ft\.?\s+@\S+/gi, '').replace(/@\S+/g, '')
    .replace(/\s{2,}/g, ' ').replace(/[\s\-–|]+$/, '').trim();
  const dash = t.match(/^(.{2,80}?)\s+[-–]\s+(.{2,})$/);
  if (dash) {
    const L = dash[1].trim(), R = dash[2].trim();
    const sL = songish(L), sR = songish(R);
    if (sL && sR) { /* "Name - සිංහල නම": one song, two spellings */ }
    else if (/^\(\s*[^)]*\)$/.test(R)) { t = L + ' ' + R; } // "Name - (සිංහල නම)": the same title in Sinhala
    else if (sR && !sL) { artist = L; t = R; }
    else if (sL && !sR) { t = L; artist = R; }
    else if (others.some(o => o.includes(R.toLowerCase())) && !others.some(o => o.includes(L.toLowerCase()))) { t = L; artist = R; }
    else if (others.some(o => o.includes(L.toLowerCase())) && !others.some(o => o.includes(R.toLowerCase()))) { artist = L; t = R; }
    else if (personish(R) && !personish(L)) { t = L; artist = R; }
    else if (personish(L) && !personish(R)) { artist = L; t = R; }
    else if (isChannel(R) && !isChannel(L)) { t = L; artist = R; }
    else { artist = L; t = R; }
  }
  artist = artist.split('|')[0].replace(/\[[^\]]*\]/g, '').replace(/\s+ft\.?\s+@\S+/gi, '').replace(/@\S+/g, '').trim();
  return { title: t || String(raw || ''), artist: artist || 'Sri Lankan artist' };
}

// ---- Trending: each music video swapped for its song (as in the Android app) ----
// Music videos often open with a story, talking or a silent intro, and their
// thumbnails are video frames with black bars. The same song on YouTube Music is
// just the music, with its square cover. A video without a song version is left out.

// Covers, remixes, live and slowed versions are other recordings, not the song.
const SL_VARIANT_RE = /\b(cover|covered|karaoke|instrumental|nightcore|slowed|sped[\s-]?up|reverb|8d|remix|rmx|live|acoustic|tribute|mashup|mash[\s-]?up|medley|1[\s-]?hour|loop|bass[\s-]?boosted|lo-?fi|piano version|guitar version|unplugged|reprise|remake|parody)\b/gi;
const slVariants = (text) => new Set((String(text || '').match(SL_VARIANT_RE) || []).map((v) => v.toLowerCase()));
// Lower case, letters and numbers only (Sinhala vowel signs stay: they are part of the word).
const slKey = (text) => String(text || '').toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, '');

/** The ways a title can be written: whole, without brackets, inside them, each side of a dash. */
function slNames(title) {
  const outside = title.replace(/\([^)]*\)|\[[^\]]*\]/g, ' ');
  const inside = [...title.matchAll(/[(\[]([^)\]]+)[)\]]/g)].map((m) => m[1]);
  const sides = outside.split(/\s[-–|]\s/);
  return new Set([title, outside, ...inside, ...sides].map(slKey).filter((k) => k.length >= 3));
}

/** One title holds the whole other one, and the shorter is long enough to mean something. */
function slContains(a, b) {
  const [short, long] = a.length <= b.length ? [a, b] : [b, a];
  return short.length >= 5 && long.includes(short);
}

/**
 * The song version of a trending [video] among YouTube Music [songs]: the same title
 * (or one of its spellings, as in "Mal Pipila (මල් පිපිලා)"); a title that only
 * contains the other one also needs the same artist. Never a remix, cover or slowed
 * edit, and not a song much longer than the video (another recording). Null if none.
 */
function slSongVersion(video, songs) {
  const videoNames = slNames(video.title);
  if (!videoNames.size) return null;
  const videoArtist = slKey(video.artist);
  const asked = slVariants(video.title);
  let best = null;
  let bestScore = 0;
  for (const song of songs) {
    if ([...slVariants(song.title)].some((v) => !asked.has(v))) continue;
    if (video.duration > 0 && song.duration > video.duration + 30) continue;
    if (song.duration > 0 && song.duration < 60) continue; // a snippet, not the song
    const songNames = [...slNames(song.title)];
    const sameTitle = songNames.some((n) => videoNames.has(n));
    const nearTitle = sameTitle || songNames.some((n) => [...videoNames].some((v) => slContains(n, v)));
    const songArtist = slKey(song.artist);
    const sameArtist = songArtist.length >= 3 && videoArtist.length >= 3 &&
      (songArtist.includes(videoArtist) || videoArtist.includes(songArtist));
    const score = sameTitle && sameArtist ? 3 : sameTitle ? 2 : nearTitle && sameArtist ? 1 : 0;
    // Search order breaks ties: the first result is usually the right one.
    if (score > bestScore) {
      best = song;
      bestScore = score;
    }
  }
  return best;
}

/** The song for one trending video, as a track for the row, or null. */
async function slSongFor(video) {
  try {
    const songs = parseYtmSongs(await ytmSearchRequest(video.title + ' ' + video.artist)).slice(0, 8);
    const song = slSongVersion(video, songs);
    if (!song) return null;
    return {
      id: song.id,
      title: song.title,
      artist: song.artist,
      album: song.album || '',
      thumbnail: song.thumbnail,
      cover: song.thumbnail,
      duration: song.duration || video.duration,
      platform: 'ytmusic',
      url: 'https://www.youtube.com/watch?v=' + song.id
    };
  } catch (_) {
    return null;
  }
}

async function fetchSriLankaTrending() {
  const year = new Date().getFullYear();
  const queries = [
    'ytsearch30:trending sinhala songs this week',
    'ytsearch30:sinhala new songs ' + year,
    'ytsearch25:new sinhala song official music video ' + year,
    'ytsearch20:sinhala hit songs ' + year + ' viral'
  ];
  const runOne = (q) => executeYtDlp(['--no-config', '--flat-playlist', '-J', '--no-warnings', q], 15000)
    .then(raw => { try { const j = JSON.parse(raw); return Array.isArray(j?.entries) ? j.entries : []; } catch (_) { return []; } })
    .catch(() => []);
  // Phones start a Python process per search: two at a time keeps it light.
  let lists;
  if (IS_ANDROID) {
    lists = [...await Promise.all(queries.slice(0, 2).map(runOne)), ...await Promise.all(queries.slice(2).map(runOne))];
  } else {
    lists = await Promise.all(queries.map(runOne));
  }
  const seenId = new Set(), seenName = new Set(), out = [];
  // Interleave the searches so no single query decides the order, then rank by views.
  const max = Math.max(0, ...lists.map(l => l.length));
  for (let i = 0; i < max; i++) {
    for (let q = 0; q < lists.length; q++) {
      const item = lists[q][i];
      if (!item || !item.id || seenId.has(item.id)) continue;
      const title = String(item.title || '');
      const channel = String(item.channel || item.uploader || '');
      const dur = Number(item.duration) || 0;
      if (dur && (dur < 100 || dur > 480)) continue;
      if (SL_DEVANAGARI.test(title) || SL_FOREIGN.test(title + ' ' + channel)) continue;
      if (SL_NOT_A_SONG.test(title)) continue;
      const yr = (title.match(/\b(20\d\d)\b/) || [])[1];
      if (yr && Number(yr) < year - 1) continue; // an old song, not this week's
      if (/^\s*(?:new|best|top|latest)?\s*sinhala\s+(?:rap\s+)?songs?\b[\s\d]*$/i.test(title) || /vlog/i.test(channel)) continue;
      if (!SL_SINHALA.test(title) && !SL_HINT.test(title + ' ' + channel) && !SL_TAMIL.test(title)) continue;
      seenId.add(item.id);
      const c = slCleanTitle(title, channel);
      const nameKey = c.title.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, '');
      if (!nameKey || seenName.has(nameKey)) continue;
      seenName.add(nameKey);
      const thumb = 'https://i.ytimg.com/vi/' + item.id + '/hqdefault.jpg';
      out.push({
        id: item.id,
        title: c.title,
        artist: c.artist,
        thumbnail: thumb,
        cover: thumb,
        duration: dur,
        views: Number(item.view_count) || 0,
        order: out.length,
        platform: 'ytmusic',
        url: 'https://www.youtube.com/watch?v=' + item.id
      });
    }
  }
  // Views when known (flat search sometimes omits them), search order otherwise.
  out.sort((x, y) => (y.views - x.views) || (x.order - y.order));
  // More videos than the row needs: some have no song version.
  const videos = out.slice(0, 45);
  const songs = [];
  const seenSong = new Set();
  const batch = IS_ANDROID ? 3 : 6;
  for (let i = 0; i < videos.length && songs.length < 30; i += batch) {
    const found = await Promise.all(videos.slice(i, i + batch).map(slSongFor));
    for (const song of found) {
      if (song && !seenSong.has(song.id)) {
        seenSong.add(song.id);
        songs.push(song);
      }
    }
  }
  return songs.slice(0, 30);
}

async function handleTrending(req, res) {
  if (serverTrendingCache.tracks.length > 0 && Date.now() - serverTrendingCache.ts < 3 * 3600 * 1000) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: true, tracks: serverTrendingCache.tracks }));
    return;
  }
  let tracks = [];
  try { tracks = await fetchSriLankaTrending(); } catch (_) { tracks = []; }
  if (tracks.length > 0) {
    serverTrendingCache = { ts: Date.now(), tracks };
  } else if (serverTrendingCache.tracks.length > 0) {
    tracks = serverTrendingCache.tracks; // keep yesterday's list over an empty one
  }
  res.writeHead(200, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ success: tracks.length > 0, tracks }));
}

function scoreImportedCandidate(targetTitle, targetArtist, targetDur, cand) {
  if (!cand || !cand.title) return -999;
  const norm = (s) => String(s || '').toLowerCase()
    .replace(/[^\p{L}\p{N}\s]/gu, ' ')
    .replace(/\s+/g, ' ')
    .trim();

  const tTitle = norm(targetTitle);
  const cTitle = norm(cand.title);
  const tArtist = norm(targetArtist.split(/[,;&\/]|feat\.?|ft\.?/i)[0] || targetArtist);
  const cArtist = norm(cand.artist);
  const cFull = `${cArtist} ${cTitle}`;

  if (!tTitle || !cTitle) return -999;

  let score = 0;
  if (cTitle === tTitle) score += 55;
  else if (cTitle.includes(tTitle) || tTitle.includes(cTitle)) score += 35;
  else {
    const tWords = tTitle.split(' ').filter(w => w.length > 1);
    if (tWords.length > 0) {
      const hits = tWords.filter(w => cTitle.includes(w)).length;
      const ratio = hits / tWords.length;
      if (ratio < 0.45) return -500;
      score += ratio * 28;
    }
  }

  if (tArtist && tArtist !== 'unknown artist') {
    if (cArtist === tArtist || cArtist.includes(tArtist) || tArtist.includes(cArtist)) {
      score += 45;
    } else if (cFull.includes(tArtist)) {
      score += 32;
    } else {
      score -= 35;
    }
  }

  const modifiers = ['slowed', 'reverb', 'sped up', 'nightcore', '8d', 'karaoke', 'instrumental', 'cover', 'live', 'tribute'];
  for (const mod of modifiers) {
    const inTarget = tTitle.includes(mod) || norm(targetArtist).includes(mod);
    const inCand = cFull.includes(mod);
    if (inCand && !inTarget) score -= 42;
    else if (inCand && inTarget) score += 22;
  }

  const tDur = Number(targetDur) || 0;
  const cDur = Number(cand.duration) || 0;
  if (tDur > 30 && cDur > 30) {
    const diff = Math.abs(tDur - cDur);
    if (diff <= 3) score += 35;
    else if (diff <= 8) score += 20;
    else if (diff <= 15) score += 8;
    else if (diff > 45) score -= 35;
  }
  if (tDur > 45 && cDur > 0 && cDur < 35) return -500;

  return score;
}

// ---------------------------------------------------------------------------
// Same recording or not?
//
// Imported songs (Spotify, Apple Music, Deezer...) carry only a title, artist
// and length, and get matched to a YouTube upload when played. The old
// fallbacks took the best-scored hit with no floor (or anything above -500),
// so a song with no good match played a *different* song by the same artist,
// or a cover. A hit now has to be the same song: same core title, no
// cover/remix/live/slowed marker the original doesn't have, and the artist or
// the length must agree. Level 2 = clearly the original, 1 = acceptable.
// ---------------------------------------------------------------------------
const VARIANT_RE = /\b(cover|covered|karaoke|instrumental|nightcore|slowed|sped[\s-]?up|reverb|8d|remix|rmx|live|acoustic|tribute|mashup|mash[\s-]?up|medley|1[\s-]?hour|loop|bass[\s-]?boosted|lo-?fi|piano version|guitar version|unplugged|reprise|remake|parody)\b/i;

function compactName(s) {
  return String(s || '').toLowerCase()
    .replace(/\s*-\s*topic\s*$/i, '')
    .replace(/vevo\s*$/i, '')
    .replace(/[^\p{L}\p{N}]+/gu, '');
}

function mainArtistOf(artist) {
  return String(artist || '').split(/\s*(?:,|&|;|\/|\bx\b|\bfeat\.?|\bft\.?|\bwith\b)\s*/i)[0] || '';
}

// ---------------------------------------------------------------------------
// Song version instead of the music video.
//
// A music video ("Artist - Song (...) feat. @x | Official Music Video") often
// opens with a story or skit before the song. YouTube Music almost always has
// the plain song ("Song", by the artist), which starts with the music. When a
// music video is played, its song version is found once (same song, same
// artist, not longer than the video), remembered on disk, and played instead.
// ---------------------------------------------------------------------------
const MUSIC_VIDEO_RE = /official\s*(?:music\s*)?video|music\s*video|official\s*lyrics?|lyric(?:al|s)?\s*video|visuali[sz]er|\bm\/?v\b|\((?:official\s*)?video\)|\[(?:official\s*)?video\]/i;
function looksLikeMusicVideo(title) {
  return MUSIC_VIDEO_RE.test(String(title || ''));
}

const AUDIO_VERSIONS_PATH = path.join(DATA_DIR, 'audio-versions.json');
let audioVersions = null; // videoId -> { id, title, artist, thumbnail, duration } | null (none)
let audioVersionsSaveTimer = null;
function audioVersionStore() {
  if (!audioVersions) {
    audioVersions = new Map();
    try {
      const raw = JSON.parse(fs.readFileSync(AUDIO_VERSIONS_PATH, 'utf8'));
      for (const [k, v] of Object.entries(raw || {})) audioVersions.set(k, v);
    } catch (_) {}
  }
  return audioVersions;
}
function rememberAudioVersion(videoId, version) {
  const store = audioVersionStore();
  store.set(videoId, version);
  while (store.size > 3000) store.delete(store.keys().next().value);
  clearTimeout(audioVersionsSaveTimer);
  audioVersionsSaveTimer = setTimeout(() => {
    try { fs.writeFileSync(AUDIO_VERSIONS_PATH, JSON.stringify(Object.fromEntries(store))); } catch (_) {}
  }, 2000);
}

// "Nihidu Pemananda - Adarei Kiya (ආදරෙයි කියා) feat. @kaszhmira | Official Music Video" -> "Adarei Kiya"
function songNameFromVideoTitle(title, artist) {
  const t = String(title || '')
    .replace(/\([^)]*\)|\[[^\]]*\]/g, ' ')
    .replace(/\b(?:feat|ft)\.?\s+@?\S+/gi, ' ')
    .replace(/@\S+/g, ' ');
  const a = compactName(mainArtistOf(artist));
  const parts = t.split(/\s[-–—|]\s/).map((p) => p.trim()).filter(Boolean);
  const song = parts.find((p) => {
    if (MUSIC_VIDEO_RE.test(p)) return false;
    const c = compactName(p);
    return !(a && c && (c.includes(a) || a.includes(c)));
  }) || parts[0] || t;
  return song.replace(MUSIC_VIDEO_RE, ' ').replace(/\s+/g, ' ').trim();
}

async function findAudioVersion(videoId, title, artist, durationSec) {
  const store = audioVersionStore();
  if (store.has(videoId)) return store.get(videoId);
  const song = songNameFromVideoTitle(title, artist);
  if (!song) return null;
  const hits = await ytmusicSearch(`${song} ${mainArtistOf(artist)}`.trim());
  if (!Array.isArray(hits) || hits.length === 0) return null; // offline/error: try again next time
  let found = null;
  for (const c of hits) {
    if (!c || !c.id || c.id === videoId) continue;
    if (importMatchLevel(song, artist, 0, c) < 2) continue; // same song AND same artist
    const cd = Number(c.duration) || 0;
    // The song version is the video minus its intro/outro: never longer.
    if (durationSec > 30 && cd > 30 && cd !== 180 && cd > durationSec + 5) continue;
    found = { id: c.id, title: c.title, artist: c.artist, thumbnail: c.thumbnail, duration: c.duration };
    break;
  }
  rememberAudioVersion(videoId, found);
  return found;
}

// Strips "Artist - " from "Artist - Song (Official Video)" before taking the core title.
function candidateCoreTitle(title, artist) {
  const a = compactName(artist);
  let t = String(title || '').replace(/@\S+/g, ' ');
  const parts = t.split(/\s[-–—|]\s/);
  if (parts.length > 1 && a) {
    const rest = parts.filter((p) => { const c = compactName(p); return !(c && (a.includes(c) || c.includes(a))); });
    if (rest.length) t = rest.join(' ');
  }
  return songCoreTitle(t, artist);
}

function importMatchLevel(title, artist, targetDur, cand) {
  if (!cand || !cand.title) return 0;
  const tCore = songCoreTitle(title, artist);
  const cCore = candidateCoreTitle(cand.title, cand.artist);
  if (!tCore || !cCore) return 0;
  const wantText = `${title} ${artist}`;
  const candText = `${cand.title} ${cand.artist || ''}`;
  if (VARIANT_RE.test(candText) && !VARIANT_RE.test(wantText)) return 0;

  const coreEq = tCore === cCore;
  const [shorter, longer] = tCore.length <= cCore.length ? [tCore, cCore] : [cCore, tCore];
  const coreContains = !coreEq && shorter.length >= 4 && (' ' + longer + ' ').includes(' ' + shorter + ' ');
  if (!coreEq && !coreContains) return 0;

  const main = compactName(mainArtistOf(artist));
  const cArtist = compactName(cand.artist);
  const cTitle = compactName(cand.title);
  const artistOk = !!main && main !== 'unknownartist' &&
    (cArtist.includes(main) || cTitle.includes(main) || (cArtist.length >= 3 && compactName(artist).includes(cArtist)));

  const tDur = Number(targetDur) || 0;
  const cDur = Number(cand.duration) || 0;
  // ytmusicSearch fills in 180 when YouTube Music gives no length.
  const known = tDur > 30 && cDur > 30 && cDur !== 180;
  const diff = known ? Math.abs(tDur - cDur) : 0;
  const durClose = known && diff <= Math.max(5, tDur * 0.04);
  const durNear = known && diff <= Math.max(15, tDur * 0.1);
  const durFar = known && diff > Math.max(30, tDur * 0.2);
  if (durFar) return 0;

  if ((coreEq && (artistOk || durClose)) || (coreContains && artistOk && durClose)) return 2;
  if ((coreEq && (durNear || !known)) || (coreContains && artistOk && (durNear || !known))) return 1;
  return 0;
}

// Candidates that are the same song, best first (level, then score).
// Without a title to compare (bare query), falls back to a firm score floor.
function rankImportMatches(title, artist, duration, cands) {
  const list = Array.isArray(cands) ? cands : [];
  if (!songCoreTitle(title, artist)) {
    return list
      .map((c) => ({ cand: c, level: 1, score: scoreImportedCandidate(title, artist, duration, c) }))
      .filter((x) => x.score >= 40)
      .sort((a, b) => b.score - a.score);
  }
  return list
    .map((c) => ({ cand: c, level: importMatchLevel(title, artist, duration, c), score: scoreImportedCandidate(title, artist, duration, c) }))
    .filter((x) => x.level > 0)
    .sort((a, b) => (b.level - a.level) || (b.score - a.score));
}

async function handleStreamInfo(req, res, trackUrl, trackId, platform = 'youtube', title = '', artist = '', duration = 0, thumbnail = '', timeoutSec = 12) {
  artist = stripYoutubeTopic(artist);
  trackUrl = normalizeSoundCloudUrl(trackUrl);
  const parsedUrl = (req && req.url) ? url.parse(req.url, true) : { query: {} };
  const forShare = Boolean(parsedUrl.query && parsedUrl.query.forShare === '1');
  // A version the listener picked themselves (web "other versions" picker).
  const pickedScId = String((parsedUrl.query && parsedUrl.query.scId) || '').trim();
  // Declared here: it is filled inside the resolve try-block below but read
  // after it, and a block-scoped declaration there crashed the server.
  let shareWebUrl = '';
  const forceYtDlp = Boolean(parsedUrl.query && parsedUrl.query.forceYtDlp === '1');
  const quality = (parsedUrl.query && parsedUrl.query.quality) || 'medium';
  const queryQ = (parsedUrl.query && parsedUrl.query.q) ? String(parsedUrl.query.q).trim() : '';
  // A video the player just failed on: pick any other upload of the song.
  const avoidId = String((parsedUrl.query && parsedUrl.query.avoid) || '').trim();
  const notAvoided = (it) => !avoidId || !it || !it.cand || it.cand.id !== avoidId;
  let cleanId = cleanTrackId(trackId);
  if (!cleanId && trackUrl && trackUrl.includes('v=')) {
    cleanId = cleanTrackId(trackUrl.split('v=')[1].split('&')[0]);
  }
  // Chart / import ids ("it-28458050", "dz_12345678") can be 11 characters
  // too; they are only YouTube ids when the track's URL says so.
  const isRealYtId = /^[a-zA-Z0-9_-]{11}$/.test(cleanId) && (!/^(?:cand|dz|it|sp|ym)[_-]/i.test(cleanId) || String(trackUrl || '').includes('v=' + cleanId));
  if (!isRealYtId && trackUrl && /cand_|dz_|it_|sp_|ym_/i.test(trackUrl)) {
    trackUrl = '';
  }

  const isSc = platform === "soundcloud" || (trackUrl && trackUrl.includes("soundcloud.com"));
  if (isSc && (!title && !artist) && trackUrl) {
    const slugMatch = trackUrl.match(/soundcloud\.com\/[^/]+\/([^/?#]+)/);
    if (slugMatch && slugMatch[1] && slugMatch[1] !== 'sets') {
      const trackSlug = slugMatch[1];
      title = trackSlug.replace(/[-_]+/g, ' ').trim();
    }
  }

  const meta = { title, artist, duration, thumbnail };

  // A music video plays as its song version (no story intro). Decided before
  // the caches, so a video already saved on disk is not replayed either.
  let audioVersion = null;
  const preferAudio = !forShare && !pickedScId && String((parsedUrl.query && parsedUrl.query.preferAudio) || '1') !== '0';
  if (preferAudio && isRealYtId && looksLikeMusicVideo(title)) {
    audioVersion = await findAudioVersion(cleanId, title, artist, parseFloat(duration) || 0).catch(() => null);
    if (audioVersion && audioVersion.id) {
      cleanId = audioVersion.id;
      trackUrl = `https://www.youtube.com/watch?v=${audioVersion.id}`;
    } else {
      audioVersion = null;
    }
  }
  // Every success response says so, so the player can show the song's name and cover.
  if (audioVersion) {
    const origEnd = res.end.bind(res);
    res.end = (body, ...rest) => {
      if (typeof body === 'string' && body.startsWith('{"success":true')) {
        try { const o = JSON.parse(body); o.audioVersion = audioVersion; body = JSON.stringify(o); } catch (_) {}
      }
      return origEnd(body, ...rest);
    };
  }

  if (pickedScId && /^\d{4,}$/.test(pickedScId)) {
    let picked = null;
    try {
      const cid = await refreshSoundCloudClientId(false);
      const r = await fetch(`https://api-v2.soundcloud.com/tracks/${pickedScId}?client_id=${cid}`, { headers: { 'User-Agent': 'Mozilla/5.0' } });
      if (r.ok) {
        const tObj = await r.json();
        picked = await resolveScTranscodingServer(tObj, cid, true);
      }
    } catch (_) {}
    if (!picked) {
      res.writeHead(502, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'That version could not be played' }));
    }
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    return res.end(JSON.stringify({ success: true, isLocal: false, streamUrl: picked, isHls: picked.includes('.m3u8'), picked: true }));
  }

  const [cachedFile, downloadedName] = await Promise.all([
    cleanId ? findCachedFile(cleanId) : Promise.resolve(null),
    (title || artist) ? findDownloadedFile(title, artist) : Promise.resolve(null)
  ]);

  if (!forShare && cachedFile) {
    const data = {
      success: true,
      isLocal: true,
      streamUrl: `http://127.0.0.1:${PORT}/api/local-track?id=${encodeURIComponent(cleanId)}`
    };
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(data));
  }

  if (!forShare && downloadedName) {
    const data = {
      success: true,
      isLocal: true,
      isDownload: true,
      streamUrl: `http://127.0.0.1:${PORT}/api/downloaded-track?name=${encodeURIComponent(downloadedName)}`
    };
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(data));
  }

  const cacheKey = (cleanId || trackUrl || queryQ || `${artist}_${title}`).toLowerCase() + '_' + quality;
  if (!forShare && !forceYtDlp && cacheKey && (streamUrlCache.has(cacheKey) || (cleanId && streamUrlCache.has(cleanId + '_' + quality)))) {
    const cached = streamUrlCache.get(cacheKey) || (cleanId ? streamUrlCache.get(cleanId + '_' + quality) : null);
    if (cached && (Date.now() - cached.timestamp < 7200000)) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      scheduleAutoCache(trackUrl, cleanId, platform, meta);
      return res.end(JSON.stringify(cached.data));
    }
  }

  if (!forceYtDlp && streamInfoInflight.has(cacheKey)) {
    const inflightUrl = await streamInfoInflight.get(cacheKey).catch(() => null);
    if (inflightUrl) {
      const isHls = inflightUrl.includes('.m3u8');
      const proxyUrl = `http://127.0.0.1:${PORT}/api/audio-proxy?url=${encodeURIComponent(inflightUrl)}${cleanId ? '&vid=' + encodeURIComponent(cleanId) : ''}`;
      const data = { success: true, isLocal: false, streamUrl: inflightUrl, isHls, proxyUrl };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify(data));
    }
  }

  if (platform === 'youtube' && (!trackUrl || !trackUrl.startsWith('http')) && cleanId && isRealYtId) {
    trackUrl = `https://www.youtube.com/watch?v=${cleanId}`;
  }

  let streamUrl = null;
  let resolveInflight, rejectInflight;
  const inflightPromise = new Promise((res, rej) => { resolveInflight = res; rejectInflight = rej; });
  streamInfoInflight.set(cacheKey, inflightPromise);

  try {
    const isYt = platform === 'youtube' || platform === "ytmusic" || (trackUrl && (trackUrl.includes("youtube.com") || trackUrl.includes("youtu.be")));
    let ytDlpQualityFormat = 'ba[abr<=160]/bestaudio[ext=m4a]/bestaudio/best';
    if (quality === 'low') {
      ytDlpQualityFormat = 'ba[abr<=64]/worstaudio/bestaudio/best';
    } else if (quality === 'medium') {
      ytDlpQualityFormat = 'ba[abr<=160]/bestaudio[ext=m4a]/bestaudio/best';
    } else if (quality === 'high') {
      ytDlpQualityFormat = 'bestaudio[ext=m4a]/bestaudio/best';
    } else if (quality === 'max') {
      ytDlpQualityFormat = 'bestaudio/best';
    }

    const audioFormat = (forShare || platform === 'soundcloud' || isSc)
      ? "http_mp3_128/bestaudio[ext=mp3][protocol^=http][protocol!=http_dash_segments]/bestaudio[ext=m4a][protocol^=http]/bestaudio[protocol=https]/bestaudio"
      : ytDlpQualityFormat;

    const q = ((artist ? artist + ' - ' : '') + (title || '')).trim() || queryQ;

    const sendStreamResponse = (url, resolvedId = null) => {
      resolveInflight(url);
      streamInfoInflight.delete(cacheKey);
      const finalId = resolvedId || cleanId;
      if (forShare) {
        const shareWebUrl = finalId ? `https://www.youtube.com/watch?v=${finalId}` : (trackUrl || '');
        res.writeHead(200, { 'Content-Type': 'application/json' });
        return res.end(JSON.stringify({ success: true, streamUrl: url, shareWebUrl }));
      }
      const isHls = url.includes('.m3u8');
      const proxyUrl = `http://127.0.0.1:${PORT}/api/audio-proxy?url=${encodeURIComponent(url)}`;
      const data = {
        success: true,
        isLocal: false,
        streamUrl: url,
        isHls: isHls,
        proxyUrl: proxyUrl
      };
      if (resolvedId) data.resolvedId = resolvedId;
      if (cacheKey) streamUrlCache.set(cacheKey, { timestamp: Date.now(), data });
      if (finalId && finalId !== cacheKey) streamUrlCache.set(finalId, { timestamp: Date.now(), data });
      scheduleAutoCache(trackUrl || `https://www.youtube.com/watch?v=${finalId}`, finalId, 'youtube', meta);
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify(data));
    };

    // The InnerTube path is quicker but its URLs are single-use and often
    // rejected on the real playback request, which is what produced the
    // "Could not play this track, trying next..." toast. Only reach for it
    // when yt-dlp is unavailable; otherwise take the slower, reliable route
    // (and note that search results are pre-warmed, so this is usually a
    // cache hit by the time the user clicks).
    if (isRealYtId && !forceYtDlp && !hasYtDlp()) {
      try {
        streamUrl = await fetchDirectYoutubeStreamServer(cleanId, quality);
        if (streamUrl) {
          return sendStreamResponse(streamUrl);
        }
      } catch (_) {}
    }

    if (!isRealYtId && !(platform === 'soundcloud' || isSc) && q) {
      try {
        const ytmHits = await ytmusicSearch(q);
        if (Array.isArray(ytmHits) && ytmHits.length > 0) {
          const scored = rankImportMatches(title, artist, duration, ytmHits).filter(notAvoided);
          const bestHit = scored[0]?.cand;
          if (bestHit && bestHit.id) {
            streamUrl = await fetchDirectYoutubeStreamServer(bestHit.id, quality);
            if (streamUrl) {
              return sendStreamResponse(streamUrl, bestHit.id);
            }
          }
        }
      } catch (_) {}
    }

    const resolveYtCandidateStream = async (candId) => {
      if (!candId) return null;
      let s = null;
      if (!forceYtDlp) {
        try { s = await fetchDirectYoutubeStreamServer(candId, quality); } catch (_) {}
      }
      if (!s) {
        const vUrl = `https://www.youtube.com/watch?v=${candId}`;
        const clients = lastGoodYtClient
          ? [lastGoodYtClient, ...YT_PLAYER_CLIENTS.filter(c => c !== lastGoodYtClient)]
          : YT_PLAYER_CLIENTS;
        for (const client of clients) {
          if (s) break;
          try {
            const args = [
              "--no-config", "-g", "--no-warnings", "--no-playlist", "--no-check-certificates",
              "--socket-timeout", "5", "--retries", "1",
              ...(client ? ["--extractor-args", "youtube:player_client=" + client] : []),
              "-f", (forShare ? audioFormat : ytDlpQualityFormat),
              "--", vUrl
            ];
            const raw = await executeYtDlp(args, 7000);
            const lines = raw.trim().split(String.fromCharCode(10)).map(l => l.trim()).filter(l => l.startsWith("http"));
            if (lines.length > 0) {
              s = lines[0];
              lastGoodYtClient = client;
            }
          } catch (_) {}
        }
      }
      return s;
    };

    const resolveScCandidateStream = async (candUrl, candId) => {
      let s = null;
      try {
        s = await fetchDirectSoundCloudStreamServer(candUrl || candId, '');
      } catch (_) {}
      if (!s && candUrl && isSafeMediaUrl(candUrl)) {
        try {
          const args = [
            "--no-config", "-g", "--no-warnings", "--no-playlist", "--no-check-certificates",
            "--socket-timeout", "5", "--retries", "1",
            "-f", audioFormat,
            "--", candUrl
          ];
          const raw = await executeYtDlp(args, 8000);
          const lines = raw.trim().split(String.fromCharCode(10)).map(l => l.trim()).filter(l => l.startsWith("http"));
          const nonDrm = lines.find(l => !/preview|drm|cf-preview-media/i.test(l));
          if (nonDrm && !nonDrm.includes('/preview/') && !nonDrm.includes('cf-preview-media')) s = nonDrm;
        } catch (_) {}
      }
      return s;
    };

    if (platform === 'soundcloud' || isSc) {
      // If platform === 'soundcloud' (or isSc):
      // 1. Try direct SoundCloud stream (fetchDirectSoundCloudStreamServer / yt-dlp on trackUrl)
      streamUrl = await resolveScCandidateStream(trackUrl, cleanId);

      // 2. Fallback to ytmusicSearch(q) scored by scoreImportedCandidate
      if (!streamUrl && q) {
        try {
          const ytmCandidates = await ytmusicSearch(q);
          if (Array.isArray(ytmCandidates) && ytmCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, ytmCandidates).filter(notAvoided);
            for (const item of scored) {
              streamUrl = await resolveYtCandidateStream(item.cand.id);
              if (streamUrl) {
                cleanId = item.cand.id;
                break;
              }
            }
          }
        } catch (_) {}
      }

      // 3. Fallback to directYoutubeSearch(q) scored by scoreImportedCandidate
      if (!streamUrl && q) {
        try {
          const ytCandidates = await directYoutubeSearch(q, false, 15);
          if (Array.isArray(ytCandidates) && ytCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, ytCandidates).filter(notAvoided);
            for (const item of scored) {
              streamUrl = await resolveYtCandidateStream(item.cand.id);
              if (streamUrl) {
                cleanId = item.cand.id;
                break;
              }
            }
          }
        } catch (_) {}
      }
    } else if (platform === 'youtube' && isRealYtId) {
      // If platform === 'youtube' and isRealYtId:
      // 1. Try YouTube stream for cleanId (fetchDirectYoutubeStreamServer / yt-dlp)
      streamUrl = await resolveYtCandidateStream(cleanId);
      if (!streamUrl && trackUrl && isSafeMediaUrl(trackUrl) && !trackUrl.includes(cleanId)) {
        try {
          const args = [
            "--no-config", "-g", "--no-warnings", "--no-playlist", "--no-check-certificates",
            "--socket-timeout", "5", "--retries", "1",
            "-f", (forShare ? audioFormat : ytDlpQualityFormat),
            "--", trackUrl
          ];
          const raw = await executeYtDlp(args, 7000);
          const lines = raw.trim().split(String.fromCharCode(10)).map(l => l.trim()).filter(l => l.startsWith("http"));
          if (lines.length > 0) streamUrl = lines[0];
        } catch (_) {}
      }

      // 2. Fallback to ytmusicSearch(q) scored by scoreImportedCandidate
      if (!streamUrl && q) {
        try {
          const ytmCandidates = await ytmusicSearch(q);
          if (Array.isArray(ytmCandidates) && ytmCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, ytmCandidates).filter(notAvoided);
            for (const item of scored) {
              streamUrl = await resolveYtCandidateStream(item.cand.id);
              if (streamUrl) {
                cleanId = item.cand.id;
                break;
              }
            }
          }
        } catch (_) {}
      }

      // 3. Fallback to fetchDirectSoundCloudStreamServer('', q)
      if (!streamUrl && q) {
        try {
          streamUrl = await fetchDirectSoundCloudStreamServer('', q, { title, artist, expectedSec: parseFloat(duration) || 0 });
        } catch (_) {}
      }
    } else {
      // If platform === 'ytmusic' or imported from Spotify / Apple Music / Yandex / JSON (!isRealYtId or ^(sp_|it_|dz_|ym_|cand_))
      if (isRealYtId && cleanId) {
        streamUrl = await resolveYtCandidateStream(cleanId);
      }

      // Priority 1 — YouTube Music (ytmusicSearch(q)): score all candidates with scoreImportedCandidate(title, artist, duration, cand)
      // As soon as a candidate with score >= 15 is found, immediately call fetchDirectYoutubeStreamServer(bestCand.id, quality) and return the stream!
      if (!streamUrl && q) {
        try {
          const ytmCandidates = await ytmusicSearch(q);
          if (Array.isArray(ytmCandidates) && ytmCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, ytmCandidates).filter(notAvoided);
            for (const item of scored) {
              if (!forceYtDlp) {
                try {
                  streamUrl = await fetchDirectYoutubeStreamServer(item.cand.id, quality);
                } catch (_) {}
              }
              if (streamUrl) {
                cleanId = item.cand.id;
                break;
              }
            }
            if (!streamUrl) {
              for (const item of scored.slice(0, 2)) {
                streamUrl = await resolveYtCandidateStream(item.cand.id);
                if (streamUrl) {
                  cleanId = item.cand.id;
                  break;
                }
              }
            }
          }
        } catch (_) {}
      }

      // Priority 2 — YouTube (directYoutubeSearch(q, false, 15)): only if ytmusicSearch + fetchDirectYoutubeStreamServer did not yield a stream
      if (!streamUrl && q) {
        try {
          const ytCandidates = await directYoutubeSearch(q, false, 15);
          if (Array.isArray(ytCandidates) && ytCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, ytCandidates).filter(notAvoided);
            for (const item of scored) {
              if (!forceYtDlp) {
                try {
                  streamUrl = await fetchDirectYoutubeStreamServer(item.cand.id, quality);
                } catch (_) {}
              }
              if (streamUrl) {
                cleanId = item.cand.id;
                break;
              }
            }
            if (!streamUrl) {
              for (const item of scored.slice(0, 2)) {
                streamUrl = await resolveYtCandidateStream(item.cand.id);
                if (streamUrl) {
                  cleanId = item.cand.id;
                  break;
                }
              }
            }
          }
        } catch (_) {}
      }

      // Priority 3 — SoundCloud (fetchSoundCloudSearch(q, 10)): only if ytmusic and youtube did not yield a stream
      if (!streamUrl && q) {
        try {
          const scCandidates = await fetchSoundCloudSearch(q, 10);
          if (Array.isArray(scCandidates) && scCandidates.length > 0) {
            const scored = rankImportMatches(title, artist, duration, scCandidates);
            for (const item of scored) {
              streamUrl = await resolveScCandidateStream(item.cand.url, item.cand.id);
              if (streamUrl) break;
            }
          }
          if (!streamUrl) {
            streamUrl = await fetchDirectSoundCloudStreamServer('', q, { title, artist, expectedSec: parseFloat(duration) || 0 });
          }
        } catch (_) {}
      }
    }


    if (forShare && (!streamUrl || streamUrl.includes('.m3u8')) && (title || artist)) {
      try {
        const rawYt = await executeYtDlp([
          '--no-config', '--no-warnings', '--no-playlist',
          '--extractor-args', 'youtube:player_client=android',
          '--print', '%(webpage_url)s\n%(url)s',
          '-f', 'bestaudio[ext=m4a]/bestaudio',
          'ytsearch1:' + ((artist ? artist + ' - ' : '') + title).trim() + ' audio'
        ], 10000);
        const lines = rawYt.trim().split(String.fromCharCode(10)).map(l => l.trim()).filter(Boolean);
        if (lines.length >= 2) {
          shareWebUrl = lines[0];
          streamUrl = lines[1];
        } else if (lines.length === 1) {
          if (lines[0].startsWith('http') && (lines[0].includes('youtube.com') || lines[0].includes('youtu.be'))) {
            shareWebUrl = lines[0];
          } else if (lines[0].startsWith('http')) {
            streamUrl = lines[0];
          }
        }
      } catch (e) {}
    }
    if (forShare && !shareWebUrl) {
      if (trackUrl && (trackUrl.includes('youtube.com') || trackUrl.includes('youtu.be'))) {
        shareWebUrl = trackUrl;
      } else if (cleanId && isYt) {
        shareWebUrl = `https://www.youtube.com/watch?v=${cleanId}`;
      }
    }

    resolveInflight(streamUrl);
  } catch (e) {
    rejectInflight(e);
  } finally {
    streamInfoInflight.delete(cacheKey);
  }

  if (forShare) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({
      success: true,
      streamUrl: streamUrl || '',
      shareWebUrl: shareWebUrl || ''
    }));
  }

  if (!streamUrl) {
    try { logger.error('Stream resolve failed: ' + (title || trackUrl)); } catch (_) {}
    res.writeHead(500, { 'Content-Type': 'application/json' });
    // The web build only plays a matching original recording, never a cover,
    // so say plainly when none was found.
    return res.end(JSON.stringify({ success: false, error: WEB_MODE ? "The original recording of this song isn't available in the web version" : 'could not extract audio stream' }));
  }

  const isHls = streamUrl.includes('.m3u8');
  // Carry the video id so the proxy can re-resolve this stream itself if the
  // link has gone stale by the time playback actually starts.
  const vidForProxy = cleanId || extractYtIdFromAny(trackUrl || '') || '';
  const proxyUrl = `http://127.0.0.1:${PORT}/api/audio-proxy?url=${encodeURIComponent(streamUrl)}${vidForProxy ? '&vid=' + encodeURIComponent(vidForProxy) : ''}`;
  const data = {
    success: true,
    isLocal: false,
    streamUrl: streamUrl,
    isHls: isHls,
    proxyUrl: proxyUrl
  };

  if (cacheKey) streamUrlCache.set(cacheKey, { timestamp: Date.now(), data });
  if (cleanId && cleanId !== cacheKey) streamUrlCache.set(cleanId, { timestamp: Date.now(), data });
  // The disk copy is stored under cleanId, so download exactly that video. When
  // a lookup replaced the id, trackUrl still pointed at the old video, and its
  // audio was then cached (and replayed for good) under the new song's id.
  const autoCacheUrl = (/^[a-zA-Z0-9_-]{11}$/.test(cleanId) && !/^(?:cand|dz|it|sp|ym)[_-]/i.test(cleanId))
    ? `https://www.youtube.com/watch?v=${cleanId}`
    : trackUrl;
  scheduleAutoCache(autoCacheUrl, cleanId, platform, meta);

  res.writeHead(200, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(data));
}

function upgradeArtworkUrl(u) {
  if (!u || typeof u !== 'string') return '';
  return u
    .replace(new RegExp('\\/(\\d{2,3})x(\\d{2,3})(bb|cc|sr)?\\.(jpg|png|webp)', 'i'), '/1200x1200bb.$4')
    .replace(new RegExp('\\/picture\\/([^/]+)\\/\\d+x\\d+-', 'i'), '/picture/$1/1000x1000-')
    .replace(new RegExp('=w\\d+-h\\d+[^&?]*', 'i'), '=w1400-h1400-l90-rj')
    .replace(new RegExp('-(?:large|t500x500|crop)\\.(jpg|png)', 'i'), '-t1080x1080.$1');
}

function fetchHighResArtistPhoto(artistName) {
  return new Promise((resolve) => {
    const q = encodeURIComponent(artistName + ' photos');
    const reqUrl = 'https://www.bing.com/images/search?q=' + q + '&qft=+filterui:imagesize-large&form=IRFLTR';
    const req = https.get(reqUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
        'Accept-Language': 'en-US,en;q=0.9'
      },
      timeout: 4500
    }, (res) => {
      let html = '';
      res.on('data', chunk => { if (html.length < 250000) html += chunk; });
      res.on('end', () => {
        try {
          const re = new RegExp('murl(?:&quot;|")\\s*:\\s*(?:&quot;|")(https?:\\/\\/[^"&]+?\\.(?:jpg|jpeg|png|webp))', 'gi');
          let m;
          while ((m = re.exec(html)) !== null) {
            const url = m[1];
            if (url && !/logo|icon|sprite|avatar_default|placeholder/i.test(url)) return resolve(url);
          }
        } catch (_) {}
        resolve('');
      });
    });
    req.on('error', () => resolve(''));
    req.on('timeout', () => { req.destroy(); resolve(''); });
  });
}

async function fetchItunesArtistAlbums(artistName) {
  if (!artistName || !artistName.trim()) return [];
  try {
    const target = artistName.toLowerCase().trim();
    const url = `https://itunes.apple.com/search?term=${encodeURIComponent(artistName)}&entity=album&limit=35`;
    const data = await fetchItunesJson(url);
    const results = (data && Array.isArray(data.results)) ? data.results : [];
    return results
      .filter(r => r && String(r.artistName || '').toLowerCase().trim() === target && (r.trackCount || 0) >= 2)
      .map(r => ({
        id: String(r.collectionId),
        title: r.collectionName,
        artist: r.artistName,
        cover: upgradeArtworkUrl(r.artworkUrl100 || ''),
        year: r.releaseDate ? r.releaseDate.slice(0, 4) : '',
        trackCount: r.trackCount || 0,
        source: 'itunes'
      }));
  } catch (e) {
    return [];
  }
}

async function fetchMusicBio(artistName) {
  const clean = (artistName || '').trim();
  if (!clean) return '';

  try {
    const lfmUrl = `https://ws.audioscrobbler.com/2.0/?method=artist.getinfo&artist=${encodeURIComponent(clean)}&api_key=4cb074e4b8ec4ee9ad3eb37d6f7eb240&format=json`;
    const lfmData = await httpGetJson(lfmUrl, 3500);
    const bioSummary = lfmData?.artist?.bio?.summary || lfmData?.artist?.bio?.content || '';
    if (bioSummary) {
      const cleanBio = bioSummary.replace(/<[^>]*>/g, '').replace(/\s*Read more on Last\.fm.*/i, '').trim();
      if (cleanBio.length > 20) return cleanBio;
    }
  } catch (_) {}

  const cleanLower = clean.toLowerCase();
  const isRu = /[а-яё]/i.test(clean) || clean.toUpperCase() === 'FACE';
  const wikiHost = isRu ? 'ru.wikipedia.org' : 'en.wikipedia.org';
  const queryTerm = isRu ? `${clean} (рэпер OR музыкант OR певец OR группа)` : `${clean} (musician OR rapper OR singer OR band OR music)`;

  try {
    const searchUrl = `https://${wikiHost}/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(queryTerm)}&utf8=&format=json`;
    const searchData = await httpGetJson(searchUrl, 3500);
    const searchHits = searchData?.query?.search || [];
    for (const hit of searchHits.slice(0, 3)) {
      if (!hit || !hit.title) continue;
      const titleLower = hit.title.toLowerCase();
      if (!titleLower.startsWith(cleanLower)) continue;
      if (/list of |discography|may refer to/i.test(titleLower)) continue;

      const summaryUrl = `https://${wikiHost}/api/rest_v1/page/summary/${encodeURIComponent(hit.title)}`;
      const summaryData = await httpGetJson(summaryUrl, 3500);
      if (summaryData && summaryData.extract) {
        const ext = summaryData.extract;
        const sumTitle = (summaryData.title || '').toLowerCase();
        if (!sumTitle.startsWith(cleanLower)) continue;
        if (/list of |discography|may refer to/i.test(sumTitle) || /list of |discography|may refer to/i.test(ext)) continue;
        if (!/ammunition|cartridge|human face|anatomy|organism/i.test(ext)) {
          return ext;
        }
      }
    }
  } catch (_) {}

  return '';
}

async function fetchArtistInfo(artistName, hintTrack = '') {
  const cleanName = (artistName || '').replace(/ - Topic|VEVO|Official|Records/gi, '').trim();
  if (!cleanName) {
    return { name: '', bio: '', avatar: '', banner: '', albums: [], isVerified: false, isKnownArtist: false, fans: 0, monthlyListeners: '', tracks: [] };
  }
  const norm = (s) => (s || '').toLowerCase().trim();
  const normClean = norm(cleanName);
  const cacheKey = (cleanName + '::' + (hintTrack || '')).toLowerCase();
  if (artistCache.has(cacheKey)) return artistCache.get(cacheKey);

  let bio = '';
  let avatar = '';
  let banner = '';
  let isVerified = false;
  let isKnownArtist = false;
  let fansCount = 0;
  let monthlyListeners = '';
  let tracks = [];
  let albums = [];
  let resolvedName = cleanName;

  let artistMatch = null;
  try {
    const dzSearchUrl = `https://api.deezer.com/search/artist?q=${encodeURIComponent(cleanName)}&limit=10`;
    const dzRes = await new Promise((resolve) => {
      https.get(dzSearchUrl, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 4500 }, (dRes) => {
        let d = '';
        dRes.on('data', c => d += c);
        dRes.on('end', () => {
          try { resolve(JSON.parse(d)); } catch (_) { resolve(null); }
        });
      }).on('error', () => resolve(null));
    });

    const candidates = (dzRes && Array.isArray(dzRes.data)) ? dzRes.data : [];
    const matchingCandidates = candidates.filter(c => c && norm(c.name) === normClean);

    if (matchingCandidates.length === 1) {
      artistMatch = matchingCandidates[0];
    } else if (matchingCandidates.length > 1) {
      if (hintTrack) {
        const cleanHint = cleanTitleForMatching(hintTrack);
        for (const cand of matchingCandidates) {
          try {
            const candTop = await new Promise((resolve) => {
              https.get(`https://api.deezer.com/artist/${cand.id}/top?limit=25`, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 4000 }, (tRes) => {
                let d = '';
                tRes.on('data', c => d += c);
                tRes.on('end', () => {
                  try { resolve(JSON.parse(d)); } catch (_) { resolve(null); }
                });
              }).on('error', () => resolve(null));
            });
            const topList = (candTop && Array.isArray(candTop.data)) ? candTop.data : [];
            const hasMatch = topList.some(t => {
              const cTit = cleanTitleForMatching(t.title);
              return cTit && cleanHint && (cTit.includes(cleanHint) || cleanHint.includes(cTit));
            });
            if (hasMatch) {
              artistMatch = cand;
              break;
            }
          } catch (_) {}
        }
      }
      if (!artistMatch) {
        artistMatch = matchingCandidates[0];
      }
    } else if (candidates.length > 0 && norm(candidates[0].name).includes(normClean)) {
      artistMatch = candidates[0];
    }
  } catch (_) {}

  if (artistMatch && artistMatch.id) {
    resolvedName = artistMatch.name || cleanName;
    avatar = artistMatch.picture_xl || artistMatch.picture_big || artistMatch.picture_medium || '';
    banner = avatar;
    fansCount = artistMatch.nb_fan || 0;
    isKnownArtist = true;
    isVerified = fansCount > 30000;

    try {
      const topData = await new Promise((resolve) => {
        https.get(`https://api.deezer.com/artist/${artistMatch.id}/top?limit=100`, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 5000 }, (res) => {
          let d = '';
          res.on('data', c => d += c);
          res.on('end', () => {
            try { resolve(JSON.parse(d)); } catch (_) { resolve(null); }
          });
        }).on('error', () => resolve(null));
      });

      if (topData && Array.isArray(topData.data)) {
        const filtered = topData.data.filter(t => t && (t.artist?.id === artistMatch.id || (t.contributors || []).some(c => c && c.id === artistMatch.id)));
        tracks = filtered.map(item => {
          const dur = item.duration || 180;
          const cover = item.album?.cover_xl || item.album?.cover_big || item.album?.cover_medium || avatar;
          return {
            id: `dz_${item.id}`,
            title: item.title || 'untitled',
            artist: item.artist?.name || resolvedName,
            duration: dur,
            durationMs: dur * 1000,
            thumbnail: cover,
            url: `https://www.youtube.com/results?search_query=${encodeURIComponent((item.artist?.name || resolvedName) + ' - ' + (item.title || '') + ' official audio')}`,
            searchQuery: `${item.artist?.name || resolvedName} - ${item.title || ''} official audio`,
            platform: 'youtube',
            isCached: false,
            isExplicit: Boolean(item.explicit_lyrics || item.explicit_content_lyrics === 1 || item.explicit_content_lyrics || isTextExplicit(item.title || ''))
          };
        });
      }

      const albData = await new Promise((resolve) => {
        https.get(`https://api.deezer.com/artist/${artistMatch.id}/albums?limit=40`, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 4500 }, (res) => {
          let d = '';
          res.on('data', c => d += c);
          res.on('end', () => {
            try { resolve(JSON.parse(d)); } catch (_) { resolve(null); }
          });
        }).on('error', () => resolve(null));
      });
      if (albData && Array.isArray(albData.data)) {
        albums = albData.data
          .filter(a => a && a.title && (a.artist?.id === artistMatch.id || norm(a.artist?.name || artistMatch.name) === normClean))
          .map(a => ({
            id: String(a.id),
            title: a.title,
            artist: artistMatch.name,
            cover: upgradeArtworkUrl(a.cover_xl || a.cover_big || a.cover_medium || ''),
            year: a.release_date ? a.release_date.slice(0, 4) : '',
            trackCount: a.nb_tracks || 0,
            source: 'deezer'
          }));
      }
    } catch (_) {}
  } else {
    const ytmTracks = await searchYtmTracks(cleanName, 25).catch(() => []);
    const filteredYtm = (ytmTracks || []).filter(t => {
      const a = (t.artist || '').toLowerCase().trim();
      const target = cleanName.toLowerCase().trim();
      if (a === target) return true;
      const tokens = a.split(/[,&\/]|feat\.?|ft\.?/i).map(s => s.trim());
      return tokens.includes(target);
    });
    if (filteredYtm.length >= 4) {
      tracks = filteredYtm;
    }

    if (tracks.length < 4) {
      try {
        const itunesSearchSongsUrl = `https://itunes.apple.com/search?term=${encodeURIComponent(cleanName)}&entity=song&limit=30`;
        const itunesSongsData = await fetchItunesJson(itunesSearchSongsUrl).catch(() => null);
        if (itunesSongsData && Array.isArray(itunesSongsData.results)) {
          const itTracks = itunesSongsData.results
            .filter(item => item && item.wrapperType === 'track')
            .map(item => {
              const dur = Math.round((item.trackTimeMillis || 0) / 1000);
              const cover = item.artworkUrl100 ? item.artworkUrl100.replace('100x100', '600x600') : '';
              return {
                id: `it_${item.trackId}`,
                title: item.trackName || 'untitled',
                artist: item.artistName || resolvedName,
                duration: dur,
                durationMs: item.trackTimeMillis || dur * 1000,
                thumbnail: cover,
                url: `https://www.youtube.com/results?search_query=${encodeURIComponent((item.artistName || resolvedName) + ' - ' + (item.trackName || '') + ' official audio')}`,
                searchQuery: `${item.artistName || resolvedName} - ${item.trackName || ''} official audio`,
                platform: 'youtube',
                isCached: false,
                isExplicit: Boolean(item.trackExplicitness === 'explicit' || isTextExplicit(item.trackName || ''))
              };
            });
          if (itTracks.length > 0) {
            tracks = itTracks;
          }
        }
      } catch (_) {}
    }

    if (tracks.length < 4) {
      try {
        const directResults = await directYoutubeSearch(`${cleanName} official audio`, true).catch(() => []);
        if (directResults && directResults.length > 0) {
          tracks = directResults;
        }
      } catch (_) {}
    }
  }

  bio = await fetchMusicBio(cleanName);

  try {
    const hdPhoto = await fetchHighResArtistPhoto(resolvedName);
    if (hdPhoto) {
      if (!avatar) avatar = hdPhoto;
      banner = hdPhoto;
    }
  } catch (_) {}

  const result = {
    name: resolvedName,
    bio: (bio || '').trim(),
    avatar: avatar || (tracks[0] ? tracks[0].thumbnail : ''),
    banner: banner || avatar || (tracks[0] ? tracks[0].thumbnail : ''),
    albums: albums,
    isVerified: isVerified,
    isKnownArtist: isKnownArtist,
    fans: fansCount,
    monthlyListeners: monthlyListeners,
    tracks: tracks.slice(0, 100)
  };

  artistCache.set(cacheKey, result);
  boundMap(artistCache, 35);
  return result;
}

async function handleLocalTrack(req, res, trackId) {
  const cleanId = cleanTrackId(trackId);
  const filePath = await findCachedFile(cleanId);

  if (!filePath) {
    res.writeHead(404);
    return res.end('File not found in local cache');
  }

  try {
    const stat = await fs.promises.stat(filePath);
    const fileSize = stat.size;
    const range = req.headers.range;

    const ext = path.extname(filePath).toLowerCase();
    const mimeTypes = {
      '.opus': 'audio/ogg; codecs=opus',
      '.webm': 'audio/webm',
      '.m4a': 'audio/mp4',
      '.mp3': 'audio/mpeg'
    };
    const contentType = mimeTypes[ext] || 'audio/mpeg';

    if (range) {
      const parsed = parseByteRange(range, fileSize);
      if (!parsed) {
        res.writeHead(416, { 'Content-Range': `bytes */${fileSize}` });
        res.end();
        return;
      }
      const { start, end } = parsed;
      const chunksize = (end - start) + 1;
      const file = fs.createReadStream(filePath, { start, end });
      const head = {
        'Content-Range': `bytes ${start}-${end}/${fileSize}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': chunksize,
        'Content-Type': contentType,
      };
      res.writeHead(206, head);
      streamFileToResponse(file, res);
    } else {
      const head = {
        'Content-Length': fileSize,
        'Content-Type': contentType,
        'Accept-Ranges': 'bytes'
      };
      res.writeHead(200, head);
      streamFileToResponse(fs.createReadStream(filePath), res);
    }
  } catch (e) {
    res.writeHead(500);
    res.end('Error reading local file');
  }
}

const LIBRARY_MIME_TYPES = {
  '.mp3': 'audio/mpeg',
  '.wav': 'audio/wav',
  '.flac': 'audio/flac',
  '.opus': 'audio/ogg; codecs=opus',
  '.ogg': 'audio/ogg',
  '.oga': 'audio/ogg',
  '.m4a': 'audio/mp4',
  '.aac': 'audio/aac',
  '.webm': 'audio/webm',
  '.weba': 'audio/webm'
};

async function handleLibraryFile(req, res, trackId) {
  const item = libraryIndex[trackId];
  if (!item || !item.file) {
    res.writeHead(404);
    return res.end('File not found in library');
  }

  const filePath = path.join(LIBRARY_DIR, item.file);
  try {
    const stat = await fs.promises.stat(filePath);
    const fileSize = stat.size;
    const range = req.headers.range;

    const ext = path.extname(filePath).toLowerCase();
    const contentType = LIBRARY_MIME_TYPES[ext] || 'audio/mpeg';

    if (range) {
      const parsed = parseByteRange(range, fileSize);
      if (!parsed) {
        res.writeHead(416, { 'Content-Range': `bytes */${fileSize}` });
        res.end();
        return;
      }
      const { start, end } = parsed;
      const chunksize = (end - start) + 1;
      const file = fs.createReadStream(filePath, { start, end });
      const head = {
        'Content-Range': `bytes ${start}-${end}/${fileSize}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': chunksize,
        'Content-Type': contentType,
      };
      res.writeHead(206, head);
      streamFileToResponse(file, res);
    } else {
      const head = {
        'Content-Length': fileSize,
        'Content-Type': contentType,
        'Accept-Ranges': 'bytes'
      };
      res.writeHead(200, head);
      streamFileToResponse(fs.createReadStream(filePath), res);
    }
  } catch (e) {
    res.writeHead(404);
    res.end('File not found in library');
  }
}

// Downloads carry their cover (ID3 APIC, written when the file is encoded)
// and their length in the file itself. Only the tag and the first audio frame
// are read, never the whole file; results are kept per name+size+mtime.
const downloadTagCache = new Map();
async function readDownloadTags(filePath, stat) {
  const key = filePath + '|' + stat.size + '|' + stat.mtimeMs;
  const hit = downloadTagCache.get(key);
  if (hit) return hit;
  const out = { cover: null, duration: 0 };
  let fh = null;
  try {
    fh = await fs.promises.open(filePath, 'r');
    const head = Buffer.alloc(10);
    await fh.read(head, 0, 10, 0);
    let audioStart = 0;
    if (head.toString('latin1', 0, 3) === 'ID3') {
      const ver = head[3];
      const tagSize = ((head[6] & 127) << 21) | ((head[7] & 127) << 14) | ((head[8] & 127) << 7) | (head[9] & 127);
      audioStart = 10 + tagSize + ((head[5] & 0x10) ? 10 : 0);
      if (tagSize > 0 && tagSize < 16 * 1024 * 1024 && (ver === 3 || ver === 4)) {
        const tag = Buffer.alloc(tagSize);
        await fh.read(tag, 0, tagSize, 10);
        let i = 0;
        while (i + 10 <= tag.length) {
          const id = tag.toString('latin1', i, i + 4);
          if (!/^[A-Z0-9]{4}$/.test(id)) break;
          const size = ver === 4
            ? ((tag[i + 4] & 127) << 21) | ((tag[i + 5] & 127) << 14) | ((tag[i + 6] & 127) << 7) | (tag[i + 7] & 127)
            : tag.readUInt32BE(i + 4);
          const body = i + 10;
          if (size <= 0 || body + size > tag.length) break;
          if (id === 'APIC' && !out.cover) {
            // encoding, mime\0, picture type, description\0 (\0\0 in UTF-16), data
            const enc = tag[body];
            let p = body + 1;
            const mimeEnd = tag.indexOf(0, p);
            if (mimeEnd > 0 && mimeEnd < body + size) {
              const mime = tag.toString('latin1', p, mimeEnd) || 'image/jpeg';
              p = mimeEnd + 2; // past the \0 and the picture type
              if (enc === 1 || enc === 2) {
                while (p + 1 < body + size && !(tag[p] === 0 && tag[p + 1] === 0)) p += 2;
                p += 2;
              } else {
                while (p < body + size && tag[p] !== 0) p++;
                p += 1;
              }
              if (p < body + size) {
                out.cover = { offset: 10 + p, length: body + size - p, mime: /^image\//.test(mime) ? mime : 'image/' + mime.replace(/[^a-z]/gi, '').toLowerCase() };
              }
            }
          }
          i = body + size;
        }
      }
    }
    // Length: the Xing/Info frame count when the encoder wrote one, otherwise
    // the size at the first frame's bitrate (the encoder writes constant bitrate).
    if (path.extname(filePath).toLowerCase() === '.mp3') {
      const fr = Buffer.alloc(200);
      const { bytesRead } = await fh.read(fr, 0, 200, audioStart);
      let j = 0;
      while (j + 4 <= bytesRead && !(fr[j] === 0xff && (fr[j + 1] & 0xe0) === 0xe0)) j++;
      if (j + 4 <= bytesRead) {
        const v = (fr[j + 1] >> 3) & 3;           // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        const brIdx = (fr[j + 2] >> 4) & 15;
        const srIdx = (fr[j + 2] >> 2) & 3;
        const mono = ((fr[j + 3] >> 6) & 3) === 3;
        const rates = { 3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000] }[v];
        const brs = v === 3
          ? [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320]
          : [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160];
        const sr = rates && rates[srIdx];
        const spf = v === 3 ? 1152 : 576;
        if (sr) {
          const side = v === 3 ? (mono ? 17 : 32) : (mono ? 9 : 17);
          const x = j + 4 + side;
          const tagName = x + 8 <= bytesRead ? fr.toString('latin1', x, x + 4) : '';
          if ((tagName === 'Xing' || tagName === 'Info') && (fr.readUInt32BE(x + 4) & 1)) {
            out.duration = Math.round(fr.readUInt32BE(x + 8) * spf / sr);
          } else if (brs[brIdx]) {
            out.duration = Math.round((stat.size - audioStart) * 8 / (brs[brIdx] * 1000));
          }
        }
      }
    }
  } catch (e) {
  } finally {
    if (fh) { try { await fh.close(); } catch (e) {} }
  }
  if (downloadTagCache.size > 2000) downloadTagCache.clear();
  downloadTagCache.set(key, out);
  return out;
}

// The cover embedded in a downloaded file, for the list and the player.
async function handleDownloadedCover(req, res, name) {
  const safeName = path.basename(String(name || ''));
  const dir = getDownloadsDir();
  const filePath = path.join(dir, safeName);
  if (!safeName || !AUDIO_EXTENSIONS.has(path.extname(safeName).toLowerCase()) || path.dirname(filePath) !== dir) {
    res.writeHead(404);
    return res.end();
  }
  try {
    const stat = await fs.promises.stat(filePath);
    const tags = await readDownloadTags(filePath, stat);
    if (!tags.cover) { res.writeHead(404); return res.end(); }
    res.writeHead(200, {
      'Content-Type': tags.cover.mime,
      'Content-Length': tags.cover.length,
      'Cache-Control': 'public, max-age=86400'
    });
    return streamFileToResponse(fs.createReadStream(filePath, { start: tags.cover.offset, end: tags.cover.offset + tags.cover.length - 1 }), res);
  } catch (e) {
    res.writeHead(404);
    return res.end();
  }
}

async function handleDownloadedTrack(req, res, name) {
  const safeName = path.basename(String(name || ''));
  const ext = path.extname(safeName).toLowerCase();
  const dir = getDownloadsDir();
  const filePath = path.join(dir, safeName);

  if (!safeName || !AUDIO_EXTENSIONS.has(ext) || path.dirname(filePath) !== dir) {
    res.writeHead(404);
    return res.end('File not found in downloads');
  }

  try {
    const stat = await fs.promises.stat(filePath);
    const fileSize = stat.size;
    const range = req.headers.range;

    const contentType = LIBRARY_MIME_TYPES[ext] || 'audio/mpeg';

    if (range) {
      const parsed = parseByteRange(range, fileSize);
      if (!parsed) {
        res.writeHead(416, { 'Content-Range': `bytes */${fileSize}` });
        res.end();
        return;
      }
      const { start, end } = parsed;
      const chunksize = (end - start) + 1;
      const file = fs.createReadStream(filePath, { start, end });
      const head = {
        'Content-Range': `bytes ${start}-${end}/${fileSize}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': chunksize,
        'Content-Type': contentType,
      };
      res.writeHead(206, head);
      streamFileToResponse(file, res);
    } else {
      const head = {
        'Content-Length': fileSize,
        'Content-Type': contentType,
        'Accept-Ranges': 'bytes'
      };
      res.writeHead(200, head);
      streamFileToResponse(fs.createReadStream(filePath), res);
    }
  } catch (e) {
    res.writeHead(404);
    res.end('File not found in downloads');
  }
}

// Ask yt-dlp (pinned to IPv4, like the proxy itself) for a fresh stream URL.
// Used when a cached googlevideo link has gone stale underneath us.
// Stale googlevideo URL -> its re-resolved replacement. The page keeps asking with the
// old URL (ranged downloads, seeks), so without this every request paid ~4s for yt-dlp.
const HEAL_TTL_MS = 20 * 60 * 1000;
const healedStreams = new Map();
function healStreamUrl(videoId, staleUrl) {
  const hit = healedStreams.get(staleUrl);
  if (hit && Date.now() - hit.at < HEAL_TTL_MS) return hit.promise;
  const promise = reresolveGoogleVideoUrl(videoId, staleUrl).catch(() => null);
  healedStreams.set(staleUrl, { at: Date.now(), promise });
  promise.then((u) => { if (!u) healedStreams.delete(staleUrl); });
  if (healedStreams.size > 200) healedStreams.delete(healedStreams.keys().next().value);
  return promise;
}

async function reresolveGoogleVideoUrl(videoId, staleUrl) {
  let id = videoId || '';
  if (!id) {
    // googlevideo links don't always carry the video id, but the cache does.
    for (const [, entry] of streamUrlCache) {
      const u = entry && entry.data && entry.data.streamUrl;
      if (u && u === staleUrl) {
        id = extractYtIdFromAny(entry.data.sourceUrl || '') || '';
        if (id) break;
      }
    }
  }
  if (!id) return null;

  // Drop every cached copy of the dead URL so the next request re-resolves too.
  for (const [key, entry] of [...streamUrlCache]) {
    const u = entry && entry.data && entry.data.streamUrl;
    if (u === staleUrl || key === id || key.startsWith(id + '_')) streamUrlCache.delete(key);
  }

  // Ask for the same itag as the dead link: same format means byte-identical data,
  // so a ranged read or a seek can carry on mid-file without mixing two encodings.
  let itag = '';
  try { itag = new URL(staleUrl).searchParams.get('itag') || ''; } catch (e) {}
  const formatArg = /^\d+$/.test(itag) ? `${itag}/bestaudio[ext=m4a]/bestaudio/best` : 'bestaudio[ext=m4a]/bestaudio/best';

  try {
    const out = await executeYtDlp(
      ['-f', formatArg, '--get-url', '--no-warnings', `https://www.youtube.com/watch?v=${id}`],
      20000
    );
    const fresh = String(out || '').trim().split('\n').map(s => s.trim()).filter(s => s.startsWith('http'))[0];
    if (fresh) return fresh;
  } catch (e) { /* fall through */ }
  // yt-dlp can be blocked outright ("Sign in to confirm you're not a bot").
  // The player-API link is single-use, but the proxy consumes it immediately,
  // so it is safe here and keeps playback going instead of skipping the song.
  try {
    return (await fetchDirectYoutubeStreamServer(id, 'medium')) || null;
  } catch (e) {
    return null;
  }
}

async function handleAudioProxy(req, res, targetUrl, retried = false) {
  if (!targetUrl) {
    res.writeHead(400);
    return res.end('Missing url');
  }
  // Already healed this link: go straight to the replacement (follow a short chain).
  for (let hop = 0; hop < 3 && !retried; hop++) {
    const healed = healedStreams.get(targetUrl);
    if (!healed || Date.now() - healed.at >= HEAL_TTL_MS) break;
    const fresh = await healed.promise;
    if (!fresh || fresh === targetUrl) break;
    targetUrl = fresh;
  }

  try {
    let parsed;
    try {
      parsed = new URL(targetUrl);
    } catch (e) {
      res.writeHead(400);
      return res.end('Invalid url');
    }
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      res.writeHead(400);
      return res.end('Unsupported protocol');
    }
    const isLocalOrPrivateName = parsed.hostname === 'localhost' || parsed.hostname.endsWith('.localhost') || parsed.hostname.endsWith('.local') || parsed.hostname.endsWith('.internal');
    if (isLocalOrPrivateName || (net.isIP(parsed.hostname) && isPrivateIp(parsed.hostname))) {
      res.writeHead(403);
      return res.end('Blocked target');
    }
    const isKnownAudioHost = /(?:^|\.)(?:googlevideo\.com|sndcdn\.com|bcbits\.com)$/i.test(parsed.hostname);
    // A public deployment must not become an open relay: only audio CDNs.
    if (WEB_MODE && !isKnownAudioHost && !/(?:^|\.)(?:dzcdn\.net|yandex\.net|yandex\.ru|itunes\.apple\.com|mzstatic\.com|soundcloud\.cloud)$/i.test(parsed.hostname)) {
      res.writeHead(403);
      return res.end('Blocked target');
    }
    if (!isKnownAudioHost && parsed.protocol !== 'https:' && (await isPrivateHost(parsed.hostname))) {
      res.writeHead(403);
      return res.end('Blocked target');
    }
    const client = parsed.protocol === 'https:' ? https : http;

    const forward = {
      host: parsed.host,
      'user-agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36'
    };
    for (const key of ['accept', 'accept-language']) {
      if (req.headers[key] !== undefined) forward[key] = req.headers[key];
    }
    if (req.headers['range'] !== undefined) {
      forward['Range'] = req.headers['range'];
      // Serverless functions are billed and time-limited per request, and an
      // open-ended "bytes=N-" from <audio> would hold one open for the whole
      // track. Serve it in bounded slices; every browser follows a 206 with
      // a Content-Range by asking for the next slice.
      if (WEB_MODE) {
        const m = /^bytes=(\d+)-(\d*)$/.exec(String(req.headers['range']).trim());
        if (m) {
          const startByte = Number(m[1]);
          const cap = startByte + WEB_PROXY_SLICE_BYTES - 1;
          const endByte = m[2] === '' ? cap : Math.min(Number(m[2]), cap);
          forward['Range'] = `bytes=${startByte}-${endByte}`;
        }
      }
    }

    if (parsed.hostname.endsWith('googlevideo.com')) {
      const cParam = parsed.searchParams.get('c') || '';
      if (cParam === 'IOS') {
        forward['user-agent'] = 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)';
      } else if (cParam === 'ANDROID_VR') {
        forward['user-agent'] = 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 14; eureka-user Build/SQ3A.220605.009.A1) gzip';
      } else if (cParam.startsWith('ANDROID')) {
        forward['user-agent'] = 'com.google.android.youtube/19.44.38 (Linux; U; Android 14) gzip';
      }
      delete forward['origin'];
      delete forward['referer'];
    }

    const proxyReq = client.request(targetUrl, {
      method: req.method,
      family: 4,
      headers: forward
    }, async (proxyRes) => {
      if (res.writableEnded) {
        proxyRes.destroy();
        return;
      }

      // A stale or IP-mismatched googlevideo URL answers 403/410 with a short
      // text body. Piping that straight through meant <audio> received
      // non-audio bytes and reported a bare "Format error", which told the
      // user nothing and burned one of the renderer's retries. Re-resolve the
      // stream once and serve that instead, so playback heals itself.
      // googlevideo often redirects to another edge. The desktop browser can
      // follow that itself (same IP); a web visitor cannot, since the link is
      // bound to this server's IP, so follow it here.
      const loc = proxyRes.headers.location;
      if (WEB_MODE && loc && [301, 302, 303, 307, 308].includes(proxyRes.statusCode) && (req._moodexHops || 0) < 5) {
        proxyRes.resume();
        req._moodexHops = (req._moodexHops || 0) + 1;
        let next = '';
        try { next = new URL(loc, targetUrl).toString(); } catch (e) {}
        if (next) return handleAudioProxy(req, res, next, retried);
      }

      const isStale = proxyRes.statusCode === 403 || proxyRes.statusCode === 410 || proxyRes.statusCode === 404;
      if (isStale && !retried && parsed.hostname.endsWith('googlevideo.com')) {
        proxyRes.resume(); // drain the error body
        // `vid` is attached when the proxy URL is built, precisely so a stale
        // link can be re-resolved without having to guess the video.
        let reqUrl = null;
        try { reqUrl = new URL(req.url, 'http://127.0.0.1'); } catch (e) {}
        const videoId = (reqUrl && reqUrl.searchParams.get('vid')) || parsed.searchParams.get('docid') || '';
        const fresh = await healStreamUrl(videoId, targetUrl);
        if (fresh && fresh !== targetUrl) {
          logger.log('INFO', `audio-proxy: ${proxyRes.statusCode} on stale URL, re-resolved ${videoId || '(unknown id)'}`);
          return handleAudioProxy(req, res, fresh, true);
        }
        if (!res.headersSent) {
          // Fail as a transport error rather than as unplayable audio, so the
          // renderer can tell "the link died" from "this file is corrupt".
          res.writeHead(502, { 'Content-Type': 'text/plain', 'Cache-Control': 'no-store' });
          res.end('Upstream rejected the stream URL (' + proxyRes.statusCode + ')');
        }
        return;
      }

      // iTunes previews are labelled audio/x-m4p, which Safari refuses to
      // play; the bytes are plain AAC in MP4.
      if (/^audio\/x-m4[ap]/i.test(String(proxyRes.headers['content-type'] || ''))) {
        proxyRes.headers['content-type'] = 'audio/mp4';
      }
      // Let the page read the total size, so downloads can fetch in fast ranged chunks.
      proxyRes.headers['access-control-expose-headers'] = 'Content-Range, Content-Length, Accept-Ranges';
      res.writeHead(proxyRes.statusCode, proxyRes.headers);
      proxyRes.on('error', () => { try { res.destroy(); } catch (e) {} });
      proxyRes.pipe(res);
    });

    proxyReq.setTimeout(60000, () => {
      proxyReq.destroy(new Error('Proxy timeout'));
    });

    proxyReq.on('error', (e) => {
      if (!res.headersSent) {
        res.writeHead(502);
        res.end('Proxy error');
      } else {
        try { res.destroy(); } catch (err) {}
      }
    });

    req.on('error', () => { try { proxyReq.destroy(); } catch (e) {} });
    // Audio range requests are GET/HEAD and carry no body. Only pipe when there
    // actually is one - on the self-healing retry the original request stream
    // has already been consumed, and re-piping it would throw.
    if (req.method === 'GET' || req.method === 'HEAD' || req.readableEnded) {
      proxyReq.end();
    } else {
      req.pipe(proxyReq);
    }
  } catch (e) {
    if (!res.headersSent) {
      res.writeHead(500);
      res.end('Proxy failed');
    }
  }
}

function defaultDownloadsDir() {
  // Android passes the public Download/Melodix folder.
  if (process.env.MOODEX_DOWNLOADS_DIR) return process.env.MOODEX_DOWNLOADS_DIR;
  try { return require('electron').app.getPath('downloads'); } catch (e) { return path.join(os.homedir(), 'Downloads'); }
}

function getDownloadsDir() {
  const dir = resolveDownloadDir() || defaultDownloadsDir();
  if (!fs.existsSync(dir)) {
    try { fs.mkdirSync(dir, { recursive: true }); } catch (e) {}
  }
  return dir;
}

function sanitizeFilename(str) {
  return (str || 'track')
  .replace(/[<>:"/\\|?*]/g, '')
  .replace(/\s+/g, ' ')
  .trim();
}

const AUDIO_EXTENSIONS = new Set(['.mp3', '.m4a', '.flac', '.opus', '.wav', '.ogg', '.oga', '.aac', '.webm', '.weba']);

let downloadsIndex = null;
let downloadsIndexBuiltAt = 0;
const DOWNLOADS_INDEX_TTL = 15000;

async function buildDownloadsIndex() {
  const dir = getDownloadsDir();
  const map = new Map();
  try {
    const entries = await fs.promises.readdir(dir, { withFileTypes: true });
    for (const entry of entries) {
      if (!entry.isFile()) continue;
      const ext = path.extname(entry.name).toLowerCase();
      if (!AUDIO_EXTENSIONS.has(ext)) continue;
      const base = entry.name.slice(0, entry.name.length - ext.length).toLowerCase();
      if (base) map.set(base, entry.name);
    }
  } catch (e) {}
  downloadsIndex = map;
  downloadsIndexBuiltAt = Date.now();
  return map;
}

async function findDownloadedFile(title, artist) {
  if (!title && !artist) return null;
  if (!downloadsIndex || Date.now() - downloadsIndexBuiltAt > DOWNLOADS_INDEX_TTL) {
    await buildDownloadsIndex();
  }
  const key = `${sanitizeFilename(artist || 'unknown artist')} - ${sanitizeFilename(title || 'untitled')}`.toLowerCase();
  return downloadsIndex.get(key) || null;
}

async function cleanupDownloadArtifacts(dir, beforeSet, baseName, videoId, chosenExt, keepSuccessFile) {
  try {
    const afterFiles = await fs.promises.readdir(dir);
    const trashExts = new Set(['.webp', '.webm', '.part', '.ytdl', '.temp', '.jpg', '.jpeg', '.png', '.json', '.vtt', '.m4a', '.opus', '.mp4']);
    const chosenExtWithDot = '.' + chosenExt.toLowerCase();

    for (const f of afterFiles) {
      if (beforeSet.has(f)) continue;

      const fileExt = path.extname(f).toLowerCase();
      const belongs = f.startsWith(baseName) || (videoId && f.includes(videoId));
      if (!belongs) continue;

      if (keepSuccessFile && f === `${baseName}${chosenExtWithDot}`) {
        continue;
      }

      if (trashExts.has(fileExt) || !keepSuccessFile) {
        if (fileExt === chosenExtWithDot && keepSuccessFile) {
          continue;
        }
        try {
          await fs.promises.unlink(path.join(dir, f));
        } catch (_) {}
      }
    }
  } catch (_) {}
}

async function downloadCoverTemp(thumbUrl, tmpDir) {
  if (!thumbUrl || typeof thumbUrl !== 'string') return null;
  const targetUrl = upgradeArtworkUrl(thumbUrl) || thumbUrl;
  if (!targetUrl) return null;
  const coverTmp = path.join(tmpDir, 'cover_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8) + '.jpg');
  try {
    if (/^https?:\/\//i.test(targetUrl)) {
      const resp = await fetch(targetUrl, { signal: AbortSignal.timeout(10000) });
      if (!resp.ok) return null;
      const buf = Buffer.from(await resp.arrayBuffer());
      if (!buf || buf.length < 32) return null;
      await fs.promises.writeFile(coverTmp, buf);
      return coverTmp;
    } else if (fs.existsSync(targetUrl)) {
      await fs.promises.copyFile(targetUrl, coverTmp);
      return coverTmp;
    }
  } catch (err) {
    try { if (fs.existsSync(coverTmp)) await fs.promises.unlink(coverTmp); } catch (_) {}
  }
  return null;
}

async function handleDownload(req, res, trackUrl, title, artist, format = 'mp3', quality = '0', startParam = null, endParam = null, raw = false, trackId = null, streamUrlParam = null) {
  trackUrl = normalizeSoundCloudUrl(trackUrl);
  if (!trackUrl && (!title || !artist)) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'missing track information' }));
  }

  let start = null;
  if (startParam !== null && startParam !== undefined && startParam !== '') {
    const n = typeof startParam === 'number' ? startParam : parseFloat(startParam);
    if (!isNaN(n)) start = Math.max(0, n);
  }
  let end = null;
  if (endParam !== null && endParam !== undefined && endParam !== '') {
    const n = typeof endParam === 'number' ? endParam : parseFloat(endParam);
    if (!isNaN(n)) end = Math.max(0, n);
  }

  const trimArgs = [];
  if (start !== null || end !== null) {
    const s = start !== null ? start : 0;
    trimArgs.push('--postprocessor-args', 'ffmpeg:-ss ' + s + (end ? ' -to ' + end : ''));
  }

  const isRaw = Boolean(raw);
  const parsedUrl = (req && req.url) ? url.parse(req.url, true) : { query: {} };
  let downloadsDir = getDownloadsDir();
  const customDir = parsedUrl.query && parsedUrl.query.customDir;
  if (customDir) {
    try {
      if (!fs.existsSync(customDir)) {
        fs.mkdirSync(customDir, { recursive: true });
      }
      if (fs.existsSync(customDir)) {
        downloadsDir = customDir;
      }
    } catch (_) {}
  }
  const tmpDir = path.join(downloadsDir, '.tmp');
  if (!fs.existsSync(tmpDir)) {
    try { await fs.promises.mkdir(tmpDir, { recursive: true }); } catch (_) {}
  }

  const thumbUrl = parsedUrl.query && parsedUrl.query.thumbnail;
  let coverTmp = null;
  if (thumbUrl && !isRaw) {
    try {
      coverTmp = await downloadCoverTemp(thumbUrl, tmpDir);
    } catch (_) {}
  }

  const cleanTitle = sanitizeFilename(title || 'untitled');
  const cleanArtist = sanitizeFilename(artist || 'unknown artist');
  const validFormats = ['mp3', 'm4a', 'flac', 'opus', 'wav', 'ogg'];
  const safeFormat = String(format || '').toLowerCase();
  const ext = isRaw ? 'wav' : (validFormats.includes(safeFormat) ? safeFormat : 'mp3');
  const safeQuality = /^\d+$/.test(String(quality)) ? String(quality) : '0';
  const tempName = isRaw ? ('raw_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8) + '.wav') : null;
  const outFilename = isRaw ? tempName : `${cleanArtist} - ${cleanTitle}.${ext}`;
  const outPath = isRaw ? path.join(tmpDir, tempName) : path.join(downloadsDir, outFilename);
  const tempTemplate = isRaw ? path.join(tmpDir, tempName.replace(/\.wav$/, '.%(ext)s')) : path.join(downloadsDir, `${cleanArtist} - ${cleanTitle}.%(ext)s`);

  let targetUrl = trackUrl;
  if (!isSafeMediaUrl(targetUrl) || targetUrl.includes('deezer.com')) {
    targetUrl = `ytsearch1:${cleanArtist} ${cleanTitle} official audio`;
  }

  let cleanId = cleanTrackId(trackId);
  if (!cleanId && targetUrl) {
    const vidMatch = String(targetUrl).match(/(?:v=|\/embed\/|\/watch\/|youtu\.be\/|\/v\/)([a-zA-Z0-9_-]{11})/);
    if (vidMatch) cleanId = cleanTrackId(vidMatch[1]);
  }

  const downloadKey = !isRaw ? JSON.stringify([cleanId || targetUrl, cleanArtist, cleanTitle, ext, safeQuality, start, end]) : null;
  if (downloadKey && downloadInFlight.has(downloadKey)) {
    const outcome = await downloadInFlight.get(downloadKey);
    res.writeHead(outcome.status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome.body));
  }

  let resolveDownload;
  const downloadPromise = downloadKey ? new Promise(resolve => { resolveDownload = resolve; }) : null;
  if (downloadKey) downloadInFlight.set(downloadKey, downloadPromise);
  let downloadOutcome = null;
  const sendDownloadResponse = (status, body) => {
    downloadOutcome = { status, body };
    if (resolveDownload) resolveDownload(downloadOutcome);
    if (!res.writableEnded) {
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(body));
    }
  };

  try {
  const cachedFile = cleanId ? await findCachedFile(cleanId) : null;
  if (cachedFile) {
    const ffmpegBin = resolveBinary('ffmpeg');
    if (ffmpegBin) {
      const bitrateMap = { '0': '320k', '2': '256k', '4': '192k', '5': '128k' };
      const bitrate = bitrateMap[safeQuality] || '320k';
      let ffmpegArgs;
      if (coverTmp && ext === 'mp3') {
        ffmpegArgs = ['-y'];
        if (start !== null) ffmpegArgs.push('-ss', String(start));
        if (end !== null) ffmpegArgs.push('-to', String(end));
        ffmpegArgs.push('-i', cachedFile, '-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-id3v2_version', '3', '-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)', '-b:a', bitrate, '-metadata', 'title=' + (title || cleanTitle), '-metadata', 'artist=' + (artist || cleanArtist), outPath);
      } else {
        ffmpegArgs = ['-y'];
        if (start !== null) ffmpegArgs.push('-ss', String(start));
        if (end !== null) ffmpegArgs.push('-to', String(end));
        ffmpegArgs.push('-i', cachedFile);
        if (coverTmp && ['m4a', 'flac'].includes(ext)) {
          ffmpegArgs.push('-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-disposition:v:0', 'attached_pic');
        }
        if (['mp3', 'm4a', 'opus', 'ogg'].includes(ext)) {
          ffmpegArgs.push('-b:a', bitrate);
        }
        ffmpegArgs.push('-metadata', `title=${title || cleanTitle}`);
        ffmpegArgs.push('-metadata', `artist=${artist || cleanArtist}`);
        ffmpegArgs.push(outPath);
      }

      let ffmpegProc = null;
      res.on('close', () => {
        if (coverTmp) {
          try { fs.unlinkSync(coverTmp); } catch (_) {}
        }
        if (!res.writableEnded && ffmpegProc) {
          try { ffmpegProc.kill('SIGKILL'); } catch (_) {}
          try { fs.unlinkSync(outPath); } catch (_) {}
        }
      });

      try {
        await new Promise((resolve, reject) => {
          ffmpegProc = spawn(ffmpegBin, ffmpegArgs, { windowsHide: true });
          ffmpegProc.on('close', code => {
            if (code === 0) resolve();
            else reject(new Error(`ffmpeg exited with code ${code}`));
          });
          ffmpegProc.on('error', reject);
        });
        downloadsIndex = null;
        return sendDownloadResponse(200, isRaw ? {
          success: true,
          tempName: tempName
        } : {
          success: true,
          filename: outFilename,
          directory: downloadsDir
        });
      } catch (cachedErr) {
        try { await fs.promises.unlink(outPath); } catch (_) {}
      }
    }
  }

  const targetDir = isRaw ? tmpDir : downloadsDir;
  const beforeFiles = new Set(await fs.promises.readdir(targetDir).catch(() => []));
  let child = null;

  async function cleanupPartial() {
    try {
      const files = await fs.promises.readdir(targetDir);
      const prefix = isRaw ? tempName.replace(/\.wav$/, '') : `${cleanArtist} - ${cleanTitle}.`;
      for (const f of files) {
        if (beforeFiles.has(f)) continue;
        if (!f.startsWith(prefix)) continue;
        const lower = f.toLowerCase();
        if (
          lower.endsWith('.part') ||
          lower.endsWith('.ytdl') ||
          lower.endsWith('.temp') ||
          f === outFilename ||
          !res.writableEnded
        ) {
          try { await fs.promises.unlink(path.join(targetDir, f)); } catch (_) {}
        }
      }
    } catch (_) {}
  }

  res.on('close', () => {
    if (coverTmp) {
      try { fs.unlinkSync(coverTmp); } catch (_) {}
    }
    if (!res.writableEnded && child) {
      try { child.kill('SIGKILL'); } catch (e) {}
      cleanupPartial();
    }
  });

  const baseName = isRaw ? tempName.replace(/\.wav$/, '') : `${cleanArtist} - ${cleanTitle}`;
  const videoId = cleanId;

  const coverFormats = ['mp3', 'm4a', 'flac', 'opus', 'ogg'];
  const canCarryCover = !isRaw && coverFormats.includes(ext);

  const args = [
    '--no-playlist',
    '--no-check-certificates',
    '--no-warnings',
    '-x',
    '--audio-format', ext,
    '--audio-quality', safeQuality,
    '--embed-metadata',
    '-o', tempTemplate,
    '--extractor-args', 'youtube:player_client=android',
  ];
  if (canCarryCover) {
    args.push('--embed-thumbnail', '--convert-thumbnails', 'jpg');
  }
  if (trimArgs.length) {
    args.push(...trimArgs);
  }
  args.push('--', targetUrl);

  async function finalizeDownloadSuccess() {
    if (!isRaw) {
      await cleanupDownloadArtifacts(downloadsDir, beforeFiles, baseName, videoId, ext, true);
      downloadsIndex = null;
      if (coverTmp && ['mp3', 'm4a', 'flac'].includes(ext) && fs.existsSync(outPath)) {
        try {
          const embedTmp = outPath + '.cover.' + ext;
          const bitrateMap = { '0': '320k', '2': '256k', '4': '192k', '5': '128k' };
          const bitrate = bitrateMap[safeQuality] || '320k';
          const ffmpegBin = resolveBinary('ffmpeg');
          if (ffmpegBin) {
            let embedArgs;
            if (ext === 'mp3') {
              embedArgs = ['-y', '-i', outPath, '-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-id3v2_version', '3', '-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)', '-b:a', bitrate, '-metadata', 'title=' + (title || cleanTitle), '-metadata', 'artist=' + (artist || cleanArtist), embedTmp];
            } else {
              embedArgs = ['-y', '-i', outPath, '-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-disposition:v:0', 'attached_pic'];
              if (['m4a', 'opus', 'ogg'].includes(ext)) embedArgs.push('-b:a', bitrate);
              embedArgs.push('-metadata', 'title=' + (title || cleanTitle), '-metadata', 'artist=' + (artist || cleanArtist), embedTmp);
            }
            await new Promise((resolve, reject) => {
              const proc = spawn(ffmpegBin, embedArgs, { windowsHide: true });
              proc.on('close', code => (code === 0 ? resolve() : reject(new Error('ffmpeg failed ' + code))));
              proc.on('error', reject);
            });
            await fs.promises.rename(embedTmp, outPath);
          }
        } catch (_) {
          try { if (fs.existsSync(outPath + '.cover.' + ext)) await fs.promises.unlink(outPath + '.cover.' + ext); } catch (_) {}
        }
      }
    }
    return sendDownloadResponse(200, isRaw ? {
      success: true,
      tempName: tempName
    } : {
      success: true,
      filename: outFilename,
      directory: downloadsDir
    });
  }

  try {
    await executeYtDlp(args, 60000, { onChild: c => { child = c; } });
    return finalizeDownloadSuccess();
  } catch (err) {
    try { logger.error('Download primary failed: ' + (title || trackUrl), err); } catch (_) {}
    if (res.writableEnded) {
      sendDownloadResponse(500, { success: false, error: err.message });
      return;
    }

    const errMsg = (err && (err.message || String(err))) || '';
    const isRetryable = /403|not a bot|sign in to confirm|drm protected/i.test(errMsg);

    if (isRetryable && (title || artist)) {
      const q = (artist && title) ? `${artist} - ${title}` : (title || artist);
      const isSc = /soundcloud\.com|scsearch/i.test(targetUrl);
      const fallbackTarget = isSc ? `ytsearch1:${q} audio` : `scsearch1:${q}`;
      try {
        const retryArgs = [
          '--no-playlist',
          '--no-check-certificates',
          '--no-warnings',
          '-x',
          '--audio-format', ext,
          '--audio-quality', safeQuality,
          '--embed-metadata',
          '-o', tempTemplate,
          '--extractor-args', 'youtube:player_client=android',
        ];
        if (canCarryCover) {
          retryArgs.push('--embed-thumbnail', '--convert-thumbnails', 'jpg');
        }
        if (trimArgs.length) {
          retryArgs.push(...trimArgs);
        }
        retryArgs.push('--', fallbackTarget);

        await executeYtDlp(retryArgs, 60000, { onChild: c => { child = c; } });
        return finalizeDownloadSuccess();
      } catch (retryErr) {
        try { logger.error('Download fallback retry failed: ' + fallbackTarget, retryErr); } catch (_) {}
      }
    }

    if (res.writableEnded) {
      sendDownloadResponse(500, { success: false, error: err.message });
      return;
    }

    try {
      const fallbackArgs = [
        '--no-playlist',
        '--no-check-certificates',
        '--no-warnings',
        '-x',
        '--audio-format', ext,
        '--audio-quality', safeQuality,
        '--embed-metadata',
        '-o', tempTemplate,
        '--extractor-args', 'youtube:player_client=android',
      ];
      if (canCarryCover) {
        fallbackArgs.push('--embed-thumbnail', '--convert-thumbnails', 'jpg');
      }
      if (trimArgs.length) {
        fallbackArgs.push(...trimArgs);
      }
      fallbackArgs.push('--', targetUrl);

      await executeYtDlp(fallbackArgs, 60000, { onChild: c => { child = c; } });
      return finalizeDownloadSuccess();
    } catch (e2) {
      if (!isRaw) {
        await cleanupDownloadArtifacts(downloadsDir, beforeFiles, baseName, videoId, ext, false);
      } else {
        await cleanupPartial();
      }
      try { logger.error('Download failure: ' + (title || trackUrl) + ' (' + (e2.message || err.message) + ')', e2); } catch (_) {}
      sendDownloadResponse(500, { success: false, error: e2.message || err.message });
    }
  }
  } finally {
    if (coverTmp) {
      try { await fs.promises.unlink(coverTmp); } catch (_) {}
    }
    if (downloadKey && downloadInFlight.get(downloadKey) === downloadPromise) {
      downloadInFlight.delete(downloadKey);
    }
    if (resolveDownload && !downloadOutcome) {
      resolveDownload({ status: 500, body: { success: false, error: 'Download ended without a result' } });
    }
  }
}

function handleTmpFile(req, res, parsedUrl) {
  const fileName = parsedUrl.query.name || '';
  if (!/^[\w .-]+\.wav$/.test(fileName) || fileName.includes('/') || fileName.includes('\\') || fileName.includes('..')) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Invalid file name' }));
  }
  const downloadsDir = getDownloadsDir();
  const filePath = path.join(downloadsDir, '.tmp', fileName);
  if (!fs.existsSync(filePath)) {
    res.writeHead(404, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'File not found' }));
  }
  const stat = fs.statSync(filePath);
  res.writeHead(200, {
    'Content-Type': 'audio/wav',
    'Content-Length': stat.size
  });
  const stream = fs.createReadStream(filePath);
  stream.pipe(res);
  req.on('close', () => {
    if (!res.writableEnded) stream.destroy();
  });
}

async function handleEncode(req, res, parsedUrl) {
  const sourceName = parsedUrl.query.name || '';
  const title = parsedUrl.query.title || 'untitled';
  const artist = parsedUrl.query.artist || 'unknown artist';
  const format = parsedUrl.query.format || 'mp3';
  const quality = parsedUrl.query.quality || '0';

  const validFormats = ['mp3', 'm4a', 'flac', 'opus', 'wav', 'ogg'];
  const safeFormat = String(format || '').toLowerCase();
  const ext = validFormats.includes(safeFormat) ? safeFormat : 'mp3';
  const bitrateMap = {
    '0': '320k',
    '2': '256k',
    '4': '192k',
    '5': '128k',
  };
  const bitrate = bitrateMap[String(quality)] || '320k';

  let downloadsDir = getDownloadsDir();
  const customDir = parsedUrl.query && parsedUrl.query.customDir;
  if (customDir) {
    try {
      if (!fs.existsSync(customDir)) {
        fs.mkdirSync(customDir, { recursive: true });
      }
      if (fs.existsSync(customDir)) {
        downloadsDir = customDir;
      }
    } catch (_) {}
  }
  const tmpDir = path.join(downloadsDir, '.tmp');
  if (!fs.existsSync(tmpDir)) {
    try { await fs.promises.mkdir(tmpDir, { recursive: true }); } catch (_) {}
  }
  const thumbUrl = parsedUrl.query && parsedUrl.query.thumbnail;
  let coverTmp = null;
  if (thumbUrl) {
    try {
      coverTmp = await downloadCoverTemp(thumbUrl, tmpDir);
    } catch (_) {}
  }
  const cleanTitle = sanitizeFilename(title);
  const cleanArtist = sanitizeFilename(artist);
  const outFilename = `${cleanArtist} - ${cleanTitle}.${ext}`;
  const outPath = path.join(downloadsDir, outFilename);

  const renderTempName = 'render_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8) + '.wav';
  const renderTempPath = path.join(tmpDir, renderTempName);

  const MAX_BODY_SIZE = 500 * 1024 * 1024;
  let receivedBytes = 0;
  let aborted = false;

  const fileWriteStream = fs.createWriteStream(renderTempPath);

  try {
    await new Promise((resolve, reject) => {
      req.on('data', chunk => {
        receivedBytes += chunk.length;
        if (receivedBytes > MAX_BODY_SIZE) {
          aborted = true;
          try { req.destroy(new Error('Payload too large')); } catch (_) {}
          try { fileWriteStream.destroy(); } catch (_) {}
          try { fs.unlinkSync(renderTempPath); } catch (_) {}
          if (!res.writableEnded) {
            res.writeHead(413, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ success: false, error: 'WAV exceeds 300MB limit' }));
          }
          reject(new Error('Payload too large'));
          return;
        }
        fileWriteStream.write(chunk);
      });
      req.on('end', () => {
        fileWriteStream.end(() => resolve());
      });
      req.on('error', err => {
        try { fs.unlinkSync(renderTempPath); } catch (_) {}
        reject(err);
      });
      fileWriteStream.on('error', err => {
        try { fs.unlinkSync(renderTempPath); } catch (_) {}
        reject(err);
      });
    });
  } catch (readErr) {
    if (aborted) return;
    try { fs.unlinkSync(renderTempPath); } catch (_) {}
    if (!res.writableEnded) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: readErr.message || 'Failed to read audio body' }));
    }
    return;
  }

  const ffmpegBin = resolveBinary('ffmpeg');
  if (!ffmpegBin) {
    try { await fs.promises.unlink(renderTempPath); } catch (_) {}
    if (!res.writableEnded) {
      res.writeHead(500, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: 'ffmpeg not found' }));
    }
    return;
  }

  let ffmpegProc = null;
  res.on('close', () => {
    if (coverTmp) {
      try { fs.unlinkSync(coverTmp); } catch (_) {}
    }
    if (!res.writableEnded && ffmpegProc) {
      try { ffmpegProc.kill('SIGKILL'); } catch (_) {}
      try { fs.unlinkSync(renderTempPath); } catch (_) {}
      try { fs.unlinkSync(outPath); } catch (_) {}
    }
  });

  let ffmpegArgs;
  if (coverTmp && ext === 'mp3') {
    ffmpegArgs = ['-y', '-i', renderTempPath, '-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-id3v2_version', '3', '-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)', '-b:a', bitrate, '-metadata', 'title=' + title, '-metadata', 'artist=' + artist, outPath];
  } else {
    ffmpegArgs = ['-y', '-i', renderTempPath];
    if (coverTmp && ['m4a', 'flac'].includes(ext)) {
      ffmpegArgs.push('-i', coverTmp, '-map', '0:a:0', '-map', '1:v:0', '-c:v', 'mjpeg', '-disposition:v:0', 'attached_pic');
    }
    if (['mp3', 'm4a', 'opus', 'ogg'].includes(ext)) {
      ffmpegArgs.push('-b:a', bitrate);
    }
    ffmpegArgs.push('-metadata', `title=${title}`);
    ffmpegArgs.push('-metadata', `artist=${artist}`);
    ffmpegArgs.push(outPath);
  }

  try {
    await new Promise((resolve, reject) => {
      ffmpegProc = spawn(ffmpegBin, ffmpegArgs, { windowsHide: true });
      ffmpegProc.on('close', code => {
        if (code === 0) resolve();
        else reject(new Error(`ffmpeg exited with code ${code}`));
      });
      ffmpegProc.on('error', reject);
    });

    downloadsIndex = null;
    if (!res.writableEnded) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({
        success: true,
        filename: outFilename,
        directory: downloadsDir
      }));
    }
  } catch (err) {
    try { logger.error('Encode failure: ' + (title || sourceName) + ' (' + err.message + ')', err); } catch (_) {}
    try { await fs.promises.unlink(outPath); } catch (_) {}
    if (!res.writableEnded) {
      res.writeHead(500, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: err.message || 'Encoding failed' }));
    }
  } finally {
    if (coverTmp) {
      try { await fs.promises.unlink(coverTmp); } catch (_) {}
    }
    try { await fs.promises.unlink(renderTempPath); } catch (_) {}
    if (sourceName && /^[\w .-]+\.wav$/.test(sourceName)) {
      try { await fs.promises.unlink(path.join(tmpDir, sourceName)); } catch (_) {}
    }
  }
}

function sanitizeForLyrics(title, artist) {
  let cleanTitle = (title || '')
  .replace(/\[.*?\]|\(.*?\)/g, '')
  .replace(/official\s*(music)?\s*video|official\s*audio|lyrics|hd|4k|remastered|visualizer|clip\s*officiel|video\s*clip/gi, '')
  .replace(/ft\.?|feat\.?/gi, '')
  .replace(/[^\w\s\u0400-\u04FF]/gi, ' ')
  .replace(/\s+/g, ' ')
  .trim();

  let cleanArtist = (artist || '')
  .replace(/\[.*?\]|\(.*?\)/g, '')
  .replace(/- topic|vevo|records|official/gi, '')
  .replace(/[^\w\s\u0400-\u04FF]/gi, ' ')
  .replace(/\s+/g, ' ')
  .trim();

  return { cleanTitle, cleanArtist };
}

function logNetworkFailure(targetUrl) {
  try {
    const u = new URL(targetUrl);
    logger.log('warn', `${u.host}${u.pathname}`);
  } catch (_) {}
}

function fetchLyricsDirect(title, artist) {
  return new Promise((resolve) => {
    const { cleanTitle, cleanArtist } = sanitizeForLyrics(title, artist);
    const apiUrl = `https://lrclib.net/api/get?track_name=${encodeURIComponent(cleanTitle)}&artist_name=${encodeURIComponent(cleanArtist)}`;

    const req1 = https.get(apiUrl, { headers: { 'User-Agent': 'devsize/2.0' }, timeout: 8000 }, (res) => {
      let data = '';
      const dec = new StringDecoder('utf8');
      res.on('data', c => data += dec.write(c));
      res.on('end', () => {
        try {
          if (res.statusCode === 200) {
            const parsed = JSON.parse(data);
            if (parsed.instrumental) {
              return resolve({ instrumental: true, syncedLyrics: '', plainLyrics: '' });
            }
            if (parsed.syncedLyrics || parsed.plainLyrics) {
              return resolve(parsed.syncedLyrics || parsed.plainLyrics);
            }
          }
        } catch (e) {}

        const query = `${cleanArtist} ${cleanTitle}`.trim();
        const searchUrl = `https://lrclib.net/api/search?q=${encodeURIComponent(query)}`;
        const req2 = https.get(searchUrl, { headers: { 'User-Agent': 'devsize/2.0' }, timeout: 8000 }, (res2) => {
          let data2 = '';
          res2.on('data', c => data2 += c);
          res2.on('end', () => {
            try {
              const list = JSON.parse(data2);
              if (Array.isArray(list) && list.length > 0) {
                if (list[0].instrumental) {
                  return resolve({ instrumental: true, syncedLyrics: '', plainLyrics: '' });
                }
                const withSynced = list.find(item => item.syncedLyrics);
                if (withSynced) return resolve(withSynced.syncedLyrics);
                return resolve(list[0].syncedLyrics || list[0].plainLyrics || null);
              }
            } catch (e) {}
            resolve(null);
          });
        });
        req2.on('timeout', () => {
          req2.destroy();
          logNetworkFailure(searchUrl);
          resolve(null);
        });
        req2.on('error', () => {
          logNetworkFailure(searchUrl);
          resolve(null);
        });
      });
    });
    req1.on('timeout', () => {
      req1.destroy();
      logNetworkFailure(apiUrl);
      resolve(null);
    });
    req1.on('error', () => {
      logNetworkFailure(apiUrl);
      resolve(null);
    });
  });
}

function extractGeniusLyrics(html) {
  let lyrics = '';
  const marker = 'data-lyrics-container="true"';
  let pos = 0;
  while (true) {
    const idx = html.indexOf(marker, pos);
    if (idx === -1) break;
    const contentStart = html.indexOf('>', idx) + 1;
    let depth = 1;
    let cur = contentStart;
    while (depth > 0 && cur < html.length) {
      const nextOpen = html.indexOf('<div', cur);
      const nextClose = html.indexOf('</div>', cur);
      if (nextClose === -1) break;
      if (nextOpen !== -1 && nextOpen < nextClose) {
        depth++;
        cur = nextOpen + 4;
      } else {
        depth--;
        if (depth === 0) {
          const block = html.substring(contentStart, nextClose);
          lyrics += (lyrics ? '\n' : '') + block;
          pos = nextClose + 6;
          break;
        }
        cur = nextClose + 6;
      }
    }
    if (depth > 0) break;
  }
  let text = lyrics
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<[^>]+>/g, '')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#039;/g, "'")
    .replace(/&#39;/g, "'")
    .replace(/&apos;/g, "'")
    .replace(/&nbsp;/g, ' ')
    .replace(/&#(\d+);/g, (m, dec) => String.fromCharCode(parseInt(dec, 10)))
    .replace(/&#x([0-9a-f]+);/gi, (m, hex) => String.fromCharCode(parseInt(hex, 16)));

  text = text.replace(/\[(?!(?:instrumental|music|intro|outro|solo)\b)[^\]]*\]/gi, '').replace(/\n{3,}/g, '\n\n');

  const lines = text.split('\n')
    .map(l => l.trim())
    .filter(l => {
      if (/^\d*\s*Contributors/i.test(l)) return false;
      if (/Lyrics$/i.test(l) && !l.includes(' ') && l.length < 30) return false;
      if (/^\[?.*Lyrics\]?$/i.test(l) && l.toLowerCase().includes('lyrics') && !l.includes('[')) return false;
      return true;
    });
  return lines.join('\n').trim();
}

function fetchGeniusLyrics(title, artist) {
  return new Promise((resolve) => {
    const query = (title + ' ' + artist)
      .replace(/\s*\(feat\.[^)]*\)/gi, '')
      .replace(/\s*\[feat\.[^\]]*\]/gi, '')
      .replace(/\s*\(featuring[^)]*\)/gi, '')
      .replace(/\s*feat\.[^\s]+/gi, '')
      .replace(/\s*-\s*remaster(ed)?(\s*\d+)?/gi, '')
      .replace(/\s*\(live[^)]*\)/gi, '')
      .replace(/\s*\[live[^\]]*\]/gi, '')
      .replace(/\s+/g, ' ')
      .trim();

    const searchUrl = `https://genius.com/api/search/song?q=${encodeURIComponent(query)}`;
    const req = https.get(searchUrl, {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' },
      timeout: 8000
    }, (res) => {
      let data = '';
      res.on('data', c => data += c);
      res.on('end', () => {
        if (res.statusCode !== 200) {
          logNetworkFailure(searchUrl);
          return resolve(null);
        }
        let hits = [];
        try {
          const json = JSON.parse(data);
          hits = (json.response && json.response.sections && json.response.sections[0] && json.response.sections[0].hits) || [];
        } catch (_) {}
        if (hits.length === 0) return resolve(null);

        const normSimple = s => (s || '').toLowerCase().replace(/[^a-z0-9]/gi, '');
        const nTitle = normSimple(title);
        const nArtist = normSimple(artist);
        let bestHit = hits[0];
        let bestScore = -1;
        for (const h of hits) {
          if (!h.result || !h.result.url) continue;
          const hTitle = normSimple(h.result.title);
          const hArtist = normSimple(h.result.artist_names);
          let score = 0;
          if (hTitle && nTitle && (hTitle === nTitle || hTitle.includes(nTitle) || nTitle.includes(hTitle))) score += 2;
          if (hArtist && nArtist && (hArtist === nArtist || hArtist.includes(nArtist) || nArtist.includes(hArtist))) score += 1;
          if (score > bestScore) {
            bestScore = score;
            bestHit = h;
          }
        }

        const songUrl = bestHit && bestHit.result && bestHit.result.url;
        if (!songUrl) return resolve(null);

        const pageReq = https.get(songUrl, {
          headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' },
          timeout: 8000
        }, (pageRes) => {
          let html = '';
          pageRes.on('data', c => html += c);
          pageRes.on('end', () => {
            if (pageRes.statusCode !== 200) {
              logNetworkFailure(songUrl);
              return resolve(null);
            }
            try {
              const lyrics = extractGeniusLyrics(html);
              if (lyrics && lyrics.length > 0) return resolve(lyrics);
            } catch (_) {}
            resolve(null);
          });
        });
        pageReq.on('timeout', () => {
          pageReq.destroy();
          logNetworkFailure(songUrl);
          resolve(null);
        });
        pageReq.on('error', () => {
          logNetworkFailure(songUrl);
          resolve(null);
        });
      });
    });
    req.on('timeout', () => {
      req.destroy();
      logNetworkFailure(searchUrl);
      resolve(null);
    });
    req.on('error', () => {
      logNetworkFailure(searchUrl);
      resolve(null);
    });
  });
}

function parseYrcWords(rest) {
  const wordRegex = /\((\d+),(\d+)(?:,\d+)?\)([^\(]*)/g;
  const words = [];
  let curWord = null;
  let wMatch;
  while ((wMatch = wordRegex.exec(rest)) !== null) {
    const wStartMs = parseInt(wMatch[1], 10);
    const wDurMs = parseInt(wMatch[2], 10);
    const rawText = wMatch[3];
    const startSec = wStartMs / 1000;
    const endSec = (wStartMs + wDurMs) / 1000;
    const isCjk = /[\u4e00-\u9fa5\u3040-\u30ff]/.test(rawText);

    if (curWord && (isCjk || /[\u4e00-\u9fa5\u3040-\u30ff]/.test(curWord.text))) {
      curWord.text = curWord.text.trim();
      if (curWord.text) words.push(curWord);
      curWord = null;
    }

    if (!curWord) {
      curWord = { text: rawText, start: startSec, end: endSec };
    } else {
      curWord.text += rawText;
      curWord.end = Math.max(curWord.end, endSec);
    }

    if (/\s/.test(rawText) || isCjk) {
      curWord.text = curWord.text.trim();
      if (curWord.text) words.push(curWord);
      curWord = null;
    }
  }
  if (curWord) {
    curWord.text = curWord.text.trim();
    if (curWord.text) words.push(curWord);
  }
  return words;
}

function parseYrc(yrcText) {
  const lines = [];
  const lineRegex = /^\[(\d+),(\d+)\](.*)$/;

  for (const rawLine of (yrcText || '').split('\n')) {
    const trimmed = rawLine.trim();
    if (!trimmed) continue;
    const match = lineRegex.exec(trimmed);
    if (!match) continue;

    const lineStartMs = parseInt(match[1], 10);
    const lineDurMs = parseInt(match[2], 10);
    const lineStart = lineStartMs / 1000;
    const lineEnd = (lineStartMs + lineDurMs) / 1000;
    const rest = match[3];

    const words = parseYrcWords(rest);
    if (words.length > 0) {
      const fullText = words.map(w => w.text).join(' ').trim();
      if (fullText && !fullText.startsWith('作词') && !fullText.startsWith('作曲') && !fullText.startsWith('制作人')) {
        lines.push({
          start: lineStart,
          end: lineEnd,
          text: fullText,
          words: words
        });
      }
    }
  }
  return lines;
}

let musixmatchToken = null;
let musixmatchTokenExpires = 0;

async function getMusixmatchToken() {
  if (musixmatchToken && Date.now() < musixmatchTokenExpires) {
    return musixmatchToken;
  }
  try {
    const res = await fetch('https://apic-desktop.musixmatch.com/ws/1.1/token.get?app_id=web-desktop-app-v1.0', {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
    });
    if (res.ok) {
      const data = await res.json();
      const token = data?.message?.body?.user_token;
      if (token) {
        musixmatchToken = token;
        musixmatchTokenExpires = Date.now() + 24 * 3600 * 1000;
        return token;
      }
    }
  } catch (_) {}
  return musixmatchToken || '';
}

const fetchLrcLib = fetchLyricsDirect;

function normalizeLyricMeta(str) {
  return String(str || '')
    .toLowerCase()
    .replace(/\s*[\(\[][^)\]]*(?:official|audio|video|lyrics?|prod|feat|ft|remaster|version|edit)[^)\]]*[\)\]]/gi, '')
    .replace(/[^\p{L}\p{N}]+/gu, ' ')
    .trim();
}

function isStrictLyricMatch(reqTitle, reqArtist, candTitle, candArtist) {
  const t1 = normalizeLyricMeta(reqTitle);
  const t2 = normalizeLyricMeta(candTitle);
  if (!t1 || !t2 || t1 !== t2) return false;
  const a1 = normalizeLyricMeta(reqArtist);
  const a2 = normalizeLyricMeta(candArtist);
  if (!a1 || !a2) return false;
  if (a1 === a2) return true;
  const parts1 = a1.split(/\s+/).filter(Boolean);
  const parts2 = a2.split(/\s+/).filter(Boolean);
  return parts1.length > 0 && parts1.join(' ') === parts2.join(' ');
}

async function fetchMusixmatchLyrics(title, artist) {
  try {
    const token = await getMusixmatchToken();
    const cleanTitle = (title || '').replace(/\s*[\(\[][^\)\]]*(?:feat|ft|remix|official|audio)[^\)\]]*[\)\]]/gi, '').trim();
    const cleanArtist = (artist || '').replace(/ - Topic|VEVO/gi, '').trim();
    const qTrack = encodeURIComponent(cleanTitle || title);
    const qArtist = encodeURIComponent(cleanArtist || artist);
    const tokParam = token ? `&usertoken=${encodeURIComponent(token)}` : '';

    const macroUrl = `https://apic-desktop.musixmatch.com/ws/1.1/macro.subtitles.get?app_id=web-desktop-app-v1.0${tokParam}&q_track=${qTrack}&q_artist=${qArtist}`;
    const res = await fetch(macroUrl, {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
    });
    if (res.ok) {
      const data = await res.json();
      const macro = data?.message?.body?.macro_calls;
      if (macro) {
        const trackObj = macro['matcher.track.get']?.message?.body?.track || macro['track.get']?.message?.body?.track;
        if (!trackObj || !isStrictLyricMatch(title, artist, trackObj.track_name, trackObj.artist_name)) {
          return null;
        }
        const subList = macro['track.subtitles.get']?.message?.body?.subtitle_list;
        const subBody = subList?.[0]?.subtitle?.subtitle_body || '';
        const lyrBody = macro['track.lyrics.get']?.message?.body?.lyrics?.lyrics_body || '';
        if (subBody || lyrBody) {
          return { syncedLyrics: subBody || '', plainLyrics: lyrBody || '' };
        }
      }
    }

    const trackRes = await fetch(`https://apic-desktop.musixmatch.com/ws/1.1/matcher.track.get?app_id=web-desktop-app-v1.0${tokParam}&q_track=${qTrack}&q_artist=${qArtist}`, {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
    }).catch(() => null);
    if (trackRes && trackRes.ok) {
      const trackData = await trackRes.json().catch(() => null);
      const trackObj = trackData?.message?.body?.track;
      if (!trackObj || !isStrictLyricMatch(title, artist, trackObj.track_name, trackObj.artist_name)) {
        return null;
      }
    } else {
      return null;
    }

    let synced = '';
    let plain = '';
    const subUrl = `https://apic-desktop.musixmatch.com/ws/1.1/matcher.subtitle.get?app_id=web-desktop-app-v1.0${tokParam}&q_track=${qTrack}&q_artist=${qArtist}`;
    const subRes = await fetch(subUrl, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' } }).catch(() => null);
    if (subRes && subRes.ok) {
      const subData = await subRes.json().catch(() => null);
      synced = subData?.message?.body?.subtitle?.subtitle_body || '';
    }

    const lyrUrl = `https://apic-desktop.musixmatch.com/ws/1.1/matcher.lyrics.get?app_id=web-desktop-app-v1.0${tokParam}&q_track=${qTrack}&q_artist=${qArtist}`;
    const lyrRes = await fetch(lyrUrl, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' } }).catch(() => null);
    if (lyrRes && lyrRes.ok) {
      const lyrData = await lyrRes.json().catch(() => null);
      plain = lyrData?.message?.body?.lyrics?.lyrics_body || '';
    }

    if (synced || plain) {
      return { syncedLyrics: synced, plainLyrics: plain };
    }
  } catch (_) {}
  return null;
}

async function fetchKugouLyrics(title, artist, durationSec = 0) {
  try {
    const durMs = Math.round((durationSec || 0) * 1000);
    const searchUrl = `http://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${encodeURIComponent(artist + ' - ' + title)}&duration=${durMs}&hash=`;
    const res = await fetch(searchUrl, {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
    });
    if (!res.ok) return null;
    const json = await res.json();
    const candidates = Array.isArray(json?.candidates) ? json.candidates : [];
    const validCandidates = candidates.filter(cand =>
      cand && isStrictLyricMatch(title, artist, cand.songname || cand.filename?.split('-')[1], cand.singername || cand.filename?.split('-')[0])
    );
    if (!validCandidates.length) return null;
    const cand = validCandidates[0];
    if (!cand || !cand.id || !cand.accesskey) return null;

    const dlUrl = `http://lyrics.kugou.com/download?ver=1&client=pc&id=${cand.id}&accesskey=${cand.accesskey}&fmt=lrc&charset=utf8`;
    const dlRes = await fetch(dlUrl, {
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' }
    });
    if (!dlRes.ok) return null;
    const dlJson = await dlRes.json();
    if (!dlJson || !dlJson.content) return null;

    let lrcText = Buffer.from(dlJson.content, 'base64').toString('utf8');
    lrcText = lrcText.replace(/^\[(id|ti|ar|al|by|hash|sign|qq|total|offset):[^\]]*\]\r?\n?/gim, '').trim();

    if (lrcText) {
      return { syncedLyrics: lrcText, plainLyrics: '' };
    }
  } catch (_) {}
  return null;
}

function fetchNeteaseLyrics(title, artist, targetDuration) {
  return new Promise((resolve) => {
    const cleanQuery = (title + ' ' + artist)
      .replace(/\s*\(feat\.[^)]*\)/gi, '')
      .replace(/\s*\[feat\.[^\]]*\]/gi, '')
      .replace(/\s*\(featuring[^)]*\)/gi, '')
      .replace(/\s*feat\.[^\s]+/gi, '')
      .replace(/\s*-\s*remaster(ed)?(\s*\d+)?/gi, '')
      .replace(/\s*\(live[^)]*\)/gi, '')
      .replace(/\s*\[live[^\]]*\]/gi, '')
      .replace(/\s+/g, ' ')
      .trim();

    const fetchLyric = (songId) => {
      const lyricUrl = `http://music.163.com/api/song/lyric?id=${songId}&lv=1&kv=1&tv=-1`;
      const lReq = http.get(lyricUrl, {
        headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', 'Referer': 'https://music.163.com' },
        timeout: 8000
      }, res => {
        let d = '';
        res.on('data', c => d += c);
        res.on('end', () => {
          if (res.statusCode !== 200) return resolve(null);
          try {
            const j = JSON.parse(d);
            const lrc = j.lrc && j.lrc.lyric;
            if (lrc && /\[\d{2}:\d{2}/.test(lrc)) {
              return resolve({ syncedLyrics: lrc, plainLyrics: '' });
            } else if (lrc) {
              return resolve({ syncedLyrics: '', plainLyrics: lrc });
            }
          } catch (_) {}
          resolve(null);
        });
      });
      lReq.on('timeout', () => { lReq.destroy(); resolve(null); });
      lReq.on('error', () => resolve(null));
    };

    const searchUrl = `http://music.163.com/api/search/get/web?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`;
    const u = new URL(searchUrl);
    const sReq = http.get({
      hostname: u.hostname,
      path: u.pathname + u.search,
      headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', 'Referer': 'https://music.163.com' },
      timeout: 8000
    }, res => {
      let d = '';
      res.on('data', c => d += c);
      res.on('end', () => {
        if (res.statusCode !== 200) return resolve(null);
        try {
          const j = JSON.parse(d);
          const songs = (j.result && j.result.songs) || [];
          const validSongs = songs.filter(s =>
            s && isStrictLyricMatch(title, artist, s.name, (s.artists || s.ar || []).map(a => a.name).join(' '))
          );
          if (!validSongs.length) return resolve(null);
          const matched = validSongs.find(song => {
            if (targetDuration && targetDuration > 0) {
              const songDur = (song.dt || song.duration || 0) / 1000;
              if (Math.abs(songDur - targetDuration) > 4) return false;
            }
            return true;
          }) || validSongs[0];
          if (matched && matched.id) {
            return fetchLyric(matched.id);
          }
        } catch (_) {}
        resolve(null);
      });
    });
    sReq.on('timeout', () => { sReq.destroy(); resolve(null); });
    sReq.on('error', () => resolve(null));
  });
}

function fetchNetEaseWords(title, artist, targetDuration) {
  return new Promise((resolve) => {
    const normSimple = s => (s || '').toLowerCase().replace(/[^a-z0-9\u0400-\u04ff\u4e00-\u9fa5]/gi, '');
    const cleanQuery = (title + ' ' + artist)
      .replace(/\s*\(feat\.[^)]*\)/gi, '')
      .replace(/\s*\[feat\.[^\]]*\]/gi, '')
      .replace(/\s*\(featuring[^)]*\)/gi, '')
      .replace(/\s*feat\.[^\s]+/gi, '')
      .replace(/\s*-\s*remaster(ed)?(\s*\d+)?/gi, '')
      .replace(/\s*\(live[^)]*\)/gi, '')
      .replace(/\s*\[live[^\]]*\]/gi, '')
      .replace(/\s+/g, ' ')
      .trim();

    const fetchLyric = (songId) => {
      const lyricUrl = `http://music.163.com/api/song/lyric?id=${songId}&lv=1&kv=1&tv=-1&yv=1`;
      const lReq = http.get(lyricUrl, {
        headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', 'Referer': 'https://music.163.com' },
        timeout: 8000
      }, res => {
        let d = '';
        res.on('data', c => d += c);
        res.on('end', () => {
          if (res.statusCode !== 200) {
            logNetworkFailure(lyricUrl);
            return resolve(null);
          }
          try {
            const j = JSON.parse(d);
            if (j.yrc && j.yrc.lyric) {
              const lines = parseYrc(j.yrc.lyric);
              if (lines.length > 0) return resolve(lines);
            }
          } catch (_) {}
          resolve(null);
        });
      });
      lReq.on('timeout', () => {
        lReq.destroy();
        logNetworkFailure(lyricUrl);
        resolve(null);
      });
      lReq.on('error', () => {
        logNetworkFailure(lyricUrl);
        resolve(null);
      });
    };

    const trySearch = (searchUrl, isWeb) => {
      const u = new URL(searchUrl);
      const sReq = http.get({
        hostname: u.hostname,
        path: u.pathname + u.search,
        headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', 'Referer': 'https://music.163.com' },
        timeout: 8000
      }, res => {
        let d = '';
        res.on('data', c => d += c);
        res.on('end', () => {
          if (res.statusCode !== 200) {
            logNetworkFailure(searchUrl);
            if (isWeb) {
              return trySearch(`http://music.163.com/api/search/get?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`, false);
            }
            return resolve(null);
          }
          try {
            const j = JSON.parse(d);
            const songs = (j.result && j.result.songs) || [];
            if (songs.length > 0) {
              const matched = songs.find(song => {
                if (targetDuration && targetDuration > 0) {
                  const songDur = (song.dt || song.duration || 0) / 1000;
                  if (Math.abs(songDur - targetDuration) > 3) return false;
                }
                const normTargetTitle = normSimple(title);
                const normCandTitle = normSimple(song.name);
                if (!normTargetTitle || !normCandTitle || (!normTargetTitle.includes(normCandTitle) && !normCandTitle.includes(normTargetTitle))) return false;
                const targetArtists = artist.split(/[,&\/\+]/).map(normSimple).filter(Boolean);
                const candArtists = (song.artists || []).map(a => normSimple(a.name)).filter(Boolean);
                if (targetArtists.length > 0 && !candArtists.some(ca => targetArtists.some(ta => ca.includes(ta) || ta.includes(ca)))) return false;
                return true;
              });
              if (matched) {
                return fetchLyric(matched.id);
              }
            }
          } catch (_) {}
          if (isWeb) {
            trySearch(`http://music.163.com/api/search/get?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`, false);
          } else {
            resolve(null);
          }
        });
      });
      sReq.on('timeout', () => {
        sReq.destroy();
        logNetworkFailure(searchUrl);
        if (isWeb) {
          trySearch(`http://music.163.com/api/search/get?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`, false);
        } else {
          resolve(null);
        }
      });
      sReq.on('error', () => {
        logNetworkFailure(searchUrl);
        if (isWeb) {
          trySearch(`http://music.163.com/api/search/get?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`, false);
        } else {
          resolve(null);
        }
      });
    };

    trySearch(`http://music.163.com/api/search/get/web?s=${encodeURIComponent(cleanQuery)}&type=1&limit=5`, true);
  });
}

const crypto = require('crypto');

const SERVER_TOKEN = (process.env.MOODEX_TOKEN && process.env.MOODEX_TOKEN.length >= 8) ? process.env.MOODEX_TOKEN : crypto.randomBytes(24).toString('hex');
// Tauri's WebView2 serves the UI from http://tauri.localhost, so allow it when run as the Tauri sidecar.
const IS_TAURI_SIDECAR = process.env.MOODEX_SIDECAR === '1';

// Song only: SponsorBlock "music_offtopic" marks story intros, skits and talk inside music videos.
const songSegmentsCache = new Map();
async function fetchSongSegments(videoId) {
  const hit = songSegmentsCache.get(videoId);
  if (hit && Date.now() - hit.at < hit.ttl) return hit.segments;
  let segments = [];
  let ttl = 6 * 3600 * 1000;
  try {
    // Ask by a 4-char hash prefix so the exact video id never leaves the machine.
    const prefix = crypto.createHash('sha256').update(videoId).digest('hex').slice(0, 4);
    const q = `categories=${encodeURIComponent('["music_offtopic"]')}&actionTypes=${encodeURIComponent('["skip"]')}`;
    const r = await fetch(`https://sponsor.ajay.app/api/skipSegments/${prefix}?${q}`, {
      headers: { 'User-Agent': 'Melodix' },
      signal: AbortSignal.timeout(6000)
    });
    if (r.ok) {
      const list = await r.json();
      const entry = Array.isArray(list) ? list.find(v => v && v.videoID === videoId) : null;
      const raw = (entry && Array.isArray(entry.segments) ? entry.segments : [])
        .map(s => ({ start: Number(s.segment && s.segment[0]), end: Number(s.segment && s.segment[1]), votes: Number(s.votes) || 0, videoDuration: Number(s.videoDuration) || 0 }))
        .filter(s => Number.isFinite(s.start) && Number.isFinite(s.end) && s.end - s.start >= 1 && s.votes > -2)
        .sort((a, b) => a.start - b.start);
      // Merge overlapping submissions into one clean range each.
      for (const s of raw) {
        const last = segments[segments.length - 1];
        if (last && s.start <= last.end + 0.5) last.end = Math.max(last.end, s.end);
        else segments.push({ start: s.start, end: s.end, videoDuration: s.videoDuration });
      }
    } else if (r.status !== 404) {
      ttl = 10 * 60 * 1000;
    }
  } catch (e) {
    ttl = 10 * 60 * 1000;
  }
  songSegmentsCache.set(videoId, { at: Date.now(), ttl, segments });
  if (songSegmentsCache.size > 500) songSegmentsCache.delete(songSegmentsCache.keys().next().value);
  return segments;
}

const TOKEN_PROTECTED_ROUTES = new Set([
  // File-touching routes added for the Tauri build.
  '/api/downloads-delete',
  '/api/account/read',
  '/api/account/write',
  '/api/state',
  '/api/translate',
  '/api/i18n-batch',
  '/api/vibe',
  '/api/song-radio',
  '/api/search',
  '/api/artist',
  '/api/lyrics',
  '/api/download',
  '/api/spotify-import',
  '/api/spotify-auth-start',
  '/api/spotify-status',
  '/api/spotify-library',
  '/api/spotify-logout',
  '/api/prefetch',
  '/api/check-cache',
  '/api/stream-info',
  '/api/alt-versions',
  '/api/track-analysis',
  '/api/tools-status',
  '/api/tools-install',
  '/api/tools/status',
  '/api/tools/install',
  '/api/library',
  '/api/library-add',
  '/api/library-update',
  '/api/library-remove',
  '/api/offline-library',
  '/api/offline-delete',
  '/api/clear-offline-library',
  '/api/save-custom-lyrics',
  '/api/encode',
  '/api/yandex-import'
]);

function getServerToken() {
  return SERVER_TOKEN;
}

function tokenMatches(provided) {
  if (typeof provided !== 'string') return false;
  const expected = Buffer.from(SERVER_TOKEN);
  const given = Buffer.from(provided);
  if (given.length !== expected.length) return false;
  try {
    return crypto.timingSafeEqual(given, expected);
  } catch (e) {
    return false;
  }
}

function legacyCustomLyricsPath(title, artist) {
  const safeName = `${(artist || 'unknown').replace(/[^\w\s-]/g, '_')}_${(title || 'untitled').replace(/[^\w\s-]/g, '_')}.lrc`.toLowerCase().replace(/\s+/g, '_');
  return path.join(CUSTOM_LYRICS_DIR, safeName);
}

function legacyFetchedLyricsPath(title, artist) {
  const cleanTitle = (title || '').replace(/[^a-zA-Z0-9_-]/g, '_').toLowerCase();
  const cleanArtist = (artist || '').replace(/[^a-zA-Z0-9_-]/g, '_').toLowerCase();
  return path.join(LYRICS_DIR, `${cleanArtist}___${cleanTitle}.lrc`);
}

function lyricsKey(title, artist) {
  return crypto.createHash('sha1').update(`${(artist || '').trim().toLowerCase()}\u0000${(title || '').trim().toLowerCase()}`).digest('hex').slice(0, 16);
}

function getCustomLyricsPath(title, artist) {
  return path.join(CUSTOM_LYRICS_DIR, lyricsKey(title, artist) + '.lrc');
}

function getFetchedLyricsPath(title, artist, source = 'lrclib') {
  return path.join(LYRICS_DIR, lyricsKey(title, artist) + (source === 'genius' ? '_genius' : '') + '.lrc');
}

function isLyricsExplicit(lyrics) {
  if (!lyrics || typeof lyrics !== 'string') return false;
  return /\b(fuck|fucking|fucked|fucker|fucks|shit|bitch|bitches|bitching|asshole|cunt|nigger|nigga|dick|pussy)\b|ху[йеяёюи]|пизд|залуп|муда[кч]|мудил|г[ао]ндон|дерьм|дроч|(?:^|[^а-яё])(?:бля[а-яё]*|сук[аиуео]|суч[екьяа][а-яё]*)|(?:^|[^а-яё])(?:[её]б[а-яё]+|[её]б\b|(?:вы|за|на|до|по|пере|про|разъ|раз|съ|въ|под|от|у)[её]б[а-яё]*)/i.test(lyrics);
}

async function handleLyrics(req, res, title, artist, allowOnline = true, source = 'lrclib', duration = 0) {
  const normSource = source || 'lrclib';
  const cacheKey = `${artist}:${title}:${normSource}`;
  const cached = lyricsCache.get(cacheKey);
  if (cached?.promise) {
    const outcome = await cached.promise;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome));
  }
  if (cached) {
    if (cached.instrumental) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: true, instrumental: true, syncedLyrics: '', plainLyrics: '' }));
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, lyrics: cached.text, isCustom: cached.isCustom || false, isExplicit: isLyricsExplicit(cached.text) }));
  }

  let resolveLyrics;
  const lyricsPromise = new Promise(resolve => { resolveLyrics = resolve; });
  const inFlightEntry = { promise: lyricsPromise };
  lyricsCache.set(cacheKey, inFlightEntry);
  let outcome = null;
  const sendLyrics = (lyrics, isCustom = false) => {
    outcome = { success: true, lyrics, isCustom, isExplicit: isLyricsExplicit(lyrics) };
    resolveLyrics(outcome);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome));
  };
  const sendInstrumental = () => {
    outcome = { success: true, instrumental: true, syncedLyrics: '', plainLyrics: '' };
    if (lyricsCache.get(cacheKey) === inFlightEntry) {
      lyricsCache.set(cacheKey, { text: '', instrumental: true, isCustom: false });
    }
    resolveLyrics(outcome);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome));
  };

  try {
    let customPath = getCustomLyricsPath(title, artist);
    if (!fs.existsSync(customPath) && /^[\x00-\x7F]*$/.test((title || '') + (artist || ''))) {
      const legacyPath = legacyCustomLyricsPath(title, artist);
      if (fs.existsSync(legacyPath)) {
        customPath = legacyPath;
      }
    }

    if (fs.existsSync(customPath)) {
      try {
        const customLyrics = await fs.promises.readFile(customPath, 'utf-8');
        if (lyricsCache.get(cacheKey) === inFlightEntry) {
          lyricsCache.set(cacheKey, { text: customLyrics, isCustom: true });
        }
        return sendLyrics(customLyrics, true);
      } catch (e) {}
    }

    if (/\b(instrumental|type\s+beat)\b/i.test(title || '')) {
      return sendInstrumental();
    }

    let fetchedLyricsPath = getFetchedLyricsPath(title, artist, normSource);
    if (!fs.existsSync(fetchedLyricsPath) && /^[\x00-\x7F]*$/.test((title || '') + (artist || ''))) {
      const legacyFetched = legacyFetchedLyricsPath(title, artist);
      if (fs.existsSync(legacyFetched)) {
        fetchedLyricsPath = legacyFetched;
      }
    }

    if (normSource !== 'genius' && fs.existsSync(fetchedLyricsPath)) {
      try {
        const diskLyrics = await fs.promises.readFile(fetchedLyricsPath, 'utf-8');
        if (lyricsCache.get(cacheKey) === inFlightEntry) {
          lyricsCache.set(cacheKey, { text: diskLyrics, isCustom: false });
        }
        return sendLyrics(diskLyrics);
      } catch (e) {}
    }

    if (!allowOnline) {
      return sendLyrics('');
    }

    try {
      let rawLyrics = null;
      let successfulBackend = null;

      if (normSource === 'musixmatch') {
        const mm = await fetchMusixmatchLyrics(title, artist);
        rawLyrics = mm ? (mm.syncedLyrics || mm.plainLyrics || '') : '';
        successfulBackend = 'musixmatch';
      } else if (normSource === 'kugou') {
        const kg = await fetchKugouLyrics(title, artist, duration);
        rawLyrics = kg ? (kg.syncedLyrics || kg.plainLyrics || '') : '';
        successfulBackend = 'kugou';
      } else if (normSource === 'netease') {
        const ne = await fetchNeteaseLyrics(title, artist, duration);
        rawLyrics = ne ? (ne.syncedLyrics || ne.plainLyrics || '') : '';
        successfulBackend = 'netease';
      } else if (normSource === 'genius') {
        rawLyrics = await fetchGeniusLyrics(title, artist);
        successfulBackend = 'genius';
      } else {
        let plainFallback = '';

        // 1. LRCLIB
        const lrcLib = await fetchLrcLib(title, artist);
        if (lrcLib && lrcLib.instrumental) {
          return sendInstrumental();
        }
        const lrcText = typeof lrcLib === 'string' ? lrcLib : (lrcLib?.syncedLyrics || lrcLib?.plainLyrics || '');
        if (lrcText && /\[\d{2}:\d{2}/.test(lrcText)) {
          rawLyrics = lrcText;
          successfulBackend = 'lrclib';
        } else if (lrcText) {
          plainFallback = plainFallback || lrcText;
        }

        // 2. Musixmatch
        if (!rawLyrics) {
          const mm = await fetchMusixmatchLyrics(title, artist);
          if (mm?.syncedLyrics && /\[\d{2}:\d{2}/.test(mm.syncedLyrics)) {
            rawLyrics = mm.syncedLyrics;
            successfulBackend = 'musixmatch';
          } else if (mm?.plainLyrics) {
            plainFallback = plainFallback || mm.plainLyrics;
          }
        }

        // 3. Kugou
        if (!rawLyrics) {
          const kg = await fetchKugouLyrics(title, artist, duration);
          if (kg?.syncedLyrics && /\[\d{2}:\d{2}/.test(kg.syncedLyrics)) {
            rawLyrics = kg.syncedLyrics;
            successfulBackend = 'kugou';
          } else if (kg?.plainLyrics) {
            plainFallback = plainFallback || kg.plainLyrics;
          }
        }

        // 4. NetEase
        if (!rawLyrics) {
          const ne = await fetchNeteaseLyrics(title, artist, duration);
          if (ne?.syncedLyrics && /\[\d{2}:\d{2}/.test(ne.syncedLyrics)) {
            rawLyrics = ne.syncedLyrics;
            successfulBackend = 'netease';
          } else if (ne?.plainLyrics) {
            plainFallback = plainFallback || ne.plainLyrics;
          }
        }

        // 5. Genius or plain fallback
        if (!rawLyrics) {
          if (plainFallback) {
            rawLyrics = plainFallback;
          } else {
            const gn = await fetchGeniusLyrics(title, artist);
            if (gn) {
              rawLyrics = gn;
              successfulBackend = 'genius';
            }
          }
        }
      }

      if (rawLyrics && rawLyrics.trim().length > 0) {
        if (successfulBackend && successfulBackend !== 'genius') {
          try {
            await fs.promises.writeFile(fetchedLyricsPath, rawLyrics, 'utf-8');
          } catch (e) {}
        }
        if (lyricsCache.get(cacheKey) === inFlightEntry) {
          lyricsCache.set(cacheKey, { text: rawLyrics, isCustom: false });
        }
        return sendLyrics(rawLyrics);
      }

      if (lyricsCache.get(cacheKey) === inFlightEntry) {
        lyricsCache.set(cacheKey, { text: '', isCustom: false });
      }
      return sendLyrics('');
    } catch (err) {
      return sendLyrics('');
    }
  } finally {
    if (!outcome) {
      outcome = { success: true, lyrics: '', isCustom: false, isExplicit: false };
      resolveLyrics(outcome);
    }
    if (lyricsCache.get(cacheKey) === inFlightEntry) {
      lyricsCache.delete(cacheKey);
    }
  }
}

async function handleSaveCustomLyrics(req, res, title, artist) {
  let body = '';
  req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
  req.on('end', async () => {
    try {
      const { lyrics } = JSON.parse(body);
      if (typeof lyrics !== 'string') {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        return res.end(JSON.stringify({ success: false, error: 'No lyrics provided' }));
      }

      const customPath = getCustomLyricsPath(title, artist);
      await fs.promises.writeFile(customPath, lyrics, 'utf-8');

      lyricsCache.clear();

      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: true }));
    } catch (e) {
      res.writeHead(500, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: e.message }));
    }
  });
}

const SPOTIFY_PATHFINDER_URL = 'https://api-partner.spotify.com/pathfinder/v1/query';
const SPOTIFY_FETCH_PLAYLIST_HASH = '8964e8eafb21aa992a7d951d256d83285c04be2105d209262901de70cb97584a';

function pathfinderRequest(accessToken, variables) {
  return new Promise((resolve, reject) => {
    const payload = JSON.stringify({
      variables,
      operationName: 'fetchPlaylist',
      extensions: { persistedQuery: { version: 1, sha256Hash: SPOTIFY_FETCH_PLAYLIST_HASH } }
    });
    const req = https.request(SPOTIFY_PATHFINDER_URL, {
      method: 'POST',
      headers: {
        'Authorization': `Bearer ${accessToken}`,
        'Content-Type': 'application/json',
        'Accept': 'text/html,application/json',
        'Accept-Language': 'en-US,en;q=0.9',
        'Referer': 'https://open.spotify.com/',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
      },
      timeout: 15000
    }, (r) => {
      try { logger.log(r.statusCode === 200 ? 'warn' : 'error', `api-partner.spotify.com status ${r.statusCode}`); } catch (_) {}
      let b = '';
      r.on('data', c => b += c);
      r.on('end', () => {
        if (r.statusCode !== 200) return reject(new Error(`Pathfinder status ${r.statusCode}`));
        try { resolve(JSON.parse(b)); } catch (e) { reject(new Error('Invalid pathfinder response')); }
      });
    });
    req.on('error', (err) => {
      try { logger.log('error', `api-partner.spotify.com error: ${err.message}`); } catch (_) {}
      reject(err);
    });
    req.on('timeout', () => {
      req.destroy();
      try { logger.log('error', 'api-partner.spotify.com timeout'); } catch (_) {}
      reject(new Error('Pathfinder request timed out'));
    });
    req.write(payload);
    req.end();
  });
}

async function fetchFullSpotifyPlaylist(playlistId, accessToken) {
  const uri = `spotify:playlist:${playlistId}`;
  const first = await pathfinderRequest(accessToken, { uri, offset: 0, limit: 100, enableWatchFeedEntrypoint: true });
  const content = first?.data?.playlistV2?.content;
  if (!content || !Array.isArray(content.items)) return null;
  const total = content.totalCount || content.items.length;
  const items = content.items.slice();
  let offset = items.length;
  let guard = 0;
  while (offset < total && guard++ < 100) {
    const page = await pathfinderRequest(accessToken, { uri, offset, limit: 100, enableWatchFeedEntrypoint: true });
    const pageItems = page?.data?.playlistV2?.content?.items;
    if (!Array.isArray(pageItems) || pageItems.length === 0) throw new Error('Incomplete Pathfinder playlist');
    items.push(...pageItems);
    offset += pageItems.length;
  }
  if (offset < total) throw new Error('Incomplete Pathfinder playlist');
  const tracks = items.map(it => {
    const t = it?.itemV2?.data || it?.item?.data || {};
    const artists = (t.albumOfTrack?.artists?.items || []).map(a => a.profile?.name).filter(Boolean);
    const durationMs = t.trackDuration?.totalMilliseconds || t.duration?.totalMilliseconds || t.duration_ms;
    const duration = typeof durationMs === 'number' ? Math.round(durationMs / 1000) : 0;
    const sources = t.albumOfTrack?.coverArt?.sources || [];
    const cover = sources.length ? sources[sources.length - 1].url : '';
    return { title: (t.name || '').trim(), artist: artists.join(', '), duration, cover, thumbnail: cover };
  }).filter(t => t.title);
  return { tracks, total };
}

async function trySpotifyWebApi(playlistId) {
  loadSpotifyAuth();
  if (!spotifyAuth.token && !spotifyAuth.refreshToken) return null;
  try {
    const resp = await spotifyGetWithRetry(`https://api.spotify.com/v1/playlists/${encodeURIComponent(playlistId)}`);
    if (resp.status >= 200 && resp.status < 300) {
      const d = JSON.parse(resp.body);
      const name = d.name || 'Spotify Playlist';
      const cover = (d.images && Array.isArray(d.images) && d.images[0] && d.images[0].url) ? d.images[0].url : '';
      const playlistItems = d.items || d.tracks;
      if (!Array.isArray(playlistItems?.items)) return null;
      let items = playlistItems.items.slice();
      let nextUrl = playlistItems?.next;
      let guard = 0;
      while (nextUrl && guard++ < 100) {
        const nextResp = await spotifyGetWithRetry(nextUrl);
        if (nextResp.status < 200 || nextResp.status >= 300) return null;
        const nextData = JSON.parse(nextResp.body);
        if (!Array.isArray(nextData.items) || !nextData.items.length) return null;
        items.push(...nextData.items);
        nextUrl = nextData.next;
      }
      if (nextUrl || (Number.isInteger(playlistItems.total) && items.length < playlistItems.total)) return null;
      const tracks = items.map(it => {
        const t = it?.item || it?.track || it || {};
        const imgs = t.album?.images || [];
        const cover = imgs.length ? imgs[0].url : '';
        return {
          title: t.name || '',
          artist: Array.isArray(t.artists) ? t.artists.map(a => a.name).join(', ') : '',
          duration: t.duration_ms ? Math.round(t.duration_ms / 1000) : undefined,
          cover,
          thumbnail: cover
        };
      }).filter(t => t.title);
      return { success: true, name, cover, tracks, total: tracks.length };
    }
  } catch (e) {}
  return null;
}

function fetchSpotifyEmbed(playlistId, ua) {
  return new Promise((resolve, reject) => {
    const embedUrl = `https://open.spotify.com/embed/playlist/${playlistId}`;
    const req = https.get(embedUrl, {
      headers: {
        'User-Agent': ua,
        'Accept-Language': 'en-US,en;q=0.9',
        'Accept': 'text/html,application/json',
        'Referer': 'https://open.spotify.com/'
      },
      timeout: 10000
    }, (res) => {
      try { logger.log(res.statusCode === 200 ? 'warn' : 'error', `open.spotify.com status ${res.statusCode}`); } catch (_) {}
      let body = '';
      res.on('data', chunk => body += chunk);
      res.on('end', () => resolve({ status: res.statusCode, body }));
    });
    req.on('error', (err) => {
      try { logger.log('error', `open.spotify.com error: ${err.message}`); } catch (_) {}
      reject(err);
    });
    req.on('timeout', () => {
      req.destroy();
      try { logger.log('error', 'open.spotify.com timeout'); } catch (_) {}
      reject(new Error('timeout'));
    });
  });
}

async function handleSpotifyImport(req, res, inputUrl) {
  const m = (inputUrl || '').match(/^(?:(?:https:\/\/)?open\.spotify\.com\/(?:embed\/)?playlist\/|spotify:playlist:)([a-zA-Z0-9]{22})(?:[/?#]|$)/);
  if (!m) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_error', error: 'Invalid Spotify playlist URL' }));
  }
  const playlistId = m[1];
  const apiResult = await trySpotifyWebApi(playlistId);
  if (apiResult && apiResult.tracks.length) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(apiResult));
  }
  const primaryUa = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36';
  const retryUa = 'Mozilla/5.0 (X11; Linux x86_64; rv:125.0) Gecko/20100101 Firefox/125.0';

  let embedRes;
  try {
    embedRes = await fetchSpotifyEmbed(playlistId, primaryUa);
    if (embedRes.status === 403 || embedRes.status === 429) {
      await new Promise(r => setTimeout(r, 800));
      embedRes = await fetchSpotifyEmbed(playlistId, retryUa);
    }
  } catch (err) {
    res.writeHead(500, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_error', error: 'Network error connecting to Spotify' }));
  }

  if (embedRes.status === 404) {
    res.writeHead(404, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_not_found', error: 'Playlist not found' }));
  }
  if (embedRes.status === 403) {
    res.writeHead(403, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_forbidden', error: 'Spotify refused request (403)' }));
  }
  if (embedRes.status === 429) {
    res.writeHead(429, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_rate_limited', error: 'Spotify rate limited (429)' }));
  }
  if (embedRes.status !== 200) {
    res.writeHead(embedRes.status || 500, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, code: 'spotify_error', error: `Spotify returned status ${embedRes.status}` }));
  }

  try {
    const body = embedRes.body;
    const nextDataMatch = body.match(/<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
    if (!nextDataMatch) {
      const isPriv = /private/i.test(body);
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, code: isPriv ? 'spotify_forbidden' : 'spotify_error', error: isPriv ? 'Private playlist' : 'Could not parse playlist' }));
    }

    const data = JSON.parse(nextDataMatch[1]);
    const pageProps = data?.props?.pageProps;
    if (pageProps?.status === 404) {
      res.writeHead(404, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, code: 'spotify_not_found', error: 'Playlist not found' }));
    }

    const entity = pageProps?.state?.data?.entity;
    const name = entity?.name || pageProps?.title || 'Spotify Playlist';
    const ogMatch = body.match(/<meta\s+(?:property|name)=["'](?:og:image|twitter:image)["']\s+content=["']([^"']+)["']/i);
    let cover = (entity?.images && Array.isArray(entity.images) && entity.images[0]?.url) ||
                (entity?.coverArt?.sources && Array.isArray(entity.coverArt.sources) && entity.coverArt.sources[0]?.url) ||
                entity?.image ||
                pageProps?.metadata?.image ||
                (ogMatch ? ogMatch[1] : '') ||
                '';

    let tracks = [];
    let limited = false;
    const accessToken = pageProps?.state?.settings?.session?.accessToken;
    let total = 0;
    if (accessToken) {
      try {
        const full = await fetchFullSpotifyPlaylist(playlistId, accessToken);
        if (full && full.tracks && full.tracks.length) {
          tracks = full.tracks;
          total = full.total || full.tracks.length;
        } else {
          limited = true;
          try { logger.log('warn', 'Spotify pathfinder non-200 or empty, falling back to embed trackList'); } catch (_) {}
        }
      } catch (e) {
        limited = true;
        try { logger.log('warn', `Spotify pathfinder error: ${e.message}, falling back to embed trackList`); } catch (_) {}
      }
    } else {
      limited = true;
    }

    if (!tracks.length) {
      if (Array.isArray(entity?.trackList) && entity.trackList.length > 0) {
        tracks = entity.trackList.slice(0, 100).map(t => {
          const duration = typeof t.duration === 'number' ? Math.round(t.duration / 1000) : (typeof t.duration_ms === 'number' ? Math.round(t.duration_ms / 1000) : 0);
          const trackCover = t.image || t.coverArt?.sources?.[0]?.url || '';
          return {
            title: (t.title || t.name || '').trim(),
            artist: (t.subtitle || t.artist || '').trim(),
            duration,
            thumbnail: trackCover,
            cover: trackCover
          };
        }).filter(t => t.title);
      }
      if (!tracks.length) {
        const seen = new Set();
        function walk(node) {
          if (!node || typeof node !== 'object') return;
          if (Array.isArray(node)) { for (const item of node) walk(item); return; }
          const uri = typeof node.uri === 'string' ? node.uri : '';
          const title = node.title || node.name;
          const subtitle = node.subtitle || node.artist || (Array.isArray(node.artists) ? node.artists.map(a => typeof a === 'string' ? a : (a.name || a.profile?.name)).filter(Boolean).join(', ') : (node.albumOfTrack?.artists?.items || []).map(a => a.profile?.name).filter(Boolean).join(', '));
          const duration = node.duration?.totalMilliseconds || node.trackDuration?.totalMilliseconds || node.duration_ms || (typeof node.duration === 'number' ? node.duration : 0);
          if (title && typeof title === 'string' && (subtitle || uri.startsWith('spotify:track:')) && (uri.startsWith('spotify:track:') || node.entityType === 'track' || duration)) {
            const key = `${title}__${subtitle || ''}`;
            if (!seen.has(key)) {
              seen.add(key);
              const durSec = typeof duration === 'number' ? (duration > 1000 ? Math.round(duration / 1000) : Math.round(duration)) : 0;
              const trackCover = node.image || node.coverArt?.sources?.[0]?.url || '';
              tracks.push({ title: title.trim(), artist: typeof subtitle === 'string' ? subtitle.trim() : '', duration: durSec, thumbnail: trackCover, cover: trackCover });
            }
            return;
          }
          for (const k of Object.keys(node)) walk(node[k]);
        }
        walk(data);
        tracks = tracks.slice(0, 100);
      }
    }

    if (!total) {
      total = entity?.totalCount || (Array.isArray(entity?.trackList) ? entity.trackList.length : 0) || tracks.length;
    }

    if (!tracks.length) {
      const isPriv = /private/i.test(body) || /private/i.test(JSON.stringify(pageProps || {}));
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, code: isPriv ? 'spotify_forbidden' : 'spotify_error', error: isPriv ? 'Private playlist' : 'Could not read tracks' }));
    }

    if (limited && (!Array.isArray(entity?.trackList) || !Number.isInteger(entity.totalCount) || entity.totalCount > entity.trackList.length || entity.trackList.length > 100)) {
      res.writeHead(409, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, code: 'spotify_incomplete', error: 'Spotify exposed only part of this playlist. Connect your account or use Export files.' }));
    }
    const hasMore = false;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: true, name, cover, tracks, hasMore, total, limited }));
  } catch (err) {
    try { logger.log('error', `Spotify import failed: ${err.message}`); } catch (_) {}
    res.writeHead(500, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: false, code: 'spotify_error', error: 'Internal server error' }));
  }
}

function fetchHtmlWithRedirects(targetUrl, maxRedirects = 5, timeoutMs = 15000) {
  return new Promise((resolve, reject) => {
    let redirects = 0;
    function fetchUrl(currentUrl) {
      let parsed;
      try { parsed = new URL(currentUrl); } catch (e) { return reject(e); }
      const client = parsed.protocol === 'http:' ? http : https;
      const req = client.get(currentUrl, {
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
          'Accept-Language': 'en-US,en;q=0.9'
        },
        timeout: timeoutMs
      }, (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          if (++redirects > maxRedirects) {
            return reject(new Error('Too many redirects'));
          }
          const nextUrl = new URL(res.headers.location, currentUrl).toString();
          return fetchUrl(nextUrl);
        }
        let body = '';
        res.on('data', c => body += c);
        res.on('end', () => resolve({ statusCode: res.statusCode, headers: res.headers, body }));
      });
      req.on('timeout', () => { req.destroy(); reject(new Error('timeout')); });
      req.on('error', reject);
    }
    fetchUrl(targetUrl);
  });
}

async function handleAppleImport(req, res, inputUrl) {
  const albumMatch = (inputUrl || '').match(/music\.apple\.com\/(?:[a-z]{2}\/)?album\/(?:[^/]+\/)?(\d+)/i);
  if (albumMatch) {
    try {
      const data = await fetchItunesJson(`https://itunes.apple.com/lookup?id=${albumMatch[1]}&entity=song`);
      const results = (data && Array.isArray(data.results)) ? data.results : [];
      const albumItem = results.find(r => r && r.wrapperType === 'collection');
      if (albumItem) {
        const tracks = results
          .filter(r => r && r.wrapperType === 'track')
          .map(item => {
            const artUrl = (item.artworkUrl100 || albumItem.artworkUrl100 || '').replace('100x100', '600x600');
            return {
              title: item.trackName || '',
              artist: item.artistName || albumItem.artistName || '',
              duration: item.trackTimeMillis ? Math.round(item.trackTimeMillis / 1000) : 0,
              thumbnail: artUrl,
              cover: artUrl
            };
          });
        if (tracks.length > 0) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({
            success: true,
            name: albumItem.collectionName || 'Album',
            cover: (albumItem.artworkUrl100 || '').replace('100x100', '600x600'),
            tracks
          }));
        }
      }
    } catch (_) {}
  }

  const m = (inputUrl || '').match(/music\.apple\.com\/.*?(pl\.(?:u-)?[a-zA-Z0-9_-]+)/i);
  if (!m) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Invalid Apple Music playlist URL' }));
  }

  try {
    const fetched = await fetchHtmlWithRedirects(inputUrl, 5, 15000);
    const { statusCode, body } = fetched;

    if (statusCode === 404) {
      res.writeHead(404, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'not_found', status: 404 }));
    }
    if (statusCode === 429) {
      res.writeHead(429, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'rate_limit', status: 429 }));
    }
    if (statusCode === 401 || statusCode === 403) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'private', status: 403 }));
    }

    let parsedData = null;
    const serverDataMatch = body.match(/<script\s+type=["']application\/json["']\s+id=["']serialized-server-data["'][^>]*>([\s\S]*?)<\/script>/i);
    if (serverDataMatch) {
      try { parsedData = JSON.parse(serverDataMatch[1]); } catch (e) {}
    }
    if (!parsedData) {
      const ldMatch = body.match(/<script\s+id=["']schema:music-playlist["']\s+type=["']application\/ld\+json["'][^>]*>([\s\S]*?)<\/script>/i);
      if (ldMatch) {
        try { parsedData = JSON.parse(ldMatch[1]); } catch (e) {}
      }
    }

    if (!parsedData) {
      const isPriv = /private|sign\s*in|login/i.test(body);
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: isPriv ? 'private' : 'restricted', status: 403 }));
    }

    const tracks = [];
    const seen = new Set();
    let plTitle = '';
    let plCover = '';
    let totalCount = 0;

    function walk(node) {
      if (!node || typeof node !== 'object') return;
      if (Array.isArray(node)) {
        for (const item of node) walk(item);
        return;
      }

      if (!plTitle) {
        if (node.contentDescriptor?.kind === 'playlist' || node.type === 'playlists' || node.type === 'playlist') {
          plTitle = node.title || node.name || node.attributes?.name || '';
          if (node.artwork?.dictionary?.url) plCover = node.artwork.dictionary.url;
          else if (node.artwork?.url) plCover = node.artwork.url;
        } else if (node['@type'] === 'MusicPlaylist') {
          plTitle = node.name || '';
        }
      }

      if (!totalCount && typeof node.trackCount === 'number') {
        totalCount = node.trackCount;
      }

      const title = (typeof node.title === 'string' ? node.title : (typeof node.name === 'string' && (node['@type'] === 'MusicRecording' || node.type === 'songs') ? node.name : '')).trim();
      const artist = (typeof node.artistName === 'string' ? node.artistName : (typeof node.artist === 'string' ? node.artist : (typeof node.byArtist?.name === 'string' ? node.byArtist.name : ''))).trim();
      const durRaw = node.durationInMillis || node.duration || node.duration_ms;
      let duration;
      if (typeof durRaw === 'number') {
        duration = durRaw > 1000 ? Math.round(durRaw / 1000) : Math.round(durRaw);
      } else if (typeof durRaw === 'string' && durRaw.startsWith('PT')) {
        const mDur = durRaw.match(/PT(?:(\d+)M)?(?:(\d+)S)?/);
        if (mDur) duration = (parseInt(mDur[1] || '0', 10) * 60) + parseInt(mDur[2] || '0', 10);
      }

      if (title && artist && (node.contentDescriptor?.kind === 'song' || node.contentDescriptor?.kind === 'music-video' || node.type === 'songs' || node.type === 'song' || node.type === 'library-songs' || node['@type'] === 'MusicRecording' || duration || node.audioTraits)) {
        const key = `${title.toLowerCase()}___${artist.toLowerCase()}`;
        if (!seen.has(key)) {
          seen.add(key);
          let artUrl = node.artwork?.dictionary?.url || node.artwork?.url || '';
          if (artUrl) artUrl = artUrl.replace('{w}x{h}bb.{f}', '600x600bb.jpg').replace('{w}x{h}', '600x600');
          tracks.push({ title, artist, duration, thumbnail: artUrl, cover: artUrl });
        }
        return;
      }

      for (const k of Object.keys(node)) {
        walk(node[k]);
      }
    }

    walk(parsedData);

    if (!plTitle) {
      const ogMatch = body.match(/<meta\s+property=["']og:title["']\s+content=["']([^"']*)["']/i);
      if (ogMatch) {
        plTitle = ogMatch[1].replace(/\s*on Apple Music\s*$/i, '').trim();
      } else {
        const titleMatch = body.match(/<title>([^<]*)<\/title>/i);
        if (titleMatch) {
          plTitle = titleMatch[1].replace(/\s*-\s*Playlist\s*-\s*Apple Music\s*$/i, '').replace(/^[^\w\s]+/, '').trim();
        }
      }
    }

    if (plCover && typeof plCover === 'string' && plCover.includes('{w}x{h}bb.{f}')) {
      plCover = plCover.replace('{w}x{h}bb.{f}', '600x600bb.jpg');
    }

    if (!tracks.length) {
      const isPriv = /private|sign\s*in|login/i.test(body) || !tracks.length;
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: isPriv ? 'private' : 'restricted', status: 403 }));
    }

    const total = totalCount || tracks.length;
    const hasMore = total > tracks.length;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, name: plTitle || 'Apple Music Playlist', cover: plCover, tracks, hasMore, total }));
  } catch (err) {
    try { logger.error('Apple import failed: ' + inputUrl, err); } catch (_) {}
    const isNet = err.message === 'timeout' || /fetch|network|dns|econnrefused|etimedout/i.test(err.message || '');
    res.writeHead(isNet ? 504 : 500, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: isNet ? 'network' : 'unknown', status: isNet ? 504 : 500 }));
  }
}

const YANDEX_API = 'https://api.music.yandex.net';
const YANDEX_HEADERS = {
  'User-Agent': 'Yandex-Music-API',
  'X-Yandex-Music-Client': 'YandexMusicAndroid/24023231',
  'Accept': 'application/json'
};

function parseYandexLink(input) {
  const text = String(input || '').trim();
  let m = text.match(/users\/([^/?#]+)\/playlists\/(\d+)/i);
  if (m) return { type: 'playlist', path: `/users/${m[1]}/playlists/${m[2]}` };
  m = text.match(/playlists\/((?:lk\.)?[a-f0-9-]{8,})/i);
  if (m) return { type: 'playlist', path: `/playlist/${m[1]}` };
  m = text.match(/album\/(\d+)\/track\/(\d+)/i);
  if (m) return { type: 'track', ids: [`${m[2]}:${m[1]}`] };
  m = text.match(/track\/(\d+)/i);
  if (m) return { type: 'track', ids: [m[1]] };
  m = text.match(/album\/(\d+)/i);
  if (m) return { type: 'album', id: m[1] };
  return null;
}

async function yandexRequest(apiPath, options = {}) {
  let lastErr;
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      const response = await fetch(YANDEX_API + apiPath, {
        method: options.method || 'GET',
        headers: Object.assign({}, YANDEX_HEADERS, options.headers || {}),
        body: options.body,
        signal: AbortSignal.timeout(15000)
      });
      if (response.status >= 500 && attempt === 0) {
        await new Promise(r => setTimeout(r, 400));
        continue;
      }
      return response;
    } catch (e) {
      lastErr = e;
    }
  }
  throw lastErr || new Error('network');
}

async function fetchYandexTracksByIds(ids) {
  const found = new Map();
  for (let i = 0; i < ids.length; i += 100) {
    const body = new URLSearchParams({ 'track-ids': ids.slice(i, i + 100).join(',') });
    const response = await yandexRequest('/tracks', {
      method: 'POST',
      body,
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' }
    });
    if (!response.ok) continue;
    const data = await response.json().catch(() => null);
    const list = data && Array.isArray(data.result) ? data.result : [];
    for (const t of list) {
      if (t && t.id != null) found.set(String(t.id), t);
    }
  }
  return found;
}

function yandexCoverUrl(uri, size = '400x400') {
  if (!uri || typeof uri !== 'string') return '';
  const value = uri.replace('%%', size);
  return /^https?:\/\//i.test(value) ? value : 'https://' + value;
}

function normalizeYandexTrack(t, fallbackAlbum = '') {
  if (!t || !t.title) return null;
  let title = String(t.title).trim();
  const version = typeof t.version === 'string' ? t.version.trim() : '';
  if (version && !title.toLowerCase().includes(version.toLowerCase())) title += ` (${version})`;
  const names = Array.isArray(t.artists) ? t.artists.map(a => a && a.name).filter(Boolean) : [];
  const artist = names.join(', ') || (typeof t.artist === 'string' ? t.artist : '');
  const album = Array.isArray(t.albums) && t.albums[0] ? t.albums[0] : null;
  const cover = yandexCoverUrl(t.ogImage || t.coverUri || (album && album.coverUri) || (typeof t.cover === 'string' ? t.cover : '')) || t.thumbnail || t.image || '';
  const duration = t.durationMs ? Math.round(t.durationMs / 1000) : (t.duration ? Math.round(t.duration) : 0);
  return { title, artist, album: (album && album.title) || fallbackAlbum, duration, cover, thumbnail: cover, image: cover };
}

async function handleYandexImport(req, res, inputUrl) {
  const send = (status, body) => {
    res.writeHead(status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(body));
  };
  const fail = (status) => {
    if (status === 401 || status === 403) return send(403, { success: false, error: 'private', status: 403 });
    if (status === 404) return send(404, { success: false, error: 'not found', status: 404 });
    if (status === 429) return send(429, { success: false, error: 'too many requests', status: 429 });
    return send(status || 502, { success: false, error: 'Failed to fetch from Yandex Music', status: status || 502 });
  };

  const link = parseYandexLink(inputUrl);
  if (!link) return send(400, { success: false, error: 'unsupported link', status: 400 });

  try {
    let name = 'Yandex Music Playlist';
    let cover = '';
    let rawTracks = [];

    if (link.type === 'playlist') {
      const response = await yandexRequest(link.path);
      if (!response.ok) return fail(response.status);
      const data = await response.json();
      const r = data && data.result ? data.result : (data || {});
      name = r.title || r.name || name;
      cover = yandexCoverUrl(r.ogImage || r.coverUrl || (r.cover && r.cover.uri) || (typeof r.cover === 'string' ? r.cover : ''));
      const items = Array.isArray(r.tracks) ? r.tracks : [];
      const resolved = new Array(items.length).fill(null);
      const missing = [];
      items.forEach((item, idx) => {
        const t = item && item.track ? item.track : (item && item.title ? item : null);
        if (t && t.title) resolved[idx] = t;
        else if (item && item.id != null) missing.push({ idx, id: String(item.id), key: item.albumId != null ? `${item.id}:${item.albumId}` : String(item.id) });
      });
      if (missing.length) {
        const found = await fetchYandexTracksByIds(missing.map(m => m.key));
        for (const m of missing) resolved[m.idx] = found.get(m.id) || null;
      }
      rawTracks = resolved;
    } else if (link.type === 'album') {
      const response = await yandexRequest(`/albums/${link.id}/with-tracks`);
      if (!response.ok) return fail(response.status);
      const data = await response.json();
      const r = data && data.result ? data.result : {};
      name = r.title || 'Yandex Music Album';
      cover = yandexCoverUrl(r.ogImage || r.coverUri);
      rawTracks = (Array.isArray(r.volumes) ? r.volumes : []).flat();
      rawTracks = rawTracks.map(t => (t && !t.albums ? Object.assign({}, t, { albums: [{ title: r.title, coverUri: r.coverUri }] }) : t));
    } else {
      const found = await fetchYandexTracksByIds(link.ids);
      rawTracks = Array.from(found.values());
      if (!rawTracks.length) return fail(404);
      const first = normalizeYandexTrack(rawTracks[0]);
      name = first ? first.title : 'Yandex Music Track';
      cover = first ? first.cover : '';
    }

    const tracks = rawTracks.map(t => normalizeYandexTrack(t)).filter(Boolean);
    if (!tracks.length) return fail(404);
    return send(200, { success: true, name, cover, tracks, total: rawTracks.length, skipped: rawTracks.length - tracks.length });
  } catch (err) {
    try { logger.error('Yandex import failed: ' + inputUrl, err); } catch (_) {}
    const isNet = err && (err.name === 'TimeoutError' || err.name === 'AbortError' || /fetch|network|dns|econnrefused|etimedout|timeout/i.test(err.message || ''));
    return send(isNet ? 504 : 500, { success: false, error: isNet ? 'network' : (err.message || 'unknown'), status: isNet ? 504 : 500 });
  }
}

function parseSmartArtistAndTitle(rawTitle, rawArtist) {
  let title = String(rawTitle || '').trim();
  let artist = String(rawArtist || '').replace(/\s*-\s*Topic$/i, '').replace(/\bVEVO$/i, '').trim();

  title = title
    .replace(/\s*[\(\[]\s*(?:official\s*(?:music\s*)?(?:video|audio|lyric\s*video|visualizer)|lyrics?\s*video|lyrics?|visualizer|hd|hq|4k|remastered\s*\d*|mv|clip\s*officiel|официальный\s*клип|премьера\s*клипа|премьера\s*трека)\s*[\)\]]/gi, '')
    .trim();

  const sepMatch = title.match(/^(.+?)\s+(?:[-–—]|\/\/)\s+(.+)$/);
  if (sepMatch) {
    const left = sepMatch[1].trim();
    const right = sepMatch[2].trim();
    const normLeft = left.toLowerCase();
    const normUploader = artist.toLowerCase();
    const isGenericChannel = !normUploader || /unknown|various|music|records|channel|archive|vibes|lyrics|topic|sound|audio|prod|beats|ost|ch\./i.test(normUploader);
    if (left.length >= 2 && left.length <= 60 && right.length >= 2) {
      if (isGenericChannel || normUploader === normLeft || normUploader.includes(normLeft) || !right.toLowerCase().includes(normUploader)) {
        artist = left;
        title = right;
      }
    }
  }

  return {
    title: title || 'untitled',
    artist: artist || 'unknown artist'
  };
}

async function fetchYoutubePlaylistDirect(listId, platform) {
  const result = { name: 'YouTube Playlist', cover: '', tracks: [] };
  try {
    const browseId = listId.startsWith('VL') ? listId : ('VL' + listId);
    const body = {
      context: {
        client: {
          clientName: 'WEB',
          clientVersion: '2.20250101.00.00',
          hl: 'en',
          gl: 'US'
        }
      },
      browseId
    };

    const res = await fetch('https://www.youtube.com/youtubei/v1/browse?prettyPrint=false', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
      },
      body: JSON.stringify(body)
    });

    if (!res.ok) return result;
    const json = await res.json();

    function getText(obj) {
      if (!obj) return '';
      if (typeof obj === 'string') return obj;
      if (obj.simpleText) return obj.simpleText;
      if (Array.isArray(obj.runs)) return obj.runs.map(r => r && r.text ? r.text : '').join('');
      return '';
    }

    if (json.header) {
      const phr = json.header.playlistHeaderRenderer;
      if (phr) {
        if (phr.title) result.name = getText(phr.title) || result.name;
        if (phr.playlistHeaderBannerRenderer?.heroImage?.thumbnails) {
          const thumbs = phr.playlistHeaderBannerRenderer.heroImage.thumbnails;
          if (thumbs.length > 0) result.cover = thumbs[thumbs.length - 1].url || '';
        }
      }
      const mdhr = json.header.musicDetailHeaderRenderer;
      if (mdhr) {
        if (mdhr.title) result.name = getText(mdhr.title) || result.name;
        if (mdhr.thumbnail?.croppedSquareThumbnailRenderer?.thumbnail?.thumbnails) {
          const thumbs = mdhr.thumbnail.croppedSquareThumbnailRenderer.thumbnail.thumbnails;
          if (thumbs.length > 0) result.cover = thumbs[thumbs.length - 1].url || '';
        }
      }
    }
    if (!result.cover && json.microformat?.microformatDataRenderer?.thumbnail?.thumbnails) {
      const thumbs = json.microformat.microformatDataRenderer.thumbnail.thumbnails;
      if (thumbs.length > 0) result.cover = thumbs[thumbs.length - 1].url || '';
    }
    if (json.microformat?.microformatDataRenderer?.title) {
      result.name = getText(json.microformat.microformatDataRenderer.title) || result.name;
    }

    function parseDurationStr(str) {
      if (!str) return 0;
      const parts = str.trim().split(':').map(Number);
      if (parts.some(isNaN)) return 0;
      if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
      if (parts.length === 2) return parts[0] * 60 + parts[1];
      return parts[0] || 0;
    }

    const seenIds = new Set();

    function walk(node) {
      if (!node || typeof node !== 'object') return;

      if (node.playlistVideoRenderer) {
        const item = node.playlistVideoRenderer;
        const id = item.videoId;
        if (id && !seenIds.has(id)) {
          seenIds.add(id);
          const rawT = getText(item.title) || 'untitled';
          const rawA = getText(item.shortBylineText) || 'unknown artist';
          const smartMeta = parseSmartArtistAndTitle(rawT, rawA);
          let title = smartMeta.title;
          let artist = smartMeta.artist;

          let duration = 0;
          if (item.lengthSeconds) {
            duration = parseInt(item.lengthSeconds, 10) || 0;
          } else if (item.lengthText) {
            duration = parseDurationStr(getText(item.lengthText));
          }

          let thumbnail = `https://i.ytimg.com/vi/${id}/hqdefault.jpg`;
          if (item.thumbnail?.thumbnails?.length) {
            thumbnail = item.thumbnail.thumbnails[item.thumbnail.thumbnails.length - 1].url || thumbnail;
          }

          result.tracks.push({
            id: String(id),
            title,
            artist: artist || 'unknown artist',
            duration,
            thumbnail,
            url: `https://www.youtube.com/watch?v=${id}`,
            platform: platform === 'ytmusic' ? 'ytmusic' : 'youtube',
            isCached: false
          });
        }
      }

      if (node.musicResponsiveListItemRenderer) {
        const item = node.musicResponsiveListItemRenderer;
        const id = item.playlistItemData?.videoId || item.doubleTapCommand?.watchEndpoint?.videoId;
        if (id && !seenIds.has(id)) {
          seenIds.add(id);
          const flex = item.flexColumns || [];
          let rawT = '';
          let rawA = '';
          if (flex[0]?.musicResponsiveListItemFlexColumnRenderer?.text) {
            rawT = getText(flex[0].musicResponsiveListItemFlexColumnRenderer.text);
          }
          if (flex[1]?.musicResponsiveListItemFlexColumnRenderer?.text) {
            const runs = flex[1].musicResponsiveListItemFlexColumnRenderer.text.runs || [];
            if (runs.length > 0) rawA = runs[0].text || '';
          }
          const smartMeta = parseSmartArtistAndTitle(rawT, rawA);
          let title = smartMeta.title;
          let artist = smartMeta.artist;

          let duration = 0;
          const fixed = item.fixedColumns || [];
          if (fixed[0]?.musicResponsiveListItemFixedColumnRenderer?.text) {
            duration = parseDurationStr(getText(fixed[0].musicResponsiveListItemFixedColumnRenderer.text));
          }

          let thumbnail = `https://i.ytimg.com/vi/${id}/hqdefault.jpg`;
          if (item.thumbnail?.musicThumbnailRenderer?.thumbnail?.thumbnails?.length) {
            const ths = item.thumbnail.musicThumbnailRenderer.thumbnail.thumbnails;
            thumbnail = ths[ths.length - 1].url || thumbnail;
          }

          result.tracks.push({
            id: String(id),
            title,
            artist: artist || 'unknown artist',
            duration,
            thumbnail,
            url: `https://www.youtube.com/watch?v=${id}`,
            platform: platform === 'ytmusic' ? 'ytmusic' : 'youtube',
            isCached: false
          });
        }
      }

      for (const key of Object.keys(node)) {
        walk(node[key]);
      }
    }

    walk(json);
    if (!result.cover && result.tracks.length > 0 && result.tracks[0].thumbnail) {
      result.cover = result.tracks[0].thumbnail;
    }
  } catch (err) {
    try { logger.error('fetchYoutubePlaylistDirect failed: ' + err.message); } catch (_) {}
  }
  return result;
}

async function handlePlaylistImport(req, res, inputUrl) {
  if (typeof inputUrl === 'string' && (inputUrl.includes('on.soundcloud.com') || inputUrl.includes('soundcloud.app.goo.gl'))) {
    try {
      const resp = await fetch(inputUrl, { redirect: 'follow', headers: { 'User-Agent': 'Mozilla/5.0' } });
      if (resp && resp.url) inputUrl = resp.url;
    } catch (_) {}
  }

  let parsed;
  try {
    parsed = new URL(inputUrl);
  } catch (e) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Unsupported link' }));
  }

  const host = (parsed.hostname || '').toLowerCase();
  const isSoundCloud = host === 'soundcloud.com' || host === 'www.soundcloud.com' || host.endsWith('.soundcloud.com');
  const isYouTube = host === 'youtube.com' || host === 'music.youtube.com' || host === 'www.youtube.com' || host === 'youtu.be' || host.endsWith('.youtube.com');

  if (!isSoundCloud && !isYouTube) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Unsupported link' }));
  }

  if (isSoundCloud && !inputUrl.includes('/s-')) {
    try {
      const cleanUrlObj = new URL(inputUrl);
      const toDelete = [];
      for (const key of cleanUrlObj.searchParams.keys()) {
        if (key === 'si' || key.toLowerCase().startsWith('utm_')) {
          toDelete.push(key);
        }
      }
      for (const k of toDelete) cleanUrlObj.searchParams.delete(k);
      inputUrl = cleanUrlObj.toString();
      parsed = new URL(inputUrl);
    } catch (_) {}
  }

  const platform = isSoundCloud ? 'soundcloud' : (host === 'music.youtube.com' ? 'ytmusic' : 'youtube');
  const listId = parsed.searchParams.get('list') || '';

  if (isSoundCloud && /\/likes\/?(?:[?#]|$)/i.test(inputUrl)) {
    try {
      let cid = await refreshSoundCloudClientId(false);
      let user = null;

      try {
        const pageRes = await fetch(inputUrl, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36' } });
        if (pageRes.ok) {
          const pageHtml = await pageRes.text();
          const hyd = pageHtml.match(/window\.__sc_hydration\s*=\s*(\[[\s\S]*?\]);\s*<\/script>/);
          if (hyd) {
            const list = JSON.parse(hyd[1]);
            user = list.find(x => x.hydratable === 'user')?.data;
          }
        }
      } catch (_) {}

      if (!user) {
        const cleanUserUrl = inputUrl.replace(/\/likes\/?(?:[?#].*)?$/i, '');
        let resolveUrl = `https://api-v2.soundcloud.com/resolve?url=${encodeURIComponent(cleanUserUrl)}&client_id=${cid}`;
        let resolveRes = await fetch(resolveUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
        if (resolveRes.status === 401 || resolveRes.status === 403) {
          cid = await refreshSoundCloudClientId(true);
          resolveUrl = `https://api-v2.soundcloud.com/resolve?url=${encodeURIComponent(cleanUserUrl)}&client_id=${cid}`;
          resolveRes = await fetch(resolveUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
        }
        if (resolveRes.ok) {
          user = await resolveRes.json();
        }
      }

      const userId = user && (user.id || user.urn?.split(':').pop());
      if (userId) {
        const userName = user.username || user.name || 'User';
        const cover = user.avatar_url || (user.visuals && user.visuals.visuals?.[0]?.visual_url) || '';
        let nextUrl = `https://api-v2.soundcloud.com/users/${userId}/likes?limit=200&client_id=${cid}`;
        let pageCount = 0;
        const allItems = [];

        while (nextUrl && pageCount < 25) {
          pageCount++;
          const fetchUrl = nextUrl.includes('client_id=') ? nextUrl : `${nextUrl}&client_id=${cid}`;
          let lRes = await fetch(fetchUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
          if (lRes.status === 401 || lRes.status === 403) {
            cid = await refreshSoundCloudClientId(true);
            const retryUrl = fetchUrl.replace(/client_id=[^&]+/, `client_id=${cid}`);
            lRes = await fetch(retryUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
          }
          if (!lRes.ok) break;
          const lData = await lRes.json();
          if (Array.isArray(lData.collection)) {
            allItems.push(...lData.collection);
          }
          nextUrl = lData.next_href || null;
        }

        const tracks = [];
        for (const item of allItems) {
          const t = item?.track || (item?.title ? item : null);
          if (!t || !t.id || !t.title) continue;
          const smartMeta = parseSmartArtistAndTitle(t.title || 'untitled', (t.user && (t.user.username || t.user.name)) || 'unknown artist');
          tracks.push({
            id: String(t.id),
            title: smartMeta.title,
            artist: smartMeta.artist,
            duration: Math.round((t.duration || t.full_duration || 0) / 1000),
            thumbnail: t.artwork_url || (t.user && t.user.avatar_url) || '',
            url: t.permalink_url || '',
            platform: 'soundcloud',
            isCached: false
          });
        }


        res.writeHead(200, { 'Content-Type': 'application/json' });
        return res.end(JSON.stringify({
          success: true,
          name: userName + ' - Likes',
          cover,
          tracks
        }));
      }
    } catch (scLikesErr) {
      try { logger.error('SoundCloud likes import failed: ' + scLikesErr.message); } catch (_) {}
    }
  }

  if (isSoundCloud && inputUrl.includes('/sets/')) {
    try {
      const secretMatch = inputUrl.match(/\/(s-[a-zA-Z0-9_-]+)/);
      const secretToken = secretMatch ? secretMatch[1] : '';
      let cid = await refreshSoundCloudClientId(false);
      let pl = null;

      try {
        const page = await fetch(inputUrl, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36' } }).then(r => r.text());
        const hyd = page.match(/window\.__sc_hydration\s*=\s*(\[[\s\S]*?\]);\s*<\/script>/);
        if (hyd) {
          const list = JSON.parse(hyd[1]);
          pl = list.find(x => x.hydratable === 'playlist')?.data;
          if (!pl) {
            for (const item of list) {
              if (item.data && (item.data.kind === 'playlist' || Array.isArray(item.data.tracks))) {
                pl = item.data;
                break;
              }
            }
          }
        }
      } catch (_) {}

      if (!pl) {
        let resolveUrl = `https://api-v2.soundcloud.com/resolve?url=${encodeURIComponent(inputUrl)}&client_id=${cid}${secretToken ? '&secret_token=' + secretToken : ''}`;
        let resolveRes = await fetch(resolveUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
        if (resolveRes.status === 401 || resolveRes.status === 403) {
          cid = await refreshSoundCloudClientId(true);
          resolveUrl = `https://api-v2.soundcloud.com/resolve?url=${encodeURIComponent(inputUrl)}&client_id=${cid}${secretToken ? '&secret_token=' + secretToken : ''}`;
          resolveRes = await fetch(resolveUrl, { headers: { 'User-Agent': 'Mozilla/5.0' } });
        }
        if (resolveRes.ok) {
          pl = await resolveRes.json();
        }
      }

      if (pl && Array.isArray(pl.tracks)) {
        const tracksById = new Map();
        for (const t of pl.tracks) {
          if (t && t.title) tracksById.set(t.id, t);
        }
        const missing = pl.tracks.filter(t => t && !t.title).map(t => t.id);
        for (let i = 0; i < missing.length; i += 50) {
          const chunk = missing.slice(i, i + 50);
          try {
            let u = `https://api-v2.soundcloud.com/tracks?ids=${chunk.join(',')}&client_id=${cid}${secretToken ? '&secret_token=' + secretToken : ''}`;
            let tRes = await fetch(u, { headers: { 'User-Agent': 'Mozilla/5.0' } });
            if (tRes.status === 401 || tRes.status === 403) {
              cid = await refreshSoundCloudClientId(true);
              u = `https://api-v2.soundcloud.com/tracks?ids=${chunk.join(',')}&client_id=${cid}${secretToken ? '&secret_token=' + secretToken : ''}`;
              tRes = await fetch(u, { headers: { 'User-Agent': 'Mozilla/5.0' } });
            }
            if (tRes.ok) {
              const items = await tRes.json();
              if (Array.isArray(items)) {
                for (const it of items) {
                  if (it && it.id) tracksById.set(it.id, it);
                }
              }
            }
          } catch (_) {}
        }
        const full = pl.tracks.map(t => (t && t.id ? (tracksById.get(t.id) || t) : t)).filter(t => t && t.title);
        const tracks = full.map(t => {
          const smartMeta = parseSmartArtistAndTitle(t.title || 'untitled', (t.user && (t.user.username || t.user.name)) || 'unknown artist');
          return {
            id: String(t.id),
            title: smartMeta.title,
            artist: smartMeta.artist,
            duration: Math.round((t.duration || t.full_duration || 0) / 1000),
            thumbnail: t.artwork_url || (t.user && t.user.avatar_url) || '',
            url: t.permalink_url || '',
            platform: 'soundcloud',
            isCached: false
          };
        });

        const plCover = pl.artwork_url || '';
        if (tracks.length > 0) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({
            success: true,
            name: pl.title || 'SoundCloud Playlist',
            cover: plCover,
            tracks
          }));
        }
      }
    } catch (_) {}
  }
  const targetUrl = (isYouTube && listId) ? ('https://www.youtube.com/playlist?list=' + encodeURIComponent(listId)) : inputUrl;
  const args = [
    '--dump-single-json',
    '--ignore-errors',
    '--no-warnings',
    '--no-check-certificates',
    '--playlist-end',
    '5000'
  ];
  if (isYouTube) {
    args.unshift('--flat-playlist');
    args.push('--extractor-args', 'youtube:player_client=web,android');
  }
  args.push(targetUrl);

  try {
    let raw = await executeYtDlp(args, 60000);
    let data = JSON.parse(raw);
    let entries = Array.isArray(data.entries) ? data.entries : [data];

    if (entries.length > 0 && !entries[0].title && args.includes('--flat-playlist')) {
      const deepArgs = args.filter(a => a !== '--flat-playlist');
      const deepRaw = await executeYtDlp(deepArgs, 60000);
      data = JSON.parse(deepRaw);
      entries = Array.isArray(data.entries) ? data.entries : [data];
    }

    const tracks = [];

    for (const item of entries) {
      if (!item || !item.id) continue;
      if (item.title === '[Private video]' || item.title === '[Deleted video]') continue;

      const trackUrl = isYouTube
        ? `https://www.youtube.com/watch?v=${item.id}`
        : (item.webpage_url || item.url);
      if (!trackUrl) continue;

      let rawTitleVal = (item.title || item.track || item.fulltitle || item.name || '').trim();
      let rawArtistVal = (item.artist || (Array.isArray(item.artists) ? item.artists.join(', ') : '') || item.creator || item.channel || item.uploader || item.album_artist || '').trim();
      const smartMeta = parseSmartArtistAndTitle(rawTitleVal, rawArtistVal);
      let titleVal = smartMeta.title;
      let artistVal = smartMeta.artist;

      let thumbnail = '';
      if (isYouTube) {
        thumbnail = `https://i.ytimg.com/vi/${item.id}/hqdefault.jpg`;
      } else {
        if (Array.isArray(item.thumbnails) && item.thumbnails.length > 0) {
          const t = item.thumbnails.find(x => x.id === 't500x500' || x.id === 'large' || x.id === 'crop' || x.id === 'original') || item.thumbnails[item.thumbnails.length - 1];
          thumbnail = (t && t.url) ? t.url : '';
        }
        if (!thumbnail) thumbnail = item.thumbnail || item.artwork_url || item.avatar_url || '';
      }

      tracks.push({
        id: String(item.id),
        title: titleVal,
        artist: artistVal,
        duration: Math.round(item.duration || 0),
        thumbnail,
        url: trackUrl,
        platform,
        isCached: false
      });
    }

    if (!tracks.length) {
      if (isYouTube && listId) {
        const fallbackPl = await fetchYoutubePlaylistDirect(listId, platform);
        if (fallbackPl && fallbackPl.tracks && fallbackPl.tracks.length > 0) {
          const fbCover = fallbackPl.cover || '';
          res.writeHead(200, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({
            success: true,
            name: fallbackPl.name || data.title || 'YouTube Playlist',
            cover: fbCover,
            tracks: fallbackPl.tracks
          }));
        }
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'No tracks found' }));
    }

    let cover = data.coverUrl || data.ogImage || '';
    if (!cover && Array.isArray(data.thumbnails) && data.thumbnails.length > 0) {
      const last = data.thumbnails[data.thumbnails.length - 1];
      cover = (last && last.url) ? last.url : (typeof last === 'string' ? last : '');
    }
    if (!cover && data.thumbnail) {
      cover = typeof data.thumbnail === 'string' ? data.thumbnail : (data.thumbnail.url || '');
    }
    if (!cover && tracks.length === 1 && tracks[0] && tracks[0].thumbnail) {
      cover = tracks[0].thumbnail;
    }
    if (!cover) cover = '';

    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, name: data.title || 'Imported playlist', cover, tracks }));
  } catch (err) {
    if (isYouTube && listId) {
      try {
        const fallbackPl = await fetchYoutubePlaylistDirect(listId, platform);
        if (fallbackPl && fallbackPl.tracks && fallbackPl.tracks.length > 0) {
          const fbCover = fallbackPl.cover || '';
          res.writeHead(200, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({
            success: true,
            name: fallbackPl.name || 'YouTube Playlist',
            cover: fbCover,
            tracks: fallbackPl.tracks
          }));
        }
      } catch (_) {}
    }
    try { logger.error('Playlist import failed: ' + inputUrl, err); } catch (_) {}
    res.writeHead(500, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: err.message }));
  }
}

const SPOTIFY_SCOPES = 'user-library-read playlist-read-private playlist-read-collaborative';
let spotifyAuth = { verifier: '', state: '', clientId: '', token: '', refreshToken: '', expiresAt: 0 };
let spotifyAuthError = '';
let spotifyAuthLoaded = false;

let spotifyRefreshPromise = null;
const spotifyAuthPath = path.join(DATA_DIR, 'spotify-auth.enc');
const spotifySafeStorage = process.versions.electron ? require('electron').safeStorage : null;

function canStoreSpotifyAuth() {
  return spotifySafeStorage?.isEncryptionAvailable() &&
    (process.platform !== 'linux' || spotifySafeStorage.getSelectedStorageBackend() !== 'basic_text');
}

function loadSpotifyAuth() {
  if (spotifyAuthLoaded) return;
  if (!canStoreSpotifyAuth()) return;
  spotifyAuthLoaded = true;
  try {
    const saved = JSON.parse(spotifySafeStorage.decryptString(fs.readFileSync(spotifyAuthPath)));
    if (/^[a-f0-9]{32}$/i.test(saved.clientId) && typeof saved.refreshToken === 'string' && saved.refreshToken) {
      spotifyAuth = { ...spotifyAuth, clientId: saved.clientId, refreshToken: saved.refreshToken };
    }
  } catch (e) {
    if (e.code !== 'ENOENT') spotifyAuthError = 'Stored Spotify login could not be read. Please connect again.';
  }
}

function saveSpotifyAuth() {
  if (!canStoreSpotifyAuth()) return false;
  const tmp = `${spotifyAuthPath}.tmp`;
  try {
    fs.mkdirSync(DATA_DIR, { recursive: true });
    fs.writeFileSync(tmp, spotifySafeStorage.encryptString(JSON.stringify({ clientId: spotifyAuth.clientId, refreshToken: spotifyAuth.refreshToken })), { mode: 0o600 });
    fs.renameSync(tmp, spotifyAuthPath);
    return true;
  } catch (e) {
    try { fs.rmSync(tmp, { force: true }); } catch (_) {}
    return false;
  }
}

function clearStoredSpotifyAuth() {
  fs.rmSync(spotifyAuthPath, { force: true });
}

function getSpotifyRedirectUri() {
  const a = server.address();
  const port = (a && typeof a === 'object' && a.port) ? a.port : PORT;
  return `http://127.0.0.1:${port}/api/spotify-callback`;
}

function requestSpotifyToken(params) {
  return new Promise((resolve, reject) => {
    const postData = new URLSearchParams(params).toString();

    const req = https.request('https://accounts.spotify.com/api/token', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        'Content-Length': Buffer.byteLength(postData)
      },
      timeout: 15000
    }, (resp) => {
      let body = '';
      resp.on('data', c => body += c);
      resp.on('end', () => {
        try {
          const data = JSON.parse(body);
          resolve({ status: resp.statusCode, data });
        } catch (e) {
          resolve({ status: resp.statusCode, error: e });
        }
      });
    });
    req.on('error', reject);
    req.on('timeout', () => { req.destroy(); reject(new Error('Token exchange timed out')); });
    req.write(postData);
    req.end();
  });
}

async function getSpotifyAccessToken(forceRefresh = false) {
  loadSpotifyAuth();
  if (!forceRefresh && spotifyAuth.token && (!spotifyAuth.expiresAt || Date.now() < spotifyAuth.expiresAt - 60000)) return spotifyAuth.token;
  if (!spotifyAuth.refreshToken) throw new Error('Spotify session expired. Connect your account again.');
  if (!spotifyRefreshPromise) {
    spotifyRefreshPromise = (async () => {
      const session = spotifyAuth;
      let result;
      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          result = await requestSpotifyToken({ grant_type: 'refresh_token', refresh_token: session.refreshToken, client_id: session.clientId });
        } catch (err) {
          result = undefined;
          if (attempt === 2) throw err;
        }
        if (result && result.status !== 429 && result.status < 500) break;
        if (attempt < 2) await new Promise(r => setTimeout(r, 250 * (attempt + 1)));
      }
      if (spotifyAuth !== session) throw new Error('Spotify session changed. Try again.');
      if (result.data?.error === 'invalid_grant') {
        spotifyAuth.token = '';
        spotifyAuth.refreshToken = '';
        spotifyAuth.expiresAt = 0;
        clearStoredSpotifyAuth();
        throw new Error('Spotify login expired. Connect your account again.');
      }
      if (result.status !== 200 || typeof result.data?.access_token !== 'string' || !result.data.access_token || !Number.isFinite(result.data.expires_in) || result.data.expires_in <= 0) {
        throw new Error(`Spotify token refresh failed (HTTP ${result.status}). Try again later.`);
      }
      spotifyAuth.token = result.data.access_token;
      spotifyAuth.expiresAt = Date.now() + result.data.expires_in * 1000;
      spotifyAuthError = '';
      if (typeof result.data.refresh_token === 'string' && result.data.refresh_token) {
        spotifyAuth.refreshToken = result.data.refresh_token;
        if (!saveSpotifyAuth()) spotifyAuthError = 'Spotify login could not be saved securely; reconnect after restarting Moodex.';
      }
      return spotifyAuth.token;
    })().finally(() => { spotifyRefreshPromise = null; });
  }
  return spotifyRefreshPromise;
}

function spotifyApiGet(requestUrl, token) {
  return new Promise((resolve, reject) => {
    const u = new URL(requestUrl);
    if (u.protocol !== 'https:' || u.hostname !== 'api.spotify.com') return reject(new Error('Invalid Spotify API URL'));
    const req = https.get(u, {
      headers: {
        'Authorization': `Bearer ${token}`,
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
      },
      timeout: 15000
    }, (resp) => {
      let body = '';
      resp.on('data', c => body += c);
      resp.on('end', () => {
        resolve({ status: resp.statusCode, headers: resp.headers, body });
      });
    });
    req.on('error', reject);
    req.on('timeout', () => { req.destroy(); reject(new Error('Spotify API timed out')); });
  });
}

async function spotifyGetWithRetry(requestUrl) {
  let token = await getSpotifyAccessToken();
  let resp = await spotifyApiGet(requestUrl, token);
  if (resp.status === 401 && spotifyAuth.refreshToken) {
    token = await getSpotifyAccessToken(true);
    resp = await spotifyApiGet(requestUrl, token);
  }
  for (let attempt = 0; resp.status === 429 && attempt < 3; attempt++) {
    const retryAfter = spotifyRetryAfterSeconds(resp);
    if (retryAfter > 30) return resp;
    await new Promise(r => setTimeout(r, retryAfter * 1000));
    resp = await spotifyApiGet(requestUrl, token);
  }
  return resp;
}

function spotifyRetryAfterSeconds(resp) {
  const raw = resp.headers?.['retry-after'];
  const seconds = Number(raw);
  if (raw !== undefined && Number.isFinite(seconds) && seconds >= 0) return seconds;
  const date = Date.parse(raw);
  return Number.isFinite(date) ? Math.max(0, (date - Date.now()) / 1000) : 1;
}

function spotifyApiFailure(resp, endpoint) {
  let detail = '';
  try {
    const error = JSON.parse(resp.body).error;
    detail = typeof error === 'string' ? error : (error?.message || '');
  } catch (e) {}
  const failure = new Error(resp.status === 429
    ? 'Spotify rate limited the request. Try again later.'
    : `Spotify ${endpoint} returned HTTP ${resp.status}${detail ? `: ${detail}` : ''}`);
  failure.status = resp.status;
  return failure;
}

async function handleSpotifyLibrary(req, res, query) {
  loadSpotifyAuth();
  if (!spotifyAuth.token && !spotifyAuth.refreshToken) {
    res.writeHead(401, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Unauthorized' }));
  }

  const wantLikes = query.likes === '1' || query.likes === 'true';
  const wantPlaylists = query.playlists === '1' || query.playlists === 'true';

  let likes = [];
  let playlists = [];
  const skippedPlaylists = [];

  try {
    if (wantLikes) {
      let nextUrl = 'https://api.spotify.com/v1/me/tracks?limit=50';
      while (nextUrl && likes.length < 5000) {
        const resp = await spotifyGetWithRetry(nextUrl);
        if (resp.status < 200 || resp.status >= 300) throw spotifyApiFailure(resp, 'saved tracks');
        const data = JSON.parse(resp.body);
        if (!Array.isArray(data.items)) throw new Error('Invalid Spotify saved tracks response');
        const items = data.items;
        for (const it of items) {
          const t = it?.item || it?.track;
          if (!t || t.is_local || t.type === 'episode') continue;
          const artist = (Array.isArray(t.artists) && t.artists[0]?.name) || '';
          const title = t.name || '';
          const duration = t.duration_ms ? Math.round(t.duration_ms / 1000) : undefined;
          if (title) likes.push({ title, artist, duration });
          if (likes.length >= 5000) break;
        }
        nextUrl = data.next || null;
      }
    }

    if (wantPlaylists) {
      let userPlaylists = [];
      let plNext = 'https://api.spotify.com/v1/me/playlists?limit=50';
      while (plNext) {
        const resp = await spotifyGetWithRetry(plNext);
        if (resp.status < 200 || resp.status >= 300) throw spotifyApiFailure(resp, 'playlists');
        const data = JSON.parse(resp.body);
        if (!Array.isArray(data.items)) throw new Error('Invalid Spotify playlists response');
        const items = data.items;
        for (const pl of items) {
          if (pl && pl.id && pl.name) {
            userPlaylists.push({ id: pl.id, name: pl.name });
          }
        }
        plNext = data.next || null;
      }

      playlistLoop: for (const pl of userPlaylists) {
        const plTracks = [];
        let itemUrl = `https://api.spotify.com/v1/playlists/${encodeURIComponent(pl.id)}/items?limit=50`;
        let resp = await spotifyGetWithRetry(itemUrl);
        if (resp.status === 404 || resp.status === 400) {
          itemUrl = `https://api.spotify.com/v1/playlists/${encodeURIComponent(pl.id)}/tracks?limit=50`;
          resp = await spotifyGetWithRetry(itemUrl);
        }

        if (resp.status === 403) {
          skippedPlaylists.push({ name: pl.name, error: spotifyApiFailure(resp, `playlist items (${pl.name})`).message });
          continue;
        }
        if (resp.status < 200 || resp.status >= 300) throw spotifyApiFailure(resp, `playlist items (${pl.name})`);

        const pageData = JSON.parse(resp.body);
        if (!Array.isArray(pageData.items)) throw new Error(`Invalid Spotify playlist items (${pl.name}) response`);
        const pageItems = pageData.items;
        for (const it of pageItems) {
          const t = it?.item || it?.track;
          if (!t || t.is_local || t.type === 'episode') continue;
          const artist = (Array.isArray(t.artists) && t.artists[0]?.name) || '';
          const title = t.name || '';
          const duration = t.duration_ms ? Math.round(t.duration_ms / 1000) : undefined;
          if (title) plTracks.push({ title, artist, duration });
        }
        let trackNext = pageData.next || null;
        while (trackNext) {
          const nextResp = await spotifyGetWithRetry(trackNext);
          if (nextResp.status === 403) {
            skippedPlaylists.push({ name: pl.name, error: spotifyApiFailure(nextResp, `playlist items (${pl.name})`).message });
            continue playlistLoop;
          }
          if (nextResp.status < 200 || nextResp.status >= 300) throw spotifyApiFailure(nextResp, `playlist items (${pl.name})`);
          const nextData = JSON.parse(nextResp.body);
          if (!Array.isArray(nextData.items)) throw new Error(`Invalid Spotify playlist items (${pl.name}) response`);
          const nextItems = nextData.items;
          for (const it of nextItems) {
            const t = it?.item || it?.track;
            if (!t || t.is_local || t.type === 'episode') continue;
            const artist = (Array.isArray(t.artists) && t.artists[0]?.name) || '';
            const title = t.name || '';
            const duration = t.duration_ms ? Math.round(t.duration_ms / 1000) : undefined;
            if (title) plTracks.push({ title, artist, duration });
          }
          trackNext = nextData.next || null;
        }
        playlists.push({ name: pl.name, tracks: plTracks });
      }
    }

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: true, partial: skippedPlaylists.length > 0, likes, playlists, skippedPlaylists }));
  } catch (err) {
    res.writeHead(err.status === 403 ? 403 : err.status === 429 ? 429 : 500, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: false, error: err.message }));
  }
}

function callTranslate(text, to) {
  return new Promise((resolve) => {
    const clients = ['dict-chrome-ex', 'gtx'];
    let idx = 0;
    function tryNext() {
      if (idx >= clients.length) return resolve(null);
      const c = clients[idx++];
      const u = `https://translate.googleapis.com/translate_a/single?client=${c}&sl=auto&tl=${encodeURIComponent(to)}&dt=t&q=${encodeURIComponent(text)}`;
      const req = https.get(u, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 8000 }, (res) => {
        let b = '';
        res.on('data', chunk => b += chunk);
        res.on('end', () => {
          if (res.statusCode !== 200) return tryNext();
          try {
            const data = JSON.parse(b);
            if (data && Array.isArray(data[0])) {
              const joined = data[0].map(s => s[0]).join('').split('\n');
              return resolve(joined);
            }
          } catch (e) {}
          tryNext();
        });
      });
      req.on('error', tryNext);
      req.on('timeout', () => { req.destroy(); tryNext(); });
    }
    tryNext();
  });
}

async function handleTranslate(req, res, lines, to = 'en') {
  if (!Array.isArray(lines) || lines.length === 0) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, translations: [] }));
  }

  const chunks = [];
  let curChunk = [];
  let curLen = 0;
  for (const line of lines) {
    if (curChunk.length > 0 && curLen + line.length + 1 > 1800) {
      chunks.push(curChunk);
      curChunk = [];
      curLen = 0;
    }
    curChunk.push(line);
    curLen += line.length + 1;
  }
  if (curChunk.length > 0) chunks.push(curChunk);

  const allTranslations = [];
  for (const chunk of chunks) {
    const joined = chunk.join('\n');
    let chunkTrans = await callTranslate(joined, to);
    if (!chunkTrans || chunkTrans.length !== chunk.length) {
      chunkTrans = [];
      for (const line of chunk) {
        if (!line.trim()) {
          chunkTrans.push('');
          continue;
        }
        const single = await callTranslate(line, to);
        chunkTrans.push((single && single[0]) ? single[0] : line);
      }
    }
    allTranslations.push(...chunkTrans);
  }

  res.writeHead(200, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ success: true, translations: allTranslations }));
}

const albumCache = new Map();

function getAlbumCache(key) {
  const entry = albumCache.get(key);
  if (!entry) return null;
  if (Date.now() > entry.expires) {
    albumCache.delete(key);
    return null;
  }
  return entry.data;
}

function setAlbumCache(key, data) {
  if (albumCache.has(key)) {
    albumCache.delete(key);
  } else if (albumCache.size >= 100) {
    const oldestKey = albumCache.keys().next().value;
    albumCache.delete(oldestKey);
  }
  albumCache.set(key, { data, expires: Date.now() + 15 * 60 * 1000 });
}

function fetchItunesJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, {
      headers: { 'User-Agent': 'Mozilla/5.0' },
      timeout: 10000
    }, (res) => {
      if (res.statusCode < 200 || res.statusCode >= 300) {
        res.resume();
        return reject(new Error(`HTTP ${res.statusCode}`));
      }
      let raw = '';
      res.on('data', c => raw += c);
      res.on('end', () => {
        try {
          resolve(JSON.parse(raw));
        } catch (e) {
          reject(e);
        }
      });
    });
    req.on('timeout', () => {
      req.destroy();
      reject(new Error('timeout'));
    });
    req.on('error', err => reject(err));
  });
}

async function handleAlbumSearch(req, res, parsedUrl) {
  const q = (parsedUrl.query.q || '').trim();

  if (!q) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, albums: [] }));
  }

  const cacheKey = `search:${q.toLowerCase()}`;
  const cached = getAlbumCache(cacheKey);
  if (cached) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(cached));
  }

  const inFlight = albumCache.get(cacheKey);
  if (inFlight?.promise) {
    const outcome = await inFlight.promise;
    res.writeHead(outcome.status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome.body));
  }

  let resolveSearch;
  const searchPromise = new Promise(resolve => { resolveSearch = resolve; });
  const inFlightEntry = { promise: searchPromise };
  albumCache.set(cacheKey, inFlightEntry);
  let outcome = null;
  const sendResponse = (status, body) => {
    outcome = { status, body };
    resolveSearch(outcome);
    res.writeHead(status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(body));
  };

  try {
    const albumUrlMatch = q.match(/music\.apple\.com\/(?:[a-z]{2}\/)?album\/(?:[^/]+\/)?(\d+)/i);
    if (albumUrlMatch) {
      const data = await fetchItunesJson(`https://itunes.apple.com/lookup?id=${albumUrlMatch[1]}&entity=album`);
      const results = (data && Array.isArray(data.results)) ? data.results : [];
      const item = results.find(r => r && r.wrapperType === 'collection');
      if (item) {
        const responseData = {
          success: true,
          albums: [{
            id: String(item.collectionId),
            title: item.collectionName || '',
            artist: item.artistName || '',
            year: item.releaseDate ? item.releaseDate.slice(0, 4) : '',
            trackCount: item.trackCount || 0,
            cover: (item.artworkUrl100 || '').replace('100x100', '600x600')
          }]
        };
        setAlbumCache(cacheKey, responseData);
        return sendResponse(200, responseData);
      }
    }

    const cleanQ = q.replace(/\s+-\s+/g, ' ').replace(/\bby\b/gi, ' ').replace(/\s+/g, ' ').trim();
    const urls = [
      `https://itunes.apple.com/search?term=${encodeURIComponent(q)}&entity=album&media=music&limit=25`,
      `https://itunes.apple.com/search?term=${encodeURIComponent(q)}&media=music&limit=25`
    ];
    if (cleanQ && cleanQ.toLowerCase() !== q.toLowerCase()) {
      urls.push(`https://itunes.apple.com/search?term=${encodeURIComponent(cleanQ)}&entity=album&media=music&limit=25`);
      urls.push(`https://itunes.apple.com/search?term=${encodeURIComponent(cleanQ)}&media=music&limit=25`);
    }

    const responses = await Promise.all(urls.map(u => fetchItunesJson(u).catch(() => null)));
    const results = [];
    for (const data of responses) {
      if (data && Array.isArray(data.results)) {
        results.push(...data.results);
      }
    }

    const albums = [];
    const seen = new Set();
    const normalize = (s) => (s || '').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');

    for (const item of results) {
      if (!item || item.collectionId == null) continue;
      const name = item.collectionName || '';
      if (/\s-\s*Single$/i.test(name)) continue;
      const trackCount = item.trackCount || 0;
      if (trackCount < 4 && !/\s-\s*EP$/i.test(name)) continue;

      const normKey = `${normalize(name)}:${normalize(item.artistName)}`;
      if (seen.has(normKey)) continue;
      seen.add(normKey);

      albums.push({
        id: String(item.collectionId),
        title: name,
        artist: item.artistName || '',
        year: item.releaseDate ? item.releaseDate.slice(0, 4) : '',
        trackCount: trackCount,
        cover: (item.artworkUrl100 || '').replace('100x100', '600x600')
      });
    }

    const words = cleanQ.toLowerCase().replace(/[^\p{L}\p{N}\s]/gu, ' ').split(/\s+/).filter(w => w.length > 1);
    const scoreAlbum = (album) => {
      const title = (album.title || '').toLowerCase();
      const artist = (album.artist || '').toLowerCase();
      const full = title + ' ' + artist;
      let score = 0;
      for (const w of words) {
        if (title.includes(w)) score += 15;
        else if (artist.includes(w)) score += 10;
      }
      if (title === cleanQ.toLowerCase() || full === cleanQ.toLowerCase()) score += 50;
      else if (full.includes(cleanQ.toLowerCase()) || cleanQ.toLowerCase().includes(title)) score += 25;
      return score;
    };

    albums.sort((a, b) => scoreAlbum(b) - scoreAlbum(a));
    const responseData = { success: true, albums: albums.slice(0, 12) };
    setAlbumCache(cacheKey, responseData);
    return sendResponse(200, responseData);
  } catch (err) {
    return sendResponse(502, { success: false, error: 'Album service unavailable' });
  } finally {
    if (!outcome) {
      outcome = { status: 502, body: { success: false, error: 'Album service unavailable' } };
      resolveSearch(outcome);
    }
    if (albumCache.get(cacheKey) === inFlightEntry) {
      albumCache.delete(cacheKey);
    }
  }
}

async function handleAlbumTracks(req, res, parsedUrl) {
  const id = (parsedUrl.query.id || '').trim();
  const title = (parsedUrl.query.title || '').trim();
  const artist = (parsedUrl.query.artist || '').trim();

  if (!id && !title) {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'Invalid album id' }));
  }

  const cacheKey = `tracks:${id || (artist + ':' + title)}`;
  const cached = getAlbumCache(cacheKey);
  if (cached) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(cached));
  }

  const inFlight = albumCache.get(cacheKey);
  if (inFlight?.promise) {
    const outcome = await inFlight.promise;
    res.writeHead(outcome.status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome.body));
  }

  let resolveLookup;
  const lookupPromise = new Promise(resolve => { resolveLookup = resolve; });
  const inFlightEntry = { promise: lookupPromise };
  albumCache.set(cacheKey, inFlightEntry);
  let outcome = null;
  const sendResponse = (status, body) => {
    outcome = { status, body };
    resolveLookup(outcome);
    res.writeHead(status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(body));
  };

  try {
    let album = null;
    let tracks = [];

    if (id) {
      try {
        const url = `https://itunes.apple.com/lookup?id=${encodeURIComponent(id)}&entity=song`;
        const data = await fetchItunesJson(url);
        const results = (data && Array.isArray(data.results)) ? data.results : [];
        const albumItem = results.find(r => r && (r.wrapperType === 'collection' || r.collectionType === 'Album'));
        const songTracks = results
          .filter(r => r && (r.wrapperType === 'track' || r.kind === 'song'))
          .map(item => ({
            id: String(item.trackId || ''),
            no: item.trackNumber || 1,
            disc: item.discNumber || 1,
            title: item.trackName || '',
            artist: item.artistName || artist || '',
            duration: Math.round((item.trackTimeMillis || 0) / 1000),
            durationMs: item.trackTimeMillis || 0,
            thumbnail: item.artworkUrl100 ? item.artworkUrl100.replace('100x100', '600x600') : '',
            isExplicit: Boolean(item.trackExplicitness === 'explicit' || isTextExplicit(item.trackName || ''))
          }))
          .sort((a, b) => (a.disc - b.disc) || (a.no - b.no));

        if (songTracks.length > 0) {
          tracks = songTracks;
          album = {
            id: String(albumItem ? albumItem.collectionId : id),
            title: (albumItem && albumItem.collectionName) || title || '',
            artist: (albumItem && albumItem.artistName) || artist || '',
            year: (albumItem && albumItem.releaseDate) ? albumItem.releaseDate.slice(0, 4) : '',
            trackCount: (albumItem && albumItem.trackCount) || tracks.length,
            cover: albumItem ? upgradeArtworkUrl(albumItem.artworkUrl100 || '') : ''
          };
        }
      } catch (_) {}
    }

    if (tracks.length === 0 && id) {
      try {
        const dzUrl = `https://api.deezer.com/album/${encodeURIComponent(id)}/tracks?limit=50`;
        const dzData = await new Promise((resolve) => {
          https.get(dzUrl, { headers: { 'User-Agent': 'Mozilla/5.0' }, timeout: 4500 }, (dRes) => {
            let d = '';
            dRes.on('data', c => d += c);
            dRes.on('end', () => {
              try { resolve(JSON.parse(d)); } catch (_) { resolve(null); }
            });
          }).on('error', () => resolve(null));
        });

        if (dzData && Array.isArray(dzData.data) && dzData.data.length > 0) {
          tracks = dzData.data.map((item, idx) => ({
            id: String(item.id || ''),
            no: item.track_position || idx + 1,
            disc: item.disk_number || 1,
            title: item.title || '',
            artist: item.artist?.name || artist || '',
            duration: item.duration || 0,
            durationMs: (item.duration || 0) * 1000,
            thumbnail: item.album?.cover_xl || item.album?.cover_big || item.album?.cover_medium || '',
            isExplicit: Boolean(item.explicit_lyrics || isTextExplicit(item.title || ''))
          })).sort((a, b) => (a.disc - b.disc) || (a.no - b.no));

          album = {
            id: String(id),
            title: title || (tracks[0] && tracks[0].title) || '',
            artist: artist || (tracks[0] && tracks[0].artist) || '',
            year: '',
            trackCount: tracks.length,
            cover: ''
          };
        }
      } catch (_) {}
    }

    if (tracks.length === 0 && (title || artist)) {
      try {
        const term = `${artist || ''} ${title || ''}`.trim();
        const searchUrl = `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&entity=song&limit=25`;
        const searchData = await fetchItunesJson(searchUrl);
        const results = (searchData && Array.isArray(searchData.results)) ? searchData.results : [];
        const songTracks = results
          .filter(r => r && (r.wrapperType === 'track' || r.kind === 'song'))
          .map(item => ({
            id: String(item.trackId || ''),
            no: item.trackNumber || 1,
            disc: item.discNumber || 1,
            title: item.trackName || '',
            artist: item.artistName || artist || '',
            duration: Math.round((item.trackTimeMillis || 0) / 1000),
            durationMs: item.trackTimeMillis || 0,
            thumbnail: item.artworkUrl100 ? item.artworkUrl100.replace('100x100', '600x600') : '',
            isExplicit: Boolean(item.trackExplicitness === 'explicit' || isTextExplicit(item.trackName || ''))
          }))
          .sort((a, b) => (a.disc - b.disc) || (a.no - b.no));

        if (songTracks.length > 0) {
          tracks = songTracks;
          const first = results[0];
          album = {
            id: String(id || (first && first.collectionId) || ''),
            title: title || (first && first.collectionName) || '',
            artist: artist || (first && first.artistName) || '',
            year: (first && first.releaseDate) ? first.releaseDate.slice(0, 4) : '',
            trackCount: tracks.length,
            cover: first ? upgradeArtworkUrl(first.artworkUrl100 || '') : ''
          };
        }
      } catch (_) {}
    }

    if (tracks.length > 0) {
      const responseData = { success: true, album: album || { id, title, artist, year: '', trackCount: tracks.length, cover: '' }, tracks };
      setAlbumCache(cacheKey, responseData);
      return sendResponse(200, responseData);
    }

    return sendResponse(404, { success: false, error: 'Failed to load album' });
  } catch (err) {
    return sendResponse(502, { success: false, error: 'Album service unavailable' });
  } finally {
    if (!outcome) {
      outcome = { status: 502, body: { success: false, error: 'Album service unavailable' } };
      resolveLookup(outcome);
    }
    if (albumCache.get(cacheKey) === inFlightEntry) {
      albumCache.delete(cacheKey);
    }
  }
}

let hotPicksCache = { data: null, expires: 0 };

async function handleHotPicks(req, res, parsedUrl) {
  const limit = Math.max(1, Math.min(25, parseInt(parsedUrl.query.limit || '12', 10) || 12));

  if (hotPicksCache.promise) {
    const outcome = await hotPicksCache.promise;
    res.writeHead(outcome.status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(outcome.body.success ? {
      success: true,
      title: outcome.body.title,
      tracks: outcome.body.tracks.slice(0, limit)
    } : outcome.body));
  }

  if (hotPicksCache.data && Date.now() < hotPicksCache.expires) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({
      success: true,
      title: hotPicksCache.data.title,
      tracks: hotPicksCache.data.tracks.slice(0, limit)
    }));
  }

  let resolveLookup;
  const lookupPromise = new Promise(resolve => { resolveLookup = resolve; });
  hotPicksCache = { data: null, expires: 0, promise: lookupPromise };
  let outcome = null;
  const sendResponse = (status, body) => {
    outcome = { status, body };
    resolveLookup(outcome);
    res.writeHead(status, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(body));
  };

  try {
    const data = await fetchItunesJson('https://api.deezer.com/chart/0/tracks?limit=40');
    const rawItems = (data && Array.isArray(data.data)) ? data.data : [];
    const candidates = rawItems
      .filter(item => item && item.title && item.artist && item.artist.name)
      .map(item => ({
        artist: item.artist.name,
        title: item.title,
        duration: Number(item.duration) || 0,
        isExplicit: Boolean(item.explicit_lyrics || item.explicit_content_lyrics === 1 || isTextExplicit(item.title))
      }));

    if (candidates.length === 0) {
      return sendResponse(200, { success: false });
    }

    const resolvedTracks = [];
    const seenIds = new Set();
    let cIdx = 0;

    const worker = async () => {
      while (cIdx < candidates.length && resolvedTracks.length < 12) {
        const c = candidates[cIdx++];
        if (!c) break;
        try {
          const track = await resolveCandidate(c);
          if (track && !seenIds.has(track.id)) {
            if (c.isExplicit) track.isExplicit = true;
            seenIds.add(track.id);
            if (resolvedTracks.length < 12) {
              resolvedTracks.push(track);
            }
          }
        } catch (_) {}
      }
    };

    await Promise.all([worker(), worker(), worker(), worker()]);

    if (resolvedTracks.length === 0) {
      return sendResponse(200, { success: false });
    }

    const title = 'Hot picks ' + new Date().getFullYear();
    hotPicksCache = {
      data: { title, tracks: resolvedTracks },
      expires: Date.now() + 60 * 60 * 1000
    };

    return sendResponse(200, {
      success: true,
      title,
      tracks: resolvedTracks
    });
  } catch (err) {
    return sendResponse(200, { success: false });
  } finally {
    if (!outcome) {
      outcome = { status: 200, body: { success: false } };
      resolveLookup(outcome);
    }
    if (hotPicksCache.promise === lookupPromise) {
      hotPicksCache = { data: null, expires: 0 };
    }
  }
}

const DEFAULT_LFM_KEY = '4b4f73bda181868353f9b438604adf52';
const DEFAULT_LFM_SECRET = '716cc0a784bb62835de5bd674e65eb57';

function signLastFmParams(params, secret) {
  const keys = Object.keys(params).filter(k => k !== 'format' && k !== 'callback').sort();
  let sigStr = '';
  for (const k of keys) sigStr += k + String(params[k]);
  sigStr += (secret || DEFAULT_LFM_SECRET);
  return crypto.createHash('md5').update(sigStr, 'utf8').digest('hex');
}

function callLastFmApi(params, secret, method = 'POST') {
  return new Promise((resolve) => {
    const apiKey = params.api_key || DEFAULT_LFM_KEY;
    const apiSecret = secret || DEFAULT_LFM_SECRET;
    const fullParams = { ...params, api_key: apiKey };
    fullParams.api_sig = signLastFmParams(fullParams, apiSecret);
    fullParams.format = 'json';
    const bodyData = new URLSearchParams(fullParams).toString();
    const isGet = method === 'GET';
    const reqPath = isGet ? ('/2.0/?' + bodyData) : '/2.0/';
    const req = https.request({
      hostname: 'ws.audioscrobbler.com',
      path: reqPath,
      method,
      headers: isGet ? { 'User-Agent': 'Moodex-Desktop-Player/43.0' } : {
        'User-Agent': 'Moodex-Desktop-Player/43.0',
        'Content-Type': 'application/x-www-form-urlencoded',
        'Content-Length': Buffer.byteLength(bodyData)
      },
      timeout: 10000
    }, (res) => {
      let raw = '';
      res.on('data', chunk => { raw += chunk; });
      res.on('end', () => {
        try { resolve(JSON.parse(raw)); } catch (_) { resolve({ error: 1, message: 'Invalid Last.fm response' }); }
      });
    });
    req.on('error', (e) => resolve({ error: 1, message: e.message }));
    req.on('timeout', () => { req.destroy(); resolve({ error: 1, message: 'Last.fm request timeout' }); });
    if (!isGet) req.write(bodyData);
    req.end();
  });
}

async function handleLastFmRoute(req, res, pathname) {
  let body = {};
  if (req.method === 'POST') {
    body = await new Promise((r) => {
      let d = '';
      req.on('data', c => { if (d.length < 100000) d += c; });
      req.on('end', () => { try { r(JSON.parse(d || '{}')); } catch (_) { r({}); } });
    });
  }
  const hasCustomPair = Boolean(body.apiKey && String(body.apiKey).trim() && body.apiSecret && String(body.apiSecret).trim());
  const apiKey = hasCustomPair ? String(body.apiKey).trim() : DEFAULT_LFM_KEY;
  const apiSecret = hasCustomPair ? String(body.apiSecret).trim() : DEFAULT_LFM_SECRET;

  if (pathname === '/api/lastfm/token') {
    const r = await callLastFmApi({ method: 'auth.getToken', api_key: apiKey }, apiSecret, 'GET');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      success: !!r.token,
      token: r.token || '',
      authUrl: r.token ? ('https://www.last.fm/api/auth/?api_key=' + encodeURIComponent(apiKey) + '&token=' + encodeURIComponent(r.token)) : '',
      error: r.message || ''
    }));
    return;
  }

  if (pathname === '/api/lastfm/session') {
    const r = await callLastFmApi({ method: 'auth.getSession', api_key: apiKey, token: String(body.token || '') }, apiSecret, 'GET');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      success: !!(r.session && r.session.key),
      sessionKey: r.session?.key || '',
      username: r.session?.name || '',
      error: r.message || ''
    }));
    return;
  }

  if (pathname === '/api/lastfm/mobile-session') {
    const r = await callLastFmApi({
      method: 'auth.getMobileSession',
      api_key: apiKey,
      username: String(body.username || '').trim(),
      password: String(body.password || '')
    }, apiSecret, 'POST');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      success: !!(r.session && r.session.key),
      sessionKey: r.session?.key || '',
      username: r.session?.name || '',
      error: r.message || ''
    }));
    return;
  }

  if (pathname === '/api/lastfm/now-playing') {
    if (!body.sk || !body.artist || !body.track) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: 'Missing sk/artist/track' }));
      return;
    }
    const p = { method: 'track.updateNowPlaying', api_key: apiKey, sk: body.sk, artist: body.artist, track: body.track };
    if (body.album) p.album = body.album;
    if (body.duration && Number(body.duration) > 0) p.duration = String(Math.round(Number(body.duration)));
    const r = await callLastFmApi(p, apiSecret, 'POST');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: !r.error, data: r, error: r.message || '' }));
    return;
  }

  if (pathname === '/api/lastfm/scrobble') {
    if (!body.sk || !body.artist || !body.track) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: false, error: 'Missing sk/artist/track' }));
      return;
    }
    const p = {
      method: 'track.scrobble',
      api_key: apiKey,
      sk: body.sk,
      'artist[0]': body.artist,
      'track[0]': body.track,
      'timestamp[0]': String(body.timestamp || Math.floor(Date.now() / 1000))
    };
    if (body.album) p['album[0]'] = body.album;
    if (body.duration && Number(body.duration) > 0) p['duration[0]'] = String(Math.round(Number(body.duration)));
    const r = await callLastFmApi(p, apiSecret, 'POST');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ success: !r.error, data: r, error: r.message || '' }));
    return;
  }
}

async function handleRequest(req, res) {
  if (WEB_MODE) return handleWebRequest(req, res);

  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Headers', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');

  const requestOrigin = req.headers.origin;
  if (requestOrigin && requestOrigin !== 'null') {
    let originAllowed = false;
    try {
      const originUrl = new URL(requestOrigin);
      originAllowed = originUrl.protocol === 'file:' || originUrl.hostname === '127.0.0.1' || originUrl.hostname === 'localhost' || originUrl.hostname === '::1'
        || (IS_TAURI_SIDECAR && originUrl.hostname === 'tauri.localhost');
    } catch (e) {
      originAllowed = false;
    }
    if (!originAllowed) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'forbidden' }));
    }
  }

  const hostName = (req.headers.host || '').replace(/:\d+$/, '').replace(/^\[|\]$/g, '');
  if (hostName && hostName !== '127.0.0.1' && hostName !== 'localhost' && hostName !== '::1') {
    res.writeHead(403, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'forbidden' }));
  }

  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    return res.end();
  }

  const reqPath = url.parse(req.url).pathname;
  if (!reqPath.startsWith('/api/lastfm/') && TOKEN_PROTECTED_ROUTES.has(reqPath) && !tokenMatches(req.headers['x-moodex-token'])) {
    res.writeHead(403, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: false, error: 'forbidden' }));
  }
  return routeRequest(req, res);
}

// ---------------------------------------------------------------------------
// Web mode
// ---------------------------------------------------------------------------
const WEB_UNAVAILABLE = { success: false, error: 'Not available in the web version' };
const WEB_TOOLS_STATUS = { ytdlp: true, ytDlp: true, ffmpeg: true, web: true, percent: 100, step: '', error: null };

// Routes that read or write this machine's disk, spawn yt-dlp/ffmpeg, or keep
// one global account (Spotify OAuth). On a shared serverless instance they
// would leak one visitor's data to the next, so the web answers them with an
// inert result in the shape the renderer already handles.
const WEB_ROUTE_OVERRIDES = {
  '/api/state': [200, { success: true }],
  '/api/lyrics-stream': [404, WEB_UNAVAILABLE],
  '/api/audio-output-info': [200, { success: false, devices: [] }],
  '/api/proxy-config': [200, WEB_UNAVAILABLE],
  '/api/proxy-test': [200, WEB_UNAVAILABLE],
  '/api/download': [501, WEB_UNAVAILABLE],
  '/api/tmp-file': [404, WEB_UNAVAILABLE],
  '/api/encode': [501, WEB_UNAVAILABLE],
  '/api/local-track': [404, WEB_UNAVAILABLE],
  '/api/downloaded-track': [404, WEB_UNAVAILABLE],
  '/api/downloaded-cover': [404, WEB_UNAVAILABLE],
  '/api/library-file': [404, WEB_UNAVAILABLE],
  '/api/local-thumbnail': [404, WEB_UNAVAILABLE],
  '/api/downloads': [200, { success: true, tracks: [], totalBytes: 0, dir: '' }],
  '/api/offline-library': [200, { success: true, tracks: [], totalBytes: 0 }],
  '/api/library': [200, []],
  '/api/library-add': [200, { success: true }],
  '/api/library-update': [200, { success: true }],
  '/api/library-remove': [200, { success: true }],
  '/api/offline-delete': [200, { success: true }],
  '/api/clear-offline-library': [200, { success: true }],
  '/api/auto-cache': [200, { success: true, enabled: false }],
  '/api/check-cache': [200, { cached: false, streamUrl: null }],
  '/api/prefetch': [200, { success: true }],
  '/api/track-analysis': [200, { success: true, analysis: null }],
  '/api/save-custom-lyrics': [200, { success: true }],
  '/api/tools-status': [200, WEB_TOOLS_STATUS],
  '/api/tools/status': [200, WEB_TOOLS_STATUS],
  '/api/tools-install': [200, { started: false }],
  '/api/tools/install': [200, { started: false }],
  '/api/spotify-auth-start': [200, WEB_UNAVAILABLE],
  '/api/spotify-callback': [404, WEB_UNAVAILABLE],
  '/api/spotify-status': [200, { connected: false, error: '' }],
  '/api/spotify-logout': [200, { success: true }],
  '/api/spotify-library': [200, WEB_UNAVAILABLE]
};

// The routes return absolute http://127.0.0.1:<port> links for the desktop
// renderer. In the browser they must be same-origin paths instead. A
// googlevideo link is also bound to the server's IP, so the player is handed
// the proxied URL straight away rather than finding out after a failed try.
function webRewriteJson(pathname, text) {
  let out = text.replace(/http:\/\/127\.0\.0\.1:\d+/g, '');
  if (pathname === '/api/stream-info') {
    try {
      const data = JSON.parse(out);
      if (data && data.success && data.streamUrl && scFallbackNotes.has(data.streamUrl)) {
        const fb = scFallbackNotes.get(data.streamUrl);
        data.notice = fb.note;
        data.pickedScId = fb.scId; // marks the playing one in the picker
        data.hasAlternatives = true; // the player offers "other versions"
        out = JSON.stringify(data);
      }
      if (data && data.success && !data.isHls && !data.isLocal && data.proxyUrl && /^https?:/i.test(data.streamUrl || '')) {
        data.directUrl = data.streamUrl;
        data.streamUrl = data.proxyUrl;
        out = JSON.stringify(data);
      }
    } catch (e) {}
  }
  return out;
}

function wrapWebResponse(res, pathname) {
  let isJson = false;
  const origWriteHead = res.writeHead.bind(res);
  const origEnd = res.end.bind(res);
  res.writeHead = function (status, a, b) {
    const headers = (a && typeof a === 'object') ? a : (b && typeof b === 'object' ? b : null);
    const ct = String((headers && (headers['Content-Type'] || headers['content-type'])) || res.getHeader('content-type') || '');
    isJson = /json/i.test(ct);
    if (isJson && headers) {
      delete headers['Content-Length'];
      delete headers['content-length'];
    }
    return origWriteHead.apply(res, arguments);
  };
  res.end = function (chunk, ...rest) {
    if (!isJson && !res.headersSent && /json/i.test(String(res.getHeader('content-type') || ''))) isJson = true;
    if (isJson && chunk != null && typeof chunk !== 'function') {
      try {
        const text = Buffer.isBuffer(chunk) ? chunk.toString('utf8') : String(chunk);
        chunk = webRewriteJson(pathname, text);
        if (!res.headersSent) res.removeHeader('content-length');
      } catch (e) {}
    }
    return origEnd(chunk, ...rest);
  };
}

async function handleWebRequest(req, res) {
  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    return res.end();
  }
  const pathname = url.parse(req.url).pathname || '/';
  const override = WEB_ROUTE_OVERRIDES[pathname];
  if (override) {
    try { req.resume(); } catch (e) {}
    res.writeHead(override[0], { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    return res.end(JSON.stringify(override[1]));
  }
  wrapWebResponse(res, pathname);
  return routeRequest(req, res);
}

async function routeRequest(req, res) {
  const parsedUrl = url.parse(req.url, true);
  const pathname = parsedUrl.pathname;

  if (pathname.startsWith('/api/lastfm/')) { handleLastFmRoute(req, res, pathname); return; }

  if (parsedUrl.pathname === '/api/audio-output-info' && req.method === 'GET') {
    const info = await getSystemAudioOutputInfo();
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(info));
  }

  if (parsedUrl.pathname === '/api/translate' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      const payload = safeJsonParse(body, {});
      const texts = payload.texts || payload.lines || [];
      const targetLang = payload.targetLang || payload.to || 'en';
      handleTranslate(req, res, texts, targetLang);
    });
    return;
  }

  if (parsedUrl.pathname === '/api/i18n-batch' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => {
      if (res.writableEnded) return;
      body += chunk;
      if (body.length > MAX_BODY_BYTES) {
        body = '';
        req.removeAllListeners('data');
        req.removeAllListeners('end');
        res.writeHead(413, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, error: 'payload too large' }));
        req.resume();
      }
    });
    req.on('end', async () => {
      const payload = safeJsonParse(body, {});
      const target = payload.target || payload.targetLang || payload.to || 'en';
      const texts = Array.isArray(payload.texts) ? payload.texts : [];
      const safeLang = String(target || 'en').replace(/[^a-zA-Z0-9_-]/g, '');
      const langFile = path.join(I18N_DIR, safeLang + '.json');
      let dict = {};
      try { dict = JSON.parse(fs.readFileSync(langFile, 'utf8')); } catch (_) {}
      let dictDirty = false;
      for (const k of Object.keys(dict)) {
        if (i18nValueBroken(dict[k])) { delete dict[k]; dictDirty = true; }
      }
      Object.assign(dict, I18N_FIX[safeLang] || {});

      const missing = [];
      for (const str of texts) {
        if (typeof str === 'string' && str.trim() && !dict[str] && !missing.includes(str)) {
          missing.push(str);
        }
      }

      if (missing.length > 0) {
        let changed = false;
        if (safeLang === 'en') {
          for (const str of missing) {
            dict[str] = str;
            changed = true;
          }
        } else {
          const chunks = [];
          let curChunk = [];
          let curLen = 0;
          for (const line of missing) {
            if (curChunk.length > 0 && curLen + line.length + 1 > 1500) {
              chunks.push(curChunk);
              curChunk = [];
              curLen = 0;
            }
            curChunk.push(line);
            curLen += line.length + 1;
          }
          if (curChunk.length > 0) chunks.push(curChunk);

          for (const chunk of chunks) {
            const joined = chunk.join('\n');
            let chunkTrans = await callTranslate(joined, safeLang);
            if (chunkTrans && chunkTrans.length === chunk.length) {
              for (let i = 0; i < chunk.length; i++) {
                if (i18nValueBroken(chunkTrans[i])) continue;
                dict[chunk[i]] = chunkTrans[i];
                changed = true;
              }
            } else {
              for (const str of chunk) {
                const single = await callTranslate(str, safeLang);
                if (single && single[0] && !i18nValueBroken(single[0])) {
                  dict[str] = single[0];
                  changed = true;
                }
              }
            }
          }
        }
        if (changed || dictDirty) {
          try {
            fs.writeFileSync(langFile, JSON.stringify(dict, null, 2), 'utf8');
          } catch (_) {}
        }
      }

      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: true, translations: texts.map(s => dict[s] || s) }));
    });
    return;
  }

  if (parsedUrl.pathname === '/api/state' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      try {
        const state = JSON.parse(body);
        currentAppState = state;
        broadcastSSE(state);
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true }));
      } catch (e) {
        res.writeHead(400); res.end();
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/proxy-config' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      const payload = safeJsonParse(body, {});
      const enabled = Boolean(payload.enabled);
      const proxyUrl = payload.proxyUrl;
      serverActiveProxy = enabled ? String(proxyUrl || '').trim() : '';
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ success: true }));
    });
    return;
  }

  if (parsedUrl.pathname === '/api/proxy-test' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', async () => {
      const payload = safeJsonParse(body, {});
      const proxyUrl = String(payload.proxyUrl || '').trim();
      const t0 = Date.now();
      try {
        await executeYtDlp(['--no-config', '--proxy', proxyUrl, '--simulate', '--no-warnings', 'https://www.youtube.com/watch?v=dQw4w9WgXcQ'], 8000);
        const pingMs = Date.now() - t0;
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true, pingMs }));
      } catch (err) {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, error: err.message }));
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/lyrics-stream') {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream',
      'Cache-Control': 'no-cache',
      'Connection': 'keep-alive',
      'Access-Control-Allow-Origin': '*'
    });
    sseClients.add(res);
    res.write(`data: ${JSON.stringify(currentAppState)}\n\n`);
    req.on('close', () => sseClients.delete(res));
    return;
  }

  if (parsedUrl.pathname === '/api/download') {
    const trackUrl = parsedUrl.query.url || '';
    const trackId = parsedUrl.query.id || '';
    const streamUrl = parsedUrl.query.streamUrl || '';
    const title = parsedUrl.query.title || '';
    const artist = parsedUrl.query.artist || '';
    const format = parsedUrl.query.format || 'mp3';
    const quality = parsedUrl.query.quality || '0';
    const raw = parsedUrl.query.raw === '1' || parsedUrl.query.raw === 'true';
    let start = null;
    if (parsedUrl.query.start !== undefined && parsedUrl.query.start !== '') {
      const n = parseFloat(parsedUrl.query.start);
      if (!isNaN(n)) start = Math.max(0, n);
    }
    let end = null;
    if (parsedUrl.query.end !== undefined && parsedUrl.query.end !== '') {
      const n = parseFloat(parsedUrl.query.end);
      if (!isNaN(n)) end = Math.max(0, n);
    }
    return handleDownload(req, res, trackUrl, title, artist, format, quality, start, end, raw, trackId, streamUrl);
  }

  if (parsedUrl.pathname === '/api/tmp-file') {
    return handleTmpFile(req, res, parsedUrl);
  }

  if (parsedUrl.pathname === '/api/encode' && req.method === 'POST') {
    return handleEncode(req, res, parsedUrl);
  }

  if (parsedUrl.pathname === '/api/spotify-import') {
    const spotifyUrl = parsedUrl.query.url || '';
    return handleSpotifyImport(req, res, spotifyUrl);
  }

  if (parsedUrl.pathname === '/api/apple-import') {
    const appleUrl = parsedUrl.query.url || '';
    return handleAppleImport(req, res, appleUrl);
  }

  if (parsedUrl.pathname === '/api/yandex-import') {
    const yandexUrl = parsedUrl.query.url || '';
    return handleYandexImport(req, res, yandexUrl);
  }

  if (parsedUrl.pathname === '/api/playlist-import') {
    const playlistUrl = parsedUrl.query.url || '';
    return handlePlaylistImport(req, res, playlistUrl);
  }

  if (parsedUrl.pathname === '/api/track-cover') {
    const artist = (parsedUrl.query && parsedUrl.query.artist) || '';
    const title = (parsedUrl.query && parsedUrl.query.title) || '';
    const cover = await fetchTrackCoverUrl(artist, title);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: !!cover, cover: cover || '' }));
  }

  if (parsedUrl.pathname === '/api/albums/search') {
    return handleAlbumSearch(req, res, parsedUrl);
  }

  if (parsedUrl.pathname === '/api/albums/tracks' || parsedUrl.pathname === '/api/album' || parsedUrl.pathname === '/api/album-tracks') {
    return handleAlbumTracks(req, res, parsedUrl);
  }

  if (parsedUrl.pathname === '/api/hot') {
    return handleHotPicks(req, res, parsedUrl);
  }

  if (parsedUrl.pathname === '/api/spotify-auth-start') {
    loadSpotifyAuth();
    spotifyAuthLoaded = true;
    const clientId = parsedUrl.query.clientId || '';
    if (!/^[a-f0-9]{32}$/i.test(clientId)) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'Invalid Client ID' }));
    }
    const verifier = crypto.randomBytes(48).toString('base64url');
    const challenge = crypto.createHash('sha256').update(verifier).digest('base64url');
    const state = crypto.randomBytes(16).toString('hex');
    spotifyAuth = { verifier, state, clientId, token: '', refreshToken: '', expiresAt: 0 };
    spotifyAuthError = '';
    const redirectUri = getSpotifyRedirectUri();
    const authUrl = `https://accounts.spotify.com/authorize?response_type=code&client_id=${encodeURIComponent(clientId)}&scope=${encodeURIComponent(SPOTIFY_SCOPES)}&redirect_uri=${encodeURIComponent(redirectUri)}&state=${encodeURIComponent(state)}&code_challenge_method=S256&code_challenge=${encodeURIComponent(challenge)}`;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, url: authUrl, redirectUri }));
  }

  if (parsedUrl.pathname === '/api/spotify-callback') {
    const code = parsedUrl.query.code;
    const state = parsedUrl.query.state;
    const errParam = parsedUrl.query.error;
    if (!spotifyAuth.state || !state || state !== spotifyAuth.state) {
      res.writeHead(400, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end('<!DOCTYPE html><html><body><p>Invalid Spotify login session.</p></body></html>');
    }
    if (errParam || !code) {
      spotifyAuthError = errParam === 'access_denied' ? 'Spotify authorization was denied.' : 'Spotify login failed. Check the Client ID, allowed account and redirect URI.';
      spotifyAuth.state = '';
      res.writeHead(400, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end('<!DOCTYPE html><html><body><p>Spotify login failed. Return to Moodex for details.</p></body></html>');
    }
    const redirectUri = getSpotifyRedirectUri();
    try {
      const session = spotifyAuth;
      const tokenResult = await requestSpotifyToken({ grant_type: 'authorization_code', code, redirect_uri: redirectUri, client_id: spotifyAuth.clientId, code_verifier: spotifyAuth.verifier });
      if (spotifyAuth !== session) {
        res.writeHead(409, { 'Content-Type': 'text/html; charset=utf-8' });
        return res.end('<!DOCTYPE html><html><body><p>Spotify login session changed. Return to Moodex and try again.</p></body></html>');
      }
      spotifyAuth.state = '';
      if (tokenResult.status >= 200 && tokenResult.status < 300 && typeof tokenResult.data?.access_token === 'string' && tokenResult.data.access_token) {
        spotifyAuth.token = tokenResult.data.access_token;
        spotifyAuth.refreshToken = typeof tokenResult.data.refresh_token === 'string' ? tokenResult.data.refresh_token : '';
        spotifyAuth.expiresAt = Date.now() + (Number.isFinite(tokenResult.data.expires_in) && tokenResult.data.expires_in > 0 ? tokenResult.data.expires_in : 3600) * 1000;
        if (!spotifyAuth.refreshToken) spotifyAuthError = 'Spotify did not provide a refresh token; reconnect when this session expires.';
        else if (!saveSpotifyAuth()) spotifyAuthError = 'Spotify login could not be saved securely; reconnect after restarting Moodex.';
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        return res.end('<!DOCTYPE html><html><body><p>Moodex is connected to Spotify. You can close this tab.</p></body></html>');
      } else {
        const reason = tokenResult.data?.error_description || tokenResult.data?.error || `HTTP ${tokenResult.status}`;
        spotifyAuthError = `Spotify token exchange failed: ${reason}`;
        res.writeHead(400, { 'Content-Type': 'text/html; charset=utf-8' });
        return res.end('<!DOCTYPE html><html><body><p>Spotify login failed. Return to Moodex for details.</p></body></html>');
      }
    } catch (err) {
      spotifyAuth.state = '';
      spotifyAuthError = `Could not reach Spotify: ${err.message}`;
      res.writeHead(500, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end('<!DOCTYPE html><html><body><p>Spotify login failed. Return to Moodex for details.</p></body></html>');
    }
  }

  if (parsedUrl.pathname === '/api/spotify-status') {
    loadSpotifyAuth();
    if (spotifyAuth.refreshToken) {
      try { await getSpotifyAccessToken(); }
      catch (e) { spotifyAuthError = e.message; }
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ connected: Boolean(spotifyAuth.token && (!spotifyAuth.expiresAt || Date.now() < spotifyAuth.expiresAt)), error: spotifyAuthError }));
  }

  if (parsedUrl.pathname === '/api/spotify-logout') {
    try { clearStoredSpotifyAuth(); }
    catch (e) {
      res.writeHead(500, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'Could not remove saved Spotify login' }));
    }
    spotifyAuth = { verifier: '', state: '', clientId: '', token: '', refreshToken: '', expiresAt: 0 };
    spotifyAuthError = '';
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true }));
  }

  if (parsedUrl.pathname === '/api/spotify-library') {
    return handleSpotifyLibrary(req, res, parsedUrl.query);
  }

  if (parsedUrl.pathname === '/api/search') {
    const q = parsedUrl.query.q || '';
    const platform = parsedUrl.query.platform || 'ytmusic';
    const limit = parseInt(parsedUrl.query.limit || '12', 10);
    const offset = parseInt(parsedUrl.query.offset || '0', 10);
    return handleSearch(req, res, q, platform, limit, offset);
  }

  if (parsedUrl.pathname === '/api/vibe' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      const payload = safeJsonParse(body, {});
      handleVibeRecommendations(req, res, payload);
    });
    return;
  }

  if (parsedUrl.pathname === '/api/song-radio' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (body.length <= MAX_BODY_BYTES) body += chunk; });
    req.on('end', async () => {
      const p = safeJsonParse(body, {}) || {};
      try {
        const tracks = await getSongRadio({
          id: p.id, title: p.title, artist: p.artist,
          exclude: Array.isArray(p.exclude) ? p.exclude.slice(0, 300) : [],
          queued: Array.isArray(p.queued) ? p.queued.slice(0, 150) : [],
          limit: Math.max(5, Math.min(parseInt(p.limit, 10) || 25, 50))
        });
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true, tracks }));
      } catch (e) {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, tracks: [], error: e.message }));
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/trending') {
    return handleTrending(req, res);
  }

  if (parsedUrl.pathname === '/api/home-shelf') {
    return handleHomeShelf(req, res, parsedUrl);
  }

  // Artists similar to the ones the user actually listens to. Seeded with the
  // caller's top artists; seeds themselves are filtered out of the result.
  if (parsedUrl.pathname === '/api/related-artists') {
    const seeds = String(parsedUrl.query.artists || '')
      .split('\n').map(s => s.trim()).filter(Boolean).slice(0, 6);
    if (!seeds.length) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: true, artists: [] }));
    }

    const cacheKey = 'related:' + seeds.join('|').toLowerCase();
    const cached = artistCache.get(cacheKey);
    if (cached && Date.now() < cached.expires) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: true, artists: cached.artists }));
    }

    const seedSet = new Set(seeds.map(s => s.toLowerCase()));
    const found = new Map();
    await Promise.all(seeds.map(async (name) => {
      try {
        const id = await dzArtistId(name);
        if (!id) return;
        const data = await httpGetJson(`https://api.deezer.com/artist/${encodeURIComponent(id)}/related?limit=20`, 6000);
        (data?.data || []).forEach((a, i) => {
          if (!a || !a.name) return;
          const key = a.name.toLowerCase();
          if (seedSet.has(key)) return; // already a favourite, not a discovery
          const prev = found.get(key);
          // Appearing under several seeds is a strong signal, so count it.
          const score = (prev ? prev.score : 0) + (20 - i);
          found.set(key, {
            name: a.name,
            avatar: a.picture_big || a.picture_medium || a.picture_xl || '',
            fans: a.nb_fan || 0,
            score
          });
        });
      } catch (e) { /* one dead seed should not sink the row */ }
    }));

    const artists = [...found.values()].sort((a, b) => b.score - a.score).slice(0, 20)
      .map(({ name, avatar, fans }) => ({ name, avatar, fans }));
    artistCache.set(cacheKey, { artists, expires: Date.now() + 6 * 3600 * 1000 });

    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, artists }));
  }

  if (parsedUrl.pathname === '/api/artist') {
    const name = parsedUrl.query.name || '';
    const hintTrack = parsedUrl.query.hintTrack || '';
    if (!name) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify({ success: false, error: 'Missing artist name' }));
    }
    const info = await fetchArtistInfo(name, hintTrack);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, artist: info }));
  }

  if (parsedUrl.pathname === '/api/prefetch') {
    const trackUrl = parsedUrl.query.url || '';
    const trackId = parsedUrl.query.id || '';
    const platform = parsedUrl.query.platform || 'ytmusic';
    prefetchTrack(trackUrl, trackId, platform);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true }));
  }

  if (parsedUrl.pathname === '/api/check-cache') {
    const trackId = parsedUrl.query.id || '';
    const cleanId = cleanTrackId(trackId);
    const cachedFile = await findCachedFile(cleanId);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ 
      cached: !!cachedFile, 
      streamUrl: cachedFile ? `http://127.0.0.1:${PORT}/api/local-track?id=${encodeURIComponent(cleanId)}` : null 
    }));
  }

  if (parsedUrl.pathname === '/api/tools-status' || parsedUrl.pathname === '/api/tools/status') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(require('./tools').toolsStatus()));
  }

  if (parsedUrl.pathname === '/api/tools-install' || parsedUrl.pathname === '/api/tools/install') {
    require('./tools').ensureTools().catch(() => {});
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ started: true }));
  }

  if (parsedUrl.pathname === '/api/alt-versions') {
    const versions = await collectScVersions(parsedUrl.query.title || '', parsedUrl.query.artist || '', parsedUrl.query.duration || 0)
      .catch(() => []);
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    return res.end(JSON.stringify({ success: true, versions }));
  }

  if (parsedUrl.pathname === '/api/song-segments') {
    const vid = String(parsedUrl.query.id || '');
    res.writeHead(200, { 'Content-Type': 'application/json' });
    if (!/^[A-Za-z0-9_-]{11}$/.test(vid)) return res.end(JSON.stringify({ success: false, segments: [] }));
    const segments = await fetchSongSegments(vid);
    return res.end(JSON.stringify({ success: true, segments }));
  }

  if (parsedUrl.pathname === '/api/stream-info') {
    const trackUrl = parsedUrl.query.url || '';
    const trackId = parsedUrl.query.id || '';
    const platform = parsedUrl.query.platform || 'ytmusic';
    const title = parsedUrl.query.title || '';
    const artist = parsedUrl.query.artist || '';
    const duration = parsedUrl.query.duration || 0;
    const thumbnail = parsedUrl.query.thumbnail || '';
    const rawTimeout = parseInt(parsedUrl.query.timeout, 10);
    const timeoutSec = isNaN(rawTimeout) ? 12 : Math.max(5, Math.min(30, rawTimeout));
    return handleStreamInfo(req, res, trackUrl, trackId, platform, title, artist, duration, thumbnail, timeoutSec);
  }

  if (parsedUrl.pathname === '/api/local-track') {
    const trackId = parsedUrl.query.id || '';
    return handleLocalTrack(req, res, trackId);
  }

  if (parsedUrl.pathname === '/api/downloaded-track') {
    const name = parsedUrl.query.name || '';
    return handleDownloadedTrack(req, res, name);
  }

  if (parsedUrl.pathname === '/api/downloaded-cover') {
    return handleDownloadedCover(req, res, parsedUrl.query.name || '');
  }

  // Melodix account files (.mdacc): "RFAC" + 12-byte IV + 16-byte GCM tag +
  // AES-256-GCM(deflateRaw(JSON)). Same format and key as the Electron app,
  // so exports from older versions import here and the other way round.
  // Plain .json account exports are accepted on read as well.
  if ((parsedUrl.pathname === '/api/account/read' || parsedUrl.pathname === '/api/account/write') && req.method === 'POST') {
    let body = '';
    req.on('data', (chunk) => { body += chunk; if (body.length > 64 * 1024 * 1024) req.destroy(); });
    req.on('end', async () => {
      const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
      const crypto = require('crypto');
      const zlib = require('zlib');
      const KEY = crypto.createHash('sha256').update('moodex-account-key-v1').digest();
      let req0 = {};
      try { req0 = JSON.parse(body || '{}'); } catch (e) { return send(400, { success: false, error: 'Bad request' }); }
      const filePath = String(req0.path || '');
      const ext = path.extname(filePath).toLowerCase();
      if (!filePath || !path.isAbsolute(filePath) || !['.mdacc', '.json'].includes(ext)) {
        return send(400, { success: false, error: 'Pick a .mdacc or .json account file' });
      }
      try {
        if (parsedUrl.pathname === '/api/account/read') {
          const buf = await fs.promises.readFile(filePath);
          let data;
          if (buf.length >= 32 && buf.subarray(0, 4).toString('utf8') === 'RFAC') {
            const decipher = crypto.createDecipheriv('aes-256-gcm', KEY, buf.subarray(4, 16));
            decipher.setAuthTag(buf.subarray(16, 32));
            const plain = Buffer.concat([decipher.update(buf.subarray(32)), decipher.final()]);
            data = JSON.parse(zlib.inflateRawSync(plain).toString('utf8'));
          } else {
            data = JSON.parse(buf.toString('utf8').replace(/^﻿/, ''));
          }
          if (!data || typeof data !== 'object') throw new Error('This file has no account data');
          return send(200, { success: true, data });
        }
        if (ext !== '.mdacc') return send(400, { success: false, error: 'Account exports are saved as .mdacc' });
        const json = JSON.stringify(req0.payload || {});
        const iv = crypto.randomBytes(12);
        const cipher = crypto.createCipheriv('aes-256-gcm', KEY, iv);
        const enc = Buffer.concat([cipher.update(zlib.deflateRawSync(Buffer.from(json, 'utf8'))), cipher.final()]);
        await fs.promises.writeFile(filePath, Buffer.concat([Buffer.from('RFAC'), iv, cipher.getAuthTag(), enc]));
        return send(200, { success: true, filePath });
      } catch (e) {
        const msg = /auth|decrypt|unsupported state/i.test(e.message) ? 'This account file is damaged or not a Melodix account' : e.message;
        return send(200, { success: false, error: msg });
      }
    });
    return;
  }

  // Delete downloaded files (Downloads view). Only bare audio file names that
  // sit directly in the download folder are accepted. On Windows they go to
  // the Recycle Bin so a mistake can be undone.
  if (parsedUrl.pathname === '/api/downloads-delete' && req.method === 'POST') {
    let body = '';
    req.on('data', (chunk) => { body += chunk; if (body.length > 64 * 1024) req.destroy(); });
    req.on('end', async () => {
      const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
      let names = [];
      try { names = JSON.parse(body || '{}').names || []; } catch (e) { return send(400, { success: false, error: 'bad request' }); }
      const dir = getDownloadsDir();
      const files = [];
      for (const n of Array.isArray(names) ? names.slice(0, 500) : []) {
        const name = String(n || '');
        if (!name || path.basename(name) !== name || name.includes('..')) continue;
        if (!AUDIO_EXTENSIONS.has(path.extname(name).toLowerCase())) continue;
        const full = path.join(dir, name);
        if (fs.existsSync(full)) files.push(full);
      }
      if (!files.length) return send(200, { success: true, deleted: 0, recycled: false });
      let recycled = false;
      if (process.platform === 'win32') {
        // Paths travel in an env var as JSON, never inside the script text.
        const script = "Add-Type -AssemblyName Microsoft.VisualBasic; foreach ($p in (ConvertFrom-Json $env:MELODIX_DELETE)) { [Microsoft.VisualBasic.FileIO.FileSystem]::DeleteFile($p, 'OnlyErrorDialogs', 'SendToRecycleBin') }";
        recycled = await new Promise((resolve) => {
          try {
            const ps = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
              windowsHide: true,
              env: { ...process.env, MELODIX_DELETE: JSON.stringify(files) }
            });
            ps.on('error', () => resolve(false));
            ps.on('close', (code) => resolve(code === 0));
          } catch (e) { resolve(false); }
        });
      }
      // Anything the Recycle Bin did not take is removed directly.
      let deleted = 0;
      for (const f of files) {
        if (!fs.existsSync(f)) { deleted++; continue; }
        try { await fs.promises.unlink(f); deleted++; } catch (e) {}
      }
      return send(200, { success: deleted > 0, deleted, recycled });
    });
    return;
  }

  // Files the user explicitly downloaded, from the download folder.
  //
  // This is deliberately NOT /api/offline-library: that lists the streaming
  // cache in DATA_DIR/tracks, which is a playback detail, not something the
  // user asked to keep. Showing the cache under "Downloads" made streamed
  // tracks look like downloads.
  if (parsedUrl.pathname === '/api/downloads') {
    const dir = getDownloadsDir();
    const tracks = [];
    let totalBytes = 0;
    try {
      const entries = await fs.promises.readdir(dir, { withFileTypes: true });
      for (const entry of entries) {
        if (!entry.isFile()) continue;
        const ext = path.extname(entry.name).toLowerCase();
        if (!AUDIO_EXTENSIONS.has(ext)) continue;
        let stat = null;
        try { stat = await fs.promises.stat(path.join(dir, entry.name)); } catch (e) { continue; }
        totalBytes += stat.size;

        // Files are written as "Artist - Title.ext"; split that back out.
        const base = entry.name.slice(0, entry.name.length - ext.length);
        const dash = base.indexOf(' - ');
        const artist = dash > 0 ? base.slice(0, dash).trim() : '';
        const title = dash > 0 ? base.slice(dash + 3).trim() : base.trim();

        const tags = await readDownloadTags(path.join(dir, entry.name), stat);
        tracks.push({
          id: 'dl:' + entry.name,
          title: title || entry.name,
          artist: artist || 'Unknown artist',
          duration: tags.duration || 0,
          thumbnail: tags.cover ? `http://127.0.0.1:${PORT}/api/downloaded-cover?name=${encodeURIComponent(entry.name)}&v=${Math.round(stat.mtimeMs)}` : '',
          platform: 'local',
          isDownload: true,
          fileName: entry.name,
          bytes: stat.size,
          addedAt: stat.mtimeMs,
          url: `http://127.0.0.1:${PORT}/api/downloaded-track?name=${encodeURIComponent(entry.name)}`
        });
      }
    } catch (e) {}
    tracks.sort((a, b) => b.addedAt - a.addedAt);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, tracks, totalBytes, dir }));
  }

  if (parsedUrl.pathname === '/api/library-add' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      try {
        const payload = JSON.parse(body || '{}');
        const items = Array.isArray(payload.items) ? payload.items : [];
        const fileRegex = /^local_[a-f0-9]{12}\.[a-z0-9]+$/;
        let addedCount = 0;
        for (const item of items) {
          if (!item || !item.id || !item.file) continue;
          if (!fileRegex.test(item.file)) continue;
          const fullPath = path.join(LIBRARY_DIR, item.file);
          if (!fs.existsSync(fullPath)) continue;

          let rawName = (item.name || '').trim();
          let cleanName = rawName.replace(/^\d+(?:[.\s-]+)\s*/, '').trim() || rawName || 'Untitled';

          const dashIdx = cleanName.indexOf(' - ');
          let artist = 'Unknown artist';
          let title = cleanName;
          if (dashIdx !== -1) {
            artist = cleanName.slice(0, dashIdx).trim() || 'Unknown artist';
            title = cleanName.slice(dashIdx + 3).trim() || cleanName;
          }

          libraryIndex[item.id] = {
            id: item.id,
            file: item.file,
            ext: item.ext || path.extname(item.file).slice(1).toLowerCase(),
            title: title,
            artist: artist,
            duration: 0,
            addedAt: Date.now()
          };
          addedCount++;
        }
        saveLibraryIndex();
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true, count: addedCount }));
      } catch (err) {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, error: err.message }));
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/library-update' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      try {
        const payload = JSON.parse(body || '{}');
        const { id, duration } = payload;
        if (id && libraryIndex[id] && typeof duration === 'number' && !isNaN(duration)) {
          libraryIndex[id].duration = duration;
          saveLibraryIndex();
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true }));
      } catch (err) {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, error: err.message }));
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/library') {
    const list = Object.values(libraryIndex)
      .sort((a, b) => (b.addedAt || 0) - (a.addedAt || 0))
      .map(item => ({
        id: item.id,
        platform: 'local',
        title: item.title,
        artist: item.artist,
        duration: Number(item.duration) || 0,
        thumbnail: ''
      }));
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify(list));
  }

  if (parsedUrl.pathname === '/api/library-file') {
    const trackId = parsedUrl.query.id || '';
    return handleLibraryFile(req, res, trackId);
  }

  if (parsedUrl.pathname === '/api/library-remove' && req.method === 'POST') {
    let body = '';
    req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
    req.on('end', () => {
      try {
        const payload = JSON.parse(body || '{}');
        if (payload.clearAll) {
          try {
            if (fs.existsSync(LIBRARY_DIR)) {
              const files = fs.readdirSync(LIBRARY_DIR);
              for (const f of files) {
                try { fs.unlinkSync(path.join(LIBRARY_DIR, f)); } catch (e) {}
              }
            }
          } catch (e) {}
          libraryIndex = {};
          saveLibraryIndex();
        } else if (Array.isArray(payload.ids)) {
          for (const id of payload.ids) {
            if (id && libraryIndex[id]) {
              const item = libraryIndex[id];
              if (item.file) {
                const fullPath = path.join(LIBRARY_DIR, item.file);
                try {
                  if (fs.existsSync(fullPath)) fs.unlinkSync(fullPath);
                } catch (e) {}
              }
              delete libraryIndex[id];
            }
          }
          saveLibraryIndex();
        } else {
          const id = payload.id || parsedUrl.query.id || '';
          if (id && libraryIndex[id]) {
            const item = libraryIndex[id];
            if (item.file) {
              const fullPath = path.join(LIBRARY_DIR, item.file);
              try {
                if (fs.existsSync(fullPath)) fs.unlinkSync(fullPath);
              } catch (e) {}
            }
            delete libraryIndex[id];
            saveLibraryIndex();
          }
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true }));
      } catch (err) {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: false, error: err.message }));
      }
    });
    return;
  }

  if (parsedUrl.pathname === '/api/image-proxy') {
    const target = parsedUrl.query.url || '';
    if (!/^https?:\/\//i.test(target)) {
      res.writeHead(400);
      return res.end();
    }
    if (WEB_MODE) {
      let targetHost = '';
      try { targetHost = new URL(target).hostname; } catch (e) {}
      if (await isPrivateHost(targetHost)) {
        res.writeHead(403);
        return res.end();
      }
    }
    const key = crypto.createHash('sha1').update(target).digest('hex');

    // Tier 1: hot in-memory LRU. Avoids a disk round-trip for the covers that
    // are actually on screen, which is what makes repeat renders feel instant.
    const hot = thumbMemCacheGet(key);
    if (hot) return sendProxiedImage(req, res, hot.buffer, hot.type, key);

    // Tiers 2 and 3 (disk, then network) are funnelled through one promise per
    // key, so a grid asking for the same cover 40 times performs one fetch.
    let job = thumbInflight.get(key);
    if (!job) {
      job = (async () => {
        const cachePath = path.join(THUMBNAILS_DIR, `proxy-${key}.img`);
        let buffer = null;
        try { buffer = await fs.promises.readFile(cachePath); } catch (e) { /* cache miss */ }

        if (!buffer) {
          let host = '';
          try { host = new URL(target).hostname; } catch (e) {}
          const hostDead = !!host && (thumbHostFails.get(host) || 0) > Date.now();
          if (!hostDead) {
            try {
              const r = await fetch(target, {
                signal: AbortSignal.timeout(6000),
                headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36' }
              });
              if (!r.ok) throw new Error(String(r.status));
              const data = Buffer.from(await r.arrayBuffer());
              if (data.length < 500) throw new Error('empty image');
              buffer = data;
              fs.promises.writeFile(cachePath, data).catch(() => {});
            } catch (e) {
              if (host) thumbHostFails.set(host, Date.now() + 600000);
            }
          }
        }
        if (!buffer && parsedUrl.query.artist && parsedUrl.query.title) {
          const alt = await lookupCoverArt(parsedUrl.query.artist, parsedUrl.query.title);
          if (alt) {
            try { buffer = await fs.promises.readFile(alt); } catch (e) {}
          }
        }
        if (!buffer) return null;
        const type = imageContentType(buffer);
        thumbMemCacheSet(key, buffer, type);
        return { buffer, type };
      })().finally(() => { thumbInflight.delete(key); });
      thumbInflight.set(key, job);
    }

    let result = null;
    try { result = await job; } catch (e) { result = null; }
    if (!result) {
      // Let the renderer fall back to the origin CDN rather than showing a hole.
      res.writeHead(302, {
        Location: target,
        'Cache-Control': 'no-store',
        'Access-Control-Allow-Origin': '*'
      });
      return res.end();
    }
    return sendProxiedImage(req, res, result.buffer, result.type, key);
  }

  if (parsedUrl.pathname === '/api/local-thumbnail') {
    const trackId = parsedUrl.query.id || '';
    const cleanId = cleanTrackId(trackId);
    const thumbPath = path.join(THUMBNAILS_DIR, `${cleanId}.jpg`);
    if (fs.existsSync(thumbPath)) {
      res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=31536000' });
      return streamFileToResponse(fs.createReadStream(thumbPath), res);
    }
    res.writeHead(404);
    return res.end('Thumbnail not cached');
  }

  // Read or set whether played tracks are cached to disk. GET returns the
  // current value; POST {enabled:bool} changes it and persists the choice.
  if (parsedUrl.pathname === '/api/auto-cache') {
    if (req.method === 'POST') {
      let body = '';
      req.on('data', c => { body += c; if (body.length > 4096) { req.destroy(); } });
      req.on('end', () => {
        let enabled = false;
        try { enabled = !!JSON.parse(body || '{}').enabled; } catch (e) {}
        setAutoCacheEnabled(enabled);
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ success: true, enabled: autoCacheEnabled }));
      });
      return;
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, enabled: autoCacheEnabled }));
  }

  if (parsedUrl.pathname === '/api/offline-library') {
    const tracks = [];
    let totalBytes = 0;
    try {
      const files = await fs.promises.readdir(CACHE_DIR);
      const audioExtRegex = /\.(opus|webm|m4a|mp3)$/i;
      for (const file of files) {
        if (audioExtRegex.test(file) && !file.includes('.temp.')) {
          const cleanId = file.replace(audioExtRegex, '');
          const stat = await fs.promises.stat(path.join(CACHE_DIR, file));
          totalBytes += stat.size;
          const meta = trackMetadataIndex[cleanId] || {};
          tracks.push({
            id: meta.id || cleanId,
            cleanId: cleanId,
            title: meta.title || cleanId,
            artist: meta.artist || 'Unknown artist',
            duration: meta.duration || 0,
            thumbnail: meta.thumbnail || '',
            localThumbnail: fs.existsSync(path.join(THUMBNAILS_DIR, `${cleanId}.jpg`)) ? `http://127.0.0.1:${PORT}/api/local-thumbnail?id=${cleanId}` : (meta.thumbnail || ''),
            platform: meta.platform || 'youtube',
            fileSize: stat.size,
            lastPlayed: meta.lastPlayed || stat.mtimeMs,
            analysis: meta.analysis || null
          });
        }
      }
    } catch (e) {}
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, count: tracks.length, totalBytes, tracks }));
  }

  if (parsedUrl.pathname === '/api/track-analysis') {
    if (req.method === 'POST') {
      let body = '';
      req.on('data', chunk => { if (res.writableEnded) return; body += chunk; if (body.length > MAX_BODY_BYTES) { body = ''; req.removeAllListeners('data'); req.removeAllListeners('end'); res.writeHead(413, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ success: false, error: 'payload too large' })); req.resume(); } });
      req.on('end', () => {
        try {
          const payload = JSON.parse(body || '{}');
          const cleanId = cleanTrackId(payload.id || '');
          if (cleanId && payload.analysis) {
            saveTrackMetadata(cleanId, { analysis: payload.analysis });
          }
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ success: true }));
        } catch (e) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: e.message }));
        }
      });
      return;
    }
    const cleanId = cleanTrackId(parsedUrl.query.id || '');
    const meta = trackMetadataIndex[cleanId] || {};
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true, analysis: meta.analysis || null }));
  }

  if (parsedUrl.pathname === '/api/offline-delete' && req.method === 'POST') {
    const trackId = parsedUrl.query.id || '';
    const cleanId = cleanTrackId(trackId);
    const audioPath = await findCachedFile(cleanId);
    const thumbPath = path.join(THUMBNAILS_DIR, `${cleanId}.jpg`);
    try { if (audioPath && fs.existsSync(audioPath)) await fs.promises.unlink(audioPath); } catch (e) {}
    try { if (fs.existsSync(thumbPath)) await fs.promises.unlink(thumbPath); } catch (e) {}
    delete trackMetadataIndex[cleanId];
    try { fs.writeFileSync(METADATA_PATH, JSON.stringify(trackMetadataIndex, null, 2), 'utf-8'); } catch (e) {}
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true }));
  }

  if (parsedUrl.pathname === '/api/clear-offline-library' && req.method === 'POST') {
    try {
      const files = await fs.promises.readdir(CACHE_DIR);
      const audioExtRegex = /\.(opus|webm|m4a|mp3)$/i;
      for (const file of files) {
        if (audioExtRegex.test(file)) {
          try { await fs.promises.unlink(path.join(CACHE_DIR, file)); } catch (e) {}
        }
      }
      const thumbFiles = await fs.promises.readdir(THUMBNAILS_DIR);
      for (const file of thumbFiles) {
        try { await fs.promises.unlink(path.join(THUMBNAILS_DIR, file)); } catch (e) {}
      }
      trackMetadataIndex = {};
      try { fs.writeFileSync(METADATA_PATH, '{}', 'utf-8'); } catch (e) {}
    } catch (e) {}
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ success: true }));
  }

  if (parsedUrl.pathname === '/api/audio-proxy') {
    const targetUrl = parsedUrl.query.url || '';
    return handleAudioProxy(req, res, targetUrl);
  }

  if (parsedUrl.pathname === '/api/save-custom-lyrics' && req.method === 'POST') {
    const title = parsedUrl.query.title || '';
    const artist = parsedUrl.query.artist || '';
    return handleSaveCustomLyrics(req, res, title, artist);
  }

  if (parsedUrl.pathname === '/api/lyrics-words') {
    const title = parsedUrl.query.title || '';
    const artist = parsedUrl.query.artist || '';
    const duration = parseFloat(parsedUrl.query.duration) || 0;
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Content-Type', 'application/json');
    try {
      const lines = await fetchNetEaseWords(title, artist, duration);
      if (lines && lines.length > 0) {
        res.writeHead(200);
        return res.end(JSON.stringify({ success: true, lines: lines }));
      }
    } catch (_) {}
    res.writeHead(200);
    return res.end(JSON.stringify({ success: false, lines: [] }));
  }

  if (parsedUrl.pathname === '/api/lyrics') {
    const title = parsedUrl.query.title || '';
    const artist = parsedUrl.query.artist || '';
    const allowOnline = parsedUrl.query.online !== '0';
    const source = parsedUrl.query.source || 'lrclib';
    const duration = parseFloat(parsedUrl.query.duration) || 0;
    return handleLyrics(req, res, title, artist, allowOnline, source, duration);
  }

  res.writeHead(404);
  res.end('Not found');
}

const server = http.createServer(handleRequest);

function startServer(port = PORT) {
  if (server.listening) {
    const address = server.address();
    return Promise.resolve(address && typeof address === 'object' ? address.port : port);
  }
  return new Promise((resolve, reject) => {
    server.listen(port, '127.0.0.1', () => {
      const p = server.address().port;
      console.log(`devsize internal server running on http://127.0.0.1:${p}`);
      require('./tools').updateYtDlpIfManaged().catch(() => {});
      resolve(p);
    }).on('error', (err) => {
      if (err.code === 'EADDRINUSE') {
        server.listen(0, '127.0.0.1', () => {
          const p = server.address().port;
          console.log(`devsize internal server running on fallback port http://127.0.0.1:${p}`);
          require('./tools').updateYtDlpIfManaged().catch(() => {});
          resolve(p);
        });
      } else {
        reject(err);
      }
    });
  });
}

module.exports = { startServer, handleRequest, rankSoundCloudSearchHits, rankSoundCloudFallbackHits, fetchStorePreview, collectScVersions, scCoreTitle, scMainArtist, PORT, getServerToken, fetchLyricsDirect, fetchLrcLib, fetchGeniusLyrics, fetchNetEaseWords, fetchKugouLyrics, fetchMusixmatchLyrics, fetchNeteaseLyrics, fetchSoundCloudSearch, ytmusicSearch, parseYrc };

if (require.main === module) {
  startServer();
}
