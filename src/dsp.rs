// Signal math: resampling, time stretch, equalizer, effects and the spectrum for the visualizer.
use crate::model::Sound;
use std::f32::consts::PI;
use std::sync::Arc;

const TAPS: usize = 32;
const PHASES: usize = 256;

// Windowed-sinc rate converter for interleaved stereo.
pub struct Resampler {
    step: f64,
    pos: f64,
    buf: Vec<f32>,
    table: Vec<f32>,
}

impl Resampler {
    pub fn new() -> Self {
        Resampler { step: 0.0, pos: 0.0, buf: vec![0.0; TAPS], table: vec![] }
    }
    pub fn reset(&mut self) {
        self.pos = 0.0;
        self.buf = vec![0.0; TAPS];
    }
    fn build(&mut self, step: f64) {
        self.step = step;
        let cut = (1.0 / step).min(1.0) as f32 * 0.96;
        self.table = vec![0.0; (PHASES + 1) * TAPS];
        for p in 0..=PHASES {
            let frac = p as f32 / PHASES as f32;
            let mut sum = 0.0;
            for t in 0..TAPS {
                let x = t as f32 - (TAPS / 2 - 1) as f32 - frac;
                let s = if x.abs() < 1e-6 { cut } else { (PI * x * cut).sin() / (PI * x) };
                // Blackman window over the whole kernel.
                let w = ((x + TAPS as f32 / 2.0) / TAPS as f32).clamp(0.0, 1.0);
                let v = s * (0.42 - 0.5 * (2.0 * PI * w).cos() + 0.08 * (4.0 * PI * w).cos());
                self.table[p * TAPS + t] = v;
                sum += v;
            }
            for t in 0..TAPS {
                self.table[p * TAPS + t] /= sum;
            }
        }
    }
    pub fn run(&mut self, input: &[f32], step: f64, out: &mut Vec<f32>) {
        if (step - 1.0).abs() < 1e-6 {
            out.extend_from_slice(input);
            return;
        }
        if (step - self.step).abs() > 1e-7 {
            self.build(step);
        }
        self.buf.extend_from_slice(input);
        let frames = self.buf.len() / 2;
        while self.pos as usize + TAPS < frames {
            let i = self.pos as usize;
            let f = (self.pos - i as f64) as f32 * PHASES as f32;
            let (p, k) = (f as usize, f.fract());
            let (a, b) = (&self.table[p * TAPS..(p + 1) * TAPS], &self.table[(p + 1) * TAPS..(p + 2).min(PHASES + 1) * TAPS]);
            let (mut l, mut r) = (0.0, 0.0);
            for t in 0..TAPS {
                let c = a[t] + (b.get(t).copied().unwrap_or(a[t]) - a[t]) * k;
                l += self.buf[(i + t) * 2] * c;
                r += self.buf[(i + t) * 2 + 1] * c;
            }
            out.push(l);
            out.push(r);
            self.pos += step;
        }
        let used = (self.pos as usize).min(frames);
        self.buf.drain(..used * 2);
        self.pos -= used as f64;
    }
}

const WIN: usize = 2048;
const HOP: usize = WIN / 2;
const SEARCH: usize = 480;

// WSOLA: changes speed and keeps the pitch.
pub struct Stretch {
    buf: Vec<f32>,
    tail: Vec<f32>,
    pos: f64,
}

impl Stretch {
    pub fn new() -> Self {
        Stretch { buf: vec![], tail: vec![], pos: 0.0 }
    }
    pub fn reset(&mut self) {
        *self = Self::new();
    }
    pub fn run(&mut self, input: Vec<f32>, tempo: f64) -> Vec<f32> {
        if (tempo - 1.0).abs() < 1e-3 {
            if self.buf.is_empty() {
                return input;
            }
            let mut out = std::mem::take(&mut self.buf);
            self.reset();
            out.extend(input);
            return out;
        }
        self.buf.extend(input);
        let mut out = vec![];
        while (self.pos as usize + SEARCH + WIN) * 2 < self.buf.len() {
            let base = self.pos as usize;
            let mut best = base;
            if !self.tail.is_empty() {
                // Pick the offset that lines up best with what was just played.
                let mut top = f32::MIN;
                for o in (0..SEARCH).step_by(4) {
                    let (mut c, mut e) = (0.0, 1e-6);
                    for i in (0..HOP).step_by(8) {
                        let x = self.buf[(base + o + i) * 2];
                        c += x * self.tail[i * 2];
                        e += x * x;
                    }
                    let s = c / e.sqrt();
                    if s > top {
                        top = s;
                        best = base + o;
                    }
                }
            }
            for i in 0..HOP {
                let w = i as f32 / HOP as f32;
                for c in 0..2 {
                    let x = self.buf[(best + i) * 2 + c];
                    let t = self.tail.get(i * 2 + c).copied().unwrap_or(x);
                    out.push(t * (1.0 - w) + x * w);
                }
            }
            self.tail = self.buf[(best + HOP) * 2..(best + WIN) * 2].to_vec();
            self.pos += HOP as f64 * tempo;
            let used = (self.pos as usize).min(self.buf.len() / 2);
            self.buf.drain(..used * 2);
            self.pos -= used as f64;
        }
        out
    }
}

#[derive(Clone, Copy, Default)]
struct Biquad {
    b: [f32; 3],
    a: [f32; 2],
    z: [[f32; 2]; 2],
    on: bool,
}

enum Kind {
    Low,
    High,
    Peak(f32),
}

impl Biquad {
    // Formulas from the Audio EQ Cookbook, the same ones Web Audio uses.
    fn set(&mut self, kind: Kind, freq: f32, db: f32, rate: f32) {
        self.on = db.abs() > 0.01;
        let a = 10f32.powf(db / 40.0);
        let w = 2.0 * PI * (freq / rate).min(0.49);
        let (s, c) = w.sin_cos();
        let (b, d) = match kind {
            Kind::Peak(q) => {
                let al = s / (2.0 * q);
                ([1.0 + al * a, -2.0 * c, 1.0 - al * a], [1.0 + al / a, -2.0 * c, 1.0 - al / a])
            }
            Kind::Low | Kind::High => {
                let g = if matches!(kind, Kind::Low) { 1.0 } else { -1.0 };
                let k = 2.0 * a.sqrt() * (s / 2.0 * 2f32.sqrt());
                (
                    [a * ((a + 1.0) - g * (a - 1.0) * c + k), g * 2.0 * a * ((a - 1.0) - g * (a + 1.0) * c), a * ((a + 1.0) - g * (a - 1.0) * c - k)],
                    [(a + 1.0) + g * (a - 1.0) * c + k, g * -2.0 * ((a - 1.0) + g * (a + 1.0) * c), (a + 1.0) + g * (a - 1.0) * c - k],
                )
            }
        };
        self.b = b.map(|x| x / d[0]);
        self.a = [d[1] / d[0], d[2] / d[0]];
    }
    fn run(&mut self, x: f32, ch: usize) -> f32 {
        let z = &mut self.z[ch];
        let y = self.b[0] * x + z[0];
        z[0] = self.b[1] * x - self.a[0] * y + z[1];
        z[1] = self.b[2] * x - self.a[1] * y;
        y
    }
}

// Comb and all-pass network for the reverb.
struct Verb {
    comb: Vec<(Vec<f32>, usize, f32)>,
    pass: Vec<(Vec<f32>, usize)>,
}

impl Verb {
    fn new(rate: f32, spread: usize) -> Self {
        let n = |x: usize| ((x + spread) as f32 * rate / 44100.0) as usize;
        Verb {
            comb: [1557, 1617, 1491, 1422, 1277, 1356, 1188, 1116].iter().map(|x| (vec![0.0; n(*x)], 0, 0.0)).collect(),
            pass: [225, 556, 441, 341].iter().map(|x| (vec![0.0; n(*x)], 0)).collect(),
        }
    }
    fn run(&mut self, x: f32) -> f32 {
        let mut out = 0.0;
        for (b, i, lp) in &mut self.comb {
            let y = b[*i];
            *lp = y * 0.75 + *lp * 0.25;
            b[*i] = x * 0.03 + *lp * 0.86;
            *i = (*i + 1) % b.len();
            out += y;
        }
        for (b, i) in &mut self.pass {
            let y = b[*i];
            b[*i] = out + y * 0.5;
            *i = (*i + 1) % b.len();
            out = y - out;
        }
        out * 1.6
    }
}

const BANDS: [f32; 10] = [32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0];

pub struct Fx {
    s: Sound,
    rate: f32,
    eq: Vec<Biquad>,
    hq: [Biquad; 3],
    sat: f32,
    ratio: f32,
    comp: f32,
    verb: [Verb; 2],
    echo: Vec<[f32; 2]>,
    ei: usize,
    sum: f32,
    count: usize,
    avg_db: f32,
    norm: f32,
    norm_to: f32,
    limit: f32,
}

impl Fx {
    pub fn new() -> Self {
        Fx {
            s: Sound::default(),
            rate: 0.0,
            eq: vec![Biquad::default(); 13],
            hq: Default::default(),
            sat: 0.0,
            ratio: 1.5,
            comp: 1.0,
            verb: [Verb::new(48000.0, 0), Verb::new(48000.0, 23)],
            echo: vec![[0.0; 2]; 14400],
            ei: 0,
            sum: 0.0,
            count: 0,
            avg_db: -120.0,
            norm: 1.0,
            norm_to: 1.0,
            limit: 1.0,
        }
    }
    pub fn set_rate(&mut self, r: f32) {
        if r != self.rate {
            self.rate = r;
            self.verb = [Verb::new(r, 0), Verb::new(r, 23)];
            self.echo = vec![[0.0; 2]; (r * 0.3) as usize];
            self.ei = 0;
            let s = self.s.clone();
            self.configure(&s);
        }
    }
    pub fn configure(&mut self, s: &Sound) {
        self.s = s.clone();
        let r = if self.rate > 0.0 { self.rate } else { 48000.0 };
        self.eq[0].set(Kind::Low, 200.0, s.eq[0], r);
        self.eq[1].set(Kind::Peak(0.9), 1000.0, s.eq[1], r);
        self.eq[2].set(Kind::High, 4000.0, s.eq[2], r);
        for (i, f) in BANDS.iter().enumerate() {
            self.eq[3 + i].set(Kind::Peak(1.1), *f, s.bands[i], r);
        }
        let (mut bass, mut air, mut bass_hz, mut air_hz) = (0.0, 0.0, 100.0, 10000.0);
        self.ratio = 1.5;
        self.sat = 0.5;
        match s.hq_engine.as_str() {
            "glyphs-7B" => (self.sat, air, air_hz) = (0.2, 2.5, 9000.0),
            "fyro1.1" => (self.sat, bass, bass_hz, self.ratio) = (0.2, 3.0, 80.0, 2.0),
            _ => {}
        }
        let lim = |v: f32| v.clamp(-4.0, 4.0);
        self.hq[0].set(Kind::Low, bass_hz, lim(bass + s.hq_bass * 0.08), r);
        self.hq[1].set(Kind::Peak(1.2), 2500.0, lim(s.hq_vocal * 0.08), r);
        self.hq[2].set(Kind::High, air_hz, lim(air + s.hq_air * 0.08), r);
        if !s.normalize {
            self.norm_to = 1.0;
            self.avg_db = -120.0;
        }
    }
    pub fn run(&mut self, mut l: f32, mut r: f32) -> (f32, f32) {
        if self.s.hq {
            // Gentle compressor, tone, then a little harmonic warmth.
            let p = l.abs().max(r.abs());
            let db = 20.0 * p.max(1e-5).log10();
            let want = if db > -12.0 { 10f32.powf((-12.0 - db) * (1.0 - 1.0 / self.ratio) / 20.0) } else { 1.0 };
            let k = if want < self.comp { 0.002 } else { 0.0002 };
            self.comp += (want - self.comp) * k;
            l *= self.comp;
            r *= self.comp;
            for q in self.hq.iter_mut().filter(|q| q.on) {
                l = q.run(l, 0);
                r = q.run(r, 1);
            }
            let d = self.sat * 0.12;
            let warm = |x: f32| x + d * (x * x * x.signum() * 0.5 - x * x * x * 0.3);
            l = warm(l);
            r = warm(r);
        }
        for q in self.eq.iter_mut().filter(|q| q.on) {
            l = q.run(l, 0);
            r = q.run(r, 1);
        }
        let (dl, dr) = (l, r);
        if self.s.distortion > 0.0 {
            let a = self.s.distortion / 100.0;
            let k = 1.0 + a * 40.0;
            let shape = |x: f32| (1.0 + k) * x / (1.0 + k * x.abs());
            l = l * (1.0 - a * 0.4) + shape(dl) * a * 0.75 * 0.5;
            r = r * (1.0 - a * 0.4) + shape(dr) * a * 0.75 * 0.5;
        }
        if self.s.echo > 0.0 {
            let e = self.echo[self.ei];
            self.echo[self.ei] = [dl + e[0] * 0.35, dr + e[1] * 0.35];
            self.ei = (self.ei + 1) % self.echo.len();
            l += e[0] * self.s.echo / 100.0;
            r += e[1] * self.s.echo / 100.0;
        }
        if self.s.reverb > 0.0 {
            let m = (dl + dr) * 0.5;
            l += self.verb[0].run(m) * self.s.reverb / 100.0;
            r += self.verb[1].run(m) * self.s.reverb / 100.0;
        }
        l *= self.s.gain;
        r *= self.s.gain;
        if self.s.normalize {
            self.sum += (l * l + r * r) * 0.5;
            self.count += 1;
            if self.count as f32 >= self.rate * 0.1 {
                let db = 10.0 * (self.sum / self.count as f32).max(1e-12).log10();
                if db > -50.0 {
                    self.avg_db = if self.avg_db <= -120.0 { db } else { self.avg_db + (db - self.avg_db) * 0.05 };
                    self.norm_to = 10f32.powf((-17.0 - self.avg_db).clamp(-9.0, 9.0) / 20.0);
                }
                self.sum = 0.0;
                self.count = 0;
            }
        }
        self.norm += (self.norm_to - self.norm) / (0.8 * self.rate.max(1.0));
        l *= self.norm;
        r *= self.norm;
        // Peak limiter so effects never clip.
        let p = l.abs().max(r.abs()) * self.limit;
        if p > 0.95 {
            self.limit *= 0.95 / p;
        } else {
            self.limit += (1.0 - self.limit) / (0.12 * self.rate.max(1.0));
        }
        (l * self.limit, r * self.limit)
    }
}

// 96 log-spaced bands, scaled like the Web Audio analyser the current app uses.
pub struct Spectrum {
    fft: Arc<dyn realfft::RealToComplex<f32>>,
    smooth: Vec<f32>,
}

pub const N_BANDS: usize = 96;
const FFT: usize = 2048;

impl Spectrum {
    pub fn new() -> Self {
        Spectrum { fft: realfft::RealFftPlanner::new().plan_fft_forward(FFT), smooth: vec![0.0; FFT / 2] }
    }
    pub fn bands(&mut self, x: &[f32], rate: f32, dt: f32) -> [f32; N_BANDS] {
        let mut inp = vec![0.0; FFT];
        let off = FFT - x.len().min(FFT);
        for (i, v) in x.iter().rev().take(FFT).rev().enumerate() {
            let w = (off + i) as f32 / FFT as f32;
            inp[off + i] = v * (0.42 - 0.5 * (2.0 * PI * w).cos() + 0.08 * (4.0 * PI * w).cos());
        }
        let mut out = self.fft.make_output_vec();
        let _ = self.fft.process(&mut inp, &mut out);
        // 0.72 smoothing per 60 Hz frame, whatever the real frame rate.
        let k = 0.72f32.powf(dt.clamp(0.001, 0.1) * 60.0);
        for (s, c) in self.smooth.iter_mut().zip(&out) {
            *s = *s * k + c.norm() / FFT as f32 * (1.0 - k);
        }
        let hz = rate / FFT as f32;
        let edge = |i: usize| 32.0 * (14000f32 / 32.0).powf(i as f32 / N_BANDS as f32) / hz;
        std::array::from_fn(|i| {
            let a = (edge(i).floor() as usize).clamp(1, FFT / 2 - 1);
            let b = (edge(i + 1).ceil() as usize).clamp(a + 1, FFT / 2);
            let m = self.smooth[a..b].iter().fold(0f32, |m, v| m.max(*v));
            // Analyser range is -100 to -30 dB.
            let v = ((20.0 * m.max(1e-9).log10() + 100.0) / 70.0).clamp(0.0, 1.0);
            (v * (0.84 + 0.38 * i as f32 / N_BANDS as f32)).min(1.0)
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sine(hz: f32, rate: f32, n: usize) -> Vec<f32> {
        (0..n).flat_map(|i| [(2.0 * PI * hz * i as f32 / rate).sin() * 0.5; 2]).collect()
    }
    fn zero_rate(x: &[f32], rate: f32) -> f32 {
        let l: Vec<f32> = x.iter().step_by(2).copied().collect();
        let l = &l[l.len() / 4..l.len() * 3 / 4];
        l.windows(2).filter(|w| w[0] <= 0.0 && w[1] > 0.0).count() as f32 / (l.len() as f32 / rate)
    }
    #[test]
    fn resampler_keeps_pitch_and_length() {
        let mut r = Resampler::new();
        let mut out = vec![];
        for c in sine(440.0, 44100.0, 44100).chunks(2048) {
            r.run(c, 44100.0 / 48000.0, &mut out);
        }
        assert!((out.len() as f32 / 2.0 - 48000.0).abs() < 100.0, "{}", out.len());
        assert!((zero_rate(&out, 48000.0) - 440.0).abs() < 3.0);
        let peak = out[2000..].iter().fold(0f32, |m, x| m.max(x.abs()));
        assert!((peak - 0.5).abs() < 0.01, "{peak}");
    }
    #[test]
    fn stretch_changes_length_not_pitch() {
        let mut s = Stretch::new();
        let mut out = vec![];
        for c in sine(440.0, 48000.0, 96000).chunks(2048) {
            out.extend(s.run(c.to_vec(), 1.5));
        }
        let n = out.len() as f32 / 2.0;
        assert!((n - 64000.0).abs() < 4000.0, "{n}");
        assert!((zero_rate(&out, 48000.0) - 440.0).abs() < 12.0, "{}", zero_rate(&out, 48000.0));
    }
    #[test]
    fn eq_lifts_only_its_band() {
        let mut f = Fx::new();
        f.set_rate(48000.0);
        let mut s = Sound::default();
        s.bands[5] = 6.0;
        f.configure(&s);
        let mut gain = |hz: f32| {
            let x = sine(hz, 48000.0, 24000);
            let mut p = 0f32;
            for (i, c) in x.chunks(2).enumerate() {
                let y = f.run(c[0] * 0.4, c[1] * 0.4).0;
                if i > 12000 {
                    p = p.max(y.abs());
                }
            }
            20.0 * (p / 0.2).log10()
        };
        assert!((gain(1000.0) - 6.0).abs() < 0.4);
        assert!(gain(60.0).abs() < 0.3);
    }
    #[test]
    fn limiter_holds_the_ceiling() {
        let mut f = Fx::new();
        f.set_rate(48000.0);
        f.configure(&Sound { gain: 3.0, ..Default::default() });
        let top = sine(200.0, 48000.0, 20000).chunks(2).map(|c| f.run(c[0], c[1]).0.abs()).fold(0f32, f32::max);
        assert!(top <= 0.951, "{top}");
    }
}
