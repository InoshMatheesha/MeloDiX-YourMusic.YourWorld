// audio.js - The site's own music. A small generative synth on Web Audio, played through the same
// kind of chain Melodix has: 10-band EQ -> High Quality mastering -> reverb -> limiter -> analyser.
// Nothing is created until the visitor presses play, and nothing ever plays by itself.

export const TRACKS = [
  {
    id: 'blue', title: 'Blue Hour', artist: 'Melodix · site mix', bpm: 76, bars: 24,
    colors: ['#2F9BFF', '#7C8CFF', '#2DD4BF'],
    chords: [
      { root: 38, notes: [57, 61, 62, 66] }, // Dmaj7
      { root: 47, notes: [57, 59, 62, 66] }, // Bm7
      { root: 43, notes: [54, 59, 62, 67] }, // Gmaj7
      { root: 45, notes: [57, 61, 64, 66] }, // A6
    ],
    bass: [0, 10], arp: [0, 2, 1, 3, 2, 0, 3, 1], arpEvery: 4, kick: [0], clap: [8], hat: 'soft',
  },
  {
    id: 'night', title: 'Night Drive', artist: 'Melodix · site mix', bpm: 92, bars: 32,
    colors: ['#FF8A4C', '#E0457B', '#6B4BFF'],
    chords: [
      { root: 45, notes: [57, 60, 64] }, // Am
      { root: 41, notes: [57, 60, 65] }, // F
      { root: 48, notes: [55, 60, 64] }, // C
      { root: 43, notes: [55, 59, 62] }, // G
    ],
    bass: [0, 6, 8, 14], arp: [0, 1, 2, 1, 3, 2, 1, 2], arpEvery: 2, kick: [0, 8], clap: [4, 12], hat: 'off',
  },
  {
    id: 'neon', title: 'Neon Tide', artist: 'Melodix · site mix', bpm: 112, bars: 40,
    colors: ['#22D3EE', '#D946EF', '#4F46E5'],
    chords: [
      { root: 40, notes: [55, 59, 64] }, // Em
      { root: 48, notes: [55, 60, 64] }, // C
      { root: 43, notes: [55, 59, 62] }, // G
      { root: 50, notes: [54, 57, 62] }, // D
    ],
    bass: [0, 3, 6, 8, 11, 14], arp: [0, 1, 2, 3, 2, 1, 0, 2], arpEvery: 2, kick: [0, 4, 8, 12], clap: [4, 12], hat: 'all',
  },
];

export const EQ_FREQS = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
export const BANDS = 64; // visualizer bands, log-spaced 30 Hz .. 14 kHz

const listeners = new Set();
const emit = (type) => listeners.forEach((fn) => fn(type));
export const on = (fn) => (listeners.add(fn), () => listeners.delete(fn));

const st = {
  ctx: null, playing: false, track: 0, step: 0, next: 0, timer: 0,
  stepAt: 0, stepTime: 0, // last scheduled step and its time, for the play position
  volume: 0.8, muted: false,
  tempo: 1, pitch: 0, // tempo multiplier, pitch in semitones ("Speed" moves both)
  eq: EQ_FREQS.map(() => 0),
  hq: { on: false, bass: 0.5, clarity: 0.5, air: 0.5 },
  reverb: 0.25,
};
let n = {}; // audio nodes
let noise = null;
let bandBins = null;
let fft = null, wav = null;

export const state = st;
export const track = () => TRACKS[st.track];
export const playing = () => st.playing;
const sp16 = () => 60 / (track().bpm * st.tempo) / 4;
const totalSteps = () => track().bars * 16;
const hz = (m) => 440 * Math.pow(2, (m + st.pitch - 69) / 12);

/* ---------- graph ---------- */
function build() {
  // iPhone: without this the ring/silent switch mutes Web Audio
  try { if (navigator.audioSession) navigator.audioSession.type = 'playback'; } catch {}
  const ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'playback' });
  st.ctx = ctx;
  const g = (v = 1) => { const x = ctx.createGain(); x.gain.value = v; return x; };

  n.music = g(1);   // every instrument ends here
  n.verbSend = g(1);

  // 10-band EQ (shelves at the ends, peaking in between), as in Melodix
  n.eq = EQ_FREQS.map((f, i) => {
    const b = ctx.createBiquadFilter();
    b.type = i === 0 ? 'lowshelf' : i === EQ_FREQS.length - 1 ? 'highshelf' : 'peaking';
    b.frequency.value = f;
    b.Q.value = 1.1;
    b.gain.value = st.eq[i];
    return b;
  });
  // High Quality mode: bass depth, vocal clarity, high-end air, gentle saturation
  n.depth = ctx.createBiquadFilter(); n.depth.type = 'lowshelf'; n.depth.frequency.value = 90;
  n.clarity = ctx.createBiquadFilter(); n.clarity.type = 'peaking'; n.clarity.frequency.value = 2800; n.clarity.Q.value = 0.9;
  n.air = ctx.createBiquadFilter(); n.air.type = 'highshelf'; n.air.frequency.value = 11000;
  n.sat = ctx.createWaveShaper(); n.sat.oversample = '2x';

  // reverb: a generated impulse, fed by a send
  n.verb = ctx.createConvolver();
  n.verb.buffer = impulse(ctx, 2.6);
  n.verbWet = g(st.reverb);

  n.limiter = ctx.createDynamicsCompressor();
  n.limiter.threshold.value = -6; n.limiter.knee.value = 4; n.limiter.ratio.value = 14;
  n.limiter.attack.value = 0.003; n.limiter.release.value = 0.22;
  n.master = g(0);
  n.analyser = ctx.createAnalyser();
  n.analyser.fftSize = 2048;
  n.analyser.smoothingTimeConstant = 0.78;

  let x = n.music;
  for (const b of n.eq) { x.connect(b); x = b; }
  x.connect(n.depth); n.depth.connect(n.clarity); n.clarity.connect(n.air); n.air.connect(n.sat);
  n.sat.connect(n.limiter);
  n.verbSend.connect(n.verb); n.verb.connect(n.verbWet); n.verbWet.connect(n.limiter);
  n.limiter.connect(n.master); n.master.connect(n.analyser); n.analyser.connect(ctx.destination);

  // arp delay (dotted eighth), sent into the music bus so the EQ shapes it too
  n.delay = ctx.createDelay(2); n.delayFb = g(0.32); n.delayOut = g(0.35);
  n.delay.connect(n.delayFb); n.delayFb.connect(n.delay); n.delay.connect(n.delayOut); n.delayOut.connect(n.music);

  noise = ctx.createBuffer(1, ctx.sampleRate, ctx.sampleRate);
  const d = noise.getChannelData(0);
  for (let i = 0; i < d.length; i++) d[i] = Math.random() * 2 - 1;

  fft = new Uint8Array(n.analyser.frequencyBinCount);
  wav = new Uint8Array(n.analyser.fftSize);
  const binHz = ctx.sampleRate / n.analyser.fftSize;
  bandBins = Array.from({ length: BANDS }, (_, i) => {
    const lo = 30 * Math.pow(14000 / 30, i / BANDS), hi = 30 * Math.pow(14000 / 30, (i + 1) / BANDS);
    const a = Math.max(1, Math.floor(lo / binHz));
    return [a, Math.max(a + 1, Math.ceil(hi / binHz))];
  });

  applyHQ(); applyTempoDelay(); setVolume(st.volume);
}

function impulse(ctx, secs) {
  const len = Math.floor(ctx.sampleRate * secs), b = ctx.createBuffer(2, len, ctx.sampleRate);
  for (let c = 0; c < 2; c++) {
    const d = b.getChannelData(c);
    for (let i = 0; i < len; i++) d[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / len, 3.2);
  }
  return b;
}

function satCurve(amount) {
  const k = amount * 40, N = 1024, c = new Float32Array(N);
  for (let i = 0; i < N; i++) { const x = (i / (N - 1)) * 2 - 1; c[i] = k ? ((1 + k) * x) / (1 + k * Math.abs(x)) / (1 + k * 0.08) : x; }
  return c;
}

/* ---------- instruments ---------- */
function env(t, peak, a, d, dest) {
  const v = st.ctx.createGain();
  v.gain.setValueAtTime(0.0001, t);
  v.gain.exponentialRampToValueAtTime(peak, t + a);
  v.gain.exponentialRampToValueAtTime(0.0001, t + a + d);
  v.connect(dest);
  return v;
}
function osc(type, f, t, dur, dest, detune = 0) {
  const o = st.ctx.createOscillator();
  o.type = type; o.frequency.value = f; o.detune.value = detune;
  o.connect(dest); o.start(t); o.stop(t + dur + 0.05);
  return o;
}
function pad(t, notes, dur) {
  const ctx = st.ctx, lp = ctx.createBiquadFilter();
  lp.type = 'lowpass'; lp.Q.value = 0.6;
  lp.frequency.setValueAtTime(500, t);
  lp.frequency.linearRampToValueAtTime(1500, t + dur * 0.5);
  lp.frequency.linearRampToValueAtTime(700, t + dur);
  const v = ctx.createGain();
  v.gain.setValueAtTime(0.0001, t);
  v.gain.linearRampToValueAtTime(0.045, t + 0.5);
  v.gain.setValueAtTime(0.045, t + dur - 0.3);
  v.gain.linearRampToValueAtTime(0.0001, t + dur + 0.6);
  lp.connect(v); v.connect(n.music);
  const s = st.ctx.createGain(); s.gain.value = 0.9; v.connect(s); s.connect(n.verbSend);
  for (const m of notes) { osc('sawtooth', hz(m), t, dur + 0.7, lp, -8); osc('sawtooth', hz(m), t, dur + 0.7, lp, 8); }
}
function bass(t, m, dur) {
  const lp = st.ctx.createBiquadFilter();
  lp.type = 'lowpass'; lp.frequency.value = 380;
  lp.connect(env(t, 0.24, 0.008, dur, n.music));
  osc('triangle', hz(m), t, dur, lp);
  osc('sine', hz(m - 12), t, dur, lp);
}
function pluck(t, m) {
  const v = env(t, 0.07, 0.004, 0.42, n.music);
  const s = st.ctx.createGain(); s.gain.value = 1; v.connect(s); s.connect(n.delay); s.connect(n.verbSend);
  osc('triangle', hz(m), t, 0.5, v);
  osc('sine', hz(m + 12), t, 0.3, env(t, 0.02, 0.004, 0.2, n.music));
}
function kick(t) {
  const o = st.ctx.createOscillator();
  o.frequency.setValueAtTime(150, t);
  o.frequency.exponentialRampToValueAtTime(42, t + 0.13);
  o.connect(env(t, 0.85, 0.002, 0.36, n.music));
  o.start(t); o.stop(t + 0.42);
}
function hiss(t, type, f, q, peak, dur) {
  const s = st.ctx.createBufferSource(), fl = st.ctx.createBiquadFilter();
  s.buffer = noise; fl.type = type; fl.frequency.value = f; fl.Q.value = q;
  s.connect(fl); fl.connect(env(t, peak, 0.002, dur, n.music));
  s.start(t, Math.random() * 0.5); s.stop(t + dur + 0.05);
}

/* ---------- sequencer: schedules a little ahead of the clock ---------- */
function schedule(step, t) {
  const tr = track(), s16 = step % 16, bar = Math.floor(step / 16);
  const ch = tr.chords[bar % tr.chords.length];
  const intro = bar < 2, outro = bar >= tr.bars - 2;
  if (s16 === 0) pad(t, ch.notes, sp16() * 16);
  if (!intro && tr.bass.includes(s16)) bass(t, ch.root + (tr.id === 'neon' && (s16 === 6 || s16 === 14) ? 12 : 0), sp16() * 2.4);
  if (s16 % tr.arpEvery === 0 && !(tr.id === 'blue' && Math.random() < 0.25)) {
    const i = tr.arp[(s16 / tr.arpEvery) % tr.arp.length] % ch.notes.length;
    pluck(t, ch.notes[i] + 12);
  }
  if (!intro && !outro) {
    if (tr.kick.includes(s16)) kick(t);
    if (tr.clap.includes(s16)) hiss(t, 'bandpass', 1600, 0.8, tr.id === 'blue' ? 0.09 : 0.2, 0.17);
    if ((tr.hat === 'off' && s16 % 4 === 2) || (tr.hat === 'all' && s16 % 2 === 0) || (tr.hat === 'soft' && s16 % 4 === 2 && bar % 2))
      hiss(t, 'highpass', 7500, 0.5, tr.hat === 'all' && s16 % 4 ? 0.035 : 0.06, 0.05);
  }
}

function pump() {
  const ctx = st.ctx;
  while (st.next < ctx.currentTime + 0.16) {
    if (st.step >= totalSteps()) { st.timer && clearInterval(st.timer); st.timer = 0; setTimeout(() => skip(1, true), Math.max(0, (st.next - ctx.currentTime) * 1000)); return; }
    schedule(st.step, st.next);
    st.stepAt = st.step; st.stepTime = st.next;
    st.next += sp16();
    st.step++;
  }
}
function run() {
  clearInterval(st.timer);
  st.next = st.ctx.currentTime + 0.06;
  st.stepTime = st.next; st.stepAt = st.step;
  pump();
  st.timer = setInterval(pump, 25);
}

/* ---------- public controls ---------- */
export async function play() {
  if (!st.ctx) build();
  if (st.ctx.state !== 'running') await st.ctx.resume();
  if (st.playing) return;
  st.playing = true;
  n.master.gain.cancelScheduledValues(st.ctx.currentTime);
  n.master.gain.setTargetAtTime(st.muted ? 0 : st.volume, st.ctx.currentTime, 0.05);
  run();
  media();
  emit('state');
}
export function pause() {
  if (!st.playing) return;
  const p = position();
  st.playing = false;
  clearInterval(st.timer); st.timer = 0;
  st.step = Math.max(0, Math.floor(p * totalSteps()));
  const t = st.ctx.currentTime;
  n.master.gain.setTargetAtTime(0, t, 0.06);
  setTimeout(() => { if (!st.playing) st.ctx.suspend(); }, 400);
  emit('state');
}
export const toggle = () => (st.playing ? pause() : play());

export function skip(dir = 1, auto = false) {
  const p = position();
  if (dir < 0 && p > 0.08 && !auto) { seek(0); return; }
  st.track = (st.track + dir + TRACKS.length) % TRACKS.length;
  st.step = 0;
  if (st.ctx && st.playing) { // let the old notes ring out under the new track
    run();
  }
  media();
  emit('track');
}
export function setTrack(i) { if (i !== st.track) { st.track = i; st.step = 0; if (st.playing) run(); media(); emit('track'); } }
export function seek(frac) {
  st.step = Math.floor(Math.min(0.999, Math.max(0, frac)) * totalSteps());
  if (st.playing) run(); else { st.stepAt = st.step; st.stepTime = 0; }
  emit('seek');
}
/** Play position in the current track, 0..1. */
export function position() {
  if (!st.ctx || !st.playing) return st.step / totalSteps();
  const s = st.stepAt - (st.stepTime - st.ctx.currentTime) / sp16();
  return Math.min(1, Math.max(0, s / totalSteps()));
}
export const duration = () => totalSteps() * sp16();
/** Beats since the track started (float); drives lyrics and pulses. */
export const beat = () => position() * track().bars * 4;

export function setVolume(v) {
  st.volume = v;
  if (st.ctx && st.playing) n.master.gain.setTargetAtTime(st.muted ? 0 : v, st.ctx.currentTime, 0.04);
  emit('volume');
}
export function setMuted(m) { st.muted = m; setVolume(st.volume); }

export function setBand(i, db) {
  st.eq[i] = db;
  if (st.ctx) n.eq[i].gain.setTargetAtTime(db, st.ctx.currentTime, 0.06);
}
/** Glide every band to a preset (Melodix's smooth preset transitions). */
export function setEq(values) { values.forEach((v, i) => { st.eq[i] = v; if (st.ctx) n.eq[i].gain.setTargetAtTime(v, st.ctx.currentTime, 0.18); }); }

export function setHQ(patch) { Object.assign(st.hq, patch); applyHQ(); }
function applyHQ() {
  if (!st.ctx) return;
  const { on: hq, bass: b, clarity: c, air: a } = st.hq, t = st.ctx.currentTime;
  n.depth.gain.setTargetAtTime(hq ? b * 9 : 0, t, 0.08);
  n.clarity.gain.setTargetAtTime(hq ? c * 6 : 0, t, 0.08);
  n.air.gain.setTargetAtTime(hq ? a * 8 : 0, t, 0.08);
  n.sat.curve = hq ? satCurve(0.06 + b * 0.05) : null;
}
export function setReverb(v) { st.reverb = v; if (st.ctx) n.verbWet.gain.setTargetAtTime(v * 1.4, st.ctx.currentTime, 0.08); }
/** Tempo only, pitch only, or Speed (both, like a record). */
export function setTempo(x) { const p = position(); st.tempo = x; reanchor(p); applyTempoDelay(); }
export function setPitch(semis) { st.pitch = semis; }
function reanchor(p) { st.step = Math.floor(p * totalSteps()); if (st.playing) run(); }
function applyTempoDelay() { if (st.ctx) n.delay.delayTime.setTargetAtTime(sp16() * 3, st.ctx.currentTime, 0.1); }

/* ---------- analysis: real when playing, a calm made-up spectrum when not ---------- */
let idleT = 0;
/** Fill out (length BANDS) with 0..1 levels. Returns true when the data is real. */
export function spectrum(out, time) {
  if (st.ctx && st.playing) {
    n.analyser.getByteFrequencyData(fft);
    for (let i = 0; i < BANDS; i++) {
      const [a, b] = bandBins[i];
      let m = 0;
      for (let j = a; j < b && j < fft.length; j++) if (fft[j] > m) m = fft[j];
      const tilt = 0.82 + (i / BANDS) * 0.42; // lift the highs a little so the shape reads
      out[i] = Math.min(1, (m / 255) * tilt);
    }
    return true;
  }
  idleT = time * 0.001;
  for (let i = 0; i < BANDS; i++) {
    const x = i / BANDS;
    const base = 0.5 * Math.pow(1 - x, 1.3) + 0.12;
    out[i] = base * (0.55 + 0.25 * Math.sin(idleT * 1.3 + i * 0.35) + 0.2 * Math.sin(idleT * 2.1 - i * 0.17));
  }
  return false;
}
/** Fill out (length N) with the waveform, -1..1. */
export function waveform(out, time) {
  if (st.ctx && st.playing) {
    n.analyser.getByteTimeDomainData(wav);
    const step = wav.length / out.length;
    for (let i = 0; i < out.length; i++) out[i] = (wav[(i * step) | 0] - 128) / 128;
    return true;
  }
  const t = time * 0.001;
  for (let i = 0; i < out.length; i++) { const x = i / out.length; out[i] = 0.18 * Math.sin(x * 14 + t * 2) * Math.sin(x * 3.1 - t * 0.7); }
  return false;
}

/* ---------- OS media controls: "Melodix" in the Windows media pop-up ---------- */
function media() {
  if (!('mediaSession' in navigator)) return;
  const tr = track();
  navigator.mediaSession.metadata = new MediaMetadata({ title: tr.title, artist: 'Melodix', album: 'Your Music. Your World.', artwork: [{ src: '/img/mark-192.webp', sizes: '192x192', type: 'image/webp' }] });
  navigator.mediaSession.playbackState = st.playing ? 'playing' : 'paused';
  if (!media.wired) {
    media.wired = true;
    const h = { play, pause, nexttrack: () => skip(1), previoustrack: () => skip(-1) };
    for (const [k, fn] of Object.entries(h)) { try { navigator.mediaSession.setActionHandler(k, fn); } catch {} }
  }
}
on((t) => t === 'state' && 'mediaSession' in navigator && (navigator.mediaSession.playbackState = st.playing ? 'playing' : 'paused'));
