// studio.js - The live audio suite: visualizer styles, 10-band EQ with presets, High Quality mode, effects.
import { $, $$, env, scene } from './engine.js';
import * as A from './audio.js';
import { fitCanvas, STYLES } from './viz.js';
import { data } from './player.js';

const PRESETS = {
  flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  bass: [7, 6, 4.5, 2, 0, 0, 0, 0, 0.5, 1],
  vocal: [-2, -1.5, -1, 0, 2, 3.5, 4, 2.5, 1, 0],
  bright: [-1, -1, -0.5, 0, 0, 1, 2.5, 4, 5.5, 6],
  night: [3, 2.5, 1.5, 0.5, 0, -1, -2, -3, -4, -5],
};
const label = (f) => (f >= 1000 ? `${f / 1000}k` : String(f));
const fill = (inp) => {
  const f = (inp.value - inp.min) / (inp.max - inp.min);
  inp.style.setProperty('--fill', `${f * 100}%`);
  inp.style.setProperty('--f', f.toFixed(4)); // the wide touch thumb needs the plain number
};

export function initStudio() {
  if (!$('#studio')) return;

  /* visualizer */
  let style = 'bars';
  const tabs = $$('#st-tabs [data-viz]');
  const pick = (b) => {
    style = b.dataset.viz;
    tabs.forEach((t) => { const on = t === b; t.setAttribute('aria-selected', String(on)); t.tabIndex = on ? 0 : -1; });
  };
  tabs.forEach((b, i) => {
    b.tabIndex = i ? -1 : 0;
    b.addEventListener('click', () => pick(b));
    b.addEventListener('keydown', (e) => {
      const d = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
      if (!d) return;
      e.preventDefault();
      const n = tabs[(i + d + tabs.length) % tabs.length]; n.focus(); pick(n);
    });
  });
  const cv = fitCanvas($('#st-viz'));
  scene({
    el: $('#st-stage'),
    update() {
      const { ctx, w, h } = cv;
      ctx.clearRect(0, 0, w, h);
      ctx.save(); ctx.translate(14, 14);
      STYLES[style](ctx, w - 28, h - 28, data.spec, data.wave, env.reduce ? 4000 : env.time);
      ctx.restore();
      return !env.reduce;
    },
  });

  /* equalizer */
  const host = $('#eq-bands');
  const inputs = A.EQ_FREQS.map((f, i) => {
    const wrap = document.createElement('label');
    wrap.className = 'eq-band';
    wrap.innerHTML = `<input type="range" min="-12" max="12" step="0.5" value="0" aria-label="${label(f)} Hz" aria-valuetext="0 dB"><span>${label(f)}</span>`;
    host.append(wrap);
    const inp = wrap.firstChild;
    inp.addEventListener('input', () => { A.setBand(i, +inp.value); inp.setAttribute('aria-valuetext', `${inp.value} dB`); curve(); mark(null); });
    return inp;
  });
  // Touch: take hold of the curve near a dot and drag, or sweep sideways to draw across bands.
  // A finger that lands anywhere else on the equalizer still scrolls the page.
  if (env.touch) {
    let id = null, last = -1;
    const y = (e) => { const r = inputs[0].getBoundingClientRect(); return Math.min(1, Math.max(0, (e.clientY - r.top - 9) / (r.height - 18))); };
    const band = (e) => { const r = host.getBoundingClientRect(); return Math.min(9, Math.max(0, Math.floor(((e.clientX - r.left) / r.width) * 10))); };
    const put = (i, v) => { inputs[i].value = v; inputs[i].dispatchEvent(new Event('input')); };
    const move = (e) => {
      const i = band(e), v = 12 - y(e) * 24, from = last < 0 ? i : last, a = +inputs[from].value;
      const steps = Math.abs(i - from);
      for (let k = 1; k < steps; k++) put(from + Math.sign(i - from) * k, a + ((v - a) * k) / steps); // a fast sweep skips no band
      put(i, v); last = i;
    };
    host.addEventListener('pointerdown', (e) => {
      if (id !== null) return;
      const h = inputs[0].getBoundingClientRect().height - 18;
      const off = Math.abs(y(e) - (12 - inputs[band(e)].value) / 24) * h;
      if (e.pointerType === 'touch' && off > 28) return;
      id = e.pointerId; last = -1; cancelAnimationFrame(tween); host.setPointerCapture(id); move(e);
    });
    host.addEventListener('pointermove', (e) => { if (e.pointerId === id) move(e); });
    const drop = (e) => { if (e.pointerId === id) id = null; };
    host.addEventListener('pointerup', drop); host.addEventListener('pointercancel', drop);
    host.addEventListener('touchstart', (e) => { if (id !== null) e.preventDefault(); }, { passive: false }); // holding a dot: no scroll
  }
  const presetBtns = $$('.presets [data-preset]');
  const mark = (name) => presetBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.preset === name)));
  let tween = 0;
  const apply = (name) => {
    const to = PRESETS[name], from = inputs.map((x) => +x.value), t0 = performance.now();
    A.setEq(to); mark(name);
    cancelAnimationFrame(tween);
    const step = (t) => {
      const k = env.reduce ? 1 : Math.min(1, (t - t0) / 380), e = 1 - Math.pow(1 - k, 3);
      inputs.forEach((x, i) => { x.value = from[i] + (to[i] - from[i]) * e; x.setAttribute('aria-valuetext', `${to[i]} dB`); });
      curve();
      if (k < 1) tween = requestAnimationFrame(step);
    };
    tween = requestAnimationFrame(step);
  };
  $$('[data-preset]').forEach((b) => b.addEventListener('click', () => apply(b.dataset.preset)));

  // the response curve: a rough sum of each band's bell (shelves at the ends)
  const line = $('#eq-line'), area = $('#eq-fill');
  function curve() {
    const g = inputs.map((x) => +x.value), pts = [];
    for (let k = 0; k <= 80; k++) {
      const oct = (k / 80) * Math.log2(16000 / 32); // octaves above 32 Hz
      let db = 0;
      g.forEach((v, i) => {
        const d = oct - Math.log2(A.EQ_FREQS[i] / 32);
        if (i === 0) db += v / (1 + Math.exp(d * 2.6));
        else if (i === g.length - 1) db += v / (1 + Math.exp(-d * 2.6));
        else db += v * Math.exp(-(d * d) / 0.55);
      });
      pts.push([(k / 80) * 300, 50 - Math.max(-14, Math.min(14, db)) * 3.4]);
    }
    const d = pts.map(([x, y], i) => `${i ? 'L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`).join('');
    line.setAttribute('d', d);
    area.setAttribute('d', `${d}L300 50L0 50Z`);
  }
  curve();

  /* High Quality mode */
  const hq = $('#hq-on'), hqCard = hq.closest('.card');
  hq.addEventListener('change', () => { A.setHQ({ on: hq.checked }); hqCard.classList.toggle('on', hq.checked); });
  $$('[data-hq]').forEach((x) => {
    fill(x);
    x.addEventListener('input', () => {
      A.setHQ({ [x.dataset.hq]: +x.value });
      x.nextElementSibling.textContent = `${Math.round(x.value * 100)}%`;
      fill(x);
      if (!hq.checked) { hq.checked = true; hq.dispatchEvent(new Event('change')); }
    });
  });

  /* effects */
  const fx = Object.fromEntries($$('[data-fx]').map((x) => [x.dataset.fx, x]));
  const out = (x, v) => (x.nextElementSibling.textContent = v);
  const show = () => {
    out(fx.reverb, `${Math.round(fx.reverb.value * 100)}%`);
    out(fx.speed, `${(+fx.speed.value).toFixed(2)}×`);
    out(fx.tempo, `${(+fx.tempo.value).toFixed(2)}×`);
    const p = +fx.pitch.value; out(fx.pitch, `${p > 0 ? '+' : ''}${p} st`);
    Object.values(fx).forEach(fill);
  };
  fx.reverb.addEventListener('input', () => { A.setReverb(+fx.reverb.value); show(); });
  fx.speed.addEventListener('input', () => {
    const s = +fx.speed.value;
    fx.tempo.value = s; fx.pitch.value = Math.round(12 * Math.log2(s));
    A.setTempo(s); A.setPitch(12 * Math.log2(s)); show();
  });
  fx.tempo.addEventListener('input', () => { A.setTempo(+fx.tempo.value); show(); });
  fx.pitch.addEventListener('input', () => { A.setPitch(+fx.pitch.value); show(); });
  $('#fx-reset').addEventListener('click', () => {
    fx.reverb.value = 0.25; fx.speed.value = fx.tempo.value = 1; fx.pitch.value = 0;
    A.setReverb(0.25); A.setTempo(1); A.setPitch(0); show();
  });
  show();
}
