// Sound engine on rodio: decode threads feed two decks, one mixer adds effects and crossfade.
use crate::dsp::*;
use crate::model::Sound;
use crate::stream::Blob;
use crossbeam_channel::{Receiver, Sender, TryRecvError, bounded, unbounded};
use rodio::cpal::traits::{DeviceTrait, HostTrait};
use rodio::{ChannelCount, Decoder, DeviceSinkBuilder, SampleRate, Source};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering::*};
use std::sync::{Arc, Mutex};
use std::time::Duration;

pub enum Event {
    // The prepared next song took over by itself.
    Advanced(u64),
    Ended(u64),
    Failed(u64, String),
}

struct Chunk {
    epoch: u32,
    // Song time at the first frame, and song seconds per output frame.
    at: f64,
    per: f64,
    data: Vec<f32>,
    end: bool,
}

#[derive(Default)]
struct Ctl {
    seek: Mutex<Option<f64>>,
    epoch: AtomicU32,
    stop: AtomicBool,
    // Real length in milliseconds, known once the file is open.
    len: AtomicU64,
}

pub struct Deck {
    pub token: u64,
    ctl: Arc<Ctl>,
    rx: Receiver<Chunk>,
    cur: Vec<f32>,
    i: usize,
    at: f64,
    per: f64,
    dur: f64,
    ended: bool,
    gain: f32,
    ramp: f32,
}

impl Drop for Deck {
    fn drop(&mut self) {
        self.ctl.stop.store(true, Relaxed);
    }
}

impl Deck {
    fn len(&self) -> f64 {
        let n = self.ctl.len.load(Relaxed);
        if n > 0 { n as f64 / 1000.0 } else { self.dur }
    }
    fn pos(&self) -> f64 {
        self.at + self.i as f64 / 2.0 * self.per
    }
    // One stereo frame, or None when the decoder is behind.
    fn frame(&mut self) -> Option<(f32, f32)> {
        while self.i + 1 >= self.cur.len() {
            if self.ended {
                return None;
            }
            match self.rx.try_recv() {
                Ok(c) if c.epoch != self.ctl.epoch.load(Acquire) => continue,
                Ok(c) => {
                    self.ended = c.end;
                    self.cur = c.data;
                    self.i = 0;
                    self.at = c.at;
                    self.per = c.per;
                    if c.end {
                        return None;
                    }
                }
                Err(TryRecvError::Empty) => return None,
                Err(TryRecvError::Disconnected) => {
                    self.ended = true;
                    return None;
                }
            }
        }
        let f = (self.cur[self.i], self.cur[self.i + 1]);
        self.i += 2;
        Some(f)
    }
    fn seek(&mut self, to: f64) {
        *self.ctl.seek.lock().unwrap() = Some(to);
        self.ctl.epoch.fetch_add(1, AcqRel);
        self.cur.clear();
        self.i = 0;
        self.at = to;
        self.ended = false;
        while self.rx.try_recv().is_ok() {}
    }
    fn ready(&self) -> bool {
        !self.rx.is_empty()
    }
}

#[derive(Default)]
pub struct Shared {
    rate: AtomicU32,
    speed: AtomicU32,
    pitch: AtomicU32,
    pub buffering: AtomicBool,
    pos: AtomicU64,
    tap: Mutex<VecDeque<f32>>,
    pub lost: AtomicBool,
}

struct Core {
    sh: Arc<Shared>,
    ev: Sender<Event>,
    main: Option<Deck>,
    tail: Option<Deck>,
    next: Option<Deck>,
    playing: bool,
    told: bool,
    fade: f32,
    volume: f32,
    vol_now: f32,
    crossfade: f64,
    fx: Fx,
}

impl Core {
    fn render(&mut self, out: &mut [f32], rate: f32) {
        self.fx.set_rate(rate);
        // Crossfade starts once the next song has sound ready.
        if self.crossfade > 0.0 && self.tail.is_none() && self.next.as_ref().is_some_and(Deck::ready) {
            let left = self.main.as_ref().filter(|m| m.len() > self.crossfade * 2.0).map(|m| m.len() - m.pos());
            if left.is_some_and(|l| l <= self.crossfade && l > 0.2) {
                let step = 1.0 / (left.unwrap() as f32 * rate);
                let mut n = self.next.take().unwrap();
                n.gain = 0.0;
                n.ramp = step;
                let mut t = self.main.replace(n).unwrap();
                t.ramp = -step;
                self.tail = Some(t);
                let _ = self.ev.send(Event::Advanced(self.main.as_ref().unwrap().token));
            }
        }
        let want = if self.playing { 1.0 } else { 0.0 };
        let (fade_step, vol_k) = (1.0 / (0.09 * rate), 1.0 - (-1.0 / (0.02 * rate)).exp());
        let mut starved = false;
        let mut tap = self.sh.tap.try_lock().ok();
        for o in out.as_chunks_mut::<2>().0 {
            self.fade = if self.fade < want { (self.fade + fade_step).min(want) } else { (self.fade - fade_step).max(want) };
            self.vol_now += (self.volume - self.vol_now) * vol_k;
            if self.fade <= 0.0 {
                o.fill(0.0);
                continue;
            }
            let mut l = 0.0;
            let mut r = 0.0;
            if let Some(d) = self.main.as_mut() {
                match d.frame() {
                    Some((a, b)) => {
                        d.gain = (d.gain + d.ramp).clamp(0.0, 1.0);
                        // Equal power, so the level holds through a crossfade.
                        let g = (d.gain * std::f32::consts::FRAC_PI_2).sin();
                        l += a * g;
                        r += b * g;
                    }
                    None if d.ended => {
                        if let Some(n) = self.next.take() {
                            let _ = self.ev.send(Event::Advanced(n.token));
                            self.main = Some(n);
                            self.told = false;
                        } else if !self.told {
                            self.told = true;
                            let _ = self.ev.send(Event::Ended(d.token));
                        }
                    }
                    None => starved = true,
                }
            }
            if let Some(d) = self.tail.as_mut() {
                if let Some((a, b)) = d.frame() {
                    d.gain += d.ramp;
                    let g = (d.gain.max(0.0) * std::f32::consts::FRAC_PI_2).sin();
                    l += a * g;
                    r += b * g;
                }
                if d.gain <= 0.0 || d.ended {
                    self.tail = None;
                }
            }
            let (l, r) = self.fx.run(l, r);
            if let Some(t) = tap.as_mut() {
                if t.len() >= 4096 {
                    t.pop_front();
                }
                t.push_back((l + r) * 0.5);
            }
            let g = self.vol_now * self.fade;
            o[0] = (l * g).clamp(-1.0, 1.0);
            o[1] = (r * g).clamp(-1.0, 1.0);
        }
        self.sh.buffering.store(starved && self.playing, Relaxed);
        if let Some(d) = &self.main {
            self.sh.pos.store(d.pos().to_bits(), Relaxed);
        }
    }
}

// Lets the same mixer move between output devices.
struct Out {
    core: Arc<Mutex<Core>>,
    buf: Vec<f32>,
    i: usize,
    rate: SampleRate,
    alive: Arc<AtomicBool>,
}

impl Iterator for Out {
    type Item = f32;
    fn next(&mut self) -> Option<f32> {
        if self.i >= self.buf.len() {
            if !self.alive.load(Relaxed) {
                return None;
            }
            self.core.lock().unwrap().render(&mut self.buf, self.rate.get() as f32);
            self.i = 0;
        }
        self.i += 1;
        Some(self.buf[self.i - 1])
    }
}

impl Source for Out {
    fn current_span_len(&self) -> Option<usize> {
        None
    }
    fn channels(&self) -> ChannelCount {
        ChannelCount::new(2).unwrap()
    }
    fn sample_rate(&self) -> SampleRate {
        self.rate
    }
    fn total_duration(&self) -> Option<Duration> {
        None
    }
}

pub struct Engine {
    core: Arc<Mutex<Core>>,
    sh: Arc<Shared>,
    pub events: Receiver<Event>,
    ev: Sender<Event>,
    device: Sender<String>,
}

fn device_name(d: &rodio::cpal::Device) -> String {
    d.description().map(|x| x.name().to_string()).unwrap_or_default()
}

pub fn output_devices() -> Vec<String> {
    rodio::cpal::default_host().output_devices().map(|d| d.map(|x| device_name(&x)).filter(|n| !n.is_empty()).collect()).unwrap_or_default()
}

// Owns the device stream; reopens it when the device changes or disappears.
fn output_thread(core: Arc<Mutex<Core>>, sh: Arc<Shared>, rx: Receiver<String>, first: String) {
    let mut want = first;
    let mut open: Option<(rodio::MixerDeviceSink, Arc<AtomicBool>)> = None;
    let mut name = String::new();
    loop {
        let host = rodio::cpal::default_host();
        let default = host.default_output_device().map(|d| device_name(&d)).unwrap_or_default();
        let target = if want.is_empty() { default.clone() } else { want.clone() };
        if open.is_none() || target != name || sh.lost.swap(false, Relaxed) {
            if let Some((_, a)) = open.take() {
                a.store(false, Relaxed);
            }
            let dev = host.output_devices().ok().and_then(|mut d| d.find(|x| device_name(x) == target)).or_else(|| host.default_output_device());
            let lost = sh.clone();
            let built = dev
                .ok_or_else(|| anyhow::anyhow!("no output device"))
                .and_then(|d| Ok(DeviceSinkBuilder::from_device(d)?))
                .and_then(|b| Ok(b.with_error_callback(move |e| {
                    log::warn!("audio device: {e}");
                    lost.lost.store(true, Relaxed);
                })
                .open_sink_or_fallback()?));
            match built {
                Ok(mut s) => {
                    s.log_on_drop(false);
                    let rate = s.config().sample_rate();
                    sh.rate.store(rate.get(), Relaxed);
                    let alive = Arc::new(AtomicBool::new(true));
                    s.mixer().add(Out { core: core.clone(), buf: vec![0.0; 512], i: 512, rate, alive: alive.clone() });
                    log::info!("audio output: {target} at {rate} Hz");
                    open = Some((s, alive));
                }
                Err(e) => log::warn!("audio output: {e:#}"),
            }
            name = target;
        }
        match rx.recv_timeout(Duration::from_secs(3)) {
            Ok(n) => want = n,
            Err(crossbeam_channel::RecvTimeoutError::Disconnected) => return,
            Err(_) => {}
        }
    }
}

impl Engine {
    pub fn new(sound: &Sound, volume: f32, device: &str) -> Engine {
        let sh = Arc::new(Shared { rate: 48000.into(), speed: 1f32.to_bits().into(), pitch: 1f32.to_bits().into(), ..Default::default() });
        let (ev, events) = unbounded();
        let core = Arc::new(Mutex::new(Core {
            sh: sh.clone(),
            ev: ev.clone(),
            main: None,
            tail: None,
            next: None,
            playing: false,
            told: false,
            fade: 0.0,
            volume,
            vol_now: volume,
            crossfade: 0.0,
            fx: Fx::new(),
        }));
        let (dtx, drx) = unbounded();
        let (c, s, d) = (core.clone(), sh.clone(), device.to_string());
        let _ = std::thread::Builder::new().name("audio-out".into()).spawn(move || output_thread(c, s, drx, d));
        let e = Engine { core, sh, events, ev, device: dtx };
        e.set_sound(sound);
        e
    }
    pub fn set_device(&self, name: &str) {
        let _ = self.device.send(name.to_string());
    }
    fn deck(&self, token: u64, blob: Arc<Blob>, dur: f64, from: f64) -> Deck {
        let (tx, rx) = bounded(18);
        let ctl = Arc::new(Ctl::default());
        let (c, sh, ev) = (ctl.clone(), self.sh.clone(), self.ev.clone());
        let _ = std::thread::Builder::new().name("decode".into()).spawn(move || {
            if let Err(e) = decode(blob, &c, &sh, &tx, from)
                && !c.stop.load(Relaxed)
            {
                let _ = ev.send(Event::Failed(token, format!("{e}")));
            }
        });
        Deck { token, ctl, rx, cur: vec![], i: 0, at: from, per: 0.0, dur, ended: false, gain: 1.0, ramp: 0.0 }
    }
    pub fn load(&self, token: u64, blob: Arc<Blob>, dur: f64, from: f64, play: bool) {
        let d = self.deck(token, blob, dur, from);
        let mut c = self.core.lock().unwrap();
        c.main = Some(d);
        c.next = None;
        c.tail = None;
        c.told = false;
        c.playing = play;
        self.sh.pos.store(from.to_bits(), Relaxed);
    }
    pub fn set_next(&self, token: u64, blob: Arc<Blob>, dur: f64) {
        let d = self.deck(token, blob, dur, 0.0);
        self.core.lock().unwrap().next = Some(d);
    }
    pub fn clear_next(&self) {
        self.core.lock().unwrap().next = None;
    }
    pub fn stop(&self) {
        let mut c = self.core.lock().unwrap();
        c.main = None;
        c.next = None;
        c.tail = None;
        c.playing = false;
        self.sh.pos.store(0f64.to_bits(), Relaxed);
    }
    pub fn play(&self, on: bool) {
        self.core.lock().unwrap().playing = on;
    }
    pub fn seek(&self, to: f64) {
        let mut c = self.core.lock().unwrap();
        c.told = false;
        c.tail = None;
        if let Some(d) = c.main.as_mut() {
            d.gain = 1.0;
            d.ramp = 0.0;
            d.seek(to);
            self.sh.pos.store(to.to_bits(), Relaxed);
        }
    }
    pub fn position(&self) -> f64 {
        f64::from_bits(self.sh.pos.load(Relaxed))
    }
    pub fn buffering(&self) -> bool {
        self.sh.buffering.load(Relaxed)
    }
    pub fn duration(&self) -> f64 {
        self.core.lock().unwrap().main.as_ref().map(Deck::len).unwrap_or(0.0)
    }
    pub fn loaded(&self) -> bool {
        self.core.lock().unwrap().main.is_some()
    }
    pub fn set_volume(&self, v: f32) {
        self.core.lock().unwrap().volume = v.clamp(0.0, 1.0);
    }
    pub fn set_crossfade(&self, s: f32) {
        self.core.lock().unwrap().crossfade = s as f64;
    }
    pub fn set_sound(&self, s: &Sound) {
        let pitch = 2f32.powf(s.pitch / 12.0) * s.speed_pitch;
        self.sh.speed.store((s.speed * s.speed_pitch).to_bits(), Relaxed);
        self.sh.pitch.store(pitch.to_bits(), Relaxed);
        self.core.lock().unwrap().fx.configure(s);
    }
    // The newest `n` mono samples, for the visualizer.
    pub fn samples(&self, n: usize) -> Vec<f32> {
        let t = self.sh.tap.lock().unwrap();
        t.iter().skip(t.len().saturating_sub(n)).copied().collect()
    }
    pub fn rate(&self) -> f32 {
        self.sh.rate.load(Relaxed) as f32
    }
}

fn open_decoder(blob: &Arc<Blob>) -> anyhow::Result<Decoder<std::io::BufReader<crate::stream::BlobReader>>> {
    let r = std::io::BufReader::with_capacity(64 << 10, blob.reader()?);
    let mut b = Decoder::builder().with_data(r).with_gapless(true);
    // While it still downloads it is read front to back, so sound starts at once.
    b = match blob.whole_len() {
        Some(n) => b.with_byte_len(n).with_seekable(true),
        None => b.with_seekable(false),
    };
    let ext = blob.path.extension().and_then(|e| e.to_str()).unwrap_or("").to_lowercase();
    b = b.with_hint(if ext == "part" { "m4a" } else { &ext });
    // rodio words every read problem as "an IO error"; a broken download says what happened.
    b.build().map_err(|e| anyhow::anyhow!(blob.failed().unwrap_or_else(|| format!("This file cannot be played ({e})"))))
}

fn bail_broken(blob: &Blob) -> anyhow::Result<()> {
    Err(anyhow::anyhow!(blob.failed().unwrap_or_else(|| "The stream stopped sending data".into())))
}

fn decode(blob: Arc<Blob>, ctl: &Ctl, sh: &Shared, tx: &Sender<Chunk>, from: f64) -> anyhow::Result<()> {
    let mut whole = blob.whole_len().is_some();
    let mut dec = open_decoder(&blob)?;
    let (ch, src) = (dec.channels().get() as usize, dec.sample_rate().get() as f64);
    if let Some(d) = dec.total_duration() {
        ctl.len.store(d.as_millis() as u64, Relaxed);
    }
    let mut rs = Resampler::new();
    let mut ws = Stretch::new();
    let mut epoch = ctl.epoch.load(Acquire);
    let mut at = 0.0f64;
    let mut pending = (from > 0.05).then_some(from);
    let mut done = false;
    let mut raw: Vec<f32> = Vec::with_capacity(4096);
    loop {
        if ctl.stop.load(Relaxed) {
            return Ok(());
        }
        if let Some(s) = ctl.seek.lock().unwrap().take() {
            epoch = ctl.epoch.load(Acquire);
            pending = Some(s);
        }
        if let Some(s) = pending.take() {
            if !whole {
                whole = blob.whole_len().is_some();
                dec = open_decoder(&blob)?;
            }
            if let Err(e) = dec.try_seek(Duration::from_secs_f64(s.max(0.0))) {
                // Some files cannot seek; read forward from the start instead.
                log::debug!("seek: {e}");
                dec = open_decoder(&blob)?;
                let skip = (s * src) as usize * ch;
                for _ in 0..skip {
                    if dec.next().is_none() || ctl.stop.load(Relaxed) {
                        break;
                    }
                }
            }
            rs.reset();
            ws.reset();
            at = s;
            done = false;
        }
        if done {
            std::thread::sleep(Duration::from_millis(30));
            continue;
        }
        raw.clear();
        for _ in 0..1024 {
            let Some(l) = dec.next() else { break };
            let mut r = l;
            for c in 1..ch {
                let x = dec.next().unwrap_or(0.0);
                if c == 1 {
                    r = x;
                }
            }
            raw.push(l);
            raw.push(r);
        }
        let frames = raw.len() / 2;
        // The decoder stops quietly when its reader fails; a stream that broke
        // halfway must not pass for a song that ended (that skipped songs).
        if frames == 0 && !blob.all_here() {
            bail_broken(&blob)?;
        }
        let speed = f32::from_bits(sh.speed.load(Relaxed)) as f64;
        let pitch = f32::from_bits(sh.pitch.load(Relaxed)) as f64;
        let rate = sh.rate.load(Relaxed) as f64;
        let mut data = Vec::with_capacity(raw.len() * 2);
        rs.run(&raw, src * pitch / rate, &mut data);
        let data = ws.run(data, speed / pitch);
        let chunk = Chunk { epoch, at, per: speed / rate, data, end: frames == 0 };
        at += frames as f64 / src;
        done = frames == 0;
        if chunk.data.is_empty() && !chunk.end {
            continue;
        }
        let mut c = Some(chunk);
        while let Some(x) = c.take() {
            match tx.send_timeout(x, Duration::from_millis(40)) {
                Ok(()) => {}
                Err(crossbeam_channel::SendTimeoutError::Timeout(x)) => {
                    if ctl.stop.load(Relaxed) {
                        return Ok(());
                    }
                    if ctl.seek.lock().unwrap().is_none() {
                        c = Some(x);
                    }
                }
                Err(_) => return Ok(()),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    // Sound must start long before a song is fully here: cargo test live_start -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_start() {
        let long = crate::cloud::search("lofi hip hop mix 2018", 10).unwrap().into_iter().find(|t| t.duration > 3000.0).unwrap();
        let yt = crate::model::Track { id: "n61ULEU7CO0".into(), platform: "youtube".into(), title: "t".into(), duration: 9000.0, ..Default::default() };
        for t in [long, yt] {
            let t0 = std::time::Instant::now();
            let blob = crate::stream::open(&t, None).unwrap();
            blob.ready().unwrap();
            let e = Engine::new(&Sound::default(), 0.0, "");
            e.load(1, blob.clone(), t.duration, 0.0, true);
            while e.position() < 0.3 && t0.elapsed().as_secs() < 60 {
                std::thread::sleep(Duration::from_millis(20));
            }
            println!("{} ({} s): sound after {:.1} s, all here: {}", t.title, t.duration, t0.elapsed().as_secs_f32(), blob.whole_len().is_some());
            assert!(e.position() >= 0.3);
            let t1 = std::time::Instant::now();
            e.seek(60.0);
            while !(60.2..70.0).contains(&e.position()) && t1.elapsed().as_secs() < 30 {
                std::thread::sleep(Duration::from_millis(20));
            }
            println!("  at {:.1} s, {:.1} s after the jump", e.position(), t1.elapsed().as_secs_f32());
            let peak = e.samples(2048).iter().fold(0f32, |m, x| m.max(x.abs()));
            assert!((60.0..70.0).contains(&e.position()) && peak > 0.0);
        }
    }

    // A download that breaks off halfway is a failure, not the end of the song:
    // MELODIX_TEST_FILE=<an m4a> cargo test broken_stream -- --ignored --nocapture
    #[test]
    #[ignore]
    fn broken_stream_is_a_failure() {
        let p = std::path::PathBuf::from(std::env::var("MELODIX_TEST_FILE").unwrap());
        let n = std::fs::metadata(&p).unwrap().len();
        let run = |blob: Arc<Blob>| {
            let (ctl, sh) = (Ctl::default(), Shared { rate: 48000.into(), speed: 1f32.to_bits().into(), pitch: 1f32.to_bits().into(), ..Default::default() });
            let (tx, rx) = bounded::<Chunk>(4);
            let eat = std::thread::spawn(move || {
                let mut secs = 0.0;
                while let Ok(c) = rx.recv_timeout(Duration::from_secs(5)) {
                    secs = c.at;
                    if c.end {
                        break;
                    }
                }
                secs
            });
            let r = decode(blob, &ctl, &sh, &tx, 0.0);
            drop(tx);
            (r, eat.join().unwrap())
        };
        let b = Blob::on_its_way(p.clone(), 262144, n);
        let c = b.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(300));
            c.break_off("The stream link stopped early");
        });
        let (r, secs) = run(b);
        println!("broken: {:?} after {secs:.1} s", r.as_ref().err().map(|e| e.to_string()));
        assert_eq!(r.unwrap_err().to_string(), "The stream link stopped early");
        // A whole file still just ends: decode keeps waiting at the end, so it is stopped from outside.
        let b = Blob::on_its_way(p, n, n);
        let (ctl, sh) = (Arc::new(Ctl::default()), Arc::new(Shared { rate: 48000.into(), speed: 1f32.to_bits().into(), pitch: 1f32.to_bits().into(), ..Default::default() }));
        let (tx, rx) = bounded::<Chunk>(4);
        let c2 = ctl.clone();
        let t = std::thread::spawn(move || decode(b, &c2, &sh, &tx, 0.0));
        let mut ended = false;
        while let Ok(c) = rx.recv_timeout(Duration::from_secs(10)) {
            if c.end {
                ended = true;
                break;
            }
        }
        ctl.stop.store(true, Relaxed);
        assert!(ended && t.join().unwrap().is_ok());
        println!("whole: ended normally");
    }

    // Plays a file silently through the whole chain: MELODIX_TEST_FILE=... cargo test engine -- --ignored --nocapture
    #[test]
    #[ignore]
    fn engine_plays_and_seeks() {
        let p = std::env::var("MELODIX_TEST_FILE").unwrap();
        let t = crate::model::Track { path: p.clone(), title: "t".into(), ..Default::default() };
        let blob = crate::stream::open(&t, Some(p)).unwrap();
        let e = Engine::new(&Sound::default(), 0.0, "");
        e.load(1, blob, 0.0, 0.0, true);
        std::thread::sleep(Duration::from_secs(2));
        let a = e.position();
        e.seek(60.0);
        std::thread::sleep(Duration::from_millis(1500));
        let b = e.position();
        e.seek(5.0);
        std::thread::sleep(Duration::from_millis(1000));
        let c = e.position();
        let peak = e.samples(2048).iter().fold(0f32, |m, x| m.max(x.abs()));
        println!("pos {a:.2} after seek 60 -> {b:.2}, after seek 5 -> {c:.2}, peak {peak:.3}");
        assert!(a > 1.0 && b > 60.5 && b < 62.0 && c > 5.2 && c < 6.5 && peak > 0.0);
    }
}
